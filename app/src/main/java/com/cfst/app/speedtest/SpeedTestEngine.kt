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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Speed test engine.
 */
class SpeedTestEngine {

    /**
     * Test configuration.
     */
    data class TestConfig(
        val testCount: Int = 100,
        val pingCount: Int = 4,
        val pingTimeout: Int = 1000,
        val downloadTest: Boolean = true,
        val downloadDuration: Long = 10000,
        val speedLimit: Double = 0.0,
        val latencyLimit: Double = 0.0,
        val port: Int = 443,
        val pingOnly: Boolean = false,
        val downloadTestCount: Int = 20,
        val pingFirst: Boolean = true,
        val maxConcurrentDownloads: Int = 5,
        val maxConcurrentPings: Int = 8,
        val enableTargetProbe: Boolean = false,
        val targetDomain: String = "",
        val targetWsPath: String = ""
    )

    /**
     * Test progress.
     */
    data class TestProgress(
        val current: Int,
        val total: Int,
        val currentIp: String,
        val status: String
    )

    private val isRunning = AtomicBoolean(false)
    private var shouldStop = AtomicBoolean(false)

    suspend fun startTest(
        ipRanges: List<IpRangeParser.IpRange>,
        config: TestConfig,
        onProgress: (TestProgress) -> Unit,
        onResult: (SpeedTestResult) -> Unit,
        onComplete: (List<SpeedTestResult>) -> Unit
    ) {
        if (isRunning.getAndSet(true)) {
            return
        }

        shouldStop.set(false)
        val results = mutableListOf<SpeedTestResult>()
        val random = Random()
        val testedIps = mutableSetOf<String>()

        var consecutiveFailures = 0
        val maxConsecutiveFailures = 50

        try {
            withContext(Dispatchers.IO) {
                if (config.pingFirst) {
                    val candidateIps = collectCandidateIps(
                        ipRanges = ipRanges,
                        random = random,
                        testedIps = testedIps,
                        targetCount = config.testCount,
                        shouldStop = shouldStop
                    )

                    val pingResults = pingCandidates(
                        candidateIps = candidateIps,
                        config = config,
                        onProgress = onProgress
                    )

                    consecutiveFailures = if (pingResults.isEmpty()) {
                        candidateIps.size.coerceAtMost(maxConsecutiveFailures)
                    } else {
                        0
                    }

                    val qualifiedPingResults = if (config.enableTargetProbe && config.targetDomain.isNotBlank()) {
                        val cleanedDomain = DomainProber.cleanDomain(config.targetDomain)
                        val totalProbes = pingResults.size
                        val probeCompleted = AtomicInteger(0)
                        val isWs = config.targetWsPath.isNotBlank()
                        val probeLabel = if (isWs) "专属通道穿透校验" else "自定义域名连通性校验"

                        if (pingResults.isNotEmpty()) {
                            onProgress(
                                TestProgress(
                                    current = 0,
                                    total = totalProbes,
                                    currentIp = cleanedDomain,
                                    status = "正在执行 $probeLabel (0/$totalProbes)..."
                                )
                            )
                        }
                        val probeSemaphore = Semaphore(config.maxConcurrentPings.coerceAtLeast(1))
                        coroutineScope {
                            pingResults.map { pair ->
                                async {
                                    if (shouldStop.get()) return@async null
                                    probeSemaphore.withPermit {
                                        if (shouldStop.get()) return@withPermit null
                                        val isOk = if (isWs) {
                                            DomainProber.probeWebSocket(pair.first, cleanedDomain, config.targetWsPath)
                                        } else {
                                            DomainProber.probeDomain(pair.first, cleanedDomain)
                                        }
                                        val done = probeCompleted.incrementAndGet()
                                        onProgress(
                                            TestProgress(
                                                current = done,
                                                total = totalProbes,
                                                currentIp = pair.first,
                                                status = "正在执行 $probeLabel ($done/$totalProbes)..."
                                            )
                                        )
                                        if (isOk) pair else null
                                    }
                                }
                            }.awaitAll().filterNotNull()
                        }
                    } else {
                        pingResults
                    }

                    if (config.pingOnly) {
                        val pingOnlyResults = coroutineScope {
                            qualifiedPingResults.map { (ip, pingResult) ->
                                async {
                                    val regionCode = CloudflareTrace.getRegionCode(ip)
                                    SpeedTestResult(
                                        ipAddress = ip,
                                        packetsSent = pingResult.sent,
                                        packetsReceived = pingResult.received,
                                        packetLoss = pingResult.packetLoss,
                                        avgLatency = pingResult.avgLatency,
                                        downloadSpeed = 0.0,
                                        regionCode = regionCode
                                    )
                                }
                            }.awaitAll()
                        }
                        pingOnlyResults.forEach { result ->
                            results.add(result)
                            onResult(result)
                        }
                        return@withContext
                    }

                    val sortedPingResults = qualifiedPingResults
                        .sortedBy { it.second.avgLatency }
                        .take(config.downloadTestCount)

                    val totalDownloads = sortedPingResults.size
                    val downloadSemaphore = Semaphore(config.maxConcurrentDownloads.coerceAtLeast(1))
                    val completedDownloads = AtomicInteger(0)

                    if (totalDownloads > 0) {
                        onProgress(
                            TestProgress(
                                current = totalDownloads,
                                total = totalDownloads,
                                currentIp = sortedPingResults.first().first,
                                status = "正在下载测速..."
                            )
                        )
                    }

                    val downloadTasks = sortedPingResults.map { (ip, pingResult) ->
                        async {
                            if (shouldStop.get()) return@async null

                            val regionCodeDeferred = async(Dispatchers.IO) {
                                CloudflareTrace.getRegionCode(ip)
                            }

                            downloadSemaphore.withPermit {
                                if (shouldStop.get()) return@withPermit null

                                try {
                                    val downloadSpeed = if (config.downloadTest) {
                                        DownloadTest.testDownloadSpeed(
                                            ip = ip,
                                            testDurationMs = config.downloadDuration
                                        )
                                    } else {
                                        0.0
                                    }

                                    if (config.speedLimit > 0 && downloadSpeed < config.speedLimit) {
                                        return@withPermit null
                                    }

                                    val regionCode = regionCodeDeferred.await()

                                    SpeedTestResult(
                                        ipAddress = ip,
                                        packetsSent = pingResult.sent,
                                        packetsReceived = pingResult.received,
                                        packetLoss = pingResult.packetLoss,
                                        avgLatency = pingResult.avgLatency,
                                        downloadSpeed = downloadSpeed,
                                        regionCode = regionCode
                                    )
                                } finally {
                                    val finished = completedDownloads.incrementAndGet()
                                    val remaining = (totalDownloads - finished).coerceAtLeast(1)
                                    onProgress(
                                        TestProgress(
                                            current = remaining,
                                            total = totalDownloads,
                                            currentIp = ip,
                                            status = "正在下载测速..."
                                        )
                                    )
                                }
                            }
                        }
                    }

                    val downloadResults = downloadTasks.awaitAll()
                    downloadResults.filterNotNull().forEach { result ->
                        results.add(result)
                        onResult(result)
                    }
                } else {
                    for (i in 0 until config.testCount) {
                        if (shouldStop.get()) break
                        if (consecutiveFailures >= maxConsecutiveFailures) break

                        var ip: String? = null
                        var attempts = 0
                        while (ip == null || testedIps.contains(ip)) {
                            ip = IpRangeParser.getRandomIpFromRanges(ipRanges, random)
                            attempts++
                            if (attempts > 100) break
                        }

                        if (ip == null || testedIps.contains(ip)) continue
                        testedIps.add(ip)

                        onProgress(
                            TestProgress(
                                current = i + 1,
                                total = config.testCount,
                                currentIp = ip,
                                status = "正在测试..."
                            )
                        )

                        val pingResult = TcpPingTest.ping(
                            ip = ip,
                            port = config.port,
                            count = config.pingCount,
                            timeoutMs = config.pingTimeout
                        )

                        if (pingResult.received == 0) {
                            consecutiveFailures++
                            continue
                        }

                        consecutiveFailures = 0

                        if (config.latencyLimit > 0 && pingResult.avgLatency > config.latencyLimit) {
                            continue
                        }

                        var downloadSpeed = 0.0
                        if (config.downloadTest && !shouldStop.get()) {
                            downloadSpeed = DownloadTest.testDownloadSpeed(
                                ip = ip,
                                testDurationMs = config.downloadDuration
                            )
                        }

                        if (config.speedLimit > 0 && downloadSpeed < config.speedLimit) {
                            continue
                        }

                        val regionCode = CloudflareTrace.getRegionCode(ip)
                        val result = SpeedTestResult(
                            ipAddress = ip,
                            packetsSent = pingResult.sent,
                            packetsReceived = pingResult.received,
                            packetLoss = pingResult.packetLoss,
                            avgLatency = pingResult.avgLatency,
                            downloadSpeed = downloadSpeed,
                            regionCode = regionCode
                        )

                        results.add(result)
                        onResult(result)
                    }
                }

                if (consecutiveFailures >= maxConsecutiveFailures) {
                    throw java.io.IOException(
                        "网络不可达：连续 $consecutiveFailures 次 Ping 测试失败，可能是 IPv6 网络未启用或不支持"
                    )
                }
            }
        } finally {
            isRunning.set(false)
            val sortedResults = results.sorted()
            onComplete(sortedResults)
        }
    }

