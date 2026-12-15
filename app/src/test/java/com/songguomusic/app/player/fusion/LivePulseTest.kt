package com.songguomusic.app.player.fusion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePulseTest {
    private fun play(
        pulse: LivePulse, seconds: Int, rate: Int = 6000, beatMs: Double = 500.0,
        offsetMs: Double = 170.0, bed: Float = 0f, sideOnly: Boolean = false,
    ) {
        repeat(seconds * rate) { i ->
            val t = i * 1000.0 / rate - offsetMs
            val hit = if (t >= 0 && t % beatMs < 70) .7f else 0f
            pulse.accept(bed + if (sideOnly) 0f else hit, if (sideOnly) hit else 0f, rate)
        }
    }

    private fun assertOnBeat(window: Long, endMs: Long, offsetMs: Double, periodMs: Double) {
        assertTrue("window=$window", window in 4_000L..10_000L)
        val beat = (endMs - window - offsetMs) / periodMs
        assertTrue("window=$window, beat=$beat", abs(beat - round(beat)) * periodMs < 22.0)
    }

    @Test fun usesTheLastAcceptedSampleClockAcrossRingWrapAndFractionalHops() {
        val pulse = LivePulse()
        play(pulse, 31, rate = 5512, beatMs = 625.0, sideOnly = true)
        val window = pulse.windowMs(15_000)
        assertOnBeat(window, 46_000, 170.0, 625.0)
        assertEquals(window, pulse.windowMs(15_000))
        assertEquals(window + 40L, pulse.windowMs(15_040))
    }

    @Test fun persistentCentreShortensTheWindowWithoutLosingTheBeat() {
        val sparse = LivePulse()
        val dense = LivePulse()
        play(sparse, 20)
        play(dense, 20, bed = .28f)
        val a = sparse.windowMs(15_000)
        val b = dense.windowMs(15_000)
        assertOnBeat(a, 35_000, 170.0, 500.0)
        assertOnBeat(b, 35_000, 170.0, 500.0)
        assertTrue(b + 1000 < a)
    }

    @Test fun shortSongReservesOneThirdAndStillNeedsTimeToStart() {
        val pulse = LivePulse()
        play(pulse, 9)
        val window = pulse.windowMs(6_000)
        assertOnBeat(window, 15_000, 170.0, 500.0)
        assertTrue(window <= 5_000)
        assertEquals(0L, pulse.windowMs(4_100))
        assertEquals(0L, pulse.energyMs)
    }

    @Test fun seekAndRateChangeDiscardPriorBeatsAndFallback() {
        val pulse = LivePulse()
        play(pulse, 12)
        assertTrue(pulse.windowMs(15_000) > 0L)
        pulse.reset()
        assertEquals(0L, pulse.energyMs)
        assertEquals(0L, pulse.windowMs(15_000))
        play(pulse, 12, offsetMs = 360.0)
        assertOnBeat(pulse.windowMs(15_000), 27_000, 360.0, 500.0)
        pulse.accept(0f, 0f, 4000)
        assertEquals(0L, pulse.windowMs(15_000))
        assertEquals(0L, pulse.energyMs)
    }

    @Test fun silenceTonesNoiseAndStaleDrumsDoNotInventABeat() {
        val pulse = LivePulse()
        repeat(72_000) { pulse.accept(Float.NaN, 0f, 6000) }
        assertEquals(0L, pulse.windowMs(15_000))
        assertEquals(0L, pulse.energyMs)
        repeat(72_000) { pulse.accept(sin(it * 2 * PI * 83 / 6000).toFloat(), 0f, 6000) }
        assertEquals(0L, pulse.windowMs(15_000))
        assertTrue(pulse.energyMs in 4_000L..10_000L)
        val random = Random(81)
        repeat(72_000) { pulse.accept(random.nextFloat() - .5f, 0f, 6000) }
        assertEquals(0L, pulse.windowMs(15_000))
        play(pulse, 12)
        repeat(12_000) { pulse.accept(0f, 0f, 6000) }
        assertEquals(0L, pulse.windowMs(15_000))
    }
}
