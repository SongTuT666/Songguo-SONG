package com.songguomusic.app.lyrics.alignment

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.lyrics.LrcParser
import com.songguomusic.app.lyrics.LyricTimeline

/** Absolute source times. Only the player clock is adjusted for lyric/device offsets. */
internal data class AlignmentWindow(
    val index: Int,
    val line: LyricLine,
    val audioStartMs: Long,
    val limitMs: Long,
) {
    fun project(units: List<Syllable>, result: AlignedPhrase?): LyricLine? {
        if (result == null || result.evidence.rejection != null || !result.evidence.score.isFinite() ||
            result.evidence.vocalCoverage?.isFinite() != true || units.size !in 2..64 ||
            result.syllables.size != units.size || !line.needsAlignment()
        ) return null
        var priorEnd = audioStartMs
        var priorChar = 0
        val words = units.mapIndexed { i, unit ->
            val interval = result.syllables[i]
            if (interval.startMs < priorEnd || interval.endMs > limitMs ||
                interval.startMs >= interval.endMs || unit.startChar < priorChar ||
                unit.endChar <= unit.startChar || unit.endChar > line.text.length
            ) return null
            priorEnd = interval.endMs
            priorChar = unit.endChar
            LyricWord(line.text.substring(unit.startChar, unit.endChar), interval.startMs,
                interval.endMs - interval.startMs, unit.startChar, unit.endChar)
        }
        return line.copy(words = words, wordTimingsEstimated = false, wordTimingsAligned = true)
    }
}

private fun LyricLine.needsAlignment() =
    (timingSource == LyricTimingSource.ESTIMATED || timingSource == LyricTimingSource.LINE_ONLY) &&
        !isBackground && !isDuet && agent.isNullOrBlank() && text.length in 2..512 &&
        text.none { it in "()（）[]【】" } && !LrcParser.isLyricCreditLine(text)

/** A mixed English line may fall back. Do not read unmarked Japanese or Korean sheets as Mandarin. */
internal fun LyricDocument.canOfferMandarinAlignment(): Boolean {
    if (lines.size !in 1..4096) return false
    val language = (metadata["language"] ?: metadata["lang"]).orEmpty().lowercase()
    if (language.isNotEmpty() && !language.startsWith("zh") && !language.startsWith("cmn")) return false
    var eligible = false
    for (row in lines) {
        if (row.text.any { it in '\u3040'..'\u30ff' || it in '\uac00'..'\ud7af' || it in '\u31f0'..'\u31ff' })
            return false
        if (!eligible && row.needsAlignment() && row.text.count { it in '\u3400'..'\u9fff' } >= 2) eligible = true
    }
    return eligible
}

/** Immutable, display-only overlay. The provider's document and original cache are never replaced. */
internal class AlignedPage(
    val original: LyricDocument,
    val display: LyricDocument,
    val timeline: LyricTimeline,
    val commitBeforeMs: Long,
    val changed: IntArray,
)

/**
 * One owner per verified recording and original sheet. Calls are serialized on the alignment worker.
 * A proposal is acknowledged only after the UI verifies its deadline against the latest player clock.
 * Late work is retained for a later seek that actually starts before the line, never applied mid-word.
 */
internal class AlignmentQueue(private val source: LyricDocument, durationMs: Long) {
    private val rows = source.lines
    private val windows = arrayOfNulls<AlignmentWindow>(rows.size)
    private val checked = BooleanArray(rows.size)
    private val pending = arrayOfNulls<LyricLine>(rows.size)
    private var shown = source
    private var proposal: AlignedPage? = null

    init {
        if (durationMs in 1..900_000L && rows.size in 1..4096 &&
            rows.indices.all { it == 0 || rows[it-1].sungStartMs <= rows[it].sungStartMs }
        ) {
            val timeline = LyricTimeline(source)
            var occupiedUntil = 0L
            for ((index, line) in rows.withIndex()) {
                val first = line.sungStartMs
                val previous = rows.getOrNull(index-1)?.sungStartMs ?: -1L
                val next = rows.getOrNull(index+1)?.sungStartMs ?: durationMs
                if (first in 0 until durationMs && first > previous && first < next &&
                    occupiedUntil <= first && line.needsAlignment()
                ) {
                    val start = maxOf(occupiedUntil, first - LEAD_MS, previous + 1L)
                    val hardEnd = line.durationMs?.takeIf { it in 1..900_000L }?.plus(first)
                    val end = minOf(durationMs, next, hardEnd ?: Long.MAX_VALUE, start + 20_000L)
                    // An excessively wide last LRC line may include a long instrumental outro.
                    // Restrict the audio read without imposing a made-up per-character speed.
                    if (end - first >= 240L) windows[index] = AlignmentWindow(index, line, start, end)
                }
                val window = timeline.window(index)
                if (window?.reliableEnd == true) occupiedUntil = maxOf(occupiedUntil, window.end)
            }
        }
    }

