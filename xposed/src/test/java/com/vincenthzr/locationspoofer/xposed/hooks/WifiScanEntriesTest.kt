package com.vincenthzr.locationspoofer.xposed.hooks

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WifiScanEntriesTest {
    @Test fun `connected and nearby copies of the same BSSID appear once`() {
        val config = JSONObject("""{"isConnected":true,
            "connectedWifi":{"ssid":"connected","bssid":"02:AA:00:00:00:01","level":-50},
            "nearbyWifi":[{"ssid":"nearby","bssid":"02:aa:00:00:00:01"},
                          {"ssid":"other","bssid":"02:aa:00:00:00:02"}]}""")
        val entries = wifiScanEntries(config)
        assertEquals(2, entries.size)
        assertEquals("connected", entries.first().getString("ssid"))
        assertEquals(-50, entries.first().getInt("level"))
    }
    @Test fun `disconnected network is not added as a scan entry`() {
        assertTrue(wifiScanEntries(JSONObject("""{"isConnected":false,"connectedWifi":{"bssid":"AA"}}""")).isEmpty())
    }
}
