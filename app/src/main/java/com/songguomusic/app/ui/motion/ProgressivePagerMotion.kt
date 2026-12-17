package com.songguomusic.app.ui.motion

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.PinnableContainer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.components.chrome.SongChromeDestination
import com.songguomusic.app.ui.components.LocalGlassTransformObserver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.ceil
import kotlin.math.floor

internal const val RootPagerBeyondViewportPageCount = 1

internal enum class RootLibraryRetentionAction { Acquire, Keep, Release }

internal inline fun rootLibraryRetentionAction(
    scrolling: Boolean,
    settledPage: Int,
    targetPage: () -> Int,
    pageOffset: () -> Float,
    dockSettingsRequest: () -> Boolean = { false },
): RootLibraryRetentionAction {
    val home = SongChromeDestination.Home.ordinal
    val settings = SongChromeDestination.Settings.ordinal
    return when {
        scrolling && (settledPage == home ||
            settledPage == SongChromeDestination.Library.ordinal && dockSettingsRequest()) &&
            targetPage() == settings -> RootLibraryRetentionAction.Acquire
        !scrolling && settledPage != settings && pageOffset() == 0f -> RootLibraryRetentionAction.Release
        else -> RootLibraryRetentionAction.Keep
    }
}

/** Keep an existing Library item ready for the return from Settings. */
@Composable
internal fun RetainRootLibraryForSettingsReturn(
    pager: PagerState,
    owner: String?,
    enabled: Boolean,
    dockSettingsRequest: () -> Boolean,
) {
    val container = LocalPinnableContainer.current
    LaunchedEffect(pager, owner, container, enabled) {
        if (!enabled || owner == null || container == null) return@LaunchedEffect
        var pin: PinnableContainer.PinnedHandle? = null

        fun releasePin() {
            val handle = pin ?: return
            pin = null
            handle.release()
        }

        try {
            snapshotFlow {
                rootLibraryRetentionAction(
                    scrolling = pager.isScrollInProgress,
                    settledPage = pager.settledPage,
                    targetPage = { pager.targetPage },
                    pageOffset = { pager.currentPageOffsetFraction },
                    dockSettingsRequest = dockSettingsRequest,
                )
            }.collect { action ->
                when (action) {
                    RootLibraryRetentionAction.Acquire -> if (pin == null) pin = container.pin()
                    RootLibraryRetentionAction.Release -> releasePin()
                    RootLibraryRetentionAction.Keep -> Unit
                }
            }
        } finally {
            releasePin()
        }
    }
}

/** The native Pager alone owns page travel; child cards never run another trailing spring. */
@Composable
internal fun ProgressivePagerMotion(pager: PagerState, content: @Composable () -> Unit) {
    val inheritedTransformObserver = LocalGlassTransformObserver.current
    val inheritedDecorativeAllowed = LocalDecorativeMotionAllowed.current
    val transformObserver: () -> Unit = remember(pager, inheritedTransformObserver) {
        {
            inheritedTransformObserver?.invoke()
            // Subscribe sampling to actual placement, including direct finger motion and Off.
            pager.currentPage
            pager.currentPageOffsetFraction
            Unit
        }
    }
    CompositionLocalProvider(LocalGlassTransformObserver provides transformObserver,
        LocalDecorativeMotionAllowed provides (inheritedDecorativeAllowed && !pager.isScrollInProgress)) {
        Box(Modifier.fillMaxSize()) { content() }
    }
}

