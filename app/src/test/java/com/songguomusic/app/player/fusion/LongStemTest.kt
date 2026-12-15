package com.songguomusic.app.player.fusion

import com.songguomusic.app.ai.StemSignal
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class LongStemTest {
    private val rate = 48_000

    @Test fun twoTempoRampsMeetAtHandoverAndSeekBackToBothSourceClocks() {
        for ((a,b) in listOf(107.0 to 131.0,126.0 to 105.0)) {
            val clock = PhraseMix.Clock(a,b,55,40)
            val us = (clock.length*1e6).roundToLong()
            val start = 127_000_000L
            val duration = start+(40*60e6/a).roundToLong()+7_000_000L
            val resume = (52*60e6/b).roundToLong()
            val t = FusionTimeline(start,duration,resume,us,a,b,40,hinged=true)
            assertTrue(t.valid)
            assertEquals(clock.time(40.0)*1e6,t.splitUs.toDouble(),1.0)
            val midpoint = clock.time(40.0)
            val bpm = (clock.beats(midpoint+.001)-clock.beats(midpoint-.001))*30000
            assertEquals((a+b)*.5,bpm,.005)
            for (j in 0..550) {
                val beat = j*.1
                val at = clock.time(beat)
                assertEquals(beat,clock.beats(at),1e-8)
                val elapsed = at*48000
                val remaining = (clock.length-at)*48000
                assertEquals(beat*60*48000/a,elapsed+t.drift(elapsed,false),.06)
                assertEquals((55-beat)*60*48000/b,remaining+t.drift(remaining,true),.06)
                val out = start+(at*1e6).roundToLong()
                assertEquals(resume-(55-beat)*60e6/b,t.incomingUs(out-start).toDouble(),2.0)
                if (beat<40) {
                    val actual = t.mediaUs(out)
                    assertEquals(start+beat*60e6/a,actual.toDouble(),2.0)
                    assertEquals(out.toDouble(),t.bridgePositionUs(actual).toDouble(),2.0)
                    assertEquals(actual.toDouble(),t.Entry(actual).position(actual).toDouble(),2.0)
                } else {
                    assertEquals(duration+resume-(55-beat)*60e6/b,t.mediaUs(out).toDouble(),2.0)
                }
            }
        }
    }

    @Test fun tracingWithoutAnAudioBufferReconstructsEveryChannelAtAHinge() {
        val src = FloatArray(rate*14*2) { i -> (.3*sin(.024*i)+.1*cos(i*i.toDouble()*.0001)).toFloat() }
        val clock = PhraseMix.Clock(103.0,125.0,18,12)
        val frames = (clock.length*rate).roundToInt()
        val t = FusionTimeline(1_000_000,14_000_000,10_000_000,frames*1_000_000L/rate,
            clock.a,clock.b,12,hinged=true)
        for (back in listOf(true,false)) {
            val first = if (back) 13*rate else rate
            val slope = if (back) clock.down else clock.up
            val rendered = BeatWarp.stretch(src,first,frames,slope,back,ramp=t)
            val trace = StemTrace(0,frames)
            val empty = BeatWarp.stretch(src,first,frames,slope,back,trace=trace,ramp=t,traceOnly=true)
            assertEquals(0,empty.size)
            assertArrayEquals(rendered,checkNotNull(trace.deck(src)).dry(),1.5e-7f)
        }
    }

    @Test fun heapBudgetShortensTheWindowBeforeAllocatingAnyStemLanes() {
        val n = 32*96_000
        val fixed = 8L*n+46L*1024*1024
        fun free(seconds: Int) = fixed+seconds*64L*rate
        assertEquals(0,StemWindows.budget(0,n))
        assertEquals(0,StemWindows.budget(free(6)-1,n))
        assertEquals(6*rate,StemWindows.budget(free(6),n))
        assertEquals(15*rate,StemWindows.budget(free(16)-1,n))
        assertEquals(28*rate,StemWindows.budget(free(28),n))
        assertEquals(StemWindows.MAX_FRAMES,StemWindows.budget(free(29),n))
    }

    @Test fun smallerWindowsKeepTheHandoverAndNeverTruncateAPickupSweep() {
        val frames = 32*rate
        val clip = TrackClip(FloatArray(2*frames),0.0,32.0,rate,false)
        val t = FusionTimeline(0,32_000_000,32_000_000,32_000_000,120.0,120.0,40)
        fun take(limit: Int, cycle: Boolean=false, pivot: Int=20*rate): StemPair? {
            val span = StemSpan(0,frames,pivot,false,1.0,cycle)
            return StemPair.capture(FusionOffer(t,clip.pcm,null,span),clip,clip,limit)
        }
        val short = checkNotNull(take(6*rate))
        assertEquals(17*rate,short.first)
        assertEquals(3*rate,short.pivot)
        assertEquals(6*rate,short.count)
        assertEquals(2,short.pieces.size)
        assertNull(take(0))
        assertNull(take(6*rate,cycle=true))
        assertEquals(0,checkNotNull(take(6*rate,pivot=rate)).first)
        assertEquals(26*rate,checkNotNull(take(6*rate,pivot=31*rate)).first)
        val long = checkNotNull(take(40*rate))
        assertEquals(StemWindows.MAX_FRAMES,long.count)
        assertEquals(20*rate,long.first+long.pivot)
        // Closer handles still cover all 28.5 seconds, in four runs
        // per deck instead of padding both decks out to five.
        assertEquals(8,long.pieces.size)
        for (deck in listOf(long.a,long.b)) {
            assertEquals(4,deck.starts.size)
            assertTrue(deck.starts.first()<=long.first)
            assertTrue(deck.starts.last()+StemSignal.INPUT>=long.first+long.count)
            assertTrue(deck.starts.toList().zipWithNext().all { (x,y) ->
                y-x in 1..StemSignal.INPUT-38_400
            })
        }
    }

    @Test fun threeDistinctKitPositionsEvenAtLateOrEarlyVocalBoundaries() {
        val beat = 24_000
        for (n in intArrayOf(48_000,361_717,1_197_895,StemWindows.MAX_FRAMES)) {
            for (pivot in intArrayOf(0,n/10,n/2,5*n/6,n-1)) {
                val turns = StemMixer.kitTurns(n,pivot,beat)
                assertEquals(3,turns.distinct().size)
                assertTrue(turns.all { it in 1 until n })
                assertEquals(turns[0]-turns[1],turns[2]-turns[0])
                assertEquals(min(beat,n/4),turns[2]-turns[0])
                if (n>8*beat && pivot==5*n/6) assertEquals(pivot,turns[0])
            }
        }
    }

    @Test fun neighbouringPlacementsShareActualInputWithoutExtraModelWindows() {
        val length = StemSignal.INPUT
        val hop = length-57_600
        val frames = rate*56
        for (n in listOf(9,11,13,16,19,22,24,26)) {
            val width = n*rate
            val head = StemWindows.plan(0,width,frames)
            val tail = StemWindows.plan(frames-width,frames,frames)
            val calls = 1+ceil((width+12_000-length)/hop.toDouble()).toInt()
            assertEquals(calls,head.size)
            assertEquals(calls,tail.size)
            assertEquals(0,head.first())
            assertEquals(frames-length,tail.last())
            for (i in 1 until calls) {
                assertEquals(hop,head[i]-head[i-1])
                assertEquals(hop,tail[i]-tail[i-1])
            }
        }
        assertArrayEquals(StemWindows.plan(0,10*rate,frames),StemWindows.plan(3200,11*rate,frames))
        assertArrayEquals(StemWindows.plan(frames-10*rate,frames,frames),
            StemWindows.plan(frames-11*rate,frames-3_200,frames))
    }

    @Test fun closeWindowsSaveARunWithoutShorteningTheMusic() {
        val lo=rate*2+579
        val end=lo+14*rate
        val windows=StemWindows.plan(lo,end,rate*19)
        // 14 s falls just over two 7.8 s blocks with two 250 ms handles
        // and a 1.2 s cross-window taper. Both handles survive.
        assertEquals(2,windows.size)
        assertTrue(lo-windows.first()>=rate/5)
        assertTrue(windows.last()+StemSignal.INPUT-end>=rate/5)
        assertTrue(windows.first()+StemSignal.INPUT-windows.last()>=4*rate/5)
        assertEquals(3,StemWindows.plan(lo,lo+15*rate,rate*19).size)
    }

    @Test fun handlesAndTapersCoverEveryFrameExactlyOnceEvenForOddOffsets() {
        for (n in intArrayOf(48_000,374_400,374_401,493_713,679_311,981_023,1_018_003,1_369_493,StemWindows.MAX_FRAMES)) {
            val lo = 73_125
            val end = lo+n
            val frames = max(StemSignal.INPUT,end+12_095)
            val starts = StemWindows.plan(lo,end,frames)
            assertTrue(starts.size in 1..StemWindows.MAX_PER_SIDE)
            val sum = FloatArray(frames)
            for (index in starts.indices) {
                val fragment = FloatArray(2*StemSignal.INPUT) { 1f }
                StemWindows.taper(fragment,starts,index)
                for (i in 0 until StemSignal.INPUT) sum[starts[index]+i] += fragment[i*2]
            }
            assertTrue((lo until end).all { abs(sum[it]-1f) < 1e-6f })
        }
        assertArrayEquals(intArrayOf(0),StemWindows.plan(0,StemSignal.INPUT,StemSignal.INPUT))
    }

    @Test fun editListReproducesBothTempoRampsInBothChannels() {
        val frames = rate*19+625
        val input = FloatArray((frames+8*rate)*2) { j ->
            (.14*sin(j*.026+(j%2)*.7)+.03*cos(j*.15)).toFloat()
        }
        for (reverse in listOf(false,true)) {
            val start = rate+5
            val length = frames-2*rate-134
            val trace = StemTrace(start,length)
            val actual = BeatWarp.stretch(input,if (reverse) input.size/2-3*rate else 3*rate,frames,
                (if (reverse) -1 else 1)*.043/frames,reverse,trace=trace)
            val deck = checkNotNull(trace.deck(input))
            assertEquals(3,deck.starts.size)
            val dry = deck.dry()
            var worst = 0f
            for (i in dry.indices) worst = max(worst,abs(actual[i+2*start]-dry[i]))
            assertTrue("backwards=$reverse error=$worst",worst < 2e-7f)
        }
    }

    @Test fun twentyFourSecondMixDoesNotRestartAtWindowBoundaries() {
        val frames = rate*24
        fun track(freq: Double) = TrackClip(FloatArray(rate*2*26) { i ->
            val t = (i/2).toDouble()/rate
            (.11*sin(2*PI*freq*t + .23*(i%2))+.026*cos(2*PI*82*t)).toFloat()
        },0.0,26.0,rate,false)
        val a = track(330.0)
        val b = track(440.0)
        val time = FusionTimeline(2_000_000,26_000_000,24_000_000,24_000_000,120.0,120.0,32)
        val data = FloatArray(2*frames) { i ->
            val angle = PI*i/(4*frames)
            (a.pcm[4*rate+i]*cos(angle)+b.pcm[i]*sin(angle)).toFloat()
        }
        val base = FusionOffer(time,data,FusionLayers(0,24000,17000),StemSpan(0,frames,16*rate,true,.6))
        val pair = checkNotNull(StemPair.capture(base,a,b))
        assertEquals(8,pair.pieces.size)
        assertNull(StemMixer.mix(base,pair))
        for (piece in pair.pieces.reversed()) {
            val raw = piece.input()
            val gain = floatArrayOf(.23f,.13f,.64f,0f)
            val parts = Array(4) { lane -> FloatArray(raw.size) { gain[lane]*raw[it] } }
            assertTrue(piece.accept(raw,parts))
        }
        for (deck in listOf(pair.a,pair.b)) {
            val dry = deck.dry()
            val lanes = checkNotNull(deck.aligned())
            var peak = 0f
            var error = 0f
            for (i in dry.indices) {
                val sum = lanes[0][i]+lanes[1][i]+lanes[2][i]+lanes[3][i]
                peak = max(peak,abs(sum-dry[i]))
                if (i in 120 until dry.size-120) error = max(error,abs(lanes[0][i]-dry[i]*.23f))
            }
            assertTrue("residual=$peak",peak<2e-7)
            assertTrue("window ripple=$error",error<1e-4)
        }
        val result = checkNotNull(StemMixer.mix(base,pair))
        assertSame(time,result.offer.time)
        assertTrue("active=${result.changedMs}",result.changedMs in 22_000..24_000)
        assertTrue("dual=${result.dualMs}",result.dualMs in 16_000..24_000)
        assertEquals(data.first(),result.offer.samples.first(),0f)
        assertEquals(data.last(),result.offer.samples.last(),0f)
        assertTrue(result.offer.samples.all { it.isFinite() && abs(it)<=1f })
    }
}
