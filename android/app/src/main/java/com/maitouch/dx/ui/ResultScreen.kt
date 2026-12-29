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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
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
 * Faithful to the web `showResultModal` hero (count-up achievement, rank slam, lamp / AUTOPLAY /
 * NEW RECORD badges, DX SCORE / MAX COMBO / FAST-LATE / CLASSIC cards, judge table) and adds the
 * remaining fields so nothing from the engine snapshot is hidden.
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
        targetValue = if (rankSlam) 1f else 0.35f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "rankSlam",
    )

    MaiBackdrop(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp)) {
                // ------------------------------------------------------------ header hero
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("演奏结算", color = MaiColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "maimai DX Score",
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Black,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "$title · $diffName $levelText",
                            color = MaiColors.TextDim,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(artist, color = MaiColors.TextDim.copy(alpha = 0.75f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    // Rank badge (slam animation)
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                scaleX = rankScale
                                scaleY = rankScale
                                alpha = if (rankSlam) 1f else 0.35f
                            }
                            .clip(RoundedCornerShape(18.dp))
                            .background(Brush.linearGradient(listOf(accent.copy(alpha = 0.45f), Color(0xFF0B1224))))
                            .border(2.dp, accent, RoundedCornerShape(18.dp))
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(
                            sc.rank.ifBlank { "-" },
                            color = Color.White,
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Black,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))

                // ------------------------------------------------------------ achievement hero card
                GlassPanel(modifier = Modifier.fillMaxWidth(), corner = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            fmtAch(achAnim.value.toDouble()),
                            color = Color(0xFFFFF6C2),
                            fontSize = 46.sp,
                            fontWeight = FontWeight.Black,
                            modifier = Modifier.weight(1f),
                        )
                        val lamp = sc.clearLamp
                        if (lamp.isNotBlank() && lamp != "NONE") {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(MaiColors.Gold.copy(alpha = 0.2f))
                                    .border(1.dp, MaiColors.Gold, RoundedCornerShape(50))
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            ) {
                                Text(lamp, color = MaiColors.Gold, fontSize = 15.sp, fontWeight = FontWeight.Black)
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "基础分 ${fmtAch(sc.basePct)} + 绝赞奖励 ${fmtAch(sc.breakBonusPct)}",
                        color = MaiColors.TextDim,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (payload.autoPlay) Badge("AUTOPLAY", MaiColors.Amber)
                        if (payload.isNewRecord) Badge("NEW RECORD!", MaiColors.Pink)
                        if (payload.playbackSpeed != 1.0) Badge("${fmtFixed(payload.playbackSpeed, 2)}x", MaiColors.Purple)
                        if (!payload.completed) Badge("中途结算", MaiColors.TextDim)
                        if (payload.song.chartType == LibrarySong.TYPE_STD) Badge("スタンダード", Color(0xFF3B82F6))
                        if (payload.song.chartType == LibrarySong.TYPE_UTAGE) Badge("宴", Color(0xFFEC4899))
                    }
                }
                Spacer(Modifier.height(10.dp))

                // ------------------------------------------------------------ stat cards (web 4 + remaining ScoreSnapshot fields)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatCard("DX SCORE ${stars(sc.dxStars)}", "${fmtInt(sc.dxScore)} / ${fmtInt(sc.maxDxScore)}", MaiColors.Cyan, Modifier.weight(1f))
                    StatCard("MAX COMBO", "${sc.maxCombo} / ${sc.totalNotes}", MaiColors.Pink, Modifier.weight(1f))
                    StatCard("FAST / LATE", "${sc.fastCount} / ${sc.lateCount}", MaiColors.Amber, Modifier.weight(1f))
                    StatCard("CLASSIC 原始分", fmtInt(sc.classicScore), MaiColors.Green, Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatCard("ACHIEVEMENT SUB 101", fmtAch(sc.achievementSub101), MaiColors.Cyan, Modifier.weight(1f), small = true)
                    StatCard("ACHIEVEMENT SUB 100", fmtAch(sc.achievementSub100), MaiColors.Cyan, Modifier.weight(1f), small = true)
                    StatCard("MAX CLASSIC SCORE", fmtInt(sc.maxClassicScore), MaiColors.Green, Modifier.weight(1f), small = true)
                    StatCard("COMBO / JUDGED", "${sc.combo} / ${sc.judgedNotes}", MaiColors.Amber, Modifier.weight(1f), small = true)
                    StatCard("DX STARS", "✦ × ${sc.dxStars}", MaiColors.Gold, Modifier.weight(1f), small = true)
                    StatCard("TOTAL NOTES", "${sc.totalNotes}", MaiColors.Pink, Modifier.weight(1f), small = true)
                    StatCard("RANK", sc.rank.ifBlank { "-" }, MaiColors.Gold, Modifier.weight(1f), small = true)
                    StatCard("CLEAR LAMP", sc.clearLamp.ifBlank { "-" }, MaiColors.Gold, Modifier.weight(1f), small = true)
                }
                Spacer(Modifier.height(12.dp))

                // ------------------------------------------------------------ judge table
                GlassPanel(modifier = Modifier.fillMaxWidth(), corner = 16.dp, contentPadding = PaddingValues(12.dp)) {
                    Text("判定明细", color = MaiColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    Spacer(Modifier.height(6.dp))
                    JudgeHeaderRow()
                    HorizontalDivider(color = MaiColors.Border, modifier = Modifier.padding(vertical = 4.dp))
                    JudgeRow("TAP", sc.tap)
                    JudgeRow("HOLD", sc.hold)
                    JudgeRow("SLIDE", sc.slide)
                    JudgeRow("TOUCH", sc.touch)
                    JudgeRow("BREAK", sc.brk)
                    HorizontalDivider(color = MaiColors.Border, modifier = Modifier.padding(vertical = 4.dp))
                    JudgeRow("TOTAL", sc.total, bold = true)
                }
                Spacer(Modifier.height(14.dp))

                // ------------------------------------------------------------ actions (web: 再来一局 / 继续练习 / 切换曲目)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MaiPill(
                        "↺ 再来一局",
                        onRetry,
                        accent = MaiColors.Cyan,
                        active = true,
                        fontSize = 14,
                        horizontalPadding = 20.dp,
                        verticalPadding = 11.dp,
                    )
                    MaiPill("继续练习", onContinue, fontSize = 14, horizontalPadding = 20.dp, verticalPadding = 11.dp)
                    MaiPill("切换曲目", onSwitchSong, accent = MaiColors.Pink, fontSize = 14, horizontalPadding = 20.dp, verticalPadding = 11.dp)
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun Badge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.18f))
            .border(1.dp, color.copy(alpha = 0.75f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Black)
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
    GlassPanel(modifier = modifier, corner = 12.dp, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
        Text(label, color = accent, fontSize = if (small) 9.sp else 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Text(value, color = Color.White, fontSize = if (small) 13.sp else 16.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun JudgeHeaderRow() {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("音符类型", color = MaiColors.TextDim, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.4f))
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
        fontSize = 9.sp,
        fontWeight = FontWeight.Black,
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = Modifier.weight(1f),
    )
}

@Composable
private fun JudgeRow(name: String, c: CategoryCounts, bold: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            name,
            color = if (bold) Color.White else MaiColors.Text,
            fontSize = 12.sp,
            fontWeight = if (bold) FontWeight.Black else FontWeight.Bold,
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
        color = if (value > 0) color else MaiColors.TextDim.copy(alpha = 0.55f),
        fontSize = 12.sp,
        fontWeight = if (bold) FontWeight.Black else FontWeight.SemiBold,
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = Modifier.weight(1f),
    )
}
