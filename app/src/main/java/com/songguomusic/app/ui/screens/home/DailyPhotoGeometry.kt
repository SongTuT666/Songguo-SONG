package com.songguomusic.app.ui.screens.home

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

// The gesture and the spring share one unit: prints per second, at any screen density.
internal fun dailyPhotoReleaseVelocity(velocityPx: Float, spacingPx: Float): Float {
    val speed = -velocityPx / spacingPx.coerceAtLeast(1f)
    val excess = abs(speed) - 5f
    return if (excess <= 0f) speed else sign(speed) * (5f + 3f * excess / (3f + excess))
}

internal fun dailyPhotoReleaseTarget(position: Float, velocity: Float): Int =
    (position + (velocity * .11f).coerceIn(-.54f, .54f)).roundToInt()

/** Pixel coordinates shared by the GPU surface, the accessibility target and the native fallback. */
internal data class DailyPhotoPose(
    val x: Float, val y: Float, val width: Float,
    val yaw: Float, val pitch: Float, val roll: Float,
    val depth: Float, val focus: Float, val light: Float,
)

internal class DailyPhotoGeometry(
    val width: Float,
    val height: Float,
    private val position: Float,
    private val count: Int,
    private val compact: Float,
    private val maxCard: Float,
) {
    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun arc(t: Float) = sin(PI * t.coerceIn(0f, 1f)).toFloat()

    // The 300-wide print is laid out on a 390 × 474 stage. Keep one scale for
    // the print, its arc and its neighbours even when screen height is limiting.
    private val scale = minOf(width / 390f, height / 474f, maxCard / 293f).coerceAtLeast(0f)
    private val progress = compact.coerceIn(-.12f, 1.12f)
    private val turn = arc(progress)
    private val carried = dailyCdRackSmoothStep((progress + .015f) / .96f)
    private val selected = clampDailyCoverShelfPosition(position, count).roundToInt()
    private val selectedPose = restingPose(selected)
    val center = selectedPose.x
    val rail = selectedPose.y + selectedPose.width * (2f / 3f)

    // The lift belongs to the entire stack. Per-item extraction changes with
    // selection and must not restart the lift when a swipe crosses the midpoint.
    @Suppress("UNUSED_PARAMETER")
    fun pose(index: Int, extraction: Float): DailyPhotoPose =
        if (index == selected) selectedPose else restingPose(index)

    // Residual displacement of an underdamped spring released from rest.
    // In a 700 ms entrance the first return peaks at 229 ms, about 7% past rest.
    private fun arrivalSpring(time: Float): Float {
        if (time <= 0f) return 1f
        val angle = 9.6f * time
        return exp(-8f * time) * (cos(angle) + (8f / 9.6f) * sin(angle))
    }

    fun arrivalPose(index: Int, phase: Float): DailyPhotoPose {
        val pose = pose(index, 0f)
        if (!phase.isFinite() || phase >= 1f) return pose
        val t = phase.coerceAtLeast(0f)
        val tail = 1f - dailyCdRackSmoothStep((t - .75f) / .25f)
        val d = index - position
        // Keep the focused sheet visible from the first frame. During an early
        // swipe both crossing sheets retain their full separation at handoff.
        val behind = dailyCdRackSmoothStep((abs(d) - .5f) * 2f)
        val rear = dailyCdRackSmoothStep(abs(d) - 1f)
        val delay = .13f * behind + .045f * rear
        val rise = arrivalSpring(t) * tail
        val fan = arrivalSpring(t - delay) * tail
        val tilt = arrivalSpring(t - delay - .04f) * tail
        val side = sign(d)
        val stackX = width * .5f + side * (15f + 6f * rear) * scale
        return pose.copy(
            x = mix(pose.x, stackX, behind * fan),
            y = pose.y + scale * (25f * rise + 6f * behind * fan),
            width = pose.width * (1f - .105f * rise - .038f * behind * fan),
            yaw = mix(pose.yaw, -side * 4.5f, behind * tilt) + 3.2f * pose.focus * tilt,
            pitch = pose.pitch + 7.5f * tilt,
            roll = pose.roll + (side * 2f * behind - 2.8f * pose.focus) * tilt,
        )
    }

    private fun restingPose(index: Int): DailyPhotoPose {
        val d = index - position
        val distance = abs(d)
        val side = sign(d)
        val spread = dailyCdRackSmoothStep(distance)
        val focus = 1f - spread
        val ring = dailyCdRackSmoothStep(distance - 1f)
        val dock = dailyCdRackSmoothStep((progress - .07f - .13f * ring) / (.88f - .10f * ring))
        // Bring the lifted sheet through centre at finger speed. Both the arc and
        // the small tangent correction flatten at the rear pile and at handoff.
        val u = distance.coerceAtMost(1f)
        val arch = 4f * u * (1f - u)
        val tangent = (1f - u) * (1f - 2f * u)
        val carry = dock * u * tangent * tangent
        val sweep = mix(arc(distance), arch * arch, dock)
        val open = 172f * spread + 34f * distance
        val folded = 20f * spread + 9f * distance
        val x = side * (mix(open, folded, dock) + sweep * mix(65f, 152f, dock) + 168f * carry) +
            turn * focus * 7f
        val y = 11f - 3f * progress + mix(1f, 5f, dock) * spread + 3f * ring -
            turn * (focus * 26f + 1.7f) - sweep * (8f + 5f * progress)
        val z = -43f * spread - 18f * (distance - carry) - 11f * ring + 18f * sweep + focus * 23f * turn
        val zoom = mix(.806f - .061f * spread, 1f - .073f * spread - .042f * ring, carried) +
            focus * ((progress - progress.coerceIn(0f, 1f)) * .09f + .009f * turn)
        val yaw = side * (-mix(44f, 5.7f, dock) * spread - 11f * sweep) + focus * 10.8f * turn
        val roll = side * (mix(2.3f, 8.2f, dock) * spread + ring * 4.1f + 3.3f * sweep) -
            focus * 3.65f * turn
        val pitch = -focus * turn * 7.2f + sweep * 2f
        val shade = spread * mix(.17f, .13f, dock) + ring * .14f

        // WebGL projects local rotation but does not move the print through Z.
        // Project its centre and size here about the prototype's 50% / 48% origin.
        val perspective = 1450f / (1450f - z)
        // The two moving prints exchange order when apart. Keep the left and
        // right rear piles ordered independently of the absolute track index.
        val depth = when {
            distance < 1f -> 2f - distance
            d < 0f -> -distance
            else -> -distance - count
        }
        return DailyPhotoPose(
            width * .5f + x * scale * perspective,
            height * .48f + (height * .02f + y * scale) * perspective,
            300f * scale * zoom * perspective,
            yaw, pitch, roll, depth, focus, 1f - shade,
        )
    }
}
