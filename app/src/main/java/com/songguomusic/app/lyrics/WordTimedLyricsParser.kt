package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.LyricWordTimingFormat
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Keeps provider timings that the old line-only conversion necessarily discarded.
 * YRC uses the original Emily parser's absolute/relative timestamp rule; QRC timings
 * follow the word text, while KRC timings precede it and are relative to the line.
 * No timing is generated when the source only contains ordinary LRC.
 */
object WordTimedLyricsParser {
    private const val MAX_NETEASE_LINE_CUE_DISAGREEMENT_MS = 3_000L
    private val timedLine = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val yrcWord = Regex("""\((\d+),(\d+),\d+\)""")
    private val qrcWord = Regex("""\((\d+),(\d+)\)""")
    private val krcWord = Regex("""<(\d+),(\d+),\d+>""")
    private val metadataOffset = Regex("""(?im)^\s*\[offset\s*:\s*([+-]?\d+)]\s*$""")
    private val whitespace = Regex("""\s+""")
    private val displayPunctuation = Regex("""[\p{P}\p{Z}\s]+""")

    fun offsetMs(text: String): Long = declaredOffsetMs(text) ?: 0L

    internal fun declaredOffsetMs(text: String): Long? = metadataOffset.findAll(text).lastOrNull()
        ?.groupValues?.get(1)?.toLongOrNull()

    /** A line header by itself does not carry word timing. */
    internal fun containsWordTimings(raw: String, format: LyricWordTimingFormat): Boolean {
        if (format == LyricWordTimingFormat.TTML) {
            return TtmlLyricsParser.looksLikeXml(raw) &&
                TtmlLyricsParser.parse(raw)?.lines?.any { it.words.isNotEmpty() } == true
        }
        return raw.lineSequence().any { line ->
            val body = timedLine.matchEntire(line.trim())?.groupValues?.get(3) ?: return@any false
            when (format) {
                LyricWordTimingFormat.YRC -> yrcWord.containsMatchIn(body)
                LyricWordTimingFormat.QRC -> qrcWord.containsMatchIn(body) || yrcWord.containsMatchIn(body)
                LyricWordTimingFormat.KRC -> krcWord.containsMatchIn(body)
                LyricWordTimingFormat.TTML -> false
            }
        }
    }

