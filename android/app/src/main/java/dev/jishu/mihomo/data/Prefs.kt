package dev.jishu.mihomo.data

import android.content.Context
import java.security.SecureRandom

/** 轻量偏好存储：设置项都是标量，用 SharedPreferences 足够，避免引入 DataStore。 */
class Prefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("mihomo_prefs", Context.MODE_PRIVATE)

    /** TUN 栈。默认 mips（ClashMetaForAndroid tunStackMode 默认、内核 TUN 默认栈）。 */
    var tunStack: String
        get() = sp.getString(KEY_STACK, "mips") ?: "mips"
        set(value) = sp.edit().putString(KEY_STACK, value).apply()

    /** DNS 预设："system"（默认，国内公共 DNS 明文）/ "doh"（国内 DoH 加密） */
    var dnsPreset: String
        get() = sp.getString(KEY_DNS_PRESET, "system") ?: "system"
        set(value) = sp.edit().putString(KEY_DNS_PRESET, value).apply()

    /** 内核 HTTP/SOCKS 混合代理端口。默认 7890，可改以避免和 FlClash 等抢端口。 */
    var mixedPort: Int
        get() = sp.getInt(KEY_MIXED_PORT, 7890)
        set(value) = sp.edit().putInt(KEY_MIXED_PORT, value).apply()

    var mtu: Int
        get() = sp.getInt(KEY_MTU, 9000)
        set(value) = sp.edit().putInt(KEY_MTU, value).apply()

    var mode: String
        get() = sp.getString(KEY_MODE, "rule") ?: "rule"
        set(value) = sp.edit().putString(KEY_MODE, value).apply()

    var logLevel: Int
        get() = sp.getInt(KEY_LOG_LEVEL, 3)
        set(value) = sp.edit().putInt(KEY_LOG_LEVEL, value).apply()

    var logLevelApi: String
        get() = sp.getString(KEY_LOG_API, "info") ?: "info"
        set(value) = sp.edit().putString(KEY_LOG_API, value).apply()

    var activeProfileId: String?
        get() = sp.getString(KEY_ACTIVE_PROFILE, null)
        set(value) = sp.edit().putString(KEY_ACTIVE_PROFILE, value).apply()

    var autoStart: Boolean
        get() = sp.getBoolean(KEY_AUTO_START, false)
        set(value) = sp.edit().putBoolean(KEY_AUTO_START, value).apply()

    /**
     * 本次连接的起点（用户主动连上那一刻）。
     *
     * 自动重建隧道（换网 / 健康检查）不会改它 —— 用户没有断开过，
     * 「已运行」就该一直涨。之前的写法是每次隧道建好就覆盖，
     * 节点挂了触发的自动重建把一整天清成了 27 分钟。
     */
    var lastStartAt: Long
        get() = sp.getLong(KEY_LAST_START, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_START, value).apply()

    /** 本次隧道建立时刻（每次建 TUN 都刷新，含自动重建）。只用于排查与「本次隧道」展示 */
    var tunnelUpAt: Long
        get() = sp.getLong(KEY_TUNNEL_UP, 0L)
        set(value) = sp.edit().putLong(KEY_TUNNEL_UP, value).apply()

    /** 分流模式：off 全量代理 / include 只代理选中 / exclude 排除选中 */
    var splitMode: String
        get() = sp.getString(KEY_SPLIT_MODE, "off") ?: "off"
        set(value) = sp.edit().putString(KEY_SPLIT_MODE, value).apply()

    /** 参与分流的包名，逗号分隔 */
    var splitPackages: String
        get() = sp.getString(KEY_SPLIT_PKGS, "") ?: ""
        set(value) = sp.edit().putString(KEY_SPLIT_PKGS, value).apply()

    /** 内核控制端口。避开 9090，防止和 Clash Meta 等客户端冲突。 */
    var controllerPort: Int
        get() = sp.getInt(KEY_PORT, 0)
        set(value) = sp.edit().putInt(KEY_PORT, value).apply()

    /** 订阅自动更新开关 */
    var autoUpdate: Boolean
        get() = sp.getBoolean(KEY_AUTO_UPDATE, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_UPDATE, value).apply()

    /** 上次成功更新订阅的时间戳 */
    var lastUpdateAt: Long
        get() = sp.getLong(KEY_LAST_UPDATE, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_UPDATE, value).apply()

    /** 动态取色（Material You）：Android 12+ 跟随壁纸配色。
     *  默认关闭 —— 开着会用壁纸色覆盖整套青蓝品牌色，玻璃卡片的描边与状态色也跟着漂移。 */
    var dynamicColor: Boolean
        get() = sp.getBoolean(KEY_DYNAMIC_COLOR, false)
        set(value) = sp.edit().putBoolean(KEY_DYNAMIC_COLOR, value).apply()

    val secret: String
        get() = sp.getString(KEY_SECRET, null) ?: ensureSecret()

    /** 首次运行时生成 API 密钥并持久化。 */
    fun ensureSecret(): String {
        sp.getString(KEY_SECRET, null)?.let { return it }
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val s = bytes.joinToString("") { "%02x".format(it) }
        sp.edit().putString(KEY_SECRET, s).apply()
        return s
    }

    companion object {
        private const val KEY_STACK = "tun_stack"
        private const val KEY_MTU = "mtu"
        private const val KEY_MODE = "mode"
        private const val KEY_LOG_LEVEL = "log_level"
        private const val KEY_LOG_API = "log_level_api"
        private const val KEY_ACTIVE_PROFILE = "active_profile"
        private const val KEY_AUTO_START = "auto_start"
        private const val KEY_SECRET = "api_secret"
        private const val KEY_LAST_START = "last_start_at"
        private const val KEY_TUNNEL_UP = "tunnel_up_at"
        private const val KEY_SPLIT_MODE = "split_mode"
        private const val KEY_SPLIT_PKGS = "split_packages"
        private const val KEY_PORT = "controller_port"
        private const val KEY_AUTO_UPDATE = "auto_update"
        private const val KEY_LAST_UPDATE = "last_update_at"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
        private const val KEY_DNS_PRESET = "dns_preset"
        private const val KEY_MIXED_PORT = "mixed_port"
    }
}
