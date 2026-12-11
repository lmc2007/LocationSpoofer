package com.vincenthzr.locationspoofer.xposed.hooks

import org.json.JSONObject

/** Configured scan entries, with the connected network first. */
internal fun wifiScanEntries(wifi: JSONObject): List<JSONObject> = buildList {
    if (wifi.optBoolean("isConnected")) wifi.optJSONObject("connectedWifi")?.let(::add)
    wifi.optJSONArray("nearbyWifi")?.let { nearby ->
        for (i in 0 until nearby.length()) nearby.optJSONObject(i)?.let(::add)
    }
}.distinctBy { it.optString("bssid").trim().uppercase(java.util.Locale.ROOT) }
