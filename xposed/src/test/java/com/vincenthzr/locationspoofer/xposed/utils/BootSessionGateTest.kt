package com.vincenthzr.locationspoofer.xposed.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 开机残影判定：写错的后果是"重启后自己开始模拟"或"热重载把正在跑的会话打断"，
 * 两种都很难在真机上复现，所以把判据固化成测试。
 */
class BootSessionGateTest {

    private val loadAt = 1_800_000_000_000L
    private val fiveMinutes = 5 * 60_000L

    @Test
    fun `drops an active snapshot published before this boot's module load`() {
        assertTrue(
            BootSessionGate.shouldDropStaleSession(
                publishedAt = loadAt - fiveMinutes, // 上一次开机发布的
                moduleLoadWallMs = loadAt,
                loadedOnColdBoot = true,
                configActive = true
            )
        )
    }

    @Test
    fun `keeps a snapshot published after the module loaded`() {
        // 开机后用户真的点了开始：发布时间晚于模块加载，必须采纳
        assertFalse(
            BootSessionGate.shouldDropStaleSession(
                publishedAt = loadAt + 1_000L,
                moduleLoadWallMs = loadAt,
                loadedOnColdBoot = true,
                configActive = true
            )
        )
    }

    @Test
    fun `keeps the session on hot reload because it is not a cold boot`() {
        // 热重载发生在开机很久之后：旧快照其实就是"正在进行的会话"，丢了会打断模拟
        assertFalse(
            BootSessionGate.shouldDropStaleSession(
                publishedAt = loadAt - fiveMinutes,
                moduleLoadWallMs = loadAt,
                loadedOnColdBoot = false,
                configActive = true
            )
        )
    }

    @Test
    fun `stops are never dropped`() {
        assertFalse(
            BootSessionGate.shouldDropStaleSession(
                publishedAt = loadAt - fiveMinutes,
                moduleLoadWallMs = loadAt,
                loadedOnColdBoot = true,
                configActive = false
            )
        )
    }

    @Test
    fun `clock tolerance keeps a just published snapshot`() {
        // 两端墙钟有毫秒级偏差时，不能把刚发布的快照误判成上一次开机的
        assertFalse(
            BootSessionGate.shouldDropStaleSession(
                publishedAt = loadAt - 1_000L,
                moduleLoadWallMs = loadAt,
                loadedOnColdBoot = true,
                configActive = true,
                toleranceMs = 2_000L
            )
        )
    }
}
