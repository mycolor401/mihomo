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
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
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

    private val cameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchScanner() else vm.showError("没有相机权限，无法扫码")
        }

    /** ZXing 扫码：识别到内容后直接当订阅地址导入。 */
    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents?.trim()
        if (text.isNullOrEmpty()) return@registerForActivityResult
        if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
            vm.importSubscription(text)
        } else {
            vm.importFromText(text, "扫码导入")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            var dynamicColor by remember { mutableStateOf(prefs.dynamicColor) }

            MihomoTheme(dynamicColor = dynamicColor) {
                MihomoApp(
                    vm = vm,
                    onToggle = ::toggleVpn,
                    onScan = ::startScan,
                    onDynamicColorChange = { enabled ->
                        dynamicColor = enabled
                        prefs.dynamicColor = enabled
                    },
                )
            }
        }

        askNotificationPermission()
    }

    /**
     * 开关入口。
     *
     * 三种情况必须分清，否则会出现「点了没反应」：
     *  - 已在连接 → 断开
     *  - 正在连接 → 取消（而不是再发一次连接）
     *  - 其它 → 走授权流程后连接
     */
    private fun toggleVpn() {
        // 已连接：直接发停止，ViewModel 会立刻置 connecting
        if (MihomoVpnService.active) {
            vm.toggleVpnRequested()
            return
        }

        // 正在连接中：再点一次算取消
        if (vm.state.value.connecting) {
            vm.toggleVpnRequested()
            return
        }

        // 未连接：先拿授权
        vm.beginConnecting()
        val prepare: Intent? = VpnService.prepare(this)
        if (prepare != null) {
            vpnPermission.launch(prepare)
        } else {
            MihomoVpnService.start(this)
        }
    }

    private fun startScan() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            launchScanner()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchScanner() {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("对准订阅二维码")
            setBeepEnabled(false)
            setOrientationLocked(true)
            setCaptureActivity(com.journeyapps.barcodescanner.CaptureActivity::class.java)
        }
        runCatching { scanLauncher.launch(options) }
            .onFailure { vm.showError("无法启动扫码：${it.message}") }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}