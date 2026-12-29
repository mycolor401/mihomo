package dev.jishu.mihomo.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * 测速并发限流（mapConcurrentLimited）的回归测试。
 *
 * 之前 testGroup 无限制 async：大分组同时打几十个 /delay，
 * 延迟被自造拥塞污染。这里钉住「同时执行数不超过上限」这条语义。
 */
class ConcurrencyTest {

    @Test
    fun `同时执行数不超过上限且确实并发`() = runBlocking {
        val running = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val items = (1..30).toList()

        val results = items.mapConcurrentLimited(limit = 6) { item ->
            val now = running.incrementAndGet()
            peak.updateAndGet { maxOf(it, now) }
            delay(20)
            running.decrementAndGet()
            item * 2
        }

        assertEquals(items.map { it * 2 }, results)
        assertTrue("峰值并发 ${peak.get()} 应 <= 6", peak.get() <= 6)
        assertTrue("峰值并发 ${peak.get()} 应 > 1（不是串行）", peak.get() > 1)
    }

    @Test
    fun `上限为 1 时串行且顺序不变`() = runBlocking {
        val order = mutableListOf<Int>()
        val results = (1..5).toList().mapConcurrentLimited(limit = 1) { item ->
            order.add(item)
            item
        }
        assertEquals(listOf(1, 2, 3, 4, 5), order)
        assertEquals(listOf(1, 2, 3, 4, 5), results)
    }

    @Test
    fun `空列表与非法上限不抛异常`() = runBlocking {
        assertTrue(emptyList<Int>().mapConcurrentLimited(limit = 6) { it }.isEmpty())
        // limit <= 0 钳到 1，而不是 Semaphore(0) 永久挂起
        assertEquals(listOf(1), listOf(1).mapConcurrentLimited(limit = 0) { it })
    }
}
