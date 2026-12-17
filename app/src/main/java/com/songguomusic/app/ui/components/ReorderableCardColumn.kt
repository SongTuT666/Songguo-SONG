package com.songguomusic.app.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.zIndex
import com.songguomusic.app.ui.motion.CardSlot
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.ReorderReleaseMotion
import com.songguomusic.app.ui.motion.ReorderSessionOwner
import com.songguomusic.app.ui.motion.cardDropIndex
import com.songguomusic.app.ui.motion.cardSlots
import com.songguomusic.app.ui.motion.consumeReorderRelease
import com.songguomusic.app.ui.motion.movedCard
import com.songguomusic.app.ui.motion.reorderAnimationVelocity
import com.songguomusic.app.ui.motion.reorderCatchIndex
import com.songguomusic.app.ui.motion.reorderCommit
import com.songguomusic.app.ui.motion.settleReorderPosition
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

private data class CardDrag<K>(
    val epoch: Any,
    val key: K,
    val original: List<K>,
    val from: Int,
    val target: Int,
    val startTop: Float,
    val startLeft: Float,
    val startPointer: Offset,
    val pointer: Offset,
    val startScroll: Float,
    val lift: State<Float>?,
    val dropActivated: Boolean = false,
    val releaseTop: Float? = null,
    val releaseLeft: Float = 0f,
    val releaseVelocity: Float = 0f,
    val droppedOutside: Boolean = false,
)

private class CardColumnCoordinates {
    var layout: LayoutCoordinates? = null
}

internal data class CardColumnDropPreview<K : Any>(val key: K, val index: Int, val heightPx: Int)

internal data class CardSlot2D(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val isCompact: Boolean = false,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
    val centerX: Float get() = left + width * 0.5f
    val centerY: Float get() = top + height * 0.5f
}

/**
 * Packs mixed full-width and half-width compact cards into rows:
 * - Two consecutive compact cards share a row side-by-side (`left` and `right`).
 * - A lone compact card before a full-width card (or at the end) stays half-width on the left,
 *   leaving the right half of that row empty.
 */
internal fun <K> compactCardSlots(
    keys: List<K>,
    isCompact: (K) -> Boolean,
    heights: Map<K, Int>,
    fullWidthPx: Float,
    spacingPx: Float,
    compactPadPx: Float,
    compactGapPx: Float,
): Map<K, CardSlot2D> {
    val safeFull = fullWidthPx.coerceAtLeast(0f)
    val halfWidth = ((safeFull - compactPadPx * 2f - compactGapPx) * 0.5f).coerceAtLeast(0f)
    val leftX = compactPadPx
    val rightX = compactPadPx + halfWidth + compactGapPx
    val slots = LinkedHashMap<K, CardSlot2D>(keys.size)
    var y = 0f
    var pendingLeftHeight: Float? = null
    for (key in keys) {
        val h = (heights[key] ?: 0).toFloat().coerceAtLeast(0f)
        if (!isCompact(key)) {
            if (pendingLeftHeight != null) {
                y += pendingLeftHeight + spacingPx
                pendingLeftHeight = null
            }
            slots[key] = CardSlot2D(0f, y, safeFull, h, isCompact = false)
            y += h + spacingPx
        } else if (pendingLeftHeight == null) {
            slots[key] = CardSlot2D(leftX, y, halfWidth, h, isCompact = true)
            pendingLeftHeight = h
        } else {
            slots[key] = CardSlot2D(rightX, y, halfWidth, h, isCompact = true)
            y += maxOf(pendingLeftHeight, h) + spacingPx
            pendingLeftHeight = null
        }
    }
    return slots
}

internal fun compactSlotsTotalHeight(slots: Collection<CardSlot2D>): Float =
    slots.maxOfOrNull { it.bottom } ?: 0f

internal fun <K> cardDropIndex2D(
    original: List<K>,
    from: Int,
    currentTarget: Int,
    draggedCenterX: Float,
    draggedCenterY: Float,
    isCompact: (K) -> Boolean,
    heights: Map<K, Int>,
    fullWidthPx: Float,
    spacingPx: Float,
    compactPadPx: Float,
    compactGapPx: Float,
): Int {
    if (from !in original.indices || fullWidthPx <= 0f) return currentTarget
    val dragKey = original[from]
    val dragCompact = isCompact(dragKey)
    fun slotFor(candidateIndex: Int): Pair<List<K>, CardSlot2D>? {
        val order = movedCard(original, from, candidateIndex)
        val slot = compactCardSlots(order, isCompact, heights, fullWidthPx, spacingPx, compactPadPx, compactGapPx)[dragKey]
            ?: return null
        return order to slot
    }
    val currentPair = slotFor(currentTarget) ?: return currentTarget
    val currentSlot = currentPair.second

    fun score(order: List<K>, slot: CardSlot2D, candidateIndex: Int): Float {
        val dx = if (dragCompact) draggedCenterX - slot.centerX else 0f
        val dy = draggedCenterY - slot.centerY
        var dist = kotlin.math.hypot(dx, dy)
        if (!dragCompact && candidateIndex in 1 until order.lastIndex) {
            if (isCompact(order[candidateIndex - 1]) && isCompact(order[candidateIndex + 1])) {
                var run = 0
                var i = candidateIndex - 1
                while (i >= 0 && isCompact(order[i])) {
                    run++
                    i--
                }
                if (run % 2 == 1) dist += maxOf(slot.height * 0.45f, 48f)
            }
        }
        return dist
    }

    val currentScore = score(currentPair.first, currentSlot, currentTarget)
    val hysteresis = minOf(currentSlot.width, currentSlot.height).coerceAtLeast(36f) * 0.10f
    var bestIndex = currentTarget
    var bestScore = currentScore - hysteresis

    for (cand in original.indices) {
        if (cand == currentTarget) continue
        val (candOrder, candSlot) = slotFor(cand) ?: continue
        val candScore = score(candOrder, candSlot, cand)
        if (candScore < bestScore) {
            bestScore = candScore
            bestIndex = cand
        }
    }
    return bestIndex
}

