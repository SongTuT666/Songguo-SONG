package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.remote.isPlaceholderLyricLine
import com.songguomusic.app.lyrics.alignment.AlignedPage
import com.songguomusic.app.visual.emily.SongVocalCurve
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

internal data class AcousticRefinementSummary(
    val globalShiftMs: Long,
    val correlationPeak: Float,
    val trimmedSustainCount: Int,
    val carvedBreathGapCount: Int,
    val extendedSustainCount: Int = 0,
    val lineEntrySnapCount: Int = 0,
    val interiorBoundarySnapCount: Int = 0,
) {
    val totalNoteRefinements: Int
        get() = trimmedSustainCount + extendedSustainCount + carvedBreathGapCount +
            lineEntrySnapCount + interiorBoundarySnapCount

    val changed: Boolean
        get() = globalShiftMs != 0L || totalNoteRefinements > 0

    fun compactBadge(): String? {
        if (!changed) return null
        val parts = ArrayList<String>(2)
        if (globalShiftMs != 0L) {
            val sign = if (globalShiftMs > 0L) "+" else "-"
            parts += "校准 $sign${abs(globalShiftMs)}ms"
        }
        val noteTotal = totalNoteRefinements
        if (noteTotal > 0) parts += "精修 ${noteTotal} 处音长"
        return parts.joinToString(" · ")
    }
}

internal data class AcousticRefinementResult(
    val document: LyricDocument,
    val summary: AcousticRefinementSummary,
    val changedIndices: IntArray,
)

/**
 * Acoustic ground-truth refiner (v2) for authentic word-timed lyrics (`NATIVE_WORD` / `AI_ALIGNED`).
 *
 * Uses the song's real 50 Hz AI [SongVocalCurve] (`rawLevel` + `onset`) to:
 * 1. Auto-align global master offset (onset-weighted masked NCC over ±600 ms with parabolic sub-frame peak).
 * 2. Snap isolated line vocal entries (±180 ms) after genuine silent gaps so chorus/verse openings lock dead-on.
 * 3. Trim inflated "virtual long tails" on phrase/clause-final words while never clipping held notes.
 * 4. Extend truncated real sustained notes when the singer clearly holds the vowel into an open gap.
 * 5. Carve intra-line breath gaps and micro-snap mechanical interior provider boundaries (±80 ms) onto
 *    real syllable attacks (preserving hand-mastered TTML interior timings untouched).
 */
internal object AcousticLyricTimingRefiner {
    private const val HOP_MS = 20L
    private const val MIN_CURVE_DURATION_MS = 6_000L
    private const val MIN_LINES_FOR_GLOBAL_SHIFT = 6
    private const val MIN_SPAN_FOR_GLOBAL_SHIFT_MS = 10_000L
    private const val MAX_SHIFT_FRAMES = 30 // ±600 ms @ 20 ms/frame
    private const val MIN_APPLY_SHIFT_MS = 30L
    private const val MAX_APPLY_SHIFT_MS = 580L
    private const val MIN_CORRELATION_PEAK = 0.32f
    private const val MIN_CORRELATION_GAIN_OVER_ZERO = 0.016f
    private const val MIN_CORRELATION_MARGIN_OVER_BACKGROUND = 0.065f

    private const val MIN_PRE_LINE_SILENCE_MS = 260L
    private const val MAX_LINE_ENTRY_SNAP_MS = 180L
    private const val MIN_LINE_ENTRY_SNAP_MS = 40L

    private const val MIN_TRAILING_CANDIDATE_MS = 520L
    private const val MIN_TRAILING_SILENT_FRAMES = 9 // 180 ms continuous silence
    private const val TRAILING_RELEASE_MARGIN_MS = 90L
    private const val MIN_TRAILING_SAVING_MS = 140L
    private const val MIN_WORD_RETAINED_MS = 200L

    private const val MIN_EXTEND_GAP_MS = 220L
    private const val MIN_EXTEND_GAIN_MS = 160L
    private const val MAX_EXTEND_ADDED_MS = 2_000L
    private const val MAX_EXTENDED_WORD_MS = 3_400L
    private const val EXTEND_GUARD_BEFORE_NEXT_MS = 80L
    private const val EXTEND_RELEASE_TAIL_MS = 65L

    private const val MIN_BREATH_CANDIDATE_MS = 580L
    private const val MAX_GLUED_GAP_MS = 45L
    private const val MIN_BREATH_SILENT_FRAMES = 9 // 180 ms continuous breath silence
    private const val BREATH_RELEASE_MARGIN_MS = 55L

