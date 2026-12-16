package dev.jishu.mihomo.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jishu.mihomo.data.ProxyGroup
import dev.jishu.mihomo.data.ProxyItem
import dev.jishu.mihomo.data.UiState

/**
 * 代理页：两列卡片网格。
 *
 * 布局约定：
 *  - 每个策略组一张卡头，占满整行；展开后组内节点以两列网格平铺，
 *    一屏能看到两倍节点，扫延迟榜比长列表快得多；
 *  - 卡片整块点 = 切换节点；右下角延迟胶囊单独点 = 只测这一个节点，
 *    两个点击区互不干扰（内层 clickable 会先消费事件）；
 *  - 延迟永远显示在固定位置，未测时显示「测速」，点它就是手动测一次。
 */
@Composable
fun ProxiesScreen(
    state: UiState,
    onSelect: (String, String) -> Unit,
    onTestAll: () -> Unit,
    onTestNode: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    // 首个策略组默认展开：一进来就能看见节点，不用先点一下才知道里面有什么。
    // 只在首次有分组时铺一次默认值，之后用户的展开/收起状态以他自己点的为准
    // （用 remember 而不是 rememberSaveable：这是「初始值」，转屏后不必重放）。
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    remember(state.groups.firstOrNull()?.name) {
        state.groups.firstOrNull()?.name?.let { first ->
            if (!expanded.containsKey(first)) expanded[first] = true
        }
    }
    val scheme = MaterialTheme.colorScheme
    // 搜索词用 rememberSaveable：转屏 / 切 tab 回来不该把用户输入清掉
    var query by rememberSaveable { mutableStateOf("") }
    // 搜索框平时收成一个图标，点开才展开输入条 —— 常驻一个大输入框太占地方
    var searching by rememberSaveable { mutableStateOf(false) }
    // 点放大镜后要立刻拉起键盘：靠 FocusRequester 在输入框进组合时抢焦点，
    // 「是否还需要自动聚焦」用一次性标记控制，避免滚出去再滚回来又弹一次键盘
    val focusRequester = remember { FocusRequester() }
    var needFocus by remember { mutableStateOf(false) }
    val keyword = query.trim()

    val expandSnapshot = expanded.toMap()
    val rows = remember(state.groups, expandSnapshot, keyword) {
        buildList {
            if (keyword.isNotEmpty()) {
                // 搜索中：跨组平铺，不再按展开状态分层 ——
                // 用户找的是「某个名字的节点」，不该先去猜它在哪个组里。
                // 同一个节点可能出现在多个组（自动选择 / 顺畅网络 / GLOBAL），
                // 按 节点名+组名 去重，避免同一张卡出现好几遍。
                val seen = HashSet<String>()
                state.groups.forEach { group ->
                    group.items
                        .filter { it.name.contains(keyword, ignoreCase = true) }
                        .forEach { item ->
                            if (seen.add(item.name)) add(TabRow.Match(group, item))
                        }
                }
            } else {
                state.groups.forEach { group ->
                    add(TabRow.Group(group))
                    if (expandSnapshot[group.name] == true) {
                        group.items.forEach { add(TabRow.Node(group, it)) }
                    }
                }
            }
        }
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
            PageHeader(
                title = "代理",
                // 副标题带上当前订阅（机场）名：装了多个订阅时，
                // 光看「N 个策略组」分不清现在用的是哪个机场的节点
                subtitle = when {
                    !state.coreUp -> "内核未运行"
                    else -> buildString {
                        if (state.profileName.isNotBlank()) {
                            append(state.profileName).append(" · ")
                        }
                        append("${state.groups.size} 个策略组")
                        append(if (state.running) " · 已接管流量" else " · 未连接")
                    }
                },
                modifier = Modifier.padding(vertical = 4.dp),
            ) {
                if (state.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = scheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                // 搜索收成一个图标。点它一步到位：展开输入条 + 自动聚焦并弹出键盘，
                // 不用再让用户多点一次输入框
                IconButton(
                    onClick = {
                        if (searching) {
                            searching = false
                            query = ""
                        } else {
                            searching = true
                            needFocus = true
                        }
                    },
                ) {
                    Icon(
                        if (searching) Icons.Default.Close else Icons.Default.Search,
                        contentDescription = if (searching) "关闭搜索" else "搜索节点",
                        tint = if (searching) scheme.primary else scheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
                TestPill(
                    text = if (state.busy) "测速中" else "全部测速",
                    enabled = state.coreUp && !state.busy,
                    emphasized = true,
                    onClick = onTestAll,
                )
            }
        }

        // 搜索条：平时收成标题右侧那个放大镜，点开才展开这一行。
        // 输入时下方直接跨组平铺匹配到的节点（见 rows 的 keyword 分支）。
        if (searching) {
            item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
                // 输入框一进组合就抢焦点并拉起键盘 —— 点放大镜那一下就要能打字，
                // 不该让用户再点一次输入框。needFocus 用完即清，避免滚回来又弹键盘
                val keyboard = LocalSoftwareKeyboardController.current
                LaunchedEffect(needFocus) {
                    if (needFocus) {
                        needFocus = false
                        runCatching { focusRequester.requestFocus() }
                        runCatching { keyboard?.show() }
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    placeholder = {
                        Text(
                            "搜索节点",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    },
                    singleLine = true,
                    trailingIcon = {
                        // 有内容才给清空按钮，空的时候不占视觉
                        if (query.isNotEmpty()) {
                            Text(
                                "清空",
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { query = "" }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    },
                )
            }
        }

        // 搜索无结果时给个明确反馈，否则只剩「空白的列表」像是界面卡住了
        if (keyword.isNotEmpty() && rows.isEmpty()) {
            item(key = "search-empty", span = { GridItemSpan(maxLineSpan) }) {
                SectionCard {
                    Text(
                        "没有匹配「$keyword」的节点",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "换个关键词试试；节点名里通常带地区或倍率（如 香港、0.1倍率）",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (state.groups.isEmpty()) {
            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                SectionCard {
                    Text(
                        if (state.coreUp) "这份配置没有策略组" else "内核还在启动",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (state.coreUp) "点下面刷新，或到配置页重新应用订阅"
                        else "稍等几秒；一直这样就去配置页重新应用一次订阅",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    TestPill(text = "立即刷新", enabled = true, emphasized = true, onClick = onRefresh)
                }
            }
        }

        items(
            items = rows,
            key = { row ->
                when (row) {
                    is TabRow.Group -> "g:${row.group.name}"
                    is TabRow.Node -> "n:${row.group.name}:${row.item.name}"
                    is TabRow.Match -> "m:${row.group.name}:${row.item.name}"
                }
            },
            // 组头占满整行，节点各占一格 —— 否则组头会被挤进半行
            span = { row ->
                when (row) {
                    is TabRow.Group -> GridItemSpan(maxLineSpan)
                    else -> GridItemSpan(1)
                }
            },
        ) { row ->
            when (row) {
                is TabRow.Group -> GroupCard(
                    group = row.group,
                    expanded = expanded[row.group.name] == true,
                    // GLOBAL 组只在全局模式下真的决定走向；规则模式下点它换节点没有任何效果，
                    // 但四个组都显示同一个当前节点，用户会以为选了就有用。
                    inactiveHint = state.mode != "global" && row.group.name == "GLOBAL",
                    onToggle = { expanded[row.group.name] = expanded[row.group.name] != true },
                )

                is TabRow.Node -> NodeCard(
                    item = row.item,
                    selected = row.item.name == row.group.now,
                    onClick = { onSelect(row.group.name, row.item.name) },
                    onPing = { onTestNode(row.item.name) },
                    testing = row.item.name in state.testingNodes,
                )

                // 搜索结果：卡片下多挂一行组名，告诉用户「点它会改哪个组的选择」
                is TabRow.Match -> NodeCard(
                    item = row.item,
                    selected = row.item.name == row.group.now,
                    onClick = { onSelect(row.group.name, row.item.name) },
                    onPing = { onTestNode(row.item.name) },
                    testing = row.item.name in state.testingNodes,
                    groupLabel = row.group.name,
                )
            }
        }
    }
}

private sealed interface TabRow {
    data class Group(val group: ProxyGroup) : TabRow
    data class Node(val group: ProxyGroup, val item: ProxyItem) : TabRow

    /** 搜索结果里的节点：平铺展示，不挂在任何展开的分组下。 */
    data class Match(val group: ProxyGroup, val item: ProxyItem) : TabRow
}

/**
 * 统一的「测速 / 操作」胶囊。
 *
 * 全页只用这一个组件，避免分组头是文字按钮、节点行是灰底胶囊这种不一致。
 */
@Composable
private fun TestPill(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    emphasized: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        !enabled -> scheme.surfaceVariant.copy(alpha = 0.5f)
        emphasized -> scheme.primary.copy(alpha = 0.12f)
        else -> scheme.surfaceVariant
    }
    val fg = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
        emphasized -> scheme.primary
        else -> scheme.onSurfaceVariant
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}

/** 策略组卡头：占满一整行，点开/收起组内节点。 */
@Composable
private fun GroupCard(
    group: ProxyGroup,
    expanded: Boolean,
    inactiveHint: Boolean,
    onToggle: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val arrow by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(200),
        label = "arrow",
    )

    SectionCard(modifier = Modifier.clickable(onClick = onToggle)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(
                    group.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        group.now.ifBlank { "未选择" },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (group.now.isBlank()) scheme.onSurfaceVariant else scheme.primary,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        "  ·  ${group.items.size} 个",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if (inactiveHint) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "仅全局模式生效，规则模式下选它无效",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                        maxLines = 1,
                    )
                }
            }

            // 组级测速按钮去掉了：四个组的「测速」长得一模一样，
            // 顶上已有「全部测速」，重复入口只让页面变吵。
            Spacer(Modifier.width(8.dp))
            Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "收起" else "展开",
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp).rotate(arrow),
            )
        }
    }
}

/**
 * 节点卡：两列网格里的一格。
 *
 * 信息层级从上到下：名称 → 类型 → 延迟。
 * 延迟放在固定高度的底部行，并保证未测时也占位，
 * 这样同屏卡片高度一致，不会因为某个节点没测过而参差不齐。
 */
@Composable
private fun NodeCard(
    item: ProxyItem,
    selected: Boolean,
    onClick: () -> Unit,
    onPing: () -> Unit,
    /** 这个节点正在测速：延迟胶囊会显示转圈/呼吸的进行中动效 */
    testing: Boolean = false,
    /** 搜索结果里用它标出这张卡属于哪个策略组（点它会改那个组的选择）。 */
    groupLabel: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        targetValue = if (selected) scheme.primaryContainer.copy(alpha = 0.55f) else GlassSurface,
        animationSpec = tween(150),
        label = "bg",
    )
    val borderColor = if (selected) scheme.primary.copy(alpha = 0.5f) else GlassBorder

    Column(
        modifier = Modifier
            .fillMaxWidth()
            // 固定高度让两列卡片底线对齐（图片里就是一排排齐的）。
            // 注意不能用 heightIn + Column 内 weight：LazyGrid 的 item 高度约束是无界的，
            // weight 会分不到空间，卡片会塌成只有标题。
            .height(100.dp)
            .clip(RoundedCornerShape(CardCorner))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(CardCorner))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        // 名称在上、类型与延迟贴底，靠 SpaceBetween 拉开，不需要权重
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth()) {
            Text(
                item.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) scheme.primary else scheme.onSurface,
                // 机场节点名常带完了旗标和一长串倍率，两行足够且不至于把卡片撑变形
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // 勾位常驻，避免选中时名称被挤窄换行
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                if (selected) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = "已选中",
                        tint = scheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            Text(
                // 搜索结果里把类型换成所在组名：用户要知道「点这张卡会改哪个组的选择」
                groupLabel ?: item.type.ifBlank { "节点" },
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // 延迟胶囊本身就是「单节点测速」按钮：点数字测这一个节点
            DelayPill(item = item, testing = testing, onPing = onPing)
        }
    }
}

