package dev.jishu.mihomo.core

import android.util.Log
import mihomo.Mihomo as Go

/**
 * Go 内核（gomobile 绑定层）的唯一入口。
 *
 * 只有生命周期与配置装载走这里，节点 / 延迟 / 流量 / 日志一律走 RESTful API，
 * 这样内核升级时 Kotlin 侧几乎不用改。
 */
object Core {

    private const val TAG = "MihomoCore"

    @Volatile
    private var inited = false

    fun init(home: String) {
        if (inited) return
        Go.init(home)
        inited = true
        Log.i(TAG, "core init, version=${version()}")
    }

    fun version(): String = runCatching { Go.version() }.getOrDefault("mihomo ?")

    /** 装载配置；tunFd <= 0 表示不启用 TUN。 */
    fun load(
        configPath: String,
        tunFd: Int,
        stack: String,
        mtu: Int,
        secret: String,
        splitMode: String,
        packages: String,
    ) {
        Go.load(configPath, tunFd, stack, mtu, secret, splitMode, packages)
    }

    fun stop() {
        runCatching { Go.stop() }.onFailure { Log.w(TAG, "stop failed", it) }
    }

    fun setLogLevel(level: Int) {
        runCatching { Go.setLogLevel(level) }
    }

    /** 返回 null 表示配置合法，否则返回错误文本。 */
    fun testConfig(path: String): String? = runCatching {
        Go.testConfig(path)
        null
    }.getOrElse { it.message ?: it.javaClass.simpleName }
}
