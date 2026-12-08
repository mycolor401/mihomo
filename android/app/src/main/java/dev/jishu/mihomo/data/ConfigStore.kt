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
 * 配置仓库：负责订阅下载、配置落盘、生成运行配置。
 *
 * 生成运行配置的原则：保留订阅原文，不在 Kotlin 侧改写 YAML 结构；
 * controller / tun / dns 段的注入统一由 Go 侧完成（见 mobile/mobile.go）。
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
        val body = download(url)
        val meta = importFromText(body, name ?: nameFromUrl(url))
            .copy(source = "url", url = url)
        saveProfiles(profiles().map { if (it.id == meta.id) meta else it })
        return meta
    }

    /** 重新下载已有订阅并覆盖本地文件（自动更新与手动刷新共用）。 */
    fun refreshProfile(id: String): ProfileMeta {
        val meta = profiles().firstOrNull { it.id == id } ?: error("配置不存在")
        if (meta.url.isBlank()) error("该配置不是订阅，无法刷新")

        val file = File(profileDir, "$id.yaml")
        file.writeText(download(meta.url))

        val updated = meta.copy(updatedAt = System.currentTimeMillis(), sizeBytes = file.length())
        saveProfiles(profiles().map { if (it.id == id) updated else it })
        return updated
    }

    /**
     * 从 URL 推一个可读名字：去掉查询串，取最后一段；
     * 拿不到就用时间戳，保证列表里永远有名字可显示。
     */
    private fun nameFromUrl(url: String): String {
        val seg = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
        if (seg.isNotBlank() && seg.length <= 40) return seg
        val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date())
        return "订阅 $stamp"
    }

    private fun download(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        val body = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("订阅下载失败：HTTP ${resp.code}")
            resp.body?.string() ?: error("订阅内容为空")
        }
        // 不是 Clash 配置就别往下走，否则用户看到的是“导入成功但没节点”
        if (!looksLikeClash(body)) {
            error("订阅内容不是 Clash 配置（缺 proxies/rules 等字段），可能是 base64 或其它客户端格式")
        }
        return body
    }

    private fun looksLikeClash(text: String): Boolean {
        val head = text.take(6000)
        return head.contains("proxies:") || head.contains("proxy-groups:") ||
            head.contains("proxy-providers:") || head.contains("rules:") ||
            head.contains("mixed-port:")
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

    /** 把某个配置复制为运行配置。 */
    fun activate(id: String): File {
        val src = File(profileDir, "$id.yaml")
        require(src.exists()) { "配置不存在" }
        runtimeFile.writeText(src.readText())
        return runtimeFile
    }

    /** 启动前确保有可用的运行配置。 */
    fun ensureRuntimeConfig(): File {
        if (!runtimeFile.exists() || runtimeFile.length() == 0L) {
            runtimeFile.writeText(DEFAULT_CONFIG)
        }
        return runtimeFile
    }

    fun validate(path: String): String? = Core.testConfig(path)

    companion object {
        private const val USER_AGENT = "mihomo-android/1.0 (clash-meta)"

        /** 首次启动的兜底配置：只有直连与拒绝，用来验证链路是否正常。 */
        val DEFAULT_CONFIG = """
            # Mihomo Android 默认配置
            # 导入机场订阅后可在「订阅」里替换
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

            rules:
              - GEOIP,CN,直连
              - MATCH,直连
        """.trimIndent()
    }
}
