package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricRubySpan
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.remote.isPlaceholderLyricLine
import com.songguomusic.app.lyrics.alignment.AlignedPage
import com.songguomusic.app.visual.emily.SongVocalCurve
import java.lang.Character.UnicodeScript
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Tier-3 universal word-by-word timing fallback for lines that have neither native
 * (same-source / AMLL TTML / cross-source verified KRC/QRC) nor CTC-aligned word timings.
 *
 * Acoustic Onset + Sustain-Plateau Dynamic Programming:
 * 1. Uses crisp unblurred 50 Hz [SongVocalCurve.rawLevel] to trim leading/trailing instrumental
 *    silence cleanly without 200 ms bidirectional tail bleed.
 * 2. Anchors multi-clause breaks (commas, double-space breaks) onto real acoustic breath valleys
 *    when present so intra-line pauses stay genuinely silent.
 * 3. Runs a lightweight 50 Hz Viterbi/DP inside each clause using [SongVocalCurve.onset] (syllable
 *    dip-to-rise attacks) and steady-state sustain plateaus:
 *    - Pulls word starts onto genuine syllable attacks.
 *    - Penalizes cutting a boundary inside a held steady high-energy vowel so sustained notes
 *      naturally stretch to their real sung length (fixing the classic "high energy = faster"
 *      inversion of naive energy CDFs).
 * 4. Marks generated lines distinctly as [LyricTimingSource.VOCAL_GUIDED], never overwriting
 *    [LyricTimingSource.NATIVE_WORD] or [LyricTimingSource.AI_ALIGNED].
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

    private data class ProsodicClause(
        val tokens: List<ProsodicToken>,
        val pauseAfterWeight: Float,
    ) {
        val totalTokenWeight: Float = tokens.fold(0f) { acc, t -> acc + t.weight }
    }

    private class AcousticLineProfile(
        val activeStartMs: Long,
        val activeEndMs: Long,
        val rawNorm: FloatArray,
        val onset: FloatArray,
        val sustain: FloatArray,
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
        val tokens = tokenizeProsodic(line.text, line.rubySpans)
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

        val profile = curve?.let {
            sampleAcousticLineProfile(it, startMs, boundedEndMs, nextCueMs, minSpanMs)
        }

        val words = if (profile != null && profile.rawNorm.size >= 4) {
            alignWithAcousticProfile(line.text, tokens, profile)
        } else {
            val activeEndMs = minOf(boundedEndMs, startMs + maxOf(minSpanMs, fallbackDurationMs))
            alignProsodicOnly(line.text, tokens, totalWeight, startMs, activeEndMs)
        }
        if (words.isEmpty()) return null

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

    private fun alignProsodicOnly(
        lineText: String,
        tokens: List<ProsodicToken>,
        totalWeight: Float,
        activeStartMs: Long,
        activeEndMs: Long,
    ): List<LyricWord> {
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

            val rawStart = activeStartMs + (activeSpanMs * startFrac).roundToLong()
            val rawEnd = activeStartMs + (activeSpanMs * endFrac).roundToLong()
            val wordStart = maxOf(previousEndMs, rawStart).coerceAtMost(activeEndMs - 1L)
            val minEnd = minOf(activeEndMs, wordStart + minWordMs)
            val wordEnd = if (i == tokens.lastIndex) {
                maxOf(minEnd, rawEnd, activeEndMs)
            } else {
                maxOf(minEnd, rawEnd).coerceAtMost(activeEndMs)
            }
            val dur = (wordEnd - wordStart).coerceAtLeast(1L)
            words += LyricWord(
                text = lineText.substring(token.start, token.end),
                timeMs = wordStart,
                durationMs = dur,
                startChar = token.start,
                endChar = token.end,
            )
            previousEndMs = wordStart + dur
        }
        return words
    }

    private fun alignWithAcousticProfile(
        lineText: String,
        tokens: List<ProsodicToken>,
        profile: AcousticLineProfile,
    ): List<LyricWord> {
        val clauses = splitClauses(tokens)
        val totalFrames = profile.rawNorm.size - 1
        if (totalFrames < 1) {
            val totalWeight = tokens.fold(0f) { acc, t -> acc + t.weight + t.pauseAfterWeight }
            return alignProsodicOnly(lineText, tokens, totalWeight, profile.activeStartMs, profile.activeEndMs)
        }

        // Resolve clause frame intervals [clauseStartFrame, clauseEndFrame], snapping clause gaps
        // onto genuine quiet valleys in rawNorm when present.
        val clauseSpans = resolveClauseFrameSpans(clauses, profile.rawNorm, totalFrames)
        val words = ArrayList<LyricWord>(tokens.size)
        var minAllowedMs = profile.activeStartMs

        for (cIdx in clauses.indices) {
            val clause = clauses[cIdx]
            val (cStartF, cEndF) = clauseSpans[cIdx]
            val cWords = alignClauseWithDp(
                lineText = lineText,
                clause = clause,
                fStart = cStartF,
                fEnd = cEndF,
                profile = profile,
                isLastClause = cIdx == clauses.lastIndex,
                minStartMs = minAllowedMs,
            )
            words.addAll(cWords)
            cWords.lastOrNull()?.let { last -> minAllowedMs = last.timeMs + last.durationMs }
        }
        return words
    }

    private fun splitClauses(tokens: List<ProsodicToken>): List<ProsodicClause> {
        val clauses = ArrayList<ProsodicClause>(3)
        var current = ArrayList<ProsodicToken>()
        for (i in tokens.indices) {
            val tok = tokens[i]
            current += tok
            if (tok.pauseAfterWeight > 0f && i < tokens.lastIndex) {
                clauses += ProsodicClause(current, tok.pauseAfterWeight)
                current = ArrayList()
            }
        }
        if (current.isNotEmpty()) {
            clauses += ProsodicClause(current, 0f)
        }
        return clauses
    }

    private fun resolveClauseFrameSpans(
        clauses: List<ProsodicClause>,
        rawNorm: FloatArray,
        totalFrames: Int,
    ): List<Pair<Int, Int>> {
        if (clauses.size <= 1) return listOf(0 to totalFrames)

        var totalWeight = 0f
        for (c in clauses) totalWeight += c.totalTokenWeight + c.pauseAfterWeight
        if (totalWeight <= 0f) return listOf(0 to totalFrames)

        val result = ArrayList<Pair<Int, Int>>(clauses.size)
        var curFrame = 0
        var accWeight = 0f

        for (cIdx in clauses.indices) {
            val clause = clauses[cIdx]
            val minNeed = clause.tokens.size.coerceAtLeast(1)
            if (cIdx == clauses.lastIndex) {
                val safeStart = curFrame.coerceIn(0, (totalFrames - 1).coerceAtLeast(0))
                result += safeStart to totalFrames
                break
            }
            var remainingMin = 0
            for (j in (cIdx + 1) until clauses.size) remainingMin += clauses[j].tokens.size.coerceAtLeast(1)

            val maxAllowedEnd = (totalFrames - remainingMin).coerceIn(curFrame, totalFrames)
            val minAllowedEnd = minOf(curFrame + 1, maxAllowedEnd)

            val expectedEndF = ((accWeight + clause.totalTokenWeight) / totalWeight * totalFrames).roundToInt()
            val expectedPauseF = ((clause.pauseAfterWeight / totalWeight) * totalFrames).roundToInt().coerceAtLeast(2)
            val expectedMidGap = expectedEndF + expectedPauseF / 2

            val searchRadius = maxOf(8, (totalFrames * 0.24f).roundToInt())
            val searchLo = maxOf(curFrame + minNeed, expectedMidGap - searchRadius)
            val searchHi = minOf(maxAllowedEnd - 1, expectedMidGap + searchRadius)

            // Look for a real acoustic quiet valley near the expected clause break.
            var bestValleyFrame = -1
            var bestValleyScore = Float.POSITIVE_INFINITY
            if (searchLo <= searchHi && searchLo >= 0 && searchHi < rawNorm.size) {
                for (f in searchLo..searchHi) {
                    val v = rawNorm[f]
                    val distFrac = abs(f - expectedMidGap).toFloat() / searchRadius.coerceAtLeast(1)
                    val score = v + 0.14f * distFrac
                    if (v < 0.24f && score < bestValleyScore) {
                        bestValleyScore = score
                        bestValleyFrame = f
                    }
                }
            }

            if (bestValleyFrame >= 0) {
                // Expand across the contiguous quiet valley so breath gap matches real silence.
                var vStart = bestValleyFrame
                while (vStart > curFrame + minNeed && vStart - 1 >= 0 && rawNorm[vStart - 1] < 0.24f) vStart--
                var vEnd = bestValleyFrame
                while (vEnd < maxAllowedEnd && vEnd + 1 < rawNorm.size && rawNorm[vEnd + 1] < 0.24f) vEnd++
                val clauseEnd = vStart.coerceIn(minAllowedEnd, maxAllowedEnd)
                val minNextStart = minOf(clauseEnd + 1, maxAllowedEnd)
                val nextStart = vEnd.coerceIn(minNextStart, maxAllowedEnd)
                result += curFrame to clauseEnd
                curFrame = nextStart
            } else {
                // No deep silent valley (legato phrasing): retain crisp proportional pause gap.
                val clauseEnd = expectedEndF.coerceIn(minAllowedEnd, maxAllowedEnd)
                val minNextStart = minOf(clauseEnd + 1, maxAllowedEnd)
                val nextStart = (clauseEnd + expectedPauseF.coerceAtMost(10))
                    .coerceIn(minNextStart, maxAllowedEnd)
                result += curFrame to clauseEnd
                curFrame = nextStart
            }
            accWeight += clause.totalTokenWeight + clause.pauseAfterWeight
        }
        return result
    }

    private fun alignClauseWithDp(
        lineText: String,
        clause: ProsodicClause,
        fStart: Int,
        fEnd: Int,
        profile: AcousticLineProfile,
        isLastClause: Boolean,
        minStartMs: Long,
    ): List<LyricWord> {
        val tokens = clause.tokens
        val m = tokens.size
        val spanFrames = (fEnd - fStart).coerceAtLeast(1)
        val clauseStartMs = maxOf(minStartMs, frameToMs(profile, fStart))
        val clauseEndMs = maxOf(clauseStartMs + m.toLong(), frameToMs(profile, fEnd))

        if (m == 1) {
            val tok = tokens[0]
            val dur = (clauseEndMs - clauseStartMs).coerceAtLeast(1L)
            return listOf(
                LyricWord(lineText.substring(tok.start, tok.end), clauseStartMs, dur, tok.start, tok.end),
            )
        }

        // If clause is too tight in frames for per-frame DP, fall back cleanly to prosodic split.
        if (spanFrames < m * 2) {
            return alignProsodicOnly(lineText, tokens, clause.totalTokenWeight, clauseStartMs, clauseEndMs)
        }

        val minStep = minOf(3, (spanFrames / m).coerceAtLeast(1))
        val totalW = clause.totalTokenWeight.coerceAtLeast(0.01f)
        val expectedFrames = FloatArray(m) { i -> (spanFrames * (tokens[i].weight / totalW)).coerceAtLeast(minStep.toFloat()) }
        val expectedPrefix = FloatArray(m + 1)
        for (i in 0 until m) expectedPrefix[i + 1] = expectedPrefix[i] + expectedFrames[i]

        // dp[i * stride + t] = best score placing start of token i at local frame t (0..spanFrames).
        val stride = spanFrames + 1
        val dp = FloatArray((m + 1) * stride) { Float.NEGATIVE_INFINITY }
        val back = IntArray((m + 1) * stride) { -1 }
        dp[0] = 0f

        // Precompute per-frame boundary desirability: strong reward for syllable attacks (onset),
        // strong penalty for chopping across the middle of a held steady vowel (sustain).
        val boundaryBonus = FloatArray(stride)
        for (t in 1 until spanFrames) {
            val gf = (fStart + t).coerceIn(0, profile.onset.lastIndex)
            val onsetHere = profile.onset[gf]
            val sustainHere = profile.sustain[gf]
            boundaryBonus[t] = 2.35f * onsetHere - 1.95f * sustainHere
        }

        // Prefix sum of quiet frames inside the clause to softly penalize spanning dead silence inside one word.
        val quietPrefix = IntArray(stride + 1)
        for (t in 0 until spanFrames) {
            val gf = (fStart + t).coerceIn(0, profile.rawNorm.lastIndex)
            quietPrefix[t + 1] = quietPrefix[t] + if (profile.rawNorm[gf] < 0.14f) 1 else 0
        }

        val searchBand = maxOf(28, (spanFrames * 0.55f).roundToInt())

        for (i in 0 until m) {
            val rowOffset = i * stride
            val nextRowOffset = (i + 1) * stride
            val expDur = expectedFrames[i]
            val isLastToken = i == m - 1

            val nextLo = if (isLastToken) spanFrames else {
                maxOf((i + 1) * minStep, (expectedPrefix[i + 1] - searchBand).roundToInt())
            }
            val nextHi = if (isLastToken) spanFrames else {
                minOf(spanFrames - (m - 1 - i) * minStep, (expectedPrefix[i + 1] + searchBand).roundToInt())
            }
            val prevLo = if (i == 0) 0 else maxOf(i * minStep, (expectedPrefix[i] - searchBand).roundToInt())
            val prevHi = if (i == 0) 0 else minOf(spanFrames - (m - i) * minStep, (expectedPrefix[i] + searchBand).roundToInt())

            for (nextT in nextLo..nextHi) {
                var bestVal = Float.NEGATIVE_INFINITY
                var bestPrev = -1
                val pEnd = minOf(prevHi, nextT - minStep)
                val bScore = if (isLastToken) 0f else boundaryBonus[nextT]
                for (prevT in prevLo..pEnd) {
                    val prevScore = dp[rowOffset + prevT]
                    if (prevScore == Float.NEGATIVE_INFINITY) continue
                    val dur = (nextT - prevT).toFloat()
                    // Log-ratio elasticity: symmetric and tolerant to genuine 2.5x-3.5x sustained notes.
                    val logRatio = ln(dur / expDur)
                    val durCost = -0.58f * logRatio * logRatio
                    // Penalize burying a long dead silence (>= 7 frames = 140 ms) inside a single word.
                    val internalQuiet = quietPrefix[nextT] - quietPrefix[prevT]
                    val silencePenalty = if (internalQuiet >= 7 && dur > expDur * 1.4f) {
                        -0.12f * (internalQuiet - 6)
                    } else 0f
                    val total = prevScore + durCost + bScore + silencePenalty
                    if (total > bestVal) {
                        bestVal = total
                        bestPrev = prevT
                    }
                }
                if (bestPrev >= 0) {
                    dp[nextRowOffset + nextT] = bestVal
                    back[nextRowOffset + nextT] = bestPrev
                }
            }
        }

        if (dp[m * stride + spanFrames] == Float.NEGATIVE_INFINITY) {
            return alignProsodicOnly(lineText, tokens, clause.totalTokenWeight, clauseStartMs, clauseEndMs)
        }

        val boundaries = IntArray(m + 1)
        boundaries[m] = spanFrames
        var cursorT = spanFrames
        for (i in m downTo 1) {
            val prevT = back[i * stride + cursorT]
            if (prevT < 0) {
                return alignProsodicOnly(lineText, tokens, clause.totalTokenWeight, clauseStartMs, clauseEndMs)
            }
            boundaries[i - 1] = prevT
            cursorT = prevT
        }

        val words = ArrayList<LyricWord>(m)
        var prevEndMs = minStartMs
        for (i in 0 until m) {
            val tok = tokens[i]
            val localStart = boundaries[i]
            var localEnd = boundaries[i + 1]
            // Trim trailing mini-silence right before the next word's attack so breaths show cleanly.
            if (i < m - 1 && localEnd - localStart >= 6) {
                var quietTail = 0
                var scan = localEnd - 1
                while (scan > localStart + 2 && profile.rawNorm[(fStart + scan).coerceIn(0, profile.rawNorm.lastIndex)] < 0.14f) {
                    quietTail++
                    scan--
                }
                if (quietTail >= 3) {
                    localEnd = (scan + 2).coerceIn(localStart + 2, localEnd)
                }
            }
            val rawStartMs = frameToMs(profile, fStart + localStart)
            val rawEndMs = if (isLastClause && i == m - 1) profile.activeEndMs else frameToMs(profile, fStart + localEnd)
            val wStart = maxOf(prevEndMs, rawStartMs).coerceAtMost(profile.activeEndMs - 1L)
            val wEnd = maxOf(wStart + minOf(MIN_WORD_DURATION_MS, 20L), rawEndMs).coerceAtMost(profile.activeEndMs)
            val dur = (wEnd - wStart).coerceAtLeast(1L)
            words += LyricWord(
                text = lineText.substring(tok.start, tok.end),
                timeMs = wStart,
                durationMs = dur,
                startChar = tok.start,
                endChar = tok.end,
            )
            prevEndMs = wStart + dur
        }
        return words
    }

    private fun frameToMs(profile: AcousticLineProfile, localFrame: Int): Long =
        (profile.activeStartMs + localFrame * SAMPLE_STEP_MS).coerceIn(profile.activeStartMs, profile.activeEndMs)

    private fun sampleAcousticLineProfile(
        curve: SongVocalCurve,
        startMs: Long,
        endMs: Long,
        nextCueMs: Long?,
        minSpanMs: Long,
    ): AcousticLineProfile? {
        if (curve.durationMs <= startMs) return null
        // With crisp unblurred rawLevel (~25 ms smoothing), a 140 ms guard stops next-line onset
        // bleed without cutting close legato endings.
        val guardedEnd = if (nextCueMs != null && endMs >= nextCueMs && endMs - startMs > minSpanMs + 220L) {
            maxOf(startMs + minSpanMs, nextCueMs - 140L)
        } else {
            endMs
        }
        val scanEnd = minOf(guardedEnd, curve.durationMs)
        val span = scanEnd - startMs
        if (span < SAMPLE_STEP_MS * 3L) return null

        val count = ((span / SAMPLE_STEP_MS).toInt() + 1).coerceIn(3, 620)
        val rawLevels = FloatArray(count)
        val onsets = FloatArray(count)
        var peak = 0f
        for (i in 0 until count) {
            val t = (startMs + i * SAMPLE_STEP_MS).toDouble()
            val v = curve.rawLevel(t).coerceIn(0f, 1f)
            rawLevels[i] = v
            onsets[i] = curve.onset(t).coerceIn(0f, 1f)
            if (v > peak) peak = v
        }
        if (peak < 0.08f) return null

        val onsetThreshold = maxOf(0.055f, peak * 0.14f)
        val offsetThreshold = maxOf(0.045f, peak * 0.12f)
        var firstIdx = 0
        val maxOnsetIdx = ((minOf(850L, span / 3L)) / SAMPLE_STEP_MS).toInt().coerceIn(0, count - 2)
        while (firstIdx < maxOnsetIdx && rawLevels[firstIdx] < onsetThreshold) firstIdx++

        var lastIdx = count - 1
        while (lastIdx > firstIdx + 1 && rawLevels[lastIdx] < offsetThreshold) lastIdx--

        // Guard against a tiny next-line pick-up vocal separated by a >= 1,100 ms silent valley.
        val minBodyIdx = (firstIdx + (maxOf(minSpanMs, 600L) / SAMPLE_STEP_MS).toInt()).coerceAtMost(lastIdx)
        val minGapFrames = (1_100L / SAMPLE_STEP_MS).toInt()
        var silentRun = 0
        var valleyStart = -1
        for (i in minBodyIdx..lastIdx) {
            if (rawLevels[i] < offsetThreshold) {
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
        val rawActiveEnd = minOf(endMs, startMs + lastIdx * SAMPLE_STEP_MS + 100L)
        val activeEnd = maxOf(rawActiveEnd, minOf(endMs, activeStart + minSpanMs))
        val endIdx = (((activeEnd - startMs) / SAMPLE_STEP_MS).toInt()).coerceIn(firstIdx + 1, count - 1)

        val segLen = endIdx - firstIdx + 1
        val rawNorm = FloatArray(segLen)
        val segOnset = FloatArray(segLen)
        val segSustain = FloatArray(segLen)
        val invPeak = 1f / peak
        for (k in 0 until segLen) {
            val src = firstIdx + k
            val v = (rawLevels[src] * invPeak).coerceIn(0f, 1f)
            val o = onsets[src]
            rawNorm[k] = v
            segOnset[k] = o
            val prevV = if (k > 0) rawNorm[k - 1] else v
            val flatness = (1f - minOf(1f, abs(v - prevV) * 5f))
            // High vocal energy + flat envelope + no attack = steady held vowel plateau.
            segSustain[k] = (v * (1f - o) * flatness).coerceIn(0f, 1f)
        }
        return AcousticLineProfile(activeStart, activeEnd, rawNorm, segOnset, segSustain)
    }

    private val englishFunctionWords = setOf(
        "a", "an", "the", "to", "of", "in", "on", "at", "by", "for", "and", "or", "but",
        "is", "are", "was", "were", "be", "been", "it", "its", "that", "as", "with", "from",
        "this", "into", "than", "then", "so", "if", "my", "your", "our", "his", "her", "their",
    )

    private fun isJapaneseSmallYoon(ch: Char): Boolean = ch in "ゃゅょぁぃぅぇぉゎャュョァィゥェォヮ"
    private fun isJapaneseSokuon(ch: Char): Boolean = ch == 'っ' || ch == 'ッ'
    private fun isJapaneseLongMark(ch: Char): Boolean = ch == 'ー'
    private fun isJapaneseNasalMora(ch: Char): Boolean = ch == 'ん' || ch == 'ン'

    private fun countRubyMorae(ruby: String): Float {
        var morae = 0f
        for (ch in ruby) {
            when {
                ch.isWhitespace() -> Unit
                isJapaneseSmallYoon(ch) -> morae += 0.05f
                isJapaneseSokuon(ch) -> morae += 0.55f
                isJapaneseLongMark(ch) -> morae += 0.85f
                isJapaneseNasalMora(ch) -> morae += 0.85f
                else -> morae += 1.0f
            }
        }
        return morae.coerceAtLeast(1.0f)
    }

    private fun hangulSyllableWeight(code: Int): Float {
        val s = code - 0xAC00
        val medial = (s % 588) / 28
        val tail = s % 28
        // Compound diphthongs (wa, wae, oe, wo, we, wi, ui) carry slight glide length.
        val diphthongBonus = if (medial in setOf(9, 10, 11, 14, 15, 16, 19)) 0.08f else 0f
        val codaWeight = when (tail) {
            0 -> 0.94f // open syllable
            4, 8, 16, 21 -> 1.18f // resonant nasal/liquid batchim (ㄴ, ㄹ, ㅁ, ㅇ)
            else -> 1.08f // obstruent batchim
        }
        return codaWeight + diphthongBonus
    }

    private fun tokenizeProsodic(
        text: String,
        rubySpans: List<LyricRubySpan> = emptyList(),
    ): List<ProsodicToken> {
        val raw = ArrayList<ProsodicToken>()
        var wordStart = -1
        var wordEnd = -1
        var consecutiveSpaces = 0

        // Precompute ruby-derived mora weight per Kanji char when TTML furigana is present.
        val rubyCharWeight = if (rubySpans.isEmpty()) null else {
            FloatArray(text.length) { 0f }.also { weights ->
                for (span in rubySpans) {
                    val s = span.startChar.coerceIn(0, text.length)
                    val e = span.endChar.coerceIn(s, text.length)
                    val baseLen = (e - s).coerceAtLeast(1)
                    val perChar = (countRubyMorae(span.text) / baseLen).coerceIn(0.85f, 2.4f)
                    for (idx in s until e) weights[idx] = perChar
                }
            }
        }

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
            val ch = if (code <= 0xFFFF) code.toChar() else '\u0000'
            val script = UnicodeScript.of(code)
            when {
                Character.isWhitespace(code) || Character.isSpaceChar(code) -> {
                    flushWord()
                    consecutiveSpaces++
                    if (consecutiveSpaces >= 2 || code == 0x3000) {
                        applyInterClausePause(0.85f)
                    }
                }
                isJapaneseLongMark(ch) -> {
                    flushWord()
                    consecutiveSpaces = 0
                    if (raw.isNotEmpty() && raw.last().end == start) {
                        val last = raw.last()
                        raw[raw.lastIndex] = last.copy(end = end, weight = last.weight + 0.78f)
                    } else {
                        raw += ProsodicToken(start, end, 0.85f)
                    }
                }
                isJapaneseSmallYoon(ch) -> {
                    flushWord()
                    consecutiveSpaces = 0
                    if (raw.isNotEmpty() && raw.last().end == start) {
                        // Attach small yōon glide (ゃ/ゅ/ょ/ぁ/ぃ/ぅ/ぇ/ぉ) to its preceding mora so "しゃ" stays 1 cue.
                        val last = raw.last()
                        raw[raw.lastIndex] = last.copy(end = end, weight = last.weight + 0.08f)
                    } else {
                        raw += ProsodicToken(start, end, 0.85f)
                    }
                }
                isJapaneseSokuon(ch) -> {
                    flushWord()
                    consecutiveSpaces = 0
                    if (raw.isNotEmpty() && raw.last().end == start) {
                        // Geminate sokuon (っ/ッ) acts as a crisp pre-plosive hold rather than a separate vowel attack.
                        val last = raw.last()
                        raw[raw.lastIndex] = last.copy(
                            end = end,
                            weight = last.weight + 0.36f,
                            pauseAfterWeight = maxOf(last.pauseAfterWeight, 0.16f),
                        )
                    } else {
                        raw += ProsodicToken(start, end, 0.45f)
                    }
                }
                script in eastAsianScripts -> {
                    flushWord()
                    consecutiveSpaces = 0
                    val weight = when {
                        rubyCharWeight != null && start in rubyCharWeight.indices && rubyCharWeight[start] > 0f ->
                            rubyCharWeight[start]
                        code in 0xAC00..0xD7A3 -> hangulSyllableWeight(code)
                        isJapaneseNasalMora(ch) -> 0.84f
                        else -> 1.0f
                    }
                    raw += ProsodicToken(start, end, weight)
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
        val last = raw.last()
        raw[raw.lastIndex] = last.copy(weight = last.weight * 1.24f, pauseAfterWeight = 0f)
        return raw
    }

    internal fun latinWordWeight(word: String): Float {
        val lowerWord = word.lowercase(Locale.ROOT).trim('\'', '’', '-')
        if (lowerWord.isEmpty()) return 0.85f
        var syllables = 0
        var prevVowel = false
        for (ch in lowerWord) {
            val vowel = ch in "aeiouy"
            if (vowel && !prevVowel) syllables++
            prevVowel = vowel
        }
        val endsWithSyllabicLe = lowerWord.length >= 4 &&
            lowerWord.endsWith("le") &&
            lowerWord[lowerWord.length - 3] !in "aeiouy"
        if (lowerWord.length > 2 && lowerWord.endsWith('e') && !endsWithSyllabicLe && syllables > 1) {
            syllables--
        }
        // Silent past-tense "-ed" (e.g. "walked", "loved") except after t/d ("wanted", "needed").
        if (lowerWord.length > 3 && lowerWord.endsWith("ed") && syllables > 1) {
            val beforeEd = lowerWord[lowerWord.length - 3]
            if (beforeEd !in "td" && beforeEd !in "aeiouy") {
                syllables--
            }
        }
        val effectiveSyllables = syllables.coerceAtLeast(1)
        val base = (effectiveSyllables * 0.92f + lowerWord.length * 0.08f).coerceIn(0.95f, 4.8f)
        return if (lowerWord in englishFunctionWords) {
            (base * 0.76f).coerceAtLeast(0.66f)
        } else {
            base
        }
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
