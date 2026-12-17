package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import java.util.TreeMap
import kotlin.math.abs

/**
 * LRC 歌词解析器。
 *
 * 支持：
 *  - [mm:ss.xx] / [mm:ss] / [mm:ss.xxx] 时间戳
 *  - 一行多个时间戳 [00:12.34][01:02.00]歌词
 *  - 元数据 [ti:] [ar:] [al:] [by:] [offset:]
 *  - 翻译行（与原词时间戳相同或紧随其后的第二行）
 */
object LrcParser {

    private const val TRANSLATION_MATCH_TOLERANCE_MS = 300L
    private val timeTagRegex = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val metaRegex = Regex("""^\s*\[(ti|ar|al|by|re|ve|offset)\s*:\s*(.*)]\s*$""", RegexOption.IGNORE_CASE)

    fun parse(
        lrc: String,
        translationLrc: String? = null,
        preserveEmptyCues: Boolean = false,
        applyDeclaredOffset: Boolean = true,
        romanizationLrc: String? = null,
    ): LyricDocument? {
        val metadata = mutableMapOf<String, String>()
        var offsetMs = 0L
        val mainLines = mutableListOf<LyricLine>()

        for (raw in lrc.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue

            val meta = metaRegex.find(line)
            if (meta != null) {
                val key = meta.groupValues[1].lowercase()
                val value = meta.groupValues[2].trim()
                if (key == "offset") {
                    if (applyDeclaredOffset) offsetMs = value.toLongOrNull() ?: 0L
                } else {
                    metadata[key] = value
                }
                continue
            }

            val times = timeTagRegex.findAll(line).toList()
            if (times.isEmpty()) continue

            val hasInterleavedText = times.size > 1 && (0 until times.lastIndex).any { idx ->
                line.substring(times[idx].range.last + 1, times[idx + 1].range.first).isNotBlank()
            }
            if (hasInterleavedText) {
                for (idx in times.indices) {
                    val startMs = timestampMs(times[idx]) ?: continue
                    val segEnd = if (idx < times.lastIndex) times[idx + 1].range.first else line.length
                    val segText = line.substring(times[idx].range.last + 1, segEnd).trim()
                    if (segText.isNotEmpty()) {
                        val nextTagMs = if (idx < times.lastIndex) timestampMs(times[idx + 1]) else null
                        val nextSegBlank = idx < times.lastIndex &&
                            line.substring(times[idx + 1].range.last + 1, if (idx + 1 < times.lastIndex) times[idx + 2].range.first else line.length).isBlank()
                        val explicitDur = if (nextSegBlank && nextTagMs != null && nextTagMs > startMs) nextTagMs - startMs else null
                        mainLines += LyricLine(timeMs = startMs, text = segText, durationMs = explicitDur)
                    } else if (preserveEmptyCues) {
                        mainLines += LyricLine(timeMs = startMs, text = "")
                    }
                }
                continue
            }

            val text = line.substring(times.last().range.last + 1).trim()
            if (text.isEmpty() && !preserveEmptyCues) continue

            for (m in times) {
                val ms = timestampMs(m) ?: continue
                mainLines += LyricLine(timeMs = ms, text = text)
            }
        }

        if (mainLines.none { it.text.isNotBlank() }) return null

        val sorted = mainLines.sortedBy { it.timeMs }
        val translations = matchTrack(sorted, translationLrc)
        val romanizations = matchTrack(sorted, romanizationLrc)
        val merged = sorted.mapIndexed { index, line ->
            val translation = translations[index]?.takeUnless { it == line.text }
            val pronunciation = romanizations[index]?.takeUnless { it == line.text || it == translation }
            line.copy(translation = translation, romanization = pronunciation)
        }

        val adjusted = merged.map { line -> line.copy(timeMs = (line.timeMs + offsetMs).coerceAtLeast(0)) }
        val displayLines = if (preserveEmptyCues) {
            // Normalize after the LRC offset: clamping can collapse distinct cues onto
            // the same time. A blank must not cover real text at that effective time.
            val textTimes = adjusted.asSequence().filter { it.text.isNotBlank() }.map { it.timeMs }.toHashSet()
            val blankTimes = HashSet<Long>()
            adjusted.filter { line ->
                line.text.isNotBlank() || line.timeMs !in textTimes && blankTimes.add(line.timeMs)
            }
        } else adjusted
        return LyricDocument(
            lines = displayLines,
            metadata = metadata,
        )
    }

