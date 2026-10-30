package com.vincenthzr.locationspoofer.xposed.hooks

import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import com.vincenthzr.locationspoofer.xposed.LocationHooker
import com.vincenthzr.locationspoofer.xposed.diagnostics.HookStatus
import com.vincenthzr.locationspoofer.xposed.utils.NativeLibGuard
import com.vincenthzr.locationspoofer.xposed.utils.RouteEngine
import com.vincenthzr.locationspoofer.xposed.utils.XposedBridge
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor

internal object SystemStepNative {
    @JvmStatic external fun install(handles: IntArray, types: IntArray): Boolean
    @JvmStatic external fun uids(): IntArray
    @JvmStatic external fun tick(enabled: Boolean, uids: IntArray, total: Long, timestamps: LongArray)
    @JvmStatic external fun stats(): LongArray
    @JvmStatic external fun uninstall(): Boolean
}

/**
 * System-server STEP_COUNTER / STEP_DETECTOR delivery for GlobalSolution.
 *
 * The synthetic step phase comes from [SystemMotionGait], the same source used by
 * [SystemAccelHooker], so standard step callbacks and accelerometer gait cannot drift apart.
 * Native delivery is loaded only when native_sensor_enabled is enabled.
 */
internal class SystemStepHooker(private val module: LocationHooker) : AutoCloseable {
    companion object {
        private const val TAG = "LS-SystemSteps"
    }

