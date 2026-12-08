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
 * 性能要点：分组与节点被“摊平”成同一个 LazyColumn 的条目，而不是每组一个 Column
 * 把所有节点一次性组合出来 —— 后者在几百个节点的机场配置上会直接卡住首帧。
 */
@Composable
fun ProxiesScreen(
    state: UiState,
    onSelect: (String, String) -> Unit,
    onTestGroup: (ProxyGroup) -> Unit,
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
                        if (state.running) "共 ${state.groups.size} 个策略组" else "内核未运行",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onRefresh) {
                    Text("刷新", color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        if (state.groups.isEmpty()) {
            item(key = "empty") {
                SectionCard {
                    Text("暂无策略组", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (state.running) "配置里没有 proxy-groups，或核心仍在加载" else "回到概览页连接后这里会显示节点",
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
private fun NodeRow(item: ProxyItem, selected: Boolean, onClick: () -> Unit) {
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
    item.delay <= 0 -> "未测"
    else -> "${item.delay}ms"
}
