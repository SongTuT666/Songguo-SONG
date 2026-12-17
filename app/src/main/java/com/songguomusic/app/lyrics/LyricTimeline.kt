package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import java.util.TreeMap
import kotlin.math.roundToInt

internal enum class CreditPolicy { DIM, FULL }
internal enum class LyricPreparation(val staggerMs: Long) { FIRST(0L), SECOND(32L) }
internal const val LYRIC_PREPARATION_MIN_MS = 125L

// The cue is in song time but delay() uses wall time. Keep the short-gap
// behaviour and aim for a 160 ms lead at 2x before staggering the pair.
internal fun lyricPreparationDelayMs(remainingMs: Long, slot: LyricPreparation): Long {
    val target = (remainingMs - 470L).coerceIn(38L, 1_400L)
    val latest = ((remainingMs - 160L) / 2L).coerceAtLeast(38L)
    return minOf(target, latest) + slot.staggerMs
}

internal enum class LyricRest { INTRO, INTERLUDE, END }

internal data class InterludeState(val kind: LyricRest, val startMs: Long, val endMs: Long)
/** Equal while an unrelated voice joins or releases without changing this row. */
internal data class LyricRowSection(
    val focusIndex: Int, val active: Boolean, val creditPolicy: CreditPolicy,
    val rest: Boolean, val preparation: LyricPreparation?,
)

internal data class LyricTimelineState(
    val focusIndex: Int,
    val activeLineIndices: Set<Int>,
    val interludeState: InterludeState?,
    val creditPolicy: CreditPolicy,
    /** Latest audible lead (or backing if alone), independent of the sticky scroll anchor. */
    val voiceIndex: Int?,
    val nextLineIndex: Int?,
    private val pairedIndex: Int?,
) {
    fun row(index: Int) = LyricRowSection(
        focusIndex, index in activeLineIndices, creditPolicy, interludeState != null, preparation(index),
    )

    fun preparation(index: Int): LyricPreparation? = when (index) {
        nextLineIndex -> LyricPreparation.FIRST
        pairedIndex -> LyricPreparation.SECOND
        else -> null
    }
}

internal data class SungWindow(val start: Long, val end: Long, val reliableEnd: Boolean)

private const val REST_MS = 6_000L
private const val PREPARE_MS = 900L

/** One 8-bit alpha per dot. No repeat draws between changes in the rendered colour. */
internal fun InterludeState.indicatorAlphas(nowMs: Long, animate: Boolean): Int {
    if (kind == LyricRest.END || endMs <= startMs) return 0
    if (!animate) return 0x909090
    if (nowMs <= startMs || nowMs >= endMs - PREPARE_MS) return 0
    val elapsed = nowMs - startMs
    val ramp = (minOf(elapsed, endMs - PREPARE_MS - nowMs) / 420f).coerceAtMost(1f)
    val progress = elapsed.toFloat() / (endMs - startMs) * 3f
    var alphas = 0
    for (i in 0..2) {
        val lit = (progress - i).coerceIn(0f, 1f)
        val alpha = ((.34f + .45f * lit) * ramp * 255f).roundToInt()
        alphas = alphas or (alpha shl (8 * i))
    }
    return alphas
}

