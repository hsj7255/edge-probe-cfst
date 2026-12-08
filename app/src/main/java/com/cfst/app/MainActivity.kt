package com.cfst.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.time.Duration.Companion.seconds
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

    var showSettings by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showEdgeDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showUploadConfirm by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "EdgeProbe CFST",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color.White.copy(alpha = 0.22f)
                        ) {
                            Text(
                                text = "v2.3.4",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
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
                        Icon(
                            imageVector = Icons.Default.SystemUpdate,
                            contentDescription = "Check Update",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = { showHelpDialog = true }) {
                        Icon(
                            imageVector = Icons.Default.HelpOutline,
                            contentDescription = "Help",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = { showHistory = true }) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = "History",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings",
                            tint = Color.White
                        )
                    }
                }
            )
        }
    ) { padding ->
        var controlExpanded by remember { mutableStateOf(true) }
        LaunchedEffect(isTesting, results.size) {
            if (!isTesting && results.isNotEmpty()) {
                controlExpanded = false
            } else if (results.isEmpty()) {
                controlExpanded = true
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            if (!controlExpanded && results.isNotEmpty()) {
                // 测出结果后默认折叠成单行紧凑控制条，释放手机端列表高度
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFFE8F5E9)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (isTesting) statusMessage else "✅ 达标 ${results.size} · ${if (probePreset == SpeedTestViewModel.ProbePreset.FAST) "日常" else "深度"}",
                            fontSize = 12.sp,
                            color = Color(0xFF1B5E20),
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { controlExpanded = true }
                        )
                        OutlinedButton(
                            onClick = { if (isTesting) viewModel.stopTest() else viewModel.startTest() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Text(if (isTesting) "停止" else "重测", fontSize = 11.sp, maxLines = 1)
                        }
                        IconButton(
                            onClick = { showEdgeDialog = true },
                            enabled = !isTesting,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.Tune, contentDescription = "调音", tint = Color(0xFF2E7D32), modifier = Modifier.size(16.dp))
                        }
                        IconButton(
                            onClick = { controlExpanded = true },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.ExpandMore, contentDescription = "展开控制区", tint = Color(0xFF1B5E20), modifier = Modifier.size(18.dp))
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            } else {
                // 顶部一行环境状态条 + 调音 + 折叠按钮
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        EnvStatusBar(
                            envBanner = envBanner,
                            isTesting = isTesting,
                            onRefresh = { viewModel.refreshEnvBanner() },
                            onOpenConfig = { showEdgeDialog = true }
                        )
                    }
                    if (results.isNotEmpty()) {
                        IconButton(
                            onClick = { controlExpanded = false },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.ExpandLess, contentDescription = "收起控制区", tint = Color(0xFF1976D2))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 状态卡片
                StatusCard(
                    isTesting = isTesting,
                    progress = progress,
                    statusMessage = statusMessage
                )

                Spacer(modifier = Modifier.height(6.dp))

                // 场景预设芯片（日常快速 / Wi-Fi 深度挖矿 / 仅先测延迟地区）
                PresetBar(
                    isTesting = isTesting,
                    preset = probePreset,
                    stage1Only = stage1Only,
                    onSelectPreset = { viewModel.updateProbePreset(it) },
                    onToggleStage1Only = { viewModel.updateStage1Only(!stage1Only) }
                )

                Spacer(modifier = Modifier.height(6.dp))

                // 主控制按钮栏（单一主按钮「一键测速优选」+ 复制最佳 + 清空）
                ControlBar(
                    isTesting = isTesting,
                    hasResults = results.isNotEmpty(),
                    onStartClick = { viewModel.startTest() },
                    onStopClick = { viewModel.stopTest() },
                    onCopyBestClick = {
                        viewModel.getBestIp()?.let { viewModel.copyIp(it.ipAddress) }
                    },
                    onClearClick = { viewModel.clearResults() }
                )

                Spacer(modifier = Modifier.height(6.dp))
            }

            // 结果工作台 (撑满剩余高度)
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
                totalResultCount = results.size,
                availableColos = availableColos,
                coloFilter = coloFilter,
                selectedIps = selectedIps,
                minSpeedMbps = edgeConfig.minSpeedMbps,
                isTesting = isTesting,
                sortByLatency = sortByLatency,
                useMBps = useMBps,
                onToggleUnit = { viewModel.toggleSpeedUnit() },
                onSelectColo = { viewModel.updateColoFilter(it) },
                onToggleSelect = { ip -> viewModel.toggleSelectIp(ip) },
                onSelectAll = { viewModel.selectAllIps() },
                onInvertSelect = { viewModel.invertSelectedIps() },
                onClearSelect = { viewModel.clearSelectedIps() },
                onSelectByMinSpeed = { viewModel.selectBySpeedThreshold(edgeConfig.minSpeedMbps) },
                onSelectByCriteria = { minM, maxMs -> viewModel.selectByCriteria(minM, maxMs) },
                onSelectHighSpeed = { viewModel.selectBySpeedThreshold(3.0) },
                onSelectLowLatency = { viewModel.selectByLatency(250.0) },
                onSelectTop10 = { viewModel.selectTopN(10) },
                onTestSelectedBandwidth = { viewModel.testSelectedBandwidth() },
                onTestSingleIp = { ip -> viewModel.testSingleIpBandwidth(ip) },
                onUploadSelected = { showUploadConfirm = true },
                onToggleSort = { viewModel.updateSortByLatency(!sortByLatency) },
                onExportClick = { showExportDialog = true },
                onCopyClick = { ip -> viewModel.copyIp(ip) }
            )
        }
    }

    // 设置对话框
    if (showSettings) {
        EnhancedSettingsDialog(
            viewModel = viewModel,
            onDismiss = { showSettings = false }
        )
    }

    // 历史记录对话框
    if (showHistory) {
        HistoryDialog(
            viewModel = viewModel,
            onDismiss = { showHistory = false }
        )
    }

    // 导出对话框
    if (showExportDialog) {
        ExportDialog(
            results = results,
            onDismiss = { showExportDialog = false }
        )
    }

    // EdgeNode 上报配置对话框
    if (showEdgeDialog) {
        EdgeNodeConfigDialog(
            config = edgeConfig,
            onSave = {
                viewModel.updateEdgeConfig(it)
                showEdgeDialog = false
            },
            onImportJson = { raw -> viewModel.importEdgeConfigJson(raw) },
            onExportJson = { viewModel.exportEdgeConfigJson() },
            onDismiss = { showEdgeDialog = false }
        )
    }

    // App 内更新检查与下载对话框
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

    // 使用说明弹窗
    if (showHelpDialog) {
        HelpGuideDialog(onDismiss = { showHelpDialog = false })
    }

    // 上传前二次确认弹窗（防误传低速 IP）
    if (showUploadConfirm) {
        val selectedList = results.filter { it.ipAddress in selectedIps }
        val minM = edgeConfig.minSpeedMbps
        val lowCount = if (minM > 0.0) selectedList.count { it.speedMbps < minM } else 0
        val highCount = selectedList.size - lowCount
        val minSpd = selectedList.minOfOrNull { it.speedMbps } ?: 0.0
        val maxSpd = selectedList.maxOfOrNull { it.speedMbps } ?: 0.0
        AlertDialog(
            onDismissRequest = { showUploadConfirm = false },
            title = { Text("确认上传到云端库？", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("已勾选 ${selectedList.size} 个 IP（速率范围 ${String.format("%.2f", minSpd)} ~ ${String.format("%.2f", maxSpd)} Mbps）", fontSize = 13.sp)
                    if (lowCount > 0) {
                        Text(
                            text = "⚠️ 注意：其中有 $lowCount 个 IP 低于最低门槛 (${String.format("%.1f", minM)} Mbps)！建议仅上传达标的 $highCount 个高速 IP。",
                            fontSize = 12.sp,
                            color = Color(0xFFD84315),
                            fontWeight = FontWeight.Medium
                        )
                    } else {
                        Text("全部所选 IP 均已达到门槛，确认后将执行双端口核验并同步云端。", fontSize = 12.sp, color = Color(0xFF2E7D32))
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
                    ) { Text("全部上传(${selectedList.size})", fontSize = 12.sp) }
                }
            },
            dismissButton = {
                TextButton(onClick = { showUploadConfirm = false }) { Text("取消") }
            }
        )
    }
}

