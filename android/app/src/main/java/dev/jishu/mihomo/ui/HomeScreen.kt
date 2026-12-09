package dev.jishu.mihomo.ui

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import dev.jishu.mihomo.data.formatBytes

/**
 * 概览页。
 *
 * 布局原则：一屏之内把「现在什么状态 / 还能做什么」说清楚，不做视觉轰炸。
 * 顶部一张状态卡（可点即开关），下面三张信息卡：流量、节点、模式。
 */
@Composable
fun HomeScreen(
    state: UiState,
    onToggle: () -> Unit,
    onMode: (String) -> Unit,
    onShowLogs: () -> Unit,
    onOpenProxies: () -> Unit,
    onDismissHint: () -> Unit = {},
    onRetryBoot: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = PagePadding,
            end = PagePadding,
            top = 8.dp,
            bottom = 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            PageHeader(
                title = "穿云",
                subtitle = state.coreVersion.ifBlank { "内核未加载" },
                modifier = Modifier.padding(vertical = 4.dp),
            ) {
                IconButton(onClick = onShowLogs) {
                    Icon(Icons.Default.List, contentDescription = "日志", tint = scheme.onSurfaceVariant)
                }
            }
        }

        item(key = "status") {
            StatusCard(
                running = state.running,
                connecting = state.connecting,
                coreUp = state.coreUp,
                error = state.lastError ?: state.coreError,
                mode = state.mode,
                splitMode = state.splitMode,
                splitPackages = state.splitPackages,
                onToggle = onToggle,
                onRetry = onRetryBoot,
            )
        }

        // 导入/切换订阅后的即时反馈：让用户知道到底解析出多少节点
        state.importHint?.let { hint ->
            item(key = "hint") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(scheme.secondaryContainer.copy(alpha = 0.55f))
                        .clickable { onDismissHint() }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "知道了",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSecondaryContainer.copy(alpha = 0.7f),
                    )
                }
            }
        }

        item(key = "traffic") {
            SectionCard {
                CardLabel("流量")
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth()) {
                    StatCell("上传", formatBytes(state.traffic.up), Modifier.weight(1f), scheme.primary)
                    StatCell("下载", formatBytes(state.traffic.down), Modifier.weight(1f), scheme.secondary)
                    StatCell("连接", state.traffic.connections.toString(), Modifier.weight(1f))
                }
            }
        }

        item(key = "node") {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        CardLabel("当前节点")
                        Spacer(Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Dot(if (state.running) Good else scheme.onSurfaceVariant)
                            RowSpacer(8)
                            Text(
                                state.currentProxy.ifBlank { if (state.running) "未选择" else "未连接" },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                    Text(
                        "切换",
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onOpenProxies() }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }

        item(key = "mode") {
            SectionCard {
                CardLabel("模式")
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
        }
    }
}

/**
 * 状态卡：整块可点，左边一个小状态环，右边是状态文字 + 操作提示。
 *
 * 环的三种形态（都自绘，不用图标资源）：
 *  - 未连接：灰色轨道 + 空心圆
 *  - 连接中：一段弧持续旋转
 *  - 已连接：完整环 + 呼吸光晕
 */
@Composable
private fun StatusCard(
    running: Boolean,
    connecting: Boolean,
    coreUp: Boolean,
    error: String?,
    mode: String,
    splitMode: String,
    splitPackages: String,
    onToggle: () -> Unit,
    onRetry: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme

    val container by animateColorAsState(
        targetValue = when {
            error != null -> scheme.errorContainer.copy(alpha = 0.55f)
            running -> scheme.primaryContainer.copy(alpha = 0.55f)
            else -> scheme.surface
        },
        animationSpec = tween(400),
        label = "container",
    )

    SectionCard(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(container)
            .clickable { onToggle() },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusRing(running = running, connecting = connecting, hasError = error != null)
            Spacer(Modifier.size(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        error != null && !coreUp -> "内核没起来"
                        error != null -> "连接失败"
                        connecting && !running -> "正在建立隧道…"
                        connecting -> "正在断开…"
                        running -> "已接管流量"
                        coreUp -> "就绪，未接管流量"
                        else -> "内核启动中…"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (error != null) scheme.onErrorContainer else scheme.onSurface,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    when {
                        error != null -> error
                        running -> splitHint(mode, splitMode, splitPackages) ?: "点一下断开"
                        connecting -> "请稍候"
                        else -> "点一下开始代理"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error != null) scheme.onErrorContainer else scheme.onSurfaceVariant,
                    maxLines = 3,
                )

                // 内核起不来时给一个明确的重试入口，而不是让用户干等
                if (error != null && !coreUp && !connecting) {
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = onRetry,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text(
                            "重试启动内核",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onErrorContainer,
                        )
                    }
                }
            }
        }
    }
}