/** Packs 3 dot alphas (bits 0..23) and 8-bit coalesce progress (bits 24..31) so Canvas never reads the raw clock. */
internal fun InterludeState.indicatorAndCoalesce(nowMs: Long, animate: Boolean): Int {
    val alphas = indicatorAlphas(nowMs, animate)
    val remainingBeforePrepare = (endMs - PREPARE_MS) - nowMs
    val coalesceByte = if (animate && remainingBeforePrepare in 0L..600L) {
        ((remainingBeforePrepare / 600f).coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
    } else {
        255
    }
    return (alphas and 0x00FFFFFF) or (coalesceByte shl 24)
}

/**
 * Tiny ensembles use ordinary immutable sets. Keep large overlaps as views on the same
 * immutable windows. Membership stays constant-time even for thousands of concurrent
 * cues from a malformed sidecar, with no set copy per onset or release.
 */
private class VoicesAt(
    private val windows: Array<SungWindow?>, private val at: Long, override val size: Int,
) : AbstractSet<Int>() {
    override fun contains(element: Int): Boolean {
        val w = windows.getOrNull(element) ?: return false
        return at >= w.start && at < w.end
    }
    override fun iterator(): Iterator<Int> = windows.indices.asSequence().filter { it in this }.iterator()
}

/** One immutable score. A seek and continuous playback always select the same half-open interval. */
internal class LyricTimeline(document: LyricDocument) {
    private val lines = document.lines
    private val credits = BooleanArray(lines.size) { LrcParser.isLyricCreditLine(lines[it].text) }
    fun credit(i: Int) = credits[i]
    private val sung = lines.indices.filter { !credits[it] && lines[it].text.isNotBlank() }
        .sortedWith(compareBy<Int> { lines[it].sungStartMs }.thenBy { lines[it].isBackground })
    private val windows = arrayOfNulls<SungWindow>(lines.size)
    fun window(i: Int) = windows[i]
    private val nextDelay = LongArray(lines.size) { 2_000L }
    fun interval(i: Int) = nextDelay.getOrElse(i) { 2_000L }
    private val times: LongArray
    private val states: List<LyricTimelineState>

    private class Change {
        val starts = mutableListOf<Int>()
        val stops = mutableListOf<Int>()
        var prepare: Int? = null
    }

    init {
        val events = TreeMap<Long, Change>()
        fun change(at: Long) = events.getOrPut(at) { Change() }
        change(0L)
        var next = Long.MAX_VALUE
        for (pos in sung.indices.reversed()) {
            val index = sung[pos]
            val line = lines[index]
            val start = line.sungStartMs
            val following = sung.getOrNull(pos + 1)?.let { lines[it].sungStartMs }
            if (following != null && following > start) next = following
            val known = reliableEnd(line)
            val end = known ?: minOf(next, safeAdd(start, 8_000L))
            windows[index] = SungWindow(start, end, known != null)
        }
        // A short insert inside a held line must not create an instrumental gap.
        val rests = mutableMapOf<Long, InterludeState>()
        var furthest = 0L
        var reliable = true
        for (i in sung) {
            val w = windows[i]!!
            if (w.start >= w.end) continue
            change(w.start).starts.add(i)
            change(w.end).stops.add(i)
            if (reliable && w.start - furthest >= REST_MS) {
                val kind = if (furthest == 0L) LyricRest.INTRO else LyricRest.INTERLUDE
                rests[furthest] = InterludeState(kind, furthest, w.start)
                change(w.start - PREPARE_MS).prepare = i
            }
            if (w.end > furthest) {
                furthest = w.end
                reliable = w.reliableEnd
            } else if (w.end == furthest) reliable = reliable || w.reliableEnd
        }
        // Resolve simultaneous leads in source order. On a nested line's release the
        // preceding voice can sing on without dragging the reading anchor backwards.
        val active = sortedSetOf(compareBy<Int> { lines[it].isBackground }
            .thenByDescending { lines[it].sungStartMs }.thenBy { it })
        var focus = sung.firstOrNull() ?: 0
        var upcoming = 0
        var rest: InterludeState? = null
        times = LongArray(events.size)
        states = events.entries.mapIndexed { slot, (at, event) ->
            times[slot] = at
            event.stops.forEach { active.remove(it) }
            val priorLead = active.isNotEmpty() && !lines[active.first()].isBackground
            active.addAll(event.starts)
            val lead = event.starts.firstOrNull { !lines[it].isBackground }
            // Never snap backwards when an inner phrase ends. The surviving row stays lit.
            val target = lead ?: event.prepare ?: event.starts.firstOrNull()?.takeUnless { priorLead }
            if (target != null && target != focus) {
                // A backing voice joining a sustained lead must not speed up the scroll spring.
                // Count each reading anchor once, even when a rest prepares it before the onset.
                nextDelay[focus] = windows[target]!!.start - windows[focus]!!.start
                focus = target
            }
            rest = when {
                active.isNotEmpty() || event.prepare != null -> null
                at == furthest && sung.isNotEmpty() -> InterludeState(LyricRest.END, at, at)
                else -> rests[at] ?: rest
            }
            while (upcoming < sung.size && lines[sung[upcoming]].sungStartMs <= at) upcoming++
            val voices = if (active.size <= 4) active.toSet() else VoicesAt(windows, at, active.size)
            val first = if (rest == null) sung.getOrNull(upcoming) else null
            // Only one extra row. Waiting for the first onset leaves no preparation time for it.
            val paired = if (first == null) null else sung.getOrNull(upcoming + 1)?.takeIf {
                windows[it]!!.start - windows[first]!!.start < LYRIC_PREPARATION_MIN_MS
            }
            LyricTimelineState(focus, voices, rest,
                if (sung.isEmpty()) CreditPolicy.FULL else CreditPolicy.DIM,
                if (active.isEmpty()) null else active.first(),
                first, paired)
        }
    }

    fun at(positionMs: Long): LyricTimelineState = states[intervalIndexAt(positionMs)]

    internal fun intervalIndexAt(positionMs: Long): Int {
        val hit = times.binarySearch(positionMs)
        return if (hit >= 0) hit else (-hit - 2).coerceAtLeast(0)
    }

    internal fun stateAtIndex(index: Int): LyricTimelineState = states[index]

    internal fun intervalStartMs(index: Int): Long = times[index]

    internal fun intervalEndMs(index: Int): Long =
        if (index + 1 < times.size) times[index + 1] else Long.MAX_VALUE

    private fun reliableEnd(line: LyricLine): Long? {
        val start = line.sungStartMs
        val last = line.words.takeUnless { line.wordTimingsEstimated || line.wordTimingsVocalGuided }?.maxOfOrNull {
            safeAdd(it.timeMs, it.durationMs.coerceAtLeast(0L))
        }
        return last?.takeIf { it > start } ?: line.durationMs?.takeIf { it > 0 }
            ?.let { safeAdd(line.timeMs, it) }?.takeIf { it > start }
    }

    private fun safeAdd(time: Long, duration: Long) =
        if (time > Long.MAX_VALUE - duration) Long.MAX_VALUE else time + duration
}