    private const val MAX_INTERIOR_SNAP_FRAMES = 4 // ±80 ms
    private const val MIN_INTERIOR_WORD_MS = 90L

    fun refine(
        document: LyricDocument,
        curve: SongVocalCurve?,
        trackDurationMs: Long,
    ): AcousticRefinementResult? {
        if (curve == null || curve.durationMs < MIN_CURVE_DURATION_MS || document.lines.isEmpty()) return null

        val authenticIndices = ArrayList<Int>()
        for (i in document.lines.indices) {
            if (isRefinableLine(document.lines[i])) authenticIndices += i
        }
        if (authenticIndices.size < 2) return null

        val totalFrames = (curve.durationMs / HOP_MS).toInt().coerceAtMost(45_000)
        if (totalFrames < 100) return null

        // Sample crisp 50 Hz raw vocal presence & syllable onset once for the track.
        val rawVocal = FloatArray(totalFrames)
        val vocalOnset = FloatArray(totalFrames)
        var activeFrames = 0
        for (f in 0 until totalFrames) {
            val t = f * HOP_MS.toDouble()
            val v = curve.rawLevel(t).coerceIn(0f, 1f)
            rawVocal[f] = v
            vocalOnset[f] = curve.onset(t).coerceIn(0f, 1f)
            if (v >= 0.14f) activeFrames++
        }
        // Fail closed on pure instrumental or low-evidence tracks.
        if (activeFrames < maxOf(25, (totalFrames * 0.035f).toInt())) return null

        val isTtmlMastered = document.metadata["format"] == "ttml"

        // Pass 1: Whole-track onset-weighted vocal-lyric cross-correlation auto-sync.
        val (globalShiftMs, corrPeak) = if (authenticIndices.size >= MIN_LINES_FOR_GLOBAL_SHIFT) {
            estimateGlobalShiftMs(document.lines, authenticIndices, rawVocal, vocalOnset, totalFrames)
        } else {
            0L to 0f
        }

        val maxEndBound = maxOf(trackDurationMs, curve.durationMs).coerceAtLeast(1L)

        // Apply global shift across all lines first so neighboring bounds are consistent.
        val shiftedAll = ArrayList<LyricLine>(document.lines.size)
        for (i in document.lines.indices) {
            val originalLine = document.lines[i]
            shiftedAll += if (globalShiftMs != 0L) {
                shiftLinePreservingOrder(originalLine, globalShiftMs, maxEndBound)
            } else {
                originalLine
            }
        }

        val outLines = ArrayList<LyricLine>(shiftedAll.size)
        val changedIndices = ArrayList<Int>()
        var lineEntrySnapCount = 0
        var trimmedSustainCount = 0
        var extendedSustainCount = 0
        var carvedBreathGapCount = 0
        var interiorBoundarySnapCount = 0
        var prevMainLineEndMs = 0L

        for (i in shiftedAll.indices) {
            val originalLine = document.lines[i]
            val baseLine = shiftedAll[i]

            if (!isRefinableLine(baseLine)) {
                outLines += baseLine
                if (!baseLine.isBackground && baseLine.timeMs >= 0L) {
                    val estEnd = baseLine.words.maxOfOrNull { safeAdd(it.timeMs, it.durationMs) }
                        ?: baseLine.durationMs?.let { safeAdd(baseLine.timeMs, it) }
                        ?: baseLine.timeMs
                    if (estEnd > prevMainLineEndMs) prevMainLineEndMs = estEnd
                }
                if (baseLine !== originalLine) changedIndices += i
                continue
            }

            val nextMainStartMs = findNextMainLineStartMs(shiftedAll, i) ?: maxEndBound

            // Pass 2: Per-line vocal entry anchor after clear silence (skip already hand-mastered TTML).
            val entrySnappedLine = if (!isTtmlMastered) {
                val snapped = snapLineVocalEntry(
                    line = baseLine,
                    prevLineEndMs = prevMainLineEndMs,
                    nextLineStartMs = nextMainStartMs,
                    rawVocal = rawVocal,
                    vocalOnset = vocalOnset,
                    totalFrames = totalFrames,
                )
                if (snapped != null) {
                    lineEntrySnapCount++
                    snapped
                } else {
                    baseLine
                }
            } else {
                baseLine
            }

            // Pass 3 & 4a: Per-word trailing trim, truncated sustain extension, and intra-line breath carving.
            var lineTrimmed = 0
            var lineExtended = 0
            var lineCarved = 0
            var lineInteriorSnapped = 0
            val words = entrySnappedLine.words
            val workingWords = ArrayList<LyricWord>(words.size)

            for (wIdx in words.indices) {
                val word = words[wIdx]
                val nextWord = words.getOrNull(wIdx + 1)
                val isLineFinal = wIdx == words.lastIndex
                val isClauseFinal = !isLineFinal && isFollowedByClauseBreak(entrySnappedLine.text, word, nextWord)
                val hardCeilingMs = when {
                    nextWord != null -> nextWord.timeMs
                    else -> minOf(nextMainStartMs, maxEndBound)
                }

                var adjusted = word
                if (isLineFinal || isClauseFinal) {
                    val trimmed = trimVirtualTrailingSustain(adjusted, rawVocal, totalFrames)
                    if (trimmed != null) {
                        adjusted = trimmed
                        lineTrimmed++
                    } else {
                        val extended = extendTruncatedSustain(
                            word = adjusted,
                            nextBoundaryMs = hardCeilingMs,
                            rawVocal = rawVocal,
                            vocalOnset = vocalOnset,
                            totalFrames = totalFrames,
                        )
                        if (extended != null) {
                            adjusted = extended
                            lineExtended++
                        }
                    }
                } else if (nextWord != null) {
                    val carved = carveIntraLineBreathGap(adjusted, nextWord, rawVocal, totalFrames)
                    if (carved != null) {
                        adjusted = carved
                        lineCarved++
                    }
                }
                workingWords += adjusted
            }

            // Pass 4b: Interior glued syllable boundary micro-snap (±80 ms) for mechanical provider timings.
            if (!isTtmlMastered && workingWords.size >= 3) {
                lineInteriorSnapped = snapInteriorWordBoundaries(workingWords, rawVocal, vocalOnset, totalFrames)
            }

            trimmedSustainCount += lineTrimmed
            extendedSustainCount += lineExtended
            carvedBreathGapCount += lineCarved
            interiorBoundarySnapCount += lineInteriorSnapped

            val wordsChanged = lineTrimmed > 0 || lineExtended > 0 || lineCarved > 0 || lineInteriorSnapped > 0
            val finalLine = if (wordsChanged) {
                val oldMaxEnd = entrySnappedLine.words.maxOfOrNull { safeAdd(it.timeMs, it.durationMs) } ?: entrySnappedLine.timeMs
                val newMaxEnd = workingWords.maxOfOrNull { safeAdd(it.timeMs, it.durationMs) } ?: entrySnappedLine.timeMs
                val updatedDuration = entrySnappedLine.durationMs?.let { dur ->
                    val oldLineEnd = safeAdd(entrySnappedLine.timeMs, dur)
                    if (newMaxEnd > oldLineEnd) {
                        (newMaxEnd - entrySnappedLine.timeMs).coerceAtLeast(1L)
                    } else if (oldMaxEnd > entrySnappedLine.timeMs && abs(oldLineEnd - oldMaxEnd) <= 180L && newMaxEnd > entrySnappedLine.timeMs) {
                        (newMaxEnd - entrySnappedLine.timeMs).coerceAtLeast(1L)
                    } else {
                        dur
                    }
                }
                entrySnappedLine.copy(words = workingWords, durationMs = updatedDuration)
            } else {
                entrySnappedLine
            }

            val finalEnd = finalLine.words.maxOfOrNull { safeAdd(it.timeMs, it.durationMs) } ?: finalLine.timeMs
            if (finalEnd > prevMainLineEndMs) prevMainLineEndMs = finalEnd

            outLines += finalLine
            if (finalLine !== originalLine) changedIndices += i
        }

        val summary = AcousticRefinementSummary(
            globalShiftMs = globalShiftMs,
            correlationPeak = corrPeak,
            trimmedSustainCount = trimmedSustainCount,
            carvedBreathGapCount = carvedBreathGapCount,
            extendedSustainCount = extendedSustainCount,
            lineEntrySnapCount = lineEntrySnapCount,
            interiorBoundarySnapCount = interiorBoundarySnapCount,
        )
        if (!summary.changed) return null

        val nextMeta = LinkedHashMap(document.metadata).apply {
            put("acoustic_refined", "true")
            if (globalShiftMs != 0L) put("acoustic_shift_ms", globalShiftMs.toString())
            if (trimmedSustainCount > 0) put("acoustic_trimmed_sustains", trimmedSustainCount.toString())
            if (extendedSustainCount > 0) put("acoustic_extended_sustains", extendedSustainCount.toString())
            if (carvedBreathGapCount > 0) put("acoustic_carved_breaths", carvedBreathGapCount.toString())
            if (lineEntrySnapCount > 0) put("acoustic_snapped_entries", lineEntrySnapCount.toString())
            if (interiorBoundarySnapCount > 0) put("acoustic_snapped_boundaries", interiorBoundarySnapCount.toString())
        }
        return AcousticRefinementResult(
            document = document.copy(lines = outLines, metadata = nextMeta),
            summary = summary,
            changedIndices = changedIndices.toIntArray(),
        )
    }

