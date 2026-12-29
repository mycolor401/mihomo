package dev.jishu.mihomo.core

import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mihomo.Mihomo as Go

/**
 * Go 内核（gomobile 绑定层）的唯一入口。
 *
 * 只有生命周期与配置装载走这里，节点 / 延迟 / 流量 / 日志一律走 RESTful API，
 * 这样内核升级时 Kotlin 侧几乎不用改。
 */
object Core {

    private const val TAG = "MihomoCore"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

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
     * 把内核日志写入文件。
     *
     * mihomo 的 log 包默认写 os.Stdout，gomobile 绑定下 stdout 是黑洞，
     * logcat 里一条都看不到 —— 出问题时完全没有观测手段。
     */
    fun startLog(path: String) {
        runCatching { Go.startLog(path) }
            .onSuccess { Log.i(TAG, "core log -> $path") }
            .onFailure { Log.w(TAG, "startLog failed", it) }
    }

    /**
     * 解析配置，返回 (节点数, 分组数)。
     * 导入订阅后用它给用户即时反馈，避免"导入成功但页面空白"。
     */
    fun countProxies(configPath: String): Pair<Int, Int> = runCatching {
        val raw = Go.countProxies(configPath)
        val o = json.parseToJsonElement(raw).jsonObject
        val p = o["proxies"]?.jsonPrimitive?.int ?: 0
        val g = o["groups"]?.jsonPrimitive?.int ?: 0
        p to g
    }.getOrDefault(0 to 0)

    /**
     * 装载配置。
     * tunFd <= 0 时内核照常启动（REST API、规则、DNS 都在），只是不接管流量 ——
     * 这样没连 VPN 也能看节点、测速。
     *
     * controller 由调用方用 PortPicker 挑好传入，避免和别的客户端抢 9090。
     */
    fun load(
        configPath: String,
        tunFd: Int,
        stack: String,
        mtu: Int,
        secret: String,
        splitMode: String,
        packages: String,
        controller: String,
        mode: String,
    ) {
        // 只有真正装载成功才置 true。
        // 之前无条件置 true，导致端口没绑上/配置解析失败时也认为内核在跑，
        // 重试入口被 Core.loaded 短路，用户只能重装 App。
        Go.load(configPath, tunFd, stack, mtu, secret, splitMode, packages, controller, mode)
        loaded = true
    }

    /**
     * 带装配期设置的装载（DNS 预设 / 混合端口 / IPv6 / 测速地址）。
     *
     * 这些设置必须在 Go.load 之前设进内核 —— 它们只在配置装配阶段读一次。
     * 单独开这个重载而不是给 load() 加参数：这样 4 个调用点各自决定，
     * 不用把一串设置一路从 Prefs 传到 Service。
     * 每个调用点都必须把四项传全：漏传一项，内核就会沿用上一次装载的旧值，
     * 表现为「设置改了但没生效」且极难排查。
     */
    fun loadConfigured(
        configPath: String,
        tunFd: Int,
        stack: String,
        mtu: Int,
        secret: String,
        splitMode: String,
        packages: String,
        controller: String,
        mode: String,
        dnsPreset: String,
        mixedPort: Int,
        allowIpv6: Boolean,
        testUrl: String,
    ) {
        setDnsPreset(dnsPreset)
        setMixedPort(mixedPort)
        setAllowIpv6(allowIpv6)
        setTestUrl(testUrl)
        load(configPath, tunFd, stack, mtu, secret, splitMode, packages, controller, mode)
    }

    fun stop() {
        runCatching { Go.stop() }.onFailure { Log.w(TAG, "stop failed", it) }
        loaded = false
    }

    fun setLogLevel(level: Int) {
        runCatching { Go.setLogLevel(level) }
    }

    /**
     * 内核当前是否真的接管着一个 TUN。
     *
     * 不能靠「看得到 tun0 判断」：VpnService.establish() 一返回 tun0 就出现了，
     * 那时内核还没接管（甚至可能根本不接管）。必须问内核自己，否则会出现
     * 界面显示「已接管流量」、实际没有内核读 TUN 的假连接 ——
     * 表现就是连上了但所有域名都解析不了（DNS 投进 198.18.0.2 没人应答）。
     */
    fun tunUp(): Boolean = runCatching { Go.tunUp() }.getOrDefault(false)

    /**
     * 设置 DNS 预设（"system" / "doh"）。
     *
     * 必须在 Core.load 之前调用才生效 —— 它只影响配置装配阶段的 nameserver 取值。
     * 每次装载前都要设一次：内核侧的包级变量不会随 App 重启保留下来。
     */
    fun setDnsPreset(preset: String) {
        runCatching { Go.setDnsPreset(preset) }
    }

    /**
     * 设置内核混合代理端口（0 = 沿用配置里的值）。
     *
     * 同 setDnsPreset：只在配置装配阶段读一次，必须在 load 之前调用。
     */
    fun setMixedPort(port: Int) {
        runCatching { Go.setMixedPort(port) }
    }

    /**
     * 是否接管 IPv6（内核 dns.ipv6 / TUN v6）。
     *
     * 默认 false，对齐 ClashMetaForAndroid 的 allowIpv6 默认关。
     * 同 setDnsPreset：只在配置装配阶段读一次，必须在 load 之前调用；
     * 且必须和 VpnService.buildTun 的 v6 地址/路由/DNS 同步开关，
     * 两边不一致（TUN 收 v6、内核不解析 AAAA）正是之前国内 App 卡小流量的根源。
     */
    fun setAllowIpv6(allow: Boolean) {
        runCatching { Go.setAllowIpv6(allow) }
    }

    /**
     * 内核分组自动测速（url-test / fallback 健康检查）用的地址。
     *
     * 同 setDnsPreset：装配阶段读一次，改完要重连/重载才对内核分组生效；
     * 手动测速走 REST /delay 时由 AppViewModel 直接传 prefs 值，立即生效。
     * gomobile 绑定名只小写首字母：Go 侧 SetTestURL -> setTestURL。
     */
    fun setTestUrl(url: String) {
        runCatching { Go.setTestURL(url) }
    }

    /**
     * 系统内存吃紧时让 Go 运行时主动归还内存（GC + 释放空闲堆）。
     *
     * 由 MihomoVpnService.onTrimMemory / onLowMemory 触发（带去抖）：
     * Go 堆在国产 ROM 的后台回收里是显眼的大户，主动缩一圈能降低
     * 前台服务进程被 LMK 直接杀掉、隧道无声断开的概率。
     */
    fun trimMemory() {
        runCatching { Go.trimMemory() }
            .onFailure { Log.w(TAG, "trimMemory failed", it) }
    }

    /** 返回 null 表示配置合法，否则返回错误文本。 */
    fun testConfig(path: String): String? = runCatching {
        Go.testConfig(path)
        null
    }.getOrElse { it.message ?: it.javaClass.simpleName }
}