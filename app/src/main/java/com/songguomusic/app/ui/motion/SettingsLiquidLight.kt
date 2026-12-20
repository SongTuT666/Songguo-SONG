package com.songguomusic.app.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Settings alone shares contact light with its surface's existing, seekable geometry clock. */
internal class SettingsLiquidLight {
    private val contactPhase = Animatable(0f)
    private var contactJob: Job? = null
    private val pressureAmount = Animatable(0f)
    private var pressureJob: Job? = null
    private var pressureCleared by mutableStateOf(true)
    private var contactPoint by mutableStateOf(Offset.Zero)
    private var contactActive by mutableStateOf(false)
    private var contactPressed = false
    private var enabled by mutableStateOf(true)
    private var committed = false
    private data class Binding(val owner: Any, val progress: () -> Float, val entryEnergy: Float)
    private var binding by mutableStateOf<Binding?>(null)

    /** Normalized contact stays independent of the painted 40dp lens and its fixed hit box. */
    val touch: Offset get() = contactPoint
    val pressure: Float
        get() = if (!enabled || pressureCleared) 0f else pressureAmount.value.coerceIn(-.12f, 1.06f)

    /** A small source-side stretch follows the existing, reversible panel clock. */
    val surfaceFlow: Float
        get() {
            if (!enabled) return 0f
            val p = binding?.progress?.invoke()?.coerceIn(0f, 1f) ?: return 0f
            return smooth(p / .10f) * (1f - smooth((p - .10f) / .28f))
        }

    val phase: Float
        get() = binding?.let { .18f + .82f * it.progress().coerceIn(0f, 1f) }
            ?: if (contactActive) contactPhase.value.coerceIn(0f, .18f) else 1f

    val energy: Float
        get() {
            if (!enabled) return 0f
            val panel = binding
            // A real DOWN lights the rim in its first frame, without waiting for click/UP.
            if (panel == null) return if (contactActive) smooth(contactPhase.value / .14f) else 0f
            val p = panel.progress().coerceIn(0f, 1f)
            // A quick tap keeps its real contact brightness, then the opening feeds the edge.
            // The settled surface is neutral: no idle shimmer or independent frame clock.
            val arrival = panel.entryEnergy + (1f - panel.entryEnergy) * smooth(p / .12f)
            return arrival * (1f - smooth((p - .78f) / .22f))
        }

    fun updatePolicy(motion: SongMotionScheme) {
        enabled = motion.animationsEnabled
        if (!enabled) {
            contactJob?.cancel()
            pressureJob?.cancel()
            pressureCleared = true
            contactActive = false
            contactPressed = false
            committed = false
        }
    }

    fun press(scope: CoroutineScope, motion: SongMotionScheme) {
        updatePolicy(motion)
        if (!enabled || binding != null || committed) return
        if (contactPressed) return
        val lightStart = if (contactActive) maxOf(contactPhase.value, .06f) else .06f
        contactJob?.cancel()
        committed = false
        contactActive = true
        contactPressed = true
        retargetPressure(scope, motion, pressed = true)
        contactJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Establish visible contact in the DOWN dispatch. A re-press never rewinds it.
            contactPhase.snapTo(lightStart)
            // Touch begins the light immediately, then holds without scheduling more frames.
            contactPhase.animateTo(.18f, motion.optical(160))
        }
    }

    fun moveContact(point: Offset) {
        if (point.x.isFinite() && point.y.isFinite()) {
            contactPoint = Offset(point.x.coerceIn(-1f, 1f), point.y.coerceIn(-1f, 1f))
        }
    }

    /** Pointer observation begins on DOWN; clickable still owns click and cancellation. */
    fun pointerDown(scope: CoroutineScope, motion: SongMotionScheme, point: Offset) {
        moveContact(point)
        if (binding == null) committed = false
        press(scope, motion)
    }

    fun pointerUp(scope: CoroutineScope, motion: SongMotionScheme) {
        release(scope, motion)
    }

    private fun retargetPressure(
        scope: CoroutineScope,
        motion: SongMotionScheme,
        pressed: Boolean,
        cancelled: Boolean = false,
    ) {
        val reset = pressureCleared
        val velocity = if (reset) 0f else pressureAmount.velocity
        pressureJob?.cancel()
        pressureCleared = !enabled
        if (!enabled) return
        pressureJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (reset) pressureAmount.snapTo(0f)
            pressureAmount.animateTo(
                if (pressed) 1f else 0f,
                // Contact is quick and stable; only release carries a small elastic rebound.
                if (pressed || cancelled) motion.control(pressed = true, visibilityThreshold = .001f)
                else motion.spatialSpring(dampingRatio = .76f, stiffness = 720f, visibilityThreshold = .001f),
                initialVelocity = velocity,
            )
        }
    }

    fun release(scope: CoroutineScope, motion: SongMotionScheme) {
        if (contactPressed) retargetPressure(scope, motion, pressed = false)
        contactPressed = false
        if (!contactActive || binding != null || committed) return
        finishContact(scope, motion)
    }

    fun commit(scope: CoroutineScope, motion: SongMotionScheme) {
        updatePolicy(motion)
        if (!enabled || binding != null) return
        // Keyboard/accessibility clicks have no pointer Press, but use the same one-shot light.
        if (!contactActive) press(scope, motion)
        committed = true
        if (contactPressed) retargetPressure(scope, motion, pressed = false)
        contactPressed = false
        finishContact(scope, motion)
    }

    private fun finishContact(scope: CoroutineScope, motion: SongMotionScheme) {
        contactJob?.cancel()
        contactJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            contactPhase.animateTo(.18f, motion.optical(70))
            // An action that never mounts a panel still has a finite contact reflection.
            // A mounted panel cancels this job in bind and takes ownership of the light.
            if (binding == null) {
                contactPhase.animateTo(0f, motion.optical(160))
                contactActive = false
                committed = false
            }
        }
    }

    fun cancel(scope: CoroutineScope, motion: SongMotionScheme) {
        if (contactPressed) retargetPressure(scope, motion, pressed = false, cancelled = true)
        contactPressed = false
        // Moving focus into the accepted Dialog must not cancel that opening's light.
        if (committed || binding != null || !contactActive) return
        contactJob?.cancel()
        contactJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            contactPhase.animateTo(0f, motion.optical(100))
            contactActive = false
        }
    }

    fun bind(owner: Any, progress: () -> Float) {
        contactJob?.cancel()
        val entry = if (contactActive) smooth(contactPhase.value / .14f).coerceAtLeast(.24f) else .24f
        binding = Binding(owner, progress, entry)
    }

    fun unbind(owner: Any) {
        if (binding?.owner !== owner) return
        binding = null
        contactJob?.cancel()
        pressureJob?.cancel()
        pressureCleared = true
        contactActive = false
        contactPressed = false
        committed = false
    }

    fun clearContact() {
        if (binding != null) return
        contactJob?.cancel()
        pressureJob?.cancel()
        pressureCleared = true
        contactActive = false
        contactPressed = false
        committed = false
    }

    private fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