    fun buildOverlay(
        original: LyricDocument,
        baseDisplay: LyricDocument,
        curve: SongVocalCurve?,
        trackDurationMs: Long,
    ): Pair<AlignedPage, AcousticRefinementSummary>? {
        val refined = refine(baseDisplay, curve, trackDurationMs) ?: return null
        val page = AlignedPage(
            original = original,
            display = refined.document,
            timeline = LyricTimeline(refined.document),
            commitBeforeMs = Long.MAX_VALUE,
            changed = refined.changedIndices,
        )
        return page to refined.summary
    }

    private fun isRefinableLine(line: LyricLine): Boolean =
        (line.timingSource == LyricTimingSource.NATIVE_WORD || line.timingSource == LyricTimingSource.AI_ALIGNED) &&
            !line.isBackground &&
            line.words.isNotEmpty() &&
            line.text.isNotBlank() &&
            !LrcParser.isLyricCreditLine(line.text) &&
            !isPlaceholderLyricLine(line.text)

    private fun findNextMainLineStartMs(lines: List<LyricLine>, currentIndex: Int): Long? {
        val curTime = lines[currentIndex].timeMs
        for (i in (currentIndex + 1) until lines.size) {
            val l = lines[i]
            if (!l.isBackground && l.text.isNotBlank() && l.timeMs > curTime) {
                return l.words.minOfOrNull { it.timeMs } ?: l.timeMs
            }
        }
        return null
    }

