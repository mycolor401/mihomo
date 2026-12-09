package dev.jishu.mihomo.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import dev.jishu.mihomo.data.AppViewModel
import dev.jishu.mihomo.data.Prefs
import dev.jishu.mihomo.vpn.MihomoVpnService

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()
    private val prefs by lazy { Prefs(this) }

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            MihomoVpnService.start(this)
        } else {
            vm.onVpnDenied()
        }
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* 拒绝也不影响代理 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // edge-to-edge 的图标颜色由系统深浅自动决定（SystemBarStyle.auto）
        enableEdgeToEdge()

        setContent {
            var dynamicColor by remember { mutableStateOf(prefs.dynamicColor) }

            MihomoTheme(dynamicColor = dynamicColor) {
                MihomoApp(
                    vm = vm,
                    onToggle = ::toggleVpn,
                    onDynamicColorChange = { enabled ->
                        dynamicColor = enabled
                        prefs.dynamicColor = enabled
                    },
                )
            }
        }

        askNotificationPermission()
    }

    /** 开关的统一入口：开了立即进入“连接中”状态，否则电源球看不出变化。 */
    private fun toggleVpn() {
        if (MihomoVpnService.active) {
            vm.beginDisconnecting()
            MihomoVpnService.stop(this)
            return
        }
        vm.beginConnecting()
        val prepare: Intent? = VpnService.prepare(this)
        if (prepare != null) {
            vpnPermission.launch(prepare)
        } else {
            MihomoVpnService.start(this)
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
