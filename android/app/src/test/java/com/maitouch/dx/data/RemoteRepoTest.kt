package com.maitouch.dx.data

import com.maitouch.dx.ui.GameSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteRepoTest {

    @Test
    fun previewCapIs256KiB() {
        assertEquals(262_144, RemoteRepo.PREVIEW_MAX_BYTES)
    }

    @Test
    fun resolvesRelativeSpecsAgainstTheConfiguredMediaBase() {
        assertEquals(
            "https://cdn.example.com/maimai/music011908/maidata.txt",
            RemoteRepo.resolveUrl("music011908/maidata.txt", "https://cdn.example.com/maimai"),
        )
        // Trailing/leading slashes are normalised, matching fetchRemoteLibrary's URL joining.
        assertEquals(
            "https://cdn.example.com/maimai/track.mp3",
            RemoteRepo.resolveUrl("/track.mp3", "https://cdn.example.com/maimai/"),
        )
    }

    @Test
    fun absoluteUrlsPassThroughAndBlankBaseDisablesRelativeSpecs() {
        assertEquals("https://other.example/x.mp3", RemoteRepo.resolveUrl("https://other.example/x.mp3", "https://cdn.example.com"))
        assertNull(RemoteRepo.resolveUrl("music011908/maidata.txt", ""))
        assertNull(RemoteRepo.resolveUrl("music011908/maidata.txt", null))
        assertNull(RemoteRepo.resolveUrl(null, "https://cdn.example.com"))
        assertNull(RemoteRepo.resolveUrl("  ", "https://cdn.example.com"))
    }

    @Test
    fun detectsAbsoluteAndValidRemoteUrls() {
        assertTrue(RemoteRepo.isAbsoluteUrl("http://a/b"))
        assertTrue(RemoteRepo.isAbsoluteUrl("HTTPS://a/b"))
        assertFalse(RemoteRepo.isAbsoluteUrl("music/bg.jpg"))
        assertFalse(RemoteRepo.isAbsoluteUrl(null))
        assertTrue(RemoteRepo.isValidRemoteUrl("https://cdn.example.com/maimai"))
        assertTrue(RemoteRepo.isValidRemoteUrl("http://192.168.1.2:8080/index.json"))
        assertFalse(RemoteRepo.isValidRemoteUrl("not a url"))
        assertFalse(RemoteRepo.isValidRemoteUrl(""))
        assertFalse(RemoteRepo.isValidRemoteUrl("ftp://cdn.example.com/x"))
    }

    @Test
    fun speedPresetsCycleLikeTheWebButton() {
        assertEquals(listOf(0.5, 0.75, 1.0, 1.25), GameSession.SPEED_PRESETS)
        assertEquals(0.75, GameSession.nextSpeedPreset(0.5), 0.0)
        assertEquals(1.0, GameSession.nextSpeedPreset(0.751), 0.0)
        assertEquals(1.25, GameSession.nextSpeedPreset(1.0), 0.0)
        assertEquals(0.5, GameSession.nextSpeedPreset(1.25), 0.0)
        // Unknown speed (e.g. slider-set 1.40) falls back to the first preset.
        assertEquals(0.5, GameSession.nextSpeedPreset(1.4), 0.0)
    }
}
