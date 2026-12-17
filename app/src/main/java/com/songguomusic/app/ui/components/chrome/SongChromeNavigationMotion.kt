/*
 * Adapted from Glass Island Android demo 1.4.0 MusicGlassNavigation.kt, Apache-2.0.
 * The chrome license/NOTICE and upstream attribution are retained in this directory.
 * SONG adds the existing app motion policy and a destination-count parameter;
 * direct pointer displacement and finger velocity keep their real-world units.
 */
package com.songguomusic.app.ui.components.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.songguomusic.app.ui.motion.SongMotionScheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

internal data class SongChromeNavigationEdge(val position: Float, val derivative: Float)

internal const val RootNavigationLensArrivalDistance = .15f

private data class RootDockRelease(val shown: Float, val pageAtRelease: Float, val destination: Float) {
    fun positionAt(page: Float): Float {
        val progress = ((page - pageAtRelease) / (destination - pageAtRelease)).coerceIn(0f, 1f)
        return shown + (destination - shown) * progress
    }
}

/** Reference's soft .30-cell end stop, including its derivative for release velocity. */
internal fun songChromeNavigationEdge(requested: Float, count: Int): SongChromeNavigationEdge {
    require(count >= 2 && requested.isFinite())
    val last = (count - 1).toFloat()
    val edge = when {
        requested < 0f -> tanh(-requested / .30f)
        requested > last -> tanh((requested - last) / .30f)
        else -> 0f
    }
    val position = when {
        requested < 0f -> -.30f * edge
        requested > last -> last + .30f * edge
        else -> requested
    }
    return SongChromeNavigationEdge(position, 1f - edge * edge)
}

/** Takes an already edge-adjusted release velocity; the owner commits only on UP. */
internal fun songChromeNavigationProjectedTarget(position: Float, releaseVelocity: Float, count: Int): Int {
    require(count >= 2 && position.isFinite() && releaseVelocity.isFinite())
    return (position + releaseVelocity.coerceIn(-12f, 12f) * .14f)
        .roundToInt().coerceIn(0, count - 1)
}

/**
 * One presentation state from press, through direct drag, to autonomous settling.
 * No route callback or frame loop lives here. The UI owns UP/CANCEL and uses the
 * same displayed value for optics, layout and release projection.
 */
