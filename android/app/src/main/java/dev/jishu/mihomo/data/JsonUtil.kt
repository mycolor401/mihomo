package dev.jishu.mihomo.data

import java.net.URLEncoder

/**
 * 拼 RESTful API 需要的参数。核心用 gin 路由，中文组名/节点名必须 URL 编码，
 * 否则 `/proxies/香港 01` 会 404，这是接 Clash API 最常见的坑。
 */
internal fun urlPathEncode(s: String): String = URLEncoder.encode(s, "UTF-8")

/** 把字符串转成合法的 JSON 字符串字面量（含引号）。 */
internal fun jsonQuote(s: String): String =
    "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

/** 选择节点请求体：{"name":"节点名"} */
internal fun selectBody(name: String): String = """{"name":${jsonQuote(name)}}"""

/** 模式请求体：{"mode":"rule"} */
internal fun modeBody(mode: String): String = """{"mode":${jsonQuote(mode)}}"""
