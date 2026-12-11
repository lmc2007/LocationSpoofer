package com.vincenthzr.locationspoofer.xposed.hooks

import android.os.Build
import com.vincenthzr.locationspoofer.vendor.VendorProfile
import com.vincenthzr.locationspoofer.xposed.LocationHooker
import com.vincenthzr.locationspoofer.xposed.diagnostics.HookStatus
import com.vincenthzr.locationspoofer.xposed.utils.NativeLibGuard
import com.vincenthzr.locationspoofer.xposed.utils.XposedBridge
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object SystemAccelNative {
    @JvmStatic external fun install(): Boolean
    @JvmStatic external fun configure(
        enabled: Boolean,
        uids: IntArray,
        speed: Double,
        cadenceSpm: Int,
        totalSteps: Long,
        phaseSteps: Double = totalSteps.toDouble(),
        phaseCadence: Double = cadenceSpm.toDouble(),
        anchorNs: Long = android.os.SystemClock.elapsedRealtimeNanos(),
        session: Long = 0L,
        level: Int = 0,
        templateValues: FloatArray? = null,
        phaseOffset: Double = 0.0,
        yawRad: Double = 0.0,
        gyroValues: FloatArray? = null,
        headingFromDeg: Double = 0.0,
        headingToDeg: Double = 0.0,
        headingFromNs: Long = 0L,
        headingToNs: Long = 0L
    )
    @JvmStatic external fun uids(): IntArray
    @JvmStatic external fun uninstall(): Boolean
}

/**
 * System-level form of upstream main/SensorStepHooker accelerometer simulation.
 *
 * GlobalSolution remains scoped only to android/system/phone/bluetooth. The native backend changes
 * accelerometer samples inside SensorService immediately before they are written to target apps.
 */
