package com.songguomusic.app.visual.emily

import kotlin.math.abs

/**
 * Distinguish sustained percussion from singing using the existing 50 Hz estimates.
 * This calibration only vetoes optical changes. It is never used to seek, align
 * words, select a singer, make a mix decision or infer whether a line is active.
 *
 * Private worker scratch. Six cumulative sums over the latest 32 frames and a
 * 55-frame ring avoid a song-sized feature matrix or a second audio decode.
 */
internal class VocalLightConfidence private constructor() {
    private val prefix = IntArray(32 * SIGNALS)
    private val ring = IntArray(WINDOW * CHANNELS)
    private val sums = IntArray(CHANNELS)
    private var cursor = 0

    private fun put(i: Int, value: Int) {
        sums[i] += value - ring[cursor]
        ring[cursor++] = value
    }

    // For each signal keep its change per frame, local variation (5 vs 19
    // frames) and upward movement between two 7-frame means. All three are
    // computed with integer sums. Normalization is folded into the weights.
    private fun movement(t: Int) {
        val now = (t and 31) * SIGNALS
        val last = ((t - 1) and 31) * SIGNALS
        val before = ((t - 2) and 31) * SIGNALS
        val lo = ((t - 10) and 31) * SIGNALS
        val hi = ((t + 9) and 31) * SIGNALS
        val left = ((t - 3) and 31) * SIGNALS
        val right = ((t + 2) and 31) * SIGNALS
        for (j in 0 until SIGNALS) {
            put(9 + j, abs(prefix[now + j] - 2 * prefix[last + j] + prefix[before + j]))
        }
        for (j in 0 until SIGNALS) {
            val short = prefix[right + j] - prefix[left + j]
            val long = prefix[hi + j] - prefix[lo + j]
            put(15 + j, abs(19 * short - 5 * long))
        }
        for (j in 0 until SIGNALS) {
            val later = prefix[hi + j] - prefix[right + j]
            val earlier = prefix[left + j] - prefix[lo + j]
            put(21 + j, (later - earlier).coerceAtLeast(0))
        }
    }

    private fun evaluate(data: ByteArray): FloatArray {
        val n = data.size / 8
        val score = FloatArray(n)
        fun sample(index: Int) = data[index].toInt() and 255
        // Extrapolate only the end samples. No reflection or wrap across songs.
        for (t in -RADIUS - 9 until n + RADIUS + 9) {
            val p = t.coerceIn(0, n - 1) * 8
            val voice = sample(p + 3)
            val mix = sample(p + 6)
            val at = (t and 31) * SIGNALS
            val prev = ((t - 1) and 31) * SIGNALS
            prefix[at] = prefix[prev] + mix
            prefix[at + 1] = prefix[prev + 1] + voice
            prefix[at + 2] = prefix[prev + 2] + voice - sample(p)
            prefix[at + 3] = prefix[prev + 3] + voice - sample(p + 2)
            prefix[at + 4] = prefix[prev + 4] + voice - sample(p + 1)
            prefix[at + 5] = prefix[prev + 5] + voice - mix

            val row = t - 9
            if (row < -RADIUS) continue
            val offset = row.coerceIn(0, n - 1) * 8
            val v = sample(offset + 3)
            val d = sample(offset)
            val m = sample(offset + 6)
            val a = sample(offset + 2)
            put(0, v - m)
            put(1, d - m)
            put(2, a - m)
            put(3, sample(offset + 1) - m)
            put(4, d - sample(offset + 5))
            put(5, d - sample(offset + 4))
            put(6, v - d)
            put(7, v - a)
            put(8, sample(offset + 7))
            movement(row)
            if (cursor == ring.size) cursor = 0
            if (row >= RADIUS) score[row - RADIUS] = VocalLightCalibration.score(sums)
        }
        return score
    }

    internal companion object {
        private const val SIGNALS = 6
        private const val CHANNELS = 27
        private const val RADIUS = 27
        private const val WINDOW = 2 * RADIUS + 1

        fun estimates(data: ByteArray): FloatArray = VocalLightConfidence().evaluate(data)

        /**
         * Close confidence dips up to two seconds only if supported on BOTH
         * sides. At an open edge or a longer break the decline stays intact.
         * Two sliding extrema, O(frames). The current vocal level and lyric
         * timing remain independent, including inside a sustained vowel.
         */
        fun sustain(confidence: FloatArray) {
            val count = confidence.size
            if (count < 3) return
            val width = 100
            val upper = FloatArray(count + width)
            val queue = IntArray(upper.size)
            var first = 0
            var end = 0
            for (i in upper.indices) {
                if (end > first && queue[first] < i - width) first++
                if (i < count) {
                    while (end > first && confidence[queue[end - 1]] <= confidence[i]) end--
                    queue[end++] = i
                }
                upper[i] = confidence[queue[first]]
            }
            first = 0
            end = 0
            for (i in upper.indices) {
                if (end > first && queue[first] < i - width) first++
                while (end > first && upper[queue[end - 1]] >= upper[i]) end--
                queue[end++] = i
                if (i >= width) confidence[i - width] = upper[queue[first]]
            }
        }
    }
}