@androidx.compose.runtime.Stable
internal class SongChromeNavigationMotion(
    private val scope: CoroutineScope,
    initial: Float,
    private val count: Int = 3,
    motion: SongMotionScheme = SongMotionScheme(),
    private val followPageSelection: Boolean = false,
) {
    init { require(count >= 2 && initial.isFinite() && initial in 0f..(count - 1).toFloat()) }

    private var policy = motion
    private val position = Animatable(initial, .001f)
    private val pressure = Animatable(0f, .001f)
    private val lensRebound = Animatable(0f, .001f)
    private var lensReboundJob: Job? = null
    private var pendingLensDestination: Int? = null
    private var lensTripStarted = false
    private var direct by mutableFloatStateOf(Float.NaN)
    private var directVelocity = 0f
    private var edgeDerivative = 1f
    private var movement: Job? = null
    private var pressureJob: Job? = null
    private var movementGeneration = 0
    private var goal = initial
    private var pressureGoal = 0f
    private var pressureRebounding = false
    private var followingPage by mutableStateOf(false)
    private var dockDragging by mutableStateOf(false)
    private var dockRelease by mutableStateOf<RootDockRelease?>(null)
    private var dockReleaseStarted = false
    private var pageCorrection by mutableStateOf<Animatable<Float, AnimationVector1D>?>(null)
    private var correctionJob: Job? = null

    var pressed by mutableStateOf(false)
        private set

    val value: Float get() = if (direct.isNaN()) position.value else direct
    val velocity: Float get() = if (!policy.spatialMotionEnabled) 0f
        else if (followPageSelection && !dockDragging) pageCorrection?.velocity ?: 0f
        else if (direct.isNaN()) position.velocity else directVelocity
    val pressProgress: Float get() = pressure.value
    val lensReboundProgress: Float get() = lensRebound.value.coerceIn(0f, 1f)

    fun syncRootLensPage(page: Float, dragged: Boolean, settled: Boolean) {
        onPagerDragChanged(dragged)
        dockRelease?.let { release ->
            if (abs(page - release.destination) <= .001f) {
                dockRelease = null
            } else if (!settled) {
                dockReleaseStarted = true
            } else if (dockReleaseStarted) {
                dockRelease = null
                correctPageOffset(release.positionAt(page) - page, 0f)
            }
        }
        if (dragged) pendingLensDestination = null
        val destination = pendingLensDestination ?: return
        if (abs(page - destination) <= RootNavigationLensArrivalDistance) {
            pendingLensDestination = null
            animateLensRebound(kick = true)
        } else if (!settled) {
            lensTripStarted = true
        } else if (lensTripStarted) {
            pendingLensDestination = null
        }
    }

    /** A finger on the page takes over any remaining offset from a dock drag. */
    fun onPagerDragChanged(dragged: Boolean) {
        if (dragged && !dockDragging) {
            dockRelease = null
            if (pageCorrection != null) correctPageOffset(0f, 0f)
        }
    }

    /** Local selectors keep their independent settled selection. */
    fun syncPage(position: Float, settled: Boolean, dragged: Boolean) {
        require(position.isFinite())
        if (followPageSelection) {
            onPagerDragChanged(dragged)
            return
        }
        if (pressed) { followingPage = false; return }
        if (dragged) followingPage = true
        if (followingPage) {
            // The pager already owns its drag and release animation. Applying our
            // spring again would make the lens trail the page by a whole transition.
            movementGeneration++
            movement?.cancel()
            movement = null
            direct = position.coerceIn(0f, (count - 1).toFloat())
            directVelocity = 0f
            edgeDerivative = 1f
            goal = direct
            if (settled) followingPage = false
        } else if (settled) settle(position)
    }

    /** Layout and optics read the same native pose, even before snapshotFlow runs. */
    fun pageValue(position: Float, dragged: Boolean): Float {
        require(position.isFinite())
        if (followPageSelection) {
            if (dockDragging) return value
            val page = position.coerceIn(0f, (count - 1).toFloat())
            if (dragged) return page
            dockRelease?.let { return it.positionAt(page) }
            return (page + (pageCorrection?.value ?: 0f)).coerceIn(-.30f, count - .70f)
        }
        return if (!pressed && (dragged || followingPage)) position.coerceIn(0f, (count - 1).toFloat()) else value
    }

    /** Catch the currently presented pose and its derivative, including a moving tap preview. */
    fun grab(presented: Float = value): Float {
        require(presented.isFinite())
        val shown = presented
        val speed = velocity
        movementGeneration++
        movement?.cancel()
        movement = null
        followingPage = false
        direct = shown
        directVelocity = speed
        edgeDerivative = 1f
        return shown
    }

    fun press() {
        followingPage = false
        pendingLensDestination = null
        if (lensReboundJob?.isActive == true) animateLensRebound(kick = false)
        pressed = true
        animatePressure(1f)
    }

    fun release(acceptedTap: Boolean = false, lensDestination: Int? = null) {
        pressed = false
        val rebound = followPageSelection && acceptedTap
        pendingLensDestination = lensDestination.takeIf { rebound && policy.spatialMotionEnabled }
        lensTripStarted = false
        if (rebound && pendingLensDestination == null && policy.spatialMotionEnabled) {
            animateLensRebound(kick = true)
        }
        val speed = when {
            // A short tap can end between frames. Give the accepted touch
            // a visible outward response at the root dock's current pose.
            rebound -> minOf(pressure.velocity, -19f * policy.effectiveAnimationSpeed)
            followPageSelection -> 0f
            else -> pressure.velocity
        }
        animatePressure(0f, speed, rebound)
    }

    fun preview(target: Float) = settle(target)

    /** Direct manipulation is immediate; app playback speed never scales finger displacement. */
    fun drag(requested: Float, speed: Float) {
        require(speed.isFinite())
        if (followPageSelection && !dockDragging) {
            correctPageOffset(0f, 0f)
            dockRelease = null
            dockDragging = true
        }
        val edge = songChromeNavigationEdge(requested, count)
        movementGeneration++
        movement?.cancel()
        movement = null
        direct = edge.position
        edgeDerivative = edge.derivative
        directVelocity = releaseVelocity(speed)
    }

    /** An accepted drag and the page travel to the same destination on one clock. */
    fun releaseDockToPage(page: Float, velocity: Float, destination: Int? = null) {
        if (!followPageSelection || (!dockDragging && (dockRelease == null || destination == null))) return
        val boundedPage = page.coerceIn(0f, (count - 1).toFloat())
        val shown = pageValue(boundedPage, dragged = false)
        dockDragging = false
        dockRelease = null
        if (!policy.spatialMotionEnabled || destination == null || abs(destination - boundedPage) <= .001f) {
            correctPageOffset(shown - boundedPage, velocity)
            return
        }
        correctPageOffset(0f, 0f)
        val release = RootDockRelease(shown, boundedPage, destination.toFloat())
        dockRelease = release
        dockReleaseStarted = false
        correctionJob = scope.launch {
            // A covered page can decline the command before scroll ownership starts.
            delay(200L)
            if (dockRelease === release && !dockReleaseStarted) {
                dockRelease = null
                correctPageOffset(shown - boundedPage, 0f)
            }
        }
    }

    private fun correctPageOffset(offset: Float, velocity: Float) {
        correctionJob?.cancel()
        correctionJob = null
        if (!policy.spatialMotionEnabled || abs(offset) <= .001f) {
            pageCorrection = null
            return
        }
        val correction = Animatable(offset, .001f)
        pageCorrection = correction
        correctionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            correction.animateTo(0f, policy.page(), initialVelocity = velocity.coerceIn(-12f, 12f))
            if (pageCorrection === correction) pageCorrection = null
        }
    }

    fun releaseVelocity(fingerVelocity: Float): Float {
        require(fingerVelocity.isFinite())
        return (fingerVelocity * edgeDerivative).coerceIn(-12f, 12f)
    }

    fun settle(target: Float, velocity: Float? = null) {
        require(target.isFinite() && (velocity == null || velocity.isFinite()))
        val destination = target.coerceIn(0f, (count - 1).toFloat())
        if (movement?.isActive == true && direct.isNaN() && goal == destination && velocity == null) return
        val shown = value
        val speed = (velocity ?: this.velocity).coerceIn(-12f, 12f)
        goal = destination
        val generation = ++movementGeneration
        movement?.cancel()
        // Keep the old presentation while snapTo waits for a previous mutator to retire.
        direct = shown
        directVelocity = speed
        movement = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            position.snapTo(shown)
            if (generation != movementGeneration) return@launch
            direct = Float.NaN
            if (!policy.spatialMotionEnabled) position.snapTo(destination)
            else position.animateTo(destination,
                policy.spatialSpring(dampingRatio = .82f, stiffness = 620f, visibilityThreshold = .001f),
                initialVelocity = speed)
        }
    }

    /** Policy changes retime autonomous work, never rewrite a direct touch or route selection. */
    fun updateMotion(next: SongMotionScheme) {
        if (next == policy) return
        val wasSettling = movement?.isActive == true && direct.isNaN()
        val liveVelocity = velocity
        val pressureWasMoving = pressureJob?.isActive == true
        val pressureVelocity = pressure.velocity
        policy = next
        if (wasSettling) settle(goal, liveVelocity)
        if (pressureWasMoving || !next.spatialMotionEnabled)
            animatePressure(pressureGoal, pressureVelocity, pressureRebounding)
        if (!next.spatialMotionEnabled) {
            pendingLensDestination = null
            dockRelease = null
            animateLensRebound(kick = false)
        } else if (lensReboundJob?.isActive == true) {
            animateLensRebound(kick = false, velocity = lensRebound.velocity)
        }
        pageCorrection?.let { correctPageOffset(it.value, it.velocity) }
    }

    /** No autonomous job survives the actual navigation owner. */
    fun cancel() {
        movementGeneration++
        movement?.cancel()
        pressureJob?.cancel()
        lensReboundJob?.cancel()
        correctionJob?.cancel()
        movement = null
        pressureJob = null
        lensReboundJob = null
        pendingLensDestination = null
        correctionJob = null
        pageCorrection = null
        dockRelease = null
        dockDragging = false
        followingPage = false
        pressed = false
    }

    /** The glass has its own shape response; the native page still owns its position. */
    private fun animateLensRebound(kick: Boolean, velocity: Float = 0f) {
        lensReboundJob?.cancel()
        lensReboundJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!policy.spatialMotionEnabled) lensRebound.snapTo(0f)
            else lensRebound.animateTo(0f,
                policy.spatialSpring(dampingRatio = .74f, stiffness = 520f, visibilityThreshold = .001f),
                initialVelocity = if (kick) 49f * policy.effectiveAnimationSpeed else velocity)
        }
    }

    private fun animatePressure(target: Float, inheritedVelocity: Float = pressure.velocity, rebound: Boolean = false) {
        pressureGoal = target
        pressureRebounding = rebound
        pressureJob?.cancel()
        val damping = when {
            target > .5f -> .76f
            rebound -> .46f
            followPageSelection -> 1f
            else -> .72f
        }
        pressureJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!policy.spatialMotionEnabled) pressure.snapTo(target)
            else pressure.animateTo(target,
                policy.spatialSpring(dampingRatio = damping,
                    stiffness = if (target > .5f) 800f else if (rebound) 740f else 520f,
                    visibilityThreshold = .001f),
                initialVelocity = inheritedVelocity)
        }
    }
}
