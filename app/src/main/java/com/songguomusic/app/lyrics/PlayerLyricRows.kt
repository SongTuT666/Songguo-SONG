package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord

private val backingPhrase = Regex("""\([^()（）\n]+\)|（[^()（）\n]+）""")
private val anySpaceRun = Regex("""[ \t]+|\u3000+""")
private const val CLAUSE_LINE_TARGET_UNITS = 11.0f

/**
 * 普通页按真实首词排序。保留原始行时间、原始文档和其他消费者的行序。
 * 仅有括号而没有独立词时间的翻译、署名、注释或原文，不据此创建新声部。
 */
internal fun LyricDocument.forPlayerLyrics(): LyricDocument {
    val rows = ArrayList<LyricLine>(lines.size)
    for (line in lines) {
        val split = if (metadata["format"] == "ttml" && line.timingSource == LyricTimingSource.NATIVE_WORD &&
            line.words.any { it.singer != null } && !LrcParser.isLyricCreditLine(line.text)
        ) {
            splitSingerPhrases(line)
        } else if (line.timingSource == LyricTimingSource.NATIVE_WORD && !line.isBackground && line.agent == null &&
            metadata["format"] != "ttml" && ('(' in line.text || '（' in line.text) &&
            !LrcParser.isLyricCreditLine(line.text)
        ) {
            splitBackingPhrases(line)
        } else {
            listOf(line)
        }
        for (row in split) {
            rows.add(formatMergedClausesForDisplay(row))
        }
    }
    rows.sortWith(compareBy(LyricLine::sungStartMs, LyricLine::isBackground))
    return if (rows == lines) this else copy(lines = rows)
}

/**
 * Breaks long CJK-dominant merged LRC lines (e.g. Netease "你给过的温柔  在记录之中  全部都保有")
 * cleanly at explicit multi-space clause separators instead of letting Compose wrap mid-word.
 * Deterministic purely from [LyricLine.text] (idempotent, keeps browseKey stable across timing
 * enrichment) and remaps all word character offsets losslessly.
 */
