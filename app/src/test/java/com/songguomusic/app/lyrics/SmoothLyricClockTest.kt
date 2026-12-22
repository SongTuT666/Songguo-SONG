package com.songguomusic.app.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothLyricClockTest {

    @Test
    fun extrapolatesSmoothlyAcrossCoarseAudioPositionBurstsAt120Hz() {
        val clock = SmoothLyricClock()
        val frameNs = 8_333_333L // ~120 Hz
        var nowNs = 1_000_000_000L
        var rawPosMs = 10_000L

        var previous = clock.sample(nowNs, rawPosMs, isPlaying = true)
        assertEquals(10_000.0, previous, 0.001)

        // Simulate 30 frames (~250 ms) where ExoPlayer dynamic scheduling/offload holds rawPosMs constant.
        repeat(30) {
            nowNs += frameNs
            val current = clock.sample(nowNs, rawPosMs, isPlaying = true)
            val delta = current - previous
            assertTrue("Expected smooth forward delta ~8.33ms, got $delta", delta in 8.0..8.7)
            previous = current
        }
        assertEquals(10_250.0, previous, 1.0)

        // Fresh audio clock sample arrives slightly ahead (+8 ms drift): converges gently without jumping.
        nowNs += frameNs
        rawPosMs = 10_266L
        val afterSync = clock.sample(nowNs, rawPosMs, isPlaying = true)
        val firstSyncStep = afterSync - previous
        assertTrue("Expected bounded smooth catchup step, got $firstSyncStep", firstSyncStep in 8.3..11.0)
        previous = afterSync

        repeat(20) {
            nowNs += frameNs
            val current = clock.sample(nowNs, rawPosMs, isPlaying = true)
            assertTrue("Clock must stay strictly forward during drift convergence", current >= previous)
            previous = current
        }
    }

    @Test
    fun absorbsSmallBackwardAudioJitterWithoutSteppingBackwards() {
        val clock = SmoothLyricClock()
        val frameNs = 8_333_333L
        var nowNs = 2_000_000_000L

        var previous = clock.sample(nowNs, 5_000L, isPlaying = true)
        repeat(12) {
            nowNs += frameNs
            previous = clock.sample(nowNs, 5_000L, isPlaying = true)
        }
        // ~5100 ms predicted, audio timestamp reports 5082 ms (-18 ms backward jitter).
        nowNs += frameNs
        val afterJitter = clock.sample(nowNs, 5_082L, isPlaying = true)
        assertTrue("Small AudioTrack jitter must not jump backward: $previous -> $afterJitter", afterJitter >= previous)
        assertTrue("Clock should slow down smoothly instead of snapping", afterJitter - previous < 8.34)
    }

    @Test
    fun snapsImmediatelyOnRealForwardOrBackwardSeekAndPause() {
        val clock = SmoothLyricClock()
        var nowNs = 3_000_000_000L
        clock.sample(nowNs, 20_000L, isPlaying = true)
        nowNs += 16_666_667L
        clock.sample(nowNs, 20_000L, isPlaying = true)

        // Forward seek by +15 s -> instant snap.
        nowNs += 16_666_667L
        assertEquals(35_000.0, clock.sample(nowNs, 35_000L, isPlaying = true), 0.001)

        // Backward seek by -10 s -> instant snap.
        nowNs += 16_666_667L
        assertEquals(25_000.0, clock.sample(nowNs, 25_000L, isPlaying = true), 0.001)

        // Pause -> freezes exactly on reported position.
        nowNs += 50_000_000L
        assertEquals(25_010.0, clock.sample(nowNs, 25_010L, isPlaying = false), 0.001)
    }

    @Test
    fun holdsSteadyWhenAudioStallsLongerThanStaleCap() {
        val clock = SmoothLyricClock(maxStaleExtrapolationMs = 500.0)
        var nowNs = 4_000_000_000L
        clock.sample(nowNs, 1_000L, isPlaying = true)

        // Advance 20 frames of 50ms each (1000ms total) while rawPositionMs stays stuck at 1000.
        var last = 1_000.0
        repeat(20) {
            nowNs += 50_000_000L
            last = clock.sample(nowNs, 1_000L, isPlaying = true)
        }
        assertEquals(1_500.0, last, 1.0)
    }

    @Test
    fun capsUnderrunExtrapolationAndHoldsInsteadOfRewindingDuringAudioTrackStall() {
        val clock = SmoothLyricClock()
        val frameNs = 16_666_667L // ~60 Hz
        var nowNs = 5_000_000_000L

        var previous = clock.sample(nowNs, 99_000L, isPlaying = true, seekRevision = 1L)
        assertEquals(99_000.0, previous, 0.001)

        // Simulate 800 ms AudioTrack underrun while ExoPlayer stays STATE_READY with rawPos stuck at 99_000.
        repeat(48) {
            nowNs += frameNs
            val current = clock.sample(nowNs, 99_000L, isPlaying = true, seekRevision = 1L)
            assertTrue("Must never jump backwards during stall: $previous -> $current", current >= previous)
            previous = current
        }
        // Tight default stale cap (300 ms) prevents 1+ second forward runaway.
        assertTrue("Expected extrapolation capped near +300 ms, got ${previous - 99_000.0}", previous <= 99_330.0)
        val peakHeld = previous

        // AudioTrack recovers with `device stall time corrected` reporting 98_850 ms (-450 ms behind peak).
        nowNs += frameNs
        val afterCorrection = clock.sample(nowNs, 98_850L, isPlaying = true, seekRevision = 1L)
        assertEquals("Must hold steady instead of rewinding on underrun correction", peakHeld, afterCorrection, 0.001)

        // As real audio advances back toward peakHeld, clock stays rock-steady without rewinding or racing ahead.
        for (raw in listOf(98_950L, 99_050L, 99_150L, 99_200L)) {
            nowNs += frameNs
            val current = clock.sample(nowNs, raw, isPlaying = true, seekRevision = 1L)
            assertEquals("Clock should hold while waiting for audio catchup at raw=$raw", peakHeld, current, 0.001)
        }

        // Once real audio catches up within HOLD_AHEAD_THRESHOLD_MS (80 ms), clock smoothly resumes moving forward.
        nowNs += frameNs
        val resumed = clock.sample(nowNs, 99_260L, isPlaying = true, seekRevision = 1L)
        assertTrue("Clock must resume smoothly once audio catches up: $peakHeld -> $resumed", resumed > peakHeld)
    }

    @Test
    fun holdsSteadyAcrossTransientBufferingWithoutJumpingBackwards() {
        val clock = SmoothLyricClock()
        val frameNs = 16_666_667L
        var nowNs = 6_000_000_000L

        var previous = clock.sample(nowNs, 50_000L, isPlaying = true, seekRevision = 3L)
        // Advance ~200 ms on coarse updates -> displayMs ~50_200.
        repeat(12) {
            nowNs += frameNs
            previous = clock.sample(nowNs, 50_000L, isPlaying = true, seekRevision = 3L)
        }
        assertTrue("Expected extrapolated display near 50_200, got $previous", previous >= 50_190.0)
        val beforeBuffer = previous

        // ExoPlayer enters STATE_BUFFERING (isPlaying = false, isBuffering = true) while rawPos is 50_000.
        repeat(10) {
            nowNs += frameNs
            val current = clock.sample(
                frameNanos = nowNs,
                rawPositionMs = 50_000L,
                isPlaying = false,
                isBuffering = true,
                seekRevision = 3L,
            )
            assertEquals("Transient rebuffer must not snap lyrics backwards", beforeBuffer, current, 0.001)
        }

        // Playback resumes at 50_040 -> still holds until audio catches up, never stepping backwards.
        nowNs += frameNs
        val resumedLow = clock.sample(nowNs, 50_040L, isPlaying = true, isBuffering = false, seekRevision = 3L)
        assertEquals(beforeBuffer, resumedLow, 0.001)

        // Audio catches up to 50_160 (within 80 ms) -> resumes forward motion.
        nowNs += frameNs
        val resumedCaughtUp = clock.sample(nowNs, 50_160L, isPlaying = true, isBuffering = false, seekRevision = 3L)
        assertTrue("Expected forward resumption after catchup", resumedCaughtUp > beforeBuffer)
    }

    @Test
    fun snapsImmediatelyOnExplicitSeekRevisionEvenForSmallBackwardSeek() {
        val clock = SmoothLyricClock()
        val frameNs = 16_666_667L
        var nowNs = 7_000_000_000L

        clock.sample(nowNs, 60_000L, isPlaying = true, seekRevision = 10L)
        nowNs += frameNs
        // Even a small 250 ms backward seek snaps in 1 frame when seekRevision increments.
        val snapped = clock.sample(
            frameNanos = nowNs,
            rawPositionMs = 59_750L,
            isPlaying = false,
            isBuffering = true,
            seekRevision = 11L,
        )
        assertEquals(59_750.0, snapped, 0.001)
    }
}
