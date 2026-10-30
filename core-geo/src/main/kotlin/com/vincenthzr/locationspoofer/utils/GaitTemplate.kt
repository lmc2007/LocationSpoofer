package com.vincenthzr.locationspoofer.utils

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 一路三轴传感器样本（加速度计 m/s²；陀螺仪 rad/s），时间戳为 `SensorEvent.timestamp`（ns） */
data class AccelSample(val timestampNanos: Long, val x: Float, val y: Float, val z: Float)

/** 一路三轴曲线在"一个跨步周期"内的平均采样，长度固定为 [GaitTemplate.SAMPLES] */
class GaitCurve(val x: FloatArray, val y: FloatArray, val z: FloatArray) {
    init {
        require(x.size == GaitTemplate.SAMPLES && y.size == GaitTemplate.SAMPLES && z.size == GaitTemplate.SAMPLES)
    }

    val mean = floatArrayOf(x.average().toFloat(), y.average().toFloat(), z.average().toFloat())

    /**
     * @param stridePhase 跨步相位（只取小数部分）
     * @param strength 动态分量（相对周期均值的部分）的缩放；均值代表重力/零偏方向，保持不变
     */
    fun sample(stridePhase: Double, strength: Double): FloatArray {
        val pos = (stridePhase - floor(stridePhase)) * GaitTemplate.SAMPLES
        val i = pos.toInt() % GaitTemplate.SAMPLES
        val j = (i + 1) % GaitTemplate.SAMPLES
        val frac = (pos - floor(pos)).toFloat()
        val axes = arrayOf(x, y, z)
        return FloatArray(3) { a ->
            val v = axes[a][i] * (1 - frac) + axes[a][j] * frac
            mean[a] + ((v - mean[a]) * strength).toFloat()
        }
    }

    fun encodeTo(sb: StringBuilder) {
        for (axis in arrayOf(x, y, z)) {
            sb.append(';')
            axis.joinTo(sb, ",") { String.format(Locale.US, "%.3f", it) }
        }
    }

