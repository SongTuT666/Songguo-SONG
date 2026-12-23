package com.songguomusic.app.ui

import com.songguomusic.app.ui.components.AmbientInterruptResolution
import com.songguomusic.app.ui.components.COVER_AMBIENT_CROSSFADE_MILLIS
import com.songguomusic.app.ui.components.CoverAmbientCrossfadeEasing
import com.songguomusic.app.ui.components.resolveInterruptedAmbientOutgoing
import com.songguomusic.app.ui.components.resolveRetainedDiffusionValue
import com.songguomusic.app.ui.screens.player.playerLyricsAllowsCustomHomeBackground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeBackgroundAndPlayerLyricsPolicyTest {

    @Test
    fun playerLyricsNeverInheritsCustomHomeBackground() {
        assertFalse(
            "Player lyrics backdrop must keep track cover diffusion instead of custom home wallpaper",
            playerLyricsAllowsCustomHomeBackground(),
        )
        assertFalse(
            "Player route must not be included in CustomBackgroundPageRoutes",
            Routes.PLAYER in CustomBackgroundPageRoutes,
        )
    }

    @Test
    fun artworkDiffusionRetainsPreviousBitmapWhileNextTrackLoads() {
        assertEquals(
            "prev_song_bitmap",
            resolveRetainedDiffusionValue(
                hasTarget = true,
                cached = null,
                previous = "prev_song_bitmap",
                loadFailed = false,
            ),
        )
        assertEquals(
            "next_cached_bitmap",
            resolveRetainedDiffusionValue(
                hasTarget = true,
                cached = "next_cached_bitmap",
                previous = "prev_song_bitmap",
                loadFailed = false,
            ),
        )
        assertNull(
            resolveRetainedDiffusionValue(
                hasTarget = false,
                cached = null,
                previous = "prev_song_bitmap",
                loadFailed = false,
            ),
        )
        assertNull(
            resolveRetainedDiffusionValue(
                hasTarget = true,
                cached = null,
                previous = "prev_song_bitmap",
                loadFailed = true,
            ),
        )
    }

    @Test
    fun homeAmbientCrossfadeUsesSmoothDurationGentleStartAndInterruptBlending() {
        assertTrue(
            "Home ambient crossfade duration should be comfortably unhurried (>= 500ms)",
            COVER_AMBIENT_CROSSFADE_MILLIS >= 500,
        )
        assertEquals(0f, CoverAmbientCrossfadeEasing.transform(0f), 1e-4f)
        assertEquals(1f, CoverAmbientCrossfadeEasing.transform(1f), 1e-4f)
        val early = CoverAmbientCrossfadeEasing.transform(0.10f)
        val mid = CoverAmbientCrossfadeEasing.transform(0.50f)
        val late = CoverAmbientCrossfadeEasing.transform(0.90f)
        assertTrue("Easing should stay strictly monotonic", early > 0f && mid > early && late > mid && late < 1f)
        assertTrue("Early phase should ease in gently without a sudden initial jump ($early)", early < 0.14f)

        // Interrupting immediately (e.g., palette tint arriving a few ms after cover diffusion)
        // must KEEP_PREVIOUS rather than snapping to the unshown intermediate target!
        assertEquals(
            AmbientInterruptResolution.KEEP_PREVIOUS,
            resolveInterruptedAmbientOutgoing(hasPrevious = true, progress = 0f),
        )
        assertEquals(
            AmbientInterruptResolution.KEEP_PREVIOUS,
            resolveInterruptedAmbientOutgoing(hasPrevious = true, progress = 0.002f),
        )
        assertEquals(
            AmbientInterruptResolution.BLEND_IN_FLIGHT,
            resolveInterruptedAmbientOutgoing(hasPrevious = true, progress = 0.25f),
        )
        assertEquals(
            AmbientInterruptResolution.BLEND_IN_FLIGHT,
            resolveInterruptedAmbientOutgoing(hasPrevious = true, progress = 0.80f),
        )
        assertEquals(
            AmbientInterruptResolution.USE_CURRENT,
            resolveInterruptedAmbientOutgoing(hasPrevious = true, progress = 1f),
        )
        assertEquals(
            AmbientInterruptResolution.USE_CURRENT,
            resolveInterruptedAmbientOutgoing(hasPrevious = false, progress = 0.5f),
        )
        assertEquals(
            AmbientInterruptResolution.USE_CURRENT,
            resolveInterruptedAmbientOutgoing(hasPrevious = true, progress = Float.NaN),
        )
    }
}