    fun parse(
        raw: String,
        format: LyricWordTimingFormat,
        offsetMs: Long = WordTimedLyricsParser.offsetMs(raw),
    ): List<LyricLine> {
        if (format == LyricWordTimingFormat.TTML) {
            val doc = TtmlLyricsParser.parse(raw) ?: return emptyList()
            if (offsetMs == 0L) return doc.lines
            return doc.lines.map { line ->
                line.copy(
                    timeMs = (line.timeMs + offsetMs).coerceAtLeast(0L),
                    words = line.words.map { w -> w.copy(timeMs = (w.timeMs + offsetMs).coerceAtLeast(0L)) },
                )
            }
        }
        return raw.lineSequence().mapNotNull { sourceLine ->
        val match = timedLine.matchEntire(sourceLine.trim()) ?: return@mapNotNull null
        val start = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
        val duration = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
        val body = match.groupValues[3]
        // QQ responses can also carry a YRC-shaped payload inside a QRC envelope.
        val effectiveFormat = if (format == LyricWordTimingFormat.QRC && yrcWord.containsMatchIn(body)) {
            LyricWordTimingFormat.YRC
        } else format
        val parts = when (effectiveFormat) {
            LyricWordTimingFormat.YRC -> {
                val markers = yrcWord.findAll(body).toList()
                val rawStarts = markers.mapNotNull { it.groupValues[1].toLongOrNull() }
                val firstRaw = rawStarts.firstOrNull()
                val lineIsRelative = markers.isNotEmpty() && firstRaw != null && (
                    (start in 1L until 500L && markers.size > 1 && firstRaw == 0L) ||
                        (start >= 500L && firstRaw < start - 500L &&
                            (markers.size == 1 || rawStarts.last() <= duration + 500L || rawStarts.all { it < start - 500L }))
                    )
                markers.mapIndexedNotNull { index, word ->
                    val rawStart = word.groupValues[1].toLongOrNull() ?: return@mapIndexedNotNull null
                    val length = word.groupValues[2].toLongOrNull() ?: return@mapIndexedNotNull null
                    val absoluteStart = if (!lineIsRelative && rawStart >= start - 500L) rawStart else start + rawStart
                    val textEnd = markers.getOrNull(index + 1)?.range?.first ?: body.length
                    WordPart(body.substring(word.range.last + 1, textEnd), absoluteStart, length)
                }
            }
            LyricWordTimingFormat.QRC -> {
                val markers = qrcWord.findAll(body).toList()
                markers.mapIndexedNotNull { index, word ->
                    val absoluteStart = word.groupValues[1].toLongOrNull() ?: return@mapIndexedNotNull null
                    val length = word.groupValues[2].toLongOrNull() ?: return@mapIndexedNotNull null
                    val textStart = markers.getOrNull(index - 1)?.range?.last?.plus(1) ?: 0
                    WordPart(body.substring(textStart, word.range.first), absoluteStart, length)
                }
            }
            LyricWordTimingFormat.KRC -> {
                val markers = krcWord.findAll(body).toList()
                markers.mapIndexedNotNull { index, word ->
                    val relativeStart = word.groupValues[1].toLongOrNull() ?: return@mapIndexedNotNull null
                    val length = word.groupValues[2].toLongOrNull() ?: return@mapIndexedNotNull null
                    val textEnd = markers.getOrNull(index + 1)?.range?.first ?: body.length
                    WordPart(body.substring(word.range.last + 1, textEnd), start + relativeStart, length)
                }
            }
            LyricWordTimingFormat.TTML -> emptyList()
        }
        if (parts.isEmpty()) return@mapNotNull null
        val text = StringBuilder()
        val words = parts.mapNotNull { part ->
            val fragment = part.text.replace(whitespace, " ")
            val rangeStart = text.length
            text.append(fragment)
            if (fragment.isEmpty()) return@mapNotNull null
            LyricWord(fragment, (part.timeMs + offsetMs).coerceAtLeast(0L), part.durationMs,
                rangeStart, text.length)
        }
        val originalText = text.toString()
        val finalText = originalText.trim()
        if (finalText.isBlank()) return@mapNotNull null
        // Map normalized whitespace back to valid UTF-16 character ranges. This also
        // handles duplicate spaces that straddle two provider word segments.
        val normalizedText = finalText.replace(whitespace, " ")
        val normalizedWords = remapWords(words, originalText, normalizedText)
        if (normalizedWords.isEmpty()) return@mapNotNull null
        LyricLine((start + offsetMs).coerceAtLeast(0L), normalizedText,
            durationMs = duration, words = normalizedWords)
    }.sortedBy(LyricLine::timeMs).toList()
    }

    /**
     * Existing line/translation text and timestamps stay authoritative. Only a same-text,
     * nearby line from this very provider response can acquire native word timing.
     */
    fun attach(document: LyricDocument, wordLines: List<LyricLine>): LyricDocument {
        if (wordLines.isEmpty()) return document
        val byText = wordLines.groupBy { compactText(it.text) }
        return document.copy(lines = document.lines.map { line ->
            if (line.text.isBlank()) return@map line
            val candidate = byText[compactText(line.text)]
                ?.minByOrNull { abs(it.timeMs - line.timeMs) }
                ?.takeIf { abs(it.timeMs - line.timeMs) <= 300L }
                ?: return@map line
            val words = remapWords(candidate.words, candidate.text, line.text)
            if (words.isEmpty()) line else line.copy(durationMs = candidate.durationMs, words = words)
        })
    }