    companion object {
        fun decode(parts: List<String>): GaitCurve? = try {
            if (parts.size != 3) {
                null
            } else {
                val axes = parts.map { p -> p.split(',').map { it.toFloat() }.toFloatArray() }
                if (axes.any { it.size != GaitTemplate.SAMPLES }) null else GaitCurve(axes[0], axes[1], axes[2])
            }
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * 用户录制的个人步态模板：一个跨步（左右脚各一步）周期内三轴的**平均**曲线。
 *
 * 只保存平均后的单个周期而不是原始录音：一是体积小（v2 约 2KB，可以直接放进配置文件跨进程下发），
 * 二是回放时由 [MotionRealism] 按当前步频拉伸、逐步叠加力度差异、相位抖动和噪声，
 * 避免原样循环同一段录音被识破。
 *
 * v1（只有加速度计）与 v2（加速度计 + 陀螺仪）都能解码，老用户已录的模板升级后不会失效。
 */
class GaitTemplate(
    val accel: GaitCurve,
    val gyro: GaitCurve?,
    val cadenceSpm: Int,
    val strideCount: Int,
    val stats: Stats = Stats.EMPTY
) {
    constructor(x: FloatArray, y: FloatArray, z: FloatArray, cadenceSpm: Int, strideCount: Int) :
        this(GaitCurve(x, y, z), null, cadenceSpm, strideCount, Stats.EMPTY)

    val x: FloatArray get() = accel.x
    val y: FloatArray get() = accel.y
    val z: FloatArray get() = accel.z
    val hasGyro: Boolean get() = gyro != null

    fun sample(stridePhase: Double, strength: Double): FloatArray = accel.sample(stridePhase, strength)

    /** 陀螺仪回放；未录制陀螺仪时返回 null，调用方应保持原值不动 */
    fun sampleGyro(stridePhase: Double, strength: Double): FloatArray? = gyro?.sample(stridePhase, strength)

    /** 录制与提取的质量指标，用于界面反馈"这段录音靠不靠谱" */
    data class Stats(
        val durationSec: Double,
        val sampleHz: Double,
        val accelSamples: Int,
        val gyroSamples: Int,
        val measuredCadenceSpm: Int?,
        val rms: Double
    ) {
        companion object {
            val EMPTY = Stats(0.0, 0.0, 0, 0, null, 0.0)
        }
    }

    /**
     * 没有陀螺仪曲线时按 v1 编码：这样字符串仍然能被旧版本读取，
     * 也让"录到陀螺仪 / 没录到"在格式层面就是两种东西，解码时不需要靠猜。
     */
    fun encode(): String = buildString {
        append(if (gyro == null) LEGACY_VERSION else VERSION)
            .append(';').append(cadenceSpm).append(';').append(strideCount)
        accel.encodeTo(this)
        gyro?.encodeTo(this)
    }

    sealed class Extraction {
        class Success(
            val template: GaitTemplate,
            val stats: GaitTemplate.Stats = GaitTemplate.Stats.EMPTY
        ) : Extraction()

        class Failure(val reason: Reason) : Extraction()
    }

    enum class Reason { TOO_SHORT, NO_RHYTHM, TOO_FEW_STRIDES }

    companion object {
        const val SAMPLES = 64
        const val MIN_RECORDING_SEC = 8.0
        const val MIN_STRIDES = 4
        private const val VERSION = "v2"
        private const val LEGACY_VERSION = "v1"
        private const val RATE_HZ = 50.0

        /**
         * 解码模板。v1 只有加速度计（6 段），v2 多出陀螺仪（9 段）；两种都接受。
         * 陀螺仪曲线全零时按"没录到陀螺仪"处理，回放时保持系统原值。
         */
        fun decode(encoded: String?): GaitTemplate? {
            if (encoded.isNullOrBlank()) return null
            return try {
                val parts = encoded.split(';')
                when {
                    // 6 段 = 只有加速度计；v1/v2 都接受，避免历史字符串因为版本号对不上而丢模板
                    parts.size == 6 && (parts[0] == LEGACY_VERSION || parts[0] == VERSION) -> {
                        val accel = GaitCurve.decode(parts.subList(3, 6)) ?: return null
                        GaitTemplate(accel, null, parts[1].toInt(), parts[2].toInt())
                    }

                    parts.size == 9 && parts[0] == VERSION -> {
                        val accel = GaitCurve.decode(parts.subList(3, 6)) ?: return null
                        val gyro = GaitCurve.decode(parts.subList(6, 9))?.takeIf {
                            it.x.any { v -> v != 0f } || it.y.any { v -> v != 0f } || it.z.any { v -> v != 0f }
                        }
                        GaitTemplate(accel, gyro, parts[1].toInt(), parts[2].toInt())
                    }

                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }

        /**
         * 从一段边走路边录制的数据中提取步态模板：
         * 重采样到固定频率 → 用加速度模长的自相关求出单步周期 → 找出每一步的冲击峰 →
         * 以"同一只脚起步"的相邻两步为一个跨步切片 → 各跨步重采样到 [SAMPLES] 点后取平均。
         *
         * [gyro] 可选：与加速度计共用同一套切片，保证两路曲线严格同相位（交叉校验时才自洽）。
         * [measuredCadenceSpm] 可选：录制期间从系统计步器读到的真实步频，优先于自相关估计。
         */
        fun extract(
            samples: List<AccelSample>,
            gyro: List<AccelSample> = emptyList(),
            measuredCadenceSpm: Int? = null
        ): Extraction {
            if (samples.size < 2) return Extraction.Failure(Reason.TOO_SHORT)
            val sorted = samples.sortedBy { it.timestampNanos }
            val durationSec = (sorted.last().timestampNanos - sorted.first().timestampNanos) / 1e9
            if (durationSec < MIN_RECORDING_SEC) return Extraction.Failure(Reason.TOO_SHORT)

            val n = (durationSec * RATE_HZ).toInt()
            if (n < SAMPLES * 2) return Extraction.Failure(Reason.TOO_SHORT)
            val origin = sorted.first().timestampNanos
            val rx = resample(sorted, n, origin) { it.x }
            val ry = resample(sorted, n, origin) { it.y }
            val rz = resample(sorted, n, origin) { it.z }

            val magnitude = DoubleArray(n) { sqrt((rx[it] * rx[it] + ry[it] * ry[it] + rz[it] * rz[it]).toDouble()) }
            val trend = movingAverage(magnitude, RATE_HZ.toInt())
            val signal = movingAverage(DoubleArray(n) { magnitude[it] - trend[it] }, 5)
            val rms = sqrt(signal.sumOf { it * it } / signal.size)

            val stepLag = estimateStepLag(signal) ?: return Extraction.Failure(Reason.NO_RHYTHM)
            val peaks = findPeaks(signal, (stepLag * 0.6).toInt())

            val strideLen = 2 * stepLag
            val strides = ArrayList<IntRange>()
            var k = 0
            while (k + 2 < peaks.size) {
                val start = peaks[k]
                val end = peaks[k + 2]
                if (abs(end - start - strideLen) <= strideLen * 0.25) strides += start until end
                k += 2
            }
            if (strides.size < MIN_STRIDES) return Extraction.Failure(Reason.TOO_FEW_STRIDES)

            fun average(axis: FloatArray) = FloatArray(SAMPLES) { s ->
                strides.map { r ->
                    val pos = r.first + (r.last + 1 - r.first) * s.toDouble() / SAMPLES
                    interpolate(axis, pos)
                }.average().toFloat()
            }

            val meanStrideSec = strides.map { (it.last + 1 - it.first) / RATE_HZ }.average()
            val estimatedCadence = (120.0 / meanStrideSec).roundToInt()
            val measured = measuredCadenceSpm?.takeIf { it in 60..260 }
            val cadence = measured ?: estimatedCadence

            val accel = GaitCurve(average(rx), average(ry), average(rz))

            // 陀螺仪按同一套切片平均；数据缺失或时长明显不足时退化为"无陀螺仪模板"
            val gyroCurve = gyroChannels(gyro, n, origin) { gx, gy, gz ->
                GaitCurve(average(gx), average(gy), average(gz))
            }

            val stats = Stats(
                durationSec = durationSec,
                sampleHz = if (durationSec > 0) samples.size / durationSec else 0.0,
                accelSamples = samples.size,
                gyroSamples = gyro.size,
                measuredCadenceSpm = measured,
                rms = rms
            )
            return Extraction.Success(GaitTemplate(accel, gyroCurve, cadence, strides.size, stats), stats)
        }

        /** 陀螺仪三轴重采样到与加速度计同一时间栅格；不可用时返回 null */
        private fun gyroChannels(
            gyro: List<AccelSample>,
            n: Int,
            origin: Long,
            build: (FloatArray, FloatArray, FloatArray) -> GaitCurve
        ): GaitCurve? {
            if (gyro.size < 2) return null
            val sorted = gyro.sortedBy { it.timestampNanos }
            val duration = (sorted.last().timestampNanos - sorted.first().timestampNanos) / 1e9
            if (duration < MIN_RECORDING_SEC * 0.8) return null
            return build(
                resample(sorted, n, origin) { it.x },
                resample(sorted, n, origin) { it.y },
                resample(sorted, n, origin) { it.z }
            )
        }

        private fun resample(sorted: List<AccelSample>, n: Int, origin: Long, axis: (AccelSample) -> Float):
            FloatArray {
            val out = FloatArray(maxOf(n, 1))
            var j = 0
            for (i in out.indices) {
                val t = origin + (i / RATE_HZ * 1e9).toLong()
                while (j < sorted.size - 2 && sorted[j + 1].timestampNanos < t) j++
                val a = sorted[j]
                val b = sorted[j + 1]
                val span = (b.timestampNanos - a.timestampNanos).coerceAtLeast(1L)
                val f = ((t - a.timestampNanos).toDouble() / span).coerceIn(0.0, 1.0).toFloat()
                out[i] = axis(a) * (1 - f) + axis(b) * f
            }
            return out
        }

        private fun movingAverage(data: DoubleArray, window: Int): DoubleArray {
            val half = window / 2
            return DoubleArray(data.size) { i ->
                val from = (i - half).coerceAtLeast(0)
                val to = (i + half).coerceAtMost(data.size - 1)
                var sum = 0.0
                for (k in from..to) sum += data[k]
                sum / (to - from + 1)
            }
        }

        /** 单步周期（采样点数），对应 70~240 步/分钟；若最大相关落在跨步周期上，退回到它的一半 */
        private fun estimateStepLag(signal: DoubleArray): Int? {
            val minLag = (0.25 * RATE_HZ).toInt()
            val maxLag = (0.85 * RATE_HZ).toInt()
            if (signal.size < maxLag * 4) return null
            val energy = signal.sumOf { it * it }
            if (energy <= 0.0) return null
            fun corr(lag: Int): Double {
                var s = 0.0
                for (i in 0 until signal.size - lag) s += signal[i] * signal[i + lag]
                return s / energy
            }
            var best = minLag
            var bestCorr = Double.NEGATIVE_INFINITY
            for (lag in minLag..maxLag) {
                val c = corr(lag)
                if (c > bestCorr) {
                    bestCorr = c
                    best = lag
                }
            }
            if (bestCorr < 0.2) return null
            val half = best / 2
            if (half >= minLag && corr(half) > 0.8 * bestCorr) return half
            return best
        }

        private fun findPeaks(signal: DoubleArray, minDistance: Int): List<Int> {
            val std = sqrt(signal.sumOf { it * it } / signal.size)
            val peaks = ArrayList<Int>()
            for (i in 1 until signal.size - 1) {
                if (signal[i] < 0.3 * std || signal[i] < signal[i - 1] || signal[i] < signal[i + 1]) continue
                if (peaks.isNotEmpty() && i - peaks.last() < minDistance) {
                    if (signal[i] > signal[peaks.last()]) peaks[peaks.size - 1] = i
                } else {
                    peaks += i
                }
            }
            return peaks
        }

        private fun interpolate(axis: FloatArray, pos: Double): Double {
            val i = pos.toInt().coerceIn(0, axis.size - 1)
            val j = (i + 1).coerceAtMost(axis.size - 1)
            val f = pos - i
            return axis[i] * (1 - f) + axis[j] * f
        }
    }
}