    private fun estimateGlobalShiftMs(
        lines: List<LyricLine>,
        authenticIndices: List<Int>,
        rawVocal: FloatArray,
        vocalOnset: FloatArray,
        totalFrames: Int,
    ): Pair<Long, Float> {
        var minWordMs = Long.MAX_VALUE
        var maxWordMs = 0L
        val expectedActivity = FloatArray(totalFrames)
        val expectedOnset = FloatArray(totalFrames)
        val mask = BooleanArray(totalFrames)
        var maskCount = 0

        for (idx in authenticIndices) {
            val line = lines[idx]
            val lineStart = line.words.minOf { it.timeMs }
            val lineEnd = line.words.maxOf { safeAdd(it.timeMs, minOf(it.durationMs, 1_500L)) }
            if (lineStart < minWordMs) minWordMs = lineStart
            if (lineEnd > maxWordMs) maxWordMs = lineEnd

            val maskFrom = ((lineStart - 800L) / HOP_MS).toInt().coerceIn(MAX_SHIFT_FRAMES, totalFrames - 1 - MAX_SHIFT_FRAMES)
            val maskTo = ((lineEnd + 800L) / HOP_MS).toInt().coerceIn(maskFrom, totalFrames - 1 - MAX_SHIFT_FRAMES)
            for (f in maskFrom..maskTo) {
                if (!mask[f]) {
                    mask[f] = true
                    maskCount++
                }
            }

            for (wIdx in line.words.indices) {
                val w = line.words[wIdx]
                val fStart = (w.timeMs / HOP_MS).toInt().coerceIn(0, totalFrames - 1)
                val effectiveEnd = safeAdd(w.timeMs, minOf(w.durationMs.coerceAtLeast(60L), 1_200L))
                val fEnd = (effectiveEnd / HOP_MS).toInt().coerceIn(fStart, totalFrames - 1)
                for (f in fStart..fEnd) expectedActivity[f] = 1f
                // Phrase-initial syllables carry extra onset weight since entry edges are sharpest.
                val onsetWeight = if (wIdx == 0) 1.35f else 0.90f
                if (expectedOnset[fStart] < onsetWeight) expectedOnset[fStart] = onsetWeight
                if (fStart > 0 && expectedOnset[fStart - 1] < onsetWeight * 0.45f) {
                    expectedOnset[fStart - 1] = onsetWeight * 0.45f
                }
                if (fStart + 1 < totalFrames && expectedOnset[fStart + 1] < onsetWeight * 0.45f) {
                    expectedOnset[fStart + 1] = onsetWeight * 0.45f
                }
            }
        }

        if (maxWordMs - minWordMs < MIN_SPAN_FOR_GLOBAL_SHIFT_MS || maskCount < 120) return 0L to 0f
        if (totalFrames * HOP_MS < minWordMs + (maxWordMs - minWordMs) * 0.55) return 0L to 0f

        val activeIndices = IntArray(maskCount)
        var ptr = 0
        for (f in 0 until totalFrames) if (mask[f]) activeIndices[ptr++] = f

        val scores = FloatArray(MAX_SHIFT_FRAMES * 2 + 1)
        var bestIdx = MAX_SHIFT_FRAMES
        var bestScore = Float.NEGATIVE_INFINITY

        for (s in -MAX_SHIFT_FRAMES..MAX_SHIFT_FRAMES) {
            val actNcc = maskedNcc(rawVocal, expectedActivity, activeIndices, s)
            val onsetNcc = maskedNcc(vocalOnset, expectedOnset, activeIndices, s)
            val combined = 0.44f * actNcc + 0.56f * onsetNcc
            val slot = s + MAX_SHIFT_FRAMES
            scores[slot] = combined
            if (combined > bestScore) {
                bestScore = combined
                bestIdx = slot
            }
        }

        val zeroScore = scores[MAX_SHIFT_FRAMES]
        if (bestScore < MIN_CORRELATION_PEAK || bestScore - zeroScore < MIN_CORRELATION_GAIN_OVER_ZERO) {
            return 0L to bestScore
        }

        var bgSum = 0f
        var bgCount = 0
        for (i in scores.indices) {
            if (abs(i - bestIdx) > 8) {
                bgSum += scores[i]
                bgCount++
            }
        }
        val bgMean = if (bgCount > 0) bgSum / bgCount else 0f
        if (bestScore - bgMean < MIN_CORRELATION_MARGIN_OVER_BACKGROUND) {
            return 0L to bestScore
        }

        // Sub-frame parabolic refinement around discrete peak.
        val rawShiftFrames = (bestIdx - MAX_SHIFT_FRAMES).toFloat()
        val refinedFrames = if (bestIdx in 1 until scores.lastIndex) {
            val yL = scores[bestIdx - 1]
            val yC = scores[bestIdx]
            val yR = scores[bestIdx + 1]
            val denom = (yL - 2f * yC + yR)
            val sub = if (abs(denom) > 1e-5f) (0.5f * (yL - yR) / denom).coerceIn(-0.5f, 0.5f) else 0f
            rawShiftFrames + sub
        } else {
            rawShiftFrames
        }

        val shiftMs = (refinedFrames * HOP_MS).roundToLong()
        if (abs(shiftMs) !in MIN_APPLY_SHIFT_MS..MAX_APPLY_SHIFT_MS) return 0L to bestScore
        return shiftMs to bestScore
    }

