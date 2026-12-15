package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class OverlapHeadroomTest {
    private val n = 4 * 48000
    private fun tone(start: Int = 0, end: Int = n, amp: Float = .87f, ch: Int = 0) =
        FloatArray(n * 2) { k ->
            if (k % 2 == ch && k / 2 in start until end)
                amp * sin(2 * PI * 145 * (k/2) / 48000).toFloat() else 0f
        }

    @Test fun noDuckingForQuietSignalsSeparateChannelsOrNonOverlappingAttacks() {
        val a = tone()
        assertNull(OverlapHeadroom.prepare(a, tone(amp=.2f), 4000))
        assertNull(OverlapHeadroom.prepare(a, tone(ch=1), 4000))
        assertNull(OverlapHeadroom.prepare(tone(end=60000), tone(start=63000), 4000))
        assertNull(OverlapHeadroom.prepare(FloatArray(n*2) { 1.04f }, FloatArray(n*2), 4000))
        assertNull(OverlapHeadroom.prepare(a, FloatArray(2), 4000))
    }

    @Test fun protectsBothPolaritiesOfCoincidentBeatsAcrossSmallClockOffsets() {
        for (ch in 0..1) for (sign in listOf(1f,-1f)) {
            val at = n/2*2+ch
            val a = FloatArray(n*2).also { it[at] = .95f * sign }
            val b = FloatArray(n*2).also { it[at+576] = .94f * sign }
            val g = checkNotNull(OverlapHeadroom.prepare(a,b,4000))
            for (i in -80..80 step 16) {
                assertTrue(g.at(.5f+i/4000f) * (1.89 / sqrt(2.0)) <= .975)
            }
            assertEquals(1f,g.at(.1f),0f)
            assertEquals(1f,g.at(.9f),0f)
        }
    }

    @Test fun gainIsContinuousAndCannotLeakIntoShorterOverlapOrOriginalMusic() {
        val a = tone()
        val plan = checkNotNull(OverlapHeadroom.prepare(a,a,4000))
        assertNull(plan.forWindow(3600))
        assertSame(plan,plan.forWindow(3950))
        for (p in floatArrayOf(0f, 1f, -.2f, 1.2f, Float.NaN)) assertEquals(1f,plan.at(p),0f)
        var last = 1f
        for (i in 0..4000 step 16) {
            val current = plan.at(i/4000f)
            assertTrue(current in .69f..1f && abs(current-last) < .017f)
            last = current
        }
        assertTrue(plan.at(.5f)<.80f)
    }
}
