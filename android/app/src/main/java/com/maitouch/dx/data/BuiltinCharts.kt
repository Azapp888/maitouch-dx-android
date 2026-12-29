package com.maitouch.dx.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * One of the built-in offline practice charts, ported 1:1 from the web `BUILTIN_SONGS`
 * (`src/builtinCharts.ts`): inline `maidata` (playable with no remote media base at all),
 * `synthPreset` (web uses it for the WebAudio synth BGM; native falls back to the silent clock),
 * and the same ids (`builtin-warmup`, `builtin-slides`, `builtin-breaks`, `builtin-rush`).
 *
 * Asset: `assets/builtin_charts.json` (generated from `src/builtinCharts.ts`, 4 songs).
 */
@Serializable
data class BuiltinChartEntry(
    val id: String,
    val source: String = "builtin",
    val title: String = "",
    val artist: String = "",
    val bpm: Double = 120.0,
    val synthPreset: Int? = null,
    val levels: List<SongLevelEntry> = emptyList(),
    val addedAt: Long = 0L,
    val maidata: String = "",
)

object BuiltinCharts {
    const val ASSET = "builtin_charts.json"

    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }
    private val listSerializer = ListSerializer(BuiltinChartEntry.serializer())

    /** Parses `builtin_charts.json` into [LibrarySong] rows with `source = BUILTIN`. */
    fun parse(text: String, orderBase: Int = 0): List<LibrarySong> =
        json.decodeFromString(listSerializer, text).mapIndexed { index, e ->
            LibrarySong(
                id = e.id,
                source = SongSource.BUILTIN,
                title = e.title.ifBlank { e.id },
                sortName = e.title.ifBlank { e.id },
                artist = e.artist,
                bpm = e.bpm,
                maidata = e.maidata,
                levels = e.levels,
                synthPreset = e.synthPreset,
                addedAt = e.addedAt,
                orderIndex = orderBase + index,
            )
        }
}
