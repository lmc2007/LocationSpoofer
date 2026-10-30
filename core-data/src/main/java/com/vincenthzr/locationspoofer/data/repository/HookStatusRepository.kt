package com.vincenthzr.locationspoofer.data.repository

import com.vincenthzr.locationspoofer.data.model.HookStatusReport
import com.vincenthzr.locationspoofer.utils.SystemFileCommands
import com.vincenthzr.locationspoofer.utils.RootManager
import com.vincenthzr.locationspoofer.vendor.HookStatusFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 通过 root 读取全局方案各系统进程写出的 Hook 运行状态报告 */
class HookStatusRepository(private val rootManager: RootManager) {

    /** 按进程顺序返回；某个进程没有报告（从未生效或文件不可读）时对应项为 null */
    suspend fun readAll(): Map<String, HookStatusReport?> = withContext(Dispatchers.IO) {
        HookStatusFiles.PATHS.mapValues { (_, paths) ->
            val output = rootManager.executeCommand(SystemFileCommands.read(paths))
            HookStatusReport.parse(output)
        }
    }

    /**
     * 启动自检：**注入端此刻到底在不在跑模拟**。
     *
     * 判定依据是 system_server 写出的状态报告：
     * - 报告缺失 / 解析失败 → [State.UNKNOWN]（root 不可用或模块从未生效）；
     * - 报告写于**本次开机之前** → [State.INACTIVE]：本次开机模块还没上报过，不可能在模拟
     *   （旧版 scoped 方案里系统进程不写报告，这里也会落到这一分支）；
     * - 报告是本次开机的 → 看 `session.active`。
     *
     * 之所以要探这一下：App 侧的 `isSpoofingActive` 是持久化的，重启后依然是 true，
     * 直接采信就会出现"每次开机点开 App 都显示正在定点模拟"。
     */
    suspend fun probeSession(): SessionProbe = withContext(Dispatchers.IO) {
        val output = rootManager.executeCommand(
            SystemFileCommands.read(HookStatusFiles.paths(SYSTEM_SERVER_PROCESS))
        )
        val report = HookStatusReport.parse(output)
            ?: return@withContext SessionProbe(SessionProbe.State.UNKNOWN)
        if (report.isStale(bootTimeMs())) {
            return@withContext SessionProbe(SessionProbe.State.INACTIVE)
        }
        val session = report.session
        if (session != null && session.active) {
            SessionProbe(SessionProbe.State.ACTIVE, session.lat, session.lng, session.mode)
        } else {
            SessionProbe(SessionProbe.State.INACTIVE)
        }
    }

    /**
     * 本次开机的墙钟起点：墙钟减去开机以来的时长。
     *
     * 两端（App 与 system_server）共享同一个 wall clock，因此可以直接和报告里的 `updated_at`
     * 比较；这也是 HookStatusScreen 判断报告是否过期的同一套办法。
     */
    private fun bootTimeMs(): Long =
        System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()

    private companion object {
        /** 对应 xposed 模块 `SystemProcess.SYSTEM_SERVER`；模拟的位置 Hook 就装在这里 */
        const val SYSTEM_SERVER_PROCESS = "SYSTEM_SERVER"
    }
}

/** 启动自检的结果 */
data class SessionProbe(
    val state: State,
    /** 注入端上报的模拟坐标，仅在 [State.ACTIVE] 时有意义 */
    val lat: Double? = null,
    val lng: Double? = null,
    val mode: String? = null
) {
    enum class State {
        /** 注入端确实在跑模拟 */
        ACTIVE,

        /** 注入端没在跑（本次开机还没开始过，或已停止） */
        INACTIVE,

        /** 探测失败：读不到报告（root 不可用 / 模块未生效）。按"没在跑"处理，宁可多停一次 */
        UNKNOWN
    }

    val isActive: Boolean get() = state == State.ACTIVE
}
