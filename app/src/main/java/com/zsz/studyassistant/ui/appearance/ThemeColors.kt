package com.zsz.studyassistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver

/**
 * 主题模式（设置 → 应用主题）→ 当前是否深色。
 *
 * 与 MainActivity 里构造 MaterialTheme 的判定**必须是同一套规则**，
 * 否则「原生界面深色、WebView 正文浅色」会不一致。
 * 供需要把配色传给 WebView / 原生绘制的地方复用。
 */
@Composable
internal fun rememberDarkTheme(mode: String): Boolean = when (mode) {
    "light" -> false
    "dark" -> true
    else -> isSystemInDarkTheme()
}

/**
 * 主色与副主题色共用预设，各自记住自定义色。
 */
enum class AppThemeColor(
    val id: String,
    /** 浅色主题主色 */
    val lightPrimary: Long,
    /** 浅色主题主色容器 */
    val lightContainer: Long,
    /** 深色主题主色 */
    val darkPrimary: Long,
    /** 深色主题主色容器 */
    val darkContainer: Long
) {
    PURPLE("purple", 0xFF6750A4, 0xFFEADDFF, 0xFFD0BCFF, 0xFF4F378B),
    BLUE("blue",     0xFF1565C0, 0xFFD6E3FF, 0xFFA8C7FA, 0xFF004A77),
    TEAL("teal",     0xFF00696D, 0xFFCCE8E9, 0xFF4FD8DC, 0xFF004F52),
    GREEN("green",   0xFF2E6C3A, 0xFFB9F0B8, 0xFF9ED69C, 0xFF14521F),
    ORANGE("orange", 0xFF8B5000, 0xFFFFDDB3, 0xFFFFB951, 0xFF6F3A00),
    RED("red",       0xFF9C4146, 0xFFFFDADA, 0xFFFFB3B4, 0xFF7F2A2F),
    PINK("pink",     0xFF8E4A5F, 0xFFFFD9E2, 0xFFFFB1C8, 0xFF723349),
    INDIGO("indigo", 0xFF4355B9, 0xFFDDE1FF, 0xFFBAC3FF, 0xFF2A3A8F),
    /** 自定义色（具体取值存在 customArgb 里，由用户在取色盘上自选） */
    CUSTOM("custom", 0xFF6750A4, 0xFFEADDFF, 0xFFD0BCFF, 0xFF4F378B);

    /** 色板圆点用的代表色（浅色主色即可，深色下也能看清） */
    val swatch: Color get() = Color(lightPrimary)

    companion object {
        val DEFAULT = PURPLE
        /** 设置页色板里展示的预设（不含 CUSTOM） */
        val presets: List<AppThemeColor> get() = entries.filter { it != CUSTOM }
        fun fromId(id: String?, fallback: AppThemeColor = DEFAULT): AppThemeColor =
            entries.firstOrNull { it.id == id } ?: fallback
    }
}

data class SecondaryTheme(
    val enabled: Boolean = true,
    val color: AppThemeColor = AppThemeColor.GREEN,
    val customArgb: Int = AppThemeColor.GREEN.lightPrimary.toInt()
)

internal fun AppThemeColor.swatch(customArgb: Int): Color =
    if (this == AppThemeColor.CUSTOM) Color(customArgb).copy(alpha = 1f) else swatch

/** Compare hue independently of brightness. Keep the user's choice until they tap the suggestion. */
internal fun suggestedSecondary(primary: Color, secondary: Color): AppThemeColor? {
    fun hue(color: Color): Double? {
        val lab = color.convert(ColorSpaces.Oklab)
        if (kotlin.math.hypot(lab.green, lab.blue) < .03f) return null
        return kotlin.math.atan2(lab.blue.toDouble(), lab.green.toDouble())
    }
    val main = hue(primary)
    val other = hue(secondary)
    if (main == null) return if (other == null) AppThemeColor.GREEN else null
    if (other != null && kotlin.math.cos(main - other) < .707) return null
    // Prefer a hue about a third of the colour wheel away.
    return listOf(AppThemeColor.GREEN, AppThemeColor.PURPLE, AppThemeColor.TEAL, AppThemeColor.BLUE)
        .minBy { kotlin.math.abs(kotlin.math.cos(main - (hue(it.swatch) ?: main)) + .5) }
}

private fun AppThemeColor.accent(dark: Boolean, customArgb: Int): Color {
    if (this != AppThemeColor.CUSTOM) return Color(if (dark) darkPrimary else lightPrimary)
    val custom = Color(customArgb).copy(alpha = 1f)
    return if (dark) lerp(custom, Color.White, .35f) else custom
}

private fun AppThemeColor.container(dark: Boolean, customArgb: Int): Color {
    if (this != AppThemeColor.CUSTOM) return Color(if (dark) darkContainer else lightContainer)
    val custom = Color(customArgb).copy(alpha = 1f)
    return if (dark) lerp(custom, Color.Black, .55f) else lerp(custom, Color.White, .78f)
}

