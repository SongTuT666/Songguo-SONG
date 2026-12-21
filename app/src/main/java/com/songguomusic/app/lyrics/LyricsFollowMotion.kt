package com.songguomusic.app.lyrics

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DurationBasedAnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateTo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import com.songguomusic.app.ui.motion.SongMotionDurations
import com.songguomusic.app.ui.motion.SongMotionScheme
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val LYRICS_ANCHOR_FRACTION = .32f
private const val LAST_STAGGERED_ROW = 4
private const val CARRY_RELEASE_MS = 76L

/** LazyList reports row offsets relative to its leading padding. Use the actual viewport origin. */
internal fun lyricViewportAnchor(startOffset: Int, endOffset: Int): Int =
    startOffset + ((endOffset - startOffset) * LYRICS_ANCHOR_FRACTION).roundToInt()

/** The list and type geometry share a response. Color transitions use a shorter clock. */
internal fun lyricFollowSpec(motion: SongMotionScheme): DurationBasedAnimationSpec<Float> =
    motion.response(SongMotionDurations.PANEL_OPEN)

internal fun lyricFocusSpring(motion: SongMotionScheme): FiniteAnimationSpec<Float> =
    motion.spatialSpring(dampingRatio = .84f, stiffness = 260f, visibilityThreshold = .002f)

internal data class LyricResponse(val stiffness: Float, val damping: Float, val wave: Float)

internal fun lyricResponse(intervalMs: Long, distanceFraction: Float): LyricResponse {
    val rapid = ((1_420f - intervalMs) / 1_140f).coerceIn(0f, 1f)
    val far = ((abs(distanceFraction) - .2f) / .55f).coerceIn(0f, 1f)
    return LyricResponse(
        175f + 620f * rapid * rapid + 120f * far,
        .85f + .08f * rapid + .03f * far,
        (1f - .80f * rapid) * (1f - .42f * far),
    )
}

internal fun lyricRowDelayMillis(relativeIndex: Int): Long =
    if (relativeIndex < 0) 0L else 36L + 42L * relativeIndex.coerceAtMost(LAST_STAGGERED_ROW)

internal fun staggerLyricFollow(previous: Int?, next: Int, distance: Float?, isPlaying: Boolean): Boolean =
    isPlaying && previous != null && next > previous && distance != null && distance > 1f

/** Retain the actual scroll positions a delayed row still has to pass through (zero per-frame allocations). */
internal class LyricScrollTrail(private val delayNanos: Long) {
    private var times = LongArray(32)
    private var positions = FloatArray(32)
    private var head = 0
    private var size = 0

    fun record(time: Long, position: Float) {
        if (size == times.size) {
            val nextCap = times.size * 2
            val newTimes = LongArray(nextCap)
            val newPositions = FloatArray(nextCap)
            for (i in 0 until size) {
                val idx = (head + i) % times.size
                newTimes[i] = times[idx]
                newPositions[i] = positions[idx]
            }
            times = newTimes
            positions = newPositions
            head = 0
        }
        val tail = (head + size) % times.size
        times[tail] = time
        positions[tail] = position
        size++
        while (size > 2 && times[(head + 1) % times.size] <= time - delayNanos) {
            head = (head + 1) % times.size
            size--
        }
    }

    fun positionAt(time: Long): Float {
        if (size == 0) return 0f
        var prevTime = times[head]
        var prevPos = positions[head]
        for (i in 1 until size) {
            val idx = (head + i) % times.size
            val curTime = times[idx]
            val curPos = positions[idx]
            if (curTime >= time) {
                val span = curTime - prevTime
                if (span <= 0L) return prevPos
                val progress = (time - prevTime).toFloat() / span
                return prevPos + (curPos - prevPos) * progress
            }
            prevTime = curTime
            prevPos = curPos
        }
        return prevPos
    }
}

/** Animate only a bounded distance when the target has already been measured. */
internal fun lyricFollowDistance(itemOffset: Int?, anchorOffset: Int, viewportHeight: Int): Float? {
    if (itemOffset == null || viewportHeight <= 0) return null
    val distance = itemOffset.toLong() + anchorOffset
    return distance.toFloat().takeIf { abs(it) <= viewportHeight * .85f }
}

