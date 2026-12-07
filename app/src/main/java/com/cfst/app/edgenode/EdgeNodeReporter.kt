package com.cfst.app.edgenode

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import com.cfst.app.model.SpeedTestResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.math.max
import kotlin.math.round

object EdgeNodeReporter {
    private const val PREFS_NAME = "edgenode_prefs"
    private const val KEY_REPORT_BASE = "report_base"
    private const val KEY_AUTH_KEY = "auth_key"
    private const val KEY_DEVICE = "device"
    private const val KEY_AUTO_UPLOAD = "auto_upload"
    private const val KEY_MAX_UPLOAD_V4 = "max_upload_v4"
    private const val KEY_MAX_UPLOAD_V6 = "max_upload_v6"
    private const val KEY_MIN_SPEED_MBPS = "min_speed_mbps"

    const val DEFAULT_REPORT_BASE = ""
    const val DEFAULT_AUTH_KEY = ""
    private const val KEY_DE_DOMAIN = "de_domain"
    private const val KEY_US_DOMAIN = "us_domain"
    private const val KEY_WS_PATH = "ws_path"
    private const val KEY_XH_PATH = "xh_path"
    private const val DEFAULT_WS = "/ws"
    private const val DEFAULT_XH = "/xhttp"

    private val DE_COLOS = setOf("FRA", "AMS", "LHR", "CDG", "MAD", "MXP", "ZRH", "WAW", "ARN", "VIE")

    @Volatile
    private var cachedBlockedIps: Set<String> = emptySet()

    @Volatile
    private var cachedBlockedSlash24Prefixes: Set<String> = emptySet()

