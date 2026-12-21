package dev.jishu.mihomo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.mihomo.data.LogLine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TIME_FORMAT = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

/**
 * 运行日志面板。
 *
 * 日志是「排查时才打开」的二级面板，所以这里只做两件事：
 *  1. 顶部一句说明当前有多少条、来自哪里，右侧「清空」；
 *  2. 正文按「时间 → 级别 → 内容」三列对齐，级别用着色小胶囊，
 *     扫读时先靠颜色定位级别，再读内容。
 *
 * 日志正文区做成一块深色等宽文本面板（而不是直接把文字铺在页面背景上）：
 * 等宽字体在半透明背景上对比度不够，深浅两套主题下都会发灰；
 * 给它自己一块更实的底，可读性立刻回来。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsSheet(logs: List<LogLine>, onDismiss: () -> Unit, onClear: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scheme = MaterialTheme.colorScheme

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "运行日志",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "${logs.size} 条 · 来自核心 /logs 流",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (logs.isNotEmpty()) {
                SmallPill("清空", primary = false, onClick = onClear)
            }
        }

        // 日志面板：比页面卡片更实的底 + 更小的圆角，读起来像一块终端而不是玻璃卡
        Box(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.7f)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(scheme.surfaceVariant.copy(alpha = 0.55f)),
        ) {
            if (logs.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "还没有日志",
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "核心启动后会往这里推日志；连上 VPN 再复现一次问题就能看到",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant.copy(alpha = 0.8f),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxHeight().fillMaxWidth().padding(horizontal = 12.dp),
                    // 不加 reverseLayout：AppViewModel 那边是「新日志插在表头」
                    // （_logs.update { listOf(line) + list }），所以 logs 本身就已经是
                    // 新 → 旧。再开 reverseLayout 会把它翻回旧 → 新，打开面板看到的
                    // 反而是最早那几条，还得滚到底才看得到刚发生的事。
                ) {
                    items(logs) { line ->
                        LogRow(line)
                    }
                    item { Spacer(Modifier.height(6.dp)) }
                }
            }
        }
    }
}

/** 一行日志：时间 / 级别胶囊 / 内容，三列固定对齐。 */
@Composable
private fun LogRow(line: LogLine) {
    val scheme = MaterialTheme.colorScheme
    val lvColor = levelColor(line.level)

    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = TIME_FORMAT.format(Date(line.time)),
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            lineHeight = 15.sp,
            color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
        Spacer(Modifier.width(7.dp))
        // 级别做成固定宽度的小胶囊：宽度一致才能让三列对齐，颜色负责区分
        Box(
            Modifier
                .padding(top = 1.dp)
                .width(40.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(lvColor.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = line.level.take(4).uppercase(),
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = lvColor,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = line.message,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = scheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}
