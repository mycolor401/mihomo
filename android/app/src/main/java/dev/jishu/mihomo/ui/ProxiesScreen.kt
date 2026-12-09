package dev.jishu.mihomo.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.ProxyGroup
import dev.jishu.mihomo.data.ProxyItem
import dev.jishu.mihomo.data.UiState

/**
 * 代理页。
 *
 * 性能：分组与节点摊平成同一个 LazyColumn 的条目，只组合可见行。
 * 空态会区分三种原因（内核没起来 / 没分组 / 真空配置），而不是一句"暂无"。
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

    val rows = remember(state.groups, expanded.toMap()) {
        buildList {
            state.groups.forEach { group ->
                add(TabRow.Group(group))
                if (expanded[group.name] == true) {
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
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = scheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                TextButton(onClick = onTestAll, enabled = state.coreUp && !state.busy) {
                    Text("全部测速", color = scheme.primary)
                }
            }
        }

        if (state.groups.isEmpty()) {
            item(key = "empty") {
                SectionCard {
                    Text(
                        when {
                            !state.coreUp -> "内核还在启动"
                            else -> "这份配置没有策略组"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when {
                            !state.coreUp -> "稍等几秒；一直这样就去配置页重新应用一次订阅"
                            else -> "点右上角刷新，或到配置页重新应用订阅"
                        },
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
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier
                    .weight(1f)
                    .clickable(onClick = onToggle),
            ) {
                Text(
                    group.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "${group.type} · ${group.items.size} 项 · 当前 ${group.now.ifBlank { "-" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            TextButton(onClick = onTest, enabled = !busy) {
                Text(
                    if (busy) "测速中" else "测速",
                    color = if (busy) scheme.onSurfaceVariant else scheme.primary,
                )
            }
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
            .background(if (selected) scheme.primaryContainer.copy(alpha = 0.4f) else scheme.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(delayColor(item.delay, item.alive))
        RowSpacer(10)
        Column(Modifier.weight(1f)) {
            Text(
                item.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) scheme.primary else scheme.onSurface,
                maxLines = 1,
            )
            if (item.type.isNotBlank()) {
                Text(
                    item.type,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        Text(
            delayText(item),
            style = MaterialTheme.typography.labelMedium,
            color = delayColor(item.delay, item.alive),
            modifier = Modifier
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                .clickable(onClick = onPing)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

private fun delayText(item: ProxyItem): String = when {
    !item.alive -> "超时"
    item.delay <= 0 -> "测速"
    else -> "${item.delay}ms"
}