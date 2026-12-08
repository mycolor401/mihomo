package dev.jishu.mihomo

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import dev.jishu.mihomo.core.Core
import dev.jishu.mihomo.data.Prefs
import java.io.File

class MihomoApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this

        val prefs = Prefs(this)

        // 核心工作目录：缓存、geodata、provider 数据都落在这里
        runCatching { Core.init(homeDir().absolutePath) }

        // 预生成 API 密钥，保证 UI 与核心用的始终是同一个
        prefs.ensureSecret()

        createChannels()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_VPN,
            getString(R.string.channel_vpn_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.channel_vpn_desc)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    fun homeDir(): File = File(filesDir, "mihomo").apply { mkdirs() }

    companion object {
        const val CHANNEL_VPN = "mihomo_vpn"
        lateinit var instance: MihomoApplication
            private set
    }
}
