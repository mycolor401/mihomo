package dev.jishu.mihomo.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
 * 和配置页用同一套玻璃语言：组标题 → 一张圆角卡 → 组内细分割线 → 组尾说明。
 * 三处改造：
 *  1. 分流模式从「一列 RadioButton」改成三张整行可选卡：每行左边是勾选环、
 *     中间是模式名 + 一句白话解释，点整行就选中（不用精确点那个小圆点）；
 *  2. 搜索和全选/清空合成一行：搜索框右端内嵌清空按钮，全选/清空缩成小胶囊；
 *  3. 应用行左端图标 + 名称/包名，右侧勾选环；行与行之间用同款细分割线，
 *     而不是每条行自己画一个圆角矩形（那样滚动时会出现一格格「斑马纹」）。
 *
 * 两个必须处理的细节：接管系统返回键（否则按返回直接退出 App）、
 * 自己加 statusBarsPadding（整屏覆盖时内容会顶到状态栏上）。
 */
@Composable
fun AppsScreen(vm: AppViewModel, onBack: () -> Unit) {
    // 系统返回键逐级返回：先回配置页，再退 App
    BackHandler(enabled = true) { onBack() }

    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme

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
    val listState = rememberLazyListState()

    Column(
        Modifier
            .fillMaxSize()
            .background(scheme.background)
            .statusBarsPadding(),
    ) {
        // 顶栏：返回 + 标题 + 保存。保存做成实心胶囊，是这一页唯一的主操作
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.ArrowBack,
                contentDescription = "返回",
                tint = scheme.onSurface,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onBack)
                    .padding(8.dp)
                    .size(22.dp),
            )
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "按应用分流",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "已选 $selectedCount 个 · 共 ${apps.size} 个应用",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            PillButton(
                text = "保存",
                onClick = {
                    vm.applySplit(mode, selected.filterValues { it }.keys)
                    onBack()
                },
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = PagePadding, end = PagePadding, bottom = 24.dp),
            // 不设统一行距：应用列表是逐行懒加载的「卡内行」，行与行必须紧贴才连成一张卡。
            // 组与组之间的留白由各个 item 自己在结尾补 Spacer，位置更可控。
        ) {
            /* ---------------- 分流模式 ---------------- */
            item(key = "mode") {
                Column(Modifier.fillMaxWidth()) {
                    GroupHeader("分流模式")
                    GlassCard(corner = GroupCorner) {
                        listOf(
                            Triple("off", "全量代理（不分流）", "所有应用的流量都走代理"),
                            Triple("include", "只代理选中的应用", "其余应用照常走本机网络，最常见的选择"),
                            Triple("exclude", "排除选中的应用", "选中的应用直连，其余全部走代理"),
                        ).forEachIndexed { index, (value, label, desc) ->
                            if (index > 0) SettingsDivider()
                            ModeRow(
                                title = label,
                                subtitle = desc,
                                checked = mode == value,
                                onClick = { mode = value },
                            )
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                }
            }

            /* ---------------- 应用列表 ---------------- */
            item(key = "search") {
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GroupHeader("应用")
                        Spacer(Modifier.weight(1f))
                        // 注意 onClick 必须写成命名参数：SmallPill 的最后一个参数是
                        // enabled(Boolean)，写尾随 lambda 会绑到 enabled 上，编译直接报错
                        SmallPill(
                            text = "全选",
                            onClick = { filtered.forEach { selected[it.pkg] = true } },
                        )
                        Spacer(Modifier.width(6.dp))
                        SmallPill(text = "清空", onClick = { selected.clear() })
                        Spacer(Modifier.width(4.dp))
                    }
                    // 组标题上面那行已经占了一行，这里的搜索框直接贴上去，不再单独再加一个标题
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text("搜索应用名或包名", style = MaterialTheme.typography.bodySmall)
                        },
                        singleLine = true,
                        leadingIcon = {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = null,
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "清空搜索",
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable { query = "" }
                                        .padding(4.dp)
                                        .size(16.dp),
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = scheme.primary.copy(alpha = 0.7f),
                            unfocusedBorderColor = scheme.outlineVariant,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                        ),
                    )
                    // 去掉 LazyColumn 的统一行距后，搜索框和列表之间要自己留出空隙
                    Spacer(Modifier.height(12.dp))
                }
            }

            if (filtered.isEmpty()) {
                item(key = "empty") {
                    GlassCard(corner = GroupCorner, contentPadding = PaddingValues(16.dp)) {
                        Text(
                            if (query.isBlank()) "没有可分流的应用" else "没有匹配「$query」的应用",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (query.isBlank()) "这台设备上没找到带启动入口的应用"
                            else "换个关键词试试，也可以直接搜包名",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                // 逐行懒加载（itemsIndexed），不是把整张卡塞进一个 item：
                // 应用动辄几百个，整卡一次组合会同时触发几百个图标解码，首帧直接白屏。
                // 视觉上仍是一整张卡——每行铺同一块纯色底，首行圆上角、末行圆下角，
                // 行尾画细分割线。用纯色而不是渐变，避免每行各自重置渐变出现横向条纹。
                itemsIndexed(filtered, key = { _, app -> app.pkg }) { index, app ->
                    ListRowFrame(index = index, count = filtered.size) {
                        AppRow(
                            app = app,
                            checked = selected[app.pkg] == true,
                            onToggle = { selected[app.pkg] = selected[app.pkg] != true },
                        )
                    }
                }

                item(key = "apps_footer") {
                    Column(Modifier.fillMaxWidth()) {
                        GroupFooter("点整行即可勾选/取消。勾选「只代理选中的应用」时，未选中的应用完全不受 VPN 影响")
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

/**
 * 分流模式的一行：左侧勾选环 + 中间标题/解释，整行可点。
 *
 * 用勾选环而不是 RadioButton：Material 的 RadioButton 自带 48dp 触摸区，
 * 放在行里会把行撑高，且未选中时那圈灰线在玻璃底上很脏。
 */
@Composable
private fun ModeRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 勾选环：选中时实心主色 + 白色对勾，未选中时只是一圈淡描边
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (checked) scheme.primary else Color.Transparent)
                .border(
                    width = if (checked) 0.dp else 1.5.dp,
                    color = if (checked) Color.Transparent else scheme.outline,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "已选中",
                    tint = scheme.onPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                color = if (checked) scheme.primary else scheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

/** 应用行：图标 + 名称/包名 + 右侧勾选环。 */
@Composable
private fun AppRow(app: AppEntry, checked: Boolean, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app.pkg, Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                app.label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(1.dp))
            Text(
                app.pkg,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        // 和 ModeRow 同款勾选环，两处视觉语言一致
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (checked) scheme.primary else Color.Transparent)
                .border(
                    width = if (checked) 0.dp else 1.5.dp,
                    color = if (checked) Color.Transparent else scheme.outline.copy(alpha = 0.7f),
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "已选中",
                    tint = scheme.onPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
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
        // 解码失败时占位，避免整行因为图标缺失而左右跳动
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(9.dp)))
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
