package com.vincenthzr.locationspoofer.ui.screen.tabs

import android.annotation.SuppressLint
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vincenthzr.locationspoofer.ui.R
import com.vincenthzr.locationspoofer.data.model.*
import com.vincenthzr.locationspoofer.ui.components.AppMapController
import com.vincenthzr.locationspoofer.ui.components.AppMapMarker
import com.vincenthzr.locationspoofer.ui.components.MapTypeDialog
import com.vincenthzr.locationspoofer.ui.components.MarkerType
import com.vincenthzr.locationspoofer.ui.screen.AppPoiItem
import com.vincenthzr.locationspoofer.ui.screen.HomeSearchBar
import com.vincenthzr.locationspoofer.ui.screen.performPoiSearch
import com.vincenthzr.locationspoofer.ui.screen.tabs.route.*
import com.vincenthzr.locationspoofer.ui.theme.AccentBlue
import com.vincenthzr.locationspoofer.ui.theme.AccentOrange
import com.vincenthzr.locationspoofer.ui.theme.ErrorRed
import com.vincenthzr.locationspoofer.ui.theme.noRippleClickable
import com.vincenthzr.locationspoofer.ui.components.MapCoverageHelper
import com.vincenthzr.locationspoofer.viewmodel.prepareRouteSimulationOptions
import com.vincenthzr.locationspoofer.viewmodel.canRemoveRoutePoint
import com.vincenthzr.locationspoofer.viewmodel.editRecordedRoute
import com.vincenthzr.locationspoofer.viewmodel.enterRoutePointEditing
import com.vincenthzr.locationspoofer.viewmodel.exitRoutePointEditing
import com.vincenthzr.locationspoofer.viewmodel.insertRoutePoint
import com.vincenthzr.locationspoofer.viewmodel.removeRoutePoint
import com.vincenthzr.locationspoofer.viewmodel.routePointIndexFromTitle
import com.vincenthzr.locationspoofer.viewmodel.routePointMarkerTitle
import com.vincenthzr.locationspoofer.viewmodel.startRouteRecording
import com.vincenthzr.locationspoofer.viewmodel.stopRouteRecording
import com.vincenthzr.locationspoofer.viewmodel.MainViewModel
import com.vincenthzr.locationspoofer.viewmodel.setAltitude
import com.vincenthzr.locationspoofer.viewmodel.setAltitudeVariation
import com.vincenthzr.locationspoofer.viewmodel.ManageDataViewModel
import com.vincenthzr.locationspoofer.viewmodel.addRoutePoint
import com.vincenthzr.locationspoofer.viewmodel.fetchCurrentLocation
import com.vincenthzr.locationspoofer.viewmodel.finishSelectingPoints
import com.vincenthzr.locationspoofer.viewmodel.isDomesticEnvironment
import com.vincenthzr.locationspoofer.viewmodel.performLocalSearch
import com.vincenthzr.locationspoofer.viewmodel.restartSelectingPoints
import com.vincenthzr.locationspoofer.viewmodel.setCustomSpeedMs
import com.vincenthzr.locationspoofer.viewmodel.setEnableStepSimulation
import com.vincenthzr.locationspoofer.viewmodel.setIsAutoCadence
import com.vincenthzr.locationspoofer.viewmodel.setMapEngine
import com.vincenthzr.locationspoofer.viewmodel.setMapType
import com.vincenthzr.locationspoofer.viewmodel.setRouteRunMode
import com.vincenthzr.locationspoofer.viewmodel.setRouteSimMode
import com.vincenthzr.locationspoofer.viewmodel.setSatelliteCount
import com.vincenthzr.locationspoofer.viewmodel.setSearchMode
import com.vincenthzr.locationspoofer.viewmodel.setStepCadenceSpm
import com.vincenthzr.locationspoofer.viewmodel.setStopAtDestination
import com.vincenthzr.locationspoofer.viewmodel.setUseRealRoute
import com.vincenthzr.locationspoofer.viewmodel.startRoutePlanning
import com.vincenthzr.locationspoofer.viewmodel.stopRoutePlanning
import com.vincenthzr.locationspoofer.viewmodel.toggleEnableJitter
import com.vincenthzr.locationspoofer.viewmodel.toggleMockBluetooth
import com.vincenthzr.locationspoofer.viewmodel.toggleMockCell
import com.vincenthzr.locationspoofer.viewmodel.toggleMockWifi
import com.vincenthzr.locationspoofer.viewmodel.undoLastRoutePoint
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel

