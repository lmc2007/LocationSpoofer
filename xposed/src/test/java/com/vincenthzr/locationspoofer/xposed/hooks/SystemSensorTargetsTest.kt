package com.vincenthzr.locationspoofer.xposed.hooks

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SystemSensorTargetsTest {
    @Test fun `selected installed UID is ready before its first sensor connection`() {
        val targets = SystemSensorTargets(
            installedPackages = { mapOf(10585 to setOf("probe"), 10586 to setOf("control")) },
            selected = { _, _, packages -> packages?.contains("probe") == true },
            now = { 0L }
        )
        assertArrayEquals(intArrayOf(10585), targets.resolve(JSONObject("{active:true}"), intArrayOf()))
    }

    @Test fun `separate users and shared UID exemption are retained`() {
        val targets = SystemSensorTargets(
            installedPackages = { mapOf(10585 to setOf("probe"), 1_010_585 to setOf("probe"),
                1_010_586 to setOf("probe", "exempt")) },
            selected = { _, _, packages -> packages?.contains("probe") == true && "exempt" !in packages },
            now = { 0L }
        )
        assertEquals(setOf(10585, 1_010_585),
            targets.resolve(JSONObject("{active:true}"), intArrayOf()).toSet())
    }

    @Test fun `target removal and stop invalidate a cached inventory immediately`() {
        var reads = 0
        val targets = SystemSensorTargets(
            installedPackages = { reads++; mapOf(10585 to setOf("probe"), 10586 to setOf("control")) },
            selected = { config, _, packages -> packages?.contains(config.optString("selected")) == true },
            now = { 0L }
        )
        val probe = JSONObject("{active:true,selected:probe,system_hook_packages:[probe]}")
        assertEquals(setOf(10585), targets.resolve(probe, intArrayOf()).toSet())
        assertEquals(setOf(10585), targets.resolve(probe, intArrayOf()).toSet())
        assertEquals(1, reads)
        val control = JSONObject("{active:true,selected:control,system_hook_packages:[control]}")
        assertEquals(setOf(10586), targets.resolve(control, intArrayOf()).toSet())
        assertEquals(2, reads)
        assertTrue(targets.resolve(JSONObject("{active:false}"), intArrayOf(10585)).isEmpty())
        assertEquals(2, reads)
    }

    @Test fun `global mode changes refresh selection and include all matching installed UIDs`() {
        val targets = SystemSensorTargets(
            installedPackages = { mapOf(10585 to setOf("probe"), 10586 to setOf("control"), 1000 to setOf("system")) },
            selected = { config, uid, packages -> uid > 10000 &&
                (config.optBoolean("system_hook_global_mode") || packages?.contains("probe") == true) },
            now = { 0L }
        )
        assertEquals(setOf(10585), targets.resolve(JSONObject("{active:true}"), intArrayOf()).toSet())
        assertEquals(setOf(10585, 10586), targets.resolve(
            JSONObject("{active:true,system_hook_global_mode:true}"), intArrayOf()).toSet())
    }

    @Test fun `inventory refresh detects installation removal and validates newly observed UIDs`() {
        var elapsed = 0L
        var installed = mapOf(10585 to setOf("probe"))
        val targets = SystemSensorTargets(
            installedPackages = { installed },
            selected = { _, uid, packages -> packages?.contains("probe") ?: (uid == 10587) },
            now = { elapsed }
        )
        val config = JSONObject("{active:true}")
        assertEquals(setOf(10585), targets.resolve(config, intArrayOf()).toSet())
        assertEquals(setOf(10585, 10587), targets.resolve(config, intArrayOf(10586, 10587)).toSet())
        installed = mapOf(10588 to setOf("probe"))
        elapsed = 500L
        assertEquals(setOf(10588), targets.resolve(config, intArrayOf()).toSet())
    }

    @Test fun `a failed refresh clears old targets and can recover`() {
        var elapsed = 0L
        var failing = false
        val targets = SystemSensorTargets(
            installedPackages = { check(!failing); mapOf(10585 to setOf("probe")) },
            selected = { _, _, _ -> true },
            now = { elapsed }
        )
        val config = JSONObject("{active:true}")
        assertEquals(setOf(10585), targets.resolve(config, intArrayOf()).toSet())
        elapsed = 500L
        failing = true
        assertThrows(IllegalStateException::class.java) { targets.resolve(config, intArrayOf()) }
        assertTrue(targets.resolve(JSONObject("{active:false}"), intArrayOf()).isEmpty())
        failing = false
        assertEquals(setOf(10585), targets.resolve(config, intArrayOf()).toSet())
    }

    @Test fun `proactive inventory cannot select system appids or module variants`() {
        val targets = SystemSensorTargets(
            installedPackages = { mapOf(1_001_000 to setOf("system"), 10588 to setOf("com.vincenthzr.locationspoofer.coloros17"),
                10589 to setOf("probe", "com.vincenthzr.locationspoofer.dev"), 10585 to setOf("probe")) },
            selected = { _, _, _ -> true },
            now = { 0L }
        )
        assertEquals(setOf(10585), targets.resolve(JSONObject("{active:true}"), intArrayOf()).toSet())
    }
}
