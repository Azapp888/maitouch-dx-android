package com.maitouch.dx.ui

import com.maitouch.dx.data.LibrarySong
import com.maitouch.dx.data.PersonalBest
import com.maitouch.dx.data.SongLevelEntry
import com.maitouch.dx.data.SongSource
import com.maitouch.dx.data.pbKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port checks for the folder membership / sorting rules of src/songSelect.ts. */
class SongSelectLogicTest {

    private fun lv(slot: Int, level: String, constant: Double? = null, designer: String? = null, maxNotes: Int? = null) =
        SongLevelEntry(
            slot = slot,
            name = when (slot) { 2 -> "BASIC"; 3 -> "ADVANCED"; 4 -> "EXPERT"; 5 -> "MASTER"; 6 -> "Re:MASTER"; else -> "?" },
            level = level,
            constant = constant,
            designer = designer,
            maxNotes = maxNotes,
        )

    private fun song(
        id: String,
        title: String = id,
        artist: String = "Artist",
        genre: String = "maimai",
        versionId: Int = 13,
        chartType: String? = "DX",
        bpm: Double = 120.0,
        source: SongSource = SongSource.REMOTE,
        musicId: Int? = null,
        sortName: String? = null,
        counterpartId: String? = null,
        video: String? = "v/pv.mp4",
        maidata: String = "",
        levels: List<SongLevelEntry> = listOf(lv(5, "13", 13.0)),
        orderIndex: Int = 0,
    ) = LibrarySong(
        id = id, title = title, artist = artist, genre = genre, genreId = 105, versionId = versionId,
        version = "maimai", chartType = chartType, bpm = bpm, source = source, musicId = musicId,
        sortName = sortName, counterpartId = counterpartId, remoteVideoUrl = video,
        remoteMaidataUrl = "$id/maidata.txt", maidata = maidata, levels = levels, orderIndex = orderIndex,
    )

    private fun pb(ach: Double, lamp: String = "NONE", dx: Int = 0, stars: Int = 0) = PersonalBest(
        achievement = ach, rank = "S", clearLamp = lamp, dxScore = dx, maxDxScore = 1000,
        dxStars = stars, updatedAt = 1L,
    )

    // ------------------------------------------------------------------ catalog tables

    @Test
    fun officialFolderTablesMatchTheWeb() {
        assertEquals(7, SongSelectCatalog.OFFICIAL_GENRES.size)
        assertEquals("POPSアニメ", SongSelectCatalog.OFFICIAL_GENRES.first().id)
        assertEquals(0xFFff9500L, SongSelectCatalog.OFFICIAL_GENRES.first().color)
        assertEquals("宴会場", SongSelectCatalog.OFFICIAL_GENRES.last().id)
        assertEquals("宴会場", SongSelectCatalog.OFFICIAL_GENRES.last().label)
        assertEquals("maimai", SongSelectCatalog.OFFICIAL_GENRES[4].id)

        assertEquals(23, SongSelectCatalog.OFFICIAL_LEVELS.size)
        assertEquals(listOf("1", "13+", "15"), listOf(
            SongSelectCatalog.OFFICIAL_LEVELS.first().id,
            SongSelectCatalog.OFFICIAL_LEVELS[19].id,
            SongSelectCatalog.OFFICIAL_LEVELS.last().id,
        ))
        assertEquals("Lv 13+", SongSelectCatalog.OFFICIAL_LEVELS[19].label)

        assertEquals(21, SongSelectCatalog.OFFICIAL_VERSIONS.size)
        assertEquals("25", SongSelectCatalog.OFFICIAL_VERSIONS.first().id)
        assertEquals("CiRCLE", SongSelectCatalog.OFFICIAL_VERSIONS.first().label)
        assertEquals("0", SongSelectCatalog.OFFICIAL_VERSIONS.last().id)

        assertEquals(7, SongSelectCatalog.RANK_FOLDERS.size)
        assertEquals(4, SongSelectCatalog.ALL_SUBFOLDERS.size)
        assertEquals(1, SongSelectCatalog.FAVORITE_FOLDER.size)
        assertEquals(6, CategoryMode.entries.size)
        assertEquals(11, SortMode.entries.size)

        // Smart defaults: Lv 13 in Level mode, CiRCLE (25) in Version mode, first folder otherwise.
        assertEquals("13", SongSelectCatalog.defaultSubFolder(CategoryMode.LEVEL))
        assertEquals("25", SongSelectCatalog.defaultSubFolder(CategoryMode.VERSION))
        assertEquals("POPSアニメ", SongSelectCatalog.defaultSubFolder(CategoryMode.GENRE))
        assertEquals("UNPLAYED", SongSelectCatalog.defaultSubFolder(CategoryMode.RANK))
        assertEquals("FAV_ALL", SongSelectCatalog.defaultSubFolder(CategoryMode.FAVORITE))
        assertEquals("ALL_SONGS", SongSelectCatalog.defaultSubFolder(CategoryMode.ALL))
    }

