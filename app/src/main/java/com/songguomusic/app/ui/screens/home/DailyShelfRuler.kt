package com.songguomusic.app.ui.screens.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/** Bottom-aligned ticks rise around a continuous position, beneath a luminous pin. */
@Composable
internal fun DailyShelfRuler(
    position: Float,
    count: Int,
    title: String,
    modifier: Modifier = Modifier,
    disc: Boolean = false,
    onBegin: () -> Unit,
    onDrag: (Float) -> Unit,
    onFinish: (Int?, Float) -> Unit,
    onSelect: (Int) -> Unit,
) {
    val currentBegin by rememberUpdatedState(onBegin)
    val currentDrag by rememberUpdatedState(onDrag)
    val currentFinish by rememberUpdatedState(onFinish)
    val currentSelect by rememberUpdatedState(onSelect)
    val currentPosition by rememberUpdatedState(position)
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxWidth()
        .padding(horizontal = if (disc) RecommendationHorizontalPadding - 8.dp else 4.dp).height(56.dp)
        .testTag("daily_shelf_ruler")
        .semantics {
            contentDescription = "推荐唱片位置"
            stateDescription = "${position.roundToInt() + 1} / $count，$title"
            progressBarRangeInfo = ProgressBarRangeInfo(position, 0f..(count - 1).coerceAtLeast(0).toFloat(),
                (count - 2).coerceAtLeast(0))
            if (count > 1) setProgress {
                currentSelect(clampDailyCoverShelfPosition(it, count).roundToInt())
                true
            } else disabled()
        }
        .onKeyEvent { event ->
            if (count <= 1 || event.type != KeyEventType.KeyDown) false
            else when (event.key) {
                Key.DirectionLeft -> { currentSelect(currentPosition.roundToInt() - 1); true }
                Key.DirectionRight -> { currentSelect(currentPosition.roundToInt() + 1); true }
                Key.MoveHome -> { currentSelect(0); true }
                Key.MoveEnd -> { currentSelect(count - 1); true }
                else -> false
            }
        }.focusable(count > 1)
        .pointerInput(count) {
            if (count <= 1) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                val inset = minOf(8.dp.toPx(), ((size.width - 1f) * .5f).coerceAtLeast(0f))
                val width = (size.width - inset * 2f).coerceAtLeast(1f)
                val localDownX = down.position.x - inset
                val initialPosition = clampDailyCoverShelfPosition(currentPosition, count)
                val center = inset + initialPosition / (count - 1) * width
                val nearGrip = abs(down.position.x - center) <= 24.dp.toPx()
                val grabOffset = dailyRulerGrabOffset(localDownX, initialPosition,
                    width, count, 24.dp.toPx())
                val slop = if (nearGrip) minOf(viewConfiguration.touchSlop, 2.dp.toPx())
                    else viewConfiguration.touchSlop
                val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                var horizontalOwner = false
                var tappedIndex: Int? = null
                var releaseVelocity = 0f
                var lastDraggedPosition = initialPosition
                var feedbackIndex = initialPosition.roundToInt()
                var lastTickAt = down.uptimeMillis - 55L
                fun tick(at: Long) {
                    if (at - lastTickAt >= 55L) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        lastTickAt = at
                    }
                }
                try {
                    currentBegin()
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        tracker.addPosition(change.uptimeMillis, change.position)
                        if (change.isConsumed) break
                        val dx = abs(change.position.x - down.position.x)
                        val dy = abs(change.position.y - down.position.y)
                        if (!horizontalOwner) {
                            if (dy >= viewConfiguration.touchSlop && dy >= dx) break
                            if (dx >= slop && dx > dy) {
                                horizontalOwner = true
                                tick(change.uptimeMillis)
                            }
                        }
                        if (horizontalOwner) {
                            val value = dailyRulerPositionAt(change.position.x - inset, width, count, grabOffset)
                            lastDraggedPosition = value
                            currentDrag(value)
                            val nextFeedback = dailyRulerHapticIndex(value, feedbackIndex, count)
                            if (nextFeedback != feedbackIndex) {
                                feedbackIndex = nextFeedback
                                tick(change.uptimeMillis)
                            }
                            change.consume()
                        } else if (!change.pressed) {
                            tappedIndex = dailyRulerPositionAt(change.position.x - inset, width, count).roundToInt()
                            if (tappedIndex != initialPosition.roundToInt()) tick(change.uptimeMillis)
                            change.consume()
                        }
                        if (!change.pressed) {
                            if (horizontalOwner) {
                                releaseVelocity = tracker.calculateVelocity().x / width * (count - 1)
                                if (lastDraggedPosition.roundToInt() != feedbackIndex) tick(change.uptimeMillis)
                            }
                            break
                        }
                    }
                } finally {
                    currentFinish(tappedIndex, releaseVelocity)
                }
            }
        }) {
        val insetPx = with(density) {
            minOf(8.dp.toPx(), ((maxWidth.toPx() - 1f) * .5f).coerceAtLeast(0f))
        }
        val trackWidthPx = (with(density) { maxWidth.toPx() } - insetPx * 2f).coerceAtLeast(1f)
        val ticks = remember(count, trackWidthPx, density.density) {
            dailyShelfRulerTickPositions(count, trackWidthPx / density.density)
        }
        val fraction = clampDailyCoverShelfPosition(position, count) / (count - 1).coerceAtLeast(1)
        val indicatorX = insetPx + if (count == 1) trackWidthPx * .5f else fraction * trackWidthPx
        Canvas(Modifier.fillMaxSize()) {
            val baseline = size.height - 6.dp.toPx()
            val peakWidth = if (disc) 20.dp.toPx() else maxOf(12.dp.toPx(), trackWidthPx / (count - 1).coerceAtLeast(1) * 1.85f)
            ticks.forEachIndexed { index, offset ->
                val x = insetPx + offset * density.density
                val distance = (x - indicatorX) / peakWidth
                val strength = if (disc) exp(-.5f * distance * distance) else exp(-kotlin.math.abs(distance))
                val major = disc && index % 5 == 0
                val height = ((if (major) 10.5f else 7f) + (if (disc) 17f else 26f) * strength).dp.toPx()
                val alpha = if (disc) (if (major) .78f else .62f) + .22f * strength else .43f + .51f * strength
                drawLine(Color.White.copy(alpha = alpha.coerceAtMost(1f)),
                    Offset(x, baseline - height), Offset(x, baseline),
                    1.dp.toPx(), cap = StrokeCap.Round)
            }
        }
        androidx.compose.foundation.layout.Box(Modifier.offset {
            IntOffset((indicatorX - with(density) { 8.dp.toPx() }).roundToInt(), 0)
        }.size(16.dp, 56.dp).testTag("daily_ruler_thumb").drawWithCache {
            val baseline = size.height - 6.dp.toPx()
            val centerX = size.width * .5f
            val tip = Offset(centerX, baseline - (if (disc) 32.dp else 35.dp).toPx())
            val accent = if (disc) Color.White else Color(0xFFFFE5AC)
            val foot = Offset(centerX, baseline)
            val haloRadius = 8.dp.toPx()
            val haloBrush = Brush.radialGradient(
                listOf(accent.copy(alpha = .40f), accent.copy(alpha = .10f), Color.Transparent),
                center = tip,
                radius = haloRadius,
            )
            val glowStroke = 5.dp.toPx()
            val midStroke = 2.5.dp.toPx()
            val coreStroke = 1.2.dp.toPx()
            val tipRadius = 1.8.dp.toPx()
            onDrawBehind {
                drawCircle(haloBrush, radius = haloRadius, center = tip)
                drawLine(accent.copy(alpha = .08f), tip, foot, glowStroke, cap = StrokeCap.Round)
                drawLine(accent.copy(alpha = .18f), tip, foot, midStroke, cap = StrokeCap.Round)
                drawLine(accent.copy(alpha = .98f), tip, foot, coreStroke, cap = StrokeCap.Round)
                drawCircle(if (disc) Color.White else Color(0xFFFFF3D6), radius = tipRadius, center = tip)
            }
        })
    }
}
