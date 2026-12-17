package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.remote.isPlaceholderLyricLine
import com.songguomusic.app.lyrics.alignment.AlignedPage
import com.songguomusic.app.visual.emily.SongVocalCurve
import java.lang.Character.UnicodeScript
import kotlin.math.roundToLong

/**
 * Tier-3 universal word-by-word timing fallback for lines that have neither native
 * (same-source / cross-source verified KRC/QRC) nor CTC-aligned word timings.
 *
 * Unlike naive equal-width character division:
 * 1. Uses the song's real 50 Hz native AI [SongVocalCurve] to trim leading/trailing
 *    instrumental silence so words start when vocals enter and finish when vocals end.
 * 2. Warps word progression along the blended real vocal-energy CDF so pauses and
 *    accelerations breathe with the actual singer.
 * 3. Models English syllable counts, inter-clause pauses (commas & double-space breaks
 *    common in Chinese LRC), and natural phrase-final sustain.
 * 4. Marks generated lines distinctly as [LyricTimingSource.VOCAL_GUIDED], never
 *    overwriting [LyricTimingSource.NATIVE_WORD] or [LyricTimingSource.AI_ALIGNED].
 */
internal object VocalGuidedWordTiming {
    private val graphemes = Regex("\\X")
    private val eastAsianScripts = setOf(
        UnicodeScript.HAN,
        UnicodeScript.HIRAGANA,
        UnicodeScript.KATAKANA,
        UnicodeScript.HANGUL,
    )
    private const val SAMPLE_STEP_MS = 20L
    private const val MAX_VOCAL_SCAN_WINDOW_MS = 12_000L
    private const val MIN_WORD_DURATION_MS = 60L

    private data class ProsodicToken(
        val start: Int,
        val end: Int,
        val weight: Float,
        val pauseAfterWeight: Float = 0f,
    )

    /**
     * Builds an immutable [AlignedPage] overlay upgrading any remaining [LyricTimingSource.LINE_ONLY]
     * or [LyricTimingSource.ESTIMATED] sung lines in [baseDisplay] (which may already contain
     * [LyricTimingSource.NATIVE_WORD] or [LyricTimingSource.AI_ALIGNED] lines).
     * Returns null if every eligible line already has native/CTC word timings.
     */
    fun buildOverlay(
        original: LyricDocument,
        baseDisplay: LyricDocument = original,
        curve: SongVocalCurve?,
        trackDurationMs: Long,
    ): AlignedPage? {
        val lines = baseDisplay.lines
        if (lines.isEmpty()) return null
        var anyUpgraded = false
        val upgradedIndices = ArrayList<Int>()
        val result = ArrayList<LyricLine>(lines.size)

        for (index in lines.indices) {
            val line = lines[index]
            if (!needsVocalGuidedUpgrade(line)) {
                result += line
                continue
            }
            val nextCueMs = findNextCueMs(lines, index, line.timeMs)
            val upgraded = guideLine(line, nextCueMs, curve, trackDurationMs)
            if (upgraded != null) {
                result += upgraded
                upgradedIndices += index
                anyUpgraded = true
            } else {
                result += line
            }
        }
        if (!anyUpgraded) return null
        val display = baseDisplay.copy(lines = result)
        return AlignedPage(
            original = original,
            display = display,
            timeline = LyricTimeline(display),
            commitBeforeMs = Long.MAX_VALUE,
            changed = upgradedIndices.toIntArray(),
        )
    }

    private fun needsVocalGuidedUpgrade(line: LyricLine): Boolean =
        (line.timingSource == LyricTimingSource.LINE_ONLY || line.timingSource == LyricTimingSource.ESTIMATED) &&
            line.timeMs >= 0L &&
            line.text.isNotBlank() &&
            !LrcParser.isLyricCreditLine(line.text) &&
            !isPlaceholderLyricLine(line.text)

    private fun findNextCueMs(lines: List<LyricLine>, currentIndex: Int, startMs: Long): Long? {
        for (i in (currentIndex + 1) until lines.size) {
            val candidate = lines[i].timeMs
            if (candidate > startMs) return candidate
        }
        return null
    }