/**
 * 由「深色与否 + 配色预设」生成 Material3 配色方案。
 * 双配色时，阅读区和工具栏保留中性明度层次，主要操作和辅助信息分别使用两种强调色。
 */
fun appColorScheme(
    dark: Boolean,
    themeColor: AppThemeColor,
    customArgb: Int = 0xFF6750A4.toInt(),
    wallpaperShade: WallpaperShade = WallpaperShade.STANDARD,
    secondaryTheme: SecondaryTheme = SecondaryTheme()
): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    fun surfaceTone(original: Color, tint: Color, amount: Float): Color {
        if (!secondaryTheme.enabled) return lerp(original, tint, amount)
        // Remove the default Material purple cast while keeping the elevation steps.
        val gray = (original.red + original.green * 2 + original.blue) / 4
        return Color(gray, gray, gray)
    }
    val rawPrimary = themeColor.accent(dark, customArgb)
    val surface = surfaceTone(base.surface, rawPrimary, if (dark) .025f else .015f)
    val p = readableAccent(rawPrimary, surface, dark, wallpaperShade)
    val pc = themeColor.container(dark, customArgb)
    val toward = if (dark) Color.White else Color.Black
    val tertiary = lerp(p, toward, 0.45f)
    // 关闭后继续从主色推导，不覆盖单独保存的副主题色。
    val secondary = if (secondaryTheme.enabled) {
        readableAccent(secondaryTheme.color.accent(dark, secondaryTheme.customArgb), surface, dark, wallpaperShade)
    } else lerp(p, toward, .25f)
    val secondaryBase = if (secondaryTheme.enabled) secondaryTheme.color.container(dark, secondaryTheme.customArgb) else pc
    val secondaryContainer = lerp(secondaryBase, surface, .45f)
    return base.copy(
        primary = p,
        surfaceTint = p,
        onPrimary = contrastForeground(p),
        primaryContainer = pc,
        onPrimaryContainer = contrastForeground(pc),
        secondary = secondary,
        onSecondary = contrastForeground(secondary),
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = contrastForeground(secondaryContainer),
        tertiary = tertiary,
        onTertiary = contrastForeground(tertiary),
        surface = surface,
        background = surface,
        onSurfaceVariant = readableAccent(base.onSurfaceVariant, surface, dark, wallpaperShade),
        outline = readableAccent(base.outline, surface, dark, wallpaperShade),
        surfaceVariant = surfaceTone(base.surfaceVariant, pc, .12f),
        surfaceContainerLowest = surfaceTone(base.surfaceContainerLowest, p, .012f),
        surfaceContainerLow = surfaceTone(base.surfaceContainerLow, pc, .08f),
        surfaceContainer = surfaceTone(base.surfaceContainer, pc, .10f),
        surfaceContainerHigh = surfaceTone(base.surfaceContainerHigh, pc, .12f),
        surfaceContainerHighest = surfaceTone(base.surfaceContainerHighest, pc, .14f)
    )
}

/** The better of black and white always reaches at least 4.5:1 on an opaque color. */
internal fun contrastForeground(background: Color): Color =
    if (background.luminance() > .179f) Color.Black else Color.White

enum class WallpaperShade(val id: String, val lightAlpha: Float, val darkAlpha: Float) {
    LIGHT("light", .78f, .76f), STANDARD("standard", .88f, .90f), STRONG("strong", .96f, .96f);
    companion object {
        fun fromId(id: String?): WallpaperShade = entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

internal fun wallpaperSurface(surface: Color, shade: WallpaperShade = WallpaperShade.STANDARD): Color =
    surface.copy(alpha = if (surface.luminance() < .5f) shade.darkAlpha else shade.lightAlpha)

private fun readableAccent(color: Color, surface: Color, dark: Boolean, shade: WallpaperShade): Color {
    val target = if (dark) Color.White else Color.Black
    // Both ends bound any wallpaper color; leave margin for the subsequent surface tint.
    val backgrounds = listOf(surface, wallpaperSurface(surface, shade).compositeOver(Color.Black),
        wallpaperSurface(surface, shade).compositeOver(Color.White))
    fun contrast(c: Color): Float = backgrounds.minOf { background ->
        (maxOf(c.luminance(), background.luminance()) + .05f) /
            (minOf(c.luminance(), background.luminance()) + .05f)
    }
    if (contrast(color) >= 4.8f) return color
    var low = 0f
    var high = 1f
    repeat(16) {
        val mid = (low + high) / 2
        if (contrast(lerp(color, target, mid)) >= 4.8f) high = mid else low = mid
    }
    return lerp(color, target, high)
}

/** The three root tabs share the same translucent theme tint, including wallpaper mode. */
@Composable
internal fun Modifier.rootPageBackground(): Modifier = background(Brush.verticalGradient(listOf(
    MaterialTheme.colorScheme.primaryContainer.copy(alpha = .20f),
    Color.Transparent,
    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .10f)
)))
