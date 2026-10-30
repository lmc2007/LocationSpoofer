package com.vincenthzr.locationspoofer.data.route

import com.vincenthzr.locationspoofer.data.model.RoutePoint
import com.vincenthzr.locationspoofer.utils.CoordinateUtils.LatLng
import com.vincenthzr.locationspoofer.utils.GeoMath

/**
 * 录制模拟路线时的取点逻辑（纯计算，不碰 Android API，便于单测）。
 *
 * 为什么不能"收到一个 GPS 点就存一个"：
 * 1. **静止抖动**：站着不动时 GPS 也会左右跳，精度差的时候一跳十几米。原样存下来，
 *    路线在收藏里看是毛刺状的，拿去模拟就会在原地来回弹。
 * 2. **精度差的点**：室内 / 刚开机时会给到几十米精度的网络定位，混进路线里会出现"瞬移"。
 * 3. **点数**：走 10 公里按 1 Hz 记下来是上万个点，配置下发（几 KB 的 JSON）和路线插值都受不了。
 *
 * 因此这里做三件事：精度过滤、位移过滤（但保留转角）、超限抽稀。
 * 坐标系由调用方负责 —— 传进来什么坐标系，存下来就是什么坐标系（本项目存 GCJ-02）。
 */
class RouteTrackRecorder(
    /** 小于这个位移视为静止抖动（米） */
    private val minMoveM: Double = DEFAULT_MIN_MOVE_M,
    /** 精度差于这个值的点直接丢弃（米）；≤0 表示精度未知，按可用处理 */
    private val maxAccuracyM: Double = DEFAULT_MAX_ACCURACY_M,
    /** 位移不足但仍发生这么大的转向时，点仍要保留（保住拐角） */
    private val turnKeepDeg: Double = DEFAULT_TURN_KEEP_DEG,
    /** 点数上限，超出后按"隔一个删一个"抽稀 */
    private val maxPoints: Int = DEFAULT_MAX_POINTS
) {

    companion object {
        const val DEFAULT_MIN_MOVE_M = 3.0
        const val DEFAULT_MAX_ACCURACY_M = 30.0
        const val DEFAULT_TURN_KEEP_DEG = 25.0
        const val DEFAULT_MAX_POINTS = 1200
    }

    private val mutablePoints = ArrayList<RoutePoint>()

    /** 已采纳的点，末位即最新点 */
    val points: List<RoutePoint> get() = mutablePoints

    val size: Int get() = mutablePoints.size

    /** 累计里程（米），按**原始**相邻采样点累加，抽稀不回退 */
    var totalDistanceM: Double = 0.0
        private set

    /** 最近一个被采纳线段的方位角，用于判断转角 */
    private var lastAcceptedBearing: Double? = null
    private var lastRawLat = Double.NaN
    private var lastRawLng = Double.NaN

    /**
     * 尝试采纳一个采样点。
     *
     * @return true 表示这个点被记进路线
     */
    fun add(lat: Double, lng: Double, accuracyM: Double): Boolean {
        if (!lat.isFinite() || !lng.isFinite() || (lat == 0.0 && lng == 0.0)) return false
        // 精度未知（0）时按可用处理：部分机型不上报 accuracy，直接丢会一个点都记不上
        if (accuracyM > 0.0 && accuracyM > maxAccuracyM) return false

        if (mutablePoints.isEmpty()) {
            mutablePoints += RoutePoint(lat, lng)
            lastRawLat = lat
            lastRawLng = lng
            return true
        }

        val last = mutablePoints.last()
        val from = LatLng(last.lat, last.lng)
        val segment = GeoMath.distance(from, LatLng(lat, lng))
        if (segment < minMoveM) {
            // 位移太小：静止抖动的典型特征。唯一例外是明显的转向 —— 拐角往往位移很小，
            // 一律丢弃会把路线"削圆"。
            if (!isCorner(lat, lng)) return false
        }

        lastAcceptedBearing = GeoMath.bearing(from, LatLng(lat, lng)).toDouble()
        lastRawLat = lat
        lastRawLng = lng
        mutablePoints += RoutePoint(lat, lng)
        totalDistanceM += segment
        trimIfNeeded()
        return true
    }

    fun snapshot(): List<RoutePoint> = ArrayList(mutablePoints)

    fun clear() {
        mutablePoints.clear()
        totalDistanceM = 0.0
        lastAcceptedBearing = null
        lastRawLat = Double.NaN
        lastRawLng = Double.NaN
    }

    /** 相对上一条已采纳线段的方位角变化是否够大 */
    private fun isCorner(lat: Double, lng: Double): Boolean {
        val reference = lastAcceptedBearing ?: return false
        if (!lastRawLat.isFinite() || !lastRawLng.isFinite()) return false
        val current = GeoMath.bearing(LatLng(lastRawLat, lastRawLng), LatLng(lat, lng)).toDouble()
        return angleDifference(current, reference) >= turnKeepDeg
    }

    /** 超上限就整体抽稀：保留首尾与奇数位（形状基本不变，点数减半） */
    private fun trimIfNeeded() {
        while (mutablePoints.size > maxPoints) {
            val kept = ArrayList<RoutePoint>(mutablePoints.size / 2 + 1)
            for (index in mutablePoints.indices) {
                if (index == 0 || index == mutablePoints.lastIndex || index % 2 == 1) {
                    kept += mutablePoints[index]
                }
            }
            mutablePoints.clear()
            mutablePoints.addAll(kept)
        }
    }

    private fun angleDifference(a: Double, b: Double): Double {
        val diff = Math.abs(a - b) % 360.0
        return if (diff > 180.0) 360.0 - diff else diff
    }
}
