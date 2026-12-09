package dev.jishu.mihomo.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.statusBarsPadding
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

/** 只带文本信息；图标在行内异步加载，避免一次性解码几百个 Drawable 卡首帧。 */
private data class AppEntry(val label: String, val pkg: String)

/**
 * 按应用分流 —— 盖在主体之上的整屏页。
 *
 * 两个必须处理的细节：
 *  1. 接管系统返回键，否则按返回会直接退出 App 而不是回到配置页；
 *  2. 自己加 statusBarsPadding，整屏覆盖时内容会顶到状态栏上。
 */
@Composable
fun AppsScreen(vm: AppViewModel, onBack: () -> Unit) {
    // 系统返回键逐级返回：先回配置页，再退 App
    BackHandler(enabled = true) { onBack() }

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

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.Default.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Column(Modifier.weight(1f)) {
                Text("按应用分流", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "已选 $selectedCount 个 · 共 ${apps.size} 个应用",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = {
                vm.applySplit(mode, selected.filterValues { it }.keys)
                onBack()
            }) {
                Text("保存", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            }
        }

        SectionCard(Modifier.padding(horizontal = 16.dp)) {
            Text(
                "分流模式",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
                        colors = RadioButtonDefaults.colors(selectedColor = MaterialTheme.colorScheme.primary),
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
                Text("全选", color = MaterialTheme.colorScheme.primary)
            }
            TextButton(onClick = { selected.clear() }) {
                Text("清空", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            items(filtered, key = { it.pkg }) { app ->
                AppRow(
                    app = app,
                    checked = selected[app.pkg] == true,
                    onToggle = { selected[app.pkg] = selected[app.pkg] != true },
                )
            }
        }
    }
}

@Composable
private fun AppRow(app: AppEntry, checked: Boolean, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app.pkg, Modifier.size(36.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            Text(
                app.pkg,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() },
            colors = CheckboxDefaults.colors(
                checkedColor = scheme.primary,
                uncheckedColor = scheme.onSurfaceVariant,
            ),
        )
    }
}

/** 图标按行懒加载：只有真正滚到可见的行才会去解码 Drawable。 */
@Composable
private fun AppIcon(pkg: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = pkg) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.packageManager.getApplicationIcon(pkg).toBitmap(72, 72).asImageBitmap()
            }.getOrNull()
        }
    }

    val bmp = bitmap
    if (bmp != null) {
        Image(bitmap = bmp, contentDescription = null, modifier = modifier)
    } else {
        Spacer(modifier)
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
        )
    }.sortedBy { it.label.lowercase() }
}