    private fun upcoming(positionMs: Long): IntRange {
        val p = positionMs.coerceIn(0,900_000L)
        var a = 0
        var b = rows.size
        while (a < b) {
            val mid = (a+b) ushr 1
            if (rows[mid].sungStartMs <= p) a = mid + 1 else b = mid
        }
        return a until minOf(rows.size, a + LOOK_AHEAD)
    }

    fun hasEligibleRows() = windows.any { it != null }

    /**
     * Seeds previously persisted `AI_ALIGNED` rows before audio decoding begins so cached lines
     * are presented at 0 ms and skipped by ONNX inference.
     */
    fun restoreCached(cached: Map<Int, LyricLine>): AlignedPage? {
        if (cached.isEmpty()) return null
        val newRows = shown.lines.toMutableList()
        val edits = ArrayList<Int>(cached.size)
        for ((index, line) in cached) {
            val window = windows.getOrNull(index) ?: continue
            if (checked[index] || line.text != window.line.text || line.timeMs != window.line.timeMs) continue
            checked[index] = true
            pending[index] = null
            newRows[index] = line
            edits += index
        }
        if (edits.isEmpty()) return null
        val display = shown.copy(lines = newRows)
        shown = display
        return AlignedPage(source, display, LyricTimeline(display), Long.MAX_VALUE, edits.toIntArray())
    }

    /** Returns all lines currently accepted as `AI_ALIGNED` for incremental disk persistence. */
    fun acceptedLinesSnapshot(): Map<Int, LyricLine> {
        val out = LinkedHashMap<Int, LyricLine>()
        for (i in shown.lines.indices) {
            val row = shown.lines[i]
            if (row.timingSource == LyricTimingSource.AI_ALIGNED && row.words.isNotEmpty()) {
                out[i] = row
            }
        }
        return out
    }

    /** Pre-fetch four source rows, without jumping over a block of native word timing. */
    fun next(positionMs: Long): AlignmentWindow? {
        for (index in upcoming(positionMs)) {
            val window = windows[index] ?: continue
            if (!checked[index] && positionMs < window.line.timeMs - GUARD_MS) return window
        }
        return null
    }

    fun finish(window: AlignmentWindow, units: List<Syllable>?, result: AlignedPhrase?) {
        require(windows.getOrNull(window.index) === window)
        if (checked[window.index]) return
        checked[window.index] = true
        if (units != null) pending[window.index] = window.project(units, result)
    }

    fun prepare(positionMs: Long): AlignedPage? {
        var deadline = Long.MAX_VALUE
        val edits = ArrayList<Int>(LOOK_AHEAD)
        for (i in upcoming(positionMs)) {
            val row = pending[i] ?: continue
            val limit = minOf(row.timeMs, row.sungStartMs) - GUARD_MS
            if (positionMs >= limit) continue
            edits += i
            deadline = minOf(deadline, limit)
        }
        if (edits.isEmpty()) return null
        val newRows = shown.lines.toMutableList()
        edits.forEach { newRows[it] = requireNotNull(pending[it]) }
        val display = shown.copy(lines = newRows)
        return AlignedPage(source, display, LyricTimeline(display), deadline, edits.toIntArray())
            .also { proposal = it }
    }

    fun accept(page: AlignedPage, positionMs: Long): Boolean {
        if (page !== proposal) return false
        proposal = null
        if (positionMs >= page.commitBeforeMs || page.changed.any { it !in upcoming(positionMs) }) return false
        shown = page.display
        page.changed.forEach { pending[it] = null }
        return true
    }

    private companion object {
        const val LOOK_AHEAD = 4
        const val GUARD_MS = 420L
        const val LEAD_MS = 420L
    }
}
