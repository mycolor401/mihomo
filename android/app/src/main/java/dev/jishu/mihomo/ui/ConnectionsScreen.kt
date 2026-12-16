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
import androidx.compose.foundation.layout.width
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

/** 活动连接列表（数据来自核心 /connections，与概览的流量数字同源）。 */
@Composable
fun ConnectionsScreen(
    coreUp: Boolean,
    connections: List<ConnectionItem>,
    onClose: (String) -> Unit,
    onCloseAll: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "header") {
            PageHeader(
                title = "连接",
                subtitle = if (coreUp) "${connections.size} 条活动连接" else "内核未运行",
                modifier = Modifier.padding(vertical = 4.dp),
            ) {
                // 连接列表由 ViewModel 定时轮询自动刷新，不需要手动「刷新」按钮 ——
                // 那会暗示「不点就不更新」，反而让用户以为数据是死的。这里只保留断开。
                if (connections.isNotEmpty()) {
                    TextButton(onClick = onCloseAll) {
                        Text("全部断开", color = scheme.error)
                    }
                }
            }
        }

        if (connections.isEmpty()) {
            item {
                SectionCard {
                    Text(
                        "暂无连接",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (coreUp) "有应用走代理时这里会实时出现" else "内核还没起来，去配置页看一眼",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        items(connections, key = { it.id }) { item ->
            ConnectionRow(item = item, onClose = { onClose(item.id) })
        }
    }
}

@Composable
private fun ConnectionRow(item: ConnectionItem, onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val chain = item.chains.joinToString("→").ifBlank { "-" }
    SectionCard {
        // 第一行：状态点 + 目标 host + 流量 + 断开按钮。
        // 链路（chains）不再挤在这一行 —— 之前它和 host 同排、自适应宽度，
        // 长链路会把 host 压到只剩一个字符（截图里那种「\ / c r」就是这么来的）。
        Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth()) {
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
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                if (item.destination.isNotBlank()) {
                    Text(
                        item.destination,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "↑${formatBytes(item.upload)} ↓${formatBytes(item.download)}",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "断开", tint = scheme.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(6.dp))
        // 第二行：链路 + 规则胶囊各占一半，链路超长省略号，绝不再挤压 host。
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "${item.network} · $chain",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.primary,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            if (item.rule.isNotBlank()) {
                // 规则做成小胶囊并按类型着色：直连/放行类灰、代理类主色，
                // 一屏几十条连接时不用逐字读也能快速分辨走向。
                val proxied = !item.rule.startsWith("Match") &&
                    !item.rule.contains("DIRECT", true) &&
                    !item.rule.contains("REJECT", true)
                val ruleColor = if (proxied) scheme.primary else scheme.onSurfaceVariant
                Box(
                    Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(ruleColor.copy(alpha = 0.10f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        "规则：${item.rule}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ruleColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}