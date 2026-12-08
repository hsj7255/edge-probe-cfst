package com.cfst.app.viewmodel

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cfst.app.edgenode.AppUpdater
import com.cfst.app.edgenode.EdgeNodeReporter
import com.cfst.app.model.SpeedTestResult
import com.cfst.app.speedtest.SpeedTestEngine
import com.cfst.app.utils.IpRangeParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * 测速 ViewModel
 */
class SpeedTestViewModel(private val application: Application) : ViewModel() {
    
    // 测速引擎
    private val engine = SpeedTestEngine()
    
    // 内置 IPv4 IP 范围
    private val builtInIpv4Ranges = """173.245.48.0/20
103.21.244.0/22
103.22.200.0/22
103.31.4.0/22
141.101.64.0/18
108.162.192.0/18
190.93.240.0/20
188.114.96.0/20
197.234.240.0/22
162.159.0.0/16
104.16.0.0/12
172.64.0.0/17
172.64.128.0/18
172.64.192.0/19
172.64.224.0/22
172.64.229.0/24
172.64.230.0/23
172.64.232.0/21
172.64.240.0/21
172.64.248.0/21
172.65.0.0/16
172.66.0.0/16
172.67.0.0/16
131.0.72.0/22""".trimIndent()
    
    // 内置 IPv6 IP 范围
    private val builtInIpv6Ranges = """2400:cb00:2049::/48
2400:cb00:f00e::/48
2606:4700::/32
2606:4700:10::/48
2606:4700:130::/48
2606:4700:3000::/48
2606:4700:3001::/48
2606:4700:3002::/48
2606:4700:3003::/48
2606:4700:3004::/48
2606:4700:3005::/48
2606:4700:3006::/48
2606:4700:3007::/48
2606:4700:3008::/48
2606:4700:3009::/48
2606:4700:3010::/48
2606:4700:3011::/48
2606:4700:3012::/48
2606:4700:3013::/48
2606:4700:3014::/48
2606:4700:3015::/48
2606:4700:3016::/48
2606:4700:3017::/48
2606:4700:3018::/48
2606:4700:3019::/48
2606:4700:3020::/48
2606:4700:3021::/48
2606:4700:3022::/48
2606:4700:3023::/48
2606:4700:3024::/48
2606:4700:3025::/48
2606:4700:3026::/48
2606:4700:3027::/48
2606:4700:3028::/48
2606:4700:3029::/48
2606:4700:3030::/48
2606:4700:3031::/48
2606:4700:3032::/48
2606:4700:3033::/48
2606:4700:3034::/48
2606:4700:3035::/48
2606:4700:3036::/48
2606:4700:3037::/48
2606:4700:3038::/48
2606:4700:3039::/48
2606:4700:a0::/48
2606:4700:a1::/48
2606:4700:a8::/48
2606:4700:a9::/48
2606:4700:a::/48
2606:4700:b::/48
2606:4700:c::/48
2606:4700:d0::/48
2606:4700:d1::/48
2606:4700:d::/48
2606:4700:e0::/48
2606:4700:e1::/48
2606:4700:e2::/48
2606:4700:e3::/48
2606:4700:e4::/48
2606:4700:e5::/48
2606:4700:e6::/48
2606:4700:e7::/48
2606:4700:e::/48
2606:4700:f1::/48
2606:4700:f2::/48
2606:4700:f3::/48
2606:4700:f4::/48
2606:4700:f5::/48
2606:4700:f::/48
2803:f800:50::/48
2803:f800:51::/48
2a06:98c1:3100::/48
2a06:98c1:3101::/48
2a06:98c1:3102::/48
2a06:98c1:3103::/48
2a06:98c1:3104::/48
2a06:98c1:3105::/48
2a06:98c1:3106::/48
2a06:98c1:3107::/48
2a06:98c1:3108::/48
2a06:98c1:3109::/48
2a06:98c1:310a::/48
2a06:98c1:310b::/48
2a06:98c1:310c::/48
2a06:98c1:310d::/48
2a06:98c1:310e::/48
2a06:98c1:310f::/48
2a06:98c1:3120::/48
2a06:98c1:3121::/48
2a06:98c1:3122::/48
2a06:98c1:3123::/48
2a06:98c1:3200::/48
2a06:98c1:50::/48
2a06:98c1:51::/48
2a06:98c1:54::/48
2a06:98c1:58::/48""".trimIndent()
    
    // UI 状态
    private val _isTesting = MutableStateFlow(false)
    val isTesting: StateFlow<Boolean> = _isTesting.asStateFlow()
    
    private val _progress = MutableStateFlow(SpeedTestEngine.TestProgress(0, 100, "", ""))
    val progress: StateFlow<SpeedTestEngine.TestProgress> = _progress.asStateFlow()
    
    private val _results = MutableStateFlow<List<SpeedTestResult>>(emptyList())
    val results: StateFlow<List<SpeedTestResult>> = _results.asStateFlow()
    
    private val _statusMessage = MutableStateFlow("")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()
    
    // 配置状态
    private val _testCount = MutableStateFlow(100)
    val testCount: StateFlow<Int> = _testCount.asStateFlow()
    
    private val _pingCount = MutableStateFlow(3)
    val pingCount: StateFlow<Int> = _pingCount.asStateFlow()

    private val _maxConcurrentPings = MutableStateFlow(8)
    val maxConcurrentPings: StateFlow<Int> = _maxConcurrentPings.asStateFlow()
    
    private val _enableDownloadTest = MutableStateFlow(true)
    val enableDownloadTest: StateFlow<Boolean> = _enableDownloadTest.asStateFlow()
    
    private val _speedLimit = MutableStateFlow(0.0)
    val speedLimit: StateFlow<Double> = _speedLimit.asStateFlow()
    
    private val _latencyLimit = MutableStateFlow(0.0)
    val latencyLimit: StateFlow<Double> = _latencyLimit.asStateFlow()
    
    // 新增配置状态
    private val _downloadTestCount = MutableStateFlow(30)
    val downloadTestCount: StateFlow<Int> = _downloadTestCount.asStateFlow()

    private val _downloadDuration = MutableStateFlow(10)
    val downloadDuration: StateFlow<Int> = _downloadDuration.asStateFlow()

    private val _useProxy = MutableStateFlow(false)
    val useProxy: StateFlow<Boolean> = _useProxy.asStateFlow()
    
    private val _proxyUrl = MutableStateFlow("")
    val proxyUrl: StateFlow<String> = _proxyUrl.asStateFlow()
    
    private val _useIpv6 = MutableStateFlow(false)
    val useIpv6: StateFlow<Boolean> = _useIpv6.asStateFlow()

