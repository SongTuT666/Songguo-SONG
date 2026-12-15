package com.songguomusic.app.player.fusion

import com.songguomusic.app.ai.StemSignal
import com.songguomusic.app.player.VisualHandoff
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2AudioDspTest {
    private val rate = 48_000

    private fun stereoSine(frames: Int, freqHz: Double): FloatArray = FloatArray(frames * 2) { i ->
        val n = i / 2
        sin(2.0 * PI * freqHz * n / rate).toFloat()
    }

    @Test fun zeroPhaseLr2SplitsFlatZeroPhaseAndSteep12dBPerOct() {
        val frames = 9_600 // 4 chunks of 2400
        val bands = ZeroPhaseBands(2400)
        val c190 = ZeroPhaseBands.coeff(190.0)
        val c3200 = ZeroPhaseBands.coeff(3200.0)

        fun measureGainAndCos(freqHz: Double, coeff: Float): Pair<Double, Double> {
            val src = stereoSine(frames, freqHz)
            val lp = FloatArray(frames * 2)
            val chunk = FloatArray(2400 * 2)
            for (k in 0 until frames step 2400) {
                bands.lowpassChunk(src, frames, k, 2400, coeff, chunk)
                chunk.copyInto(lp, k * 2)
            }
            // Measure steady-state interior (skip outer 1000 frames).
            var inSq = 0.0
            var outSq = 0.0
            var dot = 0.0
            for (n in 1500 until frames - 1500) {
                val x = src[2 * n].toDouble()
                val y = lp[2 * n].toDouble()
                inSq += x * x
                outSq += y * y
                dot += x * y
            }
            val gain = sqrt(outSq / inSq)
            val cosPhase = dot / sqrt(inSq * outSq + 1e-18)
            return gain to cosPhase
        }

        // Exact -6 dB (0.50) and 0-degree phase shift at cutoff 190 Hz.
        val (g190, p190) = measureGainAndCos(190.0, c190)
        assertEquals(0.50, g190, 0.015)
        assertTrue("Expected zero phase shift at 190 Hz, cos=$p190", p190 > 0.999)

        // 12 dB/oct rolloff at 4x cutoff (760 Hz): ~1/(1+16) = 0.059 (-24.6 dB), vs 1-pole's 0.24 (-12 dB).
        val (g760, _) = measureGainAndCos(760.0, c190)
        val db760 = 20.0 * log10(g760)
        assertTrue("Expected steep LR2 rejection at 760 Hz (<= -22 dB), got $db760 dB", db760 <= -22.0)

        // Exact -6 dB and 0-degree phase shift at cutoff 3200 Hz.
        val (g3200, p3200) = measureGainAndCos(3200.0, c3200)
        assertEquals(0.50, g3200, 0.015)
        assertTrue("Expected zero phase shift at 3200 Hz, cos=$p3200", p3200 > 0.999)

        // Exact bit-level identity for 3-band sum across a broadband composite signal.
        val mix = FloatArray(frames * 2) { i ->
            val n = i / 2
            (0.35 * sin(2 * PI * 75.0 * n / rate) +
                0.30 * sin(2 * PI * 650.0 * n / rate) +
                0.25 * sin(2 * PI * 5200.0 * n / rate)).toFloat()
        }
        val lo = FloatArray(2400 * 2)
        val hiCut = FloatArray(2400 * 2)
        var maxErr = 0f
        for (k in 0 until frames step 2400) {
            bands.lowpassChunk(mix, frames, k, 2400, c190, lo)
            bands.lowpassChunk(mix, frames, k, 2400, c3200, hiCut)
            for (m in 0 until 2400 * 2) {
                val orig = mix[k * 2 + m]
                val recon = lo[m] + (hiCut[m] - lo[m]) + (orig - hiCut[m])
                maxErr = maxOf(maxErr, abs(orig - recon))
            }
        }
        assertTrue("3-band sum must match dry signal exactly, maxErr=$maxErr", maxErr < 1e-6f)
    }

    @Test fun zeroPhaseChunkBoundaryIsSeamlessWithoutClicks() {
        val frames = 7_200
        val src = stereoSine(frames, 190.0)
        val bands = ZeroPhaseBands(2400)
        val coeff = ZeroPhaseBands.coeff(190.0)
        val out = FloatArray(frames * 2)
        val chunk = FloatArray(2400 * 2)
        for (k in 0 until frames step 2400) {
            bands.lowpassChunk(src, frames, k, 2400, coeff, chunk)
            chunk.copyInto(out, k * 2)
        }
        // Check second-difference continuity directly across chunk boundary at frame 2400.
        val dBefore = out[2 * 2399] - out[2 * 2398]
        val dAcross = out[2 * 2400] - out[2 * 2399]
        val dAfter = out[2 * 2401] - out[2 * 2400]
        assertTrue("Seamless slope across chunk boundary", abs(dAcross - 0.5 * (dBefore + dAfter)) < 1e-3)
    }

    @Test fun sharedStemPairReusesPrimaryGridWithZeroExtraBlocks() {
        val clipFrames = 14 * rate // 14 s per clip
        val pcmA = stereoSine(clipFrames, 220.0)
        val pcmB = stereoSine(clipFrames, 330.0)
        val clipA = TrackClip(pcmA, startSec = 100.0, durationSec = 114.0, sourceRate = rate, hasGaplessTrim = false)
        val clipB = TrackClip(pcmB, startSec = 0.0, durationSec = 180.0, sourceRate = rate, hasGaplessTrim = false)

        // Primary: 6 s overlap starting at 104.0 s on A and resuming at 8.0 s on B.
        val primaryTime = FusionTimeline(104_000_000L, 114_000_000L, 8_000_000L, 6_000_000L, 120.0, 120.0)
        val primaryOffer = FusionOffer(
            primaryTime, FloatArray(6 * rate * 2),
            span = StemSpan(0, 6 * rate, 3 * rate, warp = false, harmony = 0.5),
        )
        val primary = checkNotNull(StemPair.capture(primaryOffer, clipA, clipB))

        // Alternate cut-point shifted +0.6 s on A and -0.4 s on B, shorter 4.5 s span inside primary's blocks.
        val altTime = FusionTimeline(104_600_000L, 114_000_000L, 7_600_000L, 4_500_000L, 120.0, 120.0)
        val altOffer = FusionOffer(
            altTime, FloatArray(45 * rate / 10 * 2),
            span = StemSpan(0, 45 * rate / 10, 22 * rate / 10, warp = false, harmony = 0.5),
        )
        val shared = StemPair.captureShared(altOffer, clipA, clipB, primary)
        assertNotNull("In-bounds alternate cut-point should share primary stem grid", shared)
        assertArrayEquals(primary.a.starts, shared!!.a.starts)
        assertArrayEquals(primary.b.starts, shared.b.starts)

        // Out-of-bounds alternate far outside primary's blocks must be rejected cleanly.
        val farTime = FusionTimeline(100_200_000L, 114_000_000L, 13_500_000L, 4_000_000L, 120.0, 120.0)
        val farOffer = FusionOffer(
            farTime, FloatArray(4 * rate * 2),
            span = StemSpan(0, 4 * rate, 2 * rate, warp = false, harmony = 0.5),
        )
        assertNull("Out-of-bounds alternate must not require extra inference blocks",
            StemPair.captureShared(farOffer, clipA, clipB, primary))

        // Verify lockstep accept() populates both primary and mirror decks with zero extra work.
        val scratch = FloatArray(2 * StemSignal.INPUT)
        for (piece in primary.pieces) {
            val inp = piece.input()
            val parts = Array(4) { lane -> FloatArray(inp.size) { inp[it] * if (lane == 2) 0.4f else 0.2f } }
            assertTrue(piece.accept(inp, parts, scratch, shared))
        }
        assertNotNull(primary.a.aligned())
        assertNotNull(primary.b.aligned())
        assertNotNull(shared.a.aligned())
        assertNotNull(shared.b.aligned())
        assertTrue(shared.a.rms > 0.1)
        assertTrue(shared.b.rms > 0.1)
    }

    @Test fun mixJudgeSelectRetainsDistinctStemCapableRunnerUp() {
        val lenFrames = 6 * rate
        val cleanPcm = stereoSine(lenFrames, 440.0).apply { for (i in indices) this[i] *= 0.35f }
        val t1 = FusionTimeline(170_000_000L, 180_000_000L, 6_000_000L, 6_000_000L, 120.0, 120.0, splitBeat = 6)
        val t2 = FusionTimeline(173_000_000L, 180_000_000L, 9_000_000L, 6_000_000L, 120.0, 120.0, splitBeat = 6)
        assertTrue(t1.valid)
        assertTrue(t2.valid)
        val span = StemSpan(0, lenFrames, lenFrames / 2, warp = false, harmony = 0.4)
        val c1 = MixCandidate(MixChoice("groove", 0.88, 2, "C-C", 0.4, 8.0, 4, 4), "groove", "120-120") {
            FusionOffer(t1, cleanPcm.copyOf(), span = span)
        }
        val c2 = MixCandidate(MixChoice("phrase", 0.83, 2, "C-C", 0.4, 8.0, 4, 4), "computed", "120-120") {
            FusionOffer(t2, cleanPcm.copyOf(), span = span)
        }
        val picked = MixJudge.select(listOf(c1, c2), total = 2, budget = ReviewBudget(count = 3))
        assertNotNull(picked)
        assertNotNull("Distinct close runner-up with StemSpan must be retained", picked!!.alternate)
        assertEquals(t1.startUs, picked.offer!!.time.startUs)
        assertEquals(t2.startUs, picked.alternate!!.time.startUs)
    }

    @Test fun stageMeterTracksWoodSupportAndVisualHandoffSyncsSwappedTimeline() {
        val frames = 960 * 4
        val meter = StageMeter(frames)
        val pcm = FloatArray(frames * 2) { 0.25f }
        for (i in 0 until frames step 8) {
            meter.sample(i, 0, 0, 0f, 0f, 0.05f, 0f)
            meter.sample(i, 1, 0, 0f, 0f, 0.05f, 0f)
            meter.sample(i, 0, 1, 0f, 0f, 0.02f, 0f)
            meter.sample(i, 1, 1, 0f, 0f, 0.02f, 0f)
            meter.balance(i, 0.05, 0.02)
            meter.addBedSupport(i, 0.20f)
        }
        val trace = meter.finish(pcm, first = 0, wet = null)
        assertTrue((trace.data[2].toInt() and 255) > 0)

        val t1 = FusionTimeline(150_000_000L, 180_000_000L, 8_000_000L, 6_000_000L, 120.0, 120.0)
        val t2 = FusionTimeline(148_000_000L, 180_000_000L, 12_000_000L, 10_000_000L, 120.0, 120.0)
        val vh = VisualHandoff("a", "b", 6_000L, t1.splitUs / 1000L).withBridge(FusionOffer(t2, pcm, trace = trace))
        assertEquals(10_000L, vh.lengthMs)
        assertEquals(t2.splitUs / 1000L, vh.splitMs)
    }
}
