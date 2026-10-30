package com.vincenthzr.locationspoofer.viewmodel

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewModelScope
import com.vincenthzr.locationspoofer.data.model.RoutePoint
import com.vincenthzr.locationspoofer.data.route.EnvironmentSample
import com.vincenthzr.locationspoofer.ui.R
import com.vincenthzr.locationspoofer.utils.CoordinateUtils
import com.vincenthzr.locationspoofer.utils.RoutePath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 录制出来的采集路线半宽（米）。与既有"路线采集"写死的 50 米保持一致 ——
 * 两边的覆盖走廊必须是同一个数，否则"采集页采的能覆盖、录制录的覆盖不到"会很难解释。
 */
private const val DEFAULT_RECORDED_ROUTE_HALF_WIDTH_M = 50.0

// 真实轨迹录制：走一遍真实路线 → 存进"收藏路线" → 之后可以当普通路线拿来模拟

/**
 * 开始录制真实轨迹。
 *
 * 两个前置条件都是必须的，缺一个录出来的路线就是错的：
 * - **正在模拟时不能录**：注入进程会把本机定位改写成假的，这时候采到的是模拟轨迹而不是真实轨迹
 *   （真要录当前模拟轨迹，用悬浮摇杆里的"录制路线"）；
 * - **必须有定位权限**：没有权限连一个点都采不到。
 */
internal fun MainViewModel.startRouteRecording() {
    val state = _uiState.value
    if (state.routeRecording.recording) return
    if (state.isSpoofingActive) {
        Toast.makeText(context, R.string.route_record_stop_spoofing_first, Toast.LENGTH_SHORT).show()
        return
    }
    if (!hasLocationPermission()) {
        Toast.makeText(context, R.string.route_record_need_permission, Toast.LENGTH_LONG).show()
        return
    }
    routeRecordController.start(context)
}

/**
 * 结束录制并把轨迹交给界面等待命名。
 *
 * 点数不足两个（几乎原地没动 / 起步就停）时不弹保存框，直接丢弃并提示 —— 存一条只有一个点的
 * 路线对模拟毫无意义，只会污染收藏列表。
 */
internal fun MainViewModel.stopRouteRecording() {
    routeRecordController.stop(context)
    val points = routeRecordController.recordedPoints()
    if (points.size < 2) {
        routeRecordController.discard()
        _uiState.update { it.copy(pendingRecordedRoute = emptyList()) }
        Toast.makeText(context, R.string.route_record_too_short, Toast.LENGTH_LONG).show()
        return
    }
    // 新一次录制会话：把上一次可能残留的编辑态清掉
    _uiState.update {
        it.copy(
            pendingRecordedRoute = points,
            isEditingRoutePoints = false,
            recordedRouteEdited = false
        )
    }
}

/**
 * 把录制结果命名保存。
 *
 * 会同时写**两处**，这是数据模型的硬约束而不是重复劳动：
 * 1. `saved_routes`（"收藏路线"）—— 用户能直接看到并载入模拟的那条；
 * 2. `collection_routes`（"本地采集数据源"）—— 环境指纹**只能**挂在这张表下面
 *    （`location_records.collectionRouteId` 的外键指向它），不建这条记录就没地方放环境数据。
 *    几何与收藏路线逐字相同、半宽同样 50 米，所以两边看到的覆盖范围完全一致。
 *
 * 没有采到环境数据时**不建**第 2 条 —— 空的环境记录只会污染"本地采集数据源"列表。
 */
