package dev.jishu.mihomo.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * 玻璃面板 + iOS inset-grouped 分组列表。
 *
 * 为什么自己写而不用现成的 Liquid Glass 库：那个库（Kyant0/AndroidLiquidGlass）
 * 的真折射效果要 AGSL RuntimeShader（API 33+）且把 compose 锁在 1.13 / kotlin 2.5，
 * 而本项目用 compose-bom 2024.10 + kotlin 2.0.21。为了几处高光把整条工具链
 * 推六个大版本，风险和收益不成比例。这里用「渐变面 + 边缘受光描边 + 按压回弹」
 * 做等效观感，零依赖、零 shader、低端机也不掉帧。
 *
 * 分组列表照 iOS 设置页的结构：组标题（灰小字）+ 一张圆角卡 + 组内细分隔线
 * （从左侧 16dp 起，不顶到卡边）+ 组尾说明小字。统一走这几个组件，
 * 页面里不再各写一套间距，避免又滑回「一堆同款卡片堆到底」的老样子。
 */

/** 面板填充：上亮下暗，模拟一块受光的玻璃板。 */
@Composable
fun glassFill(): Brush {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    return if (dark) {
        Brush.verticalGradient(
            0f to scheme.surface.copy(alpha = 0.94f),
            1f to scheme.surface.copy(alpha = 0.78f),
        )
    } else {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.97f),
            1f to Color.White.copy(alpha = 0.86f),
        )
    }
}

/** 面板描边：受光边（上）更亮，背光边（下）更淡。 */
@Composable
fun glassRim(): Color {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    return if (dark) Color.White.copy(alpha = 0.10f) else Color(0xFF0B1220).copy(alpha = 0.06f)
}

/** 组内的细分割线：比卡片描边还淡，只在行与行之间露一条。 */
@Composable
fun glassDivider(): Color {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    return if (dark) Color.White.copy(alpha = 0.06f) else Color(0xFF0B1220).copy(alpha = 0.05f)
}

/** 设置行的统一圆角，比页面卡片小一号，嵌套在卡片里不会打架。 */
val GroupCorner = 18.dp

/**
 * 列表里的一行「卡内行」：铺卡底 + 首末行圆角 + 行尾细分割线。
 *
 * 长列表（应用列表、规则列表）必须逐行懒加载，不能把整张卡塞进一个 item ——
 * 几百行一次组合，图标解码和文本测量会把首帧拖到白屏。
 * 但逐行懒加载又不能让每行各自一个圆角描边（那样滚起来是斑马纹、也看不出属于同一张卡），
 * 所以这里只让第一行圆上角、最后一行圆下角，中间是直角，合起来就是一张卡。
 *
 * 底色用纯色而不是玻璃渐变：每行各自重置一次渐变会在行与行之间留下横向条纹。
 */
@Composable
fun ListRowFrame(
    index: Int,
    count: Int,
    content: @Composable () -> Unit,
) {
    val corner = GroupCorner
    val shape = RoundedCornerShape(
        topStart = if (index == 0) corner else 0.dp,
        topEnd = if (index == 0) corner else 0.dp,
        bottomStart = if (index == count - 1) corner else 0.dp,
        bottomEnd = if (index == count - 1) corner else 0.dp,
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(GlassSurface),
    ) {
        content()
        // 最后一行不画分割线，否则会贴着卡的下边缘多出一条线
        if (index < count - 1) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp)
                    .height(1.dp)
                    .background(glassDivider()),
            )
        }
    }
}

/**
 * 玻璃面板容器。
 *
 * @param onClick 传了才可点，且按下时有 0.985 的轻微回弹（玻璃被按下去的手感）。
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    corner: Dp = GroupCorner,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(corner)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (onClick != null && pressed) 0.985f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "cardPress",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(shape)
            .background(glassFill())
            .border(1.dp, glassRim(), shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(contentPadding),
        content = content,
    )
}

/** 组标题（iOS 那种灰色小字，全大写不必，中文直接写）。 */
@Composable
fun GroupHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 18.dp, bottom = 7.dp),
    )
}

/** 组尾说明：一句话解释这一组干什么，比塞在行里的灰字更好读。 */
@Composable
fun GroupFooter(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 7.dp),
    )
}

/** 组内分割线：从左侧 16dp 起，右侧留 16dp —— 顶到卡边就会把圆角切开。 */
@Composable
fun SettingsDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp)
            .height(1.dp)
            .background(glassDivider()),
    )
}

/**
 * 一个设置分组：组标题 + 一张卡 + 组尾说明。
 *
 * 卡内各行之间用 [SettingsDivider] 手动插入（而不是让容器自动加）：
 * 自动加就得靠计数器推断「这是第几行」，在部分重组时会算错位置；
 * 显式写一行 [SettingsDivider] 只在源码里多一行，但顺序在编译期就定死。
 */
