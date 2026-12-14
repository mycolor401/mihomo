package dev.jishu.mihomo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.jishu.mihomo.data.AppViewModel

private data class Tab(val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab("概览", Icons.Default.Home),
    Tab("代理", Icons.Default.List),
    Tab("连接", Icons.Default.Share),
    Tab("配置", Icons.Default.Settings),
)

@Composable
fun MihomoApp(
    vm: AppViewModel,
    onToggle: () -> Unit,
    onScan: () -> Unit,
    onPickImage: () -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val logs by vm.logs.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val activeId by vm.activeProfileId.collectAsStateWithLifecycle()
    val connections by vm.connections.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showLogs by remember { mutableStateOf(false) }
    var showApps by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                // 底部导航与页面同色（此前用 surface，和 background 有色差，看起来像贴了块不同颜色的条）。
                // 同色之后靠一条 1dp 细线划出边界，否则栏和内容会糊成一片、分不清哪是导航。
                Column {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(GlassBorder),
                    )
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.background,
                        tonalElevation = 0.dp,
                    ) {
                        TABS.forEachIndexed { index, item ->
                            NavigationBarItem(
                                selected = tab == index,
                                onClick = { tab = index },
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = {
                                    Text(
                                        item.label,
                                        fontWeight = if (tab == index) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                when (tab) {
                    0 -> HomeScreen(
                        state = state,
                        onToggle = onToggle,
                        onMode = vm::setMode,
                        onShowLogs = { showLogs = true },
                        onOpenProxies = { tab = 1 },
                        onDismissHint = vm::dismissHint,
                        onRetryBoot = vm::retryBootCore,
                        onDetectExitIp = vm::detectExitIp,
                    )

                    1 -> ProxiesScreen(
                        state = state,
                        onSelect = vm::select,
                        onTestGroup = vm::testGroup,
                        onTestAll = vm::testAll,
                        onTestNode = vm::testNode,
                        onRefresh = vm::refreshAsync,
                    )

                    2 -> ConnectionsScreen(
                        coreUp = state.coreUp,
                        connections = connections,
                        onClose = vm::closeConnection,
                        onCloseAll = vm::closeAllConnections,
                    )

                    else -> SettingsScreen(
                        vm = vm,
                        state = state,
                        profiles = profiles,
                        activeProfileId = activeId,
                        onOpenApps = { showApps = true },
                        onScan = onScan,
                        onPickImage = onPickImage,
                        onDynamicColorChange = onDynamicColorChange,
                    )
                }
            }
        }

        if (showApps) {
            AppsScreen(vm = vm, onBack = { showApps = false })
        }
    }

    if (showLogs) {
        LogsSheet(
            logs = logs,
            onDismiss = { showLogs = false },
            onClear = vm::clearLogs,
        )
    }
}

/* ---------------- 统一布局基元 ---------------- */

/** 页面主标题：四个 tab 页都走这一个，保证字号/间距一致。 */
@Composable
fun PageHeader(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** 通用卡片：玻璃质感面板 + 1dp 细描边，全局统一圆角。 */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CardCorner))
            .background(GlassSurface)
            .border(
                1.dp,
                GlassBorder,
                RoundedCornerShape(CardCorner),
            )
            .padding(16.dp),
        content = content,
    )
}

/** 卡片内的小标题，统一大小写与颜色。 */
@Composable
fun CardLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun StatCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    accent: Color? = null,
    /** 可选的第二行小字，首页用来挂实时速率 */
    sub: String? = null,
) {
    Column(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            color = accent ?: MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
        )
        if (sub != null) {
            Text(
                sub,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun Dot(color: Color, size: Int = 8) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
fun RowSpacer(width: Int = 8) = Spacer(Modifier.size(width.dp))

/** 页面统一的横向留白，避免每页各写一个数。 */
val PagePadding = 20.dp