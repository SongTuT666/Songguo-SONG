package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricRubySpan
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.prefs.LYRICS_OFFSET_LIMIT_MS
import java.util.Locale
import kotlin.math.abs

/**
 * A piecewise lyric timing adjustment starting at [fromTimeMs] (in original lyric timeline ms).
 * Matches the app's existing offset sign convention: positive [deltaMs] makes lyrics appear
 * earlier ("快"), negative [deltaMs] makes lyrics appear later ("慢").
 */
data class LyricOffsetSegment(
    val fromTimeMs: Long,
    val deltaMs: Long,
)

/** Parsed payload returned by [LyricFileCodec.parseImportedLyrics]. */
internal data class ImportedLyricPayload(
    val format: LyricWordTimingFormat?,
    val rawText: String,
    val document: LyricDocument,
    val formatBadge: String,
)

/**
 * Piecewise timing engine and external lyric import/export codec supporting:
 * - Import: TTML (W3C/Apple/AMLL + Ruby), Enhanced LRC (`<mm:ss.xx>`), Standard LRC, KRC, QRC, YRC.
 * - Export: Standard W3C/AMLL TTML (preserving words, duets, backing vocals, Ruby, translation & romanization)
 *   and standard/enhanced LRC.
 */
internal object LyricFileCodec {
    private const val MAX_IMPORT_CHARS = 1_048_576
    private const val MAX_TRACKS_STORED = 100
    private const val MAX_SEGMENTS_PER_TRACK = 8
    private const val SEGMENT_MERGE_WINDOW_MS = 1_200L

