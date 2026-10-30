package com.vincenthzr.locationspoofer.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HookStatusReportTest {

    private val sample = """
        {"format":1,"process":"SYSTEM_SERVER","updated_at":1000,
         "vendor":{"id":"hyperos","family":"HYPEROS_MIUI","manual":false},
         "system":"HyperOS 4.0 · Android 17","model":"2509FPN0BC",
         "components":[
           {"name":"WIFI_SERVICE","found":true,"searched":true,"class":"com.android.server.wifi.WifiServiceImpl",
            "source":"thread:WifiHandlerThread","methods":{"getScanResults":1,"getConnectionInfo":1}},
           {"name":"CONNECTIVITY_SERVICE","found":true,"searched":true,"class":"com.android.server.ConnectivityService",
            "source":"classLoader","methods":{"getNetworkCapabilities":1,"getActiveNetworkInfo":0}},
           {"name":"APPOPS_SERVICE","found":true,"searched":true,"class":"x.AppOps","source":"classLoader","methods":{"checkOperation":0}},
           {"name":"TELEPHONY_REGISTRY","found":false,"searched":true},
           {"name":"LOCATION_PROVIDER_MANAGER","found":false,"searched":false}
         ],
         "errors":["hookSystemWifiService: NullPointerException: boom"]}
    """.trimIndent()

    @Test
    fun `parses a report and classifies each component`() {
        val report = HookStatusReport.parse(sample)!!
        assertEquals("SYSTEM_SERVER", report.process)
        assertEquals("hyperos", report.vendorId)
        val states = report.components.associate { it.name to it.state }
        assertEquals(HookStatusReport.State.HOOKED, states["WIFI_SERVICE"])
        assertEquals(HookStatusReport.State.HOOKED, states["CONNECTIVITY_SERVICE"]) // 个别备用方法名 ×0 不影响
        assertEquals(HookStatusReport.State.NO_METHODS, states["APPOPS_SERVICE"])
        assertEquals(HookStatusReport.State.NOT_FOUND, states["TELEPHONY_REGISTRY"])
        assertEquals(HookStatusReport.State.PENDING, states["LOCATION_PROVIDER_MANAGER"])
        assertEquals(2, report.hookedCount)
        assertEquals(1, report.errors.size)
        assertTrue(report.isStale(bootTimeMs = 2000))
    }

    @Test
    fun `root command failures are not reports`() {
        assertNull(HookStatusReport.parse("ERROR"))
        assertNull(HookStatusReport.parse("SUCCESS"))
        assertNull(HookStatusReport.parse(""))
    }

    @Test
    fun `parses the session block used by the startup probe`() {
        val withSession = """
            {"process":"SYSTEM_SERVER","updated_at":5000,
             "session":{"active":true,"start_timestamp":1791885377605,"mode":"ROUTE",
                        "lat":39.9087,"lng":116.3975},
             "components":[],"errors":[]}
        """.trimIndent()
        val session = HookStatusReport.parse(withSession)!!.session!!
        assertTrue(session.active)
        assertEquals(1791885377605L, session.startTimestamp)
        assertEquals("ROUTE", session.mode)
        assertEquals(39.9087, session.lat, 1e-6)
        assertEquals(116.3975, session.lng, 1e-6)
    }

    @Test
    fun `reports without a session block parse as null`() {
        // 旧版报告：启动自检必须能容忍（按"没在跑"处理），不能崩
        assertNull(HookStatusReport.parse(sample)!!.session)
    }

    @Test
    fun `a report written before this boot counts as nothing running`() {
        val report = HookStatusReport.parse(sample)!!
        val bootTime = 10_000L
        assertTrue(report.isStale(bootTime))
        assertEquals(false, report.session?.active ?: false)
    }
}
