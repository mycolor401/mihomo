package dev.jishu.mihomo.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
 * 测速：组头「测速」只测该组；顶部「全部测速」把真实节点去重后分批并发测；
 * 点节点右侧的延迟数字可单测。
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
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "header") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("代理", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            !state.coreUp -> "内核未运行"
                            state.running -> "共 ${state.groups.size} 个策略组 · 已接管流量"
                            else -> "共 ${state.groups.size} 个策略组 · 未连接"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onTestAll, enabled = state.coreUp && !state.busy) {
                    Text(
                        if (state.busy) "测速中" else "全部测速",
                        color = if (state.busy) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.primary,
                    )
                }
                TextButton(onClick = onRefresh) {
                    Text("刷新", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        if (state.groups.isEmpty()) {
            item(key = "empty") {
                SectionCard {
                    Text(
                        if (state.coreUp) "暂无策略组" else "内核未就绪",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when {
                            !state.coreUp -> "内核还在装载，稍等一下；一直这样就去配置页重新应用一次订阅"
                            else -> "这份配置里没有 proxy-groups，只有 proxies 是看不到分组的"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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

/** 摊平后的行类型。 */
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
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onToggle)
                    .padding(vertical = 2.dp),
            ) {
                Text(group.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "${group.type} · ${group.items.size} 项 · 当前 ${group.now.ifBlank { "-" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            TextButton(onClick = onTest, enabled = !busy) {
                Text(
                    if (busy) "测速中" else "测速",
                    color = if (busy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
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
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) scheme.primaryContainer.copy(alpha = 0.45f) else scheme.surface)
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
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onPing)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
        if (selected) {
            Box(Modifier.padding(start = 6.dp)) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(16.dp),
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
