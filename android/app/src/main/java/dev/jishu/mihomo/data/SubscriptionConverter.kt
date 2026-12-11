package dev.jishu.mihomo.data

import java.util.Base64

/**
 * 订阅转换：把“任何 URL 拿回来的东西”尽量变成 mihomo 能吃的 Clash 配置。
 *
 * 支持：
 *  1. 已经是 Clash YAML —— 返回 null，不动它；
 *  2. base64 编码的分享链接列表（最常见的老式订阅）；
 *  3. 纯文本分享链接列表（ss / vmess / trojan / vless / hysteria2）。
 *
 * 纯函数、只依赖 java.util.Base64（API 26+），可在 JVM 单测里直接跑。
 */
object SubscriptionConverter {

    /** 返回 null 表示原文本已经是 Clash 配置、或无法识别。 */
    fun toClash(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (looksLikeClash(text)) return null

        val fromRaw = extractNodes(text)
        val nodes = if (fromRaw.isNotEmpty()) fromRaw else extractNodes(decodeBase64(text) ?: "")
        if (nodes.isEmpty()) return null

        return renderYaml(nodes)
    }

    fun looksLikeClash(text: String): Boolean {
        val head = text.take(8000)
        return head.contains("proxies:") || head.contains("proxy-groups:") ||
            head.contains("proxy-providers:") || head.contains("mixed-port:")
    }

    private fun decodeBase64(text: String): String? = runCatching {
        val clean = text.replace(Regex("\\s"), "")
        if (clean.isEmpty()) return null
        val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
        val decoder =
            if (clean.contains('-') || clean.contains('_')) Base64.getUrlDecoder() else Base64.getDecoder()
        String(decoder.decode(padded), Charsets.UTF_8)
    }.getOrNull()

    private fun extractNodes(text: String): List<Node> =
        text.lineSequence()
            .map { it.trim() }
            .filter { it.contains("://") && !it.startsWith("#") }
            .mapNotNull { parseLink(it) }
            .toList()

    /* ---------------- 链接解析 ---------------- */

    private data class Node(
        val name: String,
        val type: String,
        val fields: LinkedHashMap<String, String>,
    )

    private fun parseLink(link: String): Node? = runCatching {
        when {
            link.startsWith("ss://", true) -> parseShadowsocks(link)
            link.startsWith("vmess://", true) -> parseVmess(link)
            link.startsWith("trojan://", true) -> parseTrojan(link)
            link.startsWith("vless://", true) -> parseVless(link)
            link.startsWith("hysteria2://", true) || link.startsWith("hy2://", true) -> parseHysteria2(link)
            else -> null
        }
    }.getOrNull()

    private fun parseShadowsocks(link: String): Node? {
        val body = link.substringAfter("://")
        val name = body.substringAfter('#', "").let { if (it.isEmpty()) "" else urlDecode(it) }
        val main = body.substringBefore('#')

        if (main.contains('@')) {
            val userInfo = main.substringBefore('@')
            val hostPort = main.substringAfter('@').substringBefore('/')
            val decoded = decodeBase64(userInfo) ?: urlDecode(userInfo)
            val method = decoded.substringBefore(':')
            val pass = decoded.substringAfter(':', "")
            val host = hostPort.substringBeforeLast(':')
            val port = hostPort.substringAfterLast(':')
            if (method.isBlank() || host.isBlank() || port.isBlank()) return null
            return Node(
                name.ifBlank { host },
                "ss",
                linkedMapOf(
                    "server" to host,
                    "port" to port,
                    "cipher" to method,
                    "password" to pass,
                    "udp" to "true",
                ),
            )
        }

        val decoded = decodeBase64(main) ?: return null
        val method = decoded.substringBefore(':')
        val rest = decoded.substringAfter(':')
        val pass = rest.substringBeforeLast('@')
        val hostPort = rest.substringAfterLast('@')
        val host = hostPort.substringBeforeLast(':')
        val port = hostPort.substringAfterLast(':')
        if (method.isBlank() || host.isBlank() || port.isBlank()) return null
        return Node(
            name.ifBlank { host },
            "ss",
            linkedMapOf(
                "server" to host,
                "port" to port,
                "cipher" to method,
                "password" to pass,
                "udp" to "true",
            ),
        )
    }

