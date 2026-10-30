package com.vincenthzr.locationspoofer.utils

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * 运动真实度引擎：给速度、步频（步幅）、海拔、加速度计波形加上自然起伏。
 *
 * 速度、步频这些"慢变量"都是以模拟开始时间为种子的确定性函数——system_server、每个被 Hook 的
 * App 进程、以及 App 自己的路线进度都在各自独立计算位置和步数，必须对同一时刻算出同样的结果，
 * 否则不同进程之间的距离、步数会对不上。随机强度为 [Level.OFF] 且速度浮动为 0 时退化为匀速匀步频。
 */
object MotionRealism {

    enum class Level(
        val id: Int,
        /** 步频独立于速度的相对起伏幅度（与速度分担项叠加） */
        val cadenceVariation: Double,
        /** 海拔随时间漂移的幅度（米），由 [AltitudeModel] 使用 */
        val altitudeAmplitudeM: Double,
        /** 每一步冲击力度的相对差异 */
        val stepAmplitudeVariation: Double,
        /** 加速度计白噪声标准差（m/s²） */
        val sensorNoise: Double,
        /**
         * 回放录制步态曲线时的相位抖动幅度（单位：跨步周期的比例）。
         *
         * 录制出来的模板是"多个跨步平均之后的一条曲线"，原样按固定周期循环会在频谱上留下
         * 一根干净的周期峰——长时间回放等于自报机器生成。这里给步态相位叠加一个**缓慢**的
         * 随机偏移（不是每步跳变，否则波形会不连续），把相位一致性打散，
         * 幅度取到不破坏步态形状的程度。
         */
        val gaitPhaseJitter: Double = 0.0
    ) {
        OFF(0, 0.0, 0.0, 0.0, 0.0, 0.0),
        LOW(1, 0.025, 1.5, 0.05, 0.03, 0.015),
        MEDIUM(2, 0.05, 3.0, 0.10, 0.06, 0.03),
        HIGH(3, 0.08, 5.0, 0.18, 0.10, 0.06);


        companion object {
            fun fromId(id: Int): Level = entries.firstOrNull { it.id == id } ?: MEDIUM
        }
    }

    const val DEFAULT_LEVEL_ID = 2
    const val DEFAULT_SPEED_FLUCTUATION_PCT = 10
    const val MAX_SPEED_FLUCTUATION_PCT = 30

    /** 速度变化中由步频承担的比例，其余由步幅承担（步幅 = 速度 / 步频） */
    private const val CADENCE_SHARE_OF_SPEED = 0.4
    private const val RUN_SPEED_THRESHOLD = 2.2
    private const val GRAVITY = 9.80665f

    /** 陀螺仪噪声相对加速度计噪声的缩放：量纲不同（rad/s vs m/s²），且真机陀螺仪的白噪声更小 */
    private const val GYRO_NOISE_SCALE = 0.5

    private const val SPEED_SALT = 0x5EED5EEDL
    private const val SPEED_FAST_SALT = 0x5EEDFA57L
    private const val CADENCE_SALT = 0x0CADE0CEL
    private const val CADENCE_FAST_SALT = 0x0CADEFA5L
    private const val STEP_SALT = 0x57E9057EL
    private const val GAIT_PHASE_SALT = 0x6A17A5E1L
    private const val GAIT_YAW_SALT = 0x9E3779B9L
    private const val COURSE_SALT = 0x410C0A71L

    /**
     * 航向抖动幅度（度）：基准部分**始终存在**——真实 GPS 的航向（course over ground）是
     * 前后几个定位点连线的方向，定位误差决定了它天然带两三度的抖动，这与"真实度等级"无关；
     * 等级部分再往上加，模拟"人走路不会严格锁定路径切线"。
     */
    private const val BASE_COURSE_WOBBLE_DEG = 2.5
    private const val LEVEL_COURSE_WOBBLE_DEG = 1.75

    /** 相位抖动的最短/最长周期（秒）：取几秒到一分钟，属于"人走得不太稳"这个尺度 */
    private const val GAIT_PHASE_PERIOD_MIN_SEC = 8.0
    private const val GAIT_PHASE_PERIOD_MAX_SEC = 60.0

