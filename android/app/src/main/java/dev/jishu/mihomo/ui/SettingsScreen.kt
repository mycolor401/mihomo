package dev.jishu.mihomo.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.jishu.mihomo.data.AppViewModel
import dev.jishu.mihomo.data.ProfileMeta
import dev.jishu.mihomo.data.TEST_URL_OPTIONS
import dev.jishu.mihomo.data.UiState
import dev.jishu.mihomo.data.UpdateChecker
import dev.jishu.mihomo.data.formatBytes
import dev.jishu.mihomo.data.splitSummary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val SETTINGS_TAG = "SettingsScreen"

/**
 * 配置页。
 *
 * 结构照 iOS 设置页（inset-grouped）：组标题 → 一张圆角卡 → 组内细分隔线 → 组尾说明。
 * 三条约定的目的都只有一个 —— 让用户扫一眼就知道「哪几行属于同一件事」：
 *
 *  1. 一行一件事。除了「订阅」那张卡要放输入框，其余每个卡内一行只干一件事；
 *     原来的版本把输入框、三个按钮、一段说明塞进同一张卡，读起来没有节奏。
 *  2. 所有行的右侧内容（开关 / 值 / 箭头）在同一个竖线上，竖向扫视时不会被
 *     长度不一的按钮打断。
 *  3. 用 SegmentedPicker 代替一排 Material FilterChip：胶囊 + 滑动指示更贴玻璃基调，
 *     选项少时一次铺满整行，不用横滑。
 *
 * 分组顺序按「用户真会做的事」排：先订阅（必做），再分流（常做），
 * 然后连接与启动，最后才是高级参数 —— 内核参数默认收起，绝大多数人不需要知道它们存在。
 */
