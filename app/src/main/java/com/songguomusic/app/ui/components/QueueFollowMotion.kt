package com.songguomusic.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.LocalSongMotion
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.sign

/** Keep the preceding song at the top, including when the destination is near the end. */
internal fun queueFollowAnchor(index: Int, count: Int): Int =
    if (index in 1 until count) index - 1 else 0

internal data class QueueFollowStep(val distance: Float, val distant: Boolean, val durationMs: Int)

internal fun queueFollowStep(target: Int, first: Int, offset: Int, row: Int, viewport: Int): QueueFollowStep {
    val distance = (target - first) * row.toFloat() - offset
    val rows = abs(distance) / row.coerceAtLeast(1)
    return QueueFollowStep(distance, abs(distance) > maxOf(2f * row, viewport * 1.45f),
        285 + (rows * 28f).toInt().coerceIn(0, 155))
}

internal class QueueFollowMotion(initialKey: String?, initialAnchor: Int) {
    var previousKey = initialKey
    var reservedAnchor by mutableIntStateOf(initialAnchor)
    var touching by mutableStateOf(false)
    var touchedSinceFollow = false
    val passage = Animatable(0f)

    // Observe the pointer without consuming it. Long-press reorder owns the finger
    // even before LazyColumn starts scrolling near an edge.
    fun viewportModifier() = Modifier.pointerInput(this) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            touching = true
            touchedSinceFollow = true
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            } finally {
                touching = false
            }
        }
    }.clipReorderViewport(QueuePlayerDragHorizontalOutset).graphicsLayer {
        val phase = passage.value
        alpha = 1f - abs(phase)
        translationY = 22.dp.toPx() * phase
    }
}

@Composable
internal fun rememberQueueFollowMotion(
    list: LazyListState, currentKey: String?, anchor: Int,
): QueueFollowMotion {
    val follow = remember(list) { QueueFollowMotion(currentKey, anchor) }
    val motion = LocalSongMotion.current
    // Occurrence keys distinguish repeated songs. Editing other rows, refreshing
    // metadata and pausing do not move a manually browsed viewport.
    LaunchedEffect(currentKey, follow.touching) {
        val previous = follow.previousKey
        follow.previousKey = currentKey
        val passage = follow.passage
        if (currentKey == null || follow.touching || follow.touchedSinceFollow && list.isScrollInProgress) {
            if (passage.value != 0f) passage.snapTo(0f)
            return@LaunchedEffect
        }
        if (previous == currentKey) return@LaunchedEffect
        follow.touchedSinceFollow = false
        // Keep the old footer until the viewport has moved off it. Shrinking it at
        // the start of a reverse skip would clamp the list to its endpoint instantly.
        follow.reservedAnchor = maxOf(follow.reservedAnchor, anchor)
        try {
            val info = snapshotFlow { list.layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
            val step = queueFollowStep(anchor, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset,
                info.visibleItemsInfo.first().size, info.viewportSize.height)
            when {
                previous == null || !motion.spatialMotionEnabled -> {
                    passage.snapTo(0f)
                    list.scrollToItem(anchor)
                }
                step.distant -> {
                    // A shuffle can cross thousands of items. Exchange the real list
                    // while transparent instead of composing every intermediate row.
                    val direction = step.distance.sign
                    val exit = if (passage.value == 0f) -direction else passage.value.sign
                    passage.animateTo(exit, motion.optical(120))
                    list.scrollToItem(anchor)
                    passage.snapTo(direction)
                    passage.animateTo(0f, motion.optical(235))
                }
                else -> {
                    if (passage.value != 0f) passage.animateTo(0f, motion.optical(145))
                    if (step.distance != 0f) list.animateScrollBy(step.distance, motion.optical(step.durationMs))
                }
            }
        } finally {
            follow.reservedAnchor = anchor
        }
    }
    return follow
}