/** Native physics own normal flings. Off removes the decay approach as well as the final snap. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberSongPagerFlingBehavior(pager: PagerState, motion: SongMotionScheme): TargetedFlingBehavior {
    val native = PagerDefaults.flingBehavior(state = pager, snapAnimationSpec = motion.page(.5f))
    val minimumVelocity = with(LocalDensity.current) { 400.dp.toPx() }
    val spatialMotion by rememberUpdatedState(motion.spatialMotionEnabled)
    return remember(pager, native, minimumVelocity) {
        object : TargetedFlingBehavior {
            override suspend fun ScrollScope.performFling(
                initialVelocity: Float,
                onRemainingDistanceUpdated: (Float) -> Unit,
            ): Float {
                if (spatialMotion) return performSongPagerSpatialFling(
                    initialVelocity = initialVelocity,
                    currentPageOffsetFraction = pager.currentPageOffsetFraction,
                    pageSizeWithSpacing = pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing,
                    pageCount = pager.pageCount,
                    minimumVelocity = minimumVelocity,
                    native = native,
                    onRemainingDistanceUpdated = onRemainingDistanceUpdated,
                )
                val pageSize = pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing
                if (pageSize <= 0 || pager.pageCount <= 0) return initialVelocity
                val target = songPagerDirectTarget(pager.currentPage, pager.currentPageOffsetFraction,
                    initialVelocity, minimumVelocity, pager.pageCount)
                val distance = (target - pager.currentPage - pager.currentPageOffsetFraction) * pageSize
                return finishPagerDirectly(distance, initialVelocity, onRemainingDistanceUpdated)
            }
        }
    }
}

/** A zero-axis nested fling must not start a full snap clock on an already aligned page. */
@OptIn(ExperimentalFoundationApi::class)
internal suspend fun ScrollScope.performSongPagerSpatialFling(
    initialVelocity: Float,
    currentPageOffsetFraction: Float,
    pageSizeWithSpacing: Int,
    pageCount: Int,
    minimumVelocity: Float,
    native: TargetedFlingBehavior,
    onRemainingDistanceUpdated: (Float) -> Unit,
): Float {
    val offsetPx = currentPageOffsetFraction * pageSizeWithSpacing
    if (pageSizeWithSpacing > 0 && pageCount > 0 &&
        initialVelocity.isFinite() && offsetPx.isFinite() &&
        minimumVelocity.isFinite() && minimumVelocity > 0f &&
        abs(initialVelocity) < minimumVelocity && abs(offsetPx) <= .5f
    ) {
        onRemainingDistanceUpdated(0f)
        return 0f
    }
    return with(native) { performFling(initialVelocity, onRemainingDistanceUpdated) }
}

/** Keep a fast release's direction even when the animation clock is disabled. */
internal fun songPagerDirectTarget(currentPage: Int, offset: Float, velocity: Float,
    minimumVelocity: Float, pageCount: Int): Int {
    val last = (pageCount - 1).coerceAtLeast(0)
    val closest = currentPage.coerceIn(0, last)
    if (!offset.isFinite()) return closest
    val position = (currentPage + offset).coerceIn(0f, last.toFloat())
    val threshold = minimumVelocity.takeIf { it.isFinite() && it > 0f } ?: Float.MAX_VALUE
    val target = if (velocity.isFinite() && abs(velocity) >= threshold) {
        if (velocity > 0f) floor(position).toInt() + 1 else ceil(position).toInt() - 1
    } else closest
    return target.coerceIn(0, last)
}

/** Runs inside Pager's existing scroll mutation; no second owner, coroutine or frame loop. */
internal fun ScrollScope.finishPagerDirectly(distance: Float, velocity: Float,
    onRemainingDistanceUpdated: (Float) -> Unit): Float {
    if (!distance.isFinite() || abs(distance) < .0001f) {
        onRemainingDistanceUpdated(0f)
        return velocity
    }
    onRemainingDistanceUpdated(distance)
    val remaining = distance - scrollBy(distance)
    onRemainingDistanceUpdated(if (abs(remaining) < .5f) 0f else remaining)
    return if (abs(remaining) < .5f) 0f else velocity
}

internal fun homeWallRootDelta(position: Float, pageSize: Int, distance: Float): Float =
    distance.coerceIn(-position * pageSize, (1f - position) * pageSize)

internal val LocalHomeWallPagerHandoff = staticCompositionLocalOf<HomeWallPagerHandoff?> { null }

