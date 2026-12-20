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
}

/** One surface: depth never selects a different blur, colour response or opacity. */
internal object MiniPlayerUnifiedMaterial {
    const val BlurDp = 4.5f
    const val RefractionDp = 7f
    const val EdgeDepthDp = 5.5f
    const val HighlightIntensity = .68f
    const val HighlightWidthDp = .7f
    const val HaloDp = 1.35f
    const val DarkOutline = .24f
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
}

/** Linear premultiplied blend weights preserve a constant backdrop, including alpha. */
internal fun demoGlassBlurWeights(mix: Float): Pair<Float, Float> {
    val amount = if (mix.isFinite()) mix.coerceIn(0f, 1f) else 0f
    return (1f - amount) to amount
}
