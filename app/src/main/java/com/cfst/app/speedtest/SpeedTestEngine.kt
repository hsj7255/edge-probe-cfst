package com.cfst.app.speedtest

import com.cfst.app.edgenode.EdgeNodeReporter
import com.cfst.app.model.SpeedTestResult
import com.cfst.app.utils.IpRangeParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.round

/**
 * 四段式冷门挖掘与双端口测速引擎：
 * 1. /20 均匀分层抽样 + 公共源 /24 补集硬排除 + 连续 0% 丢包轻握手 & Colo 识别
 * 2. Colo 分桶配额 (限制 SIN，保障 DE/US) + 443 WS / 8443 XHTTP 双端口校验 + 300KB 摸底
 * 3. 单轮赢家 /24 追矿 (/candidates.e2e_winners + 本轮非 SIN 优胜) + 1MB/2MB 稳态复测
 * 4. IPv6 原生双栈独立保护通道
 */
class SpeedTestEngine {

    data class TestProgress(
        val current: Int,
        val total: Int,
        val currentIp: String,
        val status: String
    )

    data class FunnelConfig(
        val targetCount: Int = 120,
        val pingCount: Int = 2,
        val pingTimeout: Int = 1800,
        val maxConcurrentPings: Int = 24,
        val maxConcurrentDownloads: Int = 6,
        val minSpeedMbps: Double = 1.0,
        val enableHotChase: Boolean = true,
        val steadyBytes: Int = 1_000_000,
        val steadyTopN: Int = 14,
        val stage1Only: Boolean = false,
        val coloBucketCap: Int = 26,
        val sinCap: Int = 3,
        val maxPerSlash24: Int = 2,
        val deDomain: String = "",
        val usDomain: String = "",
        val wsPath: String = "/ws",
        val xhPath: String = "/xhttp",
        val winnerSlash24Seeds: List<String> = emptyList(),
        val coldExcludedSlash24: Set<String> = emptySet(),
        val ipv6FocusMode: Boolean = false
    )

    private val isRunning = AtomicBoolean(false)
    private val shouldStop = AtomicBoolean(false)

    private data class FunnelItem(
        val ip: String,
        val sent: Int,
        val received: Int,
        val packetLoss: Double,
        val avgLatency: Double,
        var regionCode: String = "",
        var region: String = "DE",
        var speedMbps: Double = 0.0,
        var stalledSteady: Boolean = false,
        var dualPortVerified: Boolean = false,
        var rtt443: Double = 0.0,
        var rtt8443: Double = 0.0,
        var sourceTag: String = ""
    ) {
        fun toResult(): SpeedTestResult = SpeedTestResult(
            ipAddress = ip,
            packetsSent = sent,
            packetsReceived = received,
            packetLoss = packetLoss,
            avgLatency = round(avgLatency * 10.0) / 10.0,
            downloadSpeed = round((speedMbps / 8.0) * 100.0) / 100.0,
            regionCode = regionCode.ifEmpty { region },
            dualPortVerified = dualPortVerified,
            rtt443 = round(rtt443 * 10.0) / 10.0,
            rtt8443 = round(rtt8443 * 10.0) / 10.0,
            sourceTag = sourceTag
        )
    }

    fun stopTest() {
        shouldStop.set(true)
    }

    fun isRunning(): Boolean = isRunning.get()