internal fun cardColumnDropOffset(index: Int, movingIndex: Float, extent: Float): Float =
    (index + 1f - movingIndex).coerceIn(0f, 1f) * extent

internal data class CardColumnGap(val top: Float, val height: Float, val share: Float)

/** Between slots the available space is split around the passing card. Keep the outline inside it. */
internal fun cardColumnVisibleGap(slots: List<CardSlot>, spacing: Float, movingIndex: Float, extent: Float): CardColumnGap {
    val slot = movingIndex.roundToInt().coerceIn(0, slots.size)
    val slotTop = slots.getOrNull(slot)?.top ?: slots.lastOrNull()?.let { it.top + it.height + spacing } ?: 0f
    val above = if (slot == 0) 0f else cardColumnDropOffset(slot - 1, movingIndex, 1f)
    val below = if (slot == slots.size) 1f else cardColumnDropOffset(slot, movingIndex, 1f)
    return CardColumnGap(slotTop + above * extent, (below - above) * extent, below - above)
}

private fun cardLiftScale(lift: Float): Float = 1f + 0.012f * lift

private fun <K : Any> cardColumnMeasuredHeights(heights: Map<K, Int>, preview: CardColumnDropPreview<K>?): Map<K, Int> =
    if (preview != null && (heights[preview.key] ?: 0) == 0) heights + (preview.key to preview.heightPx) else heights

internal fun <K : Any> cardColumnDropSlots(
    keys: List<K>,
    heights: Map<K, Int>,
    spacing: Float,
    preview: CardColumnDropPreview<K>,
): Map<K, CardSlot> {
    if (preview.key in keys) return cardSlots(keys, cardColumnMeasuredHeights(heights, preview), spacing)
    val ordered = keys.toMutableList().apply { add(preview.index.coerceIn(0, size), preview.key) }
    return cardSlots(ordered, heights + (preview.key to preview.heightPx), spacing)
}

/**
 * Small, measured card groups. During a drag only the visual slots change; persistence happens
 * once at release. Absolute animated positions survive the repository's eventual order update.
 */
