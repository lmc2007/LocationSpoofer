package com.vincenthzr.locationspoofer.utils

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GaitTemplateTest {

    /** 用内置步态波形合成一段"边走边录"的数据：固定步频、带逐步力度差异和传感器噪声，采样间隔也带抖动 */
    private fun syntheticWalk(cadenceSpm: Double, seconds: Double, speed: Double = 1.3): List<AccelSample> {
        val session = MotionRealism.Session(42L, MotionRealism.Level.MEDIUM, 0)
        val rnd = Random(7)
        val out = ArrayList<AccelSample>()
        var tNanos = 1_000_000_000L
        val end = tNanos + (seconds * 1e9).toLong()
        while (tNanos < end) {
            val steps = cadenceSpm / 60.0 * (tNanos - 1_000_000_000L) / 1e9
            val a = session.accelerometer(steps, speed, null, rnd)
            out += AccelSample(tNanos, a[0], a[1], a[2])
            tNanos += 10_000_000L + rnd.nextInt(2_000_000) // ~100Hz，间隔有抖动
        }
        return out
    }

    @Test
    fun `extracts cadence and a template from a walking recording`() {
        val result = GaitTemplate.extract(syntheticWalk(110.0, 20.0))
        assertTrue(result is GaitTemplate.Extraction.Success)
        val template = (result as GaitTemplate.Extraction.Success).template
        assertEquals(110.0, template.cadenceSpm.toDouble(), 4.0)
        assertTrue(template.strideCount >= GaitTemplate.MIN_STRIDES)
        // 模板保留重力：竖直轴一个周期的均值约等于 g
        assertEquals(9.8, template.z.average(), 0.3)
    }

    @Test
    fun `extracts running cadence too`() {
        val result = GaitTemplate.extract(syntheticWalk(170.0, 15.0, speed = 3.2))
        assertTrue(result is GaitTemplate.Extraction.Success)
        assertEquals(170.0, (result as GaitTemplate.Extraction.Success).template.cadenceSpm.toDouble(), 6.0)
    }

    @Test
    fun `rejects recordings that are too short or have no rhythm`() {
        val short = GaitTemplate.extract(syntheticWalk(110.0, 3.0))
        assertEquals(GaitTemplate.Reason.TOO_SHORT, (short as GaitTemplate.Extraction.Failure).reason)

        val rnd = Random(3)
        val still = (0 until 1500).map { AccelSample(it * 10_000_000L, 0f, 0f, 9.8f + (rnd.nextGaussian() * 0.02).toFloat()) }
        val result = GaitTemplate.extract(still)
        assertTrue(result is GaitTemplate.Extraction.Failure)
    }

    @Test
    fun `encode and decode round trip`() {
        val template = (GaitTemplate.extract(syntheticWalk(110.0, 20.0)) as GaitTemplate.Extraction.Success).template
        val decoded = GaitTemplate.decode(template.encode())
        assertNotNull(decoded)
        assertEquals(template.cadenceSpm, decoded!!.cadenceSpm)
        assertEquals(template.strideCount, decoded.strideCount)
        for (i in 0 until GaitTemplate.SAMPLES) {
            assertEquals(template.z[i], decoded.z[i], 0.001f)
        }
        assertNull(GaitTemplate.decode("garbage"))
        assertNull(GaitTemplate.decode(""))
    }

    @Test
    fun `playback keeps the gravity mean while scaling the dynamic part`() {
        val template = (GaitTemplate.extract(syntheticWalk(110.0, 20.0)) as GaitTemplate.Extraction.Success).template
        val n = 1000
        val normal = (0 until n).map { template.sample(it.toDouble() / n, 1.0)[2] }
        val strong = (0 until n).map { template.sample(it.toDouble() / n, 1.5)[2] }
        assertEquals(normal.average(), strong.average(), 0.01)
        assertTrue(strong.max() - strong.min() > normal.max() - normal.min())
    }

    // ---------------------------------------------------------------- 陀螺仪通道（v2）

    /** 与 [syntheticWalk] 同一时间栅格的陀螺仪数据：绕竖直轴按步频摆动 + 少量噪声 */
    private fun syntheticGyro(samples: List<AccelSample>, cadenceSpm: Double): List<AccelSample> {
        val rnd = Random(11)
        val t0 = samples.first().timestampNanos
        return samples.map { s ->
            val steps = cadenceSpm / 60.0 * (s.timestampNanos - t0) / 1e9
            AccelSample(
                s.timestampNanos,
                (0.8 * kotlin.math.sin(2 * Math.PI * steps)).toFloat() + (rnd.nextGaussian() * 0.02).toFloat(),
                (0.3 * kotlin.math.cos(2 * Math.PI * steps)).toFloat(),
                (0.2 * kotlin.math.sin(Math.PI * steps)).toFloat()
            )
        }
    }

    @Test
    fun `records and round-trips the gyroscope channel`() {
        val accel = syntheticWalk(110.0, 20.0)
        val gyro = syntheticGyro(accel, 110.0)
        val result = GaitTemplate.extract(accel, gyro)
        assertTrue(result is GaitTemplate.Extraction.Success)
        val template = (result as GaitTemplate.Extraction.Success).template
        assertTrue("录到陀螺仪时模板必须带陀螺仪曲线", template.hasGyro)
        // 陀螺仪均值接近 0（零偏），动态分量才是主要信息
        assertTrue(kotlin.math.abs(template.gyro!!.x.average()) < 0.2)

        val decoded = GaitTemplate.decode(template.encode())
        assertNotNull(decoded)
        assertTrue(decoded!!.hasGyro)
        for (i in 0 until GaitTemplate.SAMPLES) {
            assertEquals(template.gyro!!.x[i], decoded.gyro!!.x[i], 0.01f)
        }
    }

    @Test
    fun `without gyro samples the template stays accel-only and stays v1-compatible`() {
        val template = (GaitTemplate.extract(syntheticWalk(110.0, 20.0)) as GaitTemplate.Extraction.Success).template
        assertTrue(!template.hasGyro)
        assertNull(template.sampleGyro(0.25, 1.0))
        // 没有陀螺仪时按 v1 编码：旧版本读得懂，解码端也不用靠"猜"
        val encoded = template.encode()
        assertTrue("expected v1 payload but was ${encoded.substringBefore(';')}", encoded.startsWith("v1;"))
        val decoded = GaitTemplate.decode(encoded)
        assertNotNull(decoded)
        assertTrue(!decoded!!.hasGyro)
    }

    @Test
    fun `gyro curve of all zeros is treated as not recorded`() {
        val template = (GaitTemplate.extract(syntheticWalk(110.0, 20.0)) as GaitTemplate.Extraction.Success).template
        val zeroGyro = GaitCurve(FloatArray(GaitTemplate.SAMPLES), FloatArray(GaitTemplate.SAMPLES), FloatArray(GaitTemplate.SAMPLES))
        val encoded = GaitTemplate(template.accel, zeroGyro, template.cadenceSpm, template.strideCount).encode()
        val decoded = GaitTemplate.decode(encoded)
        assertNotNull(decoded)
        assertTrue("全零的陀螺仪曲线应视为没录到", !decoded!!.hasGyro)
    }

    @Test
    fun `measured cadence from the system step counter wins over the autocorrelation estimate`() {
        val accel = syntheticWalk(110.0, 20.0)
        val result = GaitTemplate.extract(accel, emptyList(), measuredCadenceSpm = 132)
        assertTrue(result is GaitTemplate.Extraction.Success)
        assertEquals(132, (result as GaitTemplate.Extraction.Success).template.cadenceSpm)
        assertEquals(132, result.stats.measuredCadenceSpm)
        // 越界值不接受，回退到自相关估计
        val bogus = GaitTemplate.extract(accel, emptyList(), measuredCadenceSpm = 9000)
        assertEquals(110.0, (bogus as GaitTemplate.Extraction.Success).template.cadenceSpm.toDouble(), 6.0)
    }

    @Test
    fun `extraction reports sampling quality stats`() {
        val accel = syntheticWalk(110.0, 20.0)
        val result = GaitTemplate.extract(accel, syntheticGyro(accel, 110.0))
        val stats = (result as GaitTemplate.Extraction.Success).stats
        assertTrue(stats.durationSec in 19.0..21.0)
        assertTrue("合成数据约 100Hz，实际 ${stats.sampleHz}", stats.sampleHz in 80.0..120.0)
        assertEquals(accel.size, stats.accelSamples)
        assertTrue(stats.rms > 0.0)
    }
}
