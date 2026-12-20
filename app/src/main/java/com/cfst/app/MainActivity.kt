package com.cfst.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cfst.app.edgenode.AppUpdater
import com.cfst.app.edgenode.EdgeNodeReporter
import com.cfst.app.model.SpeedTestResult
import com.cfst.app.speedtest.SpeedTestEngine
import com.cfst.app.viewmodel.SpeedTestViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                SpeedTestApp(application)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedTestApp(application: android.app.Application) {
    val viewModel: SpeedTestViewModel = viewModel(factory = SpeedTestViewModel.createFactory(application))
    val isTesting by viewModel.isTesting.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val results by viewModel.results.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()
    val sortByLatency by viewModel.sortByLatency.collectAsState()
    val edgeConfig by viewModel.edgeConfig.collectAsState()
    val selectedIps by viewModel.selectedIps.collectAsState()
    val probePreset by viewModel.probePreset.collectAsState()
    val stage1Only by viewModel.stage1Only.collectAsState()
    val coloFilter by viewModel.coloFilter.collectAsState()
    val envBanner by viewModel.envBanner.collectAsState()
    val useMBps by viewModel.useMBps.collectAsState()
    val updateInfo by viewModel.updateInfo.collectAsState()
    val updateDownloading by viewModel.updateDownloading.collectAsState()
    val updateProgress by viewModel.updateProgress.collectAsState()
    val updateMessage by viewModel.updateMessage.collectAsState()

    val appVersion = remember { AppUpdater.getCurrentVersionName(application) }

    // 收敛至 4 个必要弹窗：统一配置、历史记录、说明与体感标准、上传确认（外加更新弹窗）
    var showSettingsDialog by remember { mutableStateOf(false) }
    var settingsInitialTab by remember { mutableStateOf(0) }
    var showHistory by remember { mutableStateOf(false) }
    var showGuideDialog by remember { mutableStateOf(false) }
    var showUploadConfirm by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("EdgeProbe CFST", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color.White.copy(alpha = 0.22f)
                        ) {
                            Text(
                                text = "v$appVersion",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF1976D2),
                    titleContentColor = Color.White
                ),
                actions = {
                    IconButton(onClick = { viewModel.checkAppUpdate(silent = false) }) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = "检查更新", tint = Color.White)
                    }
                    IconButton(onClick = { showGuideDialog = true }) {
                        Icon(Icons.Default.HelpOutline, contentDescription = "说明与网速标准", tint = Color.White)
                    }
                    IconButton(onClick = { showHistory = true }) {
                        Icon(Icons.Default.History, contentDescription = "历史记录", tint = Color.White)
                    }
                    IconButton(onClick = {
                        settingsInitialTab = 0
                        showSettingsDialog = true
                    }) {
                        Icon(Icons.Default.Settings, contentDescription = "配置与调音", tint = Color.White)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // 1. 紧凑单行状态与环境条（运行中展开细长进度条）
            CompactStatusBanner(
                envBanner = envBanner,
                isTesting = isTesting,
                progress = progress,
                statusMessage = statusMessage,
                onRefreshEnv = { viewModel.refreshEnvBanner() },
                onOpenConfig = {
                    settingsInitialTab = 0
                    showSettingsDialog = true
                }
            )

            // 2. 场景预设 + 单一主按钮「一键优选」
            PresetBar(
                isTesting = isTesting,
                preset = probePreset,
                stage1Only = stage1Only,
                onSelectPreset = { viewModel.updateProbePreset(it) },
                onToggleStage1Only = { viewModel.updateStage1Only(!stage1Only) }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { if (isTesting) viewModel.stopTest() else viewModel.startTest() },
                    modifier = Modifier.weight(1f).height(42.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isTesting) Color(0xFFD32F2F) else Color(0xFF1976D2)
                    )
                ) {
                    Icon(
                        imageVector = if (isTesting) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isTesting) "停止优选" else "一键优选",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }

                if (!isTesting) {
                    OutlinedButton(
                        onClick = { viewModel.startCloudFullRetest() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.height(42.dp)
                    ) {
                        Text("云端复测", fontSize = 12.sp, maxLines = 1)
                    }
                }

                if (results.isNotEmpty() && !isTesting) {
                    OutlinedButton(
                        onClick = { viewModel.clearResults() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.height(42.dp)
                    ) {
                        Text("清空", fontSize = 12.sp, maxLines = 1)
                    }
                }
            }

            // 3. 结果工作台（撑满剩余高度，内含 PC 控制台同款自定义筛选与勾选上报）
            val filteredResults = remember(results, coloFilter) {
                if (coloFilter == "ALL") results else results.filter { it.regionCode.equals(coloFilter, ignoreCase = true) }
            }
            val availableColos = remember(results) {
                results.map { it.regionCode.uppercase() }.filter { it.isNotBlank() && it != "N/A" }
                    .groupingBy { it }.eachCount()
                    .entries.sortedByDescending { it.value }.map { it.key to it.value }
            }

            ResultsWorkspace(
                results = filteredResults,
                allResults = results,
                availableColos = availableColos,
                coloFilter = coloFilter,
                selectedIps = selectedIps,
                edgeConfig = edgeConfig,
                isTesting = isTesting,
                sortByLatency = sortByLatency,
                useMBps = useMBps,
                onToggleUnit = { viewModel.toggleSpeedUnit() },
                onSelectColo = { viewModel.updateColoFilter(it) },
                onToggleSelect = { ip -> viewModel.toggleSelectIp(ip) },
                onSelectAll = { viewModel.selectAllIps() },
                onInvertSelect = { viewModel.invertSelectedIps() },
                onClearSelect = { viewModel.clearSelectedIps() },
                onSelectHighSpeed = { viewModel.selectBySpeedThreshold(5.0) },
                onSelectLowLatency = { viewModel.selectByLatency(500.0) },
                onSelectTop10 = { viewModel.selectTopN(10) },
                onApplySmartFilter = { minSpd, maxLat, maxPer24, exclSin ->
                    viewModel.applySmartFilter(minSpd, maxLat, maxPer24, exclSin)
                },
                onTestSelectedBandwidth = { viewModel.testSelectedBandwidth() },
                onVerifySelectedE2e = { viewModel.verifySelectedE2e() },
                onToggleAutoE2e = { viewModel.updateAutoE2e(!edgeConfig.autoE2e) },
                onTestSingleIp = { ip -> viewModel.testSingleIpBandwidth(ip) },
                onUploadSelected = { showUploadConfirm = true },
                onToggleSort = { viewModel.updateSortByLatency(!sortByLatency) },
                onCopyCsv = { viewModel.copyAllResultsCsv() },
                onCopyClick = { ip -> viewModel.copyIp(ip) },
                onOpenGuide = { showGuideDialog = true }
            )
        }
    }

    if (showSettingsDialog) {
        UnifiedSettingsDialog(
            viewModel = viewModel,
            initialTab = settingsInitialTab,
            onDismiss = { showSettingsDialog = false }
        )
    }

    if (showHistory) {
        HistoryDialog(
            viewModel = viewModel,
            onDismiss = { showHistory = false }
        )
    }

    if (showGuideDialog) {
        GuideAndSpeedDialog(onDismiss = { showGuideDialog = false })
    }

    updateInfo?.let { info ->
        AppUpdateDialog(
            info = info,
            isDownloading = updateDownloading,
            progress = updateProgress,
            message = updateMessage,
            onDownloadInstall = { viewModel.downloadAndInstallUpdate() },
            onDismiss = { viewModel.dismissUpdateDialog() }
        )
    }

    if (showUploadConfirm) {
        val selectedList = results.filter { it.ipAddress in selectedIps }
        val v4List = selectedList.filter { !it.ipAddress.contains(":") }
        val v6List = selectedList.filter { it.ipAddress.contains(":") }
        val batchV4 = if (v4List.isEmpty()) 0 else (v4List.size + EdgeNodeReporter.WORKER_BATCH_V4 - 1) / EdgeNodeReporter.WORKER_BATCH_V4
        val batchV6 = if (v6List.isEmpty()) 0 else (v6List.size + EdgeNodeReporter.WORKER_BATCH_V6 - 1) / EdgeNodeReporter.WORKER_BATCH_V6
        val totalBatches = maxOf(1, batchV4, batchV6)

        val minM = edgeConfig.minSpeedMbps
        val lowCount = if (minM > 0.0) v4List.count { it.speedMbps < minM } else 0
        val highCount = selectedList.size - lowCount
        val minSpd = selectedList.minOfOrNull { it.speedMbps } ?: 0.0
        val maxSpd = selectedList.maxOfOrNull { it.speedMbps } ?: 0.0
        val sinCount = selectedList.count { it.regionCode.equals("SIN", ignoreCase = true) }

        AlertDialog(
            onDismissRequest = { showUploadConfirm = false },
            title = { Text("确认分批上报云端库？", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "已选 ${v4List.size} IPv4 + ${v6List.size} IPv6（速率 ${String.format("%.2f", minSpd)} ~ ${String.format("%.2f", maxSpd)} Mbps）",
                        fontSize = 13.sp
                    )
                    if (totalBatches > 1) {
                        Text(
                            "将按 Worker 上限 (20 V4 / 10 V6) 自动分 $totalBatches 批增量入库。",
                            fontSize = 12.sp,
                            color = Color(0xFF1976D2),
                            fontWeight = FontWeight.Medium
                        )
                    }
                    if (sinCount > 0) {
                        Text(
                            "提示：所选包含 $sinCount 个 SIN 节点（云端策略仅作边缘试探，不挤占 DE/US）。",
                            fontSize = 11.sp,
                            color = Color(0xFF546E7A)
                        )
                    }
                    if (lowCount > 0) {
                        Text(
                            "⚠️ 有 $lowCount 个 IPv4 低于最低门槛 (${String.format("%.1f", minM)} Mbps)，建议点「仅传达标」。",
                            fontSize = 12.sp,
                            color = Color(0xFFD84315),
                            fontWeight = FontWeight.Medium
                        )
                    } else {
                        val allE2eVerified = selectedList.all { it.e2eVerified && it.e2eMbps > 0.0 }
                        val e2eCnt = selectedList.count { it.e2eVerified && it.e2eMbps > 0.0 }
                        Text(
                            text = when {
                                allE2eVerified -> "全部所选均已通过本地 E2E 真代理验真，上传将直接转正入库。"
                                e2eCnt > 0 -> "其中 $e2eCnt 个已通过本地 E2E 将直接转正，其余 IPv4 保持 edge_only，IPv6 享独立豁免。"
                                else -> "全部所选节点均达标，将维持 edge_only 边缘测速身份入库，并保留原生 IPv6 豁免通道。"
                            },
                            fontSize = 12.sp,
                            color = Color(0xFF2E7D32)
                        )
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (lowCount > 0 && highCount > 0) {
                        Button(
                            onClick = {
                                showUploadConfirm = false
                                viewModel.uploadSelectedIps(onlyAboveMinSpeed = true)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                        ) { Text("仅传达标($highCount)", fontSize = 12.sp) }
                    }
                    FilledTonalButton(
                        onClick = {
                            showUploadConfirm = false
                            viewModel.uploadSelectedIps(onlyAboveMinSpeed = false)
                        }
                    ) { Text("上传(${selectedList.size})", fontSize = 12.sp) }
                }
            },
            dismissButton = {
                TextButton(onClick = { showUploadConfirm = false }) { Text("取消") }
            }
        )
    }
}

