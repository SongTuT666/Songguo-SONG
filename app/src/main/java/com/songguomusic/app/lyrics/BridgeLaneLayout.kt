package com.songguomusic.app.lyrics

import kotlin.math.roundToInt

/** Dimensions are the original shaped text in pixels. Subtitles include their own top gap. */
internal data class BridgeLaneSize(val text: Int, val subtitle: Int = 0) {
    val total get() = text + subtitle
}

internal data class BridgeLaneFit(
    val a: BridgeLaneSize,
    val b: BridgeLaneSize,
    val scale: Float,
    val separation: Int,
    val pairTop: Int,
    val anchor: Int,
    val height: Int,
) {
    val step = (a.total * scale).roundToInt() + separation

    // At .42 both singers have arrived. Ease any necessary displacement towards
    // the top along with the existing anchor spring instead of teleporting at entry.
    fun top(transfer: Float, start: BridgeLaneFit = this, end: BridgeLaneFit = this): Int {
        val t = transfer.coerceIn(0f, 1f)
        val from = minOf(anchor, height - (start.a.total * start.scale).roundToInt())
        val to = minOf(anchor, height - (end.b.total * end.scale).roundToInt()) - step
        return if (t <= BRIDGE_OVERLAP) {
            from + ((pairTop - from) * (t / BRIDGE_OVERLAP)).roundToInt()
        } else {
            pairTop + ((to - pairTop) * ((t - BRIDGE_OVERLAP) / (1f - BRIDGE_OVERLAP))).roundToInt()
        }
    }
}

/** Crop only at the paragraph's measured line edges. All visible windows show
 * the same number of complete rows, so the other singer never moves as words change. */
internal class BridgeReadingWindow(
    val inset: Int,
    val height: Int,
    val lastTop: Int,
    val starts: BridgeLineStarts,
)

internal fun bridgeReadingWindow(
    boundaries: IntArray, onsets: LongArray, rows: IntArray, available: Int,
): BridgeReadingWindow? {
    if (boundaries.size < 2 || available >= boundaries.last()) return null
    val n = boundaries.lastIndex
    val tallest = (0 until n).maxOf { boundaries[it + 1] - boundaries[it] }.coerceAtLeast(1)
    val count = (available / tallest).coerceIn(1, n)
    val last = n - count
    // The first and last line may have different font padding. A minimum
    // span would fade a fully visible last word at rest. Reserve the largest
    // real span and let the edge mask hide any sliver of the following row.
    val height = (0..last).maxOf { boundaries[it + count] - boundaries[it] }
        .coerceIn(0, available.coerceAtLeast(0))
    val tops = IntArray(rows.size) { i ->
        // During an incoming line's preparation the previous lead must remain
        // fully visible, even when just two rows fit inside this deck.
        boundaries[(rows[i] - count / 2).coerceIn(0, last)]
    }
    return BridgeReadingWindow(
        inset = (available - height).coerceAtLeast(0) / 2,
        height = height,
        lastTop = boundaries[last],
        // A one-row viewport has no spare line. Never slide the only visible
        // word out of view ahead of its actual release.
        starts = BridgeLineStarts(onsets, tops, canPrepare = count > 1, rows = rows),
    )
}

internal const val BRIDGE_OVERLAP = .42f

internal fun bridgeCompression(deck: Int, transfer: Float) = if (deck == 0) {
    (transfer / BRIDGE_OVERLAP).coerceIn(0f, 1f)
} else {
    ((1f - transfer) / (1f - BRIDGE_OVERLAP)).coerceIn(0f, 1f)
}

internal fun bridgeLerp(a: Float, b: Float, fraction: Float) = a + (b - a) * fraction

/** If a secondary line has to leave, finish fading it before giving away its space. */
internal class BridgeLaneMotion(
    val solo: BridgeLaneSize, val pair: BridgeLaneSize, private val from: Float, private val to: Float,
) {
    fun scale(pressure: Float) = bridgeLerp(from, to, pressure)
    fun text(pressure: Float) = bridgeLerp(solo.text.toFloat(), pair.text.toFloat(), pressure)
    fun subAlpha(pressure: Float): Float = when {
        pair.subtitle > 0 -> 1f
        solo.subtitle == 0 -> 0f
        else -> (1f - pressure / .35f).coerceIn(0f, 1f)
    }
    fun occupied(pressure: Float): Int {
        val sub = if (pair.subtitle > 0) pair.subtitle.toFloat()
            else solo.subtitle * ((1f - pressure) / .65f).coerceIn(0f, 1f)
        return ((text(pressure) + sub) * scale(pressure)).roundToInt()
    }
}

/**
 * Normal viewports keep the existing anchor, font, gaps and line breaks. On a small
 * display reduce blank space first. Preserve complete subtitles whenever they fit.
 * In the remaining case reserve a readable section of each lead, never starve B.
 */