@Composable
internal fun <T, K : Any> ReorderableCardColumn(
    items: List<T>,
    itemKey: (T) -> K,
    spacing: Dp,
    shape: Shape,
    onMove: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    dragWholeCard: Boolean = false,
    autoScrollCompensation: () -> Float = { 0f },
    onDragPositionInWindow: (Float) -> Unit = {},
    reorderEnabled: Boolean = true,
    dragHandleOnDown: Boolean = false,
    editWiggle: Boolean = false,
    canCatchOnDown: Boolean = true,
    liftShadow: Boolean = true,
    onCardDragStarted: (() -> Unit)? = null,
    onCardDragBounds: (Rect?) -> Unit = {},
    onCardDrop: (T, Rect) -> Boolean = { _, _ -> false },
    externalDropPreview: CardColumnDropPreview<K>? = null,
    externalDropPreviewContent: @Composable (K) -> Unit = {},
    isCompactKey: ((K) -> Boolean)? = null,
    compactHorizontalPadding: Dp = Dp(0f),
    compactGap: Dp = Dp(0f),
    content: @Composable (item: T, index: Int, handle: Modifier, lifted: Boolean) -> Unit,
) {
    val keys = items.map(itemKey)
    val heights = remember { mutableStateMapOf<K, Int>() }
    var drag by remember { mutableStateOf<CardDrag<K>?>(null) }
    val sessionOwner = remember { ReorderSessionOwner() }
    val releaseMotion = remember { ReorderReleaseMotion() }
    val columnCoordinates = remember { CardColumnCoordinates() }
    val motion = LocalSongMotion.current
    val freeDrag = onCardDragStarted != null
    val density = LocalDensity.current
    val spacingPx = with(density) {
        // Arrangement.spacedBy places measured children on integer-pixel slots.
        if (freeDrag) spacing.roundToPx().toFloat() else spacing.toPx()
    }
    val compactPadPx = with(density) { compactHorizontalPadding.roundToPx().toFloat() }
    val compactGapPx = with(density) { compactGap.roundToPx().toFloat() }
    val use2DLayout = isCompactKey != null
    val compactCheck: (K) -> Boolean = isCompactKey ?: { false }
    var layoutWidthPx by remember { mutableStateOf(0f) }
    val haptics = LocalHapticFeedback.current
    val latestMove by rememberUpdatedState(onMove)
    val latestDragPosition by rememberUpdatedState(onDragPositionInWindow)
    val latestStart by rememberUpdatedState(onCardDragStarted)
    val latestCanCatch by rememberUpdatedState(canCatchOnDown)
    val latestBounds by rememberUpdatedState(onCardDragBounds)
    val latestDrop by rememberUpdatedState(onCardDrop)
    val latestItems by rememberUpdatedState(items)
    val latestScroll by rememberUpdatedState(autoScrollCompensation)
    val latestKeys by rememberUpdatedState(keys)
    val editClock = rememberCardEditClock(editWiggle)
    var departingPreview by remember { mutableStateOf<CardColumnDropPreview<K>?>(null) }
    val requestedPreview = externalDropPreview?.takeIf { drag == null && it.heightPx > 0 }
    val dropPreview = requestedPreview ?: departingPreview
    val installedPreview = dropPreview?.takeIf { it.key in keys }
    val measuredHeights = cardColumnMeasuredHeights(heights, installedPreview)
    val ready = keys.all { (measuredHeights[it] ?: 0) > 0 } && (!use2DLayout || layoutWidthPx > 0f)

    val baseSlots2D: Map<K, CardSlot2D> = if (use2DLayout) {
        compactCardSlots(keys, compactCheck, measuredHeights, layoutWidthPx, spacingPx, compactPadPx, compactGapPx)
    } else {
        val linear = if (installedPreview == null) cardSlots(keys, measuredHeights, spacingPx)
        else cardColumnDropSlots(keys, heights, spacingPx, installedPreview)
        linear.mapValues { (_, slot) -> CardSlot2D(0f, slot.top, layoutWidthPx, slot.height, isCompact = false) }
    }
    val previewKeys = drag?.let { movedCard(it.original, it.from, it.target) } ?: keys
    val dropPreviewOrder2D: List<K>? = if (use2DLayout && requestedPreview != null && installedPreview == null && drag == null && ready) {
        keys.toMutableList().apply { add(requestedPreview.index.coerceIn(0, size), requestedPreview.key) }
    } else null
    val dropPreviewSlots2D: Map<K, CardSlot2D>? = if (dropPreviewOrder2D != null && requestedPreview != null) {
        compactCardSlots(
            dropPreviewOrder2D,
            compactCheck,
            measuredHeights + (requestedPreview.key to requestedPreview.heightPx),
            layoutWidthPx,
            spacingPx,
            compactPadPx,
            compactGapPx,
        )
    } else null
    val previewSlots2D: Map<K, CardSlot2D> = when {
        dropPreviewSlots2D != null -> dropPreviewSlots2D
        use2DLayout -> compactCardSlots(previewKeys, compactCheck, measuredHeights, layoutWidthPx, spacingPx, compactPadPx, compactGapPx)
        else -> cardSlots(previewKeys, measuredHeights, spacingPx).mapValues { (_, slot) ->
            CardSlot2D(0f, slot.top, layoutWidthPx, slot.height, isCompact = false)
        }
    }
    val previewSlot2D = if (use2DLayout && dropPreview != null && installedPreview == null) {
        dropPreviewSlots2D?.get(dropPreview.key)
            ?: compactCardSlots(
                keys.toMutableList().apply { add(dropPreview.index.coerceIn(0, size), dropPreview.key) },
                compactCheck,
                measuredHeights + (dropPreview.key to dropPreview.heightPx),
                layoutWidthPx,
                spacingPx,
                compactPadPx,
                compactGapPx,
            )[dropPreview.key]
    } else null
    val previewIndex = when {
        installedPreview != null -> keys.indexOf(installedPreview.key)
        dropPreview != null -> dropPreview.index.coerceIn(0, keys.size)
        else -> 0
    }
    val movingIndex = if (!use2DLayout && dropPreview != null) animateFloatAsState(previewIndex.toFloat(), motion.surface(.5f),
        label = "externalCardDropIndex") else null
    val fullPreviewExtent = if (use2DLayout) {
        val baseTotal = compactSlotsTotalHeight(baseSlots2D.values)
        val withDropTotal = dropPreviewSlots2D?.let { compactSlotsTotalHeight(it.values) } ?: baseTotal
        (withDropTotal - baseTotal).coerceAtLeast(0f)
    } else {
        dropPreview?.let {
            val height = if (installedPreview != null) measuredHeights.getValue(it.key) else it.heightPx
            height.toFloat() + if (keys.isEmpty() || installedPreview != null && keys.size == 1) 0f else spacingPx
        } ?: 0f
    }
    val extentTarget = if (ready && (requestedPreview != null || installedPreview != null)) fullPreviewExtent else 0f
    val movingExtent = animateFloatAsState(extentTarget, motion.surface(.5f), label = "externalCardDropExtent", finishedListener = {
        if (it == 0f && requestedPreview == null && installedPreview == null) departingPreview = null
    })
    val previewAlpha2D = animateFloatAsState(
        targetValue = if (use2DLayout && ready && requestedPreview != null && installedPreview == null) 1f else 0f,
        animationSpec = motion.optical(160),
        label = "externalCardDropAlpha2D",
        finishedListener = {
            if (it == 0f && requestedPreview == null && installedPreview == null) departingPreview = null
        },
    )
    // Keep the previous slot long enough to animate a cancel or seed the just-added card's first measurement.
    SideEffect {
        if (requestedPreview != null) departingPreview = requestedPreview
        else if (installedPreview != null && (heights[installedPreview.key] ?: 0) > 0) departingPreview = null
    }
    fun previewExtent() = if (!motion.spatialMotionEnabled) extentTarget
        else movingExtent.value.coerceIn(0f, fullPreviewExtent)
    fun visualIndex() = if (motion.spatialMotionEnabled) (movingIndex?.value ?: previewIndex.toFloat())
        .coerceIn(0f, (keys.size - if (installedPreview == null) 0 else 1).toFloat()) else previewIndex.toFloat()
    val slotList = baseSlots2D.values.map { CardSlot(it.top, it.height) }
    fun visibleGap() = cardColumnVisibleGap(slotList, spacingPx, visualIndex(), previewExtent())

    fun leftOf(session: CardDrag<K>) = session.startLeft + session.pointer.x - session.startPointer.x

    fun topOf(session: CardDrag<K>, clampToSlots: Boolean = !freeDrag): Float {
        val top = session.startTop + session.pointer.y - session.startPointer.y + latestScroll() - session.startScroll
        if (!clampToSlots) return top
        val totalHeight = maxOf(
            compactSlotsTotalHeight(baseSlots2D.values),
            compactSlotsTotalHeight(previewSlots2D.values),
        )
        val maxTop = (totalHeight - (heights[session.key] ?: 0)).coerceAtLeast(0f)
        return top.coerceIn(0f, maxTop)
    }

    fun windowBounds(session: CardDrag<K>): Rect? {
        val layout = columnCoordinates.layout?.takeIf { it.isAttached } ?: return null
        val width = baseSlots2D[session.key]?.width?.takeIf { it > 0f } ?: layout.size.width.toFloat()
        val height = (heights[session.key] ?: 0).toFloat()
        if (width <= 0f || height <= 0f) return null

        // Project the exact frame translation and center-pivot scale from the untransformed
        // column. The scroll origin is read live and never feeds translated card bounds back in.
        val centerX = leftOf(session) + width / 2f
        val centerY = topOf(session) + height / 2f
        val scale = cardLiftScale(session.lift?.value ?: 0f)
        val halfWidth = width * scale / 2f
        val halfHeight = height * scale / 2f
        val a = layout.localToWindow(Offset(centerX - halfWidth, centerY - halfHeight))
        val b = layout.localToWindow(Offset(centerX + halfWidth, centerY - halfHeight))
        val c = layout.localToWindow(Offset(centerX - halfWidth, centerY + halfHeight))
        val d = layout.localToWindow(Offset(centerX + halfWidth, centerY + halfHeight))
        val left = minOf(a.x, b.x, c.x, d.x)
        val top = minOf(a.y, b.y, c.y, d.y)
        val right = maxOf(a.x, b.x, c.x, d.x)
        val bottom = maxOf(a.y, b.y, c.y, d.y)
        return if (left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()) {
            Rect(left, top, right, bottom)
        } else null
    }

    val readWindowBounds by rememberUpdatedState<(CardDrag<K>) -> Rect?>(::windowBounds)
    LaunchedEffect(freeDrag) {
        if (freeDrag) snapshotFlow {
            drag?.takeIf { it.releaseTop == null && it.dropActivated }?.let(readWindowBounds)
        }.collect { latestBounds(it) }
    }

    fun updateTarget(session: CardDrag<K>): CardDrag<K> {
        val target = if (use2DLayout) {
            val cardWidth = baseSlots2D[session.key]?.width ?: layoutWidthPx
            val cardHeight = (heights[session.key] ?: 0).toFloat()
            cardDropIndex2D(
                original = session.original,
                from = session.from,
                currentTarget = session.target,
                draggedCenterX = leftOf(session) + cardWidth * 0.5f,
                draggedCenterY = topOf(session, clampToSlots = true) + cardHeight * 0.5f,
                isCompact = compactCheck,
                heights = heights,
                fullWidthPx = layoutWidthPx,
                spacingPx = spacingPx,
                compactPadPx = compactPadPx,
                compactGapPx = compactGapPx,
            )
        } else {
            cardDropIndex(
                original = session.original,
                from = session.from,
                currentTarget = session.target,
                draggedCenter = topOf(session, clampToSlots = true) + (heights[session.key] ?: 0) / 2f,
                heights = heights,
                spacing = spacingPx,
            )
        }
        return session.copy(target = target)
    }

    fun publishPoint(point: Offset?) {
        latestDragPosition(point?.y ?: Float.NaN)
    }

    fun finish(cancelled: Boolean) {
        val active = drag?.takeIf { it.releaseTop == null } ?: return
        val updated = updateTarget(active)
        val returning = cancelled || latestKeys != updated.original
        val droppedOutside = freeDrag && updated.dropActivated && !returning &&
            windowBounds(updated)?.let { latestDrop(latestItems[updated.from], it) } == true
        drag = updated.copy(
            target = if (returning || droppedOutside) updated.from else updated.target,
            releaseTop = topOf(updated),
            releaseLeft = if (freeDrag || use2DLayout) leftOf(updated) else 0f,
            releaseVelocity = releaseMotion.velocity(SystemClock.uptimeMillis(), returning, motion.spatialMotionEnabled),
            droppedOutside = droppedOutside,
        )
        publishPoint(null)
        if (!returning && !droppedOutside) reorderCommit(updated.original, latestKeys, updated.from, updated.target)?.let {
            latestMove(it.from, it.to)
        }
    }

    // A stationary finger at the screen edge must still advance through slots as the page scrolls.
    val draggingCard = drag?.releaseTop == null && drag != null
    LaunchedEffect(draggingCard) {
        if (!draggingCard) return@LaunchedEffect
        snapshotFlow { latestScroll() }.collect { scroll ->
            drag?.takeIf { it.releaseTop == null }?.let {
                drag = updateTarget(it)
                releaseMotion.sample(topOf(it) - scroll, SystemClock.uptimeMillis())
            }
        }
    }
    LaunchedEffect(keys, reorderEnabled) {
        if (!reorderEnabled) finish(cancelled = true)
        if (drag?.original?.toSet()?.let { it != keys.toSet() } == true) {
            sessionOwner.clear()
            drag = null
            publishPoint(null)
        }
        heights.keys.toList().filterNot { it in keys }.forEach(heights::remove)
    }
    DisposableEffect(Unit) {
        onDispose {
            sessionOwner.clear()
            publishPoint(null)
            if (freeDrag) latestBounds(null)
        }
    }

    val packedDragExtra = if (use2DLayout && drag != null && ready) {
        (compactSlotsTotalHeight(previewSlots2D.values) - compactSlotsTotalHeight(baseSlots2D.values)).coerceAtLeast(0f)
    } else 0f

    CardColumnLayout(
        modifier = modifier
            .onSizeChanged { if (it.width > 0 && layoutWidthPx != it.width.toFloat()) layoutWidthPx = it.width.toFloat() }
            .then(if (freeDrag) Modifier.onGloballyPositioned { columnCoordinates.layout = it } else Modifier),
        spacing = spacing,
        use2DLayout = use2DLayout,
        itemIsCompact = keys.map(compactCheck),
        compactHorizontalPadding = compactHorizontalPadding,
        compactGap = compactGap,
        extraExtent = {
            if (use2DLayout) maxOf(if (installedPreview == null) previewExtent() else 0f, packedDragExtra)
            else if (installedPreview == null) previewExtent() else 0f
        },
        previewHeight = dropPreview?.heightPx?.takeIf { installedPreview == null } ?: 0,
        previewWidth = if (use2DLayout) previewSlot2D?.width?.roundToInt() ?: 0 else 0,
        previewLeft = { if (use2DLayout) previewSlot2D?.left ?: 0f else 0f },
        previewTop = { if (use2DLayout) previewSlot2D?.top ?: 0f else visibleGap().top },
        previewClipHeight = { if (use2DLayout) previewSlot2D?.height ?: 0f else visibleGap().height },
        previewAlpha = {
            if (use2DLayout) {
                if (motion.spatialMotionEnabled) previewAlpha2D.value else if (requestedPreview != null && installedPreview == null) 1f else 0f
            } else {
                val gap = visibleGap()
                // At the halfway point both gaps are small. Fade the single outline across the handoff.
                if (fullPreviewExtent > 0f) (previewExtent() / fullPreviewExtent) *
                    ((gap.share - .5f) * 2f).coerceIn(0f, 1f) else 0f
            }
        },
        preview = { dropPreview?.let { externalDropPreviewContent(it.key) } },
    ) {
        items.forEachIndexed { index, item ->
            val id = itemKey(item)
            key(id) {
                val session = drag?.takeIf { it.key == id }
                val baseSlot = baseSlots2D.getValue(id)
                val targetSlot = previewSlots2D[id] ?: baseSlot
                val previewOffset: (() -> Float)? = if (!use2DLayout && dropPreview != null && dropPreview.key != id && drag == null && ready) {
                    val afterInserted = installedPreview != null && index > previewIndex
                    val originalIndex = if (afterInserted) index - 1 else index
                    val installedOffset = if (afterInserted) fullPreviewExtent else 0f
                    val previewDisplacement = { cardColumnDropOffset(originalIndex, visualIndex(), previewExtent()) - installedOffset }
                    previewDisplacement
                } else null
                val position = remember(ready) { Animatable(baseSlot.top) }
                val releaseStarted = remember(session?.epoch, session?.releaseTop) { mutableStateOf(false) }
                val horizontal = if (freeDrag || use2DLayout) remember(ready) { Animatable(baseSlot.left) } else null
                val releaseLeft = session?.releaseLeft?.takeIf { session.releaseTop != null }
                val horizontalStarted = remember(session?.epoch, releaseLeft) { mutableStateOf(false) }
                val activeLift = session != null && session.releaseTop == null
                val lift = animateFloatAsState(
                    if (activeLift && motion.spatialMotionEnabled) 1f else 0f,
                    motion.control(pressed = activeLift, visibilityThreshold = 0.001f), label = "cardPickup",
                )
                var handleCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                val startDrag by rememberUpdatedState<(Offset, Boolean) -> Boolean>({ point, catching ->
                    val previous = drag
                    val caughtIndex = previous?.takeIf { it.key == id && it.releaseTop != null && !it.droppedOutside }?.let {
                        reorderCatchIndex(movedCard(it.original, it.from, it.target), latestKeys, id)
                    }
                    val top = session?.releaseTop?.takeIf { !releaseStarted.value } ?: position.value
                    val maxTop = compactSlotsTotalHeight(baseSlots2D.values) - (heights[id] ?: 0)
                    val canStart = reorderEnabled && ready && (freeDrag || keys.size > 1) && point.x.isFinite() &&
                        point.y.isFinite() && top.isFinite() && (freeDrag || top in 0f..maxTop.coerceAtLeast(0f)) &&
                        (if (catching) caughtIndex != null else previous == null)
                    if (canStart) {
                        val from = caughtIndex ?: index
                        val left = if (!horizontalStarted.value && releaseLeft != null) releaseLeft else horizontal?.value ?: baseSlot.left
                        val currentScroll = latestScroll()
                        drag = CardDrag(sessionOwner.begin(), id, latestKeys, from, from, top, left, point, point, currentScroll,
                            lift.takeIf { freeDrag })
                        releaseMotion.begin(top - currentScroll, (heights[id] ?: 0).toFloat(), SystemClock.uptimeMillis())
                        if (!catching) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            latestStart?.invoke()
                        }
                        publishPoint(point)
                    }
                    canStart
                })
                val moveDrag by rememberUpdatedState<(Offset, Float) -> Unit>({ point, touchSlop ->
                    drag?.takeIf { it.key == id && it.releaseTop == null }?.let {
                        val dropActivated = it.dropActivated || freeDrag &&
                            (point - it.startPointer).getDistance() >= touchSlop
                        val updated = updateTarget(it.copy(pointer = point, dropActivated = dropActivated))
                        drag = updated
                        releaseMotion.sample(topOf(updated) - latestScroll(), SystemClock.uptimeMillis())
                        publishPoint(point)
                    }
                })
                val endDrag by rememberUpdatedState<(Boolean) -> Unit>({ finish(it) })
                val hasSession by rememberUpdatedState(drag != null)
                // Translate pointer positions into window coordinates before calculating deltas:
                // moving/scaling the card must not feed its own transform back into the gesture.
                val handle = if (!reorderEnabled) Modifier else Modifier.onGloballyPositioned { handleCoordinates = it }
                    .then(if (freeDrag) Modifier.semantics {
                        onLongClick(label = "编辑主页卡片") {
                            latestStart?.invoke() != null
                        }
                    } else Modifier)
                    .pointerInput(id, dragHandleOnDown, freeDrag) {
                        fun windowPoint(local: Offset): Offset? = handleCoordinates
                            ?.takeIf { it.isAttached }?.localToWindow(local)
                            ?.takeIf { it.x.isFinite() && it.y.isFinite() }
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val caught = latestCanCatch && windowPoint(down.position)?.let { startDrag(it, true) } == true
                            if (hasSession && !caught) {
                                down.consume()
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    event.changes.forEach { it.consume() }
                                } while (event.changes.any { it.pressed })
                                return@awaitEachGesture
                            }
                            val pointer = if (caught) {
                                down.consume()
                                down.id
                            } else if (dragHandleOnDown) {
                                val started = windowPoint(down.position)?.let { startDrag(it, false) } == true
                                if (!started) return@awaitEachGesture
                                down.consume()
                                down.id
                            } else {
                                val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                                if (freeDrag && (pressed.id != down.id || currentEvent.changes.count { it.pressed } > 1))
                                    return@awaitEachGesture
                                val started = windowPoint(pressed.position)?.let { startDrag(it, false) } == true
                                if (!started) return@awaitEachGesture
                                pressed.id
                            }
                            try {
                                var completed = false
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == pointer } ?: break
                                    if (event.changes.count { it.pressed } > 1) break
                                    if (!change.pressed) {
                                        completed = consumeReorderRelease(change)
                                        if (freeDrag && completed && change.position != change.previousPosition)
                                            windowPoint(change.position)?.let { moveDrag(it, viewConfiguration.touchSlop) }
                                        break
                                    }
                                    if (change.position != change.previousPosition)
                                        windowPoint(change.position)?.let { moveDrag(it, viewConfiguration.touchSlop) }
                                    event.changes.forEach { it.consume() }
                                }
                                currentEvent.changes.forEach { it.consume() }
                                endDrag(!completed)
                            } catch (cancelled: CancellationException) {
                                endDrag(true)
                                throw cancelled
                            }
                        }
                    }
                ReorderableCardFrame(
                    epoch = session?.epoch,
                    position = position,
                    releaseStarted = releaseStarted,
                    horizontal = horizontal,
                    horizontalStarted = horizontalStarted,
                    baseTop = baseSlot.top,
                    targetTop = targetSlot.top,
                    baseLeft = baseSlot.left,
                    targetLeft = targetSlot.left,
                    ready = ready,
                    draggingTop = session?.takeIf { it.releaseTop == null }?.let { topOf(it) },
                    draggingLeft = session?.takeIf { (freeDrag || use2DLayout) && it.releaseTop == null }?.let(::leftOf),
                    releaseTop = session?.releaseTop,
                    releaseLeft = releaseLeft,
                    releaseVelocity = session?.releaseVelocity ?: 0f,
                    lift = lift,
                    droppedOutside = session?.droppedOutside == true,
                    liftShadow = liftShadow,
                    previewOffset = previewOffset,
                    installedPreview = installedPreview != null,
                    editRotation = if (editClock == null) null else {
                        { cardEditAngle(editClock.longValue, id.hashCode(), motion.manualDurationScale) }
                    },
                    shape = shape,
                    onSettled = { completedEpoch ->
                        // Keep the preview if disk-backed order hasn't arrived yet; no snap back.
                        if (session != null && session.epoch === completedEpoch &&
                            (keys == previewKeys || keys != session.original) &&
                            sessionOwner.finish(session.epoch)) drag = null
                    },
                    modifier = Modifier.fillMaxWidth()
                        .onSizeChanged { heights[id] = it.height }
                        .then(if (dragWholeCard) handle else Modifier),
                ) {
                    content(item, index, if (dragWholeCard) Modifier else handle, session != null)
                }
            }
        }
    }
}

