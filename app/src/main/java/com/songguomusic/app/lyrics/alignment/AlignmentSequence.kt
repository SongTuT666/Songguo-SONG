package com.songguomusic.app.lyrics.alignment

import kotlin.math.exp
import kotlin.math.ln

/**
 * A forced path can explain a whole line well while stretching one word over
 * a missing lyric. Reject that display proposal without editing any boundary.
 * Only the acoustic worker calls this, after the existing per-line checks.
 */
internal fun AlignedPhrase.checkSyllableSequence(
    frames: FloatArray, phones: List<IntArray>, audioStartMs: Long,
): AlignedPhrase {
    if (evidence.rejection != null) return this
    fun decline(why: String) = AlignedPhrase(syllables, evidence.copy(rejection = why))
    val n = frames.size / FRAME_WIDTH
    if (n !in 1..1000 || frames.size % FRAME_WIDTH != 0 || phones.size !in 2..64 ||
        phones.size != syllables.size || audioStartMs !in 0..Long.MAX_VALUE - 25_000L
    ) return decline("invalid-sequence")
    fun frame(time: Long) = ((time - audioStartMs + HOP_MS / 2) / HOP_MS)
        .coerceIn(0, n - 1L).toInt()
    fun attack(t: Int) = frames[t * FRAME_WIDTH + PHONE_CLASSES * 2]
    fun nearAttack(t: Int): Float {
        var peak = Float.NEGATIVE_INFINITY
        for (j in maxOf(0, t - 2)..minOf(n - 1, t + 2)) peak = maxOf(peak, attack(j))
        return peak
    }
    // Compare against every symbol, including blank. An isolated weak guess
    // cannot contradict a clearly supported word in the other acoustic head.
    fun supported(t: Int, unit: IntArray, dense: Boolean): Boolean {
        val base = t * FRAME_WIDTH + if (dense) PHONE_CLASSES else 0
        var best = frames[base]
        for (j in 1 until PHONE_CLASSES) best = maxOf(best, frames[base + j])
        val floor = best - if (dense) 2f else 10f
        for (id in unit) if (frames[base + id] >= floor) return true
        return false
    }

    for (i in phones.indices) {
        val unit = phones[i]
        val word = syllables[i]
        val next = syllables.getOrNull(i + 1)
        if (unit.size !in 1..4 || unit.any { it !in 1 until PHONE_CLASSES } ||
            word.startMs < audioStartMs || word.endMs <= word.startMs ||
            word.endMs > audioStartMs + (n + 1) * HOP_MS ||
            (next != null && word.endMs > next.startMs)
        ) return decline("invalid-sequence")
        val begin = frame(word.startMs)
        val last = maxOf(begin, frame(word.endMs) - 1)
        // A repeated syllable needs two separate attacks. A single vowel
        // cannot be split into two tiny flashes just to consume the text.
        if ((i > 0 && unit.contentEquals(phones[i - 1])) ||
            (next != null && unit.contentEquals(phones[i + 1]))
        ) {
            if (word.endMs - word.startMs < 90L || nearAttack(begin) < REPEAT_ONSET)
                return decline("uncertain-repeat")
        }
        // A lone vowel immediately following the same phone can consume an
        // arbitrary point inside a hold. Keep a soft rearticulation if the CTC
        // branch independently identifies it at the new boundary.
        if (unit.size == 1 && i > 0 && phones[i - 1].last() == unit[0] &&
            word.endMs - word.startMs >= 700L && nearAttack(begin) < 0f &&
            (maxOf(0, begin - 2)..minOf(n - 1, begin + 3)).none { t ->
                val offset = t * FRAME_WIDTH
                frames[offset + unit[0]] > frames[offset]
            }
        ) return decline("uncertain-repeat")
        if ((begin..last).none { supported(it, unit, true) } &&
            (maxOf(0, begin - 2)..minOf(n - 1, last + 1)).none { supported(it, unit, false) }
        ) return decline("phoneme-conflict")

        // Exclude the edges of the listening window. They can contain the
        // previous or following line and are not evidence of an omitted word.
        if (next == null) continue
        for (t in begin + 3..minOf(n - 1, frame(next.startMs) - 3)) {
            val value = attack(t)
            if (value < POSSIBLE_ONSET || value < nearAttack(t)) continue
            val time = audioStartMs + t * HOP_MS
            val left = time - word.startMs
            val distance = minOf(left, next.startMs - time)
            if (distance < 70L) continue
            if (distance >= 160L && value >= CLEAR_ONSET) return decline("unmapped-attack")
            if (value >= REST_ONSET && time > word.endMs + 30L && left >= 340L)
                return decline("unmapped-attack")
            if (distance < 90L) continue
            // Near a known attack require independent CTC evidence for a
            // different phone, particularly in rapid singing or vibrato.
            val required = if (value >= CLEAR_ONSET) .55 else .85
            val upcoming = if (next.startMs - time < 160L) phones[i + 1] else null
            for (j in maxOf(0, t - 2)..minOf(n - 1, t + 3)) {
                // A leading consonant that belongs to the next word is
                // not a third, unrelated phone.
                if (competingPhoneProbability(frames, j, unit, upcoming) >= required)
                    return decline("unmapped-attack")
            }
        }
    }
    return this
}

private val REPEAT_ONSET = ln(.65f / .35f)
private val POSSIBLE_ONSET = ln(.68f / .32f)
private val CLEAR_ONSET = ln(.80f / .20f)
private val REST_ONSET = ln(.90f / .10f)

private fun competingPhoneProbability(
    frames: FloatArray, frame: Int, unit: IntArray, upcoming: IntArray?,
): Double {
    val base = frame * FRAME_WIDTH
    var top = 0
    for (j in 1 until PHONE_CLASSES) if (frames[base + j] > frames[base + top]) top = j
    // The cutoffs exceed 0.5, so only one dominant competitor can qualify.
    // Do not add the mass of many individually implausible alternatives.
    if (top == 0 || top in unit || (upcoming != null && top in upcoming)) return 0.0
    val high = frames[base + top]
    var total = 0.0
    for (j in 0 until PHONE_CLASSES) total += exp((frames[base + j] - high).toDouble())
    return 1.0 / total
}