    fun stopTest() {
        shouldStop.set(true)
    }

    fun isRunning(): Boolean = isRunning.get()

    private fun collectCandidateIps(
        ipRanges: List<IpRangeParser.IpRange>,
        random: Random,
        testedIps: MutableSet<String>,
        targetCount: Int,
        shouldStop: AtomicBoolean
    ): List<String> {
        val v4Ranges = ipRanges.filter { !it.isIpv6 }
        val v6Ranges = ipRanges.filter { it.isIpv6 }

        if (v4Ranges.isNotEmpty() && v6Ranges.isNotEmpty()) {
            val v6Target = (targetCount / 5).coerceIn(4, 20)
            val v4Target = (targetCount - v6Target).coerceAtLeast(1)
            val v4List = sampleFromRanges(v4Ranges, random, testedIps, v4Target, shouldStop)
            val v6List = sampleFromRanges(v6Ranges, random, testedIps, v6Target, shouldStop)
            return v4List + v6List
        }
        return sampleFromRanges(ipRanges, random, testedIps, targetCount, shouldStop)
    }

    private fun sampleFromRanges(
        ranges: List<IpRangeParser.IpRange>,
        random: Random,
        testedIps: MutableSet<String>,
        targetCount: Int,
        shouldStop: AtomicBoolean
    ): List<String> {
        val candidateIps = mutableListOf<String>()
        var duplicateAttempts = 0
        val maxDuplicateAttempts = (targetCount * 20).coerceAtLeast(100)

        while (
            candidateIps.size < targetCount &&
            !shouldStop.get() &&
            duplicateAttempts < maxDuplicateAttempts
        ) {
            val ip = IpRangeParser.getRandomIpFromRanges(ranges, random)
            if (ip == null) {
                duplicateAttempts++
                continue
            }

            if (EdgeNodeReporter.isBlockedIpOrSlash24(ip) || !testedIps.add(ip)) {
                duplicateAttempts++
                continue
            }

            candidateIps.add(ip)
        }

        return candidateIps
    }