internal fun lyricLineAlpha(relativeIndex: Int): Float = when {
    relativeIndex == 0 -> 1f
    relativeIndex == 1 -> .40f
    relativeIndex == 2 -> .35f
    relativeIndex > 2 -> .30f
    relativeIndex == -1 -> .30f
    relativeIndex == -2 -> .24f
    else -> .20f
}

/** The list translates by -consumed. Keep the same visual position on the first
 * frame, then close the extra spacing at both ends without moving the contact. */
internal fun lyricGrabOffset(wave: Float, consumed: Float, progress: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    return (wave + consumed) * (1f - t * t * (3f - 2f * t))
}

internal fun lyricContactDistance(y: Float, top: Float, height: Int): Float =
    maxOf(0f, top - y, y - (top + height))

/** The row layers read offsets without recomposing lyrics or allocating arrays on every scroll frame. */
internal class LyricsFollowMotion {
    private var velocity = 0f
    private var lastTarget: Int? = null
    private var activeFirstIndex = 0
    private var activeOffsetCount = 0
    private var activeOffsets = FloatArray(0)
    private var offsetsVersion by mutableIntStateOf(0)

    private var downY = Float.NaN
    private var correction by mutableFloatStateOf(0f)
    private var release by mutableFloatStateOf(0f)

    private fun rawOffsetFor(index: Int): Float {
        val count = activeOffsetCount
        if (count == 0 || index < activeFirstIndex) return 0f
        return activeOffsets[(index - activeFirstIndex).coerceAtMost(count - 1)]
    }

    fun rowOffsetPx(index: Int): Float {
        // Subscribe graphicsLayer to wave frame updates without per-frame object allocation.
        if (offsetsVersion < 0 || activeOffsetCount == 0) return 0f
        return lyricGrabOffset(rawOffsetFor(index), correction, release)
    }

    fun contact(y: Float) { downY = y }

    /** Called once inside the first nested user scroll. Move the existing displacement
     * of the touched row into the real list offset. This is a coordinate change with
     * zero net movement, not a second gesture. Never consume or redispatch finger travel. */
    fun takeOver(state: LazyListState) {
        lastTarget = null
        velocity = 0f
        val touchY = downY
        downY = Float.NaN
        if (activeOffsetCount == 0 || !touchY.isFinite() || !state.isScrollInProgress) return
        val info = state.layoutInfo
        val y = touchY + info.viewportStartOffset
        val touched = info.visibleItemsInfo.minByOrNull { item ->
            lyricContactDistance(y, item.offset + rawOffsetFor(item.index), item.size)
        } ?: return
        val offset = rawOffsetFor(touched.index)
        // Use the actual amount at either end of the list. A suspend scroll here
        // would cancel the drag whose nested callback is currently running.
        if (abs(offset) >= .5f) correction = state.dispatchRawDelta(-offset)
    }

    suspend fun closeWave(motion: SongMotionScheme) {
        if (activeOffsetCount == 0) return
        if (motion.spatialMotionEnabled) {
            val length = (235_000_000.0 * motion.manualDurationScale).coerceAtLeast(1.0)
            val first = withFrameNanos { it }
            while (release < 1f) {
                withFrameNanos { now -> release = ((now - first) / length).toFloat().coerceIn(0f, 1f) }
            }
        }
        settle()
    }

    fun reset() {
        lastTarget = null
        downY = Float.NaN
        settle()
    }

    private fun settle() {
        velocity = 0f
        if (activeOffsetCount != 0) {
            activeOffsetCount = 0
            offsetsVersion++
        }
        correction = 0f
        release = 0f
    }

