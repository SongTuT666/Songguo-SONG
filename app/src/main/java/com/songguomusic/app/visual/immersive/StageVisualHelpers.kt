package com.songguomusic.app.visual.immersive

import android.graphics.Bitmap
import android.opengl.GLES20
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.palette.graphics.Palette
import com.songguomusic.app.ui.glass.GlassAppearance
import com.songguomusic.app.ui.glass.GlassParameters
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

internal fun stageArtworkTint(sample: Bitmap?): Int {
    if (sample == null) return 0xFF5991AB.toInt()
    val swatches = Palette.from(sample).resizeBitmapArea(96 * 96).maximumColorCount(32)
        .clearFilters().generate().swatches
    return representativeArtworkColor(swatches.map { ArtworkSwatch(it.rgb, it.population) })
}

/** The GL thread receives an immutable, already-resolved Mini configuration. */
internal object StagePlaybackGlass {
    fun darkInk(p: GlassParameters?) = p?.appearance == GlassAppearance.LIGHT

    /** Packed uniforms stay within ES2's minimum fragment-uniform budget. */
    fun bind(p: GlassParameters, density: Float, uniform: (String) -> Int) {
        GLES20.glUniform4f(uniform("uMaterial"), 0f,
            if (p.appearance == GlassAppearance.LIGHT) 0f else 1f, p.opacity, 0f)
        GLES20.glUniform4f(uniform("uBlur"), p.blurDp * density, 0f, 0f, density)
        GLES20.glUniform4f(uniform("uEdge"), p.refractionDp * density, p.edgeDepthDp,
            p.highlightIntensity, p.highlightWidthDp)
        GLES20.glUniform2f(uniform("uDetail"), p.softGlowDp, p.darkOutline)
    }
}

/**
 * Analytic attack/release pulse on the real audio clock. The two exponential states
 * retain both the displayed response and its derivative when another hit arrives.
 * A hit adds a contribution; it never restarts or snaps the response to a new target.
 */
internal class StageTransientEnvelope(private val attackRate: Float, private val releaseRate: Float) {
    private var attack = 0f
    private var release = 0f
    private val peakTime = ln(attackRate / releaseRate) / (attackRate - releaseRate)
    private val normalization = 1f / (exp(-releaseRate * peakTime) - exp(-attackRate * peakTime))

    /** Smooth compression bounds dense rolls without a hard clipping discontinuity. */
    val value: Float get() = 1f - exp(-(release - attack).coerceAtLeast(0f) * 1.35f)

    fun advance(seconds: Float) {
        if (!seconds.isFinite() || seconds <= 0f) return
        attack *= exp(-attackRate * seconds)
        release *= exp(-releaseRate * seconds)
    }

    fun add(strength: Float, ageSeconds: Float) {
        if (!strength.isFinite() || strength <= 0f || !ageSeconds.isFinite() || ageSeconds < 0f) return
        val amount = strength.coerceAtMost(1f) * normalization / (1f + release * .35f)
        attack += amount * exp(-attackRate * ageSeconds)
        release += amount * exp(-releaseRate * ageSeconds)
    }

    fun reset() { attack = 0f; release = 0f }
}

/** A user font color replaces only foreground RGB; original glyph alpha stays authoritative. */
internal fun stageTextColor(original: Int, custom: Int?): Int =
    if (custom == null) original else (original and -0x1000000) or (custom and 0x00FFFFFF)

internal data class StageLyricTextureKey(val text: String, val translation: String?, val textColorArgb: Int?)

/** Shared by the renderer's front cache and the GL texture owner so neither can reuse old ink. */
internal data class StageCardTextureKey(
    val key: String, val title: String, val subtitle: String,
    val artwork: Bitmap?, val generation: Int, val width: Int, val darkInk: Boolean,
    val textColorArgb: Int?,
    val sourceMark: Bitmap? = null,
)

/** Auto retains the original artwork blend; a custom glyph already contains the selected RGB. */
internal fun stageLyricArtworkColorWeight(depth: Float, textColorArgb: Int?): Float =
    if (textColorArgb == null) 0.38f - min(depth, 1f) * 0.12f else 0f

/** Glow samples the glyph's alpha rather than RGB, so it needs its own selected color channel. */
internal fun stageLyricGlowChannel(artworkChannel: Float, textColorArgb: Int?, shift: Int): Float =
    if (textColorArgb == null) artworkChannel * 0.82f + 0.18f
    else ((textColorArgb ushr shift) and 0xFF) / 255f

/** One offscreen warm frame for an actual material change, never an audio/progress render loop. */
internal fun StageFrame.requiresMaterialWarmup(previous: StageFrame): Boolean =
    previous.songKey != songKey || previous.artworkTint != artworkTint ||
        !previous.lyrics.sameWindow(lyrics) || previous.shelfCards != shelfCards ||
        previous.shelfOpen != shelfOpen || previous.glassMaterialMode != glassMaterialMode ||
        previous.playbackLightTint != playbackLightTint || previous.displayDensity != displayDensity ||
        previous.playerGlassTint != playerGlassTint || previous.playingPlaylistKey != playingPlaylistKey ||
        previous.playbackGlassParameters != playbackGlassParameters || previous.textColorArgb != textColorArgb
