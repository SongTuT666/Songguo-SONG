package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class BassPhraseTest {
    private val beat = 24_000
    private val pivot = beat * 28
    private val n = beat * 36

    private fun pickup(kit: Boolean = true, singer: Boolean = false, harmony: Boolean = false,
                       bass: Boolean = true): PartScore.Plan? {
        val time = FusionTimeline(40_000_000L,56_000_000L,16_000_000L,18_000_000L,120.0,120.0,28)
        fun deck() = StemDeck(StemTrace(0,n),FloatArray(0),intArrayOf())
        val pair = StemPair(0,n,pivot,beat,.44,deck(),deck())
        val a = Array(4) { FloatArray(2*n) }
        val b = Array(4) { FloatArray(2*n) }
        for (i in 0 until n) {
            val drum = if (i % (beat/2)<3000) (.22*cos(i*.72)).toFloat() else 0f
            val riff = (.11*sin(i*2*PI*110/48000)).toFloat()
            val notes = (.105*sin(i*2*PI*330/48000)).toFloat()
            val words = (.10*sin(i*2*PI*440/48000)).toFloat()
            for (j in 2*i..2*i+1) {
                a[0][j] = drum
                a[1][j] = .67f*riff
                a[2][j] = notes
                a[3][j] = if (i<pivot-beat) words else 0f
                b[0][j] = if (kit) drum else 0f
                b[1][j] = if (bass) riff else 0f
                b[2][j] = if (harmony) notes else 0f
                b[3][j] = if (singer || i>pivot+2*beat) words else 0f
            }
        }
        return PartScore(FusionOffer(time,FloatArray(2*n)),pair,StemMixer.Deck(a,.13),StemMixer.Deck(b,.13))
            .plans.singleOrNull { it.style==PartScore.Style.BASS }
    }

    @Test fun bareBassNeedsASustainedUnoccupiedPhraseAndSupportingDrums() {
        val plan = checkNotNull(pickup())
        assertTrue(plan.top < plan.drum && plan.drum < plan.bass)
        assertTrue(pivot-plan.bass >= 11*beat && plan.bass < plan.bed)
        assertTrue(plan.voice > plan.bass)
        assertNull(pickup(kit=false))
        assertNull(pickup(singer=true))
        assertNull(pickup(harmony=true))
        assertNull(pickup(bass=false))
    }
}
