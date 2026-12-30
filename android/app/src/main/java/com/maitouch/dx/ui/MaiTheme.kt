package com.maitouch.dx.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * MaiTouch DX design tokens — "Maicity after dark".
 *
 * The palette keeps the original Maicity hue direction (cyan → pink on deep ink navy) but is
 * rebuilt as a small, semantic token set:
 *  - three canvas steps ([BgTop] → [BgBottom] → [BgDeep]) and three surface steps
 *    ([Panel] → [PanelHi] → [PanelLift]) so depth comes from value, not from stacked glass layers;
 *  - three ink steps ([Text] → [TextDim] → [TextFaint]) — no ad-hoc alpha guesses;
 *  - six semantic accents ([Cyan], [Pink], [Amber], [Green], [Red], [Purple]) plus [Gold] for
 *    achievement and [Ink] for text sitting on a filled accent.
 */
object MaiColors {
    // ---- canvas & surfaces --------------------------------------------------------------
    val BgTop = Color(0xFF0A1222)
    val BgBottom = Color(0xFF04070F)
    val BgDeep = Color(0xFF03060C)
    val Panel = Color(0xFF0E1729)
    val PanelHi = Color(0xFF15213A)
    val PanelLift = Color(0xFF1D2C4A)
    val Border = Color(0x1FFFFFFF)
    val BorderStrong = Color(0x3BFFFFFF)
    val Hairline = Color(0x12FFFFFF)

    // ---- ink ----------------------------------------------------------------------------
    val Text = Color(0xFFEEF3FB)
    val TextDim = Color(0xFF9AA9C4)
    val TextFaint = Color(0xFF66758F)
    val Ink = Color(0xFF050E1A)

    // ---- semantic accents (Maicity direction) -------------------------------------------
    val Cyan = Color(0xFF3BC4F2)
    val CyanSoft = Color(0xFF86DBF9)
    val Pink = Color(0xFFF268A6)
    val Amber = Color(0xFFF7B84B)
    val Green = Color(0xFF3AD68A)
    val Red = Color(0xFFF2667A)
    val Purple = Color(0xFFA78BFA)
    val Gold = Color(0xFFF9DE6B)

    // ---- signature gradients ------------------------------------------------------------
    val BrandGradient: List<Color> = listOf(Color(0xFF39B8F5), Color(0xFF7AD8FA), Color(0xFFF268A6))
    val GoldGradient: List<Color> = listOf(Color(0xFFF9DE6B), Color(0xFFF7B84B))
}

/** 4 dp spacing grid. Use these instead of raw dp values in layout code. */
object MaiSpace {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
    val xxxl = 32.dp
    val huge = 40.dp
}

/** Corner radii. Pills use `RoundedCornerShape(50)` (percent) and stay separate. */
object MaiRadius {
    val xs = 6.dp
    val sm = 10.dp
    val md = 14.dp
    val lg = 18.dp
    val xl = 24.dp
    val hero = 30.dp
}

/** Shared motion vocabulary: quick state tints, standard entrances, slow hero reveals. */
object MaiMotion {
    const val Instant = 90
    const val Quick = 140
    const val Standard = 220
    const val Slow = 340
    const val Emphasis = 640
    const val PressScale = 0.96f

    val Emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val Decelerate: Easing = FastOutSlowInEasing

    fun <T> quick(): FiniteAnimationSpec<T> = tween(Quick, easing = FastOutSlowInEasing)
    fun <T> standard(): FiniteAnimationSpec<T> = tween(Standard, easing = Emphasized)
    fun <T> slow(): FiniteAnimationSpec<T> = tween(Slow, easing = Decelerate)
}

/**
 * Extra text styles that are not part of the Material type scale. Material roles live in
 * [MaiTypography]; these are the product-specific registers (section captions, tabular numerals).
 */
object MaiType {
    /** Small caps section caption above a group of controls. */
    val Section = TextStyle(fontWeight = FontWeight.Bold, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 1.6.sp)
    val Caption = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp)
    val Label = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.2.sp)
    val Body = TextStyle(fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp)
    val BodyStrong = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 19.sp)
    val Title = TextStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp)
    val Display = TextStyle(fontWeight = FontWeight.Black, fontSize = 22.sp, lineHeight = 26.sp)

    /** Aligns digits in live counters (achievement, timecode, combo). */
    val Numeric = TextStyle(fontFeatureSettings = "tnum")
}

/** Rank → accent colour, shared by the HUD, song list and result screen. */
fun rankAccent(rank: String): Color = when (rank.trim().uppercase()) {
    "SSS+", "SSS" -> MaiColors.Gold
    "SS+", "SS" -> Color(0xFFFFA24B)
    "S+", "S" -> MaiColors.Pink
    "AAA" -> MaiColors.Cyan
    "AA" -> MaiColors.CyanSoft
    "A" -> MaiColors.Green
    else -> MaiColors.TextDim
}

private val MaiDarkScheme = darkColorScheme(
    primary = MaiColors.Cyan,
    onPrimary = MaiColors.Ink,
    primaryContainer = Color(0xFF13364D),
    onPrimaryContainer = MaiColors.CyanSoft,
    secondary = MaiColors.Pink,
    onSecondary = MaiColors.Ink,
    secondaryContainer = Color(0xFF3D1B2E),
    onSecondaryContainer = Color(0xFFFFC4DE),
    tertiary = MaiColors.Amber,
    onTertiary = MaiColors.Ink,
    background = MaiColors.BgBottom,
    onBackground = MaiColors.Text,
    surface = MaiColors.Panel,
    onSurface = MaiColors.Text,
    surfaceVariant = MaiColors.PanelHi,
    onSurfaceVariant = MaiColors.TextDim,
    surfaceContainer = MaiColors.Panel,
    surfaceContainerHigh = MaiColors.PanelHi,
    surfaceContainerHighest = MaiColors.PanelLift,
    surfaceContainerLow = Color(0xFF0B1322),
    surfaceContainerLowest = MaiColors.BgDeep,
    outline = MaiColors.BorderStrong,
    outlineVariant = MaiColors.Border,
    error = MaiColors.Red,
    onError = MaiColors.Ink,
    errorContainer = Color(0xFF3D1720),
    onErrorContainer = Color(0xFFFFC7CE),
    scrim = Color(0xCC03060C),
)

/**
 * Type scale used across the app: a clear 5-step ramp (10 → 12 → 14 → 18 → 24/36) with tight
 * line-heights for headlines and relaxed ones for body copy, so hierarchy comes from size/weight
 * contrast rather than from oversized hero text.
 */
private val MaiTypography = Typography(
    displayLarge = TextStyle(fontWeight = FontWeight.Black, fontSize = 36.sp, lineHeight = 42.sp, letterSpacing = (-0.4).sp),
    displayMedium = TextStyle(fontWeight = FontWeight.Black, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.2).sp),
    displaySmall = TextStyle(fontWeight = FontWeight.Black, fontSize = 26.sp, lineHeight = 32.sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = 0.sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 21.sp, lineHeight = 27.sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 24.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 16.sp, letterSpacing = 0.2.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.3.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.4.sp),
)

@Composable
fun MaiTouchTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MaiDarkScheme,
        typography = MaiTypography,
        content = content,
    )
}
