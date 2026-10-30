package com.vincenthzr.locationspoofer.ui.screen

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.vincenthzr.locationspoofer.ui.R
import com.vincenthzr.locationspoofer.data.model.AppState
import com.vincenthzr.locationspoofer.data.model.ImportExportCounts
import com.vincenthzr.locationspoofer.data.model.ImportExportSelection
import com.vincenthzr.locationspoofer.ui.theme.AccentBlue
import com.vincenthzr.locationspoofer.ui.theme.AccentGreen
import com.vincenthzr.locationspoofer.ui.theme.AccentOrange
import com.vincenthzr.locationspoofer.ui.theme.AppColors
import com.vincenthzr.locationspoofer.ui.components.ImportExportSelectionDialog
import com.vincenthzr.locationspoofer.ui.screen.tabs.route.SaveRecordedRouteDialog
import com.vincenthzr.locationspoofer.ui.screen.tabs.route.formatDistance
import com.vincenthzr.locationspoofer.ui.screen.tabs.route.formatDuration
import com.vincenthzr.locationspoofer.viewmodel.MainViewModel
import com.vincenthzr.locationspoofer.viewmodel.applyImportPackage
import com.vincenthzr.locationspoofer.viewmodel.collectExportCounts
import com.vincenthzr.locationspoofer.viewmodel.exportEnvironmentData
import com.vincenthzr.locationspoofer.viewmodel.hasPendingRecordedRoute
import com.vincenthzr.locationspoofer.viewmodel.parseImportPackage
import com.vincenthzr.locationspoofer.viewmodel.startRouteRecording
import com.vincenthzr.locationspoofer.viewmodel.stopRouteRecording
import com.vincenthzr.locationspoofer.viewmodel.toggleContinuousScanning
import top.yukonga.miuix.kmp.basic.Card as MiuixCard

private val REQUIRED_PERMISSIONS: List<String>
    get() = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

/**
 * 没有 root 时的落地页：主功能（虚拟定位注入）用不了，但两件事纯走标准 Android API，不依赖 root/LSPosed：
 * 1. **跑步录制**（[com.vincenthzr.locationspoofer.service.RouteRecordService]）——
 *    1Hz 记 GPS + 沿途扫 WiFi/基站/蓝牙，保存后随数据包分享给模拟机；
 * 2. **扫街采集 + 导出** —— 环境数据采集与数据包导出/导入。
 *
 * 录出的路线与环境样本在本机落库，通过「导出 + 分享」传到有 root 的设备「合并导入」。
 */
