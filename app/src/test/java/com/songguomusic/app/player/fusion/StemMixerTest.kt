package com.songguomusic.app.player.fusion

import com.songguomusic.app.ai.StemSignal
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class StemMixerTest {
    private val fs = 48_000
    private fun track(frequency: Double): TrackClip {
        val data = FloatArray(fs*10*2) { k ->
            val t = (k/2).toDouble()/fs
            val x = .15*sin(2*PI*frequency*t + .25*(k%2))
            (x + .02*sin(2*PI*110*t)).toFloat()
        }
        return TrackClip(data,0.0,10.0,48_000,false)
    }
    private fun base(a: TrackClip, b: TrackClip, warp: Boolean): FusionOffer {
        val time = FusionTimeline(6_000_000,10_000_000,4_000_000,4_000_000,120.0,120.0,4)
        val data = FloatArray(8*fs) { i ->
            val t = 0.5*PI*i/(fs*8)
            (a.pcm[2*fs*6 + i]*cos(t) + b.pcm[i]*sin(t)).toFloat()
        }
        return FusionOffer(time, data, FusionLayers(500,3500,2900),
            StemSpan(fs/2,7*fs/2,2*fs,warp,0.0))
    }
    private fun lanes(x: FloatArray) = Array(4) { lane ->
        FloatArray(x.size) { i -> x[i] * ((1 shl lane)/15f) }
    }

    @Test fun projectionUsesBothChannelsAndOneTrace() {
        val trace = StemTrace(5,3)
        trace.block(5,15,1,1,null)
        trace.block(6,23,1,1,floatArrayOf(.25f))
        trace.block(7,17,1,1,null)
        val signal = FloatArray(60) { it.toFloat() }
        assertArrayEquals(floatArrayOf(30f,31f,35.5f,36.5f,34f,35f), trace.project(signal,0), 0f)
    }

    @Test fun noSpanOrInsufficientSourceNeverSubstitutesSilence() {
        val track = track(200.0)
        val offer = base(track,track,false)
        assertNull(StemPair.capture(FusionOffer(offer.time,offer.samples),track,track))
        assertNull(StemTrace(0,200).deck(FloatArray(StemSignal.INPUT)))
        val pair = checkNotNull(StemPair.capture(offer,track,track))
        val raw = pair.a.input(0)
        val damaged = lanes(raw)
        damaged.forEach { lane -> lane.indices.forEach { lane[it] *= .02f } }
        assertFalse(pair.a.accept(0,raw,damaged))
        assertNull(pair.a.aligned())
    }

    @Test fun alignedDeckExactlyReconstructsDryInputIncludingHighBand() {
        val a = track(23000.0)
        val b = track(440.0)
        val pair = checkNotNull(StemPair.capture(base(a,b,true),a,b))
        for (deck in listOf(pair.a,pair.b)) {
            val raw = deck.input(0)
            assertTrue(deck.accept(0,raw,lanes(raw)))
            val wet = checkNotNull(deck.aligned())
            val dry = deck.dry()
            var worst = 0f
            for (i in dry.indices) {
                val sum = wet[0][i]+wet[1][i]+wet[2][i]+wet[3][i]
                worst = max(worst,abs(sum-dry[i]))
            }
            assertTrue("max error $worst", worst < 1e-6f)
        }
    }

    @Test fun acceptedMixIsNewAudioAndPreservesTimelineAndBothDryHandles() {
        val a = track(220.0)
        val b = track(330.0)
        val offer = base(a,b,false)
        val saved = offer.samples.copyOf()
        val pair = checkNotNull(StemPair.capture(offer,a,b))
        for (piece in pair.pieces) {
            val input=piece.input()
            assertTrue(piece.accept(input,lanes(input)))
        }
        val result = checkNotNull(StemMixer.mix(offer,pair))
        assertSame(offer.time,result.offer.time)
        val trace = checkNotNull(result.offer.trace)
        assertEquals(pair.first/48,trace.firstMs)
        assertEquals((pair.count+959)/960*8,trace.data.size)
        assertTrue(StageTrace.valid(trace.firstMs, trace.data.size, result.offer.samples.size))
        assertTrue(trace.data.indices.any { it%8==6 && trace.data[it].toInt()!=0 })
        assertTrue(result.changedMs in 2400..3000)
        assertArrayEquals(saved,offer.samples,0f)
        val out = result.offer.samples
        assertEquals(saved.size,out.size)
        assertTrue(out.all { it in -1f..1f })
        assertTrue(out.indices.any { abs(out[it]-saved[it]) > .0002f })
        assertTrue((0 until 2*pair.first).all { out[it] == saved[it] })
        assertTrue((2*(pair.first+pair.count) until out.size).all { out[it] == saved[it] })
    }

    @Test fun croppedStemDeckMatchesUncroppedSegmentAndDryProjectionBitForBit() {
        // 56 s clip where only a 10 s bridge near the end is needed.
        val totalFrames = fs * 56
        val pcm = FloatArray(totalFrames * 2) { i ->
            val t = (i / 2).toDouble() / fs
            (.22 * sin(2 * PI * 310.0 * t + .15 * (i % 2)) + .07 * cos(2 * PI * 93.0 * t)).toFloat()
        }
        val start = fs * 40
        val count = fs * 6
        val trace = StemTrace(0, count).apply { direct(start) }
        val cropped = checkNotNull(trace.deck(pcm))
        val uncropped = StemDeck(trace, pcm, cropped.starts, sourceBase = 0)
        assertArrayEquals(uncropped.dry(), cropped.dry(), 0f)
        for (idx in cropped.starts.indices) {
            assertArrayEquals(uncropped.input(idx), cropped.input(idx), 0f)
        }
    }

    @Test fun kickDuckingFollowsDrumHandoffRatherThanLaterBassHandoff() {
        // Build 12 s bridge with aligned 75 Hz kicks every 0.5 s on both decks.
        val frames = fs * 12
        val beat = fs / 2
        fun kicks(): FloatArray {
            val out = FloatArray(frames * 2)
            for (k in 1 until 23) {
                val at = k * beat
                for (i in 0 until minOf(fs / 8, frames - at)) {
                    val t = i.toDouble() / fs
                    val v = (.50 * sin(2 * PI * 75.0 * t) * exp(-t / 0.042)).toFloat()
                    out[2 * (at + i)] += v
                    out[2 * (at + i) + 1] += v
                }
            }
            return out
        }
        fun pad(hz: Double) = FloatArray(frames * 2) { i -> (.08 * sin(2 * PI * hz * (i / 2) / fs)).toFloat() }
        val pcmA = arrayOf(kicks(), pad(82.0), pad(330.0), FloatArray(frames * 2))
        val pcmB = arrayOf(kicks(), pad(110.0), pad(440.0), FloatArray(frames * 2))
        val baseSamples = FloatArray(frames * 2) { i -> ((pcmA[0][i] + pcmA[2][i] + pcmB[0][i] + pcmB[2][i]) * .45f) }
        val time = FusionTimeline(10_000_000L, 22_000_000L, 12_000_000L, 12_000_000L, 120.0, 120.0, 16)
        val offer = FusionOffer(time, baseSamples, FusionLayers(0, 12_000, 10_000), StemSpan(0, frames, 8 * fs, true, .7))
        fun deck() = StemDeck(StemTrace(0, frames), FloatArray(0), intArrayOf())
        val pair = StemPair(0, frames, 8 * fs, beat, .7, deck(), deck())
        val score = PartScore(offer, pair, StemMixer.Deck(pcmA, .18), StemMixer.Deck(pcmB, .18))
        // Drum switches at beat 8 (4.0 s), bass switches much later at beat 16 (8.0 s).
        val plan = PartScore.Plan(PartScore.Style.BACKING, 2 * fs, 4 * fs, 8 * fs, 4 * fs, 8 * fs, .4, false)
        val rendered = PartRender(score).render(plan, FloatArray(baseSamples.size)).samples
        // Measure low-band kick peak at 6.0 s (strictly between drum=4.0 s and bass=8.0 s).
        var peak = 0f
        for (i in 6 * fs until 6 * fs + fs / 10) {
            peak = max(peak, abs(rendered[2 * i]))
        }
        assertTrue("active B kick between drum and bass must not be crushed to 5%: peak=$peak", peak > .25f)
    }
}
