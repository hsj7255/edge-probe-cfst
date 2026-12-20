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
import com.cfst.app.edgenode.XrayE2eVerifier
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.round

/**
 * 测速与筛选协调 ViewModel（对齐 PC 控制台与四段式挖掘）
 */
class SpeedTestViewModel(private val application: Application) : ViewModel() {

    private val engine = SpeedTestEngine()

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

    enum class ProbePreset { FAST, DEEP_WIFI, IPV6_SPECIAL }

    private val e2eStopFlag = AtomicBoolean(false)

    private val _isTesting = MutableStateFlow(false)
    val isTesting: StateFlow<Boolean> = _isTesting.asStateFlow()

    private val _progress = MutableStateFlow(SpeedTestEngine.TestProgress(0, 100, "", ""))
    val progress: StateFlow<SpeedTestEngine.TestProgress> = _progress.asStateFlow()

    private val _results = MutableStateFlow<List<SpeedTestResult>>(emptyList())
    val results: StateFlow<List<SpeedTestResult>> = _results.asStateFlow()

    private val _statusMessage = MutableStateFlow("")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    // 精简后的核心探测参数
    private val _testCount = MutableStateFlow(120)
    val testCount: StateFlow<Int> = _testCount.asStateFlow()

    private val _pingCount = MutableStateFlow(2)
    val pingCount: StateFlow<Int> = _pingCount.asStateFlow()

    private val _maxConcurrentPings = MutableStateFlow(24)
    val maxConcurrentPings: StateFlow<Int> = _maxConcurrentPings.asStateFlow()

    private val _steadySizeMb = MutableStateFlow(1)
    val steadySizeMb: StateFlow<Int> = _steadySizeMb.asStateFlow()

    private val _useIpv6 = MutableStateFlow(false)
    val useIpv6: StateFlow<Boolean> = _useIpv6.asStateFlow()

    private val _useSpecifiedIpSegments = MutableStateFlow(false)
    val useSpecifiedIpSegments: StateFlow<Boolean> = _useSpecifiedIpSegments.asStateFlow()

    private val _availableIpSegments = MutableStateFlow<List<String>>(emptyList())
    val availableIpSegments: StateFlow<List<String>> = _availableIpSegments.asStateFlow()

    private val _selectedSpecifiedIpSegments = MutableStateFlow<Set<String>>(emptySet())
    val selectedSpecifiedIpSegments: StateFlow<Set<String>> = _selectedSpecifiedIpSegments.asStateFlow()

    private val _sortByLatency = MutableStateFlow(false)
    val sortByLatency: StateFlow<Boolean> = _sortByLatency.asStateFlow()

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

    private val _useMBps = MutableStateFlow(false)
    val useMBps: StateFlow<Boolean> = _useMBps.asStateFlow()

    private val _updateInfo = MutableStateFlow<AppUpdater.UpdateInfo?>(null)
    val updateInfo: StateFlow<AppUpdater.UpdateInfo?> = _updateInfo.asStateFlow()
    private val _updateDownloading = MutableStateFlow(false)
    val updateDownloading: StateFlow<Boolean> = _updateDownloading.asStateFlow()
    private val _updateProgress = MutableStateFlow(0)
    val updateProgress: StateFlow<Int> = _updateProgress.asStateFlow()
    private val _updateMessage = MutableStateFlow("")
    val updateMessage: StateFlow<String> = _updateMessage.asStateFlow()

    private var ipRanges: List<IpRangeParser.IpRange> = IpRangeParser.parseIpFile(builtInIpv4Ranges)

    private val _historyRecords = MutableStateFlow<List<List<SpeedTestResult>>>(emptyList())
    val historyRecords: StateFlow<List<List<SpeedTestResult>>> = _historyRecords.asStateFlow()

