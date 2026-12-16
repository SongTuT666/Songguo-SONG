package com.songguomusic.app.visual.emily

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class PlayerVocalLightTest {
    // Synthetic channel tuples exercise invariants, never score acoustic performance.
    private val soft = intArrayOf(60, 50, 82, 151, 22, 40, 162, 239)
    private val loud = intArrayOf(95, 61, 95, 200, 71, 74, 206, 237)
    private val wash = intArrayOf(173, 30, 146, 183, 33, 173, 199, 190)
    private fun stage(n: Int, frame: (Int) -> IntArray) = ByteArray(n * 8) { frame(it / 8)[it % 8].toByte() }

    private fun phrase(level: Int, frame: Int): IntArray {
        // Two independent envelopes. Constant channel tuples cannot exercise
        // the distinction between a singing lead and a ringing instrument.
        val v = (.6 * (9 * sin(.26 * frame) + 8 * sin(.47 * frame))).roundToInt()
        val beat = (24 * sin(.5 * frame) + 12 * cos(.34 * frame)).roundToInt()
        return intArrayOf(level - 83 + beat, level - 70 + beat / 2, level - 50 + v + beat,
            level + v, level - 96 + beat, level - 108 + beat, level + v + 9, 214 + beat)
    }

    @Test fun rejectMalformedAndMismatchedData() {
        for (n in listOf(0, 1, 7, 9, StageCurveCache.MAX_BYTES + 8))
            assertNull(PlayerVocalLight.fromStage(ByteArray(n), 20L))
        assertNull(PlayerVocalLight.fromStage(stage(100) { soft }, 3500L))
        assertNull(PlayerVocalLight.fromStage(stage(100) { soft }, 0L))
    }

    @Test fun leadRetainsGradationAndPercussionOnlyApproachesNeutral() {
        val bytes = stage(530) { when (it) {
            in 0..99 -> phrase(151, it)
            in 100..179, in 400..529 -> phrase(200, it)
            else -> wash
        } }
        val lamp = requireNotNull(PlayerVocalLight.fromStage(bytes, 10600L))
        assertTrue(lamp.light(750.0) < .95f)
        assertTrue(lamp.light(2440.0) > 1.08f)
        assertTrue(lamp.light(9510.0) > 1.08f)
        assertTrue(abs(lamp.curve.light(5110.0) - 1f) > .025f)
        for (ms in 4400..7420 step 5) assertEquals(1f, lamp.light(ms.toDouble()), 0f)
        val seek = lamp.light(3731.5)
        lamp.light(6961.5)
        assertEquals(seek, lamp.light(3731.5), 0f)
    }

    @Test fun suppressingUncertainLightNeverChangesAlignmentEvidenceOrStrengthensAHit() {
        val data = stage(631) { when (it % 157) {
            in 0..19 -> loud
            in 20..58 -> soft
            else -> wash
        } }
        val snapshot = data.copyOf()
        val old = requireNotNull(SongVocalCurve.fromStage(data, 12620))
        val lamp = requireNotNull(PlayerVocalLight.fromStage(data, 12620))
        assertArrayEquals(snapshot, data)
        data.fill(0)
        var partial = false
        for (ms in 0 until 12620) {
            val t = ms + .125
            assertEquals(old.level(t), lamp.curve.level(t), 0f)
            assertEquals(old.light(t), lamp.curve.light(t), 0f)
            val gain = lamp.light(t)
            val oldGain = old.light(t)
            assertTrue(gain in minOf(oldGain, 1f)..maxOf(oldGain, 1f))
            if (gain != 1f && gain != oldGain) partial = true
            if (ms > 0) assertTrue(abs(gain - lamp.light(t - 1.0)) < .004f)
        }
        assertTrue(partial)
    }

    @Test fun shortWindowsAndLastFrameAreBounded() {
        for (n in listOf(1, 2, 5, 11, 12, 21, 42, 43, 44, StageCurveCache.MAX_BYTES / 8)) {
            val unchanged = stage(n) { loud }
            val original = requireNotNull(SongVocalCurve.fromStage(unchanged, n * 20L))
            val lamp = requireNotNull(PlayerVocalLight.fromStage(unchanged, n * 20L))
            for (t in listOf(Double.NaN, Double.NEGATIVE_INFINITY, -1.0, n * 20.0, Double.POSITIVE_INFINITY)) {
                assertEquals(1f, lamp.light(t), 0f)
            }
            for (t in listOf(0.0, 5.0, 10.0, n * 20.0 - .001)) {
                assertEquals(original.light(t), lamp.curve.light(t), 0f)
                // With no variation at all across any source, remain at the original ink.
                assertEquals(1f, lamp.light(t), 0f)
            }
        }
    }

    @Test fun vowelCanContinueOnlyFromAnIndependentOnsetInTheSameRecording() {
        val tail = LyricVowelTail()
        fun weight(i: Int, score: Float = 0f, movement: Float = 5f, level: Float = 178f) =
            tail.weight(i, score, 1f, movement, 109f, level, 27f, -25f, 1f, 245f)
        assertEquals(0f, weight(0), 0f)
        assertEquals(0f, weight(1, score = 10f), 0f)
        assertEquals(1f, weight(2, score = 9f, movement = 27f), 0f)
        for (i in 3..130) assertEquals(1f, weight(i), 0f)
        assertEquals(.5f, weight(152), 1e-6f)
        assertEquals(0f, weight(172), 0f)
        assertEquals(0f, weight(179, score = 10f), 0f)
        assertEquals(1f, weight(189, score = 10f, movement = 26f), 0f)
        assertEquals(0f, weight(190, level = 150f), 0f)
    }

    @Test fun aDrumInterruptionCannotReactivateThePreviousVowel() {
        for (interruption in 0..2) {
            val tail = LyricVowelTail()
            fun next(i: Int, separation: Float = 114f, gap: Float = 28f,
                     change: Float = 1f, score: Float = 0f) =
                tail.weight(i, score, 1f, 20f, separation, 184f, gap, -26f, change, 248f)
            assertEquals(1f, next(0, score = 8f), 0f)
            assertEquals(1f, next(1), 0f)
            val interrupted = when (interruption) {
                0 -> next(2, separation = 50f)
                1 -> next(2, gap = 68f)
                else -> next(2, change = 8f)
            }
            assertEquals(0f, interrupted, 0f)
            assertEquals(0f, next(3), 0f)
            assertEquals(1f, next(4, score = 8f), 0f)
        }
    }

    @Test fun steadyMetallicResidualDoesNotBorrowTheLastVowel() {
        val tail = LyricVowelTail()
        assertEquals(1f, tail.weight(0, 9f, 1f, 25f, 107f, 179f, 2f, 70f, 1f, 245f), 0f)
        for (i in 1..120) {
            assertEquals(0f, tail.weight(i, 2f, 1f, 6f, 130f, 172f, 7f, 35f, 1f, 245f), 0f)
        }
    }

    @Test fun sustainedNotesNeedSupportOnBothSidesAndNeverEraseARealBreak() {
        for (gap in listOf(1, 3, 99, 100, 101, 250)) {
            val weights = FloatArray(gap + 10)
            weights[3] = .8f
            weights[4 + gap] = .6f
            VocalLightConfidence.sustain(weights)
            assertEquals(.8f, weights[3], 0f)
            assertEquals(.6f, weights[4 + gap], 0f)
            for (i in weights.indices) {
                if (i < 3 || i > 4 + gap) assertEquals(0f, weights[i], 0f)
                if (i in 4 until 4 + gap) assertEquals(if (gap <= 100) .6f else 0f, weights[i], 0f)
            }
        }
    }

    @Test fun confidenceIsIdenticalToTheNaiveSlidingExtremaAtBothEdges() {
        for (n in listOf(1, 2, 3, 37, 100, 101, 140, 601)) {
            val raw = FloatArray(n) { ((it * 9767L + 73) % 3571).toFloat() / 3571f }
            val actual = raw.copyOf()
            VocalLightConfidence.sustain(actual)
            for (i in raw.indices) {
                var expected = 1f
                for (start in i - 100..i) {
                    var upper = 0f
                    for (j in maxOf(start, 0)..minOf(start + 100, n - 1)) upper = maxOf(upper, raw[j])
                    expected = minOf(expected, upper)
                }
                assertEquals(expected, actual[i], 0f)
            }
        }
    }
}
