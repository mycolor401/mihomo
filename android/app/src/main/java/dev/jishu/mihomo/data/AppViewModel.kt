package dev.jishu.mihomo.data

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.jishu.mihomo.core.Core
import dev.jishu.mihomo.vpn.MihomoVpnService
import kotlinx.coroutines.Dispatchers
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

/**
 * 唯一的状态持有者：轮询核心 API、订阅核心日志流、执行用户动作。
 *
 * 流畅度相关的三条设计：
 *  1. 流量/连接每 2s 拉一次；代理拓扑（可能几百个节点）降频到每 6s 一次，
 *     用户手动操作后再强制刷新；
 *  2. 状态更新做相等判断，数据没变就不发射，避免无谓重组；
 *  3. 解析放在 Dispatchers.IO，主线程只负责重组。
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = Prefs(app)
    private val store = ConfigStore(app)
    private val api = ClashApi(prefs.secret)

    private val _state = MutableStateFlow(UiState(coreVersion = Core.version(), mode = prefs.mode))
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

    /** 轮询计数：用来把代理拓扑降到低频拉取。 */
    private var tick = 0

    init {
        _profiles.value = store.profiles()
        _activeProfileId.value = prefs.activeProfileId
        viewModelScope.launch { pollLoop() }
        viewModelScope.launch { logLoop() }
        viewModelScope.launch { autoUpdateIfNeeded() }
    }

    /* ---------- 轮询 ---------- */

    private suspend fun pollLoop() {
        while (currentCoroutineContext().isActive) {
            refresh()
            delay(POLL_INTERVAL)
        }
    }

    fun refreshAsync() {
        viewModelScope.launch { refresh(forceProxies = true) }
    }

    /**
     * 拉一次状态。forceProxies=true 时必然刷新代理拓扑（用户刚切过节点/测过速）。
     * 一次 /connections 同时喂：累计流量、连接数、连接列表。
     */
    suspend fun refresh(forceProxies: Boolean = false) = withContext(Dispatchers.IO) {
        val running = MihomoVpnService.active
        val err = MihomoVpnService.lastError
        if (!running) {
            _state.update { prev ->
                if (!prev.running && prev.lastError == err) prev
                else prev.copy(running = false, ready = true, lastError = err)
            }
            if (_connections.value.isNotEmpty()) _connections.value = emptyList()
            return@withContext
        }

        tick++
        val pullProxies = forceProxies || tick % PROXY_EVERY == 1 || _state.value.groups.isEmpty()

        val groups = if (pullProxies) parseProxies(api.call("/proxies").obj()) else _state.value.groups
        val mode = if (pullProxies) parseMode(api.call("/configs").obj(), prefs.mode) else _state.value.mode
        val connRoot = api.call("/connections").obj()
        val current = if (pullProxies) {
            groups.map { it.now }.firstOrNull { it.isNotEmpty() } ?: ""
        } else {
            _state.value.currentProxy
        }

        _connections.value = parseConnections(connRoot)

        val next = _state.value.copy(
            running = true,
            ready = true,
            mode = mode,
            groups = groups,
            currentProxy = current,
            traffic = parseTraffic(connRoot),
            lastError = err,
            startedAt = prefs.lastStartAt,
        )
        // 数据没变就不发射，省掉一次全屏重组
        _state.update { prev -> if (prev == next) prev else next }
    }

    /* ---------- 日志 ---------- */

    private suspend fun logLoop() {
        state.map { it.running }.distinctUntilChanged().collectLatest { running ->
            if (!running) return@collectLatest
            api.logs(prefs.logLevelApi).collect { line ->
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
            api.call("/proxies/${urlPathEncode(group)}", "PUT", selectBody(name))
            refresh(forceProxies = true)
        }
    }

    fun setMode(mode: String) {
        prefs.mode = mode
        _state.update { it.copy(mode = mode) }
        viewModelScope.launch(Dispatchers.IO) {
            api.call("/configs", "PATCH", modeBody(mode))
            refresh(forceProxies = true)
        }
    }

    fun testGroup(group: ProxyGroup) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(busy = true) }
            group.items.map { item ->
                async {
                    if (item.type in NO_DELAY_TYPES) return@async
                    api.call("/proxies/${urlPathEncode(item.name)}/delay?timeout=4000&url=${urlPathEncode(TEST_URL)}")
                }
            }.awaitAll()
            refresh(forceProxies = true)
            _state.update { it.copy(busy = false) }
        }
    }

    fun testNode(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            api.call("/proxies/${urlPathEncode(name)}/delay?timeout=4000&url=${urlPathEncode(TEST_URL)}")
            refresh(forceProxies = true)
        }
    }

    /* ---------- 连接 ---------- */

    fun closeConnection(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            api.call("/connections/${urlPathEncode(id)}", "DELETE")
            refresh()
        }
    }

    fun closeAllConnections() {
        viewModelScope.launch(Dispatchers.IO) {
            api.call("/connections", "DELETE")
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

    private suspend fun activateInternal(id: String) {
        val err = runCatching { store.validate(store.activate(id).absolutePath) }.getOrElse { it.message }
        if (err != null) {
            _state.update { it.copy(lastError = "配置无效：$err") }
            return
        }
        prefs.activeProfileId = id
        _activeProfileId.value = id
        if (MihomoVpnService.active) restart()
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

    fun restart() {
        val ctx = getApplication<Application>()
        MihomoVpnService.stop(ctx)
        viewModelScope.launch {
            delay(900)
            MihomoVpnService.start(ctx)
        }
    }

    fun setTunStack(stack: String) {
        if (prefs.tunStack == stack) return
        prefs.tunStack = stack
        if (MihomoVpnService.active) restart()
    }

    fun setMtu(value: Int) {
        if (value !in 1280..16000) return
        if (prefs.mtu == value) return
        prefs.mtu = value
        if (MihomoVpnService.active) restart()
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
        prefs.splitPackages = packages.joinToString(",")
        if (MihomoVpnService.active) restart()
    }

    fun onVpnDenied() {
        _state.update { it.copy(lastError = "VPN 授权被拒绝，无法建立 TUN") }
    }

    fun dismissError() = _state.update { it.copy(lastError = null) }

    companion object {
        private const val POLL_INTERVAL = 2000L
        /** 每 3 次轮询（约 6s）才重建一次代理拓扑 */
        private const val PROXY_EVERY = 3
        private const val MAX_LOGS = 200
        private const val TEST_URL = "http://www.gstatic.com/generate_204"
        private const val AUTO_UPDATE_INTERVAL = 6 * 60 * 60 * 1000L
        private val NO_DELAY_TYPES = setOf("Direct", "Reject", "Compatible", "Pass")
        private val LOG_LEVEL_NAMES = listOf("silent", "error", "warning", "info", "debug", "verbose")
    }
}
