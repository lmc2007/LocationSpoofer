package com.vincenthzr.locationspoofer.xposed.utils

/**
 * 判断一份框架快照是不是"上一次开机留下的残影"。
 *
 * 背景：LSPosed 的远程偏好是**持久化**的，设备重启后 system_server 一加载模块就能读到上一次
 * 开机发布的 `active=true` 快照，于是模拟在没有用户参与的情况下自己复活 —— 表现就是
 * "每次开机打开 App 都显示正在定点模拟"。
 *
 * 判据（三条同时成立才算残影）：
 * 1. 模块是**开机后不久**加载的（[loadedOnColdBoot]）。热重载（切模块开关 / App 更新）
 *    发生在开机很久之后，此时读到的快照属于"正在进行的会话"，绝不能丢，否则会话被打断；
 * 2. 快照是 active 的（本来就不 active 的快照没什么可丢的）；
 * 3. 快照的发布时刻早于模块本次加载时刻（留 [toleranceMs] 容差吸收两端墙钟的微小偏差）。
 *
 * 抽成纯函数是为了能单测 —— 这段判据一旦写错，"开机就自己在模拟"或"热重载把会话打断"
 * 都是很难在真机上复现的故障。
 */
internal object BootSessionGate {

    const val DEFAULT_TOLERANCE_MS = 2_000L

    fun shouldDropStaleSession(
        publishedAt: Long,
        moduleLoadWallMs: Long,
        loadedOnColdBoot: Boolean,
        configActive: Boolean,
        toleranceMs: Long = DEFAULT_TOLERANCE_MS
    ): Boolean = loadedOnColdBoot && configActive && publishedAt < moduleLoadWallMs - toleranceMs
}
