package dev.jishu.mihomo.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.mihomo.data.LogLine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TIME_FORMAT = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsSheet(logs: List<LogLine>, onDismiss: () -> Unit, onClear: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceDark,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("运行日志", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "${logs.size} 条 · 来自核心 /logs 流",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
            }
            TextButton(onClick = onClear) { Text("清空", color = Brand) }
        }

        LazyColumn(
            modifier = Modifier.fillMaxHeight(0.7f).fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            items(logs) { line ->
                Text(
                    text = "${TIME_FORMAT.format(Date(line.time))}  ${line.level.take(4).padEnd(4)}  ${line.message}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = levelColor(line.level),
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
            item { Spacer(Modifier.fillMaxWidth().padding(bottom = 24.dp)) }
        }
    }
}

private fun levelColor(level: String): Color = when (level.lowercase()) {
    "error", "err" -> Bad
    "warning", "warn" -> Warn
    "debug" -> Color(0xFF7FB3FF)
    "verbose", "trace" -> TextSecondary
    else -> TextPrimary
}
