package com.maitouch.dx.data.db

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import com.maitouch.dx.data.LibrarySong
import com.maitouch.dx.data.PersonalBest
import com.maitouch.dx.data.SongLevelEntry
import com.maitouch.dx.data.SongSource
import com.maitouch.dx.data.pbKey
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Song row in Room. Mirrors the web IndexedDB `songs` store (keyPath: id) and extends it
 * with native local-file paths (imported audio/bg/pv) and a stable catalog order.
 */
@Entity(tableName = "songs")
data class SongEntity(
    @PrimaryKey val id: String,
    val musicId: Int?,
    /** `builtin` | `local` | `remote` */
    val source: String,
    val title: String,
    val sortName: String?,
    val artist: String,
    val bpm: Double,
    val genreId: Int?,
    val genre: String?,
    val versionId: Int?,
    val version: String?,
    /** `DX` | `STD` | `UTAGE` | null */
    val chartType: String?,
    val counterpartId: String?,
    val utageKanji: String?,
    val utageComment: String?,
    val maidata: String,
    /** JSON array of [SongLevelEntry] (slot/name/level/levelId/constant/designer/maxNotes). */
    val levelsJson: String,
    val synthPreset: Int?,
    val audioPath: String?,
    val bgPath: String?,
    val videoPath: String?,
    val remoteMaidataUrl: String?,
    val remoteTrackUrl: String?,
    val remoteBgUrl: String?,
    val remoteVideoUrl: String?,
    val addedAt: Long,
    val orderIndex: Int,
)

/**
 * Personal best row. Primary key is the same composite string the web uses in localStorage:
 * `songId::diffSlot` (see `pbKey`).
 */
@Entity(
    tableName = "personal_bests",
    indices = [Index("songId")],
)
data class PersonalBestEntity(
    @PrimaryKey val key: String,
    val songId: String,
    val diffSlot: Int,
    val achievement: Double,
    val rank: String,
    @ColumnInfo(name = "clear_lamp") val clearLamp: String,
    @ColumnInfo(name = "dx_score") val dxScore: Int,
    @ColumnInfo(name = "max_dx_score") val maxDxScore: Int,
    @ColumnInfo(name = "dx_stars") val dxStars: Int,
    val updatedAt: Long,
)

private val levelsJsonCodec = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

fun SongEntity.toDomain(): LibrarySong = LibrarySong(
    id = id,
    musicId = musicId,
    source = SongSource.fromWire(source),
    title = title,
    sortName = sortName,
    artist = artist,
    bpm = bpm,
    genreId = genreId,
    genre = genre,
    versionId = versionId,
    version = version,
    chartType = chartType,
    counterpartId = counterpartId,
    utageKanji = utageKanji,
    utageComment = utageComment,
    maidata = maidata,
    levels = runCatching {
        levelsJsonCodec.decodeFromString(ListSerializer(SongLevelEntry.serializer()), levelsJson)
    }.getOrDefault(emptyList()),
    synthPreset = synthPreset,
    audioPath = audioPath,
    bgPath = bgPath,
    videoPath = videoPath,
    remoteMaidataUrl = remoteMaidataUrl,
    remoteTrackUrl = remoteTrackUrl,
    remoteBgUrl = remoteBgUrl,
    remoteVideoUrl = remoteVideoUrl,
    addedAt = addedAt,
    orderIndex = orderIndex,
)

fun LibrarySong.toEntity(): SongEntity = SongEntity(
    id = id,
    musicId = musicId,
    source = source.wire,
    title = title,
    sortName = sortName,
    artist = artist,
    bpm = bpm,
    genreId = genreId,
    genre = genre,
    versionId = versionId,
    version = version,
    chartType = chartType,
    counterpartId = counterpartId,
    utageKanji = utageKanji,
    utageComment = utageComment,
    maidata = maidata,
    levelsJson = levelsJsonCodec.encodeToString(ListSerializer(SongLevelEntry.serializer()), levels),
    synthPreset = synthPreset,
    audioPath = audioPath,
    bgPath = bgPath,
    videoPath = videoPath,
    remoteMaidataUrl = remoteMaidataUrl,
    remoteTrackUrl = remoteTrackUrl,
    remoteBgUrl = remoteBgUrl,
    remoteVideoUrl = remoteVideoUrl,
    addedAt = addedAt,
    orderIndex = orderIndex,
)

fun PersonalBestEntity.toDomain(): PersonalBest = PersonalBest(
    achievement = achievement,
    rank = rank,
    clearLamp = clearLamp,
    dxScore = dxScore,
    maxDxScore = maxDxScore,
    dxStars = dxStars,
    updatedAt = updatedAt,
)

fun PersonalBest.toEntity(songId: String, diffSlot: Int): PersonalBestEntity = PersonalBestEntity(
    key = pbKey(songId, diffSlot),
    songId = songId,
    diffSlot = diffSlot,
    achievement = achievement,
    rank = rank,
    clearLamp = clearLamp,
    dxScore = dxScore,
    maxDxScore = maxDxScore,
    dxStars = dxStars,
    updatedAt = updatedAt,
)

@Dao
interface SongDao {
    @Query("SELECT * FROM songs ORDER BY CASE source WHEN 'remote' THEN 0 WHEN 'local' THEN 1 ELSE 2 END, orderIndex ASC, addedAt ASC, id ASC")
    fun observeAll(): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs ORDER BY CASE source WHEN 'remote' THEN 0 WHEN 'local' THEN 1 ELSE 2 END, orderIndex ASC, addedAt ASC, id ASC")
    suspend fun getAll(): List<SongEntity>

    @Query("SELECT * FROM songs WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): SongEntity?

    @Query("SELECT COUNT(*) FROM songs")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM songs WHERE source = :source")
    suspend fun countBySource(source: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(songs: List<SongEntity>)

    @Upsert
    suspend fun upsert(song: SongEntity)

    @Upsert
    suspend fun upsertAll(songs: List<SongEntity>)

    @Query("DELETE FROM songs WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM songs WHERE source = :source")
    suspend fun deleteBySource(source: String)

    @Transaction
    suspend fun replaceSource(source: String, songs: List<SongEntity>) {
        deleteBySource(source)
        upsertAll(songs)
    }
}

@Dao
interface PersonalBestDao {
    @Query("SELECT * FROM personal_bests")
    fun observeAll(): Flow<List<PersonalBestEntity>>

    @Query("SELECT * FROM personal_bests")
    suspend fun getAll(): List<PersonalBestEntity>

    @Query("SELECT * FROM personal_bests WHERE `key` = :key LIMIT 1")
    suspend fun find(key: String): PersonalBestEntity?

    @Upsert
    suspend fun upsert(pb: PersonalBestEntity)

    @Query("DELETE FROM personal_bests WHERE `key` = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM personal_bests WHERE songId = :songId")
    suspend fun deleteForSong(songId: String)
}

@Database(
    entities = [SongEntity::class, PersonalBestEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun songDao(): SongDao
    abstract fun personalBestDao(): PersonalBestDao

    companion object {
        const val DB_NAME = "maitouch_dx.db"

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME,
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
