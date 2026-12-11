package com.vincenthzr.locationspoofer.xposed.hooks

import com.vincenthzr.locationspoofer.vendor.RomRules
import com.vincenthzr.locationspoofer.vendor.VendorProfile

/** OS gate only. Native installation must additionally resolve every required ABI. */
internal object SystemSensorCompatibility {
    fun supports(profile: VendorProfile, abis: Array<String>): Boolean =
        abis.contains("arm64-v8a") && (RomRules.isColorOs16(profile) || RomRules.isColorOs17(profile))
}