internal class SystemAccelHooker(
    private val module: LocationHooker
) : AutoCloseable {
    companion object {
        private const val TAG = "LS-SystemAccel"

    }

    private val started = AtomicBoolean(false)
    private var nativeLoaded = false
    private var nativeReady = false
    private var nativeSkippedLogged = false

    /** 热重载后跳过原生加载只说一次，否则每 10 秒刷一条日志 */
    private fun logNativeSkippedOnce(what: String) {
        if (nativeSkippedLogged) return
        nativeSkippedLogged = true
        log("$what 原生通道跳过：进程里已有一份模块原生库（模块刚更新 / 热重载），**重启手机后自动恢复**")
        // 同步写进 App 的"部署异常"：否则这个状态只躺在 LSPosed 日志里，用户只看到"没反应"
        HookStatus.error(
            "NativeSensors",
            IllegalStateException(
                "$what 原生通道被跳过：进程里已有一份 ShadowHook（模块刚热重载）。" +
                    "重复加载会让 system_server 栈溢出崩溃，故本次不加载；重启手机后自动恢复。"
            )
        )
    }

    private val executor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "LocationSpoofer-SystemAccel").apply { isDaemon = true }
        }

    private fun loadNative(): Boolean {
        if (nativeReady) return true
        if (!SystemSensorCompatibility.supports(VendorProfile.current, Build.SUPPORTED_ABIS)) {
            log("disabled: unsupported sensor ABI for ${VendorProfile.current}")
            return false
        }
        // 热重载保护：进程里已有一份模块原生库（上一代从旧 APK 路径映射），再 loadLibrary
        // 会让 linker 从新路径再映射一份 → 两个 ShadowHook 实例互相套娃成无限递归，把
        // system_server 打崩。详见 [NativeLibGuard]；代价是"更新模块后需重启进程才恢复"。
        if (NativeLibGuard.nativeSuppressed()) {
            logNativeSkippedOnce("加速度计")
            return false
        }

        return try {
            if (!nativeLoaded) {
                // Fallback backend for LSPosed forks that load the JNI library but do not invoke
                // META-INF/xposed/native_init.list. Keep both libraries in the module namespace.
                System.loadLibrary("shadowhook")
                System.loadLibrary("location_accel")
                nativeLoaded = true
            }
            nativeReady = SystemAccelNative.install()
            if (!nativeReady) {
                log("native install returned false")
                false
            } else {
                true
            }
        } catch (t: Throwable) {
            log("install failed: $t")
            false
        }
    }

    @Synchronized
    fun install(): Boolean {
        if (!SystemSensorCompatibility.supports(VendorProfile.current, Build.SUPPORTED_ABIS)) return false
        if (!started.compareAndSet(false, true)) return true
        executor.scheduleWithFixedDelay(
            { runCatching { update() }.onFailure {
                if (nativeReady) runCatching { SystemAccelNative.configure(false, IntArray(0), 0.0, 165, 0L) }
                log("update failed: $it")
            } },
            0L, 50L, TimeUnit.MILLISECONDS)
        return true
    }

    private var lastInstallAttempt = 0L
    private var lastDiagLog = 0L

    /**
     * 航向快照：每一拍（50ms）把"上一拍 → 当前拍"的航向对随 configure 推给原生，
     * 原生在两拍之间沿短弧插值。航向本身（滑动窗口 course + 抖动）在 [RouteEngine] 算好，
     * 这里只搬运 —— 保持"Java 算逻辑、原生做改写"的分层。
     *
     * 首拍没有"上一拍"，传同一值（无可插值区间），避免从 0° 一口跳到真实航向。
     */
    private var prevHeading = 0f
    private var prevHeadingNs = 0L

    @Synchronized
    private fun update() {
        if (!started.get()) return
        val config = module.readConfig()
        if (config != null) SystemMotionGait.calculateCurrentStepsFloat(config, System.currentTimeMillis())
        if (config == null || !config.optBoolean("native_sensor_enabled", false)) {
            if (nativeReady) SystemAccelNative.configure(false, IntArray(0), 0.0, 165, 2350L)
            return
        }
        if (!nativeReady) {
            val elapsed = android.os.SystemClock.elapsedRealtime()
            if (elapsed - lastInstallAttempt < 10000L) return
            lastInstallAttempt = elapsed
            if (!loadNative()) return
        }

        val now = System.currentTimeMillis()
        val allowedUids = SystemSensorTargets.shared.resolve(config, SystemAccelNative.uids())

        val enabled = config.optBoolean("active", false) &&
            config.optBoolean("enable_step_simulation", true)
        val motion = com.vincenthzr.locationspoofer.xposed.utils.RouteEngine.calculateCurrentPosition(config, now)
        val speed = if (enabled) motion.speed.toDouble().takeIf { it.isFinite() } ?: 0.0 else 0.0
        val cadence = if (config.optBoolean("is_auto_cadence", true)) SensorStepHooker.calculateAutoCadence(speed)
            else config.optInt("step_cadence_spm", 165).coerceIn(60, 240)
        val realism = SystemMotionGait.realismSession(config)
        val steps = SystemMotionGait.calculateCurrentStepsFloat(config, now)
        val elapsed = (now - config.optLong("start_timestamp", now)).coerceAtLeast(0L) / 1000.0
        val phaseCadence = realism.cadence(cadence.toDouble(), elapsed)
        val phase = steps
        val template = SystemMotionGait.gaitTemplate(config)
        // 录制曲线的回放偏移：每会话起始相位 + 缓慢漂移 + 绕竖直轴的会话旋转。
        // 与 App 侧同一处（MotionRealism.Session）计算，保证两个进程的波形严格一致。
        val session = SystemMotionGait.realismSession(config)
        // 航向快照：disabled 时不推（headingFromNs=0 ⇒ 原生置无效，旋转矢量原样放过）
        val headingValid = enabled && motion.bearing.isFinite()
        val headingNow = if (headingValid) motion.bearing else 0f
        val headingNowNs = if (headingValid) android.os.SystemClock.elapsedRealtimeNanos() else 0L
        val headingFrom = if (headingValid && prevHeadingNs > 0L) prevHeading else headingNow
        val headingFromNs = if (headingValid && prevHeadingNs > 0L) prevHeadingNs else headingNowNs
        prevHeading = headingNow
        prevHeadingNs = headingNowNs
        SystemAccelNative.configure(
            enabled && speed > 0.1, allowedUids, speed, cadence, steps.toLong(), phase, phaseCadence,
            android.os.SystemClock.elapsedRealtimeNanos(), config.optLong("start_timestamp", 0L),
            config.optInt("realism_level", 0), template?.let { it.x + it.y + it.z },
            session.stridePhaseOffset(elapsed), session.templateYawRad,
            SystemMotionGait.gyroValues(config),
            headingFrom.toDouble(), headingNow.toDouble(), headingFromNs, headingNowNs
        )

        // 成功路径诊断（原生侧 10 秒一条），把"目标集合 / 速度 / 相位"打在 Java 侧，
        // 与原生侧的 seen/rewrote 计数对齐后就能定位"没效果"到底是哪一环。
        val diagClock = android.os.SystemClock.elapsedRealtime()
        if (diagClock - lastDiagLog >= 10_000L) {
            lastDiagLog = diagClock
            log(
                "active=${enabled && speed > 0.1} targets=${allowedUids.contentToString()} " +
                    "observed=${SystemAccelNative.uids().contentToString()} " +
                    "speed=${"%.2f".format(speed)} cadence=$cadence steps=${steps.toLong()} " +
                    "phaseCadence=${"%.1f".format(phaseCadence)}"
            )
        }
    }

    @Synchronized
    override fun close() {
        if (!started.getAndSet(false)) return
        runCatching { SystemAccelNative.configure(false, IntArray(0), 0.0, 165, 2350L) }
        executor.shutdownNow()
        if (nativeReady) runCatching { SystemAccelNative.uninstall() }
        nativeReady = false
    }

    private fun log(message: String) {
        runCatching { android.util.Log.i(TAG, message) }
        runCatching { XposedBridge.log("[$TAG] $message") }
    }
}
