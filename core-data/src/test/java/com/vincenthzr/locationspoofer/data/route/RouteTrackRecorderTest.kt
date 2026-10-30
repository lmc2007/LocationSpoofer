package com.vincenthzr.locationspoofer.data.route

import com.vincenthzr.locationspoofer.utils.CoordinateUtils.LatLng
import com.vincenthzr.locationspoofer.utils.GeoMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteTrackRecorderTest {

    private val start = LatLng(23.1066, 113.3245)

    /** 沿正东走 meters 米后的坐标 */
    private fun east(meters: Double) = GeoMath.destination(start, 90.0, meters)

    @Test
    fun `the first accepted fix always starts the route`() {
        val recorder = RouteTrackRecorder()
        assertTrue(recorder.add(start.lat, start.lng, 8.0))
        assertEquals(1, recorder.size)
        assertEquals(0.0, recorder.totalDistanceM, 1e-9)
    }

    @Test
    fun `standing still does not record the gps jitter`() {
        val recorder = RouteTrackRecorder()
        recorder.add(start.lat, start.lng, 5.0)
        // 静止时 GPS 会在一两米内来回跳，这些都不该进路线
        for (offset in listOf(1.0, -1.5, 0.5, -0.8, 2.0)) {
            val p = GeoMath.destination(start, if (offset > 0) 90.0 else 270.0, kotlin.math.abs(offset))
            recorder.add(p.lat, p.lng, 5.0)
        }
        assertEquals(1, recorder.size)
    }

    @Test
    fun `fixes with poor accuracy are dropped`() {
        val recorder = RouteTrackRecorder()
        recorder.add(start.lat, start.lng, 5.0)
        val far = east(50.0)
        assertFalse(recorder.add(far.lat, far.lng, 80.0))
        assertEquals(1, recorder.size)
        // 精度未知（0）时不能一刀切丢掉，否则某些机型一个点都记不上
        assertTrue(recorder.add(far.lat, far.lng, 0.0))
        assertEquals(2, recorder.size)
    }

    @Test
    fun `walking accumulates distance and keeps one point per few meters`() {
        val recorder = RouteTrackRecorder()
        recorder.add(start.lat, start.lng, 5.0)
        var meters = 0.0
        repeat(40) {
            meters += 5.0
            val p = east(meters)
            recorder.add(p.lat, p.lng, 5.0)
        }
        assertEquals(41, recorder.size)
        assertEquals(200.0, recorder.totalDistanceM, 0.5)
        assertEquals(meters, GeoMath.distance(start, LatLng(recorder.points.last().lat, recorder.points.last().lng)), 0.5)
    }

    @Test
    fun `a sharp corner is kept even when the movement is tiny`() {
        val recorder = RouteTrackRecorder()
        recorder.add(start.lat, start.lng, 4.0)
        // 向东走 5 米（建立东向基准）
        val east1 = east(5.0)
        recorder.add(east1.lat, east1.lng, 4.0)
        // 往北只挪 1 米：位移不足，但转向 90°，属于拐角，必须保留
        val corner = GeoMath.destination(LatLng(east1.lat, east1.lng), 0.0, 1.0)
        assertTrue(recorder.add(corner.lat, corner.lng, 4.0))
        assertEquals(3, recorder.size)
    }

    @Test
    fun `point count is thinned out above the cap instead of growing forever`() {
        val recorder = RouteTrackRecorder(maxPoints = 100)
        recorder.add(start.lat, start.lng, 3.0)
        var meters = 0.0
        repeat(1000) {
            meters += 4.0
            val p = east(meters)
            recorder.add(p.lat, p.lng, 3.0)
        }
        assertTrue("size=${recorder.size}", recorder.size <= 100)
        // 抽稀不能把首尾弄丢
        val first = recorder.points.first()
        val last = recorder.points.last()
        assertEquals(start.lat, first.lat, 1e-9)
        assertEquals(meters, GeoMath.distance(start, LatLng(last.lat, last.lng)), 1.0)
        // 里程按原始采样累加，抽稀不应让里程缩水
        assertEquals(meters, recorder.totalDistanceM, 2.0)
    }

    @Test
    fun `clear resets everything for the next recording`() {
        val recorder = RouteTrackRecorder()
        recorder.add(start.lat, start.lng, 3.0)
        val p = east(20.0)
        recorder.add(p.lat, p.lng, 3.0)
        recorder.clear()
        assertEquals(0, recorder.size)
        assertEquals(0.0, recorder.totalDistanceM, 0.0)
        assertTrue(recorder.add(start.lat, start.lng, 3.0))
        assertEquals(1, recorder.size)
    }

    @Test
    fun `invalid coordinates are ignored`() {
        val recorder = RouteTrackRecorder()
        assertFalse(recorder.add(Double.NaN, 113.0, 5.0))
        assertFalse(recorder.add(23.0, Double.NaN, 5.0))
        assertFalse(recorder.add(0.0, 0.0, 5.0))
        assertEquals(0, recorder.size)
    }
}
