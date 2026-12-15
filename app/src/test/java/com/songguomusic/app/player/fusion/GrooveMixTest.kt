package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class GrooveMixTest {
    private val rate = 48000

    // Different pitches, a changing melody, alternating kick levels, no identical loops.
    private fun track(seconds: Int, bpm: Double, pitch: Double, pickup: Double = .09): FloatArray {
        val result = FloatArray(seconds*2*rate)
        for (i in 0 until seconds*rate) {
            val t = i.toDouble()/rate-pickup
            if (t < 0) continue
            val beat = t*bpm/60
            val phase = (beat-floor(beat))*60/bpm
            val hit = exp(-phase*24) * (if (beat.toInt()%4==0) .63 else .46) * sin(phase*390)
            val note = sin(t*pitch+2.5*sin(.83*t)) * (.052+.042*exp(-phase*14))
            val top = exp(-phase*95)*.19*sin(phase*17543)
            result[2*i] = (note+hit+top).toFloat()
            result[2*i+1] = (note*.6+hit-top).toFloat()
        }
        return result
    }

    @Test fun realLayerTimeExcludesDryHandlesAndBothDryJoinsAreExact() {
        val a = track(32,107.0,2507.0)
        val b = track(28,130.0,3341.0)
        val result = planFusion(TrackClip(a,128.0,160.0,44100,false),
            TrackClip(b,0.0,185.0,44100,false),160000000L,false,true)
        assertEquals("groove",result.origin)
        val decision = result.choice.split('/')
        assertTrue(Arrangement.entries.any { it.name.lowercase() == decision.first() })
        assertTrue(decision[1].toInt() >= 8)
        val offer = requireNotNull(result.offer)
        val layers = requireNotNull(offer.layers)
        val time = offer.time
        assertTrue(time.valid)
        assertEquals(107.0,time.bpmA,.4)
        assertEquals(130.0,time.bpmB,.4)
        assertTrue(layers.dualMs >= 18_000)
        assertTrue(layers.reducedHits > 0)
        assertTrue(layers.lastMs-layers.firstMs >= 20_000)
        assertTrue(layers.firstMs > 0 && layers.lastMs*1000 < time.lengthUs)
        val first = ((time.startUs-128000000L)*.048).roundToInt()
        val after = (time.resumeUs*.048).roundToInt()
        for (i in 0..400) {
            assertEquals(a[first*2+i],offer.samples[i],0f)
            assertEquals(b[after*2-i-1],offer.samples[offer.samples.lastIndex-i],0f)
        }
        assertTrue(offer.samples.all { it in -1f..1f })
        assertTrue(time.durationUs-time.mediaUs(time.startUs+time.splitUs-1) in 0..9150000L)
        assertEquals(time.durationUs+time.resumeUs,time.mediaUs(time.startUs+time.lengthUs))
    }

    @Test fun stablePhrasesCanCompeteWithTheTailWithoutMovingTheIncomingCue() {
        val a = track(56,108.0,2507.0)
        val b = track(38,108.0,3341.0)
        val edges = requireNotNull(MixEdges.read(a,b))
        val options = GrooveMix.prepare(edges,104.0,160000000L,PairHarmony(a,b),true) {}
        val clocks = options.mapNotNull { it.render()?.time }
        val long = clocks.first { it.early }
        val tail = clocks.first { !it.early }
        assertTrue(long.valid && long.durationUs-long.exitUs > 10_000_000L)
        assertTrue(long.exitUs < tail.exitUs)
        assertEquals(tail.incomingUs(tail.splitUs).toDouble(),long.incomingUs(long.splitUs).toDouble(),40.0)
        assertTrue(long.canEnter(long.startUs+500_000L))
    }

    @Test fun reversedTempoRampSupportsLateEntryWithoutRestartingTheClock() {
        val offer = requireNotNull(GrooveMix.render(track(32,128.0,1215.0),track(28,112.0,1894.0),0.0,32000000L))
        val t = offer.time
        val seek = t.startUs + 3_000_000
        assertTrue(t.canEnter(seek))
        val e = t.Entry(seek)
        assertTrue(abs(e.position(seek)-seek) <= 2L)
        assertEquals(t.durationUs+t.resumeUs,e.position(t.startUs+t.lengthUs+e.shiftUs))
    }

    @Test fun picksOnePhraseAheadOfSustainedLiftAndIgnoresAnIsolatedKick() {
        for (period in listOf(.40, .48, .57)) {
            val edge = AdaptiveMix.Edge(FloatArray(62*2*rate))
            edge.ref = 1.0
            val lift = 72*period
            for (i in 0 until edge.count) {
                edge.level[i] = if (i == 900) 1.2 else .34
                edge.bass[i] = if (i == 900) .75 else .19
            }
            assertNull(GrooveMix.landing(edge,0.0,period))
            for (i in (lift*100).roundToInt() until edge.count) {
                edge.level[i] = .92
                edge.bass[i] = .76
            }
            val landing = requireNotNull(GrooveMix.landing(edge,0.0,period))
            assertEquals(lift-16*period,landing.time,.01)
        }
    }

    @Test fun laterPhraseCanWinAfterAnUnmeteredIntroWithoutBreakingTheDecoderClock() {
        val a = track(38,120.0,1957.0)
        val b = track(62,120.0,2701.0)
        // A soft sustained opening, then the rhythm section and a voiced line.
        for (i in 0 until 62*rate) {
            val t = i.toDouble()/rate
            if (t < 28.0) {
                val pad = (.065*sin(t*1570)).toFloat()
                b[i*2]=pad
                b[i*2+1]=-pad
            } else if (t > 42.1) {
                val x = t*1532 + 1.6*sin(t*28)
                val voice = (.19*sin(x)+.16*sin(2*x)+.09*sin(3*x)).toFloat()
                b[i*2]+=voice
                b[i*2+1]+=voice
            }
        }
        val mix = requireNotNull(GrooveMix.render(a,b,122.0,160000000L))
        val time = mix.time
        val handoff = time.mediaUs(time.startUs+time.splitUs)-time.durationUs
        assertTrue("later pickup was ignored: $handoff", handoff in 28_000_000L..50_000_000L)
        assertTrue(time.resumeUs > 32_000_000L)
        assertTrue(time.resumeUs <= (time.lengthUs-time.splitUs)*4.25)
        val end = (time.resumeUs*.048).roundToInt()
        assertEquals(b[2*end-1], mix.samples.last(), 0f)
    }

    @Test fun aStationaryIntroCannotEarnAClockFromTheOtherSong() {
        val a = track(32,120.0,2111.0)
        val b = FloatArray(28*2*rate) { (.22*sin((it/2)*.018)).toFloat() }
        assertNull(GrooveMix.render(a,b,0.0,32000000L))
        assertNull(GrooveMix.render(a,FloatArray(2*rate),0.0,32000000L))
    }
}