    // ------------------------------------------------------------------ folder membership

    @Test
    fun genreFolderFiltersByExactGenreName() {
        val songs = listOf(
            song("a", genre = "maimai"),
            song("b", genre = "POPSアニメ"),
            song("c", genre = "宴会場", chartType = "UTAGE"),
        )
        val entries = SongSelectQuery.buildEntriesForFolder(songs, CategoryMode.GENRE, "宴会場", 5, emptySet(), emptyMap())
        assertEquals(listOf("c"), entries.map { it.song.id })
        assertNull(entries.first().lockedSlot)
    }

    @Test
    fun levelFolderListsEveryExactChartAndLocksItsSlot() {
        val songs = listOf(
            song("dual", levels = listOf(lv(4, "13"), lv(5, "13+"), lv(6, "13+"))),
            song("utage", chartType = "UTAGE", levels = listOf(lv(2, "13+"))),
            song("other", levels = listOf(lv(5, "12+"))),
        )
        val entries = SongSelectQuery.buildEntriesForFolder(songs, CategoryMode.LEVEL, "13+", 5, emptySet(), emptyMap())
        // Utage lives in 宴会場, not in level folders; both MASTER and Re:MASTER 13+ charts are listed.
        assertEquals(listOf("dual" to 5, "dual" to 6), entries.map { it.song.id to it.lockedSlot })
        assertEquals(5, SongSelectQuery.resolvedSlot(entries[0], preferredSlot = 4))
        assertEquals(6, SongSelectQuery.resolvedSlot(entries[1], preferredSlot = 4))
    }

    @Test
    fun versionFolderOnlyContainsRemoteSongsOfThatVersion() {
        val songs = listOf(
            song("r25", versionId = 25),
            song("r13", versionId = 13),
            song("local", versionId = 25, source = SongSource.LOCAL),
        )
        val entries = SongSelectQuery.buildEntriesForFolder(songs, CategoryMode.VERSION, "25", 5, emptySet(), emptyMap())
        assertEquals(listOf("r25"), entries.map { it.song.id })
    }

    @Test
    fun favoriteFolderUsesTheFavoritesSet() {
        val songs = listOf(song("a"), song("b"), song("c"))
        val entries = SongSelectQuery.buildEntriesForFolder(songs, CategoryMode.FAVORITE, "FAV_ALL", 5, setOf("a", "c"), emptyMap())
        assertEquals(listOf("a", "c"), entries.map { it.song.id })
    }

    @Test
    fun allModeSubFoldersSplitDxStdAndLocal() {
        val songs = listOf(
            song("dx", chartType = "DX"),
            song("std", chartType = "STD"),
            song("local", chartType = null, source = SongSource.LOCAL),
            song("builtin", chartType = null, source = SongSource.BUILTIN),
            song("utage", chartType = "UTAGE"),
        )
        fun ids(sub: String) = SongSelectQuery.buildEntriesForFolder(songs, CategoryMode.ALL, sub, 5, emptySet(), emptyMap()).map { it.song.id }
        assertEquals(listOf("dx", "std", "local", "builtin", "utage"), ids("ALL_SONGS"))
        assertEquals(listOf("dx"), ids("DX_ONLY"))
        assertEquals(listOf("std"), ids("STD_ONLY"))
        assertEquals(listOf("local", "builtin"), ids("LOCAL_ONLY"))
    }