@Composable
fun CompactStatusBanner(
    envBanner: String,
    isTesting: Boolean,
    progress: SpeedTestEngine.TestProgress,
    statusMessage: String,
    onRefreshEnv: () -> Unit,
    onOpenConfig: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = if (isTesting) Color(0xFFE3F2FD) else Color(0xFFE8F5E9)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(enabled = !isTesting, onClick = onRefreshEnv)
                ) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = if (isTesting) Color(0xFF1565C0) else Color(0xFF2E7D32),
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isTesting) (statusMessage.ifBlank { "优选进行中..." }) else envBanner,
                        fontSize = 12.sp,
                        color = if (isTesting) Color(0xFF0D47A1) else Color(0xFF1B5E20),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onOpenConfig,
                    enabled = !isTesting,
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(
                        Icons.Default.Tune,
                        contentDescription = "配置与调音",
                        tint = if (isTesting) Color(0xFF1565C0) else Color(0xFF2E7D32),
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            if (isTesting) {
                val frac = if (progress.total > 0) (progress.current.toFloat() / progress.total.toFloat()).coerceIn(0f, 1f) else 0f
                LinearProgressIndicator(
                    progress = frac,
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = Color(0xFF1976D2)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = progress.currentIp.ifBlank { "初始化..." },
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF1565C0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${progress.current}/${progress.total}",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1565C0)
                    )
                }
            } else if (statusMessage.isNotBlank()) {
                Text(
                    text = statusMessage,
                    fontSize = 11.sp,
                    color = Color(0xFF455A64),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetBar(
    isTesting: Boolean,
    preset: SpeedTestViewModel.ProbePreset,
    stage1Only: Boolean,
    onSelectPreset: (SpeedTestViewModel.ProbePreset) -> Unit,
    onToggleStage1Only: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilterChip(
            selected = preset == SpeedTestViewModel.ProbePreset.FAST,
            onClick = { onSelectPreset(SpeedTestViewModel.ProbePreset.FAST) },
            enabled = !isTesting,
            label = { Text("⚡ 日常冷门 (120)", fontSize = 11.sp, maxLines = 1) }
        )
        FilterChip(
            selected = preset == SpeedTestViewModel.ProbePreset.DEEP_WIFI,
            onClick = { onSelectPreset(SpeedTestViewModel.ProbePreset.DEEP_WIFI) },
            enabled = !isTesting,
            label = { Text("⛏ Wi-Fi深度 (260)", fontSize = 11.sp, maxLines = 1) }
        )
        FilterChip(
            selected = preset == SpeedTestViewModel.ProbePreset.IPV6_SPECIAL,
            onClick = { onSelectPreset(SpeedTestViewModel.ProbePreset.IPV6_SPECIAL) },
            enabled = !isTesting,
            label = { Text("🌐 IPv6专题 (160)", fontSize = 11.sp, maxLines = 1) }
        )
        FilterChip(
            selected = stage1Only,
            onClick = onToggleStage1Only,
            enabled = !isTesting,
            label = { Text("仅测延迟/地区", fontSize = 11.sp, maxLines = 1) }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColumnScope.ResultsWorkspace(
    results: List<SpeedTestResult>,
    allResults: List<SpeedTestResult>,
    availableColos: List<Pair<String, Int>>,
    coloFilter: String,
    selectedIps: Set<String>,
    edgeConfig: EdgeNodeReporter.Config,
    isTesting: Boolean,
    sortByLatency: Boolean,
    useMBps: Boolean,
    onToggleUnit: () -> Unit,
    onSelectColo: (String) -> Unit,
    onToggleSelect: (String) -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelect: () -> Unit,
    onClearSelect: () -> Unit,
    onSelectHighSpeed: () -> Unit,
    onSelectLowLatency: () -> Unit,
    onSelectTop10: () -> Unit,
    onApplySmartFilter: (Double, Int, Int, Boolean) -> Unit,
    onTestSelectedBandwidth: () -> Unit,
    onVerifySelectedE2e: () -> Unit,
    onToggleAutoE2e: () -> Unit,
    onTestSingleIp: (String) -> Unit,
    onUploadSelected: () -> Unit,
    onToggleSort: () -> Unit,
    onCopyCsv: () -> Unit,
    onCopyClick: (String) -> Unit,
    onOpenGuide: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            var showColoMenu by remember { mutableStateOf(false) }
            var showFilterBar by remember { mutableStateOf(true) }

            val defaultUnitMin = if (useMBps) (edgeConfig.filterMinSpeedMbps / 8.0) else edgeConfig.filterMinSpeedMbps
            var fltMinSpeed by remember(edgeConfig.filterMinSpeedMbps, useMBps) {
                mutableStateOf(
                    if (defaultUnitMin > 0.0) String.format("%.2f", defaultUnitMin).trimEnd('0').trimEnd('.') else "0"
                )
            }
            var fltMaxLatency by remember(edgeConfig.filterMaxLatencyMs) {
                mutableStateOf(edgeConfig.filterMaxLatencyMs.toString())
            }
            var fltMaxPer24 by remember(edgeConfig.filterMaxPerSlash24) {
                mutableStateOf(edgeConfig.filterMaxPerSlash24.toString())
            }
            var fltExcludeSin by remember(edgeConfig.filterExcludeSin) {
                mutableStateOf(edgeConfig.filterExcludeSin)
            }

            // 头部：结果数量 + 单位切换 + 排序 + 筛选条显隐 + 复制 CSV
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = if (coloFilter == "ALL") "结果 (${results.size})" else "结果 (${results.size}/${allResults.size})",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFFE3F2FD),
                        modifier = Modifier.clickable { onToggleUnit() }
                    ) {
                        Text(
                            text = if (useMBps) "MB/s ⇄" else "Mbps ⇄",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1976D2),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    IconButton(onClick = onOpenGuide, modifier = Modifier.size(22.dp)) {
                        Icon(Icons.Default.HelpOutline, contentDescription = "体感标准", tint = Color(0xFF1976D2), modifier = Modifier.size(15.dp))
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { showFilterBar = !showFilterBar },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Icon(Icons.Default.FilterList, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(2.dp))
                        Text("筛选", fontSize = 11.sp)
                    }
                    TextButton(
                        onClick = onToggleSort,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Icon(Icons.Default.Sort, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(2.dp))
                        Text(if (sortByLatency) "延迟" else "速度", fontSize = 11.sp)
                    }
                    IconButton(
                        onClick = onCopyCsv,
                        enabled = results.isNotEmpty(),
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = "复制 CSV",
                            tint = if (results.isNotEmpty()) Color(0xFF1976D2) else Color.Gray,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            if (allResults.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                // 快捷勾选行
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box {
                        val coloLabel = if (coloFilter == "ALL") "地区: 全部 ▾" else "地区: $coloFilter ▾"
                        BatchActionChip(coloLabel, enabled = !isTesting && availableColos.isNotEmpty(), onClick = { showColoMenu = true })
                        DropdownMenu(expanded = showColoMenu, onDismissRequest = { showColoMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("全部地区 (${allResults.size})", fontSize = 13.sp) },
                                onClick = { onSelectColo("ALL"); showColoMenu = false }
                            )
                            availableColos.forEach { (colo, cnt) ->
                                DropdownMenuItem(
                                    text = { Text("$colo ($cnt)", fontSize = 13.sp) },
                                    onClick = { onSelectColo(colo); showColoMenu = false }
                                )
                            }
                        }
                    }

                    BatchActionChip("Top10", enabled = !isTesting, onClick = onSelectTop10)
                    BatchActionChip("≥5M极速", enabled = !isTesting, onClick = onSelectHighSpeed)
                    BatchActionChip("<500ms", enabled = !isTesting, onClick = onSelectLowLatency)
                    BatchActionChip("全选", enabled = !isTesting, onClick = onSelectAll)
                    BatchActionChip("反选", enabled = !isTesting, onClick = onInvertSelect)
                    if (selectedIps.isNotEmpty()) {
                        BatchActionChip("清空(${selectedIps.size})", enabled = !isTesting, onClick = onClearSelect)
                    }
                }

                // 对齐 pc_web_panel.py 的内联自定义筛选条（无额外弹窗！）
                if (showFilterBar) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFFF1F5F9)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CompactFilterField(
                                    label = if (useMBps) "速≥(MB/s)" else "速≥(M)",
                                    value = fltMinSpeed,
                                    onValueChange = { fltMinSpeed = it.filter { ch -> ch.isDigit() || ch == '.' } },
                                    isDecimal = true,
                                    modifier = Modifier.weight(1f)
                                )
                                CompactFilterField(
                                    label = "延迟≤(ms)",
                                    value = fltMaxLatency,
                                    onValueChange = { fltMaxLatency = it.filter { ch -> ch.isDigit() } },
                                    isDecimal = false,
                                    modifier = Modifier.weight(1f)
                                )
                                CompactFilterField(
                                    label = "每/24≤",
                                    value = fltMaxPer24,
                                    onValueChange = { fltMaxPer24 = it.filter { ch -> ch.isDigit() } },
                                    isDecimal = false,
                                    modifier = Modifier.weight(0.8f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FilterChip(
                                        selected = fltExcludeSin,
                                        onClick = { fltExcludeSin = !fltExcludeSin },
                                        enabled = !isTesting,
                                        label = { Text("排除 SIN", fontSize = 11.sp, maxLines = 1) }
                                    )
                                    FilterChip(
                                        selected = edgeConfig.autoE2e,
                                        onClick = onToggleAutoE2e,
                                        enabled = !isTesting,
                                        label = { Text("🔬 自动E2E", fontSize = 11.sp, maxLines = 1) }
                                    )
                                }
                                Button(
                                    onClick = {
                                        onApplySmartFilter(
                                            fltMinSpeed.toDoubleOrNull() ?: 0.0,
                                            fltMaxLatency.toIntOrNull() ?: 0,
                                            fltMaxPer24.toIntOrNull() ?: 0,
                                            fltExcludeSin
                                        )
                                    },
                                    enabled = !isTesting,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    modifier = Modifier.height(30.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0))
                                ) {
                                    Text("✨ 按标准一键选中", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            if (results.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isTesting) "正在冷门挖掘中，请稍候..." else "点击上方「一键优选」开始直连冷门挖掘",
                        color = Color.Gray,
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items(results, key = { it.ipAddress }) { result ->
                        ResultItem(
                            result = result,
                            useMBps = useMBps,
                            isTesting = isTesting,
                            isSelected = result.ipAddress in selectedIps,
                            onToggleSelect = { onToggleSelect(result.ipAddress) },
                            onTestSingleIp = { onTestSingleIp(result.ipAddress) },
                            onCopyClick = { onCopyClick(result.ipAddress) }
                        )
                    }
                }
            }

            if (selectedIps.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                val selList = allResults.filter { it.ipAddress in selectedIps }
                val v4Sel = selList.count { !it.ipAddress.contains(":") }
                val v6Sel = selList.size - v4Sel
                val b4 = if (v4Sel == 0) 0 else (v4Sel + EdgeNodeReporter.WORKER_BATCH_V4 - 1) / EdgeNodeReporter.WORKER_BATCH_V4
                val b6 = if (v6Sel == 0) 0 else (v6Sel + EdgeNodeReporter.WORKER_BATCH_V6 - 1) / EdgeNodeReporter.WORKER_BATCH_V6
                val batches = maxOf(1, b4, b6)
                val batchNote = if (batches > 1) " · ${batches}批" else ""

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF2E7D32)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "已选 $v4Sel V4 / $v6Sel V6$batchNote",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            OutlinedButton(
                                onClick = onTestSelectedBandwidth,
                                enabled = !isTesting,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                contentPadding = PaddingValues(horizontal = 7.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("测带宽", fontSize = 11.sp, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = onVerifySelectedE2e,
                                enabled = !isTesting,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                contentPadding = PaddingValues(horizontal = 7.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("🔬E2E", fontSize = 11.sp, maxLines = 1)
                            }
                            Button(
                                onClick = onUploadSelected,
                                enabled = !isTesting,
                                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF2E7D32)),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("上传(${selectedIps.size})", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactFilterField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    isDecimal: Boolean,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF475569),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .background(Color.White, RoundedCornerShape(6.dp))
                .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(6.dp))
                .padding(horizontal = 7.dp, vertical = 4.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (isDecimal) KeyboardType.Decimal else KeyboardType.Number
                ),
                textStyle = LocalTextStyle.current.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF0F172A)
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun BatchActionChip(label: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.height(26.dp)
    ) {
        Text(text = label, fontSize = 11.sp, maxLines = 1)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultItem(
    result: SpeedTestResult,
    useMBps: Boolean,
    isTesting: Boolean,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onTestSingleIp: () -> Unit,
    onCopyClick: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current

    // 点击卡片行即切换勾选（防滑屏误触单点测速）
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) Color(0xFFE8F5E9) else Color(0xFFFAFAFA)
        ),
        onClick = onToggleSelect
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = isSelected,
                onCheckedChange = { onToggleSelect() },
                modifier = Modifier.size(30.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = result.ipAddress,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (result.regionCode.isNotEmpty() && result.regionCode != "N/A") {
                        Surface(shape = RoundedCornerShape(4.dp), color = Color(0xFFE3F2FD)) {
                            Text(
                                text = result.regionCode,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF1976D2),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                maxLines = 1
                            )
                        }
                    }
                    if (result.e2eVerified) {
                        Surface(shape = RoundedCornerShape(4.dp), color = Color(0xFF1B5E20)) {
                            val ttfbStr = if (result.e2eTtfbMs > 0.0) " ${String.format("%.1f", result.e2eTtfbMs / 1000.0)}s" else ""
                            Text(
                                text = "E2E✓$ttfbStr",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                maxLines = 1
                            )
                        }
                    } else if (result.dualPortVerified) {
                        Surface(shape = RoundedCornerShape(4.dp), color = Color(0xFFE8F5E9)) {
                            Text(
                                text = "双端口✓",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF2E7D32),
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                maxLines = 1
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (result.sourceTag.isNotEmpty()) {
                        Text(result.sourceTag, fontSize = 10.sp, color = Color(0xFF546E7A))
                    }
                    Text(
                        text = "${result.packetLoss.toInt()}%丢",
                        fontSize = 11.sp,
                        color = if (result.packetLoss == 0.0) Color(0xFF4CAF50) else Color(0xFFFF9800)
                    )
                    val mbps = result.speedMbps
                    if (mbps > 0.0) {
                        val (feelText, feelColor) = when {
                            mbps >= 20.0 -> "4K极佳" to Color(0xFF2E7D32)
                            mbps >= 5.0 -> "1080P" to Color(0xFF1565C0)
                            mbps >= 1.5 -> "网页可用" to Color(0xFFEF6C00)
                            else -> "偏慢" to Color.Gray
                        }
                        Surface(shape = RoundedCornerShape(4.dp), color = feelColor.copy(alpha = 0.12f)) {
                            Text(
                                text = feelText,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = feelColor,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                val displaySpd = if (useMBps) result.downloadSpeed else result.speedMbps
                val unitStr = if (useMBps) "MB/s" else "Mbps"
                Text(
                    text = "${String.format("%.2f", displaySpd)} $unitStr",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (displaySpd > 0) Color(0xFF1976D2) else Color.Gray
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "${String.format("%.0f", result.avgLatency)}ms",
                        fontSize = 11.sp,
                        color = when {
                            result.avgLatency < 120 -> Color(0xFF4CAF50)
                            result.avgLatency < 260 -> Color(0xFFFF9800)
                            else -> Color(0xFFF44336)
                        }
                    )
                    Text(
                        text = "复测",
                        fontSize = 11.sp,
                        color = if (!isTesting) Color(0xFF2E7D32) else Color.Gray,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clickable(enabled = !isTesting) { onTestSingleIp() }
                            .padding(horizontal = 2.dp)
                    )
                    Text(
                        text = "复制",
                        fontSize = 11.sp,
                        color = Color(0xFF1976D2),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clickable {
                                onCopyClick()
                                clipboardManager.setText(AnnotatedString(result.ipAddress))
                            }
                            .padding(horizontal = 2.dp)
                    )
                }
            }
        }
    }
}

/**
 * 合并后的统一配置弹窗（原 EnhancedSettingsDialog + EdgeNodeConfigDialog + SpecifiedSegmentsDialog 合一）
 * 已清理 useProxy / proxyUrl / targetDomain / targetWsPath / downloadDuration 等冗余字段
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnifiedSettingsDialog(
    viewModel: SpeedTestViewModel,
    initialTab: Int = 0,
    onDismiss: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current

    val edgeConfig by viewModel.edgeConfig.collectAsState()
    val testCount by viewModel.testCount.collectAsState()
    val pingCount by viewModel.pingCount.collectAsState()
    val maxConcurrentPings by viewModel.maxConcurrentPings.collectAsState()
    val steadySizeMb by viewModel.steadySizeMb.collectAsState()
    val useSpecifiedIpSegments by viewModel.useSpecifiedIpSegments.collectAsState()
    val availableIpSegments by viewModel.availableIpSegments.collectAsState()
    val selectedSpecifiedIpSegments by viewModel.selectedSpecifiedIpSegments.collectAsState()

    var selectedTab by remember { mutableStateOf(initialTab) }

    // Tab 1: EdgeNode 上报与绕过状态
    var baseUrl by remember(edgeConfig) { mutableStateOf(edgeConfig.reportBase) }
    var authKey by remember(edgeConfig) { mutableStateOf(edgeConfig.authKey) }
    var deDomain by remember(edgeConfig) { mutableStateOf(edgeConfig.deDomain) }
    var usDomain by remember(edgeConfig) { mutableStateOf(edgeConfig.usDomain) }
    var wsPath by remember(edgeConfig) { mutableStateOf(edgeConfig.wsPath) }
    var xhPath by remember(edgeConfig) { mutableStateOf(edgeConfig.xhPath) }
    var device by remember(edgeConfig) { mutableStateOf(edgeConfig.device) }
    var autoE2e by remember(edgeConfig) { mutableStateOf(edgeConfig.autoE2e) }
    var autoUpload by remember(edgeConfig) { mutableStateOf(edgeConfig.autoUpload) }
    var flclashBypass by remember(edgeConfig) { mutableStateOf(edgeConfig.flclashBypassConfigured) }
    var maxV4Text by remember(edgeConfig) { mutableStateOf(edgeConfig.maxUploadV4.toString()) }
    var maxV6Text by remember(edgeConfig) { mutableStateOf(edgeConfig.maxUploadV6.toString()) }
    var minSpeedText by remember(edgeConfig) { mutableStateOf(edgeConfig.minSpeedMbps.toString()) }

    // Tab 2: 扫段与网络参数状态
    var ipv4Only by remember(edgeConfig) { mutableStateOf(edgeConfig.ipv4OnlySaveData) }
    var testCountText by remember(testCount) { mutableStateOf(testCount.toString()) }
    var pingCountText by remember(pingCount) { mutableStateOf(pingCount.toString()) }
    var maxConcText by remember(maxConcurrentPings) { mutableStateOf(maxConcurrentPings.toString()) }

    fun persistAll() {
        testCountText.toIntOrNull()?.let { viewModel.updateTestCount(it) }
        pingCountText.toIntOrNull()?.let { viewModel.updatePingCount(it) }
        maxConcText.toIntOrNull()?.let { viewModel.updateMaxConcurrentPings(it) }
        viewModel.updateEdgeConfig(
            edgeConfig.copy(
                reportBase = baseUrl,
                authKey = authKey,
                deDomain = deDomain,
                usDomain = usDomain,
                wsPath = wsPath,
                xhPath = xhPath,
                device = device,
                autoE2e = autoE2e,
                autoUpload = autoUpload,
                maxUploadV4 = (maxV4Text.toIntOrNull() ?: 20).coerceIn(1, 60),
                maxUploadV6 = (maxV6Text.toIntOrNull() ?: 10).coerceIn(0, 20),
                minSpeedMbps = (minSpeedText.toDoubleOrNull() ?: 1.0).coerceAtLeast(0.0),
                flclashBypassConfigured = flclashBypass,
                ipv4OnlySaveData = ipv4Only
            )
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("配置与调音", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    TextButton(
                        onClick = { viewModel.resetToDefaultSettings() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(2.dp))
                        Text("恢复默认", fontSize = 12.sp)
                    }
                }
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("上报与绕过", fontSize = 13.sp) })
                    Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("扫段与参数", fontSize = 13.sp) })
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (selectedTab == 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = {
                                val txt = clipboardManager.getText()?.text?.toString().orEmpty()
                                if (txt.isBlank()) {
                                    Toast.makeText(context, "剪贴板为空，请先复制配置 JSON", Toast.LENGTH_SHORT).show()
                                } else if (viewModel.importEdgeConfigJson(txt)) {
                                    Toast.makeText(context, "配置 JSON 导入成功！", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "剪贴板不是有效的配置 JSON", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                        ) { Text("📋 导入 JSON", fontSize = 12.sp, maxLines = 1) }

                        OutlinedButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(viewModel.exportEdgeConfigJson()))
                                Toast.makeText(context, "当前配置 JSON 已复制", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                        ) { Text("📤 导出 JSON", fontSize = 12.sp, maxLines = 1) }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("已配置 FlClash 绕过应用", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("VPN 开启时直连洗池（开测前 1s 校验真实出口）", fontSize = 11.sp, color = Color.Gray)
                        }
                        Switch(checked = flclashBypass, onCheckedChange = { flclashBypass = it })
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("优选后自动 E2E 验真", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("仅对按标准预选节点跑 libxray（至多 20 个，真代理转正）", fontSize = 11.sp, color = Color.Gray)
                        }
                        Switch(checked = autoE2e, onCheckedChange = { autoE2e = it })
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("优选后自动分批上报", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("按 20 V4 / 10 V6 分批入库（开启自动 E2E 时已验真节点直接转正）", fontSize = 11.sp, color = Color.Gray)
                        }
                        Switch(checked = autoUpload, onCheckedChange = { autoUpload = it })
                    }

                    OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("上报端点 (report_base)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = authKey, onValueChange = { authKey = it }, label = { Text("鉴权密钥 (auth_key)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = deDomain, onValueChange = { deDomain = it }, label = { Text("欧洲校验域名 (de_domain)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = usDomain, onValueChange = { usDomain = it }, label = { Text("北美校验域名 (us_domain)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = wsPath, onValueChange = { wsPath = it }, label = { Text("WS 路径") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = xhPath, onValueChange = { xhPath = it }, label = { Text("XHTTP 路径") }, singleLine = true, modifier = Modifier.weight(1f))
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = maxV4Text,
                            onValueChange = { maxV4Text = it.filter { c -> c.isDigit() } },
                            label = { Text("上传 V4 上限") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = maxV6Text,
                            onValueChange = { maxV6Text = it.filter { c -> c.isDigit() } },
                            label = { Text("上传 V6 上限") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    OutlinedTextField(
                        value = minSpeedText,
                        onValueChange = { minSpeedText = it.filter { c -> c.isDigit() || c == '.' } },
                        label = { Text("最低上报速率门槛 Mbps (0=不剔除)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("设备类型:", fontSize = 13.sp)
                        FilterChip(selected = device == "mobile", onClick = { device = "mobile" }, label = { Text("手机 5G") })
                        FilterChip(selected = device == "tablet", onClick = { device = "tablet" }, label = { Text("平板 WiFi") })
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("仅测 IPv4（省流）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("关闭时自动探测公网 IPv6 并独立豁免上报", fontSize = 11.sp, color = Color.Gray)
                        }
                        Switch(checked = ipv4Only, onCheckedChange = { ipv4Only = it })
                    }

                    OutlinedTextField(
                        value = testCountText,
                        onValueChange = { testCountText = it.filter { c -> c.isDigit() } },
                        label = { Text("日常 /20 冷门抽样数 (40~400)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = pingCountText,
                            onValueChange = { pingCountText = it.filter { c -> c.isDigit() } },
                            label = { Text("0%丢包次数 (1~3)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = maxConcText,
                            onValueChange = { maxConcText = it.filter { c -> c.isDigit() } },
                            label = { Text("海选并发 (8~36)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("第 3b 级稳态复测包大小", fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = steadySizeMb == 1, onClick = { viewModel.updateSteadySizeMb(1) }, label = { Text("1MB", fontSize = 12.sp) })
                            FilterChip(selected = steadySizeMb == 2, onClick = { viewModel.updateSteadySizeMb(2) }, label = { Text("2MB", fontSize = 12.sp) })
                        }
                    }

                    OutlinedButton(
                        onClick = { viewModel.fetchCloudflareIpRanges() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("从 Cloudflare 更新官方 CIDR 网段", fontSize = 12.sp)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("仅测试指定 CIDR 网段", fontSize = 13.sp)
                        Switch(checked = useSpecifiedIpSegments, onCheckedChange = { viewModel.updateUseSpecifiedIpSegments(it) })
                    }

                    if (useSpecifiedIpSegments) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("已选 ${selectedSpecifiedIpSegments.size} / ${availableIpSegments.size} 段", fontSize = 11.sp, color = Color(0xFF1976D2))
                            Row {
                                TextButton(onClick = { viewModel.selectAllSpecifiedIpSegments() }) { Text("全选", fontSize = 11.sp) }
                                TextButton(onClick = { viewModel.clearSpecifiedIpSegments() }) { Text("清空", fontSize = 11.sp) }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            availableIpSegments.forEach { seg ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.toggleSpecifiedIpSegment(seg) }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = seg in selectedSpecifiedIpSegments,
                                        onCheckedChange = { viewModel.toggleSpecifiedIpSegment(seg) },
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(seg, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                persistAll()
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

/**
 * 合并后的使用说明与网速体感标准弹窗（原 HelpGuideDialog + SpeedGuideDialog 合一）
 */
@Composable
fun GuideAndSpeedDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("使用说明与网速体感标准", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("1. Phase B 冷门挖掘漏斗", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF1976D2))
                Text("• 自动拉取 wetest/hostmonit/vps789 热点 IP 提取 /24 硬排除补集（仅云端与本地全空池时回退），按 CF /20 均匀分层做 0% 丢包海选。", fontSize = 12.sp)
                Text("• Colo 分桶限制 SIN 占比，优先保障 DE/US 代表性候选；在 Wi-Fi/5G 下校验 443 WS + 8443 XHTTP 双端口，并对云端赢家 /24 做单轮邻居追矿。", fontSize = 12.sp)

                Text("2. 权限隔离与原生 IPv6 豁免", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF1976D2))
                Text("• 手机端 IPv4 仅以 edge_only 身份按 20 V4 / 10 V6 分批入库，由 PC 端代理测速接力转正；原生 IPv6 池在云端独立豁免。", fontSize = 12.sp)

                Text("3. 网速 ↔ 真实体感参考 (1 MB/s = 8 Mbps)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF1976D2))
                SpeedTierRow("≥ 20 Mbps", "≥ 2.50 MB/s", "4K极佳：4K 流媒体秒开 / AI 与大文件极速", Color(0xFF2E7D32))
                SpeedTierRow("5 – 20 Mbps", "0.63 – 2.50 MB/s", "1080P流畅：日常视频、AI 与网页秒开", Color(0xFF1565C0))
                SpeedTierRow("1.5 – 5 Mbps", "0.19 – 0.63 MB/s", "网页可用：聊天/图文顺畅，高清需缓冲", Color(0xFFEF6C00))
                SpeedTierRow("< 1.5 Mbps", "< 0.19 MB/s", "偏慢：建议换段或仅作兜底", Color.Gray)

                Text("4. 防呆与端到端体验校验", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF1976D2))
                Text("• 开启 FlClash 代理时请将本应用加入「绕过应用列表」；端到端代理实测请使用配套 App B「代理体验诊断」。", fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("明白了") }
        }
    )
}

