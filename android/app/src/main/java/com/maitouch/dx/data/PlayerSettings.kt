package com.maitouch.dx.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Native port of the web `PlayerSettings` (src/types.ts) — every field keeps the exact
 * snake_case JSON name used by the PWA so settings JSON is interchangeable and the Rust
 * engine (`update_settings`) can consume it directly.
 */
@Serializable
enum class CenterDisplayMode(val wire: String) {
    @SerialName("ach_add")
    ACH_ADD("ach_add"),

    @SerialName("ach_sub_101")
    ACH_SUB_101("ach_sub_101"),

    @SerialName("combo")
    COMBO("combo"),

    @SerialName("dx_score")
    DX_SCORE("dx_score");

    override fun toString(): String = wire

    companion object {
        fun fromWire(value: String?): CenterDisplayMode =
            entries.firstOrNull { it.wire == value } ?: ACH_ADD
    }
}

@Serializable
data class PlayerSettings(
    @SerialName("note_speed") val noteSpeed: Double = 6.5,
    @SerialName("touch_speed") val touchSpeed: Double = 7.0,
    @SerialName("offset_a_ms") val offsetAMs: Int = 0,
    @SerialName("offset_b_ms") val offsetBMs: Int = 0,
    @SerialName("playback_speed") val playbackSpeed: Double = 1.0,
    @SerialName("auto_play") val autoPlay: Boolean = false,
    @SerialName("h_mirror") val hMirror: Boolean = false,
    @SerialName("v_mirror") val vMirror: Boolean = false,
    @SerialName("show_sensors") val showSensors: Boolean = false,
    @SerialName("show_fast_late") val showFastLate: Boolean = true,
    @SerialName("show_touch_points") val showTouchPoints: Boolean = true,
    @SerialName("show_bga") val showBga: Boolean = true,
    @SerialName("show_fps") val showFps: Boolean = true,
    @SerialName("note_scale") val noteScale: Double = 1.05,
    @SerialName("bg_dim") val bgDim: Double = 0.65,
    @SerialName("center_display") val centerDisplay: CenterDisplayMode = CenterDisplayMode.ACH_ADD,
    @SerialName("vol_bgm") val volBgm: Double = 0.75,
    @SerialName("vol_answer") val volAnswer: Double = 0.55,
    @SerialName("vol_judge") val volJudge: Double = 0.85,
    @SerialName("vol_slide") val volSlide: Double = 0.8,
    @SerialName("remote_library_url") val remoteLibraryUrl: String = "",
) {
    /** Settings subset forwarded to the Rust engine (`update_settings`), mirroring `applyEngineSettings`. */
    fun toEngineSettings(): EngineSettings = EngineSettings(
        noteSpeed = noteSpeed,
        touchSpeed = touchSpeed,
        offsetAMs = offsetAMs,
        offsetBMs = offsetBMs,
        autoPlay = autoPlay,
        hMirror = hMirror,
        vMirror = vMirror,
    )

    fun toEngineJson(): String = Json.encodeToString(EngineSettings.serializer(), toEngineSettings())

    companion object {
        val DEFAULT: PlayerSettings = PlayerSettings()

        /** Mirrors `loadSettings()` in src/storage.ts: defaults overlaid with stored JSON. */
        fun fromJsonOrNull(raw: String?): PlayerSettings? {
            if (raw.isNullOrBlank()) return null
            return try {
                Json.decodeFromString(serializer(), raw)
            } catch (_: Throwable) {
                null
            }
        }

        /** Encodes every field (web JSON.stringify equivalent) under the snake_case names. */
        fun toJson(settings: PlayerSettings): String = Json { encodeDefaults = true }
            .encodeToString(serializer(), settings)
    }
}

/** Exactly the payload the web sends to `engine.update_settings(...)`. */
@Serializable
data class EngineSettings(
    @SerialName("note_speed") val noteSpeed: Double,
    @SerialName("touch_speed") val touchSpeed: Double,
    @SerialName("offset_a_ms") val offsetAMs: Int,
    @SerialName("offset_b_ms") val offsetBMs: Int,
    @SerialName("auto_play") val autoPlay: Boolean,
    @SerialName("h_mirror") val hMirror: Boolean,
    @SerialName("v_mirror") val vMirror: Boolean,
)

val DEFAULT_SETTINGS: PlayerSettings = PlayerSettings.DEFAULT
