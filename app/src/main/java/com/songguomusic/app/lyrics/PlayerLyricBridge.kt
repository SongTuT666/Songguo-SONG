package com.songguomusic.app.lyrics

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import kotlin.math.roundToInt
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.lyrics.alignment.AlignedPage
import com.songguomusic.app.player.VisualHandoff
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class BridgeSong(
    val score: PlayerLyricScore, val adjustment: Long, private val alignment: AlignedPage? = null,
) {
    // A committed display page can finish singing on its original deck. Never
    // transfer a late proposal, another song's text or its timeline to this deck.
    private val page = alignment?.takeIf { it.original === score.document }
    private val timeline = page?.timeline ?: score.timeline
    private val lines = page?.display?.lines ?: score.document.lines

    fun at(ms: Long): LyricLine? = timeline.at(ms).voiceIndex?.let { lines[it] }
    fun window(ms: Long) = timeline.at(ms).voiceIndex?.let(timeline::window)
}

internal data class BridgeRows(
    val a: LyricLine?, val b: LyricLine?,
    val aWindow: SungWindow?, val bWindow: SungWindow?,
    val aRoman: Boolean, val bRoman: Boolean,
)

/** Like StageDuet, read the original clocks of the audible mix, never the queue title or decoder head.
 * The two positions are a single sample. No PCM or player ownership enters the lyrics view. */
