package com.songguomusic.app.ui.screens.immersive

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.lyrics.LrcParser
import com.songguomusic.app.player.VisualHandoff
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import com.songguomusic.app.visual.emily.EmilyLyricsPayload
import com.songguomusic.app.visual.emily.EmilyStageLayout
import com.songguomusic.app.visual.emily.emilyDisplayLine
import org.json.JSONObject
import kotlinx.coroutines.launch

internal data class StageDuetRows(val from: LyricLine, val to: LyricLine)

internal fun stageSungLine(document: LyricDocument?, at: Long): LyricLine? {
    if (document == null || at < 0) return null
    val index = document.indexAt(at)
    val line = document.lines.getOrNull(index) ?: return null
    if (line.text.isBlank() || LrcParser.isLyricCreditLine(line.text)) return null
    val wordEnd = line.words.lastOrNull()?.takeUnless { line.wordTimingsEstimated || line.wordTimingsVocalGuided }
        ?.let { it.timeMs + it.durationMs }?.takeIf { it > line.timeMs }
    val end = wordEnd ?: line.durationMs?.takeIf { it > 0 }?.let { line.timeMs + it }
        ?: minOf(line.timeMs + 6_500L, document.lines.getOrNull(index + 1)?.timeMs ?: Long.MAX_VALUE)
    return line.takeIf { at <= end + 180L }
}

/** Both lyrics follow the same sample of the audible bridge. Never extrapolate through a pause. */
internal class StageDuet(private val scope: CoroutineScope, private val load: suspend (Song) -> LyricDocument?) {
    var rows: StageDuetRows? = null
        private set
    var fromMs = 0L
        private set
    var toMs = 0L
        private set

    // Serialize only the two timed cues. Their text and measured line ranges are stable
    // until a cue or the actual viewport changes, including across the title boundary.
    private class Lane {
        private var cached: LyricLine? = null
        private var size: EmilyStageLayout.Geometry? = null
        private var mode = ""
        private val packet = JSONObject()
        fun snapshot(line: LyricLine, at: Long, geometry: EmilyStageLayout.Geometry, displayMode: String): JSONObject {
            if (cached != line || size != geometry || mode != displayMode) {
                val document = LyricDocument(listOf(line.emilyDisplayLine()))
                packet.put("line", JSONObject(EmilyLyricsPayload.encode(document)).getJSONArray("lines").getJSONObject(0))
                packet.put("layout", EmilyStageLayout.currentRow(geometry, document, displayMode))
                cached = line
                size = geometry
                mode = displayMode
            }
            return packet.put("positionMs", at)
        }
    }
    private var outgoing: Lane? = null
    private var incoming: Lane? = null
    fun payload(geometry: EmilyStageLayout.Geometry, displayMode: String): JSONObject? {
        val pair = rows ?: return null
        val a = outgoing ?: Lane().also { outgoing = it }
        val b = incoming ?: Lane().also { incoming = it }
        return JSONObject().apply {
            put("from", a.snapshot(pair.from, fromMs, geometry, displayMode))
            put("to", b.snapshot(pair.to, toMs, geometry, displayMode))
        }
    }

    private class PairDocs(val from: String, val to: String, val owner: Long) {
        var a: LyricDocument? = null
        var b: LyricDocument? = null
        var attemptedFrom = false
        var attemptedTo = false
        var waitingQueue: List<Song>? = null
    }
    private var docs: PairDocs? = null
    private var job: Job? = null
    private var eligibleSince = -1L
    private var lastMatch = -1L

    fun clear() {
        job?.cancel()
        job = null
        docs = null
        outgoing = null
        incoming = null
        rows = null
        eligibleSince = -1L
        lastMatch = -1L
    }

    fun sample(mix: VisualHandoff?, queue: List<Song>, owner: Long, key: String?, visible: LyricDocument?,
               offset: Long, translate: Boolean): Boolean {
        if (mix == null || !mix.includes(key.orEmpty())) {
            if (docs != null) clear()
            return false
        }
        val pair = docs?.takeIf { it.from == mix.from && it.to == mix.to && it.owner == owner } ?: run {
            clear()
            PairDocs(mix.from, mix.to, owner).also { docs = it }
        }
        if (visible != null) {
            if (key == pair.from) pair.a = visible else pair.b = visible
        }
        val companionKey = if (key == pair.from) pair.to else pair.from
        val missingCompanion = if (companionKey == pair.from) pair.a == null && !pair.attemptedFrom else pair.b == null && !pair.attemptedTo
        if (job == null && missingCompanion && pair.waitingQueue !== queue) {
            val other = queue.firstOrNull { it.stableKey == companionKey }
            if (other == null) {
                pair.waitingQueue = queue
            } else {
                pair.waitingQueue = null
                if (companionKey == pair.from) pair.attemptedFrom = true else pair.attemptedTo = true
                job = scope.launch {
                    try {
                        val result = load(other)
                        if (docs === pair && result != null) {
                            if (other.stableKey == pair.from) pair.a = result else pair.b = result
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        // Unavailable companion lyrics leave the regular single-song stage in charge.
                    } finally {
                        if (docs === pair) job = null
                    }
                }
            }
        }
        val time = (mix.progress * mix.lengthMs).toLong()
        val a = mix.fromPositionMs.takeIf { it >= 0L }?.plus(offset) ?: -1L
        val b = mix.toPositionMs.takeIf { it >= 0L }?.plus(offset) ?: -1L
        val threshold = if (rows == null) .12f else .055f
        val lineA = if (mix.fromWeight >= threshold) stageSungLine(pair.a, a) else null
        val lineB = if (mix.toWeight >= threshold) stageSungLine(pair.b, b) else null
        if (lineA == null || lineB == null) {
            eligibleSince = -1L
            // Keep short breaths between words from switching the whole layout twice.
            if (time - lastMatch !in 0L..380L || a < 0L || b < 0L) rows = null
        } else {
            if (eligibleSince !in 0L..time) eligibleSince = time
            if (rows != null || time - eligibleSince >= 150L) {
                fun row(line: LyricLine) = if (translate || line.translation == null) line else line.copy(translation = null)
                fromMs = a
                toMs = b
                rows = StageDuetRows(row(lineA), row(lineB))
                lastMatch = time
            }
        }
        return rows != null
    }
}
