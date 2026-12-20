package com.cfst.app

import com.cfst.app.edgenode.EdgeNodeReporter
import com.cfst.app.model.SpeedTestResult
import com.cfst.app.speedtest.CloudflareTrace
import com.cfst.app.utils.IpRangeParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Random

class PhaseBAlignmentTest {

    @Before
    fun resetCaches() {
        EdgeNodeReporter.updateBlockedCache(emptyList(), emptyList())
        EdgeNodeReporter.updatePublicExcludedCache(emptyList())
    }

    @Test
    fun testSlash20SplittingAndStratifiedSamplingExcludesHotAndBlockedSlash24() {
        // 104.16.0.0/16 应切成 16 个 /20 块，173.245.48.0/20 保持 1 个 /20 块
        val ranges = IpRangeParser.parseIpFile("104.16.0.0/16\n173.245.48.0/20")
        val blocks = IpRangeParser.splitV4RangesToSlash20(ranges)
        assertEquals(17, blocks.size)

        // 将 173.245.48.x 和 104.16.0.x 纳入补集硬排除
        EdgeNodeReporter.updateBlockedCache(listOf("104.16.0.5"), emptyList())
        EdgeNodeReporter.updatePublicExcludedCache(listOf("173.245.48.10", "104.16.1.20"))
        val excluded = EdgeNodeReporter.getColdExcludedSlash24Prefixes()
        assertTrue("104.16.0" in excluded)
        assertTrue("173.245.48" in excluded)
        assertTrue("104.16.1" in excluded)

        val sampled = IpRangeParser.sampleStratifiedSlash20(
            ranges = ranges,
            count = 50,
            existingSet = LinkedHashSet(),
            blockedSlash24 = excluded,
            random = Random(42L)
        )
        assertEquals(50, sampled.size)
        // 确认没有任何抽样落入排除的 /24
        assertTrue(sampled.none { IpRangeParser.ipToSlash24Prefix(it) in excluded })
        // 验证分层效果：不应全部集中在一个 /20，应覆盖多个 /20 前缀
        val distinctSecondOctetOrBlock = sampled.map {
            val p = it.split(".")
            "${p[0]}.${p[1]}.${p[2].toInt() / 16}"
        }.toSet()
        assertTrue("Expected stratified coverage across >= 10 /20 blocks, got ${distinctSecondOctetOrBlock.size}", distinctSecondOctetOrBlock.size >= 10)
    }

    @Test
    fun testWinnerSlash24SingleRoundNeighborSamplingRespectsExclusions() {
        val excluded = setOf("104.18.99")
        val existing = linkedSetOf("141.101.123.5")
        val neighbors = IpRangeParser.sampleNeighborIpsInSlash24(
            seedIps = listOf("104.18.99.10", "141.101.123.5", "172.67.162.8"),
            perNetCount = 5,
            maxNets = 3,
            existingSet = existing,
            blockedSlash24 = excluded,
            random = Random(7L)
        )
        assertEquals(10, neighbors.size)
        assertTrue(neighbors.none { it.startsWith("104.18.99.") })
        assertTrue(neighbors.none { it == "141.101.123.5" })
        assertTrue(neighbors.count { it.startsWith("141.101.123.") } == 5)
        assertTrue(neighbors.count { it.startsWith("172.67.162.") } == 5)
    }

    @Test
    fun testColoBucketedCandidatesSuppressesSinAndBalancesRegions() {
        val candidates = mutableListOf<EdgeNodeReporter.ColoCandidate>()
        // 注入 15 个低延迟 SIN 节点
        for (i in 1..15) {
            candidates.add(EdgeNodeReporter.ColoCandidate("104.18.$i.1", 45.0 + i, "SIN", "US"))
        }
        // 注入 SJC / FRA / NRT 各 4 个节点（均分不同 /24）
        for (i in 1..4) {
            candidates.add(EdgeNodeReporter.ColoCandidate("141.101.${10 + i}.5", 130.0 + i, "SJC", "US"))
            candidates.add(EdgeNodeReporter.ColoCandidate("172.67.${20 + i}.8", 160.0 + i, "FRA", "DE"))
            candidates.add(EdgeNodeReporter.ColoCandidate("172.66.${30 + i}.9", 95.0 + i, "NRT", "US"))
        }

        val picked = EdgeNodeReporter.selectColoBucketedCandidates(
            items = candidates,
            maxTotal = 15,
            sinCap = 3,
            maxPerSlash24 = 2
        )
        assertEquals(15, picked.size)
        val sinCount = picked.count { it.colo == "SIN" }
        assertTrue("SIN should be capped <= 3, got $sinCount", sinCount <= 3)
        assertTrue(picked.any { it.colo == "FRA" })
        assertTrue(picked.any { it.colo == "SJC" })
        assertTrue(picked.any { it.colo == "NRT" })
    }

