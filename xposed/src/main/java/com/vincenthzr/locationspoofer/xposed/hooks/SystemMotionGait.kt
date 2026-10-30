package com.vincenthzr.locationspoofer.xposed.hooks

import org.json.JSONObject

/** Floating-point gait phase shared by the global native step and accelerometer streams. */
internal object SystemMotionGait {
    /**
     * 生理最短步幅（米）：步频与速度必须自洽 —— 1 m/s 走出 240 步/分钟意味着 25 cm 的步幅，
     * 这不是"真人数据"，宿主侧一眼就能看出来。步频只允许被**压低**到与速度匹配，不会被抬高。
     */
    private const val MIN_STRIDE_M = 0.55

    private var cachedTemplateSource = ""
    private var cachedTemplate: com.vincenthzr.locationspoofer.utils.GaitTemplate? = null

    @Synchronized
    internal fun gaitTemplate(config: JSONObject): com.vincenthzr.locationspoofer.utils.GaitTemplate? {
        val source = config.optString("gait_template", "")
        if (source != cachedTemplateSource) {
            cachedTemplate = com.vincenthzr.locationspoofer.utils.GaitTemplate.decode(source)
            cachedTemplateSource = source
        }
        return cachedTemplate
    }

    internal fun realismSession(config: JSONObject) = com.vincenthzr.locationspoofer.utils.MotionRealism.session(
        config.optLong("start_timestamp", 0L), config.optInt("realism_level", 0),
        config.optInt("speed_fluctuation_pct", 0)
    )

    /**
     * 陀螺仪曲线打平成 192 个 float（x/y/z 各 64）。用户没录到陀螺仪时返回 null，
     * 原生侧据此保持系统原值不动（不伪造总比伪造错的好）。
     */
    internal fun gyroValues(config: JSONObject): FloatArray? =
        gaitTemplate(config)?.gyro?.let { it.x + it.y + it.z }

    private val phaseClock = StepPhaseClock()

    @Synchronized
    internal fun calculateCurrentStepsFloat(config: JSONObject, now: Long): Double {
        val startTime = config.optLong("start_timestamp", now)
        val speed = com.vincenthzr.locationspoofer.xposed.utils.RouteEngine.calculateCurrentPosition(config, now).speed.toDouble()
        val running = config.optBoolean("native_sensor_enabled", false) && config.optBoolean("active", false) &&
            config.optBoolean("enable_step_simulation", true) && speed.isFinite() && speed > 0.1
        val configuredCadence = if (config.optBoolean("is_auto_cadence", true))
            SensorStepHooker.calculateAutoCadence(speed).toDouble()
        else config.optInt("step_cadence_spm", 165).coerceIn(60, 240).toDouble()
        // 步频 × 步幅 = 速度：把这个等式当作硬约束，避免"慢速 + 高步频"这种一眼假的组合
        val cadenceCap = if (speed.isFinite() && speed > 0.05)
            (speed / MIN_STRIDE_M * 60.0).coerceIn(60.0, 240.0)
        else configuredCadence
        val effectiveCadence = configuredCadence.coerceAtMost(cadenceCap)
        val realism = realismSession(config)
        val elapsedMs = (now - startTime).coerceAtLeast(0L)
        return phaseClock.advance(startTime, android.os.SystemClock.elapsedRealtime(), running) { from, to ->
            realism.steps(effectiveCadence, elapsedMs / 1000.0) -
                realism.steps(effectiveCadence, (elapsedMs - (to - from)).coerceAtLeast(0L) / 1000.0)
        }
    }
}