    private fun snapLineVocalEntry(
        line: LyricLine,
        prevLineEndMs: Long,
        nextLineStartMs: Long,
        rawVocal: FloatArray,
        vocalOnset: FloatArray,
        totalFrames: Int,
    ): LyricLine? {
        val firstWord = line.words.firstOrNull() ?: return null
        val startMs = firstWord.timeMs
        if (startMs < prevLineEndMs + MIN_PRE_LINE_SILENCE_MS) return null
        val f0 = (startMs / HOP_MS).toInt()
        if (f0 < 10 || f0 >= totalFrames - 12) return null

        val lastWordEnd = line.words.maxOf { safeAdd(it.timeMs, it.durationMs) }
        val maxShiftFrames = (MAX_LINE_ENTRY_SNAP_MS / HOP_MS).toInt()

        // Determine local line peak to set adaptive voice threshold.
        val scanEnd = ((minOf(lastWordEnd, startMs + 2_400L)) / HOP_MS).toInt().coerceIn(f0 + 4, totalFrames - 1)
        var linePeak = 0f
        for (f in f0..scanEnd) if (rawVocal[f] > linePeak) linePeak = rawVocal[f]
        if (linePeak < 0.24f) return null

        val quietCeil = maxOf(0.11f, linePeak * 0.22f)
        val activeFloor = maxOf(0.24f, linePeak * 0.42f)

        var detectedEntryFrame = -1
        if (rawVocal[f0] < quietCeil && rawVocal[minOf(f0 + 1, totalFrames - 1)] < activeFloor) {
            // Case A: Lyric starts early inside silence — find true vocal attack forward within +180 ms.
            val hi = minOf(totalFrames - 4, f0 + maxShiftFrames)
            for (f in (f0 + 2)..hi) {
                val sustained = rawVocal[f] >= activeFloor &&
                    rawVocal[f + 1] >= activeFloor * 0.85f &&
                    rawVocal[f + 2] >= activeFloor * 0.75f
                if (sustained && (vocalOnset[f] >= 0.28f || rawVocal[f] - rawVocal[f - 1] >= 0.14f)) {
                    detectedEntryFrame = f
                    break
                }
            }
        } else if (rawVocal[f0] >= activeFloor) {
            // Case B: Lyric starts late after singer already entered — find true edge backward within -180 ms.
            val lo = maxOf(6, f0 - maxShiftFrames)
            var edge = f0
            while (edge > lo && rawVocal[edge - 1] >= activeFloor * 0.80f) {
                edge--
            }
            if (edge < f0 - 1) {
                // Confirm genuine quiet floor right before that earlier edge (at least 4 quiet frames).
                var quietBefore = 0
                for (q in (edge - 1) downTo maxOf(0, edge - 6)) {
                    if (rawVocal[q] < quietCeil) quietBefore++ else break
                }
                if (quietBefore >= 4) {
                    detectedEntryFrame = edge
                }
            }
        }

        if (detectedEntryFrame < 0) return null
        val deltaMs = detectedEntryFrame * HOP_MS - startMs
        if (abs(deltaMs) !in MIN_LINE_ENTRY_SNAP_MS..MAX_LINE_ENTRY_SNAP_MS) return null
        if (startMs + deltaMs < prevLineEndMs + 40L) return null
        if (lastWordEnd + deltaMs > nextLineStartMs - 40L) return null

        val shiftedWords = line.words.map { w ->
            w.copy(timeMs = (w.timeMs + deltaMs).coerceAtLeast(0L))
        }
        val newLineTime = (line.timeMs + deltaMs).coerceAtLeast(0L)
        return line.copy(timeMs = newLineTime, words = shiftedWords)
    }

