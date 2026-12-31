package dev.jishu.mihomo.data

import android.app.Application
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.jishu.mihomo.core.Core
import dev.jishu.mihomo.core.PortPicker
import dev.jishu.mihomo.vpn.MihomoVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 唯一的状态持有者：轮询核心 API、订阅核心日志流、执行用户动作。
 *
 * 两条关键设计（参考 Clash Meta 的做法）：
 *  1. 控制端口不写死 9090 —— 那是 Clash 系的默认端口，同时开着别的客户端会绑不上，
 *     而核心此时不报错，表现为「就绪但没有节点」。端口由 PortPicker 挑，存在 Prefs。
 *  2. 内核是否就绪以「API 真的有响应」为准，不是「调用过 load」。
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = Prefs(app)
    private val store = ConfigStore(app)

    /** 端口变化时重建 API 客户端。 */
    private var apiPort: Int = 0
    private var api: ClashApi = ClashApi(prefs.secret, prefs.controllerPort.takeIf { it > 0 } ?: DEFAULT_PORT)
        .also { apiPort = prefs.controllerPort.takeIf { it > 0 } ?: DEFAULT_PORT }

    /**
     * 取当前可用的控制端口。
     *
     * 只认 prefs —— Service 与 ViewModel 装载内核时都会写它，是唯一真相源。
     * 之前优先读 MihomoVpnService.controllerPort，但那个值一旦设过就不再变，
     * 断开后重载/重试换了端口，api() 仍连着旧端口，导致「内核明明在跑却读不到数据」。
     */
    private fun api(): ClashApi {
        val port = prefs.controllerPort.takeIf { it > 0 } ?: DEFAULT_PORT
        if (port != apiPort) {
            apiPort = port
            api = ClashApi(prefs.secret, port)
        }
        return api
    }

    private val _state = MutableStateFlow(
        UiState(
            coreVersion = Core.version(),
            mode = prefs.mode,
            splitMode = prefs.splitMode,
            splitPackages = prefs.splitPackages,
            tunStack = prefs.tunStack,
            mtu = prefs.mtu,
            logLevel = prefs.logLevel,
            dnsPreset = prefs.dnsPreset,
            mixedPort = prefs.mixedPort,
            allowIpv6 = prefs.allowIpv6,
            testUrl = prefs.testUrl,
            autoUpdate = prefs.autoUpdate,
            autoStart = prefs.autoStart,
            nodeOrder = parseNodeOrder(prefs.nodeOrder),
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<LogLine>>(emptyList())
    val logs: StateFlow<List<LogLine>> = _logs.asStateFlow()

    private val _connections = MutableStateFlow<List<ConnectionItem>>(emptyList())
    val connections: StateFlow<List<ConnectionItem>> = _connections.asStateFlow()

    private val _profiles = MutableStateFlow<List<ProfileMeta>>(emptyList())
    val profiles: StateFlow<List<ProfileMeta>> = _profiles.asStateFlow()

    private val _activeProfileId = MutableStateFlow<String?>(null)
    val activeProfileId: StateFlow<String?> = _activeProfileId.asStateFlow()

    val apiSecret: String get() = prefs.secret
    val tunStack: String get() = prefs.tunStack
    val mtu: Int get() = prefs.mtu
    val logLevel: Int get() = prefs.logLevel
    val autoUpdate: Boolean get() = prefs.autoUpdate
    val dynamicColor: Boolean get() = prefs.dynamicColor

    /** DNS 预设："system"（国内公共 DNS 明文）/ "doh"（国内 DoH 加密） */
    val dnsPreset: String get() = prefs.dnsPreset

    /** 内核混合代理端口（默认 7890，可改以避免和 FlClash 等抢端口） */
    val mixedPort: Int get() = prefs.mixedPort

    /** 是否接管 IPv6（默认关，对齐 Clash Meta） */
    val allowIpv6: Boolean get() = prefs.allowIpv6

    /** 测速地址（默认 gstatic HTTP 204，选项见 TEST_URL_OPTIONS） */
    val testUrl: String get() = prefs.testUrl

    /** 当前安装的应用版本名（如 2.0.13），设置页展示用。 */
    val appVersion: String get() = currentVersionName()

    private var tick = 0

    /** 实时速率的采样基准：上一次的累计流量与采样时刻，两次相减算出速率。 */
    private var lastUpBytes = 0L
    private var lastDownBytes = 0L
    private var lastSampleAt = 0L

    /** 「连接中」超时守护：卡住就自动回落到未连接并报错。 */
    private var connectWatchdog: Job? = null

    /**
     * geo 下载完成时隧道正在建立，先记一笔待重载，隧道起来后由轮询消费。
     * 之前这种情况直接放弃，GEOIP/GEOSITE 规则要等下次装载才生效，
     * 而用户刚连上、短时间内不会再装载，等于这轮下载白下。
     * 用 AtomicBoolean 是因为置位在 IO 线程、消费在轮询线程，
     * 且消费必须「抢到才算」——轮询和手动刷新可能并发进来。
     */
    private val geoReloadPending = AtomicBoolean(false)

    /**
     * 隧道建立期间用户改了引擎设置（TUN 栈 / MTU / DNS / IPv6 / 混合端口）时的待重载标记。
     * 建网中写无 TUN 配置会把刚建好的隧道覆盖掉，所以只能先记下，
     * 等这一轮建网结束由轮询消费（隧道起来了就重启一次，失败/断开就重载无 TUN）。
     */
    private val reloadPending = AtomicBoolean(false)

    /** 上一轮轮询看到的隧道状态，用来捕捉「刚连上」这个边沿。 */
    private val lastVpnUp = AtomicBoolean(false)

    /**
     * restart() 的代号。restart 是「发 stop → 等 900ms → 发 start」，
     * 等待期间用户若点了断开，那个延迟的 start 必须作废，
     * 否则就是「点了断开它自己又连回来」。每次 restart 领一个新代号，
     * 用户断开/取消/手动连接时把代号推进，旧代号的 start 到点自弃。
     */
    private val restartGeneration = AtomicInteger(0)


    init {
        _profiles.value = store.profiles()
        _activeProfileId.value = prefs.activeProfileId
        viewModelScope.launch { preloadCore() }
        viewModelScope.launch { pollLoop() }
        viewModelScope.launch { logLoop() }
        viewModelScope.launch { autoUpdateIfNeeded() }
        // 内核启动超时守护：避免界面永远停在「内核启动中」
        viewModelScope.launch { bootWatchdog() }
        // geo 数据（GeoSite.dat / geoip.metadb）：缺失时 GEOIP/GEOSITE 规则会被剥掉
        viewModelScope.launch { ensureGeoData() }
        // 自更新检查：开机静默检查，只有发现新版本才弹窗；没新版/检查失败都不打扰
        viewModelScope.launch { checkUpdate(silent = true) }
    }

    /** 若 CORE_BOOT_TIMEOUT 后内核仍未就绪，给出明确错误而不是一直转。 */
    private suspend fun bootWatchdog() {
        delay(CORE_BOOT_TIMEOUT)
        val s = _state.value
        if (!s.coreUp && !MihomoVpnService.active) {
            _state.update {
                it.copy(
                    coreError = it.coreError ?: "内核启动超时：可能是配置文件损坏或权限异常",
                )
            }
        }
    }

    /** 手动重试启动内核：先彻底停掉再重新装载，避免旧监听占着端口。 */
    fun retryBootCore() {
        _state.update { it.copy(coreError = null, coreUp = false, lastError = null) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                // 关键：不清干净的话，旧实例还占着端口，重载会失败
                runCatching { Core.stop() }
                MihomoVpnService.clearError()
            }
            delay(200)
            preloadCore(force = true)
            delay(300)
            refresh(forceProxies = true)
            // 重试也要有超时守护，否则又会无限停在「启动中」
            bootWatchdog()
        }
    }

    /* ---------- 内核装载 ---------- */

    /**
     * 装载无 TUN 内核。
     *
     * 不能用 Core.loaded 做跳过条件 —— 它在 Go.load 返回时就置 true，
     * 哪怕端口实际没绑上（ApplyConfig 不报错）。那样重试按钮会完全失效。
     * 这里改成只看 VPN 是否在跑，其余交给调用方决定是否重载。
     */
    private suspend fun preloadCore(force: Boolean = false) = withContext(Dispatchers.IO) {
        // active 或正在建网时都不能写配置：
        // 建网期间写入「无 TUN」配置会把刚生效的隧道覆盖掉，
        // 表现为 TUN 接口还在但 tun0 收发恒为 0、所有应用上不了网。
        if (MihomoVpnService.active || MihomoVpnService.starting) return@withContext
        if (!force && Core.loaded && coreApiAlive()) return@withContext
        try {
            val port = pickPort()
            val config = store.ensureRuntimeConfig()
            Core.init(MihomoVpnService.homeDirOf(getApplication()))
            Core.loadConfigured(
                config.absolutePath, 0,
                prefs.tunStack, prefs.mtu, prefs.secret,
                prefs.splitMode, prefs.splitPackages,
                "127.0.0.1:$port",
                prefs.mode,
                prefs.dnsPreset,
                prefs.mixedPort,
                prefs.allowIpv6,
                prefs.testUrl,
            )
            _state.update { it.copy(coreError = null) }
        } catch (t: Throwable) {
            // 以前这里用 runCatching 静默吞掉，界面上就永远停在「内核启动中」
            val reason = t.message ?: t.javaClass.simpleName
            _state.update { it.copy(coreError = "内核启动失败：$reason") }
        }
    }

    /** 内核控制接口是否真的在响应。 */
    private fun coreApiAlive(): Boolean = api().call("/configs").obj() != null

    /**
     * @return true = 确实尝试了重载（成败都算，避免调用方无限重试）；
     *         false = 因隧道已连/正在建而跳过，调用方据此决定是否记待办。
     */
    private suspend fun reloadWithoutTun(): Boolean = withContext(Dispatchers.IO) {
        // 同上：建网过程中绝不写入无 TUN 配置
        if (MihomoVpnService.active || MihomoVpnService.starting) return@withContext false
        try {
            // 先停掉：否则旧实例还占着上一个端口，重载会叠加监听
            runCatching { Core.stop() }
            val port = pickPort()
            val config = store.ensureRuntimeConfig()
            Core.init(MihomoVpnService.homeDirOf(getApplication()))
            Core.loadConfigured(
                config.absolutePath, 0,
                prefs.tunStack, prefs.mtu, prefs.secret,
                prefs.splitMode, prefs.splitPackages,
                "127.0.0.1:$port",
                prefs.mode,
                prefs.dnsPreset,
                prefs.mixedPort,
                prefs.allowIpv6,
                prefs.testUrl,
            )
            _state.update { it.copy(coreError = null) }
        } catch (t: Throwable) {
            val reason = t.message ?: t.javaClass.simpleName
            _state.update { it.copy(coreError = "内核重载失败：$reason") }
        }
        true
    }

    /** 挑端口并落库，保证 UI 和内核用同一个。 */
    private fun pickPort(): Int {
        val port = PortPicker.pick()
        prefs.controllerPort = port
        apiPort = 0 // 强制下次 api() 重建
        return port
    }

    /* ---------- 轮询 ---------- */

    private suspend fun pollLoop() {
        // 只刷 UI 状态。代理链路健康检查已搬进 MihomoVpnService：
        // 它活在 viewModelScope 时，Activity 被划掉/进程被杀后隧道死了没人重建。
        while (currentCoroutineContext().isActive) {
            refresh()
            delay(POLL_INTERVAL)
        }
    }

    fun refreshAsync() {
        viewModelScope.launch { refresh(forceProxies = true) }
    }

    suspend fun refresh(forceProxies: Boolean = false) = withContext(Dispatchers.IO) {
        val vpnUp = MihomoVpnService.active
        // 隧道状态的边沿与 geo 待重载都在这里处理：active 是 companion 里的
        // 普通变量、没有 Flow 可观察，2 秒一轮的轮询就是现成的观察点
        onTunnelStateObserved(vpnUp)
        val err = MihomoVpnService.lastError
        val client = api()

        // 端口在听 + /configs 有响应，才算内核真的起来了
        val configs = client.call("/configs").obj()
        val coreUp = configs != null

        if (!coreUp) {
            _state.update { prev ->
                prev.copy(
                    running = vpnUp,
                    coreUp = false,
                    ready = true,
                    // coreError 由装载流程负责写/清，轮询不动它，否则错误一闪就没了
                    lastError = err ?: prev.lastError,
                    // 注意：只有确认「不是在建隧道」时才清 connecting。
                    // 以前无条件置 false，导致 TUN 还在建时界面闪回「未连接」。
                    connecting = if (vpnUp) false else prev.connecting,
                )
            }
            if (_connections.value.isNotEmpty()) _connections.value = emptyList()
            return@withContext
        }

        tick++
        val pullProxies = forceProxies || tick % PROXY_EVERY == 1 || _state.value.groups.isEmpty()

        val groups = if (pullProxies) parseProxies(client.call("/proxies").obj()) else _state.value.groups
        val mode = if (pullProxies) parseMode(configs, prefs.mode) else _state.value.mode
        // 规则表跟策略组同频拉取：两者都是订阅/配置决定的，不随流量变化，
        // 没必要每 2 秒拉一次（一个订阅几百条规则，白耗）。
        val rules = if (pullProxies) parseRules(client.call("/rules").obj()) else _state.value.rules
        val connRoot = client.call("/connections").obj()
        // 当前节点 = 真正在用的那个出口节点，不是「第一个非空 now」。
        // 之前取 groups 里第一个有 now 的，那是字母序的第一个组（GLOBAL 或 自动选择），
        // 既然有套娃组（顺畅网络 → 自动选择 → 美国-住宅04），这么取常常落在中间层，
        // 主页显示「自动选择」而实际出口是某个具体节点 —— 会让人以为显示错了。
        val current = if (pullProxies) {
            effectiveNode(groups, rules, mode)
        } else {
            _state.value.currentProxy
        }

        _connections.value = parseConnections(connRoot)

        // 实时速率：拿两次累计流量的差值除以实际间隔。
        // 累计值来自内核的 uploadTotal/downloadTotal，断开重连会归零，
        // 差值可能为负 —— 统一钳到 0，避免出现「-2 MB/s」这种鬼数字。
        val traffic = parseTraffic(connRoot)
        val now = System.currentTimeMillis()
        val elapsed = now - lastSampleAt
        var spUp = 0L
        var spDown = 0L
        if (vpnUp && lastSampleAt > 0L && elapsed in MIN_SAMPLE_GAP..MAX_SAMPLE_GAP) {
            spUp = (traffic.up - lastUpBytes).coerceAtLeast(0L) * 1000L / elapsed
            spDown = (traffic.down - lastDownBytes).coerceAtLeast(0L) * 1000L / elapsed
        }
        lastUpBytes = traffic.up
        lastDownBytes = traffic.down
        lastSampleAt = now

        val next = _state.value.copy(
            running = vpnUp,
            coreUp = true,
            // 内核已经能响应了，就清掉启动阶段的错误，否则旧错误永远挂在界面上
            coreError = null,
            connecting = false,
            ready = true,
            mode = mode,
            groups = groups,
            rules = rules,
            currentProxy = current,
            traffic = traffic,
            speedUp = if (vpnUp) spUp else 0L,
            speedDown = if (vpnUp) spDown else 0L,
            lastError = err,
            startedAt = prefs.lastStartAt,
            // 代理页顶部要标明这批节点来自哪个机场；多个订阅时否则分不清
            profileName = _profiles.value
                .firstOrNull { it.id == _activeProfileId.value }
                ?.name
                .orEmpty(),
        )
        _state.update { prev -> if (prev == next) prev else next }
    }

    /* ---------- 开机自启 ---------- */

    /** 开机自启开关。关掉只是不监听开机广播，已建立的隧道不受影响。 */
    val autoStart: Boolean get() = prefs.autoStart

    fun setAutoStart(enabled: Boolean) {
        prefs.autoStart = enabled
        _state.update { it.copy(autoStart = enabled) }
    }

    /* ---------- 出口 IP ---------- */

    /**
     * 检测当前出口 IP。
     *
     * 必须经内核的 mixed 端口发出：buildTun 把本应用 addDisallowedApplication 了，
     * App 自己的流量不进 TUN，直接请求只能测到本机宽带 IP，看不出节点到底通没通。
     */
    fun detectExitIp() {
        if (_state.value.exitIpChecking) return
        _state.update { it.copy(exitIpChecking = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { fetchExitIp() }.getOrNull()
            _state.update {
                it.copy(exitIp = result ?: "检测失败", exitIpChecking = false)
            }
        }
    }

    private fun fetchExitIp(): String? {
        // mixed-port 以内核实际配置为准；读不到再用默认值
        val port = api().call("/configs").obj()?.int("mixed-port") ?: prefs.mixedPort
        if (port <= 0) return null

        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port))
        val client = OkHttpClient.Builder()
            .proxy(proxy)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        return client.newCall(Request.Builder().url(EXIT_IP_URL).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 64 }
        }
    }

    /* ---------- 断网保护 ---------- */

    /**
     * 系统是否把本应用设为「始终开启的 VPN」。
     *
     * 应用层做不到真正的 kill switch —— 断网时阻止所有流量必须由系统设置完成。
     * 这里只做状态读取，用于在界面上告诉用户「已开 / 未开」，并引导跳转。
     */
    fun isAlwaysOnVpn(): Boolean = runCatching {
        val ctx = getApplication<Application>()
        Settings.Secure.getString(ctx.contentResolver, ALWAYS_ON_VPN_APP) == ctx.packageName
    }.getOrDefault(false)

    /** 「阻止无 VPN 连接」是否开启，这才是断网时真正兜住泄漏的开关。 */
    fun isBlockNoVpn(): Boolean = runCatching {
        val ctx = getApplication<Application>()
        Settings.Secure.getInt(ctx.contentResolver, ALWAYS_ON_VPN_LOCKDOWN, 0) == 1
    }.getOrDefault(false)

    /**
     * 是否已被系统电池优化豁免（后台保活的前提）。
     *
     * 没豁免时，Android 17 + 国产 ROM 的省电策略会杀前台服务进程，
     * 表现就是「放一晚上穿云自己断了」。App 没法自己豁免自己，
     * 只能检测后引导用户去系统设置里放行（见 SettingsScreen「后台保活」行）。
     */
    fun isIgnoringBatteryOptimizations(): Boolean = runCatching {
        val ctx = getApplication<Application>()
        val pm = ctx.getSystemService(android.os.PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
    }.getOrDefault(false)

    /* ---------- 日志 ---------- */

    /**
     * 日志流订阅 + 断流退避重连。
     *
     * 之前只靠 coreUp 边沿触发：内核还活着但 WebSocket 断了（内核重载换端口、
     * 连接被掐）时 flow 直接结束，collectLatest 不会自己再来一轮，
     * 日志面板就此静默停更、直到内核下次重启。现在 flow 结束/抛错后
     * 按 1→2→5→10 秒退避重订阅；coreUp 翻 false 时 collectLatest
     * 取消整段（包括退避中的 delay），不会对着已停的内核空转重连。
     */
    private suspend fun logLoop() {
        // 订阅 key 带上日志级别：/logs 的 level 只在 WebSocket 建立时生效一次，
        // 改了级别不重新订阅的话，日志流仍然按旧级别过滤（选「调试」也看不到 debug）。
        state.map { it.coreUp to LOG_LEVEL_NAMES.getOrElse(it.logLevel) { "info" } }
            .distinctUntilChanged()
            .collectLatest { (up, level) ->
            if (!up) return@collectLatest
            var attempt = 0
            while (currentCoroutineContext().isActive) {
                try {
                    api().logs(level).collect { line ->
                        // 能收到日志说明这条流是活的，退避层级归零：
                        // 下次断流从 1 秒重新开始，而不是接着上次的 10 秒
                        attempt = 0
                        _logs.update { list ->
                            if (list.size >= MAX_LOGS) (listOf(line) + list.take(MAX_LOGS - 1)) else (listOf(line) + list)
                        }
                    }
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    Log.w(TAG, "日志流异常，退避后重连", t)
                }
                // flow 正常结束也走到这里：coreUp 仍为 true 就重订阅。
                // api() 每轮重取，内核重载换了控制端口也能跟上
                delay(logReconnectDelayMs(attempt))
                attempt++
            }
        }
    }

    fun clearLogs() = _logs.update { emptyList() }

    /* ---------- 动作 ---------- */

    fun select(group: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            api().call("/proxies/${urlPathEncode(group)}", "PUT", selectBody(name))
            refresh(forceProxies = true)
        }
    }

    fun setMode(mode: String) {
        if (prefs.mode == mode) return
        prefs.mode = mode
        _state.update { it.copy(mode = mode) }

        // 不能走 PATCH /configs。
        //
        // cmfa 构建里 hub/route/patch_android.go 的 init() 会 SetEmbedMode(true)，
        // 而 configs.go 是 `if !embedMode { r.Patch("/", patchConfigs) }` ——
        // 路由压根不注册，请求实测返回 405 Allow: GET。
        // 之前就是这么写的：点了没反应，界面一直停在旧模式。
        //
        // 改成「写 prefs + 重新装载内核」：Core.load 已带 mode 参数并强制覆盖配置，
        // 这条路径是验证过能生效的（和启动时装载同一条）。
        reloadEngine()
    }

    /* ---------- 测速 ---------- */

    fun testGroup(group: ProxyGroup) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(busy = true) }
            try {
                // Semaphore 限流（见 mapConcurrentLimited）：之前是无限制 async，
                // 一个大分组能同时向内核打几十个 /delay，延迟被自造拥塞污染
                group.items
                    .filterNot { it.type in NO_DELAY_TYPES || it.type in GROUP_TYPES }
                    .mapConcurrentLimited(TEST_CONCURRENCY) { item -> pingNode(item.name) }
                refresh(forceProxies = true)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun testAll() {
        viewModelScope.launch(Dispatchers.IO) {
            val nodes = _state.value.groups
                .flatMap { it.items }
                .filterNot { it.type in NO_DELAY_TYPES || it.type in GROUP_TYPES }
                .distinctBy { it.name }
            if (nodes.isEmpty()) return@launch

            _state.update { it.copy(busy = true) }
            try {
                // 与 testGroup 同一套限流。之前 chunked 分批是「一批全等最慢的
                // 那个才发下一批」，Semaphore 是有空位就补发，总时长更短
                nodes.mapConcurrentLimited(TEST_CONCURRENCY) { item -> pingNode(item.name) }
                refresh(forceProxies = true)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun testNode(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            // 标记「这个节点正在测」：延迟胶囊据此播放进行中动效，
            // 测完（无论成功失败）立刻移除
            _state.update { it.copy(testingNodes = it.testingNodes + name) }
            try {
                pingNode(name)
                refresh(forceProxies = true)
            } finally {
                _state.update { it.copy(testingNodes = it.testingNodes - name) }
            }
        }
    }

    /**
     * 测单个节点延迟，返回毫秒；null = 本次失败（超时 / 不通 / 接口无响应）。
     *
     * 超时统一 5000ms、地址用 prefs.testUrl（高级设置可选，默认 gstatic
     * HTTP 204）。结果本身不直接写 UI：内核会把这次测速记进节点 history，
     * 随后 refresh 拉 /proxies 时由 delayState 推导展示状态（失败保留
     * 上次有效值并标超时）。返回值留给调用方区分成败，别把失败当 0ms。
     */
    private suspend fun pingNode(name: String): Int? = withContext(Dispatchers.IO) {
        val result = api().call(
            "/proxies/${urlPathEncode(name)}/delay" +
                "?timeout=$TEST_TIMEOUT_MS&url=${urlPathEncode(prefs.testUrl)}",
        )
        parseDelayResponse(result)
    }

    /* ---------- 连接 ---------- */

    fun closeConnection(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            api().call("/connections/${urlPathEncode(id)}", "DELETE")
            refresh()
        }
    }

    fun closeAllConnections() {
        viewModelScope.launch(Dispatchers.IO) {
            api().call("/connections", "DELETE")
            refresh()
        }
    }

    /* ---------- 配置 ---------- */

    fun importSubscription(url: String, name: String? = null) {
        if (url.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(busy = true, lastError = null) }
            runCatching { store.importFromUrl(url.trim(), name) }
                .onSuccess { meta ->
                    _profiles.value = store.profiles()
                    activateInternal(meta.id)
                    prefs.lastUpdateAt = System.currentTimeMillis()
                }
                .onFailure { t -> _state.update { it.copy(lastError = t.message ?: "订阅导入失败") } }
            _state.update { it.copy(busy = false) }
        }
    }

    fun importFromText(text: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(busy = true, lastError = null) }
            runCatching { store.importFromText(text, name) }
                .onSuccess { meta ->
                    _profiles.value = store.profiles()
                    activateInternal(meta.id)
                }
                .onFailure { t -> _state.update { it.copy(lastError = t.message ?: "配置导入失败") } }
            _state.update { it.copy(busy = false) }
        }
    }

    fun refreshProfile(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(busy = true, lastError = null) }
            runCatching {
                store.refreshProfile(id)
                prefs.lastUpdateAt = System.currentTimeMillis()
                _profiles.value = store.profiles()
                if (prefs.activeProfileId == id) activateInternal(id)
            }.onFailure { t ->
                _state.update { it.copy(lastError = t.message ?: "订阅刷新失败") }
            }
            _state.update { it.copy(busy = false) }
        }
    }

    fun setAutoUpdate(enabled: Boolean) {
        prefs.autoUpdate = enabled
        _state.update { it.copy(autoUpdate = enabled) }
    }

    fun activateProfile(id: String) {
        // 点的就是当前订阅：不重复校验/重载（代理页的机场胶囊点到已选中的那颗不算操作）
        if (id == prefs.activeProfileId) return
        viewModelScope.launch(Dispatchers.IO) {
            // 切机场要做校验 + 重载内核/重启隧道，期间置 busy 让头部转圈、胶囊禁用，
            // 避免连点两个机场导致两次重载并发
            _state.update { it.copy(busy = true) }
            try {
                activateInternal(id)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /**
     * 保存某个策略组的节点卡片自定义顺序（代理页长按拖拽排序）。
     *
     * 只记「顺序数组」，不记组里有哪些节点：订阅更新增减节点时，
     * 已在顺序里的保留在前，新节点按原顺序补在后面（见 applyNodeOrder）。
     */
    fun reorderNodes(group: String, names: List<String>) {
        if (group.isBlank() || names.isEmpty()) return
        val current = _state.value.nodeOrder
        if (current[group] == names) return
        val updated = current + (group to names)
        prefs.nodeOrder = encodeNodeOrder(updated)
        _state.update { it.copy(nodeOrder = updated) }
    }

    /**
     * 应用某个配置。校验通过后重载内核，并把「解析出多少节点 / 多少分组」
     * 反馈到界面上 —— 否则用户只能看到一个空白的代理页，不知道是导入成功还是失败。
     */
    private suspend fun activateInternal(id: String) {
        val file = runCatching { store.activate(id) }.getOrElse {
            _state.update { s -> s.copy(lastError = "配置读取失败：${it.message}") }
            return
        }

        val err = runCatching { store.validate(file.absolutePath) }.getOrElse { it.message }
        if (err != null) {
            _state.update { it.copy(lastError = "配置无效：$err") }
            return
        }

        val (nodeCount, groupCount) = Core.countProxies(file.absolutePath)
        prefs.activeProfileId = id
        _activeProfileId.value = id

        // 正在建隧道时不能写无 TUN 配置（会把刚建的隧道覆盖掉），记待重载
        when {
            MihomoVpnService.active -> restart()
            MihomoVpnService.starting -> reloadPending.set(true)
            else -> reloadWithoutTun()
        }
        refresh(forceProxies = true)

        _state.update { s ->
            s.copy(
                lastError = if (nodeCount == 0) {
                    "这份配置里没有可用的节点（proxies 为空），检查订阅内容"
                } else {
                    null
                },
                importHint = "已导入 $nodeCount 个节点 · $groupCount 个分组",
            )
        }
    }

    fun deleteProfile(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            store.deleteProfile(id)
            _profiles.value = store.profiles()
            if (prefs.activeProfileId == id) {
                prefs.activeProfileId = null
                _activeProfileId.value = null
            }
        }
    }

    /* ---------- geo 数据 ---------- */

    /**
     * 确保 GeoSite.dat / geoip.metadb 存在且不过期。
     *
     * 这两个文件缺了的话，buildConfig 里的 stripGeoRules() 会把 GEOIP / GEOSITE
     * 规则整段剥掉（日志：跳过 GEOIP 规则（缺 geo 数据文件）），分流退回
     * 纯域名匹配 —— 国内 IP 没被域名规则覆盖就会绕道走代理，国外 IP 也可能直连。
     *
     * 下载完成且内核正在跑时重载一次配置，让被剥掉的规则立刻生效。
     */
    private suspend fun ensureGeoData() = withContext(Dispatchers.IO) {
        val home = File(MihomoVpnService.homeDirOf(getApplication()))
        // 传 lambda 让 geo 下载每轮重读 mixed-port 并优先走内核代理
        // （直连 GitHub 国内大概率失败）；内核还没起来时第一轮会快速失败，
        // GeoDataManager 内部退避重试等它起来。ensure 自带单飞，
        // 启动时和连接成功后重复触发也只会真跑一份。
        //
        // 端口优先问内核 /configs 实际在听的那个：prefs.mixedPort 只是设置值，
        // 万一被别的客户端占着没绑上（比如 FlClash 也用 7890），拿它下载会
        // 一直打到空端口，只能死等直连 —— 国内直连 GitHub 基本下不下来，
        // geo 数据长期缺失 → GEOIP/GEOSITE 规则被剥掉 → 规则模式分流失效。
        val downloaded = runCatching {
            GeoDataManager.ensure(home) {
                runCatching { api().call("/configs").obj()?.int("mixed-port") }
                    .getOrNull() ?: prefs.mixedPort
            }
        }.getOrDefault(false)
        if (!downloaded) return@withContext

        // 三种状态分别处理：
        //  - 已连 VPN：重启隧道，让新下载的 geo 数据生效
        //  - 正在建隧道：别插手（建网期间写配置会把隧道覆盖掉），
        //    记一笔待重载，隧道起来后由轮询消费
        //  - 未连 VPN：内核也已经装载过一份被剥掉 GEOIP/GEOSITE 的配置（看节点/测速用的），
        //    不重载的话要等到下次连上才会用上完整规则
        when {
            MihomoVpnService.active -> {
                Log.i(TAG, "geo 数据已更新，重启隧道让 GEOIP/GEOSITE 规则生效")
                runCatching { restart() }
            }
            MihomoVpnService.starting -> {
                geoReloadPending.set(true)
                Log.i(TAG, "geo 数据已更新，但隧道正在建立，记待重载、起来后消费")
            }
            else -> {
                Log.i(TAG, "geo 数据已更新，重载无 TUN 配置让规则生效")
                // 重载被跳过说明状态刚变了（用户正好在连）：转记待重载，
                // 别让这轮下载的生效机会就这么丢掉
                if (!reloadWithoutTun()) geoReloadPending.set(true)
            }
        }
    }

    /**
     * 轮询每轮调用：捕捉隧道状态边沿，并消费 geo 待重载。
     *
     * 连接成功（active 由 false 变 true）后补触发一次 geo ensure：
     * 启动时那次可能因为代理还没通、直连又失败而没下下来，
     * 连上之后走代理成功率最高。文件已新鲜时 ensure 立刻返回，
     * 正在下载时单飞合并，都不会重复下载。
     */
    private suspend fun onTunnelStateObserved(vpnUp: Boolean) {
        val wasUp = lastVpnUp.getAndSet(vpnUp)
        if (vpnUp && !wasUp) {
            viewModelScope.launch { ensureGeoData() }
        }
        consumeGeoReloadPending(vpnUp)
        consumeTunnelReloadPending(vpnUp)
    }

    /**
     * 消费隧道建立期间记下的设置待重载（换栈 / 改 MTU / 换 DNS 等）。
     *
     * 以前建网期间点设置：写进了 prefs，但 reloadWithoutTun 被 starting 挡住直接返回，
     * 正在建的隧道仍用旧参数，之后也不会自己再重载 —— 用户看到的就是「改了没用」。
     * 现在记一笔，等隧道起来重启一次让新参数生效；建网失败则重载无 TUN 配置。
     */
    private suspend fun consumeTunnelReloadPending(vpnUp: Boolean) {
        if (!reloadPending.get()) return
        when {
            vpnUp -> {
                if (!reloadPending.compareAndSet(true, false)) return
                if (!MihomoVpnService.active) {
                    reloadPending.set(true)
                    return
                }
                Log.i(TAG, "隧道已建立，消费设置待重载：重启隧道让新参数生效")
                runCatching { restart() }
            }
            MihomoVpnService.starting -> Unit
            else -> {
                if (!reloadPending.compareAndSet(true, false)) return
                Log.i(TAG, "隧道未起来，消费设置待重载：重载无 TUN 配置")
                if (!reloadWithoutTun()) reloadPending.set(true)
            }
        }
    }

    /**
     * 消费 geo 待重载。每轮轮询都查而不是只在边沿查：
     * 待重载可能在隧道已起来、边沿已被轮询看过之后才被置位
     * （下载完成与建网完成几乎同时），只看边沿会漏。
     */
    private suspend fun consumeGeoReloadPending(vpnUp: Boolean) {
        if (!geoReloadPending.get()) return
        when {
            vpnUp -> {
                // 抢到才重载，防轮询与手动刷新并发时重启两次
                if (!geoReloadPending.compareAndSet(true, false)) return
                // 重载前复查仍 active：用户刚点断开时绝不能 restart 把隧道拉回来。
                // 复查与 restart 之间用户再点断开的竞态由 restart 的代号守卫兜住
                if (!MihomoVpnService.active) {
                    geoReloadPending.set(true)
                    return
                }
                Log.i(TAG, "隧道已起来，消费 geo 待重载：重启隧道让规则生效")
                runCatching { restart() }
            }
            MihomoVpnService.starting -> {
                // 还在建，等它起来或失败，下一轮轮询再消费
            }
            else -> {
                // 建网失败 / 用户取消 / 已断开：隧道没起来，
                // 改为重载无 TUN 配置，geo 规则在看节点/测速时也能生效
                if (!geoReloadPending.compareAndSet(true, false)) return
                Log.i(TAG, "隧道未起来，消费 geo 待重载：重载无 TUN 配置")
                // 又被跳过（状态又变了）就把待办放回去，下一轮再处理
                if (!reloadWithoutTun()) geoReloadPending.set(true)
            }
        }
    }

    /* ---------- 自更新 ---------- */

    /** 当前安装的版本名（如 2.0.13）。 */
    private fun currentVersionName(): String = runCatching {
        val ctx = getApplication<Application>()
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    /**
     * 检查新版本。查到就写进 state，由设置页展示「有新版本」入口。
     *
     * 查不到不能再静默跳过：之前断网、GitHub API 限流（连别的 VPN 时共享出口 IP
     * 常被 403）、解析失败全都直接 return，界面停在「已是最新」，用户点了
     * 以为按钮坏了。现在检查期间置 updateChecking（按钮变「检查中…」），
     * 失败把按通道汇总的原因写进 updateError 显示出来。
     */
    fun checkUpdate(silent: Boolean = false) {
        if (_state.value.updateChecking) return
        _state.update { it.copy(updateChecking = true, updateError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            var result = fetchLatestReleaseInfo()
            // 开机自动检查时网络/内核可能还没就绪：静默检查失败后再等 6 秒重试一次，
            // 仍失败就当作「这次没查到」，不弹窗也不把错误写在设置页
            if (silent && result.isFailure) {
                delay(6000)
                result = fetchLatestReleaseInfo()
            }
            result.onSuccess { latest ->
                val current = currentVersionName()
                if (current.isBlank() || !UpdateChecker.isNewer(latest.version, current)) {
                    _state.update {
                        it.copy(updateVersion = null, updateError = null, updateChecking = false, updateDialog = false)
                    }
                } else {
                    // 发现新版本才弹窗；手动检查与开机自动检查同一条路径
                    _state.update {
                        it.copy(
                            updateVersion = latest.version,
                            updateError = null,
                            updateChecking = false,
                            updateDialog = true,
                        )
                    }
                }
            }.onFailure { t ->
                if (silent) {
                    _state.update { it.copy(updateChecking = false, updateError = null) }
                } else {
                    _state.update {
                        it.copy(updateChecking = false, updateError = "检查更新失败：${t.message ?: "网络异常"}")
                    }
                }
            }
        }
    }

    /** 查最新 Release：端口优先用内核实际 mixed-port，读不到再退回设置值。 */
    private suspend fun fetchLatestReleaseInfo(): Result<UpdateChecker.ReleaseInfo> {
        val proxyPort = runCatching { api().call("/configs").obj()?.int("mixed-port") }.getOrNull()
            ?: prefs.mixedPort
        return runCatching { UpdateChecker.latest(proxyPort) }.getOrElse { Result.failure(it) }
    }

    /** 关掉新版本弹窗（设置页的「发现新版本」入口与下载进度不受影响）。 */
    fun dismissUpdateDialog() {
        _state.update { it.copy(updateDialog = false) }
    }

    /** 下载新版本 APK。下载完成后 state.updateApkPath 非空，UI 据此提示安装。 */
    fun downloadUpdate() {
        val s = _state.value
        if (s.updateVersion == null || s.updateProgress != null) return
        // 新一轮下载会话：清掉上一轮的取消标记。
        // 必须在查版本信息之前就清 —— 否则用户在这几百毫秒里点取消，
        // 标记会被后面的流程抹掉，下载照跑。
        UpdateChecker.resetCancel()
        _state.update { it.copy(updateProgress = 0f, updateError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            // 本应用被 addDisallowedApplication 排除在 VPN 外，直连 GitHub 很慢；
            // 优先走内核 mixed-port（机场线路），代理不可用再让下载器自己回退直连。
            // 端口以内核实际配置为准；接口读不到时回退用户设置值（不是写死的 7890 ——
            // 用户把端口改成 7891 后，写死的默认值会连到别人占着的端口上）。
            val proxyPort = runCatching { api().call("/configs").obj()?.int("mixed-port") }.getOrNull()
                ?: prefs.mixedPort
            // 查版本信息同样走「代理→直连，API→网页」多通道：
            // 共享出口被 GitHub API 限流（403）时也要能拿到下载地址
            val info = UpdateChecker.latest(proxyPort).getOrNull()
            if (info == null) {
                _state.update { it.copy(updateProgress = null, updateError = "获取版本信息失败") }
                return@launch
            }
            // onProgress 必须具名传：混合用了具名参数后，括号外尾随 lambda 无处安放
            // （函数最后一个参数是 mixedPort: Int，不是函数类型，Kotlin 不会把它当尾随 lambda）
            val apk = UpdateChecker.download(
                ctx = getApplication(),
                url = info.apkUrl,
                onProgress = { done, total ->
                    // 取消后这个回调还可能被调几次（download 线程不知道用户点了取消）：
                    // 不挡住的话 updateProgress 又被打成非空，界面重新弹出「正在下载」，
                    // 而且 downloadUpdate 的入口判断也会被卡住、点不了重新下载。
                    if (total > 0 && !UpdateChecker.isCancelled()) {
                        _state.update { it.copy(updateProgress = (done * 100 / total) / 100f) }
                    }
                },
                mixedPort = proxyPort,
            )
            if (apk == null) {
                // 用户自己点的取消：不算失败，不给红字，只回到「发现新版本」状态
                if (UpdateChecker.isCancelled()) {
                    _state.update { it.copy(updateProgress = null, updateError = null) }
                } else {
                    _state.update { it.copy(updateProgress = null, updateError = "下载失败，检查网络后重试") }
                }
            } else {
                _state.update {
                    it.copy(updateProgress = null, updateApkPath = apk.absolutePath)
                }
            }
        }
    }

    /** 取消正在进行的下载：掐掉连接、清掉进度，留在「发现新版本」状态可重新点下载。 */
    fun cancelUpdate() {
        UpdateChecker.cancelDownload()
        _state.update { it.copy(updateProgress = null, updateError = null) }
    }

    /** 用户点了「取消更新」或安装完，清掉状态。 */
    fun dismissUpdate() {
        _state.update {
            it.copy(
                updateVersion = null,
                updateProgress = null,
                updateApkPath = null,
                updateError = null,
                updateDialog = false,
            )
        }
    }

    private suspend fun autoUpdateIfNeeded() {
        if (!prefs.autoUpdate) return
        val id = prefs.activeProfileId ?: return
        val meta = store.profiles().firstOrNull { it.id == id } ?: return
        if (meta.source != "url" || meta.url.isBlank()) return
        if (System.currentTimeMillis() - prefs.lastUpdateAt < AUTO_UPDATE_INTERVAL) return

        withContext(Dispatchers.IO) {
            runCatching {
                store.refreshProfile(id)
                prefs.lastUpdateAt = System.currentTimeMillis()
                _profiles.value = store.profiles()
            }
        }
    }

    /**
     * 停掉再起一遍隧道。用于改 MTU / 换内核栈 / geo 数据更新后让配置生效。
     *
     * keepSession=true：这是内部重建，用户没点过断开，「已运行」不该清零。
     */
    fun restart() {
        val ctx = getApplication<Application>()
        // 领新代号：之前的 restart 若还在等 900ms，它的 start 自动作废，
        // 只有最后一次 restart 能真正把隧道拉起来
        val generation = restartGeneration.incrementAndGet()
        MihomoVpnService.stop(ctx)
        viewModelScope.launch {
            delay(900)
            // 等待期间用户点了断开/取消/手动连接，代号已被推进：
            // 这个延迟的 start 必须丢弃，否则「点了断开它自己又连回来」
            if (generation != restartGeneration.get()) {
                Log.i(TAG, "restart 已被更新的操作取代，丢弃延迟启动")
                return@launch
            }
            MihomoVpnService.start(ctx, keepSession = true)
        }
    }

    /**
     * 本地引擎设置改动后让内核重新装载。
     *
     * - 隧道已连接：重启隧道让新参数（TUN 栈 / MTU / DNS…）生效；
     * - 正在建隧道：不打断（建网中写无 TUN 配置会把隧道覆盖掉），
     *   记一笔待重载，等这一轮建网结束由轮询消费；
     * - 未连接：重载无 TUN 内核配置。
     */
    private fun reloadEngine() {
        if (MihomoVpnService.active) {
            restart()
            return
        }
        if (MihomoVpnService.starting) {
            reloadPending.set(true)
            Log.i(TAG, "隧道正在建立，设置改动记为待重载")
            return
        }
        viewModelScope.launch { reloadWithoutTun() }
    }

    fun setTunStack(stack: String) {
        val value = Prefs.normalizeTunStack(stack)
        val changed = prefs.tunStack != value
        if (changed) prefs.tunStack = value
        // 不管变没变都同步进状态：界面高亮永远跟着实际生效值走
        _state.update { it.copy(tunStack = value) }
        if (!changed) return
        Log.i(TAG, "TUN 栈切换为 $value")
        reloadEngine()
    }

    fun setMtu(value: Int) {
        if (value !in 1280..16000) return
        val changed = prefs.mtu != value
        if (changed) prefs.mtu = value
        _state.update { it.copy(mtu = value) }
        if (changed) reloadEngine()
    }

    /**
     * 切换 DNS 预设。
     *
     * 必须重载内核才生效 —— nameserver 是配置装配阶段写进配置的，
     * 不重建配置就还是旧的那套。
     */
    fun setDnsPreset(preset: String) {
        val value = if (preset == "doh") "doh" else "system"
        val changed = prefs.dnsPreset != value
        if (changed) {
            prefs.dnsPreset = value
            Core.setDnsPreset(value)
        }
        _state.update { it.copy(dnsPreset = value) }
        if (changed) reloadEngine()
    }

    /**
     * 切换内核混合代理端口。
     *
     * 必须重载内核才生效 —— mixed-port 是配置装配阶段写进配置的。
     * 端口范围 1024..65535：1024 以下要 root，超出 65535 无效。
     * 校验失败返回 false，让界面把输入框还原成旧值，而不是静默吞掉。
     */
    fun setMixedPort(port: Int): Boolean {
        if (port !in 1024..65535) return false
        val changed = prefs.mixedPort != port
        if (changed) {
            prefs.mixedPort = port
            Core.setMixedPort(port)
        }
        _state.update { it.copy(mixedPort = port) }
        if (changed) reloadEngine()
        return true
    }

    /**
     * 切换是否接管 IPv6。
     *
     * TUN 的 v6 地址/路由/DNS 与内核 dns.ipv6 必须同步开关，所以和
     * DNS 预设一样走「写 prefs + 自动重连/重载」，不让用户自己记得重连。
     */
    fun setAllowIpv6(enabled: Boolean) {
        val changed = prefs.allowIpv6 != enabled
        if (changed) {
            prefs.allowIpv6 = enabled
            Core.setAllowIpv6(enabled)
        }
        _state.update { it.copy(allowIpv6 = enabled) }
        if (changed) reloadEngine()
    }

    /**
     * 切换测速地址。只认 TEST_URL_OPTIONS 里的值。
     *
     * 不自动重连：手动测速直接读 prefs 立即生效；内核分组自动测速
     * 在下次连接/重载时由 loadConfigured 传进去。为一个测速地址
     * 把正在用的隧道断开重连，代价大于收益（设置页文案已说明）。
     */
    fun setTestUrl(url: String) {
        if (TEST_URL_OPTIONS.none { it.first == url }) return
        if (prefs.testUrl != url) {
            prefs.testUrl = url
            Core.setTestUrl(url)
        }
        _state.update { it.copy(testUrl = url) }
    }

    fun setLogLevel(level: Int) {
        prefs.logLevel = level
        prefs.logLevelApi = LOG_LEVEL_NAMES.getOrElse(level) { "info" }
        Core.setLogLevel(level)
        // 同时驱动 logLoop 以新级别重新订阅 /logs
        _state.update { it.copy(logLevel = level) }
    }

    /* ---------- 按应用分流 ---------- */

    val splitMode: String get() = prefs.splitMode
    val splitPackages: String get() = prefs.splitPackages

    fun applySplit(mode: String, packages: Collection<String>) {
        prefs.splitMode = mode
        val joined = packages.joinToString(",")
        prefs.splitPackages = joined
        // 同步进状态流：概览副标题要立刻反映「只代理 N 个应用」，
        // 否则用户改完分流回到概览，看到的还是旧描述。
        _state.update { it.copy(splitMode = mode, splitPackages = joined) }

        // 直连模式下分流形同虚设：流量就算进了 TUN 也被全部放行直连，
        // 用户设了「只代理这几个应用」却发现谷歌/TG 全打不开，很难自己想到是这个原因。
        // 设分流显然意味着用户想走代理，这里直接纠正回规则模式并说明。
        val needModeFix = mode != "off" && prefs.mode == "direct"
        if (needModeFix) {
            prefs.mode = "rule"
            _state.update {
                it.copy(
                    mode = "rule",
                    importHint = "已切回规则模式：直连模式下分流不生效，流量不会走代理",
                )
            }
        }

        reloadEngine()
    }

    /* ---------- 一键自动配置 ---------- */

    /**
     * 一键把参数调到推荐值。
     *
     * 默认值是根据常见机型和机场订阅踩过的坑定的：
     *  - TUN 栈 mips：内核内置纯 Go IP 栈（内核 TUN 默认栈），不用 gvisor 那套大内存实现
     *  - MTU 9000：减少分片开销，sing-tun 内部会自己处理
     *  - 日志 info：debug 会拖慢轮询
     *  - 分流保持用户当前选择（不动他勾好的应用），只在未设置时给 off
     */
    fun applyAutoConfig() {
        prefs.tunStack = "mips"
        prefs.mtu = 9000
        prefs.logLevel = 3
        prefs.logLevelApi = "info"
        Core.setLogLevel(3)

        if (prefs.splitMode !in listOf("include", "exclude")) {
            prefs.splitMode = "off"
        }
        _state.update {
            it.copy(
                tunStack = "mips",
                mtu = 9000,
                logLevel = 3,
                splitMode = prefs.splitMode,
                importHint = "已应用推荐配置：Mips 栈 · MTU 9000 · 日志信息级" +
                    if (prefs.splitMode != "off") " · 保留当前分流设置" else "",
            )
        }

        reloadEngine()
    }

    /* ---------- 开关 ---------- */

    /**
     * 每次点击都先清掉 connecting 再决定动作。
     *
     * 之前的问题：VPN 还没建好时点一下（看着像「断开」），
     * 代码判断 active 仍为 false，于是又走一次「连接」，界面一直卡在「正在建立隧道…」。
     */
    fun toggleVpnRequested(): Boolean {
        val ctx = getApplication<Application>()
        if (MihomoVpnService.active) {
            beginDisconnecting()
            MihomoVpnService.stop(ctx)
            return true
        }
        // 用户主动连接：之前建网期间记下的待重载由新隧道直接读 prefs 生效，清掉即可
        reloadPending.set(false)
        if (_state.value.connecting) {
            // 正在连接中被再次点击 = 取消
            cancelConnecting()
            return false
        }
        beginConnecting()
        MihomoVpnService.start(ctx)
        return true
    }

    fun beginConnecting() {
        // 用户手动连接取代任何还在等待的 restart 延迟启动
        restartGeneration.incrementAndGet()
        // 每次新尝试都清掉上一次的失败原因，否则旧错误会永远挂在界面上
        MihomoVpnService.clearError()
        // 用户手动重新连 = 新会话：退避层级也归零，别让上次连败的 30 分钟冷却拖累这次
        MihomoVpnService.resetAutoRebuildBackoff()
        _state.update { it.copy(connecting = true, lastError = null, coreError = null) }
        connectWatchdog?.cancel()
        connectWatchdog = viewModelScope.launch {
            delay(CONNECT_TIMEOUT)
            if (_state.value.connecting && !MihomoVpnService.active) {
                MihomoVpnService.cancel(getApplication())
                _state.update {
                    it.copy(
                        connecting = false,
                        lastError = MihomoVpnService.lastError
                            ?: "建立隧道超时，检查是否已有其它 VPN 在运行",
                    )
                }
            }
        }
    }

    fun beginDisconnecting() {
        // 用户主动断开：作废 restart 还在等待的延迟启动，
        // 否则 900ms 后隧道会被它自己拉回来
        restartGeneration.incrementAndGet()
        _state.update { it.copy(connecting = true) }
        connectWatchdog?.cancel()
        connectWatchdog = viewModelScope.launch {
            delay(CONNECT_TIMEOUT)
            if (_state.value.connecting) {
                _state.update { it.copy(connecting = false) }
            }
        }
    }

    private fun cancelConnecting() {
        // 取消连接同样作废 restart 的延迟启动，理由同 beginDisconnecting
        restartGeneration.incrementAndGet()
        connectWatchdog?.cancel()
        MihomoVpnService.cancel(getApplication())
        _state.update { it.copy(connecting = false, lastError = null) }
    }

    fun onVpnDenied() {
        connectWatchdog?.cancel()
        _state.update { it.copy(lastError = "VPN 授权被拒绝，无法建立 TUN", connecting = false) }
    }

    fun showError(message: String) {
        connectWatchdog?.cancel()
        _state.update { it.copy(lastError = message, connecting = false) }
    }

    fun dismissError() {
        MihomoVpnService.clearError()
        _state.update { it.copy(lastError = null, coreError = null) }
    }

    fun dismissHint() = _state.update { it.copy(importHint = null) }

    companion object {
        private const val TAG = "AppViewModel"
        private const val POLL_INTERVAL = 2000L
        /** 速率采样的有效间隔区间：太短会被抖动放大，太长（断线回来）算出来没意义 */
        private const val MIN_SAMPLE_GAP = 200L
        private const val MAX_SAMPLE_GAP = 10_000L
        private const val EXIT_IP_URL = "https://api.ipify.org"
        /** Settings.Secure 里的系统级 VPN 配置项名，官方无常量，只能写字面量 */
        private const val ALWAYS_ON_VPN_APP = "always_on_vpn_app"
        private const val ALWAYS_ON_VPN_LOCKDOWN = "always_on_vpn_lockdown"
        private const val PROXY_EVERY = 3
        private const val MAX_LOGS = 200
        /** 测速并发上限：再大就把内核拨号队列顶满，量出的延迟失真 */
        private const val TEST_CONCURRENCY = 6
        private const val CONNECT_TIMEOUT = 15_000L
        private const val CORE_BOOT_TIMEOUT = 20_000L
        private const val DEFAULT_PORT = 19090
        /** 单节点测速超时，与内核分组测速统一 5 秒 */
        private const val TEST_TIMEOUT_MS = 5000
        private const val AUTO_UPDATE_INTERVAL = 6 * 60 * 60 * 1000L

        private val NO_DELAY_TYPES = setOf("Direct", "Reject", "Compatible", "Pass")
        private val GROUP_TYPES = setOf("Selector", "URLTest", "Fallback", "LoadBalance", "Relay")
        private val LOG_LEVEL_NAMES = listOf("silent", "error", "warning", "info", "debug", "verbose")
    }
}