    private suspend fun pingCandidates(
        candidateIps: List<String>,
        config: TestConfig,
        onProgress: (TestProgress) -> Unit
    ): List<Pair<String, TcpPingTest.PingResult>> {
        if (candidateIps.isEmpty()) {
            return emptyList()
        }

        val pingSemaphore = Semaphore(config.maxConcurrentPings.coerceAtLeast(1))
        val startedPings = AtomicInteger(0)

        return coroutineScope {
            candidateIps.map { ip ->
                async {
                    if (shouldStop.get()) return@async null

                    pingSemaphore.withPermit {
                        if (shouldStop.get()) return@withPermit null

                        val started = startedPings.incrementAndGet()
                        onProgress(
                            TestProgress(
                                current = started,
                                total = candidateIps.size,
                                currentIp = ip,
                                status = "正在 Ping 测试..."
                            )
                        )

        val pingResult = TcpPingTest.ping(
                            ip = ip,
                            port = config.port,
                            count = config.pingCount,
                            timeoutMs = config.pingTimeout
                        )

                        if (pingResult.received == 0) {
                            return@withPermit null
                        }

                        if (config.latencyLimit > 0 && pingResult.avgLatency > config.latencyLimit) {
                            return@withPermit null
                        }

                        ip to pingResult
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    data class FunnelConfig(
        val targetCount: Int = 100,
        val pingCount: Int = 2,
        val pingTimeout: Int = 1000,
        val maxConcurrentPings: Int = 12,
        val maxConcurrentDownloads: Int = 6,
        val minSpeedMbps: Double = 1.0,
        val enableHotChase: Boolean = false,
        val steadyBytes: Int = 1_000_000,
        val steadyTopN: Int = 14,
        val stage1Only: Boolean = false
    )

    private data class FunnelItem(
        val ip: String,
        val sent: Int,
        val received: Int,
        val packetLoss: Double,
        val avgLatency: Double,
        var regionCode: String = "",
        var speedMbps: Double = 0.0,
        var stalledSteady: Boolean = false
    ) {
        fun toResult(): SpeedTestResult = SpeedTestResult(
            ipAddress = ip,
            packetsSent = sent,
            packetsReceived = received,
            packetLoss = packetLoss,
            avgLatency = avgLatency,
            downloadSpeed = kotlin.math.round((speedMbps / 8.0) * 100.0) / 100.0,
            regionCode = regionCode.ifEmpty { "CF" }
        )
    }

    /**
     * 四级漏斗测速引擎：
     * Stage 1: 全量候选 TCP Ping（不按 RTT 截断）+ Colo 探测
     * Stage 2: 全量存活 IP 300KB 轻量带宽摸底（含 IPv6）
     * Stage 3a: Wi-Fi 条件下对 >=4M 活矿脉 /24 当场抽样追矿
     * Stage 3b: Top 优胜 1MB/2MB 稳态复测 + 门槛二次淘汰
     */
    suspend fun startFunnelTest(
        seedIps: List<String>,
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
                val testedIps = LinkedHashSet<String>()
                val candidateIps = mutableListOf<String>()

                for (s in seedIps) {
                    val clean = s.trim()
                    if (clean.isNotEmpty() && !EdgeNodeReporter.isBlockedIpOrSlash24(clean) && testedIps.add(clean)) {
                        candidateIps.add(clean)
                    }
                }
                val remain = (config.targetCount - candidateIps.size).coerceAtLeast(0)
                if (remain > 0 && ipRanges.isNotEmpty()) {
                    candidateIps.addAll(
                        collectCandidateIps(
                            ipRanges = ipRanges,
                            random = random,
                            testedIps = testedIps,
                            targetCount = remain,
                            shouldStop = shouldStop
                        )
                    )
                }

                if (candidateIps.isEmpty()) return@withContext

                // Stage 1: TCP Ping + Colo 探测（不按 RTT 截断）
                onProgress(TestProgress(0, candidateIps.size, "", "第 1 级：存活性与延迟探测 (0/${candidateIps.size})..."))
                val pingSem = Semaphore(config.maxConcurrentPings.coerceAtLeast(1))
                val pingDone = AtomicInteger(0)
                val alivePairs = coroutineScope {
                    candidateIps.map { ip ->
                        async {
                            if (shouldStop.get()) return@async null
                            pingSem.withPermit {
                                if (shouldStop.get()) return@withPermit null
                                val pr = TcpPingTest.ping(ip = ip, port = 443, count = config.pingCount, timeoutMs = config.pingTimeout)
                                val done = pingDone.incrementAndGet()
                                onProgress(TestProgress(done, candidateIps.size, ip, "第 1 级：存活性探测 ($done/${candidateIps.size})..."))
                                if (pr.received > 0) ip to pr else null
                            }
                        }
                    }.awaitAll().filterNotNull()
                }

                if (alivePairs.isEmpty() || shouldStop.get()) return@withContext

                // 并发探测 Colo（不按 RTT 截断）
                val coloSem = Semaphore(12)
                val coloDone = AtomicInteger(0)
                val aliveItems = coroutineScope {
                    alivePairs.map { (ip, pr) ->
                        async {
                            if (shouldStop.get()) return@async null
                            coloSem.withPermit {
                                val colo = CloudflareTrace.getRegionCode(ip)
                                val done = coloDone.incrementAndGet()
                                onProgress(TestProgress(done, alivePairs.size, ip, "第 1 级：节点地区识别 ($done/${alivePairs.size})..."))
                                FunnelItem(
                                    ip = ip,
                                    sent = pr.sent,
                                    received = pr.received,
                                    packetLoss = pr.packetLoss,
                                    avgLatency = pr.avgLatency,
                                    regionCode = colo
                                )
                            }
                        }
                    }.awaitAll().filterNotNull().sortedBy { it.avgLatency }.toMutableList()
                }

                onSnapshot(aliveItems.map { it.toResult() })
                if (config.stage1Only || shouldStop.get()) {
                    finalList.addAll(aliveItems.map { it.toResult() })
                    return@withContext
                }

                // Stage 2: 全量 300KB 轻量带宽摸底
                val factory = EdgeNodeReporter.buildTrustAllSslFactory()
                val v4Items = aliveItems.filter { !it.ip.contains(":") }.toMutableList()
                val v6Items = aliveItems.filter { it.ip.contains(":") }.toMutableList()
                val stage2Targets = v4Items + v6Items
                val dlSem = Semaphore(config.maxConcurrentDownloads.coerceAtLeast(1))
                val s2Done = AtomicInteger(0)

                coroutineScope {
                    stage2Targets.map { item ->
                        async {
                            if (shouldStop.get()) return@async
                            dlSem.withPermit {
                                if (shouldStop.get()) return@withPermit
                                item.speedMbps = EdgeNodeReporter.probeCfSpeedBytes(factory, item.ip, sizeBytes = 300_000, timeoutMs = 5500)
                                val done = s2Done.incrementAndGet()
                                onProgress(TestProgress(done, stage2Targets.size, item.ip, "第 2 级：300KB 摸底 ($done/${stage2Targets.size})..."))
                            }
                        }
                    }.awaitAll()
                }

                onSnapshot((v4Items + v6Items).sortedByDescending { it.speedMbps }.map { it.toResult() })
                if (shouldStop.get()) {
                    finalList.addAll((v4Items + v6Items).sortedByDescending { it.speedMbps }.map { it.toResult() })
                    return@withContext
                }

                // Stage 3a: Wi-Fi 模式下对 >= 4.0 Mbps 活矿脉 /24 当场追矿
                if (config.enableHotChase && v4Items.isNotEmpty()) {
                    val hotSeeds = v4Items.filter { it.speedMbps >= 4.0 }.sortedByDescending { it.speedMbps }
                    val hotPrefixes = hotSeeds
                        .map { EdgeNodeReporter.ipToSlash24Prefix(it.ip) }
                        .filter { it.isNotEmpty() && !EdgeNodeReporter.isBlockedSlash24Prefix(it) }
                        .distinct()
                        .take(3)
                    if (hotPrefixes.isNotEmpty()) {
                        val chaseCidrs = IpRangeParser.parseIpFile(hotPrefixes.joinToString("\n") { "$it.0/24" })
                        val chaseIps = sampleFromRanges(chaseCidrs, random, testedIps, (hotPrefixes.size * 4).coerceAtMost(12), shouldStop)
                        if (chaseIps.isNotEmpty()) {
                            onProgress(TestProgress(0, chaseIps.size, "", "第 3a 级：活矿脉 /24 追矿 (${chaseIps.size} 个)..."))
                            val chaseAlive = coroutineScope {
                                chaseIps.map { cip ->
                                    async {
                                        if (shouldStop.get()) return@async null
                                        val pingPair = pingSem.withPermit {
                                            if (shouldStop.get()) return@withPermit null
                                            val pr = TcpPingTest.ping(ip = cip, port = 443, count = 2, timeoutMs = config.pingTimeout)
                                            if (pr.received > 0) pr else null
                                        } ?: return@async null
                                        dlSem.withPermit {
                                            if (shouldStop.get()) return@withPermit null
                                            val colo = CloudflareTrace.getRegionCode(cip)
                                            val spd = EdgeNodeReporter.probeCfSpeedBytes(factory, cip, sizeBytes = 300_000, timeoutMs = 5500)
                                            FunnelItem(cip, pingPair.sent, pingPair.received, pingPair.packetLoss, pingPair.avgLatency, colo, spd)
                                        }
                                    }
                                }.awaitAll().filterNotNull()
                            }
                            v4Items.addAll(chaseAlive)
                        }
                    }
                }

                if (shouldStop.get()) {
                    finalList.addAll((v4Items + v6Items).sortedByDescending { it.speedMbps }.map { it.toResult() })
                    return@withContext
                }

                // Stage 3b: 按门槛初筛 + Top 稳态 1MB/2MB 复测 + 门槛二次淘汰（同时保留全量已测候选供地区筛选与补测）
                val v4Sorted = v4Items.sortedWith(compareByDescending<FunnelItem> { it.speedMbps }.thenBy { it.avgLatency })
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
                val v6Sorted = v6Items.sortedWith(compareByDescending<FunnelItem> { it.speedMbps }.thenBy { it.avgLatency })
                val steadyV6 = v6Sorted.take(4)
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
                                    val sp2 = EdgeNodeReporter.probeCfSpeedBytes(factory, item.ip, sizeBytes = config.steadyBytes, timeoutMs = 10_000)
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

                // 二次淘汰：断流降权并置后，低于 minSpeedMbps 的淘汰项与 v4Tail 一并保留在列表尾部（全灭时保底留前 4 个）
                val stalledV4 = steadyV4.filter { it.stalledSteady }.onEach { it.speedMbps = 0.0 }
                val nonStalledV4 = steadyV4.filter { !it.stalledSteady }
                val qualifiedV4: List<FunnelItem>
                val droppedSteadyV4: List<FunnelItem>
                if (nonStalledV4.isNotEmpty()) {
                    val sortedNonStalled = nonStalledV4.sortedWith(compareByDescending<FunnelItem> { it.speedMbps }.thenBy { it.avgLatency })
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

    /**
     * 对手动筛选/勾选的 IP 直接执行 300KB + 稳态 1MB 带宽复测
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
                                item.copy(downloadSpeed = kotlin.math.round((finalMbps / 8.0) * 100.0) / 100.0)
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
