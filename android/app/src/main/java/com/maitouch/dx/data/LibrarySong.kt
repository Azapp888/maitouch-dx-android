package com.maitouch.dx.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class SongSource(val wire: String) {
    @SerialName("builtin")
    BUILTIN("builtin"),

    @SerialName("local")
    LOCAL("local"),

    @SerialName("remote")
    REMOTE("remote");

    companion object {
        fun fromWire(value: String?): SongSource =
            entries.firstOrNull { it.wire == value } ?: REMOTE
    }
}

/** One difficulty of a chart (`SongLevelEntry` in src/types.ts). */
@Serializable
data class SongLevelEntry(
    val slot: Int,
    val name: String = "MASTER",
    val level: String = "?",
    val levelId: Int? = null,
    val constant: Double? = null,
    val designer: String? = null,
    val maxNotes: Int? = null,
) {
    /**
     * Mirrors `levelNumericValue` in src/songSelect.ts: the stored constant wins, otherwise
     * `parseFloat(level) + (level.includes('+') ? 0.6 : 0)`. Like JS `parseFloat`, the leading
     * number of "13+" is 13 (Kotlin's `toDoubleOrNull` would reject the trailing `+`).
     */
    val numericValue: Double
        get() = constant ?: (leadingNumber(level) + if (level.contains("+")) 0.6 else 0.0)

    private fun leadingNumber(text: String): Double =
        LEVEL_LEADING_NUMBER.find(text.trimStart())?.value?.toDoubleOrNull() ?: 0.0

    /** Utage charts show the `?` suffix in the official cabinet. */
    fun displayLevel(chartType: String?): String = if (chartType == "UTAGE") "$level?" else level
}

/** Leading decimal number, like JS `parseFloat` ("13+" → 13.0, "?" → null). */
private val LEVEL_LEADING_NUMBER = Regex("^\\d+(?:\\.\\d+)?")

/**
 * Native counterpart of `LibrarySong` (src/types.ts).
 * Web Blob fields become local file paths (`audioPath`/`bgPath`/`videoPath`);
 * remote URLs may be absolute or still relative to the configured media base
 * (`remote_library_url`) for songs imported from the bundled catalog.
 */
data class LibrarySong(
    val id: String,
    val musicId: Int? = null,
    val source: SongSource = SongSource.REMOTE,
    val title: String,
    val sortName: String? = null,
    val artist: String = "",
    val bpm: Double = 120.0,
    val genreId: Int? = null,
    val genre: String? = null,
    val versionId: Int? = null,
    val version: String? = null,
    /** `DX` | `STD` | `UTAGE` (null for local/built-in charts). */
    val chartType: String? = null,
    val counterpartId: String? = null,
    val utageKanji: String? = null,
    val utageComment: String? = null,
    /** Inline maidata text; empty when the chart must still be fetched from `remoteMaidataUrl`. */
    val maidata: String = "",
    val levels: List<SongLevelEntry> = emptyList(),
    val synthPreset: Int? = null,
    /** Absolute local file paths on the device (imported songs). */
    val audioPath: String? = null,
    val bgPath: String? = null,
    val videoPath: String? = null,
    /** Remote URLs (absolute after [RemoteRepo] resolution, or relative catalog paths). */
    val remoteMaidataUrl: String? = null,
    val remoteTrackUrl: String? = null,
    val remoteBgUrl: String? = null,
    val remoteVideoUrl: String? = null,
    val addedAt: Long = 0L,
    /** Stable insertion order (catalog order for seeded songs) used by the `default` sort. */
    val orderIndex: Int = 0,
) {
    val hasBga: Boolean get() = !remoteVideoUrl.isNullOrBlank() || !videoPath.isNullOrBlank()
    val hasPlayableAudio: Boolean
        get() = !audioPath.isNullOrBlank() || !remoteTrackUrl.isNullOrBlank()

    /** `getResolvedLevel` in src/songSelect.ts: exact slot, else nearest lower slot, else last. */
    fun resolvedLevel(preferredSlot: Int): SongLevelEntry {
        val sorted = levels.sortedBy { it.slot }
        if (sorted.isEmpty()) return SongLevelEntry(5, "MASTER", "?")
        sorted.firstOrNull { it.slot == preferredSlot }?.let { return it }
        sorted.lastOrNull { it.slot <= preferredSlot }?.let { return it }
        return sorted.last()
    }

    fun level(slot: Int): SongLevelEntry? = levels.firstOrNull { it.slot == slot }

    /** Type label shown on the cabinet-style pills (`スタンダード` / `宴` / `DX` / `LAB`). */
    val chartTypeTag: String
        get() = chartType ?: if (source == SongSource.BUILTIN) "LAB" else "DX"

    companion object {
        const val TYPE_DX = "DX"
        const val TYPE_STD = "STD"
        const val TYPE_UTAGE = "UTAGE"
    }
}

/** Mirrors `PersonalBest` in src/types.ts. */
@Serializable
data class PersonalBest(
    val achievement: Double,
    val rank: String,
    @SerialName("clear_lamp") val clearLamp: String,
    @SerialName("dx_score") val dxScore: Int,
    @SerialName("max_dx_score") val maxDxScore: Int,
    @SerialName("dx_stars") val dxStars: Int,
    val updatedAt: Long,
)

/** Web-compatible personal-best key: `songId::diffSlot`. */
fun pbKey(songId: String, diffSlot: Int): String = "$songId::$diffSlot"

/** Raised by the data layer when a user-facing import/network operation fails. */
class MaiTouchException(message: String, cause: Throwable? = null) : Exception(message, cause)
