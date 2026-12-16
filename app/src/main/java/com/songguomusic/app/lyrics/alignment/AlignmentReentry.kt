package com.songguomusic.app.lyrics.alignment

import kotlin.math.exp

/**
 * The CTC path is forced to consume every phoneme. With a long rest, a final syllable can
 * attach to an unrelated noise even when the full sentence scores well. Require local
 * evidence for the new attack. A long *sung vowel* without a rest needs no extra check.
 * This veto never moves a word, admits a rejected path, or changes the original text.
 */
internal fun AlignedPhrase.checkVocalReentry(
    frames: FloatArray,
    phones: List<IntArray>,
    audioStartMs: Long,
    vocalLevel: (Long) -> Float,
): AlignedPhrase {
    if (evidence.rejection != null) return this
    val n = frames.size / FRAME_WIDTH
    fun decline() = AlignedPhrase(syllables, evidence.copy(rejection = "uncertain-reentry"))
    if (n == 0 || frames.size % FRAME_WIDTH != 0 || phones.size != syllables.size) return decline()

    fun frame(ms: Long): Int = ((ms - audioStartMs + HOP_MS / 2) / HOP_MS)
        .coerceIn(0L, n - 1L).toInt()
    fun boundary(center: Int, head: Int): Float {
        var logit = Float.NEGATIVE_INFINITY
        for (t in maxOf(0, center - 2)..minOf(n - 1, center + 2)) {
            logit = maxOf(logit, frames[t * FRAME_WIDTH + head])
        }
        return if (logit.isFinite()) 1f / (1f + exp(-logit.coerceIn(-40f, 40f))) else 0f
    }
    for (i in 1 until syllables.size) {
        val unit = syllables[i]
        val pause = unit.startMs - syllables[i - 1].endMs
        if (pause < 340L) continue
        val start = frame(unit.startMs)
        val attack = boundary(start, 2 * PHONE_CLASSES)
        if (attack < .59f) return decline()
        if (pause < 680L) continue
        val last = frame(unit.endMs)
        if (attack < .70f || boundary(last, 2 * PHONE_CLASSES + 1) < .55f) return decline()
        val targets = phones[i]
        if (targets.isEmpty() || targets.any { it !in 1 until PHONE_CLASSES }) return decline()
        // Support for the spoken phones comes from the dense head, independent of the
        // spike selected by Viterbi. Never use an energy spike alone to validate a word.
        var voiced = 0
        var supported = 0
        val count = maxOf(1, last - start)
        for (t in start until start + count) {
            val level = vocalLevel(audioStartMs + t * HOP_MS)
            if (level.isFinite() && level >= .18f) voiced++
            val dense = t * FRAME_WIDTH + PHONE_CLASSES
            var top = frames[dense]
            for (j in 1 until PHONE_CLASSES) top = maxOf(top, frames[dense + j])
            if (targets.any { frames[dense + it] >= top - 1.5f }) supported++
        }
        if (voiced * 3 < count || supported * 10 < count) return decline()
    }
    return this
}