    @Test
    fun rankFoldersFollowTheWebAchievementAndLampBoundaries() {
        val songs = (1..8).map { song("s$it") }
        val pbs = mapOf(
            pbKey("s1", 5) to pb(96.9), // BELOW_S
            pbKey("s2", 5) to pb(97.0), // S
            pbKey("s3", 5) to pb(98.99), // S
            pbKey("s4", 5) to pb(99.0), // SS
            pbKey("s5", 5) to pb(100.0), // SSS
            pbKey("s6", 5) to pb(99.5, lamp = "FC"), // FC (not AP)
            pbKey("s7", 5) to pb(100.5, lamp = "AP+"), // SSS + FC + AP
            // s8 unplayed
        )
        fun ids(sub: String) = SongSelectQuery.buildEntriesForFolder(songs, CategoryMode.RANK, sub, 5, emptySet(), pbs).map { it.song.id }.toSet()
        assertEquals(setOf("s8"), ids("UNPLAYED"))
        assertEquals(setOf("s1"), ids("BELOW_S"))
        assertEquals(setOf("s2", "s3"), ids("S"))
        assertEquals(setOf("s4", "s6"), ids("SS"))
        assertEquals(setOf("s5", "s7"), ids("SSS"))
        assertEquals(setOf("s6", "s7"), ids("FC"))
        assertEquals(setOf("s7"), ids("AP"))
    }

    @Test
    fun rankFoldersResolveThePreferredDifficultySlot() {
        val s = song("x", levels = listOf(lv(4, "12", 12.0), lv(5, "13", 13.0)))
        val pbs = mapOf(pbKey("x", 4) to pb(95.0), pbKey("x", 5) to pb(100.0))
        val atMaster = SongSelectQuery.buildEntriesForFolder(listOf(s), CategoryMode.RANK, "SSS", 5, emptySet(), pbs)
        val atExpert = SongSelectQuery.buildEntriesForFolder(listOf(s), CategoryMode.RANK, "SSS", 4, emptySet(), pbs)
        assertEquals(1, atMaster.size)
        assertEquals(0, atExpert.size)
    }

    // ------------------------------------------------------------------ search / filters

    @Test
    fun searchCoversAllSongsAndAllSearchableFields() {
        val songs = listOf(
            song("music000001", title = "NIGHT OF FIRE", artist = "NAOKI", genre = "maimai", sortName = "ナイトオブファイア",
                levels = listOf(lv(5, "13", designer = "小鳥遊さん"))),
            song("matroshka-000002", title = "マトリョシカ", artist = "ハチ", genre = "niconicoボーカロイド"),
            song("music000003", title = "Other", artist = "Someone", genre = "東方Project"),
        )
        fun search(q: String, bgaOnly: Boolean = false) = SongSelectQuery.applyFilter(
            songs, CategoryMode.GENRE, "東方Project", 5, emptySet(), emptyMap(), q, bgaOnly, SortMode.DEFAULT,
        ).map { it.song.id }

        // A query ignores the active folder (东方Project) and searches the whole library.
        assertEquals(listOf("music000001"), search("night"))
        assertEquals(listOf("music000001"), search("ファイア")) // sortName / kana
        assertEquals(listOf("music000001"), search("naoki")) // artist
        assertEquals(listOf("music000001"), search("小鳥遊")) // designer
        assertEquals(listOf("matroshka-000002"), search("matro")) // id
        assertEquals(listOf("matroshka-000002"), search("マトリョシカ")) // title
        assertEquals(emptyList<String>(), search("nothing-matches"))
        // No query → the folder filter is active.
        assertEquals(listOf("music000003"), search(""))
    }

    @Test
    fun bgaOnlyFilterRequiresVideoOrLocalPv() {
        val songs = listOf(
            song("remote-video", video = "v/pv.mp4"),
            song("remote-novideo", video = null),
            song("local-pv", source = SongSource.LOCAL, chartType = null, video = null)
                .copy(videoPath = "/data/user/0/com.maitouch.dx/files/songs/local-pv/pv.mp4"),
        )
        val all = SongSelectQuery.applyFilter(songs, CategoryMode.ALL, "ALL_SONGS", 5, emptySet(), emptyMap(), "", true, SortMode.DEFAULT)
        assertEquals(listOf("remote-video", "local-pv"), all.map { it.song.id })
        assertTrue(all.all { it.song.hasBga })
        assertFalse(songs[1].hasBga)
    }

    // ------------------------------------------------------------------ sorting