    internal fun guideLine(
        line: LyricLine,
        nextCueMs: Long?,
        curve: SongVocalCurve?,
        trackDurationMs: Long,
    ): LyricLine? {
        val tokens = tokenizeProsodic(line.text)
        if (tokens.isEmpty()) return null

        val startMs = line.timeMs
        val rawUpperMs = minOf(
            nextCueMs ?: Long.MAX_VALUE,
            if (trackDurationMs > startMs) trackDurationMs else Long.MAX_VALUE,
            safeAdd(startMs, MAX_VOCAL_SCAN_WINDOW_MS),
        )
        if (rawUpperMs <= startMs + MIN_WORD_DURATION_MS) return null
        val boundedEndMs = line.durationMs?.takeIf { it > 0L }?.let {
            minOf(rawUpperMs, safeAdd(startMs, it))
        } ?: rawUpperMs
        if (boundedEndMs <= startMs + MIN_WORD_DURATION_MS) return null

        var totalWeight = 0f
        for (t in tokens) totalWeight += t.weight + t.pauseAfterWeight
        if (totalWeight <= 0f) return null

        val minSpanMs = (tokens.size * MIN_WORD_DURATION_MS).coerceAtMost(boundedEndMs - startMs)
        val fallbackDurationMs = (totalWeight * 310f).roundToLong().coerceIn(1_150L, 6_800L)

        // Step 1: Resolve active singing window + cumulative energy CDF from real 50 Hz vocal curve.
        val vocalProfile = curve?.let {
            sampleVocalProfile(it, startMs, boundedEndMs, nextCueMs, minSpanMs)
        }

        val activeStartMs: Long
        val activeEndMs: Long
        val cdf: FloatArray?
        if (vocalProfile != null) {
            activeStartMs = vocalProfile.activeStartMs
            activeEndMs = vocalProfile.activeEndMs
            cdf = vocalProfile.cdf
        } else {
            activeStartMs = startMs
            activeEndMs = minOf(boundedEndMs, startMs + maxOf(minSpanMs, fallbackDurationMs))
            cdf = null
        }

        val activeSpanMs = (activeEndMs - activeStartMs).coerceAtLeast(1L)
        val minWordMs = minOf(MIN_WORD_DURATION_MS, (activeSpanMs / tokens.size.coerceAtLeast(1)).coerceAtLeast(1L))
        val words = ArrayList<LyricWord>(tokens.size)
        var accWeight = 0f
        var previousEndMs = activeStartMs

        for (i in tokens.indices) {
            val token = tokens[i]
            val startFrac = (accWeight / totalWeight).coerceIn(0f, 1f)
            val endFrac = ((accWeight + token.weight) / totalWeight).coerceIn(startFrac, 1f)
            accWeight += token.weight + token.pauseAfterWeight

            val rawStart = mapFractionToMs(startFrac, activeStartMs, activeSpanMs, cdf)
            val rawEnd = mapFractionToMs(endFrac, activeStartMs, activeSpanMs, cdf)

            val wordStart = maxOf(previousEndMs, rawStart).coerceAtMost(activeEndMs - 1L)
            val minEnd = minOf(activeEndMs, wordStart + minWordMs)
            val wordEnd = if (i == tokens.lastIndex) {
                maxOf(minEnd, rawEnd, activeEndMs)
            } else {
                maxOf(minEnd, rawEnd).coerceAtMost(activeEndMs)
            }
            val dur = (wordEnd - wordStart).coerceAtLeast(1L)
            words += LyricWord(
                text = line.text.substring(token.start, token.end),
                timeMs = wordStart,
                durationMs = dur,
                startChar = token.start,
                endChar = token.end,
            )
            previousEndMs = wordStart + dur
        }

        val candidate = line.copy(
            words = words,
            // Never overwrite line.durationMs with a synthetic span so LyricTimeline / StageDuet
            // do not dim still-singing lines or spawn false interludes on slow songs.
            durationMs = line.durationMs,
            wordTimingsEstimated = false,
            wordTimingsAligned = false,
            wordTimingsVocalGuided = true,
        )
        return candidate.takeIf { drawableLyricWords(it).isNotEmpty() }
    }

    private class VocalProfile(
        val activeStartMs: Long,
        val activeEndMs: Long,
        val cdf: FloatArray,
    )