    private fun maskedNcc(
        audio: FloatArray,
        lyric: FloatArray,
        indices: IntArray,
        shiftFrames: Int,
    ): Float {
        var sumA = 0.0
        var sumL = 0.0
        val count = indices.size
        for (k in 0 until count) {
            val f = indices[k]
            sumA += audio[f + shiftFrames]
            sumL += lyric[f]
        }
        val meanA = sumA / count
        val meanL = sumL / count
        var num = 0.0
        var denA = 0.0
        var denL = 0.0
        for (k in 0 until count) {
            val f = indices[k]
            val da = audio[f + shiftFrames] - meanA
            val dl = lyric[f] - meanL
            num += da * dl
            denA += da * da
            denL += dl * dl
        }
        val denom = sqrt(denA * denL)
        return if (denom > 1e-6) (num / denom).toFloat() else 0f
    }

    private fun shiftLinePreservingOrder(line: LyricLine, shiftMs: Long, maxEndMs: Long): LyricLine {
        if (line.timeMs < 0L || LrcParser.isLyricCreditLine(line.text)) return line
        val newLineTime = (line.timeMs + shiftMs).coerceIn(0L, maxEndMs)
        if (line.words.isEmpty()) {
            return if (newLineTime == line.timeMs) line else line.copy(timeMs = newLineTime)
        }
        val shiftedWords = line.words.map { w ->
            val shiftedStart = (w.timeMs + shiftMs).coerceIn(0L, maxEndMs)
            val maxDur = (maxEndMs - shiftedStart).coerceAtLeast(1L)
            w.copy(timeMs = shiftedStart, durationMs = w.durationMs.coerceAtMost(maxDur))
        }
        return line.copy(timeMs = newLineTime, words = shiftedWords)
    }

    private fun trimVirtualTrailingSustain(
        word: LyricWord,
        rawVocal: FloatArray,
        totalFrames: Int,
    ): LyricWord? {
        if (word.durationMs < MIN_TRAILING_CANDIDATE_MS) return null
        val startMs = word.timeMs
        val endMs = safeAdd(startMs, word.durationMs)
        val fStart = (startMs / HOP_MS).toInt().coerceIn(0, totalFrames - 1)
        val fEnd = ((endMs - 1L) / HOP_MS).toInt().coerceIn(fStart, totalFrames - 1)
        if (fEnd - fStart < MIN_TRAILING_SILENT_FRAMES + 5) return null

        var localPeak = 0f
        for (f in fStart..fEnd) {
            if (rawVocal[f] > localPeak) localPeak = rawVocal[f]
        }
        if (localPeak < 0.14f) return null

        val quietThreshold = maxOf(0.06f, localPeak * 0.15f)
        var silentTailFrames = 0
        var f = fEnd
        while (f > fStart && rawVocal[f] < quietThreshold) {
            silentTailFrames++
            f--
        }
        if (silentTailFrames < MIN_TRAILING_SILENT_FRAMES) return null

        val lastVoicedEndMs = (f + 1L) * HOP_MS
        val naturalEndMs = maxOf(startMs + MIN_WORD_RETAINED_MS, lastVoicedEndMs + TRAILING_RELEASE_MARGIN_MS)
        if (endMs - naturalEndMs < MIN_TRAILING_SAVING_MS) return null

        return word.copy(durationMs = (naturalEndMs - startMs).coerceAtLeast(MIN_WORD_RETAINED_MS))
    }