    companion object {
        private const val IP_FILE_KEY = "ip_file_content"
        private const val IP_UPDATE_TIME_KEY = "ip_update_time"
        private const val IPV4_FILE_KEY = "ipv4_file_content"
        private const val IPV6_FILE_KEY = "ipv6_file_content"
        private const val IPV4_UPDATE_TIME_KEY = "ipv4_update_time"
        private const val IPV6_UPDATE_TIME_KEY = "ipv6_update_time"
        private const val CLOUDFLARE_IPV4_URL = "https://www.cloudflare.com/ips-v4"
        private const val CLOUDFLARE_IPV6_URL = "https://www.cloudflare.com/ips-v6"
        private const val HISTORY_RECORDS_KEY = "history_records"

        private const val PREF_TEST_COUNT = "pref_test_count"
        private const val PREF_PING_COUNT = "pref_ping_count"
        private const val PREF_MAX_CONCURRENT_PINGS = "pref_max_concurrent_pings"
        private const val PREF_STEADY_SIZE_MB = "pref_steady_size_mb"
        private const val PREF_USE_IPV6 = "pref_use_ipv6"
        private const val PREF_USE_MBPS = "pref_use_mbps"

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
        viewModelScope.launch {
            loadLocalIpRanges()
            loadHistoryRecords()
            _edgeConfig.value = EdgeNodeReporter.loadConfig(application)
            try {
                val prefs = application.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
                _testCount.value = prefs.getInt(PREF_TEST_COUNT, 120).coerceIn(40, 400)
                _pingCount.value = prefs.getInt(PREF_PING_COUNT, 2).coerceIn(1, 3)
                _maxConcurrentPings.value = prefs.getInt(PREF_MAX_CONCURRENT_PINGS, 24).coerceIn(8, 36)
                _steadySizeMb.value = if (prefs.getInt(PREF_STEADY_SIZE_MB, 1) >= 2) 2 else 1
                _useIpv6.value = prefs.getBoolean(PREF_USE_IPV6, false)
                _useMBps.value = prefs.getBoolean(PREF_USE_MBPS, false)
            } catch (_: Exception) {
            }
            checkAppUpdate(silent = true)
            refreshEnvBanner()

            _sortByLatency.collect { sortByLatency ->
                val currentResults = _results.value
                if (currentResults.isNotEmpty()) {
                    _results.value = sortResultList(currentResults, sortByLatency)
                }
            }
        }
    }

    private fun sortResultList(list: List<SpeedTestResult>, sortByLatency: Boolean): List<SpeedTestResult> {
        return if (sortByLatency) {
            list.sortedWith(compareBy<SpeedTestResult>({ if (it.avgLatency > 0.0) it.avgLatency else 99999.0 }, { -it.downloadSpeed }))
        } else {
            list.sortedWith(
                compareByDescending<SpeedTestResult> { it.dualPortVerified }
                    .thenByDescending { it.downloadSpeed }
                    .thenBy { if (it.avgLatency > 0.0) it.avgLatency else 99999.0 }
            )
        }
    }

    private fun savePref(action: (android.content.SharedPreferences.Editor) -> Unit) {
        try {
            val prefs = application.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            val editor = prefs.edit()
            action(editor)
            editor.apply()
        } catch (_: Exception) {
        }
    }

    fun updateTestCount(count: Int) {
        val safe = count.coerceIn(40, 400)
        _testCount.value = safe
        savePref { it.putInt(PREF_TEST_COUNT, safe) }
    }

    fun updatePingCount(count: Int) {
        val safe = count.coerceIn(1, 3)
        _pingCount.value = safe
        savePref { it.putInt(PREF_PING_COUNT, safe) }
    }

    fun updateMaxConcurrentPings(count: Int) {
        val safe = count.coerceIn(8, 36)
        _maxConcurrentPings.value = safe
        savePref { it.putInt(PREF_MAX_CONCURRENT_PINGS, safe) }
    }

    fun updateSteadySizeMb(mb: Int) {
        val safe = if (mb >= 2) 2 else 1
        _steadySizeMb.value = safe
        savePref { it.putInt(PREF_STEADY_SIZE_MB, safe) }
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
        _edgeConfig.value = EdgeNodeReporter.loadConfig(application)
        refreshEnvBanner()
    }

