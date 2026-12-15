package com.songguomusic.app.player.fusion

import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EarlyMixTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun linearSlowdownSurvivesCacheAndSeek() =
        roundTrip(PhraseMix.Clock(128.0, 106.0, 52), 52, 31)

    @Test fun hingedSpeedupSurvivesCacheAndSeek() =
        roundTrip(PhraseMix.Clock(106.0, 128.0, 51, 29), 51, 29)

    private fun roundTrip(clock: PhraseMix.Clock, beats: Int, pivot: Int) {
        val start = 118_000_000L
        val exit = start + (pivot * 60e6 / clock.a).roundToLong()
        val resume = 49_000_000L
        val cue = resume - ((beats - pivot) * 60e6 / clock.b).roundToLong()
        val frames = (clock.length * 48_000).roundToInt()
        val original = FusionTimeline(start, exit + 24_000_000, resume, frames * 1_000_000L / 48_000,
            clock.a, clock.b, pivot, hinged = clock.hinged, early = true)
        assertTrue(original.valid)
        val key = "a".repeat(64)
        val dir = File(temp.root, "mix")
        val samples = FloatArray(frames * 2)
        val marker = (clock.time(pivot.toDouble()) * 48_000).roundToInt() * 2
        samples[marker] = .25f
        samples[marker + 1] = -.125f
        val layers = FusionLayers(2_000, 24_000, 19_000)
        // Exercise both the standard and optional AI cache namespaces.
        val ai = clock.hinged
        FusionDiskCache(dir).apply { setLimitMb(16) }.write(key, FusionOffer(original, samples, layers), ai)
        val cache = FusionDiskCache(dir).apply { setLimitMb(16) }
        assertNull(cache.read(key, !ai))
        val restored = checkNotNull(cache.read(key, ai))
        assertEquals(layers, restored.layers)
        assertArrayEquals(samples, restored.samples, 0f)
        val t = restored.time
        assertTrue(t.early)
        assertEquals(clock.hinged, t.hinged)
        assertEquals(original.splitUs, t.splitUs)
        assertEquals(original.transferUs, t.transferUs)
        // The PCM clock is quantised to one 48 kHz frame. Check against the
        // musical grid independently of the decoder's later period boundary.
        near((clock.time(pivot.toDouble()) * 1e6).roundToLong(), t.splitUs)
        near(exit, t.exitUs)
        near(cue, t.incomingUs(t.splitUs))
        assertEquals(t.splitUs + 500_000L, t.transferUs)
        assertEquals(start + t.transferUs, t.writtenUs(t.durationUs))
        for (seek in listOf(start - 3_000_000, start + 5_000_000)) {
            assertTrue(t.canEnter(seek))
            val entry = t.Entry(seek)
            val split = start + t.splitUs + entry.shiftUs
            near(seek, entry.position(seek))
            near(exit, entry.position(split - 1))
            near(t.durationUs + cue, entry.position(split))
            assertEquals(start + t.transferUs, entry.writeAt(t.durationUs))
            for (input in listOf(t.durationUs - 1, t.durationUs, t.durationUs + 1_000_000)) {
                val played = entry.writeAt(input) + entry.shiftUs
                assertTrue(played > split)
                near(t.durationUs + t.incomingUs(played - split + t.splitUs), entry.position(played))
            }
            val end = start + t.lengthUs + entry.shiftUs
            assertEquals(end, entry.writeAt(t.durationUs + resume) + entry.shiftUs)
            assertEquals(t.durationUs + resume, entry.position(end))
            assertEquals(t.durationUs + resume, end + entry.saving)
        }
    }

    @Test fun eachDecoderHasItsOwnBudgetAndEarliestExitIsBounded() {
        fun plan(tail: Long, resume: Long, split: Int = 24, early: Boolean = true) =
            FusionTimeline(60_000_000, 60_000_000 + tail, resume, 20_000_000, 120.0, 120.0,
                splitBeat = split, early = early)
        // 4.5 s to consume A at beat 8 and 7.5 s to consume B at beat 24.
        assertTrue(plan(21_600_000, 20_000_000, 8).valid)
        assertFalse(plan(21_600_001, 20_000_000, 8).valid)
        assertTrue(plan(39_000_000, 36_000_000).valid)
        assertFalse(plan(39_000_000, 36_000_001).valid)
        assertFalse(plan(45_000_000, 30_000_000).valid)
        assertFalse(plan(39_000_000, 30_000_000, early = false).valid)
    }

    @Test fun seekRechecksRemainingDecoderBudgetBeforeTheAudibleSwitch() {
        val t = FusionTimeline(60_000_000, 99_000_000, 30_000_000, 20_000_000,
            120.0, 120.0, early = true)
        assertTrue(t.canEnter(0))
        assertTrue(t.canEnter(65_000_000)) // 34 s in 7.5 s
        assertFalse(t.canEnter(66_000_000)) // 33 s in 6.5 s, even with 6 s before the switch
        assertFalse(t.canEnter(t.exitUs - 100_000))
        assertFalse(t.canEnter(t.durationUs))
    }

    @Test fun shortEndingReservesOneQuarterForDecoderHandoffOrDeclines() {
        fun plan(length: Long) = FusionTimeline(60_000_000, 99_000_000, 2_000_000, length,
            120.0, 120.0, early = true)
        val shortest = plan(13_200_000)
        assertTrue(shortest.valid)
        assertEquals(300_000L, shortest.transferUs - shortest.splitUs)
        assertFalse(plan(13_199_999).valid)
    }

    private fun near(expected: Long, actual: Long) {
        assertTrue("expected $expected us, got $actual us", abs(expected - actual) <= 22L)
    }
}