    private fun parseVmess(link: String): Node? {
        val payload = link.substringAfter("://").substringBefore('#')
        val json = decodeBase64(payload) ?: return null
        val obj = runCatching {
            JsonHolder.json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
        }.getOrNull() ?: return null

        fun str(key: String): String =
            runCatching { obj[key]?.let { (it as kotlinx.serialization.json.JsonPrimitive).content } }
                .getOrNull().orEmpty()

        val host = str("add")
        val port = str("port")
        val uuid = str("id")
        if (host.isBlank() || port.isBlank() || uuid.isBlank()) return null

        val name = str("ps").ifBlank { host }
        val net = str("net").ifBlank { "tcp" }
        val tls = str("tls").equals("tls", true) || str("security").equals("tls", true)

        val fields = linkedMapOf(
            "server" to host,
            "port" to port,
            "uuid" to uuid,
            "alterId" to str("aid").ifBlank { "0" },
            "cipher" to str("scy").ifBlank { "auto" },
            "udp" to "true",
            "network" to net,
        )
        if (tls) {
            fields["tls"] = "true"
            val sni = str("sni").ifBlank { str("host") }
            if (sni.isNotBlank()) fields["servername"] = sni
        }
        when (net) {
            "ws" -> fields["ws-opts"] = "path=${str("path").ifBlank { "/" }}|host=${str("host")}"
            "grpc" -> fields["grpc-opts"] = "grpc-service-name=${str("path")}"
            "h2" -> fields["h2-opts"] = "path=${str("path").ifBlank { "/" }}|host=${str("host")}"
        }
        return Node(name, "vmess", fields)
    }

    private fun parseTrojan(link: String): Node? {
        val body = link.substringAfter("://")
        val name = body.substringAfter('#', "").let { if (it.isEmpty()) "" else urlDecode(it) }
        val main = body.substringBefore('#')
        val query = main.substringAfter('?', "")
        val core = main.substringBefore('?')
        val password = core.substringBefore('@')
        val hostPort = core.substringAfter('@').substringBefore('/')
        val host = hostPort.substringBeforeLast(':', hostPort)
        val port = hostPort.substringAfterLast(':')
        if (password.isBlank() || host.isBlank() || port.isBlank()) return null

        val q = parseQuery(query)
        val fields = linkedMapOf(
            "server" to host,
            "port" to port,
            "password" to urlDecode(password),
            "udp" to "true",
        )
        q["sni"]?.let { fields["sni"] = it }
        q["allowInsecure"]?.let { fields["skip-cert-verify"] = if (it == "1") "true" else "false" }
        if (q["type"] == "ws") {
            fields["network"] = "ws"
            fields["ws-opts"] = "path=${q["path"] ?: "/"}|host=${q["host"].orEmpty()}"
        }
        return Node(name.ifBlank { host }, "trojan", fields)
    }

    private fun parseVless(link: String): Node? {
        val body = link.substringAfter("://")
        val name = body.substringAfter('#', "").let { if (it.isEmpty()) "" else urlDecode(it) }
        val main = body.substringBefore('#')
        val query = main.substringAfter('?', "")
        val core = main.substringBefore('?')
        val uuid = core.substringBefore('@')
        val hostPort = core.substringAfter('@').substringBefore('/')
        val host = hostPort.substringBeforeLast(':', hostPort)
        val port = hostPort.substringAfterLast(':')
        if (uuid.isBlank() || host.isBlank() || port.isBlank()) return null

        val q = parseQuery(query)
        val security = q["security"].orEmpty()
        val net = q["type"].orEmpty().ifBlank { "tcp" }

        val fields = linkedMapOf(
            "server" to host,
            "port" to port,
            "uuid" to uuid,
            "udp" to "true",
            "network" to net,
        )
        when (security) {
            "tls" -> {
                fields["tls"] = "true"
                q["sni"]?.let { fields["servername"] = it }
                q["fp"]?.let { fields["client-fingerprint"] = it }
            }

            "reality" -> {
                fields["tls"] = "true"
                q["sni"]?.let { fields["servername"] = it }
                fields["reality-opts"] = "public-key=${q["pbk"].orEmpty()}|short-id=${q["sid"].orEmpty()}"
                q["fp"]?.let { fields["client-fingerprint"] = it }
            }
        }
        if (net == "ws") {
            fields["ws-opts"] = "path=${q["path"] ?: "/"}|host=${q["host"].orEmpty()}"
        } else if (net == "grpc") {
            fields["grpc-opts"] = "grpc-service-name=${q["serviceName"].orEmpty()}"
        }
        return Node(name.ifBlank { host }, "vless", fields)
    }

