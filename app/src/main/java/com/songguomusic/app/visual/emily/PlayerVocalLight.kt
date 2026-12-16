package com.songguomusic.app.visual.emily

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Optical confidence for the ordinary lyric page only. The same unmodified curve object
 * remains the source of alignment evidence. Never reinterpret a percussion transient as
 * a word, or a low confidence value as an instruction to darken the ink.
 */
internal class PlayerVocalLight private constructor(
    val curve: SongVocalCurve,
    private val confidence: ByteArray,
) {
    fun light(positionMs: Double): Float {
        val value = curve.light(positionMs)
        if (value == 1f) return 1f // also handles invalid times and the end of the recording
        val frame = (positionMs * .05 - .5).coerceAtLeast(0.0)
        val left = frame.toInt()
        val a = confidence[left].toInt() and 255
        val b = confidence[minOf(left + 1, confidence.lastIndex)].toInt() and 255
        val weight = (a + (b - a) * (frame - left).toFloat()) / 255f
        return 1f + (value - 1f) * weight
    }

    internal companion object {
        /** Run on the analysis worker, once per decode or cache hit. The temporary
         * decision arrays are released before publication. The player retains just
         * one byte of optical confidence per frame, at most 45 KB for 15 minutes.
         */
        fun fromStage(data: ByteArray, expectedDurationMs: Long): PlayerVocalLight? {
            val curve = SongVocalCurve.fromStage(data, expectedDurationMs) ?: return null
            val n = data.size / 8
            if (n < 12) return PlayerVocalLight(curve, ByteArray(n))
            val weights = VocalWindow(data).weights()
            return PlayerVocalLight(curve, weights)
        }
    }
}