    /**
     * 每个会话随机（但可复现）选择的模板起始相位，范围 ±半个跨步。
     *
     * 不加这个的话，每次模拟都从模板的第 0 号采样点开始，不同会话的加速度序列开头完全一致，
     * 对齐之后就是同一条曲线。
     */
    private const val SESSION_PHASE_SPREAD = 0.5

    /**
     * 每个会话随机（但可复现）的绕竖直轴旋转角（弧度，±约 12°）。
     * 手机放在口袋里的朝向每次都不一样，这也解释成"录的时候朝这边、跑的时候朝那边"。
     */
    private const val SESSION_YAW_SPREAD_RAD = 0.21

    /**
     * 若干个周期、相位随机的正弦叠加成的平滑噪声，取值范围 [-1, 1]。
     * 用正弦叠加而不是随机游走，是因为它的积分有解析解：任意时刻的累计距离 / 步数都能直接算出来，
     * 不依赖逐帧累加的中间状态，所以各个进程在任意时刻都能独立得到一致的结果。
     */
    class SmoothNoise(seed: Long, minPeriodSec: Double, maxPeriodSec: Double, components: Int = 4) {
        private val periods: DoubleArray
        private val phases: DoubleArray
        private val weights: DoubleArray

        init {
            val rnd = Random(seed)
            periods = DoubleArray(components) { minPeriodSec * (maxPeriodSec / minPeriodSec).pow(rnd.nextDouble()) }
            phases = DoubleArray(components) { rnd.nextDouble() * 2 * PI }
            val raw = DoubleArray(components) { 0.5 + rnd.nextDouble() }
            val sum = raw.sum()
            weights = DoubleArray(components) { raw[it] / sum }
        }

        fun value(tSec: Double): Double {
            var v = 0.0
            for (i in periods.indices) v += weights[i] * sin(2 * PI * tSec / periods[i] + phases[i])
            return v
        }

        /** ∫₀ᵗ value(τ) dτ */
        fun integral(tSec: Double): Double {
            var v = 0.0
            for (i in periods.indices) {
                val w = 2 * PI / periods[i]
                v += weights[i] / w * (cos(phases[i]) - cos(w * tSec + phases[i]))
            }
            return v
        }
    }

    class Session(val startTimestamp: Long, val level: Level, speedFluctuationPct: Int) {
        val speedFluctuationPct = speedFluctuationPct.coerceIn(0, MAX_SPEED_FLUCTUATION_PCT)
        private val fluctuation = this.speedFluctuationPct / 100.0

        // 配速/步频各用"慢层 + 快层"两段正弦叠加噪声：慢层给出几十秒到几分钟的段落起伏，
        // 快层给出 5–45 秒的秒级抖动 —— 单层慢噪声跑起来会像"分段匀速"，一看就是机器。
        // 两层都以会话时间戳为种子 ⇒ 各进程独立算出一致结果（铁律：确定性，禁 Random()）。
        private val speedSlowNoise = SmoothNoise(startTimestamp xor SPEED_SALT, 20.0, 600.0)
        private val speedFastNoise = SmoothNoise(startTimestamp xor SPEED_FAST_SALT, 5.0, 45.0)
        private val cadenceSlowNoise = SmoothNoise(startTimestamp xor CADENCE_SALT, 3.0, 60.0)
        private val cadenceFastNoise = SmoothNoise(startTimestamp xor CADENCE_FAST_SALT, 2.0, 20.0)

        /** 慢/快层的权重：总幅度仍等于 speedFluctuationPct，只是频谱被细分 */
        private val speedSlowShare = 0.65
        private val cadenceSlowShare = 0.6

        /** 步态相位的缓慢随机漂移：正弦叠加 ⇒ 连续，不会在跨步边界跳变 */
        private val gaitPhaseNoise = SmoothNoise(
            startTimestamp xor GAIT_PHASE_SALT, GAIT_PHASE_PERIOD_MIN_SEC, GAIT_PHASE_PERIOD_MAX_SEC
        )