    private val _useSpecifiedIpSegments = MutableStateFlow(false)
    val useSpecifiedIpSegments: StateFlow<Boolean> = _useSpecifiedIpSegments.asStateFlow()

    private val _availableIpSegments = MutableStateFlow<List<String>>(emptyList())
    val availableIpSegments: StateFlow<List<String>> = _availableIpSegments.asStateFlow()

    private val _selectedSpecifiedIpSegments = MutableStateFlow<Set<String>>(emptySet())
    val selectedSpecifiedIpSegments: StateFlow<Set<String>> = _selectedSpecifiedIpSegments.asStateFlow()
    
    // 新增配置状态：结果排序方式
    private val _sortByLatency = MutableStateFlow(false)
    val sortByLatency: StateFlow<Boolean> = _sortByLatency.asStateFlow()

    // 统一配置状态：目标域名/节点连通性校验（由用户配置或导入）
    private val _enableTargetProbe = MutableStateFlow(false)
    val enableTargetProbe: StateFlow<Boolean> = _enableTargetProbe.asStateFlow()

    private val _targetDomain = MutableStateFlow("")
    val targetDomain: StateFlow<String> = _targetDomain.asStateFlow()

    private val _targetWsPath = MutableStateFlow("/ws")
    val targetWsPath: StateFlow<String> = _targetWsPath.asStateFlow()

    enum class ProbePreset { FAST, DEEP_WIFI }

    // EdgeNode 自动上报配置状态与手动勾选状态
    private val _edgeConfig = MutableStateFlow(EdgeNodeReporter.Config())
    val edgeConfig: StateFlow<EdgeNodeReporter.Config> = _edgeConfig.asStateFlow()

    private val _selectedIps = MutableStateFlow<Set<String>>(emptySet())
    val selectedIps: StateFlow<Set<String>> = _selectedIps.asStateFlow()

    private val _probePreset = MutableStateFlow(ProbePreset.FAST)
    val probePreset: StateFlow<ProbePreset> = _probePreset.asStateFlow()

    private val _stage1Only = MutableStateFlow(false)
    val stage1Only: StateFlow<Boolean> = _stage1Only.asStateFlow()

    private val _coloFilter = MutableStateFlow("ALL")
    val coloFilter: StateFlow<String> = _coloFilter.asStateFlow()

    private val _cloudLibCount = MutableStateFlow<Int?>(null)
    val cloudLibCount: StateFlow<Int?> = _cloudLibCount.asStateFlow()

    private val _envBanner = MutableStateFlow("正在检测网络环境...")
    val envBanner: StateFlow<String> = _envBanner.asStateFlow()

    private val _steadySizeMb = MutableStateFlow(1)
    val steadySizeMb: StateFlow<Int> = _steadySizeMb.asStateFlow()

    private val _useMBps = MutableStateFlow(false)
    val useMBps: StateFlow<Boolean> = _useMBps.asStateFlow()

    // App 内更新检查与下载安装状态
    private val _updateInfo = MutableStateFlow<AppUpdater.UpdateInfo?>(null)
    val updateInfo: StateFlow<AppUpdater.UpdateInfo?> = _updateInfo.asStateFlow()
    private val _updateDownloading = MutableStateFlow(false)
    val updateDownloading: StateFlow<Boolean> = _updateDownloading.asStateFlow()
    private val _updateProgress = MutableStateFlow(0)
    val updateProgress: StateFlow<Int> = _updateProgress.asStateFlow()
    private val _updateMessage = MutableStateFlow("")
    val updateMessage: StateFlow<String> = _updateMessage.asStateFlow()
    
    // IP 范围 - 默认使用内置 IPv4
    private var ipRanges: List<IpRangeParser.IpRange> = IpRangeParser.parseIpFile(builtInIpv4Ranges)
    
    // 历史记录相关
    private val _historyRecords = MutableStateFlow<List<List<SpeedTestResult>>>(emptyList())
    val historyRecords: StateFlow<List<List<SpeedTestResult>>> = _historyRecords.asStateFlow()
    
    // GitHub 原始 URL
    private val githubRawUrl = "https://raw.githubusercontent.com/XIU2/CloudflareSpeedTest/master/"

    // 镜像网站前缀列表（用于拼接在 GitHub URL 前面）
    // 注意：这些镜像可能会失效，如果失效请手动更新或使用自定义镜像
    private val mirrorPrefixes = listOf(
        // 原来的 4 个
        "https://ghps.cc/",
        "https://gh-proxy.com/",
        "https://ghfast.top/",
        "https://ghproxy.vip/",
        // 新增的 4 个
        "https://ghproxy.cc/",
        "https://ghproxy.net/",
        "https://ghproxy.click/"
    )
    
