package dev.jishu.mihomo.data

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.UUID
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
     * 单个 geo 文件的最低合理大小。两份文件都是 MB 级（合计约 12MB），
     * 小于这个数的基本是错误页 / 半截文件，宁可判定失败保留旧文件，
     * 也不能拿它覆盖还能用的旧数据。
     */
    private const val MIN_BYTES = 512L * 1024L

    /**
     * 每轮重试前的等待（毫秒）。ensure() 在 IO 线程跑，sleep 不堵 UI。
     *
     * 为什么要重试：ensure 在 App 启动时跑，此时内核可能还没装载完、
     * 代理端口还没通，第一轮走代理必然失败；直连 GitHub 在国内又大概率
     * 失败。退避几轮等内核起来再走代理，成功率比单次直连高得多。
     * 全部失败也不致命 —— 下次启动还会再试，规则剥离只是临时措施。
     */
    private val RETRY_DELAYS_MS = longArrayOf(0L, 10_000L, 30_000L, 60_000L)

    /**
     * 进程级单飞锁：启动时与连接成功后都可能触发 ensure，
     * 并发跑两份会重复下载、互相覆盖临时文件。后来者在这里排队，
     * 等先跑完再进来时文件已是新的，直接返回 false（合并成一次）。
     */
    private val ensureLock = Any()

    private val directHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        // callTimeout 是整次请求的总上限：readTimeout 只管单次读停滞，
        // 细水长流式地慢速传输能拖无限久，把重试节奏和 IO 线程一起拖死。
        // geoip.metadb 有 8.6MB：原来 180 秒要求 >48KB/s 才下得完，
        // 给了 300 秒（>29KB/s 即可）避免慢网下反复超时永远缺 geo 数据。
        .callTimeout(300, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** 走内核 mixed-port 的客户端；代理没起来时快速失败，别拖住重试节奏。 */
    private fun proxyHttp(mixedPort: Int): OkHttpClient =
        OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mixedPort)))
            .connectTimeout(6, TimeUnit.SECONDS)
            // geoip.metadb 8.6MB / geosite.dat 4.4MB，45 秒要求 >190KB/s 才下得完，
            // 机场限速或晚高峰经常卡在 100KB/s 左右 → 永远超时失败 → GEOIP/GEOSITE
            // 规则被剥掉、规则模式分流失效。放宽到 120 秒（>72KB/s 即可）。
            .readTimeout(90, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()

    /**
     * 确保 geo 文件都在且不过期。
     *
     * @param mixedPort 取内核 mixed-port 的 lambda，每轮重试前重新读：
     *                  内核可能在重试间隔里才起来、或用户中途改了端口，
     *                  进来时读到的旧值用到底只会连错端口。
     *                  返回值不在 1024..65535 内视为无代理，只走直连。
     * @return true 表示确实下载了新文件（调用方据此决定要不要重载配置），
     *         false 表示文件本来就有且是新的，或全部下载失败。
     */
    fun ensure(homeDir: File, mixedPort: () -> Int = { 0 }): Boolean =
        synchronized(ensureLock) { ensureLocked(homeDir, mixedPort) }

    private fun ensureLocked(homeDir: File, mixedPort: () -> Int): Boolean {
        var downloaded = false
        // 代理客户端按端口缓存：每轮新建 OkHttpClient 会白白起一堆线程池
        var proxyClient: OkHttpClient? = null
        var proxyClientPort = 0
        // 代理连续整轮失败的轮数。第一轮失败很正常（内核还没起来），
        // 连着两轮都失败基本是端口不对 / 内核没在听，后续轮次直接跳过代理，
        // 别每轮都先白等一次代理超时再轮到直连
        var proxyFailedRounds = 0

        for ((round, delayMs) in RETRY_DELAYS_MS.withIndex()) {
            val missing = FILES.filter { (name, _) -> !isFresh(File(homeDir, name)) }
            if (missing.isEmpty()) break
            if (delayMs > 0) {
                Log.i(TAG, "geo 数据还缺 ${missing.size} 个文件，${delayMs / 1000}s 后第 ${round + 1} 轮重试")
                try {
                    Thread.sleep(delayMs)
                } catch (e: InterruptedException) {
                    // 被打断就收手，别把中断标记吞掉假装无事发生
                    Thread.currentThread().interrupt()
                    return downloaded
                }
            }

            // 每轮重读端口并校验：1024 以下要 root、65535 以上无效，
            // 非法值多半是 prefs 还没写好 / 被改坏了，走直连兜底
            val port = runCatching { mixedPort() }.getOrDefault(0)
            val proxy: OkHttpClient? = when {
                port !in 1024..65535 -> null
                proxyFailedRounds >= 2 -> {
                    Log.w(TAG, "代理已连续 $proxyFailedRounds 轮失败，本轮跳过代理只走直连")
                    null
                }
                else -> {
                    if (proxyClient == null || proxyClientPort != port) {
                        proxyClient = proxyHttp(port)
                        proxyClientPort = port
                    }
                    proxyClient
                }
            }

            var proxyAttempted = false
            var proxySucceeded = false
            missing.forEach { (name, url) ->
                val target = File(homeDir, name)
                // 代理优先、直连兜底，和 UpdateChecker 下载 APK 的策略一致
                var ok = false
                if (proxy != null) {
                    proxyAttempted = true
                    ok = download(proxy, url, target)
                    if (ok) proxySucceeded = true else Log.w(TAG, "下载 $name 失败（代理）")
                }
                if (!ok) {
                    ok = download(directHttp, url, target)
                    if (!ok) Log.w(TAG, "下载 $name 失败（直连）")
                }
                if (ok) downloaded = true
            }
            if (proxyAttempted) {
                proxyFailedRounds = if (proxySucceeded) 0 else proxyFailedRounds + 1
            }
        }
        return downloaded
    }

    private fun isFresh(f: File): Boolean {
        if (!f.exists() || f.length() < MIN_BYTES) return false
        val ageMs = System.currentTimeMillis() - f.lastModified()
        // mtime 在未来（系统时间被改过 / 文件时间戳异常）判不新鲜：
        // 不然 ageMs 为负、永远小于 STALE_MS，这份文件就再也不会更新了
        return ageMs in 0 until STALE_MS
    }

    /**
     * 下载到临时文件、校验通过后再替换目标 —— 直接写目标文件的话，
     * 下载一半断网会留下一个半截的 dat，内核读到会直接解析失败。
     * 校验不通过时旧文件原样保留，绝不覆盖。
     */
    private fun download(client: OkHttpClient, url: String, target: File): Boolean {
        // 临时文件带唯一后缀：固定名的话，进程被杀留下的残留、
        // 或万一有别的下载在跑，都会写进同一个文件互相污染
        val tmp = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            val req = Request.Builder().url(url).header("User-Agent", "Chuanyun-Android").build()
            val ok = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "下载 ${target.name} 失败：HTTP ${resp.code}")
                    return@use false
                }
                val body = resp.body ?: return@use false
                val expected = body.contentLength()
                val copied = tmp.outputStream().use { out ->
                    val n = body.byteStream().copyTo(out)
                    out.flush()
                    // 落盘后再改名：不 sync 的话掉电/进程被杀可能留下一个
                    // 目录项已更新、内容却没写完的文件，内核读到就是坏数据。
                    // sync 失败只记日志，不因此丢弃一份已完整下载的文件
                    runCatching { out.fd.sync() }
                        .onFailure { Log.w(TAG, "同步 ${target.name} 临时文件失败", it) }
                    n
                }
                // 字节数对不上 Content-Length = 传输被截断，文件不可信。
                // gzip 时 contentLength 是压缩后长度、读出来的是解压后长度，
                // 两者天然对不上，这种情况跳过长度校验（只看最低大小）
                val encoding = resp.header("Content-Encoding")
                if (expected > 0 && (encoding == null || encoding.equals("identity", true)) &&
                    copied != expected
                ) {
                    Log.w(TAG, "下载 ${target.name} 字节数不符：期望 $expected，实际 $copied")
                    return@use false
                }
                if (copied < MIN_BYTES) {
                    Log.w(TAG, "下载 ${target.name} 过小（$copied 字节），疑似错误页，丢弃")
                    return@use false
                }
                true
            }
            if (!ok) return false
            if (!replaceFile(tmp, target)) return false
            Log.i(TAG, "geo 已更新：${target.name} (${target.length() / 1024} KB)")
            return true
        } catch (t: Throwable) {
            Log.w(TAG, "下载 $url 异常", t)
            return false
        } finally {
            // 成功时 tmp 已改名成 target，这个路径不存在，delete 是空操作
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    /**
     * 用 tmp 覆盖 target，全程不先删旧文件。
     *
     * 之前是「删旧 → 改名」：两步之间进程被杀 / 改名失败，旧文件就没了，
     * GEOIP/GEOSITE 规则只能等下次下载成功才回来。
     * 同目录 rename 在 Android（Linux rename 系统调用）上是原子覆盖；
     * 万一 rename 不肯覆盖已存在文件，退到 backup 方案：
     * 旧文件先改名留底，tmp 就位成功再删底，失败把旧文件改回来。
     */
    private fun replaceFile(tmp: File, target: File): Boolean {
        if (tmp.renameTo(target)) return true
        if (!target.exists()) {
            Log.w(TAG, "替换 ${target.name} 失败：rename 不成功且旧文件不存在")
            return false
        }
        val backup = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.bak")
        if (!target.renameTo(backup)) {
            Log.w(TAG, "替换 ${target.name} 失败：旧文件改名留底不成功")
            return false
        }
        if (tmp.renameTo(target)) {
            runCatching { backup.delete() }
            return true
        }
        // 新文件没就位，把旧文件恢复原名，别让 geo 数据凭空消失
        if (!backup.renameTo(target)) {
            Log.e(TAG, "恢复 ${target.name} 旧文件失败，备份留在 ${backup.name}")
        }
        return false
    }
}
