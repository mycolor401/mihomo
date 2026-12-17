package dev.jishu.mihomo.ui

import android.content.Intent
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.AppViewModel
import dev.jishu.mihomo.data.ProfileMeta
import dev.jishu.mihomo.data.UiState
import dev.jishu.mihomo.data.UpdateChecker
import dev.jishu.mihomo.data.formatBytes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 配置页。
 *
 * 设计原则：默认只显示普通用户真正会用到的东西 —— 导入订阅、看流量余额、分流开关。
 * 内核参数（TUN 栈 / MTU / 日志级别）全部收进折叠的「高级设置」，
 * 绝大多数人不需要知道它们存在，出问题时才展开。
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
    var url by rememberSaveable { mutableStateOf("") }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }
    // 删除订阅不可撤销，订阅链接用户多半没备份，误删就得回去找机场要，所以先弹确认
    var pendingDelete by remember { mutableStateOf<ProfileMeta?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {

        item(key = "label_sub") { SettingGroupLabel("订阅") }
        /* ---------- 添加订阅（唯一的主操作） ---------- */
        item(key = "sub") {
            SectionCard {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text("粘贴订阅链接", style = MaterialTheme.typography.bodySmall)
                    },
                    singleLine = true,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            vm.importSubscription(url)
                            url = ""
                        },
                        enabled = url.isNotBlank() && !state.busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (state.busy) "处理中…" else "导入")
                    }
                    OutlinedButton(onClick = onScan, enabled = !state.busy) {
                        Text("扫码")
                    }
                    // 别人把订阅二维码截图发过来时，手上没有第二台设备可以对着扫
                    OutlinedButton(onClick = onPickImage, enabled = !state.busy) {
                        Text("相册")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "支持 Clash 配置、base64 订阅、ss / vmess / trojan / vless / hysteria2 链接。" +
                        "「相册」可识别截图里的订阅二维码",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }

        /* ---------- 订阅列表 ---------- */
        if (profiles.isNotEmpty()) {
            item(key = "profiles") {
                SectionCard {
                    profiles.forEachIndexed { index, profile ->
                        if (index > 0) {
                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider(color = scheme.outlineVariant)
                            Spacer(Modifier.height(10.dp))
                        }
                        ProfileRow(
                            profile = profile,
                            active = profile.id == activeProfileId,
                            busy = state.busy,
                            onActivate = { vm.activateProfile(profile.id) },
                            onRefresh = { vm.refreshProfile(profile.id) },
                            onDelete = { pendingDelete = profile },
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = scheme.outlineVariant)
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text("自动更新", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "启动时若超过 6 小时未更新，自动拉取",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = vm.autoUpdate,
                            onCheckedChange = vm::setAutoUpdate,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = scheme.onPrimary,
                                checkedTrackColor = scheme.primary,
                            ),
                        )
                    }
                }
            }
        }

        item(key = "label_split") { SettingGroupLabel("分流") }
        /* ---------- 分流 ---------- */
        item(key = "split") {
            SectionCard(modifier = Modifier.clickable { onOpenApps() }) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("按应用分流", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            splitSummary(state.splitMode, state.splitPackages),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Text("设置", color = scheme.primary, style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        /* ---------- 分流规则（只读查看） ---------- */
        item(key = "rules") {
            SectionCard(modifier = Modifier.clickable { onOpenRules() }) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("分流规则", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (!state.coreUp) "内核未运行"
                            else "共 ${state.rules.size} 条 · 按匹配顺序排列",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Text("查看", color = scheme.primary, style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        item(key = "label_sys") { SettingGroupLabel("连接与启动") }
        /* ---------- 常规：开机自启 ---------- */
        item(key = "general") {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("开机自启", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "开机后自动连接上次的订阅与节点；首次需先在 App 内授权过 VPN",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = vm.autoStart,
                        onCheckedChange = vm::setAutoStart,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = scheme.onPrimary,
                            checkedTrackColor = scheme.primary,
                        ),
                    )
                }
            }
        }

        /* ---------- 断网保护 ---------- */
        item(key = "killswitch") {
            val ctx = LocalContext.current
            // 每次都读系统设置：用户从系统页回来要立刻反映最新状态，不能缓存
            val alwaysOn = vm.isAlwaysOnVpn()
            val blockNoVpn = vm.isBlockNoVpn()
            SectionCard {
                Text("断网保护", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                val status = when {
                    alwaysOn && blockNoVpn -> "已开启"
                    alwaysOn -> "部分开启"
                    else -> "未开启"
                }
                val detail = when {
                    alwaysOn && blockNoVpn ->
                        "VPN 意外断开时会自动阻断流量，避免真实 IP 泄漏"
                    alwaysOn ->
                        "已设为常驻 VPN，但没勾选「阻止无 VPN 连接」，断开时仍会直连"
                    else ->
                        "VPN 断开时流量直接走本机网络，可能暴露真实 IP"
                }
                Text(
                    status,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (alwaysOn && blockNoVpn) Good else scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        // 这是系统级能力，应用没法自己开，只能把用户送到设置页
                        runCatching {
                            ctx.startActivity(
                                Intent("android.settings.VPN_SETTINGS")
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }.onFailure {
                            ctx.startActivity(
                                Intent(android.provider.Settings.ACTION_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                ) {
                    Text("去系统设置")
                }
            }
        }

        /* ---------- 高级设置（默认收起） ---------- */
        item(key = "advanced") {
            val arrow by animateFloatAsState(
                targetValue = if (advancedOpen) 180f else 0f,
                animationSpec = tween(200),
                label = "adv",
            )
            SectionCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { advancedOpen = !advancedOpen },
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("高级设置", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            if (advancedOpen) "点击收起" else "一般不需要改",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        contentDescription = if (advancedOpen) "收起" else "展开",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp).rotate(arrow),
                    )
                }

                AnimatedVisibility(visible = advancedOpen) {
                    Column {
                        Spacer(Modifier.height(14.dp))

                        OutlinedButton(
                            onClick = { vm.applyAutoConfig() },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("恢复推荐配置", color = scheme.primary)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Mixed 栈 · MTU 9000 · 日志信息级，保留当前分流",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )

                        Spacer(Modifier.height(16.dp))
                        Text("TUN 栈", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("mixed" to "Mixed", "gvisor" to "gVisor", "system" to "System").forEach { (v, l) ->
                                FilterChip(
                                    selected = vm.tunStack == v,
                                    onClick = { vm.setTunStack(v) },
                                    label = { Text(l) },
                                    colors = chipColors(),
                                    border = null,
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "新设备上的兼容问题，换 Mixed 通常就好了",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )

                        Spacer(Modifier.height(16.dp))
                        MtuEditor(vm = vm)

                        Spacer(Modifier.height(16.dp))
                        Text("日志级别", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1 to "错误", 2 to "警告", 3 to "信息", 4 to "调试").forEach { (level, label) ->
                                FilterChip(
                                    selected = vm.logLevel == level,
                                    onClick = { vm.setLogLevel(level) },
                                    label = { Text(label) },
                                    colors = chipColors(),
                                    border = null,
                                )
                            }
                        }

                        Spacer(Modifier.height(16.dp))
                        Text("DNS", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("system" to "明文", "doh" to "DoH 加密").forEach { (v, l) ->
                                FilterChip(
                                    selected = vm.dnsPreset == v,
                                    onClick = { vm.setDnsPreset(v) },
                                    label = { Text(l) },
                                    colors = chipColors(),
                                    border = null,
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (vm.dnsPreset == "doh")
                                "走 HTTPS 查询，防 DNS 污染与篡改；首包解析会略慢一点"
                            else
                                "国内公共 DNS（明文 53）—— 最快，但在公共网络上可能被篡改",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )

                        Spacer(Modifier.height(16.dp))
                        PortEditor(vm = vm)
                    }
                }
            }
        }

        item(key = "label_other") { SettingGroupLabel("其他") }
        /* ---------- 外观（一项） ---------- */
        item(key = "appearance") {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("跟随壁纸取色", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                "关闭则使用青蓝品牌色"
                            } else {
                                "需要 Android 12 及以上"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = vm.dynamicColor,
                        onCheckedChange = onDynamicColorChange,
                        enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = scheme.onPrimary,
                            checkedTrackColor = scheme.primary,
                        ),
                    )
                }
            }
        }

        /* ---------- 应用版本 + 关于（合成一张卡） ---------- */
        item(key = "update") {
            val ctx = LocalContext.current
            // 先取成局部变量：后面在 lambda 里要用，属性直接做智能转换不如局部变量稳
            val progress = state.updateProgress
            val apkPath = state.updateApkPath
            val newVersion = state.updateVersion
            val updErr = state.updateError
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("应用版本", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            // 顺序有讲究：错误优先于「发现新版本」——
                            // 下载失败时 updateVersion 还在（供重试），不先判错误就会显示成一切正常
                            when {
                                progress != null ->
                                    "正在下载 ${(progress * 100).toInt()}%"
                                apkPath != null -> "下载完成，点右侧安装"
                                updErr != null -> updErr
                                newVersion != null -> "发现新版本 $newVersion"
                                else -> "已是最新 · ${vm.appVersion}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                updErr != null -> scheme.error
                                newVersion != null -> scheme.primary
                                else -> scheme.onSurfaceVariant
                            },
                        )
                    }

                    when {
                        progress != null -> {
                            // 下载中：百分比 + 取消。之前只有一个光秃秃的百分比，
                            // 下到一半想放弃没有出口，只能等它失败或下完。
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${(progress * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.primary,
                                )
                                Spacer(Modifier.width(8.dp))
                                TextButton(
                                    onClick = { vm.cancelUpdate() },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text("取消", color = scheme.onSurfaceVariant)
                                }
                            }
                        }

                        apkPath != null -> {
                            OutlinedButton(onClick = {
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
                            }) {
                                Text("安装")
                            }
                        }

                        newVersion != null -> {
                            OutlinedButton(onClick = { vm.downloadUpdate() }) {
                                Text(if (updErr != null) "重试" else "下载")
                            }
                        }

                        else -> {
                            OutlinedButton(onClick = { vm.checkUpdate() }, enabled = !state.busy) {
                                Text("检查更新")
                            }
                        }
                    }
                }

                // 有新版本时可以忽略掉，不必强留
                if (newVersion != null && apkPath == null) {
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { vm.dismissUpdate() }) {
                            Text("暂不更新", color = scheme.onSurfaceVariant)
                        }
                    }
                }

                // 作者与内核版本并进同一张卡：都是「关于这个 App」的静态信息，
                // 单独再占一张卡只是多一行留白
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = scheme.outlineVariant)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "作者",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "mycolor401",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.primary,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    state.coreVersion.ifBlank { "内核未加载" } + " · GPL-3.0",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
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

/** MTU 单独抽出来，因为它需要本地输入状态。 */
@Composable
private fun MtuEditor(vm: AppViewModel) {
    val scheme = MaterialTheme.colorScheme
    var text by rememberSaveable { mutableStateOf(vm.mtu.toString()) }

    Text("MTU", style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.filter(Char::isDigit).take(5) },
            modifier = Modifier.weight(1f),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        Spacer(Modifier.width(10.dp))
        Button(
            onClick = {
                text.toIntOrNull()?.let(vm::setMtu)
                text = vm.mtu.toString()
            },
            enabled = text.toIntOrNull() != null,
        ) {
            Text("应用")
        }
    }
}

/** 混合代理端口编辑：需要本地输入状态，所以单独抽出来（跟 MtuEditor 同款）。 */
@Composable
private fun PortEditor(vm: AppViewModel) {
    val scheme = MaterialTheme.colorScheme
    var text by rememberSaveable { mutableStateOf(vm.mixedPort.toString()) }
    // 校验失败的提示；成功后清空
    var err by rememberSaveable { mutableStateOf<String?>(null) }

    Text("混合端口", style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it.filter(Char::isDigit).take(5)
                err = null
            },
            modifier = Modifier.weight(1f),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            isError = err != null,
        )
        Spacer(Modifier.width(10.dp))
        Button(
            onClick = {
                val p = text.toIntOrNull()
                if (p == null || !vm.setMixedPort(p)) {
                    err = "端口范围 1024–65535"
                    text = vm.mixedPort.toString()
                } else {
                    err = null
                    text = vm.mixedPort.toString()
                }
            },
            enabled = text.toIntOrNull() != null,
        ) {
            Text("应用")
        }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        err ?: "HTTP/SOCKS 混合代理端口，默认 7890。和 FlClash 等同时用时改成别的（如 7891）避免冲突",
        style = MaterialTheme.typography.labelSmall,
        color = if (err != null) scheme.error else scheme.onSurfaceVariant,
    )
}

