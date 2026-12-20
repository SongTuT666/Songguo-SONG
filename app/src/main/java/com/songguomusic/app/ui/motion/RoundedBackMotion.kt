package com.songguomusic.app.ui.motion

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun roundedBackScale(fraction: Float): Float = 1f - .12f * fraction.coerceIn(0f, 1f)

/** Keep Navigation's exit clock without fading in place; geometry below owns the departure. */
internal fun roundedPagePopExit(motion: SongMotionScheme): ExitTransition =
    slideOutVertically(if (motion.animationsEnabled) tween(motion.durationMillis(SongMotionDurations.SURFACE_CLOSE), easing = LinearEasing) else snap()) { 0 }

/** Pages without an opener keep the previous page still and settle around their own center. */
internal fun centeredPredictivePopExit(motion: SongMotionScheme): ExitTransition {
    val duration = motion.durationMillis(SongMotionDurations.SURFACE_CLOSE)
    return scaleOut(tween(duration, easing = LinearEasing), targetScale = CenteredBackEndScale) +
        fadeOut(tween(duration, easing = FastOutLinearInEasing))
}

internal class RoundedBackState {
    var fraction by mutableFloatStateOf(0f)
        internal set
    var committing by mutableStateOf(false)
        internal set
    var velocity by mutableFloatStateOf(0f)
        private set
    private var generation = 0
    private var settleRevision = 0
    private var resetRevision = 0
    private var settling: Job? = null
    private class SettleRequest(val scope: CoroutineScope, val token: Int,
        val motion: SongMotionScheme, val committed: Boolean)
    private var settleRequest: SettleRequest? = null

    fun beginPreview(): Int? {
        if (committing) return null
        generation++
        settleRevision++
        settling?.cancel()
        settling = null
        settleRequest = null
        velocity = 0f
        return generation
    }

    fun isCurrent(token: Int): Boolean = token == generation

    fun frame(token: Int, value: Float) {
        if (!isCurrent(token)) return
        fraction = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
    }

    private fun settleFrame(token: Int, revision: Int, value: Float, speed: Float) {
        if (!isCurrent(token) || revision != settleRevision) return
        frame(token, value)
        velocity = speed.takeIf { it.isFinite() } ?: 0f
    }

    private fun finishSettle(token: Int, revision: Int) {
        if (!isCurrent(token) || revision != settleRevision) return
        fraction = 0f
        velocity = 0f
        settling = null
        settleRequest = null
    }

    /** Back settling owns one live pose. Policy changes resume that pose, never the gesture start. */
    fun settle(scope: CoroutineScope, token: Int, motion: SongMotionScheme,
        initialVelocity: Float, committed: Boolean) {
        if (!isCurrent(token)) return
        val revision = ++settleRevision
        settling?.cancel()
        settling = null
        settleRequest = null
        velocity = initialVelocity.takeIf { it.isFinite() } ?: 0f
        if (!motion.spatialMotionEnabled || (fraction == 0f && velocity == 0f)) {
            finishSettle(token, revision)
            return
        }
        settleRequest = SettleRequest(scope, token, motion, committed)
        settling = scope.launch {
            AnimationState(fraction, velocity).animateTo(
                targetValue = 0f,
                animationSpec = if (committed) sourceSurfaceSpec(motion, false) else motion.settle(),
            ) { settleFrame(token, revision, value, velocity) }
            finishSettle(token, revision)
        }
    }

    /** A new gesture clears the request, so its direct input is never retimed by this method. */
    fun updateMotionPolicy(motion: SongMotionScheme) {
        val request = settleRequest ?: return
        if (!isCurrent(request.token) || request.motion == motion) return
        if (settling?.isActive != true) {
            settleRequest = null
            return
        }
        settle(request.scope, request.token, motion, velocity, request.committed)
    }

    fun commit(token: Int): Boolean {
        if (!isCurrent(token) || committing) return false
        committing = true
        return true
    }

    /** Session intent owns reopening. Old preview frames cannot put its scale back afterwards. */
    fun resetForRevision(revision: Int) {
        if (revision == resetRevision) return
        resetRevision = revision
        generation++
        settleRevision++
        settling?.cancel()
        settling = null
        settleRequest = null
        fraction = 0f
        velocity = 0f
        committing = false
    }

    fun dispose() {
        generation++
        settleRevision++
        settling?.cancel()
        settling = null
        settleRequest = null
    }
}

/** Player overlay back is independent of downward drag-to-source, and never changes lyrics mode. */
@Composable
internal fun rememberRoundedBackState(
    enabled: Boolean,
    resetRevision: Int = 0,
    onDismiss: (Float) -> Unit,
): RoundedBackState {
    val state = remember { RoundedBackState() }
    val currentDismiss by rememberUpdatedState(onDismiss)
    val motion = LocalSongMotion.current
    val currentMotion by rememberUpdatedState(motion)
    val scope = rememberCoroutineScope()
    val velocity = remember { GestureProgressVelocity() }
    SideEffect {
        state.resetForRevision(resetRevision)
        state.updateMotionPolicy(motion)
    }
    DisposableEffect(state) { onDispose { state.dispose() } }
    PredictiveBackHandler(enabled = enabled) { events ->
        val token = state.beginPreview()
        if (token == null) {
            // The overlay still owns Back while closing. A second Back must not pop its source.
            try { events.collect { } } catch (_: CancellationException) { }
            return@PredictiveBackHandler
        }
        velocity.reset(state.fraction, android.os.SystemClock.uptimeMillis())
        try {
            events.collect { event ->
                // The player lives inside ReducedBackPreview, which already halves this value.
                state.frame(token, if (currentMotion.animationsEnabled) event.progress else 0f)
                velocity.sample(state.fraction, android.os.SystemClock.uptimeMillis())
            }
            if (!state.commit(token)) return@PredictiveBackHandler
            // Hand the current preview to the existing source-card return immediately. Do not
            // shrink/fade to nowhere and remove the player before it reaches its opener.
            val releaseVelocity = velocity.velocity(android.os.SystemClock.uptimeMillis())
            currentDismiss(-releaseVelocity)
            state.settle(scope, token, currentMotion, releaseVelocity, committed = true)
        } catch (_: CancellationException) {
            if (!state.isCurrent(token)) return@PredictiveBackHandler
            state.settle(scope, token, currentMotion,
                velocity.velocity(android.os.SystemClock.uptimeMillis()), committed = false)
        }
    }
    return state
}

@Composable
internal fun Modifier.roundedBackSurface(state: RoundedBackState): Modifier {
    val systemCorners = rememberSystemScreenCorners()
    return graphicsLayer {
    scaleX = roundedBackScale(state.fraction)
    scaleY = scaleX
    shape = systemCorners
    clip = true
}
}