    private fun sampleVocalProfile(
        curve: SongVocalCurve,
        startMs: Long,
        endMs: Long,
        nextCueMs: Long?,
        minSpanMs: Long,
    ): VocalProfile? {
        if (curve.durationMs <= startMs) return null
        // SongVocalCurve applies symmetric bidirectional smoothing (~200ms tail). When the upper
        // bound is the next line's start cue, stop slightly before it so the next line's vocal
        // onset cannot bleed backward across a trailing instrumental gap.
        val guardedEnd = if (nextCueMs != null && endMs >= nextCueMs && endMs - startMs > minSpanMs + 360L) {
            maxOf(startMs + minSpanMs, nextCueMs - 260L)
        } else {
            endMs
        }
        val scanEnd = minOf(guardedEnd, curve.durationMs)
        val span = scanEnd - startMs
        if (span < SAMPLE_STEP_MS * 3L) return null

        val count = ((span / SAMPLE_STEP_MS).toInt() + 1).coerceIn(3, 620)
        val levels = FloatArray(count)
        var peak = 0f
        for (i in 0 until count) {
            val t = (startMs + i * SAMPLE_STEP_MS).toDouble()
            val v = curve.level(t).coerceIn(0f, 1f)
            levels[i] = v
            if (v > peak) peak = v
        }
        // If no meaningful vocal evidence exists in this window, fall back to prosodic cap.
        if (peak < 0.08f) return null

        val onsetThreshold = maxOf(0.055f, peak * 0.14f)
        val offsetThreshold = maxOf(0.045f, peak * 0.12f)
        var firstIdx = 0
        val maxOnsetIdx = ((minOf(850L, span / 3L)) / SAMPLE_STEP_MS).toInt().coerceIn(0, count - 2)
        while (firstIdx < maxOnsetIdx && levels[firstIdx] < onsetThreshold) firstIdx++

        var lastIdx = count - 1
        while (lastIdx > firstIdx + 1 && levels[lastIdx] < offsetThreshold) lastIdx--

        // Also guard against a tiny next-line pick-up vocal right before nextCueMs separated
        // by a long (>= 1,200ms) silent valley from this line's singing body.
        val minBodyIdx = (firstIdx + (maxOf(minSpanMs, 600L) / SAMPLE_STEP_MS).toInt()).coerceAtMost(lastIdx)
        val minGapFrames = (1_200L / SAMPLE_STEP_MS).toInt()
        var silentRun = 0
        var valleyStart = -1
        for (i in minBodyIdx..lastIdx) {
            if (levels[i] < offsetThreshold) {
                if (silentRun == 0) valleyStart = i
                silentRun++
            } else {
                if (silentRun >= minGapFrames && (lastIdx - i) <= (360L / SAMPLE_STEP_MS).toInt()) {
                    lastIdx = (valleyStart - 1).coerceAtLeast(minBodyIdx)
                    break
                }
                silentRun = 0
            }
        }

        val activeStart = startMs + firstIdx * SAMPLE_STEP_MS
        val rawActiveEnd = minOf(endMs, startMs + lastIdx * SAMPLE_STEP_MS + 140L)
        val activeEnd = maxOf(rawActiveEnd, minOf(endMs, activeStart + minSpanMs))
        val endIdx = (((activeEnd - startMs) / SAMPLE_STEP_MS).toInt()).coerceIn(firstIdx + 1, count - 1)

        val segLen = endIdx - firstIdx + 1
        val cdf = FloatArray(segLen)
        var sum = 0f
        cdf[0] = 0f
        for (k in 1 until segLen) {
            val energy = (levels[firstIdx + k] / peak).coerceIn(0f, 1f)
            // Blend 62% real 50 Hz vocal energy with 38% steady time floor so silent breaths
            // slow down naturally without freezing or jumping abruptly.
            sum += 0.62f * energy + 0.38f
            cdf[k] = sum
        }
        if (sum <= 0f) return null
        val inv = 1f / sum
        for (k in 1 until segLen) cdf[k] *= inv
        cdf[segLen - 1] = 1f
        return VocalProfile(activeStart, activeEnd, cdf)
    }

