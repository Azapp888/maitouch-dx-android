package com.maitouch.dx.engine

import kotlinx.serialization.Serializable

/**
 * Kotlin mirror of the JSON contracts emitted by `crates/maimai-engine`
 * (`src/engine.rs`, `src/scoring.rs`, `src/simai.rs`, `src/lib.rs`) — field-for-field identical to
 * `src/types.ts` of the web build, so the same values can be decoded typed or read straight from the
 * raw JSON string returned by [EngineBridge].
 *
 * Notes on numeric widths:
 *  - Rust `u32` values that may exceed `Int.MAX_VALUE` (sensor bitmasks `active_sensor_mask_lo/hi`)
 *    and `u64` values (`classic_score`, `max_classic_score`) are exposed as [Long].
 *  - Everything else (`combo`, `dx_score`, counts, ids, `break_score`) fits comfortably in [Int].
 *  - Rust `f32` fields are exposed as [Float]; `f64` fields as [Double].
 *
 * Enum constants keep the exact Rust variant names (`"CriticalPerfect"`, `"TapGreat"`, ...) because
 * kotlinx.serialization encodes/decodes enums by constant name.
 */

@Serializable
enum class NoteKind { Tap, Hold, Slide, Touch, TouchHold }

@Serializable
enum class Judgment { CriticalPerfect, PerfectHigh, PerfectLow, GreatHigh, GreatMid, GreatLow, Good, Miss }

@Serializable
enum class FastLate { Exact, Fast, Late }

@Serializable
enum class SoundEvent { Answer, Tap, TapGreat, TapGood, Break, Ex, Touch, Slide, SlideBreak, Firework, Miss }

@Serializable
data class CategoryCounts(
    val critical: Int = 0,
    val perfect: Int = 0,
    val great: Int = 0,
    val good: Int = 0,
    val miss: Int = 0,
)

@Serializable
data class ScoreSnapshot(
    /** Additive achievement rate (0.0000 ..= 101.0000). */
    val achievement: Double = 0.0,
    /** Subtractive from 101% (or 100% if no breaks): live theoretical max still reachable. */
    val achievement_sub_101: Double = 0.0,
    /** Subtractive from 100% (base-only ceiling). */
    val achievement_sub_100: Double = 0.0,
    val base_pct: Double = 0.0,
    val break_bonus_pct: Double = 0.0,
    val rank: String = "",
    val clear_lamp: String = "",
    val combo: Int = 0,
    val max_combo: Int = 0,
    val dx_score: Int = 0,
    val max_dx_score: Int = 0,
    val dx_stars: Int = 0,
    val classic_score: Long = 0L,
    val max_classic_score: Long = 0L,
    val fast_count: Int = 0,
    val late_count: Int = 0,
    val total_notes: Int = 0,
    val judged_notes: Int = 0,
    val total: CategoryCounts = CategoryCounts(),
    val tap: CategoryCounts = CategoryCounts(),
    val hold: CategoryCounts = CategoryCounts(),
    val slide: CategoryCounts = CategoryCounts(),
    val touch: CategoryCounts = CategoryCounts(),
    val brk: CategoryCounts = CategoryCounts(),
)

@Serializable
data class RenderNote(
    val id: Int = 0,
    val kind: NoteKind = NoteKind.Tap,
    val time: Double = 0.0,
    val button: Int = 0,
    val x: Float = 0f,
    val y: Float = 0f,
    /** Progress 0.0 (spawn) .. 1.0 (judgment ring), >1.0 past ring. */
    val progress: Float = 0f,
    /** For Hold: tail progress 0.0..1.0. */
    val tail_progress: Float = 0f,
    /** For Hold/TouchHold: fill ratio 0.0..1.0 while being held. */
    val hold_ratio: Float = 0f,
    val is_holding: Boolean = false,
    val is_break: Boolean = false,
    val is_ex: Boolean = false,
    val is_each: Boolean = false,
    val is_star: Boolean = false,
    val has_fireworks: Boolean = false,
    /** Star rotation in radians. */
    val star_angle: Float = 0f,
    /** For Slide: star travel progress 0.0..1.0 along path (negative = waiting before slide starts). */
    val slide_star_u: Float = 0f,
    /** For Slide: fraction of track already cleared by the player 0.0..1.0. */
    val slide_cleared_u: Float = 0f,
    /** For Slide: fade-in alpha 0.0..1.0. */
    val slide_alpha: Float = 0f,
)