    private val started = AtomicBoolean(false)
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "LocationSpoofer-SystemSteps").apply { isDaemon = true }
    }

    private var nativeLoaded = false
    private var ready = false
    private var nativeSkippedLogged = false
    private var lastInitAttempt = 0L
    private var allowed = IntArray(0)
    private var lastTargets = 0L
    private var lastPolicy = ""
    private var lastLog = 0L

    private var previousPhase = Double.NaN
    private var previousNs = -1L
    private var previousSession = Long.MIN_VALUE
    private var previousEnabled = false

    @Synchronized
    fun install(): Boolean {
        if (Build.VERSION.SDK_INT != 36 || !Build.SUPPORTED_ABIS.contains("arm64-v8a")) {
            log("disabled: unsupported sensor ABI")
            return false
        }
        if (!started.compareAndSet(false, true)) return true
        executor.scheduleWithFixedDelay(
            { runCatching { update() }.onFailure { log("update failed: $it") } },
            0L, 20L, TimeUnit.MILLISECONDS
        )
        return true
    }

    private fun initialize(): Boolean {
        if (ready) return true
        val now = SystemClock.elapsedRealtime()
        if (now - lastInitAttempt < 10_000L) return false
        lastInitAttempt = now

        // 热重载保护：进程里已经有另一份模块原生库（上一代从旧 APK 路径映射的），
        // 再 loadLibrary 会从新路径再映射一份 → 两个 ShadowHook 实例互相套娃成无限递归，
        // 直接把 system_server 打崩（真机 tombstone：512 帧栈溢出）。详见 [NativeLibGuard]。
        // 代价就是"更新模块后需要重启进程，原生步频才恢复"，这是可接受的取舍。
        if (NativeLibGuard.nativeSuppressed()) {
            if (!nativeSkippedLogged) {
                nativeSkippedLogged = true
                log(
                    "步频原生通道跳过：进程里已有一份模块原生库（模块刚更新 / 热重载），**重启手机后自动恢复**"
                )
                // 也写进 App 能看到的"部署异常"列表：这个状态以前只出现在 LSPosed 日志里，
                // 用户侧表现是"模拟一会儿步频和加速度就没反应了"，却查不到原因。
                HookStatus.error(
                    "NativeSensors",
                    IllegalStateException(
                        "步频原生通道被跳过：进程里已有一份 ShadowHook（模块刚热重载）。" +
                            "重复加载会映射出第二份 ShadowHook 并让 system_server 栈溢出崩溃，故本次不加载；" +
                            "重启手机（或重启 system_server）后自动恢复。"
                    )
                )
            }
            return false
        }

        val context = SystemHookUtils.getSystemContext() ?: return false
        val manager = context.getSystemService(SensorManager::class.java) ?: return false
        val sensors = manager.getSensorList(Sensor.TYPE_ALL).filter {
            !it.isWakeUpSensor && (it.type == Sensor.TYPE_STEP_COUNTER || it.type == Sensor.TYPE_STEP_DETECTOR)
        }
        if (sensors.isEmpty()) return false

        return try {
            if (!nativeLoaded) {
                System.loadLibrary("shadowhook")
                System.loadLibrary("location_steps")
                nativeLoaded = true
            }
            val getHandle = Sensor::class.java.getDeclaredMethod("getHandle").apply { isAccessible = true }
            val handles = sensors.map { getHandle.invoke(it) as Int }.toIntArray()
            val types = sensors.map { it.type }.toIntArray()
            ready = SystemStepNative.install(handles, types)
            log("native ready=$ready sensors=${types.contentToString()} handles=${handles.contentToString()}")
            ready
        } catch (t: Throwable) {
            log("native init failed: $t")
            false
        }
    }

    @Synchronized
    private fun update() {
        if (!started.get()) return
        val config = module.readConfig()
        if (config != null) SystemMotionGait.calculateCurrentStepsFloat(config, System.currentTimeMillis())
        if (config == null || !config.optBoolean("native_sensor_enabled", false)) {
            if (ready) SystemStepNative.tick(false, IntArray(0), 0L, LongArray(0))
            resetTimeline()
            return
        }
        if (!ready && !initialize()) return

        val elapsed = SystemClock.elapsedRealtime()
        val policy = "${config.optBoolean("active")}|${config.optBoolean("system_hook_global_mode")}|${config.optJSONArray("system_hook_packages")}"
        if (elapsed - lastTargets >= 500L || policy != lastPolicy) {
            allowed = SystemStepNative.uids()
                .filter { uid -> SystemHookUtils.isTargetCaller(null, null, config, uid) }
                .toIntArray()
            lastTargets = elapsed
            lastPolicy = policy
        }

        val wallMs = System.currentTimeMillis()
        val elapsedNs = SystemClock.elapsedRealtimeNanos()
        val motion = RouteEngine.calculateCurrentPosition(config, wallMs)
        val enabled = config.optBoolean("active", false) &&
            config.optBoolean("enable_step_simulation", true) &&
            motion.speed.isFinite() && motion.speed > 0.1f
        val session = config.optLong("start_timestamp", 0L)
        val phase = if (enabled) SystemMotionGait.calculateCurrentStepsFloat(config, wallMs) else previousPhase
        val timestamps = if (enabled && phase.isFinite()) crossingTimestamps(phase, elapsedNs, session) else LongArray(0)
        val total = if (phase.isFinite()) phase.toLong().coerceAtLeast(0L) else 0L

        SystemStepNative.tick(enabled, allowed, total, timestamps)
        previousEnabled = enabled
        previousSession = session
        previousNs = elapsedNs
        if (phase.isFinite()) previousPhase = phase

        if (elapsed - lastLog >= 10_000L) {
            val stats = SystemStepNative.stats()
            // 距离 / 步数一起打：用"模拟里程"而不是"墙钟时长"判断步数是否合理
            // （漂移的会话表现为 里程很小但步数很大，或像本期事故那样两者都随时间无限增长）
            val session = config.optLong("start_timestamp", 0L)
            val elapsedSec = if (session > 0L) ((wallMs - session).coerceAtLeast(0L)) / 1000.0 else 0.0
            val travelledM = SystemMotionGait.realismSession(config)
                .distance(motion.speed.toDouble().takeIf { it.isFinite() } ?: 0.0, elapsedSec) +
                config.optDouble("route_distance_offset", 0.0).coerceAtLeast(0.0)
            val stride = if (total > 0L) travelledM / total else 0.0
            log(
                "active=$enabled targets=${allowed.contentToString()} total=$total emittedNow=${timestamps.size} " +
                    "dist=${"%.0f".format(travelledM)}m session=${"%.0f".format(elapsedSec)}s " +
                    "stride=${"%.3f".format(stride)}m " +
                    "connections=${stats.getOrElse(1) { -1 }} submitted=${stats.getOrElse(2) { -1 }} " +
                    "suppressed=${stats.getOrElse(3) { -1 }} rateLimited=${stats.getOrElse(4) { -1 }}"
            )
            // 会话漂移告警：里程与步数长期只涨不停，或步幅离谱，说明这个会话很可能已经脱离 App 控制
            if (enabled && elapsedSec > 2 * 3600.0 && total > 12000L) {
                log("WARNING 会话已连续模拟 ${"%.1f".format(elapsedSec / 3600.0)}h / ${total} 步 —— 请确认 App 会话仍然存在")
            }
            lastLog = elapsed
        }
    }

    private fun crossingTimestamps(phase: Double, nowNs: Long, session: Long): LongArray {
        val dt = nowNs - previousNs
        val continuous = previousEnabled && previousPhase.isFinite() && previousNs >= 0L &&
            previousSession == session && dt in 1L..2_000_000_000L && phase >= previousPhase
        if (!continuous) return LongArray(0)

        val delta = phase - previousPhase
        if (delta <= 0.0 || !delta.isFinite()) return LongArray(0)
        val first = floor(previousPhase) + 1.0
        val last = floor(phase)
        val count = (last - first + 1.0).toInt().coerceIn(0, 8)
        if (count == 0) return LongArray(0)

        return LongArray(count) { i ->
            val crossing = first + i
            val fraction = ((crossing - previousPhase) / delta).coerceIn(0.0, 1.0)
            previousNs + (dt * fraction).toLong().coerceIn(1L, dt)
        }
    }

    private fun resetTimeline() {
        previousPhase = Double.NaN
        previousNs = -1L
        previousSession = Long.MIN_VALUE
        previousEnabled = false
    }

    @Synchronized
    override fun close() {
        if (!started.getAndSet(false)) return
        if (ready) runCatching { SystemStepNative.tick(false, IntArray(0), 0L, LongArray(0)) }
        executor.shutdownNow()
        if (ready) runCatching { SystemStepNative.uninstall() }
        ready = false
        resetTimeline()
    }

    private fun log(message: String) {
        runCatching { android.util.Log.i(TAG, message) }
        runCatching { XposedBridge.log("[$TAG] $message") }
    }
}