/** 单个订阅：名称 + 用量 + 三个操作。 */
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

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(
                    profile.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (active) scheme.primary else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (active) "使用中" else formatBytes(profile.sizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) scheme.primary else scheme.onSurfaceVariant,
                )
            }
            if (!active) {
                TextButton(onClick = onActivate) { Text("启用", color = scheme.primary) }
            } else if (profile.source == "url") {
                TextButton(onClick = onRefresh, enabled = !busy) {
                    Text("更新", color = scheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "删除", tint = scheme.onSurfaceVariant)
            }
        }

        if (profile.trafficTotal > 0L || profile.expireAt > 0L) {
            Spacer(Modifier.height(8.dp))
            UsageBlock(profile)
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
                    .height(6.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp))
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

/** 分流状态一句话说清，不暴露 include/exclude 这种内部词。 */
private fun splitSummary(mode: String, packages: String): String {
    val count = packages.split(',').count { it.isNotBlank() }
    return when (mode) {
        "include" -> if (count > 0) "只代理 $count 个应用" else "只代理选中的应用（未选）"
        "exclude" -> if (count > 0) "排除 $count 个应用" else "排除选中的应用（未选）"
        else -> "全部应用走代理"
    }
}

@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
    containerColor = MaterialTheme.colorScheme.surfaceVariant,
    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
)