    companion object {
        // 本地存储 IP 和版本信息的键
        private const val IP_FILE_KEY = "ip_file_content"
        private const val IP_VERSION_KEY = "ip_version_info"
        private const val IP_UPDATE_TIME_KEY = "ip_update_time"
        private const val IPV4_FILE_KEY = "ipv4_file_content"
        private const val IPV6_FILE_KEY = "ipv6_file_content"
        private const val IPV4_UPDATE_TIME_KEY = "ipv4_update_time"
        private const val IPV6_UPDATE_TIME_KEY = "ipv6_update_time"
        private const val CLOUDFLARE_IPV4_URL = "https://www.cloudflare.com/ips-v4"
        private const val CLOUDFLARE_IPV6_URL = "https://www.cloudflare.com/ips-v6"
        // 历史记录相关键
        private const val HISTORY_RECORDS_KEY = "history_records"
        // 全量配置持久化键
        private const val PREF_TEST_COUNT = "pref_test_count"
        private const val PREF_PING_COUNT = "pref_ping_count"
        private const val PREF_MAX_CONCURRENT_PINGS = "pref_max_concurrent_pings"
        private const val PREF_ENABLE_DOWNLOAD_TEST = "pref_enable_download_test"
        private const val PREF_DOWNLOAD_TEST_COUNT = "pref_download_test_count"
        private const val PREF_DOWNLOAD_DURATION = "pref_download_duration"
        private const val PREF_SPEED_LIMIT = "pref_speed_limit"
        private const val PREF_LATENCY_LIMIT = "pref_latency_limit"
        private const val PREF_USE_PROXY = "pref_use_proxy"
        private const val PREF_PROXY_URL = "pref_proxy_url"
        private const val PREF_USE_IPV6 = "pref_use_ipv6"
        private const val PREF_ENABLE_TARGET_PROBE = "pref_enable_target_probe"
        private const val PREF_TARGET_DOMAIN = "pref_target_domain"
        private const val PREF_TARGET_WS_PATH = "pref_target_ws_path"
        private const val PREF_USE_MBPS = "pref_use_mbps"
        
        /**
         * ViewModel Factory
         */
        fun createFactory(application: Application): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    if (modelClass.isAssignableFrom(SpeedTestViewModel::class.java)) {
                        return SpeedTestViewModel(application) as T
                    }
                    throw IllegalArgumentException("Unknown ViewModel class")
                }
            }
        }
    }
    
    init {
        // 延迟初始化，避免在构造函数中访问 SharedPreferences
        viewModelScope.launch {
            // 应用启动时加载本地 IP 列表
            loadLocalIpRanges()
            // 应用启动时加载历史记录
            loadHistoryRecords()
            _edgeConfig.value = EdgeNodeReporter.loadConfig(application)
            // 应用启动时加载全量持久化配置
            try {
                val prefs = application.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
                _testCount.value = prefs.getInt(PREF_TEST_COUNT, 100)
                _pingCount.value = prefs.getInt(PREF_PING_COUNT, 3)
                _maxConcurrentPings.value = prefs.getInt(PREF_MAX_CONCURRENT_PINGS, 8)
                _enableDownloadTest.value = prefs.getBoolean(PREF_ENABLE_DOWNLOAD_TEST, true)
                _downloadTestCount.value = prefs.getInt(PREF_DOWNLOAD_TEST_COUNT, 30)
                _downloadDuration.value = prefs.getInt(PREF_DOWNLOAD_DURATION, 10)
                _speedLimit.value = prefs.getFloat(PREF_SPEED_LIMIT, 0f).toDouble()
                _latencyLimit.value = prefs.getFloat(PREF_LATENCY_LIMIT, 0f).toDouble()
                _useProxy.value = prefs.getBoolean(PREF_USE_PROXY, false)
                _proxyUrl.value = prefs.getString(PREF_PROXY_URL, "") ?: ""
                _useIpv6.value = prefs.getBoolean(PREF_USE_IPV6, false)
                _enableTargetProbe.value = prefs.getBoolean(PREF_ENABLE_TARGET_PROBE, _edgeConfig.value.deDomain.isNotBlank())
                _targetDomain.value = prefs.getString(PREF_TARGET_DOMAIN, _edgeConfig.value.deDomain) ?: _edgeConfig.value.deDomain
                _targetWsPath.value = prefs.getString(PREF_TARGET_WS_PATH, _edgeConfig.value.wsPath) ?: _edgeConfig.value.wsPath
                _useMBps.value = prefs.getBoolean(PREF_USE_MBPS, false)
            } catch (e: Exception) {
                // 忽略读取错误
            }
            checkAppUpdate(silent = true)
            refreshEnvBanner()
            
            // 监听排序方式变化，重新排序当前结果
            _sortByLatency.collect { sortByLatency ->
                val currentResults = _results.value
                if (currentResults.isNotEmpty()) {
                    val sortedResults = if (sortByLatency) {
                        currentResults.sortedBy { it.avgLatency }
                    } else {
                        currentResults.sortedByDescending { it.downloadSpeed }
                    }
                    _results.value = sortedResults
                }
            }
        }
    }
    
    /**
     * 更新测试数量
     */
    private fun savePref(action: (android.content.SharedPreferences.Editor) -> Unit) {
        try {
            val prefs = application.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            val editor = prefs.edit()
            action(editor)
            editor.apply()
        } catch (e: Exception) {
            // 忽略持久化错误
        }
    }

    fun updateTestCount(count: Int) {
        _testCount.value = count
        savePref { it.putInt(PREF_TEST_COUNT, count) }
    }

    fun updatePingCount(count: Int) {
        _pingCount.value = count
        savePref { it.putInt(PREF_PING_COUNT, count) }
    }

    fun updateMaxConcurrentPings(count: Int) {
        _maxConcurrentPings.value = count
        savePref { it.putInt(PREF_MAX_CONCURRENT_PINGS, count) }
    }

    fun updateEnableDownloadTest(enabled: Boolean) {
        _enableDownloadTest.value = enabled
        savePref { it.putBoolean(PREF_ENABLE_DOWNLOAD_TEST, enabled) }
    }

    fun updateSpeedLimit(limit: Double) {
        _speedLimit.value = limit
        savePref { it.putFloat(PREF_SPEED_LIMIT, limit.toFloat()) }
    }

    fun updateLatencyLimit(limit: Double) {
        _latencyLimit.value = limit
        savePref { it.putFloat(PREF_LATENCY_LIMIT, limit.toFloat()) }
    }

    fun updateDownloadTestCount(count: Int) {
        _downloadTestCount.value = count
        savePref { it.putInt(PREF_DOWNLOAD_TEST_COUNT, count) }
    }

    fun updateDownloadDuration(seconds: Int) {
        _downloadDuration.value = seconds
        savePref { it.putInt(PREF_DOWNLOAD_DURATION, seconds) }
    }

    fun updateUseProxy(use: Boolean) {
        _useProxy.value = use
        savePref { it.putBoolean(PREF_USE_PROXY, use) }
    }

    fun updateProxyUrl(url: String) {
        _proxyUrl.value = url
        savePref { it.putString(PREF_PROXY_URL, url) }
    }

    fun updateEnableTargetProbe(enabled: Boolean) {
        _enableTargetProbe.value = enabled
        savePref { it.putBoolean(PREF_ENABLE_TARGET_PROBE, enabled) }
    }

    fun updateTargetDomain(domain: String) {
        _targetDomain.value = domain
        savePref { it.putString(PREF_TARGET_DOMAIN, domain) }
    }

    fun updateTargetWsPath(path: String) {
        _targetWsPath.value = path
        savePref { it.putString(PREF_TARGET_WS_PATH, path) }
    }

    fun updateProbePreset(preset: ProbePreset) {
        _probePreset.value = preset
    }

    fun updateStage1Only(enabled: Boolean) {
        _stage1Only.value = enabled
    }

    fun updateColoFilter(colo: String) {
        _coloFilter.value = colo
    }

    fun updateSteadySizeMb(mb: Int) {
        _steadySizeMb.value = if (mb >= 2) 2 else 1
    }

    fun toggleSpeedUnit() {
        val next = !_useMBps.value
        _useMBps.value = next
        savePref { it.putBoolean(PREF_USE_MBPS, next) }
    }

    fun refreshEnvBanner() {
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = _edgeConfig.value
            val net = when (EdgeNodeReporter.detectNetworkType(application)) {
                "wifi" -> "Wi-Fi"
                "5g_cellular" -> "5G"
                "ethernet" -> "有线"
                else -> "未知网络"
            }
            val vpnOn = EdgeNodeReporter.isVpnActive(application)
            val bypassText = when {
                !vpnOn -> "直连就绪"
                cfg.flclashBypassConfigured -> "FlClash已配绕过"
                else -> "VPN开启(需绕过)"
            }
            val v6Text = if (cfg.ipv4OnlySaveData) "仅IPv4(省流)" else if (EdgeNodeReporter.hasPublicIpv6()) "双栈V4+V6" else "仅IPv4"
            val snap = EdgeNodeReporter.fetchCloudPoolSnapshot(application)
            if (snap.libraryCount > 0) _cloudLibCount.value = snap.libraryCount
            val libStr = _cloudLibCount.value?.let { "库 $it" } ?: "库待拉取"
            _envBanner.value = "$net · $v6Text · $bypassText · $libStr"
        }
    }

    fun updateEdgeConfig(cfg: EdgeNodeReporter.Config) {
        EdgeNodeReporter.saveConfig(application, cfg)
        val saved = EdgeNodeReporter.loadConfig(application)
        _edgeConfig.value = saved
        if (saved.deDomain.isNotBlank()) {
            _targetDomain.value = saved.deDomain
            _targetWsPath.value = saved.wsPath
            _enableTargetProbe.value = true
            savePref {
                it.putString(PREF_TARGET_DOMAIN, saved.deDomain)
                    .putString(PREF_TARGET_WS_PATH, saved.wsPath)
                    .putBoolean(PREF_ENABLE_TARGET_PROBE, true)
            }
        }
        refreshEnvBanner()
    }

    fun importEdgeConfigJson(rawJson: String): Boolean {
        return try {
            val saved = EdgeNodeReporter.importConfigFromJson(application, rawJson)
            updateEdgeConfig(saved)
            _statusMessage.value = "配置 JSON 导入成功！"
            true
        } catch (e: Exception) {
            _statusMessage.value = "导入失败：JSON 格式无效 (${e.message})"
            false
        }
    }

    fun exportEdgeConfigJson(): String {
        return EdgeNodeReporter.exportConfigToJson(_edgeConfig.value)
    }

    fun checkAppUpdate(silent: Boolean = false) {
        viewModelScope.launch {
            if (!silent) _statusMessage.value = "正在检查 GitHub 最新版本..."
            val res = AppUpdater.checkLatestRelease(application)
            res.onSuccess { info ->
                if (info.hasUpdate) {
                    _updateInfo.value = info
                    _updateMessage.value = "发现新版本 ${info.versionName}（当前 v${AppUpdater.getCurrentVersionName(application)}）"
                } else if (!silent) {
                    _statusMessage.value = "当前已是最新版本 (v${AppUpdater.getCurrentVersionName(application)})"
                }
            }.onFailure { err ->
                if (!silent) {
                    _statusMessage.value = "检查更新失败：${err.message}"
                }
            }
        }
    }

    fun dismissUpdateDialog() {
        if (!_updateDownloading.value) {
            _updateInfo.value = null
            _updateProgress.value = 0
            _updateMessage.value = ""
        }
    }

    fun downloadAndInstallUpdate() {
        val info = _updateInfo.value ?: return
        if (_updateDownloading.value) return
        viewModelScope.launch {
            _updateDownloading.value = true
            _updateProgress.value = 0
            _updateMessage.value = "正在下载 ${info.versionName}..."
            val res = AppUpdater.downloadApk(application, info.apkUrl) { pct ->
                _updateProgress.value = pct
            }
            _updateDownloading.value = false
            res.onSuccess { file ->
                _updateMessage.value = "下载完成，正在拉起系统安装器..."
                _updateInfo.value = null
                AppUpdater.installApk(application, file)
            }.onFailure { err ->
                _updateMessage.value = "下载失败：${err.message}"
            }
        }
    }

    fun toggleSelectIp(ip: String) {
        val cur = _selectedIps.value.toMutableSet()
        if (!cur.add(ip)) cur.remove(ip)
        _selectedIps.value = cur
    }

    fun clearSelectedIps() {
        _selectedIps.value = emptySet()
    }

    private fun visibleResultsPool(): List<SpeedTestResult> {
        val cf = _coloFilter.value
        return if (cf == "ALL") _results.value else _results.value.filter { it.regionCode.equals(cf, ignoreCase = true) }
    }

    fun selectAllIps() {
        _selectedIps.value = visibleResultsPool().map { it.ipAddress }.toSet()
    }

    fun invertSelectedIps() {
        val cur = _selectedIps.value
        _selectedIps.value = visibleResultsPool().map { it.ipAddress }.filter { it !in cur }.toSet()
    }

    fun selectByCriteria(minInputSpeed: Double?, maxLatencyMs: Double?) {
        val pool = visibleResultsPool()
        val isMBps = _useMBps.value
        val minMbps = if (minInputSpeed != null && minInputSpeed > 0.0) {
            if (isMBps) minInputSpeed * 8.0 else minInputSpeed
        } else null
        val matched = pool.filter { item ->
            val spdOk = minMbps == null || item.speedMbps >= minMbps
            val latOk = maxLatencyMs == null || maxLatencyMs <= 0.0 || (item.avgLatency > 0 && item.avgLatency <= maxLatencyMs)
            spdOk && latOk
        }.map { it.ipAddress }.toSet()
        _selectedIps.value = matched
        val unitLabel = if (isMBps) "MB/s" else "Mbps"
        val spdLabel = if (minInputSpeed != null && minInputSpeed > 0.0) "≥${String.format("%.2f", minInputSpeed)}$unitLabel" else "不限速"
        val latLabel = if (maxLatencyMs != null && maxLatencyMs > 0.0) "≤${maxLatencyMs.toInt()}ms" else "不限延迟"
        _statusMessage.value = "按 [$spdLabel · $latLabel] 选中 ${matched.size}/${pool.size} 个 IP"
    }

    fun selectBySpeedThreshold(minMbps: Double) {
        selectByCriteria(minMbps, null)
    }

    fun selectByLatency(maxLatencyMs: Double) {
        selectByCriteria(null, maxLatencyMs)
    }

    fun selectTopN(n: Int = 10) {
        val matched = visibleResultsPool().take(n).map { it.ipAddress }.toSet()
        _selectedIps.value = matched
        _statusMessage.value = "已选中前 ${matched.size} 个最优 IP"
    }

    fun uploadSelectedIps(onlyAboveMinSpeed: Boolean = false) {
        if (_isTesting.value) return
        val minM = _edgeConfig.value.minSpeedMbps
        val rawSelected = _results.value.filter { it.ipAddress in _selectedIps.value }
        val selected = if (onlyAboveMinSpeed && minM > 0.0) {
            rawSelected.filter { it.speedMbps >= minM }
        } else {
            rawSelected
        }
        if (selected.isEmpty()) {
            _statusMessage.value = if (onlyAboveMinSpeed) "所选 IP 均低于 ${String.format("%.1f", minM)} Mbps，已取消上传" else "请先勾选要上传的 IP"
            return
        }
        viewModelScope.launch {
            _isTesting.value = true
            try {
                _statusMessage.value = "正在校验直连出口..."
                val check = withContext(Dispatchers.IO) {
                    EdgeNodeReporter.verifyDirectConnection(application, _edgeConfig.value)
                }
                if (!check.ok) {
                    _statusMessage.value = check.errorMessage
                    return@launch
                }
                val msg = EdgeNodeReporter.verifyAndReportSelected(application, selected) { st ->
                    _statusMessage.value = st
                }
                _statusMessage.value = "手动上传 ${selected.size} 个 | $msg"
                _selectedIps.value = emptySet()
            } catch (e: Exception) {
                _statusMessage.value = "手动上传失败：${e.message}"
            } finally {
                _isTesting.value = false
            }
        }
    }

    fun testSelectedBandwidth() {
        val selected = _results.value.filter { it.ipAddress in _selectedIps.value }
        if (selected.isEmpty()) {
            _statusMessage.value = "请先勾选要测带宽的 IP"
            return
        }
        runBandwidthRetest(selected, "已完成 ${selected.size} 个选中 IP 的稳态带宽实测")
    }

    fun testSingleIpBandwidth(ip: String) {
        val target = _results.value.firstOrNull { it.ipAddress == ip } ?: return
        runBandwidthRetest(listOf(target), "已完成 $ip 的单点带宽实测")
    }

    private fun runBandwidthRetest(targets: List<SpeedTestResult>, donePrefix: String) {
        if (_isTesting.value || targets.isEmpty()) return
        viewModelScope.launch {
            _isTesting.value = true
            try {
                _statusMessage.value = "正在校验直连出口..."
                val check = withContext(Dispatchers.IO) {
                    EdgeNodeReporter.verifyDirectConnection(application, _edgeConfig.value)
                }
                if (!check.ok) {
                    _statusMessage.value = check.errorMessage
                    return@launch
                }
                val steadyBytes = if (_steadySizeMb.value >= 2) 2_000_000 else 1_000_000
                engine.testSelectedBandwidth(
                    selectedItems = targets,
                    steadyBytes = steadyBytes,
                    onProgress = { p ->
                        _progress.value = p
                        _statusMessage.value = p.status
                    },
                    onComplete = { updated ->
                        val updatedMap = updated.associateBy { it.ipAddress }
                        val merged = _results.value.map { updatedMap[it.ipAddress] ?: it }
                        val sorted = if (_sortByLatency.value) merged.sortedBy { it.avgLatency } else merged.sortedByDescending { it.downloadSpeed }
                        _results.value = sorted
                        _statusMessage.value = donePrefix
                    }
                )
            } catch (e: Exception) {
                _statusMessage.value = "带宽实测失败：${e.message}"
            } finally {
                _isTesting.value = false
            }
        }
    }
    
    /**
     * 加载自定义 IP 文件内容
     */
    fun loadIpRanges(content: String) {
        val parsedRanges = IpRangeParser.parseIpFile(content)
        ipRanges = parsedRanges
        _availableIpSegments.value = extractIpSegments(content)
        trimSelectedSpecifiedIpSegments()
        _statusMessage.value = "已加载 ${ipRanges.size} 个 IP 段"
    }

    fun updateUseSpecifiedIpSegments(enabled: Boolean) {
        _useSpecifiedIpSegments.value = enabled
    }

    fun toggleSpecifiedIpSegment(segment: String) {
        val updated = _selectedSpecifiedIpSegments.value.toMutableSet()
        if (!updated.add(segment)) {
            updated.remove(segment)
        }
        _selectedSpecifiedIpSegments.value = updated
    }

    fun clearSpecifiedIpSegments() {
        _selectedSpecifiedIpSegments.value = emptySet()
    }

    fun selectAllSpecifiedIpSegments() {
        _selectedSpecifiedIpSegments.value = _availableIpSegments.value.toSet()
    }
    
    /**
     * 加载历史记录
     */
    private fun loadHistoryRecords() {
        viewModelScope.launch {
            try {
                val sharedPreferences = application.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
                val historyJson = sharedPreferences.getString(HISTORY_RECORDS_KEY, "[]") ?: "[]"
                
                val gson = com.google.gson.Gson()
                val type = com.google.gson.reflect.TypeToken.getParameterized(List::class.java, String::class.java).type
                val jsonStringList = gson.fromJson<List<String>>(historyJson, type)
                
                val historyRecords = jsonStringList.mapNotNull { jsonStr ->
                    try {
                        val resultType = com.google.gson.reflect.TypeToken.getParameterized(List::class.java, SpeedTestResult::class.java).type
                        gson.fromJson<List<SpeedTestResult>>(jsonStr, resultType)
                    } catch (e: Exception) {
                        null
                    }
                }
                _historyRecords.value = historyRecords
            } catch (e: Exception) {
                _historyRecords.value = emptyList()
            }
        }
    }

    /**
     * 保存历史记录到本地存储
     */
    private fun saveHistoryRecordsToStorage() {
        viewModelScope.launch {
            try {
                val gson = com.google.gson.Gson()
                val jsonStringList = _historyRecords.value.map { recordList ->
                    gson.toJson(recordList)
                }
                val historyJson = gson.toJson(jsonStringList)
                val sharedPreferences = application.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
                with(sharedPreferences.edit()) {
                    putString(HISTORY_RECORDS_KEY, historyJson)
                    apply()
                }
            } catch (e: Exception) {
                _statusMessage.value = "保存历史记录失败：${e.message}"
            }
        }
    }

    /**
     * 保存当前测速结果到历史记录
     */
    fun saveCurrentResultsToHistory() {
        val currentResults = _results.value
        if (currentResults.isNotEmpty()) {
            val newHistory = _historyRecords.value.toMutableList()
            newHistory.add(0, currentResults)
            if (newHistory.size > 100) {
                newHistory.removeLast()
            }
            _historyRecords.value = newHistory
            _statusMessage.value = "已保存本次测速结果到历史记录 (${_historyRecords.value.size} 条)"
            saveHistoryRecordsToStorage()
        }
    }

    /**
     * 删除指定索引的历史记录
     */
    fun deleteHistoryRecord(index: Int) {
        if (index >= 0 && index < _historyRecords.value.size) {
            val newHistory = _historyRecords.value.toMutableList()
            newHistory.removeAt(index)
            _historyRecords.value = newHistory
            _statusMessage.value = "已删除历史记录，剩余 ${_historyRecords.value.size} 条记录"
            saveHistoryRecordsToStorage()
        }
    }

    /**
     * 清空所有历史记录
     */
    fun clearAllHistoryRecords() {
        _historyRecords.value = emptyList()
        _statusMessage.value = "已清空所有历史记录"
        saveHistoryRecordsToStorage()
    }

    /**
     * 获取最新一次的历史记录
     */
    fun getLatestHistoryRecord(): List<SpeedTestResult>? {
        return _historyRecords.value.firstOrNull()
    }
    
    /**
     * 更新是否使用 IPv6
     */
    fun updateUseIpv6(use: Boolean) {
        _useIpv6.value = use
        _useSpecifiedIpSegments.value = false
        _selectedSpecifiedIpSegments.value = emptySet()
        savePref { it.putBoolean(PREF_USE_IPV6, use) }
    }

    /**
     * 一键恢复全部设置为官方推荐默认值
     */
    fun resetToDefaultSettings() {
        _testCount.value = 100
        _pingCount.value = 3
        _maxConcurrentPings.value = 8
        _enableDownloadTest.value = true
        _downloadTestCount.value = 30
        _downloadDuration.value = 10
        _speedLimit.value = 0.0
        _latencyLimit.value = 0.0
        _useProxy.value = false
        _proxyUrl.value = ""
        _useIpv6.value = false
        _useSpecifiedIpSegments.value = false
        _selectedSpecifiedIpSegments.value = emptySet()
        _enableTargetProbe.value = false
        _targetDomain.value = ""
        _targetWsPath.value = ""

        savePref { editor ->
            editor.putInt(PREF_TEST_COUNT, 100)
            editor.putInt(PREF_PING_COUNT, 3)
            editor.putInt(PREF_MAX_CONCURRENT_PINGS, 8)
            editor.putBoolean(PREF_ENABLE_DOWNLOAD_TEST, true)
            editor.putInt(PREF_DOWNLOAD_TEST_COUNT, 30)
            editor.putInt(PREF_DOWNLOAD_DURATION, 10)
            editor.putFloat(PREF_SPEED_LIMIT, 0f)
            editor.putFloat(PREF_LATENCY_LIMIT, 0f)
            editor.putBoolean(PREF_USE_PROXY, false)
            editor.putString(PREF_PROXY_URL, "")
            editor.putBoolean(PREF_USE_IPV6, false)
            editor.putBoolean(PREF_ENABLE_TARGET_PROBE, false)
            editor.putString(PREF_TARGET_DOMAIN, "")
            editor.putString(PREF_TARGET_WS_PATH, "")
        }

        loadLocalIpRanges()
        _statusMessage.value = "已恢复默认推荐设置"
        Toast.makeText(application, "已恢复默认推荐设置", Toast.LENGTH_SHORT).show()
    }

    /**
     * 获取镜像网站列表（返回完整 URL）
     */
    fun getMirrorSites(): List<String> {
        return mirrorPrefixes.map { ensureEndsWithSlash(it) + githubRawUrl }
    }

    /**
     * 更新结果排序方式
     */
    fun updateSortByLatency(sortByLatency: Boolean) {
        _sortByLatency.value = sortByLatency
    }

    private fun extractIpSegments(content: String): List<String> {
        return content.replace("\uFEFF", "")
            .lines()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
    }

    private fun trimSelectedSpecifiedIpSegments() {
        val available = _availableIpSegments.value.toSet()
        _selectedSpecifiedIpSegments.value = _selectedSpecifiedIpSegments.value.filterTo(linkedSetOf()) {
            it in available
        }
    }

    private fun getDefaultIpContent(): String {
        return if (_useIpv6.value) builtInIpv6Ranges else builtInIpv4Ranges
    }

    private fun getCurrentIpCacheKey(): String {
        return if (_useIpv6.value) IPV6_FILE_KEY else IPV4_FILE_KEY
    }

    private fun getCurrentUpdateTimeKey(): String {
        return if (_useIpv6.value) IPV6_UPDATE_TIME_KEY else IPV4_UPDATE_TIME_KEY
    }

    private fun applyIpContent(content: String) {
        ipRanges = IpRangeParser.parseIpFile(content)
        _availableIpSegments.value = extractIpSegments(content)
        trimSelectedSpecifiedIpSegments()
    }
    
    /**
     * 从本地存储获取 IP 范围
     */
    fun loadLocalIpRanges() {
        try {
            val sharedPreferences = application.getSharedPreferences("ip_cache", Context.MODE_PRIVATE)
            val updateTime = sharedPreferences.getString(getCurrentUpdateTimeKey(), "") ?:
                sharedPreferences.getString(IP_UPDATE_TIME_KEY, "") ?: ""
            val defaultContent = getDefaultIpContent()
            val localContent = sharedPreferences.getString(getCurrentIpCacheKey(), null)
                ?: sharedPreferences.getString(IP_FILE_KEY, defaultContent)
                ?: defaultContent

            applyIpContent(localContent)

            _statusMessage.value = if (updateTime.isNotEmpty()) {
                "已加载本地 ${if (_useIpv6.value) "IPv6" else "IPv4"} 列表 (更新于：$updateTime)"
            } else {
                "已加载默认 ${if (_useIpv6.value) "IPv6" else "IPv4"} 列表 ${ipRanges.size} 个 IP 段"
            }
        } catch (e: Exception) {
            applyIpContent(getDefaultIpContent())
            _statusMessage.value = "加载 ${if (_useIpv6.value) "IPv6" else "IPv4"} 列表失败，使用默认列表 ${ipRanges.size} 个 IP 段"
        }
    }

    fun fetchCloudflareIpRanges() {
        viewModelScope.launch {
            try {
                val ipVersion = if (_useIpv6.value) "IPv6" else "IPv4"
                val requestUrl = if (_useIpv6.value) CLOUDFLARE_IPV6_URL else CLOUDFLARE_IPV4_URL
                _statusMessage.value = "正在从 Cloudflare 获取最新 $ipVersion 地址..."

                val client = OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                val content = fetchContent(client, requestUrl)
                val normalizedContent = content
                    ?.trim()
                    ?.split(Regex("\\s+"))
                    ?.filter { it.isNotBlank() }
                    ?.joinToString("\n")
                    .orEmpty()
                val parsedRanges = IpRangeParser.parseIpFile(normalizedContent)

                if (normalizedContent.isBlank() || parsedRanges.isEmpty()) {
                    val msg = "从 Cloudflare 获取 $ipVersion 地址失败：返回内容无效"
                    _statusMessage.value = msg
                    Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()
                    return@launch
                }

                applyIpContent(normalizedContent)
                val updateTime = java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm",
                    java.util.Locale.getDefault()
                ).format(java.util.Date())

                val sharedPreferences = application.getSharedPreferences("ip_cache", Context.MODE_PRIVATE)
                with(sharedPreferences.edit()) {
                    putString(getCurrentIpCacheKey(), normalizedContent)
                    putString(getCurrentUpdateTimeKey(), updateTime)
                    apply()
                }

                val msg = "已从 Cloudflare 获取 ${parsedRanges.size} 个 $ipVersion IP 段"
                _statusMessage.value = msg
                Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                val msg = "从 Cloudflare 获取最新 IP 失败：${e.message}"
                _statusMessage.value = msg
                Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }
    
    /**
     * 从 GitHub 获取最新的 IP 地址并存储到本地
     */
    fun fetchGithubIpRanges() {
        viewModelScope.launch {
            try {
                _statusMessage.value = "正在从 GitHub 获取最新 IP 地址..."

                val clientBuilder = OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                
                // 注意：这里的代理设置是为 HTTP 代理准备的
                // 但镜像网址本身是 HTTPS，所以代理设置可能不适用
                if (_proxyUrl.value.isNotEmpty() && _useProxy.value) {
                    try {
                        val proxyParts = _proxyUrl.value.split(":")
                        if (proxyParts.size >= 2) {
                            val proxyHost = proxyParts[0].removePrefix("http://").removePrefix("https://")
                            val proxyPort = proxyParts[1].toIntOrNull() ?: 8080
                            val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(proxyHost, proxyPort))
                            clientBuilder.proxy(proxy)
                        }
                    } catch (e: Exception) {
                        // 忽略代理设置错误，继续使用直连
                    }
                }
                val client = clientBuilder.build()

                val fileName = if (_useIpv6.value) "ipv6.txt" else "ip.txt"
                var githubContent: String? = null
                var lastError: String? = null

                val urlsToTry = mutableListOf<String>()

                if (_useProxy.value && _proxyUrl.value.isNotBlank()) {
                    buildMirrorRequestUrl(_proxyUrl.value, fileName)?.let { customUrl ->
                        urlsToTry.add(customUrl)
                        _statusMessage.value = "尝试从自定义镜像获取：$customUrl"
                    }
                }

                mirrorPrefixes.mapNotNull { buildMirrorRequestUrl(it, fileName) }
                    .forEach { urlsToTry.add(it) }

                urlsToTry.add("${githubRawUrl}${fileName}")

                val uniqueUrls = urlsToTry.filter { it.isNotBlank() }.distinct()

                // 依次尝试每个 URL
                for (url in uniqueUrls) {
                    try {
                        val content = fetchContent(client, url)
                        if (!content.isNullOrEmpty()) {
                            val trimmedContent = content.trim()
                            if (trimmedContent.startsWith("<!DOCTYPE", ignoreCase = true) ||
                                trimmedContent.startsWith("<html", ignoreCase = true) ||
                                trimmedContent.startsWith("<!--")) {
                                lastError = "镜像返回 HTML 页面，可能访问受限"
                                continue
                            }

                            // 直接解析检查是否包含真正的 IP
                            val parsedRanges = IpRangeParser.parseIpFile(content)
                            if (parsedRanges.isNotEmpty()) {
                                githubContent = content
                                break
                            } else {
                                lastError = "返回内容格式不正确，并未解析到有效 IP 列表"
                            }
                        }
                    } catch (e: Exception) {
                        lastError = "请求失败：${e.message}"
                    }
                }

                if (!githubContent.isNullOrEmpty()) {
                    val resolvedContent = githubContent ?: ""
                    val sharedPreferences = application.getSharedPreferences("ip_cache", Context.MODE_PRIVATE)
                    // 根据 IPv4/IPv6 选择对应的本地缓存内容进行比较
                    val localContent = sharedPreferences.getString(getCurrentIpCacheKey(), null)
                        ?: sharedPreferences.getString(IP_FILE_KEY, getDefaultIpContent())
                        ?: getDefaultIpContent()

                    // 解析 GitHub 获取的内容
                    val parsedRanges = IpRangeParser.parseIpFile(resolvedContent)

                    if (parsedRanges.isNotEmpty()) {
                        // 解析成功，检查是否需要更新
                        if (resolvedContent.trim() != localContent.trim()) {
                            applyIpContent(resolvedContent)

                            val updateTime = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                            val msg = "已从 GitHub 获取 ${parsedRanges.size} 个 IP 段，已保存到本地"
                            _statusMessage.value = msg
                            Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()

                            with(sharedPreferences.edit()) {
                                putString(getCurrentIpCacheKey(), resolvedContent)
                                putString(getCurrentUpdateTimeKey(), updateTime)
                                apply()
                            }
                        } else {
                            val msg = "IP 列表已是最新版本，无需更新"
                            _statusMessage.value = msg
                            Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        // 解析失败，说明获取的内容格式不正确
                        val msg = "从 GitHub 获取 IP 地址失败：内容格式不正确（非 CIDR 格式）"
                        _statusMessage.value = msg
                        Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val msg = "从 GitHub 获取 IP 地址失败：${lastError ?: "无法访问任何源"}"
                    _statusMessage.value = "$msg\n建议：1.检查网络 2.切换镜像 3.使用自定义镜像"
                    Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                val msg = "从 GitHub 获取 IP 地址失败：${e.message}"
                _statusMessage.value = msg
                Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 获取内容的辅助函数
     */
    private suspend fun fetchContent(client: OkHttpClient, url: String): String? {
        return try {
            val request = Request.Builder()
                .url(url)
                .build()
            
            val response = withContext(Dispatchers.IO) {
                client.newCall(request).execute()
            }
            
            if (response.isSuccessful) {
                response.body?.string()
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun ensureEndsWithSlash(value: String): String {
        var normalized = value.trim()
        if (normalized.isEmpty()) return ""
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            normalized = "https://" + normalized.removePrefix("//")
        }
        normalized = normalized.replace("\\", "/")
        return if (normalized.endsWith("/")) normalized else "$normalized/"
    }

    private fun buildMirrorRequestUrl(prefix: String, fileName: String): String? {
        if (prefix.isBlank()) return null
        val normalized = ensureEndsWithSlash(prefix)
        return if (normalized.contains("raw.githubusercontent.com")) {
            normalized + fileName
        } else {
            normalized + githubRawUrl + fileName
        }
    }
    
    /**
     * 一键测速优选（融合云端池巡检 + 公开优选源 + 新段探索 + 四级漏斗）
     */
    fun startTest() {
        if (_isTesting.value) return

        viewModelScope.launch {
            _isTesting.value = true
            _results.value = emptyList()
            _selectedIps.value = emptySet()
            _coloFilter.value = "ALL"

            try {
                val cfg = _edgeConfig.value
                _statusMessage.value = "1s 防呆自检：校验直连出口..."
                val check = withContext(Dispatchers.IO) {
                    EdgeNodeReporter.verifyDirectConnection(application, cfg)
                }
                if (!check.ok) {
                    _statusMessage.value = check.errorMessage
                    _isTesting.value = false
                    return@launch
                }

                val netType = EdgeNodeReporter.detectNetworkType(application)
                val hasV6 = !cfg.ipv4OnlySaveData && EdgeNodeReporter.hasPublicIpv6()
                val isDeep = _probePreset.value == ProbePreset.DEEP_WIFI

                _statusMessage.value = "正在聚合云端库、坟场复活与公开优选种子 (${check.isp})..."
                val cloudSnap = EdgeNodeReporter.fetchCloudPoolSnapshot(application)
                if (cloudSnap.libraryCount > 0) _cloudLibCount.value = cloudSnap.libraryCount
                val publicSeeds = EdgeNodeReporter.fetchPublicOptimizedSeeds(includeIpv6 = hasV6)

                val seedList = LinkedHashSet<String>()
                seedList.addAll(cloudSnap.ipv4)
                seedList.addAll(cloudSnap.graveyardRetry.filter { hasV6 || !it.contains(":") })
                if (hasV6) seedList.addAll(cloudSnap.ipv6)
                seedList.addAll(publicSeeds)

                val activeIpRanges = if (_useSpecifiedIpSegments.value) {
                    val selectedSegments = _availableIpSegments.value.filter { it in _selectedSpecifiedIpSegments.value }
                    if (selectedSegments.isEmpty()) {
                        _statusMessage.value = "请先选择至少一个指定 IP 段"
                        _isTesting.value = false
                        return@launch
                    }
                    IpRangeParser.parseIpFile(selectedSegments.joinToString("\n"))
                } else if (hasV6) {
                    val sharedPreferences = application.getSharedPreferences("ip_cache", Context.MODE_PRIVATE)
                    val v6Text = sharedPreferences.getString(IPV6_FILE_KEY, builtInIpv6Ranges) ?: builtInIpv6Ranges
                    ipRanges + IpRangeParser.parseIpFile(v6Text)
                } else {
                    ipRanges
                }

                val targetTotal = if (isDeep) 260 else maxOf(80, _testCount.value)
                val funnelConfig = SpeedTestEngine.FunnelConfig(
                    targetCount = targetTotal,
                    pingCount = _pingCount.value.coerceIn(2, 4),
                    pingTimeout = 1000,
                    maxConcurrentPings = _maxConcurrentPings.value.coerceIn(8, 20),
                    maxConcurrentDownloads = 6,
                    minSpeedMbps = cfg.minSpeedMbps,
                    enableHotChase = isDeep && netType == "wifi",
                    steadyBytes = if (_steadySizeMb.value >= 2) 2_000_000 else 1_000_000,
                    steadyTopN = if (isDeep) 18 else 14,
                    stage1Only = _stage1Only.value
                )

                val dualLabel = if (hasV6) "双栈 V4+V6" else if (cfg.ipv4OnlySaveData) "仅 IPv4(省流)" else "仅 IPv4(无公网V6)"
                _statusMessage.value = "四级漏斗启动 [$dualLabel · ${check.isp}] 种子 ${seedList.size} + 抽样至 $targetTotal..."

                engine.startFunnelTest(
                    seedIps = seedList.toList(),
                    ipRanges = activeIpRanges,
                    config = funnelConfig,
                    onProgress = { progress ->
                        _progress.value = progress
                        _statusMessage.value = progress.status
                    },
                    onSnapshot = { snapList ->
                        val sorted = if (_sortByLatency.value) snapList.sortedBy { it.avgLatency } else snapList.sortedByDescending { it.downloadSpeed }
                        _results.value = sorted
                    },
                    onComplete = { finalResults ->
                        val sortedResults = if (_sortByLatency.value) {
                            finalResults.sortedBy { it.avgLatency }
                        } else {
                            finalResults.sortedByDescending { it.downloadSpeed }
                        }
                        _results.value = sortedResults
                        val minM = cfg.minSpeedMbps
                        val preselect = if (minM > 0.0) {
                            sortedResults.filter { it.speedMbps >= minM }.map { it.ipAddress }.toSet()
                        } else {
                            sortedResults.map { it.ipAddress }.toSet()
                        }
                        _selectedIps.value = preselect
                        saveCurrentResultsToHistory()
                        refreshEnvBanner()

                        if (!_stage1Only.value && sortedResults.isNotEmpty() && cfg.autoUpload) {
                            viewModelScope.launch {
                                try {
                                    val reportMsg = EdgeNodeReporter.verifyAndReportBatch(application, sortedResults) { st ->
                                        _statusMessage.value = st
                                    }
                                    _statusMessage.value = "四级漏斗完成 ${sortedResults.size} 个 [$dualLabel] | $reportMsg"
                                } catch (ex: Exception) {
                                    _statusMessage.value = "测速 ${sortedResults.size} 个 | 自动上报失败: ${ex.message}"
                                } finally {
                                    _isTesting.value = false
                                }
                            }
                        } else {
                            _isTesting.value = false
                            _statusMessage.value = if (_stage1Only.value) {
                                "第 1 级完成 (${sortedResults.size} 存活)，可按地区筛选后点「测选中带宽」"
                            } else if (sortedResults.isNotEmpty()) {
                                "四级漏斗完成，保留 ${sortedResults.size} 个优胜 IP（已预选 ${_selectedIps.value.size} 个，可确认上传）"
                            } else {
                                "测速完成，未找到可用 IP"
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                _isTesting.value = false
                _statusMessage.value = "测速失败：${e.message}"
            }
        }
    }
    
    /**
     * 停止测速
     */
    fun stopTest() {
        engine.stopTest()
        _statusMessage.value = "正在停止测速..."
    }
    
    /**
     * 复制 IP 到剪贴板
     */
    fun copyIp(ip: String) {
        val clipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("IP Address", ip)
        clipboard.setPrimaryClip(clip)
        Toast.makeText(application, "已复制：$ip", Toast.LENGTH_SHORT).show()
    }
    
    /**
     * 导出结果为 CSV
     */
    fun exportResults(): String {
        val builder = StringBuilder()
        builder.appendLine(SpeedTestResult.getCsvHeader())
        _results.value.forEach { result ->
            builder.appendLine(result.toCsvString())
        }
        return builder.toString()
    }
    
    /**
     * 获取最佳 IP
     */
    fun getBestIp(): SpeedTestResult? {
        return _results.value.firstOrNull()
    }

    /**
     * 清空当前测速结果
     */
    fun clearResults() {
        if (!_isTesting.value) {
            _results.value = emptyList()
            _selectedIps.value = emptySet()
            _statusMessage.value = "已清空测速结果"
        }
    }
}
