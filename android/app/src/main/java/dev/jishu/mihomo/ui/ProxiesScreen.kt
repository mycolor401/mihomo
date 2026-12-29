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
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.jishu.mihomo.data.ProfileMeta
import dev.jishu.mihomo.data.ProxyGroup
import dev.jishu.mihomo.data.ProxyItem
import dev.jishu.mihomo.data.UiState
import dev.jishu.mihomo.data.applyNodeOrder
import dev.jishu.mihomo.data.effectiveGroupName
import dev.jishu.mihomo.data.moveNodeOrder
import dev.jishu.mihomo.data.orderGroups

/**
 * 代理页：三列卡片网格。
 *
 * 布局约定：
 *  - 顶部一排横向小胶囊列出所有策略组（默认展开实际生效的那组），点哪个展开哪个；
 *    展开后组内节点以三列网格平铺，一屏能看到十几个节点，扫延迟榜比长列表快得多；
 *  - 卡片整块点 = 切换节点；右下角延迟胶囊单独点 = 只测这一个节点，
 *    两个点击区互不干扰（内层 clickable 会先消费事件）；
 *  - 延迟永远显示在固定位置，未测时显示「测速」，点它就是手动测一次。
 */
@Composable
fun ProxiesScreen(
    state: UiState,
    profiles: List<ProfileMeta>,
    activeProfileId: String?,
    onActivateProfile: (String) -> Unit,
    onSelect: (String, String) -> Unit,
    onTestAll: () -> Unit,
    onTestNode: (String) -> Unit,
    onReorder: (String, List<String>) -> Unit,
    onRefresh: () -> Unit,
) {
    // 分组顺序：实际生效的那组置顶，GLOBAL 沉到最后（规则模式下它不参与走向）
    val ordered = remember(state.groups, state.rules, state.mode) {
        orderGroups(state.groups, state.rules, state.mode)
    }
    val effectiveGroup = remember(state.groups, state.rules, state.mode) {
        effectiveGroupName(state.groups, state.rules, state.mode)
    }
    // 默认展开实际生效的那组（规则模式下 = MATCH 指向的组）。
    // picked 是用户手动点的结果，"" 表示全收起；null 时跟着生效组走 ——
    // 换订阅 / 切模式后生效组变了，默认展开也跟着变。
    // 换机场（activeProfileId 变化）也要清掉手动选中的组：不同机场组名常重名（如 PROXY、GLOBAL），
    // 沿用旧选择可能落到新机场里同名但不相干的组上
    var picked by remember(activeProfileId, state.groups.isNotEmpty()) { mutableStateOf<String?>(null) }
    // 换订阅后旧组名可能已不存在：不校验的话会拿一个不存在的组去筛节点，
    // 结果是「胶囊一个都没高亮 + 下面节点全空白」。空串是「全收起」，要保留。
    val groupNames = remember(ordered) { ordered.mapTo(HashSet()) { it.name } }
    val pickedValid = picked?.takeIf { it.isEmpty() || it in groupNames }
    val expandedGroup = pickedValid ?: effectiveGroup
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

    // 搜索中：跨组平铺；不搜索：只铺当前展开那一组的节点
    val rows = remember(ordered, expandedGroup, keyword, state.nodeOrder) {
        buildList {
            if (keyword.isNotEmpty()) {
                // 用户找的是「某个名字的节点」，不该先去猜它在哪个组里。
                // 同一个节点可能出现在多个组（自动选择 / 顺畅网络 / GLOBAL），
                // 按 节点名去重，避免同一张卡出现好几遍。
                val seen = HashSet<String>()
                ordered.forEach { group ->
                    applyNodeOrder(group.items, state.nodeOrder[group.name].orEmpty())
                        .filter { it.name.contains(keyword, ignoreCase = true) }
                        .forEach { item ->
                            if (seen.add(item.name)) add(TabRow.Match(group, item))
                        }
                }
            } else {
                val group = ordered.firstOrNull { it.name == expandedGroup } ?: return@buildList
                applyNodeOrder(group.items, state.nodeOrder[group.name].orEmpty())
                    .forEach { add(TabRow.Node(group, it)) }
            }
        }
    }

    // 拖拽排序状态：正在拖的节点名 + 相对卡片原位的位移（像素）。
    // 只在非搜索的节点网格里启用；各卡片位置放 snapshotStateMap，松手时做命中测试。
    var dragName by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    val itemBounds = remember { mutableStateMapOf<String, Rect>() }
    // 切组 / 切机场后旧坐标作废，避免命中到上一组的残留位置
    LaunchedEffect(expandedGroup, activeProfileId) {
        dragName = null
        dragOffset = Offset.Zero
        itemBounds.clear()
    }
    // 当前展开组按自定义顺序生效后的节点名顺序（松手时据此算新顺序）
    val displayedNames = remember(rows, keyword) {
        if (keyword.isEmpty()) rows.filterIsInstance<TabRow.Node>().map { it.item.name } else emptyList()
    }

    LazyVerticalGrid(
        // 三列：之前两列时一张卡 100dp 高、只放两行字，一屏只能看到 10 个节点，
        // 机场动辄几十个节点得滑好几屏。三列把单卡等比压到 ~86dp，一屏能看 15 个，
        // 卡片内部的分级（名称 → 类型 → 延迟）不变，只是整体缩了一号。
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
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

        // 机场切换：订阅多于一个时直接在代理页切换，不用再跑去配置页点「启用」
        if (profiles.size > 1 && keyword.isEmpty()) {
            item(key = "profiles", span = { GridItemSpan(maxLineSpan) }) {
                ProfileSwitcher(
                    profiles = profiles,
                    activeId = activeProfileId,
                    enabled = !state.busy,
                    onPick = onActivateProfile,
                )
            }
        }

        // 分组横条：只写组名的小胶囊，横着排一行（搜索时让位给结果）。
        // 点哪个展开哪个，再点一次收起；默认展开的是实际生效的那组。
        if (ordered.isNotEmpty() && keyword.isEmpty()) {
            item(key = "groups", span = { GridItemSpan(maxLineSpan) }) {
                GroupChips(
                    groups = ordered,
                    selected = expandedGroup,
                    onPick = { name -> picked = if (expandedGroup == name) "" else name },
                )
            }
        }

        items(
            items = rows,
            key = { row ->
                when (row) {
                    is TabRow.Node -> "n:${row.group.name}:${row.item.name}"
                    is TabRow.Match -> "m:${row.group.name}:${row.item.name}"
                }
            },
        ) { row ->
            // 展开/收起时节点块整体淡入淡出，位置变化也跟着动画走
            val rowKey = when (row) {
                is TabRow.Node -> "n:${row.group.name}:${row.item.name}"
                is TabRow.Match -> "m:${row.group.name}:${row.item.name}"
            }
            val nodeName = when (row) {
                is TabRow.Node -> row.item.name
                is TabRow.Match -> row.item.name
            }
            // 只有非搜索态的节点卡片可拖：搜索结果是跨组平铺的，拖动换位没有明确落点
            val canDrag = row is TabRow.Node && keyword.isEmpty()
            val dragging = canDrag && dragName == nodeName
            Box(
                Modifier
                    .animateItem()
                    // 拖起来的卡片压在其他卡片上面、跟手平移并轻微放大；
                    // 松手后 dragOffset 归零，卡片按新顺序落位
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer {
                        if (dragging) {
                            translationX = dragOffset.x
                            translationY = dragOffset.y
                            scaleX = 1.05f
                            scaleY = 1.05f
                        }
                    }
                    .then(
                        if (row is TabRow.Node && keyword.isEmpty()) {
                            val groupName = row.group.name
                            val dragItemName = row.item.name
                            Modifier
                                .onGloballyPositioned { coordinates ->
                                    // 用 localToRoot + size 算根坐标矩形（不依赖 boundsInRoot 扩展函数）
                                    val topLeft = coordinates.localToRoot(Offset.Zero)
                                    val w = coordinates.size.width.toFloat()
                                    val h = coordinates.size.height.toFloat()
                                    itemBounds[rowKey] = Rect(topLeft.x, topLeft.y, topLeft.x + w, topLeft.y + h)
                                }
                                .pointerInput(groupName, dragItemName, displayedNames) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            dragName = dragItemName
                                            dragOffset = Offset.Zero
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            dragOffset += dragAmount
                                        },
                                        onDragEnd = {
                                            val name = dragName
                                            val myBounds = itemBounds[rowKey]
                                            if (name != null && myBounds != null) {
                                                // 卡片中心跟手后的落点：落在哪张卡片范围内，就换到它的位置
                                                val cx = myBounds.center.x + dragOffset.x
                                                val cy = myBounds.center.y + dragOffset.y
                                                val prefix = "n:$groupName:"
                                                val target = displayedNames.firstOrNull { other ->
                                                    if (other == name) return@firstOrNull false
                                                    val r = itemBounds["$prefix$other"] ?: return@firstOrNull false
                                                    r.contains(Offset(cx, cy))
                                                }
                                                if (target != null) {
                                                    val from = displayedNames.indexOf(name)
                                                    val to = displayedNames.indexOf(target)
                                                    if (from >= 0 && to >= 0 && from != to) {
                                                        onReorder(groupName, moveNodeOrder(displayedNames, from, to))
                                                    }
                                                }
                                            }
                                            dragName = null
                                            dragOffset = Offset.Zero
                                        },
                                        onDragCancel = {
                                            dragName = null
                                            dragOffset = Offset.Zero
                                        },
                                    )
                                }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                when (row) {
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
}

private sealed interface TabRow {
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

/**
 * 策略组横条：一排只有组名的小胶囊，点哪个展开哪个。
 *
 * 之前的四张整宽卡片每张都写着「组名 / 当前节点 / N 个」，方向一致、内容相似，
 * 四条叠在一起就把节点区顶到屏幕下面去了。收成胶囊后一行放得下四五个组，
 * 组名本身才是选组的依据（当前节点在下面展开的节点列表里能看到）。
 */
@Composable
private fun GroupChips(
    groups: List<ProxyGroup>,
    selected: String,
    onPick: (String) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        rowItems(items = groups, key = { it.name }) { group ->
            GroupChip(
                name = group.name,
                selected = group.name == selected,
                onClick = { onPick(group.name) },
            )
        }
    }
}

/**
 * 机场（订阅）切换条：和策略组胶囊同一种视觉语言，单独一行放在标题下面。
 *
 * 之前换机场只能去配置页找到对应订阅点「启用」，在代理页看到节点不满意想换一家
 * 得来回两级页；现在所有已导入订阅平铺一行，点谁切谁。
 * 切换中（state.busy）整条禁用，避免连点两个机场造成并发重载。
 */
@Composable
private fun ProfileSwitcher(
    profiles: List<ProfileMeta>,
    activeId: String?,
    enabled: Boolean,
    onPick: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            "机场",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
        ) {
            rowItems(items = profiles, key = { it.id }) { profile ->
                val active = profile.id == activeId
                val bg by animateColorAsState(
                    targetValue = if (active) scheme.primaryContainer.copy(alpha = 0.85f)
                    else GlassSurface.copy(alpha = if (enabled) 1f else 0.5f),
                    animationSpec = tween(180),
                    label = "profileBg",
                )
                val fg by animateColorAsState(
                    targetValue = if (active) scheme.onPrimaryContainer
                    else scheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.5f),
                    animationSpec = tween(180),
                    label = "profileFg",
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(bg)
                        .border(
                            width = if (active) 1.5.dp else 1.dp,
                            color = if (active) scheme.primary.copy(alpha = 0.5f) else GlassBorder,
                            shape = RoundedCornerShape(50),
                        )
                        .clickable(enabled = enabled && !active) { onPick(profile.id) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        profile.name,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 单个分组胶囊，宽度跟着文字走（不铺满，不抢视线）。
 *
 * 动效三处，都在 150~220ms 内，不弹不跳：
 *  - 底色／描边随选中渐变（PrimaryContainer ↔ 玻璃底）；
 *  - 文字颜色渐变；
 *  - 选中的那颗轻微放大（1.0 → 1.04），给「点到了」一个确认感。
 */
@Composable
private fun GroupChip(name: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        targetValue = if (selected) scheme.primaryContainer.copy(alpha = 0.85f) else GlassSurface,
        animationSpec = tween(180),
        label = "chipBg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
        animationSpec = tween(180),
        label = "chipFg",
    )
    val border by animateColorAsState(
        targetValue = if (selected) scheme.primary.copy(alpha = 0.45f) else GlassBorder,
        animationSpec = tween(180),
        label = "chipBorder",
    )
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.04f else 1f,
        animationSpec = tween(200),
        label = "chipScale",
    )

    Text(
        name,
        // 胶囊从 labelLarge/14dp 收到 labelMedium/11dp：四五个组排一行时之前要滑才能看到
        // 最后一个（GLOBAL 常常露半个），收窄后一屏能放下全部。
        style = MaterialTheme.typography.labelMedium,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = fg,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .scale(scale)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            // 只给左右内边距：竖向 5dp 让胶囊高度贴着文字，不会显得胖
            .padding(horizontal = 11.dp, vertical = 5.dp),
    )
}

/**
 * 节点卡：三列网格里的一格。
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
            // 固定高度让三列卡片底线对齐（同排一格等高）。
            // 注意不能用 heightIn + Column 内 weight：LazyGrid 的 item 高度约束是无界的，
            // weight 会分不到空间，卡片会塌成只有标题。
            // 两列时是 100dp，三列后每格宽度从 ~182dp 缩到 ~120dp，等比压到 86dp。
            .height(86.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 7.dp),
        // 名称在上、类型与延迟贴底，靠 SpaceBetween 拉开，不需要权重
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth()) {
            Text(
                item.name,
                // 三列格子窄，bodyMedium 会把常用节点名挤成三行；labelMedium 小一号刚好一行一个词
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) scheme.primary else scheme.onSurface,
                // 机场节点名常带完了旗标和一长串倍率，两行足够且不至于把卡片撑变形
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // 勾位常驻，避免选中时名称被挤窄换行
            Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                if (selected) {
                    Icon(
                        Icons.Default.Check,
                        contentDescription = "已选中",
                        tint = scheme.primary,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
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
    val dColor = delayColor(item.delay, item.alive, item.delayTimedOut)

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
            .padding(horizontal = 6.dp, vertical = 3.dp),
    ) {
        Text(
            if (testing) "测速中" else delayText(item),
            // 三列后卡片只有 ~120dp 宽，labelMedium 会让「293ms」把类型文本挤没
            style = MaterialTheme.typography.labelSmall,
            color = dColor,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * 延迟胶囊文案，三态分清（语义见 ProxyItem.delay）：
 *  - >0 显示毫秒。最近一次失败但保留了上次有效值时也显示数字，
 *    靠配色标红提示已超时（见 delayColor），不把数字抹掉；
 *  - 0 = 测过但超时且没有可保留的值；
 *  - -1 = 未测，胶囊本身就是测速按钮，写「测速」提示可点。
 *    内核已判死（alive=false）却还没 history 的也按超时显示，
 *    别让用户以为点一下就能测出数字。
 */
private fun delayText(item: ProxyItem): String = when {
    item.delay > 0 -> "${item.delay}ms"
    item.delay == 0 -> "超时"
    !item.alive -> "超时"
    else -> "测速"
}
