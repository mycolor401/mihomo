package dev.jishu.mihomo.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.jishu.mihomo.data.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class AppEntry(
    val label: String,
    val pkg: String,
    val icon: ImageBitmap?,
)

/**
 * 按应用分流。
 *
 * 名单只由这里选择，保存后立刻重启隧道生效 —— 内核侧 buildConfig 会用它
 * 覆写 tun.include-package / exclude-package（见 mobile/mobile.go）。
 */
@Composable
fun AppsScreen(vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current

    var mode by remember { mutableStateOf(vm.splitMode) }
    val initial = remember {
        vm.splitPackages.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }
    val selected = remember {
        mutableStateMapOf<String, Boolean>().apply { initial.forEach { put(it, true) } }
    }
    var query by remember { mutableStateOf("") }

    val apps by produceState<List<AppEntry>>(initialValue = emptyList()) {
        value = withContext(Dispatchers.IO) { loadApps(context) }
    }

    val filtered = remember(apps, query) {
        if (query.isBlank()) {
            apps
        } else {
            apps.filter { it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true) }
        }
    }
    val selectedCount = selected.count { it.value }

    Column(Modifier.fillMaxSize().background(BgDark)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回", tint = TextPrimary)
            }
            Column(Modifier.weight(1f)) {
                Text("按应用分流", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "已选 $selectedCount 个 · 共 ${apps.size} 个应用",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
            }
            TextButton(onClick = {
                vm.applySplit(mode, selected.filterValues { it }.keys)
                onBack()
            }) {
                Text("保存", color = Brand, fontWeight = FontWeight.SemiBold)
            }
        }

        SectionCard(Modifier.padding(horizontal = 16.dp)) {
            Text("分流模式", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            Spacer(Modifier.height(4.dp))
            listOf(
                "off" to "全量代理（不分流）",
                "include" to "只代理选中的应用",
                "exclude" to "排除选中的应用",
            ).forEach { (value, label) ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { mode = value }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = mode == value,
                        onClick = { mode = value },
                        colors = RadioButtonDefaults.colors(selectedColor = Brand),
                    )
                    Text(label, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("搜索应用", style = MaterialTheme.typography.labelSmall) },
                singleLine = true,
            )
            TextButton(onClick = { filtered.forEach { selected[it.pkg] = true } }) {
                Text("全选", color = Brand)
            }
            TextButton(onClick = { selected.clear() }) {
                Text("清空", color = TextSecondary)
            }
        }

        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            items(filtered, key = { it.pkg }) { app ->
                val checked = selected[app.pkg] == true
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { selected[app.pkg] = !checked }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (app.icon != null) {
                        Image(
                            bitmap = app.icon,
                            contentDescription = null,
                            modifier = Modifier.size(36.dp),
                        )
                    } else {
                        Spacer(Modifier.size(36.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(app.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        Text(
                            app.pkg,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                        )
                    }
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { selected[app.pkg] = it },
                        colors = CheckboxDefaults.colors(checkedColor = Brand, uncheckedColor = TextSecondary),
                    )
                }
            }
        }
    }
}

/** 只取有启动入口的应用，避免把系统服务包全列出来。 */
private fun loadApps(context: Context): List<AppEntry> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    @Suppress("DEPRECATION")
    val infos = pm.queryIntentActivities(intent, 0)
        .mapNotNull { it.activityInfo?.applicationInfo }
        .distinctBy { it.packageName }
        .filter { it.packageName != context.packageName }

    return infos.map { info ->
        AppEntry(
            label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName),
            pkg = info.packageName,
            icon = runCatching { pm.getApplicationIcon(info).toBitmap(72, 72).asImageBitmap() }.getOrNull(),
        )
    }.sortedBy { it.label.lowercase() }
}
