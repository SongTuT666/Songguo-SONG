package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class DrumFusionTest {
    private val rate = TransitionEngine.RATE
    private fun clip() = FloatArray(4 * rate * 2)

    /** Decaying percussion on opposite-polarity channels must survive analysis. */
    private fun hit(x: FloatArray, t: Double, hz: Int = 75, level: Double = .7) {
        val tau = when {
            hz < 200 -> .045
            hz < 4000 -> .018
            else -> .010
        }
        val start = (t * rate).roundToInt()
        for (i in 0 until rate * 16 / 100) {
            val sec = i.toDouble() / rate
            val v = (level * sin(2 * PI * hz * sec) * exp(-sec / tau)).toFloat()
            x[2 * (start + i)] += v
            x[2 * (start + i) + 1] -= v
        }
    }

    private fun plan(a: FloatArray, b: FloatArray) = DrumFusion.arrange(
        DrumFusion.analyze(a), DrumFusion.analyze(b), 0.0, 0.0, 4.0, 2.0, .5,
    )

    private fun DrumPlan.at(t: Double) = DoubleArray(6) { Double.NaN }.also { gains(t, it) }

    @Test fun repeatedKickChangesHandsOnceAndBothSidesRecoverBetweenHits() {
        val a = clip()
        val b = clip()
        for (t in listOf(1.0, 2.0, 3.0)) {
            hit(a, t)
            hit(b, t + .040)
        }
        val p = plan(a, b)
        assertEquals(2.040, p.bassPivot, .006)
        assertEquals(3, p.reducedHits)
        assertTrue(p.at(1.04)[3] < .25)
        assertEquals(1.0, p.at(1.0)[0], 1e-6)
        for (t in listOf(2.0, 3.0)) {
            assertTrue(p.at(t)[0] < .25)
            assertEquals(1.0, p.at(t + .04)[3], 1e-6)
        }
        for (t in listOf(.7, 1.25, 2.25, 3.25)) assertTrue(p.at(t).all { it == 1.0 })
        // Check the actual second attack energy, not only the envelope peak.
        var raw = 0.0
        var mixed = 0.0
        val gains = DoubleArray(6)
        for (i in (rate * 1.04).roundToInt() until (rate * 1.08).roundToInt()) {
            p.gains(i.toDouble() / rate, gains)
            val sample = b[2 * i].toDouble()
            raw += sample * sample
            mixed += (sample * gains[3]).pow(2)
        }
        assertTrue(raw > 0 && mixed < .10 * raw)
    }

    @Test fun offsetsAreRelativeToTheOverlapAndSnareDoesNotDuckTheBass() {
        val a = clip()
        val b = clip()
        hit(a, 1.4, 850)
        hit(b, 1.13, 850)
        val p = DrumFusion.arrange(DrumFusion.analyze(a), DrumFusion.analyze(b), .4, .1, 3.1, 1.8, .5)
        val before = p.at(1.03)
        assertTrue(before[4] < .55)
        for (i in listOf(0, 1, 2, 3, 5)) assertEquals(1.0, before[i], 1e-6)
        assertEquals(1.8, p.bassPivot, 1e-6)
    }

    @Test fun anticipatoryShakersKeepTheirTimingWhileActualHatCollisionsAreLocal() {
        val a = clip()
        val b = clip()
        hit(a, 1.0, 8400)
        hit(b, .960, 8400)
        hit(a, 2.5, 8400)
        hit(b, 2.51, 8400)
        val p = plan(a, b)
        assertTrue(p.at(.96)[5] > 1.05)
        assertEquals(1.0, p.at(1.0)[2], 1e-6)
        assertTrue(p.at(2.50)[2] < .90)
        assertEquals(1.0, p.at(2.51)[5], 1e-6)
        assertTrue(p.at(2.56).all { it == 1.0 })
    }

    @Test fun weakAndSeparateNotesDoNotTriggerADeepDip() {
        val a = clip()
        val b = clip()
        hit(a, 1.0)
        hit(b, 1.04, level = .025)
        hit(a, 2.0)
        hit(b, 2.125)
        hit(b, 3.0)
        val p = plan(a, b)
        assertTrue(p.at(1.04)[3] > .90)
        assertEquals(1.0, p.at(2.0)[0], 1e-6)
        assertEquals(1.0, p.at(2.125)[3], 1e-6)
    }

    @Test fun alreadyAlignedHitsNeedLessReductionAndCurvesAreBounded() {
        val a = clip()
        val b = clip()
        hit(a, 1.0)
        hit(b, 1.0)
        hit(a, 1.5)
        hit(b, 1.54)
        val p = plan(a, b)
        assertTrue(p.at(1.00)[3] > p.at(1.54)[3] + .3)
        for (i in 0..800) {
            val g = p.at(i / 200.0)
            assertTrue(g.all { it in .14..1.25 })
            assertTrue(g[0] == 1.0 || g[3] == 1.0)
        }
        for (t in listOf(-.2, 0.0, 4.0, 4.5)) assertTrue(p.at(t).all { it == 1.0 })
    }

    @Test fun absentSignalAndInvalidWindowsKeepTheDryMix() {
        val signal = clip()
        hit(signal, 1.0, 8400)
        val full = DrumFusion.analyze(signal)
        val silent = DrumFusion.analyze(clip())
        signal[10] = Float.NaN
        val bad = DrumFusion.analyze(signal)
        for (p in listOf(
            DrumFusion.arrange(silent, full, 0.0, 0.0, 4.0, 2.0, .5),
            DrumFusion.arrange(full, bad, 0.0, 0.0, 4.0, 2.0, .5),
            DrumFusion.arrange(full, full, 10.0, 0.0, 4.0, 2.0, .5),
            DrumFusion.arrange(full, full, 0.0, 0.0, Double.NaN, 2.0, .5),
        )) {
            assertEquals(0, p.reducedHits)
            assertEquals(2.0, p.bassPivot, 1e-6)
            assertTrue(p.at(1.0).all { it == 1.0 })
        }
    }
}
