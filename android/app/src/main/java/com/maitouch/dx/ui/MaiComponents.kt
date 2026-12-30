package com.maitouch.dx.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * App canvas: ink-navy vertical gradient + two static ambient glows (cyan top-left, pink
 * bottom-right — the Maicity signature). Drawn in one DrawScope pass, no animated layers.
 */
@Composable
fun MaiBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(Brush.verticalGradient(listOf(MaiColors.BgTop, MaiColors.BgBottom)))
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(MaiColors.Cyan.copy(alpha = 0.13f), Color.Transparent),
                        center = Offset(size.width * 0.06f, -size.height * 0.04f),
                        radius = size.width * 0.52f,
                    ),
                )
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(MaiColors.Pink.copy(alpha = 0.10f), Color.Transparent),
                        center = Offset(size.width * 0.98f, size.height * 1.02f),
                        radius = size.width * 0.46f,
                    ),
                )
            },
        content = content,
    )
}

/**
 * Solid surface panel. Depth comes from a hairline border + a faint top sheen instead of
 * translucent "glass" stacking; pass [elevation] > 0 only for floating/hero surfaces.
 */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    corner: Dp = MaiRadius.lg,
    tint: Color = MaiColors.Panel.copy(alpha = 0.88f),
    contentPadding: PaddingValues = PaddingValues(MaiSpace.lg),
    borderColor: Color = MaiColors.Border,
    elevation: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(corner)
    val outer = if (elevation > 0.dp) {
        modifier.shadow(
            elevation = elevation,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = 0.55f),
            spotColor = Color.Black.copy(alpha = 0.6f),
        )
    } else {
        modifier
    }
    Column(
        modifier = outer
            .clip(shape)
            .background(tint)
            .drawBehind {
                drawRect(
                    Brush.verticalGradient(
                        colors = listOf(Color.White.copy(alpha = 0.05f), Color.Transparent),
                        startY = 0f,
                        endY = size.height * 0.42f,
                    ),
                )
            }
            .border(1.dp, borderColor, shape)
            .padding(contentPadding),
        content = content,
    )
}

/** Tactile press-scale modifier shared by pills and buttons. */
@Composable
fun Modifier.maiPressScale(
    interaction: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = MaiMotion.PressScale,
): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "maiPressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Toggle / filter pill. Inactive: neutral hairline surface. Active: tinted with the accent,
 * animated colour + press scale. Used for chips, toggles and compact transport buttons.
 */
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
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(50)
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> Color(0x0AFFFFFF)
            active -> accent.copy(alpha = 0.18f)
            else -> Color(0x0EFFFFFF)
        },
        animationSpec = tween(MaiMotion.Quick),
        label = "pillBg",
    )
    val border by animateColorAsState(
        targetValue = when {
            !enabled -> MaiColors.Hairline
            active -> accent.copy(alpha = 0.78f)
            else -> MaiColors.Border
        },
        animationSpec = tween(MaiMotion.Quick),
        label = "pillBorder",
    )
    val fg by animateColorAsState(
        targetValue = when {
            !enabled -> MaiColors.TextFaint.copy(alpha = 0.6f)
            active -> accent
            else -> MaiColors.Text
        },
        animationSpec = tween(MaiMotion.Quick),
        label = "pillFg",
    )
    Box(
        modifier = modifier
            .maiPressScale(interaction, enabled)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = enabled,
                onClick = onClick,
            )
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

/** Visual weight of a [MaiButton]. */
enum class MaiButtonStyle {
    /** Filled accent gradient + ink text — one per view, for the single most likely action. */
    Primary,

    /** Tinted surface + accent text — secondary actions. */
    Tonal,

    /** Hairline outline on the canvas — neutral actions. */
    Outline,

    /** Text-only. */
    Quiet,
}

/** Rectangular action button with a fixed height so button rows align across screens. */
@Composable
fun MaiButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = MaiColors.Cyan,
    style: MaiButtonStyle = MaiButtonStyle.Tonal,
    enabled: Boolean = true,
    height: Dp = 44.dp,
    fontSize: Int = 14,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(MaiRadius.md)
    val bgColor by animateColorAsState(
        targetValue = when {
            !enabled -> Color(0x0AFFFFFF)
            style == MaiButtonStyle.Tonal -> accent.copy(alpha = 0.16f)
            style == MaiButtonStyle.Outline -> MaiColors.PanelHi.copy(alpha = 0.62f)
            style == MaiButtonStyle.Quiet -> Color.Transparent
            else -> Color(0x14FFFFFF)
        },
        animationSpec = tween(MaiMotion.Quick),
        label = "btnBg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            !enabled -> MaiColors.Hairline
            style == MaiButtonStyle.Tonal -> accent.copy(alpha = 0.42f)
            style == MaiButtonStyle.Outline -> MaiColors.BorderStrong
            style == MaiButtonStyle.Quiet -> Color.Transparent
            else -> Color.Transparent
        },
        animationSpec = tween(MaiMotion.Quick),
        label = "btnBorder",
    )
    val fg by animateColorAsState(
        targetValue = when {
            !enabled -> MaiColors.TextFaint.copy(alpha = 0.7f)
            style == MaiButtonStyle.Primary -> MaiColors.Ink
            style == MaiButtonStyle.Tonal -> accent
            style == MaiButtonStyle.Quiet -> MaiColors.TextDim
            else -> MaiColors.Text
        },
        animationSpec = tween(MaiMotion.Quick),
        label = "btnFg",
    )
    val primaryBrush = Brush.horizontalGradient(
        listOf(lerp(accent, Color.White, 0.10f), lerp(accent, MaiColors.Pink, 0.55f)),
    )
    Box(
        modifier = modifier
            .maiPressScale(interaction, enabled, pressedScale = 0.97f)
            .height(height)
            .clip(shape)
            .then(
                if (style == MaiButtonStyle.Primary && enabled) {
                    Modifier.background(primaryBrush)
                } else {
                    Modifier.background(bgColor)
                },
            )
            .border(1.dp, borderColor, shape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = MaiSpace.md),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = fontSize.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Tiny metadata chip (BGA / 本地 / version tags). Minimum type size is 10 sp. */
@Composable
fun TagChip(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.30f), RoundedCornerShape(5.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp,
            maxLines = 1,
        )
    }
}

