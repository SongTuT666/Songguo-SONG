package com.songguomusic.app.player

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSeekBufferPolicyTest {

    @Test
    fun loadControlBufferThresholdsExceedHardwareAudioTrackRing() {
        // AudioTrack Hi-Res PCM ring is up to 500 ms (480 ms on 96 kHz Float32); initial playback
        // threshold must comfortably exceed one full ring and rebuffer threshold must prevent thrashing.
        assertTrue(
            "bufferForPlaybackMs must exceed 500 ms AudioTrack buffer, was $PLAYBACK_BUFFER_FOR_PLAYBACK_MS",
            PLAYBACK_BUFFER_FOR_PLAYBACK_MS >= 1_000,
        )
        assertTrue(
            "bufferForPlaybackAfterRebufferMs must provide rebuffer cushion, was $PLAYBACK_BUFFER_AFTER_REBUFFER_MS",
            PLAYBACK_BUFFER_AFTER_REBUFFER_MS >= 2_500,
        )
    }

    @Test
    fun detectsColdMidTrackSeekOutsideWarmBuffer() {
        // Currently at 5 s with 18 s buffered forward.
        assertTrue(isTargetInsideWarmBuffer(targetMs = 12_000L, currentPositionMs = 5_000L, bufferedPositionMs = 18_000L))
        assertFalse(isTargetInsideWarmBuffer(targetMs = 100_000L, currentPositionMs = 5_000L, bufferedPositionMs = 18_000L))
        // Backward drag inside 85 s RAM back-buffer stays warm.
        assertTrue(isTargetInsideWarmBuffer(targetMs = 30_000L, currentPositionMs = 95_000L, bufferedPositionMs = 110_000L))
        assertFalse(isTargetInsideWarmBuffer(targetMs = 5_000L, currentPositionMs = 105_000L, bufferedPositionMs = 120_000L))
    }

    @Test
    fun liveOnlinePlaybackStarvationAndBackgroundHeadroomGateCorrectly() {
        assertTrue(
            isLiveOnlinePlaybackStarved(
                isLocal = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                totalBufferedDurationMs = 0L,
                bufferedPositionMs = 100_000L,
                durationMs = 200_000L,
            ),
        )
        assertTrue(
            isLiveOnlinePlaybackStarved(
                isLocal = false,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                totalBufferedDurationMs = 2_100L,
                bufferedPositionMs = 102_100L,
                durationMs = 200_000L,
            ),
        )
        assertFalse(
            isLiveOnlinePlaybackStarved(
                isLocal = false,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                totalBufferedDurationMs = 12_000L,
                bufferedPositionMs = 112_000L,
                durationMs = 200_000L,
            ),
        )
        assertFalse(
            isLiveOnlinePlaybackStarved(
                isLocal = false,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                totalBufferedDurationMs = 500L,
                bufferedPositionMs = 199_500L,
                durationMs = 200_000L,
            ),
        )
        assertFalse(
            isLiveOnlinePlaybackStarved(
                isLocal = true,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                totalBufferedDurationMs = 0L,
                bufferedPositionMs = 0L,
                durationMs = 200_000L,
            ),
        )

        // Post-seek cooldown blocks online background work, but never blocks local playback.
        assertFalse(
            hasBackgroundPlaybackHeadroom(
                isLocalCurrentSong = false,
                starvedOrBuffering = false,
                lastManualSeekAtElapsedMs = 10_000L,
                nowElapsedMs = 12_500L,
                seekCooldownMs = 5_000L,
            ),
        )
        assertTrue(
            hasBackgroundPlaybackHeadroom(
                isLocalCurrentSong = false,
                starvedOrBuffering = false,
                lastManualSeekAtElapsedMs = 10_000L,
                nowElapsedMs = 15_500L,
                seekCooldownMs = 5_000L,
            ),
        )
        assertTrue(
            hasBackgroundPlaybackHeadroom(
                isLocalCurrentSong = true,
                starvedOrBuffering = true,
                lastManualSeekAtElapsedMs = 10_000L,
                nowElapsedMs = 10_500L,
                seekCooldownMs = 5_000L,
            ),
        )
    }

    @Test
    fun yieldsOnlineFusionPlanningOnColdSeekAndRespectsCooldownAndBufferHeadroom() {
        assertTrue(shouldYieldOnlineFusionOnSeek(onlineFusion = true, fusionState = "planning", insideWarmBuffer = false))
        assertFalse(shouldYieldOnlineFusionOnSeek(onlineFusion = true, fusionState = "planning", insideWarmBuffer = true))
        assertFalse(shouldYieldOnlineFusionOnSeek(onlineFusion = false, fusionState = "planning", insideWarmBuffer = false))
        assertFalse(shouldYieldOnlineFusionOnSeek(onlineFusion = true, fusionState = "armed", insideWarmBuffer = false))

        // Blocked right after manual seek mid-track even with moderate buffer.
        assertFalse(
            canStartOnlineFusionPlanning(
                online = true,
                needsStream = true,
                isPlaying = true,
                playbackState = Player.STATE_READY,
                currentPositionMs = 100_000L,
                totalBufferedDurationMs = 12_000L,
                bufferedPositionMs = 112_000L,
                durationMs = 200_000L,
                remainingMs = 100_000L,
                lastManualSeekAtElapsedMs = 50_000L,
                nowElapsedMs = 52_000L,
            ),
        )
        // Blocked when buffer < 10 s mid-track.
        assertFalse(
            canStartOnlineFusionPlanning(
                online = true,
                needsStream = true,
                isPlaying = true,
                playbackState = Player.STATE_READY,
                currentPositionMs = 100_000L,
                totalBufferedDurationMs = 4_000L,
                bufferedPositionMs = 104_000L,
                durationMs = 200_000L,
                remainingMs = 100_000L,
                lastManualSeekAtElapsedMs = 40_000L,
                nowElapsedMs = 52_000L,
            ),
        )
        // Allowed once cooldown passed and >= 10 s buffered.
        assertTrue(
            canStartOnlineFusionPlanning(
                online = true,
                needsStream = true,
                isPlaying = true,
                playbackState = Player.STATE_READY,
                currentPositionMs = 100_000L,
                totalBufferedDurationMs = 10_500L,
                bufferedPositionMs = 110_500L,
                durationMs = 200_000L,
                remainingMs = 100_000L,
                lastManualSeekAtElapsedMs = 40_000L,
                nowElapsedMs = 52_000L,
            ),
        )
        // Near end (<= 35 s remaining): bypasses 5 s seek cooldown once >= 5 s buffered so AutoMix still arms.
        assertTrue(
            canStartOnlineFusionPlanning(
                online = true,
                needsStream = true,
                isPlaying = true,
                playbackState = Player.STATE_READY,
                currentPositionMs = 170_000L,
                totalBufferedDurationMs = 6_000L,
                bufferedPositionMs = 176_000L,
                durationMs = 200_000L,
                remainingMs = 30_000L,
                lastManualSeekAtElapsedMs = 50_000L,
                nowElapsedMs = 51_500L,
            ),
        )
    }
}