    fun updateAutoE2e(enabled: Boolean) {
        updateEdgeConfig(_edgeConfig.value.copy(autoE2e = enabled))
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

    fun selectBySpeedThreshold(minMbps: Double) {
        val pool = visibleResultsPool()
        val matched = pool.filter { it.speedMbps >= minMbps }.map { it.ipAddress }.toSet()
        _selectedIps.value = matched
        _statusMessage.value = "已按速率 ≥ ${String.format("%.1f", minMbps)} Mbps 选中 ${matched.size}/${pool.size} 个 IP"
    }

    fun selectByLatency(maxLatencyMs: Double) {
        val pool = visibleResultsPool()
        val matched = pool.filter { it.avgLatency > 0.0 && it.avgLatency <= maxLatencyMs }.map { it.ipAddress }.toSet()
        _selectedIps.value = matched
        _statusMessage.value = "已按延迟 ≤ ${maxLatencyMs.toInt()} ms 选中 ${matched.size}/${pool.size} 个 IP"
    }

    fun selectTopN(n: Int = 10) {
        val matched = visibleResultsPool().take(n).map { it.ipAddress }.toSet()
        _selectedIps.value = matched
        _statusMessage.value = "已选中前 ${matched.size} 个最优 IP"
    }

    /**
     * 对齐 PC 控制台 applyCustomFilter：保存筛选标准并一键按标准选出多样化优胜代表
     */
    fun applySmartFilter(
        minInputSpeed: Double,
        maxLatencyMs: Int,
        maxPerSlash24: Int,
        excludeSin: Boolean
    ) {
        val minMbps = if (_useMBps.value) minInputSpeed * 8.0 else minInputSpeed
        val updatedCfg = _edgeConfig.value.copy(
            filterMinSpeedMbps = minMbps.coerceAtLeast(0.0),
            filterMaxLatencyMs = maxLatencyMs.coerceAtLeast(0),
            filterMaxPerSlash24 = maxPerSlash24.coerceAtLeast(0),
            filterExcludeSin = excludeSin
        )
        EdgeNodeReporter.saveConfig(application, updatedCfg)
        _edgeConfig.value = EdgeNodeReporter.loadConfig(application)

        val pool = visibleResultsPool()
        val res = EdgeNodeReporter.selectBySmartFilter(
            results = pool,
            minMbps = updatedCfg.filterMinSpeedMbps,
            maxLatencyMs = updatedCfg.filterMaxLatencyMs,
            maxPerSlash24 = updatedCfg.filterMaxPerSlash24,
            excludeSin = updatedCfg.filterExcludeSin
        )
        _selectedIps.value = res.selected.map { it.ipAddress }.toSet()
        val v4Cnt = res.selected.count { !it.ipAddress.contains(":") }
        val v6Cnt = res.selected.size - v4Cnt
        val batchTip = if (v4Cnt > EdgeNodeReporter.WORKER_BATCH_V4 || v6Cnt > EdgeNodeReporter.WORKER_BATCH_V6) {
            " (自动分批)"
        } else ""
        val skipParts = mutableListOf<String>()
        if (res.skippedSin > 0) skipParts.add("SIN ${res.skippedSin}")
        if (res.skippedSlash24 > 0) skipParts.add("同/24 ${res.skippedSlash24}")
        if (res.skippedLatency > 0) skipParts.add("超延迟 ${res.skippedLatency}")
        if (res.skippedSpeed > 0) skipParts.add("低速 ${res.skippedSpeed}")
        val skipNote = if (skipParts.isNotEmpty()) " | 跳过: ${skipParts.joinToString(", ")}" else ""
        _statusMessage.value = "按标准选中 ${res.selected.size} 个 (DE:${res.deCount}/US:${res.usCount}/${res.subnetCount}段)$skipNote$batchTip"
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
                _statusMessage.value = "上传 ${selected.size} 个 | $msg"
                _selectedIps.value = emptySet()
            } catch (e: Exception) {
                _statusMessage.value = "手动上传失败：${e.message}"
            } finally {
                _isTesting.value = false
            }
        }
    }

    private data class E2eBatchSummary(
        val ran: Boolean,
        val passed: Int,
        val total: Int,
        val stopped: Boolean,
        val note: String
    )

    private suspend fun executeE2eVerificationBatch(
        targets: List<SpeedTestResult>,
        wsPathHint: String = "",
        statusPrefix: String = "本地 E2E"
    ): E2eBatchSummary {
        var cfg = EdgeNodeReporter.loadConfig(application)
        var wsPath = wsPathHint.ifBlank { cfg.wsPath }
        if (cfg.proxyUuid.isBlank()) {
            _statusMessage.value = "正在同步鉴权 proxy_uuid 与参数..."
            val snap = EdgeNodeReporter.fetchCloudPoolSnapshot(application)
            cfg = EdgeNodeReporter.loadConfig(application)
            if (snap.wsPath.isNotBlank()) wsPath = snap.wsPath
        }

        if (cfg.proxyUuid.isBlank()) {
            return E2eBatchSummary(
                ran = false,
                passed = 0,
                total = targets.size,
                stopped = false,
                note = "未获取到 proxy_uuid，已保持 edge_only"
            )
        }
        if (XrayE2eVerifier.resolveXrayBinary(application) == null) {
            return E2eBatchSummary(
                ran = false,
                passed = 0,
                total = targets.size,
                stopped = false,
                note = "当前设备架构未打包 libxray.so，已保持 edge_only"
            )
        }

        val verifier = XrayE2eVerifier(
            context = application,
            proxyUuid = cfg.proxyUuid,
            deDomain = cfg.deDomain,
            usDomain = cfg.usDomain,
            wsPath = wsPath
        )

        var passCount = 0
        val total = targets.size
        for ((idx, item) in targets.withIndex()) {
            if (e2eStopFlag.get()) break
            _progress.value = SpeedTestEngine.TestProgress(idx + 1, total, item.ipAddress, "$statusPrefix (${idx + 1}/$total)...")
            _statusMessage.value = "🔬 $statusPrefix (${idx + 1}/$total): ${item.ipAddress}..."

            val region = EdgeNodeReporter.resolveRegionForColo(item.regionCode)
            val res = verifier.verifyViaLocalProxy(item.ipAddress, region, timeoutMs = 5500)
            if (res.verified && res.e2eMbps > 0.0) {
                passCount++
                val updatedItem = item.copy(
                    downloadSpeed = round((res.e2eMbps / 8.0) * 100.0) / 100.0,
                    e2eVerified = true,
                    e2eMbps = res.e2eMbps,
                    e2eTtfbMs = res.e2eTtfbMs
                )
                _results.value = sortResultList(
                    _results.value.map { if (it.ipAddress == item.ipAddress) updatedItem else it },
                    _sortByLatency.value
                )
            } else {
                val failedItem = item.copy(
                    e2eVerified = false,
                    e2eMbps = 0.0,
                    e2eTtfbMs = res.e2eTtfbMs
                )
                _results.value = _results.value.map { if (it.ipAddress == item.ipAddress) failedItem else it }
            }
        }
        val stopped = e2eStopFlag.get()
        val note = if (stopped) {
            "已中止本地 E2E（已通过 $passCount 个）"
        } else {
            "本地 E2E $passCount/$total 通过"
        }
        return E2eBatchSummary(ran = true, passed = passCount, total = total, stopped = stopped, note = note)
    }

    fun verifySelectedE2e() {
        if (_isTesting.value) return
        val selected = _results.value.filter { it.ipAddress in _selectedIps.value }.take(EdgeNodeReporter.AUTO_E2E_MAX_COUNT)
        if (selected.isEmpty()) {
            _statusMessage.value = "请先勾选要跑本地 E2E 的 IP"
            return
        }
        viewModelScope.launch {
            _isTesting.value = true
            e2eStopFlag.set(false)
            try {
                _statusMessage.value = "正在检查直连环境与 E2E 内核..."
                val check = withContext(Dispatchers.IO) {
                    EdgeNodeReporter.verifyDirectConnection(application, _edgeConfig.value)
                }
                if (!check.ok) {
                    _statusMessage.value = check.errorMessage
                    return@launch
                }
                val summary = executeE2eVerificationBatch(selected, statusPrefix = "libxray 隔离 E2E")
                _statusMessage.value = if (summary.ran && !summary.stopped) {
                    "${summary.note}（可直接点「上传」转正入库）"
                } else {
                    summary.note
                }
            } catch (e: Exception) {
                _statusMessage.value = "本地 E2E 异常：${e.message}"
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
                        _results.value = sortResultList(merged, _sortByLatency.value)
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
                    } catch (_: Exception) {
                        null
                    }
                }
                _historyRecords.value = historyRecords
            } catch (_: Exception) {
                _historyRecords.value = emptyList()
            }
        }
    }

    private fun saveHistoryRecordsToStorage() {
        viewModelScope.launch {
            try {
                val gson = com.google.gson.Gson()
                val jsonStringList = _historyRecords.value.map { gson.toJson(it) }
                val historyJson = gson.toJson(jsonStringList)
                val sharedPreferences = application.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
                sharedPreferences.edit().putString(HISTORY_RECORDS_KEY, historyJson).apply()
            } catch (e: Exception) {
                _statusMessage.value = "保存历史记录失败：${e.message}"
            }
        }
    }

    fun saveCurrentResultsToHistory() {
        val currentResults = _results.value
        if (currentResults.isNotEmpty()) {
            val newHistory = _historyRecords.value.toMutableList()
            newHistory.add(0, currentResults)
            if (newHistory.size > 100) newHistory.removeLast()
            _historyRecords.value = newHistory
            saveHistoryRecordsToStorage()
        }
    }

    fun deleteHistoryRecord(index: Int) {
        if (index in _historyRecords.value.indices) {
            val newHistory = _historyRecords.value.toMutableList()
            newHistory.removeAt(index)
            _historyRecords.value = newHistory
            _statusMessage.value = "已删除历史记录，剩余 ${_historyRecords.value.size} 条记录"
            saveHistoryRecordsToStorage()
        }
    }

    fun clearAllHistoryRecords() {
        _historyRecords.value = emptyList()
        _statusMessage.value = "已清空所有历史记录"
        saveHistoryRecordsToStorage()
    }

    fun updateUseIpv6(use: Boolean) {
        _useIpv6.value = use
        _useSpecifiedIpSegments.value = false
        _selectedSpecifiedIpSegments.value = emptySet()
        savePref { it.putBoolean(PREF_USE_IPV6, use) }
    }

    fun resetToDefaultSettings() {
        _testCount.value = 120
        _pingCount.value = 2
        _maxConcurrentPings.value = 24
        _steadySizeMb.value = 1
        _useIpv6.value = false
        _useSpecifiedIpSegments.value = false
        _selectedSpecifiedIpSegments.value = emptySet()
        savePref { editor ->
            editor.putInt(PREF_TEST_COUNT, 120)
            editor.putInt(PREF_PING_COUNT, 2)
            editor.putInt(PREF_MAX_CONCURRENT_PINGS, 24)
            editor.putInt(PREF_STEADY_SIZE_MB, 1)
            editor.putBoolean(PREF_USE_IPV6, false)
        }
        val resetEdge = _edgeConfig.value.copy(
            maxUploadV4 = 20,
            maxUploadV6 = 10,
            minSpeedMbps = 1.0,
            filterMinSpeedMbps = 2.0,
            filterMaxLatencyMs = 2500,
            filterMaxPerSlash24 = 2,
            filterExcludeSin = true
        )
        updateEdgeConfig(resetEdge)
        loadLocalIpRanges()
        _statusMessage.value = "已恢复推荐默认配置"
        Toast.makeText(application, "已恢复推荐默认配置", Toast.LENGTH_SHORT).show()
    }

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

    private fun getDefaultIpContent(): String = if (_useIpv6.value) builtInIpv6Ranges else builtInIpv4Ranges
    private fun getCurrentIpCacheKey(): String = if (_useIpv6.value) IPV6_FILE_KEY else IPV4_FILE_KEY
    private fun getCurrentUpdateTimeKey(): String = if (_useIpv6.value) IPV6_UPDATE_TIME_KEY else IPV4_UPDATE_TIME_KEY

    private fun applyIpContent(content: String) {
        ipRanges = IpRangeParser.parseIpFile(content)
        _availableIpSegments.value = extractIpSegments(content)
        trimSelectedSpecifiedIpSegments()
    }

    fun loadLocalIpRanges() {
        try {
            val sharedPreferences = application.getSharedPreferences("ip_cache", Context.MODE_PRIVATE)
            val updateTime = sharedPreferences.getString(getCurrentUpdateTimeKey(), "")
                ?: sharedPreferences.getString(IP_UPDATE_TIME_KEY, "") ?: ""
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
        } catch (_: Exception) {
            applyIpContent(getDefaultIpContent())
            _statusMessage.value = "加载失败，已使用内置 ${ipRanges.size} 个 IP 段"
        }
    }

    fun fetchCloudflareIpRanges() {
        viewModelScope.launch {
            try {
                val ipVersion = if (_useIpv6.value) "IPv6" else "IPv4"
                val requestUrl = if (_useIpv6.value) CLOUDFLARE_IPV6_URL else CLOUDFLARE_IPV4_URL
                _statusMessage.value = "正在从 Cloudflare 拉取最新 $ipVersion CIDR..."

                val client = OkHttpClient.Builder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build()

                val content = withContext(Dispatchers.IO) {
                    try {
                        client.newCall(Request.Builder().url(requestUrl).build()).execute().use { resp ->
                            if (resp.isSuccessful) resp.body?.string() else null
                        }
                    } catch (_: Exception) {
                        null
                    }
                }
                val normalizedContent = content?.trim()?.split(Regex("\\s+"))?.filter { it.isNotBlank() }?.joinToString("\n").orEmpty()
                val parsedRanges = IpRangeParser.parseIpFile(normalizedContent)

                if (normalizedContent.isBlank() || parsedRanges.isEmpty()) {
                    val msg = "拉取 Cloudflare $ipVersion CIDR 失败"
                    _statusMessage.value = msg
                    Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()
                    return@launch
                }

                applyIpContent(normalizedContent)
                val updateTime = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
                application.getSharedPreferences("ip_cache", Context.MODE_PRIVATE).edit()
                    .putString(getCurrentIpCacheKey(), normalizedContent)
                    .putString(getCurrentUpdateTimeKey(), updateTime)
                    .apply()

                val msg = "已更新 ${parsedRanges.size} 个 Cloudflare $ipVersion IP 段"
                _statusMessage.value = msg
                Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                val msg = "更新 Cloudflare CIDR 失败：${e.message}"
                _statusMessage.value = msg
                Toast.makeText(application, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 一键优选主流程（Phase B 对齐版）：
     * 1) 1s 直连防呆自检
     * 2) 拉取云端 /candidates (含 e2e_winners) + 拉取公共源 /24 做补集硬排除（零白名单）
     * 3) /20 均匀分层 0% 丢包海选 -> Colo 分桶配额 -> 443/8443 双端口校验 -> 赢家 /24 单轮追矿 -> 稳态复测
     */
    fun startTest() {
        if (_isTesting.value) return

        viewModelScope.launch {
            _isTesting.value = true
            e2eStopFlag.set(false)
            _results.value = emptyList()
            _selectedIps.value = emptySet()
            _coloFilter.value = "ALL"

            try {
                val cfg = _edgeConfig.value
                _statusMessage.value = "1s 防呆自检：校验物理直连出口..."
                val check = withContext(Dispatchers.IO) {
                    EdgeNodeReporter.verifyDirectConnection(application, cfg)
                }
                if (!check.ok) {
                    _statusMessage.value = check.errorMessage
                    _isTesting.value = false
                    return@launch
                }

                val hasV6 = !cfg.ipv4OnlySaveData && EdgeNodeReporter.hasPublicIpv6()
                val isDeep = _probePreset.value == ProbePreset.DEEP_WIFI
                val isV6Special = _probePreset.value == ProbePreset.IPV6_SPECIAL
                if (isV6Special && !hasV6) {
                    _statusMessage.value = "当前网络无公网 IPv6（或开启了省流仅 IPv4），请切换至 5G/支持 IPv6 的网络"
                    _isTesting.value = false
                    return@launch
                }

                _statusMessage.value = if (isV6Special) {
                    "拉取云端 IPv6 池，准备 160 颗冷门 /48 专题挖矿 (${check.isp})..."
                } else {
                    "拉取云端赢家池 & 公共热点 /24 硬排除补集 (${check.isp})..."
                }
                val cloudSnap = EdgeNodeReporter.fetchCloudPoolSnapshot(application)
                if (cloudSnap.libraryCount > 0) _cloudLibCount.value = cloudSnap.libraryCount
                val pubExcl = if (isV6Special) EdgeNodeReporter.PublicExclusionSnapshot() else EdgeNodeReporter.fetchPublicHotSlash24Exclusions()
                val coldExcludedPrefixes = if (isV6Special) emptySet() else EdgeNodeReporter.getColdExcludedSlash24Prefixes()

                val seedList = LinkedHashSet<String>()
                if (!isV6Special) {
                    seedList.addAll(cloudSnap.e2eWinners)
                    seedList.addAll(cloudSnap.ipv4)
                }
                if (hasV6) seedList.addAll(cloudSnap.ipv6)

                // 坟场净化：跳过公共热点 /24 补集并限制单轮复活数量 <= 6 个
                val gyRetry = cloudSnap.graveyardRetry
                    .filter { (!isV6Special || it.contains(":")) && (hasV6 || !it.contains(":")) && !EdgeNodeReporter.isPublicHotSlash24(it) }
                    .take(6)

                val v6Text = application.getSharedPreferences("ip_cache", Context.MODE_PRIVATE)
                    .getString(IPV6_FILE_KEY, builtInIpv6Ranges) ?: builtInIpv6Ranges

                val activeIpRanges = if (isV6Special) {
                    IpRangeParser.parseIpFile(v6Text)
                } else if (_useSpecifiedIpSegments.value) {
                    val selectedSegments = _availableIpSegments.value.filter { it in _selectedSpecifiedIpSegments.value }
                    if (selectedSegments.isEmpty()) {
                        _statusMessage.value = "请先选择至少一个指定 IP 段"
                        _isTesting.value = false
                        return@launch
                    }
                    IpRangeParser.parseIpFile(selectedSegments.joinToString("\n"))
                } else if (hasV6) {
                    ipRanges + IpRangeParser.parseIpFile(v6Text)
                } else {
                    ipRanges
                }

                // 仅当云端与本地均彻底空池时才回退启用公共源保底
                if (seedList.isEmpty() && gyRetry.isEmpty() && activeIpRanges.isEmpty()) {
                    seedList.addAll(pubExcl.fallbackIps)
                }

                val targetTotal = when {
                    isV6Special -> 160
                    isDeep -> 260
                    else -> maxOf(100, _testCount.value)
                }
                val winnerSeeds = if (isV6Special) emptyList() else (cloudSnap.e2eWinners + cloudSnap.ipv4.filter { !EdgeNodeReporter.isPublicHotSlash24(it) }.take(4)).distinct()
                val funnelConfig = SpeedTestEngine.FunnelConfig(
                    targetCount = targetTotal,
                    pingCount = _pingCount.value.coerceIn(1, 3),
                    pingTimeout = 1800,
                    maxConcurrentPings = _maxConcurrentPings.value.coerceIn(8, 36),
                    maxConcurrentDownloads = 6,
                    minSpeedMbps = cfg.minSpeedMbps,
                    enableHotChase = !isV6Special,
                    steadyBytes = if (_steadySizeMb.value >= 2) 2_000_000 else 1_000_000,
                    steadyTopN = if (isDeep) 18 else 14,
                    stage1Only = _stage1Only.value,
                    coloBucketCap = if (isDeep) 28 else 24,
                    sinCap = 3,
                    maxPerSlash24 = 2,
                    deDomain = cfg.deDomain,
                    usDomain = cfg.usDomain,
                    wsPath = cloudSnap.wsPath,
                    xhPath = cloudSnap.xhPath,
                    winnerSlash24Seeds = winnerSeeds,
                    coldExcludedSlash24 = coldExcludedPrefixes,
                    ipv6FocusMode = isV6Special
                )

                val dualLabel = if (isV6Special) "IPv6专题" else if (hasV6) "双栈 V4+V6" else if (cfg.ipv4OnlySaveData) "仅 IPv4(省流)" else "仅 IPv4(无公网V6)"
                _statusMessage.value = "冷门漏斗启动 [$dualLabel · 屏蔽 ${pubExcl.excludedPrefixes.size} 公共/24] 抽样 $targetTotal..."

                engine.startFunnelTest(
                    seedIps = seedList.toList(),
                    graveyardIps = gyRetry,
                    ipRanges = activeIpRanges,
                    config = funnelConfig,
                    onProgress = { progress ->
                        _progress.value = progress
                        _statusMessage.value = progress.status
                    },
                    onSnapshot = { snapList ->
                        _results.value = sortResultList(snapList, _sortByLatency.value)
                    },
                    onComplete = { finalResults ->
                        val sortedResults = sortResultList(finalResults, _sortByLatency.value)
                        _results.value = sortedResults

                        val smartSel = EdgeNodeReporter.selectBySmartFilter(
                            results = sortedResults,
                            minMbps = cfg.filterMinSpeedMbps,
                            maxLatencyMs = cfg.filterMaxLatencyMs,
                            maxPerSlash24 = cfg.filterMaxPerSlash24,
                            excludeSin = cfg.filterExcludeSin
                        )
                        val preselect = if (smartSel.selected.isNotEmpty()) {
                            smartSel.selected.map { it.ipAddress }.toSet()
                        } else {
                            sortedResults.filter { cfg.minSpeedMbps <= 0.0 || it.speedMbps >= cfg.minSpeedMbps }
                                .map { it.ipAddress }.toSet()
                        }
                        _selectedIps.value = preselect
                        refreshEnvBanner()

                        val latestCfg = _edgeConfig.value
                        val autoE2eTargets = if (!_stage1Only.value && sortedResults.isNotEmpty() && latestCfg.autoE2e) {
                            EdgeNodeReporter.selectAutoE2eTargets(smartSel)
                        } else {
                            emptyList()
                        }

                        if (!_stage1Only.value && sortedResults.isNotEmpty() && (autoE2eTargets.isNotEmpty() || latestCfg.autoUpload)) {
                            viewModelScope.launch {
                                try {
                                    var e2eNote = ""
                                    var e2eStopped = false
                                    if (autoE2eTargets.isNotEmpty()) {
                                        val summary = executeE2eVerificationBatch(
                                            targets = autoE2eTargets,
                                            wsPathHint = cloudSnap.wsPath,
                                            statusPrefix = "自动 E2E 验真"
                                        )
                                        e2eNote = summary.note
                                        e2eStopped = summary.stopped
                                    }
                                    saveCurrentResultsToHistory()
                                    val latestResults = _results.value
                                    if (!e2eStopped && latestCfg.autoUpload) {
                                        val reportMsg = EdgeNodeReporter.verifyAndReportBatch(application, latestResults) { st ->
                                            _statusMessage.value = st
                                        }
                                        _statusMessage.value = buildList {
                                            add("优选 ${latestResults.size} 个 [$dualLabel]")
                                            if (e2eNote.isNotBlank()) add(e2eNote)
                                            add(reportMsg)
                                        }.joinToString(" | ")
                                    } else {
                                        _statusMessage.value = buildList {
                                            add("优选完成 ${latestResults.size} 个，已预选 ${preselect.size} 个 (DE:${smartSel.deCount}/US:${smartSel.usCount})")
                                            if (e2eNote.isNotBlank()) add(e2eNote)
                                        }.joinToString(" | ")
                                    }
                                } catch (ex: Exception) {
                                    _statusMessage.value = "优选 ${sortedResults.size} 个 | 后处理异常: ${ex.message}"
                                } finally {
                                    _isTesting.value = false
                                }
                            }
                        } else {
                            saveCurrentResultsToHistory()
                            _isTesting.value = false
                            _statusMessage.value = if (_stage1Only.value) {
                                "第 1 级完成 (${sortedResults.size} 存活)，可按 Colo 筛选后测带宽"
                            } else if (sortedResults.isNotEmpty()) {
                                val extra = if (latestCfg.autoE2e && smartSel.selected.isEmpty()) "（无标准达标节点，已跳过自动 E2E）" else ""
                                "优选完成 ${sortedResults.size} 个，已按标准预选 ${_selectedIps.value.size} 个 (DE:${smartSel.deCount}/US:${smartSel.usCount})$extra"
                            } else {
                                "优选完成，未发现可用冷门 IP"
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                _isTesting.value = false
                _statusMessage.value = "优选失败：${e.message}"
            }
        }
    }

    fun startCloudFullRetest() {
        if (_isTesting.value) return
        viewModelScope.launch {
            _isTesting.value = true
            e2eStopFlag.set(false)
            _results.value = emptyList()
            _selectedIps.value = emptySet()
            _coloFilter.value = "ALL"
            try {
                val cfg = _edgeConfig.value
                _statusMessage.value = "1s 防呆自检：校验物理直连出口..."
                val check = withContext(Dispatchers.IO) {
                    EdgeNodeReporter.verifyDirectConnection(application, cfg)
                }
                if (!check.ok) {
                    _statusMessage.value = check.errorMessage
                    return@launch
                }

                val (cloudResults, summary) = EdgeNodeReporter.runCloudPoolProbe(
                    context = application,
                    scope = "full",
                    skipAutoUpload = cfg.autoE2e,
                    onProgress = { cur, total, ip, msg ->
                        _progress.value = SpeedTestEngine.TestProgress(cur, total, ip, msg)
                        _statusMessage.value = msg
                    }
                )
                val sorted = sortResultList(cloudResults, _sortByLatency.value)
                _results.value = sorted

                val smartSel = EdgeNodeReporter.selectBySmartFilter(
                    results = sorted,
                    minMbps = cfg.filterMinSpeedMbps,
                    maxLatencyMs = cfg.filterMaxLatencyMs,
                    maxPerSlash24 = cfg.filterMaxPerSlash24,
                    excludeSin = cfg.filterExcludeSin
                )
                _selectedIps.value = if (smartSel.selected.isNotEmpty()) {
                    smartSel.selected.map { it.ipAddress }.toSet()
                } else {
                    sorted.map { it.ipAddress }.toSet()
                }

                var e2eNote = ""
                var e2eStopped = false
                if (cfg.autoE2e && sorted.isNotEmpty()) {
                    val targets = EdgeNodeReporter.selectAutoE2eTargets(smartSel)
                        .ifEmpty { sorted.filter { !it.ipAddress.contains(":") }.take(EdgeNodeReporter.AUTO_E2E_MAX_COUNT) }
                    if (targets.isNotEmpty()) {
                        val e2eSummary = executeE2eVerificationBatch(targets, statusPrefix = "云端复测 E2E")
                        e2eNote = e2eSummary.note
                        e2eStopped = e2eSummary.stopped
                    }
                }
                saveCurrentResultsToHistory()
                val latestCfg = _edgeConfig.value
                val reportMsg = if (cfg.autoE2e && latestCfg.autoUpload && !e2eStopped && _results.value.isNotEmpty()) {
                    EdgeNodeReporter.verifyAndReportBatch(application, _results.value) { st ->
                        _statusMessage.value = st
                    }
                } else ""
                _statusMessage.value = listOf(summary, e2eNote, reportMsg).filter { it.isNotBlank() }.joinToString(" | ")
            } catch (e: Exception) {
                _statusMessage.value = "云端复测失败：${e.message}"
            } finally {
                _isTesting.value = false
            }
        }
    }

    fun stopTest() {
        e2eStopFlag.set(true)
        engine.stopTest()
        _statusMessage.value = "正在停止测速..."
    }

    fun copyIp(ip: String) {
        val clipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("IP Address", ip))
        Toast.makeText(application, "已复制：$ip", Toast.LENGTH_SHORT).show()
    }

    fun copyAllResultsCsv() {
        val list = visibleResultsPool()
        if (list.isEmpty()) return
        val csv = buildString {
            appendLine(SpeedTestResult.getCsvHeader())
            list.forEach { appendLine(it.toCsvString()) }
        }
        val clipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("CFST CSV", csv))
        Toast.makeText(application, "已复制 ${list.size} 条结果 (CSV)", Toast.LENGTH_SHORT).show()
    }

    fun clearResults() {
        if (!_isTesting.value) {
            _results.value = emptyList()
            _selectedIps.value = emptySet()
            _statusMessage.value = "已清空测速结果"
        }
    }
}
