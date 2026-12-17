package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.remote.isPlaceholderLyricLine
import com.songguomusic.app.util.ZhConv
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

internal data class CrossSourceAlignmentResult(
    val document: LyricDocument,
    val matchedLines: Int,
    val eligibleLines: Int,
    val globalShiftMs: Long,
    val translationsAdded: Int = 0,
    val romanizationsAdded: Int = 0,
) {
    val coverage: Float get() = if (eligibleLines <= 0) 0f else matchedLines.toFloat() / eligibleLines.toFloat()
}

/**
 * Aligns verified native word-by-word lyrics (e.g. Kugou KRC / QQ QRC) onto a primary
 * line-level [LyricDocument] while preserving the primary source's text, translations,
 * romanization, and line ownership.
 *
 * Key properties:
 * - Handles 1:1, 1:N (e.g. Netease merged two clauses into one LRC line while Kugou split them),
 *   and M:1 line boundary differences.
 * - Normalizes Simplified/Traditional Chinese, punctuation, whitespace, and letter case.
 * - Computes a robust median master-intro offset ([globalShiftMs]) so audio master differences
 *   between platforms (e.g. 0.4s or 2.0s intro delta) stay tightly synced to the playing track.
 * - Enforces strict coverage & timestamp consistency gates so mismatched versions are rejected.
 */
internal object CrossSourceWordTimingAligner {
    private const val MAX_PRE_SHIFT_SEARCH_MS = 18_000L
    private const val MAX_GLOBAL_SHIFT_MS = 15_000L
    private const val MAX_LINE_DRIFT_AFTER_SHIFT_MS = 4_500L
    private const val LOCAL_SHIFT_TRIGGER_MS = 2_200L
    private const val MIN_MATCHED_ROWS = 3
    private const val MIN_COVERAGE_RATIO = 0.55f
    private const val MIN_COVERAGE_LARGE_TRACK = 0.50f
    private const val LARGE_TRACK_MIN_MATCHES = 8

    private val stripRegex = Regex("""[\p{P}\p{S}\p{Z}\s\u200B-\u200D\uFEFF]+""")
    private val graphemeRegex = Regex("\\X")

    private data class IndexedRow(
        val index: Int,
        val line: LyricLine,
        val ink: String,
    )

    private data class CandidateMatch(
        val originalRows: List<IndexedRow>,
        val candidateRows: List<IndexedRow>,
        val deltaMs: Long,
    )

    /** True when the document lacks sufficient native/aligned word coverage. */
    fun needsWordTimingEnrichment(document: LyricDocument): Boolean {
        var eligible = 0
        var nativeOrAligned = 0
        for (line in document.lines) {
            if (!isEligibleSungRow(line)) continue
            eligible++
            if (line.timingSource == LyricTimingSource.NATIVE_WORD ||
                line.timingSource == LyricTimingSource.AI_ALIGNED
            ) {
                nativeOrAligned++
            }
        }
        if (eligible < MIN_MATCHED_ROWS) return false
        return nativeOrAligned.toFloat() / eligible.toFloat() < 0.50f
    }

    /**
     * True when a foreign-language track is missing Chinese translation or phonetic romanization
     * (e.g. English/Japanese/Korean tracks from Spotify, Local, or Netease without tlyric/romalrc).
     * Ordinary Mandarin tracks return false to avoid unnecessary lookups.
     */
    fun needsAuxiliaryEnrichment(document: LyricDocument): Boolean {
        val missingTrans = document.lines.none { !it.translation.isNullOrBlank() }
        val missingRoma = !document.hasRomanization
        if (!missingTrans && !missingRoma) return false
        var hanzi = 0
        var latin = 0
        var kanaOrHangul = 0
        for (line in document.lines) {
            if (!isEligibleSungRow(line)) continue
            for (ch in line.text) {
                val code = ch.code
                when {
                    code in 0x3040..0x30FF || code in 0xAC00..0xD7AF -> kanaOrHangul++
                    code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> hanzi++
                    ch in 'A'..'Z' || ch in 'a'..'z' -> latin++
                }
            }
        }
        val total = hanzi + latin + kanaOrHangul
        if (total < 16) return false
        val isForeign = kanaOrHangul >= 10 || (latin.toFloat() / total >= 0.65f && hanzi.toFloat() / total < 0.20f)
        if (missingTrans && isForeign) return true
        if (missingRoma && kanaOrHangul >= 10) return true
        return false
    }