@Composable
private fun CardColumnLayout(
    modifier: Modifier,
    spacing: Dp,
    use2DLayout: Boolean,
    itemIsCompact: List<Boolean>,
    compactHorizontalPadding: Dp,
    compactGap: Dp,
    extraExtent: () -> Float,
    previewHeight: Int,
    previewWidth: Int,
    previewLeft: () -> Float,
    previewTop: () -> Float,
    previewClipHeight: () -> Float,
    previewAlpha: () -> Float,
    preview: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    if (!use2DLayout) {
        Layout(content = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing)) { content() }
            if (previewHeight > 0) Box(Modifier.graphicsLayer { alpha = previewAlpha() }.drawWithContent {
                clipRect(bottom = previewClipHeight().coerceIn(0f, size.height)) { this@drawWithContent.drawContent() }
            }) { preview() }
        }, modifier = modifier) { measurables, constraints ->
            // Keep the cards' native column slots and reserve the extra measured extent only once.
            val cardConstraints = if (previewHeight > 0 && constraints.hasBoundedWidth) constraints.copy(minWidth = constraints.maxWidth)
                else constraints
            val cards = measurables[0].measure(cardConstraints)
            val placeholder = measurables.getOrNull(1)?.measure(Constraints.fixed(cards.width, previewHeight))
            val height = constraints.constrainHeight(cards.height + extraExtent().roundToInt())
            layout(cards.width, height) {
                placeholder?.place(0, previewTop().roundToInt(), zIndex = -1f)
                cards.place(0, 0)
            }
        }
        return
    }

    Layout(
        content = {
            content()
            if (previewHeight > 0 && previewWidth > 0) {
                Box(Modifier.graphicsLayer { alpha = previewAlpha() }) { preview() }
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val fullWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
        val spacingPx = spacing.roundToPx()
        val padPx = compactHorizontalPadding.roundToPx()
        val gapPx = compactGap.roundToPx()
        val halfWidth = ((fullWidth - padPx * 2 - gapPx) / 2).coerceAtLeast(1)
        val hasPreview = previewHeight > 0 && previewWidth > 0 && measurables.size > itemIsCompact.size
        val itemCount = itemIsCompact.size.coerceAtMost(measurables.size)
        val placeables = ArrayList<androidx.compose.ui.layout.Placeable>(itemCount)
        val itemHeights = HashMap<Int, Int>(itemCount)
        for (i in 0 until itemCount) {
            val w = if (itemIsCompact[i]) halfWidth else fullWidth
            val p = measurables[i].measure(Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = Constraints.Infinity))
            placeables.add(p)
            itemHeights[i] = p.height
        }
        val slots = compactCardSlots(
            keys = (0 until itemCount).toList(),
            isCompact = { itemIsCompact[it] },
            heights = itemHeights,
            fullWidthPx = fullWidth.toFloat(),
            spacingPx = spacingPx.toFloat(),
            compactPadPx = padPx.toFloat(),
            compactGapPx = gapPx.toFloat(),
        )
        val placeholder = if (hasPreview) {
            measurables[itemCount].measure(Constraints.fixed(previewWidth.coerceAtLeast(1), previewHeight.coerceAtLeast(1)))
        } else null
        val baseHeight = compactSlotsTotalHeight(slots.values).roundToInt()
        val height = constraints.constrainHeight(baseHeight + extraExtent().roundToInt())
        layout(fullWidth, height) {
            placeholder?.place(previewLeft().roundToInt(), previewTop().roundToInt(), zIndex = -1f)
            for (i in 0 until itemCount) {
                val slot = slots[i] ?: continue
                placeables[i].place(slot.left.roundToInt(), slot.top.roundToInt())
            }
        }
    }
}

