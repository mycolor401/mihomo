package dev.jishu.mihomo.ui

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
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.UiState
import dev.jishu.mihomo.data.formatBytes
import dev.jishu.mihomo.data.formatDuration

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
    onDetectExitIp: () -> Unit = {},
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
                // 已运行时长放这里：它是「连接状态」的一部分，和状态环看同一眼就够，
                // 塞在流量卡里既不合语义、也让那张卡显得杂乱
                startedAt = state.startedAt,
                // 当前节点也并进这张卡：它回答的就是「现在流量从哪出去」，
                // 和「已接管流量 / 已运行多久」是同一组问题。单独一张卡只放一行
                // 节点名 + 切换，白占一整屏的一格
                nodeName = state.currentProxy,
                onOpenProxies = onOpenProxies,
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
                    // 累计值 + 实时速率：累计看总量，速率看当前是否在跑
                    StatCell(
                        "上传",
                        formatBytes(state.traffic.up),
                        Modifier.weight(1f),
                        scheme.primary,
                        sub = if (state.running) "${formatBytes(state.speedUp)}/s" else null,
                    )
                    StatCell(
                        "下载",
                        formatBytes(state.traffic.down),
                        Modifier.weight(1f),
                        scheme.secondary,
                        sub = if (state.running) "${formatBytes(state.speedDown)}/s" else null,
                    )
                    StatCell("连接", state.traffic.connections.toString(), Modifier.weight(1f))
                }

                // 出口 IP：用来确认流量到底有没有从节点出去。
                // 必须经内核代理端口请求，否则测到的只是本机宽带 IP。
                Spacer(Modifier.height(26.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    CardLabel("出口 IP")
                    Spacer(Modifier.weight(1f))
                    val ipText = when {
                        state.exitIpChecking -> "检测中…"
                        state.exitIp != null -> state.exitIp
                        else -> "点此检测"
                    }
                    Text(
                        ipText,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = when {
                            state.exitIpChecking -> scheme.onSurfaceVariant
                            state.exitIp == null -> scheme.primary
                            state.exitIp == "检测失败" -> scheme.error
                            else -> scheme.onSurfaceVariant
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !state.exitIpChecking) { onDetectExitIp() }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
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
    /** 隧道建立时刻（毫秒）。只在 running 且 > 0 时显示已运行时长 */
    startedAt: Long = 0L,
    /** 实际生效的出口节点名（不是中间那层策略组） */
    nodeName: String = "",
    onOpenProxies: () -> Unit = {},
    onToggle: () -> Unit,
    onRetry: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme

    // 自己走一个秒级时钟：已运行时长用 System.currentTimeMillis() 现算，
    // 但 Composable 只在重组时重算 —— 轮询在 state 无变化时短路，不会重组，
    // 于是时长会「卡住」。这里每秒推进一次 now，强制这一行重新计算。
    // 必须 remember：不 remember 的话每次重组都新建一个 State 对象，
    // 下面的计时光标写进的是被丢弃的旧对象，界面永远停在初始那一秒。
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running, startedAt) {
        while (running && startedAt > 0) {
            delay(1000L)
            now = System.currentTimeMillis()
        }
    }

    val container = when {
        error != null -> scheme.errorContainer.copy(alpha = 0.45f)
        running -> scheme.primaryContainer.copy(alpha = 0.42f)
        else -> GlassSurface
    }

    SectionCard(
        modifier = Modifier
            .clip(RoundedCornerShape(CardCorner))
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

                // 已运行时长：接在状态文案下面，和状态环看同一眼就够。
                // 只在真的接管流量后才有意义 —— startedAt 由 VpnService 在隧道
                // 建好的那一刻写入 prefs，不是 UI 自己起表。
                if (running && startedAt > 0) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "已运行 " + formatDuration(now - startedAt),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = scheme.primary,
                        maxLines = 1,
                    )
                }

                // 出口节点：和「已接管流量 / 已运行多久」是同一组问题 —— 现在流量从哪出去。
                // 之前它单独占一张卡（一行节点名 + 切换），和这张卡语义重复，还多占一格屏幕。
                // 这里用最轻的一行：小圆点 + 节点名 + 右侧「切换」，不抢状态标题的层级。
                if (nodeName.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Dot(if (running) Good else scheme.onSurfaceVariant, size = 6)
                        RowSpacer(6)
                        Text(
                            nodeName,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = if (error != null) scheme.onErrorContainer else scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        // 内层 clickable 会先消费事件，所以点「切换」只跳代理页，不会顺手把连接关掉
                        Text(
                            "切换",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (error != null) scheme.onErrorContainer else scheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onOpenProxies() }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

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

/** 84dp 的状态环，纯静态，不做任何动画。 */
@Composable
private fun StatusRing(running: Boolean, connecting: Boolean, hasError: Boolean) {
    val scheme = MaterialTheme.colorScheme

    val ringColor = when {
        hasError -> scheme.error
        running -> scheme.primary
        connecting -> scheme.secondary
        else -> scheme.outlineVariant
    }

    Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 6.dp.toPx()
            val r = size.minDimension / 2 - stroke

            // 轨道
            drawCircle(color = ringColor.copy(alpha = 0.22f), radius = r, style = Stroke(width = stroke))

            when {
                // 连接中：一段固定不动的 270° 弧，表示「还没转满」，不做旋转
                connecting -> drawArc(
                    color = ringColor,
                    startAngle = -90f,
                    sweepAngle = 270f,
                    useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )

                // 已连接：完整实心环
                running -> drawCircle(
                    color = ringColor,
                    radius = r,
                    style = Stroke(width = stroke),
                )
            }
        }

        // 中心：已连接 / 出错是实心点，其余是空心圈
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
