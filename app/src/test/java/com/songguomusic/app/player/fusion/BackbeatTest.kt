package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class BackbeatTest {
    private val beat = 24000
    private val n = beat*20
    private val pivot = beat*10
    private fun plan(withKit: Boolean, withLead: Boolean): PartScore {
        val time = FusionTimeline(40_000_000L,46_000_000L,9_000_000L,10_000_000L,120.0,120.0,10)
        fun empty() = StemDeck(StemTrace(0,n),FloatArray(0),intArrayOf())
        val pair = StemPair(0,n,pivot,beat,.54,empty(),empty())
        val old = Array(4) { FloatArray(n*2) }
        val new = Array(4) { FloatArray(n*2) }
        for (i in 0 until n) {
            val click = if (i%(beat/2)<2400) (.22*cos(i*.82)).toFloat() else 0f
            val bass = (.070*sin(i*.0074)).toFloat()
            val lead = (.165*sin(i*.061)).toFloat()
            for (j in i*2..i*2+1) {
                old[0][j]=click
                old[1][j]=bass
                new[0][j]=if(withKit) click else 0f
                new[1][j]=bass
                new[2][j]=(.10*sin(i*.055)).toFloat()
                new[3][j]=if(withLead || i>=pivot+beat*6) lead else 0f
            }
        }
        return PartScore(FusionOffer(time,FloatArray(n*2)),pair,
            StemMixer.Deck(old,.12),StemMixer.Deck(new,.12))
    }

    @Test fun pluckedLineAndItsBassCanEnterBeforeTheBackbeatStops() {
        val solo = plan(false,false)
        assertFalse(solo.ambient)
        val ride = solo.plans.single { it.style==PartScore.Style.RIDE }
        assertTrue(ride.bed<ride.bass && ride.bass<pivot)
        assertTrue(ride.drum>pivot+beat*2 && ride.drum<=pivot+beat*6)
        assertTrue(ride.top<ride.bass && ride.drum<ride.bass+beat*6)
        // A full incoming kit or an occupied opening must not prolong the old kit.
        for(other in listOf(plan(true,false),plan(false,true)))
            assertTrue(other.plans.none { it.style==PartScore.Style.RIDE && it.drum>pivot+beat })
    }

    @Test fun roomIsCausalStableAndHasNoTailInTheNextPrint() {
        for(period in listOf(16000,30000,48000)) {
            val room = VoiceRoom(period)
            var first = -1
            var energy = .0
            var late = .0
            var cross = .0
            for(i in 0 until 48000) {
                val a = room.process(0,if(i==0) 1f else 0f)
                val b = room.process(1,0f)
                if(first<0 && a!=0f) first=i
                energy+=a*a+b*b
                cross+=b*b
                if(i>33600) late+=a*a+b*b
            }
            assertTrue(first in 1440..2880)
            assertTrue(energy in .001..1.0 && cross>.0001 && late<1e-7)
            val clean = VoiceRoom(period)
            repeat(12000) { assertEquals(0f,clean.process(it%2,0f),0f) }
        }
    }
}