internal fun formatMergedClausesForDisplay(line: LyricLine): LyricLine {
    val text = line.text
    if (text.isBlank() || '\n' in text || line.isBackground || LrcParser.isLyricCreditLine(text)) return line
    // Accept explicit multi-space / ideographic gaps anywhere, plus single ASCII space strictly
    // between two CJK clauses (each >= 2 chars so stray typos like "不 会" are never split).
    val allSpaces = anySpaceRun.findAll(text).toList()
    if (allSpaces.isEmpty()) return line
    val gaps = allSpaces.filter { m ->
        val s = m.range.first
        val e = m.range.last + 1
        if (s <= 0 || e >= text.length) return@filter false
        val isMulti = (e - s) >= 2 || text[s] == '\u3000'
        if (isMulti) return@filter true
        if (!isWideCjkChar(text[s - 1]) || !isWideCjkChar(text[e])) return@filter false
        // Require at least 2 CJK chars immediately on each side of a single-space CJK clause gap.
        val leftOk = s >= 2 && isWideCjkChar(text[s - 2])
        val rightOk = e + 1 < text.length && isWideCjkChar(text[e + 1])
        leftOk && rightOk
    }
    if (gaps.isEmpty()) return line

    // Collect non-empty clauses and their exact spans in original text.
    val starts = IntArray(gaps.size + 1)
    val ends = IntArray(gaps.size + 1)
    var count = 0
    var cursor = 0
    for (gap in gaps) {
        if (gap.range.first > cursor) {
            starts[count] = cursor
            ends[count] = gap.range.first
            count++
        }
        cursor = gap.range.last + 1
    }
    if (cursor < text.length) {
        starts[count] = cursor
        ends[count] = text.length
        count++
    }
    if (count < 2) return line

    // Only format CJK-heavy lines that are actually long enough to wrap awkwardly on mobile width.
    var cjkCount = 0
    var totalUnits = 0f
    val clauseUnits = FloatArray(count)
    for (i in 0 until count) {
        var u = 0f
        for (p in starts[i] until ends[i]) {
            val ch = text[p]
            if (isWideCjkChar(ch)) {
                cjkCount++
                u += 1.0f
            } else {
                u += 0.55f
            }
        }
        clauseUnits[i] = u
        totalUnits += u
    }
    if (cjkCount < 4 || totalUnits <= CLAUSE_LINE_TARGET_UNITS) return line

    // Ensure no existing LyricWord crosses a separator we are about to rewrite.
    if (line.words.isNotEmpty()) {
        for (word in line.words) {
            for (gap in gaps) {
                if (word.startChar <= gap.range.last && word.endChar > gap.range.first) {
                    return line
                }
            }
        }
    }

    // Greedily pack clauses onto balanced lines; emit '\n' whenever appending the next clause
    // would exceed target width, else a single space.
    val offsets = IntArray(text.length + 1)
    var brokeAny = false
    val rebuilt = buildString(text.length) {
        var currentUnits = 0f
        var prevEnd = 0
        for (i in 0 until count) {
            val cs = starts[i]
            val ce = ends[i]
            if (i > 0) {
                val sepChar = if (currentUnits + 0.55f + clauseUnits[i] > CLAUSE_LINE_TARGET_UNITS) {
                    brokeAny = true
                    currentUnits = 0f
                    '\n'
                } else {
                    currentUnits += 0.55f
                    ' '
                }
                append(sepChar)
            }
            val mapFrom = if (i == 0) 0 else prevEnd + 1
            for (p in mapFrom..cs) offsets[p] = length
            for (p in cs until ce) {
                offsets[p] = length
                append(text[p])
            }
            offsets[ce] = length
            currentUnits += clauseUnits[i]
            prevEnd = ce
        }
        for (p in prevEnd..text.length) offsets[p] = length
    }
    if (!brokeAny || rebuilt == text) return line

    val remappedRubies = if (line.rubySpans.isEmpty()) emptyList() else {
        line.rubySpans.mapNotNull { span ->
            val from = offsets[span.startChar.coerceIn(0, text.length)]
            val to = offsets[span.endChar.coerceIn(0, text.length)]
            if (to <= from || to > rebuilt.length) null else span.copy(startChar = from, endChar = to)
        }
    }
    if (line.words.isEmpty()) return line.copy(text = rebuilt, rubySpans = remappedRubies)
    val hadDrawable = drawableLyricWords(line).isNotEmpty()
    val remappedWords = line.words.map { w ->
        val from = offsets[w.startChar.coerceIn(0, text.length)]
        val to = offsets[w.endChar.coerceIn(0, text.length)]
        if (to <= from || to > rebuilt.length) return line
        w.copy(text = rebuilt.substring(from, to), startChar = from, endChar = to)
    }
    val candidate = line.copy(text = rebuilt, words = remappedWords, rubySpans = remappedRubies)
    return if (hadDrawable && drawableLyricWords(candidate).isEmpty()) line else candidate
}

private fun isWideCjkChar(ch: Char): Boolean {
    val code = ch.code
    return code in 0x3040..0x30FF || // Hiragana & Katakana
        code in 0x3400..0x4DBF ||    // CJK Extension A
        code in 0x4E00..0x9FFF ||    // CJK Unified Ideographs
        code in 0xAC00..0xD7AF ||    // Hangul Syllables
        code in 0xF900..0xFAFF       // CJK Compatibility Ideographs
}

/**
 * 只改变普通页的排版。原始 p 仍留在共享文档里。所有正文必须能无歧义地归属到
 * 有独立起止时间的完整字形，任何缺字、组合字符断开或未知演唱者都保留整句。
 */
