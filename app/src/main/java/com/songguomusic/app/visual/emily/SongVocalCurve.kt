package com.songguomusic.app.visual.emily

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 50 Hz estimates of source power, never word boundaries. Build on the worker.
 * All operations on a draw frame are bounded, stateless interpolations, also
 * for backwards seeks. A value of 1 means ordinary, unmodulated lyric light.
 */
class SongVocalCurve private constructor(
    private val lights: FloatArray,
    private val envelope: FloatArray,
) {
    val durationMs get() = lights.size * 20L
    fun light(positionMs: Double): Float = sample(lights, positionMs, 1f)
    /** Smoothed vocal evidence only. This is not a probability of a sung word. */
    fun level(positionMs: Double): Float = sample(envelope, positionMs, 0f)

    private fun sample(values: FloatArray, ms: Double, fallback: Float): Float {
        if (!ms.isFinite() || ms < 0.0 || ms >= durationMs) return fallback
        // The STFT windows are centred on the middle of each 20 ms interval.
        val frame = (ms * .05 - .5).coerceAtLeast(0.0)
        val left = frame.toInt()
        val right = (left + 1).coerceAtMost(values.lastIndex)
        return values[left] + (values[right] - values[left]) * (frame - left).toFloat()
    }

    internal companion object {
        private val power = DoubleArray(256) { if (it == 0) 0.0 else 10.0.pow((it - 255) / 30.0) }

        private fun gate(v: Float): Float {
            val x = v.coerceIn(0f, 1f)
            return x * x * (3f - 2f * x)
        }

        private fun smooth(values: FloatArray) {
            // Symmetric, unlike a delayed meter. A smooth release survives a
            // brief consonant gap and cannot pull the timing mask backward.
            for (i in 1..values.lastIndex) values[i] += .78f * (values[i-1] - values[i])
            for (i in values.lastIndex-1 downTo 0) values[i] += .78f * (values[i+1] - values[i])
        }

        fun fromStage(data: ByteArray, expectedDurationMs: Long): SongVocalCurve? {
            val n = data.size / 8
            if (n < 1 || data.size % 8 != 0 || data.size > StageCurveCache.MAX_BYTES ||
                expectedDurationMs <= 0 || abs(expectedDurationMs - n * 20L) >= 1500) return null
            val energy = FloatArray(n)
            val lights = FloatArray(n)
            val histogram = IntArray(256)
            fun raw(t: Int, channel: Int) = data[t * 8 + channel].toInt() and 255
            var supported = 0
            var voicePower = 0.0
            var mixPower = 0.0
            for (t in 0 until n) {
                val voice = raw(t, 3)
                val mix = raw(t, 6)
                voicePower += power[voice]
                mixPower += power[mix]
                val percussion = maxOf(raw(t, 0), raw(t, 5))
                // 3 units/dB. Resolve weak leakage and percussion dominance
                // conservatively. The last byte is mask concentration for all
                // sources, not a vocal confidence score.
                val strength = gate((voice-75)/48f) * gate((voice-mix+74)/48f) *
                    gate((voice-percussion+54)/42f)
                energy[t] = strength
                if (strength > .4f) { histogram[voice]++; supported++ }
            }
            // A per-song percentile alone would promote small instrumental
            // leaks to a lead. Reduce control depth below 1/4 RMS, and leave
            // the original light unchanged below 8% of the recorded mix.
            val share = sqrt(voicePower / maxOf(mixPower, 1e-10)).toFloat()
            val depth = gate((share - .08f) / .17f)
            if (supported < 12 || depth == 0f) return SongVocalCurve(FloatArray(n) { 1f }, FloatArray(n))
            var sum = 0
            var upper = 0
            while (upper < 255 && sum < supported * .90f) { sum += histogram[upper]; upper++ }
            upper = upper.coerceIn(155, 230)
            val envelope = FloatArray(n)
            for (t in 0 until n) {
                val voice = raw(t, 3)
                var reliability = 0f
                // Reject hits narrower than three frames, independent of height.
                for (j in maxOf(0,t-2)..minOf(n-1,t+2)) reliability += energy[j]
                val support = gate((reliability - 2f) / 2.5f) * energy[t] * depth
                val dynamic = gate((voice - upper + 54) / 54f)
                lights[t] = 1f + support * (-.18f + .34f * dynamic)
                envelope[t] = support * gate((voice - upper + 84) / 84f)
            }
            smooth(lights)
            smooth(envelope)
            return SongVocalCurve(lights, envelope)
        }
    }
}

