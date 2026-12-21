package com.songguomusic.app.ui.motion

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.DurationBasedAnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.MotionDurationScale
import kotlin.math.roundToInt

internal const val AccountCardOpeningStiffness = 400f
internal const val AccountCardOpeningDamping = .754f
internal const val AccountCardClosingDamping = .80f

/**
 * Runtime motion policy for Song composables.
 *
 * Compose already multiplies animation clocks by [systemDurationScale]. The value is exposed here
 * only so components can avoid decorative/spatial work when the system animator scale is zero.
 * App animation speed is applied to specs; the system scale must not be applied to them again.
 */
@Immutable
data class SongMotionScheme(
    val systemDurationScale: Float = 1f,
    val animationSpeed: Float = 1f,
) {
    /** Corrupt/unsupported persisted values fall back to the normal response. */
    val normalizedAnimationSpeed: Float
        get() = when (animationSpeed) {
            0f, .5f, .75f, 1f, 1.25f, 1.5f, 2f -> animationSpeed
            else -> 1f
        }

    /** Displayed 1.0 is the reference app's native clock; saved rates remain relative to it. */
    val effectiveAnimationSpeed: Float
        get() = normalizedAnimationSpeed

    val animationsEnabled: Boolean
        get() = systemDurationScale.isFinite() && systemDurationScale > 0f && normalizedAnimationSpeed > 0f

    /** Spatial motion follows both the app choice and the system animator setting. */
    val spatialMotionEnabled: Boolean
        get() = animationsEnabled

    /** Frame loops without Compose's animation clock apply both policies exactly once. */
    val manualDurationScale: Float
        get() = if (animationsEnabled) {
            (systemDurationScale.toDouble() / effectiveAnimationSpeed)
                .coerceAtMost(Float.MAX_VALUE.toDouble()).toFloat()
        } else 0f

    /**
     * Resolves a token duration without applying [systemDurationScale]. Compose applies that scale
     * to the animation clock itself.
     */
    fun durationMillis(
        normalMillis: Int,
    ): Int = when {
        !animationsEnabled -> SongMotionDurations.DIRECT
        else -> scaledMillis(normalMillis)
    }

    /** Removes sequencing delays when either animation policy is disabled. */
    fun delayMillis(normalMillis: Int): Int =
        if (spatialMotionEnabled) scaledMillis(normalMillis) else 0

    private fun scaledMillis(normalMillis: Int): Int =
        (normalMillis.coerceAtLeast(0).toDouble() / effectiveAnimationSpeed)
            .coerceAtMost(Int.MAX_VALUE.toDouble()).roundToInt()

    /** Time scaling preserves spring damping and shape; finger velocity remains in real units. */
    fun springStiffness(normalStiffness: Float): Float {
        val base = normalStiffness.takeIf { it.isFinite() && it > 0f } ?: Spring.StiffnessMediumLow
        return (base.toDouble() * effectiveAnimationSpeed * effectiveAnimationSpeed)
            .coerceIn(.001, Float.MAX_VALUE.toDouble()).toFloat()
    }

    fun <T> spatialSpring(
        dampingRatio: Float = 1f,
        stiffness: Float = 420f,
        visibilityThreshold: T? = null,
    ): FiniteAnimationSpec<T> = if (spatialMotionEnabled) spring(
        dampingRatio = dampingRatio,
        stiffness = springStiffness(stiffness),
        visibilityThreshold = visibilityThreshold,
    ) else snap()

    /** One progress clock for menus, search and cards, matching reference 1.4's button surface. */
    fun referenceSurface(opening: Boolean): FiniteAnimationSpec<Float> = spatialSpring(
        dampingRatio = 1f,
        stiffness = if (opening) 500f else 620f,
        visibilityThreshold = .0005f,
    )

    internal fun capsuleSurface(
        opening: Boolean,
        openingDamping: Float = AccountCardOpeningDamping,
        closingDamping: Float = AccountCardClosingDamping,
        closingStiffness: Float = 300f,
        closingThreshold: Float = .0025f,
    ): FiniteAnimationSpec<Float> = spatialSpring(
        dampingRatio = if (opening) openingDamping else closingDamping,
        // The compact return covers a shorter path than the full account body.
        stiffness = if (opening) AccountCardOpeningStiffness else closingStiffness,
        visibilityThreshold = if (opening) .0025f else closingThreshold,
    )

    fun <T> direct(): FiniteAnimationSpec<T> = snap()

    /** Spatial progress has a fixed perceptual lifespan, independent of the property's distance. */
    fun <T> response(
        durationMillis: Int,
        responseSeconds: Float = responsePeriodSeconds(durationMillis),
        delayMillis: Int = 0,
    ): DurationBasedAnimationSpec<T> = if (spatialMotionEnabled) ResponseSpringSpec(
        durationMillis = this.durationMillis(durationMillis),
        responseSeconds = responseSeconds / effectiveAnimationSpeed,
        delayMillis = this.delayMillis(delayMillis),
    ) else snap()

    /** Threshold remains source-compatible; bounded response replaces distance-dependent settling. */
    fun <T> page(visibilityThreshold: T? = null): DurationBasedAnimationSpec<T> =
        response(SongMotionDurations.SURFACE_OPEN)

    fun <T> micro(
        durationMillis: Int = SongMotionDurations.MICRO,
        delayMillis: Int = 0,
    ): DurationBasedAnimationSpec<T> = response(
        durationMillis = durationMillis,
        delayMillis = delayMillis,
    )

    fun <T> standard(delayMillis: Int = 0): DurationBasedAnimationSpec<T> = response(
        durationMillis = SongMotionDurations.STANDARD,
        delayMillis = delayMillis,
    )

    fun <T> hero(delayMillis: Int = 0): DurationBasedAnimationSpec<T> = response(
        durationMillis = SongMotionDurations.HERO,
        delayMillis = delayMillis,
    )

    /** Short uniform blending for opacity, tint and other properties without spatial momentum. */
    fun <T> optical(durationMillis: Int, delayMillis: Int = 0): DurationBasedAnimationSpec<T> = timed(
        normalDurationMillis = durationMillis,
        normalEasing = SongMotionEasings.Optical,
        delayMillis = delayMillis,
    )

    fun <T> color(delayMillis: Int = 0): DurationBasedAnimationSpec<T> = timed(
        normalDurationMillis = SongMotionDurations.COLOR,
        normalEasing = SongMotionEasings.Optical,
        delayMillis = delayMillis,
    )

    /** Shared opacity response. */
    fun <T> fade(delayMillis: Int = 0): DurationBasedAnimationSpec<T> = timed(
        normalDurationMillis = SongMotionDurations.FADE,
        normalEasing = SongMotionEasings.Optical,
        delayMillis = delayMillis,
    )

    /** App Off or system zero turns gesture settling into an immediate snap. */
    fun <T> settle(visibilityThreshold: T? = null): DurationBasedAnimationSpec<T> =
        response(SongMotionDurations.STANDARD)

    /** Tap feedback is smooth; momentum-specific glass springs keep their explicit parameters. */
    fun <T> feedback(visibilityThreshold: T? = null): DurationBasedAnimationSpec<T> =
        response(SongMotionDurations.MICRO_EMPHASIZED)

    /** Controls share one interruptible clock from contact through release. */
    fun <T> control(pressed: Boolean = false, visibilityThreshold: T? = null): DurationBasedAnimationSpec<T> =
        response(if (pressed) 120 else SongMotionDurations.MICRO_EMPHASIZED)

    /** Small surfaces settle softly; interruption retains their current velocity. */
    fun <T> surface(visibilityThreshold: T? = null): DurationBasedAnimationSpec<T> =
        response(SongMotionDurations.PANEL_OPEN)

    private fun <T> timed(
        normalDurationMillis: Int,
        normalEasing: Easing,
        delayMillis: Int,
    ): DurationBasedAnimationSpec<T> {
        if (!animationsEnabled) return snap()

        return tween(
            durationMillis = durationMillis(normalDurationMillis),
            delayMillis = this.delayMillis(delayMillis),
            easing = normalEasing,
        )
    }
}

