package com.songguomusic.app.player.fusion

import com.songguomusic.app.ai.StemSignal
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseAuditRegressionTest {

    @Test fun stemPreScalePreventsJniHardClippingWithoutAlteringInRangePcm() {
        assertEquals(1f, stemPreScaleFactor(floatArrayOf(0f, 0.5f, -0.98f, 0.97f)), 1e-6f)
        val overshot = floatArrayOf(0.2f, -1.4f, 0.8f, 1.1f)
        val scale = stemPreScaleFactor(overshot)
        assertEquals(0.98f / 1.4f, scale, 1e-6f)
        assertTrue(overshot.all { abs(it * scale) <= 0.9801f })
        assertEquals(1f, stemPreScaleFactor(floatArrayOf(Float.NaN, 2f)), 1e-6f)
    }

    @Test fun stemWorkerThreadCountStaysBoundedToAvoidContention() {
        assertEquals(2, stemWorkerThreadCount(2))
        assertEquals(2, stemWorkerThreadCount(4))
        assertEquals(3, stemWorkerThreadCount(6))
        assertEquals(4, stemWorkerThreadCount(8))
        assertEquals(4, stemWorkerThreadCount(16))
    }

    @Test fun cubicFusionInterpolationPreservesEndpointsSmoothnessAndClamp() {
        val frames = 16
        val sine = FloatArray(frames * 2) { idx ->
            val f = idx / 2
            sin(f * 0.45).toFloat()
        }
        for (f in 0 until frames - 1) {
            assertEquals(sine[2 * f], interpolateFusionSample(sine, frames, f, 0f, 0), 1e-6f)
            assertEquals(sine[2 * (f + 1)], interpolateFusionSample(sine, frames, f, 1f, 0), 1e-6f)
        }
        val midExpected = sin(5.5 * 0.45).toFloat()
        val midCubic = interpolateFusionSample(sine, frames, 5, 0.5f, 0)
        val midLinear = (sine[10] + sine[12]) * 0.5f
        assertTrue(abs(midCubic - midExpected) < abs(midLinear - midExpected))

        val step = floatArrayOf(-1f, -1f, -1f, -1f, 1f, 1f, 1f, 1f)
        val clamped = interpolateFusionSample(step, 4, 1, 0.75f, 0)
        assertTrue(clamped in -1f..1f)
    }

    @Test fun stemDeckReleasesRawSourceAfterAlignedWhilePreservingDrySum() {
        val frames = StemSignal.INPUT + 2048
        val src = FloatArray(frames * 2) { idx -> sin(idx * 0.01).toFloat() * 0.5f }
        val trace = StemTrace(0, 48_000).apply { direct(0) }
        val deck = checkNotNull(trace.deck(src))
        val dryBefore = deck.dry()
        for (i in deck.starts.indices) {
            val input = deck.input(i)
            val quarter = FloatArray(input.size) { input[it] * 0.25f }
            assertTrue(deck.accept(i, input, Array(4) { quarter.copyOf() }))
        }
        val lanes = checkNotNull(deck.aligned())
        val dryAfter = deck.dry()
        assertEquals(dryBefore.size, dryAfter.size)
        for (i in dryBefore.indices) {
            assertEquals(dryBefore[i], dryAfter[i], 1e-5f)
        }
        assertTrue(lanes[2].size == dryBefore.size)
    }
}
