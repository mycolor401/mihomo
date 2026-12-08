package dev.jishu.mihomo.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/* 品牌色：青蓝主色 + 紫色副色，深色为默认形态（代理工具长期挂后台，深色更省眼） */
val Brand = Color(0xFF4DD0E1)
val BrandDeep = Color(0xFF7C4DFF)
val BgDark = Color(0xFF0B0F14)
val SurfaceDark = Color(0xFF141A21)
val SurfaceDark2 = Color(0xFF1C242E)
val TextPrimary = Color(0xFFE6EDF3)
val TextSecondary = Color(0xFF8B97A5)
val OutlineDim = Color(0xFF2A3542)

val Good = Color(0xFF4ADE80)
val Warn = Color(0xFFFBBF24)
val Bad = Color(0xFFF87171)

private val DarkScheme = darkColorScheme(
    primary = Brand,
    onPrimary = Color(0xFF00161A),
    primaryContainer = Color(0xFF0E3B42),
    onPrimaryContainer = Brand,
    secondary = BrandDeep,
    onSecondary = Color.White,
    background = BgDark,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceDark2,
    onSurfaceVariant = TextSecondary,
    outline = OutlineDim,
    error = Bad,
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF00707C),
    secondary = Color(0xFF5B34C9),
    background = Color(0xFFF6F8FA),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFEDF1F5),
)

@Composable
fun MihomoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkScheme else DarkScheme,
        content = content,
    )
}

/** 延迟分级配色：<200 优、<500 中、其余差、0 视为未测。 */
fun delayColor(delay: Int, alive: Boolean = true): Color = when {
    !alive -> Bad
    delay <= 0 -> TextSecondary
    delay < 200 -> Good
    delay < 500 -> Warn
    else -> Bad
}