    @Test
    fun levelSortsUseDecimalConstantsWithMusicIdTieBreak() {
        val songs = listOf(
            song("low", levels = listOf(lv(5, "12+", 12.7)), musicId = 3),
            song("mid", levels = listOf(lv(5, "13", 13.0)), musicId = 1),
            song("highA", levels = listOf(lv(5, "14", 14.0)), musicId = 9),
            song("highB", levels = listOf(lv(5, "14", 14.0)), musicId = 2),
        )
        fun sort(m: SortMode) = SongSelectQuery.applyFilter(songs, CategoryMode.ALL, "ALL_SONGS", 5, emptySet(), emptyMap(), "", false, m).map { it.song.id }
        assertEquals(listOf("low", "mid", "highB", "highA"), sort(SortMode.LEVEL_ASC))
        assertEquals(listOf("highB", "highA", "mid", "low"), sort(SortMode.LEVEL_DESC))
    }

    @Test
    fun achievementAndDxSortsPutUnplayedLastWhenDescending() {
        val songs = listOf(song("a"), song("b"), song("c"))
        val pbs = mapOf(pbKey("a", 5) to pb(97.5, dx = 800), pbKey("c", 5) to pb(100.25, dx = 950))
        fun sort(m: SortMode) = SongSelectQuery.applyFilter(songs, CategoryMode.ALL, "ALL_SONGS", 5, emptySet(), pbs, "", false, m).map { it.song.id }
        assertEquals(listOf("c", "a", "b"), sort(SortMode.ACH_DESC))
        assertEquals(listOf("a", "c", "b"), sort(SortMode.ACH_ASC))
        assertEquals(listOf("c", "a", "b"), sort(SortMode.DX_DESC))
    }

    @Test
    fun bpmAndVersionSorts() {
        val songs = listOf(
            song("v25slow", bpm = 100.0, versionId = 25, musicId = 5),
            song("v13fast", bpm = 200.0, versionId = 13, musicId = 3),
            song("v25fast", bpm = 180.0, versionId = 25, musicId = 1),
        )
        fun sort(m: SortMode) = SongSelectQuery.applyFilter(songs, CategoryMode.ALL, "ALL_SONGS", 5, emptySet(), emptyMap(), "", false, m).map { it.song.id }
        assertEquals(listOf("v13fast", "v25fast", "v25slow"), sort(SortMode.BPM_DESC))
        assertEquals(listOf("v25slow", "v25fast", "v13fast"), sort(SortMode.BPM_ASC))
        assertEquals(listOf("v25fast", "v25slow", "v13fast"), sort(SortMode.VER_DESC))
        assertEquals(listOf("v13fast", "v25fast", "v25slow"), sort(SortMode.VER_ASC))
    }

    @Test
    fun titleSortUsesSortNameWithJapaneseCollation() {
        val songs = listOf(
            song("ka", sortName = "カキクケコ", title = "カキクケコ"),
            song("a", sortName = "アイウエオ", title = "アイウエオ"),
            song("sa", sortName = "サシスセソ", title = "サシスセソ"),
        )
        val sorted = SongSelectQuery.applyFilter(songs, CategoryMode.ALL, "ALL_SONGS", 5, emptySet(), emptyMap(), "", false, SortMode.TITLE_ASC)
        assertEquals(listOf("a", "ka", "sa"), sorted.map { it.song.id })
    }

    @Test
    fun levelModeDefaultSortIsAscendingConstantThenGenreId() {
        val songs = listOf(
            song("high", genre = "maimai", levels = listOf(lv(5, "13", 13.7))),
            song("low", genre = "maimai", levels = listOf(lv(5, "13", 13.1))),
            song("mid", genre = "maimai", levels = listOf(lv(5, "13", 13.4))),
        )
        val directory = SongSelectQuery.buildEntriesForFolder(songs, CategoryMode.LEVEL, "13", 5, emptySet(), emptyMap())
        assertEquals(3, directory.size)
        val sorted = SongSelectQuery.applyFilter(
            songs, CategoryMode.LEVEL, "13", 5, emptySet(), emptyMap(), "", false, SortMode.DEFAULT,
        )
        assertEquals(listOf("low", "mid", "high"), sorted.map { it.song.id })
    }

    @Test
    fun genreModeDefaultSortKeepsLibraryOrder() {
        val songs = listOf(song("z", orderIndex = 1), song("a", orderIndex = 2), song("m", orderIndex = 3))
        val sorted = SongSelectQuery.applyFilter(songs, CategoryMode.GENRE, "maimai", 5, emptySet(), emptyMap(), "", false, SortMode.DEFAULT)
        assertEquals(listOf("z", "a", "m"), sorted.map { it.song.id })
    }

    // ------------------------------------------------------------------ stats / counterpart / resolution

