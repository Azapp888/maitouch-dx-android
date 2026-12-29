package com.maitouch.dx.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of `extractMaidataMeta` (src/storage.ts). */
class MaidataMetaParserTest {

    @Test
    fun parsesHeaderFieldsAndDifficulties() {
        val text = """
            &title=Test Song
            &artist=Test Artist
            &wholebpm=145.5
            &lv_2=4
            &inote_2=
            (145.5){4}1,2,3,4,
            &lv_5=13+
            &inote_5=
            (145.5){4}1,2,3,4,5-1[4:1],E
            &lv_6=14+
            &inote_6=(145.5){16}1/2/3/4,
        """.trimIndent()
        val meta = MaidataMetaParser.parse(text)
        assertEquals("Test Song", meta.title)
        assertEquals("Test Artist", meta.artist)
        assertEquals(145.5, meta.bpm, 1e-9)
        assertEquals(listOf(2, 5, 6), meta.levels.map { it.slot })
        assertEquals(listOf("BASIC", "MASTER", "Re:MASTER"), meta.levels.map { it.name })
        assertEquals(listOf("4", "13+", "14+"), meta.levels.map { it.level })
    }

    @Test
    fun slotsWithoutChartBodyAreIgnored() {
        val text = "&title=X\n&lv_4=12\n&inote_4=\n&lv_5=13\n&inote_5=\n(120){4}1,2,3,4,"
        val meta = MaidataMetaParser.parse(text)
        assertEquals(listOf(5), meta.levels.map { it.slot })
        assertEquals("MASTER", meta.levels.single().name)
    }

    @Test
    fun fallsBackToImportedChartPlaceholders() {
        val meta = MaidataMetaParser.parse("&inote_5=\n(120){4}1,2,3,4,")
        assertEquals("Imported Chart", meta.title)
        assertEquals("Unknown Artist", meta.artist)
        assertEquals(120.0, meta.bpm, 0.0)
        assertEquals(5, meta.levels.single().slot)
        assertEquals("?", meta.levels.single().level)
    }

    @Test
    fun usesBpmKeyWhenWholeBpmIsAbsentAndRejectsInvalidValues() {
        assertEquals(180.0, MaidataMetaParser.parse("&bpm=180\n&inote_5=x").bpm, 0.0)
        // JS Number("abc") || 120 → 120
        assertEquals(120.0, MaidataMetaParser.parse("&wholebpm=abc\n&inote_5=x").bpm, 0.0)
        assertEquals(120.0, MaidataMetaParser.parse("&wholebpm=0\n&inote_5=x").bpm, 0.0)
    }

    @Test
    fun emptyInputStillYieldsMasterDifficulty() {
        val meta = MaidataMetaParser.parse("")
        assertEquals("Imported Chart", meta.title)
        assertEquals(1, meta.levels.size)
        assertEquals(5, meta.levels.first().slot)
        assertEquals("?", meta.levels.first().level)
    }

    @Test
    fun stripsUtf8BomAndAcceptsCrlf() {
        val text = "\uFEFF&title=BOM Song\r\n&artist=A\r\n&wholebpm=150\r\n&lv_5=10\r\n&inote_5=\r\n1,2,3,4,\r\n"
        val meta = MaidataMetaParser.parse(text)
        assertEquals("BOM Song", meta.title)
        assertEquals(150.0, meta.bpm, 0.0)
        assertEquals("10", meta.levels.single().level)
    }

    @Test
    fun keysAreCaseInsensitiveAndChartBodyDoesNotLeakIntoNextKey() {
        val text = "&TITLE=Upper\n&INOTE_5=\nholdup\n&LV_5=11+\n&inote_5=(120){4}1,2,3,4,"
        val meta = MaidataMetaParser.parse(text)
        assertEquals("Upper", meta.title)
        assertTrue(meta.levels.single().level == "11+")
    }
}
