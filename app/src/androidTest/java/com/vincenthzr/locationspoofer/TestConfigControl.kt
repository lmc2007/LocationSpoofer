package com.vincenthzr.locationspoofer

import android.app.Instrumentation
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import com.vincenthzr.locationspoofer.utils.FrameworkConfigChannel
import com.vincenthzr.locationspoofer.utils.XposedModuleStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Debug instrumentation only. Exercises the real remote-preference channel with probe targets. */
internal fun Instrumentation.controlTestConfig(args: Bundle): Bundle = Bundle().apply {
    try {
        check(BuildConfig.DEBUG && targetContext.packageName.endsWith(".coloros17")) {
            "Test configuration is restricted to the separate ColorOS17 debug package"
        }
        val service = runBlocking {
            repeat(150) {
                XposedModuleStatus.mService?.let { return@runBlocking it }
                delay(100)
            }
            error("Framework service did not connect")
        }
        val prefs = service.getRemotePreferences(FrameworkConfigChannel.GROUP)
        fun currentPayload(): String? {
            val raw = prefs.getString(FrameworkConfigChannel.SNAPSHOT_KEY, null) ?: return null
            val envelope = JSONObject(raw)
            check(envelope.getInt("version") == FrameworkConfigChannel.VERSION)
            val name = envelope.optString("file")
            return if (name.isEmpty()) envelope.getString("payload") else {
                check(FrameworkConfigChannel.isConfigFile(name))
                ParcelFileDescriptor.AutoCloseInputStream(service.openRemoteFile(name))
                    .bufferedReader().use { it.readText() }
            }
        }
        val backup = AtomicFile(File(targetContext.filesDir, "probe-original-config.json"))
        fun publish(payload: String) {
            check(payload.toByteArray().size <= FrameworkConfigChannel.INLINE_LIMIT_BYTES)
            val now = System.currentTimeMillis()
            val envelope = JSONObject().put("version", FrameworkConfigChannel.VERSION)
                .put("id", UUID.randomUUID().toString()).put("published_at", now).put("payload", payload)
            check(prefs.edit().putString(FrameworkConfigChannel.SNAPSHOT_KEY, envelope.toString()).commit())
            putLong("published_at", now)
        }
        when (args.getString("action", "status")) {
            "publish" -> {
                val name = args.getString("file", "probe-config.json")!!
                check(name.matches(Regex("[a-zA-Z0-9_-]+\\.json")))
                val payload = JSONObject(File(targetContext.filesDir, name).readText())
                check(!payload.optBoolean("system_hook_global_mode", false))
                val targets = payload.getJSONArray("system_hook_packages")
                check(targets.length() > 0)
                for (i in 0 until targets.length()) check(targets.getString(i) in setOf(
                    "com.vincenthzr.locationprobe", "com.vincenthzr.locationprobe.control"))
                if (!backup.baseFile.exists()) {
                    val saved = JSONObject().put("payload", currentPayload() ?: JSONObject.NULL).toString()
                    val stream = backup.startWrite()
                    try { stream.write(saved.toByteArray()); backup.finishWrite(stream) }
                    catch (t: Throwable) { backup.failWrite(stream); throw t }
                }
                publish(payload.toString())
            }
            "stop" -> publish(JSONObject(currentPayload() ?: "{}")
                .put("active", false).put("native_sensor_enabled", false).toString())
            "restore" -> {
                check(backup.baseFile.exists()) { "No saved test configuration" }
                val saved = JSONObject(backup.openRead().bufferedReader().use { it.readText() })
                publish(if (saved.isNull("payload")) "{\"active\":false,\"native_sensor_enabled\":false}"
                    else saved.getString("payload"))
                backup.delete()
            }
            "status" -> Unit
            else -> error("Unknown test configuration action")
        }
        val current = currentPayload()?.let(::JSONObject)
        putBoolean("active", current?.optBoolean("active", false) == true)
        putBoolean("native_sensor_enabled", current?.optBoolean("native_sensor_enabled", false) == true)
        putString("result", "PASS")
    } catch (error: Throwable) {
        putString("result", "FAIL: ${error.stackTraceToString()}")
    }
}
