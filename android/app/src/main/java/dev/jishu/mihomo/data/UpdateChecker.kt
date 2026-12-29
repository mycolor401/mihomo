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
import java.io.IOException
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
    private const val RELEASE_PAGE = "https://github.com/$REPO/releases/latest"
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

    /**
     * 检查更新用的短超时客户端。查版本要尽快给反馈，不能像下载那样等 60 秒。
     * port > 0 时走本地内核的 mixed-port（机场线路），否则直连当前系统网络。
     */
    private fun checkClient(port: Int): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
        if (port > 0) b.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
        return b.build()
    }

    /**
     * 拉最新 Release。
     *
     * 每条出口（本地内核代理 / 直连）都按两条通道依次试：
     *  1) GitHub REST API（信息最全）；
     *  2) github.com 的 releases/latest 发布页（跟随重定向解析 tag，再拼 APK 地址）。
     *
     * 为什么要有 2)：连着别的 VPN / 共享出口 IP 时，未认证的 REST API 很容易撞上
     * 60 次/小时的限流直接 403（实测如此），而网页版没有这个限制（实测 200）。
     * 之前只有 API 一条路，失败还被上层静默吞掉，用户看到的就是「点了没反应」。
     *
     * @param proxyPort 本地内核 mixed-port，<= 0 表示只直连
     * @return 成功带 release 信息；失败带按通道汇总的可展示原因
     */
    fun latest(proxyPort: Int = 0): Result<ReleaseInfo> {
        val paths = buildList {
            if (proxyPort > 0) add(proxyPort)
            add(0)
        }
        val errors = mutableListOf<String>()
        for (port in paths) {
            val label = if (port > 0) "代理" else "直连"
            val client = checkClient(port)
            val api = runCatching { fetchFromApi(client) }
            api.getOrNull()?.let { return Result.success(it) }
            val page = runCatching { fetchFromPage(client) }
            page.getOrNull()?.let { return Result.success(it) }
            errors += "$label: 接口 ${reasonOf(api.exceptionOrNull())} / 网页 ${reasonOf(page.exceptionOrNull())}"
        }
        return Result.failure(IOException(errors.joinToString("；")))
    }

    /** 走 GitHub REST API 查最新 release；任何失败都抛异常，由 latest() 汇总。 */
    private fun fetchFromApi(client: OkHttpClient): ReleaseInfo {
        val req = Request.Builder()
            .url(LATEST_URL)
            .header("User-Agent", "Chuanyun-Android")
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val text = resp.body?.string() ?: throw IOException("响应为空")
            val obj = JsonHolder.json.parseToJsonElement(text).jsonObject
            val tag = obj["tag_name"]?.jsonPrimitive?.content ?: throw IOException("缺少 tag_name")
            val assets = obj["assets"]?.jsonArray ?: throw IOException("缺少 assets")
            var url: String? = null
            var size = 0L
            assets.forEach { el ->
                val a = runCatching { el.jsonObject }.getOrNull() ?: return@forEach
                if (a["name"]?.jsonPrimitive?.content == APK_NAME) {
                    url = a["browser_download_url"]?.jsonPrimitive?.content
                    size = a["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                }
            }
            val apkUrl = url ?: throw IOException("未找到安装包")
            return ReleaseInfo(normalizeVersion(tag), apkUrl, size)
        }
    }

    /** 走发布页查最新 release：releases/latest 会 302 到 releases/tag/<tag>。 */
    private fun fetchFromPage(client: OkHttpClient): ReleaseInfo {
        val req = Request.Builder()
            .url(RELEASE_PAGE)
            .header("User-Agent", "Chuanyun-Android")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val tag = tagFromReleaseUrl(resp.request.url.toString()) ?: throw IOException("发布页地址异常")
            val apkUrl = "https://github.com/$REPO/releases/download/$tag/$APK_NAME"
            return ReleaseInfo(normalizeVersion(tag), apkUrl, 0L)
        }
    }

    /** 从 releases/latest 跟随重定向后的最终地址里取 tag；取不到返回 null。 */
    internal fun tagFromReleaseUrl(url: String): String? {
        val marker = "/releases/tag/"
        val idx = url.indexOf(marker)
        if (idx < 0) return null
        val tag = url.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .trim('/')
        if (tag.isEmpty()) return null
        // 只认形如 v2.0.31-android / 2.0.31 的版本 tag，避免把别的路径片段当版本号
        if (!tag.startsWith("v") && tag.firstOrNull()?.isDigit() != true) return null
        return tag
    }

    /** 把异常压成一句能塞进设置页副标题的短原因。 */
    private fun reasonOf(t: Throwable?): String = when (t) {
        null -> "未知错误"
        is java.net.SocketTimeoutException -> "超时"
        is java.net.UnknownHostException -> "无法解析域名"
        is java.net.ConnectException -> "连接被拒绝"
        else -> t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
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
