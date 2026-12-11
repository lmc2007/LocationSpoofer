package com.vincenthzr.locationspoofer.xposed.hooks.vendor.profiles.versions

import org.junit.Assert.*
import org.junit.Test

class ColorOs17BlePolicyTest {
    private fun policy() = ble17Class("ColorOs17BlePolicy").getField("INSTANCE").get(null)
    private fun target(uid:Int=10123, pkg:String="target", global:Boolean=false, internal:Boolean=false, owned:Set<String> = setOf("target","other")) =
        ble17Call(policy(),"target",uid,pkg,global,setOf("target"),owned,internal) as Boolean
    @Test fun `shared uid does not turn an unselected package into a target`() {
        assertTrue(target()); assertFalse(target(pkg="other")); assertFalse(target(pkg="spoofed",global=true))
    }
    @Test fun `multiuser system appid internal and module builds are excluded`() {
        assertFalse(target(uid=1_001_002,global=true)); assertTrue(target(uid=1_010_123,global=true))
        assertFalse(target(global=true,internal=true))
        assertFalse(target(pkg="com.vincenthzr.locationspoofer.dev",global=true,owned=setOf("com.vincenthzr.locationspoofer.dev")))
        assertFalse(target(pkg="com.android.bluetooth",global=true,owned=setOf("com.android.bluetooth")))
    }
    private fun permit(scan:Boolean=true, platform:Boolean=true, disavowed:Boolean=false, currentDisavowed:Boolean=false, cachedExempt:Boolean=false, currentExempt:Boolean=false, location:Boolean=true) =
        ble17Call(policy(),"permitted",scan,platform,disavowed,currentDisavowed,cachedExempt,currentExempt,location) as Boolean
    @Test fun `location exemption never bypasses data delivery permission`() {
        assertFalse(permit(scan=false,disavowed=true,currentDisavowed=true))
        assertFalse(permit(platform=false)); assertFalse(permit(location=false))
    }
    @Test fun `cached exemptions cannot authorize after revocation`() {
        assertFalse(permit(disavowed=true,currentDisavowed=false,location=false))
        assertFalse(permit(cachedExempt=true,currentExempt=false,location=false))
        assertTrue(permit(disavowed=true,currentDisavowed=true,location=false))
        assertTrue(permit(cachedExempt=true,currentExempt=true,location=false))
    }
}