    private fun mapFractionToMs(
        fraction: Float,
        activeStartMs: Long,
        activeSpanMs: Long,
        cdf: FloatArray?,
    ): Long {
        if (cdf == null || cdf.size < 2) {
            return activeStartMs + (activeSpanMs * fraction).roundToLong()
        }
        if (fraction <= 0f) return activeStartMs
        if (fraction >= 1f) return activeStartMs + activeSpanMs
        // Invert monotonically increasing CDF via binary search.
        var lo = 0
        var hi = cdf.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (cdf[mid] < fraction) lo = mid + 1 else hi = mid
        }
        val right = lo.coerceIn(1, cdf.lastIndex)
        val left = right - 1
        val seg = (cdf[right] - cdf[left]).coerceAtLeast(1e-5f)
        val sub = ((fraction - cdf[left]) / seg).coerceIn(0f, 1f)
        val normalizedPos = (left + sub) / cdf.lastIndex.toFloat()
        return activeStartMs + (activeSpanMs * normalizedPos).roundToLong()
    }

    private fun tokenizeProsodic(text: String): List<ProsodicToken> {
        val raw = ArrayList<ProsodicToken>()
        var wordStart = -1
        var wordEnd = -1
        var consecutiveSpaces = 0

        fun flushWord() {
            if (wordStart >= 0 && wordEnd > wordStart) {
                val sub = text.substring(wordStart, wordEnd)
                raw += ProsodicToken(wordStart, wordEnd, latinWordWeight(sub))
            }
            wordStart = -1
            wordEnd = -1
        }

        fun applyInterClausePause(pauseWeight: Float) {
            if (raw.isNotEmpty() && pauseWeight > 0f) {
                val last = raw.last()
                if (pauseWeight > last.pauseAfterWeight) {
                    raw[raw.lastIndex] = last.copy(pauseAfterWeight = pauseWeight)
                }
            }
        }

        for (match in graphemes.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            val code = text.codePointAt(start)
            when {
                Character.isWhitespace(code) || Character.isSpaceChar(code) -> {
                    flushWord()
                    consecutiveSpaces++
                    // Double-space or fullwidth-space clause breaks (very common in Chinese LRC).
                    if (consecutiveSpaces >= 2 || code == 0x3000) {
                        applyInterClausePause(0.85f)
                    }
                }
                UnicodeScript.of(code) in eastAsianScripts -> {
                    flushWord()
                    consecutiveSpaces = 0
                    raw += ProsodicToken(start, end, 1.0f)
                }
                Character.isLetterOrDigit(code) -> {
                    consecutiveSpaces = 0
                    if (wordStart < 0) wordStart = start
                    wordEnd = end
                }
                wordStart >= 0 && (code == '\''.code || code == '’'.code || code == '-'.code) -> {
                    wordEnd = end
                }
                code.isLyricPunctuation() -> {
                    flushWord()
                    consecutiveSpaces = 0
                    if (raw.isNotEmpty() && raw.last().end == start) {
                        val last = raw.last()
                        val pause = if (isClausePausePunctuation(code)) 0.85f else last.pauseAfterWeight
                        raw[raw.lastIndex] = last.copy(end = end, pauseAfterWeight = maxOf(last.pauseAfterWeight, pause))
                    } else if (isClausePausePunctuation(code)) {
                        applyInterClausePause(0.85f)
                    }
                }
                else -> {
                    flushWord()
                    consecutiveSpaces = 0
                    raw += ProsodicToken(start, end, 0.9f)
                }
            }
        }
        flushWord()
        if (raw.isEmpty()) return emptyList()
        // Absorb any uncovered non-whitespace punctuation (e.g., leading quotes/brackets or
        // space-separated dashes) into adjacent tokens so AGSL renders all ink brightly and
        // retains the completed-line fast path.
        var cursor = 0
        for (i in raw.indices) {
            val tok = raw[i]
            var nextStart = tok.start
            if (cursor < tok.start) {
                var firstNonSpace = cursor
                while (firstNonSpace < tok.start && text[firstNonSpace].isWhitespace()) firstNonSpace++
                if (firstNonSpace < tok.start) {
                    if (i == 0) {
                        nextStart = firstNonSpace
                    } else {
                        val prev = raw[i - 1]
                        var lastNonSpace = tok.start
                        while (lastNonSpace > firstNonSpace && text[lastNonSpace - 1].isWhitespace()) lastNonSpace--
                        raw[i - 1] = prev.copy(end = lastNonSpace)
                    }
                }
            }
            if (nextStart != tok.start) raw[i] = tok.copy(start = nextStart)
            cursor = raw[i].end
        }
        if (cursor < text.length) {
            var trailingEnd = text.length
            while (trailingEnd > cursor && text[trailingEnd - 1].isWhitespace()) trailingEnd--
            if (trailingEnd > cursor) {
                val tail = raw.last()
                raw[raw.lastIndex] = tail.copy(end = trailingEnd)
            }
        }
        // Final syllable naturally sustains slightly longer; strip trailing pause after last token.
        val last = raw.last()
        raw[raw.lastIndex] = last.copy(weight = last.weight * 1.28f, pauseAfterWeight = 0f)
        return raw
    }

    private fun latinWordWeight(word: String): Float {
        var syllables = 0
        var prevVowel = false
        for (ch in word) {
            val lower = ch.lowercaseChar()
            val vowel = lower in "aeiouy"
            if (vowel && !prevVowel) syllables++
            prevVowel = vowel
        }
        if (word.length > 2 && word.endsWith('e', ignoreCase = true) && syllables > 1) {
            syllables--
        }
        val effectiveSyllables = syllables.coerceAtLeast(1)
        return (effectiveSyllables * 0.92f + word.length * 0.08f).coerceIn(0.95f, 4.8f)
    }

    private fun isClausePausePunctuation(code: Int): Boolean = when (code.toChar()) {
        ',', '，', '、', ';', '；', ':', '：', '。', '!', '！', '?', '？', '…', '—' -> true
        else -> false
    }

    private fun Int.isLyricPunctuation(): Boolean = when (Character.getType(this)) {
        Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
        Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
        Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt() -> true
        else -> false
    }

    private fun safeAdd(a: Long, b: Long): Long =
        if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
}
