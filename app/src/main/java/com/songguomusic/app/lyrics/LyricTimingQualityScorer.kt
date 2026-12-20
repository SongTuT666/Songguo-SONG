package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.remote.isPlaceholderLyricLine
import java.lang.Character.UnicodeScript

internal data class LyricTimingQuality(
    val coverage: Float,
    val granularity: Float,
    val virtualTailRate: Float,
    val hasBackingVocals: Boolean,
    val hasDuetAgents: Boolean,
    val hasTranslation: Boolean,
    val hasRomanization: Boolean,
    val overallScore: Float,
)

/**
 * Evaluates musical timing precision of a word-timed [LyricDocument] so cross-source enrichment
 * picks genuinely higher-precision syllable timings (e.g. AMLL TTML > clean KRC/QRC > coarse YRC)
 * rather than simply taking whichever mirror responded first.
 */
internal object LyricTimingQualityScorer {
    private val eastAsianScripts = setOf(
        UnicodeScript.HAN,
        UnicodeScript.HIRAGANA,
        UnicodeScript.KATAKANA,
        UnicodeScript.HANGUL,
    )

    fun evaluate(document: LyricDocument): LyricTimingQuality = evaluateLines(document.lines, document.metadata)

    fun evaluateLines(
        lines: List<LyricLine>,
        metadata: Map<String, String> = emptyMap(),
    ): LyricTimingQuality {
        var eligible = 0
        var authentic = 0
        var totalWords = 0
        var fineGrainedWords = 0
        var trailingChecked = 0
        var inflatedTails = 0
        var hasBacking = false
        var hasDuet = false
        var hasTrans = false
        var hasRoma = false

        for (i in lines.indices) {
            val line = lines[i]
            if (line.isBackground) hasBacking = true
            if (line.isDuet) hasDuet = true
            if (!line.translation.isNullOrBlank()) hasTrans = true
            if (!line.romanization.isNullOrBlank()) hasRoma = true
            if (line.text.isBlank() || line.isBackground ||
                LrcParser.isLyricCreditLine(line.text) || isPlaceholderLyricLine(line.text)
            ) continue

            eligible++
            val isAuth = line.timingSource == LyricTimingSource.NATIVE_WORD ||
                line.timingSource == LyricTimingSource.AI_ALIGNED
            if (!isAuth || line.words.isEmpty()) continue
            authentic++

            for (w in line.words) {
                val trimmed = w.text.trim()
                if (trimmed.isEmpty()) continue
                totalWords++
                val cpCount = trimmed.codePointCount(0, trimmed.length)
                val firstScript = UnicodeScript.of(trimmed.codePointAt(0))
                val isFine = if (firstScript in eastAsianScripts) {
                    cpCount <= 2
                } else {
                    // For Latin/other scripts, syllable or clean single-word tokens are fine-grained;
                    // multi-word phrases stuffed into a single cue are coarse.
                    ' ' !in trimmed && cpCount <= 16
                }
                if (isFine) fineGrainedWords++
            }

            // Detect inflated "virtual long tails" where the final word stretches >= 2.6s right up to next cue.
            val lastWord = line.words.last()
            val nextCueMs = lines.asSequence().drop(i + 1)
                .firstOrNull { !it.isBackground && it.timeMs > line.timeMs }?.timeMs
            if (nextCueMs != null && nextCueMs - line.timeMs >= 3_000L) {
                trailingChecked++
                val lastEnd = lastWord.timeMs + lastWord.durationMs
                if (lastWord.durationMs >= 2_600L && nextCueMs - lastEnd <= 250L) {
                    inflatedTails++
                }
            }
        }

        val coverage = if (eligible > 0) authentic.toFloat() / eligible.toFloat() else 0f
        val granularity = if (totalWords > 0) fineGrainedWords.toFloat() / totalWords.toFloat() else 0f
        val virtualTailRate = if (trailingChecked > 0) inflatedTails.toFloat() / trailingChecked.toFloat() else 0f
        val ttmlBonus = if (metadata["format"] == "ttml" && coverage >= 0.6f) 0.12f else 0f
        val structureBonus = (if (hasBacking) 0.06f else 0f) + (if (hasDuet) 0.05f else 0f)
        val overall = (
            coverage * 0.52f +
                granularity * 0.34f +
                (1f - virtualTailRate) * 0.14f +
                ttmlBonus +
                structureBonus
            ).coerceIn(0f, 1.35f)

        return LyricTimingQuality(
            coverage = coverage,
            granularity = granularity,
            virtualTailRate = virtualTailRate,
            hasBackingVocals = hasBacking,
            hasDuetAgents = hasDuet,
            hasTranslation = hasTrans,
            hasRomanization = hasRoma,
            overallScore = overall,
        )
    }

    /** True when even an already word-timed track could noticeably benefit from syllable-level AMLL TTML. */
    fun canBenefitFromAmllTtml(document: LyricDocument): Boolean {
        if (document.metadata["format"] == "ttml") return false
        val q = evaluate(document)
        return q.coverage < 0.85f || q.granularity < 0.88f || q.virtualTailRate >= 0.15f ||
            (!q.hasBackingVocals && !q.hasDuetAgents)
    }
}