    /** Attach proven native timings to the authoritative LRC lines without changing their cues or text. */
    internal fun attachNeteaseWords(document: LyricDocument, wordLines: List<LyricLine>): LyricDocument {
        val original = document.lines.mapIndexedNotNull(::neteaseRow)
        val native = wordLines.mapIndexedNotNull(::neteaseRow)
        val usedOriginal = HashSet<Int>()
        val usedNative = HashSet<Int>()
        val lines = document.lines.toMutableList()

        fun attachGroup(originalRows: List<NeteaseRow>, nativeRows: List<NeteaseRow>) {
            if (abs(originalRows.first().line.timeMs - nativeRows.first().line.timeMs) >
                MAX_NETEASE_LINE_CUE_DISAGREEMENT_MS) return
            val lyricText = originalRows.joinToString("") { it.line.text }
            val nativeText = StringBuilder()
            val nativeWords = buildList {
                for (row in nativeRows) {
                    val base = nativeText.length
                    nativeText.append(row.line.text)
                    row.line.words.forEach { word ->
                        add(word.copy(startChar = base + word.startChar, endChar = base + word.endChar))
                    }
                }
            }
            val projected = projectNeteaseWords(nativeWords, nativeText.toString(), lyricText)
            if (projected.isEmpty()) return

            var from = 0
            var attached = false
            for (row in originalRows) {
                val through = from + row.line.text.length
                val words = projected.mapNotNull { word ->
                    val start = maxOf(from, word.startChar) - from
                    val end = minOf(through, word.endChar) - from
                    if (end <= start) return@mapNotNull null
                    word.copy(text = row.line.text.substring(start, end), startChar = start, endChar = end)
                }
                from = through
                val endMs = words.maxOfOrNull(::wordEndMs) ?: continue
                if (endMs <= row.line.timeMs) continue
                lines[row.index] = row.line.copy(words = words, durationMs = endMs - row.line.timeMs)
                attached = true
            }
            if (attached) {
                originalRows.mapTo(usedOriginal, NeteaseRow::index)
                nativeRows.mapTo(usedNative, NeteaseRow::index)
            }
        }

        val originalsByText = original.groupBy(NeteaseRow::text)
        for ((text, matches) in native.groupBy(NeteaseRow::text)) {
            val originals = originalsByText[text] ?: continue
            if (originals.size == matches.size) {
                originals.zip(matches).forEach { (plain, words) -> attachGroup(listOf(plain), listOf(words)) }
            } else {
                for (words in matches) {
                    val plain = originals.asSequence().filter { it.index !in usedOriginal }
                        .minByOrNull { abs(it.line.timeMs - words.line.timeMs) } ?: continue
                    attachGroup(listOf(plain), listOf(words))
                }
            }
        }

        // Match differently split adjacent lines when they contain exactly the same text.
        val originalGroups = neteaseRowGroups(original, usedOriginal).groupBy(::joinedNeteaseText)
        for (nativeRows in neteaseRowGroups(native, usedNative)) {
            if (nativeRows.any { it.index in usedNative }) continue
            val originalRows = originalGroups[joinedNeteaseText(nativeRows)].orEmpty().asSequence()
                .filter { rows -> rows.none { it.index in usedOriginal } }
                .minByOrNull { abs(it.first().line.timeMs - nativeRows.first().line.timeMs) } ?: continue
            attachGroup(originalRows, nativeRows)
        }

        // Keep real empty cues for immersive playback whenever the prior line has finished singing.
        var wordStart = Long.MAX_VALUE
        var wordEnd = Long.MIN_VALUE
        return document.copy(lines = lines.filter { line ->
            if (line.text.isNotBlank()) {
                wordStart = line.words.minOfOrNull(LyricWord::timeMs) ?: Long.MAX_VALUE
                wordEnd = line.words.maxOfOrNull(::wordEndMs) ?: Long.MIN_VALUE
                true
            } else line.timeMs < wordStart || line.timeMs >= wordEnd
        })
    }

    private data class NeteaseRow(val index: Int, val line: LyricLine, val text: String)

    private fun neteaseRow(index: Int, line: LyricLine): NeteaseRow? {
        if (line.text.isBlank() || LrcParser.isLyricCreditLine(line.text)) return null
        return neteaseInk(line.text).takeIf(String::isNotBlank)?.let { NeteaseRow(index, line, it) }
    }

