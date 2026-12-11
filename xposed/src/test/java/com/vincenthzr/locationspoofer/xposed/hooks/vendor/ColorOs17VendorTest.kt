package com.vincenthzr.locationspoofer.xposed.hooks.vendor

import com.vincenthzr.locationspoofer.vendor.VendorProfile
import org.junit.Assert.*
import org.junit.Test

class ColorOs17VendorTest {
    private fun profile(sdk: Int = 37, version: String = "V17.0.0") =
        VendorProfile("OnePlus", "OnePlus", "PKR110", "OP60EBL1", sdk, "17",
            mapOf("ro.build.version.oplusrom" to version))

    @Test fun `confirmed ColorOS17 uses its version adapter`() {
        assertEquals("coloros17", VendorRegistry.select(profile(), null).id)
        assertEquals("coloros17", VendorRegistry.select(profile(), "coloros").id)
        assertEquals("aosp", VendorRegistry.select(profile(), "aosp").id)
    }

    @Test fun `unconfirmed ROM and API combinations retain generic fallback`() {
        for (p in listOf(profile(36), profile(38), profile(version = "V16.0.0"),
            profile(version = "V18.0.0"), profile(version = ""))) {
            assertEquals("coloros", VendorRegistry.select(p, null).id)
        }
    }

    @Test fun `ColorOS16 remains on the existing version path`() {
        assertEquals("coloros16", VendorRegistry.select(profile(36, "V16.0.0"), null).id)
    }
    @Test fun `raw version override cannot bypass ROM and API matching`() {
        assertEquals("coloros", VendorRegistry.select(profile(36), "coloros17").id)
        assertEquals("coloros", VendorRegistry.select(profile(38), "coloros17").id)
        assertEquals("coloros16", VendorRegistry.select(profile(36, "V16.0.0"), "coloros17").id)
    }

    @Test fun `version adapter owns location and BLE delivery`() {
        val adapter = VendorRegistry.select(profile(), null)
        assertTrue(adapter.usesFrameworkLocationDelivery)
        assertTrue(adapter.usesFrameworkBleDelivery)
        assertTrue(adapter.usesFrameworkGnssDelivery)
        assertTrue(adapter.requiresVirtualLocationOptIn)
        assertEquals(listOf("com.android.bluetooth.le_scan.ScanController"),
            adapter.classCandidates(SystemComponent.BLUETOOTH_SCAN_SERVICE))
    }
}
