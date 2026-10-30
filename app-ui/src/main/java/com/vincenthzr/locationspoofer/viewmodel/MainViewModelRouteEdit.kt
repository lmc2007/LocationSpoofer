package com.vincenthzr.locationspoofer.viewmodel

import kotlinx.coroutines.flow.update

// 路线点位编辑：删掉 GPS 跳点，折线自动重连

/** 编辑模式下至少保留的点数：少于 2 个点构不成路线，删到那一步就没法模拟了 */
internal const val MIN_ROUTE_POINTS_AFTER_EDIT = 2

/**
 * 编辑**当前地图上的路线**（`routePoints`）。
 *
 * 入口是路线页的"编辑点位"按钮，用于清理手动选点或从收藏路线加载进来的毛刺点。
 */
internal fun MainViewModel.enterRoutePointEditing() {
    if (_uiState.value.routePoints.size < MIN_ROUTE_POINTS_AFTER_EDIT) return
    _uiState.update { it.copy(isEditingRoutePoints = true) }
}

/**
 * 编辑**本次录制结果**。
 *
 * 与 [enterRoutePointEditing] 的区别是它会把录制点灌进 `routePoints` ——
 * 编辑的永远只有 `routePoints` 这一份点，因此保存时只要看 `recordedRouteEdited`
 * 就知道该用编辑后的点还是原始录制点。
 */
internal fun MainViewModel.editRecordedRoute() {
    val pending = _uiState.value.pendingRecordedRoute
    if (pending.size < MIN_ROUTE_POINTS_AFTER_EDIT) return
    _uiState.update {
        it.copy(
            routePoints = pending,
            routePlanStage = com.vincenthzr.locationspoofer.data.model.RoutePlanStage.READY,
            isEditingRoutePoints = true,
            recordedRouteEdited = true
        )
    }
}

/** 退出编辑模式。若本次录制还没保存，保存框会自动重新弹出（由界面按状态决定） */
internal fun MainViewModel.exitRoutePointEditing() {
    _uiState.update { it.copy(isEditingRoutePoints = false) }
}

/**
 * 删除第 [index] 个路点。
 *
 * 相邻点由地图折线**自动重新连接** —— 折线每次按 `routePoints` 顺序重画，
 * 所以删掉中间的点就自然是"前后两点直连"；删掉首位则原第二个点成为首位，
 * 不需要任何特判（这正是用有序列表而非链表存点的好处）。
 *
 * 少于 [MIN_ROUTE_POINTS_AFTER_EDIT] 个点时拒绝删除：再删就构不成路线了，
 * 与其让用户得到一条没法模拟的路线，不如什么都不做。
 *
 * @return true 表示真的删掉了一个点
 */
internal fun MainViewModel.removeRoutePoint(index: Int): Boolean {
    val points = _uiState.value.routePoints
    if (index !in points.indices) return false
    if (points.size <= MIN_ROUTE_POINTS_AFTER_EDIT) return false
    _uiState.update { it.copy(routePoints = points.filterIndexed { i, _ -> i != index }) }
    return true
}

/**
 * 在第 [index] 个位置（0 起）插入一个新点，原该位置及之后的点整体顺延。
 *
 * 界面上的语义是"插入位置"：`routePoints.size` 表示**追加到末尾**（默认），
 * 更小的序号表示"新点排在原第 index 个点之前"。折线按列表顺序重画，
 * 所以插入后前后两段自动连接，不需要任何额外的连线处理。
 *
 * 与 [removeRoutePoint] 不同，插入**不设下限**：给单点路线补点是完全合法的操作。
 * 只在编辑模式下生效 —— 这个按钮只存在于编辑卡片里，加这道闸是防别的路径误调。
 *
 * @return true 表示点已插入
 */
internal fun MainViewModel.insertRoutePoint(lat: Double, lng: Double, index: Int): Boolean {
    val state = _uiState.value
    if (!state.isEditingRoutePoints) return false
    if (!lat.isFinite() || !lng.isFinite()) return false
    if (lat == 0.0 && lng == 0.0) return false
    val clamped = index.coerceIn(0, state.routePoints.size)
    _uiState.update {
        it.copy(
            routePoints = state.routePoints.toMutableList().apply {
                add(clamped, com.vincenthzr.locationspoofer.data.model.RoutePoint(lat, lng))
            }
        )
    }
    return true
}

/** 供界面判断：当前点位数量是否还允许继续删 */
internal fun MainViewModel.canRemoveRoutePoint(): Boolean =
    _uiState.value.routePoints.size > MIN_ROUTE_POINTS_AFTER_EDIT

/** 编辑模式下地图标记的 title：就是"第几个点"（1 起）。按 title 反查索引即可定位到点 */
internal fun routePointMarkerTitle(index: Int): String = (index + 1).toString()

/**
 * 供 marker 点击回调反查：把标记 title 还原成索引，解析不出数字就返回 null。
 *
 * 编辑模式下所有路点标记的 title 都是纯数字；"当前位置"之类的标记解析失败，
 * 于是被自然忽略 —— 不需要维护"哪些 marker 可点"的名单。
 */
internal fun routePointIndexFromTitle(title: String): Int? =
    title.trim().toIntOrNull()?.takeIf { it >= 1 }?.minus(1)
