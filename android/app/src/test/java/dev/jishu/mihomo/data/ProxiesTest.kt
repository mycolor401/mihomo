package dev.jishu.mihomo.data

import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * /proxies 解析的回归测试。
 *
 * 这里的输入就是在真机上抓的核心返回片段，字段少一个都会让代理页空白，
 * 所以每个 case 都对应一种真实见过的返回形态。
 */
class ProxiesTest {

    private fun root(raw: String) = JsonHolder.json.parseToJsonElement(raw).jsonObject

    @Test
    fun `解析单层策略组与节点延迟`() {
        val json = root(
            """
            {"proxies":{
              "节点选择":{"type":"Selector","now":"HK 01","all":["HK 01","JP 01"]},
              "HK 01":{"type":"Shadowsocks","alive":true,"history":[{"delay":210},{"delay":98}]},
              "JP 01":{"type":"Trojan","alive":true},
              "DIRECT":{"type":"Direct","alive":true}
            }}
            """.trimIndent(),
        )

        val groups = parseProxies(json)

        assertEquals(1, groups.size)
        val group = groups.first()
        assertEquals("节点选择", group.name)
        assertEquals("Selector", group.type)
        assertEquals("HK 01", group.now)
        assertEquals(2, group.items.size)
        // 延迟取 history 最后一条，不是第一条
        assertEquals(98, group.items.first { it.name == "HK 01" }.delay)
        // 没有 history 的节点延迟是 0（未测），不该被当成超时
        assertEquals(0, group.items.first { it.name == "JP 01" }.delay)
    }

    @Test
    fun `没有 all 字段的条目不是策略组`() {
        val json = root(
            """
            {"proxies":{
              "DIRECT":{"type":"Direct","alive":true},
              "REJECT":{"type":"Reject","alive":true}
            }}
            """.trimIndent(),
        )

        assertTrue(parseProxies(json).isEmpty())
    }

    @Test
    fun `alive 为 false 时标记为不可用`() {
        val json = root(
            """
            {"proxies":{
              "自动":{"type":"URLTest","now":"A","all":["A","B"]},
              "A":{"type":"Vmess","alive":false,"history":[{"delay":120}]},
              "B":{"type":"Vmess","alive":true}
            }}
            """.trimIndent(),
        )

        val item = parseProxies(json).first().items.first { it.name == "A" }
        assertFalse(item.alive)
        assertEquals(120, item.delay)
    }

    @Test
    fun `嵌套组作为可选项出现`() {
        val json = root(
            """
            {"proxies":{
              "总选":{"type":"Selector","now":"香港","all":["香港","自动"]},
              "香港":{"type":"Selector","now":"HK 01","all":["HK 01"]},
              "自动":{"type":"URLTest","now":"HK 01","all":["HK 01"]},
              "HK 01":{"type":"Shadowsocks","alive":true}
            }}
            """.trimIndent(),
        )

        val top = parseProxies(json).first { it.name == "总选" }
        assertEquals(listOf("香港", "自动"), top.items.map { it.name })
    }

    @Test
    fun `空与异常输入不抛异常`() {
        assertTrue(parseProxies(null).isEmpty())
        assertTrue(parseProxies(root("{}")).isEmpty())
        assertTrue(parseProxies(root("""{"proxies":{}}""")).isEmpty())
    }

    @Test
    fun `多个策略组按名称排序`() {
        val json = root(
            """
            {"proxies":{
              "b":{"type":"Selector","now":"x","all":["x"]},
              "a":{"type":"Selector","now":"y","all":["y"]},
              "x":{"type":"Direct"},
              "y":{"type":"Direct"}
            }}
            """.trimIndent(),
        )

        assertEquals(listOf("a", "b"), parseProxies(json).map { it.name })
    }

    @Test
    fun `流量与模式解析`() {
        val conn = root("""{"uploadTotal":1234,"downloadTotal":98765,"connections":[{}]}""")
        val traffic = parseTraffic(conn)
        assertEquals(1234L, traffic.up)
        assertEquals(98765L, traffic.down)
        assertEquals(1, traffic.connections)

        assertEquals("rule", parseMode(null, "rule"))
        assertEquals("global", parseMode(root("""{"mode":"global"}"""), "rule"))
        assertEquals(0L, parseTraffic(null).up)
    }
}