private fun smooth(value: Float): Float {
    val x = value.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/** One-way continuity for an isolated vowel. There may be no following onset to
 * support the last word of a phrase. The seed cannot renew itself while a tone
 * is stationary. Every output is computed for the recording, never the UI clock.
 */
internal class LyricVowelTail {
    private var onset = -1
    private var onsetLevel = 0f

    fun weight(
        frame: Int, score: Float, evidence: Float, movement: Float,
        separation: Float, mix: Float, vocalGap: Float, contrast: Float,
        change: Float, concentration: Float,
    ): Float {
        // Channels 0..6 use three steps per dB. Require about 30 dB separation
        // from the beat at onset, and allow it to drop to 26 dB while held.
        if (separation < 78f || vocalGap > 42f || change > 6f) {
            onset = -1
            return 0f
        }
        if (score > 6f && evidence > .8f && movement > 14f && separation > 90f) {
            onset = frame
            onsetLevel = mix
        }
        if (onset < 0 || frame - onset >= 170) return 0f

        // The stem estimator can move a long harmonic into "other". Only carry
        // either a clearly dominant voice or this quieter residue, never a
        // similar-level metallic wash. Concentration alone cannot open the gate.
        val distinct = maxOf(smooth((vocalGap - 10f) / 8f), smooth((contrast - 47f) / 15f))
        val stable = smooth((3.1f - change) / 1.75f) * smooth((24f - abs(onsetLevel - mix)) / 7f)
        val audible = smooth((mix - 136f) / 22f) * smooth((concentration - 194f) / 33f)
        val duration = smooth((170 - (frame - onset)) / 40f)
        return duration * smooth((separation - 78f) / 12f) * smooth((42f - vocalGap) / 6f) *
            stable * audible * distinct
    }
}

/**
 * Centred 43-frame evidence window over the existing eight stem estimates. All
 * accumulators, including the vowel history, belong to this recording only.
 * Frozen acoustic controls and limitations are documented in tools/LyricAlignment.
 */
private class VocalWindow(private val data: ByteArray) {
    private val n = data.size / 8
    private val scores = VocalLightConfidence.estimates(data)
    private val confidence = FloatArray(n)
    private val evidence = FloatArray(n)
    private val ceiling = FloatArray(n)
    private val tail = FloatArray(n)
    private val vowel = LyricVowelTail()

    private var lead = 0.0
    private var music = 0.0
    private var score = 0.0
    private var change = 0
    private var variation = 0
    private var voiceContrast = 0
    private var level = 0
    private var drumBand = 0
    private var bassGap = 0
    private var vocalGap = 0
    private var vocalLead = 0
    private var concentration = 0

    private fun read(i: Int) = data[i].toInt() and 255

    private fun separation(t: Int): Int {
        val at = t.coerceIn(0, n - 1) * 8
        return read(at + 3) - read(at)
    }

    private fun update(t: Int, sign: Int) {
        val p = 8 * t
        val drum = read(p)
        val bass = read(p + 1)
        val other = read(p + 2)
        val voice = read(p + 3)
        val cymbal = read(p + 5)
        val mix = read(p + 6)
        val broad = smooth((drum - cymbal - 6) / 12f)
        val dominant = smooth((voice - maxOf(other, drum) + 3) / 24f)
        lead += sign * dominant * maxOf(broad, smooth((voice - drum - 56) / 26f))
        val band = smooth((bass - mix + 75) / 42f) * smooth((other - mix + 66) / 36f)
        music += sign * broad * smooth((voice - other + 32) / 20f) *
            maxOf(smooth((voice - drum - 6) / 21f), band)
        if (p > 0) change += sign * abs(mix - read(p - 2))
        variation += sign * abs(separation(t - 5) - separation(t + 5))
        voiceContrast += sign * (voice - other)
        score += sign * scores[t]
        level += sign * mix
        bassGap += sign * (mix - bass)
        drumBand += sign * (drum - cymbal)
        vocalGap += sign * (mix - voice)
        vocalLead += sign * (voice - drum)
        concentration += sign * read(p + 7)
    }

    private fun assess(t: Int, count: Float) {
        val mix = level / count
        val movement = variation / count
        val contrast = voiceContrast / count
        val bassDistance = bassGap / count
        val spread = drumBand / count
        val broad = smooth((spread - 6f) / 14f)
        val acoustic = score.toFloat() / count + 4f * smooth((mix - 201f) / 18f)

        val direct = smooth((lead.toFloat() / count - .11f) / .17f)
        val sustained = smooth((music.toFloat() / count - .14f) / .16f) *
            smooth((6.1f - change / count) / 1.6f)
        val independent = smooth((contrast - 10f) / 20f) * smooth((movement - 18f) / 12f)
        val primary = maxOf(direct, sustained, independent)

        // An independent vocal change can be softer than the backing. Require
        // both broadband support and model agreement before restoring it.
        val quiet = smooth((39f - bassDistance) / 20f) * smooth((movement - 12f) / 13f) *
            broad * smooth((acoustic - 3.8f) / 2.6f)
        evidence[t] = maxOf(primary, quiet)

        // A ringing cymbal may leak into the estimated vocal channel even for
        // seconds. It often loses either broadband energy or relative motion.
        val narrow = (1f - smooth((spread - 4f) / 7f)) * (1f - smooth((contrast - 4f) / 11f))
        val ringing = (1f - smooth((movement - 11f) / 6f)) * (1f - smooth((contrast - 32f) / 17f))
        val percussion = (1f - smooth((contrast - 13f) / 13f)) *
            (1f - smooth((bassDistance - 64f) / 20f)) * smooth((bassDistance - 29f) / 16f)
        val risk = maxOf(7f * maxOf(narrow, ringing), 3.6f * percussion) *
            (1f - smooth((mix - 185f) / 15f))
        val adjusted = acoustic - risk
        val expressive = smooth((movement - 17f) / 12f) * broad * smooth((mix - 150f) / 30f)
        val rich = smooth((spread - 11f) / 18f) * smooth((mix - 177f) / 24f)
        confidence[t] = smooth((adjusted + .8f * (expressive + rich) - 2.6f) / 2.3f)

        // Two good syllables on either side cannot vouch for an unrelated hit
        // in the breath between them. This ceiling survives the two-sided fill.
        val distinct = smooth((contrast - 49f) / 14f)
        ceiling[t] = smooth((adjusted - 2.3f + 5.2f * broad + .9f * distinct) / 2.3f)
        tail[t] = vowel.weight(t, acoustic, primary, movement,
            minOf(vocalLead / count, bassDistance), mix, vocalGap / count, contrast,
            change / count, concentration / count)
    }

    fun weights(): ByteArray {
        for (center in -EVIDENCE_RADIUS until n) {
            val add = center + EVIDENCE_RADIUS
            val drop = center - EVIDENCE_RADIUS - 1
            if (add < n) update(add, 1)
            if (drop >= 0) update(drop, -1)
            if (center < 0) continue
            assess(center, (minOf(n, add + 1) - maxOf(0, drop + 1)).toFloat())
        }
        VocalLightConfidence.sustain(confidence)
        for (i in evidence.indices) {
            evidence[i] = maxOf(tail[i], evidence[i] * minOf(ceiling[i], confidence[i]))
        }

        val weights = ByteArray(n)
        var sum = 0.0
        for (center in -BLEND_RADIUS until n) {
            val add = center + BLEND_RADIUS
            val drop = center - BLEND_RADIUS - 1
            if (add < n) sum += evidence[add]
            if (drop >= 0) sum -= evidence[drop]
            if (center < 0) continue
            val count = minOf(n, add + 1) - maxOf(0, drop + 1)
            weights[center] = (sum * 255 / count).roundToInt().coerceIn(0, 255).toByte()
        }
        return weights
    }

    private companion object {
        const val EVIDENCE_RADIUS = 21
        const val BLEND_RADIUS = 5
    }
}