    @Test
    fun testSmartFilterEnforcesSpeedLatencySlash24CapAndExcludeSin() {
        val list = listOf(
            SpeedTestResult("104.18.10.1", 2, 2, 0.0, 90.0, 2.0, "SIN", dualPortVerified = true),   // 16 Mbps SIN (应排除)
            SpeedTestResult("141.101.123.1", 2, 2, 0.0, 150.0, 1.0, "LAX", dualPortVerified = true), // 8 Mbps
            SpeedTestResult("141.101.123.2", 2, 2, 0.0, 155.0, 0.9, "LAX", dualPortVerified = true), // 7.2 Mbps
            SpeedTestResult("141.101.123.3", 2, 2, 0.0, 160.0, 0.8, "LAX", dualPortVerified = true), // 6.4 Mbps (同 /24 第3个应被截断)
            SpeedTestResult("172.67.20.1", 2, 2, 0.0, 200.0, 0.5, "FRA", dualPortVerified = true),   // 4.0 Mbps
            SpeedTestResult("172.67.21.1", 2, 2, 0.0, 3000.0, 0.7, "AMS", dualPortVerified = true),  // 5.6 Mbps 但延迟 > 2500ms
            SpeedTestResult("172.67.22.1", 2, 2, 0.0, 140.0, 0.1, "SJC", dualPortVerified = true)    // 0.8 Mbps 低于 2.0M
        )
        val sel = EdgeNodeReporter.selectBySmartFilter(
            results = list,
            minMbps = 2.0,
            maxLatencyMs = 2500,
            maxPerSlash24 = 2,
            excludeSin = true
        )
        val ips = sel.selected.map { it.ipAddress }
        assertEquals(listOf("141.101.123.1", "141.101.123.2", "172.67.20.1"), ips)
        assertEquals(1, sel.deCount)
        assertEquals(2, sel.usCount)
        assertEquals(2, sel.subnetCount)
        assertEquals(1, sel.skippedSin)
        assertEquals(1, sel.skippedSlash24)
        assertEquals(1, sel.skippedLatency)
        assertEquals(1, sel.skippedSpeed)
    }

    @Test
    fun testReportBatchSplittingAndEdgeOnlyBoundaryAndIpv6Exemption() {
        val v4 = (1..25).map { idx ->
            EdgeNodeReporter.DualPortOutcome(
                ip = "172.67.$idx.10",
                ok = true,
                rtt443 = 140.0,
                rtt8443 = 150.0,
                region = "DE",
                colo = "FRA",
                speedMbps = 6.0
            )
        }
        val v6 = (1..12).map { idx ->
            EdgeNodeReporter.DualPortOutcome(
                ip = "2606:4700:3030::$idx",
                ok = true,
                rtt443 = 170.0,
                rtt8443 = 180.0,
                region = "DE",
                colo = "FRA",
                speedMbps = 5.0
            )
        }
        val batches = EdgeNodeReporter.splitIntoReportBatches(v4, v6)
        assertEquals(2, batches.size)
        assertEquals(20, batches[0].first.size)
        assertEquals(10, batches[0].second.size)
        assertEquals(5, batches[1].first.size)
        assertEquals(2, batches[1].second.size)

        // 验证 payload 严守 edge_only 边界，绝不伪造 e2e_verified
        val cfg = EdgeNodeReporter.Config(device = "mobile", ipv4OnlySaveData = false)
        val payload = EdgeNodeReporter.buildReportPayload(
            cfg = cfg,
            network = "5g_cellular",
            isp = "CT",
            v4Chunk = batches[0].first,
            v6Chunk = batches[0].second,
            failedChunk = listOf(
                EdgeNodeReporter.DualPortOutcome("104.18.1.9", false, reason = "timeout"),
                EdgeNodeReporter.DualPortOutcome("162.159.60.59", false, reason = "cf_1034")
            ),
            totalAttempted = 30,
            hasPublicV6 = true
        )
        assertEquals("mobile", payload.getString("device"))
        assertTrue(payload.getBoolean("has_v6"))
        val arr4 = payload.getJSONArray("ipv4")
        assertEquals(20, arr4.length())
        for (i in 0 until arr4.length()) {
            val item = arr4.getJSONObject(i)
            assertFalse("App A must never forge e2e_verified on IPv4", item.has("e2e_verified"))
        }
        val arr6 = payload.getJSONArray("ipv6")
        assertEquals(10, arr6.length())
    }

    @Test
    fun testTraceColoAndGomobileNoOpVerifier() = runBlocking {
        assertEquals("FRA", CloudflareTrace.parseColoFromTrace("colo=FRA\nloc=CN"))
        assertEquals("SJC", CloudflareTrace.parseColoFromTrace("cf-ray: 8abc-SJC"))
        assertEquals("DE", CloudflareTrace.coloToRegion("AMS"))
        assertEquals("US", CloudflareTrace.coloToRegion("LAX"))

        val ver = EdgeNodeReporter.EdgeOnlyNoOpVerifier.verifyViaLocalProxy("172.67.1.1", "DE")
        assertFalse(ver.verified)
        assertTrue(ver.note.contains("edge_only"))
    }

