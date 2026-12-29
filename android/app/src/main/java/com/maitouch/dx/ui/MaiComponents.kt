package com.maitouch.dx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun MaiBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(MaiColors.BgTop, MaiColors.BgBottom))),
        content = content,
    )
}

/** Frosted glass panel used for cards, dialogs and toolbars. */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    corner: Dp = 18.dp,
    tint: Color = MaiColors.Panel.copy(alpha = 0.88f),
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(corner)
    Column(
        modifier = modifier
            .clip(shape)
            .background(tint)
            .border(1.dp, MaiColors.Border, shape)
            .padding(contentPadding),
        content = content,
    )
}

/** Small filled pill button (Activate / normal states). */
@Composable
fun MaiPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = MaiColors.Cyan,
    active: Boolean = false,
    enabled: Boolean = true,
    horizontalPadding: Dp = 14.dp,
    verticalPadding: Dp = 8.dp,
    fontSize: Int = 13,
) {
    val shape = RoundedCornerShape(50)
    val bg = when {
        !enabled -> Color(0x14FFFFFF)
        active -> accent.copy(alpha = 0.22f)
        else -> Color(0x12FFFFFF)
    }
    val border = when {
        !enabled -> Color(0x18FFFFFF)
        active -> accent.copy(alpha = 0.85f)
        else -> MaiColors.Border
    }
    val fg = when {
        !enabled -> MaiColors.TextDim.copy(alpha = 0.5f)
        active -> accent
        else -> MaiColors.Text
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = fontSize.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.padding(top = 4.dp, bottom = 2.dp),
        color = MaiColors.Cyan,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
    )
}

@Composable
fun MaiSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                color = MaiColors.Text,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(text = valueText, color = MaiColors.Cyan, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps.coerceAtLeast(0),
            colors = SliderDefaults.colors(
                thumbColor = MaiColors.Cyan,
                activeTrackColor = MaiColors.Cyan.copy(alpha = 0.85f),
                inactiveTrackColor = Color(0x33FFFFFF),
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        )
    }
}

@Composable
fun MaiSwitchRow(
    label: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, color = MaiColors.Text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF04121E),
                checkedTrackColor = MaiColors.Cyan,
                uncheckedThumbColor = MaiColors.TextDim,
                uncheckedTrackColor = Color(0x33FFFFFF),
                uncheckedBorderColor = MaiColors.Border,
            ),
        )
    }
}

fun fmtTime(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0.0) return "0:00"
    val total = seconds.toInt()
    return "%d:%02d".format(Locale.ROOT, total / 60, total % 60)
}

fun fmtAch(value: Double): String = String.format(Locale.ROOT, "%.4f%%", value)

fun fmtAch1(value: Double): String = String.format(Locale.ROOT, "%.1f%%", value)

fun fmtInt(n: Int): String = String.format(Locale.ROOT, "%,d", n)

fun fmtInt(n: Long): String = String.format(Locale.ROOT, "%,d", n)

fun fmtFixed(value: Double, digits: Int): String = String.format(Locale.ROOT, "%.${digits}f", value)

/** `String(stars repeated)` helper for DX Score stars. */
fun stars(count: Int): String = "✦".repeat(count.coerceIn(0, 5))
