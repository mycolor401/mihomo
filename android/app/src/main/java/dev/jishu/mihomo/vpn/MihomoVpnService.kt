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

    private var tun: ParcelFileDescriptor? = null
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
        var pfd: ParcelFileDescriptor? = null
        try {
            val prefs = Prefs(this)
            val config = ConfigStore(this).ensureRuntimeConfig()

            // 每次启动都重新挑端口：上一个客户端可能刚释放/刚占用了 9090
            val port = PortPicker.pick()
            prefs.controllerPort = port
            controllerPort = port

            pfd = buildTun(prefs.mtu)
            tun = pfd

            Core.init(homeDirOf(this))
            Core.load(
                config.absolutePath,
                pfd.fd,
                prefs.tunStack,
                prefs.mtu,
                prefs.secret,
                prefs.splitMode,
                prefs.splitPackages,
                "127.0.0.1:$port",
            )

            active = true
            lastError = null
            prefs.lastStartAt = System.currentTimeMillis()
            notify("已连接")
            Log.i(TAG, "tunnel up, fd=${pfd.fd}, port=$port, stack=${prefs.tunStack}, mtu=${prefs.mtu}")
        } catch (t: Throwable) {
            Log.e(TAG, "tunnel start failed", t)
            lastError = t.message ?: t.javaClass.simpleName
            active = false
            runCatching { Core.stop() }
            runCatching { pfd?.close() }
            tun = null
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun buildTun(mtu: Int): ParcelFileDescriptor {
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

        // 自身流量绕过 VPN：核心出站与 UI 请求 127.0.0.1 都不进 tun
        runCatching { builder.addDisallowedApplication(packageName) }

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
        runCatching { tun?.close() }
        tun = null

        // 断开 VPN 不等于停内核：降级成无 TUN 模式重载一次
        withContext(Dispatchers.IO) {
            runCatching {
                val prefs = Prefs(this@MihomoVpnService)
                val config = ConfigStore(this@MihomoVpnService).ensureRuntimeConfig()
                val port = if (prefs.controllerPort > 0) prefs.controllerPort else PortPicker.pick()
                controllerPort = port
                Core.load(
                    config.absolutePath,
                    0,
                    prefs.tunStack,
                    prefs.mtu,
                    prefs.secret,
                    prefs.splitMode,
                    prefs.splitPackages,
                    "127.0.0.1:$port",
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
        runCatching { tun?.close() }
        tun = null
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

    companion object {
        private const val TAG = "MihomoVpn"
        private const val NOTIFICATION_ID = 1001
        private const val FOREGROUND_TYPE = 0x40000000 // FOREGROUND_SERVICE_TYPE_SPECIAL_USE

        const val ACTION_START = "dev.jishu.mihomo.action.START"
        const val ACTION_STOP = "dev.jishu.mihomo.action.STOP"
        const val ACTION_CANCEL = "dev.jishu.mihomo.action.CANCEL"

        private const val GATEWAY_V4 = "172.19.0.1"
        private const val GATEWAY_V6 = "fdfe:dcba:9876::1"
        private const val DNS_V4 = "172.19.0.2"
        private const val DNS_V6 = "fdfe:dcba:9876::2"

        @Volatile
        var active: Boolean = false
            private set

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