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
        // 没有 history = 未测（-1），和超时（0）分开
        assertEquals(ProxyItem.DELAY_UNTESTED, group.items.first { it.name == "JP 01" }.delay)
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
        // history 最后一条是成功的：不算「保留值超时」，判死只影响配色
        assertFalse(item.delayTimedOut)
    }

    /* ---------- 延迟三态：未测 / 超时 / 有效，失败保留上次有效值 ---------- */

    private fun itemWithHistory(history: String?): ProxyItem {
        val historyJson = if (history == null) "" else ""","history":$history"""
        val json = root(
            """{"proxies":{
              "组":{"type":"Selector","now":"A","all":["A"]},
              "A":{"type":"Vmess","alive":true$historyJson}
            }}""",
        )
        return parseProxies(json).first().items.first()
    }

    @Test
    fun `未测与超时分开`() {
        // 没有 history / history 为空 = 未测
        assertEquals(ProxyItem.DELAY_UNTESTED, itemWithHistory(null).delay)
        assertEquals(ProxyItem.DELAY_UNTESTED, itemWithHistory("[]").delay)
        // 测过但从来没成功过 = 超时（0），不是未测
        val timedOut = itemWithHistory("""[{"delay":0},{"delay":0}]""")
        assertEquals(ProxyItem.DELAY_TIMEOUT, timedOut.delay)
        assertFalse(timedOut.delayTimedOut)
    }

    @Test
    fun `偶发失败保留上次有效延迟并标记超时`() {
        val item = itemWithHistory("""[{"delay":210},{"delay":98},{"delay":0}]""")
        // 显示上次有效值 98，而不是被抹成超时
        assertEquals(98, item.delay)
        assertTrue(item.delayTimedOut)
    }

    @Test
    fun `失败后又成功则清除超时标记`() {
        val item = itemWithHistory("""[{"delay":98},{"delay":0},{"delay":130}]""")
        assertEquals(130, item.delay)
        assertFalse(item.delayTimedOut)
    }

    @Test
    fun `延迟接口返回解析`() {
        assertEquals(123, parseDelayResponse(root("""{"delay":123}""")))
        // 失败：内核非 2xx 时 ClashApi.call 给 null；0 不是有效延迟
        assertEquals(null, parseDelayResponse(null))
        assertEquals(null, parseDelayResponse(root("""{"delay":0}""")))
        assertEquals(null, parseDelayResponse(root("""{"message":"timeout"}""")))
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

    /* ---------- 生效组 / 生效节点 / 组排序 ---------- */

    private fun group(name: String, now: String, items: List<String> = emptyList()) =
        ProxyGroup(
            name, "Selector", now,
            items.map { ProxyItem(it, "Shadowsocks", ProxyItem.DELAY_UNTESTED, true) },
        )

    private fun matchRule(proxy: String) = RuleItem("Match", "", proxy)

    @Test
    fun `生效组取 MATCH 规则指向的组而不是字母序第一个`() {
        val groups = listOf(
            group("GLOBAL", "节点选择"),
            group("节点选择", "HK 01"),
            group("自动选择", "JP 01"),
        )
        val rules = listOf(RuleItem("DomainSuffix", "cn", "DIRECT"), matchRule("节点选择"))

        assertEquals("节点选择", effectiveGroupName(groups, rules))
    }

    @Test
    fun `规则里找不到 MATCH 时退到第一个非 GLOBAL 组`() {
        val groups = listOf(group("GLOBAL", "x"), group("A", "n1"), group("B", "n2"))

        assertEquals("A", effectiveGroupName(groups, emptyList()))
        // MATCH 指向的组不在列表里（配置刚切完、还没同步）也不能当生效组
        assertEquals("A", effectiveGroupName(groups, listOf(matchRule("已不存在的组"))))
    }

    @Test
    fun `全局模式下生效组是 GLOBAL`() {
        val groups = listOf(group("GLOBAL", "x"), group("节点选择", "HK 01"))
        val rules = listOf(matchRule("节点选择"))

        assertEquals("GLOBAL", effectiveGroupName(groups, rules, "global"))
        // 规则模式下仍然是 MATCH 指向的那组
        assertEquals("节点选择", effectiveGroupName(groups, rules, "rule"))
    }

    @Test
    fun `生效节点沿套娃组一路钻到真正的节点`() {
        // 顺畅网络 → 自动选择 → 美国-住宅04，只显示组的 now 会停在中间那层
        val groups = listOf(
            group("顺畅网络", "自动选择"),
            group("自动选择", "美国-住宅04"),
            group("GLOBAL", "顺畅网络"),
        )
        val rules = listOf(matchRule("顺畅网络"))

        assertEquals("美国-住宅04", effectiveNode(groups, rules))
    }

    @Test
    fun `生效节点遇到环不会死循环`() {
        val groups = listOf(group("A", "B"), group("B", "A"))
        val rules = listOf(matchRule("A"))

        // 钻不出真节点就退回当前名，绝不能卡死界面
        assertEquals("A", effectiveNode(groups, rules))
    }

    @Test
    fun `空分组与空 now 都不抛异常`() {
        assertEquals("", effectiveGroupName(emptyList(), emptyList()))
        assertEquals("", effectiveNode(emptyList(), emptyList()))
        val blank = listOf(group("组", ""))
        assertEquals("组", effectiveGroupName(blank, listOf(matchRule("组"))))
        assertEquals("组", effectiveNode(blank, listOf(matchRule("组"))))
    }

    @Test
    fun `组排序把生效组置顶 GLOBAL 沉底`() {
        val groups = listOf(
            group("GLOBAL", "x"),
            group("故障转移", "n1"),
            group("顺畅网络", "n2"),
            group("自动选择", "n3"),
        )
        val ordered = orderGroups(groups, listOf(matchRule("顺畅网络")))

        assertEquals(listOf("顺畅网络", "故障转移", "自动选择", "GLOBAL"), ordered.map { it.name })
    }

    @Test
    fun `全局模式排序时 GLOBAL 被提到最前而不是沉底`() {
        val groups = listOf(group("A", "n1"), group("GLOBAL", "n2"))
        val ordered = orderGroups(groups, listOf(matchRule("A")), "global")

        // 此时 GLOBAL 就是生效组，排第一不算矛盾 —— head 与 tail 不能重复收同一组
        assertEquals(listOf("GLOBAL", "A"), ordered.map { it.name })
        assertEquals(2, ordered.size)
    }
}
