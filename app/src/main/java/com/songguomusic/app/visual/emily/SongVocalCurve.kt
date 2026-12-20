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
    private val sharpEnvelope: FloatArray,
    private val onsetStrength: FloatArray,
) {
    val durationMs get() = lights.size * 20L
    fun light(positionMs: Double): Float = sample(lights, positionMs, 1f)
    /** Smoothed vocal evidence only. This is not a probability of a sung word. */
    fun level(positionMs: Double): Float = sample(envelope, positionMs, 0f)
    /** Crisp 50 Hz vocal presence with minimal smoothing (~25 ms) for onset/release boundary precision. */
    fun rawLevel(positionMs: Double): Float = sample(sharpEnvelope, positionMs, 0f)
    /** 50 Hz syllable attack strength derived from unsmoothed vocal dB rise and dip-to-peak contrast. */
    fun onset(positionMs: Double): Float = sample(onsetStrength, positionMs, 0f)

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

        private fun smoothLightly(values: FloatArray) {
            for (i in 1..values.lastIndex) values[i] += .22f * (values[i - 1] - values[i])
            for (i in values.lastIndex - 1 downTo 0) values[i] += .22f * (values[i + 1] - values[i])
        }

        fun fromStage(data: ByteArray, expectedDurationMs: Long): SongVocalCurve? {
            val n = data.size / 8
            if (n < 1 || data.size % 8 != 0 || data.size > StageCurveCache.MAX_BYTES ||
                expectedDurationMs <= 0 || abs(expectedDurationMs - n * 20L) >= 1500) return null
            val energy = FloatArray(n)
            val lights = FloatArray(n)
            val voiceRaw = IntArray(n)
            val histogram = IntArray(256)
            fun raw(t: Int, channel: Int) = data[t * 8 + channel].toInt() and 255
            var supported = 0
            var voicePower = 0.0
            var mixPower = 0.0
            for (t in 0 until n) {
                val voice = raw(t, 3)
                voiceRaw[t] = voice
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
            if (supported < 12 || depth == 0f) {
                return SongVocalCurve(FloatArray(n) { 1f }, FloatArray(n), FloatArray(n), FloatArray(n))
            }
            var sum = 0
            var upper = 0
            while (upper < 255 && sum < supported * .90f) { sum += histogram[upper]; upper++ }
            upper = upper.coerceIn(155, 230)
            val envelope = FloatArray(n)
            val sharpEnvelope = FloatArray(n)
            val onsetStrength = FloatArray(n)
            for (t in 0 until n) {
                val voice = voiceRaw[t]
                var reliability = 0f
                // Reject hits narrower than three frames, independent of height.
                for (j in maxOf(0,t-2)..minOf(n-1,t+2)) reliability += energy[j]
                val support = gate((reliability - 2f) / 2.5f) * energy[t] * depth
                val dynamic = gate((voice - upper + 54) / 54f)
                lights[t] = 1f + support * (-.18f + .34f * dynamic)
                val rawEnv = support * gate((voice - upper + 84) / 84f)
                envelope[t] = rawEnv
                sharpEnvelope[t] = rawEnv

                // Unsmoothed vocal syllable attack: detect consonant-dip -> vowel-rise in 3 units/dB
                // plus fresh vocal entry from quiet floor, gated by percussion-filtered vocal dominance.
                val prev1 = if (t >= 1) voiceRaw[t - 1] else voice
                val prev2 = if (t >= 2) voiceRaw[t - 2] else prev1
                val next1 = if (t + 1 < n) voiceRaw[t + 1] else voice
                val floorBefore = minOf(prev1, prev2)
                val peakNow = maxOf(voice, next1)
                val dbRise = (peakNow - floorBefore).coerceAtLeast(0).toFloat()
                val prevEnergy = if (t >= 1) energy[t - 1] else 0f
                val entryBoost = gate((energy[t] - prevEnergy - 0.14f) / 0.36f)
                val dipRise = gate((dbRise - 4f) / 16f)
                val vocalGate = gate((energy[t] - 0.14f) / 0.42f) * depth
                onsetStrength[t] = (maxOf(dipRise, entryBoost * 0.92f) * vocalGate).coerceIn(0f, 1f)
            }
            smooth(lights)
            smooth(envelope)
            smoothLightly(sharpEnvelope)
            return SongVocalCurve(lights, envelope, sharpEnvelope, onsetStrength)
        }
    }
}

