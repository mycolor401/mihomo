package dev.jishu.mihomo.core

import android.util.Log
import mihomo.Mihomo as Go

/**
 * Go 内核（gomobile 绑定层）的唯一入口。
 *
 * 只有生命周期与配置装载走这里，节点 / 延迟 / 流量 / 日志一律走 RESTful API。
 */
object Core {

    private const val TAG = "MihomoCore"

    @Volatile
    private var inited = false

    /** 内核是否已装载配置并在跑（不管有没有 TUN）。 */
    @Volatile
    var loaded = false
        private set

    fun init(home: String) {
        if (inited) return
        Go.init(home)
        inited = true
        Log.i(TAG, "core init, version=${version()}")
    }

    fun version(): String = runCatching { Go.version() }.getOrDefault("mihomo ?")

    /**
     * 装载配置。
     * tunFd <= 0 时内核照常启动（REST API、规则、DNS 都在），只是不接管流量 ——
     * 这样没连 VPN 也能看节点、测速。
     */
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
        loaded = true
    }

    fun stop() {
        runCatching { Go.stop() }.onFailure { Log.w(TAG, "stop failed", it) }
        loaded = false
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
