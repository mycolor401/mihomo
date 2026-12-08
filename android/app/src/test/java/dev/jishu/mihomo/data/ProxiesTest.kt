package dev.jishu.mihomo.data

import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * /proxies 与 /connections 解析的回归测试。
 *
 * 输入是抓包得到的真实返回片段，字段少一个都会让页面空白。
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
        assertEquals(98, group.items.first { it.name == "HK 01" }.delay)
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

    @Test
    fun `解析连接明细`() {
        val json = root(
            """
            {"connections":[
              {"id":"a1","metadata":{"host":"www.google.com","destinationIP":"142.250.1.1","destinationPort":"443","network":"tcp"},
               "upload":100,"download":2000,"chains":["节点选择","HK 01"],"rule":"GeoSite","rulePayload":"google"},
              {"id":"a2","metadata":{"destinationIP":"1.1.1.1","destinationPort":"53","network":"udp"},
               "upload":5,"download":10,"chains":["DIRECT"],"rule":"Match"}
            ]}
            """.trimIndent(),
        )

        val list = parseConnections(json)
        assertEquals(2, list.size)

        val first = list.first { it.id == "a1" }
        assertEquals("www.google.com", first.host)
        assertEquals("142.250.1.1:443", first.destination)
        assertEquals("tcp", first.network)
        assertEquals(listOf("节点选择", "HK 01"), first.chains)
        assertEquals("GeoSite google", first.rule)
        assertEquals(100L, first.upload)

        // 没有 host 时用 IP:port 兜底，避免列表出现空行
        val second = list.first { it.id == "a2" }
        assertEquals("1.1.1.1:53", second.host)
        assertEquals("", second.destination)
    }

    @Test
    fun `连接列表空与残缺输入`() {
        assertTrue(parseConnections(null).isEmpty())
        assertTrue(parseConnections(root("{}")).isEmpty())
        // 缺 id 的条目直接丢弃
        assertTrue(parseConnections(root("""{"connections":[{"metadata":{}}]}""")).isEmpty())
    }
}