    suspend fun follow(
        state: LazyListState,
        index: Int,
        anchorOffset: Int,
        motion: SongMotionScheme,
        isPlaying: Boolean,
        intervalMs: Long = 2_000L,
    ) {
        val info = state.layoutInfo
        val distance = lyricFollowDistance(info.visibleItemsInfo.firstOrNull { it.index == index }?.offset,
            anchorOffset, info.viewportSize.height)
        val stagger = staggerLyricFollow(lastTarget, index, distance, isPlaying) && motion.spatialMotionEnabled
        lastTarget = index
        if (!stagger) settle()
        if (!motion.spatialMotionEnabled) {
            state.scrollToItem(index, anchorOffset)
            return
        }
        if (distance == null) {
            // Smoothly scroll rows that are visible (e.g. near the bottom edge under large fonts)
            // or just past the viewport. Only far-away seeks jump directly without sweeping.
            if (info.visibleItemsInfo.any { abs(it.index - index) <= 2 }) {
                state.animateScrollToItem(index, anchorOffset)
            } else {
                state.scrollToItem(index, anchorOffset)
            }
            return
        }

        val response = lyricResponse(intervalMs, distance / info.viewportSize.height)
        val durationScale = motion.manualDurationScale * response.wave
        fun delayNanos(millis: Long) = (millis * durationScale.toDouble() * 1_000_000.0).toLong()
        val finalDelay = delayNanos(lyricRowDelayMillis(LAST_STAGGERED_ROW))
        val trail = if (stagger) LyricScrollTrail(finalDelay) else null
        val inheritedFirst = activeFirstIndex
        val inheritedCount = activeOffsetCount
        val inherited = if (inheritedCount > 0) activeOffsets.copyOf(inheritedCount) else FloatArray(0)
        fun inheritedOffsetFor(rowIndex: Int): Float =
            if (inheritedCount == 0 || rowIndex < inheritedFirst) 0f
            else inherited[(rowIndex - inheritedFirst).coerceAtMost(inheritedCount - 1)]
        val firstRow = minOf(index, info.visibleItemsInfo.firstOrNull()?.index ?: index)
        val slotCount = index + LAST_STAGGERED_ROW - firstRow + 1
        val delays = LongArray(slotCount) { slot ->
            delayNanos(lyricRowDelayMillis(firstRow + slot - index))
        }
        if (activeOffsets.size < slotCount) activeOffsets = FloatArray(slotCount)
        val releaseNanos = delayNanos(CARRY_RELEASE_MS).coerceAtLeast(32_000_000L)
        var firstFrame: Long? = null
        var lastFrame = 0L
        var traveled = 0f
        var reachedEdge = false
        fun updateRowOffsets(frameNanos: Long) {
            if (trail == null || lastTarget != index) return
            val start = firstFrame ?: frameNanos.also { firstFrame = it }
            val t = ((frameNanos - start).toFloat() / releaseNanos).coerceIn(0f, 1f)
            // Smooth quadratic release removes velocity corner when consecutive lines interrupt mid-wave.
            val carry = (1f - t) * (1f - t)
            trail.record(frameNanos, traveled)
            activeFirstIndex = firstRow
            activeOffsetCount = slotCount
            for (slot in 0 until slotCount) {
                val delayedPosition = trail.positionAt(frameNanos - delays[slot])
                activeOffsets[slot] = traveled - delayedPosition + carry * inheritedOffsetFor(firstRow + slot)
            }
            offsetsVersion++
        }

        // Retarget from the list's measured position. An interrupted row also keeps its last
        // drawn offset until it blends into the next wave. A real drag releases both in onPreScroll.
        state.scroll {
            var previous = 0f
            AnimationState(initialValue = 0f, initialVelocity = velocity).animateTo(
                targetValue = distance,
                animationSpec = if (stagger) motion.spatialSpring(
                    dampingRatio = response.damping, stiffness = response.stiffness, visibilityThreshold = .55f,
                ) else motion.spatialSpring(dampingRatio = .84f, stiffness = 275f, visibilityThreshold = .55f),
            ) {
                val delta = value - previous
                val consumed = scrollBy(delta)
                previous = value
                if (abs(delta - consumed) > .5f) {
                    reachedEdge = true
                    cancelAnimation()
                } else {
                    this@LyricsFollowMotion.velocity = velocity.takeIf(Float::isFinite) ?: 0f
                    traveled += consumed
                    lastFrame = lastFrameTimeNanos
                    updateRowOffsets(lastFrame)
                }
            }
        }
        velocity = 0f
        if (lastTarget != index) return
        if (trail != null && !reachedEdge) {
            // The base list can stop while the lower rows are still finishing their copies.
            val scrollFinishedAt = lastFrame
            while (lastTarget == index && lastFrame - scrollFinishedAt < finalDelay) {
                withFrameNanos { frame ->
                    lastFrame = frame
                    updateRowOffsets(frame)
                }
            }
        }
        if (lastTarget == index) settle()
    }
}
