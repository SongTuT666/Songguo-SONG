package com.songguomusic.app.ui.screens.home

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.PI
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/** The first and last rack windows fill the viewport without adding empty cases. */
internal fun dailyCdRackCenter(position: Float, itemCount: Int, viewportWidth: Float, spacing: Float,
    edgeInset: Float = spacing * .5f): Float {
    val current = clampDailyCoverShelfPosition(position, itemCount)
    if (itemCount <= 1 || !viewportWidth.isFinite() || !spacing.isFinite() || spacing <= 0f) return current
    val inset = if (edgeInset.isFinite()) maxOf(spacing * .5f, edgeInset) else spacing * .5f
    val halfWindow = ((viewportWidth * .5f - inset) / spacing).coerceAtLeast(0f)
    val last = (itemCount - 1).toFloat()
    return if (last <= halfWindow * 2f) last * .5f else current.coerceIn(halfWindow, last - halfWindow)
}

/** Bound the closed 142×125×10.4mm case in the renderer's viewer-relative perspective. */
internal fun dailyCdRackEdgeInset(caseWidth: Float, viewportWidth: Float, viewportHeight: Float): Float {
    if (!caseWidth.isFinite() || caseWidth <= 0f || !viewportWidth.isFinite() || viewportWidth <= 0f ||
        !viewportHeight.isFinite() || viewportHeight <= 0f) return 0f
    val cameraDistance = 1000.0
    val pixelsPerMillimetre = 2.95 * viewportHeight / (2.0 * cameraDistance)
    val scaleAtRest = caseWidth / (142.0 * pixelsPerMillimetre)
    val authoredYaw = 80.0 * PI / 180.0
    val scale = scaleAtRest * cameraDistance / (cameraDistance + sin(authoredYaw) * 69.6 * scaleAtRest)
    var inset = 0.0
    for (anchor in listOf(0.0, viewportWidth * .5, viewportWidth.toDouble())) {
        val centerX = (anchor - viewportWidth * .5) / pixelsPerMillimetre
        val yaw = authoredYaw - atan2(centerX, cameraDistance)
        for (x in listOf(-71.0, 71.0)) for (z in listOf(-5.2, 5.2)) {
            val worldX = centerX + (cos(yaw) * x + sin(yaw) * z) * scale
            val worldZ = (-sin(yaw) * x + cos(yaw) * z) * scale
            val projected = viewportWidth * .5 + worldX * pixelsPerMillimetre * cameraDistance / (cameraDistance - worldZ)
            inset = maxOf(inset, abs(projected - anchor))
        }
    }
    // The API26 fallback uses the existing millimetre camera before scaling its drawing.
    for (x in listOf(-71.0, 71.0)) for (z in listOf(-5.2, 5.2)) {
        val worldX = cos(authoredYaw) * x + sin(authoredYaw) * z
        val worldZ = -sin(authoredYaw) * x + cos(authoredYaw) * z
        val nativeExtent = abs(worldX * caseWidth / 142.0 * cameraDistance / (cameraDistance - worldZ))
        inset = maxOf(inset, nativeExtent)
    }
    return inset.coerceAtMost(Float.MAX_VALUE.toDouble()).toFloat()
}

/** Clamped spatial interpolation for the rack's drawing-layer poses. */
internal fun dailyCdRackSmoothStep(value: Float): Float {
    val fraction = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
    return fraction * fraction * (3f - 2f * fraction)
}

/** Adjacent cases exchange their preview continuously around the fractional selection. */
internal fun dailyCdRackSelectionPeek(index: Int, position: Float): Float =
    dailyCdRackSmoothStep(1f - abs(index - position))

/** Neighbors make room around the focus while retaining their continuous rack order. */
internal fun dailyCdRackSlotOffset(index: Int, position: Float, rackCenter: Float,
    spacing: Float, previewGap: Float): Float {
    val side = 2f * dailyCdRackSmoothStep((index - position + 1f) * .5f) - 1f
    return (index - rackCenter) * spacing + previewGap * .5f * side
}

/** Keep translation moving as the cleared case starts turning toward the listener. */
internal fun dailyCdRackPull(extraction: Float): Float {
    val progress = if (extraction.isFinite()) extraction.coerceIn(0f, 1f) else 0f
    return dailyCdRackSmoothStep(progress / .70f)
}