    fun ipToSlash24Prefix(ip: String): String {
        if (ip.isBlank() || ip.contains(":")) return ""
        val parts = ip.trim().split(".")
        return if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}" else ""
    }

    fun updateBlockedCache(blockedIps: Collection<String>, blockedSlash24: Collection<String>) {
        val ipSet = blockedIps.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val pSet = LinkedHashSet<String>()
        blockedSlash24.forEach { raw ->
            val clean = raw.trim().substringBefore("/")
            val parts = clean.split(".")
            if (parts.size >= 3) pSet.add("${parts[0]}.${parts[1]}.${parts[2]}")
        }
        ipSet.forEach { bip ->
            val p = ipToSlash24Prefix(bip)
            if (p.isNotEmpty()) pSet.add(p)
        }
        cachedBlockedIps = ipSet
        cachedBlockedSlash24Prefixes = pSet
    }

    fun isBlockedIpOrSlash24(ip: String): Boolean {
        if (ip in cachedBlockedIps) return true
        val prefix = ipToSlash24Prefix(ip)
        return prefix.isNotEmpty() && prefix in cachedBlockedSlash24Prefixes
    }

    data class Config(
        val reportBase: String = DEFAULT_REPORT_BASE,
        val authKey: String = DEFAULT_AUTH_KEY,
        val deDomain: String = "",
        val usDomain: String = "",
        val wsPath: String = DEFAULT_WS,
        val xhPath: String = DEFAULT_XH,
        val device: String = "mobile",
        val autoUpload: Boolean = true,
        val maxUploadV4: Int = 10,
        val maxUploadV6: Int = 5,
        val minSpeedMbps: Double = 1.0
    )

    data class DualPortOutcome(
        val ip: String,
        val ok: Boolean,
        val rtt443: Double = -1.0,
        val rtt8443: Double = -1.0,
        val region: String = "DE",
        val colo: String = "",
        val reason: String = "ok",
        var speedMbps: Double = 0.0
    ) {
        val avgRtt: Double get() = if (rtt443 > 0 && rtt8443 > 0) (rtt443 + rtt8443) / 2.0 else 99999.0
    }

    fun loadConfig(context: Context): Config {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return Config(
            reportBase = normalizeBaseUrl(prefs.getString(KEY_REPORT_BASE, DEFAULT_REPORT_BASE)),
            authKey = prefs.getString(KEY_AUTH_KEY, DEFAULT_AUTH_KEY)?.trim().orEmpty(),
            deDomain = prefs.getString(KEY_DE_DOMAIN, "")?.trim().orEmpty(),
            usDomain = prefs.getString(KEY_US_DOMAIN, "")?.trim().orEmpty(),
            wsPath = prefs.getString(KEY_WS_PATH, DEFAULT_WS)?.trim()?.ifEmpty { DEFAULT_WS } ?: DEFAULT_WS,
            xhPath = prefs.getString(KEY_XH_PATH, DEFAULT_XH)?.trim()?.ifEmpty { DEFAULT_XH } ?: DEFAULT_XH,
            device = prefs.getString(KEY_DEVICE, "mobile")?.let { if (it == "tablet") "tablet" else "mobile" } ?: "mobile",
            autoUpload = prefs.getBoolean(KEY_AUTO_UPLOAD, true),
            maxUploadV4 = prefs.getInt(KEY_MAX_UPLOAD_V4, 10).coerceIn(1, 30),
            maxUploadV6 = prefs.getInt(KEY_MAX_UPLOAD_V6, 5).coerceIn(0, 15),
            minSpeedMbps = prefs.getFloat(KEY_MIN_SPEED_MBPS, 1.0f).toDouble().coerceAtLeast(0.0)
        )
    }

    fun saveConfig(context: Context, cfg: Config) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_REPORT_BASE, normalizeBaseUrl(cfg.reportBase))
            .putString(KEY_AUTH_KEY, cfg.authKey.trim())
            .putString(KEY_DE_DOMAIN, cfg.deDomain.trim())
            .putString(KEY_US_DOMAIN, cfg.usDomain.trim())
            .putString(KEY_WS_PATH, cfg.wsPath.trim().ifEmpty { DEFAULT_WS })
            .putString(KEY_XH_PATH, cfg.xhPath.trim().ifEmpty { DEFAULT_XH })
            .putString(KEY_DEVICE, if (cfg.device == "tablet") "tablet" else "mobile")
            .putBoolean(KEY_AUTO_UPLOAD, cfg.autoUpload)
            .putInt(KEY_MAX_UPLOAD_V4, cfg.maxUploadV4.coerceIn(1, 30))
            .putInt(KEY_MAX_UPLOAD_V6, cfg.maxUploadV6.coerceIn(0, 15))
            .putFloat(KEY_MIN_SPEED_MBPS, cfg.minSpeedMbps.coerceAtLeast(0.0).toFloat())
            .apply()
    }

    fun importConfigFromJson(context: Context, rawJson: String): Config {
        val obj = JSONObject(rawJson.trim())
        val cur = loadConfig(context)
        val merged = cur.copy(
            reportBase = if (obj.has("report_base")) normalizeBaseUrl(obj.optString("report_base")) else cur.reportBase,
            authKey = if (obj.has("auth_key")) obj.optString("auth_key").trim() else cur.authKey,
            deDomain = if (obj.has("de_domain")) obj.optString("de_domain").trim() else cur.deDomain,
            usDomain = if (obj.has("us_domain")) obj.optString("us_domain").trim() else cur.usDomain,
            wsPath = if (obj.has("ws_path")) obj.optString("ws_path").trim().ifEmpty { cur.wsPath } else cur.wsPath,
            xhPath = if (obj.has("xhttp_path")) obj.optString("xhttp_path").trim().ifEmpty { cur.xhPath } else cur.xhPath,
            device = if (obj.has("device")) (if (obj.optString("device") == "tablet") "tablet" else "mobile") else cur.device,
            maxUploadV4 = if (obj.has("max_upload_v4")) obj.optInt("max_upload_v4", cur.maxUploadV4).coerceIn(1, 30) else cur.maxUploadV4,
            maxUploadV6 = if (obj.has("max_upload_v6")) obj.optInt("max_upload_v6", cur.maxUploadV6).coerceIn(0, 15) else cur.maxUploadV6,
            minSpeedMbps = if (obj.has("min_speed_mbps")) obj.optDouble("min_speed_mbps", cur.minSpeedMbps).coerceAtLeast(0.0) else cur.minSpeedMbps
        )
        saveConfig(context, merged)
        return loadConfig(context)
    }

    fun normalizeBaseUrl(raw: String?): String {
        var s = raw?.trim().orEmpty()
        if (s.isEmpty()) return ""
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
        while (s.endsWith("/")) s = s.dropLast(1)
        val qIdx = s.indexOf('?')
        if (qIdx > 0) s = s.substring(0, qIdx)
        if (s.endsWith("/report")) s = s.dropLast("/report".length)
        return s
    }

    fun isVpnActive(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val allNets = cm.allNetworks
            for (n in allNets) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    fun detectNetworkType(context: Context): String {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val net = cm?.activeNetwork ?: return "unknown"
            val caps = cm.getNetworkCapabilities(net) ?: return "unknown"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "5g_cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "unknown"
            }
        } catch (_: Exception) {
            "unknown"
        }
    }

    fun classifyIspText(rawText: String, countryCode: String = ""): String {
        val cc = countryCode.trim().uppercase(Locale.US)
        if (cc.isNotEmpty() && cc != "CN" && cc != "中国") return "UNKNOWN"
        val low = rawText.lowercase(Locale.US)
        return when {
            listOf("电信", "chinanet", "china telecom", "chinatelecom", "as4134", "as4809", "ctcc").any { it in low } -> "CT"
            listOf("联通", "china unicom", "unicom", "cncgroup", "as4837", "as9929", "cucc").any { it in low } -> "CU"
            listOf("移动", "铁通", "china mobile", "cmcc", "tietong", "as9808", "as56040").any { it in low } -> "CM"
            else -> "UNKNOWN"
        }
    }

    fun detectIsp(context: Context): String {
        // 1. 蜂窝网络直接通过 SIM 卡 MCC/MNC 零开销识别
        try {
            if (detectNetworkType(context) == "5g_cellular") {
                val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                val op = tm?.simOperator?.trim().orEmpty()
                when (op) {
                    "46003", "46005", "46011" -> return "CT"
                    "46001", "46006", "46009" -> return "CU"
                    "46000", "46002", "46004", "46007", "46008" -> return "CM"
                }
            }
        } catch (_: Exception) {}

        // 2. Wi-Fi 或未命中 SIM 时直连国内纯 JSON 接口
        return try {
            val url = URL("https://myip.ipip.net/json")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.setRequestProperty("User-Agent", "EdgeProbe-CFST/2.2")
            val body = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).readText()
            val loc = JSONObject(body).optJSONObject("data")?.optJSONArray("location")
            if (loc != null && loc.length() > 0) {
                val country = loc.optString(0, "")
                val rest = (1 until loc.length()).joinToString(" ") { loc.optString(it, "") }
                classifyIspText(rest, country)
            } else {
                "UNKNOWN"
            }
        } catch (_: Exception) {
            "UNKNOWN"
        }
    }

    fun hasPublicIpv6(): Boolean {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return false
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet6Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isSiteLocalAddress) {
                        val b0 = addr.address[0].toInt() and 0xFF
                        if ((b0 and 0xFE) != 0xFC) return true // 排除 fc00::/7 ULA
                    }
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun coloToRegion(colo: String?): String {
        val c = colo?.trim()?.uppercase(Locale.US).orEmpty()
        return if (c in DE_COLOS) "DE" else "US"
    }

    private fun createTrustAllSslFactory(): SSLSocketFactory {
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(certs: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(certs: Array<X509Certificate>, authType: String) {}
        })
        val sc = SSLContext.getInstance("TLS")
        sc.init(null, tm, SecureRandom())
        return sc.socketFactory
    }

    private fun detectCfColo(factory: SSLSocketFactory, ip: String, timeoutMs: Int = 2500): String {
        return try {
            Socket().use { raw ->
                raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), timeoutMs)
                raw.soTimeout = timeoutMs
                (factory.createSocket(raw, "speed.cloudflare.com", 443, true) as SSLSocket).use { ssl ->
                    val params = ssl.sslParameters
                    params.serverNames = listOf(SNIHostName("speed.cloudflare.com"))
                    ssl.sslParameters = params
                    ssl.startHandshake()
                    val req = "GET /cdn-cgi/trace HTTP/1.1\r\nHost: speed.cloudflare.com\r\nConnection: close\r\n\r\n"
                    ssl.outputStream.write(req.toByteArray(StandardCharsets.US_ASCII))
                    ssl.outputStream.flush()
                    val buf = ByteArray(1024)
                    val n = ssl.inputStream.read(buf)
                    if (n > 0) {
                        val resp = String(buf, 0, n, StandardCharsets.UTF_8)
                        for (line in resp.lines()) {
                            if (line.startsWith("colo=")) {
                                return line.substringAfter("=").trim().uppercase(Locale.US)
                            }
                            if (line.lowercase(Locale.US).contains("cf-ray:")) {
                                return line.substringAfterLast("-").trim().uppercase(Locale.US)
                            }
                        }
                    }
                }
            }
            ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun probePort(
        factory: SSLSocketFactory,
        ip: String,
        port: Int,
        sni: String,
        httpReq: String,
        timeoutMs: Int = 2800
    ): Pair<Double, String> {
        return try {
            val t0 = System.nanoTime()
            Socket().use { raw ->
                raw.connect(InetSocketAddress(InetAddress.getByName(ip), port), timeoutMs)
                raw.soTimeout = timeoutMs
                (factory.createSocket(raw, sni, port, true) as SSLSocket).use { ssl ->
                    val params: SSLParameters = ssl.sslParameters
                    params.serverNames = listOf(SNIHostName(sni))
                    ssl.sslParameters = params
                    ssl.startHandshake()
                    ssl.outputStream.write(httpReq.toByteArray(StandardCharsets.US_ASCII))
                    ssl.outputStream.flush()
                    val buf = ByteArray(1024)
                    val n = ssl.inputStream.read(buf)
                    if (n <= 0) return -1.0 to "eof_$port"
                    val rawResp = String(buf, 0, n, StandardCharsets.UTF_8)
                    val firstLine = rawResp.lineSequence().firstOrNull().orEmpty()
                    val ok = if (port == 443) firstLine.contains("101") else (firstLine.contains("404") || firstLine.contains("200"))
                    if (!ok) {
                        val reason = if (firstLine.contains("403")) {
                            val low = rawResp.lowercase(Locale.US)
                            if ("1034" in low || "edge ip restricted" in low) "cf_1034" else "403_$port"
                        } else {
                            "bad_${port}_${firstLine.take(24)}"
                        }
                        return -1.0 to reason
                    }
                    val rtt = (System.nanoTime() - t0) / 1_000_000.0
                    return rtt to "ok"
                }
            }
        } catch (_: java.net.SocketTimeoutException) {
            -1.0 to "timeout"
        } catch (_: java.net.ConnectException) {
            -1.0 to "refused"
        } catch (_: javax.net.ssl.SSLException) {
            -1.0 to "ssl_err_$port"
        } catch (e: Exception) {
            -1.0 to "net_${e.javaClass.simpleName}"
        }
    }

    fun probeDualPort(
        factory: SSLSocketFactory,
        ip: String,
        knownColo: String = "",
        deDomain: String = "",
        usDomain: String = "",
        wsPath: String = DEFAULT_WS,
        xhPath: String = DEFAULT_XH
    ): DualPortOutcome {
        val colo = knownColo.trim().uppercase(Locale.US).ifEmpty { detectCfColo(factory, ip) }
        val region = if (colo.isNotEmpty()) coloToRegion(colo) else "DE"
        val sni = (if (region == "DE") deDomain else usDomain).ifBlank { deDomain.ifBlank { usDomain } }
        if (sni.isBlank()) {
            return DualPortOutcome(ip = ip, ok = false, region = region, colo = colo, reason = "missing_sni_config")
        }
        val wsReq = "GET $wsPath HTTP/1.1\r\nHost: $sni\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n"
        val xhReq = "GET $xhPath HTTP/1.1\r\nHost: $sni\r\nConnection: close\r\n\r\n"

        val (r443, err443) = probePort(factory, ip, 443, sni, wsReq)
        if (r443 < 0) return DualPortOutcome(ip = ip, ok = false, region = region, colo = colo, reason = err443)
        val (r8443, err8443) = probePort(factory, ip, 8443, sni, xhReq)
        if (r8443 < 0) return DualPortOutcome(ip = ip, ok = false, region = region, colo = colo, reason = err8443)

        return DualPortOutcome(ip = ip, ok = true, rtt443 = r443, rtt8443 = r8443, region = region, colo = colo)
    }

    private fun probeCfSpeed500K(factory: SSLSocketFactory, ip: String, timeoutMs: Int = 5500): Double {
        return try {
            Socket().use { raw ->
                raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), timeoutMs)
                raw.soTimeout = timeoutMs
                (factory.createSocket(raw, "speed.cloudflare.com", 443, true) as SSLSocket).use { ssl ->
                    val params = ssl.sslParameters
                    params.serverNames = listOf(SNIHostName("speed.cloudflare.com"))
                    ssl.sslParameters = params
                    ssl.startHandshake()
                    val req = "GET /__down?bytes=500000 HTTP/1.1\r\nHost: speed.cloudflare.com\r\nUser-Agent: EdgeProbe-CFST/2.0\r\nConnection: close\r\n\r\n"
                    ssl.outputStream.write(req.toByteArray(StandardCharsets.US_ASCII))
                    ssl.outputStream.flush()

                    val t0 = System.nanoTime()
                    var total = 0L
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = ssl.inputStream.read(buf)
                        if (n <= 0) break
                        total += n
                    }
                    val dt = max(0.05, (System.nanoTime() - t0) / 1_000_000_000.0)
                    if (total < 50_000) 0.0 else round(((total * 8.0) / (dt * 1_000_000.0)) * 100.0) / 100.0
                }
            }
        } catch (_: Exception) {
            0.0
        }
    }

    private fun postReport(
        cfg: Config,
        network: String,
        isp: String,
        v4Ok: List<DualPortOutcome>,
        v6Ok: List<DualPortOutcome>,
        failed: List<DualPortOutcome>,
        totalAttempted: Int
    ): String {
        val report = JSONObject()
        report.put("device", cfg.device)
        report.put("isp", isp)
        report.put("network", network)

        val j4 = JSONArray()
        v4Ok.take(cfg.maxUploadV4.coerceIn(1, 30)).forEach { r ->
            j4.put(JSONObject().apply {
                put("ip", r.ip)
                put("rtt_443", round(r.rtt443 * 10.0) / 10.0)
                put("rtt_8443", round(r.rtt8443 * 10.0) / 10.0)
                put("region", r.region)
                put("colo", r.colo.ifEmpty { r.region })
                put("speed_mbps", round(r.speedMbps * 100.0) / 100.0)
            })
        }

        val j6 = JSONArray()
        v6Ok.take(cfg.maxUploadV6.coerceIn(0, 15)).forEach { r ->
            j6.put(JSONObject().apply {
                put("ip", r.ip)
                put("rtt_443", round(r.rtt443 * 10.0) / 10.0)
                put("rtt_8443", round(r.rtt8443 * 10.0) / 10.0)
                put("region", r.region)
            })
        }

        val jf = JSONArray()
        val failRatio = failed.size.toDouble() / max(1, totalAttempted)
        val circuitTripped = failRatio >= 0.75 && totalAttempted >= 10
        failed.filter { !circuitTripped || it.reason == "cf_1034" }.take(25).forEach { r ->
            jf.put(JSONObject().apply {
                put("ip", r.ip)
                put("reason", r.reason)
            })
        }

        report.put("ipv4", j4)
        report.put("ipv6", j6)
        report.put("failed", jf)

        val url = URL("${cfg.reportBase}/report?key=${cfg.authKey}")
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 9000
        conn.readTimeout = 9000
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.setRequestProperty("User-Agent", "EdgeProbe-CFST/2.0")
        conn.outputStream.use { os: OutputStream ->
            os.write(report.toString().toByteArray(StandardCharsets.UTF_8))
        }
        val code = conn.responseCode
        val stream = if (code < 400) conn.inputStream else conn.errorStream
        val body = stream?.let { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() }.orEmpty()
        return "HTTP $code: $body"
    }

    /**
     * 对 CFST 全网测速产出的结果自动做 443 WS + 8443 XHTTP + DE/US SNI 校验并全自动上报云端
     */
    suspend fun verifyAndReportBatch(
        context: Context,
        cfstResults: List<SpeedTestResult>,
        onStatus: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val cfg = loadConfig(context)
        if (!cfg.autoUpload) return@withContext "自动上报已关闭"
        if (cfstResults.isEmpty()) return@withContext "无有效测速结果可上报"

        val v4Limit = (cfg.maxUploadV4 + 2).coerceIn(1, 32)
        val v6Limit = cfg.maxUploadV6.coerceIn(0, 15)
        val v4Top = cfstResults.filter { !it.ipAddress.contains(":") }.take(v4Limit)
        val v6Top = if (v6Limit > 0) cfstResults.filter { it.ipAddress.contains(":") }.take(v6Limit) else emptyList()
        val candidates = v4Top + v6Top
        if (candidates.isEmpty()) return@withContext "无有效测速结果可上报"

        verifyCandidatesAndPost(context, cfg, candidates, isManualSelection = false, onStatus = onStatus)
    }

    suspend fun verifyAndReportSelected(
        context: Context,
        selectedResults: List<SpeedTestResult>,
        onStatus: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val cfg = loadConfig(context)
        if (selectedResults.isEmpty()) return@withContext "未选择任何 IP"
        verifyCandidatesAndPost(context, cfg, selectedResults, isManualSelection = true, onStatus = onStatus)
    }

    private fun filterByMinSpeed(v4List: List<DualPortOutcome>, minSpeed: Double): Pair<List<DualPortOutcome>, Int> {
        if (minSpeed <= 0.0 || v4List.isEmpty()) return v4List to 0
        val passed = v4List.filter { it.speedMbps >= minSpeed }
        return if (passed.isNotEmpty()) {
            passed to (v4List.size - passed.size)
        } else {
            v4List.sortedByDescending { it.speedMbps }.take(2) to 0
        }
    }

    private suspend fun verifyCandidatesAndPost(
        context: Context,
        cfg: Config,
        candidates: List<SpeedTestResult>,
        isManualSelection: Boolean,
        onStatus: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        if (cfg.reportBase.isBlank() || cfg.authKey.isBlank() || (cfg.deDomain.isBlank() && cfg.usDomain.isBlank())) {
            return@withContext "请先在调音配置中填写或粘贴导入 EdgeNode 端点与密钥"
        }
        onStatus("正在执行 EdgeNode 双端口校验 (0/${candidates.size})...")
        val factory = createTrustAllSslFactory()
        val sem = Semaphore(8)
        var done = 0
        val outcomes = coroutineScope {
            candidates.map { item ->
                async {
                    sem.withPermit {
                        val res = probeDualPort(
                            factory = factory,
                            ip = item.ipAddress,
                            knownColo = item.regionCode,
                            deDomain = cfg.deDomain,
                            usDomain = cfg.usDomain,
                            wsPath = cfg.wsPath,
                            xhPath = cfg.xhPath
                        )
                        if (res.ok) {
                            // CFST 下载速度单位为 MB/s，转换为 Mbps 与后端统一
                            res.speedMbps = round((item.downloadSpeed * 8.0) * 100.0) / 100.0
                        }
                        done++
                        onStatus("正在执行 EdgeNode 双端口校验 ($done/${candidates.size})...")
                        res
                    }
                }
            }.awaitAll()
        }

        val rawV4Ok = outcomes.filter { it.ok && !it.ip.contains(":") }
            .sortedWith(compareBy<DualPortOutcome>({ if (it.speedMbps >= 2.0) 0 else 1 }, { -it.speedMbps }, { it.avgRtt }))
        val (v4Ok, droppedCnt) = if (isManualSelection) (rawV4Ok to 0) else filterByMinSpeed(rawV4Ok, cfg.minSpeedMbps)
        val v6Ok = outcomes.filter { it.ok && it.ip.contains(":") }.sortedBy { it.avgRtt }
        val failed = outcomes.filter { !it.ok }

        if (v4Ok.isEmpty() && v6Ok.isEmpty() && failed.isEmpty()) {
            return@withContext "双端口校验无可用节点"
        }

        val dropMsg = if (droppedCnt > 0) " (剔除${droppedCnt}个<${cfg.minSpeedMbps}Mbps)" else ""
        onStatus("正在自动上报 ${v4Ok.size} IPv4 / ${v6Ok.size} IPv6$dropMsg ...")
        val net = detectNetworkType(context)
        val isp = detectIsp(context)
        val resp = postReport(cfg, net, isp, v4Ok, v6Ok, failed, candidates.size)
        "双端口通过 ${v4Ok.size + v6Ok.size}/${candidates.size} [isp=$isp]$dropMsg -> $resp"
    }

    /**
     * 云端池一键巡检模式：拉取 /candidates（含坟场复测池）-> 双端口 + 500KB 测速 -> 全自动上报 -> 返回列表展示
     */
    suspend fun runCloudPoolProbe(
        context: Context,
        onProgress: (Int, Int, String, String) -> Unit
    ): Pair<List<SpeedTestResult>, String> = withContext(Dispatchers.IO) {
        val cfg = loadConfig(context)
        if (cfg.reportBase.isBlank() || cfg.authKey.isBlank()) {
            return@withContext emptyList<SpeedTestResult>() to "请先在调音配置中填写或粘贴导入上报端点与密钥"
        }
        onProgress(0, 1, "", "正在拉取云端候选池 & 坟场待复测...")

        val candUrl = URL("${cfg.reportBase}/candidates?key=${cfg.authKey}")
        val conn = candUrl.openConnection() as HttpURLConnection
        conn.connectTimeout = 9000
        conn.readTimeout = 9000
        conn.setRequestProperty("User-Agent", "EdgeProbe-CFST/2.0")
        val raw = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).readText()
        val json = JSONObject(raw)

        val wsPath = json.optString("ws_path", cfg.wsPath).ifBlank { cfg.wsPath }
        val xhPath = json.optString("xhttp_path", cfg.xhPath).ifBlank { cfg.xhPath }

        val blocked1034List = mutableListOf<String>()
        json.optJSONArray("blocked_1034")?.let { arr -> for (i in 0 until arr.length()) blocked1034List.add(arr.getString(i)) }
        val blockedSlash24List = mutableListOf<String>()
        json.optJSONArray("blocked_slash24")?.let { arr -> for (i in 0 until arr.length()) blockedSlash24List.add(arr.getString(i)) }
        updateBlockedCache(blocked1034List, blockedSlash24List)

        val hasV6 = hasPublicIpv6()
        val allIps = LinkedHashSet<String>()
        json.optJSONArray("ipv4")?.let { arr ->
            for (i in 0 until arr.length()) {
                val ip = arr.getString(i)
                if (ip !in cachedBlockedIps) allIps.add(ip)
            }
        }
        if (hasV6) {
            json.optJSONArray("ipv6")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val ip = arr.getString(i)
                    if (ip !in cachedBlockedIps) allIps.add(ip)
                }
            }
        }
        json.optJSONArray("graveyard_retry")?.let { arr ->
            for (i in 0 until arr.length()) {
                val gip = arr.getString(i)
                if (gip !in cachedBlockedIps && (hasV6 || !gip.contains(":"))) allIps.add(gip)
            }
        }

        val ipList = allIps.toList()
        if (ipList.isEmpty()) return@withContext emptyList<SpeedTestResult>() to "云端候选池为空"

        val factory = createTrustAllSslFactory()
        val sem = Semaphore(10)
        var done = 0
        val outcomes = coroutineScope {
            ipList.map { ip ->
                async {
                    sem.withPermit {
                        val res = probeDualPort(
                            factory = factory,
                            ip = ip,
                            deDomain = cfg.deDomain,
                            usDomain = cfg.usDomain,
                            wsPath = wsPath,
                            xhPath = xhPath
                        )
                        done++
                        onProgress(done, ipList.size, ip, "云端池双端口探测 ($done/${ipList.size})...")
                        res
                    }
                }
            }.awaitAll()
        }

        val v4Ok = outcomes.filter { it.ok && !it.ip.contains(":") }.sortedBy { it.avgRtt }.toMutableList()
        val v6Ok = outcomes.filter { it.ok && it.ip.contains(":") }.sortedBy { it.avgRtt }
        val failed = outcomes.filter { !it.ok }

        val topForSpeed = v4Ok.take(12)
        if (topForSpeed.isNotEmpty()) {
            val spdSem = Semaphore(6)
            var spdDone = 0
            coroutineScope {
                topForSpeed.map { item ->
                    async {
                        spdSem.withPermit {
                            item.speedMbps = probeCfSpeed500K(factory, item.ip)
                            spdDone++
                            onProgress(spdDone, topForSpeed.size, item.ip, "Top IP 500KB 下载测速 ($spdDone/${topForSpeed.size})...")
                        }
                    }
                }.awaitAll()
            }
            v4Ok.sortWith(compareBy<DualPortOutcome>({ if (it.speedMbps >= 2.0) 0 else 1 }, { -it.speedMbps }, { it.avgRtt }))
        }

        val (filteredV4, droppedCnt) = filterByMinSpeed(v4Ok, cfg.minSpeedMbps)
        val net = detectNetworkType(context)
        val isp = detectIsp(context)
        val respMsg = if (cfg.autoUpload) {
            onProgress(1, 1, "", "正在自动上报云端...")
            postReport(cfg, net, isp, filteredV4, v6Ok, failed, ipList.size)
        } else {
            "未开启自动上报"
        }

        val uiResults = (filteredV4 + v6Ok).map { r ->
            SpeedTestResult(
                ipAddress = r.ip,
                packetsSent = 2,
                packetsReceived = 2,
                packetLoss = 0.0,
                avgLatency = round(r.avgRtt * 10.0) / 10.0,
                downloadSpeed = round((r.speedMbps / 8.0) * 100.0) / 100.0,
                regionCode = r.colo.ifEmpty { r.region }
            )
        }
        val v6Tag = if (hasV6) "IPv4+IPv6" else "仅IPv4(无公网V6已跳过)"
        val dropTag = if (droppedCnt > 0) " | 剔除${droppedCnt}个<${cfg.minSpeedMbps}Mbps" else ""
        val summary = "云端池[$v6Tag] 通过 ${filteredV4.size + v6Ok.size}/${ipList.size}$dropTag | 上报: $respMsg"
        uiResults to summary
    }
}
