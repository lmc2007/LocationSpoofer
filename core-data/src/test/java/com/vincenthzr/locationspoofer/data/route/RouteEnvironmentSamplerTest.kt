package com.vincenthzr.locationspoofer.data.route

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteEnvironmentSamplerTest {

    private val emptyWifi = "{\"isConnected\":false,\"connectedWifi\":null,\"nearbyWifi\":[]}"
    private val someWifi = "{\"isConnected\":true,\"connectedWifi\":{\"bssid\":\"aa:bb:cc:dd:ee:ff\"},\"nearbyWifi\":[]}"
    private val someNearbyWifi = "{\"isConnected\":false,\"connectedWifi\":null,\"nearbyWifi\":[{\"bssid\":\"11:22:33:44:55:66\"}]}"
    private val emptyArray = "[]"
    private val someCells = "[{\"type\":\"LTE\",\"cid\":123456}]"
    private val someBluetooth = "[{\"address\":\"F1:2E:3D:4C:5B:6A\",\"rssi\":-70}]"

    private fun sample(
        lat: Double,
        lng: Double,
        wifi: String = someWifi,
        cell: String = emptyArray,
        bluetooth: String = emptyArray
    ) = EnvironmentSample(lat, lng, wifi, cell, bluetooth, timestamp = 1L)

    /** 纬度方向移动：1 度 ≈ 111_320 米，用小的增量构造可预期的米数 */
    private fun latOffset(meters: Double) = meters / 111_320.0

    @Test
    fun `first sample with fingerprint is always kept`() {
        val sampler = RouteEnvironmentSampler()
        assertTrue(sampler.add(sample(39.9, 116.4)))
        assertEquals(1, sampler.size)
    }

    @Test
    fun `stations closer than the minimum spacing are skipped`() {
        val sampler = RouteEnvironmentSampler(minSpacingM = 12.0)
        assertTrue(sampler.add(sample(39.9, 116.4)))
        // 8 米：站在原地的重复扫描，不该再存一处
        assertFalse(sampler.add(sample(39.9 + latOffset(8.0), 116.4)))
        assertEquals(1, sampler.size)
    }

    @Test
    fun `stations farther than the minimum spacing are kept`() {
        val sampler = RouteEnvironmentSampler(minSpacingM = 12.0)
        assertTrue(sampler.add(sample(39.9, 116.4)))
        assertTrue(sampler.add(sample(39.9 + latOffset(20.0), 116.4)))
        assertEquals(2, sampler.size)
    }

    @Test
    fun `samples without any fingerprint are dropped`() {
        val sampler = RouteEnvironmentSampler()
        // 三路全空：飞行模式 / 权限缺失 / 被系统限流。存下去会在"最近 3 个"里挤掉真数据
        assertFalse(sampler.add(sample(39.9, 116.4, wifi = emptyWifi, cell = emptyArray, bluetooth = emptyArray)))
        assertEquals(0, sampler.size)
        assertTrue(sampler.samples.isEmpty())
    }

    @Test
    fun `any single channel is enough to count as a fingerprint`() {
        val nearby = RouteEnvironmentSampler()
        assertTrue(nearby.add(sample(39.9, 116.4, wifi = someNearbyWifi)))

        val connected = RouteEnvironmentSampler()
        assertTrue(connected.add(sample(39.9, 116.4, wifi = someWifi)))

        val cells = RouteEnvironmentSampler()
        assertTrue(cells.add(sample(39.9, 116.4, wifi = emptyWifi, cell = someCells)))

        val bluetooth = RouteEnvironmentSampler()
        assertTrue(bluetooth.add(sample(39.9, 116.4, wifi = emptyWifi, bluetooth = someBluetooth)))
    }

    @Test
    fun `broker key nearbyWifi is what makes wifi count as data`() {
        // 只有 isConnected=true、周边列表为空 —— 不足以当指纹（不提供可用于模拟的热点）
        val sampler = RouteEnvironmentSampler()
        assertFalse(sampler.add(sample(39.9, 116.4, wifi = "{\"isConnected\":true,\"nearbyWifi\":[]}")))
    }

    @Test
    fun `blank or malformed json is treated as no data`() {
        val sampler = RouteEnvironmentSampler()
        assertFalse(sampler.add(sample(39.9, 116.4, wifi = "", cell = "", bluetooth = "")))
        assertFalse(sampler.add(sample(39.9, 116.4, wifi = "not-json", cell = "", bluetooth = "")))
        assertEquals(0, sampler.size)
    }

    @Test
    fun `sample count is capped and truncation is reported`() {
        val sampler = RouteEnvironmentSampler(minSpacingM = 1.0, maxSamples = 3)
        repeat(5) { index ->
            sampler.add(sample(39.9 + latOffset(index * 5.0), 116.4))
        }
        assertEquals(3, sampler.size)
        assertTrue(sampler.truncated)
    }

    @Test
    fun `invalid coordinates are refused`() {
        val sampler = RouteEnvironmentSampler()
        assertFalse(sampler.add(sample(Double.NaN, 116.4)))
        assertFalse(sampler.add(sample(39.9, Double.POSITIVE_INFINITY)))
        assertFalse(sampler.add(sample(0.0, 0.0)))
        assertEquals(0, sampler.size)
    }

    @Test
    fun `clear resets samples and the truncation flag`() {
        val sampler = RouteEnvironmentSampler(minSpacingM = 1.0, maxSamples = 1)
        sampler.add(sample(39.9, 116.4))
        sampler.add(sample(39.9 + latOffset(5.0), 116.4))
        assertTrue(sampler.truncated)

        sampler.clear()
        assertEquals(0, sampler.size)
        assertFalse(sampler.truncated)
    }

    @Test
    fun `snapshot is a copy so callers cannot mutate internal state`() {
        val sampler = RouteEnvironmentSampler()
        sampler.add(sample(39.9, 116.4))
        val snapshot = sampler.snapshot()
        assertEquals(1, snapshot.size)
        assertTrue(abs(snapshot.first().lat - 39.9) < 1e-9)
    }
}
