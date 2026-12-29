package dev.jishu.mihomo.tile

import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.jishu.mihomo.R
import dev.jishu.mihomo.ui.MainActivity
import dev.jishu.mihomo.vpn.MihomoVpnService

/**
 * 快捷设置磁贴：下拉通知栏一点开关。
 *
 * 限制：磁贴不能弹 VPN 授权框，所以首次（未授权）时把用户带到 App 里点开关，
 * 之后就能直接连通/断开。
 */
class MihomoTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()

        if (MihomoVpnService.active) {
            MihomoVpnService.stop(this)
        } else {
            val prepare = VpnService.prepare(this)
            if (prepare != null) {
                // 尚未授权：打开 App 由 MainActivity 走授权流程
                val intent = Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = PendingIntent.getActivity(
                        this, 0, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                    startActivityAndCollapse(pi)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(intent)
                }
            } else {
                MihomoVpnService.start(this)
            }
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = MihomoVpnService.active
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (active) "已连接" else "未连接"
        }
        tile.updateTile()
    }
}
