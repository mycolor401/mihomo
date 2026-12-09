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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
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
import androidx.compose.ui.draw.shadow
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
import dev.jishu.mihomo.data.formatBytes

@Composable
fun HomeScreen(
    state: UiState,
    onToggle: () -> Unit,
    onMode: (String) -> Unit,
    onShowLogs: () -> Unit,
    onOpenProxies: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text("穿云", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    state.coreVersion.ifBlank { "内核未加载" },
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onShowLogs) {
                Icon(Icons.Default.List, contentDescription = "日志", tint = scheme.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(26.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            PowerDial(
                running = state.running,
                connecting = state.connecting,
                onToggle = onToggle,
            )
        }

        Spacer(Modifier.height(22.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            StatCell("上行", formatBytes(state.traffic.up), Modifier.weight(1f), scheme.primary)
            StatCell("下行", formatBytes(state.traffic.down), Modifier.weight(1f), scheme.secondary)
            StatCell("连接", state.traffic.connections.toString(), Modifier.weight(1f))
        }

        Spacer(Modifier.height(16.dp))

        SectionCard {
            Text("当前节点", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(if (state.running) Good else scheme.onSurfaceVariant)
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
                    color = scheme.primary,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { onOpenProxies() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        SectionCard {
            Text("模式", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("rule" to "规则", "global" to "全局", "direct" to "直连").forEach { (value, label) ->
                    FilterChip(
                        selected = state.mode == value,
                        onClick = { onMode(value) },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = scheme.primaryContainer,
                            selectedLabelColor = scheme.onPrimaryContainer,
                            containerColor = scheme.surfaceVariant,
                            labelColor = scheme.onSurfaceVariant,
                        ),
                        border = null,
                    )
                }
            }
        }

        state.lastError?.let { err ->
            Spacer(Modifier.height(16.dp))
            // 错误卡片用 errorContainer 实底 —— 连不上是最需要一眼看到的信息
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.errorContainer)
                    .padding(16.dp),
            ) {
                Text(
                    "连接失败",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onErrorContainer,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    err,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onErrorContainer,
                )
            }
        }

        Spacer(Modifier.height(28.dp))
    }
}

/**
 * 主开关：外圈状态灯环 + 内圈电源球。
 *
 * 中心不再放静态图标，改成会动的指示：
 *  - 未连接：空心圆 + 实心点（安静）
 *  - 连接中：三段弧旋转，外环加速
 *  - 已连接：实心点 + 向外扩散的波纹
 */
@Composable
private fun PowerDial(running: Boolean, connecting: Boolean, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val spinning = running || connecting

    val infinite = rememberInfiniteTransition(label = "dial")
    val angle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (connecting) 1100 else 2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "angle",
    )
    val glow by animateFloatAsState(
        targetValue = if (spinning) 1f else 0f,
        animationSpec = tween(400),
        label = "glow",
    )

    Box(Modifier.size(236.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 7.dp.toPx()
            val radius = size.minDimension / 2 - stroke
            drawCircle(color = scheme.outlineVariant, radius = radius, style = Stroke(width = stroke))
            if (glow > 0.01f) {
                rotate(angle) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            0f to Color.Transparent,
                            0.55f to scheme.primary,
                            1f to scheme.secondary,
                        ),
                        startAngle = 0f,
                        sweepAngle = 300f,
                        useCenter = false,
                        topLeft = Offset(stroke / 2, stroke / 2),
                        size = Size(size.width - stroke, size.height - stroke),
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                        alpha = glow,
                    )
                }
            }
        }

        Box(
            Modifier
                .size(168.dp)
                .shadow(
                    elevation = if (spinning) 26.dp else 5.dp,
                    shape = CircleShape,
                    ambientColor = scheme.primary,
                    spotColor = scheme.primary,
                )
                .clip(CircleShape)
                .background(
                    if (running) {
                        Brush.radialGradient(listOf(scheme.secondary, scheme.primary))
                    } else {
                        Brush.radialGradient(listOf(scheme.surfaceVariant, scheme.surface))
                    },
                )
                .clickable { onToggle() },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                DialCore(running = running, connecting = connecting)
                Spacer(Modifier.height(10.dp))
                Text(
                    when {
                        connecting && !running -> "连接中…"
                        connecting -> "断开中…"
                        running -> "已连接"
                        else -> "点击连接"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (running) scheme.onPrimary else scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 中心的状态指示动画，全部自绘，不依赖图标资源。 */
@Composable
private fun DialCore(running: Boolean, connecting: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val infinite = rememberInfiniteTransition(label = "core")

    val spin by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
        label = "spin",
    )
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1700, easing = LinearEasing), RepeatMode.Restart),
        label = "pulse",
    )

    Canvas(Modifier.size(60.dp)) {
        val radius = size.minDimension / 2
        when {
            connecting -> {
                // 三段弧旋转：明确的“正在做事”
                val stroke = 5.dp.toPx()
                val color = if (running) scheme.onPrimary else scheme.primary
                rotate(spin) {
                    repeat(3) { i ->
                        drawArc(
                            color = color,
                            startAngle = i * 120f,
                            sweepAngle = 66f,
                            useCenter = false,
                            topLeft = Offset(stroke / 2, stroke / 2),
                            size = Size(size.width - stroke, size.height - stroke),
                            style = Stroke(width = stroke, cap = StrokeCap.Round),
                        )
                    }
                }
            }

            running -> {
                // 实心点 + 向外扩散的波纹：持续“活着”
                drawCircle(
                    color = scheme.onPrimary.copy(alpha = 0.22f * (1f - pulse)),
                    radius = radius * (0.42f + pulse * 0.58f),
                )
                drawCircle(color = scheme.onPrimary, radius = radius * 0.38f)
            }

            else -> {
                // 静止：空心圆 + 中心小点
                val stroke = 4.dp.toPx()
                drawCircle(
                    color = scheme.onSurfaceVariant.copy(alpha = 0.45f),
                    radius = radius * 0.55f,
                    style = Stroke(width = stroke),
                )
                drawCircle(
                    color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                    radius = radius * 0.15f,
                )
            }
        }
    }
}
