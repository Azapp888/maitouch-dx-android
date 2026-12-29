package com.maitouch.dx.data

import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies the bundled catalog (assets/catalog.json, copied from public/catalog.json) and the
 * port of `fetchRemoteLibrary`: DX / STD / 宴会場 classification, constants, designers, note
 * counts and counterpart links.
 */
class CatalogCodecTest {

    private val catalogFile: File = listOf(
        File("src/main/assets/catalog.json"),
        File("app/src/main/assets/catalog.json"),
        File("../public/catalog.json"),
    ).firstOrNull { it.isFile } ?: error("catalog.json not found from ${File(".").absolutePath}")

    private val entries by lazy { CatalogCodec.parseEntries(catalogFile.readText(Charsets.UTF_8)) }
    private val songs by lazy { CatalogCodec.parseBundledCatalog(catalogFile.readText(Charsets.UTF_8), addedAt = 42L) }

    @Test
    fun rawCatalogHas1428EntriesAnd1422UniqueIds() {
        // parseEntries de-duplicates the 6 repeated catalog ids (1428 raw rows → 1422 songs).
        assertEquals(1422, entries.size)
        assertEquals(1422, entries.distinctBy { it.id }.size)
        val rawArray = kotlinx.serialization.json.Json.parseToJsonElement(catalogFile.readText(Charsets.UTF_8)).jsonArray
        assertEquals(1428, rawArray.size)
    }

    @Test
    fun bundledCatalogMapsToRoomReadySongs() {
        assertEquals(1422, songs.size)
        assertTrue(songs.all { it.source == SongSource.REMOTE })
        assertTrue(songs.all { it.id.startsWith("remote-") })
        assertTrue(songs.all { it.levels.isNotEmpty() })
        assertTrue(songs.all { it.maidata.isEmpty() })
        assertTrue(songs.all { it.addedAt == 42L })
        // orderIndex preserves the catalog order for the `default` sort.
        assertEquals(listOf(0, 1, 2), songs.take(3).map { it.orderIndex })
    }

    @Test
    fun chartTypesCoverDxStdAndUtage() {
        val byType = songs.groupingBy { it.chartType }.eachCount()
        // After de-duplicating the 6 repeated catalog ids: DX 829 / STD 543 / UTAGE 50.
        assertEquals(829, byType["DX"])
        assertEquals(543, byType["STD"])
        assertEquals(50, byType["UTAGE"])
        assertEquals(50, songs.count { it.genre == "宴会場" })
    }

    @Test
    fun dxSongKeepsConstantsDesignersNotesAndMediaSpecs() {
        val s = songs.first { it.id == "remote-music011908" }
        assertEquals("死ぬな！", s.title)
        assertEquals("シヌナ", s.sortName)
        assertEquals("こっちのけんと", s.artist)
        assertEquals(220.0, s.bpm, 0.0)
        assertEquals(11908, s.musicId)
        assertEquals(101, s.genreId)
        assertEquals("POPSアニメ", s.genre)
        assertEquals(25, s.versionId)
        assertEquals("CiRCLE", s.version)
        assertEquals("DX", s.chartType)
        assertEquals(4, s.levels.size)

        val master = s.levels.first { it.slot == 5 }
        assertEquals("MASTER", master.name)
        assertEquals("13", master.level)
        assertEquals(19, master.levelId)
        assertEquals(13.3, master.constant!!, 1e-9)
        assertEquals("ロシェ@ペンギン", master.designer)
        assertEquals(641, master.maxNotes)
        assertEquals(13.3, master.numericValue, 1e-9)

        // Relative media specs are kept as-is and resolved later against remote_library_url.
        assertEquals("music011908/maidata.txt", s.remoteMaidataUrl)
        assertEquals("music001908/track.mp3", s.remoteTrackUrl)
        assertEquals("music011908/bg.jpg", s.remoteBgUrl)
        assertEquals("001908/pv.mp4", s.remoteVideoUrl)
        assertTrue(s.hasBga)
        assertTrue(s.hasPlayableAudio)
    }

    @Test
    fun stdSongIsClassifiedAsStandard() {
        val s = songs.first { it.id == "remote-music000717" }
        assertEquals("STD", s.chartType)
        // Raw type tag stays "STD"; the UI pill maps it to スタンダード (ChartTypePill).
        assertEquals("STD", s.chartTypeTag)
        assertEquals("DX", songs.first { it.id == "remote-music011908" }.chartTypeTag)
        assertTrue(s.levels.any { it.slot == 5 && it.level == "13" })
    }

    @Test
    fun utageSongKeepsKanjiCommentStampAndQuestionMarkLevel() {
        val s = songs.first { it.id == "remote-music100207" }
        assertEquals("UTAGE", s.chartType)
        assertEquals("蛸", s.utageKanji)
        assertEquals("LET'S PARTY!", s.utageComment)
        assertEquals("宴会場", s.genre)
        assertEquals("12+", s.levels.first().level)
        // Utage charts show the level with a `?` suffix in the official cabinet.
        assertEquals("12+?", s.levels.first().displayLevel(s.chartType))
        assertNull(s.remoteVideoUrl)
        assertNull(s.remoteTrackUrl)
        assertNotNull(s.remoteMaidataUrl)
        assertEquals("remote-${s.id.removePrefix("remote-")}", s.id)
    }

    @Test
    fun counterpartIdsArePrefixedLikeTheWeb() {
        val withCp = entries.first { !it.counterpartId.isNullOrBlank() }
        val s = songs.first { it.id == "remote-${withCp.id}" }
        assertEquals("remote-${withCp.counterpartId}", s.counterpartId)
        assertNotNull(songs.firstOrNull { it.id == s.counterpartId })
    }

    @Test
    fun assetsContainAllSfxAndSkinFiles() {
        val root = catalogFile.parentFile!!
        val sfx = File(root, "sfx").listFiles { f -> f.extension == "mp3" }?.map { it.nameWithoutExtension }?.toSet() ?: emptySet()
        assertEquals(
            setOf(
                "answer", "tap_perfect", "tap_great", "tap_good", "tap_ex", "break", "break_tap",
                "slide", "slide_break", "touch", "touch_hanabi", "track_start", "all_perfect",
            ),
            sfx,
        )
        assertEquals(13, sfx.size)
        val skin = File(root, "skin").listFiles { f -> f.extension == "png" }?.map { it.name }?.toSet() ?: emptySet()
        assertEquals(52, skin.size)
        assertTrue(skin.containsAll(listOf("tap.png", "break_2000.png", "outline.png", "judge_p.png", "touch.png")))
        assertFalse(File(root, "catalog.json").length() == 0L)
    }
}
