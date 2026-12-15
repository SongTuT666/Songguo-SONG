package com.songguomusic.app.visual.immersive

import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A single visible weight for the reflected artwork and its resolved stage colour. */
internal class StageBackdropTransition {
    var weight = 1f
        private set
    var isRunning = false
        private set
    private var start = 1f
    private var phase = 1f

    // At the end of an audio handoff only the remaining distance needs easing.
    fun settleFrom(visible: Float) {
        weight = visible.coerceIn(0f, 1f)
        start = weight
        phase = 0f
        isRunning = start < 1f
    }

    fun advance(motionDelta: Float, audioDelta: Float, reduced: Boolean, progress: Float?): Float {
        if (reduced) {
            settleFrom(1f)
        } else if (progress != null) {
            // Match the particle clock. A late preview must not catch up in a single frame.
            val dt = audioDelta.coerceIn(0f, .05f)
            val target = progress.coerceIn(0f, 1f)
            val delta = target - weight
            val limit = dt / .48f
            weight += (delta * (1f - exp(-dt / .055f))).coerceIn(-limit, limit)
            isRunning = kotlin.math.abs(target - weight) > .00005f
            if (!isRunning) weight = target
        } else if (isRunning) {
            // Let the colour settle just after the 960 ms particle rearrangement.
            val duration = 1.18f * sqrt(1f - start)
            phase = (phase + motionDelta / duration).coerceAtMost(1f)
            weight = start + (1f - start) * phase * phase * (3f - 2f * phase)
            isRunning = phase < 1f
            if (!isRunning) weight = 1f
        }
        return weight
    }
}

/** Only on interruption. The shader samples these same two tiny, already blurred textures. */
internal fun visibleBackdropPixels(from: IntArray, to: IntArray, weight: Float): IntArray {
    if (weight <= 0f) return from
    if (weight >= 1f) return to
    return IntArray(to.size) { i ->
        var pixel = 0
        for (shift in 0..24 step 8) {
            val a = (from[i] ushr shift) and 255
            val b = (to[i] ushr shift) and 255
            pixel = pixel or ((a + (b - a) * weight).roundToInt() shl shift)
        }
        pixel
    }
}
