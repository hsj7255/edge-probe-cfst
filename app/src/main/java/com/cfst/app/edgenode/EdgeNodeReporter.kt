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
    private const val KEY_AUTO_E2E = "auto_e2e"
    private const val KEY_MAX_UPLOAD_V4 = "max_upload_v4"
    private const val KEY_MAX_UPLOAD_V6 = "max_upload_v6"
    private const val KEY_MIN_SPEED_MBPS = "min_speed_mbps"
    private const val KEY_FLCLASH_BYPASS = "flclash_bypass_configured"
    private const val KEY_IPV4_ONLY_SAVE_DATA = "ipv4_only_save_data"
    private const val KEY_FILTER_MIN_SPEED = "filter_min_speed_mbps"
    private const val KEY_FILTER_MAX_LATENCY = "filter_max_latency_ms"
    private const val KEY_FILTER_MAX_PER_24 = "filter_max_per_24"
    private const val KEY_FILTER_EXCLUDE_SIN = "filter_exclude_sin"

    const val WORKER_BATCH_V4 = 20
    const val WORKER_BATCH_V6 = 10
    const val AUTO_E2E_MAX_COUNT = 20

    const val DEFAULT_REPORT_BASE = ""
    const val DEFAULT_AUTH_KEY = ""
    private const val KEY_DE_DOMAIN = "de_domain"
    private const val KEY_US_DOMAIN = "us_domain"
    private const val KEY_WS_PATH = "ws_path"
    private const val KEY_XH_PATH = "xh_path"
    private const val KEY_PROXY_UUID = "proxy_uuid"
    private const val DEFAULT_WS = "/ws"
    private const val DEFAULT_XH = "/xhttp"

    private val DE_COLOS = setOf("FRA", "AMS", "LHR", "CDG", "MAD", "MXP", "ZRH", "WAW", "ARN", "VIE")
    private val US_DIRECT_COLOS = setOf("SJC", "LAX", "SEA", "SFO", "DFW", "ORD", "IAD", "EWR", "ATL", "MIA", "YVR", "YYZ")
    private val PRIORITY_COLOS = listOf(
        "SJC", "LAX", "SEA", "SFO", "FRA", "AMS", "LHR", "CDG",
        "NRT", "KIX", "HKG", "ICN", "TPE", "DFW", "ORD", "IAD", "EWR"
    )

    @Volatile
    private var cachedBlockedIps: Set<String> = emptySet()

    @Volatile
    private var cachedBlockedSlash24Prefixes: Set<String> = emptySet()

    @Volatile
    private var cachedPublicSlash24Prefixes: Set<String> = emptySet()

    @Volatile
    private var lastVerifiedIsp: String = "UNKNOWN"

    /**
     * Phase B 预留接口：移动端真代理 E2E 测速扩展点。
     * 当前保持默认 EdgeOnlyNoOpVerifier（维持 edge_only 上报，由 PC Stage 3 接力转正），
     * 暂不打入 gomobile xray/sing-box .aar，避免增加 15-25MB APK 体积。
     */
    data class E2eVerificationResult(
        val verified: Boolean = false,
        val e2eMbps: Double = 0.0,
        val e2eTtfbMs: Double = 0.0,
        val note: String = "edge_only"
    )

    interface E2eProxyVerifier {
        suspend fun verifyViaLocalProxy(ip: String, region: String, timeoutMs: Int = 5500): E2eVerificationResult
    }

    object EdgeOnlyNoOpVerifier : E2eProxyVerifier {
        override suspend fun verifyViaLocalProxy(ip: String, region: String, timeoutMs: Int): E2eVerificationResult {
            return E2eVerificationResult(
                verified = false,
                note = "edge_only: deferred to PC Stage 3; gomobile .aar reserved"
            )
        }
    }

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

    fun updatePublicExcludedCache(prefixes: Collection<String>) {
        val pSet = LinkedHashSet<String>()
        prefixes.forEach { raw ->
            val clean = raw.trim().substringBefore("/")
            val parts = clean.split(".")
            if (parts.size >= 3) pSet.add("${parts[0]}.${parts[1]}.${parts[2]}")
        }
        cachedPublicSlash24Prefixes = pSet
    }

    fun isBlockedIpOrSlash24(ip: String): Boolean {
        if (ip in cachedBlockedIps) return true
        val prefix = ipToSlash24Prefix(ip)
        return prefix.isNotEmpty() && prefix in cachedBlockedSlash24Prefixes
    }

    fun isPublicHotSlash24(ip: String): Boolean {
        val prefix = ipToSlash24Prefix(ip)
        return prefix.isNotEmpty() && prefix in cachedPublicSlash24Prefixes
    }

    fun isExcludedFromColdScan(ip: String): Boolean {
        return isBlockedIpOrSlash24(ip) || isPublicHotSlash24(ip)
    }

    fun isBlockedSlash24Prefix(prefix: String): Boolean {
        val clean = prefix.trim().substringBefore("/")
        return clean.isNotEmpty() && clean in cachedBlockedSlash24Prefixes
    }

    fun getColdExcludedSlash24Prefixes(): Set<String> {
        return cachedBlockedSlash24Prefixes + cachedPublicSlash24Prefixes
    }

    data class Config(
        val reportBase: String = DEFAULT_REPORT_BASE,
        val authKey: String = DEFAULT_AUTH_KEY,
        val deDomain: String = "",
        val usDomain: String = "",
        val wsPath: String = DEFAULT_WS,
        val xhPath: String = DEFAULT_XH,
        val proxyUuid: String = "",
        val device: String = "mobile",
        val autoUpload: Boolean = false,
        val autoE2e: Boolean = true,
        val maxUploadV4: Int = 20,
        val maxUploadV6: Int = 10,
        val minSpeedMbps: Double = 1.0,
        val flclashBypassConfigured: Boolean = false,
        val ipv4OnlySaveData: Boolean = false,
        val filterMinSpeedMbps: Double = 2.0,
        val filterMaxLatencyMs: Int = 2500,
        val filterMaxPerSlash24: Int = 2,
        val filterExcludeSin: Boolean = true
    )

    data class DirectCheckResult(
        val ok: Boolean,
        val isp: String = "UNKNOWN",
        val locationText: String = "",
        val errorMessage: String = ""
    )

    data class CloudPoolSnapshot(
        val ipv4: List<String> = emptyList(),
        val ipv6: List<String> = emptyList(),
        val e2eWinners: List<String> = emptyList(),
        val graveyardRetry: List<String> = emptyList(),
        val wsPath: String = DEFAULT_WS,
        val xhPath: String = DEFAULT_XH,
        val proxyUuid: String = "",
        val libraryCount: Int = 0
    )

    data class PublicExclusionSnapshot(
        val excludedPrefixes: Set<String> = emptySet(),
        val fallbackIps: List<String> = emptyList(),
        val sourceCounts: Map<String, Int> = emptyMap()
    )

    data class ColoCandidate(
        val ip: String,
        val avgLatency: Double,
        val colo: String,
        val region: String
    )

    data class SmartFilterSelection(
        val selected: List<SpeedTestResult>,
        val deCount: Int,
        val usCount: Int,
        val subnetCount: Int,
        val skippedSin: Int = 0,
        val skippedSlash24: Int = 0,
        val skippedSpeed: Int = 0,
        val skippedLatency: Int = 0
    )

    data class DualPortOutcome(
        val ip: String,
        val ok: Boolean,
        val rtt443: Double = -1.0,
        val rtt8443: Double = -1.0,
        val region: String = "DE",
        val colo: String = "",
        val reason: String = "ok",
        var speedMbps: Double = 0.0,
        var e2eVerified: Boolean = false,
        var e2eMbps: Double = 0.0,
        var e2eTtfbMs: Double = 0.0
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
            proxyUuid = prefs.getString(KEY_PROXY_UUID, "")?.trim().orEmpty(),
            device = prefs.getString(KEY_DEVICE, "mobile")?.let { if (it == "tablet") "tablet" else "mobile" } ?: "mobile",
            autoUpload = prefs.getBoolean(KEY_AUTO_UPLOAD, false),
            autoE2e = prefs.getBoolean(KEY_AUTO_E2E, true),
            maxUploadV4 = prefs.getInt(KEY_MAX_UPLOAD_V4, 20).coerceIn(1, 60),
            maxUploadV6 = prefs.getInt(KEY_MAX_UPLOAD_V6, 10).coerceIn(0, 20),
            minSpeedMbps = prefs.getFloat(KEY_MIN_SPEED_MBPS, 1.0f).toDouble().coerceAtLeast(0.0),
            flclashBypassConfigured = prefs.getBoolean(KEY_FLCLASH_BYPASS, false),
            ipv4OnlySaveData = prefs.getBoolean(KEY_IPV4_ONLY_SAVE_DATA, false),
            filterMinSpeedMbps = prefs.getFloat(KEY_FILTER_MIN_SPEED, 2.0f).toDouble().coerceAtLeast(0.0),
            filterMaxLatencyMs = prefs.getInt(KEY_FILTER_MAX_LATENCY, 2500).coerceAtLeast(0),
            filterMaxPerSlash24 = prefs.getInt(KEY_FILTER_MAX_PER_24, 2).coerceAtLeast(0),
            filterExcludeSin = prefs.getBoolean(KEY_FILTER_EXCLUDE_SIN, true)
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
            .putString(KEY_PROXY_UUID, cfg.proxyUuid.trim())
            .putString(KEY_DEVICE, if (cfg.device == "tablet") "tablet" else "mobile")
            .putBoolean(KEY_AUTO_UPLOAD, cfg.autoUpload)
            .putBoolean(KEY_AUTO_E2E, cfg.autoE2e)
            .putInt(KEY_MAX_UPLOAD_V4, cfg.maxUploadV4.coerceIn(1, 60))
            .putInt(KEY_MAX_UPLOAD_V6, cfg.maxUploadV6.coerceIn(0, 20))
            .putFloat(KEY_MIN_SPEED_MBPS, cfg.minSpeedMbps.coerceAtLeast(0.0).toFloat())
            .putBoolean(KEY_FLCLASH_BYPASS, cfg.flclashBypassConfigured)
            .putBoolean(KEY_IPV4_ONLY_SAVE_DATA, cfg.ipv4OnlySaveData)
            .putFloat(KEY_FILTER_MIN_SPEED, cfg.filterMinSpeedMbps.coerceAtLeast(0.0).toFloat())
            .putInt(KEY_FILTER_MAX_LATENCY, cfg.filterMaxLatencyMs.coerceAtLeast(0))
            .putInt(KEY_FILTER_MAX_PER_24, cfg.filterMaxPerSlash24.coerceAtLeast(0))
            .putBoolean(KEY_FILTER_EXCLUDE_SIN, cfg.filterExcludeSin)
            .apply()
    }

    fun exportConfigToJson(cfg: Config): String {
        return JSONObject().apply {
            put("report_base", normalizeBaseUrl(cfg.reportBase))
            put("auth_key", cfg.authKey.trim())
            put("de_domain", cfg.deDomain.trim())
            put("us_domain", cfg.usDomain.trim())
            put("ws_path", cfg.wsPath.trim().ifEmpty { DEFAULT_WS })
            put("xhttp_path", cfg.xhPath.trim().ifEmpty { DEFAULT_XH })
            if (cfg.proxyUuid.isNotBlank()) put("proxy_uuid", cfg.proxyUuid.trim())
            put("device", if (cfg.device == "tablet") "tablet" else "mobile")
            put("auto_upload", cfg.autoUpload)
            put("auto_e2e", cfg.autoE2e)
            put("max_upload_v4", cfg.maxUploadV4.coerceIn(1, 60))
            put("max_upload_v6", cfg.maxUploadV6.coerceIn(0, 20))
            put("min_speed_mbps", cfg.minSpeedMbps.coerceAtLeast(0.0))
            put("filter_min_speed_mbps", cfg.filterMinSpeedMbps.coerceAtLeast(0.0))
            put("filter_max_latency_ms", cfg.filterMaxLatencyMs.coerceAtLeast(0))
            put("filter_max_per_24", cfg.filterMaxPerSlash24.coerceAtLeast(0))
            put("filter_exclude_sin", cfg.filterExcludeSin)
        }.toString(2)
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
            proxyUuid = if (obj.has("proxy_uuid")) obj.optString("proxy_uuid").trim() else cur.proxyUuid,
            device = if (obj.has("device")) (if (obj.optString("device") == "tablet") "tablet" else "mobile") else cur.device,
            autoUpload = if (obj.has("auto_upload")) obj.optBoolean("auto_upload", cur.autoUpload) else cur.autoUpload,
            autoE2e = if (obj.has("auto_e2e")) obj.optBoolean("auto_e2e", cur.autoE2e) else cur.autoE2e,
            maxUploadV4 = if (obj.has("max_upload_v4")) obj.optInt("max_upload_v4", cur.maxUploadV4).coerceIn(1, 60) else cur.maxUploadV4,
            maxUploadV6 = if (obj.has("max_upload_v6")) obj.optInt("max_upload_v6", cur.maxUploadV6).coerceIn(0, 20) else cur.maxUploadV6,
            minSpeedMbps = if (obj.has("min_speed_mbps")) obj.optDouble("min_speed_mbps", cur.minSpeedMbps).coerceAtLeast(0.0) else cur.minSpeedMbps,
            filterMinSpeedMbps = if (obj.has("filter_min_speed_mbps")) obj.optDouble("filter_min_speed_mbps", cur.filterMinSpeedMbps).coerceAtLeast(0.0) else cur.filterMinSpeedMbps,
            filterMaxLatencyMs = if (obj.has("filter_max_latency_ms")) obj.optInt("filter_max_latency_ms", cur.filterMaxLatencyMs).coerceAtLeast(0) else cur.filterMaxLatencyMs,
            filterMaxPerSlash24 = if (obj.has("filter_max_per_24")) obj.optInt("filter_max_per_24", cur.filterMaxPerSlash24).coerceAtLeast(0) else cur.filterMaxPerSlash24,
            filterExcludeSin = if (obj.has("filter_exclude_sin")) obj.optBoolean("filter_exclude_sin", cur.filterExcludeSin) else cur.filterExcludeSin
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
        return checkIpipNet(timeoutMs = 2000).isp
    }

    /**
     * 1 秒假直连防呆自检：
     * - VPN 开启且未勾「已配置 FlClash 绕过应用」：直接拦截
     * - 开测前强制查 myip.ipip.net/json，若返回海外/WARP IP 则强拦截报错
     */
    fun verifyDirectConnection(context: Context, cfg: Config): DirectCheckResult {
        val vpnOn = isVpnActive(context)
        if (vpnOn && !cfg.flclashBypassConfigured) {
            return DirectCheckResult(
                ok = false,
                errorMessage = "检测到 VPN/代理已开启，请先关闭 FlClash，或在调音配置中开启「已配置 FlClash 绕过应用」并把本应用加入绕过列表"
            )
        }
        var ipip = checkIpipNet(timeoutMs = 2800)
        if (!ipip.ok && ipip.errorMessage.contains("timeout", ignoreCase = true)) {
            ipip = checkIpipNet(timeoutMs = 2800)
        }
        if (!ipip.ok) {
            // 若明确识别到海外 IP（非中国），直接拦截
            if (ipip.errorMessage.startsWith("防呆拦截：当前出口为海外")) {
                return ipip
            }
            // 若 VPN 开启但 ipip.net 接口偶发超时，先用本地或 cfTrace 判断是否走代理
            return if (vpnOn) {
                val cfTrace = checkCfTraceDirect(timeoutMs = 2000)
                if (!cfTrace.first) {
                    DirectCheckResult(ok = false, errorMessage = cfTrace.second)
                } else {
                    val localIsp = detectIspLocalOnly(context)
                    if (localIsp != "UNKNOWN") lastVerifiedIsp = localIsp
                    DirectCheckResult(ok = true, isp = localIsp, locationText = "直连(绕过校验通过)")
                }
            } else {
                val localIsp = detectIspLocalOnly(context)
                if (localIsp != "UNKNOWN") lastVerifiedIsp = localIsp
                DirectCheckResult(ok = true, isp = localIsp, locationText = "直连(超时降级)")
            }
        }
        // 规则模式防呆：Clash GEOIP,CN,DIRECT 会让 myip.ipip.net 返回国内 IP，
        // 仅当明确探测到海外域名走了代理/WARP 时才拦截（直连超时说明未走代理，不应误拦）
        if (vpnOn) {
            val cfTrace = checkCfTraceDirect(timeoutMs = 2000)
            if (!cfTrace.first) {
                return DirectCheckResult(
                    ok = false,
                    isp = ipip.isp,
                    locationText = ipip.locationText,
                    errorMessage = cfTrace.second
                )
            }
        }
        if (ipip.isp != "UNKNOWN") {
            lastVerifiedIsp = ipip.isp
        }
        return ipip
    }

    private fun checkCfTraceDirect(timeoutMs: Int = 2000): Pair<Boolean, String> {
        var conn: HttpURLConnection? = null
        return try {
            // 使用明文 HTTP 避免国内直连 HTTPS SNI 阻断；若走了代理会毫秒级返回海外 loc 或 warp=on
            conn = (URL("http://cp.cloudflare.com/cdn-cgi/trace").openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "EdgeProbe-CFST/2.3")
            }
            val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val map = body.lines().filter { "=" in it }.associate {
                it.substringBefore("=").trim() to it.substringAfter("=").trim()
            }
            val loc = map["loc"].orEmpty().uppercase(Locale.US)
            val warp = map["warp"].orEmpty().lowercase(Locale.US)
            val ip = map["ip"].orEmpty()
            if (warp == "on" || warp == "plus" || (loc.isNotEmpty() && loc != "CN")) {
                false to "防呆拦截：海外流量已进入代理/WARP（出口 $ip · loc=$loc · warp=$warp），请在 FlClash「绕过应用列表」勾选本应用！"
            } else {
                true to "ok"
            }
        } catch (_: Exception) {
            // 直连海外节点超时/重置恰恰证明未走代理通道（走代理必秒通），放行以免误杀
            true to "ok_direct_timeout"
        } finally {
            conn?.disconnect()
        }
    }

    private fun detectIspLocalOnly(context: Context): String {
        return try {
            if (detectNetworkType(context) == "5g_cellular") {
                val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                when (tm?.simOperator?.trim().orEmpty()) {
                    "46003", "46005", "46011" -> "CT"
                    "46001", "46006", "46009" -> "CU"
                    "46000", "46002", "46004", "46007", "46008" -> "CM"
                    else -> "UNKNOWN"
                }
            } else "UNKNOWN"
        } catch (_: Exception) {
            "UNKNOWN"
        }
    }

    private fun checkIpipNet(timeoutMs: Int = 1500): DirectCheckResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://myip.ipip.net/json")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "EdgeProbe-CFST/2.3")
            }
            val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val data = JSONObject(body).optJSONObject("data")
            val ip = data?.optString("ip", "").orEmpty()
            val loc = data?.optJSONArray("location")
            if (loc != null && loc.length() > 0) {
                val country = loc.optString(0, "").trim()
                val rest = (1 until loc.length()).joinToString(" ") { loc.optString(it, "") }.trim()
                val ccUpper = country.uppercase(Locale.US)
                val isCn = ccUpper == "CN" || country == "中国"
                val isp = classifyIspText(rest, country)
                val locText = "$country $rest".trim()
                if (!isCn) {
                    DirectCheckResult(
                        ok = false,
                        isp = isp,
                        locationText = locText,
                        errorMessage = "防呆拦截：当前出口为海外/代理 IP（$ip · $locText），请确认已在 FlClash 绕过应用列表中勾选本应用！"
                    )
                } else {
                    DirectCheckResult(ok = true, isp = isp, locationText = locText)
                }
            } else {
                DirectCheckResult(ok = false, errorMessage = "出口归属地解析异常")
            }
        } catch (e: Exception) {
            DirectCheckResult(ok = false, errorMessage = e.message ?: "请求超时")
        } finally {
            conn?.disconnect()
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

    fun resolveRegionForColo(colo: String?): String = coloToRegion(colo)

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

    /**
     * 查找 HTTP 响应头结束位置（\r\n\r\n），返回 body 起始下标；未找到返回 -1
     */
    internal fun findHttpBodyOffset(buf: ByteArray, length: Int): Int {
        if (length < 4) return -1
        for (i in 0..(length - 4)) {
            if (buf[i] == 13.toByte() && buf[i + 1] == 10.toByte() && buf[i + 2] == 13.toByte() && buf[i + 3] == 10.toByte()) {
                return i + 4
            }
        }
        return -1
    }

    fun probeCfSpeedBytes(factory: SSLSocketFactory, ip: String, sizeBytes: Int = 500_000, timeoutMs: Int = 6500): Double {
        return try {
            Socket().use { raw ->
                raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), timeoutMs)
                raw.soTimeout = timeoutMs
                (factory.createSocket(raw, "speed.cloudflare.com", 443, true) as SSLSocket).use { ssl ->
                    val params = ssl.sslParameters
                    params.serverNames = listOf(SNIHostName("speed.cloudflare.com"))
                    ssl.sslParameters = params
                    ssl.startHandshake()
                    val req = "GET /__down?bytes=$sizeBytes HTTP/1.1\r\nHost: speed.cloudflare.com\r\nUser-Agent: EdgeProbe-CFST/2.4\r\nConnection: close\r\n\r\n"
                    ssl.outputStream.write(req.toByteArray(StandardCharsets.US_ASCII))
                    ssl.outputStream.flush()

                    // 与 PC 端 _probe_cf_speed_detail 对齐：严格跳过 HTTP 响应头后才计 body 字节与耗时
                    var headerDone = false
                    var tBody0 = 0L
                    val tSend = System.nanoTime()
                    val overallDeadlineNs = tSend + (timeoutMs.toLong() * 2L) * 1_000_000L
                    var headerBuf = ByteArray(0)
                    var bodyBytes = 0L
                    val buf = ByteArray(16384)
                    while (System.nanoTime() < overallDeadlineNs) {
                        val n = ssl.inputStream.read(buf)
                        if (n <= 0) break
                        if (!headerDone) {
                            val merged = ByteArray(headerBuf.size + n)
                            System.arraycopy(headerBuf, 0, merged, 0, headerBuf.size)
                            System.arraycopy(buf, 0, merged, headerBuf.size, n)
                            val bodyIdx = findHttpBodyOffset(merged, merged.size)
                            if (bodyIdx >= 0) {
                                headerDone = true
                                tBody0 = System.nanoTime()
                                bodyBytes += (merged.size - bodyIdx).toLong()
                                headerBuf = ByteArray(0)
                            } else {
                                headerBuf = if (merged.size > 16384) merged.copyOfRange(merged.size - 16384, merged.size) else merged
                            }
                        } else {
                            bodyBytes += n
                            if (bodyBytes >= sizeBytes.toLong()) break
                        }
                    }
                    val dtStart = if (tBody0 > 0L) tBody0 else tSend
                    val dt = max(0.05, (System.nanoTime() - dtStart) / 1_000_000_000.0)
                    val minValid = if (sizeBytes <= 500_000) 30_000L else 100_000L
                    if (!headerDone || bodyBytes < minValid) 0.0 else round(((bodyBytes * 8.0) / (dt * 1_000_000.0)) * 100.0) / 100.0
                }
            }
        } catch (_: Exception) {
            0.0
        }
    }

    fun buildTrustAllSslFactory(): SSLSocketFactory = createTrustAllSslFactory()

    /**
     * 拉取云端候选池、e2e_winners 与坟场待复测列表（失败时返回空快照，不阻塞主流程）
     */
    suspend fun fetchCloudPoolSnapshot(context: Context, scope: String = ""): CloudPoolSnapshot = withContext(Dispatchers.IO) {
        val cfg = loadConfig(context)
        if (cfg.reportBase.isBlank() || cfg.authKey.isBlank()) return@withContext CloudPoolSnapshot()
        return@withContext try {
            val cleanScope = scope.trim().lowercase(Locale.US)
            val scopeQuery = if (cleanScope == "full" || cleanScope == "peak") "&scope=$cleanScope&limit=150" else ""
            val candUrl = URL("${cfg.reportBase}/candidates?key=${cfg.authKey}$scopeQuery")
            val conn = candUrl.openConnection() as HttpURLConnection
            conn.connectTimeout = 6000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", "EdgeProbe-CFST/2.5")
            val raw = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).readText()
            val json = JSONObject(raw)

            val wsPath = json.optString("ws_path", cfg.wsPath).ifBlank { cfg.wsPath }
            val xhPath = json.optString("xhttp_path", cfg.xhPath).ifBlank { cfg.xhPath }
            val proxyUuid = json.optString("proxy_uuid", cfg.proxyUuid).trim()
            if (proxyUuid.isNotBlank() && proxyUuid != cfg.proxyUuid) {
                saveConfig(context, cfg.copy(proxyUuid = proxyUuid, wsPath = wsPath, xhPath = xhPath))
            }

            val blocked1034List = mutableListOf<String>()
            json.optJSONArray("blocked_1034")?.let { arr -> for (i in 0 until arr.length()) blocked1034List.add(arr.getString(i)) }
            val blockedSlash24List = mutableListOf<String>()
            json.optJSONArray("blocked_slash24")?.let { arr -> for (i in 0 until arr.length()) blockedSlash24List.add(arr.getString(i)) }
            updateBlockedCache(blocked1034List, blockedSlash24List)

            val v4 = mutableListOf<String>()
            json.optJSONArray("ipv4")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val ip = arr.getString(i).trim()
                    if (ip.isNotEmpty() && !isBlockedIpOrSlash24(ip)) v4.add(ip)
                }
            }
            val winners = mutableListOf<String>()
            json.optJSONArray("e2e_winners")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val ip = arr.getString(i).trim()
                    if (ip.isNotEmpty() && !isBlockedIpOrSlash24(ip)) winners.add(ip)
                }
            }
            val v6 = mutableListOf<String>()
            json.optJSONArray("ipv6")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val ip = arr.getString(i).trim()
                    if (ip.isNotEmpty() && ip !in cachedBlockedIps) v6.add(ip)
                }
            }
            val gy = mutableListOf<String>()
            json.optJSONArray("graveyard_retry")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val gip = arr.getString(i).trim()
                    if (gip.isNotEmpty() && !isBlockedIpOrSlash24(gip)) gy.add(gip)
                }
            }
            CloudPoolSnapshot(
                ipv4 = v4.distinct(),
                ipv6 = v6.distinct(),
                e2eWinners = winners.distinct(),
                graveyardRetry = gy.distinct(),
                wsPath = wsPath,
                xhPath = xhPath,
                proxyUuid = proxyUuid,
                libraryCount = v4.size + v6.size
            )
        } catch (_: Exception) {
            CloudPoolSnapshot()
        }
    }

    private fun isValidPublicCfV4(ip: String): Boolean {
        if (ip.isBlank() || ip.contains(":")) return false
        val parts = ip.split(".")
        if (parts.size != 4) return false
        val nums = parts.map { it.toIntOrNull() ?: return false }
        if (nums.any { it < 0 || it > 255 }) return false
        val a = nums[0]
        val b = nums[1]
        if (a == 0 || a == 10 || a == 127 || a >= 224) return false
        if (a == 169 && b == 254) return false
        if (a == 172 && b in 16..31) return false
        if (a == 192 && b == 168) return false
        return true
    }

    /**
     * 拉取公共热点优选源 (wetest / hostmonit / vps789) 并转换为 /24 硬排除前缀补集（零白名单）。
     * fallbackIps 仅当云端与本地库均彻底归零时才回退保底使用。
     */
    suspend fun fetchPublicHotSlash24Exclusions(timeoutMs: Int = 3000): PublicExclusionSnapshot = withContext(Dispatchers.IO) {
        data class PubSrc(val name: String, val method: String, val url: String, val body: String? = null)
        val sources = listOf(
            PubSrc("wetest_v4", "GET", "https://www.wetest.vip/api/cf2dns/get_cloudflare_ip?key=o1zrmHAF&type=v4"),
            PubSrc("hostmonit_v4", "POST", "https://api.hostmonit.com/get_optimization_ip", """{"type":"v4","key":"o1zrmHAF"}"""),
            PubSrc("vps789_top20", "GET", "https://vps789.com/openApi/cfIpTop20")
        )
        val ipv4Regex = Regex("""\b(?:(?:25[0-5]|2[0-4]\d|1?\d\d?)\.){3}(?:25[0-5]|2[0-4]\d|1?\d\d?)\b""")
        val perSourceResults = coroutineScope {
            sources.map { src ->
                async {
                    try {
                        val conn = (URL(src.url).openConnection() as HttpURLConnection).apply {
                            requestMethod = src.method
                            connectTimeout = timeoutMs
                            readTimeout = timeoutMs
                            setRequestProperty("User-Agent", "Mozilla/5.0 EdgeProbe-CFST/2.4")
                            setRequestProperty("Accept", "application/json, text/plain, */*")
                            if (src.method == "POST" && src.body != null) {
                                doOutput = true
                                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                                outputStream.use { os -> os.write(src.body.toByteArray(StandardCharsets.UTF_8)) }
                            }
                        }
                        val text = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).readText()
                        val ips = LinkedHashSet<String>()
                        ipv4Regex.findAll(text).forEach { m ->
                            val ip = m.value
                            if (isValidPublicCfV4(ip)) {
                                ips.add(ip)
                            }
                        }
                        src.name to ips.toList()
                    } catch (_: Exception) {
                        src.name to emptyList()
                    }
                }
            }.awaitAll()
        }

        val fallbackList = LinkedHashSet<String>()
        val excludedPrefixes = LinkedHashSet<String>()
        val counts = LinkedHashMap<String, Int>()
        for ((name, ips) in perSourceResults) {
            counts[name] = ips.size
            for (ip in ips) {
                if (!isBlockedIpOrSlash24(ip)) {
                    fallbackList.add(ip)
                }
                val prefix = ipToSlash24Prefix(ip)
                if (prefix.isNotEmpty()) excludedPrefixes.add(prefix)
            }
        }
        updatePublicExcludedCache(excludedPrefixes)
        PublicExclusionSnapshot(
            excludedPrefixes = excludedPrefixes,
            fallbackIps = fallbackList.toList(),
            sourceCounts = counts
        )
    }

    /**
     * 保底拉取公开优选源（仅冷门海选与云端完全空池回退时调用）
     */
    suspend fun fetchPublicOptimizedSeeds(includeIpv6: Boolean): List<String> = withContext(Dispatchers.IO) {
        val snap = fetchPublicHotSlash24Exclusions()
        val out = LinkedHashSet<String>(snap.fallbackIps)
        if (includeIpv6) {
            try {
                val ipv6Regex = Regex("""\b(?:[0-9a-fA-F]{1,4}:){2,7}[0-9a-fA-F]{0,4}\b""")
                val conn = (URL("https://www.wetest.vip/api/cf2dns/get_cloudflare_ip?key=o1zrmHAF&type=v6").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000
                    readTimeout = 3000
                    setRequestProperty("User-Agent", "Mozilla/5.0 EdgeProbe-CFST/2.4")
                }
                val text = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).readText()
                ipv6Regex.findAll(text).forEach { m ->
                    val ip = m.value
                    if (ip.contains(":") && ip !in cachedBlockedIps && (ip.startsWith("2400:") || ip.startsWith("2606:") || ip.startsWith("2803:") || ip.startsWith("2a06:"))) {
                        out.add(ip)
                    }
                }
            } catch (_: Exception) {
            }
        }
        out.toList()
    }

    /**
     * 对齐 PC 端 _select_colo_bucketed_candidates：
     * 限制 SIN 试探名额，在欧美直连与冷门亚太 Colo 间轮询均衡分配，并控制同 /24 上限
     */
    fun selectColoBucketedCandidates(
        items: List<ColoCandidate>,
        maxTotal: Int = 26,
        sinCap: Int = 3,
        maxPerSlash24: Int = 2
    ): List<ColoCandidate> {
        if (items.isEmpty() || maxTotal <= 0) return emptyList()
        val ordered = items.sortedWith(compareBy<ColoCandidate>({ it.avgLatency }, { it.ip }))
        val buckets = LinkedHashMap<String, ArrayDeque<ColoCandidate>>()
        for (item in ordered) {
            val colo = item.colo.ifBlank { item.region }.uppercase(Locale.US).ifBlank { "UNK" }
            buckets.getOrPut(colo) { ArrayDeque() }.addLast(item)
        }

        val otherColos = buckets.keys.filter { it !in PRIORITY_COLOS && it != "SIN" }.sorted()
        val rrOrder = PRIORITY_COLOS.filter { it in buckets } + otherColos

        val picked = mutableListOf<ColoCandidate>()
        val seenIp = HashSet<String>()
        val slash24Counts = HashMap<String, Int>()
        var sinUsed = 0

        fun canTake(it: ColoCandidate, allowSin: Boolean = false): Boolean {
            if (it.ip in seenIp) return false
            if (it.colo.uppercase(Locale.US) == "SIN" && !allowSin) return false
            val p24 = ipToSlash24Prefix(it.ip)
            return p24.isEmpty() || (slash24Counts[p24] ?: 0) < maxPerSlash24
        }

        fun take(it: ColoCandidate) {
            seenIp.add(it.ip)
            val p24 = ipToSlash24Prefix(it.ip)
            if (p24.isNotEmpty()) {
                slash24Counts[p24] = (slash24Counts[p24] ?: 0) + 1
            }
            if (it.colo.uppercase(Locale.US) == "SIN") {
                sinUsed++
            }
            picked.add(it)
        }

        val nonSinCap = if ("SIN" in buckets) max(1, maxTotal - sinCap) else maxTotal
        var progressed = true
        while (picked.size < nonSinCap && progressed) {
            progressed = false
            for (c in rrOrder) {
                if (picked.size >= nonSinCap) break
                val q = buckets[c] ?: continue
                while (q.isNotEmpty() && !canTake(q.first())) {
                    q.removeFirst()
                }
                if (q.isNotEmpty()) {
                    take(q.removeFirst())
                    progressed = true
                }
            }
        }

        if ("SIN" in buckets && sinUsed < sinCap && picked.size < maxTotal) {
            for (it in buckets["SIN"]!!) {
                if (sinUsed >= sinCap || picked.size >= maxTotal) break
                if (canTake(it, allowSin = true)) {
                    take(it)
                }
            }
        }

        if (picked.size < maxTotal) {
            for (it in ordered) {
                if (picked.size >= maxTotal) break
                if (it.colo.uppercase(Locale.US) == "SIN") continue
                if (canTake(it, allowSin = false)) {
                    take(it)
                }
            }
        }
        return picked
    }

    /**
     * 对齐 PC 端 _select_balanced_verify_targets：按 DE / US直连 / 亚太分层均衡挑选上报目标，避免 SIN 垄断
     */
    fun selectBalancedVerifyTargets(v4List: List<DualPortOutcome>, maxTotal: Int = 20): List<DualPortOutcome> {
        if (v4List.size <= maxTotal) return v4List
        val dePool = v4List.filter { it.colo.uppercase(Locale.US) in DE_COLOS || it.region == "DE" }
        val usDirPool = v4List.filter { it.colo.uppercase(Locale.US) in US_DIRECT_COLOS }
        val nonSinPool = v4List.filter { it.colo.uppercase(Locale.US) != "SIN" }
        val picked = mutableListOf<DualPortOutcome>()
        val seen = HashSet<String>()

        fun takeFrom(pool: List<DualPortOutcome>, quota: Int) {
            var cnt = 0
            for (item in pool) {
                if (picked.size >= maxTotal || cnt >= quota) break
                if (seen.add(item.ip)) {
                    picked.add(item)
                    cnt++
                }
            }
        }

        takeFrom(dePool, max(4, maxTotal / 3))
        takeFrom(usDirPool, max(4, maxTotal / 3))
        takeFrom(nonSinPool, maxTotal)
        takeFrom(v4List, maxTotal)
        return picked
    }

    /**
     * 对齐 pc_web_panel.py applyCustomFilter：按速率≥、延迟≤、每/24≤、排除SIN 一键选出最佳多样化代表
     */
    fun selectBySmartFilter(
        results: List<SpeedTestResult>,
        minMbps: Double,
        maxLatencyMs: Int,
        maxPerSlash24: Int,
        excludeSin: Boolean
    ): SmartFilterSelection {
        val ranked = results.sortedWith(
            compareByDescending<SpeedTestResult> { it.dualPortVerified }
                .thenByDescending { it.speedMbps }
                .thenBy { if (it.avgLatency > 0.0) it.avgLatency else 99999.0 }
        )
        val picked = mutableListOf<SpeedTestResult>()
        val netCounts = LinkedHashMap<String, Int>()
        var deCount = 0
        var usCount = 0
        var skippedSin = 0
        var skippedSlash24 = 0
        var skippedSpeed = 0
        var skippedLatency = 0

        for (item in ranked) {
            if (minMbps > 0.0 && item.speedMbps < minMbps) {
                skippedSpeed++
                continue
            }
            if (maxLatencyMs > 0 && item.avgLatency > 0.0 && item.avgLatency > maxLatencyMs) {
                skippedLatency++
                continue
            }
            if (excludeSin && item.regionCode.equals("SIN", ignoreCase = true)) {
                skippedSin++
                continue
            }
            val isV6 = item.ipAddress.contains(":")
            val net = if (isV6) item.ipAddress else ipToSlash24Prefix(item.ipAddress).ifEmpty { item.ipAddress }
            val curCnt = netCounts[net] ?: 0
            if (maxPerSlash24 > 0 && !isV6 && curCnt >= maxPerSlash24) {
                skippedSlash24++
                continue
            }
            netCounts[net] = curCnt + 1
            picked.add(item)
            if (item.regionCode.uppercase(Locale.US) in DE_COLOS) deCount++ else usCount++
        }
        return SmartFilterSelection(
            selected = picked,
            deCount = deCount,
            usCount = usCount,
            subnetCount = netCounts.size,
            skippedSin = skippedSin,
            skippedSlash24 = skippedSlash24,
            skippedSpeed = skippedSpeed,
            skippedLatency = skippedLatency
        )
    }

    /**
     * 从智能标准预选结果中截取自动 E2E 队列（至多 maxCount 个）
     */
    fun selectAutoE2eTargets(
        smartSelection: SmartFilterSelection,
        maxCount: Int = AUTO_E2E_MAX_COUNT
    ): List<SpeedTestResult> {
        if (maxCount <= 0 || smartSelection.selected.isEmpty()) return emptyList()
        return smartSelection.selected.take(maxCount)
    }

    /**
     * 构造符合 Worker /report 契约的 JSON 载荷（严守 edge_only 边界：IPv4 不得伪造 e2e_verified）
     */
    fun buildReportPayload(
        cfg: Config,
        network: String,
        isp: String,
        v4Chunk: List<DualPortOutcome>,
        v6Chunk: List<DualPortOutcome>,
        failedChunk: List<DualPortOutcome>,
        totalAttempted: Int,
        hasPublicV6: Boolean
    ): JSONObject {
        val report = JSONObject()
        report.put("device", cfg.device)
        report.put("isp", isp)
        report.put("network", network)
        report.put("has_v6", hasPublicV6)

        val j4 = JSONArray()
        v4Chunk.take(WORKER_BATCH_V4).forEach { r ->
            j4.put(JSONObject().apply {
                put("ip", r.ip)
                put("rtt_443", round(r.rtt443 * 10.0) / 10.0)
                put("rtt_8443", round(r.rtt8443 * 10.0) / 10.0)
                put("region", r.region)
                put("colo", r.colo.ifEmpty { r.region })
                put("speed_mbps", round(r.speedMbps * 100.0) / 100.0)
                if (r.e2eVerified && r.e2eMbps > 0.0) {
                    put("e2e_verified", true)
                    put("e2e_mbps", round(r.e2eMbps * 100.0) / 100.0)
                    if (r.e2eTtfbMs > 0.0) put("e2e_ttfb", round(r.e2eTtfbMs * 10.0) / 10.0)
                }
            })
        }

        val j6 = JSONArray()
        v6Chunk.take(WORKER_BATCH_V6).forEach { r ->
            j6.put(JSONObject().apply {
                put("ip", r.ip)
                put("rtt_443", round(r.rtt443 * 10.0) / 10.0)
                put("rtt_8443", round(r.rtt8443 * 10.0) / 10.0)
                put("region", r.region)
                put("colo", r.colo.ifEmpty { r.region })
                put("speed_mbps", round(r.speedMbps * 100.0) / 100.0)
                if (r.e2eVerified && r.e2eMbps > 0.0) {
                    put("e2e_verified", true)
                    put("e2e_mbps", round(r.e2eMbps * 100.0) / 100.0)
                    if (r.e2eTtfbMs > 0.0) put("e2e_ttfb", round(r.e2eTtfbMs * 10.0) / 10.0)
                }
            })
        }

        val jf = JSONArray()
        val failRatio = failedChunk.size.toDouble() / max(1, totalAttempted)
        val circuitTripped = failRatio >= 0.75 && totalAttempted >= 10
        failedChunk.filter { !circuitTripped || it.reason == "cf_1034" }.take(25).forEach { r ->
            jf.put(JSONObject().apply {
                put("ip", r.ip)
                put("reason", r.reason)
            })
        }

        report.put("ipv4", j4)
        report.put("ipv6", j6)
        report.put("failed", jf)
        return report
    }

    /**
     * 按 Worker 单次上限 (20 IPv4 / 10 IPv6) 拆分为多个增量上传批次
     */
    fun splitIntoReportBatches(
        v4List: List<DualPortOutcome>,
        v6List: List<DualPortOutcome>
    ): List<Pair<List<DualPortOutcome>, List<DualPortOutcome>>> {
        val v4Batches = if (v4List.isEmpty()) 0 else ((v4List.size + WORKER_BATCH_V4 - 1) / WORKER_BATCH_V4)
        val v6Batches = if (v6List.isEmpty()) 0 else ((v6List.size + WORKER_BATCH_V6 - 1) / WORKER_BATCH_V6)
        val count = max(v4Batches, v6Batches)
        if (count == 0) return emptyList()
        return (0 until count).map { idx ->
            val v4From = idx * WORKER_BATCH_V4
            val v4Chunk = if (v4From < v4List.size) v4List.subList(v4From, minOf(v4List.size, v4From + WORKER_BATCH_V4)) else emptyList()
            val v6From = idx * WORKER_BATCH_V6
            val v6Chunk = if (v6From < v6List.size) v6List.subList(v6From, minOf(v6List.size, v6From + WORKER_BATCH_V6)) else emptyList()
            v4Chunk to v6Chunk
        }
    }

    private fun postSingleBatch(
        cfg: Config,
        report: JSONObject
    ): String {
        val url = URL("${cfg.reportBase}/report?key=${cfg.authKey}")
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 9000
        conn.readTimeout = 9000
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.setRequestProperty("User-Agent", "EdgeProbe-CFST/2.4")
        conn.outputStream.use { os: OutputStream ->
            os.write(report.toString().toByteArray(StandardCharsets.UTF_8))
        }
        val code = conn.responseCode
        val stream = if (code < 400) conn.inputStream else conn.errorStream
        val body = stream?.let { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() }.orEmpty()
        return "HTTP $code: $body"
    }

    private fun postReportInBatches(
        cfg: Config,
        network: String,
        isp: String,
        v4Ok: List<DualPortOutcome>,
        v6Ok: List<DualPortOutcome>,
        failed: List<DualPortOutcome>,
        totalAttempted: Int,
        hasPublicV6: Boolean,
        onStatus: ((String) -> Unit)? = null
    ): String {
        val batches = splitIntoReportBatches(v4Ok, v6Ok)
        if (batches.isEmpty()) {
            if (failed.isEmpty()) return "无有效结果可上报"
            val payload = buildReportPayload(cfg, network, isp, emptyList(), emptyList(), failed, totalAttempted, hasPublicV6)
            return postSingleBatch(cfg, payload)
        }
        var lastResp = ""
        batches.forEachIndexed { idx, (v4Chunk, v6Chunk) ->
            if (batches.size > 1) {
                onStatus?.invoke("分批上报 ${idx + 1}/${batches.size} (IPv4 ${v4Chunk.size} / IPv6 ${v6Chunk.size})...")
            }
            val chunkFailed = if (idx == 0) failed else emptyList()
            val chunkTotal = if (idx == 0) totalAttempted else (v4Chunk.size + v6Chunk.size)
            val payload = buildReportPayload(cfg, network, isp, v4Chunk, v6Chunk, chunkFailed, chunkTotal, hasPublicV6)
            lastResp = postSingleBatch(cfg, payload)
            if (idx + 1 < batches.size) {
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                }
            }
        }
        val batchTip = if (batches.size > 1) "分${batches.size}批完成 | " else ""
        return "$batchTip$lastResp"
    }

    /**
     * 对优选产出的结果按需补做 443 WS + 8443 XHTTP + DE/US SNI 校验并按 20/10 自动分批上报云端
     */
    suspend fun verifyAndReportBatch(
        context: Context,
        cfstResults: List<SpeedTestResult>,
        onStatus: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val cfg = loadConfig(context)
        if (!cfg.autoUpload) return@withContext "自动上报已关闭"
        if (cfstResults.isEmpty()) return@withContext "无有效测速结果可上报"

        val v4Limit = cfg.maxUploadV4.coerceIn(1, 60)
        val v6Limit = cfg.maxUploadV6.coerceIn(0, 20)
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
            return@withContext "请先在配置中填写或粘贴导入 EdgeNode 端点与密钥"
        }

        val alreadyVerified = candidates.filter { it.dualPortVerified && it.rtt443 > 0.0 && it.rtt8443 > 0.0 }
        val needVerify = candidates.filter { !(it.dualPortVerified && it.rtt443 > 0.0 && it.rtt8443 > 0.0) }

        val outcomes = mutableListOf<DualPortOutcome>()
        alreadyVerified.forEach { item ->
            val colo = item.regionCode.trim().uppercase(Locale.US)
            val region = if (colo.isNotEmpty() && colo != "CF" && colo != "N/A") coloToRegion(colo) else "DE"
            outcomes.add(
                DualPortOutcome(
                    ip = item.ipAddress,
                    ok = true,
                    rtt443 = item.rtt443,
                    rtt8443 = item.rtt8443,
                    region = region,
                    colo = colo.ifEmpty { region },
                    reason = "ok",
                    speedMbps = if (item.e2eVerified && item.e2eMbps > 0.0) item.e2eMbps else item.speedMbps,
                    e2eVerified = item.e2eVerified,
                    e2eMbps = item.e2eMbps,
                    e2eTtfbMs = item.e2eTtfbMs
                )
            )
        }

        if (needVerify.isNotEmpty()) {
            onStatus("正在执行 EdgeNode 双端口校验 (0/${needVerify.size})...")
            val factory = createTrustAllSslFactory()
            val sem = Semaphore(8)
            var done = 0
            val verifiedOutcomes = coroutineScope {
                needVerify.map { item ->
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
                                res.speedMbps = round((item.downloadSpeed * 8.0) * 100.0) / 100.0
                            }
                            done++
                            onStatus("正在执行 EdgeNode 双端口校验 ($done/${needVerify.size})...")
                            res
                        }
                    }
                }.awaitAll()
            }
            outcomes.addAll(verifiedOutcomes)
        }

        val rawV4Ok = outcomes.filter { it.ok && !it.ip.contains(":") }
            .sortedWith(compareBy<DualPortOutcome>({ if (it.speedMbps >= 2.0) 0 else 1 }, { -it.speedMbps }, { it.avgRtt }))
        val (filteredV4, droppedCnt) = if (isManualSelection) (rawV4Ok to 0) else filterByMinSpeed(rawV4Ok, cfg.minSpeedMbps)
        val v4Ok = if (isManualSelection) filteredV4 else selectBalancedVerifyTargets(filteredV4, cfg.maxUploadV4.coerceIn(1, 60))
        val v6Ok = outcomes.filter { it.ok && it.ip.contains(":") }.sortedBy { it.avgRtt }
            .let { if (isManualSelection) it else it.take(cfg.maxUploadV6.coerceIn(0, 20)) }
        val failed = outcomes.filter { !it.ok }

        if (v4Ok.isEmpty() && v6Ok.isEmpty() && failed.isEmpty()) {
            return@withContext "双端口校验无可用节点"
        }

        val dropMsg = if (droppedCnt > 0) " (剔除${droppedCnt}个<${cfg.minSpeedMbps}Mbps)" else ""
        onStatus("正在分批上报 ${v4Ok.size} IPv4 / ${v6Ok.size} IPv6$dropMsg ...")
        val net = detectNetworkType(context)
        val detectedIsp = detectIsp(context)
        val isp = if (detectedIsp != "UNKNOWN") detectedIsp else lastVerifiedIsp
        val hasV6 = !cfg.ipv4OnlySaveData && hasPublicIpv6()
        val resp = postReportInBatches(cfg, net, isp, v4Ok, v6Ok, failed, candidates.size, hasV6, onStatus)
        "双端口通过 ${v4Ok.size + v6Ok.size}/${candidates.size} [isp=$isp]$dropMsg -> $resp"
    }

    /**
     * 云端池一键集中复测模式：拉取 /candidates?scope=full（默认全量主力池）-> 高并发双端口快检 -> 全量 300KB 摸底 -> 可选分批上报
     */
    suspend fun runCloudPoolProbe(
        context: Context,
        scope: String = "full",
        skipAutoUpload: Boolean = false,
        onProgress: (Int, Int, String, String) -> Unit
    ): Pair<List<SpeedTestResult>, String> = withContext(Dispatchers.IO) {
        val cfg = loadConfig(context)
        if (cfg.reportBase.isBlank() || cfg.authKey.isBlank()) {
            return@withContext emptyList<SpeedTestResult>() to "请先在配置中填写或粘贴导入上报端点与密钥"
        }
        val cleanScope = if (scope.equals("peak", ignoreCase = true)) "peak" else if (scope.equals("full", ignoreCase = true)) "full" else ""
        onProgress(0, 1, "", if (cleanScope.isNotEmpty()) "正在拉取云端全量主力池 (scope=$cleanScope)..." else "正在拉取云端候选池 & 坟场待复测...")

        val snap = fetchCloudPoolSnapshot(context, scope = cleanScope)
        val hasV6 = !cfg.ipv4OnlySaveData && hasPublicIpv6()
        val allIps = LinkedHashSet<String>()
        allIps.addAll(snap.ipv4)
        if (hasV6) allIps.addAll(snap.ipv6)
        if (cleanScope.isEmpty()) {
            allIps.addAll(snap.graveyardRetry.filter { hasV6 || !it.contains(":") })
        }

        val ipList = allIps.toList()
        if (ipList.isEmpty()) return@withContext emptyList<SpeedTestResult>() to "云端候选池为空"

        val factory = createTrustAllSslFactory()
        val sem = Semaphore(16)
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
                            wsPath = snap.wsPath,
                            xhPath = snap.xhPath
                        )
                        done++
                        onProgress(done, ipList.size, ip, "云端全量双端口快检 ($done/${ipList.size})...")
                        res
                    }
                }
            }.awaitAll()
        }

        val v4Ok = outcomes.filter { it.ok && !it.ip.contains(":") }.sortedBy { it.avgRtt }.toMutableList()
        val v6Ok = outcomes.filter { it.ok && it.ip.contains(":") }.sortedBy { it.avgRtt }
        val failed = outcomes.filter { !it.ok }

        val topForSpeed = if (cleanScope.isNotEmpty()) v4Ok else v4Ok.take(12)
        if (topForSpeed.isNotEmpty()) {
            val spdSem = Semaphore(8)
            var spdDone = 0
            val probeBytes = if (cleanScope.isNotEmpty()) 300_000 else 500_000
            coroutineScope {
                topForSpeed.map { item ->
                    async {
                        spdSem.withPermit {
                            item.speedMbps = probeCfSpeedBytes(factory, item.ip, sizeBytes = probeBytes, timeoutMs = 5500)
                            spdDone++
                            onProgress(spdDone, topForSpeed.size, item.ip, "云端存活 IP 带宽摸底 ($spdDone/${topForSpeed.size})...")
                        }
                    }
                }.awaitAll()
            }
            v4Ok.sortWith(compareBy<DualPortOutcome>({ if (it.speedMbps >= 2.0) 0 else 1 }, { -it.speedMbps }, { it.avgRtt }))
        }

        val (filteredV4, droppedCnt) = filterByMinSpeed(v4Ok, cfg.minSpeedMbps)
        val net = detectNetworkType(context)
        val detectedIsp = detectIsp(context)
        val isp = if (detectedIsp != "UNKNOWN") detectedIsp else lastVerifiedIsp
        val respMsg = if (!skipAutoUpload && cfg.autoUpload) {
            onProgress(1, 1, "", "正在分批自动上报云端...")
            postReportInBatches(cfg, net, isp, filteredV4, v6Ok, failed, ipList.size, hasV6)
        } else if (skipAutoUpload) {
            "等待 E2E 复核"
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
                regionCode = r.colo.ifEmpty { r.region },
                dualPortVerified = true,
                rtt443 = round(r.rtt443 * 10.0) / 10.0,
                rtt8443 = round(r.rtt8443 * 10.0) / 10.0,
                sourceTag = if (cleanScope.isNotEmpty()) "全量复测" else "云端"
            )
        }
        val v6Tag = if (hasV6) "IPv4+IPv6" else "仅IPv4(无公网V6已跳过)"
        val dropTag = if (droppedCnt > 0) " | 剔除${droppedCnt}个<${cfg.minSpeedMbps}Mbps" else ""
        val summary = "云端池[$v6Tag] 通过 ${filteredV4.size + v6Ok.size}/${ipList.size}$dropTag | 上报: $respMsg"
        uiResults to summary
    }
}
