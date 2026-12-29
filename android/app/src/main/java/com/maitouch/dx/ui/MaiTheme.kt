package com.maitouch.dx.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** MaiTouch DX palette — mirrors the web's "MiaM1ku Light" cabinet colours and accent hues. */
object MaiColors {
    val BgTop = Color(0xFF0B1224)
    val BgBottom = Color(0xFF05080F)
    val Panel = Color(0xFF101A30)
    val PanelHi = Color(0xFF16233E)
    val Border = Color(0x24FFFFFF)
    val BorderStrong = Color(0x40FFFFFF)
    val Text = Color(0xFFE8EEF9)
    val TextDim = Color(0xFF94A3B8)
    val Cyan = Color(0xFF38BDF8)
    val Pink = Color(0xFFF472B6)
    val Amber = Color(0xFFFBBF24)
    val Green = Color(0xFF4ADE80)
    val Red = Color(0xFFF87171)
    val Purple = Color(0xFFA855F7)
    val Gold = Color(0xFFFDE047)
}

private val MaiDarkScheme = darkColorScheme(
    primary = MaiColors.Cyan,
    onPrimary = Color(0xFF04202E),
    secondary = MaiColors.Pink,
    onSecondary = Color(0xFF2A0A1C),
    tertiary = MaiColors.Amber,
    background = MaiColors.BgBottom,
    onBackground = MaiColors.Text,
    surface = MaiColors.Panel,
    onSurface = MaiColors.Text,
    surfaceVariant = MaiColors.PanelHi,
    onSurfaceVariant = MaiColors.TextDim,
    outline = MaiColors.BorderStrong,
    error = MaiColors.Red,
    onError = Color(0xFF2A0505),
)

private val MaiTypography = Typography(
    headlineLarge = Typography().headlineLarge.copy(fontWeight = FontWeight.Black, letterSpacing = 1.sp),
    headlineMedium = Typography().headlineMedium.copy(fontWeight = FontWeight.Bold),
    titleLarge = Typography().titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = Typography().titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = Typography().labelLarge.copy(fontWeight = FontWeight.SemiBold),
)

@Composable
fun MaiTouchTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MaiDarkScheme,
        typography = MaiTypography,
        content = content,
    )
}