internal fun fitBridgeLanes(
    height: Int,
    a: BridgeLaneSize,
    b: BridgeLaneSize,
    density: Float,
    minimumScale: Float,
): BridgeLaneFit {
    fun dp(amount: Int) = (density * amount).roundToInt()
    val top = dp(8)
    val bottom = dp(16)
    val gap = top + bottom + dp(2)
    val anchor = (height * LYRICS_ANCHOR_FRACTION).roundToInt() + top
    if (a.total + b.total + gap + top + bottom <= height) {
        val y = (anchor - ((a.total + gap) * BRIDGE_OVERLAP).roundToInt())
            .coerceIn(top, height - bottom - a.total - gap - b.total)
        return BridgeLaneFit(a, b, 1f, gap, y, anchor, height)
    }
    val edge = minOf(dp(3), height / 12)
    val between = if (a.text == 0 || b.text == 0) 0 else minOf(dp(12), height / 8)
    val available = height - edge * 2 - between
    // Reserve two pixels for rounding the two independently rasterized layers.
    val usable = (available - 2).coerceAtLeast(0)
    val capacity = (usable / minimumScale).toInt()
    val primary = a.text + b.text
    val room = capacity - primary
    val both = a.subtitle + b.subtitle <= room
    val keepA = both || (a.subtitle <= room && (b.subtitle == 0 || a.subtitle <= b.subtitle))
    val keepB = both || (b.subtitle <= room && !keepA)
    val firstSub = if (keepA) a.subtitle else 0
    val secondSub = if (keepB) b.subtitle else 0
    val scale = (usable.toFloat() / (primary + firstSub + secondSub).coerceAtLeast(1))
        .coerceIn(minimumScale, 1f)
    val limit = (usable / scale).toInt()
    val firstText = minOf(a.text, maxOf(limit / 2, limit - b.text))
    val secondText = minOf(b.text, limit - firstText)
    val first = BridgeLaneSize(firstText, firstSub)
    val second = BridgeLaneSize(secondText, secondSub)
    val step = (first.total * scale).roundToInt() + between
    val finish = height - edge - step - (second.total * scale).roundToInt()
    val y = (anchor - (step * BRIDGE_OVERLAP).roundToInt()).coerceIn(edge, maxOf(edge, finish))
    return BridgeLaneFit(first, second, scale, between, y, anchor, height)
}

/** Time to a different wrapped row comes only from a real cue. Pure line-level
 * lyrics retain the first portion. No inferred character clock or playback history. */
internal class BridgeLineStarts(
    private val times: LongArray,
    private val tops: IntArray,
    private val canPrepare: Boolean = true,
    private val rows: IntArray? = null,
) {
    fun offset(now: Long, limit: Int, animate: Boolean): Float {
        if (limit <= 0 || times.isEmpty()) return 0f
        val match = times.binarySearch(now)
        val i = if (match >= 0) match else -match - 2
        val current = if (i < 0) 0 else tops[i].coerceAtMost(limit)
        if (!animate || !canPrepare || i == times.lastIndex) return current.toFloat()
        val next = i + 1
        // A single cue may span several lines. Sliding across blank or untimed
        // rows in advance would conceal the current syllable before its release.
        if (rows != null && rows[next] > (if (i < 0) 0 else rows[i]) + 1) return current.toFloat()
        val left = times[next] - now
        val span = if (i < 0) 120L else (times[next] - times[i]).coerceIn(1L, 120L)
        if (left >= span) return current.toFloat()
        val t = (1f - left.toFloat() / span).coerceIn(0f, 1f)
        return current + (tops[next].coerceAtMost(limit) - current) * t * t * (3f - 2f * t)
    }
}

/** Remove partial lines while a deck scrolls between real wrapped cues. Work in
 * the paragraph's own pixel coordinates. A complete reading row must remain,
 * even when fallback fonts produce uneven line heights. */
internal inline fun bridgeEdgeMasks(
    boundaries: IntArray, from: Float, until: Float,
    erase: (start: Float, end: Float, amount: Float) -> Unit,
) {
    if (boundaries.size < 3 || until <= from) return
    val p = boundaries.binarySearch(from.toInt())
    val first = if (p < 0) -p - 1 else if (from > boundaries[p]) p + 1 else p
    val q = boundaries.binarySearch(until.toInt())
    val last = if (q < 0) -q - 2 else q
    if (last <= first) return
    if (first > 0) {
        val a = boundaries[first - 1].toFloat()
        val b = boundaries[first].toFloat()
        val amount = bridgeCutAlpha(from - a, b - a)
        if (amount > 0f) erase(a, b, amount)
    }
    if (last < boundaries.lastIndex) {
        val a = boundaries[last].toFloat()
        val b = boundaries[last + 1].toFloat()
        val amount = bridgeCutAlpha(b - until, b - a)
        if (amount > 0f) erase(a, b, amount)
    }
}

internal fun bridgeCutAlpha(missing: Float, height: Float): Float {
    // The first two pixels absorb layout rounding. Fade through the leading
    // before glyph bodies can be cut in half. Keep complete lines untouched.
    val t = ((missing - 2f) / (height * .16f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