        /** 航向摆动噪声：周期取 4–15 秒，属于"走着走着方向微微偏一下"这个尺度 */
        private val courseNoise = SmoothNoise(startTimestamp xor COURSE_SALT, 4.0, 15.0)

        /** 每会话固定的模板起始相位偏移（±半个跨步），让不同会话不会从同一采样点开始 */
        private val sessionPhaseOffset = hashUnit(startTimestamp, 1L) * SESSION_PHASE_SPREAD

        /** 每会话固定的绕竖直轴旋转角 */
        private val sessionYawRad = hashUnit(startTimestamp xor GAIT_YAW_SALT, 2L) * SESSION_YAW_SPREAD_RAD
        private val cosYaw = cos(sessionYawRad)
        private val sinYaw = sin(sessionYawRad)

        /** 模板的起始相位偏移（跨步周期比例），跨进程一致 */
        val templatePhaseOffset: Double get() = sessionPhaseOffset

        /** 模板的绕竖直轴旋转角（弧度），跨进程一致 */
        val templateYawRad: Double get() = sessionYawRad

        /**
         * 当前时刻的步态相位偏移（单位：跨步周期）= 每会话固定偏移 + 缓慢漂移。
         * 所有消费方都用这一处计算，保证 App 与 system_server 的波形严格一致。
         */
        fun stridePhaseOffset(elapsedSec: Double): Double =
            sessionPhaseOffset + level.gaitPhaseJitter * gaitPhaseNoise.value(elapsedSec)

        /** 每步的冲击力度差异（确定性、跨进程一致；不依赖 [java.util.Random]） */
        fun stepStrength(stepIndex: Long): Double =
            1 + level.stepAmplitudeVariation * hashUnit(startTimestamp xor STEP_SALT, stepIndex)

        /**
         * 航向随机摆动（度，叠加在"移动方向"上）。
         *
         * 航向要是锁死在路径切线上，目标 App 画出来的箭头会像焊死了一样精确 —— 真实 GPS 的
         * course 由前后几个定位点算出，天然带抖动；人走路的朝向本身也在微微摆动。
         * 周期 4–15 秒的正弦叠加 ⇒ 连续摆动而非跳变；相位由会话种子决定 ⇒ 各进程一致。
         */
        fun bearingWobbleDeg(elapsedSec: Double): Double =
            (BASE_COURSE_WOBBLE_DEG + level.id * LEVEL_COURSE_WOBBLE_DEG) * courseNoise.value(elapsedSec)

        /** 当前时刻速度的相对浮动（两层叠加，总幅度 = speedFluctuationPct） */
        private fun speedFluctuationAt(elapsedSec: Double): Double =
            fluctuation * (
                speedSlowShare * speedSlowNoise.value(elapsedSec) +
                    (1 - speedSlowShare) * speedFastNoise.value(elapsedSec)
                )

        /** [speedFluctuationAt] 的 0→elapsedSec 积分（解析解，跨进程一致） */
        private fun speedFluctuationIntegral(elapsedSec: Double): Double =
            fluctuation * (
                speedSlowShare * speedSlowNoise.integral(elapsedSec) +
                    (1 - speedSlowShare) * speedFastNoise.integral(elapsedSec)
                )

        /** 步频独立浮动的相对值（与速度分担项叠加） */
        private fun cadenceVariationAt(elapsedSec: Double): Double =
            level.cadenceVariation * (
                cadenceSlowShare * cadenceSlowNoise.value(elapsedSec) +
                    (1 - cadenceSlowShare) * cadenceFastNoise.value(elapsedSec)
                )

        /** [cadenceVariationAt] 的 0→elapsedSec 积分 */
        private fun cadenceVariationIntegral(elapsedSec: Double): Double =
            level.cadenceVariation * (
                cadenceSlowShare * cadenceSlowNoise.integral(elapsedSec) +
                    (1 - cadenceSlowShare) * cadenceFastNoise.integral(elapsedSec)
                )

        fun speed(baseSpeed: Double, elapsedSec: Double): Double =
            baseSpeed * (1 + speedFluctuationAt(elapsedSec))

