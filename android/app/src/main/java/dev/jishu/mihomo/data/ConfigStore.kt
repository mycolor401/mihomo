package dev.jishu.mihomo.data

import android.content.Context
import dev.jishu.mihomo.core.Core
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 配置仓库：负责订阅下载、格式转换、用量解析、配置落盘。
 *
 * 尽量保留订阅原文；只有订阅不是 Clash 格式时（base64 / 分享链接）才做一次转换；
 * controller / tun / dns 段的注入统一由 Go 侧完成。
 */
class ConfigStore(private val context: Context) {

    private val root = File(context.filesDir, "config").apply { mkdirs() }
    private val profileDir = File(root, "profiles").apply { mkdirs() }
    private val indexFile = File(profileDir, "index.json")

    val runtimeFile = File(root, "runtime.yaml")

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun profiles(): List<ProfileMeta> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            JsonHolder.json.decodeFromString<ProfileIndex>(indexFile.readText()).items
        }.getOrDefault(emptyList())
    }

    private fun saveProfiles(items: List<ProfileMeta>) {
        indexFile.writeText(JsonHolder.json.encodeToString(ProfileIndex(items)))
    }

    fun importFromUrl(url: String, name: String? = null): ProfileMeta {
        val result = download(url)
        val meta = importFromText(result.body, name ?: nameFromUrl(url))
            .copy(
                source = "url",
                url = url,
                trafficTotal = result.userInfo?.trafficTotal ?: 0L,
                trafficUsed = result.userInfo?.trafficUsed ?: 0L,
                expireAt = result.userInfo?.expireAt ?: 0L,
            )
        saveProfiles(profiles().map { if (it.id == meta.id) meta else it })
        return meta
    }

    /** 重新下载订阅：配置与用量一起更新。 */
    fun refreshProfile(id: String): ProfileMeta {
        val meta = profiles().firstOrNull { it.id == id } ?: error("配置不存在")
        if (meta.url.isBlank()) error("该配置不是订阅，无法刷新")

        val result = download(meta.url)
        val file = File(profileDir, "$id.yaml")
        file.writeText(result.body)

        val updated = meta.copy(
            // 订阅名按 URL 重新推导一次：老版本会把 /feed/<32位hash> 的末段直接当名字，
            // 用户看到的是一串乱码。刷新即修正，不用重新导入（重新导入要回去找机场要链接）。
            name = if (meta.source == "url") nameFromUrl(meta.url) else meta.name,
            updatedAt = System.currentTimeMillis(),
            sizeBytes = file.length(),
            // 机场这次没返回用量头，就保留上次的值，不要清零
            trafficTotal = result.userInfo?.trafficTotal ?: meta.trafficTotal,
            trafficUsed = result.userInfo?.trafficUsed ?: meta.trafficUsed,
            expireAt = result.userInfo?.expireAt ?: meta.expireAt,
        )
        saveProfiles(profiles().map { if (it.id == id) updated else it })
        return updated
    }

    private fun nameFromUrl(url: String): String {
        val seg = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
        // 订阅地址末段经常是无意义的通用词（/api/v1/client/subscribe → "subscribe"），
        // 拿它当名字用户根本分不清是哪个机场。这类词直接跳过，退到域名。
        val generic = setOf(
            "subscribe", "sub", "api", "client", "link", "links", "clash",
            "v1", "v2", "get", "download", "subscription", "feed", "profile",
        )
        if (seg.isNotBlank() && seg.length <= 40 &&
            seg.lowercase() !in generic && !looksLikeRandomId(seg)
        ) {
            return seg
        }

        // 退到机场域名主体：https://webget.yfjc.xyz/api/... → "yfjc"
        val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty()
        val parts = host.split('.').filter { it.isNotBlank() }
        if (parts.size >= 2) {
            val name = parts[parts.size - 2]
            if (name.length >= 2 && name.lowercase() !in generic && !looksLikeRandomId(name)) {
                return name
            }
        }

        val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date())
        return "订阅 $stamp"
    }

    /**
     * 判断一段路径是不是无意义的随机 ID。
     *
     * 机场常见的订阅地址是 `/feed/<32位hash>`、`/api/v1/client/subscribe?token=<uuid>`，
     * 这类末段直接拿来当订阅名，用户看到的是一串乱码，完全分不清是哪个机场。
     * 识别出来后回退到域名主体（如 xm-pass.one → xm-pass）。
     */
    private fun looksLikeRandomId(seg: String): Boolean {
        val s = seg.trim()
        if (s.isEmpty()) return false
        // 纯十六进制长串：MD5 / SHA 截断 / 订阅 ID
        if (s.matches(Regex("(?i)^[0-9a-f]{16,}$"))) return true
        // 标准 UUID
        if (s.matches(Regex("(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"))) {
            return true
        }
        // 纯数字长串
        if (s.matches(Regex("^\\d{8,}$"))) return true
        // 长且无分隔符的字母数字混排（如 52574b2852dc4da8d4a4f045753ada71）
        if (s.length >= 20 && s.none { it == '-' || it == '_' }) {
            val digits = s.count { it.isDigit() }
            // 数字占比高、又没有常见分隔，基本可以断定是随机串而不是人起的名字
            if (digits * 100 / s.length >= 30) return true
        }
        return false
    }

    /** 下载结果：归一化后的配置 + 可选的用量信息。 */
    private data class DownloadResult(
        val body: String,
        val userInfo: UserInfoParser.UserInfo?,
    )

    /**
     * 下载并归一化成 Clash 配置，同时解析订阅用量。
     *
     * 输入可以是任何订阅地址：Clash YAML、base64 订阅、分享链接列表。
     */
    private fun download(url: String): DownloadResult {
        val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()

        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("订阅下载失败：HTTP ${resp.code}")

            // 机场通常在响应头带 subscription-userinfo
            val userInfo = UserInfoParser.parse(resp.header("subscription-userinfo"))

            val body = resp.body?.string() ?: error("订阅内容为空")
            val config = SubscriptionConverter.toClash(body) ?: body
            if (!looksLikeClash(config)) {
                error(
                    "订阅内容认不出来：既不是 Clash 配置，也没解析出可用节点。\n" +
                        "支持：Clash YAML、base64 订阅、ss/vmess/trojan/vless/hysteria2 链接",
                )
            }
            DownloadResult(config, userInfo)
        }
    }

    private fun looksLikeClash(text: String): Boolean {
        val head = text.take(8000)
        return head.contains("proxies:") || head.contains("proxy-groups:") ||
            head.contains("proxy-providers:") || head.contains("mixed-port:")
    }

    fun importFromText(text: String, name: String): ProfileMeta {
        val id = UUID.randomUUID().toString().take(8)
        val file = File(profileDir, "$id.yaml")
        file.writeText(text)
        val meta = ProfileMeta(
            id = id,
            name = name,
            source = "local",
            updatedAt = System.currentTimeMillis(),
            sizeBytes = file.length(),
        )
        saveProfiles(profiles() + meta)
        return meta
    }

    fun deleteProfile(id: String) {
        File(profileDir, "$id.yaml").delete()
        saveProfiles(profiles().filterNot { it.id == id })
    }

    fun activate(id: String): File {
        val src = File(profileDir, "$id.yaml")
        require(src.exists()) { "配置不存在" }
        runtimeFile.writeText(src.readText())
        return runtimeFile
    }

    fun ensureRuntimeConfig(): File {
        if (!runtimeFile.exists() || runtimeFile.length() == 0L) {
            runtimeFile.writeText(DEFAULT_CONFIG)
        }
        return runtimeFile
    }

    fun validate(path: String): String? = Core.testConfig(path)

    companion object {
        private const val USER_AGENT = "clash.meta"

        val DEFAULT_CONFIG = """
            # 穿云 · 默认配置
            mixed-port: 7890
            allow-lan: false
            mode: rule
            log-level: info
            ipv6: false

            proxies:
              - name: 直连
                type: direct

            proxy-groups:
              - name: 节点选择
                type: select
                proxies:
                  - 直连

            # 用 MATCH 兜底，不用 GEOIP —— 后者需要 GeoIP.dat，
            # 首次启动会同步下载，网络不好时会阻塞内核启动。
            rules:
              - MATCH,节点选择
        """.trimIndent()
    }
}