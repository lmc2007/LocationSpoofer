package com.vincenthzr.locationspoofer.viewmodel

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.lifecycle.viewModelScope
import com.vincenthzr.locationspoofer.data.model.GaitRecordingState
import com.vincenthzr.locationspoofer.utils.AccelSample
import com.vincenthzr.locationspoofer.utils.GaitTemplate
import com.vincenthzr.locationspoofer.utils.MotionRealism
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

// 运动真实度设置（issue #67 / #68）：随机强度、速度浮动范围、个人步态录制

internal fun MainViewModel.setRealismLevel(levelId: Int) {
    settingsRepository.realismLevel = levelId
    _uiState.update { it.copy(realismLevel = levelId) }
}

internal fun MainViewModel.setSpeedFluctuationPct(pct: Int) {
    val value = pct.coerceIn(0, MotionRealism.MAX_SPEED_FLUCTUATION_PCT)
    settingsRepository.speedFluctuationPct = value
    _uiState.update { it.copy(speedFluctuationPct = value) }
}

internal fun MainViewModel.setUseGaitTemplate(enabled: Boolean) {
    settingsRepository.useGaitTemplate = enabled
    _uiState.update { it.copy(useGaitTemplate = enabled) }
}

internal fun MainViewModel.deleteGaitTemplate() {
    settingsRepository.gaitTemplate = ""
    settingsRepository.useGaitTemplate = false
    _uiState.update {
        it.copy(
            gaitTemplateCadence = null,
            gaitTemplateStrides = 0,
            gaitTemplateHasGyro = false,
            gaitTemplateSampleHz = 0.0,
            gaitTemplateDurationSec = 0.0,
            useGaitTemplate = false
        )
    }
}

internal fun MainViewModel.setKeepLastMapPosition(enabled: Boolean) {
    settingsRepository.keepLastMapPosition = enabled
    _uiState.update { it.copy(keepLastMapPosition = enabled) }
}

private const val GAIT_COUNTDOWN_SEC = 5
private const val GAIT_RECORD_SEC = 20

/**
 * 倒计时后录制一段走路/跑步时的**多路传感器**数据（三轴加速度计 + 三轴陀螺仪 + 系统计步器），
 * 提取成个人步态模板；手机放进口袋后看不到屏幕，开始和结束都震动提示。
 *
 * 陀螺仪是可选通道：没有陀螺仪、或录到的时长不够，就只保存加速度计曲线，
 * 回放时陀螺仪保持系统原值（不伪造总比伪造错的好）。
 */
internal fun MainViewModel.startGaitRecording() {
    if (gaitRecordingJob?.isActive == true) return
    gaitRecordingJob = viewModelScope.launch {
        for (s in GAIT_COUNTDOWN_SEC downTo 1) {
            _uiState.update { it.copy(gaitRecording = GaitRecordingState.Countdown(s)) }
            delay(1000)
        }
        vibrate(context, 300)
        val recorded = recordGaitSensors(context, GAIT_RECORD_SEC) { progress ->
            _uiState.update { it.copy(gaitRecording = GaitRecordingState.Recording(progress)) }
        }
        vibrate(context, 600)

        _uiState.update { it.copy(gaitRecording = GaitRecordingState.Processing) }
        val extraction = withContext(Dispatchers.Default) {
            GaitTemplate.extract(recorded.accel, recorded.gyro, recorded.measuredCadenceSpm)
        }
        when (extraction) {
            is GaitTemplate.Extraction.Success -> {
                val template = extraction.template
                settingsRepository.gaitTemplate = template.encode()
                settingsRepository.useGaitTemplate = true
                _uiState.update {
                    it.copy(
                        gaitRecording = GaitRecordingState.Idle,
                        gaitTemplateCadence = template.cadenceSpm,
                        gaitTemplateStrides = template.strideCount,
                        gaitTemplateHasGyro = template.hasGyro,
                        gaitTemplateSampleHz = extraction.stats.sampleHz,
                        gaitTemplateDurationSec = extraction.stats.durationSec,
                        useGaitTemplate = true
                    )
                }
            }

            is GaitTemplate.Extraction.Failure -> _uiState.update {
                it.copy(gaitRecording = GaitRecordingState.Failed(extraction.reason))
            }
        }
    }
}

internal fun MainViewModel.cancelGaitRecording() {
    gaitRecordingJob?.cancel()
    gaitRecordingJob = null
    _uiState.update { it.copy(gaitRecording = GaitRecordingState.Idle) }
}

internal fun MainViewModel.dismissGaitRecordingResult() {
    _uiState.update { it.copy(gaitRecording = GaitRecordingState.Idle) }
}

private suspend fun recordGaitSensors(
    context: Context,
    seconds: Int,
    onProgress: (Float) -> Unit
): RecordedGait {
    val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    val stepCounter = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
    if (accelerometer == null) return RecordedGait(emptyList(), emptyList(), null)

    val accel = ArrayList<AccelSample>()
    val gyro = ArrayList<AccelSample>()
    var firstCounter: Float? = null
    var lastCounter: Float? = null

    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> synchronized(accel) {
                    accel += AccelSample(event.timestamp, event.values[0], event.values[1], event.values[2])
                }

                Sensor.TYPE_GYROSCOPE -> synchronized(gyro) {
                    gyro += AccelSample(event.timestamp, event.values[0], event.values[1], event.values[2])
                }

                Sensor.TYPE_STEP_COUNTER -> if (event.values.isNotEmpty()) {
                    // 自开机累计值，取首尾差就是这段录制的真实步数
                    if (firstCounter == null) firstCounter = event.values[0]
                    lastCounter = event.values[0]
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    listOfNotNull(accelerometer, gyroscope, stepCounter).forEach {
        sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
    }
    try {
        val totalMs = seconds * 1000L
        var elapsed = 0L
        while (elapsed < totalMs) {
            onProgress(elapsed.toFloat() / totalMs)
            delay(200)
            elapsed += 200
        }
        onProgress(1f)
    } finally {
        sensorManager.unregisterListener(listener)
    }

    // 用系统计步器的首尾差反推真实步频，比自相关估计更可信；没有计步器时交给 extract() 自己估
    val measuredCadence = firstCounter?.let { first ->
        lastCounter?.let { last ->
            val steps = last - first
            if (steps > 0f) (steps / seconds * 60.0).roundToInt() else null
        }
    }
    return RecordedGait(
        accel = synchronized(accel) { accel.toList() },
        gyro = synchronized(gyro) { gyro.toList() },
        measuredCadenceSpm = measuredCadence
    )
}

/** 一次步态录制的原始结果：三条通道 + 系统计步器给出的真实步频 */
private data class RecordedGait(
    val accel: List<AccelSample>,
    val gyro: List<AccelSample>,
    val measuredCadenceSpm: Int?
)

private fun vibrate(context: Context, millis: Long) {
    try {
        val vibrator = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator.vibrate(VibrationEffect.createOneShot(millis, VibrationEffect.DEFAULT_AMPLITUDE))
    } catch (_: Exception) {
    }
}
