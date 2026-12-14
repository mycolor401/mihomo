package dev.jishu.mihomo.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import dev.jishu.mihomo.data.Prefs

/**
 * 开机自启。
 *
 * 只有用户在设置里显式打开「开机自启」才会拉起隧道，默认关闭 ——
 * 否则用户没预期的情况下，手机一开机就被接管流量。
 *
 * 一个必须处理的边界：BOOT_COMPLETED 阶段是后台广播，弹不出 VPN 授权框。
 * 所以先用 VpnService.prepare() 探一下授权状态，没授权就静默跳过，
 * 等用户下次手动打开 App 时再走正常授权流程。强行 start 只会失败并留下一条错误。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        // 部分 ROM（如 OPPO/vivo）除了标准广播还会发 QUICKBOOT_POWERON
        if (action != Intent.ACTION_BOOT_COMPLETED && action != QUICKBOOT_POWERON) return

        val prefs = Prefs(context)
        if (!prefs.autoStart) return

        // prepare 返回非 null 表示还没授权，后台没法弹框，直接放弃
        if (VpnService.prepare(context) != null) {
            Log.i(TAG, "开机自启跳过：尚未授予 VPN 权限")
            return
        }

        runCatching { MihomoVpnService.start(context) }
            .onFailure { Log.w(TAG, "开机自启启动失败", it) }
    }

    private companion object {
        const val TAG = "BootReceiver"
        const val QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }
}