val LocalSongMotion = staticCompositionLocalOf { SongMotionScheme() }
/** Pause secondary text/decoration while a parent surface is moving. */
internal val LocalDecorativeMotionAllowed = androidx.compose.runtime.compositionLocalOf { true }

/**
 * Reads the duration scale from Compose's effect coroutine context.
 *
 * This follows the platform's `Settings.Global.ANIMATOR_DURATION_SCALE` observer and also honors a
 * custom [MotionDurationScale] supplied by Compose UI tests.
 */
@Composable
fun rememberSystemMotionDurationScale(): Float {
    val coroutineScope = rememberCoroutineScope()
    val scale = coroutineScope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    return if (scale.isFinite() && scale >= 0f) scale else 1f
}

/** Installs Song's motion policy for a composition subtree. */
@Composable
fun ProvideSongMotion(
    systemDurationScaleOverride: Float? = null,
    animationSpeed: Float = 1f,
    content: @Composable () -> Unit,
) {
    val detectedSystemScale = rememberSystemMotionDurationScale()
    val systemScale = (systemDurationScaleOverride ?: detectedSystemScale)
        .takeIf { it.isFinite() && it >= 0f }
        ?: 1f
    val scheme = remember(systemScale, animationSpeed) {
        SongMotionScheme(
            systemDurationScale = systemScale,
            animationSpeed = animationSpeed,
        )
    }

    CompositionLocalProvider(LocalSongMotion provides scheme, content = content)
}
