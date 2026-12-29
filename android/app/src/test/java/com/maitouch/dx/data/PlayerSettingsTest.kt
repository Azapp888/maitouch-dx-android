package com.maitouch.dx.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DEFAULT_SETTINGS parity with src/types.ts and JSON compatibility. */
class PlayerSettingsTest {

    @Test
    fun defaultsMatchWebDefaultSettings() {
        val s = DEFAULT_SETTINGS
        assertEquals(6.5, s.noteSpeed, 0.0)
        assertEquals(7.0, s.touchSpeed, 0.0)
        assertEquals(0, s.offsetAMs)
        assertEquals(0, s.offsetBMs)
        assertEquals(1.0, s.playbackSpeed, 0.0)
        assertFalse(s.autoPlay)
        assertFalse(s.hMirror)
        assertFalse(s.vMirror)
        assertFalse(s.showSensors)
        assertTrue(s.showFastLate)
        assertTrue(s.showTouchPoints)
        assertTrue(s.showBga)
        assertTrue(s.showFps)
        assertEquals(1.05, s.noteScale, 0.0)
        assertEquals(0.65, s.bgDim, 0.0)
        assertEquals(CenterDisplayMode.ACH_ADD, s.centerDisplay)
        assertEquals(0.75, s.volBgm, 0.0)
        assertEquals(0.55, s.volAnswer, 0.0)
        assertEquals(0.85, s.volJudge, 0.0)
        assertEquals(0.8, s.volSlide, 0.0)
        assertEquals("", s.remoteLibraryUrl)
        // Exactly 21 fields, like PlayerSettings in src/types.ts.
        assertEquals(21, Json { encodeDefaults = true }.encodeToJsonElement(PlayerSettings.serializer(), s).jsonObject.size)
        // The persisted form is playerSettings.toJson() — every field present, web field names.
        assertEquals(21, Json.parseToJsonElement(PlayerSettings.toJson(s)).jsonObject.size)
    }

    @Test
    fun jsonUsesTheExactWebSnakeCaseNames() {
        val obj = Json { encodeDefaults = true }.encodeToJsonElement(PlayerSettings.serializer(), DEFAULT_SETTINGS).jsonObject
        for (key in listOf(
            "note_speed", "touch_speed", "offset_a_ms", "offset_b_ms", "playback_speed",
            "auto_play", "h_mirror", "v_mirror", "show_sensors", "show_fast_late",
            "show_touch_points", "show_bga", "show_fps", "note_scale", "bg_dim",
            "center_display", "vol_bgm", "vol_answer", "vol_judge", "vol_slide",
            "remote_library_url",
        )) {
            assertNotNull("missing $key", obj[key])
        }
        assertEquals("ach_add", obj["center_display"]!!.jsonPrimitive.content)
    }

    @Test
    fun roundTripAndPartialPayloadKeepDefaults() {
        val custom = DEFAULT_SETTINGS.copy(
            noteSpeed = 8.25,
            hMirror = true,
            centerDisplay = CenterDisplayMode.DX_SCORE,
            remoteLibraryUrl = "https://cdn.example.com/maimai",
        )
        val json = PlayerSettings.toJson(custom)
        assertEquals(custom, PlayerSettings.fromJsonOrNull(json))

        // Web localStorage behaviour: {...DEFAULT_SETTINGS, ...stored} — old payloads keep defaults.
        val partial = PlayerSettings.fromJsonOrNull("""{"note_speed":7.00,"vol_judge":1.0}""")
        assertNotNull(partial)
        assertEquals(7.0, partial!!.noteSpeed, 0.0)
        assertEquals(1.0, partial.volJudge, 0.0)
        assertEquals(7.0, partial.touchSpeed, 0.0)
        assertEquals(CenterDisplayMode.ACH_ADD, partial.centerDisplay)
        assertTrue(partial.showBga)

        assertNull(PlayerSettings.fromJsonOrNull(null))
        assertNull(PlayerSettings.fromJsonOrNull("not json"))
        assertEquals(DEFAULT_SETTINGS, PlayerSettings.fromJsonOrNull("{}"))
    }

    @Test
    fun enginePayloadContainsExactlyTheSevenEngineFields() {
        val s = DEFAULT_SETTINGS.copy(
            noteSpeed = 10.25,
            touchSpeed = 8.5,
            offsetAMs = -15,
            offsetBMs = 6,
            autoPlay = true,
            hMirror = true,
            vMirror = false,
        )
        val obj: JsonObject = Json.parseToJsonElement(s.toEngineJson()).jsonObject
        assertEquals(7, obj.size)
        assertEquals(10.25, obj["note_speed"]!!.jsonPrimitive.double, 0.0)
        assertEquals(8.5, obj["touch_speed"]!!.jsonPrimitive.double, 0.0)
        assertEquals(-15.0, obj["offset_a_ms"]!!.jsonPrimitive.double, 0.0)
        assertEquals(6.0, obj["offset_b_ms"]!!.jsonPrimitive.double, 0.0)
        assertEquals("true", obj["auto_play"]!!.jsonPrimitive.content)
        assertEquals("true", obj["h_mirror"]!!.jsonPrimitive.content)
        assertEquals("false", obj["v_mirror"]!!.jsonPrimitive.content)
    }

    @Test
    fun centerDisplayWireNamesMatchWeb() {
        assertEquals(
            listOf("ach_add", "ach_sub_101", "combo", "dx_score"),
            CenterDisplayMode.entries.map { it.wire },
        )
        assertEquals(CenterDisplayMode.ACH_SUB_101, CenterDisplayMode.fromWire("ach_sub_101"))
        assertEquals(CenterDisplayMode.ACH_ADD, CenterDisplayMode.fromWire("bogus"))
    }
}