    private val ENHANCED_WORD_TAG = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?>""")
    private val LRC_LINE_TAG = Regex("""^((?:\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?])+)(.*)$""")
    private val SINGLE_LRC_TAG = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val KRC_SIGNATURE = Regex("""^\[\d+,\d+].*<\d+,\d+,""", RegexOption.MULTILINE)
    private val YRC_SIGNATURE = Regex("""^\[\d+,\d+]\(\d+,\d+,\d+\)""", RegexOption.MULTILINE)
    private val QRC_SIGNATURE = Regex("""^\[\d+,\d+].+\(\d+,\d+\)""", RegexOption.MULTILINE)

    /**
     * Applies sorted piecewise [segments] onto [document], shifting every line (and its word cues)
     * whose original onset is `>= segment.fromTimeMs` by `-segment.deltaMs`.
     */
    fun applyTimingSegments(
        document: LyricDocument,
        segments: List<LyricOffsetSegment>,
    ): LyricDocument {
        val active = segments
            .filter { it.fromTimeMs >= 0L && it.deltaMs != 0L }
            .sortedBy { it.fromTimeMs }
        if (active.isEmpty() || document.lines.isEmpty()) return document

        var changed = false
        val shifted = document.lines.map { line ->
            val anchor = line.sungStartMs
            var cumulativeDelta = 0L
            for (seg in active) {
                if (anchor >= seg.fromTimeMs) cumulativeDelta += seg.deltaMs else break
            }
            val clampedDelta = cumulativeDelta.coerceIn(-LYRICS_OFFSET_LIMIT_MS, LYRICS_OFFSET_LIMIT_MS)
            if (clampedDelta == 0L) {
                line
            } else {
                changed = true
                // Positive deltaMs = lyrics faster -> subtract deltaMs from lyric timestamps.
                val newTime = (line.timeMs - clampedDelta).coerceAtLeast(0L)
                val newWords = if (line.words.isEmpty()) line.words else {
                    line.words.map { w -> w.copy(timeMs = (w.timeMs - clampedDelta).coerceAtLeast(0L)) }
                }
                line.copy(timeMs = newTime, words = newWords)
            }
        }
        if (!changed) return document
        return document.copy(lines = shifted.sortedWith(compareBy(LyricLine::sungStartMs, LyricLine::isBackground)))
    }

    /** Updates or adds a piecewise segment anchored at [fromTimeMs]; `delta == null` clears it. */
    fun updateSegments(
        existing: List<LyricOffsetSegment>,
        fromTimeMs: Long,
        delta: Long?,
    ): List<LyricOffsetSegment> {
        val anchor = fromTimeMs.coerceAtLeast(0L)
        val mutable = existing.sortedBy { it.fromTimeMs }.toMutableList()
        val matchIndex = mutable.indexOfFirst { abs(it.fromTimeMs - anchor) <= SEGMENT_MERGE_WINDOW_MS }
        if (delta == null) {
            if (matchIndex >= 0) {
                mutable.removeAt(matchIndex)
                return mutable
            }
            return emptyList()
        }
        val step = delta.coerceIn(-500L, 500L)
        if (matchIndex >= 0) {
            val prev = mutable[matchIndex]
            val updated = (prev.deltaMs + step).coerceIn(-LYRICS_OFFSET_LIMIT_MS, LYRICS_OFFSET_LIMIT_MS)
            if (updated == 0L) mutable.removeAt(matchIndex)
            else mutable[matchIndex] = prev.copy(deltaMs = updated)
        } else {
            val initial = step.coerceIn(-LYRICS_OFFSET_LIMIT_MS, LYRICS_OFFSET_LIMIT_MS)
            if (initial != 0L) {
                mutable.add(LyricOffsetSegment(anchor, initial))
                mutable.sortBy { it.fromTimeMs }
                while (mutable.size > MAX_SEGMENTS_PER_TRACK) {
                    mutable.removeAt(0)
                }
            }
        }
        return mutable
    }

    /** Returns the active segment delta anchored near [fromTimeMs], or 0 if none exists there. */
    fun segmentDeltaAt(segments: List<LyricOffsetSegment>, fromTimeMs: Long): Long =
        segments.firstOrNull { abs(it.fromTimeMs - fromTimeMs.coerceAtLeast(0L)) <= SEGMENT_MERGE_WINDOW_MS }?.deltaMs ?: 0L

    /** Compact single-key encoding: `keyHash=from:delta,from:delta;keyHash2=...` (bounded <= 100 tracks). */
    fun encodeSegmentStore(map: Map<String, List<LyricOffsetSegment>>): String {
        val entries = map.entries
            .filter { it.key.isNotBlank() && it.value.isNotEmpty() }
            .toList()
            .takeLast(MAX_TRACKS_STORED)
        return entries.joinToString(";") { (k, segs) ->
            val safeKey = k.replace(';', '_').replace('=', '_')
            val body = segs.sortedBy { it.fromTimeMs }
                .take(MAX_SEGMENTS_PER_TRACK)
                .filter { it.deltaMs != 0L }
                .joinToString(",") { "${it.fromTimeMs.coerceAtLeast(0L)}:${it.deltaMs}" }
            "$safeKey=$body"
        }
    }

    fun decodeSegmentStore(raw: String?): LinkedHashMap<String, List<LyricOffsetSegment>> {
        val out = LinkedHashMap<String, List<LyricOffsetSegment>>()
        if (raw.isNullOrBlank()) return out
        for (entry in raw.split(';')) {
            val eq = entry.indexOf('=')
            if (eq <= 0 || eq >= entry.lastIndex) continue
            val key = entry.substring(0, eq)
            val segs = entry.substring(eq + 1).split(',').mapNotNull { token ->
                val colon = token.indexOf(':')
                if (colon <= 0 || colon >= token.lastIndex) return@mapNotNull null
                val from = token.substring(0, colon).toLongOrNull()?.takeIf { it >= 0L } ?: return@mapNotNull null
                val delta = token.substring(colon + 1).toLongOrNull()
                    ?.coerceIn(-LYRICS_OFFSET_LIMIT_MS, LYRICS_OFFSET_LIMIT_MS)
                    ?.takeIf { it != 0L } ?: return@mapNotNull null
                LyricOffsetSegment(from, delta)
            }.sortedBy { it.fromTimeMs }.take(MAX_SEGMENTS_PER_TRACK)
            if (segs.isNotEmpty()) out[key] = segs
        }
        return out
    }

    /** Auto-detects and parses external TTML / Enhanced LRC / LRC / KRC / QRC / YRC lyric text. */
    fun parseImportedLyrics(rawText: String, fileNameHint: String? = null): ImportedLyricPayload? {
        val trimmed = rawText.removePrefix("\uFEFF").trim()
        if (trimmed.length !in 4..MAX_IMPORT_CHARS) return null
        val ext = fileNameHint?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()

        // 1. TTML
        if (TtmlLyricsParser.looksLikeXml(trimmed) || ext == "ttml" || ext == "xml") {
            TtmlLyricsParser.parse(trimmed)?.takeIf { it.lines.isNotEmpty() }?.let { doc ->
                val meta = doc.metadata + ("source" to "imported_ttml") + ("word_timing_source" to "imported_manual")
                return ImportedLyricPayload(
                    format = LyricWordTimingFormat.TTML,
                    rawText = trimmed,
                    document = doc.copy(metadata = meta),
                    formatBadge = "TTML",
                )
            }
        }

        // 2. KRC
        if (ext == "krc" || KRC_SIGNATURE.containsMatchIn(trimmed)) {
            val lines = WordTimedLyricsParser.parse(trimmed, LyricWordTimingFormat.KRC)
            if (lines.isNotEmpty()) {
                return ImportedLyricPayload(
                    format = LyricWordTimingFormat.KRC,
                    rawText = trimmed,
                    document = LyricDocument(lines, mapOf("source" to "imported_krc", "word_timing_source" to "imported_manual")),
                    formatBadge = "KRC",
                )
            }
        }

        // 3. YRC
        if (ext == "yrc" || YRC_SIGNATURE.containsMatchIn(trimmed)) {
            val lines = WordTimedLyricsParser.parse(trimmed, LyricWordTimingFormat.YRC)
            if (lines.isNotEmpty()) {
                return ImportedLyricPayload(
                    format = LyricWordTimingFormat.YRC,
                    rawText = trimmed,
                    document = LyricDocument(lines, mapOf("source" to "imported_yrc", "word_timing_source" to "imported_manual")),
                    formatBadge = "YRC",
                )
            }
        }

        // 4. QRC
        if (ext == "qrc" || QRC_SIGNATURE.containsMatchIn(trimmed)) {
            val lines = WordTimedLyricsParser.parse(trimmed, LyricWordTimingFormat.QRC)
            if (lines.isNotEmpty()) {
                return ImportedLyricPayload(
                    format = LyricWordTimingFormat.QRC,
                    rawText = trimmed,
                    document = LyricDocument(lines, mapOf("source" to "imported_qrc", "word_timing_source" to "imported_manual")),
                    formatBadge = "QRC",
                )
            }
        }

        // 5. Enhanced LRC (`[mm:ss.xx] <mm:ss.xx>word <mm:ss.xx>word`)
        if (ENHANCED_WORD_TAG.containsMatchIn(trimmed)) {
            parseEnhancedLrc(trimmed)?.let { doc ->
                return ImportedLyricPayload(
                    format = null,
                    rawText = trimmed,
                    document = doc,
                    formatBadge = "增强 LRC",
                )
            }
        }

        // 6. Standard LRC
        LrcParser.parse(trimmed)?.takeIf { it.lines.isNotEmpty() }?.let { doc ->
            val meta = doc.metadata + ("source" to "imported_lrc")
            return ImportedLyricPayload(
                format = null,
                rawText = trimmed,
                document = doc.copy(metadata = meta),
                formatBadge = "LRC",
            )
        }
        return null
    }

    /** Parses Enhanced LRC (`<mm:ss.xx>` inline word timestamps) into real [LyricWord] lines. */
    internal fun parseEnhancedLrc(raw: String): LyricDocument? {
        val rawLines = ArrayList<LyricLine>()
        for (rawLine in raw.lineSequence()) {
            val m = LRC_LINE_TAG.matchEntire(rawLine.trim()) ?: continue
            val tagGroup = m.groupValues[1]
            val body = m.groupValues[2].trim()
            if (body.isBlank()) continue
            val lineStarts = SINGLE_LRC_TAG.findAll(tagGroup).mapNotNull { parseTagMs(it) }.toList()
            if (lineStarts.isEmpty()) continue

            val wordMatches = ENHANCED_WORD_TAG.findAll(body).toList()
            if (wordMatches.isEmpty()) {
                for (startMs in lineStarts) rawLines += LyricLine(startMs, body)
                continue
            }
            val textBuilder = StringBuilder()
            val segments = ArrayList<Triple<Long, Int, Int>>() // (wordStartMs, startChar, endChar)
            var prevEnd = 0
            // Text appearing before the first `<mm:ss.xx>` inherits the line start timestamp.
            if (wordMatches.first().range.first > 0) {
                val lead = body.substring(0, wordMatches.first().range.first)
                if (lead.isNotEmpty()) {
                    val s = textBuilder.length
                    textBuilder.append(lead)
                    segments += Triple(lineStarts.first(), s, textBuilder.length)
                }
            }
            for (idx in wordMatches.indices) {
                val wm = wordMatches[idx]
                val wMs = parseTagMs(wm) ?: continue
                val contentStart = wm.range.last + 1
                val contentEnd = if (idx + 1 < wordMatches.size) wordMatches[idx + 1].range.first else body.length
                val segText = body.substring(contentStart, contentEnd)
                if (segText.isEmpty()) {
                    // Trailing end-timestamp marker `<mm:ss.xx>` at end of line!
                    segments += Triple(wMs, textBuilder.length, textBuilder.length)
                } else {
                    val s = textBuilder.length
                    textBuilder.append(segText)
                    segments += Triple(wMs, s, textBuilder.length)
                }
                prevEnd = contentEnd
            }
            val fullText = textBuilder.toString().trim()
            if (fullText.isBlank()) continue
            val leadingTrim = textBuilder.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)

            for (lineStart in lineStarts) {
                val delta = lineStart - lineStarts.first()
                val words = ArrayList<LyricWord>()
                for (i in segments.indices) {
                    val (wStartRaw, rawFrom, rawTo) = segments[i]
                    if (rawTo <= rawFrom) continue
                    val from = (rawFrom - leadingTrim).coerceIn(0, fullText.length)
                    val to = (rawTo - leadingTrim).coerceIn(from, fullText.length)
                    if (to <= from) continue
                    val wStart = (wStartRaw + delta).coerceAtLeast(0L)
                    val nextStart = segments.getOrNull(i + 1)?.first?.let { (it + delta).coerceAtLeast(wStart) }
                    val dur = if (nextStart != null && nextStart > wStart) {
                        (nextStart - wStart).coerceAtMost(8_000L)
                    } else {
                        420L
                    }
                    val token = fullText.substring(from, to)
                    if (token.isNotBlank()) {
                        words += LyricWord(token, wStart, dur, from, to)
                    }
                }
                val endMs = segments.lastOrNull()?.first?.let { (it + delta).coerceAtLeast(lineStart) }
                    ?: words.maxOfOrNull { it.timeMs + it.durationMs }
                val durMs = endMs?.minus(lineStart)?.takeIf { it > 0L }
                rawLines += LyricLine(
                    timeMs = lineStart,
                    text = fullText,
                    durationMs = durMs,
                    words = words,
                )
            }
        }
        if (rawLines.isEmpty()) return null
        val sorted = rawLines.sortedBy(LyricLine::timeMs)
        return LyricDocument(
            lines = sorted,
            metadata = mapOf("source" to "imported_elrc", "word_timing_source" to "imported_manual"),
        )
    }

    private fun parseTagMs(match: MatchResult): Long? {
        val min = match.groupValues[1].toLongOrNull() ?: return null
        val sec = match.groupValues[2].toLongOrNull() ?: return null
        val frac = match.groupValues[3]
        val ms = when (frac.length) {
            0 -> 0L
            1 -> (frac.toLongOrNull() ?: 0L) * 100L
            2 -> (frac.toLongOrNull() ?: 0L) * 10L
            else -> frac.take(3).toLongOrNull() ?: 0L
        }
        return min * 60_000L + sec * 1_000L + ms
    }

    /**
     * Exports [document] as standards-compliant W3C TTML2 / AMLL `.ttml` XML, preserving
     * word timings, duet agents, background vocals, Ruby spans, translations, and romanizations.
     * Applies [netOffsetMs] (same sign as player timing: positive = lyrics earlier) into timestamps.
     */
    fun exportDocumentAsTtml(
        document: LyricDocument,
        title: String? = null,
        artist: String? = null,
        netOffsetMs: Long = 0L,
    ): String {
        val lines = document.lines.filter { it.text.isNotBlank() }
        val hasDuet = lines.any { it.isDuet }
        val sb = StringBuilder(lines.size * 160 + 512)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<tt xmlns=\"http://www.w3.org/ns/ttml\" ")
        sb.append("xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\" ")
        sb.append("xmlns:tts=\"http://www.w3.org/ns/ttml#styling\">\n")
        sb.append("  <head>\n    <metadata>\n")
        if (!title.isNullOrBlank()) sb.append("      <ttm:title>").append(escapeXml(title)).append("</ttm:title>\n")
        if (!artist.isNullOrBlank()) sb.append("      <ttm:desc>").append(escapeXml(artist)).append("</ttm:desc>\n")
        sb.append("      <ttm:agent type=\"person\" xml:id=\"v1\"/>\n")
        if (hasDuet) sb.append("      <ttm:agent type=\"person\" xml:id=\"v2\"/>\n")
        sb.append("    </metadata>\n  </head>\n  <body>\n    <div>\n")

        for (i in lines.indices) {
            val line = lines[i]
            val startMs = (line.sungStartMs - netOffsetMs).coerceAtLeast(0L)
            val fallbackEnd = lines.getOrNull(i + 1)?.let { (it.sungStartMs - netOffsetMs).coerceAtLeast(startMs + 200L) }
                ?: (startMs + 3_000L)
            val rawEnd = line.words.maxOfOrNull { (it.timeMs + it.durationMs - netOffsetMs).coerceAtLeast(startMs + 100L) }
                ?: line.durationMs?.takeIf { it > 0L }?.let { startMs + it }
                ?: fallbackEnd
            val endMs = maxOf(rawEnd, startMs + 100L)
            val agentId = if (line.isDuet) "v2" else "v1"
            sb.append("      <p begin=\"").append(formatTtmlTime(startMs))
                .append("\" end=\"").append(formatTtmlTime(endMs))
                .append("\" ttm:agent=\"").append(agentId).append("\"")
            if (line.isBackground) sb.append(" ttm:role=\"x-bg\"")
            sb.append(">")

            val drawable = drawableLyricWords(line)
            if (drawable.isNotEmpty()) {
                var cursor = 0
                for (word in drawable) {
                    if (word.startChar > cursor) {
                        appendTextWithRuby(sb, line.text, cursor, word.startChar, line.rubySpans)
                    }
                    val wStart = (word.timeMs - netOffsetMs).coerceAtLeast(0L)
                    val wEnd = maxOf(wStart + word.durationMs.coerceAtLeast(1L), wStart + 1L)
                    sb.append("<span begin=\"").append(formatTtmlTime(wStart))
                        .append("\" end=\"").append(formatTtmlTime(wEnd)).append("\">")
                    appendTextWithRuby(sb, line.text, word.startChar, word.endChar, line.rubySpans)
                    sb.append("</span>")
                    cursor = word.endChar
                }
                if (cursor < line.text.length) {
                    appendTextWithRuby(sb, line.text, cursor, line.text.length, line.rubySpans)
                }
            } else {
                appendTextWithRuby(sb, line.text, 0, line.text.length, line.rubySpans)
            }

            line.translation?.takeIf(String::isNotBlank)?.let { trans ->
                sb.append("<span ttm:role=\"x-translation\">").append(escapeXml(trans)).append("</span>")
            }
            line.romanization?.takeIf(String::isNotBlank)?.let { roma ->
                sb.append("<span ttm:role=\"x-roman\">").append(escapeXml(roma)).append("</span>")
            }
            sb.append("</p>\n")
        }
        sb.append("    </div>\n  </body>\n</tt>\n")
        return sb.toString()
    }

    /** Exports [document] as standard LRC text with optional `[ti:]` / `[ar:]` headers. */
    fun exportDocumentAsLrc(
        document: LyricDocument,
        title: String? = null,
        artist: String? = null,
        netOffsetMs: Long = 0L,
    ): String {
        val sb = StringBuilder(document.lines.size * 48)
        if (!title.isNullOrBlank()) sb.append("[ti:").append(title.trim()).append("]\n")
        if (!artist.isNullOrBlank()) sb.append("[ar:").append(artist.trim()).append("]\n")
        for (line in document.lines) {
            if (line.text.isBlank()) continue
            val t = (line.sungStartMs - netOffsetMs).coerceAtLeast(0L)
            sb.append('[').append(formatLrcTime(t)).append(']').append(line.text.replace('\n', ' ')).append('\n')
        }
        return sb.toString()
    }

    private fun appendTextWithRuby(
        sb: StringBuilder,
        fullText: String,
        from: Int,
        to: Int,
        rubySpans: List<LyricRubySpan>,
    ) {
        if (to <= from) return
        val overlapping = rubySpans.filter { it.startChar >= from && it.endChar <= to && it.text.isNotBlank() }
            .sortedBy { it.startChar }
        if (overlapping.isEmpty()) {
            sb.append(escapeXml(fullText.substring(from, to)))
            return
        }
        var cursor = from
        for (span in overlapping) {
            if (span.startChar < cursor) continue
            if (span.startChar > cursor) sb.append(escapeXml(fullText.substring(cursor, span.startChar)))
            sb.append("<span tts:ruby=\"container\"><span tts:ruby=\"base\">")
                .append(escapeXml(fullText.substring(span.startChar, span.endChar)))
                .append("</span><span tts:ruby=\"text\">")
                .append(escapeXml(span.text))
                .append("</span></span>")
            cursor = span.endChar
        }
        if (cursor < to) sb.append(escapeXml(fullText.substring(cursor, to)))
    }

    private fun formatTtmlTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
        } else {
            String.format(Locale.ROOT, "%02d:%02d.%03d", minutes, seconds, millis)
        }
    }

    private fun formatLrcTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val minutes = safe / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val centis = (safe % 1_000L) / 10L
        return String.format(Locale.ROOT, "%02d:%02d.%02d", minutes, seconds, centis)
    }

    private fun escapeXml(text: String): String = buildString(text.length + 8) {
        for (ch in text) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            '\n' -> append("<br/>")
            else -> append(ch)
        }
    }
}
