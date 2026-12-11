package com.vincenthzr.locationspoofer.xposed.hooks

import com.vincenthzr.locationspoofer.vendor.VendorProfile
import org.junit.Assert.*
import org.junit.Test

class SystemSensorCompatibilityTest {
    private fun profile(sdk: Int, rom: String) = VendorProfile(
        "OnePlus", "OnePlus", "PKR110", "OP60EBL1", sdk, sdk.toString(),
        mapOf("ro.build.version.oplusrom" to rom))

    @Test fun `confirmed ColorOS17 arm64 can try the native ABI resolver`() {
        assertTrue(SystemSensorCompatibility.supports(profile(37, "V17.0.0"), arrayOf("arm64-v8a")))
    }

    @Test fun `ColorOS16 remains supported`() {
        assertTrue(SystemSensorCompatibility.supports(profile(36, "V16.0.0"), arrayOf("arm64-v8a")))
    }

    @Test fun `unknown ROM API and architecture combinations cannot load native hooks`() {
        for (p in listOf(profile(36, "V17.0.0"), profile(37, "V16.0.0"),
            profile(38, "V17.0.0"), profile(37, "V18.0.0"), profile(37, ""))) {
            assertFalse(p.toString(), SystemSensorCompatibility.supports(p, arrayOf("arm64-v8a")))
        }
        assertFalse(SystemSensorCompatibility.supports(profile(37, "V17.0.0"), arrayOf("armeabi-v7a")))
        assertFalse(SystemSensorCompatibility.supports(profile(37, "V17.0.0"), emptyArray()))
    }
}
