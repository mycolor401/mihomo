package dev.jishu.mihomo.data

/**
 * 解析机场订阅的用量信息。
 *
 * 绝大多数机场在订阅响应头里带这一行（Clash Meta / Clash Verge 都靠它显示余额）：
 *
 * ```
 * subscription-userinfo: upload=1234567; download=7654321; total=107374182400; expire=1767225600
 * ```
 *
 * - upload / download：已用上传 / 下载，字节
 * - total：套餐总流量，字节
 * - expire：到期时间，**Unix 秒**，0 或缺失表示不限时
 *
 * 不依赖任何 Android API，可直接单测。
 */
object UserInfoParser {

    data class UserInfo(
        val trafficTotal: Long = 0L,
        val trafficUsed: Long = 0L,
        val expireAt: Long = 0L,
    ) {
        val hasTraffic: Boolean get() = trafficTotal > 0L
        val hasExpire: Boolean get() = expireAt > 0L
        val remaining: Long get() = (trafficTotal - trafficUsed).coerceAtLeast(0L)
        val usedRatio: Float
            get() = if (trafficTotal <= 0L) 0f
            else (trafficUsed.toDouble() / trafficTotal).coerceIn(0.0, 1.0).toFloat()

        val isEmpty: Boolean get() = !hasTraffic && !hasExpire
    }

    /** headerValue 为 null / 空 / 格式不对时返回 null，调用方保留旧值。 */
    fun parse(headerValue: String?): UserInfo? {
        if (headerValue.isNullOrBlank()) return null

        var upload = 0L
        var download = 0L
        var total = 0L
        var expire = 0L
        var seen = false

        headerValue.split(';').forEach { part ->
            val kv = part.trim()
            if (kv.isEmpty()) return@forEach
            val idx = kv.indexOf('=')
            if (idx <= 0) return@forEach
            val key = kv.substring(0, idx).trim().lowercase()
            val raw = kv.substring(idx + 1).trim()
            val value = raw.toLongOrNull() ?: return@forEach
            when (key) {
                "upload" -> { upload = value; seen = true }
                "download" -> { download = value; seen = true }
                "total" -> { total = value; seen = true }
                "expire" -> { expire = value; seen = true }
            }
        }

        if (!seen) return null
        return UserInfo(
            trafficTotal = total.coerceAtLeast(0L),
            trafficUsed = (upload + download).coerceAtLeast(0L),
            // 机场给的是秒，统一换成毫秒
            expireAt = if (expire > 0L) expire * 1000L else 0L,
        )
    }
}