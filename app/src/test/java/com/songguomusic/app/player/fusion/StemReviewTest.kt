package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class StemReviewTest {
    private val cell = 2400
    private val frames = 22*cell+105

    @Test fun standardWinsEvenASmallRegressionAndChecksAreIndependent() {
        val normal = RenderGrade(.88,.03,.05,.01)
        fun wins(score: Double=.90, gap: Double=.03, jump: Double=.05, flams: Double=.01,
                 leads: Double=0.0) = StemMixer.acceptable(normal,RenderGrade(score,gap,jump,flams),leads)
        assertTrue(wins())
        assertFalse(wins(score=.8799))
        assertFalse(wins(gap=.06))
        assertFalse(wins(jump=.08))
        assertFalse(wins(flams=.03))
        assertFalse(wins(leads=.017))
        assertFalse(wins(score=Double.NaN))
    }

    private fun song(low: Double, middle: Double, high: Double) = FloatArray(2*frames) { index ->
        val t = 2*PI*(index/2)/48000
        // Deliberately put the bass in the sides. A mono-only check misses it.
        val bass = low*sin(80*t)*(if (index%2==0) 1 else -1)
        (bass+middle*sin(1000*t)+high*sin(6800*t)).toFloat()
    }

    @Test fun aSyncopatedBreakRetainsItsDryAttackAndDecay() {
        val base = song(.18,.16,.022)
        val wet = base.copyOf()
        for (i in 2*10*cell until 2*11*cell) {
            base[i] *= .37f
            wet[i] *= .30f
        }
        val contour = StemMixer.Contour(base,0,frames)
        val amount = DoubleArray(contour.size) { 1.0 }
        contour.protect(base,wet,0,frames,.62,amount,preserveBreaks=true)
        assertArrayEquals(base,wet,1e-7f)
        assertEquals(0.0,amount[10],0.0)
        assertEquals(1.0,amount[0],0.0)
    }

    @Test fun bassCollapseCannotHideBehindUnchangedOverallPower() {
        val base = song(.20,.16,.025)
        val changed = song(.10,sqrt(.16*.16+.03),.025)
        val original = changed.copyOf()
        val contour = StemMixer.Contour(base,0,frames)
        val amount = DoubleArray(contour.size) { 1.0 }
        contour.protect(base,changed,0,frames,1.0,amount)
        fun bass(x: FloatArray): Double {
            var sum = 0.0
            for (i in 8*cell until 12*cell) sum += (x[2*i]-x[2*i+1]).toDouble().pow(2)
            return sqrt(sum/(8*cell))
        }
        assertEquals(.10,bass(original),.0001)
        assertEquals(.20,bass(base),.0001)
        assertTrue(bass(changed) in .18.. .20)
        assertTrue(amount[10] in 0.0.. .20)
    }

    @Test fun aGapFallsBackLocallyAndLeavesSurroundingEditsIntact() {
        val base = song(.13,.16,.023)
        val candidate = song(.134,.165,.024)
        val first = 111
        val n = frames-first-57
        val lost = first+10*cell
        candidate.fill(0f,lost*2,(lost+cell)*2)
        val before = candidate.copyOf()
        val contour = StemMixer.Contour(base,first,n)
        val amount = DoubleArray(contour.size) { 1.0 }
        contour.protect(base,candidate,first,n,0.0,amount)
        assertEquals(0.0,amount[10],0.0)
        assertEquals(1.0,amount[2],0.0)
        assertEquals(1.0,amount.last(),0.0)
        for (i in 2*lost until 2*(lost+cell)) assertEquals(base[i],candidate[i],0f)
        for (i in 0 until 2*(first+6*cell)) assertEquals(before[i],candidate[i],0f)
        for (i in 2*(first+15*cell) until candidate.size) assertEquals(before[i],candidate[i],0f)
        assertTrue(amount.sliceArray(6..9).any { it>0 && it<1 })
        assertTrue(amount.sliceArray(11..14).any { it>0 && it<1 })
    }

    @Test fun protectsAgainstAnIsolatedBrightBurstAndPreservesRests() {
        val base = song(.18,.15,.01)
        val candidate = song(.18,.15,.12)
        base.fill(0f,0,cell*6)
        val contour = StemMixer.Contour(base,0,frames)
        val amount = DoubleArray(contour.size) { 1.0 }
        contour.protect(base,candidate,0,frames,0.0,amount)
        assertTrue((0 until 6*cell).all { candidate[it]==0f })
        assertTrue(amount[9] in 0.0.. .5)
        assertTrue(candidate.all { it.isFinite() })
    }
}