/** The calendar can move the root between Home and Library during its current pointer gesture. */
@OptIn(ExperimentalFoundationApi::class)
internal class HomeWallPagerHandoff(
    private val pager: PagerState,
    private val direction: Float,
    private val minimumVelocity: Float,
    private val scope: CoroutineScope,
    private val inputAllowed: () -> Boolean,
    private val motion: () -> SongMotionScheme,
) {
    private class Drag(initialDeltaX: Float) {
        val releaseVelocity = CompletableDeferred<Float>()
        var pendingDeltaX = initialDeltaX
        var scrollScope: ScrollScope? = null
    }

    private var activeDrag: Drag? = null
    private var pointerDown = false
    val ownsGesture: Boolean get() = activeDrag != null

    private val position: Float get() = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, 1f)

    fun observePointerDown() {
        activeDrag = null
        pointerDown = true
    }

    fun startAtCalendarEdge(deltaX: Float) {
        if (!canStartDrag() ||
            pager.currentPage != SongChromeDestination.Home.ordinal || position != 0f) return
        startDrag(deltaX)
    }

    fun resumeFromNestedScroll(deltaX: Float): Boolean {
        if (!canStartDrag() || !(deltaX * direction > 0f) ||
            pager.currentPage != SongChromeDestination.Home.ordinal || pager.currentPageOffsetFraction <= 0f
        ) return false
        return startDrag(deltaX)
    }

    private fun canStartDrag(): Boolean = pointerDown && !ownsGesture && inputAllowed()

    private fun startDrag(deltaX: Float): Boolean {
        val drag = Drag(deltaX)
        activeDrag = drag
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                // Cancelling the calendar's native drag emits its own zero-velocity fling.
                // Hold the root mutation from the first transferred delta through release.
                withRootPagerUserScrollOwnership(pager, isCurrent = { activeDrag === drag && inputAllowed() }) {
                    drag.scrollScope = this
                    move(this, drag.pendingDeltaX)
                    drag.pendingDeltaX = 0f
                    val velocity = drag.releaseVelocity.await()
                    drag.scrollScope = null
                    if (activeDrag !== drag || !inputAllowed()) return@withRootPagerUserScrollOwnership
                    val target = songPagerDirectTarget(
                        pager.currentPage, pager.currentPageOffsetFraction, velocity, minimumVelocity,
                        pageCount = SongChromeDestination.Library.ordinal + 1,
                    )
                    moveRootPagerWithinScroll(pager, target, motion(), releaseVelocityPxPerSecond = velocity)
                }
            } finally {
                drag.scrollScope = null
                if (activeDrag === drag) activeDrag = null
            }
        }
        return activeDrag === drag
    }

    fun dragFromRoot(deltaX: Float) {
        val drag = activeDrag ?: return
        if (!inputAllowed()) return
        val scroll = drag.scrollScope
        if (scroll == null) drag.pendingDeltaX += deltaX else move(scroll, deltaX)
    }

    private fun move(scroll: ScrollScope, deltaX: Float) {
        val pageSize = pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing
        if (pageSize <= 0 || deltaX == 0f) return
        val bounded = homeWallRootDelta(position, pageSize, deltaX * direction)
        if (bounded != 0f) scroll.scrollBy(bounded)
    }

    fun observePointerUp(velocityX: Float) {
        pointerDown = false
        activeDrag?.releaseVelocity?.complete(velocityX * direction)
    }
}

internal fun Modifier.captureHomeWallPagerDrag(handoff: HomeWallPagerHandoff): Modifier = pointerInput(handoff) {
    val velocityTracker = VelocityTracker()
    awaitEachGesture {
        velocityTracker.resetTracking()
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        handoff.observePointerDown()
        // Handoff may happen just before release. Keep the earlier movement and let Compose
        // handle the release separately instead of adding its repeated position as a move.
        velocityTracker.addPointerInputChange(down)
        var velocityX = 0f
        try {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                velocityTracker.addPointerInputChange(change)
                if (handoff.ownsGesture) {
                    // After the calendar uses its last pixel, observe the rest in the root's
                    // fixed coordinates and prevent either native scrollable from claiming it.
                    // Compose delivers a synthetic cancel as an already consumed release.
                    val cancelledRelease = !change.pressed && change.isConsumed
                    change.consume()
                    if (change.pressed) handoff.dragFromRoot(change.position.x - change.previousPosition.x)
                    else if (!cancelledRelease) velocityX = velocityTracker.calculateVelocity().x
                }
                if (!change.pressed) break
            }
        } finally {
            handoff.observePointerUp(velocityX)
        }
    }
}

