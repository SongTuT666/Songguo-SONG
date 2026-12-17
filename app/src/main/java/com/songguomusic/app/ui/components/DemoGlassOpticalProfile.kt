package com.songguomusic.app.ui.components

import com.songguomusic.app.ui.glass.GlassAppearance

/** Local rendering policy only; it is not a stored glass setting or an Apple optical specification. */
internal enum class DemoGlassOpticalProfile(
    val sourceFallbackFilmAlpha: Float,
    val missingSourceFilmAlpha: Float,
) {
    DEFAULT(0f, 0f),
    MINIPLAYER_OPTICAL(0f, 0f),
    MINIPLAYER_UNIFIED(0f, 0f),
    // Settings keeps its own cache identity while transmitting the same sampled colour.
    SETTINGS_TRANSMITTING(0f, 0f);

    val usesUnifiedSurface: Boolean get() =
        this == MINIPLAYER_UNIFIED || this == SETTINGS_TRANSMITTING

    /** Background readability never changes sampled RGB; glyph support stays independent. */
    @Suppress("UNUSED_PARAMETER")
    fun effectiveReadabilityInk(appearance: GlassAppearance, opacity: Float,
        requested: GlassReadabilityInk): GlassReadabilityInk = GlassReadabilityInk.NONE

    @Suppress("UNUSED_PARAMETER")
    fun fallbackReadabilityAlpha(appearance: GlassAppearance, opacity: Float,
        requested: GlassReadabilityInk, presence: Float): Float = 0f

}

/** One surface: depth never selects a different blur, colour response or opacity. */
internal object MiniPlayerUnifiedMaterial {
    const val BlurDp = 4.5f
    const val OriginalColour = 1f
    const val SurfaceReflection = 0f
    const val ReflectionLuminance = .5f
    const val RefractionDp = 7f
    const val EdgeDepthDp = 5.5f
    const val HighlightIntensity = .68f
    const val HighlightWidthDp = .7f
    const val HaloDp = 1.35f
    const val DarkOutline = .24f
    const val ShoulderKnee = .28f
    const val ShoulderStrength = 0f
    const val Epsilon = .00001f

    fun targetLuminance(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
}

internal enum class MiniPlayerOpticalPass {
    COMPOSITE, RAW_RIM, SOFT_BODY;
    val blursBackground: Boolean get() = this != RAW_RIM
}

/** SONG fit values for the supplied iOS clip, not unpublished Apple parameters. */
internal object MiniPlayerOpticalMaterial {
    const val BlurDp = 6f
    const val BlendStartDp = 3f
    const val BlendEndDp = 11f
    const val RefractionDp = 10f
    const val EdgeDepthDp = 9f
    const val HighlightIntensity = .6f
    const val HighlightWidthDp = .6f
    const val HaloDp = 1.5f
    const val DarkOutline = .3f
    const val ShoulderKnee = .28f
    const val ShoulderStrength = 0f
    const val Epsilon = .00001f

    fun centreWeight(insideDp: Float): Float {
        if (!insideDp.isFinite()) return 0f
        val t = ((insideDp - BlendStartDp) / (BlendEndDp - BlendStartDp)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun targetLuminance(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
}

/** Native reference values adapted only in optical/mask coordinates, never in foreground layout. */
internal object MiniPlayerProgressiveMaterial {
    const val TargetHeightDp = 72f
    const val ReferenceHeightDp = 46f
    const val GapDp = 14f
    const val EdgeBandDp = 96f
    const val MaxBlurDp = 20f
    const val RefractionDp = 18f * TargetHeightDp / ReferenceHeightDp
    const val EdgeDepthDp = 20f * TargetHeightDp / ReferenceHeightDp
    const val Levels = 7

    fun phase(localY: Float, height: Float): Float {
        if (!localY.isFinite() || !height.isFinite() || height <= 0f) return 0f
        return (1f - (GapDp + ReferenceHeightDp - ReferenceHeightDp * localY / height) / EdgeBandDp)
            .coerceIn(0f, 1f)
    }

    fun weight(phase: Float, level: Int): Float {
        if (!phase.isFinite() || level !in 0 until Levels) return 0f
        val t = phase.coerceIn(0f, 1f)
        val depth = t * t * (3f - 2f * t)
        return (1f - kotlin.math.abs(depth * (Levels - 1) - level)).coerceAtLeast(0f)
    }

    /** Also used by the native graph, so its actual level radii follow this policy. */
    fun levelBlurDp(level: Int): Float {
        val fraction = level.coerceIn(0, Levels - 1) / (Levels - 1f)
        return MaxBlurDp * fraction * fraction
    }
}

/** Linear premultiplied blend weights preserve a constant backdrop, including alpha. */
internal fun demoGlassBlurWeights(mix: Float): Pair<Float, Float> {
    val amount = if (mix.isFinite()) mix.coerceIn(0f, 1f) else 0f
    return (1f - amount) to amount
}