    suspend fun startFunnelTest(
        seedIps: List<String>,
        graveyardIps: List<String> = emptyList(),
        ipRanges: List<IpRangeParser.IpRange>,
        config: FunnelConfig,
        onProgress: (TestProgress) -> Unit,
        onSnapshot: (List<SpeedTestResult>) -> Unit,
        onComplete: (List<SpeedTestResult>) -> Unit
    ) {
        if (isRunning.getAndSet(true)) return
        shouldStop.set(false)
        val finalList = mutableListOf<SpeedTestResult>()

        try {
            withContext(Dispatchers.IO) {
                val random = Random()
                val factory = EdgeNodeReporter.buildTrustAllSslFactory()
                val testedIps = LinkedHashSet<String>()
                val cloudSeedSet = HashSet<String>()
                val graveyardSet = HashSet<String>()
                val candidateIps = mutableListOf<String>()

                for (s in seedIps) {
                    val clean = s.trim()
                    if (clean.isNotEmpty() && !EdgeNodeReporter.isBlockedIpOrSlash24(clean) && testedIps.add(clean)) {
                        candidateIps.add(clean)
                        cloudSeedSet.add(clean)
                    }
                }
                for (g in graveyardIps) {
                    val clean = g.trim()
                    if (clean.isNotEmpty() && !EdgeNodeReporter.isBlockedIpOrSlash24(clean) && testedIps.add(clean)) {
                        candidateIps.add(clean)
                        graveyardSet.add(clean)
                    }
                }

                val v4Ranges = ipRanges.filter { !it.isIpv6 }
                val v6Ranges = ipRanges.filter { it.isIpv6 }
                val runtimeExcludedSlash24 = ConcurrentHashMap.newKeySet<String>().apply {
                    addAll(IpRangeParser.normalizeBlockedSlash24(config.coldExcludedSlash24))
                }

                val remainV4 = if (config.ipv6FocusMode) 0 else (config.targetCount - candidateIps.count { !it.contains(":") }).coerceAtLeast(0)
                val coldV4Ips = if (remainV4 > 0 && v4Ranges.isNotEmpty()) {
                    IpRangeParser.sampleStratifiedSlash20(
                        ranges = v4Ranges,
                        count = remainV4,
                        existingSet = testedIps,
                        blockedSlash24 = runtimeExcludedSlash24,
                        random = random
                    )
                } else emptyList()

                val coldV6Target = when {
                    v6Ranges.isEmpty() -> 0
                    config.ipv6FocusMode -> maxOf(140, config.targetCount)
                    else -> (config.targetCount / 8).coerceIn(6, 16)
                }
                val coldV6Ips = if (coldV6Target > 0) {
                    sampleV6Ranges(v6Ranges, random, testedIps, coldV6Target)
                } else emptyList()

                val coldScanSet = HashSet<String>().apply {
                    addAll(coldV4Ips)
                    addAll(coldV6Ips)
                }
                candidateIps.addAll(coldV4Ips)
                candidateIps.addAll(coldV6Ips)

                if (candidateIps.isEmpty()) return@withContext

                // Stage 1: 高并发 0% 丢包轻握手 + Colo 识别
                val pingTries = config.pingCount.coerceIn(1, 3)
                onProgress(TestProgress(0, candidateIps.size, "", "第 1 级：0% 丢包海选 & Colo 识别 (0/${candidateIps.size})..."))
                val pingSem = Semaphore(config.maxConcurrentPings.coerceIn(8, 36))
                val pingDone = AtomicInteger(0)
                val aliveItems = coroutineScope {
                    candidateIps.map { ip ->
                        async {
                            if (shouldStop.get()) return@async null
                            pingSem.withPermit {
                                if (shouldStop.get()) return@withPermit null
                                val zr = CloudflareTrace.probeZeroLoss(
                                    ip = ip,
                                    sslFactory = factory,
                                    tries = pingTries,
                                    timeoutMs = config.pingTimeout
                                )
                                val done = pingDone.incrementAndGet()
                                onProgress(TestProgress(done, candidateIps.size, ip, "第 1 级：0% 丢包海选 ($done/${candidateIps.size})..."))
                                if (zr.ok) {
                                    val tag = when (ip) {
                                        in graveyardSet -> "复活"
                                        in cloudSeedSet -> "云端"
                                        else -> "冷门"
                                    }
                                    FunnelItem(
                                        ip = ip,
                                        sent = pingTries,
                                        received = pingTries,
                                        packetLoss = 0.0,
                                        avgLatency = zr.avgRttMs,
                                        regionCode = zr.colo,
                                        region = zr.region,
                                        sourceTag = tag
                                    )
                                } else {
                                    if (zr.reason == "cf_1034") {
                                        val p24 = IpRangeParser.ipToSlash24Prefix(ip)
                                        if (p24.isNotEmpty()) runtimeExcludedSlash24.add(p24)
                                    }
                                    null
                                }
                            }
                        }
                    }.awaitAll().filterNotNull().sortedBy { it.avgLatency }.toMutableList()
                }

                if (aliveItems.isEmpty() || shouldStop.get()) return@withContext

                onSnapshot(aliveItems.map { it.toResult() })
                if (config.stage1Only || shouldStop.get()) {
                    finalList.addAll(aliveItems.map { it.toResult() })
                    return@withContext
                }

                // Stage 2: Colo 分桶配额（抑制 SIN、保障 DE/US）+ IPv6 独立通道
                val rawV4Alive = aliveItems.filter { !it.ip.contains(":") }
                val v6Cap = if (config.ipv6FocusMode) 24 else 6
                val v6Alive = aliveItems.filter { it.ip.contains(":") }
                    .sortedWith(compareBy<FunnelItem>({ if (it.regionCode.equals("SIN", ignoreCase = true)) 1 else 0 }, { it.avgLatency }))
                    .take(v6Cap)
                    .toMutableList()
                val v4Lookup = rawV4Alive.associateBy { it.ip }
                val bucketedV4 = EdgeNodeReporter.selectColoBucketedCandidates(
                    items = rawV4Alive.map {
                        EdgeNodeReporter.ColoCandidate(it.ip, it.avgLatency, it.regionCode, it.region)
                    },
                    maxTotal = config.coloBucketCap,
                    sinCap = config.sinCap,
                    maxPerSlash24 = config.maxPerSlash24
                ).mapNotNull { v4Lookup[it.ip] }.toMutableList()

                // 双端口校验 (443 WS + 8443 XHTTP) —— 仅当已配置私有域名时执行
                val hasDualPortCfg = config.deDomain.isNotBlank() || config.usDomain.isNotBlank()
                val dualTargets = bucketedV4 + v6Alive
                val stage2V4: MutableList<FunnelItem>
                val stage2V6: MutableList<FunnelItem>
                if (hasDualPortCfg && dualTargets.isNotEmpty()) {
                    val dpSem = Semaphore(10)
                    val dpDone = AtomicInteger(0)
                    onProgress(TestProgress(0, dualTargets.size, "", "第 2 级：443/8443 双端口校验 (0/${dualTargets.size})..."))
                    coroutineScope {
                        dualTargets.map { item ->
                            async {
                                if (shouldStop.get()) return@async
                                dpSem.withPermit {
                                    if (shouldStop.get()) return@withPermit
                                    val outcome = EdgeNodeReporter.probeDualPort(
                                        factory = factory,
                                        ip = item.ip,
                                        knownColo = item.regionCode,
                                        deDomain = config.deDomain,
                                        usDomain = config.usDomain,
                                        wsPath = config.wsPath,
                                        xhPath = config.xhPath
                                    )
                                    if (outcome.ok) {
                                        item.dualPortVerified = true
                                        item.rtt443 = outcome.rtt443
                                        item.rtt8443 = outcome.rtt8443
                                        if (outcome.colo.isNotEmpty()) item.regionCode = outcome.colo
                                        item.region = outcome.region
                                    } else if (outcome.reason == "cf_1034") {
                                        val p24 = IpRangeParser.ipToSlash24Prefix(item.ip)
                                        if (p24.isNotEmpty()) runtimeExcludedSlash24.add(p24)
                                    }
                                    val done = dpDone.incrementAndGet()
                                    onProgress(TestProgress(done, dualTargets.size, item.ip, "第 2 级：双端口校验 ($done/${dualTargets.size})..."))
                                }
                            }
                        }.awaitAll()
                    }
                    val v4Passed = bucketedV4.filter { it.dualPortVerified }
                    stage2V4 = (if (v4Passed.isNotEmpty()) v4Passed else bucketedV4).toMutableList()
                    val v6Passed = v6Alive.filter { it.dualPortVerified }
                    stage2V6 = (if (v6Passed.isNotEmpty()) v6Passed else v6Alive).toMutableList()
                } else {
                    stage2V4 = bucketedV4
                    stage2V6 = v6Alive
                }

                if (shouldStop.get()) {
                    finalList.addAll((stage2V4 + stage2V6).map { it.toResult() })
                    return@withContext
                }

                // Stage 2b: 300KB 轻量带宽摸底
                val dlSem = Semaphore(config.maxConcurrentDownloads.coerceIn(2, 8))
                val s2Targets = stage2V4 + stage2V6
                val s2Done = AtomicInteger(0)
                if (s2Targets.isNotEmpty()) {
                    coroutineScope {
                        s2Targets.map { item ->
                            async {
                                if (shouldStop.get()) return@async
                                dlSem.withPermit {
                                    if (shouldStop.get()) return@withPermit
                                    item.speedMbps = EdgeNodeReporter.probeCfSpeedBytes(
                                        factory, item.ip, sizeBytes = 300_000, timeoutMs = 5500
                                    )
                                    val done = s2Done.incrementAndGet()
                                    onProgress(TestProgress(done, s2Targets.size, item.ip, "第 2 级：300KB 摸底 ($done/${s2Targets.size})..."))
                                }
                            }
                        }.awaitAll()
                    }
                }

                onSnapshot((stage2V4 + stage2V6).sortedByDescending { it.speedMbps }.map { it.toResult() })
                if (shouldStop.get()) {
                    finalList.addAll((stage2V4 + stage2V6).sortedByDescending { it.speedMbps }.map { it.toResult() })
                    return@withContext
                }

                // Stage 3a: 单轮赢家 /24 追矿（云端 e2e_winners + 本轮非 SIN 优胜）
                if (config.enableHotChase) {
                    val localWinners = stage2V4
                        .filter { !it.regionCode.equals("SIN", ignoreCase = true) && it.speedMbps >= 2.5 }
                        .sortedByDescending { it.speedMbps }
                        .map { it.ip }
                    val chaseSeedIps = (localWinners + config.winnerSlash24Seeds).distinct()
                    val chaseIps = IpRangeParser.sampleNeighborIpsInSlash24(
                        seedIps = chaseSeedIps,
                        perNetCount = 5,
                        maxNets = 3,
                        existingSet = testedIps,
                        blockedSlash24 = runtimeExcludedSlash24,
                        random = random
                    )
                    if (chaseIps.isNotEmpty()) {
                        onProgress(TestProgress(0, chaseIps.size, "", "第 3a 级：赢家 /24 扩扫 (${chaseIps.size} 个邻居)..."))
                        val chaseDone = AtomicInteger(0)
                        val chaseFound = coroutineScope {
                            chaseIps.map { cip ->
                                async {
                                    if (shouldStop.get()) return@async null
                                    val zr = pingSem.withPermit {
                                        if (shouldStop.get()) return@withPermit null
                                        CloudflareTrace.probeZeroLoss(cip, factory, tries = pingTries, timeoutMs = config.pingTimeout)
                                    } ?: return@async null
                                    if (!zr.ok) {
                                        chaseDone.incrementAndGet()
                                        return@async null
                                    }
                                    val item = FunnelItem(
                                        ip = cip,
                                        sent = pingTries,
                                        received = pingTries,
                                        packetLoss = 0.0,
                                        avgLatency = zr.avgRttMs,
                                        regionCode = zr.colo,
                                        region = zr.region,
                                        sourceTag = "追矿"
                                    )
                                    if (hasDualPortCfg) {
                                        val outcome = EdgeNodeReporter.probeDualPort(
                                            factory = factory,
                                            ip = cip,
                                            knownColo = zr.colo,
                                            deDomain = config.deDomain,
                                            usDomain = config.usDomain,
                                            wsPath = config.wsPath,
                                            xhPath = config.xhPath
                                        )
                                        if (!outcome.ok) {
                                            chaseDone.incrementAndGet()
                                            return@async null
                                        }
                                        item.dualPortVerified = true
                                        item.rtt443 = outcome.rtt443
                                        item.rtt8443 = outcome.rtt8443
                                        if (outcome.colo.isNotEmpty()) item.regionCode = outcome.colo
                                        item.region = outcome.region
                                    }
                                    item.speedMbps = dlSem.withPermit {
                                        if (shouldStop.get()) 0.0 else EdgeNodeReporter.probeCfSpeedBytes(factory, cip, 300_000, 5500)
                                    }
                                    val done = chaseDone.incrementAndGet()
                                    onProgress(TestProgress(done, chaseIps.size, cip, "第 3a 级：赢家 /24 扩扫 ($done/${chaseIps.size})..."))
                                    item
                                }
                            }.awaitAll().filterNotNull()
                        }
                        stage2V4.addAll(chaseFound)
                    }
                }

                if (shouldStop.get()) {
                    finalList.addAll((stage2V4 + stage2V6).sortedByDescending { it.speedMbps }.map { it.toResult() })
                    return@withContext
                }

                // Stage 3b: 1MB / 2MB 稳态复测 + 门槛排序
                val v4Sorted = stage2V4.sortedWith(
                    compareByDescending<FunnelItem> { it.dualPortVerified }
                        .thenByDescending { it.speedMbps }
                        .thenBy { it.avgLatency }
                )
                val minSpd = config.minSpeedMbps
                val v4Candidates: List<FunnelItem>
                val v4Tail: List<FunnelItem>
                if (minSpd > 0.0 && v4Sorted.isNotEmpty()) {
                    val passed = v4Sorted.filter { it.speedMbps >= minSpd }
                    if (passed.isNotEmpty()) {
                        v4Candidates = passed
                        v4Tail = v4Sorted.filter { it.speedMbps < minSpd }
                    } else {
                        v4Candidates = v4Sorted.take(4)
                        v4Tail = v4Sorted.drop(4)
                    }
                } else {
                    v4Candidates = v4Sorted
                    v4Tail = emptyList()
                }

                val steadyV4 = v4Candidates.take(config.steadyTopN.coerceIn(4, 24))
                val v6Sorted = stage2V6.sortedWith(
                    compareByDescending<FunnelItem> { it.dualPortVerified }
                        .thenByDescending { it.speedMbps }
                        .thenBy { it.avgLatency }
                )
                val steadyV6 = v6Sorted.take(if (config.ipv6FocusMode) 20 else 4)
                val steadyTargets = steadyV4 + steadyV6
                val steadyLabel = if (config.steadyBytes >= 2_000_000) "2MB" else "1MB"

                if (steadyTargets.isNotEmpty()) {
                    val s3Done = AtomicInteger(0)
                    val s3Sem = Semaphore(4)
                    coroutineScope {
                        steadyTargets.map { item ->
                            async {
                                if (shouldStop.get()) return@async
                                s3Sem.withPermit {
                                    if (shouldStop.get()) return@withPermit
                                    val sp2 = EdgeNodeReporter.probeCfSpeedBytes(
                                        factory, item.ip, sizeBytes = config.steadyBytes, timeoutMs = 10_000
                                    )
                                    if (sp2 > 0.0) {
                                        item.speedMbps = sp2
                                    } else {
                                        item.stalledSteady = true
                                    }
                                    val done = s3Done.incrementAndGet()
                                    onProgress(TestProgress(done, steadyTargets.size, item.ip, "第 3b 级：$steadyLabel 稳态复测 ($done/${steadyTargets.size})..."))
                                }
                            }
                        }.awaitAll()
                    }
                }

                val stalledV4 = steadyV4.filter { it.stalledSteady }.onEach { it.speedMbps = 0.0 }
                val nonStalledV4 = steadyV4.filter { !it.stalledSteady }
                val qualifiedV4: List<FunnelItem>
                val droppedSteadyV4: List<FunnelItem>
                if (nonStalledV4.isNotEmpty()) {
                    val sortedNonStalled = nonStalledV4.sortedWith(
                        compareByDescending<FunnelItem> { it.dualPortVerified }
                            .thenByDescending { it.speedMbps }
                            .thenBy { it.avgLatency }
                    )
                    if (minSpd > 0.0) {
                        val passed2 = sortedNonStalled.filter { it.speedMbps >= minSpd }
                        val low2 = sortedNonStalled.filter { it.speedMbps < minSpd }
                        if (passed2.isNotEmpty()) {
                            qualifiedV4 = passed2
                            droppedSteadyV4 = low2 + stalledV4
                        } else {
                            qualifiedV4 = sortedNonStalled.take(4)
                            droppedSteadyV4 = sortedNonStalled.drop(4) + stalledV4
                        }
                    } else {
                        qualifiedV4 = sortedNonStalled
                        droppedSteadyV4 = stalledV4
                    }
                } else {
                    qualifiedV4 = steadyV4
                    droppedSteadyV4 = emptyList()
                }

                val remainingCandidatesV4 = v4Candidates.drop(steadyV4.size)
                val allV4Ordered = qualifiedV4 + remainingCandidatesV4 + droppedSteadyV4 + v4Tail

                val qualifiedV6 = steadyV6.filter { !it.stalledSteady || steadyV6.all { x -> x.stalledSteady } }
                    .sortedWith(compareByDescending<FunnelItem> { it.speedMbps }.thenBy { it.avgLatency })
                val remainingV6 = v6Sorted.filter { it !in qualifiedV6 }
                val allV6Ordered = qualifiedV6 + remainingV6

                finalList.addAll((allV4Ordered + allV6Ordered).map { it.toResult() })
            }
        } finally {
            isRunning.set(false)
            onComplete(finalList)
        }
    }

