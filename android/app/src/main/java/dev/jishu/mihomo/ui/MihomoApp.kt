package dev.jishu.mihomo.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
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
    var showRules by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                GlassBottomBar(
                    tabs = TABS,
                    selected = tab,
                    onSelect = { tab = it },
                )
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
                        profiles = profiles,
                        activeProfileId = activeId,
                        onActivateProfile = vm::activateProfile,
                        onSelect = vm::select,
                        onTestAll = vm::testAll,
                        onTestNode = vm::testNode,
                        onReorder = vm::reorderNodes,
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
                        onOpenRules = { showRules = true },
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

        if (showRules) {
            RulesScreen(
                rules = state.rules,
                coreUp = state.coreUp,
                onBack = { showRules = false },
            )
        }

        // 开机自动检测到新版本时的弹窗：没新版不会走到这里
        if (state.updateDialog && state.updateVersion != null) {
            UpdateDialog(vm = vm, state = state)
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

/** 设置页的分组小标题：把一堆卡片切成看得懂的几段，比一路堆到底好找。 */
@Composable
fun SettingGroupLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 2.dp),
    )
}

/**
 * 悬浮玻璃底栏。
 *
 * 液态玻璃的做法：半透明表面 + 受光侧高光描边 + 会滑动的胶囊指示器 + 按压回弹。
 * 全部是图层叠加，不碰 RenderEffect（真背景模糊要 API 31+，会把一半机型排除掉；
 * 而这套观感在低版本上也成立）。
 *
 * 那条「贯穿整屏的横线」是两件事叠出来的，这里都处理掉了：
 *  1. 任何 elevation/shadow 都会在栏顶压出一条暗带 —— 所以一律不用 shadow；
 *  2. 底栏区域的背景和页面内容背景是两个平面硬碰在一起 —— 这里给底栏背后
 *     铺一层「透明 → 页面背景」的竖向渐变，内容滚到底时自然淡入底栏，
 *     不再出现一条色差边。
 */
@Composable
private fun GlassBottomBar(
    tabs: List<Tab>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val barShape = RoundedCornerShape(30.dp)

    // 上亮下暗：模拟一块从上方受光的玻璃板
    val surfaceBrush = Brush.verticalGradient(
        listOf(
            scheme.surface.copy(alpha = if (dark) 0.90f else 0.95f),
            scheme.surface.copy(alpha = if (dark) 0.72f else 0.80f),
        ),
    )
    // 顶部亮、底部暗的描边——玻璃边缘受光的那一侧才有高光
    val borderBrush = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (dark) 0.26f else 0.98f),
            Color.White.copy(alpha = if (dark) 0.02f else 0.16f),
        ),
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            // 托底渐变：从页面背景透明到实心，内容滚到底时淡入底栏，消除硬边界
            .background(
                Brush.verticalGradient(
                    0f to scheme.background.copy(alpha = 0f),
                    0.55f to scheme.background.copy(alpha = 0.86f),
                    1f to scheme.background,
                ),
            )
            .padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                // 不用 shadow：任何 elevation 都会在底栏上方压出一条贯穿整屏的暗带，
                // 用户看到的就是「一条横线」。实测像素：栏顶往上约 28px 内亮度由 248 掉到 240。
                // 层次改由渐变面 + 高光描边承担，玻璃的「浮起」感靠边缘亮线就够。
                .clip(barShape)
                .background(surfaceBrush)
                .border(1.dp, borderBrush, barShape),
        ) {
            // 顶部内侧一道更细的白线：玻璃的厚度感来自这个「上边缘反光」
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .padding(horizontal = 24.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color.Transparent,
                                Color.White.copy(alpha = if (dark) 0.16f else 0.85f),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )

            val slot = maxWidth / tabs.size
            // 指示器改成滑动而不是淡入淡出：切换 tab 时有一块胶囊跟着走，动效才连贯
            val indicatorX by animateDpAsState(
                targetValue = slot * selected,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "tabIndicator",
            )

            Box(
                modifier = Modifier
                    .offset(x = indicatorX)
                    .width(slot)
                    .fillMaxHeight()
                    .padding(6.dp)
                    .clip(RoundedCornerShape(24.dp))
                    // 指示器也做成渐变：上浅下深，像一块被照亮的玻璃片而不是纯色块
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                scheme.primary.copy(alpha = if (dark) 0.26f else 0.18f),
                                scheme.primary.copy(alpha = if (dark) 0.14f else 0.10f),
                            ),
                        ),
                    )
                    .border(
                        1.dp,
                        scheme.primary.copy(alpha = if (dark) 0.28f else 0.20f),
                        RoundedCornerShape(24.dp),
                    ),
            )

            Row(modifier = Modifier.fillMaxSize()) {
                tabs.forEachIndexed { index, item ->
                    val active = index == selected
                    val tint by animateColorAsState(
                        targetValue = if (active) scheme.primary else scheme.onSurfaceVariant,
                        animationSpec = tween(220),
                        label = "tabTint",
                    )
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    // 按下时整体缩一下再弹回来——玻璃被按下去的反馈
                    val pressScale by animateFloatAsState(
                        targetValue = if (pressed) 0.86f else 1f,
                        animationSpec = spring(stiffness = Spring.StiffnessMedium),
                        label = "tabScale",
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                onClick = { onSelect(index) },
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            item.icon,
                            contentDescription = item.label,
                            tint = tint,
                            modifier = Modifier.size(22.dp).scale(pressScale),
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            item.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = tint,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.scale(pressScale),
                        )
                    }
                }
            }
        }
    }
}

/** 页面统一的横向留白，避免每页各写一个数。 */
val PagePadding = 20.dp
