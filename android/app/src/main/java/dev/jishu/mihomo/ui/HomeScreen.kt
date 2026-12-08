package dev.jishu.mihomo.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.UiState

@Composable
fun HomeScreen(
    state: UiState,
    onToggle: () -> Unit,
    onMode: (String) -> Unit,
    onShowLogs: () -> Unit,
    onOpenProxies: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("Mihomo", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    state.coreVersion.ifBlank { "核心未加载" },
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary,
                )
            }
            IconButton(onClick = onShowLogs) {
                Icon(Icons.Default.List, contentDescription = "日志", tint = TextSecondary)
            }
        }

        Spacer(Modifier.height(26.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            PowerDial(running = state.running, onToggle = onToggle)
        }

        Spacer(Modifier.height(22.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            StatCell("上行", formatBytes(state.traffic.up), Modifier.weight(1f), Brand)
            StatCell("下行", formatBytes(state.traffic.down), Modifier.weight(1f), BrandDeep)
            StatCell("连接", state.traffic.connections.toString(), Modifier.weight(1f))
        }

        Spacer(Modifier.height(16.dp))

        SectionCard {
            Text("当前节点", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(if (state.running) Good else TextSecondary)
                RowSpacer(8)
                Text(
                    state.currentProxy.ifBlank { if (state.running) "未选择" else "未连接" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "切换",
                    style = MaterialTheme.typography.labelLarge,
                    color = Brand,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { onOpenProxies() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        SectionCard {
            Text("模式", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("rule" to "规则", "global" to "全局", "direct" to "直连").forEach { (value, label) ->
                    FilterChip(
                        selected = state.mode == value,
                        onClick = { onMode(value) },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF13323A),
                            selectedLabelColor = Brand,
                            containerColor = SurfaceDark2,
                            labelColor = TextSecondary,
                        ),
                        border = null,
                    )
                }
            }
        }

        state.lastError?.let { err ->
            Spacer(Modifier.height(16.dp))
            SectionCard {
                Text("错误", style = MaterialTheme.typography.labelSmall, color = Bad)
                Spacer(Modifier.height(6.dp))
                Text(err, style = MaterialTheme.typography.bodySmall, color = TextPrimary)
            }
        }

        Spacer(Modifier.height(28.dp))
    }
}

/**
 * 主开关：外圈是状态灯环（运行时旋转的青蓝渐变），内圈是可点的电源球。
 * 用一整块视觉承载「开 / 关」这一个最重要的动作，其余信息都退到次级。
 */
@Composable
private fun PowerDial(running: Boolean, onToggle: () -> Unit) {
    val infinite = rememberInfiniteTransition(label = "dial")
    val angle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(animation = tween(2400, easing = LinearEasing), repeatMode = RepeatMode.Restart),
        label = "angle",
    )
    val glow by animateFloatAsState(if (running) 1f else 0f, animationSpec = tween(400), label = "glow")

    Box(Modifier.size(236.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 7.dp.toPx()
            val canvasSize = size
            drawCircle(
                color = OutlineDim,
                radius = canvasSize.minDimension / 2 - stroke,
                style = Stroke(width = stroke),
            )
            if (glow > 0.01f) {
                rotate(angle) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            0f to Color.Transparent,
                            0.55f to Brand,
                            1f to BrandDeep,
                        ),
                        startAngle = 0f,
                        sweepAngle = 300f,
                        useCenter = false,
                        topLeft = Offset(stroke / 2, stroke / 2),
                        size = Size(canvasSize.width - stroke, canvasSize.height - stroke),
                        style = Stroke(width = stroke, cap = StrokeCap.Round, alpha = glow),
                    )
                }
            }
        }

        Box(
            Modifier
                .size(168.dp)
                .clip(CircleShape)
                .background(
                    if (running) {
                        Brush.radialGradient(listOf(BrandDeep, Brand))
                    } else {
                        Brush.radialGradient(listOf(SurfaceDark2, SurfaceDark))
                    },
                )
                .clickable { onToggle() },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = "开关",
                    tint = if (running) Color.White else TextSecondary,
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (running) "已连接" else "点击连接",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (running) Color.White else TextSecondary,
                )
            }
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble() / 1024
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return String.format("%.1f %s", value, units[index])
}