/**
 * 延迟胶囊：既是延迟显示，也是「单节点测速」按钮。
 *
 * 测速进行中有两段动效，让「点下去真的在测」这件事看得见：
 *  - 胶囊底色呼吸（透明度来回脉动）；
 *  - 胶囊本身轻轻放大一下再回来。
 * 不用无限旋转的转圈图标 —— 一张卡那么小，转圈会把延迟数字挤得读不出来。
 */
@Composable
private fun DelayPill(item: ProxyItem, testing: Boolean, onPing: () -> Unit) {
    val dColor = delayColor(item.delay, item.alive)

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    // 脉动：testing 时才建无限动画，否则白白占一个动画帧回调
    val pulse = if (testing) {
        val t = rememberInfiniteTransition(label = "delayPulse")
        t.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(620, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "delayPulseAlpha",
        ).value
    } else {
        0f
    }

    val alpha = when {
        testing -> 0.10f + 0.18f * pulse
        else -> 0.12f
    }

    // 测速中轻轻放大、按下时略微缩小，两者取小值避免叠在一起抖动
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.94f
            testing -> 1.06f
            else -> 1f
        },
        animationSpec = tween(if (testing) 260 else 120),
        label = "delayPillScale",
    )

    Box(
        modifier = Modifier
            .scale(scale)
            .clip(RoundedCornerShape(8.dp))
            .background(dColor.copy(alpha = alpha))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onPing,
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            if (testing) "测速中" else delayText(item),
            style = MaterialTheme.typography.labelMedium,
            color = dColor,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

private fun delayText(item: ProxyItem): String = when {
    !item.alive -> "超时"
    item.delay <= 0 -> "测速"
    else -> "${item.delay}ms"
}