    private fun neteaseInk(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .replace(displayPunctuation, "").lowercase(Locale.ROOT)

    private fun neteaseRowGroups(rows: List<NeteaseRow>, matched: Set<Int>): List<List<NeteaseRow>> = buildList {
        for (start in rows.indices) {
            for (end in start until minOf(start + 3, rows.size)) {
                if (rows[end].index in matched || rows[end].index != rows[start].index + end - start) break
                add(rows.subList(start, end + 1))
            }
        }
    }

    private fun joinedNeteaseText(rows: List<NeteaseRow>): String = rows.joinToString("") { it.text }

    private fun wordEndMs(word: LyricWord): Long =
        word.timeMs + word.durationMs.coerceAtMost(Long.MAX_VALUE - word.timeMs)

    private data class NeteaseCharacter(val value: Char, val start: Int, val end: Int)

    private fun neteaseCharacters(text: String): List<NeteaseCharacter> = buildList {
        var start = 0
        while (start < text.length) {
            val end = start + Character.charCount(text.codePointAt(start))
            for (value in neteaseInk(text.substring(start, end))) add(NeteaseCharacter(value, start, end))
            start = end
        }
    }

    private fun projectNeteaseWords(words: List<LyricWord>, native: String, original: String): List<LyricWord> {
        val direct = remapWords(words, native, original)
        if (direct.isNotEmpty()) return direct
        val source = neteaseCharacters(native)
        val target = neteaseCharacters(original)
        if (source.size != target.size || source.indices.any { source[it].value != target[it].value }) return emptyList()
        var cursor = 0
        return words.mapNotNull { word ->
            val first = source.indexOfFirst { it.end > word.startChar }
            val last = source.indexOfLast { it.start < word.endChar }
            if (first < 0 || last < first) return@mapNotNull null
            val start = maxOf(cursor, target[first].start)
            val end = target[last].end
            if (end <= start) return@mapNotNull null
            cursor = end
            word.copy(text = original.substring(start, end), startChar = start, endChar = end)
        }
    }

    /**
     * A complete, corroborated native timeline can use the provider's original sentence boundaries.
     * Sparse or unrelated timings leave the existing line-by-line display and strict matching intact.
     */
    internal fun preferNativeRows(document: LyricDocument, wordLines: List<LyricLine>): LyricDocument {
        val attached = attach(document, wordLines)
        val nativeRows = wordLines.filterNot { LrcParser.isLyricCreditLine(it.text) }
        val sungRows = attached.lines.filter { it.text.isNotBlank() && !LrcParser.isLyricCreditLine(it.text) }
        val sameRows = sungRows.count { it.words.isNotEmpty() }
        if (nativeRows.size <= sameRows || nativeRows.size * 10 < sungRows.size * 9) return attached
        if (sameRows * 2 < nativeRows.size && !hasAlignedNativeRows(sungRows, nativeRows)) return attached

        val originalByText = attached.lines.withIndex()
            .filter { (_, row) -> row.text.isNotBlank() && !LrcParser.isLyricCreditLine(row.text) }
            .groupBy { comparableText(it.value.text) }
        val nativeByText = nativeRows.withIndex().groupBy { comparableText(it.value.text) }
        val matchedOriginal = HashSet<Int>()
        val matchedNative = HashSet<Int>()
        val timedRows = nativeRows.toMutableList()
        for ((text, nativeOccurrences) in nativeByText) {
            val originals = originalByText[text] ?: continue
            val remaining = originals.toMutableList()
            for ((occurrence, native) in nativeOccurrences.withIndex()) {
                val original = if (originals.size == nativeOccurrences.size) {
                    // In the corroborated same-song timelines, identical refrains retain their
                    // order even if one format places a particular line several seconds earlier.
                    originals[occurrence]
                } else {
                    remaining.minByOrNull { abs(it.value.timeMs - native.value.timeMs) }
                        ?.takeIf { abs(it.value.timeMs - native.value.timeMs) <= 6_000L } ?: continue
                }
                remaining.remove(original)
                matchedOriginal += original.index
                matchedNative += native.index
                timedRows[native.index] = native.value.copy(
                    translation = original.value.translation,
                    romanization = original.value.romanization,
                )
            }
        }
        // Second pass: catch slight variant spellings (e.g. Traditional/Simplified or punctuation
        // tweaks in QQ LRC vs QRC) at matching timestamps so we merge their translation/romanization
        // instead of emitting duplicate sung rows at the same timestamp.
        for (i in timedRows.indices) {
            if (timedRows[i].translation != null || timedRows[i].romanization != null) matchedNative += i
        }
        for ((index, row) in attached.lines.withIndex()) {
            if (index in matchedOriginal || row.text.isBlank() || LrcParser.isLyricCreditLine(row.text)) continue
            val origCompact = compactText(row.text)
            if (origCompact.isEmpty()) continue
            val nearIdx = timedRows.indices
                .filter { it !in matchedNative && abs(timedRows[it].timeMs - row.timeMs) <= 450L }
                .minByOrNull { abs(timedRows[it].timeMs - row.timeMs) }
                ?: continue
            val nativeCompact = compactText(timedRows[nearIdx].text)
            if (nativeCompact.isEmpty()) continue
            val sharedChars = origCompact.count { it in nativeCompact }
            val minLen = minOf(origCompact.length, nativeCompact.length)
            val maxLen = maxOf(origCompact.length, nativeCompact.length)
            val likelySameLine = (sharedChars * 2 >= minLen && minLen * 3 >= maxLen * 2) ||
                (abs(timedRows[nearIdx].timeMs - row.timeMs) <= 120L &&
                    origCompact.length == nativeCompact.length &&
                    (sharedChars > 0 || comparableText(row.text) == comparableText(timedRows[nearIdx].text)))
            if (likelySameLine) {
                matchedOriginal += index
                matchedNative += nearIdx
                timedRows[nearIdx] = timedRows[nearIdx].copy(
                    translation = timedRows[nearIdx].translation ?: row.translation,
                    romanization = timedRows[nearIdx].romanization ?: row.romanization,
                )
            }
        }
        // Leave separate plain lyrics, credits, and repeated lines without a paired cue intact.
        val supplementaryRows = attached.lines.filterIndexed { index, _ -> index !in matchedOriginal }
        return document.copy(lines = (supplementaryRows + timedRows).sortedBy(LyricLine::timeMs))
    }

    private fun hasAlignedNativeRows(original: List<LyricLine>, native: List<LyricLine>): Boolean {
        if (original.size < 2 || original.size != native.size) return false
        val initialShift = original.first().timeMs - native.first().timeMs
        if (abs(initialShift) > 2_000L) return false
        return original.indices.all { index ->
            val line = original[index]
            val timed = native[index]
            compactText(line.text) == compactText(timed.text) &&
                abs(line.timeMs - timed.timeMs - initialShift) <= 300L
        }
    }

    private fun comparableText(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFC).replace(displayPunctuation, "").ifEmpty { compactText(text) }

    private data class WordPart(val text: String, val timeMs: Long, val durationMs: Long)

    private fun compactText(text: String): String = text.filterNot(Char::isWhitespace)

    private fun remapWords(
        words: List<LyricWord>,
        originalText: String,
        finalText: String,
    ): List<LyricWord> {
        if (originalText == finalText) return words
        if (compactText(originalText) != compactText(finalText)) return emptyList()
        val targetCharacters = finalText.indices.filter { !finalText[it].isWhitespace() }
        val before = IntArray(originalText.length + 1)
        for (i in originalText.indices) before[i + 1] = before[i] + if (originalText[i].isWhitespace()) 0 else 1
        return words.mapNotNull { word ->
            if (word.startChar !in 0..originalText.length || word.endChar !in word.startChar..originalText.length) {
                return@mapNotNull null
            }
            val first = before[word.startChar]
            val last = before[word.endChar] - 1
            if (first > last || first !in targetCharacters.indices || last !in targetCharacters.indices) {
                return@mapNotNull null
            }
            // Spaces between segments are highlighted with the preceding cue, like
            // the upstream parser; no letters or timing boundaries are fabricated.
            val start = targetCharacters[first]
            val end = if (last + 1 < targetCharacters.size) targetCharacters[last + 1] else finalText.length
            word.copy(text = finalText.substring(start, end), startChar = start, endChar = end)
        }
    }
}