@Composable
fun SettingsScreen(
    vm: AppViewModel,
    state: UiState,
    profiles: List<ProfileMeta>,
    activeProfileId: String?,
    onOpenApps: () -> Unit,
    onOpenRules: () -> Unit,
    onScan: () -> Unit,
    onPickImage: () -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var advancedOpen by rememberSaveable { mutableStateOf(false) }
    // 删除订阅不可撤销，订阅链接用户多半没备份，误删就得回去找机场要，所以先弹确认
    var pendingDelete by remember { mutableStateOf<ProfileMeta?>(null) }
    val ctx = LocalContext.current

    // 系统侧状态（断网保护 / 电池优化豁免）只能在系统设置里改，
    // 改完返回本页时必须重读。之前是在 LazyColumn item 里直接读的：
    // item 不重组就不刷新，用户在系统设置里放行了、回来还显示「未放行」，
    // 以为没生效又去改一遍。改成状态持有 + ON_RESUME 重读。
    var alwaysOn by remember { mutableStateOf(vm.isAlwaysOnVpn()) }
    var blockNoVpn by remember { mutableStateOf(vm.isBlockNoVpn()) }
    var batteryExempt by remember { mutableStateOf(vm.isIgnoringBatteryOptimizations()) }
    // IPv6 / 测速地址用本地状态持有：vm.allowIpv6 / vm.testUrl 是直读 prefs 的
    // getter，改完不会自己触发重组，开关会先弹回去、等下一轮轮询才刷新。
    // 本地状态先行更新、再写 vm，视觉上立刻生效；页面重建时从 vm 重新读。
    var allowIpv6 by remember { mutableStateOf(vm.allowIpv6) }
    var testUrl by remember { mutableStateOf(vm.testUrl) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                alwaysOn = vm.isAlwaysOnVpn()
                blockNoVpn = vm.isBlockNoVpn()
                batteryExempt = vm.isIgnoringBatteryOptimizations()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 28.dp),
        // 组之间的留白比组内行距大得多：视觉上分成几块，而不是一路堆到底
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {

        /* ---------------- 订阅 ---------------- */
        item(key = "group_sub") {
            Column(Modifier.fillMaxWidth()) {
                GroupHeader("订阅")

                // 第一张卡只放「添加」这一个主操作：输入框里右端内嵌导入按钮，
                // 少一行按钮，也就少一次视线跳跃
                SettingsCard {
                    SubscriptionInput(
                        busy = state.busy,
                        onImport = { vm.importSubscription(it) },
                        onScan = onScan,
                        onPickImage = onPickImage,
                    )
                }

                if (profiles.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    GlassCard(corner = GroupCorner) {
                        profiles.forEachIndexed { index, profile ->
                            if (index > 0) SettingsDivider()
                            ProfileRow(
                                profile = profile,
                                active = profile.id == activeProfileId,
                                busy = state.busy,
                                onActivate = { vm.activateProfile(profile.id) },
                                onRefresh = { vm.refreshProfile(profile.id) },
                                onDelete = { pendingDelete = profile },
                            )
                        }
                        SettingsDivider()
                        SettingsSwitchRow(
                            title = "自动更新",
                            subtitle = "启动时若超过 6 小时未更新，自动拉取",
                            checked = vm.autoUpdate,
                            onCheckedChange = vm::setAutoUpdate,
                        )
                    }
                }

                GroupFooter(
                    "支持 Clash 配置、base64 订阅、ss / vmess / trojan / vless / hysteria2 链接。" +
                        "「相册」可识别截图里的订阅二维码",
                )
            }
        }

        /* ---------------- 分流 ---------------- */
        item(key = "group_split") {
            SettingsGroup(
                title = "分流",
                footer = null,
            ) {
                SettingsRow(
                    title = "按应用分流",
                    subtitle = splitSummary(state.splitMode, state.splitPackages),
                    onClick = onOpenApps,
                    showChevron = true,
                )
                SettingsDivider()
                SettingsRow(
                    title = "分流规则",
                    subtitle = if (!state.coreUp) "内核未运行"
                    else "共 ${state.rules.size} 条 · 按匹配顺序排列",
                    onClick = onOpenRules,
                    showChevron = true,
                )
            }
        }

        /* ---------------- 连接与启动 ---------------- */
        item(key = "group_sys") {
            // alwaysOn / blockNoVpn / batteryExempt 是页面级状态，
            // ON_RESUME 时重读（见 SettingsScreen 开头），这里直接用
            val statusText = when {
                alwaysOn && blockNoVpn -> "已开启"
                alwaysOn -> "部分开启"
                else -> "未开启"
            }
            // 开着断网保护是好事（绿），部分开启是「有隐患但不至于没保护」（中性）
            val statusColor = if (alwaysOn && blockNoVpn) Good else scheme.onSurfaceVariant

            SettingsGroup(
                title = "连接与启动",
                footer = when {
                    !batteryExempt ->
                        "后台保活未放行时，系统省电策略可能在息屏后杀掉穿云。" +
                            "点「后台保活」去系统电池优化列表里把穿云设为「不优化」"
                    alwaysOn && blockNoVpn -> "VPN 意外断开时会自动阻断流量，避免真实 IP 泄漏"
                    alwaysOn -> "已设为常驻 VPN，但没勾选「阻止无 VPN 连接」，断开时仍会直连"
                    else -> "VPN 断开时流量直接走本机网络，可能暴露真实 IP。开启需用到系统的 VPN 设置页"
                },
            ) {
                SettingsSwitchRow(
                    title = "开机自启",
                    subtitle = "开机后自动连接上次的订阅与节点；首次需先在 App 内授权过 VPN",
                    checked = vm.autoStart,
                    onCheckedChange = vm::setAutoStart,
                )
                SettingsDivider()
                SettingsRow(
                    title = "断网保护",
                    value = statusText,
                    valueColor = statusColor,
                    showChevron = true,
                    // 这是系统级能力，应用没法自己开，只能把用户送到设置页
                    onClick = {
                        startFirstAvailable(
                            ctx,
                            listOf(
                                Intent("android.settings.VPN_SETTINGS"),
                                Intent(android.provider.Settings.ACTION_SETTINGS),
                            ),
                            "无法打开系统设置，请手动到系统设置里找 VPN 设置",
                        )
                    },
                )
                SettingsDivider()
                SettingsRow(
                    title = "后台保活",
                    value = if (batteryExempt) "已放行" else "未放行",
                    valueColor = if (batteryExempt) Good else scheme.onSurfaceVariant,
                    showChevron = true,
                    // 电池优化豁免只能用户在系统设置里给，App 自己申请不了。
                    // 跳系统电池优化列表页让用户手动选穿云 →「不优化」；
                    // 不用 ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 直达弹窗：
                    // 那个要额外权限且 Play 政策敏感，侧载虽无碍，列表页更稳妥、
                    // 国产 ROM 上也更不容易被阉割掉。
                    onClick = {
                        // 兜底链：电池优化列表 → 本应用详情页（多数 ROM 在
                        // 详情页里也有电池/耗电管理入口）→ 系统设置首页。
                        // 之前只有两级且失败静默，国产 ROM 阉割列表页时
                        // 点了毫无反应，用户根本不知道要去哪改
                        startFirstAvailable(
                            ctx,
                            listOf(
                                Intent(
                                    android.provider.Settings
                                        .ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                                ),
                                Intent(
                                    android.provider.Settings
                                        .ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:${ctx.packageName}"),
                                ),
                                Intent(android.provider.Settings.ACTION_SETTINGS),
                            ),
                            "无法打开系统设置，请手动到系统设置里把穿云设为「不优化」",
                        )
                    },
                )
            }
        }

        /* ---------------- 高级设置（默认收起） ---------------- */
        item(key = "group_adv") {
            Column(Modifier.fillMaxWidth()) {
                GroupHeader("内核")
                GlassCard(corner = GroupCorner) {
                    SettingsCollapsibleHeader(
                        title = "高级设置",
                        subtitle = if (advancedOpen) "点击收起" else "TUN 栈 · MTU · DNS · IPv6 · 测速 · 端口，一般不需要改",
                        expanded = advancedOpen,
                        onClick = { advancedOpen = !advancedOpen },
                    )

                    AnimatedVisibility(visible = advancedOpen) {
                        Column {
                            SettingsDivider()
                            // 恢复推荐配置：一行说明 + 右侧按钮，不再占一整块
                            SettingsRow(
                                title = "恢复推荐配置",
                                subtitle = "Mips 栈 · MTU 9000 · 日志信息级，保留当前分流",
                                trailing = {
                                    SmallAction("恢复", primary = true, onClick = vm::applyAutoConfig)
                                },
                            )
                            SettingsDivider()
                            // 分段选择器放在行内而不是整块：标签在左、选择在右，
                            // 一眼就能对上「这一行在改什么」
                            SettingChoiceRow(
                                title = "TUN 栈",
                                footer = "默认 Mips（Clash Meta 安卓版同款）；有兼容问题再换 Mixed / System",
                                options = listOf(
                                    "mips" to "Mips 推荐",
                                    "mixed" to "Mixed",
                                    "gvisor" to "gVisor",
                                    "system" to "System",
                                ),
                                selected = vm.tunStack,
                                onSelect = vm::setTunStack,
                            )
                            SettingsDivider()
                            MtuRow(vm = vm)
                            SettingsDivider()
                            SettingChoiceRow(
                                title = "日志级别",
                                options = listOf(
                                    1 to "错误",
                                    2 to "警告",
                                    3 to "信息",
                                    4 to "调试",
                                ).map { (v, l) -> v.toString() to l },
                                selected = vm.logLevel.toString(),
                                onSelect = { vm.setLogLevel(it.toInt()) },
                            )
                            SettingsDivider()
                            SettingChoiceRow(
                                title = "DNS",
                                footer = if (vm.dnsPreset == "doh")
                                    "走 HTTPS 查询，防 DNS 污染与篡改；首包解析会略慢一点"
                                else
                                    "国内公共 DNS（明文 53）—— 最快，但在公共网络上可能被篡改",
                                options = listOf("system" to "明文", "doh" to "DoH 加密"),
                                selected = vm.dnsPreset,
                                onSelect = vm::setDnsPreset,
                            )
                            SettingsDivider()
                            SettingsSwitchRow(
                                title = "允许 IPv6",
                                subtitle = if (allowIpv6) {
                                    "已接管 IPv6：TUN 加入 IPv6 地址、::/0 路由与 DNS，内核同步开启。切换会自动重连"
                                } else {
                                    "默认关（与 Clash Meta 一致）：不接管 IPv6，v6 流量走系统网络。开启后接管全部 IPv6，切换会自动重连"
                                },
                                checked = allowIpv6,
                                onCheckedChange = { enabled ->
                                    allowIpv6 = enabled
                                    vm.setAllowIpv6(enabled)
                                },
                            )
                            SettingsDivider()
                            SettingChoiceRow(
                                title = "测速地址",
                                footer = "默认 gstatic（HTTP 204，免 TLS 握手、延迟更准）。" +
                                    "手动测速立即生效；内核分组自动测速在下次连接时生效",
                                options = TEST_URL_OPTIONS,
                                selected = testUrl,
                                onSelect = { url ->
                                    testUrl = url
                                    vm.setTestUrl(url)
                                },
                            )
                            SettingsDivider()
                            PortRow(vm = vm)
                        }
                    }
                }
            }
        }

        /* ---------------- 其他 ---------------- */
        item(key = "group_other") {
            Column(Modifier.fillMaxWidth()) {
                GroupHeader("其他")
                GlassCard(corner = GroupCorner) {
                    SettingsSwitchRow(
                        title = "跟随壁纸取色",
                        subtitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            "关闭则使用青蓝品牌色"
                        } else {
                            "需要 Android 12 及以上"
                        },
                        checked = vm.dynamicColor,
                        onCheckedChange = onDynamicColorChange,
                        enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                    )
                    SettingsDivider()
                    AppVersionRow(vm = vm, state = state)
                    SettingsDivider()
                    SettingsRow(
                        title = "作者",
                        value = "mycolor401",
                        valueColor = scheme.primary,
                    )
                }
                GroupFooter(state.coreVersion.ifBlank { "内核未加载" } + " · GPL-3.0")
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除订阅") },
            text = { Text("确定删除「${target.name}」？订阅链接不会保留，删了要重新找机场要。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteProfile(target.id)
                    pendingDelete = null
                }) {
                    Text("删除", color = scheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

/**
 * 订阅输入：输入框 + 右端内嵌的导入按钮 + 下方两个次要入口。
 *
 * 导入按钮放在框内右端（而不是单独一行），是因为它是这张卡唯一的主操作：
 * 视线从「粘贴」到「点导入」不该换行。扫码/相册是备选路径，缩到下面一行小字旁边。
 */
@Composable
private fun SubscriptionInput(
    busy: Boolean,
    onImport: (String) -> Unit,
    onScan: () -> Unit,
    onPickImage: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var url by rememberSaveable { mutableStateOf("") }
    val canImport = url.isNotBlank() && !busy

    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text("粘贴订阅链接", style = MaterialTheme.typography.bodySmall)
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            trailingIcon = {
                if (canImport) {
                    // 有内容才出现：空框上挂个死按钮只是噪音
                    SmallAction(
                        if (busy) "处理中" else "导入",
                        primary = true,
                        enabled = canImport,
                        onClick = {
                            onImport(url)
                            url = ""
                        },
                    )
                }
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = scheme.primary.copy(alpha = 0.7f),
                unfocusedBorderColor = scheme.outlineVariant,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            SmallAction("扫码", primary = false, enabled = !busy, onClick = onScan)
            Spacer(Modifier.width(8.dp))
            // 别人把订阅二维码截图发过来时，手上没有第二台设备可以对着扫
            SmallAction("相册", primary = false, enabled = !busy, onClick = onPickImage)
        }
    }
}

/**
 * 行内的极小按钮。
 *
 * 不能直接用 PillButton：那货固定 38dp 高，塞进 52dp 的设置行里会把行撑高，
 * 整组行距节奏就乱了。这里高度跟文字走（≈30dp），只加重左右内边距。
 */
@Composable
private fun SmallAction(
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        !enabled -> scheme.surfaceVariant.copy(alpha = 0.45f)
        danger -> scheme.error.copy(alpha = 0.12f)
        primary -> scheme.primary
        else -> scheme.primary.copy(alpha = 0.10f)
    }
    val fg = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
        danger -> scheme.error
        primary -> scheme.onPrimary
        else -> scheme.primary
    }
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .then(
                if (!primary && !danger && enabled) {
                    Modifier.border(1.dp, scheme.primary.copy(alpha = 0.26f), RoundedCornerShape(50))
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * 单行选择：左侧标题 + 下方分段选择器 + 可选说明。
 *
 * 标题在上一行、选择器在下一行 —— 三个选项的胶囊横排宽度不足以跟标题并排，
 * 硬并排会把标题压成两行。
 */
@Composable
private fun SettingChoiceRow(
    title: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    footer: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
        Spacer(Modifier.height(9.dp))
        SegmentedPicker(options = options, selected = selected, onSelect = onSelect)
        if (footer != null) {
            Spacer(Modifier.height(7.dp))
            Text(
                footer,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

/** MTU：标题 + 副标题，右侧数字输入框 + 应用。 */
@Composable
private fun MtuRow(vm: AppViewModel) {
    var text by rememberSaveable { mutableStateOf(vm.mtu.toString()) }
    SettingsRow(
        title = "MTU",
        subtitle = "默认 9000，弱网偶发卡顿时可试 1500",
        trailing = {
            NumberField(
                value = text,
                onChange = { text = it },
                onApply = {
                    text.toIntOrNull()?.let(vm::setMtu)
                    text = vm.mtu.toString()
                },
                applyEnabled = text.toIntOrNull() != null && text.toIntOrNull() != vm.mtu,
            )
        },
    )
}

/** 混合代理端口。 */
@Composable
private fun PortRow(vm: AppViewModel) {
    val scheme = MaterialTheme.colorScheme
    var text by rememberSaveable { mutableStateOf(vm.mixedPort.toString()) }
    // 校验失败的提示；成功后清空
    var err by rememberSaveable { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth()) {
        SettingsRow(
            title = "混合端口",
            trailing = {
                NumberField(
                    value = text,
                    onChange = {
                        text = it
                        err = null
                    },
                    onApply = {
                        val p = text.toIntOrNull()
                        if (p == null || !vm.setMixedPort(p)) {
                            err = "端口范围 1024–65535"
                            text = vm.mixedPort.toString()
                        } else {
                            err = null
                            text = vm.mixedPort.toString()
                        }
                    },
                    applyEnabled = text.toIntOrNull() != null && text.toIntOrNull() != vm.mixedPort,
                    isError = err != null,
                )
            },
        )
        Text(
            err ?: "HTTP/SOCKS 混合代理端口，默认 7890。和 FlClash 等同时用时改成别的（如 7891）避免冲突",
            style = MaterialTheme.typography.labelSmall,
            color = if (err != null) scheme.error else scheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        )
    }
}

/** 数字输入 + 应用按钮，尺寸贴着设置行（30dp 高，跟 SmallAction 同一套）。 */
@Composable
private fun NumberField(
    value: String,
    onChange: (String) -> Unit,
    onApply: () -> Unit,
    applyEnabled: Boolean,
    isError: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = value,
            onValueChange = { onChange(it.filter(Char::isDigit).take(5)) },
            modifier = Modifier.width(88.dp),
            singleLine = true,
            isError = isError,
            textStyle = MaterialTheme.typography.bodyMedium,
            shape = RoundedCornerShape(10.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = scheme.primary.copy(alpha = 0.7f),
                unfocusedBorderColor = if (isError) scheme.error else scheme.outlineVariant,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
        )
        Spacer(Modifier.width(8.dp))
        SmallAction("应用", primary = true, enabled = applyEnabled, onClick = onApply)
    }
}

/**
 * 单个订阅：一行主信息 + 用量进度条。
 *
 * 主行右侧的操作按状态切换（未启用 → 「启用」；已启用且是网址订阅 → 「更新」），
 * 这样同一行永远只有一个主按钮，不会像原来那样并排三个。
 */
@Composable
private fun ProfileRow(
    profile: ProfileMeta,
    active: Boolean,
    busy: Boolean,
    onActivate: () -> Unit,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme

    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            // 使用中的那条左边带一根主色竖条：扫列表时不用读文字就能认出当前用的是哪个
            Box(
                Modifier
                    .width(3.dp)
                    .height(30.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (active) scheme.primary else Color.Transparent),
            )
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    profile.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) scheme.primary else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    if (active) "使用中" else formatBytes(profile.sizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) scheme.primary else scheme.onSurfaceVariant,
                )
            }

            if (!active) {
                SmallAction("启用", primary = true, onClick = onActivate)
            } else if (profile.source == "url") {
                SmallAction(
                    if (busy) "更新中" else "更新",
                    primary = false,
                    enabled = !busy,
                    onClick = onRefresh,
                )
            }
            Spacer(Modifier.width(2.dp))
            Icon(
                Icons.Default.Delete,
                contentDescription = "删除",
                tint = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onDelete)
                    .padding(7.dp)
                    .size(18.dp),
            )
        }

        if (profile.trafficTotal > 0L || profile.expireAt > 0L) {
            Spacer(Modifier.height(10.dp))
            // 进度条跟名字左对齐（跳过那根 3dp 竖条 + 11dp 间距）
            Box(Modifier.padding(start = 14.dp)) { UsageBlock(profile) }
        }
    }
}

/** 订阅用量：已用/总量进度条 + 剩余 + 到期。 */
@Composable
private fun UsageBlock(profile: ProfileMeta) {
    val scheme = MaterialTheme.colorScheme
    val remaining = (profile.trafficTotal - profile.trafficUsed).coerceAtLeast(0L)
    val ratio = if (profile.trafficTotal > 0L) {
        (profile.trafficUsed.toDouble() / profile.trafficTotal).coerceIn(0.0, 1.0).toFloat()
    } else {
        0f
    }
    val expired = profile.expireAt > 0L && profile.expireAt < System.currentTimeMillis()
    val low = profile.trafficTotal > 0L && ratio > 0.8f
    val accent = if (expired || low) scheme.error else scheme.primary

    Column(Modifier.fillMaxWidth()) {
        if (profile.trafficTotal > 0L) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已用 ${formatBytes(profile.trafficUsed)} / ${formatBytes(profile.trafficTotal)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "剩余 ${formatBytes(remaining)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.height(6.dp))
            // 自己画进度条，不用 LinearProgressIndicator：
            // material3 1.3 起两端会各画一个 stop indicator 圆点，在 6dp 高的圆角条上
            // 非常突兀，而关掉它要写版本相关的参数名（drawStopIndicator），
            // 一旦依赖升级就编不过。自绘两层 Box 行为确定、视觉完全可控。
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(scheme.surfaceVariant),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(ratio)
                        .fillMaxHeight()
                        .background(accent),
                )
            }
        }
        if (profile.expireAt > 0L) {
            Spacer(Modifier.height(6.dp))
            Text(
                (if (expired) "已过期 " else "到期 ") +
                    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(profile.expireAt)),
                style = MaterialTheme.typography.labelSmall,
                color = if (expired) scheme.error else scheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 应用版本 + 更新。
 *
 * 状态优先级有讲究：错误优先于「发现新版本」—— 下载失败时 updateVersion 还在
 * （供重试），不先判错误就会显示成一切正常。
 */
@Composable
private fun AppVersionRow(vm: AppViewModel, state: UiState) {
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    // 先取成局部变量：后面在 lambda 里要用，属性直接做智能转换不如局部变量稳
    val progress = state.updateProgress
    val apkPath = state.updateApkPath
    val newVersion = state.updateVersion
    val updErr = state.updateError

    val status = when {
        progress != null -> "正在下载 ${(progress * 100).toInt()}%"
        apkPath != null -> "下载完成，点右侧安装"
        updErr != null -> updErr
        newVersion != null -> "发现新版本 $newVersion"
        else -> "已是最新 · ${vm.appVersion}"
    }
    val statusColor = when {
        updErr != null -> scheme.error
        newVersion != null -> scheme.primary
        else -> scheme.onSurfaceVariant
    }

    SettingsRow(
        title = "应用版本",
        subtitle = status,
        trailing = {
            when {
                progress != null -> {
                    // 下载中：百分比 + 取消。之前只有一个光秃秃的百分比，
                    // 下到一半想放弃没有出口，只能等它失败或下完。
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${(progress * 100).toInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.primary,
                        )
                        Spacer(Modifier.width(6.dp))
                        SmallAction("取消", primary = false, onClick = vm::cancelUpdate)
                    }
                }

                apkPath != null -> SmallAction("安装", primary = true, onClick = {
                    // 先要「安装未知来源应用」授权，没有就跳去授权页
                    if (!UpdateChecker.canInstall(ctx)) {
                        runCatching { ctx.startActivity(UpdateChecker.installPermissionIntent(ctx)) }
                            .onFailure { vm.showError("无法打开安装权限设置") }
                    } else {
                        runCatching {
                            ctx.startActivity(
                                UpdateChecker.installIntent(ctx, java.io.File(apkPath)),
                            )
                        }.onFailure { vm.showError("无法拉起安装器：${it.message}") }
                    }
                })

                newVersion != null -> SmallAction(
                    if (updErr != null) "重试" else "下载",
                    primary = true,
                    onClick = vm::downloadUpdate,
                )

                else -> SmallAction(
                    "检查更新",
                    primary = false,
                    enabled = !state.busy,
                    onClick = vm::checkUpdate,
                )
            }
        },
    )

    // 有新版本时可以忽略掉，不必强留
    if (newVersion != null && apkPath == null && progress == null) {
        Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            SmallAction("暂不更新", primary = false, onClick = vm::dismissUpdate)
        }
    }
}

/**
 * 依次尝试打开设置页，第一个成功的为准；全失败就 Toast 告诉用户手动去。
 *
 * 国产 ROM 经常阉割/改名系统设置页，单个 Intent 点了没反应是常事。
 * 之前失败是静默的，用户只会觉得「这行点了没用」。
 * 统一在这里加 FLAG_ACTIVITY_NEW_TASK：调用方传的 ctx 可能是
 * 非 Activity 的 Context，不加会直接抛异常。
 */
private fun startFirstAvailable(ctx: Context, intents: List<Intent>, failMessage: String) {
    for (intent in intents) {
        try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (t: Throwable) {
            Log.w(SETTINGS_TAG, "打开设置页失败：${intent.action}", t)
        }
    }
    Toast.makeText(ctx, failMessage, Toast.LENGTH_LONG).show()
}
