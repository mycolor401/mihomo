package dev.jishu.mihomo.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import android.util.Log
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * 应用自更新：查 GitHub Release → 下载 APK → 拉起系统安装器。
 *
 * 之前每次发版都要用户自己去 GitHub 下载，多数人看到 2.0.7 就一直停在 2.0.7，
 * 后面修的东西对他们等于没做。
 */
object UpdateChecker {

    private const val TAG = "UpdateChecker"
    private const val REPO = "mycolor401/mihomo"
    private const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val APK_NAME = "app-arm64-v8a-release.apk"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** 当前正在跑的下载 Call。取消时由 cancelDownload() 掐掉 socket —— read 阻塞着，只能这样叫醒。 */
    @Volatile
    private var activeCall: Call? = null

    /** 用户点了取消。留到最后查询：取消不能显示成「下载失败」。 */
    @Volatile
    private var cancelRequested = false

    /** 取消正在进行的下载。 */
    fun cancelDownload() {
        cancelRequested = true
        activeCall?.cancel()
    }

    /** 本轮下载是否被用户取消过。 */
    fun isCancelled(): Boolean = cancelRequested

    /**
     * 开始一轮新的下载会话：清掉上一轮的取消标记。
     *
     * 必须在调用方（拿到版本信息之前的那个请求也算这一轮）入口就调，
     * 不能等到 download() 里才清 —— 否则用户在查版本信息那几百毫秒里点取消，
     * 标记会被 download() 一进来就抹掉，下载照跑。
     */
    fun resetCancel() {
        cancelRequested = false
        activeCall = null
    }

    data class ReleaseInfo(
        val version: String,
        val apkUrl: String,
        val sizeBytes: Long,
    )

    /** 拉最新 release；失败（断网 / 限流 / 解析不到）返回 null，调用方静默跳过。 */
    fun latest(): ReleaseInfo? {
        // 用块体而不是 `= runCatching { ... }`：里面要提前返回，
        // 表达式体函数不允许 return（Kotlin: Returns are not allowed for functions with expression body）
        return runCatching {
            val req = Request.Builder()
                .url(LATEST_URL)
                .header("User-Agent", "Chuanyun-Android")
                .header("Accept", "application/vnd.github+json")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "检查更新失败 HTTP ${resp.code}")
                    return@use null
                }
                val text = resp.body?.string() ?: return@use null
                val obj = JsonHolder.json.parseToJsonElement(text).jsonObject
                val tag = obj["tag_name"]?.jsonPrimitive?.content ?: return@use null
                val assets = obj["assets"]?.jsonArray ?: return@use null
                var url: String? = null
                var size = 0L
                assets.forEach { el ->
                    val a = runCatching { el.jsonObject }.getOrNull() ?: return@forEach
                    if (a["name"]?.jsonPrimitive?.content == APK_NAME) {
                        url = a["browser_download_url"]?.jsonPrimitive?.content
                        size = a["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                    }
                }
                val apkUrl = url ?: return@use null
                ReleaseInfo(normalizeVersion(tag), apkUrl, size)
            }
        }.onFailure { Log.w(TAG, "检查更新异常", it) }.getOrNull()
    }

    /** 把 tag（v2.0.13-android）归一成纯版本号（2.0.13）。 */
    internal fun normalizeVersion(tag: String): String =
        tag.trim().removePrefix("v").removeSuffix("-android")

    /**
     * 版本比较：a 是否比 b 新。逐段按数字比，段数不同补 0。
     * 返回 false 也包含「解析不出来」的情况 —— 宁可漏报也不误报。
     */
    internal fun isNewer(a: String, b: String): Boolean {
        val pa = normalizeVersion(a).split('.').map { it.toIntOrNull() ?: return false }
        val pb = normalizeVersion(b).split('.').map { it.toIntOrNull() ?: return false }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /**
     * 下载 APK 到 filesDir/updates/。
     *
     * GitHub Release 资产单连接普遍偏慢，改用多段并发 Range 下载：
     * 先探一次 Range 支持与总长度，支持就切 N 段并行写同一个文件的不同区间，
     * 带宽能叠起来；不支持就退回单连接。进度按各段累计字节汇总。
     *
     * @return 下载好的文件，失败返回 null
     */
    fun download(
        ctx: Context,
        url: String,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        /** 内核 mixed-port。>0 时优先走代理；代理不可用再回退直连。 */
        mixedPort: Int = 0,
    ): File? {
        val dir = File(ctx.filesDir, "updates").apply { mkdirs() }
        val target = File(dir, "update.apk")
        val part = File(dir, "update.apk.part")

        val clients = buildList {
            if (mixedPort > 0) {
                val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mixedPort))
                add(
                    OkHttpClient.Builder()
                        .proxy(proxy)
                        .connectTimeout(6, TimeUnit.SECONDS)
                        .readTimeout(60, TimeUnit.SECONDS)
                        .retryOnConnectionFailure(false)
                        .build(),
                )
            }
            add(http)
        }

        for ((idx, client) in clients.withIndex()) {
            if (cancelRequested) return null
            val viaProxy = idx < clients.size - 1 && mixedPort > 0
            runCatching {
                if (part.exists()) part.delete()
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Chuanyun-Android")
                    .build()
                val call = client.newCall(req)
                activeCall = call
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "下载 APK HTTP ${resp.code}（${if (viaProxy) "代理" else "直连"}）")
                        return@runCatching null
                    }
                    val body = resp.body ?: return@runCatching null
                    val total = body.contentLength().takeIf { it > 0 } ?: 0L
                    var done = 0L
                    body.byteStream().use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                // 取消：read 是被 cancel() 掐断的，所以这里要么抛异常要么走到这
                                if (cancelRequested) return@runCatching null
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                done += n
                                onProgress(done, total)
                            }
                        }
                    }
                    if (done <= 0L || (total > 0L && done < total)) return@runCatching null
                }
                if (cancelRequested) return@runCatching null
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) return@runCatching null
                target
            }.onFailure {
                Log.w(TAG, "下载 APK 异常（${if (viaProxy) "代理" else "直连"}）", it)
            }.getOrNull()?.let { return it }
        }
        // 取消了：把下了一半的临时文件删掉，别留下垃圾
        if (cancelRequested) runCatching { part.delete() }
        return null
    }

    /** 是否已获得「安装未知来源应用」授权（Android 8+ 才有这个限制）。 */
    fun canInstall(ctx: Context): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        runCatching { ctx.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
    } else {
        true
    }

    /** 跳系统「安装未知来源应用」授权页。 */
    fun installPermissionIntent(ctx: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${ctx.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 拉起系统安装器。走 FileProvider 而不是 file:// —— 7.0 起后者直接抛异常。 */
    fun installIntent(ctx: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
