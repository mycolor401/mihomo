package dev.jishu.mihomo.data

import android.content.Context
import java.security.SecureRandom

/** 轻量偏好存储：设置项都是标量，用 SharedPreferences 足够，避免引入 DataStore。 */
class Prefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("mihomo_prefs", Context.MODE_PRIVATE)

    var tunStack: String
        get() = sp.getString(KEY_STACK, "mixed") ?: "mixed"
        set(value) = sp.edit().putString(KEY_STACK, value).apply()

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

    var lastStartAt: Long
        get() = sp.getLong(KEY_LAST_START, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_START, value).apply()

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
    }
}