internal fun dailyCdRackPreviewPull(extraction: Float, preview: Float): Float {
    val fullPull = dailyCdRackPull(extraction)
    val focus = if (preview.isFinite()) preview.coerceIn(0f, 1f) else 0f
    return fullPull + (1f - fullPull) * .14f * focus
}

internal fun dailyCdRackTurn(extraction: Float): Float {
    val progress = if (extraction.isFinite()) extraction.coerceIn(0f, 1f) else 0f
    return dailyCdRackSmoothStep((progress - .48f) / .52f)
}

internal fun dailyCdRackPreviewTurn(extraction: Float, preview: Float): Float {
    val fullTurn = dailyCdRackTurn(extraction)
    val focus = if (preview.isFinite()) preview.coerceIn(0f, 1f) else 0f
    val rackYaw = 80f + (67.5f - 80f) * focus
    return 1f - (1f - fullTurn) * rackYaw / 90f
}

/** Staggered per-case arrival progress sweeping sequentially across the visible rack. */
internal fun dailyCdRackEntranceProgress(entrance: Float, orderFromLead: Int): Float {
    val global = if (entrance.isFinite()) entrance else 1f
    if (global >= 1f) return 1f
    val order = orderFromLead.coerceIn(0, 10)
    val delay = order * 0.024f
    val window = 0.76f
    if (global <= delay) return 0f
    val normalized = ((global - delay) / window).coerceIn(0f, 1f)
    return dailyCdRackSmoothStep(normalized)
}

/** Bound the entire entrance, including the per-slot trail. The focus must be drawn
 * before its presentation callback can advance the entrance animation. */
internal fun dailyCdRackRightSlideDistance(viewportWidth: Float, heroRestX: Float, trailPx: Float = 0f): Float {
    if (!viewportWidth.isFinite() || viewportWidth <= 0f || !heroRestX.isFinite()) return 0f
    val maxSafeRight = (viewportWidth * 0.84f - heroRestX).coerceAtLeast(0f)
    val trail = if (trailPx.isFinite()) trailPx.coerceAtLeast(0f) else 0f
    return minOf(viewportWidth * 0.44f + trail, maxSafeRight)
}

/** Staggered entrance progress for shelf metadata (0), ruler (1), and glass controls (2). */
internal fun dailyShelfChromeStageProgress(entrance: Float, stage: Int): Float {
    val global = if (entrance.isFinite()) entrance else 1f
    if (global >= 1f) return 1f
    val clampedStage = stage.coerceIn(0, 3)
    val delay = clampedStage * 0.08f
    val window = 0.76f
    if (global <= delay) return 0f
    return dailyCdRackSmoothStep(((global - delay) / window).coerceIn(0f, 1f))
}

/** A missing collection has no selected item, while its resting drawing position remains zero. */
internal fun clampDailyCoverShelfPosition(position: Float, itemCount: Int): Float {
    val lastIndex = (itemCount.toLong() - 1L).coerceAtLeast(0L).toFloat()
    return if (position.isFinite()) position.coerceIn(0f, lastIndex) else 0f
}

/** The shelf already owns the drag, inertia and spring. Never ease that position a second time. */
internal data class DailyPaperSpan(val left: Int, val right: Int, val fraction: Float)

internal fun dailyPaperSpan(position: Float, count: Int): DailyPaperSpan {
    val bounded = clampDailyCoverShelfPosition(position, count)
    val left = bounded.toInt()
    return DailyPaperSpan(left, minOf(left + 1, (count - 1).coerceAtLeast(0)), bounded - left)
}

internal const val DailyPaperInk = .42f

// Source-over attenuates the first bitmap by (1 - secondAlpha). Compensate so the
// two images together always cover exactly 42% of the ground, including halfway.
internal fun dailyPaperFirstAlpha(fraction: Float): Float =
    DailyPaperInk * (1f - fraction) / (1f - DailyPaperInk * fraction)

