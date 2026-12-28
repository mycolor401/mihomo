package dev.jishu.mihomo.data

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * geo 数据管理：GeoSite.dat + geoip.metadb。
 *
 * 为什么不打包进 APK：两份加起来约 12MB，APK 会从 40MB 撑到 52MB，
 * 而且规则天天在变，打包那一刻就开始落伍。改成后台按需下载，
 * 既不撑包体，又能保持最新。
 *
 * 文件名必须和内核 constant/path.go 里查找的完全一致：
 *   GeoSite() 找 "GeoSite.dat"
 *   MMDB()    找 "Country.mmdb" / "geoip.db" / "geoip.metadb"
 *
 * 注意：这里只下 geoip.metadb、不下 GeoIP.dat，所以 mobile 层 buildConfig
 * 强制 geodata-mode=false 与之对齐。两边改一处必须同步另一处，否则
 * GEOIP 规则会因「判断的文件永远不存在」被永久剥离。
 */
object GeoDataManager {

    private const val TAG = "GeoData"

    private const val BASE =
        "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest"

    /** 文件名 → 下载地址。缺任何一个，对应类型的规则都会被 stripGeoRules 剥掉。 */
    private val FILES = listOf(
        "GeoSite.dat" to "$BASE/geosite.dat",
        "geoip.metadb" to "$BASE/geoip.metadb",
    )

    /** 文件超过这个天数视为过期，重新下载。 */
    private const val STALE_DAYS = 7L
    private const val STALE_MS = STALE_DAYS * 24 * 3600 * 1000L

    /**
     * 每轮重试前的等待（毫秒）。ensure() 在 IO 线程跑，sleep 不堵 UI。
     *
     * 为什么要重试：ensure 在 App 启动时跑，此时内核可能还没装载完、
     * 代理端口还没通，第一轮走代理必然失败；直连 GitHub 在国内又大概率
     * 失败。退避几轮等内核起来再走代理，成功率比单次直连高得多。
     * 全部失败也不致命 —— 下次启动还会再试，规则剥离只是临时措施。
     */
    private val RETRY_DELAYS_MS = longArrayOf(0L, 10_000L, 30_000L)

    private val directHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** 走内核 mixed-port 的客户端；代理没起来时快速失败，别拖住重试节奏。 */
    private fun proxyHttp(mixedPort: Int): OkHttpClient =
        OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mixedPort)))
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()

    /**
     * 确保 geo 文件都在且不过期。
     *
     * @param mixedPort 内核 mixed-port，>0 时优先走代理下载、失败回退直连；
     *                  传 0 表示只直连。
     * @return true 表示确实下载了新文件（调用方据此决定要不要重载配置），
     *         false 表示文件本来就有且是新的，或全部下载失败。
     */
    fun ensure(homeDir: File, mixedPort: Int = 0): Boolean {
        // 代理优先、直连兜底，和 UpdateChecker 下载 APK 的策略一致
        val clients = buildList {
            if (mixedPort > 0) add(proxyHttp(mixedPort) to "代理")
            add(directHttp to "直连")
        }

        var downloaded = false
        for ((round, delayMs) in RETRY_DELAYS_MS.withIndex()) {
            val missing = FILES.filter { (name, _) -> !isFresh(File(homeDir, name)) }
            if (missing.isEmpty()) break
            if (delayMs > 0) {
                Log.i(TAG, "geo 数据还缺 ${missing.size} 个文件，${delayMs / 1000}s 后第 ${round + 1} 轮重试")
                runCatching { Thread.sleep(delayMs) }
            }
            missing.forEach { (name, url) ->
                val target = File(homeDir, name)
                val ok = clients.any { (client, via) ->
                    download(client, url, target).also { success ->
                        if (!success) Log.w(TAG, "下载 $name 失败（$via）")
                    }
                }
                if (ok) downloaded = true
            }
        }
        return downloaded
    }

    private fun isFresh(f: File): Boolean {
        if (!f.exists() || f.length() <= 0L) return false
        return System.currentTimeMillis() - f.lastModified() < STALE_MS
    }

    /**
     * 下载到临时文件再原子改名 —— 直接写目标文件的话，
     * 下载一半断网会留下一个半截的 dat，内核读到会直接解析失败。
     */
    private fun download(client: OkHttpClient, url: String, target: File): Boolean {
        // 块体函数而不是 `= runCatching { ... }`：里面有提前返回，
        // 表达式体函数不允许 return（Kotlin: Returns are not allowed for functions with expression body）
        return runCatching {
            val tmp = File(target.parentFile, target.name + ".tmp")
            val req = Request.Builder().url(url).header("User-Agent", "Chuanyun-Android").build()
            val ok = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "下载 ${target.name} 失败：HTTP ${resp.code}")
                    return@use false
                }
                val body = resp.body ?: return@use false
                tmp.outputStream().use { out -> body.byteStream().copyTo(out) }
                true
            }
            if (!ok) return@runCatching false
            if (tmp.length() <= 0L) {
                tmp.delete()
                return@runCatching false
            }
            // 原子替换：老文件先删，再把 tmp 改名过去
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return@runCatching false
            }
            Log.i(TAG, "geo 已更新：${target.name} (${target.length() / 1024} KB)")
            true
        }.onFailure { Log.w(TAG, "下载 $url 异常", it) }.getOrDefault(false)
    }
}