    /** 同刻多声部按原顺序一一对应。先保留所有精确匹配，防止快句抢走下一行的副词。 */
    private fun matchTrack(lines: List<LyricLine>, lrc: String?): Map<Int, String> {
        if (lrc.isNullOrBlank()) return emptyMap()
        val available = TreeMap<Long, ArrayDeque<String>>()
        for (raw in lrc.lineSequence()) {
            val times = timeTagRegex.findAll(raw).toList()
            if (times.isEmpty()) continue
            val hasInterleavedText = times.size > 1 && (0 until times.lastIndex).any { idx ->
                raw.substring(times[idx].range.last + 1, times[idx + 1].range.first).isNotBlank()
            }
            if (hasInterleavedText) {
                for (idx in times.indices) {
                    val time = timestampMs(times[idx]) ?: continue
                    val segEnd = if (idx < times.lastIndex) times[idx + 1].range.first else raw.length
                    val segText = raw.substring(times[idx].range.last + 1, segEnd).trim()
                    if (segText.isEmpty() || segText == "//" || isLyricCreditLine(segText)) continue
                    available.getOrPut(time, ::ArrayDeque).addLast(segText)
                }
                continue
            }
            val text = raw.substring(times.last().range.last + 1).trim()
            if (text.isEmpty() || text == "//" || isLyricCreditLine(text)) continue
            for (tag in times) {
                val time = timestampMs(tag) ?: continue
                available.getOrPut(time, ::ArrayDeque).addLast(text)
            }
        }
        val result = mutableMapOf<Int, String>()
        for (tolerance in listOf(0L, TRANSLATION_MATCH_TOLERANCE_MS)) {
            for ((index, line) in lines.withIndex()) {
                if (available.isEmpty()) return result
                if (index in result || line.text.isBlank() || isLyricCreditLine(line.text)) continue
                val time = line.timeMs
                val before = available.floorKey(time)
                val after = available.ceilingKey(time)
                val nearest = when {
                    after == null -> before ?: continue
                    before == null -> after
                    time - before <= after - time -> before
                    else -> after
                }
                if (abs(nearest - time) > tolerance) continue
                val options = available.getValue(nearest)
                result[index] = options.removeFirst()
                if (options.isEmpty()) available.remove(nearest)
            }
        }
        return result
    }

    /** Credits are display rows, not translatable lyric sentences. */
    internal fun isLyricCreditLine(text: String): Boolean = creditLineRegex.containsMatchIn(text)

    private fun timestampMs(match: MatchResult): Long? {
        val min = match.groupValues[1].toLongOrNull() ?: return null
        val sec = match.groupValues[2].toLongOrNull() ?: return null
        val fraction = match.groupValues[3]
        val fractionMs = when {
            fraction.isEmpty() -> 0L
            fraction.length == 1 -> fraction.toLongOrNull()?.times(100L)
            fraction.length == 2 -> fraction.toLongOrNull()?.times(10L)
            else -> fraction.take(3).toLongOrNull()
        } ?: return null
        return min * 60_000L + sec * 1_000L + fractionMs
    }

    private val creditLineRegex = Regex(
        """^\s*(?:作词|作曲|词曲|编曲|制作人|监制|混音(?:工程师)?|录音(?:工程|工程师|助理)?|母带(?:后期处理|工程师)?|配唱(?:制作人)?|人声(?:编辑)?|和声(?:编写|设计)?|吉他|贝斯|鼓|弦乐(?:编写|监制)?|OP|SP|lyrics?|composer|arranger|producer)\s*[:：]""",
        RegexOption.IGNORE_CASE,
    )
}
