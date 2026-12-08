package dev.jishu.mihomo.ui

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.ConnectionItem
import dev.jishu.mihomo.data.formatBytes

/**
 * 活动连接列表（数据来自核心 /connections，与概览的流量数字同源）。
 */
@Composable
fun ConnectionsScreen(
    coreUp: Boolean,
    connections: List<ConnectionItem>,
    onClose: (String) -> Unit,
    onCloseAll: () -> Unit,
    onRefresh: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("连接", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        if (coreUp) "当前 ${connections.size} 条活动连接" else "内核未运行",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onRefresh) {
                    Text("刷新", color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        if (connections.isEmpty()) {
            item {
                SectionCard {
                    Text("暂无连接", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (coreUp) "有应用走代理时这里会实时出现" else "内核还没起来，去配置页看一眼",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCloseAll) { Text("全部断开", color = MaterialTheme.colorScheme.error) }
                }
            }
            items(connections, key = { it.id }) { item ->
                ConnectionRow(item = item, onClose = { onClose(item.id) })
            }
        }
    }
}

@Composable
private fun ConnectionRow(item: ConnectionItem, onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Dot(if (item.rule.startsWith("Match")) scheme.onSurfaceVariant else scheme.primary)
            RowSpacer(10)
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onClose),
            ) {
                Text(
                    item.host,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                if (item.destination.isNotBlank()) {
                    Text(
                        item.destination,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    "↑${formatBytes(item.upload)} ↓${formatBytes(item.download)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    "${item.network} · ${item.chains.joinToString("→").ifBlank { "-" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.primary,
                    maxLines = 1,
                )
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "断开", tint = scheme.onSurfaceVariant)
            }
        }
        if (item.rule.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                "规则：${item.rule}",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