    private fun parseHysteria2(link: String): Node? {
        val body = link.substringAfter("://")
        val name = body.substringAfter('#', "").let { if (it.isEmpty()) "" else urlDecode(it) }
        val main = body.substringBefore('#')
        val query = main.substringAfter('?', "")
        val core = main.substringBefore('?')
        val auth = core.substringBefore('@')
        val hostPort = core.substringAfter('@').substringBefore('/')
        val host = hostPort.substringBeforeLast(':', hostPort)
        val port = hostPort.substringAfterLast(':')
        if (host.isBlank() || port.isBlank()) return null

        val q = parseQuery(query)
        val fields = linkedMapOf(
            "server" to host,
            "port" to port,
            "password" to urlDecode(auth),
        )
        q["sni"]?.let { fields["sni"] = it }
        q["insecure"]?.let { fields["skip-cert-verify"] = if (it == "1") "true" else "false" }
        q["obfs"]?.let { fields["obfs"] = it }
        q["obfs-password"]?.let { fields["obfs-password"] = it }
        return Node(name.ifBlank { host }, "hysteria2", fields)
    }

    private fun parseQuery(q: String): Map<String, String> =
        q.split('&')
            .filter { it.contains('=') }
            .associate { pair ->
                val i = pair.indexOf('=')
                pair.substring(0, i) to urlDecode(pair.substring(i + 1))
            }

    private fun urlDecode(s: String): String = runCatching {
        java.net.URLDecoder.decode(s, "UTF-8")
    }.getOrDefault(s)

    /* ---------------- YAML 渲染 ---------------- */

    private fun renderYaml(nodes: List<Node>): String {
        val sb = StringBuilder()
        sb.appendLine("# 由穿云自动转换生成（原始订阅不是 Clash 格式）")
        sb.appendLine("mixed-port: 7890")
        sb.appendLine("allow-lan: false")
        sb.appendLine("mode: rule")
        sb.appendLine("log-level: info")
        sb.appendLine("ipv6: false")
        sb.appendLine("proxies:")

        nodes.forEach { node ->
            sb.appendLine("  - name: ${yamlStr(node.name)}")
            sb.appendLine("    type: ${node.type}")
            node.fields.forEach { (k, v) ->
                when {
                    v.startsWith("path=") || v.startsWith("public-key=") -> {
                        sb.appendLine("    $k:")
                        v.split('|').forEach { part ->
                            val key = part.substringBefore('=')
                            val value = part.substringAfter('=', "")
                            sb.appendLine("      $key: ${yamlStr(value)}")
                        }
                    }

                    k == "port" || k == "alterId" || k == "udp" || k == "tls" || k == "skip-cert-verify" ->
                        sb.appendLine("    $k: $v")

                    else -> sb.appendLine("    $k: ${yamlStr(v)}")
                }
            }
        }

        val names = nodes.map { yamlStr(it.name) }

        sb.appendLine("proxy-groups:")
        sb.appendLine("  - name: \"自动选择\"")
        sb.appendLine("    type: url-test")
        sb.appendLine("    url: \"https://www.gstatic.com/generate_204\"")
        sb.appendLine("    interval: 300")
        sb.appendLine("    proxies: [${names.joinToString(", ")}]")
        sb.appendLine("  - name: \"节点选择\"")
        sb.appendLine("    type: select")
        sb.appendLine("    proxies: [\"自动选择\", ${names.joinToString(", ")}]")

        sb.appendLine("rules:")
        sb.appendLine("  - GEOIP,CN,DIRECT")
        sb.appendLine("  - MATCH,节点选择")
        return sb.toString()
    }

    /** 统一加双引号并转义，避免名字里的 : # " 破坏 YAML。 */
    private fun yamlStr(s: String): String {
        val escaped = s.replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }
}