    @Test
    fun folderStatsCountClearSssFcAndAp() {
        val songs = (1..6).map { song("s$it") }
        val pbs = mapOf(
            pbKey("s1", 5) to pb(79.99, lamp = "NONE"), // not cleared
            pbKey("s2", 5) to pb(80.0, lamp = "CLEAR"), // cleared
            pbKey("s3", 5) to pb(99.99, lamp = "FC+"), // cleared + fc
            pbKey("s4", 5) to pb(100.0, lamp = "FC"), // cleared + sss + fc
            pbKey("s5", 5) to pb(100.5, lamp = "AP"), // cleared + sss + fc + ap
            pbKey("s6", 5) to pb(101.0, lamp = "AP+"), // cleared + sss + fc + ap
        )
        val entries = songs.map { SelectableEntry(it) }
        val stats = SongSelectQuery.folderStats(entries, 5, pbs)
        assertEquals(FolderStats(total = 6, cleared = 5, sss = 3, fc = 4, ap = 2), stats)
    }

    @Test
    fun counterpartSwitchFindsTheDxStdPairInsideTheFolder() {
        val dx = song("dx", chartType = "DX", counterpartId = "std", levels = listOf(lv(5, "13")))
        val std = song("std", chartType = "STD", counterpartId = "dx", levels = listOf(lv(5, "13")))
        val entries = listOf(SelectableEntry(dx), SelectableEntry(std))
        assertEquals(1, SongSelectQuery.findCounterpartInFolder(entries, 0))
        assertEquals(0, SongSelectQuery.findCounterpartInFolder(entries, 1))
        assertNull(SongSelectQuery.findCounterpartInFolder(listOf(SelectableEntry(song("lonely", counterpartId = null))), 0))
        // Counterpart exists but is outside the current folder → caller switches to Genre mode.
        val other = song("other", counterpartId = "std")
        assertEquals(null, SongSelectQuery.findCounterpartInFolder(listOf(SelectableEntry(other)), 0))
    }

    @Test
    fun resolvedLevelPrefersExactThenNearestLowerThenLast() {
        val s = song("x", levels = listOf(lv(2, "5", 5.0), lv(4, "11", 11.0), lv(5, "13", 13.0)))
        assertEquals(5, s.resolvedLevel(5).slot)
        // Like the web: nearest LOWER slot (no ADVANCED chart → BASIC at slot 2, not EXPERT).
        assertEquals(2, s.resolvedLevel(3).slot)
        assertEquals(2, s.resolvedLevel(2).slot) // exact BASIC
        assertEquals(5, s.resolvedLevel(6).slot) // no Re:MASTER → MASTER
        // Below every slot: web's `lower ?? sorted[last]` → the highest difficulty.
        assertEquals(5, s.resolvedLevel(1).slot)
        assertEquals("MASTER", s.level(5)?.name)
        assertNull(s.level(3))
        // Empty level list falls back to a MASTER placeholder.
        val empty = song("empty", levels = emptyList())
        assertEquals(5, empty.resolvedLevel(4).slot)
        assertEquals("?", empty.resolvedLevel(4).level)
    }

    @Test
    fun numericValueFallsBackToLevelTextWhenConstantIsMissing() {
        assertEquals(13.6, SongLevelEntry(5, "MASTER", "13+").numericValue, 1e-9)
        assertEquals(13.0, SongLevelEntry(5, "MASTER", "13").numericValue, 1e-9)
        assertEquals(0.0, SongLevelEntry(5, "MASTER", "?").numericValue, 1e-9)
        // stored constant wins over the text
        assertEquals(13.3, SongLevelEntry(5, "MASTER", "13+", constant = 13.3).numericValue, 1e-9)
    }

    @Test
    fun difficultyMetaAndAccentColors() {
        assertEquals("BAS", SongSelectCatalog.diffMeta(song("a", levels = listOf(lv(2, "3"))), 2)!!.short)
        val utage = song("u", chartType = "UTAGE", levels = listOf(lv(2, "12+"))).copy(utageKanji = "蛸")
        val meta = SongSelectCatalog.diffMeta(utage, 2)
        assertEquals("宴", meta.short)
        assertEquals("宴 [蛸]", meta.name)
        assertEquals(SongSelectCatalog.UTAGE_COLOR, meta.color)
        assertEquals(SongSelectCatalog.UTAGE_COLOR, SongSelectCatalog.accentColor(utage, 2))
        assertEquals(0xFF9b51e0L, SongSelectCatalog.accentColor(song("m"), 5))
    }
}
