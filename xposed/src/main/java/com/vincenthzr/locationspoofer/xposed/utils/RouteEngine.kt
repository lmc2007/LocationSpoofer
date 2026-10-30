package com.vincenthzr.locationspoofer.xposed.utils

import com.vincenthzr.locationspoofer.utils.AltitudeModel
import com.vincenthzr.locationspoofer.utils.CoordinateUtils.LatLng
import com.vincenthzr.locationspoofer.utils.GeoMath
import com.vincenthzr.locationspoofer.utils.MotionRealism
import com.vincenthzr.locationspoofer.utils.RoutePath
import org.json.JSONArray
import org.json.JSONObject

data class SpoofedMotion(
    val lat: Double,
    val lng: Double,
    val bearing: Float,
    val speed: Float
)

/**
 * 根据配置和当前时间推导模拟位置：路线模式沿路线插值，摇杆模式按方向和速度推算，其余返回配置里的固定坐标。
 * 路线几何与 App 端共用 [RoutePath]，保证两端对同一时刻算出同一位置。
 */
object RouteEngine {

    /**
     * 摇杆模式：App 约每秒写一次"当前位置 + 方向 + 速度"，两次写入之间在这里按方向和速度往前推算，
     * 让被 Hook 的 App 看到连续移动而不是每秒跳一下。推算时长有上限，防止 App 被杀后位置一直漂走。
     */
    private const val JOYSTICK_MAX_EXTRAPOLATION_MS = 3000L

    /**
     * 航向的取样窗口（毫秒）：真实 GPS 的 course over ground 是"前后几个定位点连线的方向"，
     * 不是路径切线。取过去 3.5 秒的位移方向作为航向 ⇒ 拐角处航向在窗口时长内**平滑转过去**，
     * 而不是瞬间跳到新线段的方向（跳变是导航轨迹一眼假的典型特征）。
     */
    private const val COURSE_WINDOW_MS = 3_500L

    /** 窗口内位移小于这个值（米）时位移方向不可信（速度太低 / 刚起步），退回路径切线 */
    private const val MIN_COURSE_BASELINE_M = 0.3

    // 配置 JSON 只在文件变化时才重新解析，同一个 JSONArray 实例对应同一条路线，按实例缓存即可
    @Volatile private var cachedRouteArray: JSONArray? = null
    @Volatile private var cachedPath: RoutePath? = null

    private fun routePath(routeArray: JSONArray): RoutePath {
        val cached = cachedPath
        if (routeArray === cachedRouteArray && cached != null) return cached
        val points = ArrayList<LatLng>(routeArray.length())
        for (i in 0 until routeArray.length()) {
            val obj = routeArray.optJSONObject(i) ?: continue
            points += LatLng(obj.optDouble("lat", 0.0), obj.optDouble("lng", 0.0))
        }
        return RoutePath(points).also {
            cachedPath = it
            cachedRouteArray = routeArray
        }
    }

    private fun extrapolateJoystick(config: JSONObject, now: Long, base: LatLng, bearing: Float): SpoofedMotion {
        val speed = config.optDouble("speed_m_s", 0.0)
        val startTime = config.optLong("start_timestamp", 0L)
        if (speed <= 0.0 || startTime <= 0L) return SpoofedMotion(base.lat, base.lng, bearing, 0f)

        val elapsedMs = (now - startTime).coerceAtLeast(0L)
        val elapsedSec = elapsedMs.coerceAtMost(JOYSTICK_MAX_EXTRAPOLATION_MS) / 1000.0
        val pos = GeoMath.destination(base, bearing.toDouble(), speed * elapsedSec)
        // 摇杆方向是用户拧出来的直线，真实 GPS 的航向不会锁得这么死 —— 叠加同一份确定性抖动
        val wobble = realismSession(config, startTime).bearingWobbleDeg(elapsedMs / 1000.0)
        val wobbling = ((bearing + wobble) % 360.0 + 360.0) % 360.0
        return SpoofedMotion(pos.lat, pos.lng, wobbling.toFloat(), speed.toFloat())
    }

