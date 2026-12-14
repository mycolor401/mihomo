package dev.jishu.mihomo.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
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
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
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
        result.contents?.trim()?.takeIf { it.isNotEmpty() }?.let(::handleScannedText)
    }

    /**
     * 相册选图：识别图片里的二维码。
     *
     * 场景是别人把订阅二维码截图发过来，手上没有第二台设备可以对着扫。
     * 用 GetContent 拿图片流，降采样后交给 ZXing 解码 —— 直接解原图
     * 会在几千万像素的截图上分配超大 Bitmap，容易 OOM。
     */
    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        val text = decodeQrFromImage(uri)
        if (text.isNullOrBlank()) {
            vm.showError("图片里没识别到二维码，换一张清晰的试试")
        } else {
            handleScannedText(text)
        }
    }

    /** 扫码和相册识别的结果走同一套导入逻辑，避免两处行为不一致。 */
    private fun handleScannedText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
            vm.importSubscription(text)
        } else {
            vm.importFromText(text, "扫码导入")
        }
    }

    /** 从图片 URI 解码二维码文本；失败返回 null。 */
    private fun decodeQrFromImage(uri: Uri): String? = runCatching {
        // 先只读尺寸，算出采样率，避免把原图整个读进内存
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null

        var sample = 1
        while (w / sample > MAX_DECODE_EDGE || h / sample > MAX_DECODE_EDGE) sample *= 2

        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = contentResolver.openInputStream(uri)
            ?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return null

        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        val binary = BinaryBitmap(HybridBinarizer(source))
        val reader = MultiFormatReader().apply {
            // 显式声明 Map 值类型：Java 侧签名是 Map<DecodeHintType, ?>，
            // 不写死会被推断成 Map<DecodeHintType, Any> 之外的形态而报类型不匹配
            val hints = mapOf<DecodeHintType, Any>(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                // 截图常有缩放糊边，TRY_HARDER 明显提高识别率
                DecodeHintType.TRY_HARDER to true,
            )
            setHints(hints)
        }
        reader.decode(binary).text
    }.getOrNull()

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
                    onPickImage = { pickImageLauncher.launch("image/*") },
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

    private companion object {
        /** 解码图片二维码时的最长边上限：截图动辄几千像素，降到这个尺寸识别率够用且省内存。 */
        const val MAX_DECODE_EDGE = 1600
    }
}