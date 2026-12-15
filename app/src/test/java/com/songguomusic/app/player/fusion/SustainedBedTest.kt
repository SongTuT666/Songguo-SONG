package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class SustainedBedTest {
    private val beat = 24000
    private val pivot = 10*beat
    private val n = 18*beat

    private fun chord(stop: Int, singer: Boolean=true, busy: Boolean=false,
                      kick: Boolean=false, rest: Boolean=false): PartScore {
        val time = FusionTimeline(40_000_000L,46_000_000L,9_000_000L,9_000_000L,120.0,120.0,10)
        fun empty() = StemDeck(StemTrace(0,n),FloatArray(0),intArrayOf())
        val pair = StemPair(0,n,pivot,beat,.54,empty(),empty())
        val a = Array(4) { FloatArray(n*2) }
        val b = Array(4) { FloatArray(n*2) }
        for (i in 0 until n) {
            val body=(.135*sin(i*(2*PI*330/48000))).toFloat()
            val word=(.145*sin(i*(2*PI*660/48000))).toFloat()
            val passing = rest && i>pivot+3*beat && i<pivot+4*beat
            for (j in i*2..i*2+1) {
                if (i<stop && !passing) a[2][j]=body
                b[2][j]=body*.89f
                if (singer && i>=pivot-4*beat) b[3][j]=word
                if (busy && i in pivot-beat..pivot) a[3][j]=word
                if (kick && i%beat<beat/4) b[0][j]=body
            }
        }
        return PartScore(FusionOffer(time,FloatArray(n*2)),pair,
            StemMixer.Deck(a,.12),StemMixer.Deck(b,.12))
    }

    @Test fun newSingerTakesTheOldChordUntilItsNaturalRelease() {
        for (end in listOf(1,3,5)) {
            val score=chord(pivot+(end*2+1)*beat/2)
            val hand=requireNotNull(score.sustain())
            assertTrue(hand.voice<pivot-4*beat)
            assertEquals((end+1).toDouble(),score.pulse.phase(hand.bed),.001)
            assertTrue(hand.bed>pivot && hand.top<hand.voice)
        }
    }

    @Test fun doNotMistakeAPianoRestForTheEndOfTheChord() {
        assertNull(chord(n).sustain())
        assertNull(chord(n,rest=true).sustain())
    }

    @Test fun skipWhenThereIsASecondLineOrRhythmToProtect() {
        val end=pivot+3*beat
        assertNull(chord(end,singer=false).sustain())
        assertNull(chord(end,busy=true).sustain())
        assertNull(chord(end,kick=true).sustain())
    }
}
