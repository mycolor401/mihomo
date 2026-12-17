package dev.jishu.mihomo.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 把核心 `/proxies` 的返回解析成 UI 用的分组结构。
 *
 * 纯函数、无 Android 依赖 —— 用 JVM 单测覆盖（见 ProxiesTest）。
 * 结构要点：`proxies` 是一个扁平 map，带 `all` 字段的条目才是策略组，
 * 组内成员既可能是节点也可能是另一个组（嵌套组），两者都当可选项处理。
 */
internal fun parseProxies(root: JsonObject?): List<ProxyGroup> {
    val proxies = root.obj("proxies") ?: return emptyList()

    return proxies.keys.mapNotNull { key ->
        val obj = runCatching { proxies[key] as JsonObject }.getOrNull() ?: return@mapNotNull null
        val all = obj.arr("all") ?: return@mapNotNull null

        val items = all.mapNotNull { el ->
            val name = runCatching { el.toString().trim('"') }.getOrNull() ?: return@mapNotNull null
            val node = proxies.obj(name)
            ProxyItem(
                name = name,
                type = node.str("type") ?: "",
                delay = lastDelay(node),
                alive = node.bool("alive") ?: true,
            )
        }

        ProxyGroup(
            name = key,
            type = obj.str("type") ?: "",
            now = obj.str("now") ?: "",
            items = items,
        )
    }.sortedBy { it.name }
}

/**
 * 实际生效的策略组名。
 *
 * 依据是内核的终端规则（MATCH）指向哪个组 —— 那才是「没被前面的规则捞走的流量」
 * 最终交给谁。规则模式下 GLOBAL 不参与（它只在全局模式生效），所以不能拿
 * 「groups 里第一个」当生效组：那个顺序是字母序，跟流量走向无关。
 */
internal fun effectiveGroupName(
    groups: List<ProxyGroup>,
    rules: List<RuleItem>,
    mode: String = "rule",
): String {
    if (groups.isEmpty()) return ""
    val names = groups.mapTo(HashSet()) { it.name }
    // 全局模式下决定走向的是 GLOBAL 组本身（MATCH 之类的规则不参与），
    // 这时候「生效组」就是它 —— 否则界面会展开一个规则组的节点，让人以为改它有用。
    if (mode == "global" && "GLOBAL" in names) return "GLOBAL"
    val target = rules.lastOrNull { it.type.equals("Match", ignoreCase = true) }?.proxy.orEmpty()
    if (target.isNotBlank() && target in names) return target
    // 拿不到规则（内核刚起、/rules 还没拉到）时退到第一个非 GLOBAL 组
    return groups.firstOrNull { it.name != "GLOBAL" }?.name.orEmpty()
}

/**
 * 实际生效的节点名。
 *
 * 从生效组出发沿 `now` 一路往下钻，直到落在一个真正的节点上 ——
 * 机场配置常见套娃组（顺畅网络 → 自动选择 → 美国-住宅04），
 * 只显示组的 now 会停在中间那层「自动选择」上，用户看不到真正的出口。
 *
 * @param mode 内核当前模式：global 时从 GLOBAL 组往下钻（那时它才生效）
 */
internal fun effectiveNode(
    groups: List<ProxyGroup>,
    rules: List<RuleItem>,
    mode: String = "rule",
): String {
    val byName = groups.associateBy { it.name }
    // 起点统一交给 effectiveGroupName：它已经处理了 global 模式回落到 GLOBAL 的分支，
    // 这里再判一次只会出现「两处规则不一致」的隐患。
    val start = effectiveGroupName(groups, rules, mode)
    if (start.isBlank()) return ""

    var name = start
    val seen = HashSet<String>()
    while (seen.add(name)) {
        val group = byName[name] ?: return name // 不是组 → 已经是真节点
        val next = group.now
        if (next.isBlank()) return name
        name = next
    }
    return name // 组里套出了环（异常配置）：退回当前名，别死循环
}

/**
 * 策略组的展示顺序：实际生效的组置顶，GLOBAL 沉到最后。
 *
 * GLOBAL 只在全局模式下决定走向，规则模式下列在第一个会让人以为它才是当前在用的组；
 * 其余组保持解析出来的原顺序（parseProxies 已按名字排过）。
 */
internal fun orderGroups(
    groups: List<ProxyGroup>,
    rules: List<RuleItem>,
    mode: String = "rule",
): List<ProxyGroup> {
    if (groups.isEmpty()) return emptyList()
    val effective = effectiveGroupName(groups, rules, mode)
    val head = groups.filter { it.name == effective }
    val tail = groups.filter { it.name == "GLOBAL" && it.name != effective }
    val middle = groups.filter { it.name != effective && it.name != "GLOBAL" }
    return head + middle + tail
}