@Serializable
data class JudgeEffect(
    val x: Float = 0f,
    val y: Float = 0f,
    val label: String = "",
    val judgment: Judgment = Judgment.PerfectHigh,
    val fast_late: FastLate = FastLate.Exact,
    val is_break: Boolean = false,
    val break_score: Int = 0,
    /** `null` for touch/slide judgments that are not bound to one of the 8 buttons. */
    val button: Int? = null,
    val has_fireworks: Boolean = false,
    val age: Float = 0f,
)

@Serializable
data class SlidePathExport(
    val id: Int = 0,
    /** Flat `[x0, y0, x1, y1, ...]` normalized polyline. */
    val points: List<Float> = emptyList(),
    /** Flat left-lane polyline for WiFi slides (empty for non-WiFi slides). */
    val wifi_left: List<Float> = emptyList(),
    /** Flat right-lane polyline for WiFi slides (empty for non-WiFi slides). */
    val wifi_right: List<Float> = emptyList(),
)

@Serializable
data class FrameSnapshot(
    val time: Double = 0.0,
    val duration: Double = 10.0,
    val finished: Boolean = false,
    /** Lower 32 bits of the 41-bit sensor/button mask (bits 0..31). */
    val active_sensor_mask_lo: Long = 0L,
    /** Upper bits of the mask (bits 32..40), as emitted by the engine (`mask >> 32`). */
    val active_sensor_mask_hi: Long = 0L,
    /** 8-bit mask of pressed arcade buttons (bit 0 = button 1 .. bit 7 = button 8). */
    val active_button_mask: Int = 0,
    val score: ScoreSnapshot = ScoreSnapshot(),
    val notes: List<RenderNote> = emptyList(),
    val effects: List<JudgeEffect> = emptyList(),
    val sounds: List<SoundEvent> = emptyList(),
)

@Serializable
data class DifficultyInfo(
    val slot: Int = 0,
    val name: String = "",
    val level: String = "",
    val designer: String = "",
    val raw_inote: String = "",
)

@Serializable
data class SimaiSong(
    val title: String = "",
    val artist: String = "",
    val whole_bpm: Double = 120.0,
    val first_offset: Double = 0.0,
    val difficulties: List<DifficultyInfo> = emptyList(),
)

@Serializable
data class ChartInfo(
    val title: String = "",
    val artist: String = "",
    val difficulty_name: String = "",
    val level: String = "",
    val designer: String = "",
    val bpm: Double = 120.0,
    val duration: Double = 0.0,
    val total_notes: Int = 0,
    val break_count: Int = 0,
    val max_dx_score: Int = 0,
)

@Serializable
data class SensorMeta(
    val index: Int = 0,
    val name: String = "",
    val x: Float = 0f,
    val y: Float = 0f,
)

/**
 * Engine-side settings accepted by `updateSettings` (`EngineSettings` in `src/engine.rs`).
 * Defaults match `EngineSettings::default()` / `DEFAULT_SETTINGS` in the web build.
 */
@Serializable
data class EngineSettings(
    /** Ring note approach speed (1.0 .. 15.0, arcade default ~6.5). */
    val note_speed: Double = 6.5,
    /** Touch note approach speed (1.0 .. 15.0, arcade default ~7.0). */
    val touch_speed: Double = 7.0,
    /** Timing A: chart audio/visual offset in ms. */
    val offset_a_ms: Double = 0.0,
    /** Timing B: judgment-only offset in ms. */
    val offset_b_ms: Double = 0.0,
    val auto_play: Boolean = false,
    val h_mirror: Boolean = false,
    val v_mirror: Boolean = false,
)
