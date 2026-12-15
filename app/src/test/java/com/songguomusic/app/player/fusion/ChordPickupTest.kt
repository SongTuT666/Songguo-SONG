package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class ChordPickupTest {
    private val rate=48000
    private val enter=9*rate
    private val layers=FusionLayers(9000,11400,220)
    private fun pcm(seconds: Int, body: (Int, Int) -> Double) =
        FloatArray(seconds*2*rate) { body(it/2, if (it%2==0) 1 else -1).toFloat() }
    private fun tone(i: Int,hz: Int) = sin(2*PI*i*hz/rate)
    private fun a()=pcm(13) { i,_ -> .13*tone(i,253) }
    private fun head(from: Int=rate, to: Int=9*rate)=pcm(9) { i,dir ->
        val side=if(i in from until to) .107*dir*tone(i,606) else .0
        .125*tone(i,333)+side
    }
    private fun play(out: FloatArray,b: FloatArray,clock: PhraseMix.Clock,origin: Double=.035)=
        ChordPickup.add(out,b,enter,clock,4,origin,.11,.15,layers)

    private fun attack(start: Int=rate/2, size: Int=2*rate, wide: Boolean=false) =
        pcm(3) { i,dir -> if (i in start until start+size)
            .09*tone(i,350)*(1+(if (wide) .95 else .03)*dir) else .0 }
    private fun bed(inc: FloatArray, gain: Double) = pcm(13) { i,dir ->
        .108*tone(i,250)+dir*.04*tone(i,540)+gain*(inc.getOrNull((i-enter)*2) ?: 0f) }

    @Test fun obscuredOnsetUsesWarpedCentreOnlyAndReturnsToExactSamples() {
        val inc=attack()
        val out=bed(inc,.19)
        val prior=out.clone()
        assertTrue(ChordPickup.retainAttack(out,inc,enter,enter+3*rate,.36,.67,.12))
        var projection=.0
        for (i in 0 until out.size/2) {
            val j=i-enter
            val delta=out[2*i]-prior[2*i]
            assertEquals(delta,out[2*i+1]-prior[2*i+1],1e-7f)
            if (j !in (rate*4/10) until (rate*21/10)) assertEquals(0f,delta,0f)
            if (j in rate/2 until rate) projection+=out[2*i]*tone(j,350)
        }
        assertTrue(projection*4/rate/.09 in .69.. .83)
    }

    @Test fun avoidReinforcingAnAudibleLineABreathAClickOrAWideIntro() {
        for (inc in listOf(attack(size=rate/25),attack(wide=true),attack(0),
                attack().also { for (i in it.indices) it[i]*=.05f },FloatArray(rate))) {
            val out=bed(inc,.19)
            val prior=out.clone()
            assertFalse(ChordPickup.retainAttack(out,inc,enter,enter+3*rate,.36,.67,.12))
            assertArrayEquals(prior,out,0f)
        }
        val inc=attack()
        val mixed=bed(inc,.89)
        val prior=mixed.clone()
        assertFalse(ChordPickup.retainAttack(mixed,inc,enter,enter+3*rate,.50,.67,.12))
        assertFalse(ChordPickup.retainAttack(mixed,inc,enter,enter+rate/3,.36,.67,.12))
        assertFalse(ChordPickup.retainAttack(mixed,inc,enter,enter+3*rate,Double.NaN,.67,.12))
        assertArrayEquals(prior,mixed,0f)
    }

    @Test fun shortIntroNeedsSilenceBeforeASustainedOnsetAndARealTail() {
        fun ok(first: Double=.29, missed: Double=12.0, tail: Double=1.55, gap: Double=5.1,
               onset: Int=22, prefix: Double=.0, end: Int=61) =
            LineHandover.shortPickup(first,missed,gap,tail) { i -> if (i in onset..end) .63 else prefix }
        assertTrue(ok())
        assertFalse(ok(first=.0))
        assertFalse(ok(first=.336))
        assertFalse(ok(missed=3.0))
        assertFalse(ok(tail=.4))
        assertFalse(ok(onset=9))
        assertFalse(ok(prefix=.10))
        assertFalse(ok(end=28))
        assertFalse(ok(gap=11.0))
        assertFalse(ok(first=Double.NaN))
    }

    @Test fun rejectCentreAndKeepTheSeparatePitchedInstrument() {
        val result=ChordPickup.extract(head())
        fun at(hz:Int): Double {
            var sum=.0
            for(i in 2*rate until 4*rate) sum+=result[i]*tone(i,hz)
            return abs(sum)/rate
        }
        assertTrue(at(606) in .094.. .112)
        assertTrue(at(333)<.002)
        assertTrue(result.take(rate/2).all { abs(it)<.00001f })
    }

    @Test fun realTwoBarPickupOnAcceleratingAndDeceleratingRamps() {
        for(clock in arrayOf(PhraseMix.Clock(75.0,88.0),PhraseMix.Clock(93.0,82.0,32,16))) {
            val dry=a()
            val out=dry.copyOf()
            val got=play(out,head(),clock)!!
            val phase=clock.beats(9.0)
            val expected=clock.time(phase-8+.965*clock.b/60)
            assertEquals(expected*1000,got.firstMs.toDouble(),150.0)
            assertTrue(got.dualMs>2000)
            assertEquals(layers.lastMs,got.lastMs)
            // Three beats can be longer than two seconds. The earlier of
            // their deadline and the final 100 ms of the span is dry.
            val beat=((clock.time(phase+1)-9.0)*rate).roundToInt()
            val end=min(enter+3*beat,(layers.lastMs-100)*48)
            assertTrue(out.all { it.isFinite() })
            assertTrue((0 until 2*got.firstMs*48).all { dry[it]==out[it] })
            assertTrue((2*end until out.size).all { dry[it]==out[it] })
            assertTrue((2*enter until 2*end).any { abs(out[it]-dry[it])>.002f })
            assertTrue(out.indices.any { abs(out[it]-dry[it])>.04f })
        }
    }

    @Test fun noFabricatedPickupWhenSourceIsMonoWideThroughoutOrJustAClick() {
        val clock=PhraseMix.Clock(89.0,83.0)
        assertNull(play(a(),head(0,0),clock))
        assertNull(play(a(),head(0),clock))
        assertNull(play(a(),head(rate,rate+1000),clock))
        assertNull(play(a(),head(),clock,.20))
        assertNull(play(a(),FloatArray(900),clock))
        val silent=FloatArray(26*rate)
        assertNull(play(silent,head(),clock))
        assertTrue(silent.all { it==0f })
    }

    @Test fun aLateRejectionMustLeaveTheExistingNaturalOverlapUnchanged() {
        val out=pcm(13) { i,_ -> if (i>enter-rate/2) .12*tone(i,253) else .0 }
        val original=out.clone()
        assertNull(play(out,head(),PhraseMix.Clock(89.0,83.0)))
        assertArrayEquals(original,out,0f)
    }
}
