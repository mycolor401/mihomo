package dev.jishu.mihomo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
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
                        onRefresh = vm::refreshAsync,
                    )

                    else -> SettingsScreen(
                        vm = vm,
                        state = state,
                        profiles = profiles,
                        activeProfileId = activeId,
                        onOpenApps = { showApps = true },
                        onDynamicColorChange = onDynamicColorChange,
                    )
                }
            }
        }

        // 按应用分流是整屏操作页，盖在主体之上而不是塞进底部 tab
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

/** 通用小卡片：实心底 + 1dp 描边，浅色靠描边分层，深色靠色阶分层。 */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                RoundedCornerShape(24.dp),
            )
            .padding(18.dp),
        content = content,
    )
}

@Composable
fun StatCell(label: String, value: String, modifier: Modifier = Modifier, accent: Color? = null) {
    Column(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            color = accent ?: MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
        )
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
