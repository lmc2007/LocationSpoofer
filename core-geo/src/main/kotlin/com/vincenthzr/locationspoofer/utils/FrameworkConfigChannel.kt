package com.vincenthzr.locationspoofer.utils

/** Shared wire contract for the module app and injected processes. */
object FrameworkConfigChannel {
    const val GROUP = "locationspoofer_config"
    const val SNAPSHOT_KEY = "snapshot"
    const val VERSION = 1

    // 说明：这里曾经有 `session_heartbeat` 心跳协议与"注入端看护"。心跳看护在真机上
    // （PKR110 / LSPosed 2.2.0）反复误判，把活着的会话判死导致"模拟几秒就停"，已整体删除。
    // 现在的做法：App **启动时探测**注入端的真实状态（HookStatus 报告里的 `session` 字段），
    // 注入端不再自己判断 App 是否还活着。

    // Leave ample room for Binder's other in-flight transactions. Larger data uses an FD.
    const val INLINE_LIMIT_BYTES = 128 * 1024
    const val FILE_PREFIX = "locationspoofer-config-"

    fun isConfigFile(name: String): Boolean =
        name.startsWith(FILE_PREFIX) && name.endsWith(".json") &&
            '/' !in name && '\\' !in name && ".." !in name
}