    @Test
    fun testXrayConfigAndTrueE2eVsEdgeOnlyBoundary() {
        val rawCfg = com.cfst.app.edgenode.XrayE2eVerifier.buildXrayClientConfigJson(
            socksPort = 17921,
            targetIp = "[2606:4700:3030::1]",
            sniDomain = "de.example.com",
            wsPath = "/ws-sample",
            proxyUuid = "00000000-0000-4000-8000-000000000001"
        )
        val obj = org.json.JSONObject(rawCfg)
        val outbound = obj.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("vless", outbound.getString("protocol"))
        val vnext = outbound.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0)
        assertEquals("2606:4700:3030::1", vnext.getString("address"))
        assertEquals(443, vnext.getInt("port"))
        val stream = outbound.getJSONObject("streamSettings")
        assertEquals("ws", stream.getString("network"))
        val tls = stream.getJSONObject("tlsSettings")
        assertEquals("chrome", tls.getString("fingerprint"))
        assertTrue(tls.getString("echConfigList").contains("cloudflare-ech.com"))

        // True E2E verified item reports e2e_verified=true + e2e_mbps + e2e_ttfb, while unverified stays edge_only
        val mixedV4 = listOf(
            EdgeNodeReporter.DualPortOutcome(
                ip = "104.18.1.50",
                ok = true,
                rtt443 = 130.0,
                rtt8443 = 140.0,
                region = "DE",
                colo = "FRA",
                speedMbps = 6.2,
                e2eVerified = true,
                e2eMbps = 6.2,
                e2eTtfbMs = 1280.0
            ),
            EdgeNodeReporter.DualPortOutcome(
                ip = "104.18.2.50",
                ok = true,
                rtt443 = 150.0,
                rtt8443 = 160.0,
                region = "US",
                colo = "LAX",
                speedMbps = 15.0,
                e2eVerified = false
            )
        )
        val payload = EdgeNodeReporter.buildReportPayload(
            cfg = EdgeNodeReporter.Config(device = "mobile"),
            network = "5g_cellular",
            isp = "CT",
            v4Chunk = mixedV4,
            v6Chunk = emptyList(),
            failedChunk = emptyList(),
            totalAttempted = 2,
            hasPublicV6 = true
        )
        val arr = payload.getJSONArray("ipv4")
        assertEquals(2, arr.length())
        assertTrue(arr.getJSONObject(0).getBoolean("e2e_verified"))
        assertEquals(6.2, arr.getJSONObject(0).getDouble("e2e_mbps"), 0.01)
        assertEquals(1280.0, arr.getJSONObject(0).getDouble("e2e_ttfb"), 0.1)
        assertFalse("edge_only entry must NOT report e2e_verified", arr.getJSONObject(1).has("e2e_verified"))
    }

    @Test
    fun `autoE2e defaults to true, exports in JSON, and caps preselected queue at 20`() {
        val defaultCfg = EdgeNodeReporter.Config()
        assertTrue("autoE2e should default to true", defaultCfg.autoE2e)

        val exported = EdgeNodeReporter.exportConfigToJson(defaultCfg.copy(autoE2e = false))
        assertTrue(exported.contains("\"auto_e2e\": false"))

        val manyResults = (1..25).map { idx ->
            SpeedTestResult(
                ipAddress = "104.22.$idx.10",
                packetsSent = 3,
                packetsReceived = 3,
                packetLoss = 0.0,
                avgLatency = 180.0 + idx,
                downloadSpeed = 1.2, // 9.6 Mbps
                regionCode = if (idx % 2 == 0) "FRA" else "LAX",
                dualPortVerified = true
            )
        }
        val smartSel = EdgeNodeReporter.selectBySmartFilter(
            results = manyResults,
            minMbps = 2.0,
            maxLatencyMs = 2500,
            maxPerSlash24 = 2,
            excludeSin = true
        )
        assertEquals(25, smartSel.selected.size)

        val targets = EdgeNodeReporter.selectAutoE2eTargets(smartSel)
        assertEquals(EdgeNodeReporter.AUTO_E2E_MAX_COUNT, targets.size)
        assertEquals("104.22.1.10", targets.first().ipAddress)

        val emptyTargets = EdgeNodeReporter.selectAutoE2eTargets(
            EdgeNodeReporter.SmartFilterSelection(emptyList(), 0, 0, 0)
        )
        assertTrue(emptyTargets.isEmpty())
    }

    @Test
    fun `findHttpBodyOffset skips HTTP headers accurately`() {
        val raw = "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello".toByteArray(Charsets.US_ASCII)
        val offset = EdgeNodeReporter.findHttpBodyOffset(raw, raw.size)
        assertEquals("hello", String(raw, offset, raw.size - offset, Charsets.US_ASCII))

        val partial = "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n".toByteArray(Charsets.US_ASCII)
        assertEquals(-1, EdgeNodeReporter.findHttpBodyOffset(partial, partial.size))
    }
}
