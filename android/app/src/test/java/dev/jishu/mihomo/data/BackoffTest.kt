package dev.jishu.mihomo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自动重建退避节奏的回归测试：3 → 6 → 12 → 30 分钟（封顶）。 */
class BackoffTest {

    private val min = 60_000L

    @Test
    fun `退避按 3 6 12 30 分钟递增`() {
        // rebuildsDone = 已重建次数：1 次之后等 3 分钟，2 次之后 6 分钟，依此类推
        assertEquals(3 * min, autoRebuildDelayMs(0))
        assertEquals(3 * min, autoRebuildDelayMs(1))
        assertEquals(6 * min, autoRebuildDelayMs(2))
        assertEquals(12 * min, autoRebuildDelayMs(3))
        assertEquals(30 * min, autoRebuildDelayMs(4))
    }

    @Test
    fun `层级越界不会越退越长也不会变负`() {
        // 连败很多次后封顶在 30 分钟，不能一直涨到天荒地老
        assertEquals(30 * min, autoRebuildDelayMs(5))
        assertEquals(30 * min, autoRebuildDelayMs(99))
        // 负数按最小档处理（调用方异常时也别返回 0 导致疯狂重建）
        assertEquals(3 * min, autoRebuildDelayMs(-1))
    }

    @Test
    fun `日志断流重连退避 1 2 5 10 秒封顶`() {
        assertEquals(1_000L, logReconnectDelayMs(0))
        assertEquals(2_000L, logReconnectDelayMs(1))
        assertEquals(5_000L, logReconnectDelayMs(2))
        assertEquals(10_000L, logReconnectDelayMs(3))
        assertEquals(10_000L, logReconnectDelayMs(99))
        // 负数按第一次断流处理，别返回 0 导致忙等重连
        assertEquals(1_000L, logReconnectDelayMs(-1))
    }

    @Test
    fun `退避单调不减且始终有下限`() {
        var prev = 0L
        for (level in 0..8) {
            val d = autoRebuildDelayMs(level)
            assertTrue(d >= prev)
            assertTrue(d >= 3 * min)
            prev = d
        }
    }
}
