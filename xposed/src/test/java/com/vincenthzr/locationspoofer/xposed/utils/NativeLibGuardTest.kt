package com.vincenthzr.locationspoofer.xposed.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 钉住"要不要放弃加载原生库"这条判据。
 *
 * 判错的代价不对称：把"已经有重复映射"判成"没有"，会让第二份 ShadowHook 把 system_server
 * 直接栈溢出崩掉（tombstone 实证）；把"没有"判成"有"，只是原生步频要等进程重启才恢复。
 * 所以三个线索任一成立都必须保守地放弃。
 */
class NativeLibGuardTest {

    @Test
    fun `suppressed when the framework says this is a hot reloaded generation`() {
        assertTrue(
            NativeLibGuard.isNativeSuppressed(
                hotReloaded = true,
                duplicateModuleMapping = false,
                shadowhookMappedByName = false
            )
        )
    }

    @Test
    fun `suppressed when the module APK is mapped from two different paths`() {
        assertTrue(
            NativeLibGuard.isNativeSuppressed(
                hotReloaded = false,
                duplicateModuleMapping = true,
                shadowhookMappedByName = false
            )
        )
    }

    @Test
    fun `suppressed when the library name is already mapped (extracted libs)`() {
        assertTrue(
            NativeLibGuard.isNativeSuppressed(
                hotReloaded = false,
                duplicateModuleMapping = false,
                shadowhookMappedByName = true
            )
        )
    }

    @Test
    fun `a clean cold start keeps the native channel`() {
        assertFalse(
            NativeLibGuard.isNativeSuppressed(
                hotReloaded = false,
                duplicateModuleMapping = false,
                shadowhookMappedByName = false
            )
        )
    }

    @Test
    fun `scanning is safe when proc is unavailable`() {
        // 单测跑在 Windows / 无 proc 的环境上：不能抛异常，只能得出"没重复"
        assertFalse(NativeLibGuard.isMapped("libdefinitely-not-loaded-locationspoofer-test.so"))
        assertFalse(NativeLibGuard.isMapped(NativeLibGuard.SHADOWHOOK))
        assertFalse(NativeLibGuard.hasDuplicateModuleMapping())
        assertFalse(NativeLibGuard.nativeSuppressed())
    }
}
