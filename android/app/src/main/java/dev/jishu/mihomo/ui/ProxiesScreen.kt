package dev.jishu.mihomo.ui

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.ProxyGroup
import dev.jishu.mihomo.data.ProxyItem
import dev.jishu.mihomo.data.UiState

@Composable
fun ProxiesScreen(
    state: UiState,
    onSelect: (String, String) -> Unit,
    onTestGroup: (ProxyGroup) -> Unit,
    onRefresh: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("代理", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        if (state.running) "共 ${state.groups.size} 个策略组" else "内核未运行",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary,
                    )
                }
                TextButton(onClick = onRefresh) { Text("刷新", color = Brand) }
            }
        }

        if (state.groups.isEmpty()) {
            item {
                SectionCard {
                    Text("暂无策略组", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (state.running) "配置里没有 proxy-groups，或核心仍在加载" else "回到概览页连接后这里会显示节点",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
            }
        }

        items(state.groups, key = { it.name }) { group ->
            GroupCard(
                group = group,
                busy = state.busy,
                onSelect = onSelect,
                onTest = onTestGroup,
            )
        }
    }
}

@Composable
private fun GroupCard(
    group: ProxyGroup,
    busy: Boolean,
    onSelect: (String, String) -> Unit,
    onTest: (ProxyGroup) -> Unit,
) {
    var expanded by rememberSaveable(group.name) { mutableStateOf(true) }

    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { expanded = !expanded }
                    .padding(vertical = 2.dp),
            ) {
                Text(group.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "${group.type} · ${group.items.size} 项 · 当前 ${group.now.ifBlank { "-" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
            }
            TextButton(onClick = { onTest(group) }, enabled = !busy) {
                Text(if (busy) "测速中" else "测速", color = if (busy) TextSecondary else Brand)
            }
        }

        if (expanded) {
            Spacer(Modifier.height(8.dp))
            group.items.forEach { item ->
                NodeRow(
                    item = item,
                    selected = item.name == group.now,
                    onClick = { onSelect(group.name, item.name) },
                )
            }
        }
    }
}

@Composable
private fun NodeRow(item: ProxyItem, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(delayColor(item.delay, item.alive))
        RowSpacer(10)
        Column(Modifier.weight(1f)) {
            Text(
                item.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) Brand else TextPrimary,
            )
            if (item.type.isNotBlank()) {
                Text(item.type, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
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
                    tint = Brand,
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
