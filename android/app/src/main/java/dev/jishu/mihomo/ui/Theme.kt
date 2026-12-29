package dev.jishu.mihomo.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* ---------------- 品牌色（动态取色关闭时的兜底） ---------------- */

private val BrandLight = Color(0xFF0E7490)
private val BrandDark = Color(0xFF67E8F9)
private val AccentLight = Color(0xFF6D28D9)
private val AccentDark = Color(0xFFC4B5FD)

private val LightScheme = lightColorScheme(
    primary = BrandLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCFFAFE),
    onPrimaryContainer = Color(0xFF083344),
    secondary = AccentLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEDE9FE),
    onSecondaryContainer = Color(0xFF2E1065),
    background = Color(0xFFF6F8FB),
    onBackground = Color(0xFF10151B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF10151B),
    surfaceVariant = Color(0xFFEFF3F8),
    onSurfaceVariant = Color(0xFF5B6673),
    outline = Color(0xFFBFC9D4),
    outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFD92D20),
)

private val DarkScheme = darkColorScheme(
    primary = BrandDark,
    onPrimary = Color(0xFF00343D),
    primaryContainer = Color(0xFF0E3B42),
    onPrimaryContainer = Color(0xFFA5F3FC),
    secondary = AccentDark,
    onSecondary = Color(0xFF2A1A5E),
    secondaryContainer = Color(0xFF3B2A6B),
    onSecondaryContainer = Color(0xFFDDD6FE),
    background = Color(0xFF0B0F14),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF141A21),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF1C242E),
    onSurfaceVariant = Color(0xFF8B97A5),
    outline = Color(0xFF3A4654),
    outlineVariant = Color(0xFF232D38),
    error = Color(0xFFF87171),
)

/* ---------------- 语义色：全部指向当前主题，页面代码无需感知深浅 ---------------- */

val Brand: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary

val BrandDeep: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondary

val SurfaceDark: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surface

val SurfaceDark2: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceVariant

val TextPrimary: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurface

val TextSecondary: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant

val OutlineDim: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.outlineVariant

val BgDark: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.background

val Good: Color
    @Composable @ReadOnlyComposable
    get() = if (isSystemInDarkTheme()) Color(0xFF4ADE80) else Color(0xFF16A34A)

val Warn: Color
    @Composable @ReadOnlyComposable
    get() = if (isSystemInDarkTheme()) Color(0xFFFBBF24) else Color(0xFFB45309)

val Bad: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.error

/* ---------------- 玻璃拟态表面 ----------------
 * 只做质感升级，配色仍然走上面的品牌色（青蓝 + 紫），不引入新色系。
 * 深色靠「半透明面板 + 白色细描边」提亮边缘，浅色靠「白底微透明 + 深色细描边」压边，
 * 两边都不使用真实模糊（RenderEffect 要 API 31+，且低端机开销大），
 * 观感上等价、性能上零代价。
 */

/** 卡片面板：深色略透出背景增加层次，浅色保持高不透明度保证可读。 */
val GlassSurface: Color
    @Composable @ReadOnlyComposable
    get() = if (isSystemInDarkTheme()) {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)
    }

/** 卡片描边：深色用白描边，浅色用深描边，都比原来更细更淡，边界干净不抢内容。 */
val GlassBorder: Color
    @Composable @ReadOnlyComposable
    get() = if (isSystemInDarkTheme()) {
        Color.White.copy(alpha = 0.08f)
    } else {
        Color(0xFF0B1220).copy(alpha = 0.07f)
    }

/** 卡片圆角统一 22dp，落在 20–24 的区间里，比原来的 20 更柔和一点。 */
val CardCorner = 22.dp

/* ---------------- 排版与形状 ---------------- */

private val MihomoTypography = Typography().let { base ->
    base.copy(
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = base.labelSmall.copy(letterSpacing = 0.3.sp),
    )
}

private val MihomoShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(30.dp),
)

/**
 * 主题：
 *  - 默认跟随系统深浅；
 *  - Android 12+ 开启动态取色（Monet），壁纸换色 UI 跟着换；
 *  - 关掉动态取色则回落到自定义的青蓝/紫品牌配色。
 */
@Composable
fun MihomoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkScheme
        else -> LightScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = MihomoTypography,
        shapes = MihomoShapes,
        content = content,
    )
}

/**
 * 延迟分级配色：<200 优、<500 中、其余差。
 *
 * 三态（语义见 ProxyItem.delay）：未测（-1）用次要色、超时（0）标红；
 * 保留上次有效值但最近一次失败（timedOut）或内核判死（!alive）时，
 * 数字照常显示但标红 —— 让用户一眼看出这个数字已经不新鲜了。
 */
@Composable
fun delayColor(delay: Int, alive: Boolean = true, timedOut: Boolean = false): Color = when {
    delay == 0 -> Bad
    delay < 0 -> if (alive) TextSecondary else Bad
    timedOut || !alive -> Bad
    delay < 200 -> Good
    delay < 500 -> Warn
    else -> Bad
}

/** 日志级别配色。 */
@Composable
fun levelColor(level: String): Color = when (level.lowercase()) {
    "error", "err" -> Bad
    "warning", "warn" -> Warn
    "debug" -> if (isSystemInDarkTheme()) Color(0xFF7FB3FF) else Color(0xFF1D4ED8)
    "verbose", "trace" -> TextSecondary
    else -> TextPrimary
}
