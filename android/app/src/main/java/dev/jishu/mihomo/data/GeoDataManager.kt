package dev.jishu.mihomo.data

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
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

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * 确保 geo 文件都在且不过期。
     *
     * @return true 表示确实下载了新文件（调用方据此决定要不要重载配置），
     *         false 表示文件本来就有且是新的。
     */
    fun ensure(homeDir: File): Boolean {
        var downloaded = false
        FILES.forEach { (name, url) ->
            val target = File(homeDir, name)
            if (isFresh(target)) return@forEach
            if (download(url, target)) downloaded = true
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
    private fun download(url: String, target: File): Boolean {
        // 块体函数而不是 `= runCatching { ... }`：里面有提前返回，
        // 表达式体函数不允许 return（Kotlin: Returns are not allowed for functions with expression body）
        return runCatching {
            val tmp = File(target.parentFile, target.name + ".tmp")
            val req = Request.Builder().url(url).header("User-Agent", "Chuanyun-Android").build()
            val ok = http.newCall(req).execute().use { resp ->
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
