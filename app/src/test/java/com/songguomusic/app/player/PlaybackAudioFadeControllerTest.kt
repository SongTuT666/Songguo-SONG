package com.songguomusic.app.player

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.AudioTransitionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAudioFadeControllerTest {
    private fun testSong(
        id: Long,
        album: String,
        artist: String = "Artist A",
        source: MusicSource = MusicSource.NETEASE,
        albumId: String = "",
    ): Song = Song(
        id = id,
        title = "Track $id",
        artist = artist,
        album = album,
        albumId = if (source == MusicSource.LOCAL) album.hashCode().toLong() and 0x7FFFFFFFL else 0L,
        durationMs = 210_000L,
        path = null,
        dateAddedSec = 0L,
        track = id.toInt(),
        source = source,
        remoteId = id.toString(),
        platformData = if (albumId.isNotEmpty()) mapOf("album_id" to albumId) else emptyMap(),
    )

    @Test fun equalPowerCurvesAreMonotonicAndBounded() {
        assertEquals(0f, equalPowerFadeInGain(0f), 1e-5f)
        assertEquals(1f, equalPowerFadeInGain(1f), 1e-5f)
        assertEquals(1f, equalPowerFadeOutGain(0f), 1e-5f)
        assertEquals(0f, equalPowerFadeOutGain(1f), 1e-5f)
        assertEquals(0f, equalPowerFadeInGain(-1f), 1e-5f)
        assertEquals(1f, equalPowerFadeInGain(2f), 1e-5f)

        var prevIn = -1f
        var prevOut = 2f
        for (i in 0..20) {
            val t = i / 20f
            val gIn = equalPowerFadeInGain(t)
            val gOut = equalPowerFadeOutGain(t)
            assertTrue(gIn >= prevIn)
            assertTrue(gOut <= prevOut)
            // Equal-power property: sin^2 + cos^2 == 1
            assertEquals(1f, gIn * gIn + gOut * gOut, 1e-4f)
            prevIn = gIn
            prevOut = gOut
        }
    }

    @Test fun effectiveCrossfadeWindowClampsToAppleMusicRangeAndShortTracks() {
        assertEquals(4_000L, effectiveCrossfadeWindowMs(210_000L, 4))
        assertEquals(1_000L, effectiveCrossfadeWindowMs(210_000L, 0))
        assertEquals(12_000L, effectiveCrossfadeWindowMs(210_000L, 20))
        // Short track (< 10s) skips crossfade cleanly.
        assertEquals(0L, effectiveCrossfadeWindowMs(8_000L, 4))
        // 18s track with 12s requested caps at duration / 3 (6s).
        assertEquals(6_000L, effectiveCrossfadeWindowMs(18_000L, 12))
    }

    @Test fun crossfadeRespectsAppleMusicAlbumGaplessRuleAndAutoMixPlaceholder() {
        val albumTrack1 = testSong(1L, album = "Dark Side", artist = "Pink Floyd")
        val albumTrack2 = testSong(2L, album = "Dark Side", artist = "Pink Floyd")
        val otherAlbumTrack = testSong(3L, album = "Wish You Were Here", artist = "Pink Floyd")

        // Different albums in sequential order -> crossfade enabled.
        assertTrue(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // Consecutive tracks from the SAME album in sequential order -> gapless preserved (no crossfade).
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = albumTrack2,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // Shuffling the same album -> crossfade active just like Apple Music.
        assertTrue(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = albumTrack2,
                playMode = PlayMode.SHUFFLE,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // OFF and placeholder AUTO_MIX must NOT intervene in playback.
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.OFF,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.AUTO_MIX,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // Repeat-one and sleep-timer track-end stop never crossfade.
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.REPEAT_ONE,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = true,
            ),
        )
    }

    @Test fun fallbackOutroFadeAppliesOnlyInFinalWindowOfLongTracks() {
        val duration = 180_000L
        assertEquals(1f, trackOutroFadeGain(0L, duration), 1e-5f)
        assertEquals(1f, trackOutroFadeGain(duration - AUDIO_FADE_FALLBACK_OUTRO_MS, duration), 1e-5f)
        val half = trackOutroFadeGain(duration - AUDIO_FADE_FALLBACK_OUTRO_MS / 2, duration)
        assertTrue(half in 0.65f..0.76f)
        assertEquals(0f, trackOutroFadeGain(duration, duration), 1e-5f)
        assertEquals(1f, trackOutroFadeGain(9_500L, 9_900L), 1e-5f)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun pauseAndResumeFadeEnvelopesAreSmoothAndFollowCrossfadeMode() {
        assertTrue(AUDIO_FADE_PAUSE_MS in 380L..550L)
        assertTrue(AUDIO_FADE_RESUME_MS in 420L..620L)
        assertTrue(AUDIO_FADE_CROSSFADE_PAUSE_MS in 300L..480L)
        assertTrue(AUDIO_FADE_CROSSFADE_RESUME_MS in 320L..520L)
        assertEquals(1_200L, manualCrossfadeWindowMs(1))
        assertEquals(2_000L, manualCrossfadeWindowMs(2))
        assertEquals(2_200L, manualCrossfadeWindowMs(4))
        assertEquals(2_200L, manualCrossfadeWindowMs(12))

        // Perceptual single-track curve: smoother loudness taper than sine/cosine on linear AudioTrack.
        assertEquals(0f, perceptualFadeInGain(0f), 1e-5f)
        assertEquals(1f, perceptualFadeInGain(1f), 1e-5f)
        assertEquals(1f, perceptualFadeOutGain(0f), 1e-5f)
        assertEquals(0f, perceptualFadeOutGain(1f), 1e-5f)
        assertTrue(perceptualFadeOutGain(0.5f) < 0.30f)
        assertTrue(perceptualFadeInGain(0.5f) < 0.30f)

        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val controller = PlaybackAudioFadeController(scope)
        assertTrue(controller.enabled)
        controller.setTransitionMode(AudioTransitionMode.OFF, activePlayer = null)
        assertFalse(controller.enabled)
        controller.setTransitionMode(AudioTransitionMode.AUTO_MIX, activePlayer = null)
        assertFalse(controller.enabled)
        controller.setTransitionMode(AudioTransitionMode.CROSSFADE, activePlayer = null)
        assertTrue(controller.enabled)
    }
}
