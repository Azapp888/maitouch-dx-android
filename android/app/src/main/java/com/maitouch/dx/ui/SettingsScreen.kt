package com.maitouch.dx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maitouch.dx.data.CenterDisplayMode
import com.maitouch.dx.data.PlayerSettings
import kotlin.math.roundToInt

/**
 * Every field of [PlayerSettings] (src/types.ts DEFAULT_SETTINGS) with the same ranges as the
 * web settings modal:
 *  - note_speed 1..15 / touch_speed 1..15 (step 0.25), playback_speed 0.25..1.5 (step 0.05)
 *  - offset_a_ms -300..300 (step 5), offset_b_ms -150..150 (step 2)
 *  - note_scale 0.75..1.40 (step 0.05), bg_dim 0.1..0.95 (step 0.05), center_display 4 modes
 *  - toggles: auto_play, h_mirror, v_mirror, show_sensors, show_fast_late, show_touch_points,
 *    show_bga, show_fps
 *  - vols: vol_bgm, vol_answer, vol_judge, vol_slide (0..1 step 0.05)
 *  - remote_library_url (with fetch index + reload bundled catalog actions)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: PlayerSettings,
    busy: String?,
    onUpdate: ((PlayerSettings) -> PlayerSettings) -> Unit,
    onReset: () -> Unit,
    onFetchRemote: (String, (Int) -> Unit) -> Unit,
    onReloadCatalog: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var urlText by remember { mutableStateOf(settings.remoteLibraryUrl) }
    var remoteStatus by remember { mutableStateOf<String?>(null) }

    MaiBackdrop(modifier = modifier.fillMaxSize().safeDrawingPadding()) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp)) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("演奏与判定设置", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Black)
                    Text("所有修改即时生效并保存", color = MaiColors.TextDim, fontSize = 11.sp)
                }
                MaiPill("恢复默认", onReset, accent = MaiColors.Amber, fontSize = 12)
                MaiPill("✓ 完成", onClose, accent = MaiColors.Cyan, active = true, fontSize = 13)
            }
            Spacer(Modifier.height(8.dp))

            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {

                    // --------------------------------------------------- speed & timing
                    GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
                        SectionLabel("流速 · 偏移 · 画面")
                        MaiSliderRow(
                            label = "外圈流速 (Note Speed)",
                            valueText = fmtFixed(settings.noteSpeed, 2),
                            value = settings.noteSpeed.toFloat(),
                            range = 1f..15f,
                            steps = stepsFor(1f, 15f, 0.25f),
                            onValueChange = { v -> onUpdate { it.copy(noteSpeed = v.toDouble().roundTo2()) } },
                        )
                        MaiSliderRow(
                            label = "内屏触控流速 (Touch Speed)",
                            valueText = fmtFixed(settings.touchSpeed, 2),
                            value = settings.touchSpeed.toFloat(),
                            range = 1f..15f,
                            steps = stepsFor(1f, 15f, 0.25f),
                            onValueChange = { v -> onUpdate { it.copy(touchSpeed = v.toDouble().roundTo2()) } },
                        )
                        MaiSliderRow(
                            label = "播放倍速 (Playback Speed)",
                            valueText = "${fmtFixed(settings.playbackSpeed, 2)}x",
                            value = settings.playbackSpeed.toFloat(),
                            range = 0.25f..1.5f,
                            steps = stepsFor(0.25f, 1.5f, 0.05f),
                            onValueChange = { v -> onUpdate { it.copy(playbackSpeed = (v.toDouble() * 100).roundToInt() / 100.0) } },
                        )
                        MaiSliderRow(
                            label = "Timing A 视觉/音画偏移 (ms)",
                            valueText = "${settings.offsetAMs} ms",
                            value = settings.offsetAMs.toFloat(),
                            range = -300f..300f,
                            steps = stepsFor(-300f, 300f, 5f),
                            onValueChange = { v -> onUpdate { it.copy(offsetAMs = (v / 5f).roundToInt() * 5) } },
                        )
                        MaiSliderRow(
                            label = "Timing B 判定窗口偏移 (ms)",
                            valueText = "${settings.offsetBMs} ms",
                            value = settings.offsetBMs.toFloat(),
                            range = -150f..150f,
                            steps = stepsFor(-150f, 150f, 2f),
                            onValueChange = { v -> onUpdate { it.copy(offsetBMs = (v / 2f).roundToInt() * 2) } },
                        )
                        MaiSliderRow(
                            label = "音符大小 (Note Size)",
                            valueText = "${fmtFixed(settings.noteScale, 2)}x",
                            value = settings.noteScale.toFloat(),
                            range = 0.75f..1.40f,
                            steps = stepsFor(0.75f, 1.40f, 0.05f),
                            onValueChange = { v -> onUpdate { it.copy(noteScale = ((v.toDouble() * 20).roundToInt() / 20.0)) } },
                        )
                        MaiSliderRow(
                            label = "背景压暗 (BG Dim)",
                            valueText = "${(settings.bgDim * 100).roundToInt()}%",
                            value = settings.bgDim.toFloat(),
                            range = 0.10f..0.95f,
                            steps = stepsFor(0.10f, 0.95f, 0.05f),
                            onValueChange = { v -> onUpdate { it.copy(bgDim = ((v.toDouble() * 20).roundToInt() / 20.0)) } },
                        )
                        Spacer(Modifier.height(4.dp))
                        Text("圆心显示模式", color = MaiColors.Text, fontSize = 14.sp)
                        Spacer(Modifier.height(4.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CenterDisplayOption(CenterDisplayMode.ACH_ADD, "达成率 (0% → 101%)", settings.centerDisplay, onUpdate)
                            CenterDisplayOption(CenterDisplayMode.ACH_SUB_101, "倒扣理论值 (101% →)", settings.centerDisplay, onUpdate)
                            CenterDisplayOption(CenterDisplayMode.COMBO, "连击数 (Combo)", settings.centerDisplay, onUpdate)
                            CenterDisplayOption(CenterDisplayMode.DX_SCORE, "DX Score ✦", settings.centerDisplay, onUpdate)
                        }
                    }

                    // --------------------------------------------------- toggles
                    GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
                        SectionLabel("显示与游玩开关")
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                MaiSwitchRow("AutoPlay 看谱", settings.autoPlay) { v -> onUpdate { it.copy(autoPlay = v) } }
                                MaiSwitchRow("水平镜像 (H-Mirror)", settings.hMirror) { v -> onUpdate { it.copy(hMirror = v) } }
                                MaiSwitchRow("垂直镜像 (V-Mirror)", settings.vMirror) { v -> onUpdate { it.copy(vMirror = v) } }
                                MaiSwitchRow("显示 34 触控分区", settings.showSensors) { v -> onUpdate { it.copy(showSensors = v) } }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                MaiSwitchRow("显示 FAST / LATE", settings.showFastLate) { v -> onUpdate { it.copy(showFastLate = v) } }
                                MaiSwitchRow("显示触控落点", settings.showTouchPoints) { v -> onUpdate { it.copy(showTouchPoints = v) } }
                                MaiSwitchRow("显示 BGA 视频", settings.showBga) { v -> onUpdate { it.copy(showBga = v) } }
                                MaiSwitchRow("显示实时帧率 (FPS)", settings.showFps) { v -> onUpdate { it.copy(showFps = v) } }
                            }
                        }
                    }

                    // --------------------------------------------------- volumes
                    GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
                        SectionLabel("音量")
                        MaiSliderRow(
                            label = "音乐 BGM",
                            valueText = "${(settings.volBgm * 100).roundToInt()}%",
                            value = settings.volBgm.toFloat(),
                            range = 0f..1f,
                            steps = stepsFor(0f, 1f, 0.05f),
                            onValueChange = { v -> onUpdate { it.copy(volBgm = ((v.toDouble() * 20).roundToInt() / 20.0)) } },
                        )
                        MaiSliderRow(
                            label = "Answer 节拍音",
                            valueText = "${(settings.volAnswer * 100).roundToInt()}%",
                            value = settings.volAnswer.toFloat(),
                            range = 0f..1f,
                            steps = stepsFor(0f, 1f, 0.05f),
                            onValueChange = { v -> onUpdate { it.copy(volAnswer = ((v.toDouble() * 20).roundToInt() / 20.0)) } },
                        )
                        MaiSliderRow(
                            label = "打击与绝赞音效",
                            valueText = "${(settings.volJudge * 100).roundToInt()}%",
                            value = settings.volJudge.toFloat(),
                            range = 0f..1f,
                            steps = stepsFor(0f, 1f, 0.05f),
                            onValueChange = { v -> onUpdate { it.copy(volJudge = ((v.toDouble() * 20).roundToInt() / 20.0)) } },
                        )
                        MaiSliderRow(
                            label = "Slide 星星滑条音效",
                            valueText = "${(settings.volSlide * 100).roundToInt()}%",
                            value = settings.volSlide.toFloat(),
                            range = 0f..1f,
                            steps = stepsFor(0f, 1f, 0.05f),
                            onValueChange = { v -> onUpdate { it.copy(volSlide = ((v.toDouble() * 20).roundToInt() / 20.0)) } },
                        )
                    }

                    // --------------------------------------------------- remote library
                    GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
                        SectionLabel("远端曲库（catalog.json 媒体根目录 / index.json）")
                        Text(
                            "内置官方曲库（1422 首，DX / STD / 宴会場）的谱面、音频与 BGA 都以这里填写的根目录为基准解析，例如 https://your-static-cdn.example.com/maimai 。",
                            color = MaiColors.TextDim,
                            fontSize = 11.sp,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = urlText,
                            onValueChange = { urlText = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            placeholder = { Text("https://your-static-cdn.example.com/maimai", color = MaiColors.TextDim, fontSize = 12.sp) },
                            textStyle = androidx.compose.ui.text.TextStyle(color = MaiColors.Text, fontSize = 13.sp),
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaiColors.Cyan,
                                unfocusedBorderColor = MaiColors.Border,
                                cursorColor = MaiColors.Cyan,
                                focusedContainerColor = Color(0x14FFFFFF),
                                unfocusedContainerColor = Color(0x0EFFFFFF),
                            ),
                        )
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            MaiPill(
                                if (busy != null) "处理中…" else "拉取索引",
                                {
                                    remoteStatus = "正在拉取…"
                                    onFetchRemote(urlText.trim()) { count ->
                                        remoteStatus = if (count >= 0) "成功加载 $count 首远程谱面" else "拉取失败，请检查地址与网络"
                                    }
                                },
                                accent = MaiColors.Cyan,
                                active = true,
                                enabled = busy == null,
                                fontSize = 13,
                            )
                            MaiPill(
                                "保存地址",
                                { onUpdate { it.copy(remoteLibraryUrl = urlText.trim()) } },
                                accent = MaiColors.Green,
                                fontSize = 13,
                            )
                            MaiPill("重载内置曲库", onReloadCatalog, accent = MaiColors.Amber, enabled = busy == null, fontSize = 13)
                        }
                        if (remoteStatus != null) {
                            Spacer(Modifier.height(6.dp))
                            Text(remoteStatus ?: "", color = MaiColors.Amber, fontSize = 12.sp)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "index.json 格式: [{ id, title, artist, bpm, levels: [{slot,name,level}], maidata, track, bg, video }]",
                            color = MaiColors.TextDim.copy(alpha = 0.8f),
                            fontSize = 10.sp,
                        )
                    }

                    // --------------------------------------------------- about
                    GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
                        SectionLabel("关于")
                        Text(
                            "MaiTouch DX · 原生 Android 移植 (Kotlin + Jetpack Compose + SurfaceView/Skia + Rust JNI 判定引擎)",
                            color = MaiColors.Text,
                            fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "原网页版：https://github.com/MiaM1ku/online-maimai（Rust/WASM 判定引擎 + Canvas2D 渲染 + WebAudio + 多指触控）",
                            color = MaiColors.TextDim,
                            fontSize = 11.sp,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "与网页版一致：101.0000% 达成率（基础 100% + 绝赞 1% 七档奖励）、DX Score 3/2/1/0 与 ✦1~✦5、Classic 分数、FAST/LATE、A-B 循环、0.25x~1.50x 倍速、Timing A/B 偏移。",
                            color = MaiColors.TextDim.copy(alpha = 0.8f),
                            fontSize = 10.sp,
                        )
                    }

                    Spacer(Modifier.height(20.dp))
                }
            }
        }
    }
}

@Composable
private fun CenterDisplayOption(
    mode: CenterDisplayMode,
    label: String,
    current: CenterDisplayMode,
    onUpdate: ((PlayerSettings) -> PlayerSettings) -> Unit,
) {
    MaiPill(
        text = label,
        onClick = { onUpdate { it.copy(centerDisplay = mode) } },
        accent = MaiColors.Cyan,
        active = current == mode,
        fontSize = 12,
    )
}

private fun stepsFor(start: Float, end: Float, step: Float): Int =
    (((end - start) / step).roundToInt() - 1).coerceAtLeast(0)

private fun Double.roundTo2(): Double = (this * 100).roundToInt() / 100.0