    fun needsCrossSourceEnrichment(document: LyricDocument): Boolean =
        needsWordTimingEnrichment(document) || needsAuxiliaryEnrichment(document)

    /**
     * Attaches timed [translationLrc] and [romanizationLrc] strings onto parsed word-timed candidate
     * lines by closest timestamp within 300ms tolerance, preserving all candidate word timings.
     */
    fun attachAuxiliaryLrc(
        candidateLines: List<LyricLine>,
        translationLrc: String?,
        romanizationLrc: String?,
    ): List<LyricLine> {
        if (candidateLines.isEmpty() || (translationLrc.isNullOrBlank() && romanizationLrc.isNullOrBlank())) {
            return candidateLines
        }
        val transRows = translationLrc?.takeIf(String::isNotBlank)?.let {
            LrcParser.parse(it)?.lines.orEmpty().filter { l -> l.text.isNotBlank() && !LrcParser.isLyricCreditLine(l.text) }
        }.orEmpty()
        val romaRows = romanizationLrc?.takeIf(String::isNotBlank)?.let {
            LrcParser.parse(it)?.lines.orEmpty().filter { l -> l.text.isNotBlank() && !LrcParser.isLyricCreditLine(l.text) }
        }.orEmpty()
        if (transRows.isEmpty() && romaRows.isEmpty()) return candidateLines

        fun findClosest(rows: List<LyricLine>, timeMs: Long, used: BooleanArray): String? {
            if (rows.isEmpty()) return null
            var bestIdx = -1
            var bestDiff = 301L
            for (i in rows.indices) {
                if (used[i]) continue
                val diff = abs(rows[i].timeMs - timeMs)
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestIdx = i
                }
            }
            if (bestIdx < 0) return null
            used[bestIdx] = true
            return rows[bestIdx].text.takeIf { it.isNotBlank() && it != "//" }
        }