internal class PlayerLyricBridge(
    private val scope: CoroutineScope,
    private val load: suspend (Song) -> BridgeSong?,
) {
    var rows: BridgeRows? by mutableStateOf(null)
        private set
    /** Only the quiet rows of this specific page may withdraw before the split. */
    var retiringContextFor by mutableStateOf<String?>(null)
        private set
    var fromMs by mutableLongStateOf(0L)
        private set
    var toMs by mutableLongStateOf(0L)
        private set
    var fromLevel by mutableFloatStateOf(0f)
        private set
    var toLevel by mutableFloatStateOf(0f)
        private set
    private var requestedRomanKey: String? = null
    private class PairDocs(val from: String, val to: String, val owner: Long, romanKey: String?) {
        var aRoman = from == romanKey
        var bRoman = to == romanKey
        var a: BridgeSong? = null
        var b: BridgeSong? = null
        var waitingQueue: List<Song>? = null
        var attemptedA = false
        var attemptedB = false
        var lastBoth = -1L
        var heardB = false
        var singleEntry = false
        var lastMs = -1L
    }
    private var pair: PairDocs? = null
    val hasActivePair: Boolean get() = pair != null
    fun needsOfferSample(from: String, to: String, owner: Long, queue: List<Song>): Boolean {
        val docs = pair ?: return true
        if (docs.from != from || docs.to != to || docs.owner != owner) return true
        val waiting = docs.waitingQueue
        return waiting != null && waiting !== queue
    }
    private var job: Job? = null
    private var incomingKey by mutableStateOf<String?>(null)

    /** Only the sheet that owns the setting may change it. Keep the outgoing choice
     * until its line has faded, even if the incoming sheet is already on screen. */
    fun subtitleChoice(sheetKey: String?, roman: Boolean) {
        requestedRomanKey = sheetKey.takeIf { roman }
        val docs = pair ?: return
        when (sheetKey) {
            docs.from -> docs.aRoman = roman
            docs.to -> docs.bRoman = roman
        }
    }

    /** During a metadata handover the incoming sheet can be temporarily absent.
     * Keep sampling this specific pair until the request resolves or the mix ends. */
    fun needsClock(key: String?, hasLyrics: Boolean, loading: Boolean) =
        key != null && (hasLyrics || (loading && incomingKey == key))

    fun includes(key: String?) = key != null && pair?.let { it.from == key || it.to == key } == true

    fun heardIncoming(key: String?): Boolean = pair?.let { it.heardB && it.to == key } == true

    /** A committed mix without two meters still has one uninterrupted reading surface.
     * This authorizes a shorter transition at the title change, never a second lyric clock. */
    fun singleIncoming(key: String?): Boolean = pair?.let { it.singleEntry && it.to == key } == true

    fun clear() {
        job?.cancel()
        job = null
        pair = null
        retiringContextFor = null
        incomingKey = null
        rows = null
    }

    private fun holdsAcrossSplit(
        mix: VisualHandoff, elapsed: Long, page: BridgeSong, globalMs: Long,
    ): Boolean {
        if (mix.splitMs !in 1L until mix.lengthMs || mix.fromPositionMs < 0L ||
            mix.splitMs - elapsed !in -80L..280L
        ) return false
        val offset = globalMs + page.adjustment
        val now = mix.fromPositionMs + offset
        val line = page.at(now) ?: return false
        if (page.window(now)?.reliableEnd != true) return false
        // Check the first complete 20 ms hop after the cut. Both independent
        // meters must exist. A silent second singer is fine, an absent one isn't.
        val cut = mix.atAudibleTime(mix.splitMs + 20L)
        return cut.fromWeight >= .10f && cut.lyricVoice(0) > 0f && cut.lyricVoice(1) >= 0f &&
            page.at(cut.fromPositionMs + offset) === line
    }

    fun sample(
        mix: VisualHandoff?, queue: List<Song>, owner: Long, key: String?, current: BridgeSong?,
        globalMs: Long, playing: Boolean,
    ) {
        if (mix == null || key == null || !mix.includes(key) ||
            (mix.splitMs <= 0L && mix.fromPositionMs < 0L && mix.toPositionMs < 0L)
        ) {
            if (pair != null) clear()
            return
        }
        val docs = pair?.takeIf { it.from == mix.from && it.to == mix.to && it.owner == owner } ?: run {
            clear()
            val created = PairDocs(mix.from, mix.to, owner, requestedRomanKey)
            pair = created
            incomingKey = created.to
            created
        }
        if (current != null) {
            if (key == docs.from) docs.a = current else docs.b = current
        }
        // The prepared pair can precede the queue update. Retry a missing song only when a new
        // immutable queue arrives; once a deck's load has run, never retry it on frames or queue updates.
        val outgoing = key == docs.to
        val missingCompanion = if (outgoing) docs.a == null && !docs.attemptedA else docs.b == null && !docs.attemptedB
        if (job == null && missingCompanion && docs.waitingQueue !== queue) {
            val wanted = if (outgoing) docs.from else docs.to
            val other = queue.firstOrNull { it.stableKey == wanted }
            docs.waitingQueue = if (other == null) queue else null
            if (other != null) {
                if (outgoing) docs.attemptedA = true else docs.attemptedB = true
                job = scope.launch {
                    try {
                        val loaded = load(other)
                        if (docs === pair && loaded != null) {
                            if (outgoing) docs.a = docs.a ?: loaded else docs.b = docs.b ?: loaded
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // A missing companion document leaves the original list in charge.
                    } finally {
                        if (docs === pair) job = null
                    }
                }
            }
        }
        val a = docs.a ?: return
        val b = docs.b ?: return
        val finiteProgress = mix.progress.isFinite() && mix.progress in 0f..1f &&
            mix.fromWeight.isFinite() && mix.toWeight.isFinite()
        val progressMs = if (finiteProgress) (mix.progress * mix.lengthMs).toLong() else -1L
        val voiceA = mix.lyricVoice(0)
        val voiceB = mix.lyricVoice(1)
        val continuous = finiteProgress && progressMs + 80L >= docs.lastMs
        // The title can switch in the middle of A's last word. Withdraw only
        // its neighbours ahead of that specific cut. This projection must never
        // start a lane, advance a word, or mark B as already heard.
        retiringContextFor = if (continuous && playing && key == docs.from &&
            !docs.heardB && current != null && b.score.document.lines.isNotEmpty() &&
            holdsAcrossSplit(mix, progressMs, a, globalMs)
        ) key else null
        val missingMeter = voiceA < 0f || voiceB < 0f
        docs.singleEntry = continuous && playing && missingMeter && key == docs.from &&
            mix.fromPositionMs >= 0L && mix.toPositionMs >= 0L &&
            mix.splitMs > 0L && progressMs - mix.splitMs in -500L..200L &&
            a.score.document.lines.isNotEmpty() && b.score.document.lines.isNotEmpty()
        if (missingMeter || !continuous) {
            rows = null
            docs.lastBoth = -1L
            docs.heardB = false
            docs.lastMs = if (finiteProgress) progressMs else -1L
            return
        }
        if (!playing) {
            rows = null
            return
        }
        docs.lastMs = progressMs
        fromMs = mix.fromPositionMs + globalMs + a.adjustment
        toMs = mix.toPositionMs + globalMs + b.adjustment
        // The existing presence gate decides ownership. Only illumination follows
        // the shorter, interpolated per-deck curve. Do not step to a drum onset.
        fromLevel = mix.fromWeight.coerceIn(0f, 1f) * (.64f + .36f * voiceA)
        toLevel = mix.toWeight.coerceIn(0f, 1f) * (.64f + .36f * voiceB)
        val first = if (mix.fromWeight >= if (rows?.a == null) .10f else .045f) a.at(fromMs) else null
        val second = if (mix.toWeight >= if (rows?.b == null) .10f else .045f) b.at(toMs) else null
        if (second != null) docs.heardB = true
        // Either deck can be the only voice before or after the metadata boundary.
        if (first != null && second != null) docs.lastBoth = progressMs
        // Keep B in the same layout until it has reached the ordinary reading anchor.
        val finishing = docs.lastBoth >= 0 && progressMs - docs.lastBoth in 0L..320L
        val needed = (current == null && (first != null || second != null)) ||
            (first != null && (key != docs.from || docs.heardB)) ||
            (second != null && (key != docs.to || first != null || finishing))
        if (!needed) {
            rows = null
            return
        }
        val aRoman = a.score.usesRomanization(docs.aRoman)
        val bRoman = b.score.usesRomanization(docs.bRoman)
        val previous = rows
        if (previous == null || previous.a !== first || previous.b !== second ||
            previous.aRoman != aRoman || previous.bRoman != bRoman
        ) {
            rows = BridgeRows(first, second, first?.let { a.window(fromMs) }, second?.let { b.window(toMs) },
                aRoman, bRoman)
        }
    }
}

/** Only a genuinely over-height lead needs an internal reading window. Capture
 * real wrapped-line coordinates from the same Text that owns the glyph mask. */
private class DeckWindow {
    private var available = Int.MAX_VALUE
    private var onsets = LongArray(0)
    private var rows = IntArray(0)
    private var boundaries = IntArray(0)
    private var single = Int.MAX_VALUE
    private var soloFrame by mutableStateOf<BridgeReadingWindow?>(null)
    private var pairFrame by mutableStateOf<BridgeReadingWindow?>(null)

    fun bind(layout: TextLayoutResult, words: List<LyricWord>) {
        val count = layout.lineCount
        boundaries = IntArray(count + 1) { row ->
            if (row == count) layout.size.height else layout.getLineTop(row).roundToInt()
        }
        val times = LongArray(count)
        val lines = IntArray(count)
        var n = 0
        for (word in words) {
            val row = layout.getLineForOffset(word.startChar)
            if (n > 0 && (row <= lines[n - 1] || word.timeMs <= times[n - 1])) continue
            times[n] = word.timeMs
            lines[n] = row
            n++
        }
        onsets = times.copyOf(n)
        rows = lines.copyOf(n)
        compute()
    }

    private fun compute() {
        val nextSolo = bridgeReadingWindow(boundaries, onsets, rows, single)
        val nextPair = if (single == available) nextSolo
            else bridgeReadingWindow(boundaries, onsets, rows, available)
        if (soloFrame != null || nextSolo != null) soloFrame = nextSolo
        if (pairFrame != null || nextPair != null) pairFrame = nextPair
    }

    fun resize(heights: BridgeLaneMotion) {
        if (single == heights.solo.text && available == heights.pair.text) return
        single = heights.solo.text
        available = heights.pair.text
        compute()
    }

    val needsMask get() = soloFrame != null || pairFrame != null

    fun Modifier.follow(ms: () -> Long, animate: Boolean, pressure: () -> Float) = drawWithContent {
        val first = soloFrame
        val both = pairFrame
        if (first == null && both == null) {
            drawContent()
        } else {
            val now = if (rows.isEmpty()) 0L else ms()
            val fraction = pressure()
            val y = bridgeLerp(first?.starts?.offset(now, first.lastTop, animate) ?: 0f,
                both?.starts?.offset(now, both.lastTop, animate) ?: 0f, fraction)
            val top = bridgeLerp(first?.inset?.toFloat() ?: 0f, both?.inset?.toFloat() ?: 0f, fraction)
            val h = bridgeLerp(first?.height?.toFloat() ?: size.height,
                both?.height?.toFloat() ?: size.height, fraction)
            clipRect(top = top, bottom = top + h) {
                translate(top = top - y) {
                    this@drawWithContent.drawContent()
                    bridgeEdgeMasks(boundaries, y, y + h) { a, b, amount ->
                        drawRect(Color.Black, Offset(0f, a), Size(size.width, b - a),
                            alpha = amount, blendMode = BlendMode.DstOut)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlayerBridgeLanes(
    bridge: PlayerLyricBridge, fontSp: Float, translate: Boolean,
) {
    val rows = bridge.rows ?: return
    val motion = LocalSongMotion.current
    val size = fontSp * CURRENT_LYRIC_SIZE_RATIO
    val transfer by animateFloatAsState(
        if (rows.a == null) 1f else if (rows.b != null) BRIDGE_OVERLAP else 0f,
        motion.optical(210), label = "vocalAnchor")
    val windows = remember { Array(2) { DeckWindow() } }
    // Measure the lead and its real secondary text exactly once at full width.
    // Only placement and the draw window can change with the playback clock.
    Layout(modifier = Modifier.fillMaxSize().testTag("ordinary_vocal_bridge"), content = {
        for (deck in 0..1) {
            val first = deck == 0
            val line = if (first) rows.a else rows.b
            val previous = remember { mutableStateOf(line) }
            val frozenMs = remember { LongArray(1) }
            if (line != null) SideEffect {
                previous.value = line
                frozenMs[0] = if (first) bridge.fromMs else bridge.toMs
            }
            val shown = line ?: previous.value
            val align = if (shown?.isDuet == true) TextAlign.End else TextAlign.Start
            val opacity by animateFloatAsState(if (line != null) 1f else 0f, motion.optical(145), label = "deck")
            val ms = {
                if (line != null) {
                    val liveMs = if (first) bridge.fromMs else bridge.toMs
                    frozenMs[0] = liveMs
                    liveMs
                } else {
                    frozenMs[0]
                }
            }
            val level = { if (first) bridge.fromLevel else bridge.toLevel }
            val modifier = Modifier.fillMaxWidth().layoutId(shown?.isDuet == true)
            val viewport = windows[deck]
            val main = modifier.graphicsLayer {
                alpha = opacity * (.75f + .25f * level())
                // Isolate DstOut to this text only. Ordinary rows keep their original layer.
                compositingStrategy = if (viewport.needsMask) CompositingStrategy.Offscreen
                    else CompositingStrategy.Auto
            }
            Box(with(viewport) { main.follow(ms, motion.spatialMotionEnabled) { bridgeCompression(deck, transfer) } }) {
                if (shown != null) {
                    val window = if (first) rows.aWindow else rows.bWindow
                    // Keep the shader mounted at the frozen clock while fading out so unsung
                    // trailing words never flash 100% white during a mid-sentence exit.
                    WordTimedLyricText(
                        shown, active = true, lyricPositionMs = ms,
                        singStartMs = window?.start ?: shown.sungStartMs, singEndMs = window?.end,
                        style = LocalTextStyle.current.copy(textAlign = align, lineBreak = lyricBreaks,
                            fontSize = if (shown.isBackground) (fontSp * .86f).sp else size.sp,
                            lineHeight = if (shown.isBackground) (fontSp * 1.08f).sp else (size * 1.24f).sp,
                            fontWeight = FontWeight.Bold),
                        modifier = Modifier.fillMaxWidth(), vocalGain = { _ -> .84f + .29f * level() },
                        onWrappedWords = viewport::bind,
                    )
                }
            }
            Box(modifier.graphicsLayer { alpha = opacity * (.75f + .25f * level()) }) {
                val sub = shown?.playerSubtitle(if (first) rows.aRoman else rows.bRoman)
                if (translate && sub != null) SongText(sub, Modifier.fillMaxWidth().padding(top = 5.dp),
                    style = LocalTextStyle.current.copy(lineBreak = lyricBreaks),
                    fontSize = (fontSp * .62f).coerceAtLeast(14f).sp,
                    lineHeight = (fontSp * .82f).sp, textAlign = align, color = Color.White.copy(alpha = .70f))
            }
        }
    }) { items, bounds ->
        val full = bounds.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val cells = items.map { it.measure(full) }
        val naturalA = BridgeLaneSize(cells[0].height, cells[1].height)
        val naturalB = BridgeLaneSize(cells[2].height, cells[3].height)
        val none = BridgeLaneSize(0)
        val minimum = if (fontSp < 22f) .94f else .86f
        val fit = fitBridgeLanes(bounds.maxHeight, naturalA, naturalB, density, minimum)
        val start = if (fit.a == naturalA && fit.scale == 1f) fit
            else fitBridgeLanes(bounds.maxHeight, naturalA, none, density, minimum)
        val end = if (fit.b == naturalB && fit.scale == 1f) fit
            else fitBridgeLanes(bounds.maxHeight, none, naturalB, density, minimum)
        val lanes = arrayOf(BridgeLaneMotion(start.a, fit.a, start.scale, fit.scale),
            BridgeLaneMotion(end.b, fit.b, end.scale, fit.scale))
        windows[0].resize(lanes[0])
        windows[1].resize(lanes[1])
        layout(bounds.maxWidth, bounds.maxHeight) {
            val t = transfer
            val top = fit.top(t, start, end)
            val step = lanes[0].occupied(bridgeCompression(0, t)) + fit.separation
            for (deck in 0..1) {
                val lane = lanes[deck]
                val pressure = bridgeCompression(deck, t)
                val scale = lane.scale(pressure)
                val subOpacity = lane.subAlpha(pressure)
                val y = if (deck == 0) top else top + step
                val subY = y + (lane.text(pressure) * scale).roundToInt()
                val main = cells[2 * deck]
                val sub = cells[2 * deck + 1]
                if (scale == 1f && (subOpacity == 0f || subOpacity == 1f)) {
                    main.place(0, y)
                    if (subOpacity == 1f) sub.place(0, subY)
                } else {
                    val right = items[deck * 2].layoutId == true
                    val origin = TransformOrigin(if (right) 1f else 0f, 0f)
                    main.placeWithLayer(0, y) {
                        transformOrigin = origin
                        scaleX = scale
                        scaleY = scale
                    }
                    if (subOpacity > 0f) sub.placeWithLayer(0, subY) {
                        transformOrigin = origin
                        scaleX = scale
                        scaleY = scale
                        alpha = subOpacity
                    }
                }
            }
        }
    }
}