        /** 从开始到 elapsedSec 的累计行进距离（米）。与 [speed] 严格满足 d(distance)/dt = speed */
        fun distance(baseSpeed: Double, elapsedSec: Double): Double =
            baseSpeed * (elapsedSec + speedFluctuationIntegral(elapsedSec))

        fun cadence(baseCadenceSpm: Double, elapsedSec: Double): Double = baseCadenceSpm * (
            1 + CADENCE_SHARE_OF_SPEED * speedFluctuationAt(elapsedSec) +
                cadenceVariationAt(elapsedSec)
            )

        /** 从开始到 elapsedSec 的累计步数（连续值，整数部分是步数，小数部分是当前这一步的相位）。
         *  与 [cadence] 严格满足 d(steps)/dt = cadence / 60 */
        fun steps(baseCadenceSpm: Double, elapsedSec: Double): Double = baseCadenceSpm / 60.0 * (
            elapsedSec + CADENCE_SHARE_OF_SPEED * speedFluctuationIntegral(elapsedSec) +
                cadenceVariationIntegral(elapsedSec)
            )

        /**
         * 加速度计读数（含重力，m/s²），坐标约定：Z 竖直、Y 前后、X 左右。
         * 有录制的步态模板时按模板回放，否则用内置的步行 / 跑步波形；两者都会叠加逐步的力度差异和传感器噪声。
         */
        fun accelerometer(
            stepsFloat: Double,
            speed: Double,
            template: GaitTemplate?,
            noise: Random,
            elapsedSec: Double = 0.0
        ): FloatArray {
            val stepIndex = floor(stepsFloat).toLong()
            val stepPhase = stepsFloat - stepIndex
            val strength = stepStrength(stepIndex)
            val out = if (template != null) {
                // 循环播放录制的跨步曲线，叠加"每会话起始相位 + 缓慢漂移"的随机偏移
                template.sample(stepsFloat / 2.0 + stridePhaseOffset(elapsedSec), strength)
            } else {
                proceduralGait(stepPhase, stepsFloat, stepIndex, speed, strength)
            }
            rotateYaw(out)
            if (level.sensorNoise > 0) {
                for (i in 0..2) out[i] += (noise.nextGaussian() * level.sensorNoise).toFloat()
            }
            return out
        }

        /**
         * 陀螺仪回放：与加速度计用同一套相位（含同一份偏移与旋转），
         * 这样 `accel / gyro` 的相关性检查才不会被自己人拆穿。
         * 模板里没录陀螺仪时返回 null，调用方应保持系统原值不动。
         */
        fun gyro(
            stepsFloat: Double,
            template: GaitTemplate?,
            noise: Random,
            elapsedSec: Double = 0.0
        ): FloatArray? {
            val curve = template?.gyro ?: return null
            val out = curve.sample(stepsFloat / 2.0 + stridePhaseOffset(elapsedSec), stepStrength(floor(stepsFloat).toLong()))
            rotateYaw(out)
            if (level.sensorNoise > 0) {
                val sigma = (level.sensorNoise * GYRO_NOISE_SCALE).toFloat()
                for (i in 0..2) out[i] += noise.nextGaussian().toFloat() * sigma
            }
            return out
        }

        /** 绕竖直轴旋转 (x, y)：只混横向与前向，不动竖直分量 */
        private fun rotateYaw(values: FloatArray) {
            val x = values[0]
            val y = values[1]
            values[0] = (x * cosYaw - y * sinYaw).toFloat()
            values[1] = (x * sinYaw + y * cosYaw).toFloat()
        }
    }

    @Volatile
    private var cached: Session? = null

    /** 同一次模拟会话内复用同一个 Session，避免在高频 Hook 里反复初始化噪声参数 */
    fun session(startTimestamp: Long, levelId: Int, speedFluctuationPct: Int): Session {
        val level = Level.fromId(levelId)
        val pct = speedFluctuationPct.coerceIn(0, MAX_SPEED_FLUCTUATION_PCT)
        val c = cached
        if (c != null && c.startTimestamp == startTimestamp && c.level == level && c.speedFluctuationPct == pct) return c
        return Session(startTimestamp, level, pct).also { cached = it }
    }

