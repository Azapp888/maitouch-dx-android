package com.maitouch.dx.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the bundled offline practice charts (web parity: `BUILTIN_SONGS` in src/builtinCharts.ts).
 * A fresh install with no remote media base must still have playable charts, so the 4 entries
 * must carry inline maidata and no remote URL dependency.
 */
class BuiltinChartsTest {

    private fun assetText(): String {
        val candidates = listOf(
            "src/main/assets/builtin_charts.json",
            "android/app/src/main/assets/builtin_charts.json",
        )
        val file = candidates.map(::File).firstOrNull { it.isFile }
            ?: error("builtin_charts.json asset not found from ${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun parsesAllFourWebBuiltinSongs() {
        val songs = BuiltinCharts.parse(assetText())
        assertEquals(4, songs.size)
        assertEquals(
            listOf("builtin-warmup", "builtin-slides", "builtin-breaks", "builtin-rush"),
            songs.map { it.id },
        )
        assertTrue(songs.all { it.source == SongSource.BUILTIN })
        assertTrue(songs.all { it.maidata.isNotBlank() })
        assertTrue(songs.all { it.remoteMaidataUrl == null && it.remoteTrackUrl == null && it.remoteVideoUrl == null })
        assertTrue(songs.all { it.audioPath == null })
        // Offline charts never need the remote media base.
        assertNull(RemoteRepo.resolveUrl(songs[0].remoteMaidataUrl, ""))
    }

    @Test
    fun keepsLevelsAndPresets() {
        val songs = BuiltinCharts.parse(assetText()).associateBy { it.id }
        val warmup = songs.getValue("builtin-warmup")
        assertEquals(listOf(3, 4), warmup.levels.map { it.slot })
        assertEquals(listOf("7", "10"), warmup.levels.map { it.level })
        assertEquals(0, warmup.synthPreset)
        assertEquals("LAB", warmup.chartTypeTag)
        assertEquals(120.0, warmup.bpm, 0.0)

        val rush = songs.getValue("builtin-rush")
        assertEquals(listOf(5, 6), rush.levels.map { it.slot })
        assertEquals("14+", rush.levels[1].level)
        assertEquals(3, rush.synthPreset)
    }

    @Test
    fun inlineMaidataHasTitleAndAtLeastOneChart() {
        for (song in BuiltinCharts.parse(assetText())) {
            assertTrue("${song.id} maidata title", song.maidata.contains("&title="))
            assertTrue("${song.id} maidata chart", song.maidata.contains("&inote_"))
            assertTrue("${song.id} maidata end", song.maidata.contains("E"))
        }
    }
}
