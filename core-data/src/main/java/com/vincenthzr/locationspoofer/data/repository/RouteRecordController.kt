package com.vincenthzr.locationspoofer.data.repository

import android.content.Context
import com.vincenthzr.locationspoofer.data.model.RoutePoint
import com.vincenthzr.locationspoofer.data.route.EnvironmentSample
import kotlinx.coroutines.flow.StateFlow

/**
 * 真实轨迹录制的运行状态。App 只读它来画界面，写方是 :service 里的前台服务。
 */
data class RouteRecordState(
    val recording: Boolean = false,
    /** 已记录的点数 */
    val points: Int = 0,
    val distanceM: Double = 0.0,
    val durationSec: Long = 0L,
    /** 最近一次定位的水平精度（米），0 表示未知 */
    val accuracyM: Double = 0.0,
    /** 最近一次采到的位置（GCJ-02，与模拟路线同一坐标系） */
    val lat: Double? = null,
    val lng: Double? = null,
    /**
     * 录制过程中已经扫到的环境样本处数（WiFi / 基站 / 蓝牙指纹）。
     *
     * 与轨迹点同步增长：边走路边按固定周期扫一次，保存路线时一起落库，
     * 之后这条路线就能带上"沿途真实环境"，不必再单独跑一遍路线采集。
     * 长时间停在原地不动时这一项**不会**涨（同一处重复扫没有信息增益），这是预期行为。
     */
    val environmentSamples: Int = 0,
    /** 环境样本是否因为触顶而只记了前一段 */
    val environmentTruncated: Boolean = false,
    /** 录制过程中的致命错误（拿不到定位权限 / 定位服务关闭等），界面据此提示 */
    val error: String? = null
)

/**
 * 录制真实轨迹的前台服务抽象。
 *
 * 与 [SpoofingServiceController] 同样的理由：:core-data 不能依赖 :service（会形成循环依赖），
 * 所以把"启停录制服务 + 读录制结果"声明成接口，实现放在 :service 模块里由 Koin 注入。
 */
interface RouteRecordController {

    /** 录制状态流；服务没在跑时是"未录制"的静止值 */
    val state: StateFlow<RouteRecordState>

    val isRecording: Boolean

    fun start(context: Context)

    /** 结束录制。已记录的点与环境样本**不会**被清掉，等调用方读取或丢弃 */
    fun stop(context: Context)

    /**
     * 取走本次录制的轨迹（GCJ-02）。
     *
     * 结束录制后随时可读，直到 [discard]；这样即使 App 进程中途被杀，
     * 重新打开界面仍能把上一次录到的轨迹存下来。
     */
    fun recordedPoints(): List<RoutePoint>

    /**
     * 取走本次录制沿途扫到的环境样本（GCJ-02）。
     *
     * 与 [recordedPoints] 同一套语义：只在内存里暂存，由 App 在用户**保存**路线时
     * 一次性落库 —— 中途放弃录制就不会在环境库里留下垃圾数据。
     */
    fun recordedEnvironment(): List<EnvironmentSample>

    /** 丢弃本次录制结果（轨迹 + 环境样本），让服务回到干净状态 */
    fun discard()
}