@Composable
private fun ReorderableCardFrame(
    epoch: Any?,
    position: Animatable<Float, AnimationVector1D>,
    releaseStarted: MutableState<Boolean>,
    horizontal: Animatable<Float, AnimationVector1D>?,
    horizontalStarted: MutableState<Boolean>,
    baseTop: Float,
    targetTop: Float,
    baseLeft: Float,
    targetLeft: Float,
    ready: Boolean,
    draggingTop: Float?,
    draggingLeft: Float?,
    releaseTop: Float?,
    releaseLeft: Float?,
    releaseVelocity: Float,
    lift: State<Float>,
    droppedOutside: Boolean,
    liftShadow: Boolean,
    previewOffset: (() -> Float)?,
    installedPreview: Boolean,
    editRotation: (() -> Float)?,
    shape: Shape,
    onSettled: (Any?) -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val clearGlass = LocalCoverAmbient.current != null
    val motion = LocalSongMotion.current
    val latestSettled = rememberUpdatedState(onSettled)
    LaunchedEffect(epoch, targetTop, draggingTop != null, releaseTop, ready, motion, installedPreview) {
        if (!ready) return@LaunchedEffect
        if (draggingTop != null) {
            position.stop()
        } else if (installedPreview && previewOffset != null) {
            position.snapTo(targetTop)
        } else {
            val freshRelease = releaseTop != null && !releaseStarted.value
            if (freshRelease) {
                position.snapTo(releaseTop!!)
                releaseStarted.value = true
            }
            settleReorderPosition(position, targetTop, motion, initialVelocity = if (freshRelease)
                    reorderAnimationVelocity(releaseVelocity, motion.systemDurationScale, true)
                else position.velocity, completedEpoch = null, latestSettled = latestSettled)
            if (releaseTop != null && (horizontal == null ||
                    (!horizontal.isRunning && kotlin.math.abs(horizontal.value - targetLeft) < 0.5f))
            ) {
                latestSettled.value(epoch)
            }
        }
    }
    if (horizontal != null) {
        LaunchedEffect(epoch, targetLeft, draggingLeft != null, releaseLeft, ready, motion) {
            if (!ready) return@LaunchedEffect
            if (draggingLeft != null) {
                horizontal.stop()
            } else {
                if (releaseLeft != null && !horizontalStarted.value) {
                    horizontal.snapTo(releaseLeft)
                    horizontalStarted.value = true
                }
                if (motion.spatialMotionEnabled) horizontal.animateTo(targetLeft, motion.surface(.5f))
                else horizontal.snapTo(targetLeft)
                if (releaseTop != null && !position.isRunning && kotlin.math.abs(position.value - targetTop) < 0.5f) {
                    latestSettled.value(epoch)
                }
            }
        }
    }
    // Repository acknowledgement may follow the completed settling animation.
    LaunchedEffect(baseTop, baseLeft, epoch) {
        if (releaseTop != null && releaseStarted.value && !position.isRunning && position.value == targetTop &&
            (horizontal == null || (!horizontal.isRunning && horizontal.value == targetLeft))
        ) {
            latestSettled.value(epoch)
        }
    }
    Box(
        modifier.zIndex(if (draggingTop != null || releaseTop != null) 2f else 0f)
            .graphicsLayer {
                translationY = if (!ready) 0f else if (previewOffset != null && installedPreview) previewOffset()
                    else (draggingTop ?: if (releaseTop != null && !releaseStarted.value) releaseTop else position.value) -
                        baseTop + (previewOffset?.invoke() ?: 0f)
                translationX = if (!ready) 0f else (draggingLeft
                    ?: if (releaseLeft != null && !horizontalStarted.value) releaseLeft
                    else horizontal?.value ?: baseLeft) - baseLeft
                if (droppedOutside) alpha = 0f else alpha = 1f
                scaleX = cardLiftScale(lift.value)
                scaleY = scaleX
                rotationZ = if (draggingTop == null && releaseTop == null) editRotation?.invoke() ?: 0f else 0f
                shadowElevation = if (liftShadow && !clearGlass) 6f * density * lift.value else 0f
                this.shape = shape
                clip = false
            }.then(if (liftShadow && clearGlass) Modifier.glassOutlineShadow(shape) { lift.value } else Modifier),
    ) { content() }
}