@Composable
fun DataCollectionAssistScreen(
    viewModel: MainViewModel,
    uiState: AppState,
    isDark: Boolean
) {
    val context = LocalContext.current

    var missingPermissions by remember {
        mutableStateOf(REQUIRED_PERMISSIONS.filter {
            ContextCompat.checkSelfPermission(context, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        })
    }
    val hasBackgroundLocation = remember {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val powerManager = remember { context.getSystemService(android.content.Context.POWER_SERVICE) as? PowerManager }
    var ignoringBattery by remember {
        mutableStateOf(powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        missingPermissions = REQUIRED_PERMISSIONS.filter {
            ContextCompat.checkSelfPermission(context, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    // 后台定位必须单独申请（Android 10+ 与前台定位一起申请会被系统直接拒绝）
    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> }

    // ---- 导出（分类选择 → SAF 建文件 → 成功后可分享）----
    var showExportDialog by remember { mutableStateOf(false) }
    var exportCounts by remember { mutableStateOf(ImportExportCounts()) }
    var pendingExportSelection by remember { mutableStateOf(ImportExportSelection()) }
    var lastExportedUri by remember { mutableStateOf<Uri?>(null) }
    var lastExportFileName by remember { mutableStateOf<String?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        lastExportFileName = uri.lastPathSegment
        viewModel.exportEnvironmentData(uri, pendingExportSelection) { success ->
            lastExportedUri = if (success) uri else null
            Toast.makeText(
                context,
                context.getString(if (success) R.string.export_success else R.string.export_failed),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // ---- 导入（SAF 选文件 → 解析预览 → 分类勾选 → 合并落库）----
    var pendingImportPkg by remember {
        mutableStateOf<com.vincenthzr.locationspoofer.data.db.LocationSpooferDataPackage?>(null)
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            viewModel.parseImportPackage(it) { pkg ->
                if (pkg == null) {
                    Toast.makeText(context, R.string.import_parse_failed, Toast.LENGTH_LONG).show()
                } else {
                    pendingImportPkg = pkg
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.background(isDark))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 说明卡：视觉呼应 BlockingScreen，同时说明依然能帮忙采集数据
            MiuixCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 18.dp,
                insideMargin = PaddingValues(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.root_required),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.root_message),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.data_collection_assist_intro),
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                )
            }

            // 权限缺失提示
            if (missingPermissions.isNotEmpty()) {
                MiuixCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    insideMargin = PaddingValues(16.dp)
                ) {
                    Text(
                        text = stringResource(R.string.data_collection_permission_missing),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            val activity = context as? androidx.activity.ComponentActivity
                            val stillHidden = missingPermissions.any {
                                activity != null && !activity.shouldShowRequestPermissionRationale(it)
                            }
                            if (stillHidden) {
                                try {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                } catch (_: Exception) {
                                }
                            } else {
                                permissionLauncher.launch(missingPermissions.toTypedArray())
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentOrange)
                    ) {
                        Text(stringResource(R.string.go_to_settings), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // 后台定位引导：录跑步时手机必然息屏，没有后台定位权限前台服务也拿不到定位
            if (missingPermissions.isEmpty() && !hasBackgroundLocation) {
                MiuixCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    insideMargin = PaddingValues(16.dp)
                ) {
                    Text(
                        text = stringResource(R.string.assist_background_location_title),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.assist_background_location_desc),
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                        },
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentOrange)
                    ) {
                        Text(stringResource(R.string.assist_background_location_button), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // 电池优化白名单：长跑录制 1h+，被系统省电杀掉就断录
            if (!ignoringBattery) {
                MiuixCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 18.dp,
                    insideMargin = PaddingValues(16.dp)
                ) {
                    Text(
                        text = stringResource(R.string.assist_battery_title),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.assist_battery_desc),
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            try {
                                context.startActivity(
                                    Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    }
                                )
                                ignoringBattery = true
                            } catch (_: Exception) {
                                try {
                                    context.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                } catch (_: Exception) {}
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentOrange)
                    ) {
                        Text(stringResource(R.string.assist_battery_button), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // ---- 跑步录制卡：1Hz GPS 轨迹 + 沿途环境采样，保存后随数据包分享 ----
            MiuixCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 18.dp,
                insideMargin = PaddingValues(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(AccentBlue.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.FiberManualRecord,
                            contentDescription = null,
                            tint = if (uiState.routeRecording.recording) MaterialTheme.colorScheme.error else AccentBlue,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.assist_record_title),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.assist_record_desc),
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                        )
                    }
                }

                if (uiState.routeRecording.recording) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = stringResource(
                            R.string.route_record_stats,
                            uiState.routeRecording.points,
                            formatDistance(uiState.routeRecording.distanceM),
                            formatDuration(uiState.routeRecording.durationSec)
                        ),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.route_record_env_stats, uiState.routeRecording.environmentSamples),
                        fontSize = 12.sp,
                        color = AccentGreen
                    )
                    if (uiState.routeRecording.environmentTruncated) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.route_record_env_truncated),
                            fontSize = 11.sp,
                            color = AccentOrange
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { viewModel.stopRouteRecording() },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    ) {
                        Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.route_record_stop), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = { viewModel.startRouteRecording() },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentBlue)
                    ) {
                        Icon(Icons.Rounded.FiberManualRecord, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.route_record_start), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // 录制结束的保存框：轨迹先落本机库，再通过下面的导出/分享传给模拟机
            if (viewModel.hasPendingRecordedRoute) {
                SaveRecordedRouteDialog(
                    viewModel = viewModel,
                    pointCount = uiState.pendingRecordedRoute.size,
                    durationSec = uiState.routeRecording.durationSec,
                    environmentSamples = uiState.routeRecording.environmentSamples,
                    showEditPoints = false, // 无 root 页没有地图，点位编辑不可用
                    onDismiss = {}
                )
            }

            // ---- 扫街采集卡（原有能力）----
            MiuixCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 18.dp,
                insideMargin = PaddingValues(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(
                                if (uiState.isContinuousScanning) AccentGreen
                                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                            )
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (uiState.isContinuousScanning) {
                            stringResource(R.string.scanning_status_active, uiState.environmentRecordCount)
                        } else {
                            stringResource(R.string.scanning_status_inactive)
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ScanCountBadge(
                        icon = Icons.Rounded.Wifi,
                        tint = AccentBlue,
                        text = stringResource(R.string.scanned_wifi_count, uiState.scannedWifiCount),
                        modifier = Modifier.weight(1f)
                    )
                    ScanCountBadge(
                        icon = Icons.Rounded.CellTower,
                        tint = AccentGreen,
                        text = stringResource(R.string.scanned_cell_count, uiState.scannedCellCount),
                        modifier = Modifier.weight(1f)
                    )
                    ScanCountBadge(
                        icon = Icons.Rounded.Bluetooth,
                        tint = AccentOrange,
                        text = stringResource(R.string.scanned_bt_count, uiState.scannedBluetoothCount),
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = stringResource(R.string.data_collection_assist_hint),
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                )

                Spacer(Modifier.height(14.dp))

                Button(
                    onClick = { viewModel.toggleContinuousScanning() },
                    enabled = !uiState.isStoppingCollection,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (uiState.isContinuousScanning) MaterialTheme.colorScheme.error else AccentGreen
                    )
                ) {
                    Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (uiState.isStoppingCollection) {
                            stringResource(R.string.collection_stopping)
                        } else if (uiState.isContinuousScanning) {
                            stringResource(R.string.stop_collection)
                        } else {
                            stringResource(R.string.start_collection)
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // ---- 导出 / 导入 / 分享卡 ----
            MiuixCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 18.dp,
                insideMargin = PaddingValues(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            viewModel.collectExportCounts { exportCounts = it }
                            showExportDialog = true
                        },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentBlue)
                    ) {
                        Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.export_data), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = {
                            importLauncher.launch(arrayOf("application/json"))
                        },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentGreen)
                    ) {
                        Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.import_action), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // 导出成功后给一键分享（微信/网盘/蓝牙任意接收方）
                if (lastExportedUri != null) {
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            val uri = lastExportedUri ?: return@Button
                            try {
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/json"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    putExtra(Intent.EXTRA_SUBJECT, lastExportFileName)
                                    // SAF uri 跨应用读取要靠 clipData + grant 标志授权
                                    clipData = android.content.ClipData.newRawUri(null, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(
                                    Intent.createChooser(
                                        sendIntent,
                                        context.getString(R.string.assist_share_chooser_title)
                                    )
                                )
                            } catch (_: Exception) {
                                Toast.makeText(context, R.string.assist_share_failed, Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentOrange)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.assist_share_data), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 导出分类选择
        if (showExportDialog) {
            ImportExportSelectionDialog(
                isExport = true,
                counts = exportCounts,
                initialSelection = ImportExportSelection(locations = true, savedRoutes = true),
                onConfirm = { selection ->
                    showExportDialog = false
                    pendingExportSelection = selection
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                        .format(java.util.Date())
                    exportLauncher.launch("locationspoofer_$stamp.json")
                },
                onDismiss = { showExportDialog = false }
            )
        }

        // 导入分类选择（先 parse 出文件内容再展示各类条数）
        pendingImportPkg?.let { pkg ->
            ImportExportSelectionDialog(
                isExport = false,
                counts = ImportExportCounts(
                    locations = pkg.locations.size + pkg.collectionRoutes.size,
                    savedLocations = pkg.savedLocations.size,
                    savedRoutes = pkg.savedRoutes.size,
                    appCoordinateSystems = pkg.appCoordinateSystems.size,
                    settings = if (pkg.settings != null) 1 else 0,
                    apiKeys = listOfNotNull(
                        pkg.apiKeys?.amapApiKey, pkg.apiKeys?.baiduApiKey, pkg.apiKeys?.googleApiKey,
                        pkg.apiKeys?.wigleApiToken, pkg.apiKeys?.opencellidApiToken
                    ).count { it.isNotBlank() }
                ),
                onConfirm = { selection ->
                    pendingImportPkg = null
                    viewModel.applyImportPackage(pkg, selection) {}
                },
                onDismiss = { pendingImportPkg = null }
            )
        }
    }
}

@Composable
private fun ScanCountBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    text: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(tint.copy(alpha = 0.1f))
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.height(4.dp))
        Text(text = text, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = tint)
    }
}