@Composable
private fun SpeedTierRow(mbps: String, mBps: String, desc: String, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(mbps, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = color)
            Text("($mBps)", fontSize = 11.sp, color = Color.Gray)
        }
        Text(desc, fontSize = 11.sp, color = Color(0xFF37474F))
    }
}

@Composable
fun AppUpdateDialog(
    info: AppUpdater.UpdateInfo,
    isDownloading: Boolean,
    progress: Int,
    message: String,
    onDownloadInstall: () -> Unit,
    onDismiss: () -> Unit
) {
    val sizeMb = if (info.apkSizeBytes > 0) String.format("%.1f MB", info.apkSizeBytes / (1024.0 * 1024.0)) else ""
    AlertDialog(
        onDismissRequest = { if (!isDownloading) onDismiss() },
        title = { Text("发现新版本 ${info.versionName}", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (sizeMb.isNotEmpty()) Text("安装包大小: $sizeMb", fontSize = 12.sp, color = Color.Gray)
                Text(info.releaseNotes, fontSize = 13.sp)
                if (isDownloading) {
                    LinearProgressIndicator(progress = (progress / 100f).coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
                    Text("下载进度: $progress%", fontSize = 12.sp, color = Color(0xFF1976D2))
                } else if (message.isNotEmpty()) {
                    Text(message, fontSize = 12.sp, color = Color(0xFF1976D2))
                }
            }
        },
        confirmButton = {
            Button(onClick = onDownloadInstall, enabled = !isDownloading) {
                Text(if (isDownloading) "下载中..." else "立即下载并安装")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isDownloading) { Text("暂不更新") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryDialog(
    viewModel: SpeedTestViewModel,
    onDismiss: () -> Unit
) {
    val historyRecords by viewModel.historyRecords.collectAsState()
    var expandedRecordTime by remember { mutableStateOf<Long?>(null) }
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("历史记录", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(modifier = Modifier.fillMaxWidth().height(420.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("共 ${historyRecords.size} 次记录", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    if (historyRecords.isNotEmpty()) {
                        Button(
                            onClick = {
                                expandedRecordTime = null
                                viewModel.clearAllHistoryRecords()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF44336)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) { Text("清空全部", color = Color.White, fontSize = 12.sp) }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                if (historyRecords.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无历史记录", color = Color.Gray, textAlign = TextAlign.Center)
                    }
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(historyRecords) { index, record ->
                            if (record.isNotEmpty()) {
                                val firstResult = record.first()
                                val recordTime = firstResult.testTime
                                val isExpanded = expandedRecordTime == recordTime
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF8F9FA))
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("记录 ${index + 1} (${record.size} 项)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                                Text(firstResult.getTestTimeFormatted(), fontSize = 11.sp, color = Color.Gray)
                                            }
                                            IconButton(
                                                onClick = {
                                                    if (isExpanded) expandedRecordTime = null
                                                    viewModel.deleteHistoryRecord(index)
                                                },
                                                modifier = Modifier.size(26.dp)
                                            ) {
                                                Icon(Icons.Default.Delete, contentDescription = "删除", tint = Color(0xFFF44336), modifier = Modifier.size(17.dp))
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        val showList = if (isExpanded) record else record.take(3)
                                        showList.forEach { res ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                        cm.setPrimaryClip(ClipData.newPlainText("IP Address", res.ipAddress))
                                                        Toast.makeText(context, "已复制：${res.ipAddress}", Toast.LENGTH_SHORT).show()
                                                    }
                                                    .padding(vertical = 2.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(
                                                    text = if (res.regionCode.isNotEmpty() && res.regionCode != "N/A") "${res.ipAddress} [${res.regionCode}]" else res.ipAddress,
                                                    fontSize = 12.sp
                                                )
                                                Text(
                                                    text = "${String.format("%.0f", res.avgLatency)}ms · ${String.format("%.2f", res.speedMbps)}M",
                                                    fontSize = 12.sp,
                                                    color = Color(0xFF1976D2)
                                                )
                                            }
                                        }
                                        if (record.size > 3) {
                                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                                TextButton(
                                                    onClick = { expandedRecordTime = if (isExpanded) null else recordTime },
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                                ) {
                                                    Text(if (isExpanded) "收起 ▴" else "展开全部 (${record.size}) ▾", fontSize = 11.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}
