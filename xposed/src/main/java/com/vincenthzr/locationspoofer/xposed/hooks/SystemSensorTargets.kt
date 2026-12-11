package com.vincenthzr.locationspoofer.xposed.hooks

import android.content.Context
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import org.json.JSONObject

/** Resolves package policy on the Kotlin worker, outside SensorService's locks. */
internal class SystemSensorTargets(
    private val installedPackages: () -> Map<Int, Set<String>> = ::installedSensorPackages,
    private val selected: (JSONObject, Int, Set<String>?) -> Boolean = { config, uid, packages ->
        val names = packages ?: SystemHookUtils.resolveCallingPackages(null, uid)
        names.none { it == "com.vincenthzr.locationspoofer" || it.startsWith("com.vincenthzr.locationspoofer.") } &&
            SystemHookUtils.isTargetCaller(null, null, config, uid, names, logMatches = false)
    },
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    companion object {
        val shared = SystemSensorTargets()
    }

    private var refreshedAt = Long.MIN_VALUE
    private var policy: String? = null
    private var known = emptySet<Int>()
    private var allowed = emptySet<Int>()

    @Synchronized
    fun resolve(config: JSONObject, observed: IntArray): IntArray {
        if (!config.optBoolean("active", false)) {
            policy = null
            allowed = emptySet()
            known = emptySet()
            return IntArray(0)
        }
        val key = "${config.optBoolean("system_hook_global_mode")}|${config.optJSONArray("system_hook_packages")}"
        val elapsed = now()
        if (policy != key || elapsed - refreshedAt >= 500L) {
            // Clear first so a failed package query cannot retain the previous policy.
            policy = null
            allowed = emptySet()
            known = emptySet()
            val packages = installedPackages()
            val next = packages.filter { (uid, names) ->
                uid % 100000 in 10000..89999 &&
                    names.none { it == "com.vincenthzr.locationspoofer" || it.startsWith("com.vincenthzr.locationspoofer.") } &&
                    selected(config, uid, names)
            }.keys
            known = packages.keys.toSet()
            allowed = next.toSet()
            refreshedAt = elapsed
            policy = key
        }
        // Include newly observed UIDs using the same package policy until the next inventory refresh.
        val discovered = observed.filter { uid ->
            uid % 100000 in 10000..89999 && uid !in known && selected(config, uid, null)
        }
        return (allowed + discovered).toIntArray()
    }
}

private fun installedSensorPackages(): Map<Int, Set<String>> {
    val context = checkNotNull(SystemHookUtils.getSystemContext())
    val manager = checkNotNull(context.getSystemService(UserManager::class.java))
    val users = UserManager::class.java.getMethod("getUserHandles", Boolean::class.javaPrimitiveType)
        .invoke(manager, true) as List<*>
    val createContext = Context::class.java.getMethod("createContextAsUser", UserHandle::class.java,
        Int::class.javaPrimitiveType)
    val packages = linkedMapOf<Int, MutableSet<String>>()
    for (user in users) {
        val userContext = createContext.invoke(context, user, 0) as Context
        @Suppress("DEPRECATION")
        val applications = userContext.packageManager.getInstalledApplications(0)
        for (app in applications) packages.getOrPut(app.uid) { linkedSetOf() }.add(app.packageName)
    }
    return packages
}