@Composable
fun StatusCard(
    isTesting: Boolean,
    progress: SpeedTestEngine.TestProgress,
    statusMessage: String
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isTesting) Color(0xFFE3F2FD) else Color(0xFFF5F5F5)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 进度指示器
            if (isTesting) {
                val progressValue = if (progress.total > 0) progress.current.toFloat() / progress.total.toFloat() else 0f
                CircularProgressIndicator(
                    progress = progressValue,
                    modifier = Modifier.size(56.dp),
                    color = Color(0xFF1976D2),
                    strokeWidth = 4.dp
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "${progress.current} / ${progress.total}",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            } else {
                Icon(
                    imageVector = Icons.Default.CloudQueue,
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                    tint = Color(0xFF1976D2)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = if (statusMessage.isNotEmpty()) statusMessage else "准备就绪，点击开始测速",
                    fontSize = 13.sp,
                    color = Color.Gray,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (isTesting && progress.currentIp.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = progress.currentIp,
                        fontSize = 12.sp,
                        color = Color(0xFF1976D2),
                        fontWeight = FontWeight.Medium,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnvStatusBar(
    envBanner: String,
    isTesting: Boolean,
    onRefresh: () -> Unit,
    onOpenConfig: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFFE8F5E9)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = !isTesting, onClick = onRefresh)
            ) {
                Icon(
                    imageVector = Icons.Default.VerifiedUser,
                    contentDescription = null,
                    tint = Color(0xFF2E7D32),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = envBanner,
                    fontSize = 12.sp,
                    color = Color(0xFF1B5E20),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onOpenConfig,
                enabled = !isTesting,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(Icons.Default.Tune, contentDescription = "EdgeNode Config", tint = Color(0xFF2E7D32), modifier = Modifier.size(18.dp))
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
            label = { Text("⚡ 日常快速 (云端+优选+新段)", fontSize = 11.sp, maxLines = 1) }
        )
        FilterChip(
            selected = preset == SpeedTestViewModel.ProbePreset.DEEP_WIFI,
            onClick = { onSelectPreset(SpeedTestViewModel.ProbePreset.DEEP_WIFI) },
            enabled = !isTesting,
            label = { Text("⛏ Wi-Fi深度挖矿 (260+追矿)", fontSize = 11.sp, maxLines = 1) }
        )
        FilterChip(
            selected = stage1Only,
            onClick = onToggleStage1Only,
            enabled = !isTesting,
            label = { Text("仅测延迟/地区", fontSize = 11.sp, maxLines = 1) }
        )
    }
}

@Composable
fun ControlBar(
    isTesting: Boolean,
    hasResults: Boolean,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onCopyBestClick: () -> Unit,
    onClearClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Button(
            onClick = if (isTesting) onStopClick else onStartClick,
            modifier = Modifier.weight(1.5f),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isTesting) Color(0xFFF44336) else Color(0xFF1976D2)
            )
        ) {
            Icon(
                imageVector = if (isTesting) Icons.Default.Stop else Icons.Default.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(text = if (isTesting) "停止" else "一键测速优选", maxLines = 1)
        }

        OutlinedButton(
            onClick = onCopyBestClick,
            enabled = hasResults,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
        ) {
            Text(text = "复制最佳", fontSize = 12.sp, maxLines = 1)
        }

        OutlinedButton(
            onClick = onClearClick,
            enabled = hasResults && !isTesting,
            modifier = Modifier.weight(0.8f),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
        ) {
            Text(text = "清空", fontSize = 12.sp, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColumnScope.ResultsWorkspace(
    results: List<SpeedTestResult>,
    totalResultCount: Int,
    availableColos: List<Pair<String, Int>>,
    coloFilter: String,
    selectedIps: Set<String>,
    minSpeedMbps: Double,
    isTesting: Boolean,
    sortByLatency: Boolean,
    useMBps: Boolean,
    onToggleUnit: () -> Unit,
    onSelectColo: (String) -> Unit,
    onToggleSelect: (String) -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelect: () -> Unit,
    onClearSelect: () -> Unit,
    onSelectByMinSpeed: () -> Unit,
    onSelectByCriteria: (Double?, Double?) -> Unit,
    onSelectHighSpeed: () -> Unit,
    onSelectLowLatency: () -> Unit,
    onSelectTop10: () -> Unit,
    onTestSelectedBandwidth: () -> Unit,
    onTestSingleIp: (String) -> Unit,
    onUploadSelected: () -> Unit,
    onToggleSort: () -> Unit,
    onExportClick: () -> Unit,
    onCopyClick: (String) -> Unit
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
            var showSpeedGuide by remember { mutableStateOf(false) }
            var showCriteriaDialog by remember { mutableStateOf(false) }
            var showColoMenu by remember { mutableStateOf(false) }
            val defaultUnitMin = if (useMBps) (minSpeedMbps / 8.0) else minSpeedMbps
            var customMinSpeed by remember(minSpeedMbps, useMBps) {
                mutableStateOf(if (defaultUnitMin > 0.0) String.format("%.2f", defaultUnitMin).trimEnd('0').trimEnd('.') else "")
            }
            var customMaxLat by remember { mutableStateOf("") }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (coloFilter == "ALL") "结果 (${results.size})" else "结果 (${results.size}/$totalResultCount)",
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
                    IconButton(
                        onClick = { showSpeedGuide = true },
                        modifier = Modifier.size(22.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.HelpOutline,
                            contentDescription = "网速体感标准",
                            tint = Color(0xFF1976D2),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onToggleSort,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sort,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Text(
                            text = if (sortByLatency) "延迟" else "速度",
                            fontSize = 11.sp
                        )
                    }

                    IconButton(
                        onClick = onExportClick,
                        enabled = results.isNotEmpty(),
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Export",
                            tint = if (results.isNotEmpty()) Color(0xFF1976D2) else Color.Gray,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            if (results.isNotEmpty() || totalResultCount > 0) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val unitLabel = if (useMBps) "MB/s" else "M"
                    val critLabel = buildString {
                        append("⚙ 标准")
                        if (customMinSpeed.isNotBlank()) append(" ≥$customMinSpeed$unitLabel")
                        if (customMaxLat.isNotBlank()) append(" ≤${customMaxLat}ms")
                    }
                    BatchActionChip(critLabel, enabled = !isTesting, onClick = { showCriteriaDialog = true })

                    // 地区下拉框选择
                    Box {
                        val coloLabel = if (coloFilter == "ALL") "地区: 全部 ▾" else "地区: $coloFilter ▾"
                        BatchActionChip(coloLabel, enabled = !isTesting && availableColos.isNotEmpty(), onClick = { showColoMenu = true })
                        DropdownMenu(
                            expanded = showColoMenu,
                            onDismissRequest = { showColoMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("全部地区 ($totalResultCount)", fontSize = 13.sp) },
                                onClick = {
                                    onSelectColo("ALL")
                                    showColoMenu = false
                                }
                            )
                            availableColos.forEach { (colo, cnt) ->
                                DropdownMenuItem(
                                    text = { Text("$colo ($cnt)", fontSize = 13.sp) },
                                    onClick = {
                                        onSelectColo(colo)
                                        showColoMenu = false
                                    }
                                )
                            }
                        }
                    }

                    BatchActionChip("Top10", enabled = !isTesting, onClick = onSelectTop10)
                    BatchActionChip("全选", enabled = !isTesting, onClick = onSelectAll)
                    BatchActionChip("反选", enabled = !isTesting, onClick = onInvertSelect)
                    if (selectedIps.isNotEmpty()) {
                        BatchActionChip("清空(${selectedIps.size})", enabled = !isTesting, onClick = onClearSelect)
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            if (results.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "暂无测速结果",
                        color = Color.Gray,
                        fontSize = 14.sp
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items(results) { result ->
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
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF2E7D32)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "已选 ${selectedIps.size} 个 IP",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = onTestSelectedBandwidth,
                                enabled = !isTesting,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("测带宽", fontSize = 11.sp, maxLines = 1)
                            }
                            Button(
                                onClick = onUploadSelected,
                                enabled = !isTesting,
                                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF2E7D32)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("上传(${selectedIps.size})", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                        }
                    }
                }
            }

            if (showCriteriaDialog) {
                AlertDialog(
                    onDismissRequest = { showCriteriaDialog = false },
                    title = { Text("按标准自动勾选", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
                    text = {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = customMinSpeed,
                                onValueChange = { customMinSpeed = it.filter { ch -> ch.isDigit() || ch == '.' } },
                                label = { Text(if (useMBps) "最低MB/s" else "最低Mbps", fontSize = 11.sp) },
                                placeholder = { Text("0", fontSize = 12.sp) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = customMaxLat,
                                onValueChange = { customMaxLat = it.filter { ch -> ch.isDigit() || ch == '.' } },
                                label = { Text("最大ms", fontSize = 11.sp) },
                                placeholder = { Text("不限", fontSize = 12.sp) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    },
                    confirmButton = {
                        Button(onClick = {
                            onSelectByCriteria(customMinSpeed.toDoubleOrNull(), customMaxLat.toDoubleOrNull())
                            showCriteriaDialog = false
                        }) {
                            Text("应用勾选")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showCriteriaDialog = false }) { Text("取消") }
                    }
                )
            }
            if (showSpeedGuide) {
                SpeedGuideDialog(onDismiss = { showSpeedGuide = false })
            }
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

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) Color(0xFFE8F5E9) else Color(0xFFFAFAFA)
        ),
        onClick = {
            if (!isTesting) {
                onTestSingleIp()
            }
        }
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
            // IP 地址与紧凑标签
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = result.ipAddress,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1
                    )
                    if (result.regionCode.isNotEmpty() && result.regionCode != "N/A") {
                        Spacer(modifier = Modifier.width(5.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFFE3F2FD)
                        ) {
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
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = "${result.packetLoss}%丢包",
                        fontSize = 11.sp,
                        color = if (result.packetLoss == 0.0) Color(0xFF4CAF50) else Color(0xFFFF9800)
                    )
                    val mbps = result.speedMbps
                    if (mbps > 0.0) {
                        val (feelText, feelColor) = when {
                            mbps >= 20.0 -> "4K极佳" to Color(0xFF2E7D32)
                            mbps >= 5.0 -> "1080P流畅" to Color(0xFF1565C0)
                            mbps >= 1.5 -> "网页可用" to Color(0xFFEF6C00)
                            else -> "偏慢" to Color.Gray
                        }
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = feelColor.copy(alpha = 0.12f)
                        ) {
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

            // 延迟、速率与独立复制按钮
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
                            result.avgLatency < 100 -> Color(0xFF4CAF50)
                            result.avgLatency < 200 -> Color(0xFFFF9800)
                            else -> Color(0xFFF44336)
                        }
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


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnhancedSettingsDialog(
    viewModel: SpeedTestViewModel,
    onDismiss: () -> Unit
) {
    val testCount by viewModel.testCount.collectAsState()
    val pingCount by viewModel.pingCount.collectAsState()
    val maxConcurrentPings by viewModel.maxConcurrentPings.collectAsState()
    val enableDownloadTest by viewModel.enableDownloadTest.collectAsState()
    val speedLimit by viewModel.speedLimit.collectAsState()
    val latencyLimit by viewModel.latencyLimit.collectAsState()
    val downloadTestCount by viewModel.downloadTestCount.collectAsState()
    val downloadDuration by viewModel.downloadDuration.collectAsState()
    val useProxy by viewModel.useProxy.collectAsState()
    val proxyUrl by viewModel.proxyUrl.collectAsState()
    val edgeConfig by viewModel.edgeConfig.collectAsState()
    val steadySizeMb by viewModel.steadySizeMb.collectAsState()
    val useSpecifiedIpSegments by viewModel.useSpecifiedIpSegments.collectAsState()
    val availableIpSegments by viewModel.availableIpSegments.collectAsState()
    val selectedSpecifiedIpSegments by viewModel.selectedSpecifiedIpSegments.collectAsState()
    val enableTargetProbe by viewModel.enableTargetProbe.collectAsState()
    val targetDomain by viewModel.targetDomain.collectAsState()
    val targetWsPath by viewModel.targetWsPath.collectAsState()

    var showSpecifiedSegmentsDialog by remember { mutableStateOf(false) }
    var showDropdownByClick by remember { mutableStateOf(false) }

    var testCountText by remember { mutableStateOf(testCount.toString()) }
    var pingCountText by remember { mutableStateOf(pingCount.toString()) }
    var maxConcurrentPingsText by remember { mutableStateOf(maxConcurrentPings.toString()) }
    var speedLimitText by remember { mutableStateOf(if (speedLimit <= 0.0) "0.0" else String.format("%.1f", speedLimit * 8.0)) }
    var latencyLimitText by remember { mutableStateOf(latencyLimit.toString()) }
    var downloadTestCountText by remember { mutableStateOf(downloadTestCount.toString()) }
    var downloadDurationText by remember { mutableStateOf(downloadDuration.toString()) }
    var proxyUrlText by remember { mutableStateOf(proxyUrl) }
    var targetDomainText by remember { mutableStateOf(targetDomain) }
    var targetWsPathText by remember { mutableStateOf(targetWsPath) }

    val mirrorSites = viewModel.getMirrorSites()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "设置",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
                TextButton(
                    onClick = {
                        viewModel.resetToDefaultSettings()
                        testCountText = "100"
                        pingCountText = "3"
                        maxConcurrentPingsText = "8"
                        downloadTestCountText = "30"
                        downloadDurationText = "10"
                        speedLimitText = "0.0"
                        latencyLimitText = "0.0"
                        proxyUrlText = ""
                        targetDomainText = ""
                        targetWsPathText = ""
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(text = "恢复默认", fontSize = 12.sp)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 卡片 1：TCP Ping 探测配置
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF8F9FA))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "TCP Ping 探测参数",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1976D2),
                            fontSize = 14.sp
                        )

                        OutlinedTextField(
                            value = testCountText,
                            onValueChange = {
                                testCountText = it
                                it.toIntOrNull()?.let(viewModel::updateTestCount)
                            },
                            label = { Text("测试 IP 数量") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = pingCountText,
                            onValueChange = {
                                pingCountText = it
                                it.toIntOrNull()?.let(viewModel::updatePingCount)
                            },
                            label = { Text("单 IP Ping 次数") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = maxConcurrentPingsText,
                            onValueChange = {
                                maxConcurrentPingsText = it
                                it.toIntOrNull()?.let(viewModel::updateMaxConcurrentPings)
                            },
                            label = { Text("Ping 并发数") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // 卡片 2：下载测速策略与阈值
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF8F9FA))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "下载测速策略与阈值",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1976D2),
                            fontSize = 14.sp
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = "启用下载测速", fontSize = 14.sp)
                            Switch(
                                checked = enableDownloadTest,
                                onCheckedChange = { viewModel.updateEnableDownloadTest(it) }
                            )
                        }

                        if (enableDownloadTest) {
                            OutlinedTextField(
                                value = downloadTestCountText,
                                onValueChange = {
                                    downloadTestCountText = it
                                    it.toIntOrNull()?.let(viewModel::updateDownloadTestCount)
                                },
                                label = { Text("精测 IP 数量 (延迟最低的前 N 个)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth()
                            )

                            OutlinedTextField(
                                value = downloadDurationText,
                                onValueChange = {
                                    downloadDurationText = it
                                    it.toIntOrNull()?.let(viewModel::updateDownloadDuration)
                                },
                                label = { Text("下载测速时长 (秒)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth()
                            )

                            OutlinedTextField(
                                value = speedLimitText,
                                onValueChange = {
                                    speedLimitText = it
                                    it.toDoubleOrNull()?.let { mbps -> viewModel.updateSpeedLimit(mbps / 8.0) }
                                },
                                label = { Text("速度下限 (Mbps，0 为不限)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.fillMaxWidth()
                            )

                            OutlinedTextField(
                                value = latencyLimitText,
                                onValueChange = {
                                    latencyLimitText = it
                                    it.toDoubleOrNull()?.let(viewModel::updateLatencyLimit)
                                },
                                label = { Text("延迟上限 (ms，0 为不限)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                // 卡片 3：IP 地址池与网络管理
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF8F9FA))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "IP 地址池与网络管理",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1976D2),
                            fontSize = 14.sp
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = "仅测 IPv4（省流）", fontSize = 14.sp)
                                Text(text = "关闭时自动探测公网 IPv6 并双栈同测", fontSize = 11.sp, color = Color.Gray)
                            }
                            Switch(
                                checked = edgeConfig.ipv4OnlySaveData,
                                onCheckedChange = {
                                    viewModel.updateEdgeConfig(edgeConfig.copy(ipv4OnlySaveData = it))
                                }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = "第 3b 级稳态复测包大小", fontSize = 14.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = steadySizeMb == 1,
                                    onClick = { viewModel.updateSteadySizeMb(1) },
                                    label = { Text("1MB", fontSize = 12.sp) }
                                )
                                FilterChip(
                                    selected = steadySizeMb == 2,
                                    onClick = { viewModel.updateSteadySizeMb(2) },
                                    label = { Text("2MB", fontSize = 12.sp) }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = "仅测试指定 IP 段", fontSize = 14.sp)
                            Switch(
                                checked = useSpecifiedIpSegments,
                                onCheckedChange = {
                                    viewModel.updateUseSpecifiedIpSegments(it)
                                    if (it) {
                                        showSpecifiedSegmentsDialog = true
                                    }
                                }
                            )
                        }

                        if (useSpecifiedIpSegments) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFFEBF3FC))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "已选 ${selectedSpecifiedIpSegments.size} / ${availableIpSegments.size} 个 IP 段",
                                        fontSize = 12.sp,
                                        color = Color(0xFF1976D2)
                                    )
                                    Button(
                                        onClick = { showSpecifiedSegmentsDialog = true },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(text = "选择指定 IP 段")
                                    }
                                }
                            }
                        }
                        // 自定义域名连通性校验开关
                        // 目标域名/节点连通性校验 (合二为一)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = "目标域名/节点连通性校验", fontSize = 14.sp)
                            Switch(
                                checked = enableTargetProbe,
                                onCheckedChange = { viewModel.updateEnableTargetProbe(it) }
                            )
                        }

                        if (enableTargetProbe) {
                            val isWsMode = targetWsPathText.trim().isNotBlank()
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isWsMode) Color(0xFFF3E5F5) else Color(0xFFE8F5E9)
                                )
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedTextField(
                                        value = targetDomainText,
                                        onValueChange = {
                                            targetDomainText = it
                                            viewModel.updateTargetDomain(it)
                                        },
                                        label = { Text("目标域名 / SNI") },
                                        placeholder = { Text("例如：my.domain.com") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )

                                    OutlinedTextField(
                                        value = targetWsPathText,
                                        onValueChange = {
                                            targetWsPathText = it
                                            viewModel.updateTargetWsPath(it)
                                        },
                                        label = { Text("专属通道路径 (可选)") },
                                        placeholder = { Text("例如：/api/v1/stream (留空仅测网页)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )

                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (isWsMode) Color(0xFF7B1FA2).copy(alpha = 0.12f) else Color(0xFF2E7D32).copy(alpha = 0.12f)
                                    ) {
                                        Text(
                                            text = if (isWsMode) {
                                                "⚡ 当前模式：专属通道 (WS) 全链路穿透校验 (过滤假通死节点)"
                                            } else {
                                                "🌐 当前模式：Web 网页 TLS 连通性校验"
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isWsMode) Color(0xFF7B1FA2) else Color(0xFF2E7D32),
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // 数据源更新按钮
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { viewModel.fetchCloudflareIpRanges() },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                            ) {
                                Text(text = "从 Cloudflare 更新", fontSize = 12.sp, maxLines = 1)
                            }
                            Button(
                                onClick = { viewModel.fetchGithubIpRanges() },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                            ) {
                                Text(text = "从 GitHub 更新", fontSize = 12.sp, maxLines = 1)
                            }
                        }

                        // 自定义镜像网址设置
                        Box(modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = proxyUrlText,
                                onValueChange = { text ->
                                    proxyUrlText = text
                                    viewModel.updateProxyUrl(text)
                                },
                                label = { Text("自定义镜像网址") },
                                placeholder = { Text("例如：https://ghproxy.com/...") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { focusState ->
                                        if (focusState.isFocused && mirrorSites.isNotEmpty()) {
                                            showDropdownByClick = true
                                        }
                                    },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                singleLine = false,
                                maxLines = 2
                            )

                            DropdownMenu(
                                expanded = showDropdownByClick && mirrorSites.isNotEmpty(),
                                onDismissRequest = { showDropdownByClick = false },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "手动输入自定义网址",
                                            fontSize = 12.sp,
                                            fontStyle = FontStyle.Italic
                                        )
                                    },
                                    onClick = { showDropdownByClick = false }
                                )
                                Divider()
                                mirrorSites.forEach { site ->
                                    DropdownMenuItem(
                                        text = { Text(text = site, fontSize = 12.sp) },
                                        onClick = {
                                            proxyUrlText = site
                                            viewModel.updateProxyUrl(site)
                                            showDropdownByClick = false
                                        }
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = "使用自定义镜像", fontSize = 14.sp)
                            Switch(
                                checked = useProxy,
                                onCheckedChange = { viewModel.updateUseProxy(it) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成")
            }
        }
    )

    if (showSpecifiedSegmentsDialog) {
        SpecifiedSegmentsDialog(
            title = "选择指定 IP 段",
            segments = availableIpSegments,
            selectedSegments = selectedSpecifiedIpSegments,
            onToggleSegment = viewModel::toggleSpecifiedIpSegment,
            onSelectAll = viewModel::selectAllSpecifiedIpSegments,
            onClearAll = viewModel::clearSpecifiedIpSegments,
            onDismiss = { showSpecifiedSegmentsDialog = false }
        )
    }
}

@Composable
fun SpecifiedSegmentsDialog(
    title: String,
    segments: List<String>,
    selectedSegments: Set<String>,
    onToggleSegment: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "共 ${segments.size} 个 IP 段，已选 ${selectedSegments.size} 个",
                        fontSize = 12.sp,
                        color = Color.Gray
                    )
                    Row {
                        TextButton(onClick = onSelectAll) {
                            Text("全选")
                        }
                        TextButton(onClick = onClearAll) {
                            Text("清空")
                        }
                    }
                }

                if (segments.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = "当前没有可供选择的 IP 段", color = Color.Gray)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.height(320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(segments) { segment ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleSegment(segment) },
                                colors = CardDefaults.cardColors(containerColor = Color(0xFFFAFAFA))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Checkbox(
                                        checked = segment in selectedSegments,
                                        onCheckedChange = { onToggleSegment(segment) }
                                    )
                                    Text(
                                        text = segment,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

@Composable
fun ExportDialog(
    results: List<SpeedTestResult>,
    onDismiss: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current

    val csvContent = remember {
        buildString {
            appendLine(SpeedTestResult.getCsvHeader())
            results.forEach { appendLine(it.toCsvString()) }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = "导出结果") },
        text = {
            Column {
                Text(
                    text = "共 ${results.size} 条结果",
                    fontWeight = FontWeight.Bold,
                    color = Color.Black
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "点击复制按钮将 CSV 格式结果复制到剪贴板",
                    fontSize = 14.sp,
                    color = Color.Gray
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clipboardManager.setText(AnnotatedString(csvContent))
                onDismiss()
            }) {
                Text("复制到剪贴板")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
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
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "历史记录",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(440.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "共 ${historyRecords.size} 次测试记录",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )

                    if (historyRecords.isNotEmpty()) {
                        Button(
                            onClick = {
                                expandedRecordTime = null
                                viewModel.clearAllHistoryRecords()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF44336)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text("清空全部", color = Color.White, fontSize = 12.sp)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (historyRecords.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "暂无历史记录",
                            color = Color.Gray,
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(historyRecords) { index: Int, record: List<SpeedTestResult> ->
                            if (record.isNotEmpty()) {
                                val firstResult = record.first()
                                val recordTime = firstResult.testTime
                                val isExpanded = expandedRecordTime == recordTime

                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF8F9FA))
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp)
                                    ) {
                                        // 记录标题、时间和删除按钮
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "记录 ${index + 1} (${record.size} 个结果)",
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 14.sp
                                                )
                                                Text(
                                                    text = firstResult.getTestTimeFormatted(),
                                                    fontSize = 11.sp,
                                                    color = Color.Gray
                                                )
                                            }

                                            IconButton(
                                                onClick = {
                                                    if (isExpanded) expandedRecordTime = null
                                                    viewModel.deleteHistoryRecord(index)
                                                },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Delete,
                                                    contentDescription = "Delete Record",
                                                    tint = Color(0xFFF44336),
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(6.dp))

                                        // 若未展开，展示 Top 3 预览
                                        if (!isExpanded) {
                                            val previewList = record.take(3)
                                            previewList.forEach { result ->
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 2.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Text(
                                                            text = result.ipAddress,
                                                            fontSize = 12.sp
                                                        )
                                                        if (result.regionCode.isNotEmpty() && result.regionCode != "N/A") {
                                                            Spacer(modifier = Modifier.width(4.dp))
                                                            Text(
                                                                text = "[${result.regionCode}]",
                                                                fontSize = 10.sp,
                                                                color = Color(0xFF1976D2),
                                                                fontWeight = FontWeight.Bold
                                                            )
                                                        }
                                                    }
                                                    Row {
                                                        Text(
                                                            text = "${String.format("%.1f", result.avgLatency)}ms ",
                                                            fontSize = 12.sp,
                                                            color = Color.Gray
                                                        )
                                                        Text(
                                                            text = "${String.format("%.2f", result.speedMbps)} Mbps",
                                                            fontSize = 12.sp,
                                                            color = Color(0xFF1976D2)
                                                        )
                                                    }
                                                }
                                            }
                                        } else {
                                            // 若已展开，展示手风琴内嵌的完整列表
                                            Divider(modifier = Modifier.padding(vertical = 6.dp))
                                            Column(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                record.forEach { result ->
                                                    Card(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        colors = CardDefaults.cardColors(containerColor = Color.White),
                                                        onClick = {
                                                            val clip = ClipData.newPlainText("IP Address", result.ipAddress)
                                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                            cm.setPrimaryClip(clip)
                                                            Toast.makeText(context, "已复制：${result.ipAddress}", Toast.LENGTH_SHORT).show()
                                                        }
                                                    ) {
                                                        Column(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(8.dp)
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.fillMaxWidth(),
                                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                                verticalAlignment = Alignment.CenterVertically
                                                            ) {
                                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                                    Text(
                                                                        text = result.ipAddress,
                                                                        fontWeight = FontWeight.Bold,
                                                                        fontSize = 13.sp
                                                                    )
                                                                    if (result.regionCode.isNotEmpty() && result.regionCode != "N/A") {
                                                                        Spacer(modifier = Modifier.width(4.dp))
                                                                        Surface(
                                                                            shape = RoundedCornerShape(3.dp),
                                                                            color = Color(0xFFE3F2FD)
                                                                        ) {
                                                                            Text(
                                                                                text = result.regionCode,
                                                                                fontSize = 9.sp,
                                                                                fontWeight = FontWeight.Bold,
                                                                                color = Color(0xFF1976D2),
                                                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                                            )
                                                                        }
                                                                    }
                                                                }
                                                                Text(
                                                                    text = "${result.packetLoss}% 丢包",
                                                                    fontSize = 11.sp,
                                                                    color = if (result.packetLoss == 0.0) Color(0xFF4CAF50) else Color(0xFFFF9800)
                                                                )
                                                            }
                                                            Row(
                                                                modifier = Modifier.fillMaxWidth(),
                                                                horizontalArrangement = Arrangement.SpaceBetween
                                                            ) {
                                                                Text(
                                                                    text = "延迟: ${String.format("%.2f", result.avgLatency)} ms",
                                                                    fontSize = 11.sp,
                                                                    color = Color.Gray
                                                                )
                                                                Text(
                                                                    text = "下载: ${String.format("%.2f", result.speedMbps)} Mbps",
                                                                    fontSize = 11.sp,
                                                                    color = Color(0xFF1976D2)
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(4.dp))

                                        // 展开 / 折叠切换按钮
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End
                                        ) {
                                            TextButton(
                                                onClick = {
                                                    expandedRecordTime = if (isExpanded) null else recordTime
                                                },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Text(
                                                    text = if (isExpanded) "收起 ▴" else "展开全部 (${record.size}项) ▾",
                                                    fontSize = 12.sp,
                                                    color = Color(0xFF1976D2)
                                                )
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
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EdgeNodeConfigDialog(
    config: EdgeNodeReporter.Config,
    onSave: (EdgeNodeReporter.Config) -> Unit,
    onImportJson: (String) -> Boolean,
    onExportJson: () -> String,
    onDismiss: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    var baseUrl by remember(config) { mutableStateOf(config.reportBase) }
    var authKey by remember(config) { mutableStateOf(config.authKey) }
    var deDomain by remember(config) { mutableStateOf(config.deDomain) }
    var usDomain by remember(config) { mutableStateOf(config.usDomain) }
    var wsPath by remember(config) { mutableStateOf(config.wsPath) }
    var xhPath by remember(config) { mutableStateOf(config.xhPath) }
    var device by remember(config) { mutableStateOf(config.device) }
    var autoUpload by remember(config) { mutableStateOf(config.autoUpload) }
    var flclashBypass by remember(config) { mutableStateOf(config.flclashBypassConfigured) }
    var maxV4Text by remember(config) { mutableStateOf(config.maxUploadV4.toString()) }
    var maxV6Text by remember(config) { mutableStateOf(config.maxUploadV6.toString()) }
    var minSpeedText by remember(config) { mutableStateOf(config.minSpeedMbps.toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("EdgeNode 与绕过配置", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilledTonalButton(
                        onClick = {
                            val txt = clipboardManager.getText()?.text?.toString().orEmpty()
                            if (txt.isBlank()) {
                                Toast.makeText(context, "剪贴板为空，请先复制配置 JSON", Toast.LENGTH_SHORT).show()
                            } else if (onImportJson(txt)) {
                                Toast.makeText(context, "配置 JSON 导入并保存成功！", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "剪贴板不是有效的配置 JSON", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                    ) {
                        Text("📋 导入 JSON", fontSize = 12.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(onExportJson()))
                            Toast.makeText(context, "当前配置 JSON 已复制到剪贴板！", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                    ) {
                        Text("📤 导出 JSON", fontSize = 12.sp, maxLines = 1)
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("已配置 FlClash 绕过应用", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("允许 VPN 开启时直连测速（开测前 1s 自动校验出口）", fontSize = 11.sp, color = Color.Gray)
                    }
                    Switch(checked = flclashBypass, onCheckedChange = { flclashBypass = it })
                }
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("上报端点 (report_base)") },
                    placeholder = { Text("https://report.example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = authKey,
                    onValueChange = { authKey = it },
                    label = { Text("鉴权密钥 (auth_key)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = deDomain,
                    onValueChange = { deDomain = it },
                    label = { Text("欧洲校验域名 (de_domain)") },
                    placeholder = { Text("de.example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = usDomain,
                    onValueChange = { usDomain = it },
                    label = { Text("北美校验域名 (us_domain)") },
                    placeholder = { Text("us.example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = wsPath,
                        onValueChange = { wsPath = it },
                        label = { Text("WS 路径") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = xhPath,
                        onValueChange = { xhPath = it },
                        label = { Text("XHTTP 路径") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = maxV4Text,
                        onValueChange = { maxV4Text = it.filter { ch -> ch.isDigit() } },
                        label = { Text("上传 IPv4 上限") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = maxV6Text,
                        onValueChange = { maxV6Text = it.filter { ch -> ch.isDigit() } },
                        label = { Text("上传 IPv6 上限") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = minSpeedText,
                    onValueChange = { minSpeedText = it.filter { ch -> ch.isDigit() || ch == '.' } },
                    label = { Text("最低上报速率门槛 Mbps (0=不剔除)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("设备类型:", fontSize = 13.sp)
                    FilterChip(selected = device == "mobile", onClick = { device = "mobile" }, label = { Text("手机 5G") })
                    FilterChip(selected = device == "tablet", onClick = { device = "tablet" }, label = { Text("平板 WiFi") })
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("测速后自动双端口校验并上报", fontSize = 13.sp)
                    Switch(checked = autoUpload, onCheckedChange = { autoUpload = it })
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    EdgeNodeReporter.Config(
                        reportBase = baseUrl,
                        authKey = authKey,
                        deDomain = deDomain,
                        usDomain = usDomain,
                        wsPath = wsPath,
                        xhPath = xhPath,
                        device = device,
                        autoUpload = autoUpload,
                        maxUploadV4 = (maxV4Text.toIntOrNull() ?: 10).coerceIn(1, 30),
                        maxUploadV6 = (maxV6Text.toIntOrNull() ?: 5).coerceIn(0, 15),
                        minSpeedMbps = (minSpeedText.toDoubleOrNull() ?: 1.0).coerceAtLeast(0.0),
                        flclashBypassConfigured = flclashBypass,
                        ipv4OnlySaveData = config.ipv4OnlySaveData
                    )
                )
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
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
                if (sizeMb.isNotEmpty()) {
                    Text("安装包大小: $sizeMb", fontSize = 12.sp, color = Color.Gray)
                }
                Text(info.releaseNotes, fontSize = 13.sp)
                if (isDownloading) {
                    LinearProgressIndicator(
                        progress = (progress / 100f).coerceIn(0f, 1f),
                        modifier = Modifier.fillMaxWidth()
                    )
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
            TextButton(onClick = onDismiss, enabled = !isDownloading) {
                Text("暂不更新")
            }
        }
    )
}

@Composable
fun HelpGuideDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("EdgeProbe CFST 使用说明", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("1. 四级漏斗一键优选 (v2.3.0)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF1976D2))
                Text("• 融合云端池巡检、坟场复活、公开优选与新段抽样，自动探测公网 IPv6 双栈同测。", fontSize = 12.sp)
                Text("• 「日常快速」适合平时补池；「Wi-Fi 深度挖矿」会抽样 260+ 候选并触发活矿脉 /24 追矿。", fontSize = 12.sp)

                Text("2. 地区筛选 & 自定义标准", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF1976D2))
                Text("• 可按 Colo 地区过滤，点「Mbps ⇄」切换速率单位，或直接修改「最低速率 / 最大延迟」后点「按标准选」，确认微调后点「上传(N)」执行双端口核验并同步云端。", fontSize = 12.sp)

                Text("3. 网速 ↔ 真实体感参考 (1 MB/s = 8 Mbps)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF1976D2))
                Text("• ≥ 20 Mbps (≥ 2.5 MB/s)：4K 视频秒开 / AI 与大文件极佳", fontSize = 12.sp)
                Text("• 5–20 Mbps (0.6–2.5 MB/s)：1080P 流畅 / 网页与 AI 秒开", fontSize = 12.sp)
                Text("• 1.5–5 Mbps (0.2–0.6 MB/s)：网页图文与聊天正常，高清偶有缓冲", fontSize = 12.sp)
                Text("• < 1.5 Mbps (< 0.2 MB/s)：偏慢，仅应急或建议换段", fontSize = 12.sp)

                Text("4. FlClash 物理隔离防呆", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF1976D2))
                Text("• 在 FlClash「绕过应用列表」勾选本应用后，可在调音设置打开「已配置 FlClash 绕过应用」，无需关代理即可安全直连洗池（开测前 1s 会自动校验真实出口）。", fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        }
    )
}

@Composable
fun SpeedGuideDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("网速与真实体感对应标准", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("换算关系：1 MB/s = 8 Mbps（宽带常用 Mbps，下载器常用 MB/s）", fontSize = 11.sp, color = Color.Gray)
                Divider()
                SpeedTierRow("≥ 20 Mbps", "≥ 2.50 MB/s", "4K极佳：4K 流媒体秒开 / AI 对话与大文件极速", Color(0xFF2E7D32))
                SpeedTierRow("5 – 20 Mbps", "0.63 – 2.50 MB/s", "1080P流畅：日常刷视频、AI 与网页秒开", Color(0xFF1565C0))
                SpeedTierRow("1.5 – 5 Mbps", "0.19 – 0.63 MB/s", "网页可用：图文/聊天顺畅，高清视频需缓冲", Color(0xFFEF6C00))
                SpeedTierRow("< 1.5 Mbps", "< 0.19 MB/s", "偏慢：建议换段或留作兜底节点", Color.Gray)
                Divider()
                Text(
                    text = "注：此处测速反映「手机 → CF 边缘节点」第 1 段质量；实际经代理回源与 WARP 的最终端到端体验，请用「代理体验诊断」App 一键实测。",
                    fontSize = 11.sp,
                    color = Color(0xFF546E7A)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("明白了") }
        }
    )
}

@Composable
private fun SpeedTierRow(mbps: String, mBps: String, desc: String, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(mbps, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = color)
            Text("($mBps)", fontSize = 11.sp, color = Color.Gray)
        }
        Text(desc, fontSize = 12.sp, color = Color(0xFF37474F))
    }
}