    private fun sampleV6Ranges(
        ranges: List<IpRangeParser.IpRange>,
        random: Random,
        testedIps: MutableSet<String>,
        targetCount: Int
    ): List<String> {
        val out = mutableListOf<String>()
        var attempts = 0
        val maxAttempts = (targetCount * 20).coerceAtLeast(80)
        while (out.size < targetCount && !shouldStop.get() && attempts < maxAttempts) {
            attempts++
            val ip = IpRangeParser.getRandomIpFromRanges(ranges, random) ?: continue
            if (!EdgeNodeReporter.isBlockedIpOrSlash24(ip) && testedIps.add(ip)) {
                out.add(ip)
            }
        }
        return out
    }

    /**
     * 对手动筛选/勾选的 IP 直接执行 300KB + 稳态 1MB/2MB 带宽复测
     */
    suspend fun testSelectedBandwidth(
        selectedItems: List<SpeedTestResult>,
        steadyBytes: Int = 1_000_000,
        onProgress: (TestProgress) -> Unit,
        onComplete: (List<SpeedTestResult>) -> Unit
    ) {
        if (isRunning.getAndSet(true)) return
        shouldStop.set(false)
        val out = mutableListOf<SpeedTestResult>()
        try {
            withContext(Dispatchers.IO) {
                val factory = EdgeNodeReporter.buildTrustAllSslFactory()
                val sem = Semaphore(4)
                val done = AtomicInteger(0)
                val updated = coroutineScope {
                    selectedItems.map { item ->
                        async {
                            if (shouldStop.get()) return@async item
                            sem.withPermit {
                                val sp1 = EdgeNodeReporter.probeCfSpeedBytes(factory, item.ipAddress, sizeBytes = 300_000, timeoutMs = 5500)
                                val sp2 = if (sp1 > 0.0) EdgeNodeReporter.probeCfSpeedBytes(factory, item.ipAddress, sizeBytes = steadyBytes, timeoutMs = 10_000) else 0.0
                                val finalMbps = if (sp2 > 0.0) sp2 else sp1
                                val curDone = done.incrementAndGet()
                                onProgress(TestProgress(curDone, selectedItems.size, item.ipAddress, "选中 IP 带宽实测 ($curDone/${selectedItems.size})..."))
                                item.copy(downloadSpeed = round((finalMbps / 8.0) * 100.0) / 100.0)
                            }
                        }
                    }.awaitAll()
                }
                out.addAll(updated.sortedByDescending { it.downloadSpeed })
            }
        } finally {
            isRunning.set(false)
            onComplete(out)
        }
    }
}
