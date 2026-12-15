package com.songguomusic.app.player

import android.media.AudioAttributes as SystemAudioAttributes
import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackInterruptionRecoveryTest {
    @Test fun confirmedStopTakesTheShortPathAtItsDeadlineAndOnlyOnce() {
        for (temporary in listOf(false, true)) {
            val gate = InterruptionResumeGate()
            gate.arm("song", 0L, transient = temporary)
            assertEquals(100L, gate.nextPollMs(350L, 350L))
            assertFalse(gate.sample("song", 450L, true, false))
            assertFalse(gate.sample("song", 1_800L, false, false, playbackCleared = true))
            assertFalse(gate.sample("song", 2_150L, false, false, playbackCleared = true))
            assertEquals(250L, gate.nextPollMs(2_150L, 350L))
            assertFalse(gate.sample("song", 2_399L, false, false, playbackCleared = true))
            assertTrue(gate.sample("song", 2_400L, false, false, playbackCleared = true))
            assertFalse(gate.sample("song", 2_600L, false, false, playbackCleared = true))
        }
    }

    @Test fun cancelledWatchOrNewPlaybackCannotInheritAClearedOutput() {
        val gate = InterruptionResumeGate()
        gate.arm("song", 0L)
        assertFalse(gate.sample("song", 500L, true, false))
        assertFalse(gate.sample("song", 900L, false, false, true))
        assertFalse(gate.sample("song", 1_350L, true, false))
        assertFalse(gate.sample("song", 1_500L, false, false, true))
        assertFalse(gate.sample("song", 2_100L, false, true))
        assertFalse(gate.sample("song", 2_400L, false, false, true))
        gate.cancel()
        assertFalse(gate.sample("song", 3_000L, false, false, true))
        assertFalse(gate.pending)
    }

    @Test fun uncertainOutputAndNewFocusLossCannotUseAnOldClearSignal() {
        val gate = InterruptionResumeGate()
        gate.arm("song", 0L)
        assertFalse(gate.sample("song", 500L, true, false))
        assertFalse(gate.sample("song", 900L, false, false, true))
        assertFalse(gate.sample("song", 1_350L, false, false, false))
        assertFalse(gate.sample("song", 1_500L, false, false, true))
        gate.onAdditionalFocusLoss(1_800L, transient = false)
        assertFalse(gate.sample("song", 2_250L, false, false, true))
        assertFalse(gate.sample("song", 2_850L, false, false, true))
        assertFalse(gate.sample("different", 4_500L, false, false, true))
    }

    @Test fun silentFocusHolderIsNotAConfirmedStopAndPollingAddsNoExtraWait() {
        val gate = InterruptionResumeGate()
        gate.arm("song", 0L)
        assertFalse(gate.sample("song", 100L, true, false)) // still draining our own track
        assertFalse(gate.sample("song", 450L, false, false, true))
        assertFalse(gate.sample("song", 3_875L, false, false, true))
        assertEquals(125L, gate.nextPollMs(3_875L, 350L))
        assertTrue(gate.sample("song", 4_000L, false, false, true))
        gate.arm("song", 5_000L, transient = true)
        assertFalse(gate.sample("song", 5_450L, false, false, true))
        assertFalse(gate.sample("song", 20_000L, false, false, true))
        assertTrue(gate.sample("song", 20_450L, false, false, true))
    }

    @Test fun permanentFocusLossIgnoresBriefShortVideoGapBeforeResuming() {
        val gate = InterruptionResumeGate()
        gate.arm("track-1", nowMs = 1_000L, transient = false)
        // Own AudioTrack draining (< 450ms) does not arm quiet recovery.
        assertFalse(gate.sample("track-1", nowMs = 1_300L, musicActive = false, communicationActive = false))
        // Other app plays short video.
        assertFalse(gate.sample("track-1", nowMs = 2_000L, musicActive = true, communicationActive = false))
        // User swipes to next video: 1.8s silent gap (< 2.2s OBSERVED_MEDIA_QUIET_MS) must NOT blast music.
        assertFalse(gate.sample("track-1", nowMs = 3_000L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-1", nowMs = 4_800L, musicActive = false, communicationActive = false))
        // Next video starts -> resets quiet clock.
        assertFalse(gate.sample("track-1", nowMs = 5_000L, musicActive = true, communicationActive = false))
        // Video ends and stays silent for >= 2.2s -> resumes cleanly.
        assertFalse(gate.sample("track-1", nowMs = 5_600L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-1", nowMs = 7_600L, musicActive = false, communicationActive = false))
        assertTrue(gate.sample("track-1", nowMs = 7_850L, musicActive = false, communicationActive = false))
        assertFalse(gate.pending)
    }

    @Test fun transientCallInterruptionCountsCommunicationAndRecoversCleanly() {
        val gate = InterruptionResumeGate()
        gate.arm("track-2", nowMs = 0L, transient = true)
        assertFalse(gate.sample("track-2", nowMs = 600L, musicActive = false, communicationActive = true))
        // Call ends at 2_000ms.
        assertFalse(gate.sample("track-2", nowMs = 2_000L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-2", nowMs = 3_300L, musicActive = false, communicationActive = false))
        // After 1.5s observed transient quiet settle window -> resumes even if OS dropped AUDIOFOCUS_GAIN.
        assertTrue(gate.sample("track-2", nowMs = 3_550L, musicActive = false, communicationActive = false))
    }

    @Test fun unobservedTransientVoiceRecordingDoesNotStealFocusBackEarly() {
        val gate = InterruptionResumeGate()
        gate.arm("track-rec", nowMs = 0L, transient = true)
        // User holds WeChat "Hold to Talk" for 8 seconds (no STREAM_MUSIC, MODE_NORMAL).
        assertFalse(gate.sample("track-rec", nowMs = 600L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-rec", nowMs = 3_000L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-rec", nowMs = 8_000L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-rec", nowMs = 15_000L, musicActive = false, communicationActive = false))
        // Only after full 15s leak fallback window (if the app forgot abandonAudioFocus) does fallback trigger.
        assertTrue(gate.sample("track-rec", nowMs = 15_700L, musicActive = false, communicationActive = false))
    }

    @Test fun unobservedPermanentInterruptionWaitsFullGraceWindow() {
        val gate = InterruptionResumeGate()
        gate.arm("track-3", nowMs = 10_000L, transient = false)
        assertFalse(gate.sample("track-3", nowMs = 10_600L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-3", nowMs = 13_800L, musicActive = false, communicationActive = false))
        assertTrue(gate.sample("track-3", nowMs = 14_100L, musicActive = false, communicationActive = false))
    }

    @Test fun additionalPermanentFocusLossDowngradesTransientAndResetsQuietWindow() {
        val gate = InterruptionResumeGate()
        gate.arm("track-4", nowMs = 0L, transient = true)
        assertFalse(gate.sample("track-4", nowMs = 600L, musicActive = true, communicationActive = false))
        assertFalse(gate.sample("track-4", nowMs = 1_500L, musicActive = false, communicationActive = false))
        // Before transient quiet completes, a video app sends permanent AUDIOFOCUS_LOSS.
        gate.onAdditionalFocusLoss(nowMs = 2_000L, transient = false)
        assertFalse(gate.sample("track-4", nowMs = 2_300L, musicActive = false, communicationActive = false))
        // Quiet timer restarted at 2_500ms and now requires full OBSERVED_MEDIA_QUIET_MS (2.2s).
        assertFalse(gate.sample("track-4", nowMs = 2_500L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-4", nowMs = 4_500L, musicActive = false, communicationActive = false))
        assertTrue(gate.sample("track-4", nowMs = 4_800L, musicActive = false, communicationActive = false))
    }

    @Test fun ghostUnknownUsageDoesNotBlockRecoveryWhileRealInterruptionsDo() {
        assertTrue(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_MEDIA))
        assertTrue(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_VOICE_COMMUNICATION))
        assertTrue(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_ALARM))
        assertTrue(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_NOTIFICATION_RINGTONE))
        assertFalse(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_UNKNOWN))
        assertFalse(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_ASSISTANCE_SONIFICATION))
    }

    @Test fun stalePausedMediaConfigDoesNotBlockRecoveryWhileNonMusicCallsAndAlarmsDo() {
        // USAGE_MEDIA / USAGE_GAME are checked via real-time AudioFlinger `isMusicActive`, never
        // via stale paused entries in `activePlaybackConfigurations` (which previously blocked
        // auto-resume until the user manually switched away from video/social apps).
        assertFalse(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_MEDIA))
        assertFalse(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_GAME))
        assertFalse(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_UNKNOWN))
        assertTrue(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_VOICE_COMMUNICATION))
        assertTrue(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING))
        assertTrue(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_ALARM))
        assertTrue(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_NOTIFICATION_RINGTONE))
        assertTrue(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_ASSISTANT))
    }

    @Test fun externalOutputClassifierDistinguishesHeadphonesFromBuiltInSpeaker() {
        assertTrue(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertTrue(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertTrue(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertFalse(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
    }

    @Test fun interruptionWatchSurvivesIdleAndStopsOnlyOnResumeOrTrackChange() {
        // Still paused on the same track (even if ExoPlayer went STATE_IDLE while paused during a call).
        assertTrue(
            shouldContinueInterruptionWatch(
                playWhenReady = false,
                transientlySuppressed = false,
                liveTrackId = "track-1",
                watchedTrackId = "track-1",
            ),
        )
        // Transiently suppressed while playWhenReady stays true -> keep watching.
        assertTrue(
            shouldContinueInterruptionWatch(
                playWhenReady = true,
                transientlySuppressed = true,
                liveTrackId = "track-1",
                watchedTrackId = "track-1",
            ),
        )
        // Playback resumed unsuppressed -> stop watching.
        assertFalse(
            shouldContinueInterruptionWatch(
                playWhenReady = true,
                transientlySuppressed = false,
                liveTrackId = "track-1",
                watchedTrackId = "track-1",
            ),
        )
        // Track changed or cleared -> stop watching.
        assertFalse(
            shouldContinueInterruptionWatch(
                playWhenReady = false,
                transientlySuppressed = false,
                liveTrackId = "track-2",
                watchedTrackId = "track-1",
            ),
        )
        assertFalse(
            shouldContinueInterruptionWatch(
                playWhenReady = false,
                transientlySuppressed = false,
                liveTrackId = null,
                watchedTrackId = "track-1",
            ),
        )
    }
}