    // ---------------------------------------------------------------- 内置步态波形

    private const val SHAPE_SAMPLES = 256

    private fun bump(p: Double, center: Double, width: Double): Double {
        var d = abs(p - center)
        if (d > 0.5) d = 1 - d
        return exp(-0.5 * (d / width) * (d / width))
    }

    /** 采样成查表并去掉均值：真实加速度计在一个步态周期内的平均值必须等于重力，否则长时间积分会暴露 */
    private fun zeroMeanTable(shape: (Double) -> Double): DoubleArray {
        val table = DoubleArray(SHAPE_SAMPLES) { shape(it.toDouble() / SHAPE_SAMPLES) }
        val mean = table.average()
        for (i in table.indices) table[i] -= mean
        return table
    }

    // 步行：脚跟着地冲击 → 支撑期回落 → 蹬地第二峰 → 摆动期低谷
    private val WALK_VERTICAL = zeroMeanTable { p ->
        1.0 * bump(p, 0.00, 0.045) - 0.45 * bump(p, 0.13, 0.07) + 0.55 * bump(p, 0.42, 0.09) - 0.65 * bump(p, 0.72, 0.13)
    }
    private val WALK_FORWARD = zeroMeanTable { p ->
        -0.5 * bump(p, 0.03, 0.05) + 0.45 * bump(p, 0.40, 0.09) - 0.15 * bump(p, 0.75, 0.15)
    }

    // 跑步：尖锐的落地冲击 + 支撑期主峰 + 腾空期接近失重
    private val RUN_VERTICAL = zeroMeanTable { p ->
        1.0 * bump(p, 0.00, 0.035) + 0.55 * bump(p, 0.16, 0.09) - 0.85 * bump(p, 0.62, 0.18)
    }
    private val RUN_FORWARD = zeroMeanTable { p ->
        -0.6 * bump(p, 0.02, 0.04) + 0.5 * bump(p, 0.25, 0.08)
    }

    private fun lookup(table: DoubleArray, phase: Double): Double {
        val pos = (phase - floor(phase)) * table.size
        val i = pos.toInt() % table.size
        val frac = pos - floor(pos)
        return table[i] * (1 - frac) + table[(i + 1) % table.size] * frac
    }

    private fun proceduralGait(
        stepPhase: Double,
        stepsFloat: Double,
        stepIndex: Long,
        speed: Double,
        strength: Double
    ): FloatArray {
        val running = speed >= RUN_SPEED_THRESHOLD
        val amplitude = if (running) 6.0 + 1.5 * speed else 2.0 + 1.0 * speed
        val vertical = lookup(if (running) RUN_VERTICAL else WALK_VERTICAL, stepPhase)
        val forward = lookup(if (running) RUN_FORWARD else WALK_FORWARD, stepPhase)
        // 左右方向：以一个跨步（两步）为周期摆动，左右脚着地时的侧向冲击方向相反
        val side = if (stepIndex % 2 == 0L) 1.0 else -1.0
        val lateral = 0.12 * amplitude * sin(PI * stepsFloat) + 0.1 * amplitude * side * bump(stepPhase, 0.02, 0.05)

        val z = (GRAVITY + strength * amplitude * vertical).coerceAtLeast(0.0)
        return floatArrayOf(
            (strength * lateral).toFloat(),
            (strength * 0.35 * amplitude * forward).toFloat(),
            z.toFloat()
        )
    }

    /** 由 (seed, n) 确定的 [-1, 1] 伪随机数：同一步在不同进程里算出同样的力度 */
    private fun hashUnit(seed: Long, n: Long): Double {
        var x = seed xor (n * -0x61c8864680b583ebL)
        x = (x xor (x ushr 33)) * -0xae502812aa7333L
        x = (x xor (x ushr 33)) * -0x3b314601e57a13adL
        x = x xor (x ushr 33)
        return (x ushr 11).toDouble() / (1L shl 53).toDouble() * 2 - 1
    }
}
