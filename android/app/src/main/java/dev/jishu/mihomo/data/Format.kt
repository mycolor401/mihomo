package dev.jishu.mihomo.data

import java.util.Locale

/** 流量格式化：全部用 1024 进制，保留一位小数。纯函数，可单测。 */
fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble() / 1024
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return String.format(Locale.US, "%.1f %s", value, units[index])
}

/**
 * 分流状态一句话说清，不暴露 include/exclude 这种内部词。
 *
 * 配置页的「按应用分流」行副标题用它：用户看到的应该是「只代理 3 个应用」，
 * 而不是 `include:com.a,com.b,com.c`。纯函数，可单测。
 */
fun splitSummary(mode: String, packages: String): String {
    val count = packages.split(',').count { it.isNotBlank() }
    return when (mode) {
        "include" -> if (count > 0) "只代理 $count 个应用" else "只代理选中的应用（未选）"
        "exclude" -> if (count > 0) "排除 $count 个应用" else "排除选中的应用（未选）"
        else -> "全部应用走代理"
    }
}

/** 时长格式化：秒级到天级，紧凑显示。纯函数，可单测。 */
fun formatDuration(millis: Long): String {
    if (millis <= 0) return "-"
    val totalSec = millis / 1000
    val d = totalSec / 86400
    val h = (totalSec % 86400) / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return when {
        d > 0 -> "${d}天${h}小时"
        h > 0 -> "${h}小时${m}分"
        m > 0 -> "${m}分${s}秒"
        else -> "${s}秒"
    }
}
