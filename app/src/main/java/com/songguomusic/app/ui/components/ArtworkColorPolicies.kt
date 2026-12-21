package com.songguomusic.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.util.artworkDisplayIdentity
import com.songguomusic.app.util.loadArtworkPalette
import com.songguomusic.app.util.loadArtworkStageTint
import com.songguomusic.app.util.peekCachedArtworkStageTint
import com.songguomusic.app.visual.immersive.ArtworkSwatch
import com.songguomusic.app.visual.immersive.artworkHsl
import java.io.File
import java.lang.ref.WeakReference
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlin.math.pow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 从封面生成适合浅色文字的深色玻璃底；失败时按 seed 返回稳定色。 */
@Composable
fun rememberArtworkGlassColor(artwork: Uri?, fallbackSeed: Any): Color {
    val context = LocalContext.current
    val identity = remember(artwork) { artwork?.toString()?.let(::artworkDisplayIdentity) }
    val cached = remember(identity) {
        artwork?.let(::peekCachedArtworkStageTint)?.let { deriveBarColor(listOf(Color(it))) }
    }
    var color by remember(identity, fallbackSeed) {
        mutableStateOf(cached ?: fallbackArtworkGlassColor(fallbackSeed))
    }
    if (cached != null) return cached
    LaunchedEffect(identity, fallbackSeed, artwork) {
        if (artwork == null) return@LaunchedEffect
        color = withContext(Dispatchers.IO) {
            try {
                loadArtworkStageTint(context, artwork)?.let { deriveBarColor(listOf(Color(it))) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: fallbackArtworkGlassColor(fallbackSeed)
        }
    }
    return color
}

private fun fallbackArtworkGlassColor(seed: Any): Color {
    val hue = ((seed.hashCode() and 0x7FFFFFFF) % 360).toFloat()
    return Color.hsv(hue, 0.48f, 0.24f)
}

internal val LocalPlaybackLight = compositionLocalOf { Color(0xFFE1E5EC) }

/** Prefer a substantial chromatic accent, not the backdrop's dominant neutral/low-light colour. */
internal fun artworkPlaybackAccent(swatches: List<ArtworkSwatch>): Color {
    val total = swatches.sumOf { it.population.coerceAtLeast(0) }.coerceAtLeast(1)
    val selected = swatches.filter {
        val hsl = artworkHsl(Color(it.argb))
        it.population >= maxOf(3, total / 50) && hsl[1] >= .25f && hsl[2] in .12f.. .85f
    }.maxByOrNull {
        val hsl = artworkHsl(Color(it.argb))
        it.population.toDouble().pow(.72) * hsl[1] * (1f - kotlin.math.abs(hsl[2] - .5f) * .4f)
    } ?: return Color(0xFFE1E5EC)
    val hsl = artworkHsl(Color(selected.argb))
    // Lift lightness directly to keep a coral/red accent red; mixing a dark background with white washes it out.
    return Color.hsl(hsl[0], hsl[1].coerceIn(.40f, .86f), .76f)
}

@Composable
internal fun rememberPlaybackArtworkAccent(uri: Uri?): Color {
    val context = LocalContext.current.applicationContext
    var lastAccent by remember { mutableStateOf(Color(0xFFE1E5EC)) }
    LaunchedEffect(uri) {
        if (uri != null) try {
            loadArtworkPalette(context, uri)?.let { palette ->
                lastAccent = artworkPlaybackAccent(palette.swatches.map { ArtworkSwatch(it.rgb, it.population) })
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the previous complete colour while artwork is unavailable. */ }
    }
    return animateColorAsState(lastAccent, LocalSongMotion.current.color(), label = "playbackArtworkAccent").value
}

// The source channels have exactly 256 values. Keep the original Double formula and
// arithmetic order, while avoiding repeated transfer-function powers for every sample.
private val artworkLinearSrgbChannels = DoubleArray(256) { component ->
    val channel = component / 255.0
    if (channel <= .04045) channel / 12.92 else ((channel + .055) / 1.055).pow(2.4)
}

/** A bounded artwork heuristic, not a measured text contrast or WCAG guarantee. */
internal fun artworkSampleLuminance(argb: Int): Float {
    fun linear(shift: Int): Double = artworkLinearSrgbChannels[(argb ushr shift) and 255]
    val alpha = (argb ushr 24) / 255.0
    return ((.2126 * linear(16) + .7152 * linear(8) + .0722 * linear(0)) * alpha).toFloat()
}

internal fun artworkBrightnessRisk(meanLuminance: Float): Float {
    if (!meanLuminance.isFinite()) return 0f
    return readabilitySmoothStep((meanLuminance - .18f) / (.60f - .18f))
}

/** Only the two layers actually on screen participate; a pending target has no input here. */
internal fun blendArtworkReadabilityRisk(outgoing: Float?, current: Float?, progress: Float): Float {
    val from = finiteReadabilityUnit(outgoing ?: 0f)
    val to = finiteReadabilityUnit(current ?: 0f)
    val p = finiteReadabilityUnit(progress)
    return when (p) {
        0f -> from
        1f -> to
        else -> (from + (to - from) * p).coerceIn(0f, 1f)
    }
}

/** Reuse existing gradient anchors: main end .07, information start .44, bottom 1. */
internal fun artworkControlWashAlpha(gradientAlpha: Float, risk: Float): Float {
    val alpha = finiteReadabilityUnit(gradientAlpha)
    val baseline = alpha * .16f
    val r = finiteReadabilityUnit(risk)
    if (r == 0f || alpha <= .07f) return baseline
    val protection = if (alpha <= .44f) {
        .70f * readabilitySmoothStep((alpha - .07f) / (.44f - .07f))
    } else {
        .70f + .18f * readabilitySmoothStep((alpha - .44f) / (1f - .44f))
    }
    val protectedAlpha = maxOf(baseline, protection).coerceAtMost(.88f)
    return when (r) {
        1f -> protectedAlpha
        else -> (baseline + (protectedAlpha - baseline) * r).coerceIn(0f, .88f)
    }
}

/** Static glyph support follows the live material and ink alpha, never a different cover's risk. */
internal fun artworkGlyphReadabilityAlpha(opacity: Float, inkAlpha: Float, inkLuminance: Float): Float {
    val strength = if (finiteReadabilityUnit(inkLuminance) >= .45f) .38f else .28f
    return strength * finiteReadabilityUnit(opacity) * finiteReadabilityUnit(inkAlpha)
}

private fun finiteReadabilityUnit(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

private fun readabilitySmoothStep(value: Float): Float {
    val p = finiteReadabilityUnit(value)
    return p * p * (3f - 2f * p)
}

/** Only the existing 72px lyrics texture; clear covers remain owned by Coil. */
internal class PlayerBackgroundPreviewCache(private val directory: File) {
    constructor(context: Context) : this(File(context.applicationContext.cacheDir, "player-background-preview-v1"))

    suspend fun read(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        guard.withLock {
            val file = file(uri)
            val previous = File(file.path + ".bak")
            val stored = if (file.isFile) file else previous
            if (!stored.isFile || stored.length() !in 1..MAX_BYTES) return@withLock null
            try {
                val target = AtomicFile(file)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                target.openRead().use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth !in 1..72 || bounds.outHeight !in 1..72) return@withLock null
                target.openRead().use { BitmapFactory.decodeStream(it) }
                    ?.also { file.setLastModified(System.currentTimeMillis()) }
            } catch (_: Exception) { null }
        }
    }

    suspend fun write(uri: Uri, background: Bitmap) = withContext(Dispatchers.IO) {
        if (background.isRecycled || background.width !in 1..72 || background.height !in 1..72) return@withContext
        guard.withLock {
            if (!directory.isDirectory && !directory.mkdirs()) return@withLock
            val target = AtomicFile(file(uri))
            var output: java.io.FileOutputStream? = null
            try {
                output = target.startWrite()
                check(background.compress(Bitmap.CompressFormat.PNG, 100, output))
                target.finishWrite(output)
                output = null
                directory.listFiles().orEmpty().filter { it.extension == "png" }
                    .sortedByDescending { it.lastModified() }.drop(2).forEach { it.delete() }
            } catch (_: Exception) {
                output?.let { target.failWrite(it) }
                // A derived preview never blocks or changes playback when disk is unavailable.
            }
        }
    }

    private fun file(uri: Uri): File {
        val key = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$key.png")
    }

    private companion object {
        val guard = Mutex()
        const val MAX_BYTES = 64 * 1024L
    }
}

/** Pixel facts only. This result never owns the artwork or its draw resources. */
internal data class PlayerArtworkAnalysis(val fullyOpaque: Boolean, val readabilityRisk: Float)

private data class PlayerArtworkAnalysisKey(
    val generationId: Int,
    val width: Int,
    val height: Int,
    val config: Bitmap.Config?,
    val hasAlpha: Boolean,
    val premultiplied: Boolean,
    val colorSpace: ColorSpace?,
)

private fun artworkAnalysisKey(bitmap: Bitmap): PlayerArtworkAnalysisKey? {
    if (bitmap.isRecycled) return null
    return PlayerArtworkAnalysisKey(bitmap.generationId, bitmap.width, bitmap.height,
        bitmap.config, bitmap.hasAlpha(), bitmap.isPremultiplied, bitmap.colorSpace)
}

/** One sequential preparation request owns this weak, single-entry memo. */
internal class PlayerArtworkAnalysisCache(
    private val analyzePixels: (Bitmap) -> PlayerArtworkAnalysis = ::analyzePlayerArtworkPixels,
) {
    private var source: WeakReference<Bitmap>? = null
    private var key: PlayerArtworkAnalysisKey? = null
    private var result: PlayerArtworkAnalysis? = null

    suspend fun analyze(bitmap: Bitmap): PlayerArtworkAnalysis {
        try {
            coroutineContext.ensureActive()
            val before = checkNotNull(artworkAnalysisKey(bitmap)) { "Artwork bitmap is recycled" }
            result?.let { cached ->
                if (source?.get() === bitmap && key == before) return cached
            }
            val computed = analyzePixels(bitmap)
            coroutineContext.ensureActive()
            val after = checkNotNull(artworkAnalysisKey(bitmap)) { "Artwork bitmap was recycled during analysis" }
            if (before == after) {
                source = WeakReference(bitmap)
                key = after
                result = computed
            } else clear()
            return computed
        } catch (failure: Throwable) {
            clear()
            throw failure
        }
    }

    private fun clear() {
        source = null
        key = null
        result = null
    }
}

/** The original opacity scan and readability calculation, kept in their original order. */
internal fun analyzePlayerArtworkPixels(bitmap: Bitmap): PlayerArtworkAnalysis =
    PlayerArtworkAnalysis(isFullyOpaqueArtworkBitmap(bitmap), sampleArtworkReadabilityRisk(bitmap))

/** Scan once off the UI thread; ARGB/hasAlpha metadata alone does not prove transparent pixels. */
private fun isFullyOpaqueArtworkBitmap(bitmap: Bitmap): Boolean {
    if (!bitmap.hasAlpha()) return true
    val row = IntArray(bitmap.width)
    for (y in 0 until bitmap.height) {
        bitmap.getPixels(row, 0, row.size, 0, y, bitmap.width, 1)
        if (row.any { it ushr 24 != 255 }) return false
    }
    return true
}

/** At most 32x32 reads on Default from the already-decoded software cover; no new bitmap/cache. */
private fun sampleArtworkReadabilityRisk(bitmap: Bitmap): Float {
    if (bitmap.isRecycled) return 0f
    val columns = minOf(32, bitmap.width)
    val rows = minOf(32, bitmap.height)
    if (columns <= 0 || rows <= 0) return 0f
    var total = 0.0
    var lower = 0.0
    var lowerCount = 0
    for (row in 0 until rows) {
        val y = ((row + .5f) * bitmap.height / rows).toInt().coerceIn(0, bitmap.height - 1)
        for (column in 0 until columns) {
            val x = ((column + .5f) * bitmap.width / columns).toInt().coerceIn(0, bitmap.width - 1)
            val luminance = artworkSampleLuminance(bitmap.getPixel(x, y)).toDouble()
            total += luminance
            // Lower edge pixels feed the existing reflected extension behind information.
            if (row >= rows * 3 / 4) { lower += luminance; lowerCount++ }
        }
    }
    return artworkBrightnessRisk(maxOf(total / (columns * rows), lower / lowerCount).toFloat())
}
