package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class BarPhrasesTest {
    private val beat = .5
    private val pickup = .157
    private fun time(i: Int) = pickup+beat*i

    // Opposite channel polarity exercises the real stereo energy analysis.
    private fun track(meter: Int, start: Int = 0, bars: Int = 12, group: Int = 0,
                      single: Boolean = false): AdaptiveMix.Edge {
        val pcm = FloatArray((time(meter*bars)*48_000).roundToInt()*2)
        for (i in 0 until meter*bars) {
            val pos = (time(i)*48_000).roundToInt()
            val gain = when {
                single && i == 8 -> .92
                single -> .24
                (i-start)%meter != 0 -> .21
                group > 0 && (i-start)%(meter*group) == 0 -> .93
                else -> .51
            }
            for (j in 0 until 7200) {
                val s = j/48000.0
                val hit = gain * sin(2*PI*78*s)*exp(-25*s)
                pcm[2*(pos+j)] = hit.toFloat()
                pcm[2*(pos+j)+1] = -hit.toFloat()
            }
        }
        return AdaptiveMix.Edge(pcm).also { assertTrue(it.analyze()) }
    }

    @Test fun arbitraryAnchorStillFindsTheRealFourBeatBarAfterAPickup() {
        val a = BarPhrases.analyze(track(4),time(13),beat)
        val b = BarPhrases.analyze(track(4,2),time(3),beat)
        assertEquals(4,a.meter)
        assertEquals(4,b.meter)
        assertTrue(a.confidence > .5)
        assertTrue(a.boundary(time(12)) > a.boundary(time(13)))
        assertTrue(a.alignment(b,time(12),time(14)) > .4)
        assertTrue(a.alignment(b,time(12),time(12)) < 0)
        assertTrue(a.alignment(b,time(12),time(15)) < 0)
        assertTrue(a.alignment(b,time(12)+.025,time(14)-.025) > .3)
        assertEquals(0.0,a.alignment(b,time(12)+beat/2,time(14)),0.0)
    }

    @Test fun distinguishesTripleMeterWithoutPromotingACrossMeterLock() {
        val triple = BarPhrases.analyze(track(3,1),time(6),beat)
        val four = BarPhrases.analyze(track(4),time(7),beat)
        assertEquals(3,triple.meter)
        assertTrue(triple.alignment(triple,time(7),time(10)) > .4)
        assertTrue(triple.alignment(triple,time(7),time(9)) < 0.0)
        assertTrue(triple.alignment(four,time(7),time(8)) in -.18..0.0)
    }

    @Test fun repeatedFourBarEntryOutranksAnotherDownbeatAtTheSameTempo() {
        val a = BarPhrases.analyze(track(4,group=4),time(2),beat)
        val b = BarPhrases.analyze(track(4,group=4),time(7),beat)
        assertTrue(a.boundary(time(16)) > a.boundary(time(12))+.12)
        assertTrue(a.alignment(b,time(16),time(16)) > a.alignment(b,time(16),time(12))+.12)
    }

    @Test fun noBarFromOneAccentATwoBeatPatternOrSilence() {
        val known = BarPhrases.analyze(track(4),time(5),beat)
        for (input in listOf(track(4,single=true),track(2),AdaptiveMix.Edge(FloatArray(0)))) {
            val profile = BarPhrases.analyze(input,pickup,beat)
            assertEquals(0,profile.meter)
            assertEquals(0.0,profile.alignment(known,time(8),time(8)),0.0)
            assertEquals(0.0,profile.boundary(time(8)),0.0)
        }
        assertEquals(0.0,known.boundary(Double.NaN),0.0)
        assertEquals(0.0,known.alignment(known,-3.0,time(8)),0.0)
        assertEquals(0.0,known.alignment(known,time(8),Double.POSITIVE_INFINITY),0.0)
    }

    @Test fun irregularAccentsDoNotCreateConfidentPhraseLocks() {
        val random = java.util.Random(41)
        val edge = AdaptiveMix.Edge(FloatArray(48*48_000))
        edge.ref = 1.0
        var strong = 0
        repeat(100) {
            for (i in 0 until 48) {
                val v = .2+.8*random.nextDouble()
                edge.level[i*50] = v
                edge.bass[i*50] = .7*v
                edge.accent[i*50] = v
            }
            if (BarPhrases.analyze(edge,0.0,beat).confidence > .45) strong++
        }
        assertTrue("Strong locks on irregular accents: $strong",strong <= 3)
    }

    @Test fun cancelledWorkerStopsBeforeReadingTheGrid() {
        try {
            Thread.currentThread().interrupt()
            BarPhrases.analyze(AdaptiveMix.Edge(FloatArray(0)),0.0,beat)
            fail("expected interruption")
        } catch (_: InterruptedException) {
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }
}
