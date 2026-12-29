package com.maitouch.dx.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.maitouch.dx.data.db.AppDatabase
import com.maitouch.dx.data.db.PersonalBestEntity
import com.maitouch.dx.data.db.SongDao
import com.maitouch.dx.data.db.toDomain
import com.maitouch.dx.data.db.toEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Single entry point for library data: bundled catalog seeding, Room-backed songs / personal
 * bests, DataStore-backed favorites + settings, local SAF imports and remote library access.
 *
 * Key compatibility notes with the web PWA:
 *  - personal bests are keyed `songId::diffSlot` and saved with the exact same
 *    "higher achievement wins, otherwise better DX score top-up" rule (`savePersonalBest`);
 *  - catalog seeding maps `catalog.json` with `fetchRemoteLibrary` defaults (DX/STD/UTAGE,
 *    constants, designers, note counts, counterpart ids).
 */
class SongRepository(
    context: Context,
    private val db: AppDatabase = AppDatabase.get(context),
    val settingsStore: SettingsStore = SettingsStore(context),
    private val importer: MaidataImporter = MaidataImporter(context),
    val remote: RemoteRepo = RemoteRepo(),
) {
    private val appContext = context.applicationContext
    private val songDao: SongDao = db.songDao()
    private val pbDao = db.personalBestDao()

    val songs: Flow<List<LibrarySong>> = songDao.observeAll().map { list -> list.map { it.toDomain() } }

    /** Map keyed by `songId::diffSlot` (identical to the web's localStorage PB map). */
    val personalBests: Flow<Map<String, PersonalBest>> = pbDao.observeAll().map { list ->
        list.associate { it.key to it.toDomain() }
    }

    val favorites: Flow<Set<String>> = settingsStore.favorites

    // ------------------------------------------------------------------ catalog seeding

    /**
     * First-launch import of the bundled data into Room. Returns the number of rows written
     * (0 when everything was already seeded).
     *
     *  - `assets/catalog.json`: official catalog, 1428 entries / 1422 unique ids, `source = remote`
     *    (needs a remote media base → charts fetched lazily, like the web `remoteSongs`);
     *  - `assets/builtin_charts.json`: the 4 offline practice charts ported from the web
     *    `BUILTIN_SONGS` (`src/builtinCharts.ts`), `source = builtin`, inline maidata → playable
     *    out of the box without any network/media base (web parity).
     */
    suspend fun seedCatalogIfNeeded(): Int = withContext(Dispatchers.IO) {
        var written = 0
        if (songDao.countBySource(SongSource.REMOTE.wire) == 0) {
            val text = appContext.assets.open(CATALOG_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val songs = CatalogCodec.parseBundledCatalog(text)
            songDao.upsertAll(songs.map { it.toEntity() })
            written += songs.size
        }
        if (songDao.countBySource(SongSource.BUILTIN.wire) == 0) {
            val text = appContext.assets.open(BuiltinCharts.ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val charts = BuiltinCharts.parse(text)
            songDao.upsertAll(charts.map { it.toEntity() })
            written += charts.size
        }
        written
    }

    // ------------------------------------------------------------------ personal bests

    /**
     * Port of `savePersonalBest`: stores [candidate] when it beats the previous achievement;
     * otherwise tops up DX score / stars when those improved. Returns true when a new record
     * (higher achievement) was written.
     */
    suspend fun savePersonalBest(songId: String, diffSlot: Int, candidate: PersonalBest): Boolean =
        db.withTransaction {
            val key = pbKey(songId, diffSlot)
            val prev = pbDao.find(key)
            if (prev == null || candidate.achievement > prev.achievement) {
                pbDao.upsert(candidate.toEntity(songId, diffSlot))
                true
            } else {
                if (candidate.dxScore > prev.dxScore) {
                    pbDao.upsert(
                        prev.toDomain().copy(
                            dxScore = candidate.dxScore,
                            dxStars = maxOf(prev.dxStars, candidate.dxStars),
                            updatedAt = candidate.updatedAt,
                        ).toEntity(songId, diffSlot),
                    )
                }
                false
            }
        }

    suspend fun personalBest(songId: String, diffSlot: Int): PersonalBest? =
        pbDao.find(pbKey(songId, diffSlot))?.toDomain()

    suspend fun allPersonalBests(): Map<String, PersonalBest> =
        pbDao.getAll().associate { it.key to it.toDomain() }

    // ------------------------------------------------------------------ favorites

    suspend fun toggleFavorite(songId: String): Boolean = settingsStore.toggleFavorite(songId)

    suspend fun setFavorite(songId: String, favorite: Boolean) = settingsStore.setFavorite(songId, favorite)

    // ------------------------------------------------------------------ library mutations

    suspend fun upsertSong(song: LibrarySong) = songDao.upsert(song.toEntity())

    suspend fun upsertSongs(songs: List<LibrarySong>) = songDao.upsertAll(songs.map { it.toEntity() })

    /** Removes a locally imported song together with its media folder, PB rows and favorite flag. */
    suspend fun deleteLocalSong(song: LibrarySong) {
        if (song.source != SongSource.LOCAL) return
        db.withTransaction {
            songDao.deleteById(song.id)
            pbDao.deleteForSong(song.id)
        }
        withContext(Dispatchers.IO) { importer.localSongDir(song.id).deleteRecursively() }
        settingsStore.removeFavorite(song.id)
    }

    // ------------------------------------------------------------------ local imports (SAF)

    suspend fun importZip(uri: Uri, displayName: String? = null): LibrarySong {
        val song = importer.importZip(uri, displayName)
        upsertSong(song)
        return song
    }

    suspend fun importMaidata(uri: Uri, displayName: String? = null): LibrarySong {
        val song = importer.importMaidata(uri, displayName)
        upsertSong(song)
        return song
    }

    /** `maidata.txt` + optional audio / bg / pv picked through SAF. */
    suspend fun importRawMaidata(
        maidataText: String,
        audioUri: Uri? = null,
        bgUri: Uri? = null,
        videoUri: Uri? = null,
        fallbackTitle: String? = null,
    ): LibrarySong {
        val media = importer.importMediaFiles(audioUri, bgUri, videoUri)
        val song = importer.importRawMaidata(
            maidataText = maidataText,
            audio = media.audio,
            bg = media.bg,
            video = media.video,
            fallbackTitle = fallbackTitle,
            cleanupDir = media.workDir,
        )
        upsertSong(song)
        return song
    }

    suspend fun readMaidataText(uri: Uri): String = withContext(Dispatchers.IO) {
        appContext.contentResolver.openInputStream(uri)?.use { input ->
            input.readBytes().toString(Charsets.UTF_8)
        } ?: throw MaiTouchException("无法读取所选 maidata.txt")
    }

    // ------------------------------------------------------------------ remote library

    /**
     * Fetches a remote `index.json`, replaces the previously fetched remote-index songs
     * (bundled catalog rows stay) and returns the new list. Mirrors the web "fetch remote
     * library" dialog action.
     */
    suspend fun fetchAndStoreRemoteLibrary(indexUrlOrBase: String, mediaBaseOverride: String? = null): List<LibrarySong> {
        val list = remote.fetchRemoteLibrary(indexUrlOrBase, mediaBaseOverride)
        if (list.isNotEmpty()) {
            db.withTransaction {
                songDao.deleteBySource(SongSource.REMOTE.wire)
                songDao.upsertAll(list.map { it.toEntity() })
            }
        }
        return list
    }

    /** Reloads the bundled catalog from assets (e.g. after the app shipped a newer catalog). */
    suspend fun resetBundledCatalog(): Int = withContext(Dispatchers.IO) {
        songDao.deleteBySource(SongSource.REMOTE.wire)
        songDao.deleteBySource(SongSource.BUILTIN.wire)
        seedCatalogIfNeeded()
    }

    /**
     * Resolves the maidata text for [song]: inline text when present, then the bundled offline
     * chart pack `assets/charts/<id>.txt` (all official catalog charts), otherwise fetches from
     * `remoteMaidataUrl` resolved against [mediaBase] (the `remote_library_url` setting).
     * Every fetched chart is cached in Room.
     */
    suspend fun resolveMaidata(song: LibrarySong, mediaBase: String): String {
        if (song.maidata.isNotBlank()) return song.maidata
        val bundled = readBundledChart(song.id)
        if (!bundled.isNullOrBlank()) {
            cacheMaidata(song, bundled)
            return bundled
        }
        val url = RemoteRepo.resolveUrl(song.remoteMaidataUrl, mediaBase)
            ?: throw MaiTouchException("未配置远端媒体地址（设置 → 远端曲库地址）")
        val text = remote.fetchMaidata(url)
        if (text.isBlank()) throw MaiTouchException("远程谱面为空: $url")
        cacheMaidata(song, text)
        return text
    }

    /** Offline chart pack: `assets/charts/<catalogId>.txt` (1422 official charts, ~14 MB raw). */
    private suspend fun readBundledChart(songId: String): String? = withContext(Dispatchers.IO) {
        val catalogId = songId.removePrefix("remote-")
        runCatching {
            appContext.assets.open("$CHARTS_ASSET_DIR/$catalogId.txt")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
    }

    private suspend fun cacheMaidata(song: LibrarySong, text: String) {
        val entity = songDao.findById(song.id)
        if (entity != null) songDao.upsert(entity.copy(maidata = text))
    }

    /** Absolute track URL for a remote song given the configured media base; null if unavailable. */
    fun trackUrlOf(song: LibrarySong, mediaBase: String): String? =
        RemoteRepo.resolveUrl(song.remoteTrackUrl, mediaBase)

    fun bgUrlOf(song: LibrarySong, mediaBase: String): String? =
        RemoteRepo.resolveUrl(song.remoteBgUrl, mediaBase)

    fun videoUrlOf(song: LibrarySong, mediaBase: String): String? =
        RemoteRepo.resolveUrl(song.remoteVideoUrl, mediaBase)

    /** Absolute local paths or remote URLs for playback; local files win when both exist. */
    fun audioSourceOf(song: LibrarySong, mediaBase: String): String? =
        song.audioPath?.takeIf { File(it).isFile } ?: trackUrlOf(song, mediaBase)

    fun bgSourceOf(song: LibrarySong, mediaBase: String): String? =
        song.bgPath?.takeIf { File(it).isFile } ?: bgUrlOf(song, mediaBase)

    fun videoSourceOf(song: LibrarySong, mediaBase: String): String? =
        song.videoPath?.takeIf { File(it).isFile } ?: videoUrlOf(song, mediaBase)

    companion object {
        const val CATALOG_ASSET = "catalog.json"
        const val CHARTS_ASSET_DIR = "charts"

        @Volatile
        private var INSTANCE: SongRepository? = null

        fun get(context: Context): SongRepository =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: SongRepository(context.applicationContext).also { INSTANCE = it }
            }
    }
}
