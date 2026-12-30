package com.maitouch.dx.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maitouch.dx.data.LibrarySong
import com.maitouch.dx.game.CategoryCounts
import com.maitouch.dx.game.ScoreSnapshot
import kotlinx.coroutines.delay

/**
 * Full-field result panel for one run: every [ScoreSnapshot] field is shown —
 * achievement / achievement_sub_101 / achievement_sub_100, base_pct + break_bonus_pct, rank,
 * clear_lamp, combo / max_combo, dx_score / max_dx_score / dx_stars, classic_score /
 * max_classic_score, fast_count / late_count, total_notes / judged_notes and the five
 * CategoryCounts rows (total / tap / hold / slide / touch / brk).
 *
 * Layout (Impeccable pass):
 *  - wide (landscape / tablet): a two-column "score card" — left: song header, rank badge hero
 *    (slam animation) with the animated achievement count-up and badges, then the three actions;
 *    right: primary stat cards (2×2), the remaining eight sub-cards in a label-safe grid, and the
 *    judge table. Both columns scroll independently on short screens.
 *  - narrow: the same blocks stack in a single scrolling column (max 720 dp wide).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResultScreen(
    payload: ResultPayload,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    onSwitchSong: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sc = payload.score
    val info = payload.chartInfo
    val title = info?.title?.takeIf { it.isNotBlank() } ?: payload.song.title
    val artist = info?.artist?.takeIf { it.isNotBlank() } ?: payload.song.artist
    val diffName = info?.difficultyName?.takeIf { it.isNotBlank() }
        ?: payload.song.level(payload.diffSlot)?.name ?: "MASTER"
    val levelText = info?.level?.takeIf { it.isNotBlank() }
        ?: payload.song.level(payload.diffSlot)?.level ?: "?"
    val accent = Color(SongSelectCatalog.accentColor(payload.song, payload.diffSlot))
    val rankColor = rankAccent(sc.rank)

    // Achievement count-up (web: 780 ms cubic ease-out) then the rank slam.
    val achAnim = remember(payload) { Animatable(0f) }
    var rankSlam by remember(payload) { mutableStateOf(false) }
    LaunchedEffect(payload) {
        rankSlam = false
        achAnim.snapTo(0f)
        achAnim.animateTo(sc.achievement.toFloat(), animationSpec = tween(780, easing = FastOutSlowInEasing))
        rankSlam = true
    }
    val rankScale by animateFloatAsState(
        targetValue = if (rankSlam) 1f else 0.42f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "rankSlam",
    )
    val rankAlpha by animateFloatAsState(
        targetValue = if (rankSlam) 1f else 0f,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "rankAlpha",
    )

    MaiBackdrop(Modifier.fillMaxSize().safeDrawingPadding()) {
        BoxWithConstraints(modifier = modifier.fillMaxSize()) {
            val wide = maxWidth >= 820.dp && maxWidth > maxHeight * 1.05f
            if (wide) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = MaiSpace.xxl, vertical = MaiSpace.lg),
                    horizontalArrangement = Arrangement.spacedBy(MaiSpace.lg),
                ) {
                    Column(
                        modifier = Modifier.weight(0.95f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(MaiSpace.lg),
                    ) {
                        ResultHero(
                            title = title,
                            artist = artist,
                            diffName = diffName,
                            levelText = levelText,
                            sc = sc,
                            payload = payload,
                            accent = accent,
                            rankColor = rankColor,
                            achValue = achAnim.value,
                            rankScale = rankScale,
                            rankAlpha = rankAlpha,
                        )
                        ResultActions(onRetry, onContinue, onSwitchSong)
                    }
                    Column(
                        modifier = Modifier.weight(1.05f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(MaiSpace.md),
                    ) {
                        StatGrid(sc)
                        JudgeTable(sc)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = MaiSpace.lg, vertical = MaiSpace.md),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
                        verticalArrangement = Arrangement.spacedBy(MaiSpace.md),
                    ) {
                        ResultHero(
                            title = title,
                            artist = artist,
                            diffName = diffName,
                            levelText = levelText,
                            sc = sc,
                            payload = payload,
                            accent = accent,
                            rankColor = rankColor,
                            achValue = achAnim.value,
                            rankScale = rankScale,
                            rankAlpha = rankAlpha,
                        )
                        StatGrid(sc)
                        JudgeTable(sc)
                        ResultActions(onRetry, onContinue, onSwitchSong)
                    }
                }
            }
        }
    }
}

// ==========================================================================================
// Hero: song header + rank badge + achievement count-up + badges
// ==========================================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultHero(
    title: String,
    artist: String,
    diffName: String,
    levelText: String,
    sc: ScoreSnapshot,
    payload: ResultPayload,
    accent: Color,
    rankColor: Color,
    achValue: Float,
    rankScale: Float,
    rankAlpha: Float,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MaiSpace.md)) {
        Column {
            Text("演奏结算", color = MaiColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.4.sp)
            Spacer(Modifier.height(3.dp))
            Text("maimai DX Score", color = MaiColors.Text, fontSize = 24.sp, fontWeight = FontWeight.Black, letterSpacing = 0.1.sp, lineHeight = 30.sp)
            Spacer(Modifier.height(5.dp))
            Text(
                "$title · $diffName $levelText",
                color = MaiColors.TextDim,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(artist, color = MaiColors.TextFaint, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        GlassPanel(
            modifier = Modifier.fillMaxWidth(),
            corner = MaiRadius.xl,
            tint = MaiColors.Panel.copy(alpha = 0.90f),
            contentPadding = PaddingValues(MaiSpace.lg),
            borderColor = accent.copy(alpha = 0.30f),
            elevation = 20.dp,
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val narrow = maxWidth < 420.dp
                val badgeSize = if (narrow) 96.dp else 124.dp
                val achSize = if (narrow) 30.sp else 40.sp
                val rankText = sc.rank.ifBlank { "-" }
                val rankSize = when {
                    rankText.length >= 4 -> if (narrow) 30.sp else 42.sp
                    narrow -> 38.sp
                    else -> 52.sp
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (narrow) MaiSpace.md else MaiSpace.lg),
                ) {
                    // ---- rank badge (slam animation: scale + alpha)
                    Box(
                        modifier = Modifier
                            .size(badgeSize)
                            .graphicsLayer {
                                scaleX = rankScale
                                scaleY = rankScale
                                alpha = rankAlpha
                            }
                            .clip(RoundedCornerShape(MaiRadius.hero))
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        lerp(rankColor, Color.White, 0.06f).copy(alpha = 0.48f),
                                        MaiColors.PanelHi.copy(alpha = 0.92f),
                                    ),
                                ),
                            )
                            .border(2.dp, lerp(rankColor, Color.White, 0.12f), RoundedCornerShape(MaiRadius.hero)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("RANK", color = rankColor.copy(alpha = 0.92f), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                            Text(
                                rankText,
                                color = Color.White,
                                fontSize = rankSize,
                                fontWeight = FontWeight.Black,
                                letterSpacing = (-0.5).sp,
                                maxLines = 1,
                            )
                        }
                    }
                    // ---- achievement count-up + lamp
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            fmtAch(achValue.toDouble()),
                            color = Color(0xFFFFF3C4),
                            fontSize = achSize,
                            lineHeight = (achSize.value * 1.12f).sp,
                            fontWeight = FontWeight.Black,
                            style = MaiType.Numeric,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "基础分 ${fmtAch(sc.basePct)} + 绝赞奖励 ${fmtAch(sc.breakBonusPct)}",
                            color = MaiColors.TextDim,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val lamp = sc.clearLamp
                        if (lamp.isNotBlank() && lamp != "NONE") {
                            Spacer(Modifier.height(MaiSpace.sm))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(MaiColors.Gold.copy(alpha = 0.16f))
                                    .border(1.dp, MaiColors.Gold.copy(alpha = 0.8f), RoundedCornerShape(50))
                                    .padding(horizontal = 14.dp, vertical = 5.dp),
                            ) {
                                Text(lamp, color = MaiColors.Gold, fontSize = 15.sp, fontWeight = FontWeight.Black, letterSpacing = 0.5.sp)
                            }
                        }
                    }
                }
            }
            val hasBadges = payload.autoPlay || payload.isNewRecord || payload.playbackSpeed != 1.0 ||
                !payload.completed || payload.song.chartType == LibrarySong.TYPE_STD || payload.song.chartType == LibrarySong.TYPE_UTAGE
            if (hasBadges) {
                Spacer(Modifier.height(MaiSpace.md))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (payload.autoPlay) Badge("AUTOPLAY", MaiColors.Amber)
                    if (payload.isNewRecord) Badge("NEW RECORD!", MaiColors.Pink)
                    if (payload.playbackSpeed != 1.0) Badge("${fmtFixed(payload.playbackSpeed, 2)}x", MaiColors.Purple)
                    if (!payload.completed) Badge("中途结算", MaiColors.TextDim)
                    if (payload.song.chartType == LibrarySong.TYPE_STD) Badge("スタンダード", Color(0xFF3B82F6))
                    if (payload.song.chartType == LibrarySong.TYPE_UTAGE) Badge("宴", Color(0xFFEC4899))
                }
            }
        }
    }
}

// ==========================================================================================
// Stat grid: 4 primary cards (2×2) + 8 detail cards in a label-safe grid
// ==========================================================================================

@Composable
private fun StatGrid(sc: ScoreSnapshot) {
    Column(verticalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
        Column(verticalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
            val primary = listOf(
                Triple("DX SCORE ${stars(sc.dxStars)}", "${fmtInt(sc.dxScore)} / ${fmtInt(sc.maxDxScore)}", MaiColors.Cyan),
                Triple("MAX COMBO", "${sc.maxCombo} / ${sc.totalNotes}", MaiColors.Pink),
                Triple("FAST / LATE", "${sc.fastCount} / ${sc.lateCount}", MaiColors.Amber),
                Triple("CLASSIC 原始分", fmtInt(sc.classicScore), MaiColors.Green),
            )
            primary.chunked(2).forEach { row ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
                    row.forEach { (label, value, color) ->
                        StatCard(label, value, color, Modifier.weight(1f))
                    }
                    repeat(2 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // 3 columns when there is room so long labels ("ACHIEVEMENT SUB 101") never truncate.
            val cols = if (maxWidth >= 520.dp) 3 else 2
            val detail = listOf(
                Triple("ACHIEVEMENT SUB 101", fmtAch(sc.achievementSub101), MaiColors.Cyan),
                Triple("ACHIEVEMENT SUB 100", fmtAch(sc.achievementSub100), MaiColors.Cyan),
                Triple("MAX CLASSIC SCORE", fmtInt(sc.maxClassicScore), MaiColors.Green),
                Triple("COMBO / JUDGED", "${sc.combo} / ${sc.judgedNotes}", MaiColors.Amber),
                Triple("DX STARS", "✦ × ${sc.dxStars}", MaiColors.Gold),
                Triple("TOTAL NOTES", "${sc.totalNotes}", MaiColors.Pink),
                Triple("RANK", sc.rank.ifBlank { "-" }, MaiColors.Gold),
                Triple("CLEAR LAMP", sc.clearLamp.ifBlank { "-" }, MaiColors.Gold),
            )
            Column(verticalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
                detail.chunked(cols).forEach { row ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
                        row.forEach { (label, value, color) ->
                            StatCard(label, value, color, Modifier.weight(1f), small = true)
                        }
                        repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Badge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.7f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 0.3.sp)
    }
}

@Composable
private fun StatCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
    small: Boolean = false,
) {
    GlassPanel(
        modifier = modifier,
        corner = MaiRadius.md,
        tint = MaiColors.Panel.copy(alpha = 0.86f),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = if (small) 8.dp else 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(if (small) 24.dp else 30.dp)
                    .clip(RoundedCornerShape(50))
                    .background(accent),
            )
            Spacer(Modifier.width(MaiSpace.sm))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    label,
                    color = accent,
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    value,
                    color = MaiColors.Text,
                    fontSize = if (small) 14.sp else 17.sp,
                    fontWeight = FontWeight.Black,
                    style = MaiType.Numeric,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ==========================================================================================
// Judge breakdown
// ==========================================================================================

@Composable
private fun JudgeTable(sc: ScoreSnapshot) {
    GlassPanel(
        modifier = Modifier.fillMaxWidth(),
        corner = MaiRadius.lg,
        tint = MaiColors.Panel.copy(alpha = 0.88f),
        contentPadding = PaddingValues(horizontal = MaiSpace.lg, vertical = MaiSpace.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
            SectionLabel("判定明细")
            Spacer(Modifier.weight(1f))
            Text(
                "${sc.totalNotes} NOTES",
                color = MaiColors.TextFaint,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                style = MaiType.Numeric,
            )
        }
        Spacer(Modifier.height(MaiSpace.xs))
        JudgeHeaderRow()
        MaiDivider(modifier = Modifier.padding(vertical = 2.dp))
        JudgeRow("TAP", sc.tap)
        JudgeRow("HOLD", sc.hold)
        JudgeRow("SLIDE", sc.slide)
        JudgeRow("TOUCH", sc.touch)
        JudgeRow("BREAK", sc.brk)
        MaiDivider(modifier = Modifier.padding(vertical = 2.dp))
        JudgeRow("TOTAL", sc.total, bold = true)
    }
}

@Composable
private fun JudgeHeaderRow() {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("音符类型", color = MaiColors.TextFaint, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.4f))
        JudgeHeaderCell("CRITICAL", MaiColors.Gold)
        JudgeHeaderCell("PERFECT", MaiColors.Amber)
        JudgeHeaderCell("GREAT", MaiColors.Pink)
        JudgeHeaderCell("GOOD", MaiColors.Green)
        JudgeHeaderCell("MISS", MaiColors.Red)
    }
}

@Composable
private fun RowScope.JudgeHeaderCell(text: String, color: Color) {
    Text(
        text,
        color = color,
        fontSize = 10.sp,
        fontWeight = FontWeight.Black,
        letterSpacing = 0.3.sp,
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = Modifier.weight(1f),
    )
}

@Composable
private fun JudgeRow(name: String, c: CategoryCounts, bold: Boolean = false) {
    val rowModifier = if (bold) {
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MaiRadius.xs))
            .background(MaiColors.Cyan.copy(alpha = 0.07f))
            .padding(horizontal = 2.dp, vertical = 6.dp)
    } else {
        Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 5.dp)
    }
    Row(modifier = rowModifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            name,
            color = if (bold) MaiColors.Text else MaiColors.TextDim,
            fontSize = 12.sp,
            fontWeight = if (bold) FontWeight.Black else FontWeight.SemiBold,
            letterSpacing = 0.4.sp,
            modifier = Modifier.weight(1.4f),
        )
        JudgeCell(c.critical, MaiColors.Gold, bold)
        JudgeCell(c.perfect, MaiColors.Amber, bold)
        JudgeCell(c.great, MaiColors.Pink, bold)
        JudgeCell(c.good, MaiColors.Green, bold)
        JudgeCell(c.miss, MaiColors.Red, bold)
    }
}

@Composable
private fun RowScope.JudgeCell(value: Int, color: Color, bold: Boolean) {
    Text(
        value.toString(),
        color = if (value > 0) color else MaiColors.TextFaint.copy(alpha = 0.6f),
        fontSize = 12.sp,
        fontWeight = if (bold) FontWeight.Black else FontWeight.SemiBold,
        style = MaiType.Numeric,
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = Modifier.weight(1f),
    )
}

// ==========================================================================================
// Actions: 再来一局 (primary) / 继续练习 / 切换曲目
// ==========================================================================================

@Composable
private fun ResultActions(onRetry: () -> Unit, onContinue: () -> Unit, onSwitchSong: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MaiButton(
            "↺ 再来一局", onRetry,
            accent = MaiColors.Cyan, style = MaiButtonStyle.Primary,
            modifier = Modifier.weight(1.2f), height = 48.dp, fontSize = 14,
        )
        MaiButton(
            "继续练习", onContinue,
            accent = MaiColors.Cyan, style = MaiButtonStyle.Tonal,
            modifier = Modifier.weight(1f), height = 48.dp, fontSize = 14,
        )
        MaiButton(
            "切换曲目", onSwitchSong,
            accent = MaiColors.Pink, style = MaiButtonStyle.Tonal,
            modifier = Modifier.weight(1f), height = 48.dp, fontSize = 14,
        )
    }
}
