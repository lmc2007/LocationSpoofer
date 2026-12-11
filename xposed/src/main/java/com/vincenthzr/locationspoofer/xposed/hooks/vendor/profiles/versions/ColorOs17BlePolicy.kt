package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

/** Package isolation is deliberate: a shared UID is not a whitelist grant to all of its packages. */
internal object ColorOs17BlePolicy {
    fun revision(config: org.json.JSONObject, settings: String): String =
        "${config.optLong("start_timestamp")}:$settings"
    private val excluded = setOf("android", "system", "system_server", "com.android.bluetooth", "com.android.systemui",
        "com.android.phone", "com.android.server.telecom", "com.google.android.gms", "com.qualcomm.location",
        "com.qualcomm.atfwd", "com.android.ons", "com.android.location.fused")
    fun target(uid: Int, pkg: String, global: Boolean, targets: Set<String>, packagesForUid: Set<String>, internal: Boolean): Boolean {
        if (internal || uid < 0 || uid % 100000 < 10000 || pkg.isBlank() || pkg !in packagesForUid) return false
        if (packagesForUid.any { it in excluded || it == "com.vincenthzr.locationspoofer" || it.startsWith("com.vincenthzr.locationspoofer.") }) return false
        return global || pkg in targets
    }
    fun permitted(scanDelivery: Boolean, platformQualification: Boolean, disavowed: Boolean, currentDisavowed: Boolean,
                  cachedExempt: Boolean, currentExempt: Boolean, currentLocation: Boolean): Boolean =
        scanDelivery && platformQualification && ((disavowed && currentDisavowed) || (cachedExempt && currentExempt) || currentLocation)
    fun flushRecipient(batch: Boolean, resultType: Int, scannerId: Int, fullId: Int, truncatedId: Int): Boolean =
        batch && ((resultType == 0 && fullId != -1) || (resultType == 1 && scannerId == truncatedId))
}