private fun splitSingerPhrases(line: LyricLine): List<LyricLine> {
    val words = drawableLyricWords(line)
    if (words.isEmpty() || words.size != line.words.size) return listOf(line)
    var covered = 0
    fun singer(word: LyricWord) = word.singer?.agent ?: line.agent
    for (word in words) {
        if (word.durationMs <= 0 || singer(word) == null ||
            (covered until word.startChar).any { !line.text[it].isWhitespace() }
        ) return listOf(line)
        covered = word.endChar
    }
    if ((covered until line.text.length).any { !line.text[it].isWhitespace() }) return listOf(line)

    val phrases = ArrayList<LyricLine>()
    var i = 0
    while (i < words.size) {
        val first = words[i]
        val agent = singer(first)
        var until = i + 1
        while (until < words.size && singer(words[until]) == agent) until++
        val part = words.subList(i, until)
        val from = first.startChar
        val start = part.minOf { it.timeMs }
        val end = part.maxOf { it.timeMs + it.durationMs }
        val toEnd = part.last().endChar
        val phraseRubies = if (line.rubySpans.isEmpty()) emptyList() else {
            line.rubySpans.mapNotNull { span ->
                val rf = (span.startChar - from).coerceAtLeast(0)
                val rt = (span.endChar - from).coerceAtMost(toEnd - from)
                if (rt <= rf || span.endChar <= from || span.startChar >= toEnd) null
                else span.copy(startChar = rf, endChar = rt)
            }
        }
        phrases += line.copy(
            timeMs = start, text = line.text.substring(from, toEnd), durationMs = end - start,
            words = part.map { it.copy(startChar = it.startChar - from, endChar = it.endChar - from, singer = null) },
            agent = agent, isDuet = first.singer?.isDuet ?: line.isDuet,
            // 一句只有一份副轨时保留一次，不猜测某个词组的对应译文。
            translation = line.translation.takeIf { i == 0 },
            romanization = line.romanization.takeIf { i == 0 },
            rubySpans = phraseRubies,
        )
        i = until
    }
    return phrases
}

private fun splitBackingPhrases(line: LyricLine): List<LyricLine> {
    val text = line.text
    if (line.words.any { it.startChar < 0 || it.endChar > text.length || it.startChar >= it.endChar }) return listOf(line)
    val ranges = backingPhrase.findAll(text).take(9).map { it.range }.toList()
    if (ranges.isEmpty() || ranges.size > 8) return listOf(line)
    val lane = IntArray(text.length)
    ranges.forEachIndexed { i, range -> lane.fill(i + 1, range.first, range.last + 1) }

    // A cue shared by a lead syllable and an aside has no independent timing.
    // Don't duplicate that cue, guess a division, or classify translator annotations.
    val cues = List(ranges.size + 1) { mutableListOf<LyricWord>() }
    for (word in line.words) {
        var voice = -1
        for (offset in word.startChar until word.endChar) {
            if (text[offset].isWhitespace() || text[offset] in "()（）") continue
            if (voice != -1 && voice != lane[offset]) return listOf(line)
            voice = lane[offset]
        }
        if (voice >= 0) cues[voice] += word
    }
    if ((1..ranges.size).any { i -> cues[i].none { it.durationMs > 0L && it.text.any(Char::isLetterOrDigit) } }) {
        return listOf(line)
    }
    if (ranges.size == 1 && ranges[0].first == 0 && ranges[0].last == text.lastIndex) {
        return listOf(line.copy(isBackground = true))
    }
    if (cues.first().isEmpty()) return listOf(line)
    return cues.mapIndexed { index, words ->
        val offsets = IntArray(text.length + 1)
        val row = buildString {
            text.forEachIndexed { i, ch ->
                if (lane[i] == index && !(ch.isWhitespace() && (isEmpty() || last().isWhitespace()))) append(ch)
                offsets[i + 1] = length
            }
        }.trimEnd()
        val remapped = words.mapNotNull { word ->
            val from = offsets[word.startChar].coerceAtMost(row.length)
            val to = offsets[word.endChar].coerceAtMost(row.length)
            if (to <= from) null else word.copy(text = row.substring(from, to), startChar = from, endChar = to)
        }
        if (remapped.isEmpty()) return listOf(line)
        val start = if (index == 0) line.timeMs else remapped.minOf(LyricWord::timeMs)
        val end = remapped.maxOf { it.timeMs + it.durationMs.coerceAtMost(Long.MAX_VALUE - it.timeMs) }
        val remappedRubies = if (line.rubySpans.isEmpty()) emptyList() else {
            line.rubySpans.mapNotNull { span ->
                val from = offsets[span.startChar.coerceIn(0, text.length)].coerceAtMost(row.length)
                val to = offsets[span.endChar.coerceIn(0, text.length)].coerceAtMost(row.length)
                if (to <= from) null else span.copy(startChar = from, endChar = to)
            }
        }
        line.copy(
            timeMs = start, text = row, words = remapped,
            durationMs = (end - start).takeIf { it > 0L },
            translation = line.translation.takeIf { index == 0 },
            romanization = line.romanization.takeIf { index == 0 },
            isBackground = index != 0,
            rubySpans = remappedRubies,
        )
    }
}