    /**
     * Extends a phrase/clause-final word when the provider cut its duration prematurely while the
     * singer is unmistakably still holding that sustained vowel into an open trailing gap.
     */
    private fun extendTruncatedSustain(
        word: LyricWord,
        nextBoundaryMs: Long,
        rawVocal: FloatArray,
        vocalOnset: FloatArray,
        totalFrames: Int,
    ): LyricWord? {
        if (word.durationMs !in 140L..1_800L) return null
        val startMs = word.timeMs
        val endMs = safeAdd(startMs, word.durationMs)
        val safeCeilingMs = minOf(
            nextBoundaryMs - EXTEND_GUARD_BEFORE_NEXT_MS,
            safeAdd(endMs, MAX_EXTEND_ADDED_MS),
            safeAdd(startMs, MAX_EXTENDED_WORD_MS),
        )
        if (safeCeilingMs - endMs < MIN_EXTEND_GAP_MS) return null

        val fStart = (startMs / HOP_MS).toInt().coerceIn(0, totalFrames - 1)
        val fEnd = (endMs / HOP_MS).toInt().coerceIn(fStart, totalFrames - 1)
        val fCeil = (safeCeilingMs / HOP_MS).toInt().coerceIn(fEnd, totalFrames - 1)
        if (fCeil - fEnd < 8) return null

        var localPeak = 0f
        for (f in fStart..fEnd) if (rawVocal[f] > localPeak) localPeak = rawVocal[f]
        if (localPeak < 0.24f) return null

        val bridgeFloor = maxOf(0.22f, localPeak * 0.36f)
        // Must be continuously voicing right across the provider's premature cutoff.
        if (rawVocal[fEnd] < bridgeFloor || rawVocal[minOf(fEnd + 1, fCeil)] < bridgeFloor * 0.90f) {
            return null
        }

        val holdFloor = maxOf(0.14f, localPeak * 0.22f)
        var lastStrongFrame = fEnd
        var briefDipUsed = false
        var f = fEnd + 1
        while (f <= fCeil) {
            val v = rawVocal[f]
            // Stop before an unrelated fresh ad-lib / phrase attack after an amplitude dip.
            if (f > fEnd + 3 && vocalOnset[f] >= 0.62f && rawVocal[f - 1] < holdFloor * 1.35f) {
                break
            }
            if (v >= holdFloor) {
                lastStrongFrame = f
                briefDipUsed = false
            } else if (!briefDipUsed && f + 1 <= fCeil && rawVocal[f + 1] >= holdFloor * 1.15f) {
                // Allow a single 20 ms vibrato trough inside a continuous held note.
                briefDipUsed = true
            } else {
                break
            }
            f++
        }

        val extendedEndMs = minOf(safeCeilingMs, (lastStrongFrame + 1L) * HOP_MS + EXTEND_RELEASE_TAIL_MS)
        if (extendedEndMs - endMs < MIN_EXTEND_GAIN_MS) return null
        return word.copy(durationMs = (extendedEndMs - startMs).coerceAtLeast(word.durationMs))
    }

    private fun carveIntraLineBreathGap(
        word: LyricWord,
        nextWord: LyricWord,
        rawVocal: FloatArray,
        totalFrames: Int,
    ): LyricWord? {
        if (word.durationMs < MIN_BREATH_CANDIDATE_MS) return null
        val wordEnd = safeAdd(word.timeMs, word.durationMs)
        if (nextWord.timeMs - wordEnd >= MAX_GLUED_GAP_MS) return null

        val fStart = (word.timeMs / HOP_MS).toInt().coerceIn(0, totalFrames - 1)
        val fEnd = ((minOf(wordEnd, nextWord.timeMs) - 1L) / HOP_MS).toInt().coerceIn(fStart, totalFrames - 1)
        if (fEnd - fStart < MIN_BREATH_SILENT_FRAMES + 7) return null

        val fMid = fStart + (fEnd - fStart) / 2
        var firstHalfPeak = 0f
        for (f in fStart..fMid) {
            if (rawVocal[f] > firstHalfPeak) firstHalfPeak = rawVocal[f]
        }
        if (firstHalfPeak < 0.16f) return null

        val quietThreshold = maxOf(0.055f, firstHalfPeak * 0.14f)
        var silentTailFrames = 0
        var f = fEnd
        while (f > fStart + 4 && rawVocal[f] < quietThreshold) {
            silentTailFrames++
            f--
        }
        if (silentTailFrames < MIN_BREATH_SILENT_FRAMES) return null

        val naturalEndMs = maxOf(word.timeMs + 200L, (f + 1L) * HOP_MS + BREATH_RELEASE_MARGIN_MS)
        if (wordEnd - naturalEndMs < 130L) return null
        return word.copy(durationMs = naturalEndMs - word.timeMs)
    }