/** 84dp 的状态环，比原来 236dp 的电源球克制得多。 */
@Composable
private fun StatusRing(running: Boolean, connecting: Boolean, hasError: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val active = running || connecting

    val infinite = rememberInfiniteTransition(label = "ring")
    val spin by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (connecting) 900 else 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "spin",
    )
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart),
        label = "pulse",
    )
    val glow by animateFloatAsState(if (active) 1f else 0f, tween(350), label = "glow")

    val ringColor = when {
        hasError -> scheme.error
        running -> scheme.primary
        else -> scheme.outlineVariant
    }

    Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 6.dp.toPx()
            val r = size.minDimension / 2 - stroke

            // 轨道
            drawCircle(color = ringColor.copy(alpha = 0.22f), radius = r, style = Stroke(width = stroke))

            when {
                // 连接中：一段弧旋转
                connecting -> rotate(spin) {
                    drawArc(
                        color = ringColor,
                        startAngle = 0f,
                        sweepAngle = 90f,
                        useCenter = false,
                        topLeft = Offset(stroke / 2, stroke / 2),
                        size = Size(size.width - stroke, size.height - stroke),
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }

                // 已连接：完整渐变环 + 光晕
                running -> {
                    if (glow > 0.01f) {
                        drawCircle(
                            color = ringColor.copy(alpha = 0.16f * (1f - pulse)),
                            radius = r * (1f + pulse * 0.35f),
                        )
                    }
                    drawArc(
                        brush = Brush.sweepGradient(listOf(ringColor, scheme.secondary, ringColor)),
                        startAngle = -90f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(stroke / 2, stroke / 2),
                        size = Size(size.width - stroke, size.height - stroke),
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }
        }

        // 中心：已连接是实心点，否则是空心圈
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(
                    when {
                        hasError -> scheme.error.copy(alpha = 0.15f)
                        running -> scheme.primary.copy(alpha = 0.18f)
                        else -> scheme.surfaceVariant
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(if (running) 12.dp else 10.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            hasError -> scheme.error
                            running -> scheme.primary
                            else -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
                        },
                    ),
            )
        }
    }
}

@Suppress("unused")
private val Transparent = Color.Transparent
/**
 * 已连接状态下的副标题。
 *
 * 只在开了按应用分流时给出提示：否则用户连上后发现浏览器打不开，
 * 会以为又坏了 —— 这正是最容易误判的场景。
 * 返回 null 表示没有额外信息，调用方回落到「点一下断开」。
 */
private fun splitHint(mode: String, splitMode: String, splitPackages: String): String? {
    // 主标题已经是「已接管流量」，这里不再重复，只说补充信息。
    val count = splitPackages.split(',').count { it.isNotBlank() }
    return when {
        // 直连模式下所有流量都不走代理，这时候说「代理了 N 个应用」是骗人的
        mode == "direct" -> "直连模式 · 流量不走代理，谷歌 / TG 打不开"
        splitMode == "include" && count > 0 -> "仅代理 $count 个应用，其余直连"
        splitMode == "include" -> "尚未选择要代理的应用，去配置页设置"
        splitMode == "exclude" && count > 0 -> "已排除 $count 个应用，其余走代理"
        else -> null
    }
}