/** 延迟取 history 数组最后一条的 delay（核心测速后追加），没有就是 0 = 未测。 */
internal fun lastDelay(node: JsonObject?): Int {
    val history = node.arr("history") ?: return 0
    val last = history.lastOrNull() ?: return 0
    return runCatching { (last as JsonObject).int("delay") }.getOrNull() ?: 0
}

/** 从 /configs 里取当前模式，取不到就用本地记录。 */
internal fun parseMode(configs: JsonObject?, fallback: String): String = configs.str("mode") ?: fallback

/** 从 /connections 里取累计流量与连接数。 */
internal fun parseTraffic(conn: JsonObject?): Traffic = Traffic(
    up = conn.long("uploadTotal") ?: 0L,
    down = conn.long("downloadTotal") ?: 0L,
    connections = conn.arr("connections")?.let { (it as JsonArray).size } ?: 0,
)

/**
 * 解析 /connections 的连接明细。
 *
 * 元数据里 host 可能为空（纯 IP 连接），此时退回 destinationIP:port 展示；
 * chains 是命中链路（从规则到出口的策略组/节点）。
 */
internal fun parseConnections(root: JsonObject?): List<ConnectionItem> {
    val arr = root.arr("connections") ?: return emptyList()

    return arr.mapNotNull { el ->
        val o = runCatching { el as JsonObject }.getOrNull() ?: return@mapNotNull null
        val id = o.str("id") ?: return@mapNotNull null
        val md = o.obj("metadata")

        val host = md.str("host") ?: ""
        val ip = md.str("destinationIP") ?: ""
        val port = md.str("destinationPort") ?: ""
        val endpoint = if (ip.isEmpty()) "" else if (port.isEmpty()) ip else "$ip:$port"

        ConnectionItem(
            id = id,
            host = host.ifBlank { endpoint.ifBlank { "未知目标" } },
            destination = if (host.isNotBlank() && endpoint.isNotBlank()) endpoint else "",
            network = md.str("network") ?: "",
            chains = o.arr("chains")?.mapNotNull { c -> runCatching { c.toString().trim('"') }.getOrNull() }
                ?: emptyList(),
            rule = listOfNotNull(o.str("rule"), o.str("rulePayload").takeIf { !it.isNullOrBlank() })
                .joinToString(" "),
            upload = o.long("upload") ?: 0L,
            download = o.long("download") ?: 0L,
        )
    }
}

/**
 * 解析内核 /rules 返回的规则表。
 *
 * 返回顺序就是内核实际匹配顺序，不做重排 —— 规则是顺序敏感的，
 * 展示顺序错了会误导用户以为自己写反了。
 */
internal fun parseRules(root: JsonObject?): List<RuleItem> {
    val arr = root.arr("rules") ?: return emptyList()
    return arr.mapNotNull { el ->
        val o = runCatching { el as JsonObject }.getOrNull() ?: return@mapNotNull null
        val type = o.str("type") ?: return@mapNotNull null
        RuleItem(
            type = type,
            payload = o.str("payload") ?: "",
            proxy = o.str("proxy") ?: "",
        )
    }
}

/* ---------- JSON 解析辅助（JSON null / 缺字段都返回 null，不抛异常） ---------- */

internal fun JsonObject?.str(key: String): String? =
    runCatching { this?.get(key)?.jsonPrimitive?.content }.getOrNull()

internal fun JsonObject?.int(key: String): Int? =
    runCatching { this?.get(key)?.jsonPrimitive?.content?.toIntOrNull() }.getOrNull()

internal fun JsonObject?.long(key: String): Long? =
    runCatching { this?.get(key)?.jsonPrimitive?.content?.toLongOrNull() }.getOrNull()

internal fun JsonObject?.bool(key: String): Boolean? =
    runCatching { this?.get(key)?.jsonPrimitive?.content?.toBooleanStrictOrNull() }.getOrNull()

internal fun JsonObject?.obj(key: String): JsonObject? =
    runCatching { this?.get(key)?.jsonObject }.getOrNull()

/** 整个 JSON 元素当对象用（API 返回值本身就是一个对象时）。 */
internal fun JsonElement?.obj(): JsonObject? =
    runCatching { this?.jsonObject }.getOrNull()

internal fun JsonObject?.arr(key: String): JsonArray? =
    runCatching { this?.get(key)?.jsonArray }.getOrNull()
