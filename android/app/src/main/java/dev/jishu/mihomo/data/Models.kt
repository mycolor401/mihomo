package dev.jishu.mihomo.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ProfileMeta(
    val id: String,
    val name: String,
    val source: String = "local",
    val url: String = "",
    val updatedAt: Long = 0L,
    val sizeBytes: Long = 0L,
    /** 订阅流量配额（字节），0 表示机场没提供 */
    val trafficTotal: Long = 0L,
    /** 已用流量（字节） */
    val trafficUsed: Long = 0L,
    /** 到期时间（毫秒时间戳），0 表示不限时或未提供 */
    val expireAt: Long = 0L,
)

@Serializable
data class ProfileIndex(val items: List<ProfileMeta> = emptyList())

object JsonHolder {
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = false
    }
}

data class ProxyItem(
    val name: String,
    val type: String,
    /**
     * 延迟（毫秒）三态：[DELAY_UNTESTED] 未测 / [DELAY_TIMEOUT] 超时（测过但失败，
     * 且没有可保留的上次有效值）/ >0 有效延迟。
     * 之前未测和超时都挤在 0 上，界面分不清「没测过」和「测了不通」。
     */
    val delay: Int,
    val alive: Boolean,
    /**
     * 最近一次测速失败、[delay] 保留的是上次有效值。
     * 界面据此把数字标红：偶发抖动不该把一个好好的延迟数字抹成「超时」，
     * 但也不能装作什么都没发生。
     */
    val delayTimedOut: Boolean = false,
) {
    companion object {
        const val DELAY_UNTESTED = -1
        const val DELAY_TIMEOUT = 0
    }
}

data class ProxyGroup(
    val name: String,
    val type: String,
    val now: String,
    val items: List<ProxyItem>,
)

/**
 * 一条生效中的分流规则，来自内核 /rules。
 *
 * 只取展示需要的字段：类型（DOMAIN-SUFFIX / GEOIP / MATCH …）、内容、走向。
 * 不取 index/hitCount 这些 —— 当前界面不展示命中统计，多拿不如少拿。
 */
data class RuleItem(
    val type: String,
    val payload: String,
    val proxy: String,
)

data class LogLine(
    val level: String,
    val message: String,
    val time: Long,
)

data class Traffic(
    val up: Long = 0L,
    val down: Long = 0L,
    val connections: Int = 0,
)

/** 一条活动连接，来自 /connections。 */
data class ConnectionItem(
    val id: String,
    val host: String,
    val destination: String,
    val network: String,
    val chains: List<String>,
    val rule: String,
    val upload: Long,
    val download: Long,
)

data class UiState(
    val running: Boolean = false,
    val coreUp: Boolean = false,
    /** 正在建立/断开 VPN —— 点击后立刻置位，避免"点了没反应"的观感 */
    val connecting: Boolean = false,
    val ready: Boolean = false,
    val mode: String = "rule",
    /** 分流模式与选中应用：概览副标题要实时反映「只代理 N 个应用」 */
    val splitMode: String = "off",
    val splitPackages: String = "",
    val coreVersion: String = "",
    val groups: List<ProxyGroup> = emptyList(),
    val currentProxy: String = "",
    val traffic: Traffic = Traffic(),
    val logs: List<LogLine> = emptyList(),
    val lastError: String? = null,
    /** 内核启动失败的具体原因，与 VPN 连接错误分开存，避免被轮询清掉 */
    val coreError: String? = null,
    /** 导入/切换订阅后的即时反馈，例如「已导入 42 个节点 · 2 个分组」 */
    val importHint: String? = null,
    val busy: Boolean = false,
    val startedAt: Long = 0L,
    /** 实时速率（字节/秒），由两次累计流量采样差算出；断开或刚连上时为 0 */
    val speedUp: Long = 0L,
    val speedDown: Long = 0L,
    /** 出口 IP 检测结果：null 未测，「检测失败」表示请求失败 */
    val exitIp: String? = null,
    val exitIpChecking: Boolean = false,
    /** 当前启用的订阅（机场）名，代理页顶部用它标明「这些节点来自哪个机场」 */
    val profileName: String = "",
    /** 自更新：发现的新版本号，null 表示没查过或已是最新 */
    val updateVersion: String? = null,
    /** 自更新：正在下载时为 0..1，null 表示没在下载 */
    val updateProgress: Float? = null,
    /** 自更新：下载好的 APK 路径，非空表示可以拉了安装 */
    val updateApkPath: String? = null,
    /** 自更新：错误提示（检查失败 / 下载失败 / 没给安装权限） */
    val updateError: String? = null,
    /** 自更新：正在检查新版本（按钮置灰显示「检查中…」） */
    val updateChecking: Boolean = false,
    /** 自更新：发现新版本后弹窗提示（用户点「稍后/隐藏」后置 false，设置页入口保留） */
    val updateDialog: Boolean = false,
    /** 生效中的分流规则（来自内核 /rules），按真实顺序 */
    val rules: List<RuleItem> = emptyList(),
    /** 正在测速的节点名：驱动延迟胶囊的进行中动效，空集表示没有在测 */
    val testingNodes: Set<String> = emptySet(),

    // ---- 本地设置项镜像 ----
    // 这些值存在 SharedPreferences 里，AppViewModel 上的 getter 直读 prefs，
    // 改了不会触发 Compose 重组 —— 设置页点选后高亮停在旧选项、看起来「点了没反应」。
    // 统一镜像进 UiState，所有设置页只读 state，点一下立即刷新。
    val tunStack: String = "mips",
    val mtu: Int = 9000,
    val logLevel: Int = 3,
    val dnsPreset: String = "system",
    val mixedPort: Int = 7890,
    val allowIpv6: Boolean = false,
    val testUrl: String = "http://www.gstatic.com/generate_204",
    val autoUpdate: Boolean = true,
    val autoStart: Boolean = false,
    /** 各策略组的节点卡片自定义顺序（代理页拖拽排序），结构见 Proxies.kt 的 parseNodeOrder */
    val nodeOrder: Map<String, List<String>> = emptyMap(),
)
