package dev.jishu.mihomo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 代理页节点卡片自定义顺序的纯逻辑回归测试。 */
class NodeOrderTest {

    private fun item(name: String) =
        ProxyItem(name = name, type = "Shadowsocks", delay = ProxyItem.DELAY_UNTESTED, alive = true)

    @Test
    fun `自定义顺序把指定节点提前其余保持原序`() {
        val items = listOf("香港 01", "日本 01", "美国 01", "新加坡 01").map { item(it) }
        val out = applyNodeOrder(items, listOf("美国 01", "香港 01"))
        assertEquals(listOf("美国 01", "香港 01", "日本 01", "新加坡 01"), out.map { it.name })
    }

    @Test
    fun `顺序里的陌生名字被忽略且不丢节点`() {
        val items = listOf("A", "B", "C").map { item(it) }
        val out = applyNodeOrder(items, listOf("已下架的节点", "C"))
        assertEquals(listOf("C", "A", "B"), out.map { it.name })
        assertEquals(3, out.size)
    }

    @Test
    fun `moveNodeOrder 前移与后移`() {
        val src = listOf("A", "B", "C", "D")
        assertEquals(listOf("C", "A", "B", "D"), moveNodeOrder(src, 2, 0))
        assertEquals(listOf("A", "C", "B", "D"), moveNodeOrder(src, 1, 2))
        assertEquals(src, moveNodeOrder(src, 0, 0))
        assertEquals(src, moveNodeOrder(src, -1, 2))
    }

    @Test
    fun `编码后再解析保持一致坏数据回落空表`() {
        val order = mapOf("节点选择" to listOf("香港 | 01", "日本 02"), "GLOBAL" to listOf("DIRECT"))
        val raw = encodeNodeOrder(order)
        assertEquals(order, parseNodeOrder(raw))
        assertTrue(parseNodeOrder("not json").isEmpty())
        assertTrue(parseNodeOrder("").isEmpty())
        assertTrue(parseNodeOrder(null).isEmpty())
    }
}