    fun calculateCurrentPosition(config: JSONObject, now: Long = System.currentTimeMillis()): SpoofedMotion {
        val base = LatLng(config.optDouble("lat", 0.0), config.optDouble("lng", 0.0))
        val baseBearing = config.optDouble("sim_bearing", 0.0).toFloat()
        val routeArray = config.optJSONArray("route_points")

        if (!config.optBoolean("is_route_mode", false) || routeArray == null || routeArray.length() < 2) {
            if (config.optString("sim_mode") == "JOYSTICK") {
                return extrapolateJoystick(config, now, base, baseBearing)
            }
            return SpoofedMotion(base.lat, base.lng, baseBearing, 0f)
        }

        val path = routePath(routeArray)
        if (!path.isValid) return SpoofedMotion(base.lat, base.lng, baseBearing, 0f)

        val speed = config.optDouble("speed_m_s", 3.0).coerceAtLeast(0.1)
        val rawStartTime = config.optLong("start_timestamp", 0L)
        val startTime = if (rawStartTime > 0L) rawStartTime else now
        val elapsedSec = (now - startTime).coerceAtLeast(0L) / 1000.0
        val realism = realismSession(config, startTime)
        // 暂停后继续时，路线从暂停处的累计距离接着走（start_timestamp 重置为继续的时刻）
        val offset = config.optDouble("route_distance_offset", 0.0).coerceAtLeast(0.0)
        val traveled = offset + realism.distance(speed, elapsedSec)

        val pos = path.positionAt(traveled, config.optBoolean("stop_at_destination", false))
        val currentSpeed = if (pos.arrived) 0f else realism.speed(speed, elapsedSec).toFloat()

        // 航向 = 过去 COURSE_WINDOW_MS 的平均位移方向（真实 GPS 的 course 就是这么算出来的），
        // 拐角在窗口时长内平滑转过去；再叠加确定性的航向抖动。窗口两端的距离都走同一套
        // realism.distance ⇒ 各进程对同一时刻算出同一航向，与位置一样跨进程一致。
        val stopAtDestination = config.optBoolean("stop_at_destination", false)
        val pastElapsedSec = (elapsedSec - COURSE_WINDOW_MS / 1000.0).coerceAtLeast(0.0)
        val pastPos = path.positionAt(offset + realism.distance(speed, pastElapsedSec), stopAtDestination)
        val movedM = GeoMath.distance(LatLng(pastPos.lat, pastPos.lng), LatLng(pos.lat, pos.lng))
        val courseBearing = if (movedM >= MIN_COURSE_BASELINE_M) {
            GeoMath.bearing(LatLng(pastPos.lat, pastPos.lng), LatLng(pos.lat, pos.lng))
        } else {
            pos.bearing
        }
        val bearing = ((courseBearing + realism.bearingWobbleDeg(elapsedSec)) % 360.0 + 360.0) % 360.0
        return SpoofedMotion(pos.lat, pos.lng, bearing.toFloat(), currentSpeed)
    }

    /**
     * 当前位置的海拔：基准海拔 ± 变化范围内随地形起伏，叠加随机强度对应的缓慢漂移（见 [AltitudeModel]），
     * 各进程对同一时刻给出一致的值。旧版配置没有变化范围字段时，按随机强度的漂移幅度处理。
     */
    fun realisticAltitude(config: JSONObject, now: Long = System.currentTimeMillis()): Double {
        val base = config.optDouble("altitude", 25.0)
        val drift = MotionRealism.Level.fromId(config.optInt("realism_level", MotionRealism.Level.OFF.id)).altitudeAmplitudeM
        val variation = config.optDouble("altitude_variation_m", drift)
        if (variation <= 0.0) return base
        val pos = calculateCurrentPosition(config, now)
        return AltitudeModel.altitude(base, variation, drift, pos.lat, pos.lng, now)
    }

    /** 配置里缺少真实度字段（旧版 App 写的配置）时按"关闭 + 不浮动"处理，行为与旧版一致 */
    fun realismSession(config: JSONObject, startTimestamp: Long = config.optLong("start_timestamp", 0L)): MotionRealism.Session =
        MotionRealism.session(
            startTimestamp,
            config.optInt("realism_level", MotionRealism.Level.OFF.id),
            config.optInt("speed_fluctuation_pct", 0)
        )
}