    /**
     * Micro-snaps mechanical interior glued word boundaries (±80 ms) when the original provider
     * timestamp slices through a steady held vowel while a sharp real syllable onset sits nearby.
     */
    private fun snapInteriorWordBoundaries(
        words: MutableList<LyricWord>,
        rawVocal: FloatArray,
        vocalOnset: FloatArray,
        totalFrames: Int,
    ): Int {
        var snappedCount = 0
        for (i in 0 until words.lastIndex) {
            val left = words[i]
            val right = words[i + 1]
            val leftEnd = safeAdd(left.timeMs, left.durationMs)
            val gap = right.timeMs - leftEnd
            if (gap < 0L || gap > 40L) continue
            if (left.durationMs < MIN_INTERIOR_WORD_MS + 40L && right.durationMs < MIN_INTERIOR_WORD_MS + 40L) continue

            val f0 = (right.timeMs / HOP_MS).toInt()
            if (f0 < MAX_INTERIOR_SNAP_FRAMES + 1 || f0 >= totalFrames - MAX_INTERIOR_SNAP_FRAMES - 1) continue

            // If original boundary already aligns with an onset or quiet consonant gap, keep it untouched.
            val origNearOnset = maxOf(vocalOnset[f0 - 1], vocalOnset[f0], vocalOnset[f0 + 1])
            if (origNearOnset >= 0.30f || rawVocal[f0] < 0.18f) continue

            val minBoundaryMs = left.timeMs + MIN_INTERIOR_WORD_MS
            val maxBoundaryMs = safeAdd(right.timeMs, right.durationMs) - MIN_INTERIOR_WORD_MS
            if (maxBoundaryMs <= minBoundaryMs) continue

            var bestFrame = -1
            var bestScore = 0f
            for (d in -MAX_INTERIOR_SNAP_FRAMES..MAX_INTERIOR_SNAP_FRAMES) {
                if (abs(d) < 2) continue
                val f = f0 + d
                val candidateMs = f * HOP_MS
                if (candidateMs !in minBoundaryMs..maxBoundaryMs) continue
                val onset = vocalOnset[f]
                if (onset < 0.44f) continue
                // Favor sharp local maxima close to original boundary.
                if (onset < vocalOnset[f - 1] || onset < vocalOnset[f + 1]) continue
                val score = onset - abs(d) * 0.035f
                if (score > bestScore) {
                    bestScore = score
                    bestFrame = f
                }
            }
            if (bestFrame < 0) continue

            val newBoundaryMs = bestFrame * HOP_MS
            val newLeftDur = (newBoundaryMs - left.timeMs).coerceAtLeast(MIN_INTERIOR_WORD_MS)
            val rightEnd = safeAdd(right.timeMs, right.durationMs)
            val newRightDur = (rightEnd - newBoundaryMs).coerceAtLeast(MIN_INTERIOR_WORD_MS)
            words[i] = left.copy(durationMs = newLeftDur)
            words[i + 1] = right.copy(timeMs = newBoundaryMs, durationMs = newRightDur)
            snappedCount++
        }
        return snappedCount
    }

    private fun isFollowedByClauseBreak(lineText: String, word: LyricWord, nextWord: LyricWord?): Boolean {
        if (nextWord == null) return true
        val start = word.endChar.coerceIn(0, lineText.length)
        val end = nextWord.startChar.coerceIn(start, lineText.length)
        if (word.text.lastOrNull()?.let(::isClausePunctuation) == true) return true
        var spaceRun = 0
        for (i in start until end) {
            val ch = lineText[i]
            if (isClausePunctuation(ch) || ch == '\n' || ch == '\u3000') return true
            if (ch == ' ') {
                spaceRun++
                if (spaceRun >= 2) return true
            } else {
                spaceRun = 0
            }
        }
        return false
    }

    private fun isClausePunctuation(ch: Char): Boolean = when (ch) {
        ',', '，', '、', ';', '；', ':', '：', '。', '!', '！', '?', '？', '…', '—' -> true
        else -> false
    }

    private fun safeAdd(a: Long, b: Long): Long =
        if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
}