@Composable
internal fun rememberHomeWallPagerHandoff(
    pager: PagerState, motion: SongMotionScheme, inputAllowed: () -> Boolean,
): HomeWallPagerHandoff {
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    val minimumVelocity = with(LocalDensity.current) { 400.dp.toPx() }
    val scope = rememberCoroutineScope()
    val currentMotion by rememberUpdatedState(motion)
    val currentInputAllowed by rememberUpdatedState(inputAllowed)
    return remember(pager, direction, minimumVelocity, scope) {
        HomeWallPagerHandoff(pager, direction, minimumVelocity, scope, { currentInputAllowed() }, { currentMotion })
    }
}

/** A child row can move Pager through raw nested deltas without starting Pager's own drag job. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberSongPagerNestedScrollConnection(
    pager: PagerState,
    flingBehavior: TargetedFlingBehavior,
    wallHandoff: HomeWallPagerHandoff,
): NestedScrollConnection {
    val native = PagerDefaults.pageNestedScrollConnection(pager, Orientation.Horizontal)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    return remember(pager, native, flingBehavior, direction, wallHandoff) {
        object : NestedScrollConnection by native {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (wallHandoff.ownsGesture) return Offset.Zero
                // While the pager is returning to Home, the next horizontal child drag can
                // continue the page movement. Own that input through release instead of
                // using raw deltas that leave the child's fling to run before the page settles.
                if (source == NestedScrollSource.UserInput && wallHandoff.resumeFromNestedScroll(available.x)) {
                    return Offset(available.x, 0f)
                }
                return native.onPreScroll(available, source)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                return if (wallHandoff.ownsGesture) Offset(available.x, 0f) else native.onPostScroll(consumed, available, source)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (wallHandoff.ownsGesture) return Velocity(available.x, 0f)
                if (pager.isScrollInProgress || abs(pager.currentPageOffsetFraction) < .0001f) {
                    return native.onPreFling(available)
                }
                // Finish the displaced page before the child starts its own fling. Reuse the same
                // native target selection and spring; a new touch can cancel this scroll normally.
                pager.scroll {
                    val scrollScope = this
                    with(flingBehavior) {
                        performFling(available.x * direction) { remaining ->
                            val pageSize = (pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing).coerceAtLeast(1)
                            with(pager) {
                                scrollScope.updateTargetPage(currentPage + (remaining / pageSize).roundToInt())
                            }
                        }
                    }
                }
                return Velocity(available.x, 0f)
            }
        }
    }
}

/** Keep bodies already prepared by Pager. A newly admitted extra page can wait offscreen. */
@Composable
internal fun ProgressivePagerPage(
    pager: PagerState,
    page: Int,
    allowDeferredMount: Boolean,
    hasHorizontalTouch: () -> Boolean,
    content: @Composable () -> Unit,
) {
    var prepared by remember(pager, page) {
        val settledPage = pager.settledPage
        val startsAtEdge = settledPage == SongChromeDestination.Home.ordinal ||
            settledPage == SongChromeDestination.Settings.ordinal
        mutableStateOf(!allowDeferredMount || !startsAtEdge || !hasHorizontalTouch() ||
            abs(page - settledPage) <= RootPagerBeyondViewportPageCount)
    }
    val needsBody = if (prepared || !allowDeferredMount) true else {
        val nearOrOnPath by remember(pager, page) {
            derivedStateOf {
                val settled = pager.settledPage
                val target = pager.targetPage
                val distance = abs(page - (pager.currentPage + pager.currentPageOffsetFraction))
                page in minOf(settled, target)..maxOf(settled, target) || distance < 1f ||
                    hasHorizontalTouch() && distance <= 1.2f
            }
        }
        nearOrOnPath
    }
    if (needsBody) {
        if (!prepared) SideEffect { prepared = true }
        content()
    } else {
        // Prepare the new settled neighbor offscreen once hand tracking and snapping have ended.
        LaunchedEffect(pager, page) {
            snapshotFlow { !pager.isScrollInProgress && pager.currentPageOffsetFraction == 0f }
                .collectLatest { atRest ->
                    if (atRest && !hasHorizontalTouch()) {
                        repeat(2) { withFrameNanos {} }
                        if (!pager.isScrollInProgress && !hasHorizontalTouch()) prepared = true
                    }
                }
        }
        Box(Modifier.fillMaxSize())
    }
}

/** Existing page call sites stay compatible; the Pager now carries their complete geometry. */
@Suppress("UNUSED_PARAMETER")
internal fun Modifier.progressivePageItem(sharedAnchor: Float? = null): Modifier = this
