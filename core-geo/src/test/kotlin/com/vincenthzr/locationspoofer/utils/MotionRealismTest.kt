package com.vincenthzr.locationspoofer.utils

import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionRealismTest {

    private val start = 1_789_398_037_217L

    @Test
    fun `level off with no speed fluctuation keeps the legacy uniform motion`() {
        val s = MotionRealism.Session(start, MotionRealism.Level.OFF, 0)
        assertEquals(3.0 * 125.0, s.distance(3.0, 125.0), 1e-9)
        assertEquals(3.0, s.speed(3.0, 125.0), 1e-12)
        assertEquals(165.0 / 60.0 * 125.0, s.steps(165.0, 125.0), 1e-9)
    }

    @Test
    fun `sessions with the same start timestamp agree across processes`() {
        val a = MotionRealism.Session(start, MotionRealism.Level.HIGH, 20)
        val b = MotionRealism.Session(start, MotionRealism.Level.HIGH, 20)
        val c = MotionRealism.Session(start + 1, MotionRealism.Level.HIGH, 20)
        assertEquals(a.distance(3.0, 777.0), b.distance(3.0, 777.0), 0.0)
        assertEquals(a.steps(160.0, 777.0), b.steps(160.0, 777.0), 0.0)
        assertNotEquals(a.distance(3.0, 777.0), c.distance(3.0, 777.0), 1e-6)
    }

    @Test
    fun `speed stays within the configured fluctuation and matches the distance derivative`() {
        val s = MotionRealism.Session(start, MotionRealism.Level.MEDIUM, 20)
        var sawVariation = false
        for (t in 0..3600 step 7) {
            val v = s.speed(3.0, t.toDouble())
            assertTrue("speed $v at $t", v in 3.0 * 0.8 - 1e-9..3.0 * 1.2 + 1e-9)
            if (abs(v - 3.0) > 0.1) sawVariation = true
            val h = 1e-3
            val derivative = (s.distance(3.0, t + h) - s.distance(3.0, t.toDouble())) / h
            assertEquals(v, derivative, 1e-3)
        }
        assertTrue(sawVariation)
    }

    @Test
    fun `step count keeps increasing and cadence varies around the base`() {
        val s = MotionRealism.Session(start, MotionRealism.Level.HIGH, 15)
        var last = -1.0
        var minCadence = Double.MAX_VALUE
        var maxCadence = 0.0
        for (t in 0..1800) {
            val steps = s.steps(170.0, t.toDouble())
            assertTrue(steps > last)
            last = steps
            val c = s.cadence(170.0, t.toDouble())
            minCadence = minOf(minCadence, c)
            maxCadence = maxOf(maxCadence, c)
        }
        assertTrue(maxCadence - minCadence > 5)
        assertTrue(minCadence > 170 * 0.85 && maxCadence < 170 * 1.15)
    }

    @Test
    fun `procedural gait averages to gravity over whole cycles`() {
        for (speed in listOf(1.3, 3.2)) {
            val s = MotionRealism.Session(start, MotionRealism.Level.OFF, 0)
            val rnd = Random(1)
            val n = 20_000
            var sx = 0.0
            var sy = 0.0
            var sz = 0.0
            for (i in 0 until n) {
                val stepsFloat = i * 40.0 / n // 恰好 40 步 = 20 个完整跨步
                val a = s.accelerometer(stepsFloat, speed, null, rnd)
                sx += a[0]; sy += a[1]; sz += a[2]
            }
            assertEquals(0.0, sx / n, 0.05)
            assertEquals(0.0, sy / n, 0.05)
            assertEquals(9.80665, sz / n, 0.05)
        }
    }

    @Test
    fun `step impact strength differs between steps when randomness is on`() {
        val s = MotionRealism.Session(start, MotionRealism.Level.MEDIUM, 0)
        val quiet = Random(0)
        // 关闭噪声的对照：同一相位、不同步序号，冲击峰值应当不同
        val peaks = (0 until 6).map { step -> s.accelerometer(step.toDouble(), 1.4, null, quiet)[2] }
        assertTrue(peaks.toSet().size > 1)
    }

    @Test
    fun `session cache returns the same instance for the same parameters`() {
        val a = MotionRealism.session(start, 2, 10)
        val b = MotionRealism.session(start, 2, 10)
        val c = MotionRealism.session(start, 2, 20)
        assertTrue(a === b)
        assertTrue(a !== c)
    }

    // ---------------------------------------------------------------- 录制曲线回放的随机偏移

    private fun curve(seed: Int): GaitCurve {
        val rnd = Random(seed.toLong())
        fun axis(base: Float) = FloatArray(GaitTemplate.SAMPLES) { base + (rnd.nextGaussian() * 0.4).toFloat() }
        return GaitCurve(axis(0f), axis(0f), axis(9.8f))
    }

    private fun templateWithGyro(seed: Int = 5): GaitTemplate =
        GaitTemplate(curve(seed), curve(seed + 100), 165, 12)

    @Test
    fun `template phase offset is deterministic for the same session and differs across sessions`() {
        val a = MotionRealism.Session(start, MotionRealism.Level.MEDIUM, 10)
        val b = MotionRealism.Session(start, MotionRealism.Level.MEDIUM, 10)
        val c = MotionRealism.Session(start + 1, MotionRealism.Level.MEDIUM, 10)
        // 跨进程一致：同样的 startTimestamp 必须得到同样的偏移（否则两个进程波形会对不上）
        assertEquals(a.stridePhaseOffset(123.0), b.stridePhaseOffset(123.0), 0.0)
        assertEquals(a.templateYawRad, b.templateYawRad, 0.0)
        // 不同会话从不同相位开始
        assertNotEquals(a.templatePhaseOffset, c.templatePhaseOffset, 1e-9)
    }

    @Test
    fun `template phase offset stays bounded and drifts over time`() {
        val s = MotionRealism.Session(start, MotionRealism.Level.MEDIUM, 10)
        var min = Double.MAX_VALUE
        var max = -Double.MAX_VALUE
        for (t in 0..3600 step 13) {
            val o = s.stridePhaseOffset(t.toDouble())
            // 每会话固定偏移 ±0.5 + 抖动幅度 0.03，留一点余量
            assertTrue("offset $o at $t", abs(o) <= 0.5 + 0.03 + 1e-9)
            min = minOf(min, o)
            max = maxOf(max, o)
        }
        assertTrue("相位抖动应当真的在动：$min..$max", max - min > 0.005)
    }

    @Test
    fun `level off keeps the per-session offset but drops the drift`() {
        val s = MotionRealism.Session(start, MotionRealism.Level.OFF, 10)
        val first = s.stridePhaseOffset(0.0)
        for (t in 0..600 step 7) {
            assertEquals(first, s.stridePhaseOffset(t.toDouble()), 1e-12)
        }
        // 但"每会话起始相位"仍然存在，避免每次会话都从模板第 0 点开始
        assertTrue(abs(first) <= 0.5 + 1e-9)
    }

    @Test
    fun `session yaw stays small`() {
        for (offset in 0L..64L) {
            val s = MotionRealism.Session(start + offset, MotionRealism.Level.MEDIUM, 10)
            assertTrue(abs(s.templateYawRad) <= 0.21 + 1e-9)
        }
    }

    @Test
    fun `template playback is a function of step and elapsed time only`() {
        val s = MotionRealism.Session(start, MotionRealism.Level.MEDIUM, 10)
        val template = templateWithGyro()
        // 每次都用全新的 Random：同一个实例连着调两次会取到不同的噪声抽样，那是测试自己的问题
        val a = s.accelerometer(12.5, 1.4, template, Random(0), 30.0)
        val b = s.accelerometer(12.5, 1.4, template, Random(0), 30.0)
        // 同一 (步数, 时间) 必须完全一致：不同进程各自算出来要对得上
        for (i in 0..2) assertEquals(a[i], b[i], 0.0f)
        // 相位抖动让"同一步数、不同时刻"的采样不同，从而打散严格的周期循环
        val different = (1..40).any { k ->
            val other = s.accelerometer(12.5, 1.4, template, Random(0), 30.0 + k)
            (0..2).any { i -> abs(other[i] - a[i]) > 1e-4 }
        }
        assertTrue(different)
    }

    @Test
    fun `gyro playback follows the accelerometer phase and needs a recorded gyro curve`() {
        val s = MotionRealism.Session(start, MotionRealism.Level.MEDIUM, 10)
        // 只有加速度计的 v1 模板：陀螺仪必须返回 null（调用方保持系统原值）
        val accelOnly = GaitTemplate(curve(1), null, 165, 10)
        assertNull(s.gyro(10.0, accelOnly, Random(0), 5.0))

        val withGyro = templateWithGyro()
        val g = s.gyro(10.0, withGyro, Random(0), 5.0)
        assertNotNull(g)
        assertTrue(g!!.all { it.isFinite() })
        // 与加速度计同相位：同一步数/时刻再取一次必须一致
        val again = s.gyro(10.0, withGyro, Random(0), 5.0)!!
        for (i in 0..2) assertEquals(g[i], again[i], 0.0f)
    }

    @Test
    fun `bearing wobble is deterministic across processes and stays bounded`() {
        val a = MotionRealism.Session(start, MotionRealism.Level.HIGH, 20)
        val b = MotionRealism.Session(start, MotionRealism.Level.HIGH, 20)
        val other = MotionRealism.Session(start + 7, MotionRealism.Level.HIGH, 20)
        val bound = 2.5 + 3 * 1.75 + 1e-9
        var sawNonZero = false
        for (t in 0..3600 step 3) {
            val w = a.bearingWobbleDeg(t.toDouble())
            assertEquals(w, b.bearingWobbleDeg(t.toDouble()), 0.0)
            assertTrue("wobble $w at $t", abs(w) <= bound)
            if (abs(w) > 0.5) sawNonZero = true
        }
        // 抖动真的存在，而不是恒 0
        assertTrue(sawNonZero)
        // 换会话（start_timestamp 不同）抖动轨迹不同：否则每次模拟的开头都对得上
        assertNotEquals(a.bearingWobbleDeg(120.0), other.bearingWobbleDeg(120.0), 1e-6)
    }

    @Test
    fun `bearing wobble exists even with realism off and grows with the level`() {
        fun peak(level: MotionRealism.Level): Double {
            val s = MotionRealism.Session(start, level, 0)
            var max = 0.0
            for (t in 0..600) max = maxOf(max, abs(s.bearingWobbleDeg(t.toDouble())))
            return max
        }
        // 真实 GPS 的航向抖动是物理属性，OFF 档也保留基准幅度；等级越高摆得越明显
        val off = peak(MotionRealism.Level.OFF)
        val high = peak(MotionRealism.Level.HIGH)
        assertTrue("OFF wobble $off", off in 0.5..2.5 + 1e-9)
        assertTrue("HIGH $high should exceed OFF $off", high > off)
    }
}
