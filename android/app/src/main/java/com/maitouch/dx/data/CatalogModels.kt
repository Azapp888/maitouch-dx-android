package com.maitouch.dx.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.builtins.ListSerializer

/**
 * One item of the official catalog (`public/catalog.json`, 1428 entries, 1422 unique ids) and of
 * a remote `index.json` (see src/storage.ts `fetchRemoteLibrary`). Field names follow the JSON.
 */
@Serializable
data class CatalogEntry(
    val id: String,
    val musicId: Int? = null,
    val title: String = "",
    val sortName: String? = null,
    val artist: String? = null,
    val bpm: Double? = null,
    val genreId: Int? = null,
    val genre: String? = null,
    val versionId: Int? = null,
    val version: String? = null,
    val chartType: String? = null,
    val counterpartId: String? = null,
    val utageKanji: String? = null,
    val utageComment: String? = null,
    val levels: List<SongLevelEntry> = emptyList(),
    val maidata: String? = null,
    val track: String? = null,
    val bg: String? = null,
    val video: String? = null,
    val pv: String? = null,
)

/**
 * Same mapping as `fetchRemoteLibrary` in src/storage.ts, with an injectable URL resolver:
 * - bundled catalog import keeps the relative specs (`music011908/maidata.txt`, ...)
 *   and resolves them at play time against the configured media base URL;
 * - remote index fetch resolves everything to absolute URLs against the index root.
 */
fun CatalogEntry.toLibrarySong(
    orderIndex: Int,
    addedAt: Long,
    resolve: (String?) -> String?,
): LibrarySong {
    val videoRel = video ?: pv
    return LibrarySong(
        id = "remote-$id",
        musicId = musicId,
        source = SongSource.REMOTE,
        title = title.ifBlank { id },
        sortName = sortName?.takeIf { it.isNotBlank() } ?: title.ifBlank { id },
        artist = artist?.takeIf { it.isNotBlank() } ?: "Remote Library",
        bpm = bpm ?: 120.0,
        genreId = genreId ?: 105,
        genre = genre ?: "maimai",
        versionId = versionId ?: 0,
        version = version ?: "",
        chartType = chartType ?: "DX",
        counterpartId = counterpartId?.let { "remote-$it" },
        utageKanji = utageKanji,
        utageComment = utageComment,
        maidata = "",
        levels = levels.ifEmpty { listOf(SongLevelEntry(slot = 5, name = "MASTER", level = "?")) },
        remoteMaidataUrl = resolve(maidata ?: "$id/maidata.txt"),
        remoteTrackUrl = resolve(track),
        remoteBgUrl = resolve(bg),
        remoteVideoUrl = resolve(videoRel),
        addedAt = addedAt,
        orderIndex = orderIndex,
    )
}

object CatalogCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val listSerializer = ListSerializer(CatalogEntry.serializer())

    /** Parses a catalog / index.json payload; entries with duplicate ids keep the first occurrence. */
    fun parseEntries(text: String): List<CatalogEntry> =
        json.decodeFromString(listSerializer, text).distinctBy { it.id }

    /** Parses the bundled `assets/catalog.json` into Room-ready songs (relative media specs kept). */
    fun parseBundledCatalog(text: String, addedAt: Long = System.currentTimeMillis()): List<LibrarySong> =
        parseEntries(text).mapIndexed { index, entry ->
            entry.toLibrarySong(orderIndex = index, addedAt = addedAt) { it }
        }
}
