package dev.jishu.mihomo.vpn

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import dev.jishu.mihomo.MihomoApplication
import dev.jishu.mihomo.R
import dev.jishu.mihomo.core.Core
import dev.jishu.mihomo.core.PortPicker
import dev.jishu.mihomo.data.ConfigStore
import dev.jishu.mihomo.data.Prefs
import dev.jishu.mihomo.data.autoRebuildDelayMs
import dev.jishu.mihomo.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * VPN 前台服务：本 App 唯一「建网」的地方。
 *
 * 断开 ≠ 停内核：断开时降级成「无 TUN 模式」重载一次，
 * 这样没连 VPN 也能在代理页看到节点、测速。
 *
 * 控制端口由 PortPicker 动态挑选：9090 是 Clash 系的默认端口，
 * 同时开着 Clash Meta 时会绑不上，表现为「内核就绪但没有任何节点」。
 */
class MihomoVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 底层网络监听：手机换网时自动把隧道重建一次 */
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** 当前隧道下面垫着的那个网络。同一个网络重复回调不算变化，不重建 */
    private var underlyingNetwork: Network? = null

    /** 去抖用的重建任务：换网回调会连着来好几次 */
    private var rebuildJob: Job? = null

    /**
     * 重建失败后的退避重试任务。
     *
     * 自动重建（换网 / 健康检查）单次失败不立刻 stopSelf：失败多半是
     * 新网络还没完全就绪、TUN fd 还没释放干净这类瞬时问题，
     * 等几秒重试大概率就好。用户主动断开 / 取消 / 重新连接时必须取消它，
     * 否则「点了断开，几秒后隧道自己回来」。
     */
    private var rebuildRetryJob: Job? = null

    /** 上次让内核归还内存的时刻，onTrimMemory 去抖用（系统会连着发好几档） */
    private val lastTrimAt = AtomicLong(0L)

    /**
     * 代理链路健康检查任务。活在服务自己的 scope 里，不在 ViewModel 里。
     *
     * 之前健康检查在 AppViewModel.pollLoop：Activity 被划掉 / 进程被厂商
     * 省电策略杀掉后，隧道死了没人重建，用户只能手动断开重连。搬进服务后
     * 只要前台服务还活着（或被 START_STICKY 拉起来重建隧道），自愈就在。
     */
    private var healthJob: Job? = null

    /** 健康检查连续失败次数，任一次成功立即清零。 */
    private var healthFailures = 0

    /**
     * 健康检查的 OkHttp 基础客户端，进程内复用一份。
     *
     * 之前每次探测都 new 一个 OkHttpClient：每个都带自己的连接池和
     * 线程池，30 秒一个地建、又不关，纯属浪费。探测时用 newBuilder()
     * 挂上当前代理端口，连接池/调度器与基础客户端共享。
     * callTimeout 给整次探测封顶：connect/read 各 4 秒挡不住
     * 重定向、慢速响应这类把总时长拖过健康检查间隔的情况。
     */
    private val healthHttp = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        // 不跟随重定向：探测目标 generate_204 本就直接回 204，
        // 若被中间层（机场劫持 / captive portal）302 到别处，
        // 跟过去拿到 200 会误判链路健康。3xx 就该算探测失败。
        .followRedirects(false)
        .build()


    /**
     * 用户主动断开中。挡住换网回调 / 健康检查触发的重建。
     *
     * 之前没有这个标志：点断开后 shutdown 在跑，但换网回调或健康检查刚好
     * 也在同一时刻触发 rebuildTunnel → 又建了一次 TUN，用户看到的就是
     * 「点了断开它还连着」。
     */
    @Volatile
    private var shuttingDown = false

    /** 建网/拆网互斥。换网回调、健康检查、用户点断开可能同时在 IO 线程池上跑。 */
    private val tunnelLock = Any()

    /**
     * 已 detachFd 但内核还没接管的 TUN fd。-1 = 没有。
     *
     * 为什么需要：establish() 一返回，系统就建好 tun0 并把 VPN 注册到系统了。
     * 之后如果内核没能接管这个 fd（比如 TUN 监听失败），fd 就既不在内核手里、
     * Kotlin 也没关 —— 泄漏的结果是 tun0 接口一直留着、系统认为 VPN 还连着，
     * 用户点断开也断不掉（状态栏 VPN 图标还在）。这里负责把它关掉。
     */
    private var detachedTunFd: Int = -1

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // 立刻置位（同步，不等协程调度）：先把重建的路堵死，再拆
                shuttingDown = true
                rebuildJob?.cancel()
                rebuildJob = null
                rebuildRetryJob?.cancel()
                rebuildRetryJob = null
                stopHealthWatch()
                scope.launch { shutdown() }
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                // 连接尚未建立就被取消：直接收尾，不建 TUN
                shuttingDown = true
                rebuildRetryJob?.cancel()
                rebuildRetryJob = null
                stopHealthWatch()
                scope.launch {
                    synchronized(tunnelLock) {
                        active = false
                        starting = false
                        // 建网途中取消：establish() 可能已经建出 tun0 并 detach 了 fd，
                        // 不关掉它 tun0 会一直留着、系统认为 VPN 还连着
                        closeDetachedTunFd()
                    }
                    stopForegroundCompat()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_REBUILD -> {
                // 健康检查判定链路已经死了：原地重建一次（不 stopSelf，保持前台）
                if (!shuttingDown) scope.launch { rebuildTunnel("健康检查失败") }
                return START_STICKY
            }
        }
        // 新的启动请求（含 START_STICKY 被系统重启）：清掉上一轮的断开标记。
        // 旧的重建重试作废：这次启动本身就是要建隧道，别让重试再插一脚
        shuttingDown = false
        rebuildRetryJob?.cancel()
        rebuildRetryJob = null
        startForegroundCompat()
        // 这次启动算不算「用户刚连上」：
        //  - 系统 START_STICKY 重启（intent 为 null）：隧道本来就在，接着算，不清零；
        //  - 带 keepSession 的启动（改 MTU / 分流后重建）：同理不算重新连接；
        //  - 其余（用户点连接 / 开机自启）：是一次新的会话，把计时归零。
        val keepSession = intent == null || intent.getBooleanExtra(EXTRA_KEEP_SESSION, false)
        scope.launch { runTunnel(userInitiated = !keepSession) }
        return START_STICKY
    }

    /**
     * @param userInitiated true = 用户主动连上（新会话，重置「已运行」计时）；
     *   false = 自动重建 / 内部重启（接着算，不清零）。
     *   故意不给默认值：两个调用点必须自己想清楚属于哪一种。
     * @param fromRebuild true = 自动重建路径。失败时不 stopForeground/stopSelf，
     *   保留前台服务让 rebuildTunnel 退避重试；用户主动连接失败则照旧收尾，
     *   把错误明确还给用户，而不是挂着一个「重连中」的僵尸服务。
     * @return 是否建网成功（提前返回也算 false，调用方结合 shuttingDown 判断）
     */
    private fun runTunnel(userInitiated: Boolean, fromRebuild: Boolean = false): Boolean {
        // 整段加锁：和 shutdown()/rebuildTunnel() 串行。
        // 否则「断开」和「换网重建」并发时，一边刚拆完另一边又把 TUN 建回来。
        synchronized(tunnelLock) {
        if (shuttingDown || active) return false
        // 先置位，再干活：这样 ViewModel 的 preloadCore / reloadWithoutTun
        // 在整个建网过程中都不会插进来写无 TUN 配置
        starting = true
        try {
            val prefs = Prefs(this)
            val config = ConfigStore(this).ensureRuntimeConfig()

            // 每次启动都重新挑端口：上一个客户端可能刚释放/刚占用了 9090
            val port = PortPicker.pick()
            prefs.controllerPort = port
            controllerPort = port

            // 分流在系统层做（见 buildTun），这里把名单一并传进去；
            // IPv6 开关同样在系统层决定加不加 v6 地址/路由/DNS
            val pfd = buildTun(
                prefs.mtu, prefs.splitMode, splitPackages(prefs.splitPackages), prefs.allowIpv6,
            )

            // 关键：detachFd() 把 fd 的所有权移交给 native，ParcelFileDescriptor 不再管它。
            //
            // 之前直接传 pfd.fd，Kotlin 侧仍然持有所有权，而 Go 侧也开始读写同一个 fd。
            // Android 的 fdsan 检测到双重所有权后直接 SIGABRT：
            //   fdsan: failed to exchange ownership of file descriptor: fd N is owned by
            //          ParcelFileDescriptor, was expected to be unowned
            //   Fatal signal 6 in tid binder
            // 表现就是「点连接立刻回到桌面」。
            //
            // 之后再也不能 close() 这个 ParcelFileDescriptor，也不能用它的 fd 字段
            // （detachFd 之后访问 fd 会抛 IllegalStateException）。fd 由内核负责关闭。
            val fd = pfd.detachFd()
            runCatching { pfd.close() } // detach 后 close 是空操作，仅释放 Java 对象
            // 记下这个 fd：内核接管不了它时要由我们关掉，否则 tun0 会一直留着
            detachedTunFd = fd

            Core.init(homeDirOf(this))
            // 每次建隧道都把日志级别同步进内核：进程被杀后 START_STICKY
            // 拉起服务时没人再调 setLogLevel，不同步就一直是内核默认值，
            // 用户在设置里选的级别形同虚设
            Core.setLogLevel(prefs.logLevel)
            Core.startLog(java.io.File(homeDirOf(this), "core.log").absolutePath)
            Core.loadConfigured(
                config.absolutePath,
                fd,
                prefs.tunStack,
                prefs.mtu,
                prefs.secret,
                // 分流已在 VpnService.Builder 层完成，内核侧不再按 uid 过滤：
                // 两边都做会重复，且内核拿不到已进 TUN 之外的包，多一层反而容易丢包
                "off",
                "",
                "127.0.0.1:$port",
                prefs.mode,
                prefs.dnsPreset,
                prefs.mixedPort,
                prefs.allowIpv6,
                prefs.testUrl,
            )

            // hub.ApplyConfig 是异步的：TUN 起不来时内核只在自己日志里记 error，
            // Core.load 照样成功返回。轮询确认 tun0 真的建出来了才置 active，
            // 否则 UI 显示假「已接管流量」，用户永远看不到真错。
            waitTunUpOrThrow()

            // 内核已接管这个 fd，之后由它负责关闭，不用我们再管
            detachedTunFd = -1
            active = true
            lastError = null
            val nowMs = System.currentTimeMillis()
            // 本次隧道建立时刻：换网 / 健康检查触发的自动重建都会刷新它，用于排查
            prefs.tunnelUpAt = nowMs
            // 「已运行」的起点只在用户主动连上时写。
            // 自动重建（rebuildTunnel → runTunnel(userInitiated=false)）不写：
            // 用户一直连着，计时就该一直涨，不能被后台重建清成 27 分钟。
            if (userInitiated || prefs.lastStartAt <= 0L) prefs.lastStartAt = nowMs
            notify("已连接")
            Log.i(TAG, "tunnel up, fd=$fd, port=$port, stack=${prefs.tunStack}, mtu=${prefs.mtu}")

            // 记住当前底层网络并开始监听换网。
            // 不这么做的话，手机底层网络一换代（蜂窝重注册 / 夜间省电后重置），
            // 内核出站 socket 还粘在旧网络上，DNS 和代理全部超时，
            // 而 UI 依旧显示「已连接」——用户看到的就是「连着但没网」。
            attachUnderlyingNetwork()
            startNetworkWatch()
            startHealthWatch()
            return true
        } catch (t: Throwable) {
            active = false
            runCatching { Core.stop() }
            // 内核没接管这个 fd：必须由我们关掉，否则 tun0 接口会一直留着，
            // 系统认为 VPN 还在连 —— 表现就是「点了断开还连着」。
            closeDetachedTunFd()
            // 用户中途点了取消/断开：这不是故障，别把「连接已取消」当错误弹出来
            if (!shuttingDown) {
                Log.e(TAG, "tunnel start failed", t)
                lastError = t.message ?: t.javaClass.simpleName
            } else {
                Log.i(TAG, "tunnel start aborted by user")
            }
            if (fromRebuild && !shuttingDown) {
                // 自动重建单次失败：不撤前台、不 stopSelf。
                // 失败原因多半是瞬时的（新网络未就绪 / 旧 TUN 未释放干净），
                // 保留服务让 rebuildTunnel 退避重试；重试耗尽才由它收尾。
                // 之前这里无条件 stopSelf，一次抖动就把整条隧道判死刑。
                notify("重连失败，稍后重试")
                return false
            }
            stopForegroundCompat()
            stopSelf()
            return false
        } finally {
            starting = false
        }
        }
    }

    /**
     * 关掉「已 detach 但内核没接管」的 TUN fd。
     *
     * establish() 一返回系统就建好 tun0 并注册了 VPN；如果内核随后没能接管 fd，
     * 这个 fd 就悬空了 —— 没人关它，tun0 就一直在，系统也一直显示 VPN 已连接。
     */
    private fun closeDetachedTunFd() {
        val fd = detachedTunFd
        detachedTunFd = -1
        if (fd < 0) return
        // adoptFd：把 unowned 的 fd 交给 ParcelFileDescriptor 持有，close 会正确释放
        runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
            .onFailure { Log.w(TAG, "关闭残留 TUN fd 失败", it) }
    }

    /**
     * 轮询确认内核真的接管了 TUN。
     *
     * 判据只有一条：问内核自己（Core.tunUp → listener.TunListening）。
     *
     * 不能看 tun0 接口 —— VpnService.Builder.establish() 一返回系统就把 tun0 建好了，
     * 那时内核还没接管（甚至根本不会接管）。v2.0.21 踩过 netlink 被禁导致 TUN 起不来、
     * 界面却显示「已接管流量」；v2.0.22 改成判 tun0 isUp 也只是治了症状。
     *
     * 真正的坑在 v2.0.23 查到的 fd 号复用：断开后系统会把刚释放的 fd 号原样发回来，
     * 而内核拿 FileDescriptor 和上一轮配置比，撞上相同号码就判「配置没变」跳过重建
     * （listener.ReCreateTun）—— 新 fd 没人接管、tun0 不消失、DNS 无人应答。
     * 那一版已修内核，这里再加一道「内核说了才算」的校验兜住。
     */
    private fun waitTunUpOrThrow() {
        repeat(32) { // 最多 ~8s：实测内核建 TUN 需要 0~3s
            // 用户中途点了断开：立刻收手，别让人等满 8 秒
            if (shuttingDown) error("连接已取消")
            // 内核接管成功
            if (runCatching { Core.tunUp() }.getOrDefault(false)) return
            Thread.sleep(250)
        }
        error(
            "TUN 启动失败：内核没有接管 TUN（tun0 接口在但内核没读它）。" +
                "常见原因见日志面板的 Start TUN listening error",
        )
    }


    /**
     * 建立 TUN。
     *
     * 分流必须在 VpnService.Builder 层做，不能只靠内核的 include-package：
     * 内核的 include/exclude 是按 uid 过滤**已进入 TUN 的流量**，但 DNS 服务器
     * 和全局路由一旦设上，全机的 DNS 都会被劫持进 TUN。只代理部分应用时，
     * 未选中应用的 DNS 查询进来后被内核丢弃，表现为「连上 VPN 就全机断网、
     * 报 Unable to resolve host」。
     *
     * 用 addAllowedApplication / addDisallowedApplication 让系统层面就只把
     * 目标应用的流量路由进 TUN，其余应用完全不受影响。
     */
    private fun buildTun(
        mtu: Int,
        splitMode: String,
        packages: List<String>,
        allowIpv6: Boolean,
    ): ParcelFileDescriptor {
        // 默认对齐 ClashMetaForAndroid / FlClash（allowIpv6=false、
        // bypassPrivateNetwork=true、allowBypass=true）：不接管 v6 时
        // v6 流量走系统默认网络，fake-ip 只管 v4。之前无条件加 IPv6
        // 地址 + ::/0 路由 + v6 DNS、内核 dns.ipv6 却关着，是自创组合：
        // App 自己拿到 v6 地址（直连 IP / HTTPDNS）后把 v6 流量灌进 TUN，
        // 内核只能 DIRECT 拨号、底层网络无 v6 时就挂着重试，
        // 表现为国内 App 连接小流量堆积。
        // 现在 v6 由设置开关控制，且与内核侧同步（Core.setAllowIpv6，
        // 在 loadConfigured 里装载前设入）：开则 TUN 与内核一起接管，
        // 关则两边都不碰，不再出现一边开一边关。
        val builder = Builder()
            .setSession("Chuanyun")
            .setMtu(mtu)
            .addAddress(GATEWAY_V4, 30)
            .addDnsServer(DNS_V4)
            .setBlocking(false)
            // 允许 App 显式绑定物理网络绕过 VPN（CMFA allowBypass 默认开）：
            // 银行/政务类 App 检测到 VPN 会拒绝联网，allowBypass 是它们
            // 能自己走直连的前提；不影响普通流量，仍全部进 TUN。
            .allowBypass()

        if (allowIpv6) {
            // 接管 IPv6：地址 + ::/0 全量路由 + v6 fake-ip DNS 三件套缺一不可。
            // 只加地址不加路由，v6 流量根本不进 TUN；只加路由不加 DNS，
            // AAAA 查询走 v4 DNS 拿到真 v6 地址后直连，绕过规则。
            // 注：v6 私网/链路本地段也一并进 TUN（不做 v4 那套 bypass 表），
            // 与 CMFA 开 allowIpv6 时的行为一致，内核规则负责放行私网。
            builder.addAddress(GATEWAY_V6, 126)
                .addRoute("::", 0)
                .addDnsServer(DNS_V6)
            Log.i(TAG, "TUN 接管 IPv6（::/0 + v6 DNS）")
        }

        // 私网 bypass：不加 0.0.0.0/0 全量路由，改加 CMFA 的显式公网
        // 路由表（bypass_private_route，排除 10/8、172.16/12、192.168/16、
        // 169.254/16 等私网/链路本地段）。局域网流量（投屏、NAS、打印机、
        // 路由器后台）直接走物理网络，不进 TUN 被规则误判。
        // 与分流模式兼容：路由表对进 TUN 的应用生效，include/exclude
        // 的应用级过滤在系统层先行，两者正交（CMFA 同样叠加使用）。
        BYPASS_PRIVATE_ROUTES.forEach { cidr ->
            val (ip, prefix) = cidr.split("/")
            builder.addRoute(ip, prefix.toInt())
        }
        // fake-ip DNS（198.18.0.2）在保留段里，必须显式加 /32 路由，
        // 否则 DNS 查询不进 TUN、fake-ip 整体失效。CMFA 同样专门加
        // TUN_DNS/32。注：198.18 段其实已被上表 196.0.0.0/6 覆盖，
        // 这里显式写出是防将来改表时把 DNS 一起 bypass 掉。
        builder.addRoute(DNS_V4, 32)

        val targets = packages.filter { it.isNotBlank() && it != packageName }

        when {
            // 只代理选中应用：系统只把这些应用的路由进 TUN，其余应用照常走本机网络
            splitMode == "include" && targets.isNotEmpty() -> {
                targets.forEach { pkg ->
                    runCatching { builder.addAllowedApplication(pkg) }
                        .onFailure { Log.w(TAG, "addAllowedApplication($pkg) 失败", it) }
                }
                // 自身不在允许列表里，自然不会进 TUN，无需再 disallowed
                Log.i(TAG, "TUN 仅代理 ${targets.size} 个应用")
            }

            // 排除选中应用：其余全部进 TUN
            splitMode == "exclude" && targets.isNotEmpty() -> {
                targets.forEach { pkg ->
                    runCatching { builder.addDisallowedApplication(pkg) }
                        .onFailure { Log.w(TAG, "addDisallowedApplication($pkg) 失败", it) }
                }
                runCatching { builder.addDisallowedApplication(packageName) }
                Log.i(TAG, "TUN 排除 ${targets.size} 个应用")
            }

            // 全量代理
            else -> {
                runCatching { builder.addDisallowedApplication(packageName) }
                Log.i(TAG, "TUN 全量代理")
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        // establish() 返回 null 的常见原因：已有别的 VPN 占着（Android 同时只允许一个）
        return builder.establish() ?: run {
            lastError = "建立 TUN 失败：可能已有其它 VPN（如 Clash Meta / 系统 VPN）在运行，" +
                "请先在设置里关掉它再试"
            Log.e(TAG, "establish() returned null")
            error(lastError!!)
        }
    }

    private suspend fun shutdown() {
        // 立即置位，让 UI 马上反映「已断开」，不等内核卸载完成
        active = false
        // 断开期间不让换网回调/健康检查把隧道又建回来
        shuttingDown = true
        rebuildJob?.cancel()
        rebuildJob = null
        rebuildRetryJob?.cancel()
        rebuildRetryJob = null
        stopHealthWatch()

        // 锁内拆网：避免和正在跑的 runTunnel()/rebuildTunnel() 交叉，
        // 否则「刚拆完又被建回来」——就是「点了断开还连着」。
        synchronized(tunnelLock) {
            // 内核没接管过这个 fd（内核起不来时）：由我们关掉，
            // 否则 tun0 接口会一直留着、系统认为 VPN 还连着。
            closeDetachedTunFd()
            stopNetworkWatch()
        }

        // 断开 VPN 不等于停内核：降级成无 TUN 模式重载一次。
        // fd 已在建立时 detachFd 移交给内核，由内核在重载时自行关闭，
        // Kotlin 侧不能再持有或关闭它。
        withContext(Dispatchers.IO) {
            runCatching {
                val prefs = Prefs(this@MihomoVpnService)
                val config = ConfigStore(this@MihomoVpnService).ensureRuntimeConfig()
                val port = if (prefs.controllerPort > 0) prefs.controllerPort else PortPicker.pick()
                controllerPort = port
                Core.loadConfigured(
                    config.absolutePath,
                    0,
                    prefs.tunStack,
                    prefs.mtu,
                    prefs.secret,
                    prefs.splitMode,
                    prefs.splitPackages,
                    "127.0.0.1:$port",
                    prefs.mode,
                    prefs.dnsPreset,
                    prefs.mixedPort,
                    prefs.allowIpv6,
                    prefs.testUrl,
                )
            }.onFailure {
                Log.w(TAG, "降级为无 TUN 模式失败，直接停内核", it)
                runCatching { Core.stop() }
            }
        }

        stopForegroundCompat()
        stopSelf()
    }

    override fun onRevoke() {
        scope.launch { shutdown() }
        super.onRevoke()
    }

    override fun onDestroy() {
        // 先置 shuttingDown 再清状态：服务都要没了，换网回调 / 健康检查
        // 不该再触发任何重建；starting 不清的话 ViewModel 会以为隧道
        // 还在建立，preloadCore / reloadWithoutTun 被永久挡在门外
        shuttingDown = true
        starting = false
        active = false
        rebuildRetryJob?.cancel()
        rebuildRetryJob = null
        stopHealthWatch()
        stopNetworkWatch()
        scope.cancel()
        super.onDestroy()
    }

    /**
     * 系统内存吃紧时让 Go 内核主动归还内存。
     *
     * Go 堆 + geo 数据 + 连接表是进程里的大户，国产 ROM 后台回收时
     * 前台服务进程也可能被 LMK 直接杀掉，隧道无声断开、通知消失。
     * 收到 trim 信号主动 GC 并把空闲堆还给系统，能明显降低被杀概率。
     * 只处理 RUNNING_LOW 及更严重的档位（RUNNING_CRITICAL / UI_HIDDEN /
     * BACKGROUND…）：RUNNING_MODERATE 只是轻提醒，不值得惊动运行时。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) trimCoreMemory()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        trimCoreMemory()
    }

    /** 去抖后在 IO 线程调内核归还内存：trim 信号会连着来好几档，别反复 GC。 */
    private fun trimCoreMemory() {
        // 内核没装载（进程刚起还没 preload）就别碰 Go 运行时，没东西可归还
        if (!Core.loaded) return
        val now = System.currentTimeMillis()
        val last = lastTrimAt.get()
        if (now - last < TRIM_DEBOUNCE_MS) return
        if (!lastTrimAt.compareAndSet(last, now)) return
        Log.i(TAG, "系统内存吃紧，让内核归还内存")
        scope.launch { Core.trimMemory() }
    }

    /* ---------- 底层网络跟随（换网自愈） ---------- */

    /**
     * 把当前底层网络告诉系统（VpnService.setUnderlyingNetworks）。
     *
     * 不设会让系统认为 VPN 下面「没有网络」，某些 ROM 在换网后就不再给 VPN
     * 递包；设成真实那张网卡，路由语义才对。
     */
    private fun attachUnderlyingNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val net = runCatching {
            val all = cm.allNetworks ?: return@runCatching null
            // 优先挑已验证可上网的那张；挑不到就退而求其次任选一张非 VPN 的
            var fallback: Network? = null
            for (n in all) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return@runCatching n
                if (fallback == null) fallback = n
            }
            fallback
        }.getOrNull()

        if (net != null) {
            underlyingNetwork = net
            runCatching { setUnderlyingNetworks(arrayOf(net)) }
                .onFailure { Log.w(TAG, "setUnderlyingNetworks 失败", it) }
            Log.i(TAG, "底层网络已绑定: $net")
        }
    }

    /**
     * 监听默认网络变化。手机换网（蜂窝重注册 / Wi-Fi↔蜂窝 / 夜间省电后重置）
     * 时自动重建一次隧道。
     *
     * 为什么必须做：内核出站 socket 在换网后还粘在旧网卡上，DNS 和代理全部超时，
     * 但 TUN 还在、UI 还显示「已连接」——用户看到的就是「连着穿云但手机没网」，
     * 得手动断开重连才好。实测日志证据：
     *   write udp 198.18.0.1:42729->119.29.29.29:53: operation not permitted
     *   dial tcp 209.9.201.117:443: i/o timeout（整屏如此）
     *
     * 只监听默认网络（registerDefaultNetworkCallback），不监听所有带
     * INTERNET 能力的网络：之前任何一张非 VPN 网络 onAvailable 都触发
     * 重建，Wi-Fi 扫描到新热点、副卡注册、未验证网络出现这类
     * 「出站路径根本没变」的事也会把隧道拆了重建，白断一次网。
     * 只有系统默认网络真正切换，出站 socket 才需要跟随。
     *
     * 仍要过滤 VPN 自身的网络：VPN 起来后默认网络可能报成 VPN 本身，
     * 不过滤会自己触发自己，无限重建。同一个网络重复回调也不算变化。
     * 注册后系统会立刻回调一次当前默认网络：与 attachUnderlyingNetwork
     * 绑的是同一张就被同网判断挡掉，不会白重建。
     */
    private fun startNetworkWatch() {
        if (networkCallback != null) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            // 用单参 onAvailable（API 21+）：双参重载是 API 29 才有的，
            // 项目 minSdk 26，用双参在 26~28 上直接崩。caps 自己查一次。
            override fun onAvailable(network: Network) {
                val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return
                if (network == underlyingNetwork) return
                scheduleRebuild("默认网络变化")
            }

            override fun onLost(network: Network) {
                if (network != underlyingNetwork) return
                // 原默认网络没了：只清掉记录，不立刻重建 —— 这时候还没有
                // 新默认网络，重建出来的隧道也出不去。等新默认网络
                // onAvailable 再重建
                underlyingNetwork = null
                Log.i(TAG, "底层网络断开，等新默认网络可用再重建")
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }
            .onSuccess {
                networkCallback = cb
                Log.i(TAG, "开始监听默认网络变化")
            }
            .onFailure { Log.w(TAG, "注册默认网络回调失败", it) }
    }

    private fun stopNetworkWatch() {
        rebuildJob?.cancel()
        rebuildJob = null
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
    }

    /** 换网回调会连着来好几次（onAvailable + onCapabilitiesChanged），去抖一下再重建 */
    private fun scheduleRebuild(reason: String) {
        rebuildJob?.cancel()
        rebuildJob = scope.launch {
            delay(REBUILD_DEBOUNCE_MS)
            rebuildTunnel(reason)
        }
    }

    /**
     * 原地重建隧道：停内核 → 重新建 TUN → 重新装载配置。
     *
     * 不走「stop/start 服务」那条路：stopSelf 之后本实例的 scope 会被 cancel，
     * 延迟里等待的协程直接被取消，重启就断了。原地重载不依赖服务实例存活。
     *
     * @param attempt 第几次重试（0 = 首次重建）。失败后按
     *   [REBUILD_RETRY_DELAYS_MS] 退避重试，重试耗尽才撤前台、stopSelf。
     */
    private fun rebuildTunnel(reason: String, attempt: Int = 0) {
        val built = synchronized(tunnelLock) {
            // 无事可做时返回 true 表示「不用安排重试」：
            //  - 正在断开 / 正在建网：别和用户操作抢；
            //  - 首次重建但隧道已不在（健康检查与断开竞态）：没什么可重建的；
            //  - 重试等待期间隧道已被别的路径（手动连接等）建好：目标已达成。
            if (shuttingDown || starting) return@synchronized true
            if (!active && attempt == 0) return@synchronized true
            if (active && attempt > 0) return@synchronized true
            // 先置 starting，挡住 ViewModel 在建网期间写「无 TUN 配置」把隧道覆盖掉。
            // 中间不留空窗：否则别的协程可能趁机插进来写配置。
            starting = true
            active = false
            Log.i(TAG, "重建隧道（$reason，第 ${attempt + 1} 次尝试）")
            notify("重连中")
            runCatching { Core.stop() }
                .onFailure { Log.w(TAG, "重建前停内核失败", it) }
            // 自动重建不算新会话：不刷新 lastStartAt，用户的「已运行」接着涨。
            // fromRebuild=true：单次失败不 stopSelf，留给下面的退避重试
            val ok = runTunnel(userInitiated = false, fromRebuild = true)
            // runTunnel 是同步的：返回就代表这轮建网结束了。
            // 它提前返回（比如期间用户点了断开）时 starting 会悬在 true，
            // 那样 ViewModel 的 preloadCore / reloadWithoutTun 会永远被挡在门外 ——
            // 所以这里兜底复位。
            starting = false
            ok
        }
        if (built || shuttingDown) return
        if (attempt >= REBUILD_RETRY_DELAYS_MS.size) {
            // 重试耗尽：这才撤前台、停服务，把失败明确暴露出来，
            // 而不是挂着「重连中」无限重试耗电。lastError 已由 runTunnel 写好
            Log.e(TAG, "重建隧道连续失败 ${attempt + 1} 次，停止服务")
            stopForegroundCompat()
            stopSelf()
            return
        }
        val delayMs = REBUILD_RETRY_DELAYS_MS[attempt]
        Log.w(TAG, "重建隧道失败，${delayMs / 1000} 秒后重试")
        rebuildRetryJob?.cancel()
        rebuildRetryJob = scope.launch {
            delay(delayMs)
            // 等待期间用户断开/取消会取消这个 job 并置 shuttingDown，双保险
            if (!shuttingDown) rebuildTunnel(reason, attempt + 1)
        }
    }


    /* ---------- 代理链路健康检查（自愈） ---------- */

    /**
     * 连着 VPN 时每 30 秒探一下代理是否真的通；连续失败就到点重建隧道。
     *
     * 触发场景实测：手机夜间省电后底层网络重置，内核出站 socket 粘在旧网卡上，
     * 日志里整屏 dial tcp ... i/o timeout / write udp ... operation not permitted，
     * 而 TUN 还在、通知还显示「已连接」，用户看到的就是「连着穿云但手机没网」。
     * 换网回调覆盖不到这种「网络没换、socket 却死了」的情况，靠这里兜底。
     *
     * 与换网重建共用 rebuildTunnel + tunnelLock，不会互相打架；
     * shuttingDown / starting 期间直接跳过，不和用户断开、建网过程抢。
     */
    private fun startHealthWatch() {
        if (healthJob?.isActive == true) return
        healthJob = scope.launch {
            while (isActive) {
                delay(HEALTH_INTERVAL_MS)
                if (shuttingDown || !active || starting) {
                    healthFailures = 0
                    continue
                }
                chargeHealthCheck()
            }
        }
    }

    private fun stopHealthWatch() {
        healthJob?.cancel()
        healthJob = null
        healthFailures = 0
    }

    private suspend fun chargeHealthCheck() = withContext(Dispatchers.IO) {
        if (shuttingDown || !active || starting) {
            healthFailures = 0
            return@withContext
        }
        // 直连模式跳过探测：流量本来就全部 DIRECT，探 gstatic 测的是
        // 本机直连通不通（国内直连 gstatic 经常就是不通），失败了重建隧道
        // 也改变不了什么，只会白白拆建。直连模式下隧道本身坏了
        // 由换网回调与用户手动重连兜底。
        if (Prefs(this@MihomoVpnService).mode == "direct") {
            healthFailures = 0
            return@withContext
        }
        val ok = runCatching { probeProxy() }.getOrDefault(false)
        // 探测是阻塞的，期间用户可能已断开、或隧道正在重建。
        // 状态变了就丢弃这次结果：不写失败计数、不消耗退避层级，
        // 否则一次「断开途中探到的失败」会把下次真故障的冷却提前吃掉
        if (shuttingDown || !active || starting) return@withContext
        if (ok) {
            healthFailures = 0
            // 通了就把退避层级和冷却时刻一并归零：下次再出问题重新从 3 分钟起。
            // 只清层级不清时刻的话，上次重建的时刻还在，冷却判断仍可能误伤
            autoRebuildLevel = 0
            lastAutoRebuildAt = 0L
            return@withContext
        }
        // 封顶到阈值：冷却期间还会继续探、继续失败，计数涨过阈值没意义，
        // 日志里出现「失败 7/2」也只会让人困惑
        healthFailures = (healthFailures + 1).coerceAtMost(HEALTH_FAIL_THRESHOLD)
        Log.w(TAG, "代理链路健康检查失败 $healthFailures/$HEALTH_FAIL_THRESHOLD")
        if (healthFailures < HEALTH_FAIL_THRESHOLD) return@withContext
        // 冷却退避：节点自己挂了（而不是本地网络变了）时，重建也没用。
        // 3→6→12→30 分钟，避免整夜反复重建白耗电、通知栏反复闪「重连中」。
        val now = System.currentTimeMillis()
        val cooldown = autoRebuildDelayMs(autoRebuildLevel)
        if (now - lastAutoRebuildAt < cooldown) {
            // 冷却跳过时不清 healthFailures：清了的话冷却到期后还要再探满
            // 阈值次数才重建，白白多断几十秒。留着计数，冷却一过、
            // 下一次探测再失败就立刻重建
            Log.i(TAG, "健康检查失败，但刚重建过（冷却 ${cooldown / 60_000} 分钟），跳过本次")
            return@withContext
        }
        healthFailures = 0
        lastAutoRebuildAt = now
        autoRebuildLevel++
        Log.i(
            TAG,
            "代理连续 $HEALTH_FAIL_THRESHOLD 次探测失败，自动重建隧道" +
                "（第 $autoRebuildLevel 次，下次冷却 ${autoRebuildDelayMs(autoRebuildLevel) / 60_000} 分钟）",
        )
        rebuildTunnel("健康检查失败")
    }

    /**
     * 经内核 mixed-port 探一个 204 小页面，返回是否通。
     * 走 mixed-port（不是直连）测的是「代理链路通不通」，不是本机网通不通。
     */
    private fun probeProxy(): Boolean {
        val port = Prefs(this).mixedPort
        // 端口非法（prefs 损坏等）直接判失败，别拿它去构造代理连错地方
        if (port !in 1024..65535) return false
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port))
        // newBuilder 共享基础客户端的连接池/线程池，只换代理；
        // 超时（含 callTimeout 总上限）都在 healthHttp 上统一配
        val client = healthHttp.newBuilder().proxy(proxy).build()
        // 用 GET 不用 HEAD：不少节点/中间层对 HEAD 的处理与 GET 不一致
        // （直接回 405 或挂着不回），会把好链路误判成死了。
        // generate_204 的响应体为空，GET 也不多花流量。
        // healthHttp 已关重定向跟随：3xx 在这里算失败（见 healthHttp 注释）。
        return client.newCall(Request.Builder().url(HEALTH_TEST_URL).build()).execute().use { resp ->
            resp.isSuccessful
        }
    }

    /* ---------- 前台通知 ---------- */

    private fun startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, buildNotification("启动中"), FOREGROUND_TYPE)
        } else {
            startForeground(NOTIFICATION_ID, buildNotification("启动中"))
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun notify(text: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(text)) }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, MihomoVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, MihomoApplication.CHANNEL_VPN)
            .setSmallIcon(R.drawable.ic_stat_mihomo)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            // 标明这是前台服务通知，并要求立即展示：
            // Android 12+ 默认会把 FGS 通知延迟最多 10 秒才显示，
            // 用户点了连接却看不到状态、以为没连上；SERVICE 类别也让
            // 系统在通知排序/回收时正确对待它
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, getString(R.string.notification_stop), stop)
            .build()
    }

    /**
     * 把逗号分隔的包名整理成列表。
     *
     * 注意这里只做解析，不判断合法性 —— 应用被卸载后包名仍在列表里，
     * addAllowedApplication 会抛 NameNotFoundException，调用处已 runCatching 兜住。
     */
    private fun splitPackages(raw: String): List<String> =
        raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    companion object {
        private const val TAG = "MihomoVpn"
        private const val NOTIFICATION_ID = 1001
        private const val FOREGROUND_TYPE = 0x40000000 // FOREGROUND_SERVICE_TYPE_SPECIAL_USE

        /** 换网回调连着来好几次（onAvailable + onCapabilitiesChanged），等它安静这么久再重建 */
        private const val REBUILD_DEBOUNCE_MS = 1200L

        /**
         * 自动重建失败后的重试等待（首次失败等 5 秒，之后 15 / 30 秒，
         * 共重试 3 次）。太密会撞上新网络未就绪的窗口连环失败，
         * 太疏用户要对着「重连中」等太久；耗尽后停服务暴露错误。
         */
        private val REBUILD_RETRY_DELAYS_MS = listOf(5_000L, 15_000L, 30_000L)

        /** onTrimMemory 去抖：系统内存吃紧时会连着发好几档，10 秒内只归还一次 */
        private const val TRIM_DEBOUNCE_MS = 10_000L

        /** 健康检查间隔：太密白耗电耗流量，太疏断网后要等很久才自愈 */
        private const val HEALTH_INTERVAL_MS = 30_000L

        /** 连续探测失败几次才重建：一次失败可能是偶发抖动，别急着拆隧道 */
        private const val HEALTH_FAIL_THRESHOLD = 2

        private const val HEALTH_TEST_URL = "http://www.gstatic.com/generate_204"

        const val ACTION_START = "dev.jishu.mihomo.action.START"
        const val ACTION_STOP = "dev.jishu.mihomo.action.STOP"
        const val ACTION_CANCEL = "dev.jishu.mihomo.action.CANCEL"
        /** 原地重建隧道（换网自愈 / 健康检查失败时用），不改连接状态 */
        const val ACTION_REBUILD = "dev.jishu.mihomo.action.REBUILD"

        /**
         * startService 时的布尔 extra：true = 这次启动属于同一会话（改 MTU / 换内核栈等
         * 内部重建），不要把「已运行」计时清零；默认 false，即用户主动连上，重新计时。
         */
        private const val EXTRA_KEEP_SESSION = "keep_session"

        // TUN 地址不是随便选的：内核（mihomo parseTun）会拿 dns.fake-ip-range
        // 的首地址派生 TUN 的 IPv4 地址 = PrefixFrom(fakeIP, 30)，而上游把
        // RawTun 的 inet4-address 字段注释掉了，配置里指定无效。
        // 198.18.0.1/16 是内核 fake-ip 默认段（CMFA 同款），派生出 198.18.0.1/30
        // 正好等于这里的 addAddress —— 之前写 172.19.0.1 导致两边不一致，
        // 内核 bind "cannot assign requested address"，TUN 静默失败但 UI 显示已连接。
        private const val GATEWAY_V4 = "198.18.0.1"
        private const val DNS_V4 = "198.18.0.2"

        // IPv6 TUN 地址/DNS（CMFA 同款 ULA 段）。仅在用户打开
        // 「允许 IPv6」时由 buildTun 加上，且内核 dns.ipv6 同步打开
        // （Core.setAllowIpv6），两边不一致正是之前的 bug。
        private const val GATEWAY_V6 = "fdfe:dcba:9876::1"
        private const val DNS_V6 = "fdfe:dcba:9876::2"

        /**
         * 私网 bypass 公网路由表，照抄 ClashMetaForAndroid 的
         * bypass_private_route（service/src/main/res/values/arrays.xml）：
         * 全 IPv4 空间减去私网/保留段后的显式路由集合。
         */
        private val BYPASS_PRIVATE_ROUTES = listOf(
            "0.0.0.0/32", "1.0.0.0/8", "2.0.0.0/7", "4.0.0.0/6",
            "8.0.0.0/7", "11.0.0.0/8", "12.0.0.0/6", "16.0.0.0/4",
            "32.0.0.0/3", "64.0.0.0/3", "96.0.0.0/4", "112.0.0.0/5",
            "120.0.0.0/6", "124.0.0.0/7", "126.0.0.0/8", "128.0.0.0/3",
            "160.0.0.0/5", "168.0.0.0/8", "169.0.0.0/9", "169.128.0.0/10",
            "169.192.0.0/11", "169.224.0.0/12", "169.240.0.0/13", "169.248.0.0/14",
            "169.252.0.0/15", "169.255.0.0/16", "170.0.0.0/7", "172.0.0.0/12",
            "172.32.0.0/11", "172.64.0.0/10", "172.128.0.0/9", "173.0.0.0/8",
            "174.0.0.0/7", "176.0.0.0/4", "192.0.0.0/9", "192.128.0.0/11",
            "192.160.0.0/13", "192.169.0.0/16", "192.170.0.0/15", "192.172.0.0/14",
            "192.176.0.0/12", "192.192.0.0/10", "193.0.0.0/8", "194.0.0.0/7",
            "196.0.0.0/6", "200.0.0.0/5", "208.0.0.0/4", "240.0.0.0/5",
            "248.0.0.0/6", "252.0.0.0/7", "254.0.0.0/8", "255.0.0.0/9",
            "255.128.0.0/10", "255.192.0.0/11", "255.224.0.0/12", "255.240.0.0/13",
            "255.248.0.0/14", "255.252.0.0/15", "255.254.0.0/16", "255.255.0.0/17",
            "255.255.128.0/18", "255.255.192.0/19", "255.255.224.0/20", "255.255.240.0/21",
            "255.255.248.0/22", "255.255.252.0/23", "255.255.254.0/24", "255.255.255.0/25",
            "255.255.255.128/26", "255.255.255.192/27", "255.255.255.224/28", "255.255.255.240/29",
            "255.255.255.248/30", "255.255.255.252/31", "255.255.255.254/32",
        )

        @Volatile
        var active: Boolean = false
            private set

        /** 正在建立 TUN。ViewModel 读它，避免建网期间写入无 TUN 配置把隧道覆盖掉。 */
        @Volatile
        var starting: Boolean = false

        @Volatile
        var lastError: String? = null
            private set

        /** 清掉上一次的启动错误，供重试使用。 */
        fun clearError() {
            lastError = null
        }

        /** 上一次「健康检查触发自动重建」的时刻，用来冷却，避免节点挂了时反复重建 */
        @Volatile
        private var lastAutoRebuildAt = 0L

        /**
         * 连续自动重建的退避层级：3→6→12→30 分钟（见 data/Backoff.kt）。
         * 节点自己挂了时重建救不回来，退避避免整夜反复重建；
         * 任意一次探测成功归零。放 companion 是为了用户手动重连时
         * ViewModel 能归零（新会话别被上次连败的冷却拖累）。
         */
        @Volatile
        private var autoRebuildLevel = 0

        /** 用户手动重新连接 = 新会话：退避层级与冷却时刻一并归零。 */
        fun resetAutoRebuildBackoff() {
            autoRebuildLevel = 0
            lastAutoRebuildAt = 0L
        }

        /** 当前控制端口，UI 用它构造 ClashApi。 */
        @Volatile
        var controllerPort: Int = 0
            private set

        /** 内核工作目录：geodata、provider 缓存都落这里。 */
        fun homeDirOf(context: Context): String =
            File(context.filesDir, "mihomo").apply { mkdirs() }.absolutePath

        /**
         * 启动隧道。
         *
         * @param keepSession true = 这次是内部重建（改 MTU / 内核栈 / 重载配置），
         *   用户没有断开过，「已运行」计时接着走；false（默认）= 用户新连一次，重新计时。
         */
        fun start(context: Context, keepSession: Boolean = false) {
            val intent = Intent(context, MihomoVpnService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_KEEP_SESSION, keepSession)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MihomoVpnService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        /** 连接尚未建立时取消：清掉前台通知但不建 TUN。 */
        fun cancel(context: Context) {
            val intent = Intent(context, MihomoVpnService::class.java).setAction(ACTION_CANCEL)
            runCatching { context.startService(intent) }
        }

        /**
         * 让正在跑的隧道原地重建一次（外部触发入口；健康检查已搬进服务内部，
         * 不再走这里，保留给 UI/磁贴等需要手动重建的场景）。
         *
         * 走 Intent 而不是静态持实例：省一个 Context 泄漏点，也和
         * start/stop/cancel 保持同一套路子。
         */
        fun rebuildNow(context: Context) {
            if (!active) return
            val intent = Intent(context, MihomoVpnService::class.java).setAction(ACTION_REBUILD)
            runCatching { context.startService(intent) }
        }
    }
}