/** A grab near the thumb preserves the finger's contact point on that thumb. */
internal fun dailyRulerGrabOffset(
    pointerX: Float,
    position: Float,
    width: Float,
    itemCount: Int,
    grabRadius: Float,
): Float {
    if (itemCount <= 1 || !pointerX.isFinite() || !position.isFinite() || !width.isFinite() ||
        width <= 0f || !grabRadius.isFinite() || grabRadius < 0f) return 0f
    val thumbX = clampDailyCoverShelfPosition(position, itemCount).toDouble() / (itemCount - 1) * width
    val offset = pointerX.toDouble() - thumbX
    return if (abs(offset) <= grabRadius) offset.toFloat() else 0f
}

/** Ruler dragging is linear in the finger's absolute position, including its initial grab offset. */
internal fun dailyRulerPositionAt(
    pointerX: Float,
    width: Float,
    itemCount: Int,
    grabOffset: Float = 0f,
): Float {
    if (itemCount <= 1 || !pointerX.isFinite() || !width.isFinite() || width <= 0f ||
        !grabOffset.isFinite()) return 0f
    val position = (pointerX.toDouble() - grabOffset) / width * (itemCount - 1)
    return clampDailyCoverShelfPosition(finiteDailyCoverShelfFloat(position), itemCount)
}

/** Limit release momentum to the critically damped spring's remaining distance to its nearest stop. */
internal fun dailyRulerReleaseVelocity(
    position: Float,
    velocity: Float,
    itemCount: Int,
    stiffness: Float = 340f,
): Float {
    if (itemCount <= 1 || !position.isFinite() || !velocity.isFinite() || !stiffness.isFinite() ||
        stiffness <= 0f) return 0f
    val lastIndex = (itemCount - 1).toDouble()
    val current = clampDailyCoverShelfPosition(position, itemCount).toDouble().coerceIn(0.0, lastIndex)
    val target = floor(current + .5).coerceIn(0.0, lastIndex)
    val distance = target - current
    if (distance * velocity <= 0.0) return 0f
    val maximum = sqrt(stiffness.toDouble()) * abs(distance)
    return (sign(distance) * minOf(abs(velocity.toDouble()), maximum)).toFloat()
}

/** Keep the last detent until the finger passes an additional .08 item beyond the rounding boundary. */
internal fun dailyRulerHapticIndex(position: Float, previousIndex: Int, itemCount: Int): Int {
    if (itemCount <= 1) return 0
    val previous = previousIndex.coerceIn(0, itemCount - 1)
    if (!position.isFinite()) return previous
    val current = clampDailyCoverShelfPosition(position, itemCount)
    val lower = (previous.toDouble() - .58).toFloat()
    val upper = (previous.toDouble() + .58).toFloat()
    return if (current < lower || current > upper) {
        floor(current.toDouble() + .5).toInt().coerceIn(0, itemCount - 1)
    } else previous
}

/** Keep both sides of a fractional focus mounted throughout a continuous drag. */
internal fun dailyCoverShelfVisibleIndices(
    position: Float,
    itemCount: Int,
    radius: Int = 5,
): IntRange {
    if (itemCount <= 0) return IntRange.EMPTY
    val focus = clampDailyCoverShelfPosition(position, itemCount).toDouble()
    val extent = radius.coerceAtLeast(0).toLong()
    val lastIndex = itemCount.toLong() - 1L
    val first = (floor(focus).toLong() - extent).coerceIn(0L, lastIndex)
    val last = (ceil(focus).toLong() + extent).coerceIn(0L, lastIndex)
    return first.toInt()..last.toInt()
}

/**
 * Velocity is selected-index units per second, positive toward larger indices. A release
 * projects at most three covers ahead. The caller owns the interruptible landing animation.
 */
internal fun dailyCoverShelfSettledIndex(
    position: Float,
    velocityItemsPerSecond: Float,
    itemCount: Int,
): Int? {
    if (itemCount <= 0) return null
    val focus = clampDailyCoverShelfPosition(position, itemCount).toDouble()
    val velocity = if (velocityItemsPerSecond.isFinite()) velocityItemsPerSecond.toDouble() else 0.0
    val travel = (velocity * .18).coerceIn(-3.0, 3.0)
    val lastIndex = itemCount - 1
    val projected = (focus + travel).coerceIn(0.0, lastIndex.toDouble())
    return floor(projected + .5).toInt().coerceIn(0, lastIndex)
}

private fun finiteDailyCoverShelfFloat(value: Double): Float =
    value.coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()
