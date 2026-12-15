package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class MixJudgeTest {
    private val rate = 48000
    private val mb = 1024L*1024
    private fun sound(gap: Boolean = false, polarity: Int = 1) = FloatArray(rate*2*4) { i ->
        val t = i/2.0/rate
        val s = if (gap && abs(t-2)<.085) 0.0 else .20*sin(2*PI*220*(i/2)/rate)
        (s*(if (i%2 == 0) 1 else polarity)).toFloat()
    }

    private fun offer(pcm: FloatArray) = FusionOffer(
        FusionTimeline(16_000_000L,20_000_000L,4_000_000L,4_000_000L,120.0,120.0,4),
        pcm,FusionLayers(200,3800,3200),
    )

    private fun candidate(name: String, initial: Double, origin: String = "groove",
                          render: () -> FusionOffer?) =
        MixCandidate(MixChoice(name,initial,1,"unknown",0.0),origin,"grid",render)

    @Test fun onlyAPrintedHoleBetweenTwoPickupChoicesLosesTheTie() {
        val healthy = sound(polarity=-1)
        val quiet = healthy.copyOf()
        for (i in 0 until rate*4) quiet[i] *= .002f
        val soft = FloatArray(healthy.size) { healthy[it]*.001f }
        assertEquals(0.0,MixJudge.pickupGap(healthy,2_000_000),.0001)
        assertEquals(0.0,MixJudge.pickupGap(soft,2_000_000),.0001)
        assertEquals(1.0,MixJudge.pickupGap(quiet,2_000_000),.0001)
        assertEquals(.0,MixJudge.pickupGap(quiet,40_000),.0001)
        val first = offer(quiet)
        val second = offer(healthy)
        val options=listOf(candidate("pickup",.70,"computed"){ first },
            candidate("ring",.63,"computed"){ second })
        assertSame(second,MixJudge.select(options,2,ReviewBudget())?.offer)
        assertSame(first,MixJudge.select(options,2,ReviewBudget(1))?.offer)
    }

    @Test fun outputCanOverturnTheFirstPassAndReturnsExactWinningPcm() {
        val a = offer(sound(gap=true))
        val b = offer(sound())
        val opts = listOf(candidate("cycle",.78,"computed") { a },candidate("lead",.71) { b })
        val result = requireNotNull(MixJudge.select(opts,2,ReviewBudget()))
        assertSame(b,result.offer)
        assertTrue(result.choice.contains("r2-of-2"))
        assertTrue(result.choice.startsWith("lead/2/"))
    }

    @Test fun noPcmArtifactCanWinByHavingTheHighestInitialScore() {
        val bad = sound().apply { this[33] = Float.NaN }
        val clean = offer(sound())
        val opts = listOf(candidate("cycle",.95) { offer(bad) },candidate("lead",.60) { clean })
        assertSame(clean,MixJudge.select(opts,2,ReviewBudget(1))?.offer)
        assertNull(MixJudge.grade(FloatArray(rate*2),500000,null))
    }

    @Test fun healthyAntiPhaseStereoIsNotRatedAsSilence() {
        val x = requireNotNull(MixJudge.grade(sound(),2000000,null))
        val y = requireNotNull(MixJudge.grade(sound(polarity=-1),2000000,null))
        assertEquals(x.score,y.score,1e-9)
        assertTrue(x.score > .96)
        val out = sound()
        out.fill(.9995f,rate*3,rate*4)
        assertTrue(requireNotNull(MixJudge.grade(out,2000000,null)).score < x.score)
    }

    @Test fun twoActiveLeadsCostMoreThanOneAndSilenceIsNotAConflict() {
        val meter = LeadMeter()
        repeat(4800) { meter.sample(.09,.09,it) }
        assertTrue(meter.overlap() > .99)
        val clean = LeadMeter()
        repeat(4800) { clean.sample(.09,0.0,it) }
        assertEquals(0.0,clean.overlap(),0.0)
        val a = sound()
        val alone = FusionLayers(200,3700,3200)
        val both = alone.copy(leadOverlap=meter.overlap())
        assertTrue(MixJudge.grade(a,2000000,alone)!!.score > MixJudge.grade(a,2000000,both)!!.score)
    }

    @Test fun sustainedLevelLossCostsMoreThanOneSoftPickup() {
        val steady=sound()
        fun fall(scale: Float, to: Double): Double {
            val variant=steady.copyOf()
            for (i in variant.indices) {
                val t=i/(2.0*rate)
                if (t>=2 && t<to) variant[i] *= 1f-(1f-scale)*((t-2)/.40).coerceIn(.0,1.0).toFloat()
            }
            return requireNotNull(MixJudge.grade(variant,2_000_000L,null)).stress
        }
        val collapsed=fall(.16f,4.0)
        assertTrue(collapsed>fall(.16f,2.7)+.045)
        assertTrue(collapsed>fall(.50f,4.0)+.045)
    }

    @Test fun aWeakRepeatIsEligibleButDoesNotOwnTheHandover() {
        val a=FloatArray(2*48000*28)
        val b=FloatArray(2*48000*14)
        val repeat=Plan(120.0,120.0,18.0,true,0,4*48000,.81)
        assertTrue(PhraseMix.available(a,b,repeat))
        assertFalse(PhraseMix.reserveOpening(repeat))
        val clear=repeat.copy(correlation=.92)
        assertTrue(PhraseMix.reserveOpening(clear))
        assertFalse(PhraseMix.reserveOpening(clear.copy(decay=true)))
        assertFalse(PhraseMix.reserveOpening(clear.copy(pickup=true)))
        assertFalse(PhraseMix.reserveOpening(clear.copy(short=true)))
    }

    @Test fun disciplineOnLowMemoryAndLateSeek() {
        assertEquals(1,ReviewBudget.forPlayback(110*mb,220000,true).count)
        assertEquals(1,ReviewBudget.forPlayback(250*mb,30000,true).count)
        assertEquals(2,ReviewBudget.forPlayback(140*mb,220000,true).count)
        assertEquals(3,ReviewBudget.forPlayback(250*mb,220000,true).count)
        val calls = mutableListOf<String>()
        val first = offer(sound())
        val opts = listOf("lead","melody","cycle","rhythm").mapIndexed { i,s ->
            candidate(s,.85-.03*i,if (s=="cycle") "computed" else "groove") {
                calls.add(s)
                first
            }
        }
        MixJudge.select(opts,4,ReviewBudget(2))
        assertEquals(listOf("lead","cycle"),calls)
        calls.clear()
        MixJudge.select(opts,4,ReviewBudget(3,System.nanoTime()-1))
        assertEquals(listOf("lead"),calls)
    }

    @Test fun neutralCycleDoesNotOutscoreEveryPossibleGrid() {
        val s = FloatArray(rate*4)
        val c = MixScoring.phrase(Plan(100.0,100.0,1.0,true,0,230400,.91),PairHarmony(s,s))
        val strong = MixScoring.quality(.91,.91,.93,.80,.30,.83,.04,.0,1.03,.0)
        val weak = MixScoring.quality(.36,.46,.24,-.41,-.3,.28,.52,.4,1.14,10.0)
        assertTrue(weak < c.score && c.score < strong)
        assertTrue(strong in .0..1.0 && weak in .0..1.0)
    }

    @Test fun cancelledPlaybackStopsRescoringImmediately() {
        Thread.currentThread().interrupt()
        try {
            MixJudge.grade(FloatArray(1),0,null)
            fail("not cancelled")
        } catch (_: InterruptedException) {
            assertTrue(Thread.currentThread().isInterrupted)
        } finally { Thread.interrupted() }
    }

    @Test fun doubleKickAndSnareFlamsInsideFiftyFiveMillisecondsAreDetected() {
        fun drums(hz: Int, tau: Double, flamMs: Int, pitchDrop: Boolean = false): FloatArray {
            val out = FloatArray(rate * 2 * 4) { j ->
                val t = (j / 2).toDouble() / rate
                (.03 * sin(2 * PI * 330.0 * t)).toFloat()
            }
            fun hit(sec: Double, amp: Double) {
                val start = (sec * rate).roundToInt()
                val len = minOf((rate * 0.14).toInt(), rate * 4 - start)
                for (i in 0 until len) {
                    val t = i.toDouble() / rate
                    val phase = if (pitchDrop) 2 * PI * (hz * t + 90.0 * (1.0 - exp(-t / 0.015)) * 0.015)
                        else 2 * PI * hz * t
                    val v = (amp * sin(phase) * exp(-t / tau)).toFloat()
                    out[2 * (start + i)] += v
                    out[2 * (start + i) + 1] += v
                }
            }
            for (k in 0 until 7) {
                val t = 0.5 + k * 0.5
                hit(t, 0.45)
                if (flamMs > 0) hit(t + flamMs / 1000.0, 0.36)
            }
            return out
        }
        val singleKick = requireNotNull(MixJudge.grade(drums(55, 0.040, 0, pitchDrop = true), 2_000_000L, null))
        val flamKick35 = requireNotNull(MixJudge.grade(drums(55, 0.040, 35, pitchDrop = true), 2_000_000L, null))
        val flamKick40 = requireNotNull(MixJudge.grade(drums(75, 0.040, 40), 2_000_000L, null))
        val singleSnare = requireNotNull(MixJudge.grade(drums(850, 0.016, 0), 2_000_000L, null))
        val flamSnare30 = requireNotNull(MixJudge.grade(drums(850, 0.016, 30), 2_000_000L, null))
        assertEquals("single kick false flam", 0.0, singleKick.flams, 1e-6)
        assertTrue("35 ms double kick must register flam: ${flamKick35.flams}", flamKick35.flams > .35)
        assertTrue("40 ms double kick must register flam: ${flamKick40.flams}", flamKick40.flams > .35)
        assertEquals("single snare false flam", 0.0, singleSnare.flams, 1e-6)
        assertTrue("30 ms double snare must register flam: ${flamSnare30.flams}", flamSnare30.flams > .25)
    }

    @Test fun stereoLeadMeterDetectsRightChannelOverlap() {
        val meter = LeadMeter()
        repeat(4800) { meter.sampleStereo(0.0, 0.12, 0.0, 0.12, it) }
        assertTrue("right-only overlap=${meter.overlap()}", meter.overlap() > .99)
    }
}
