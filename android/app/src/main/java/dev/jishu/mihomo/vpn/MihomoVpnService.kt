package dev.jishu.mihomo.vpn

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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
import dev.jishu.mihomo.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch { shutdown() }
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                // 连接尚未建立就被取消：直接收尾，不建 TUN
                scope.launch {
                    active = false
                    starting = false
                    stopForegroundCompat()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }
        startForegroundCompat()
        scope.launch { runTunnel() }
        return START_STICKY
    }

    private fun runTunnel() {
        if (active) return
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

            // 分流在系统层做（见 buildTun），这里把名单一并传进去
            val pfd = buildTun(prefs.mtu, prefs.splitMode, splitPackages(prefs.splitPackages))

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

            Core.init(homeDirOf(this))
            Core.startLog(java.io.File(homeDirOf(this), "core.log").absolutePath)
            Core.loadWithDns(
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
            )

            // hub.ApplyConfig 是异步的：TUN 起不来时内核只在自己日志里记 error，
            // Core.load 照样成功返回。轮询确认 tun0 真的建出来了才置 active，
            // 否则 UI 显示假「已接管流量」，用户永远看不到真错。
            waitTunUpOrThrow()

            active = true
            lastError = null
            prefs.lastStartAt = System.currentTimeMillis()
            notify("已连接")
            Log.i(TAG, "tunnel up, fd=$fd, port=$port, stack=${prefs.tunStack}, mtu=${prefs.mtu}")
        } catch (t: Throwable) {
            Log.e(TAG, "tunnel start failed", t)
            lastError = t.message ?: t.javaClass.simpleName
            active = false
            runCatching { Core.stop() }
            stopForegroundCompat()
            stopSelf()
        } finally {
            starting = false
        }
    }

    /**
     * 轮询确认内核真的把 tun0 建出来了。
     *
     * 内核侧 TUN 启动失败（bind 失败 / 栈缺失 / fd 无效）时接口不会出现，
     * 而 Core.load 不感知这些错误 —— 在这里兜住，把真实失败暴露给 UI。
     */
    private fun waitTunUpOrThrow() {
        // 观测手段本身要先可用：某些 ROM 的 untrusted_app 域枚举不到接口，
        // 那种情况下「看不到 tun0」不代表失败，硬报错反而把正常连接卡死。
        if (!interfaceEnumerationWorks()) return

        repeat(32) { // 最多 ~8s：实测内核建 TUN 需要 0~3s
            val up = runCatching { java.net.NetworkInterface.getByName("tun0") }.getOrNull()
            if (up != null) return
            Thread.sleep(250)
        }
        error("TUN 启动失败：内核没有建出 tun0。常见原因见日志面板的 Start TUN listening error")
    }

    /** 能否正常枚举本机接口：列出一个非 lo 的接口才说明这个视图可信。 */
    private fun interfaceEnumerationWorks(): Boolean {
        return try {
            val e = java.net.NetworkInterface.getNetworkInterfaces() ?: return false
            var ok = false
            while (e.hasMoreElements() && !ok) {
                val ni = e.nextElement() ?: continue
                val name = ni.name ?: continue
                if (name != "lo") ok = true
            }
            ok
        } catch (t: Throwable) {
            false
        }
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
    private fun buildTun(mtu: Int, splitMode: String, packages: List<String>): ParcelFileDescriptor {
        val builder = Builder()
            .setSession("Chuanyun")
            .setMtu(mtu)
            .addAddress(GATEWAY_V4, 30)
            .addAddress(GATEWAY_V6, 126)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .addDnsServer(DNS_V4)
            .addDnsServer(DNS_V6)
            .setBlocking(false)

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

        // 断开 VPN 不等于停内核：降级成无 TUN 模式重载一次。
        // fd 已在建立时 detachFd 移交给内核，由内核在重载时自行关闭，
        // Kotlin 侧不能再持有或关闭它。
        withContext(Dispatchers.IO) {
            runCatching {
                val prefs = Prefs(this@MihomoVpnService)
                val config = ConfigStore(this@MihomoVpnService).ensureRuntimeConfig()
                val port = if (prefs.controllerPort > 0) prefs.controllerPort else PortPicker.pick()
                controllerPort = port
                Core.loadWithDns(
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
        active = false
        scope.cancel()
        super.onDestroy()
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

        const val ACTION_START = "dev.jishu.mihomo.action.START"
        const val ACTION_STOP = "dev.jishu.mihomo.action.STOP"
        const val ACTION_CANCEL = "dev.jishu.mihomo.action.CANCEL"

        // TUN 地址不是随便选的：内核（mihomo parseTun）会拿 dns.fake-ip-range
        // 的首地址派生 TUN 的 IPv4 地址 = PrefixFrom(fakeIP, 30)，而上游把
        // RawTun 的 inet4-address 字段注释掉了，配置里指定无效。
        // 198.18.0.1/16 是内核 fake-ip 默认段（CMFA 同款），派生出 198.18.0.1/30
        // 正好等于这里的 addAddress —— 之前写 172.19.0.1 导致两边不一致，
        // 内核 bind "cannot assign requested address"，TUN 静默失败但 UI 显示已连接。
        private const val GATEWAY_V4 = "198.18.0.1"
        private const val GATEWAY_V6 = "fdfe:dcba:9876::1"
        private const val DNS_V4 = "198.18.0.2"
        private const val DNS_V6 = "fdfe:dcba:9876::2"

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

        /** 当前控制端口，UI 用它构造 ClashApi。 */
        @Volatile
        var controllerPort: Int = 0
            private set

        /** 内核工作目录：geodata、provider 缓存都落这里。 */
        fun homeDirOf(context: Context): String =
            File(context.filesDir, "mihomo").apply { mkdirs() }.absolutePath

        fun start(context: Context) {
            val intent = Intent(context, MihomoVpnService::class.java).setAction(ACTION_START)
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
    }
}
