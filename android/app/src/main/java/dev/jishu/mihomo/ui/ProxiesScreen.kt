package dev.jishu.mihomo.ui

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.ProxyGroup
import dev.jishu.mihomo.data.ProxyItem
import dev.jishu.mihomo.data.UiState

/**
 * 代理页。
 *
 * 性能要点：
 *  1. 分组与节点摊平成同一个 LazyColumn 的条目，只组合可见行；
 *  2. 每行都给了稳定 key，滚动时不重建；
 *  3. 选中判断直接读 group.now，不做额外查找。
 *
 * 视觉要点：
 *  - 选中的节点用主色实心左边条 + 加粗 + 勾选三重强调，一眼能看出来；
 *  - 分组头显示当前选中节点，折叠状态下也知道选了谁；
 *  - 延迟用胶囊底色，比纯文字更易扫读。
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

    // 只在 groups 或展开状态变化时重建行列表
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
                TextButton(onClick = onTestAll, enabled = state.coreUp && !state.busy) {
                    Text("测速", color = if (state.busy) scheme.onSurfaceVariant else scheme.primary)
                }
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
                        if (state.coreUp) "点下面刷新，或到配置页重新应用订阅" else "稍等几秒；一直这样就去配置页重新应用一次订阅",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    TextButton(onClick = onRefresh) { Text("立即刷新", color = scheme.primary) }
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

@Composable
private fun GroupHeader(
    group: ProxyGroup,
    expanded: Boolean,
    busy: Boolean,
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
            Column(Modifier.weight(1f)) {
                Text(
                    group.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(if (group.now.isBlank()) scheme.onSurfaceVariant else scheme.primary, size = 6)
                    Spacer(Modifier.width(6.dp))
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
                        "  ·  ${group.items.size} 个节点",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            TextButton(onClick = onTest, enabled = !busy) {
                Text(
                    if (busy) "…" else "测速",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (busy) scheme.onSurfaceVariant else scheme.primary,
                )
            }
            Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "收起" else "展开",
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp).rotate(arrow),
            )
        }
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
    val bg = if (selected) scheme.primaryContainer.copy(alpha = 0.55f) else scheme.surface
    val borderColor = if (selected) scheme.primary.copy(alpha = 0.45f) else scheme.outlineVariant.copy(alpha = 0.5f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 选中项在左侧加一条实心竖条，扫视时最显眼
        if (selected) {
            Box(
                Modifier
                    .size(width = 3.dp, height = 28.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(scheme.primary),
            )
            Spacer(Modifier.width(9.dp))
        }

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
                if (item.type.isNotBlank()) item.type else "节点",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }

        // 延迟胶囊：底色区分离散程度，比纯文字快得多
        val dColor = delayColor(item.delay, item.alive)
        Box(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(dColor.copy(alpha = 0.12f))
                .clickable(onClick = onPing)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            Text(
                delayText(item),
                style = MaterialTheme.typography.labelMedium,
                color = dColor,
                fontWeight = FontWeight.Medium,
            )
        }

        if (selected) {
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Default.Check,
                contentDescription = "已选中",
                tint = scheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private fun delayText(item: ProxyItem): String = when {
    !item.alive -> "超时"
    item.delay <= 0 -> "测速"
    else -> "${item.delay}ms"
}