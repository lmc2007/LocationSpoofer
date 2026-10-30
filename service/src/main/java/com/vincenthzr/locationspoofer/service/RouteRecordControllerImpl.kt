package com.vincenthzr.locationspoofer.service

import android.content.Context
import android.content.Intent
import com.vincenthzr.locationspoofer.data.repository.RouteRecordController
import com.vincenthzr.locationspoofer.data.repository.RouteRecordState
import kotlinx.coroutines.flow.StateFlow

/** [RouteRecordController] 的生产实现：真正的采集在 [RouteRecordService] 里，状态与结果都存在它的伴生对象上，
 * 所以服务被系统回收后，界面依然能把上一次录到的轨迹保存下来。 */
class RouteRecordControllerImpl : RouteRecordController {

    override val state: StateFlow<RouteRecordState>
        get() = RouteRecordService.state

    override val isRecording: Boolean
        get() = RouteRecordService.isRunning

    override fun start(context: Context) {
        context.startForegroundService(
            Intent(context, RouteRecordService::class.java).setAction(RouteRecordService.ACTION_START)
        )
    }

    override fun stop(context: Context) {
        runCatching {
            context.startService(
                Intent(context, RouteRecordService::class.java).setAction(RouteRecordService.ACTION_STOP)
            )
        }.onFailure {
            // 服务已经不在时兜底：直接停掉，界面照样能读到最后一次的结果
            runCatching { context.stopService(Intent(context, RouteRecordService::class.java)) }
        }
    }

    override fun recordedPoints() = RouteRecordService.recordedPoints()

    override fun recordedEnvironment() = RouteRecordService.recordedEnvironment()

    override fun discard() = RouteRecordService.discard()
}