@OptIn(ExperimentalSharedTransitionApi::class)
@SuppressLint("LocalContextGetResourceValueCall")
@Composable
fun RouteTab(
    viewModel: MainViewModel,
    uiState: AppState,
    mapController: AppMapController?,
    isActive: Boolean = true,
    bottomBarHeight: Dp = 90.dp,
    manageDataViewModel: ManageDataViewModel = koinViewModel()
) {
    val collectionRoutes by viewModel.collectionRoutes.collectAsState()
    val context = LocalContext.current
    var showMapTypeDialog by remember { mutableStateOf(false) }
    var showConfigDialog by remember { mutableStateOf(false) }
    var showSaveRouteDialog by remember { mutableStateOf(false) }
    var showSavedRoutesDialog by remember { mutableStateOf(false) }
    val isDomestic = viewModel.isDomesticEnvironment()
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<AppPoiItem>>(emptyList()) }
    var showSearchResults by remember { mutableStateOf(false) }
    var isSearchActive by remember { mutableStateOf(false) }
    var searchBounds by remember { mutableStateOf(Rect.Zero) }
    var searchResultBounds by remember { mutableStateOf(Rect.Zero) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val coroutineScope = rememberCoroutineScope()
    val searchFocusRequester = remember { FocusRequester() }
    var bottomActionHeightPx by remember { mutableIntStateOf(0) }

    val stage = uiState.routePlanStage
    val isRunning = stage == RoutePlanStage.RUNNING
    val isManual = uiState.routeRunMode == RouteRunMode.MANUAL
    val routePoints = uiState.routePoints

    val submitSearch: () -> Unit = {
        focusManager.clearFocus()
        keyboardController?.hide()
        if (uiState.searchMode == SearchMode.LOCAL) {
            coroutineScope.launch {
                val results = viewModel.performLocalSearch()
                searchResults = results
                showSearchResults = results.isNotEmpty()
                if (results.isEmpty()) {
                    Toast.makeText(context, context.getString(R.string.no_matching_local_data), Toast.LENGTH_SHORT).show()
                }
            }
        } else if (searchQuery.isNotBlank()) {
            performPoiSearch(
                context = context,
                mapEngine = uiState.mapEngine,
                keyword = searchQuery,
                isDomestic = isDomestic
            ) { r ->
                searchResults = r
                showSearchResults = r.isNotEmpty()
                if (r.isEmpty()) {
                    Toast.makeText(context, context.getString(R.string.no_search_results), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    LaunchedEffect(isSearchActive) {
        if (isSearchActive) {
            searchFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    BackHandler(enabled = isSearchActive || showSearchResults) {
        isSearchActive = false
        showSearchResults = false
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    // 编辑点位时返回键先退出编辑（否则用户按返回会以为 App 卡住了）
    BackHandler(enabled = uiState.isEditingRoutePoints) {
        viewModel.exitRoutePointEditing()
    }

    val density = LocalDensity.current
    val bottomActionHeightDp = with(density) { bottomActionHeightPx.toDp() }

    LaunchedEffect(mapController, uiState.mapType, isActive) {
        if (!isActive) return@LaunchedEffect
        mapController?.setMapType(uiState.mapType)
    }

    val manageDataList = manageDataViewModel.uiState.collectAsState().value.dataList
    var liveMarker by remember { mutableStateOf<AppMapMarker?>(null) }

    // 点位编辑：点地图上的编号标记就删掉那个点。
    // 用 rememberUpdatedState 让回调始终读到最新的 uiState，而注册只做一次 ——
    // 每次重组都注册会不断覆盖监听，行为很容易变得难以预测。
    val onMarkerTap = rememberUpdatedState<(String) -> Unit> { title ->
        if (uiState.isEditingRoutePoints) {
            val index = routePointIndexFromTitle(title)
            if (index != null && !viewModel.removeRoutePoint(index)) {
                // 少于 2 个点就不再允许删了：再删这条路就没法模拟
                Toast.makeText(context, R.string.route_point_edit_min_hint, Toast.LENGTH_SHORT).show()
            }
        }
    }
    LaunchedEffect(mapController) {
        mapController?.setOnMarkerClickListener { title -> onMarkerTap.value(title) }
    }

    LaunchedEffect(routePoints, mapController, manageDataList, isActive, collectionRoutes, uiState.selectedCollectionRouteId, uiState.isEditingRoutePoints) {
        if (!isActive) return@LaunchedEffect
        val map = mapController ?: return@LaunchedEffect
        map.clear()
        collectionRoutes.firstOrNull { it.route.id == uiState.selectedCollectionRouteId }?.let {
            com.vincenthzr.locationspoofer.ui.components.CollectionRouteMapHelper.draw(map, it.route)
        }
        liveMarker = null
        val locations = manageDataList.map { it.location }
        MapCoverageHelper.drawCoverage(map, locations)

        if (routePoints.size >= 2) {
            map.addPolyline(
                routePoints.map { Pair(it.lat, it.lng) },
                android.graphics.Color.parseColor("#FF388BFD"),
                8f
            )
        }
        routePoints.forEachIndexed { idx, p ->
            val type = when {
                idx == 0 -> MarkerType.GREEN
                idx == routePoints.lastIndex && routePoints.size > 1 -> MarkerType.RED
                else -> MarkerType.DEFAULT
            }
            // 编辑模式下不再显示"起点/终点"徽标：此时所有标记都必须是可解析的编号，
            // 点击标记才能反查到该删哪个点（绿色/红色只用来区分首尾）
            if (uiState.isEditingRoutePoints) {
                map.addMarker(p.lat, p.lng, routePointMarkerTitle(idx), type)
                return@forEachIndexed
            }
            if (uiState.useRealRoute && uiState.routePlanStage == RoutePlanStage.RUNNING && type == MarkerType.DEFAULT) {
                return@forEachIndexed
            }
            val startBadge = context.getString(R.string.route_start_badge)
            val endBadge = context.getString(R.string.route_end_badge)
            val label = when (type) {
                MarkerType.GREEN -> startBadge
                MarkerType.RED -> endBadge
                else -> "${idx + 1}"
            }
            map.addMarker(
                p.lat,
                p.lng,
                if (type == MarkerType.RED && uiState.useRealRoute && uiState.routePlanStage == RoutePlanStage.RUNNING) endBadge else label,
                type
            )
        }

        if (uiState.isSpoofingActive) {
            val currentLat = uiState.latitudeInput.toDoubleOrNull()
            val currentLng = uiState.longitudeInput.toDoubleOrNull()
            if (currentLat != null && currentLng != null) {
                liveMarker = map.addMarker(
                    currentLat, currentLng,
                    context.getString(R.string.current_location),
                    MarkerType.ORANGE
                )
            }
        }
    }

    val lat = uiState.latitudeInput.toDoubleOrNull()
    val lng = uiState.longitudeInput.toDoubleOrNull()
    LaunchedEffect(lat, lng, uiState.isSpoofingActive, uiState.routePlanStage) {
        if (uiState.isSpoofingActive && lat != null && lng != null) {
            if (uiState.routePlanStage != RoutePlanStage.RUNNING) {
                mapController?.animateCamera(lat, lng)
            }
            if (liveMarker != null) {
                liveMarker?.setPosition(lat, lng)
            } else {
                liveMarker = mapController?.addMarker(
                    lat, lng,
                    context.getString(R.string.current_location),
                    MarkerType.ORANGE
                )
            }
        }
    }

    LaunchedEffect(uiState.routePlanStage, routePoints, isActive, mapController, uiState.selectedCollectionRouteId) {
        if (!isActive) return@LaunchedEffect
        if ((uiState.routePlanStage == RoutePlanStage.RUNNING ||
                (uiState.routePlanStage == RoutePlanStage.READY && uiState.selectedCollectionRouteId != null)) && routePoints.size >= 2) {
            val padLeft = with(density) { 36.dp.roundToPx() }
            val padTop = with(density) { 80.dp.roundToPx() }
            val padRight = with(density) { 36.dp.roundToPx() }
            val effectiveBottomDp =
                if (bottomActionHeightDp > 0.dp) bottomActionHeightDp + bottomBarHeight + 24.dp else bottomBarHeight + 160.dp
            val padBottom =
                with(density) { effectiveBottomDp.roundToPx() }
            mapController?.fitBounds(
                points = routePoints.map { Pair(it.lat, it.lng) },
                paddingLeft = padLeft,
                paddingTop = padTop,
                paddingRight = padRight,
                paddingBottom = padBottom
            )
        }
    }

    SharedTransitionLayout {
        AnimatedContent(
            targetState = isSearchActive,
            transitionSpec = {
                androidx.compose.animation.EnterTransition.None togetherWith
                        androidx.compose.animation.ExitTransition.None
            },
            label = "route_search_transition"
        ) content@{ searchActive ->
            val searchModifier = Modifier
                .sharedElement(
                    sharedContentState = rememberSharedContentState(key = "route_search_bar"),
                    animatedVisibilityScope = this@content,
                    boundsTransform = { initialBounds, targetBounds ->
                        val isTopSearchTransition = (initialBounds.top < 350f && targetBounds.top > 350f) ||
                                (initialBounds.top > 350f && targetBounds.top < 350f)
                        if (isTopSearchTransition) {
                            spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        } else {
                            snap()
                        }
                    }
                )
                .onGloballyPositioned { searchBounds = it.boundsInRoot() }

            Box(modifier = Modifier.fillMaxSize()) {
                // 搜索激活且显示联想结果时：点击外部遮罩退出联想列表
                if (searchActive && showSearchResults) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(searchBounds, searchResultBounds) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val up = waitForUpOrCancellation()
                                    if (up != null &&
                                        (up.position - down.position).getDistance() < viewConfiguration.touchSlop &&
                                        !searchBounds.contains(up.position) &&
                                        !searchResultBounds.contains(up.position)
                                    ) {
                                        showSearchResults = false
                                    }
                                }
                            }
                    )
                }

                // 中心瞄准十字准心（选点阶段显示，搜索激活时隐藏；编辑点位也要靠它对准插入位置）
                if ((stage == RoutePlanStage.SELECTING || stage == RoutePlanStage.IDLE || uiState.isEditingRoutePoints) &&
                    !searchActive
                ) {
                    Icon(
                        Icons.Rounded.AddLocationAlt,
                        contentDescription = null,
                        tint = AccentBlue,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(36.dp)
                            .padding(bottom = 16.dp)
                    )
                }

                if (isRunning && isManual) {
                    Icon(
                        Icons.Rounded.PersonPin,
                        contentDescription = null,
                        tint = AccentOrange,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(36.dp)
                            .padding(bottom = 16.dp)
                    )
                }

                // 真实轨迹录制中的实时统计卡片（与上面的路径点卡片互斥显示）
                if (uiState.routeRecording.recording) {
                    RouteRecordingCard(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(top = 12.dp),
                        pointCount = uiState.routeRecording.points,
                        distanceM = uiState.routeRecording.distanceM,
                        durationSec = uiState.routeRecording.durationSec,
                        environmentSamples = uiState.routeRecording.environmentSamples,
                        environmentTruncated = uiState.routeRecording.environmentTruncated,
                        onStop = { viewModel.stopRouteRecording() }
                    )
                }

                // 点位编辑模式提示卡：必须一眼看出"现在点标记是删除，不是添加"
                if (uiState.isEditingRoutePoints) {
                    // 1 起的插入位置；null = 末尾（默认）。每次添加成功后重置回末尾，
                    // 保证"默认追加"这个行为不会被上一次的选择悄悄带偏
                    var insertPos by remember { mutableStateOf<Int?>(null) }
                    val effectiveInsertPos =
                        (insertPos ?: (routePoints.size + 1)).coerceIn(1, routePoints.size + 1)
                    RoutePointEditCard(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(top = 12.dp),
                        pointCount = routePoints.size,
                        canRemove = viewModel.canRemoveRoutePoint(),
                        insertPos = effectiveInsertPos,
                        onInsertPosChange = { insertPos = it },
                        onAddPoint = {
                            val tLat = mapController?.cameraTargetLat
                            val tLng = mapController?.cameraTargetLng
                            if (tLat == null || tLng == null) {
                                Toast.makeText(
                                    context, R.string.route_point_edit_need_center, Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                // 插入序号 = 位置 - 1（0 起）；位置 = N+1 时正好是追加到末尾
                                viewModel.insertRoutePoint(tLat, tLng, effectiveInsertPos - 1)
                                insertPos = null
                            }
                        },
                        onDone = {
                            viewModel.exitRoutePointEditing()
                            insertPos = null
                        }
                    )
                }

                // 顶部操作卡片：包含路径点统计与撤销操作（搜索激活时隐藏，避免与顶部搜索栏发生遮挡）
                if (routePoints.isNotEmpty() && (stage == RoutePlanStage.IDLE || stage == RoutePlanStage.SELECTING) &&
                    !searchActive && !uiState.routeRecording.recording && !uiState.isEditingRoutePoints
                ) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(top = 12.dp)
                            .animateContentSize(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                        shadowElevation = 8.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(AccentBlue.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "${routePoints.size}",
                                    color = AccentBlue,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                            }

                            Text(
                                stringResource(R.string.selected_waypoints_count, routePoints.size),
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )

                            VerticalDivider(
                                modifier = Modifier.height(18.dp),
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)
                            )

                            // 撤销上一个点
                            IconButton(
                                onClick = { viewModel.undoLastRoutePoint() },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Undo,
                                    contentDescription = stringResource(R.string.undo),
                                    tint = AccentOrange,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            // 全部清除 / 重新选点
                            IconButton(
                                onClick = { viewModel.restartSelectingPoints() },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteSweep,
                                    contentDescription = stringResource(R.string.reselect),
                                    tint = MaterialTheme.colorScheme.error.copy(alpha = 0.8f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                // 右侧悬浮地图控制按钮组
                val animatedBottomPadding by animateDpAsState(
                    targetValue = bottomBarHeight + bottomActionHeightDp + 16.dp,
                    animationSpec = tween(durationMillis = 200),
                    label = "fab_padding"
                )

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = animatedBottomPadding)
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // 有至少两个点、且没在跑模拟时才可编辑：模拟中改点会让轨迹与当前进度对不上
                        if (routePoints.size >= 2 && stage != RoutePlanStage.RUNNING) {
                            RouteControlButton(
                                icon = Icons.Rounded.EditLocationAlt,
                                onClick = {
                                    if (uiState.isEditingRoutePoints) {
                                        viewModel.exitRoutePointEditing()
                                    } else {
                                        viewModel.enterRoutePointEditing()
                                    }
                                },
                                tint = if (uiState.isEditingRoutePoints) ErrorRed else AccentBlue
                            )
                        }
                        RouteControlButton(
                            icon = Icons.Rounded.FiberManualRecord,
                            onClick = {
                                if (uiState.routeRecording.recording) {
                                    viewModel.stopRouteRecording()
                                } else {
                                    viewModel.startRouteRecording()
                                }
                            },
                            // 录制中用红色提示"正在采点"，避免误以为只是普通按钮
                            tint = if (uiState.routeRecording.recording) ErrorRed else AccentBlue
                        )
                        RouteControlButton(
                            icon = Icons.Rounded.Layers,
                            onClick = { showMapTypeDialog = true }
                        )
                        RouteControlButton(
                            icon = Icons.Rounded.Bookmarks,
                            onClick = { showSavedRoutesDialog = true }
                        )
                        RouteControlButton(
                            icon = Icons.Rounded.MyLocation,
                            onClick = {
                                viewModel.fetchCurrentLocation(context) { lat, lng ->
                                    mapController?.animateCamera(lat, lng, 16f)
                                }
                            }
                        )
                    }
                }

                // 底部多状态操作面板
                RouteBottomPanel(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomBarHeight + 6.dp, start = 14.dp, end = 14.dp)
                        .onGloballyPositioned { coordinates ->
                            bottomActionHeightPx = coordinates.size.height
                        },
                    stage = stage,
                    routePoints = routePoints,
                    uiState = uiState,
                    onConfirmPoint = {
                        val tLat = mapController?.cameraTargetLat
                        val tLng = mapController?.cameraTargetLng
                        if (tLat != null && tLng != null) {
                            viewModel.addRoutePoint(tLat, tLng)
                        } else {
                            val fallbackLat = uiState.latitudeInput.toDoubleOrNull()
                            val fallbackLng = uiState.longitudeInput.toDoubleOrNull()
                            if (fallbackLat != null && fallbackLng != null) {
                                viewModel.addRoutePoint(fallbackLat, fallbackLng)
                            }
                        }
                    },
                    onFinishSelecting = {
                        viewModel.finishSelectingPoints()
                    },
                    onRestartSelecting = {
                        viewModel.restartSelectingPoints()
                    },
                    onSaveRoute = { showSaveRouteDialog = true },
                    onStartPlanning = { viewModel.prepareRouteSimulationOptions { showConfigDialog = true } },
                    onStopRoute = {
                        viewModel.stopRoutePlanning()
                    },
                    searchBar = if (stage == RoutePlanStage.IDLE || stage == RoutePlanStage.SELECTING) {
                        { barModifier ->
                            if (!searchActive) {
                                HomeSearchBar(
                                    query = searchQuery,
                                    searchMode = uiState.searchMode,
                                    onSearchModeChange = viewModel::setSearchMode,
                                    onQueryChange = { searchQuery = it },
                                    onSearch = submitSearch,
                                    onFocus = { isSearchActive = true },
                                    modifier = searchModifier.then(barModifier),
                                    focusRequester = searchFocusRequester
                                )
                            } else {
                                Spacer(modifier = barModifier.height(52.dp))
                            }
                        }
                    } else null
                )

                // 搜索激活时：顶部搜索栏与联想结果卡片
                if (searchActive) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(top = 8.dp)
                    ) {
                        HomeSearchBar(
                            query = searchQuery,
                            searchMode = uiState.searchMode,
                            onSearchModeChange = viewModel::setSearchMode,
                            onQueryChange = { searchQuery = it },
                            onSearch = submitSearch,
                            onFocus = { isSearchActive = true },
                            modifier = searchModifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp),
                            focusRequester = searchFocusRequester
                        )

                        AnimatedVisibility(
                            visible = showSearchResults && searchResults.isNotEmpty(),
                            enter = fadeIn(tween(160)) + expandVertically(tween(220)),
                            exit = fadeOut(tween(120)) + shrinkVertically(tween(160))
                        ) {
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                                    .onGloballyPositioned { searchResultBounds = it.boundsInRoot() }
                            ) {
                                LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                                    items(searchResults) { poi ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .noRippleClickable {
                                                    mapController?.animateCamera(poi.lat, poi.lng, 17f)
                                                    isSearchActive = false
                                                    showSearchResults = false
                                                    focusManager.clearFocus()
                                                    keyboardController?.hide()
                                                }
                                                .padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(36.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(AccentBlue.copy(alpha = 0.12f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    Icons.Rounded.Place,
                                                    null,
                                                    tint = AccentBlue,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                            Spacer(Modifier.width(12.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    poi.title,
                                                    fontWeight = FontWeight.Medium,
                                                    fontSize = 14.sp,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                if (poi.snippet.isNotBlank()) {
                                                    Text(
                                                        poi.snippet,
                                                        fontSize = 12.sp,
                                                        color = MaterialTheme.colorScheme.onSurface.copy(
                                                            alpha = 0.6f
                                                        )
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
            }
        }
    }

    if (showConfigDialog) {
        RouteConfigDialog(
            uiState = uiState,
            onDismiss = {
                showConfigDialog = false
            },
            onStartRoute = {
                showConfigDialog = false
                viewModel.startRoutePlanning()
            },
            onRunModeChange = viewModel::setRouteRunMode,
            onSpeedChange = viewModel::setRouteSimMode,
            onCustomSpeedChange = viewModel::setCustomSpeedMs,
            onUseRealRouteChange = viewModel::setUseRealRoute,
            onStopAtDestinationChange = viewModel::setStopAtDestination,
            onEnableStepSimulationChange = viewModel::setEnableStepSimulation,
            onStepCadenceChange = viewModel::setStepCadenceSpm,
            onIsAutoCadenceChange = viewModel::setIsAutoCadence,
            onToggleWifi = viewModel::toggleMockWifi,
            onToggleCell = viewModel::toggleMockCell,
            onToggleBluetooth = viewModel::toggleMockBluetooth,
            onToggleJitter = viewModel::toggleEnableJitter,
            onAltitudeChange = viewModel::setAltitude,
            onAltitudeVariationChange = viewModel::setAltitudeVariation,
            onSatelliteCountChange = viewModel::setSatelliteCount
        )
    }

    if (uiState.isFetchingRoute) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.35f)),
            contentAlignment = Alignment.Center
        ) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
                modifier = Modifier.padding(32.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = AccentBlue)
                    Text(
                        stringResource(R.string.planning_route_trajectory),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }

    if (showMapTypeDialog) {
        MapTypeDialog(
            currentMapType = uiState.mapType,
            onMapTypeSelected = { viewModel.setMapType(it) },
            currentMapEngine = uiState.mapEngine,
            onMapEngineSelected = { viewModel.setMapEngine(it) },
            onDismiss = { showMapTypeDialog = false }
        )
    }

    if (showSaveRouteDialog) {
        SaveRouteDialog(
            routePoints = routePoints,
            viewModel = viewModel,
            onDismiss = { showSaveRouteDialog = false }
        )
    }

    if (showSavedRoutesDialog) {
        SavedRoutesDialog(
            uiState = uiState,
            viewModel = viewModel,
            mapController = mapController,
            bottomActionHeightDp = bottomActionHeightDp,
            bottomBarHeight = bottomBarHeight,
            onDismiss = { showSavedRoutesDialog = false }
        )
    }

    // 录制结束后的命名保存框：必须显式选"保存""编辑点位"或"放弃"，点外面 / 返回键都不会悄悄丢掉轨迹。
    // 编辑点位时先让位给编辑界面，编辑完这个框会自动回来（会话仍在 pendingRecordedRoute 里）
    if (uiState.pendingRecordedRoute.size >= 2 && !uiState.isEditingRoutePoints) {
        SaveRecordedRouteDialog(
            viewModel = viewModel,
            // 编辑过就以编辑后的点为准，否则框里的点数会和地图上看到的对不上
            pointCount = if (uiState.recordedRouteEdited) routePoints.size else uiState.pendingRecordedRoute.size,
            durationSec = uiState.routeRecording.durationSec,
            environmentSamples = uiState.routeRecording.environmentSamples,
            onEditPoints = { viewModel.editRecordedRoute() },
            onDismiss = { }
        )
    }
}

/**
 * 录制真实轨迹时的实时统计卡片：红点 + 点数 / 距离 / 时长 + 结束按钮。
 * 手机多半揣在兜里，所以结束时既可以从这里点，也可以从通知栏点"结束录制"。
 */
@Composable
private fun RouteRecordingCard(
    modifier: Modifier = Modifier,
    pointCount: Int,
    distanceM: Double,
    durationSec: Long,
    environmentSamples: Int,
    environmentTruncated: Boolean,
    onStop: () -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(ErrorRed)
            )
            Column {
                Text(
                    stringResource(R.string.route_record_title),
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    stringResource(
                        R.string.route_record_stats,
                        pointCount,
                        formatDistance(distanceM),
                        formatDuration(durationSec)
                    ),
                    fontSize = 12.sp,
                    color = ErrorRed
                )
                // 环境数据是"顺手"采的，界面上必须看得见，否则用户没法判断录完的路线带不带环境
                Text(
                    text = if (environmentTruncated) {
                        stringResource(R.string.route_record_env_truncated)
                    } else {
                        stringResource(R.string.route_record_env_stats, environmentSamples)
                    },
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(ErrorRed.copy(alpha = 0.14f))
                    .noRippleClickable(onClick = onStop)
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(
                    stringResource(R.string.route_record_stop),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = ErrorRed
                )
            }
        }
    }
}
