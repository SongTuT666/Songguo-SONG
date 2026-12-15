package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class DeckPickupTest {
    private fun record(bpm: Double,rate: Int,tail: Boolean,trim: Boolean): TrackClip {
        val beat=(48000*60/bpm).roundToInt()
        val frames=24*48000
        val pcm=FloatArray(2*frames){i ->
            val n=i/2
            val j=n%beat
            val note=sin(n*.054)*.09
            val hit=if(j<6400) sin(.011*j)*.7*exp(-j/800.0) else .0
            (note+hit).toFloat()
        }
        return TrackClip(pcm,if(tail) 100.0 else .0,if(tail) 124.0 else 155.0,rate,trim)
    }

    @Test fun zeroDebtAndBoundedRelativeClockAcrossDifferentRates() {
        val frames=9*48000
        for (delta in listOf(-.06,.045)) {
            var last=0.0
            for (t in 0..frames step 20) {
                val offset=DeckPickup.drift(t.toDouble(),frames,delta)
                assertTrue(abs(offset)<.086*48000)
                if (t>0) assertTrue((t+offset-last)/20 in .938..1.061)
                last=t+offset
            }
            assertEquals(frames.toDouble(),last,1e-7)
            assertEquals(.0,DeckPickup.drift(frames-1.0,frames,delta),1e-5)
        }
    }

    @Test fun prepareIncomingDeckAtItsOwnRateWithoutSplicingMediaPeriods() {
        val a=record(120.0,44100,true,true)
        val b=record(114.0,96000,false,false)
        val before=b.pcm.copyOf()
        val plan=checkNotNull(DeckPickup.prepare(a,b,124_000_000,4800))
        assertEquals(96000,plan.rate)
        assertTrue(plan.windowMs in 2800L..9000L)
        assertTrue(plan.transferMs in 1000L..plan.windowMs)
        assertTrue(plan.pcm.all { it.isFinite() && abs(it)<=1f })
        assertNotEquals(0,plan.print)
        assertTrue(plan.pcm.size<b.pcm.size)
        assertArrayEquals(before,b.pcm,.0f)
        val late=TrackClip(before,.45,b.durationSec,96000,false)
        assertNull(DeckPickup.prepare(a,late,124_000_000,4800))
        assertNull(DeckPickup.prepare(a,record(114.0,48000,false,true),124_000_000,4800))
        assertNull(DeckPickup.prepare(a,b,100_000_000,4800))
    }

    @Test fun unmeteredReleaseFollowsTheActualStereoFadeWithoutChangingTheClocks() {
        fun clip(tail: Boolean, padding: Int=2, trim: Boolean=false): TrackClip {
            val pcm=FloatArray(12*96000) { i ->
                val frame=i/2
                val value=if (tail && frame>=(12-padding)*48000) .0
                    else .3*sin(2*PI*60*frame/48000)
                (if (i%2==0) value else -value).toFloat()
            }
            return TrackClip(pcm,if (tail) 112.0 else .0,if (tail) 124.0 else 180.0,
                if (tail) 44100 else 48000,trim)
        }
        val a=clip(true)
        val b=clip(false)
        val before=b.pcm.copyOf()
        val plan=checkNotNull(DeckPickup.prepare(a,b,124_000_000,5400))
        assertTrue(plan.description.startsWith("release-"))
        assertEquals(.0,plan.shift,.0)
        assertEquals(5400,plan.windowMs)
        assertEquals(48000,plan.rate)
        assertEquals(2700,plan.transferMs)
        assertTrue(plan.pcm.all { it.isFinite() && abs(it)<1f })
        fun energy(samples:FloatArray, ms:Int):Double {
            var sum=.0
            for (i in ms*96 until (ms+100)*96) sum+=samples[i]*samples[i]
            return sum
        }
        val overlap=energy(plan.pcm,850)/energy(before,850)
        assertTrue(overlap<.5)
        val power=energy(plan.pcm,3530)/energy(before,3530)
        val atDeck=power*sin(.5*PI*3580/5400).pow(2)
        assertTrue(atDeck in .98..1.02)
        for (i in 5400*96 until plan.pcm.size) assertEquals(before[i],plan.pcm[i],.0f)
        assertArrayEquals(before,b.pcm,.0f)
        val padding=b.pcm.copyOf().apply { fill(.0f,0,1600*96) }
        val delayed=TrackClip(padding,.0,180.0,48000,false)
        val withRest=checkNotNull(DeckPickup.prepare(a,delayed,124_000_000,5400))
        assertTrue(withRest.verify.size>1600*96)
        assertTrue(withRest.pcm.take(1600*96).all { it==.0f })
        assertEquals(plan.frames,withRest.frames)
        assertNull(DeckPickup.prepare(a,delayed,124_000_000,3850))
        assertNull(DeckPickup.prepare(clip(true,0),b,124_000_000,5400))
        assertNull(DeckPickup.prepare(a,clip(false,trim=true),124_000_000,5400))
        assertNull(DeckPickup.prepare(a,b,124_000_000,2200))
    }

    @Test fun startsWithinOnePollOfTheBeatEvenJustAfterAClockTick() {
        for (phase in 0..249) {
            val c = PickupClock()
            val trigger = 1600 + phase
            var start = -1
            var now = 0
            while (now <= 2100) {
                val tick = 250L*(now/250)
                if (tick+c.lead(tick,now.toLong(),true)>=trigger) {
                    start=now
                    break
                }
                now += 9 + now%7
            }
            assertTrue("$phase -> $start",abs(start+70-trigger)<=20)
        }
    }

    @Test fun decoderCorrectingAMillisecondAfterEachBurstKeepsTheSameClock() {
        for (phase in 0..249) {
            val c=PickupClock()
            val goal=1700+phase
            var fire=-1
            for (t in 0L..2110L step 10) {
                val tick=t/250*250
                val correction=if (t==tick && t>0L) -(1L+tick/250%7) else 0L
                val pos=tick+correction
                if (pos+c.lead(pos,t,true)>=goal) {
                    fire=t.toInt()
                    break
                }
            }
            assertTrue("phase $phase -> $fire",abs(fire+70-goal)<=17)
        }
    }

    @Test fun extrapolationNeverSurvivesPauseSeekStallOrAContinuousClock() {
        fun primed()=PickupClock().apply {
            for (n in 0..900 step 10) lead(250L*(n/250),n.toLong(),true)
        }
        assertTrue(primed().lead(750,910,true)>0L)
        assertEquals(0L,primed().lead(750,910,false))
        assertEquals(0L,primed().lead(750,1210,true))
        assertEquals(0L,primed().lead(530,910,true))
        assertEquals(0L,primed().lead(2750,910,true))
        val c=primed()
        for(n in 910L..1040L step 10) c.lead(750L,n,true)
        assertEquals(0L,c.lead(750,1050,true))
        val smooth=PickupClock()
        for (n in 0L..1100L step 10) assertEquals(0L,smooth.lead(n,n,true))
    }
}