/** Small status dot (legend / inline status). */
@Composable
fun MaiDot(color: Color, modifier: Modifier = Modifier, size: Dp = 6.dp) {
    Box(
        modifier = modifier
            .width(size)
            .height(size)
            .clip(RoundedCornerShape(50))
            .background(color),
    )
}

/** Section caption: 3 dp accent tick + tracked small caps. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, color: Color = MaiColors.Cyan) {
    Row(
        modifier = modifier.padding(top = MaiSpace.xxs, bottom = MaiSpace.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(11.dp)
                .clip(RoundedCornerShape(50))
                .background(color),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Hairline divider. */
@Composable
fun MaiDivider(modifier: Modifier = Modifier, color: Color = MaiColors.Hairline) {
    Box(modifier = modifier.fillMaxWidth().height(1.dp).background(color))
}

/**
 * Labeled slider row: label left, live value in a tinted tabular chip right, slider below.
 * Keeps the Material slider for accessibility (touch target, keyboard) but re-tints it.
 */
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm),
        ) {
            Text(
                text = label,
                color = MaiColors.Text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaiColors.Cyan.copy(alpha = 0.12f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            ) {
                Text(
                    text = valueText,
                    color = MaiColors.Cyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    style = MaiType.Numeric,
                    maxLines = 1,
                )
            }
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps.coerceAtLeast(0),
            colors = SliderDefaults.colors(
                thumbColor = MaiColors.Cyan,
                activeTrackColor = MaiColors.Cyan.copy(alpha = 0.9f),
                inactiveTrackColor = MaiColors.PanelLift,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        )
    }
}

/** Toggle row: whole row is tappable, tinted track when on, label weight shifts with state. */
@Composable
fun MaiSwitchRow(
    label: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit,
) {
    val bg by animateColorAsState(
        targetValue = if (checked) MaiColors.Cyan.copy(alpha = 0.08f) else Color.Transparent,
        animationSpec = tween(MaiMotion.Quick),
        label = "switchRowBg",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MaiRadius.sm))
            .background(bg)
            .clickable { onChange(!checked) }
            .padding(horizontal = MaiSpace.sm, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = if (checked) MaiColors.Text else MaiColors.TextDim,
            fontSize = 13.sp,
            fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaiColors.Ink,
                checkedTrackColor = MaiColors.Cyan,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = MaiColors.TextDim,
                uncheckedTrackColor = MaiColors.PanelLift,
                uncheckedBorderColor = MaiColors.BorderStrong,
            ),
        )
    }
}

/** Single text-field treatment used by search, remote URL and the import textarea. */
@Composable
fun MaiTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    trailing: (@Composable () -> Unit)? = null,
    shape: RoundedCornerShape = RoundedCornerShape(MaiRadius.md),
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        singleLine = singleLine,
        placeholder = {
            Text(
                text = placeholder,
                color = MaiColors.TextFaint,
                fontSize = 13.sp,
                maxLines = if (singleLine) 1 else 3,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingIcon = trailing,
        textStyle = TextStyle(color = MaiColors.Text, fontSize = 14.sp),
        keyboardOptions = keyboardOptions,
        shape = shape,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaiColors.Cyan,
            unfocusedBorderColor = MaiColors.Border,
            disabledBorderColor = MaiColors.Hairline,
            cursorColor = MaiColors.Cyan,
            focusedContainerColor = MaiColors.PanelHi.copy(alpha = 0.62f),
            unfocusedContainerColor = MaiColors.Panel.copy(alpha = 0.72f),
            focusedPlaceholderColor = MaiColors.TextFaint,
            unfocusedPlaceholderColor = MaiColors.TextFaint,
            focusedTextColor = MaiColors.Text,
            unfocusedTextColor = MaiColors.Text,
        ),
    )
}

/**
 * Segmented control: a recessed track with a solid accent indicator that slides between
 * options via animated colours. Horizontally scrollable when there are many / long options.
 */
@Composable
fun <T> MaiSegmentedRow(
    items: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = MaiColors.Cyan,
    scrollable: Boolean = true,
    itemHorizontalPadding: Dp = 12.dp,
) {
    val track = RoundedCornerShape(MaiRadius.md)
    val rowModifier = modifier
        .fillMaxWidth()
        .clip(track)
        .background(MaiColors.Panel.copy(alpha = 0.74f))
        .border(1.dp, MaiColors.Border, track)
        .padding(3.dp)
        .then(if (scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { item ->
            val active = item == selected
            val bg by animateColorAsState(
                targetValue = if (active) accent else Color.Transparent,
                animationSpec = tween(MaiMotion.Standard, easing = MaiMotion.Emphasized),
                label = "segBg",
            )
            val fg by animateColorAsState(
                targetValue = if (active) MaiColors.Ink else MaiColors.TextDim,
                animationSpec = tween(MaiMotion.Quick),
                label = "segFg",
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(MaiRadius.sm))
                    .background(bg)
                    .clickable { onSelect(item) }
                    .padding(horizontal = itemHorizontalPadding, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label(item),
                    color = fg,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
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
