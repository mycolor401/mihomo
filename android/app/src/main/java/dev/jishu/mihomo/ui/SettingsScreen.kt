package dev.jishu.mihomo.ui

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.AppViewModel
import dev.jishu.mihomo.data.ProfileMeta
import dev.jishu.mihomo.data.UiState
import dev.jishu.mihomo.data.formatBytes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    vm: AppViewModel,
    state: UiState,
    profiles: List<ProfileMeta>,
    activeProfileId: String?,
    onOpenApps: () -> Unit,
    onScan: () -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var url by rememberSaveable { mutableStateOf("") }
    var mtuText by rememberSaveable { mutableStateOf(vm.mtu.toString()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            PageHeader(
                title = "配置",
                subtitle = "订阅 · 内核 · 外观",
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }

        /* ---------- 订阅 ---------- */
        item(key = "sub") {
            SectionCard {
                CardLabel("添加订阅")
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("粘贴订阅链接", style = MaterialTheme.typography.bodySmall) },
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
                        Text(if (state.busy) "处理中…" else "导入并启用")
                    }
                    OutlinedButton(onClick = onScan, enabled = !state.busy) {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("扫码")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "支持 Clash 配置、base64 订阅、ss/vmess/trojan/vless/hysteria2 链接",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }

        /* ---------- 已有订阅 ---------- */
        if (profiles.isNotEmpty()) {
            item(key = "profiles") {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text("自动更新订阅", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "启动时若超过 6 小时则重新拉取",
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

                    profiles.forEach { profile ->
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = scheme.outlineVariant)
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    profile.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = if (profile.id == activeProfileId) scheme.primary else scheme.onSurface,
                                    maxLines = 1,
                                )
                                Text(
                                    "${formatBytes(profile.sizeBytes)} · " +
                                        (if (profile.id == activeProfileId) "使用中" else "未启用"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                            if (profile.source == "url") {
                                TextButton(onClick = { vm.refreshProfile(profile.id) }, enabled = !state.busy) {
                                    Text("刷新", color = scheme.onSurfaceVariant)
                                }
                            }
                            TextButton(onClick = { vm.activateProfile(profile.id) }) {
                                Text(if (profile.id == activeProfileId) "重应用" else "启用", color = scheme.primary)
                            }
                            IconButton(onClick = { vm.deleteProfile(profile.id) }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "删除",
                                    tint = scheme.onSurfaceVariant,
                                )
                            }
                        }

                        // 机场返回了 subscription-userinfo 才显示用量
                        if (profile.trafficTotal > 0L || profile.expireAt > 0L) {
                            Spacer(Modifier.height(8.dp))
                            UsageBlock(profile)
                        }
                    }
                }
            }
        }

        /* ---------- 分流 ---------- */
        item(key = "split") {
            SectionCard(
                modifier = Modifier.clickable { onOpenApps() },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("按应用分流", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            when (vm.splitMode) {
                                "include" -> "只代理选中的应用"
                                "exclude" -> "排除选中的应用"
                                else -> "全量代理"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Text("进入", color = scheme.primary, style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        /* ---------- 内核 ---------- */
        item(key = "core") {
            SectionCard {
                CardLabel("内核")
                Spacer(Modifier.height(10.dp))

                // 一键恢复推荐参数：多数人不需要逐个调栈/MTU/日志级别
                OutlinedButton(
                    onClick = { vm.applyAutoConfig() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("一键自动配置", color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Mixed 栈 · MTU 9000 · 日志信息级，保留当前分流设置",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(14.dp))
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

                Spacer(Modifier.height(14.dp))
                Text("MTU", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = mtuText,
                        onValueChange = { mtuText = it.filter(Char::isDigit).take(5) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = { mtuText.toIntOrNull()?.let(vm::setMtu) },
                        enabled = mtuText.toIntOrNull() != null,
                    ) {
                        Text("应用")
                    }
                }

                Spacer(Modifier.height(14.dp))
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
            }
        }

        /* ---------- 外观 ---------- */
        item(key = "appearance") {
            SectionCard {
                CardLabel("外观")
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("跟随壁纸取色", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                "Material You，关闭则用青蓝品牌色"
                            } else {
                                "需要 Android 12 及以上，当前为品牌色"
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

        /* ---------- 关于 ---------- */
        item(key = "about") {
            SectionCard {
                CardLabel("关于")
                Spacer(Modifier.height(8.dp))
                InfoRow("核心", state.coreVersion.ifBlank { "未加载" })
                InfoRow("控制接口", "127.0.0.1:9090")
                InfoRow("TUN 模式", "VpnService fd 直通，无需 root")
                InfoRow("许可证", "GPL-3.0")
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * 订阅用量块：已用/总量进度条 + 到期时间。
 *
 * 数据来自机场响应头 subscription-userinfo（见 UserInfoParser）。
 * 机场没给就整块不显示（调用方已判空）。
 */
@Composable
private fun UsageBlock(profile: ProfileMeta) {
    val scheme = MaterialTheme.colorScheme
    val remaining = (profile.trafficTotal - profile.trafficUsed).coerceAtLeast(0L)
    val ratio = if (profile.trafficTotal > 0L) {
        (profile.trafficUsed.toDouble() / profile.trafficTotal).coerceIn(0.0, 1.0).toFloat()
    } else {
        0f
    }
    // 剩余不足 20% 或已到期，用错误色提醒
    val expired = profile.expireAt > 0L && profile.expireAt < System.currentTimeMillis()
    val lowTraffic = profile.trafficTotal > 0L && ratio > 0.8f
    val accent = if (expired || lowTraffic) scheme.error else scheme.primary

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
            LinearProgressIndicator(
                progress = { ratio },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp)),
                color = accent,
                trackColor = scheme.surfaceVariant,
            )
        }
        if (profile.expireAt > 0L) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = (if (expired) "已过期 " else "到期 ") +
                    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(profile.expireAt)),
                style = MaterialTheme.typography.labelSmall,
                color = if (expired) scheme.error else scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
    containerColor = MaterialTheme.colorScheme.surfaceVariant,
    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
)