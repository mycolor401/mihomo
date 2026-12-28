package dev.jishu.mihomo.data

import android.app.Application
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.jishu.mihomo.core.Core
import dev.jishu.mihomo.core.PortPicker
import dev.jishu.mihomo.vpn.MihomoVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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

    /** 当前安装的应用版本名（如 2.0.13），设置页展示用。 */
    val appVersion: String get() = currentVersionName()

    private var tick = 0

    /** 实时速率的采样基准：上一次的累计流量与采样时刻，两次相减算出速率。 */
    private var lastUpBytes = 0L
    private var lastDownBytes = 0L
    private var lastSampleAt = 0L

    /** 「连接中」超时守护：卡住就自动回落到未连接并报错。 */
    private var connectWatchdog: Job? = null

    /** 代理链路健康检查连续失败次数，任一次成功立即清零。 */
    private var healthFailures = 0

    /** 上一次「健康检查触发自动重建」的时刻，用来冷却，避免节点挂了时反复重建 */
    private var lastAutoRebuildAt = 0L

    /**
     * 连续自动重建的退避层级：0→3分钟、1→6分钟、2→12分钟、3+→30分钟。
     *
     * 节点自己挂了时重建救不回来，写死 3 分钟冷却会整夜反复重建（实测日志里
     * 一晚上几十次 mihomo loaded）。退避后连败会沉到 30 分钟一次；
     * 任意一次探测成功就归零（见 chargeHealthCheck）。
     */
    private var autoRebuildLevel = 0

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
        // 自更新检查：发现新版本在设置页提示
        viewModelScope.launch { checkUpdate() }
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
            Core.loadWithDns(
                config.absolutePath, 0,
                prefs.tunStack, prefs.mtu, prefs.secret,
                prefs.splitMode, prefs.splitPackages,
                "127.0.0.1:$port",
                prefs.mode,
                prefs.dnsPreset,
                prefs.mixedPort,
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

    private suspend fun reloadWithoutTun() = withContext(Dispatchers.IO) {
        // 同上：建网过程中绝不写入无 TUN 配置
        if (MihomoVpnService.active || MihomoVpnService.starting) return@withContext
        try {
            // 先停掉：否则旧实例还占着上一个端口，重载会叠加监听
            runCatching { Core.stop() }
            val port = pickPort()
            val config = store.ensureRuntimeConfig()
            Core.init(MihomoVpnService.homeDirOf(getApplication()))
            Core.loadWithDns(
                config.absolutePath, 0,
                prefs.tunStack, prefs.mtu, prefs.secret,
                prefs.splitMode, prefs.splitPackages,
                "127.0.0.1:$port",
                prefs.mode,
                prefs.dnsPreset,
                prefs.mixedPort,
            )
            _state.update { it.copy(coreError = null) }
        } catch (t: Throwable) {
            val reason = t.message ?: t.javaClass.simpleName
            _state.update { it.copy(coreError = "内核重载失败：$reason") }
        }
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
        var lastHealthAt = 0L
        while (currentCoroutineContext().isActive) {
            refresh()
            // 健康检查：TUN 还在、界面显示已连接，但内核其实已经出不去流量时自动重建隧道。
            // 触发场景实测：手机夜间省电后底层网络重置，内核出站 socket 粘在旧网卡上，
            // 日志里整屏 dial tcp ... i/o timeout / write udp ... operation not permitted，
            // 而 UI 依旧显示「已连接」，用户看到的就是「连着穿云但手机没网」。
            val now = System.currentTimeMillis()
            if (now - lastHealthAt >= HEALTH_INTERVAL) {
                lastHealthAt = now
                chargeHealthCheck()
            }
            delay(POLL_INTERVAL)
        }
    }

    /**
     * 连着 VPN 时探一下代理是否真的通；连续失败就到点重建隧道。
     *
     * 只在「VPN 已连接」时才探 —— 没连的时候本来就不通，探了没意义还扰民。
     * 探测走内核 mixed-port（不是直连），这样测的是「代理链路通不通」而不是本机网通不通。
     */
    private suspend fun chargeHealthCheck() = withContext(Dispatchers.IO) {
        if (!MihomoVpnService.active) {
            healthFailures = 0
            return@withContext
        }
        val ok = runCatching { probeProxy() }.getOrDefault(false)
        if (ok) {
            healthFailures = 0
            // 通了就把退避层级归零：下次再出问题重新从 3 分钟起
            autoRebuildLevel = 0
            return@withContext
        }
        healthFailures++
        Log.w(TAG, "代理链路健康检查失败 $healthFailures/$HEALTH_FAIL_THRESHOLD")
        if (healthFailures >= HEALTH_FAIL_THRESHOLD) {
            healthFailures = 0
            // 冷却：节点自己挂了（而不是本地网络变了）时，重建也没用。
            // 用退避（3→6→12→30 分钟）而不是写死的 3 分钟 —— 节点挂了整夜
            // 反复重建只会白耗电、刷日志、通知栏反复闪「重连中」。
            val now = System.currentTimeMillis()
            val cooldown = autoRebuildDelayMs(autoRebuildLevel)
            if (now - lastAutoRebuildAt < cooldown) {
                Log.i(TAG, "健康检查失败，但刚重建过（冷却 ${cooldown / 60_000} 分钟），跳过本次")
                return@withContext
            }
            lastAutoRebuildAt = now
            autoRebuildLevel++
            Log.i(
                TAG,
                "代理连续 $HEALTH_FAIL_THRESHOLD 次探测失败，自动重建隧道" +
                    "（第 $autoRebuildLevel 次，下次冷却 ${autoRebuildDelayMs(autoRebuildLevel) / 60_000} 分钟）",
            )
            MihomoVpnService.rebuildNow(getApplication())
        }
    }

    /** 经内核 mixed-port 探一个 204 小页面，返回是否通。 */
    private fun probeProxy(): Boolean {
        val port = prefs.mixedPort
        if (port <= 0) return false
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port))
        val client = OkHttpClient.Builder()
            .proxy(proxy)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        return client.newCall(Request.Builder().url(TEST_URL).head().build()).execute().use { resp ->
            resp.isSuccessful
        }
    }

    fun refreshAsync() {
        viewModelScope.launch { refresh(forceProxies = true) }
    }

    suspend fun refresh(forceProxies: Boolean = false) = withContext(Dispatchers.IO) {
        val vpnUp = MihomoVpnService.active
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

    /* ---------- 日志 ---------- */

    private suspend fun logLoop() {
        state.map { it.coreUp }.distinctUntilChanged().collectLatest { up ->
            if (!up) return@collectLatest
            api().logs(prefs.logLevelApi).collect { line ->
                _logs.update { list ->
                    if (list.size >= MAX_LOGS) (listOf(line) + list.take(MAX_LOGS - 1)) else (listOf(line) + list)
                }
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
        viewModelScope.launch {
            if (MihomoVpnService.active) restart() else reloadWithoutTun()
        }
    }

    /* ---------- 测速 ---------- */

    fun testGroup(group: ProxyGroup) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(busy = true) }
            group.items
                .filterNot { it.type in NO_DELAY_TYPES || it.type in GROUP_TYPES }
                .map { item -> async { pingNode(item.name) } }
                .awaitAll()
            refresh(forceProxies = true)
            _state.update { it.copy(busy = false) }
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
            nodes.chunked(TEST_CONCURRENCY).forEach { chunk ->
                chunk.map { item -> async { pingNode(item.name) } }.awaitAll()
            }
            refresh(forceProxies = true)
            _state.update { it.copy(busy = false) }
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
    private suspend fun pingNode(name: String) = withContext(Dispatchers.IO) {
        api().call("/proxies/${urlPathEncode(name)}/delay?timeout=4000&url=${urlPathEncode(TEST_URL)}")
        Unit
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
    }

    fun activateProfile(id: String) {
        viewModelScope.launch(Dispatchers.IO) { activateInternal(id) }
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

        if (MihomoVpnService.active) restart() else reloadWithoutTun()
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
        // 传 mixed-port 让 geo 下载优先走内核代理（直连 GitHub 国内大概率失败）；
        // 内核还没起来时第一轮会快速失败，GeoDataManager 内部退避重试等它起来
        val downloaded = runCatching { GeoDataManager.ensure(home, prefs.mixedPort) }.getOrDefault(false)
        if (!downloaded) return@withContext

        // 两种状态都要重载：
        //  - 已连 VPN：重启隧道，让新下载的 geo 数据生效
        //  - 未连 VPN：内核也已经装载过一份被剥掉 GEOIP/GEOSITE 的配置（看节点/测速用的），
        //    不重载的话要等到下次连上才会用上完整规则
        if (MihomoVpnService.active) {
            Log.i(TAG, "geo 数据已更新，重启隧道让 GEOIP/GEOSITE 规则生效")
            runCatching { restart() }
        } else if (MihomoVpnService.starting) {
            // 正在建隧道，别插手 —— 建网期间写配置会把隧道覆盖掉
            Log.i(TAG, "geo 数据已更新，但隧道正在建立，交给下次装载生效")
        } else {
            Log.i(TAG, "geo 数据已更新，重载无 TUN 配置让规则生效")
            runCatching { reloadWithoutTun() }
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
     * 抓不到（断网 / GitHub 限流 / 解析失败）就静默跳过，不打扰用户 ——
     * 更新提示不是核心功能，失败不该弹错误。
     */
    fun checkUpdate() {
        viewModelScope.launch(Dispatchers.IO) {
            val latest = UpdateChecker.latest() ?: return@launch
            val current = currentVersionName()
            if (current.isBlank() || !UpdateChecker.isNewer(latest.version, current)) {
                _state.update { it.copy(updateVersion = null) }
                return@launch
            }
            _state.update { it.copy(updateVersion = latest.version, updateError = null) }
        }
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
            val info = UpdateChecker.latest()
            if (info == null) {
                _state.update { it.copy(updateProgress = null, updateError = "获取版本信息失败") }
                return@launch
            }
            // 本应用被 addDisallowedApplication 排除在 VPN 外，直连 GitHub 很慢；
            // 优先走内核 mixed-port（机场线路），代理不可用再让下载器自己回退直连。
            // 端口以内核实际配置为准；接口读不到时回退用户设置值（不是写死的 7890 ——
            // 用户把端口改成 7891 后，写死的默认值会连到别人占着的端口上）。
            val proxyPort = api().call("/configs").obj()?.int("mixed-port") ?: prefs.mixedPort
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
            it.copy(updateVersion = null, updateProgress = null, updateApkPath = null, updateError = null)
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
        MihomoVpnService.stop(ctx)
        viewModelScope.launch {
            delay(900)
            MihomoVpnService.start(ctx, keepSession = true)
        }
    }

    fun setTunStack(stack: String) {
        if (prefs.tunStack == stack) return
        prefs.tunStack = stack
        if (MihomoVpnService.active) restart() else viewModelScope.launch { reloadWithoutTun() }
    }

    fun setMtu(value: Int) {
        if (value !in 1280..16000) return
        if (prefs.mtu == value) return
        prefs.mtu = value
        if (MihomoVpnService.active) restart() else viewModelScope.launch { reloadWithoutTun() }
    }

    /**
     * 切换 DNS 预设。
     *
     * 必须重载内核才生效 —— nameserver 是配置装配阶段写进配置的，
     * 不重建配置就还是旧的那套。
     */
    fun setDnsPreset(preset: String) {
        val value = if (preset == "doh") "doh" else "system"
        if (prefs.dnsPreset == value) return
        prefs.dnsPreset = value
        Core.setDnsPreset(value)
        if (MihomoVpnService.active) restart() else viewModelScope.launch { reloadWithoutTun() }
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
        if (prefs.mixedPort == port) return true
        prefs.mixedPort = port
        Core.setMixedPort(port)
        if (MihomoVpnService.active) restart() else viewModelScope.launch { reloadWithoutTun() }
        return true
    }

    fun setLogLevel(level: Int) {
        prefs.logLevel = level
        prefs.logLevelApi = LOG_LEVEL_NAMES.getOrElse(level) { "info" }
        Core.setLogLevel(level)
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

        if (MihomoVpnService.active) restart() else viewModelScope.launch { reloadWithoutTun() }
    }

    /* ---------- 一键自动配置 ---------- */

    /**
     * 一键把参数调到推荐值。
     *
     * 默认值是根据常见机型和机场订阅踩过的坑定的：
     *  - TUN 栈 mixed：gvisor 兼容性最好，system 在部分厂商内核上会崩
     *  - MTU 9000：减少分片开销，sing-tun 内部会自己处理
     *  - 日志 info：debug 会拖慢轮询
     *  - 分流保持用户当前选择（不动他勾好的应用），只在未设置时给 off
     */
    fun applyAutoConfig() {
        prefs.tunStack = "mixed"
        prefs.mtu = 9000
        prefs.logLevel = 3
        prefs.logLevelApi = "info"
        Core.setLogLevel(3)

        if (prefs.splitMode !in listOf("include", "exclude")) {
            prefs.splitMode = "off"
        }
        _state.update {
            it.copy(
                importHint = "已应用推荐配置：Mixed 栈 · MTU 9000 · 日志信息级" +
                    if (prefs.splitMode != "off") " · 保留当前分流设置" else "",
            )
        }

        if (MihomoVpnService.active) restart() else viewModelScope.launch { reloadWithoutTun() }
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
        // 每次新尝试都清掉上一次的失败原因，否则旧错误会永远挂在界面上
        MihomoVpnService.clearError()
        // 用户手动重新连 = 新会话：退避层级也归零，别让上次连败的 30 分钟冷却拖累这次
        autoRebuildLevel = 0
        lastAutoRebuildAt = 0L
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
        private const val TEST_CONCURRENCY = 8
        private const val CONNECT_TIMEOUT = 15_000L
        private const val CORE_BOOT_TIMEOUT = 20_000L
        private const val DEFAULT_PORT = 19090
        private const val TEST_URL = "https://www.gstatic.com/generate_204"
        private const val AUTO_UPDATE_INTERVAL = 6 * 60 * 60 * 1000L

        /** 健康检查间隔：太密会白白耗电耗流量，太疏断网后要等很久才自愈 */
        private const val HEALTH_INTERVAL = 30_000L
        /** 连续几次失败才认为「断了」并重建 —— 偶发抖动不算 */
        private const val HEALTH_FAIL_THRESHOLD = 2
        private val NO_DELAY_TYPES = setOf("Direct", "Reject", "Compatible", "Pass")
        private val GROUP_TYPES = setOf("Selector", "URLTest", "Fallback", "LoadBalance", "Relay")
        private val LOG_LEVEL_NAMES = listOf("silent", "error", "warning", "info", "debug", "verbose")
    }
}
