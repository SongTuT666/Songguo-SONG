package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class MixChoiceTest {
    private fun choose(key: Double, voices: Double, beat: Double): Arrangement =
        Arrangement.entries.maxBy { MixScoring.adjustment(it,key,voices,beat,.70,voices*.8) }

    @Test fun differentConflictsProduceDifferentArrangements() {
        assertEquals(Arrangement.BALANCED, choose(0.0,0.0,.60))
        assertEquals(Arrangement.MELODY, choose(.80,0.0,.60))
        assertEquals(Arrangement.RHYTHM, choose(-.60,0.0,.95))
        assertEquals(Arrangement.LEAD, choose(.12,.75,.80))
    }

    @Test fun selectsTheHarmonyOfTheActualPickupNotTheTrackOpening() {
        fun triad(change: Boolean) = FloatArray(16*96_000) { i ->
            val sec = i/2/48_000.0
            val f = if (change && sec >= 8) 369.994 else 261.626
            val angle = 2*PI*f*sec
            (.13*(sin(angle)+sin(angle*1.25992)+sin(angle*1.49831))).toFloat()
        }
        val pair = PairHarmony(triad(false),triad(true))
        val p = Plan(120.0,120.0,12.0,true,0,4*48_000,.92)
        val opening = MixScoring.phrase(p,pair)
        val later = MixScoring.phrase(p.copy(firstFrame=8*48_000),pair)
        assertTrue(opening.harmony > .50)
        assertTrue(later.harmony < -.25)
        assertTrue(opening.score > later.score)
    }

    @Test fun uncertainKeyDoesNotVetoAnOtherwiseValidPickup() {
        val quiet = FloatArray(2*96_000)
        val decision = MixScoring.phrase(Plan(120.0,120.0,1.0,true,0,short=true),PairHarmony(quiet,quiet))
        assertEquals("unknown-unknown",decision.keys)
        assertEquals(.0,decision.harmony,.0)
        assertTrue(decision.score.isFinite())
    }
}
