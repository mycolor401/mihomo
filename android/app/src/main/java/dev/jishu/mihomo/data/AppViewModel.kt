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
import kotlinx.serialization.json.JsonObject
import java.net.URLEncoder

/**
 * 唯一的状态持有者：轮询核心 API、订阅核心日志流、执行用户动作。
 *
 * 状态分三路：运行状态 / 代理拓扑（轮询得到）、日志（SSE 推送）、配置列表（本地）。
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = Prefs(app)
    private val store = ConfigStore(app)
    private val api = ClashApi(prefs.secret)

    private val _state = MutableStateFlow(UiState(coreVersion = Core.version(), mode = prefs.mode))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<LogLine>>(emptyList())
    val logs: StateFlow<List<LogLine>> = _logs.asStateFlow()

    private val _profiles = MutableStateFlow<List<ProfileMeta>>(emptyList())
    val profiles: StateFlow<List<ProfileMeta>> = _profiles.asStateFlow()

    private val _activeProfileId = MutableStateFlow<String?>(null)
    val activeProfileId: StateFlow<String?> = _activeProfileId.asStateFlow()

    val apiSecret: String get() = prefs.secret
    val tunStack: String get() = prefs.tunStack
    val mtu: Int get() = prefs.mtu
    val logLevel: Int get() = prefs.logLevel

    init {
        _profiles.value = store.profiles()
        _activeProfileId.value = prefs.activeProfileId
        viewModelScope.launch { pollLoop() }
        viewModelScope.launch { logLoop() }
    }

    /* ---------- 轮询 ---------- */

    private suspend fun pollLoop() {
        while (currentCoroutineContext().isActive) {
            refresh()
            delay(POLL_INTERVAL)
        }
    }

    fun refreshAsync() {
        viewModelScope.launch { refresh() }
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val running = MihomoVpnService.active
        val err = MihomoVpnService.lastError
        if (!running) {
            _state.update { it.copy(running = false, ready = true, lastError = err) }
            return@withContext
        }
        val configs = api.call("/configs").obj()
        val conn = api.call("/connections").obj()
        val proxies = api.call("/proxies").obj()

        val mode = configs.str("mode") ?: prefs.mode
        val groups = parseGroups(proxies)
        val current = groups.map { it.now }.firstOrNull { it.isNotEmpty() } ?: ""

        _state.update {
            it.copy(
                running = true,
                ready = true,
                mode = mode,
                groups = groups,
                currentProxy = current,
                traffic = Traffic(
                    up = conn.long("uploadTotal") ?: 0L,
                    down = conn.long("downloadTotal") ?: 0L,
                    connections = conn.arr("connections")?.size ?: 0,
                ),
                lastError = err,
                startedAt = prefs.lastStartAt,
            )
        }
    }

    private fun parseGroups(root: JsonObject?): List<ProxyGroup> {
        val proxies = root.obj("proxies") ?: return emptyList()
        return proxies.keys.mapNotNull { key ->
            val obj = runCatching { proxies[key] as JsonObject }.getOrNull() ?: return@mapNotNull null
            val all = obj.arr("all") ?: return@mapNotNull null
            val items = all.mapNotNull { el ->
                val name = runCatching { el.toString().trim('"') }.getOrNull() ?: return@mapNotNull null
                val node = proxies.obj(name)
                val lastDelay = node.arr("history")?.lastOrNull()?.let { h ->
                    runCatching { (h as JsonObject).int("delay") }.getOrNull()
                } ?: 0
                ProxyItem(
                    name = name,
                    type = node.str("type") ?: "",
                    delay = lastDelay,
                    alive = node.bool("alive") ?: true,
                )
            }
            ProxyGroup(
                name = key,
                type = obj.str("type") ?: "",
                now = obj.str("now") ?: "",
                items = items,
            )
        }.sortedBy { it.name }
    }

    /* ---------- 日志 ---------- */

    private suspend fun logLoop() {
        state.map { it.running }.distinctUntilChanged().collectLatest { running ->
            if (!running) return@collectLatest
            api.logs(prefs.logLevelApi).collect { line ->
                _logs.update { (listOf(line) + it).take(MAX_LOGS) }
            }
        }
    }

    fun clearLogs() = _logs.update { emptyList() }

    /* ---------- 动作 ---------- */

    fun select(group: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            api.call("/proxies/${enc(group)}", "PUT", """{"name":${quote(name)}}""")
            refresh()
        }
    }

    fun setMode(mode: String) {
        prefs.mode = mode
        _state.update { it.copy(mode = mode) }
        viewModelScope.launch(Dispatchers.IO) {
            api.call("/configs", "PATCH", """{"mode":${quote(mode)}}""")
            refresh()
        }
    }

    fun testGroup(group: ProxyGroup) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(busy = true) }
            group.items.map { item ->
                async {
                    if (item.type in NO_DELAY_TYPES) return@async
                    api.call("/proxies/${enc(item.name)}/delay?timeout=4000&url=${enc(TEST_URL)}")
                }
            }.awaitAll()
            refresh()
            _state.update { it.copy(busy = false) }
        }
    }

    fun testNode(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            api.call("/proxies/${enc(name)}/delay?timeout=4000&url=${enc(TEST_URL)}")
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

    fun onVpnDenied() {
        _state.update { it.copy(lastError = "VPN 授权被拒绝，无法建立 TUN") }
    }

    fun dismissError() = _state.update { it.copy(lastError = null) }

    companion object {
        private const val POLL_INTERVAL = 1500L
        private const val MAX_LOGS = 500
        private const val TEST_URL = "http://www.gstatic.com/generate_204"
        private val NO_DELAY_TYPES = setOf("Direct", "Reject", "Compatible", "Pass")
        private val LOG_LEVEL_NAMES = listOf("silent", "error", "warning", "info", "debug", "verbose")

        private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        private fun quote(s: String): String =
            "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
    }
}
