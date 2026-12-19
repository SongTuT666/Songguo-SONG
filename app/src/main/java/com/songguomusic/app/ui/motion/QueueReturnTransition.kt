package com.songguomusic.app.ui.motion

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException

internal const val QueueBarOpeningDamping = .76f
internal const val QueueBarOpeningStiffness = 390f
internal const val QueueBarClosingDamping = .82f
internal const val QueueBarClosingStiffness = 380f

/** Harmonized Q-elastic spring matching AccountCard / capsule popovers with crisp bottom-bar landing. */
internal fun queueBarSurfaceSpec(
    motion: SongMotionScheme,
    opening: Boolean,
): FiniteAnimationSpec<Float> = motion.spatialSpring(
    dampingRatio = if (opening) QueueBarOpeningDamping else QueueBarClosingDamping,
    stiffness = if (opening) QueueBarOpeningStiffness else QueueBarClosingStiffness,
    visibilityThreshold = .001f,
)

@Stable
internal class QueueReturnMotionState(initialVisible: Boolean) {
    internal val clock = Animatable(if (initialVisible) 1f else 0f)
    internal var seeking by mutableStateOf(false)
    internal var targetVisible by mutableStateOf(initialVisible)

    /** Raw spring value; may exceed [0, 1] slightly for Q-elastic upper-edge rebound and catch. */
    val value: Float get() = clock.value

    val clampedValue: Float get() = clock.value.let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }

    val isRunning: Boolean get() = clock.isRunning || seeking

    val present: Boolean get() = targetVisible || isRunning || clock.value > .0005f

    val settledClosed: Boolean get() = !targetVisible && !isRunning && clock.value <= .0005f
}

/**
 * One interruptible Animatable clock owns tap open/close, mid-flight reversal,
 * native predictive Back preview, commit and cancellation — preserving true
 * Q-elastic spring overtravel when morphing from the bottom playback bar.
 */
@Composable
internal fun rememberQueueReturnMotion(
    targetVisible: Boolean,
    backEnabled: Boolean,
    onBackCommitted: () -> Unit,
    referenceCard: Boolean = false,
): QueueReturnMotionState {
    val state = remember { QueueReturnMotionState(targetVisible) }
    val motion = LocalSongMotion.current
    val latestTarget by rememberUpdatedState(targetVisible)
    val latestCommit by rememberUpdatedState(onBackCommitted)
    var releasedGesture by remember { mutableStateOf(false) }
    val velocity = remember { GestureProgressVelocity() }
    state.targetVisible = targetVisible

    LaunchedEffect(targetVisible, state.seeking, motion, referenceCard) {
        if (state.seeking) return@LaunchedEffect
        val goal = if (targetVisible) 1f else 0f
        if (!motion.animationsEnabled) {
            state.clock.snapTo(goal)
            releasedGesture = false
            return@LaunchedEffect
        }
        val initialVelocity = if (releasedGesture) {
            // Back preview progress rises 0 -> 1 as reveal falls 1 -> 0.
            -velocity.velocity(android.os.SystemClock.uptimeMillis())
        } else state.clock.velocity
        releasedGesture = false
        if (state.clock.value != goal || initialVelocity != 0f) {
            val spec = if (referenceCard) {
                queueBarSurfaceSpec(motion, opening = targetVisible)
            } else {
                sourceSurfaceSpec(motion, opening = targetVisible, SourceSurfaceKind.QUEUE)
            }
            state.clock.animateTo(goal, animationSpec = spec, initialVelocity = initialVelocity)
        }
    }

    PredictiveBackHandler(enabled = backEnabled) { events ->
        val startedOpen = latestTarget
        state.seeking = true
        releasedGesture = false
        val startBackProgress = (1f - state.clampedValue).coerceIn(0f, 1f)
        velocity.reset(startBackProgress, android.os.SystemClock.uptimeMillis())
        try {
            events.collect { event ->
                if (motion.animationsEnabled && latestTarget == startedOpen) {
                    val backProgress = cardBackPreviewProgress(event.progress)
                    velocity.sample(backProgress, android.os.SystemClock.uptimeMillis())
                    state.clock.snapTo((1f - backProgress).coerceIn(0f, 1f))
                }
            }
            if (latestTarget == startedOpen) {
                releasedGesture = true
                latestCommit()
            }
        } catch (_: CancellationException) {
            // Roll back smoothly using the opening Q-elastic spring with current gesture velocity.
            releasedGesture = true
        } finally {
            state.seeking = false
        }
    }
    return state
}