        val usedTrans = BooleanArray(transRows.size)
        val usedRoma = BooleanArray(romaRows.size)
        return candidateLines.map { line ->
            val t = line.translation ?: findClosest(transRows, line.timeMs, usedTrans)
            val r = line.romanization ?: findClosest(romaRows, line.timeMs, usedRoma)
            if (t == line.translation && r == line.romanization) line else line.copy(translation = t, romanization = r)
        }
    }

    fun align(
        document: LyricDocument,
        candidateLines: List<LyricLine>,
        sourceTag: String,
    ): CrossSourceAlignmentResult? {
        if (document.lines.isEmpty() || candidateLines.isEmpty()) return null

        val wantsWords = needsWordTimingEnrichment(document)
        val fillTranslation = document.lines.none { !it.translation.isNullOrBlank() } &&
            candidateLines.any { !it.translation.isNullOrBlank() }
        val fillRomanization = !document.hasRomanization && candidateLines.any { !it.romanization.isNullOrBlank() }
        if (!wantsWords && !fillTranslation && !fillRomanization) return null

        val originals = document.lines.mapIndexedNotNull { idx, line ->
            if (!isEligibleSungRow(line)) return@mapIndexedNotNull null
            val hasNative = line.timingSource == LyricTimingSource.NATIVE_WORD ||
                line.timingSource == LyricTimingSource.AI_ALIGNED
            if (hasNative && !fillTranslation && !fillRomanization) return@mapIndexedNotNull null
            val ink = comparableInk(line.text)
            if (ink.isEmpty()) null else IndexedRow(idx, line, ink)
        }
        if (originals.size < MIN_MATCHED_ROWS) return null

        val candidates = candidateLines.mapIndexedNotNull { idx, line ->
            if (line.text.isBlank() || LrcParser.isLyricCreditLine(line.text)) {
                return@mapIndexedNotNull null
            }
            if (wantsWords && line.words.isEmpty() && line.translation.isNullOrBlank() && line.romanization.isNullOrBlank()) {
                return@mapIndexedNotNull null
            }
            val ink = comparableInk(line.text)
            if (ink.isEmpty()) null else IndexedRow(idx, line, ink)
        }
        if (candidates.size < MIN_MATCHED_ROWS) return null

        val usedOriginal = HashSet<Int>()
        val usedCandidate = HashSet<Int>()
        val rawMatches = mutableListOf<CandidateMatch>()

        fun recordMatch(origGroup: List<IndexedRow>, candGroup: List<IndexedRow>) {
            val delta = origGroup.first().line.timeMs - candGroup.first().line.timeMs
            rawMatches += CandidateMatch(origGroup, candGroup, delta)
            origGroup.forEach { usedOriginal += it.index }
            candGroup.forEach { usedCandidate += it.index }
        }

        // Pass 1: Exact 1:1 ink match.
        val origByInk = originals.groupBy(IndexedRow::ink)
        for ((ink, candGroup) in candidates.groupBy(IndexedRow::ink)) {
            val origGroup = origByInk[ink] ?: continue
            if (origGroup.size == candGroup.size) {
                for (i in origGroup.indices) {
                    val o = origGroup[i]
                    val c = candGroup[i]
                    if (o.index !in usedOriginal && c.index !in usedCandidate &&
                        abs(o.line.timeMs - c.line.timeMs) <= MAX_PRE_SHIFT_SEARCH_MS
                    ) {
                        recordMatch(listOf(o), listOf(c))
                    }
                }
            } else {
                for (c in candGroup) {
                    if (c.index in usedCandidate) continue
                    val best = origGroup.asSequence()
                        .filter { it.index !in usedOriginal }
                        .minByOrNull { abs(it.line.timeMs - c.line.timeMs) }
                        ?.takeIf { abs(it.line.timeMs - c.line.timeMs) <= MAX_PRE_SHIFT_SEARCH_MS }
                        ?: continue
                    recordMatch(listOf(best), listOf(c))
                }
            }
        }

        // Pass 2A: 1 original line == 2..4 consecutive candidate lines (e.g. Netease merged clauses vs Kugou split lines).
        val candSlices = consecutiveSlices(candidates, usedCandidate, minSize = 2, maxSize = 4)
            .groupBy { slice -> slice.joinToString("") { it.ink } }
        for (orig in originals) {
            if (orig.index in usedOriginal) continue
            val slices = candSlices[orig.ink] ?: continue
            val best = slices.asSequence()
                .filter { slice -> slice.none { it.index in usedCandidate } }
                .minByOrNull { slice -> abs(orig.line.timeMs - slice.first().line.timeMs) }
                ?.takeIf { slice -> abs(orig.line.timeMs - slice.first().line.timeMs) <= MAX_PRE_SHIFT_SEARCH_MS }
                ?: continue
            recordMatch(listOf(orig), best)
        }

        // Pass 2B: 2..3 consecutive original lines == 1 candidate line.
        val origSlices = consecutiveSlices(originals, usedOriginal, minSize = 2, maxSize = 3)
            .groupBy { slice -> slice.joinToString("") { it.ink } }
        for (cand in candidates) {
            if (cand.index in usedCandidate) continue
            val slices = origSlices[cand.ink] ?: continue
            val best = slices.asSequence()
                .filter { slice -> slice.none { it.index in usedOriginal } }
                .minByOrNull { slice -> abs(slice.first().line.timeMs - cand.line.timeMs) }
                ?.takeIf { slice -> abs(slice.first().line.timeMs - cand.line.timeMs) <= MAX_PRE_SHIFT_SEARCH_MS }
                ?: continue
            recordMatch(best, listOf(cand))
        }

        if (rawMatches.size < MIN_MATCHED_ROWS) return null

        // Estimate robust global master-intro offset using median across exact matches.
        val preliminaryShift = median(rawMatches.map { it.deltaMs })
        if (abs(preliminaryShift) > MAX_GLOBAL_SHIFT_MS) return null

        // Pass 3: Same-length minor homophone/typo tolerance (e.g. 1 char diff like 的/得) guided by preliminaryShift.
        val remainingCandSinglesAndPairs = buildList {
            for (c in candidates) {
                if (c.index !in usedCandidate) add(listOf(c))
            }
            for (slice in consecutiveSlices(candidates, usedCandidate, minSize = 2, maxSize = 2)) {
                add(slice)
            }
        }
        for (orig in originals) {
            if (orig.index in usedOriginal || orig.ink.length < 4) continue
            val best = remainingCandSinglesAndPairs.asSequence()
                .filter { slice -> slice.none { it.index in usedCandidate } }
                .filter { slice ->
                    val joinedInk = slice.joinToString("") { it.ink }
                    joinedInk.length == orig.ink.length &&
                        abs((slice.first().line.timeMs + preliminaryShift) - orig.line.timeMs) <= 3_000L &&
                        sameLengthSimilarity(orig.ink, joinedInk) >= 0.80f
                }
                .minByOrNull { slice -> abs((slice.first().line.timeMs + preliminaryShift) - orig.line.timeMs) }
                ?: continue
            recordMatch(listOf(orig), best)
        }

        // Recompute median shift and filter out any timing outliers.
        val globalShiftMs = median(rawMatches.map { it.deltaMs })
        if (abs(globalShiftMs) > MAX_GLOBAL_SHIFT_MS) return null

        val acceptedMatches = rawMatches.filter { abs(it.deltaMs - globalShiftMs) <= MAX_LINE_DRIFT_AFTER_SHIFT_MS }
        if (acceptedMatches.isEmpty()) return null

        val updatedLines = document.lines.toMutableList()
        var wordEligibleRows = 0
        for (orig in originals) {
            if (orig.line.timingSource != LyricTimingSource.NATIVE_WORD &&
                orig.line.timingSource != LyricTimingSource.AI_ALIGNED
            ) wordEligibleRows++
        }
        var wordsApplied = 0
        var matchedTextRows = 0
        var translationsAdded = 0
        var romanizationsAdded = 0

        for (match in acceptedMatches) {
            val joinedTrans = if (fillTranslation) {
                match.candidateRows.mapNotNull { it.line.translation?.trim()?.takeIf(String::isNotBlank) }
                    .distinct()
                    .joinToString(" ")
                    .takeIf(String::isNotBlank)
            } else null
            val joinedRoma = if (fillRomanization) {
                match.candidateRows.mapNotNull { it.line.romanization?.trim()?.takeIf(String::isNotBlank) }
                    .distinct()
                    .joinToString(" ")
                    .takeIf(String::isNotBlank)
            } else null

            val canProjectWords = match.candidateRows.all { it.line.words.isNotEmpty() } &&
                match.originalRows.any {
                    it.line.timingSource != LyricTimingSource.NATIVE_WORD &&
                        it.line.timingSource != LyricTimingSource.AI_ALIGNED
                }
            val projectedByIndex = if (canProjectWords) {
                projectGroup(match, globalShiftMs).orEmpty().toMap()
            } else emptyMap()

            match.originalRows.forEachIndexed { pos, origRow ->
                val hasNative = origRow.line.timingSource == LyricTimingSource.NATIVE_WORD ||
                    origRow.line.timingSource == LyricTimingSource.AI_ALIGNED
                var line = if (!hasNative) projectedByIndex[origRow.index] ?: origRow.line else origRow.line
                val gotWords = !hasNative && projectedByIndex.containsKey(origRow.index)
                if (gotWords) wordsApplied++

                var addedAux = false
                if (pos == 0) {
                    if (joinedTrans != null && line.translation.isNullOrBlank()) {
                        line = line.copy(translation = joinedTrans)
                        translationsAdded++
                        addedAux = true
                    }
                    if (joinedRoma != null && line.romanization.isNullOrBlank()) {
                        line = line.copy(romanization = joinedRoma)
                        romanizationsAdded++
                        addedAux = true
                    }
                }
                if (gotWords || addedAux) {
                    updatedLines[origRow.index] = line
                    matchedTextRows++
                }
            }
        }

        val totalMatchedInAccepted = acceptedMatches.sumOf { it.originalRows.size }
        val textMatchCoverage = totalMatchedInAccepted.toFloat() / originals.size.toFloat()
        val textVerified = totalMatchedInAccepted >= MIN_MATCHED_ROWS && (
            textMatchCoverage >= MIN_COVERAGE_RATIO ||
                (totalMatchedInAccepted >= LARGE_TRACK_MIN_MATCHES && textMatchCoverage >= MIN_COVERAGE_LARGE_TRACK)
            )
        if (!textVerified) return null

        val wordCoverage = if (wordEligibleRows > 0) wordsApplied.toFloat() / wordEligibleRows.toFloat() else 0f
        val wordsPassed = wantsWords && wordsApplied >= MIN_MATCHED_ROWS && (
            wordCoverage >= MIN_COVERAGE_RATIO ||
                (wordsApplied >= LARGE_TRACK_MIN_MATCHES && wordCoverage >= MIN_COVERAGE_LARGE_TRACK)
            )
        val auxPassed = translationsAdded >= MIN_MATCHED_ROWS || romanizationsAdded >= MIN_MATCHED_ROWS
        if (!wordsPassed && !auxPassed) return null

        // If words did not meet strict threshold on a track that wanted words, discard partial word edits
        // and only keep verified translations/romanizations (if auxPassed).
        if (wantsWords && !wordsPassed) {
            for (i in updatedLines.indices) {
                val orig = document.lines[i]
                val cur = updatedLines[i]
                if (cur.words !== orig.words) {
                    updatedLines[i] = orig.copy(
                        translation = cur.translation ?: orig.translation,
                        romanization = cur.romanization ?: orig.romanization,
                    )
                }
            }
            wordsApplied = 0
        }

        val mergedMetadata = LinkedHashMap(document.metadata).apply {
            if (wordsPassed) put("word_timing_source", sourceTag)
            if (translationsAdded >= MIN_MATCHED_ROWS) put("translation_source", sourceTag)
            if (romanizationsAdded >= MIN_MATCHED_ROWS) put("romanization_source", sourceTag)
        }
        return CrossSourceAlignmentResult(
            document = document.copy(lines = updatedLines, metadata = mergedMetadata),
            matchedLines = if (wordsPassed) wordsApplied else matchedTextRows,
            eligibleLines = if (wordsPassed && wordEligibleRows > 0) wordEligibleRows else originals.size,
            globalShiftMs = globalShiftMs,
            translationsAdded = translationsAdded,
            romanizationsAdded = romanizationsAdded,
        )
    }

    private fun projectGroup(
        match: CandidateMatch,
        globalShiftMs: Long,
    ): List<Pair<Int, LyricLine>>? {
        val candText = StringBuilder()
        val candWords = ArrayList<LyricWord>()
        for (row in match.candidateRows) {
            val base = candText.length
            candText.append(row.line.text)
            for (word in row.line.words) {
                candWords += word.copy(
                    startChar = base + word.startChar,
                    endChar = base + word.endChar,
                )
            }
        }
        val origJoined = match.originalRows.joinToString("") { it.line.text }
        val projected = projectWordsOntoText(candWords, candText.toString(), origJoined)
        if (projected.isEmpty()) return null

        val effectiveShift = if (abs(match.deltaMs - globalShiftMs) <= LOCAL_SHIFT_TRIGGER_MS) {
            globalShiftMs
        } else {
            match.deltaMs
        }

        val out = ArrayList<Pair<Int, LyricLine>>(match.originalRows.size)
        var cursor = 0
        for (origRow in match.originalRows) {
            val rowText = origRow.line.text
            val endOffset = cursor + rowText.length
            val rowWords = ArrayList<LyricWord>()
            var lastEndChar = 0
            for (w in projected) {
                val s = maxOf(cursor, w.startChar) - cursor
                val e = minOf(endOffset, w.endChar) - cursor
                if (e <= s || s < lastEndChar) continue
                val shiftedStart = (w.timeMs + effectiveShift).coerceAtLeast(0L)
                val dur = w.durationMs.coerceAtLeast(1L)
                rowWords += LyricWord(
                    text = rowText.substring(s, e),
                    timeMs = shiftedStart,
                    durationMs = dur,
                    startChar = s,
                    endChar = e,
                )
                lastEndChar = e
            }
            cursor = endOffset
            if (rowWords.isEmpty()) continue
            val candidateLine = origRow.line.copy(
                words = rowWords,
                durationMs = computeRowDuration(origRow.line.timeMs, rowWords),
                wordTimingsEstimated = false,
                wordTimingsAligned = false,
                wordTimingsVocalGuided = false,
            )
            // Verify final row passes renderer grapheme and monotonicity checks.
            if (drawableLyricWords(candidateLine).isNotEmpty()) {
                out += origRow.index to candidateLine
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun computeRowDuration(lineStartMs: Long, words: List<LyricWord>): Long? {
        val lastEnd = words.maxOfOrNull { it.timeMs + it.durationMs.coerceAtMost(Long.MAX_VALUE - it.timeMs) }
            ?: return null
        return (lastEnd - lineStartMs).takeIf { it > 0L }
    }

    private data class InkChar(val value: Char, val start: Int, val end: Int)

    private fun inkChars(text: String): List<InkChar> = buildList {
        for (match in graphemeRegex.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            val norm = comparableInk(text.substring(start, end))
            for (ch in norm) add(InkChar(ch, start, end))
        }
    }

    private fun projectWordsOntoText(
        words: List<LyricWord>,
        sourceText: String,
        targetText: String,
    ): List<LyricWord> {
        val srcChars = inkChars(sourceText)
        val dstChars = inkChars(targetText)
        if (srcChars.isEmpty() || srcChars.size != dstChars.size) return emptyList()
        val mapped = ArrayList<LyricWord>(words.size)
        var minTargetStart = 0
        for (word in words) {
            val first = srcChars.indexOfFirst { it.end > word.startChar }
            val last = srcChars.indexOfLast { it.start < word.endChar }
            if (first < 0 || last < first) continue
            val start = dstChars[first].start
            val end = dstChars[last].end
            if (start < minTargetStart || end <= start || end > targetText.length) continue
            mapped += word.copy(
                text = targetText.substring(start, end),
                startChar = start,
                endChar = end,
            )
            minTargetStart = end
        }
        if (mapped.isEmpty()) return emptyList()
        // Absorb non-whitespace punctuation (leading, inter-word, trailing) into adjacent words so
        // AGSL illuminates punctuation uniformly and preserves the completed-line GPU fast path.
        var cursor = 0
        for (i in mapped.indices) {
            val w = mapped[i]
            if (cursor < w.startChar) {
                var firstInk = cursor
                while (firstInk < w.startChar && targetText[firstInk].isWhitespace()) firstInk++
                if (firstInk < w.startChar) {
                    if (i == 0) {
                        mapped[0] = w.copy(
                            text = targetText.substring(firstInk, w.endChar),
                            startChar = firstInk,
                        )
                    } else {
                        val prev = mapped[i - 1]
                        var lastInk = w.startChar
                        while (lastInk > firstInk && targetText[lastInk - 1].isWhitespace()) lastInk--
                        mapped[i - 1] = prev.copy(
                            text = targetText.substring(prev.startChar, lastInk),
                            endChar = lastInk,
                        )
                    }
                }
            }
            cursor = mapped[i].endChar
        }
        if (cursor < targetText.length) {
            var trailingEnd = targetText.length
            while (trailingEnd > cursor && targetText[trailingEnd - 1].isWhitespace()) trailingEnd--
            if (trailingEnd > cursor) {
                val tail = mapped.last()
                mapped[mapped.lastIndex] = tail.copy(
                    text = targetText.substring(tail.startChar, trailingEnd),
                    endChar = trailingEnd,
                )
            }
        }
        return mapped
    }

    private fun consecutiveSlices(
        rows: List<IndexedRow>,
        used: Set<Int>,
        minSize: Int,
        maxSize: Int,
    ): List<List<IndexedRow>> = buildList {
        for (start in rows.indices) {
            if (rows[start].index in used) continue
            for (size in minSize..maxSize) {
                val end = start + size - 1
                if (end >= rows.size) break
                val slice = rows.subList(start, end + 1)
                if (slice.any { it.index in used }) break
                // Require slices to be contiguous in the source document (allow at most 1 blank row gap).
                if (slice.last().index - slice.first().index > size + 1) break
                add(slice)
            }
        }
    }

    private fun isEligibleSungRow(line: LyricLine): Boolean =
        line.text.isNotBlank() &&
            !LrcParser.isLyricCreditLine(line.text) &&
            !isPlaceholderLyricLine(line.text)

    internal fun comparableInk(text: String): String {
        val simplified = ZhConv.toSimple(text)
        return Normalizer.normalize(simplified, Normalizer.Form.NFKC)
            .replace(stripRegex, "")
            .lowercase(Locale.ROOT)
    }

    private fun sameLengthSimilarity(a: String, b: String): Float {
        if (a.length != b.length || a.isEmpty()) return 0f
        var same = 0
        for (i in a.indices) if (a[i] == b[i]) same++
        return same.toFloat() / a.length.toFloat()
    }

    private fun median(values: List<Long>): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2L
    }
}
