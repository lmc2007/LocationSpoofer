package com.vincenthzr.locationspoofer.xposed.utils

import com.vincenthzr.locationspoofer.xposed.LocationHooker
import java.io.File

/**
 * 判断"当前进程里是不是已经有另一份模块原生库映射着了"，用于避免 **热重载** 时出现两个 ShadowHook 实例。
 *
 * ## 真机 tombstone 实证（PKR110 / Android 16 / ColorOS 16）
 *
 * LSPosed 热重载（模块 APK 更新、切换模块开关）会在同一个进程里创建新一代 classloader，
 * 它的 native 库搜索路径指向**新的 APK 目录**（`/data/app/~~新哈希==/`）。旧一代的库仍映射在进程里，
 * 新一代再 `System.loadLibrary("shadowhook")` 就会从新路径**再映射一份**。
 *
 * 两份 ShadowHook 都会去代理 linker 的 ELF 构造调用，两个代理互相跳转 → 无限递归：
 *
 * ```
 * signal 11 (SIGSEGV), code 2 (SEGV_ACCERR
 * Cause: stack pointer is not in a rw map; likely due to stack overflow.
 * 512 total frames, tid name: LocationSpoofer
 * #07..#500 libshadowhook.so (shadowhook_proxy_android_linker_soinfo_call_constructors)
 * 栈底：SystemStepHooker.initialize → SystemStepNative_install → shadowhook_init+52
 * ```
 *
 * 今日 22:38 / 22:50 / 23:05 / 23:23 / 23:29 五次 system_server 重启全部紧跟模块 APK 更新。
 *
 * ## 判定方式
 *
 * 模块的 `extractNativeLibs=false`，原生库是**未压缩内嵌在 APK 里**被 linker 直接映射的，
 * 因此 `/proc/self/maps` 里出现的是 **APK 的路径**而不是 `libshadowhook.so`（这一点踩过一次坑：
 * 按库名匹配永远匹配不到，等于没有保护）。
 * 所以这里改为数"本模块 APK 有几个不同路径被映射了"：≥2 就说明新老两代各映射了一份，必须放弃原生通道。
 *
 * ## 处理策略
 *
 * 一旦判定为重复，就不再加载原生库（也就不会产生第二个 ShadowHook）：旧一代的 hook 还挂在进程里，
 * 其自身的 deadline 到期后就会原样放行事件；等进程重启（system_server / 设备重启）后原生通道自动恢复。
 * 用"更新模块后需要重启才能重新启用原生步频"换"不把系统打崩"，这个取舍是必须的。
 */
internal object NativeLibGuard {

    /** 上一次见过的名称匹配（`extractNativeLibs=true` 的安装形态下库会被解压出来，按名匹配仍然有效） */
    const val SHADOWHOOK = "libshadowhook.so"

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** 热重载标记：由 [LocationHooker.onHotReloaded] 置位（框架的 saved-instance-state 通道） */
    @Volatile private var hotReloaded = false

    fun markHotReloaded() {
        hotReloaded = true
    }

    /**
     * 本进程是否应当**放弃**加载原生传感器库。
     *
     * 三个独立判据，任一成立即放弃：
     * 1. 热重载标记（框架明确告诉我们这是新一代）；
     * 2. 模块 APK 在本进程被映射了两个不同路径（新老两代各一份）—— 不依赖框架回调，兜底用；
     * 3. 按库名匹配到 `libshadowhook.so` —— 只对 `extractNativeLibs=true`（库被解压出来）的
     *    安装形态有效，本项目的安装形态（库内嵌在 APK 里）走判据 2。
     */
    fun nativeSuppressed(): Boolean = isNativeSuppressed(
        hotReloaded = hotReloaded,
        duplicateModuleMapping = hasDuplicateModuleMapping(),
        shadowhookMappedByName = isMapped(SHADOWHOOK)
    )

    /**
     * 纯函数版判据（便于单测穷举组合）。
     *
     * 判错的代价不对称：把"重复"判成"不重复"会让 system_server 栈溢出崩掉；
     * 把"不重复"判成"重复"只是原生通道要等进程重启。所以任何一条线索成立就保守地放弃。
     */
    internal fun isNativeSuppressed(
        hotReloaded: Boolean,
        duplicateModuleMapping: Boolean,
        shadowhookMappedByName: Boolean
    ): Boolean = hotReloaded || duplicateModuleMapping || shadowhookMappedByName

    /**
     * 模块 APK 是不是被映射了不止一份。
     *
     * 用本模块类所在 APK 推导出"包目录名"（`com.vincenthzr.locationspoofer` / `…​.dev`），
     * 再统计 maps 里含该目录名的 APK 路径有几个不同取值。
     */
    fun hasDuplicateModuleMapping(): Boolean = scanModuleApkPaths().size > 1

    private fun scanModuleApkPaths(): Set<String> {
        val key = moduleDirKey() ?: return emptySet()
        return try {
            File("/proc/self/maps").useLines { lines ->
                lines.mapNotNull { line ->
                    val path = line.substringAfterLast(' ').trim().removeSuffix(" (deleted)")
                    path.takeIf { it.endsWith(".apk") && it.contains(key) }
                }.toSet()
            }
        } catch (_: Throwable) {
            emptySet()
        }
    }

    /**
     * 本模块所在的包目录名，例如 `com.vincenthzr.locationspoofer.dev`。
     *
     * 形如 `/data/app/~~X==/com.vincenthzr.locationspoofer.dev-Y==/base.apk` → 取倒数第二段再去掉 `-Y==`。
     */
    private fun moduleDirKey(): String? = try {
        LocationHooker::class.java.protectionDomain?.codeSource?.location?.path
            ?.substringBeforeLast('/')
            ?.substringAfterLast('/')
            ?.substringBefore('-')
            ?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
        null
    }

    /** 按库名判断是否已映射（兜底判据，见 [SHADOWHOOK] 注释） */
    fun isMapped(libFileName: String): Boolean = cache.getOrPut(libFileName) { scanByName(libFileName) }

    private fun scanByName(libFileName: String): Boolean = try {
        File("/proc/self/maps").useLines { lines -> lines.any { it.contains(libFileName) } }
    } catch (_: Throwable) {
        false
    }
}