internal fun MainViewModel.saveRecordedRoute(name: String) {
    val state = _uiState.value
    // 编辑过就以地图上的点为准（编辑时正是把录制点灌进 routePoints 的）；
    // 没编辑过才用原始录制点 —— 否则地图上恰好有别的路线时会存错东西
    val points = if (state.recordedRouteEdited) state.routePoints else state.pendingRecordedRoute
    if (points.size < MIN_ROUTE_POINTS_AFTER_EDIT) return
    val routeName = name.trim().ifBlank { defaultRecordedRouteName() }
    // 必须在清状态之前取走：清状态后服务侧的暂存也会被 discard 掉
    val environment = routeRecordController.recordedEnvironment()

    // **同步**收起等待框，落库放后台。
    // 环境数据最多几百条，逐条写库要好几秒 —— 若等写完再关窗，用户看到的就是"点了保存窗口不动"
    // （这正是这次报的 bug）。所以先把界面收拾干净，再用 Toast 报结果。
    _uiState.update {
        it.copy(
            pendingRecordedRoute = emptyList(),
            isEditingRoutePoints = false,
            recordedRouteEdited = false
        )
    }

    viewModelScope.launch(Dispatchers.IO) {
        locationRepository.insertSavedRoute(routeName, points)
        val savedEnvironment = persistRecordedEnvironment(routeName, points, environment)
        routeRecordController.discard()
        withContextMain {
            Toast.makeText(
                context,
                if (savedEnvironment > 0) {
                    context.getString(R.string.route_record_saved_with_env, savedEnvironment)
                } else {
                    context.getString(R.string.route_record_saved)
                },
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

/**
 * 把沿途环境样本落库，返回真正写进去的处数。
 *
 * 优先建一条采集路线再挂样本：环境数据必须以"路线 + 50 米覆盖走廊"的形式存在，
 * 模拟时 `CollectionRouteMatcher` 才能按位置把它匹配上（匹配规则与既有的"路线采集"完全一致）。
 * 单个样本失败不影响其余样本 —— 走了一趟路，不该因为某一处解析失败就全丢。
 */
private suspend fun MainViewModel.persistRecordedEnvironment(
    routeName: String,
    points: List<RoutePoint>,
    environment: List<EnvironmentSample>
): Int {
    if (environment.isEmpty()) return 0
    val routeId = runCatching {
        environmentDao.insertCollectionRoute(
            com.vincenthzr.locationspoofer.data.db.CollectionRouteRecord(
                name = routeName,
                pointsJson = kotlinx.serialization.json.Json.encodeToString(
                    kotlinx.serialization.builtins.ListSerializer(RoutePoint.serializer()),
                    points
                ),
                halfWidthM = DEFAULT_RECORDED_ROUTE_HALF_WIDTH_M
            )
        )
    }.getOrElse { error ->
        android.util.Log.w("LocationSpoofer", "插入采集路线失败，环境数据将被丢弃", error)
        return 0
    }

    var saved = 0
    environment.forEach { sample ->
        runCatching {
            // mergeNearby = true 与既有"路线采集"同一套写入：20 米内的同一处会合并到已有记录，
            // 关系表主键是 (locationId, bssid/address)，重复扫描天然幂等，不会堆垃圾
            saveEnvironmentData(
                sample.lat, sample.lng,
                sample.wifiJson, sample.cellJson, sample.bluetoothJson,
                mergeNearby = true, collectionRouteId = routeId
            )
        }.onSuccess { saved++ }
            .onFailure { android.util.Log.w("LocationSpoofer", "环境样本写入失败", it) }
    }
    return saved
}

/** 放弃这次录制结果 */
internal fun MainViewModel.discardRecordedRoute() {
    routeRecordController.discard()
    _uiState.update {
        it.copy(
            pendingRecordedRoute = emptyList(),
            isEditingRoutePoints = false,
            recordedRouteEdited = false
        )
    }
}

/** 录制中把最近一次定位同步到界面，地图就能跟着人走 */
internal fun MainViewModel.onRecordingLocation(lat: Double, lng: Double) {
    _uiState.update {
        it.copy(
            latitudeInput = String.format(java.util.Locale.US, "%.6f", lat),
            longitudeInput = String.format(java.util.Locale.US, "%.6f", lng)
        )
    }
}

/** 录制出错（没权限 / 定位服务关闭 / 采不到点）时提示一次 */
internal fun MainViewModel.onRouteRecordError(error: String) {
    val message = when (error) {
        "missing-location-permission" -> R.string.route_record_need_permission
        "location-disabled" -> R.string.route_record_location_disabled
        else -> R.string.route_record_failed
    }
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}

private fun MainViewModel.defaultRecordedRouteName(): String = context.getString(
    R.string.route_record_default_name,
    java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
)

private fun MainViewModel.hasLocationPermission(): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

private suspend fun MainViewModel.withContextMain(block: () -> Unit) {
    kotlinx.coroutines.withContext(Dispatchers.Main) { block() }
}

/** 供界面复用：当前是否有一条等待保存的录制轨迹 */
internal val MainViewModel.hasPendingRecordedRoute: Boolean
    get() = _uiState.value.pendingRecordedRoute.size >= 2

/** 供界面复用：录制轨迹点数 */
internal fun MainViewModel.recordedRoutePoints(): List<RoutePoint> = _uiState.value.pendingRecordedRoute

/**
 * 录制轨迹的长度（米）。按路线几何算而不是用服务累计值：
 * 与模拟时实际会走的距离同一口径（首尾相接视作闭环等规则都在 [RoutePath] 里）。
 *
 * 编辑过就以编辑后的点为准，否则保存框上显示的会是"编辑前的长度"，和用户刚看到的图对不上。
 */
internal fun MainViewModel.recordedRouteDistanceM(): Double {
    val state = _uiState.value
    val points = if (state.recordedRouteEdited) state.routePoints else state.pendingRecordedRoute
    return RoutePath(points.map { CoordinateUtils.LatLng(it.lat, it.lng) }).totalDistance
}
