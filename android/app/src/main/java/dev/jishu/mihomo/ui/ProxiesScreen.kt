package dev.jishu.mihomo.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.ProxyGroup
import dev.jishu.mihomo.data.ProxyItem
import dev.jishu.mihomo.data.UiState

/**
 * 代理页。
 *
 * 对齐规则（避免同组内文字左右错开）：
 *  - 节点行左侧永远预留 12dp 的指示槽，选中时才在里面画竖条，
 *    这样选中/未选中的文字起始位置完全一致；
 *  - 「测速」在所有位置都用同一种胶囊样式，分组头和节点行不混用两种视觉。
 */
@Composable
fun ProxiesScreen(
    state: UiState,
    onSelect: (String, String) -> Unit,
    onTestGroup: (ProxyGroup) -> Unit,
    onTestAll: () -> Unit,
    onTestNode: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val scheme = MaterialTheme.colorScheme

    val expandSnapshot = expanded.toMap()
    val rows = remember(state.groups, expandSnapshot) {
        buildList {
            state.groups.forEach { group ->
                add(TabRow.Group(group))
                if (expandSnapshot[group.name] == true) {
                    group.items.forEach { add(TabRow.Node(group, it)) }
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "header") {
            PageHeader(
                title = "代理",
                subtitle = when {
                    !state.coreUp -> "内核未运行"
                    state.running -> "${state.groups.size} 个策略组 · 已接管流量"
                    else -> "${state.groups.size} 个策略组 · 未连接"
                },
                modifier = Modifier.padding(vertical = 4.dp),
            ) {
                if (state.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = scheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                TestPill(
                    text = if (state.busy) "测速中" else "全部测速",
                    enabled = state.coreUp && !state.busy,
                    emphasized = true,
                    onClick = onTestAll,
                )
            }
        }

        if (state.groups.isEmpty()) {
            item(key = "empty") {
                SectionCard {
                    Text(
                        if (state.coreUp) "这份配置没有策略组" else "内核还在启动",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (state.coreUp) "点下面刷新，或到配置页重新应用订阅"
                        else "稍等几秒；一直这样就去配置页重新应用一次订阅",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    TestPill(text = "立即刷新", enabled = true, emphasized = true, onClick = onRefresh)
                }
            }
        }

        items(
            rows,
            key = { row ->
                when (row) {
                    is TabRow.Group -> "g:${row.group.name}"
                    is TabRow.Node -> "n:${row.group.name}:${row.item.name}"
                }
            },
        ) { row ->
            when (row) {
                is TabRow.Group -> GroupHeader(
                    group = row.group,
                    expanded = expanded[row.group.name] == true,
                    busy = state.busy,
                    // GLOBAL 组只在全局模式下真的决定走向；规则模式下点它换节点没有任何效果，
                    // 但四个组都显示同一个当前节点，用户会以为选了就有用。
                    inactiveHint = state.mode != "global" && row.group.name == "GLOBAL",
                    onToggle = { expanded[row.group.name] = expanded[row.group.name] != true },
                    onTest = { onTestGroup(row.group) },
                )

                is TabRow.Node -> NodeRow(
                    item = row.item,
                    selected = row.item.name == row.group.now,
                    onClick = { onSelect(row.group.name, row.item.name) },
                    onPing = { onTestNode(row.item.name) },
                )
            }
        }
    }
}

private sealed interface TabRow {
    data class Group(val group: ProxyGroup) : TabRow
    data class Node(val group: ProxyGroup, val item: ProxyItem) : TabRow
}

/**
 * 统一的「测速 / 操作」胶囊。
 *
 * 全页只用这一个组件，避免分组头是文字按钮、节点行是灰底胶囊这种不一致。
 */
@Composable
private fun TestPill(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    emphasized: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        !enabled -> scheme.surfaceVariant.copy(alpha = 0.5f)
        emphasized -> scheme.primary.copy(alpha = 0.12f)
        else -> scheme.surfaceVariant
    }
    val fg = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
        emphasized -> scheme.primary
        else -> scheme.onSurfaceVariant
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
private fun GroupHeader(
    group: ProxyGroup,
    expanded: Boolean,
    busy: Boolean,
    inactiveHint: Boolean,
    onToggle: () -> Unit,
    onTest: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val arrow by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(200),
        label = "arrow",
    )

    SectionCard(modifier = Modifier.clickable(onClick = onToggle)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            // 与节点行同一套左侧留白，保证组名和节点名左边缘对齐
            RowIndicator(active = true, color = scheme.primary)

            Column(Modifier.weight(1f)) {
                Text(
                    group.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        group.now.ifBlank { "未选择" },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (group.now.isBlank()) scheme.onSurfaceVariant else scheme.primary,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        "  ·  ${group.items.size} 个",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if (inactiveHint) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "仅全局模式生效，规则模式下选它无效",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                        maxLines = 1,
                    )
                }
            }

            Spacer(Modifier.width(8.dp))
            TestPill(text = if (busy) "测速中" else "测速", enabled = !busy, onClick = onTest)
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "收起" else "展开",
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp).rotate(arrow),
            )
        }
    }
}

/**
 * 左侧固定宽度的状态指示槽。
 *
 * 槽位常驻（未选中时透明），因此选中与否都不会改变文字起始位置 ——
 * 之前只在选中时插竖条，导致同一组里文字左右跳动。
 */
@Composable
private fun RowIndicator(active: Boolean, color: Color) {
    Box(
        modifier = Modifier.width(12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val alpha by animateFloatAsState(
            targetValue = if (active) 1f else 0f,
            animationSpec = tween(150),
            label = "indicator",
        )
        Box(
            Modifier
                .width(3.dp)
                .height(26.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(color.copy(alpha = alpha)),
        )
    }
}

@Composable
private fun NodeRow(
    item: ProxyItem,
    selected: Boolean,
    onClick: () -> Unit,
    onPing: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        targetValue = if (selected) scheme.primaryContainer.copy(alpha = 0.55f) else scheme.surface,
        animationSpec = tween(150),
        label = "bg",
    )
    val borderColor = if (selected) scheme.primary.copy(alpha = 0.45f)
    else scheme.outlineVariant.copy(alpha = 0.5f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 不再额外缩进：节点卡与分组卡等宽对齐，层级靠左侧指示槽体现
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(start = 4.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 槽位常驻，保证对齐
        RowIndicator(active = selected, color = scheme.primary)

        Column(Modifier.weight(1f)) {
            Text(
                item.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) scheme.primary else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                item.type.ifBlank { "节点" },
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }

        Spacer(Modifier.width(8.dp))

        // 延迟胶囊：底色区分离散程度，扫读比纯文字快
        val dColor = delayColor(item.delay, item.alive)
        Box(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(dColor.copy(alpha = 0.12f))
                .clickable(onClick = onPing)
                .padding(horizontal = 9.dp, vertical = 5.dp),
        ) {
            Text(
                delayText(item),
                style = MaterialTheme.typography.labelMedium,
                color = dColor,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }

        // 勾选图标位置也常驻，避免右侧整体位移
        Spacer(Modifier.width(6.dp))
        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
            if (selected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "已选中",
                    tint = scheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun delayText(item: ProxyItem): String = when {
    !item.alive -> "超时"
    item.delay <= 0 -> "测速"
    else -> "${item.delay}ms"
}