@Composable
fun SettingsGroup(
    title: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (title != null) GroupHeader(title)
        GlassCard(corner = GroupCorner) { content() }
        if (footer != null) GroupFooter(footer)
    }
}

/**
 * 一张只放一个控件（输入框等）的卡：内边距比 [SettingsGroup] 的 16dp 略小（14dp），
 * 让输入框的边缘和内层内容对齐，不至于「框里再缩一圈」显得局促。
 */
@Composable
fun SettingsCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassCard(modifier = modifier, corner = GroupCorner, contentPadding = contentPadding, content = content)
}

/**
 * 标准设置行：左标题（可带副标题），右trailing。
 *
 * 行高靠 13dp 竖向内边距撑到 ≈52dp，和 iOS 的 44~52 一致；
 * 一律左对齐、右侧内容居右，扫视时所有行的「开关/箭头/值」都在同一条竖线上。
 */
@Composable
fun SettingsRow(
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    /** 右侧的说明小字（当前值、状态）。有它就不再画箭头。 */
    value: String? = null,
    valueColor: Color? = null,
    showChevron: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (value != null) {
            Spacer(Modifier.size(10.dp))
            Text(
                value,
                style = MaterialTheme.typography.labelMedium,
                color = valueColor ?: scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.size(8.dp))
            trailing()
        }
        if (showChevron) {
            Spacer(Modifier.size(6.dp))
            Text(
                "›",
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
    }
}

/** 开关行：整行可点（点文字也能切，不用精确点那个小开关）。 */
@Composable
fun SettingsSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant.copy(alpha = 0.6f),
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.size(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = scheme.onPrimary,
                checkedTrackColor = scheme.primary,
                uncheckedThumbColor = scheme.outline,
                uncheckedTrackColor = scheme.surfaceVariant,
                uncheckedBorderColor = scheme.outlineVariant,
            ),
        )
    }
}

/**
 * 分段选择器：替代 Material 的 FilterChip。
 *
 * 胶囊 + 滑动指示器，比一排方块 chip 更贴玻璃基调；选项少（2~4 个）时
 * 一次铺满整行，不用横滑，也不会因为长短不一而参差。
 */
@Composable
fun SegmentedPicker(
    options: List<Pair<String, String>>, // value to label
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.surfaceVariant.copy(alpha = 0.7f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            val bg by animateColorAsState(
                targetValue = if (active) scheme.primary.copy(alpha = 0.16f) else Color.Transparent,
                animationSpec = tween(160),
                label = "segBg",
            )
            val fg by animateColorAsState(
                targetValue = if (active) scheme.primary else scheme.onSurfaceVariant,
                animationSpec = tween(160),
                label = "segFg",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(bg)
                    .clickable { onSelect(value) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 可折叠分组的卡头：右侧箭头随展开状态旋转，整行走同一个回弹。 */
@Composable
fun SettingsCollapsibleHeader(
    title: String,
    subtitle: String,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val arrow by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(200),
        label = "collapse",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.Default.KeyboardArrowDown,
            contentDescription = if (expanded) "收起" else "展开",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp).rotate(arrow),
        )
    }
}

/**
 * 胶囊按钮：替代方角的 Material Button / OutlinedButton。
 *
 * primary=true 用作主操作（实心主色），否则是次要操作（浅底 + 细描边）。
 * 高度固定 38dp，比 Material 默认的 40dp 略矮，跟设置行的 52dp 节奏对得上。
 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.96f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "pillScale",
    )
    val bg = when {
        !enabled -> scheme.surfaceVariant.copy(alpha = 0.5f)
        primary -> scheme.primary
        else -> scheme.primary.copy(alpha = 0.10f)
    }
    val fg = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
        primary -> scheme.onPrimary
        else -> scheme.primary
    }
    val rim = if (primary || !enabled) Color.Transparent else scheme.primary.copy(alpha = 0.28f)

    Box(
        modifier = modifier
            .scale(scale)
            .height(38.dp)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(1.dp, rim, RoundedCornerShape(50))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * 行内小胶囊：适合「全选 / 清空 / 取消」这类次要操作。
 *
 * 高度 28dp，和组标题那一行等高：放在标题右侧时不把标题行撑高，
 * 放在列表底部时也不会像 PillButton（38dp）那样把行撑得突兀。
 */
@Composable
fun SmallPill(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        !enabled -> scheme.surfaceVariant.copy(alpha = 0.45f)
        primary -> scheme.primary
        else -> scheme.primary.copy(alpha = 0.10f)
    }
    val fg = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.5f)
        primary -> scheme.onPrimary
        else -> scheme.primary
    }
    Box(
        modifier = Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .then(
                if (!primary && enabled) {
                    Modifier.border(1.dp, scheme.primary.copy(alpha = 0.26f), RoundedCornerShape(50))
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
        )
    }
}

/** 小圆点：状态指示用（连接中呼吸、成功/失败着色）。 */
@Composable
fun StatusDot(color: Color, size: Int = 8) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(color),
    )
}
