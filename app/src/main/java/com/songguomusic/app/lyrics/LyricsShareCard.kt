package com.songguomusic.app.lyrics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import coil3.toBitmap
import com.songguomusic.app.R
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricRubySpan
import com.songguomusic.app.data.model.LyricSubtitleMode
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.boxBlurArgb
import com.songguomusic.app.ui.screens.home.DailyPhotoSourceMark
import com.songguomusic.app.ui.screens.home.EditorialSerifTypefaces
import com.songguomusic.app.ui.screens.home.sampleDailyPhotoPaperLight
import com.songguomusic.app.util.CoverSaveCategory
import com.songguomusic.app.util.CoverSaveResult
import com.songguomusic.app.util.resolveOriginalCoverUri
import com.songguomusic.app.util.saveBitmapToAppPictures
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Three gallery-grade Lyrics & Cover Share Poster templates unified with 松果 SONG's craft:
 * - [LyricPosterStyle.PHOTO_PAPER]: 1:1 Daily Recommendation museum cotton photo paper print + 6-point cover bounce light + brushed gold-foil pinecone strip + embossed cream-paper medallion + literary Serif lyrics.
 * - [LyricPosterStyle.VINYL_SPEC]: Studio-lit album-infused darkroom + hero-scale tactile cardboard sleeve & 180g 12" LP + symmetrical collector typography.
 * - [LyricPosterStyle.MINIMAL_EDITORIAL]: Bright gallery-white typographic poster with delicate cover-tinted light veil, oversized serif lyrics, and clean magazine colophon.
 */
internal enum class LyricPosterStyle(val id: String, val label: String) {
    PHOTO_PAPER("photo_paper", "相纸歌片"),
    VINYL_SPEC("vinyl_spec", "黑胶唱片"),
    MINIMAL_EDITORIAL("minimal_editorial", "极简画报"),
}

internal data class LyricPosterRenderOptions(
    val song: Song?,
    val lines: List<LyricLine>,
    val style: LyricPosterStyle = LyricPosterStyle.PHOTO_PAPER,
    val includeSubtitle: Boolean = true,
    val subtitleMode: LyricSubtitleMode = LyricSubtitleMode.TRANSLATION,
    val hasTranslation: Boolean = true,
    val hasRomanization: Boolean = false,
    val paletteColors: List<Color> = emptyList(),
)

/** Backward-compatible 4-arg clipboard formatter (covered by UniversalWordLyricsTest). */
internal fun formatLyricsForClipboard(
    song: Song?,
    lines: List<LyricLine>,
    includeSubtitle: Boolean,
    roman: Boolean,
): String = formatLyricsForClipboard(
    song = song,
    lines = lines,
    includeSubtitle = includeSubtitle,
    subtitleMode = if (roman) LyricSubtitleMode.ROMANIZATION else LyricSubtitleMode.TRANSLATION,
    hasTranslation = true,
    hasRomanization = roman,
)

internal fun formatLyricsForClipboard(
    song: Song?,
    lines: List<LyricLine>,
    includeSubtitle: Boolean,
    subtitleMode: LyricSubtitleMode,
    hasTranslation: Boolean,
    hasRomanization: Boolean,
): String {
    if (lines.isEmpty()) return ""
    val body = buildString {
        lines.forEachIndexed { index, line ->
            if (index > 0) append('\n')
            append(line.text.trim())
            if (includeSubtitle) {
                val subs = line.playerSubtitles(
                    mode = subtitleMode,
                    hasTranslation = hasTranslation || !line.translation.isNullOrBlank(),
                    hasRomanization = hasRomanization || !line.romanization.isNullOrBlank(),
                )
                subs.romanization?.takeIf(String::isNotBlank)?.let {
                    append('\n')
                    append(it)
                }
                subs.translation?.takeIf(String::isNotBlank)?.let {
                    append('\n')
                    append(it)
                }
            }
        }
    }
    val title = song?.title?.trim().orEmpty()
    val artist = song?.displayArtist?.trim().orEmpty()
    if (title.isEmpty()) return body
    val credit = if (artist.isNotEmpty()) "——《$title》 $artist" else "——《$title》"
    return "$body\n\n$credit"
}

internal fun copyLyricsToClipboard(
    context: Context,
    song: Song?,
    lines: List<LyricLine>,
    includeSubtitle: Boolean,
    roman: Boolean,
): Boolean = copyLyricsToClipboard(
    context = context,
    song = song,
    lines = lines,
    includeSubtitle = includeSubtitle,
    subtitleMode = if (roman) LyricSubtitleMode.ROMANIZATION else LyricSubtitleMode.TRANSLATION,
    hasTranslation = true,
    hasRomanization = roman,
)

internal fun copyLyricsToClipboard(
    context: Context,
    song: Song?,
    lines: List<LyricLine>,
    includeSubtitle: Boolean,
    subtitleMode: LyricSubtitleMode,
    hasTranslation: Boolean,
    hasRomanization: Boolean,
): Boolean {
    val formatted = formatLyricsForClipboard(song, lines, includeSubtitle, subtitleMode, hasTranslation, hasRomanization)
    if (formatted.isBlank()) return false
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
    clipboard.setPrimaryClip(ClipData.newPlainText("松果 SONG 歌词", formatted))
    return true
}

/** Backward-compatible direct share helper. */
internal suspend fun shareLyricsCard(
    context: Context,
    song: Song?,
    lines: List<LyricLine>,
    includeSubtitle: Boolean,
    roman: Boolean,
    paletteColors: List<Color>,
): Boolean {
    val options = LyricPosterRenderOptions(
        song = song,
        lines = lines,
        style = LyricPosterStyle.PHOTO_PAPER,
        includeSubtitle = includeSubtitle,
        subtitleMode = if (roman) LyricSubtitleMode.ROMANIZATION else LyricSubtitleMode.TRANSLATION,
        hasTranslation = !roman,
        hasRomanization = roman,
        paletteColors = paletteColors,
    )
    val bitmap = renderLyricPosterBitmap(context, options) ?: return false
    return try {
        shareRenderedPosterBitmap(context, bitmap, song)
    } finally {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}

/**
 * Reusable cover artwork + 160px diffused light-field prepared once per open share sheet so
 * switching across all four poster styles renders instantaneously without disk reload or re-blur.
 */
internal class PosterRenderAssets(
    val cover: Bitmap?,
    val diffused: Bitmap?,
)

internal suspend fun preparePosterRenderAssets(
    context: Context,
    song: Song?,
): PosterRenderAssets {
    val appContext = context.applicationContext
    return withContext(Dispatchers.IO) {
        val cover = song?.albumArtUri?.let { loadShareArtworkBitmap(appContext, it) }
        val diffused = cover?.let { runCatching { createPosterDiffusionBitmap(it) }.getOrNull() }
        PosterRenderAssets(cover = cover, diffused = diffused)
    }
}

internal suspend fun renderLyricPosterBitmap(
    context: Context,
    options: LyricPosterRenderOptions,
    assets: PosterRenderAssets,
): Bitmap? {
    if (options.lines.isEmpty()) return null
    val appContext = context.applicationContext
    return withContext(Dispatchers.Default) {
        try {
            when (options.style) {
                LyricPosterStyle.PHOTO_PAPER -> renderPhotoPaperPoster(appContext, options, assets.cover)
                LyricPosterStyle.VINYL_SPEC -> renderVinylSpecPoster(appContext, options, assets.cover, assets.diffused)
                LyricPosterStyle.MINIMAL_EDITORIAL -> renderMinimalEditorialPoster(appContext, options, assets.cover)
            }
        } catch (_: Throwable) {
            null
        }
    }
}

internal suspend fun renderLyricPosterBitmap(
    context: Context,
    options: LyricPosterRenderOptions,
): Bitmap? {
    if (options.lines.isEmpty()) return null
    val assets = preparePosterRenderAssets(context, options.song)
    return try {
        renderLyricPosterBitmap(context, options, assets)
    } finally {
        assets.diffused?.let { if (!it.isRecycled) it.recycle() }
        assets.cover?.let { if (!it.isRecycled) it.recycle() }
    }
}

internal suspend fun shareRenderedPosterBitmap(
    context: Context,
    bitmap: Bitmap,
    song: Song?,
): Boolean {
    val appContext = context.applicationContext
    val shareFile = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(appContext.cacheDir, "lyric-shares").apply { mkdirs() }
            dir.listFiles()
                ?.sortedByDescending(File::lastModified)
                ?.drop(4)
                ?.forEach(File::delete)
            val file = File(dir, "song_lyric_${System.currentTimeMillis()}.png")
            val ok = FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 96, out).also { out.flush() }
            }
            if (!ok) {
                runCatching { file.delete() }
                return@runCatching null
            }
            file
        }.getOrNull()
    } ?: return false

    return withContext(Dispatchers.Main.immediate) {
        runCatching {
            val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.updates", shareFile)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                song?.title?.takeIf(String::isNotBlank)?.let { title ->
                    putExtra(Intent.EXTRA_TEXT, "《$title》 — ${song.displayArtist}")
                }
                clipData = ClipData.newRawUri("松果 SONG 歌词卡片", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "分享歌词卡片").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }
}

internal suspend fun saveRenderedPosterToGallery(
    context: Context,
    bitmap: Bitmap,
    song: Song?,
    style: LyricPosterStyle,
): Result<CoverSaveResult> {
    val baseTitle = buildString {
        append(song?.title?.takeIf(String::isNotBlank) ?: "歌词卡片")
        append("_")
        append(style.label)
    }
    return saveBitmapToAppPictures(
        context = context,
        bitmap = bitmap,
        title = baseTitle,
        category = CoverSaveCategory.LYRIC_CARD,
        format = Bitmap.CompressFormat.PNG,
    )
}

private suspend fun loadShareArtworkBitmap(context: Context, uri: Uri): Bitmap? {
    val loader = context.imageLoader
    val candidates = listOf(resolveOriginalCoverUri(uri), uri).distinct()
    for (target in candidates) {
        val bmp = try {
            val request = ImageRequest.Builder(context)
                .data(target)
                .size(Size(1024, 1024))
                .allowHardware(false)
                .build()
            val result = loader.execute(request) as? SuccessResult ?: continue
            result.image.toBitmap().copy(Bitmap.Config.ARGB_8888, false)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        if (bmp != null && bmp.width > 0 && bmp.height > 0) return bmp
    }
    return null
}

/**
 * Higher-resolution smooth artwork diffusion (160px wide, 3-pass radius 14 box blur) specifically
 * tuned for 1080px poster exports so gradients stay velvety without blocky 72px upscale artifacts.
 */
private fun createPosterDiffusionBitmap(source: Bitmap): Bitmap {
    val targetSide = 160
    val scale = targetSide.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1)
    val w = (source.width * scale).roundToInt().coerceAtLeast(2)
    val h = (source.height * scale).roundToInt().coerceAtLeast(2)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(out).drawBitmap(
        source,
        null,
        Rect(0, 0, w, h),
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
    )
    var pixels = IntArray(w * h)
    out.getPixels(pixels, 0, w, 0, 0, w, h)
    repeat(3) {
        pixels = boxBlurArgb(pixels, w, h, 14)
    }
    out.setPixels(pixels, 0, w, 0, 0, w, h)
    return out
}

/** Adaptive editorial font sizing so short quotes feel bold and multi-line selections stay airy. */
internal fun resolvePosterMainFontPx(lines: List<LyricLine>, baseScale: Float = 1f): Float {
    val shown = lines.take(8)
    val count = shown.size
    val totalChars = shown.sumOf { it.text.trim().length }
    val raw = when {
        count <= 2 && totalChars <= 36 -> 62f
        count <= 3 && totalChars <= 84 -> 55f
        count <= 5 && totalChars <= 155 -> 48f
        count <= 6 -> 44f
        else -> 40f
    }
    return raw * baseScale
}

/**
 * Bounds a cover color's perceived lightness into `[minLuma, maxLuma]` while preserving hue and
 * lifting weak saturation slightly so vibrant covers glow and bright white covers never wash out
 * pearl-white lyrics.
 */
internal fun tunePosterMeshColorRgb(
    r: Int,
    g: Int,
    b: Int,
    minLuma: Float,
    maxLuma: Float,
    saturationBoost: Float = 1.24f,
): Int {
    val rf = (r.coerceIn(0, 255)) / 255f
    val gf = (g.coerceIn(0, 255)) / 255f
    val bf = (b.coerceIn(0, 255)) / 255f
    val maxC = maxOf(rf, gf, bf)
    val minC = minOf(rf, gf, bf)
    val delta = maxC - minC
    var l = (maxC + minC) * 0.5f
    var s = if (delta < 1e-5f) 0f else delta / (1f - kotlin.math.abs(2f * l - 1f)).coerceAtLeast(1e-5f)
    val h = when {
        delta < 1e-5f -> 0f
        maxC == rf -> ((gf - bf) / delta) % 6f
        maxC == gf -> ((bf - rf) / delta) + 2f
        else -> ((rf - gf) / delta) + 4f
    }.let { raw -> ((raw * 60f) % 360f + 360f) % 360f }

    s = if (s > 0.05f) (s * saturationBoost).coerceIn(0.16f, 0.86f) else s
    l = l.coerceIn(minLuma, maxLuma)

    val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
    val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
    val m = l - c * 0.5f
    val (rr, gg, bb) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val outR = ((rr + m).coerceIn(0f, 1f) * 255f).roundToInt()
    val outG = ((gg + m).coerceIn(0f, 1f) * 255f).roundToInt()
    val outB = ((bb + m).coerceIn(0f, 1f) * 255f).roundToInt()
    return (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
}

private fun tunePosterMeshColor(
    argb: Int,
    minLuma: Float,
    maxLuma: Float,
    saturationBoost: Float = 1.24f,
): Int = tunePosterMeshColorRgb(
    r = (argb ushr 16) and 0xFF,
    g = (argb ushr 8) and 0xFF,
    b = argb and 0xFF,
    minLuma = minLuma,
    maxLuma = maxLuma,
    saturationBoost = saturationBoost,
)

private data class PosterColorTriad(
    val primary: Int,
    val secondary: Int,
    val highlight: Int,
)

private fun extractPosterTriad(
    cover: Bitmap?,
    paletteColors: List<Color>,
    minLuma: Float,
    maxLuma: Float,
    saturationBoost: Float = 1.26f,
): PosterColorTriad {
    val p0 = paletteColors.getOrNull(0)?.toArgb()
    val p1 = paletteColors.getOrNull(1)?.toArgb()
    val p2 = paletteColors.getOrNull(2)?.toArgb()
    val sampled = cover?.let(::sampleDailyPhotoPaperLight)
    fun quadColor(idx: Int): Int? {
        if (sampled == null || sampled.size < (idx + 1) * 3) return null
        val r = (sampled[idx * 3].coerceIn(0f, 1f) * 255f).roundToInt()
        val g = (sampled[idx * 3 + 1].coerceIn(0f, 1f) * 255f).roundToInt()
        val b = (sampled[idx * 3 + 2].coerceIn(0f, 1f) * 255f).roundToInt()
        return AndroidColor.rgb(r, g, b)
    }
    val rawPrimary = p0 ?: quadColor(0) ?: AndroidColor.rgb(54, 72, 86)
    val rawSecondary = p1 ?: quadColor(3) ?: darkenArgb(rawPrimary, 0.72f)
    val rawHighlight = p2 ?: quadColor(1) ?: blendArgb(rawPrimary, 0xFFFFE4C4.toInt(), 0.25f)
    return PosterColorTriad(
        primary = tunePosterMeshColor(rawPrimary, minLuma, maxLuma, saturationBoost),
        secondary = tunePosterMeshColor(rawSecondary, (minLuma * 0.75f).coerceAtLeast(0.10f), maxLuma * 0.85f, saturationBoost),
        highlight = tunePosterMeshColor(rawHighlight, (minLuma + 0.08f).coerceAtMost(0.55f), (maxLuma + 0.14f).coerceAtMost(0.68f), saturationBoost * 1.08f),
    )
}

private data class MeasuredLyricEntry(
    val line: LyricLine,
    val mainLayout: StaticLayout,
    val hasRuby: Boolean,
    val rubyTopPad: Float,
    val romanLayout: StaticLayout?,
    val transLayout: StaticLayout?,
    val totalHeight: Float,
)

private fun measureLyricEntries(
    options: LyricPosterRenderOptions,
    mainPaint: TextPaint,
    subPaint: TextPaint,
    romanPaint: TextPaint,
    textWidth: Int,
    lineGap: Float,
    subGap: Float,
    alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    lineSpacingMultiplier: Float = 1.32f,
): List<MeasuredLyricEntry> {
    return options.lines.take(8).map { line ->
        val hasRuby = line.rubySpans.isNotEmpty()
        val spacingMult = if (hasRuby) max(1.62f, lineSpacingMultiplier + 0.22f) else lineSpacingMultiplier
        val rubyTopPad = if (hasRuby) mainPaint.textSize * 0.48f else 0f
        val trimmed = line.text.trim()
        val mainLayout = StaticLayout.Builder
            .obtain(trimmed, 0, trimmed.length, mainPaint, textWidth)
            .setAlignment(alignment)
            .setLineSpacing(0f, spacingMult)
            .setIncludePad(false)
            .build()
        val subs = if (options.includeSubtitle) {
            line.playerSubtitles(
                mode = options.subtitleMode,
                hasTranslation = options.hasTranslation || !line.translation.isNullOrBlank(),
                hasRomanization = options.hasRomanization || !line.romanization.isNullOrBlank(),
            )
        } else {
            LyricSubtitles(null, null)
        }
        val romanLayout = subs.romanization?.takeIf(String::isNotBlank)?.let { text ->
            StaticLayout.Builder.obtain(text, 0, text.length, romanPaint, textWidth)
                .setAlignment(alignment)
                .setLineSpacing(0f, 1.24f)
                .setIncludePad(false)
                .build()
        }
        val transLayout = subs.translation?.takeIf(String::isNotBlank)?.let { text ->
            StaticLayout.Builder.obtain(text, 0, text.length, subPaint, textWidth)
                .setAlignment(alignment)
                .setLineSpacing(0f, 1.28f)
                .setIncludePad(false)
                .build()
        }
        var h = rubyTopPad + mainLayout.height.toFloat()
        if (romanLayout != null) h += subGap + romanLayout.height.toFloat()
        if (transLayout != null) h += subGap + transLayout.height.toFloat()
        h += lineGap
        MeasuredLyricEntry(line, mainLayout, hasRuby, rubyTopPad, romanLayout, transLayout, h)
    }
}

private fun drawLyricEntryWithRuby(
    canvas: Canvas,
    entry: MeasuredLyricEntry,
    leftX: Float,
    startY: Float,
    mainPaint: TextPaint,
    rubyPaint: TextPaint,
    subGap: Float,
): Float {
    var y = startY + entry.rubyTopPad
    canvas.save()
    canvas.translate(leftX, y)
    entry.mainLayout.draw(canvas)
    if (entry.hasRuby) {
        drawRubySpans(canvas, entry.mainLayout, entry.line.rubySpans, mainPaint.textSize, rubyPaint)
    }
    canvas.restore()
    y += entry.mainLayout.height.toFloat()
    entry.romanLayout?.let { layout ->
        y += subGap
        canvas.save()
        canvas.translate(leftX, y)
        layout.draw(canvas)
        canvas.restore()
        y += layout.height.toFloat()
    }
    entry.transLayout?.let { layout ->
        y += subGap
        canvas.save()
        canvas.translate(leftX, y)
        layout.draw(canvas)
        canvas.restore()
        y += layout.height.toFloat()
    }
    return y
}

private fun drawRubySpans(
    canvas: Canvas,
    layout: StaticLayout,
    spans: List<LyricRubySpan>,
    mainFontPx: Float,
    rubyPaint: TextPaint,
) {
    val textLen = layout.text.length
    if (textLen <= 0) return
    val layoutW = layout.width.toFloat()
    for (span in spans) {
        val start = span.startChar.coerceIn(0, textLen - 1)
        val end = span.endChar.coerceIn(start + 1, textLen)
        val row = layout.getLineForOffset(start)
        val rowEndOffset = layout.getLineEnd(row)
        val xStart = layout.getPrimaryHorizontal(start)
        val xEnd = if (end <= rowEndOffset) {
            if (end == rowEndOffset) layout.getLineRight(row) else layout.getPrimaryHorizontal(end)
        } else {
            layout.getLineRight(row)
        }
        val halfW = rubyPaint.measureText(span.text) * 0.5f
        val centerX = ((xStart + xEnd) * 0.5f).coerceIn(halfW, (layoutW - halfW).coerceAtLeast(halfW))
        val baseline = layout.getLineBaseline(row) - mainFontPx * 0.98f
        canvas.drawText(span.text, centerX, baseline, rubyPaint)
    }
}

// =================================================================================================
// Template 1: PHOTO PAPER (相纸歌片 — 1:1 复刻每日推荐博物馆棉纸歌片 + 选定歌词延展)
// =================================================================================================
private data class DailyPaperBounceLight(
    val xUnit: Float,
    val yUnit: Float,
    val radiusUnit: Float,
    val r: Int,
    val g: Int,
    val b: Int,
    val alpha: Float,
)

private fun sampleDailyPaperBounceLights(bitmap: Bitmap): List<DailyPaperBounceLight> {
    if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return emptyList()
    val side = min(bitmap.width, bitmap.height)
    val left = (bitmap.width - side) / 2
    val top = (bitmap.height - side) / 2
    fun edge(x: Float, y: Float, radiusUnit: Float): DailyPaperBounceLight {
        var red = 0f
        var green = 0f
        var blue = 0f
        var weight = 0f
        for (i in 0..5) {
            for (j in 0..5) {
                val u = x * 0.86f + (i + 0.5f) * (0.14f / 6f)
                val v = y * 0.86f + (j + 0.5f) * (0.14f / 6f)
                val px = (left + (side * u).toInt()).coerceIn(0, bitmap.width - 1)
                val py = (top + (side * v).toInt()).coerceIn(0, bitmap.height - 1)
                val pixel = bitmap.getPixel(px, py)
                val a = AndroidColor.alpha(pixel) / 255f
                weight += a
                red += (AndroidColor.red(pixel) / 255f) * a
                green += (AndroidColor.green(pixel) / 255f) * a
                blue += (AndroidColor.blue(pixel) / 255f) * a
            }
        }
        val denom = weight.coerceAtLeast(1f)
        fun dilute(c: Float): Int = ((0.51f + 0.49f * c / denom).coerceIn(0f, 1f) * 255f).roundToInt()
        return DailyPaperBounceLight(
            xUnit = 10f + 280f * x,
            yUnit = 10f + 280f * y,
            radiusUnit = radiusUnit,
            r = dilute(red),
            g = dilute(green),
            b = dilute(blue),
            alpha = (0.48f * weight / 36f).coerceIn(0f, 1f),
        )
    }
    return listOf(
        edge(0.23f, 0f, 113f),
        edge(0.77f, 0f, 113f),
        edge(0f, 0.5f, 157f),
        edge(1f, 0.5f, 157f),
        edge(0.23f, 1f, 130f),
        edge(0.77f, 1f, 130f),
    )
}

private fun drawDailyEmbossedPlayMedallion(
    context: Context,
    canvas: Canvas,
    cx: Float,
    cy: Float,
    radius: Float,
) {
    val contactX = cx + radius * 0.035f
    val contactY = cy + radius * 0.075f
    // 1. Warm contact shadow matching DailyPhotoFallback.embossedPaperKey
    canvas.drawCircle(
        contactX, contactY, radius * 1.20f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                contactX, contactY, radius * 1.20f,
                intArrayOf(0x494B3824, 0x2B4B3824, 0x004B3824),
                floatArrayOf(0.78f, 0.86f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    // 2. Cream bevel outer edge
    canvas.drawCircle(
        cx, cy, radius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx - radius, cy - radius, cx + radius, cy + radius,
                intArrayOf(0xFFFFFFFF.toInt(), 0xFFE2D8CC.toInt(), 0xFFBCAB94.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    val hairline = max(1.8f, radius * 0.022f)
    // 3. Pearlescent cotton-paper medallion face
    canvas.drawCircle(
        cx, cy, radius - hairline,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx - radius, cy - radius, cx + radius, cy + radius,
                intArrayOf(0xFFFFFEFA.toInt(), 0xECF6F4F0.toInt(), 0xE4E7DCCD.toInt(), 0xFFFFF8E9.toInt()),
                floatArrayOf(0.04f, 0.46f, 0.83f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    // 4. Upper-left soft paper sheen reflection
    val reflX = cx - 0.38f * radius
    val reflY = cy - 0.61f * radius
    canvas.drawCircle(
        cx, cy, radius - hairline,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                reflX, reflY, 0.92f * radius,
                intArrayOf(0xB3FFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    // 5. Delicate white inner rim hairline
    canvas.drawCircle(
        cx, cy, radius - 1.5f * hairline,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = hairline
            color = 0x77FFFFFF
        },
    )
    // 6. SoftLiquid rounded play glyph tinted with paperKeyInk (#253C38)
    val playBmp = runCatching {
        BitmapFactory.decodeResource(context.resources, R.drawable.soft_liquid_play)
    }.getOrNull()
    val glyphHalf = radius * 0.49f
    val optX = cx + radius * 0.042f
    val optY = cy + radius * 0.014f
    if (playBmp != null && !playBmp.isRecycled) {
        val dst = RectF(optX - glyphHalf, optY - glyphHalf, optX + glyphHalf, optY + glyphHalf)
        canvas.drawBitmap(
            playBmp,
            null,
            dst,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = PorterDuffColorFilter(0xFF253C38.toInt(), PorterDuff.Mode.SRC_IN)
            },
        )
        playBmp.recycle()
    } else {
        val tri = Path().apply {
            moveTo(optX - glyphHalf * 0.52f, optY - glyphHalf * 0.64f)
            lineTo(optX + glyphHalf * 0.66f, optY)
            lineTo(optX - glyphHalf * 0.52f, optY + glyphHalf * 0.64f)
            close()
        }
        canvas.drawPath(tri, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF253C38.toInt() })
    }
}

private fun renderPhotoPaperPoster(
    context: Context,
    options: LyricPosterRenderOptions,
    cover: Bitmap?,
): Bitmap {
    // 1:1 Daily Recommendation coordinate space: 300u wide mapped onto 1080px (1u = 3.6px)
    val width = 1080
    val u = width / 300f
    val photoMargin = 10f * u      // 36px crisp museum border
    val photoSize = 280f * u       // 1008x1008px photograph
    val leftPadX = 17f * u         // 61.2px editorial content alignment matching Daily Rec
    val textWidth = (266f * u).roundToInt()

    val mainSize = resolvePosterMainFontPx(options.lines, 0.96f)
    val mainPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1C2624.toInt()
        textSize = mainSize
        typeface = EditorialSerifTypefaces.regular
        letterSpacing = -0.004f
    }
    val rubyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC253C38.toInt()
        textSize = mainSize * 0.34f
        typeface = EditorialSerifTypefaces.bold
        textAlign = Paint.Align.CENTER
    }
    val romanPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB87A756A.toInt()
        textSize = (mainSize * 0.45f).coerceIn(21f, 25f)
        typeface = EditorialSerifTypefaces.regular
    }
    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDE666861.toInt()
        textSize = (mainSize * 0.55f).coerceIn(25f, 30f)
        typeface = EditorialSerifTypefaces.regular
    }

    val lineGap = (mainSize * 0.60f).coerceIn(24f, 34f)
    val subGap = 11f
    val entries = measureLyricEntries(
        options, mainPaint, subPaint, romanPaint, textWidth, lineGap, subGap,
        lineSpacingMultiplier = 1.38f,
    )
    val lyricsHeight = (entries.sumOf { it.totalHeight.toDouble() }.toFloat() - lineGap).coerceAtLeast(68f)

    // Upper 300u x 400u (1080 x 1440px) is the exact Daily Recommendation photo card;
    // below 399u sits a whisper hairline + the selected lyrics seamlessly on the same archival sheet.
    val dividerY = 399f * u
    val lyricsTopY = 415f * u
    val bottomPad = 26f * u // 93.6px archival bottom margin
    val naturalH = lyricsTopY + lyricsHeight + bottomPad
    val height = naturalH.roundToInt().coerceIn(1680, 3800)

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val coverRect = RectF(photoMargin, photoMargin, photoMargin + photoSize, photoMargin + photoSize)

    // 1. Exact Daily Recommendation warm archival cotton stock
    canvas.drawRect(
        0f, 0f, width.toFloat(), height.toFloat(),
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width * 0.42f, height.toFloat(),
                intArrayOf(0xFFFFFDF7.toInt(), 0xFFFCF9F1.toInt(), 0xFFF5F0E6.toInt()),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )

    // 2. Exact 6-point cover-edge bounce light clipped strictly outside the photograph
    val bounces = cover?.let(::sampleDailyPaperBounceLights).orEmpty()
    if (bounces.isNotEmpty()) {
        canvas.save()
        canvas.clipOutRect(coverRect)
        for (light in bounces) {
            val a0 = (light.alpha * 255f).roundToInt().coerceIn(0, 255)
            val a1 = (light.alpha * 0.39f * 255f).roundToInt().coerceIn(0, 255)
            if (a0 <= 0) continue
            val cx = light.xUnit * u
            val cy = light.yUnit * u
            val rad = light.radiusUnit * u
            canvas.drawRect(
                0f, 0f, width.toFloat(), height.toFloat(),
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        cx, cy, rad,
                        intArrayOf(
                            AndroidColor.argb(a0, light.r, light.g, light.b),
                            AndroidColor.argb(a1, light.r, light.g, light.b),
                            AndroidColor.argb(0, light.r, light.g, light.b),
                        ),
                        floatArrayOf(0f, 0.48f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
        }
        canvas.restore()
    }

    // 3. Exact Daily Recommendation warm cotton fiber grain
    val grainTile = buildPaperGrainTile(maxAlpha = 18)
    canvas.drawRect(
        0f, 0f, width.toFloat(), height.toFloat(),
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(grainTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        },
    )
    grainTile.recycle()

    // 4. Crisp thin-margin square photograph (10u margin, sharp 1.25u corners, 0x3290724B recess edge)
    val photoRadius = 1.25f * u
    drawRoundedCover(canvas, cover, coverRect, photoRadius, 0xFFDFD6C7.toInt())
    canvas.drawRoundRect(
        coverRect, photoRadius, photoRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x05FFF9EB },
    )
    canvas.drawRoundRect(
        coverRect, photoRadius, photoRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            color = 0x3290724B
        },
    )

    // 5. Exact Daily Recommendation brushed gold-foil pinecone + "S O N G" + hairline + date stamp
    val pineconeBmp = runCatching {
        BitmapFactory.decodeResource(context.resources, R.drawable.song_widget_pinecone_mark)
    }.getOrNull()
    val hasLogo = pineconeBmp != null && !pineconeBmp.isRecycled
    if (pineconeBmp != null && !pineconeBmp.isRecycled) {
        val alphaMask = runCatching { pineconeBmp.extractAlpha() }.getOrNull()
        val markDst = RectF(16f * u, 301f * u, 31f * u, 316f * u)
        val foilShader = LinearGradient(
            17f * u, 304f * u, 32f * u, 313f * u,
            intArrayOf(0xFF784A20.toInt(), 0xFFDBB268.toInt(), 0xFF805020.toInt()),
            floatArrayOf(0f, 0.53f, 1f),
            Shader.TileMode.CLAMP,
        )
        if (alphaMask != null) {
            canvas.drawBitmap(alphaMask, null, markDst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                shader = foilShader
            })
            alphaMask.recycle()
        } else {
            val layer = canvas.saveLayer(14f * u, 298f * u, 36f * u, 320f * u, null)
            canvas.drawBitmap(pineconeBmp, null, markDst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            canvas.drawRect(
                15f * u, 299f * u, 34f * u, 318f * u,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = android.graphics.PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                    shader = foilShader
                },
            )
            canvas.restoreToCount(layer)
        }
        pineconeBmp.recycle()
    }

    val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF866337.toInt()
        textSize = 8.8f * u
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    var brandCursorX = if (hasLogo) 38f * u else 17f * u
    for (ch in "SONG") {
        val s = ch.toString()
        canvas.drawText(s, brandCursorX, 311.7f * u, brandPaint)
        brandCursorX += brandPaint.measureText(s) + 2.1f * u
    }

    val dateTag = SimpleDateFormat("yyyy.MM.dd", Locale.US).format(Date())
    val datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF866337.toInt()
        textSize = 9.8f * u
        typeface = EditorialSerifTypefaces.regular
    }
    val dateRightX = 282f * u - datePaint.measureText(dateTag)
    canvas.drawText(dateTag, dateRightX, 312f * u, datePaint)

    if (dateRightX - brandCursorX - 18f * u > 4f) {
        canvas.drawRect(
            brandCursorX + 8f * u,
            308.1f * u,
            dateRightX - 10f * u,
            308.72f * u,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x94A57839.toInt() },
        )
    }

    // 6. Exact Daily Recommendation Song Title + Artist · Duration + Source Mark + Embossed Medallion
    val metaLimit = 195f * u
    val rawTitle = options.song?.title?.replace(Regex("\\s+"), " ")?.trim().orEmpty().ifEmpty { "松果 SONG" }
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1C2624.toInt()
        textSize = 25f * u
        typeface = EditorialSerifTypefaces.regular
        letterSpacing = -0.014f
    }
    val rawTitleWidth = max(1f, titlePaint.measureText(rawTitle))
    val fittedSingleSize = min(25f * u, 25f * u * metaLimit / rawTitleWidth * 1.04f)
    val singleLineTitle = fittedSingleSize >= 19.6f * u
    if (singleLineTitle) {
        titlePaint.textSize = fittedSingleSize
        val actualW = titlePaint.measureText(rawTitle)
        if (actualW > metaLimit) {
            titlePaint.textScaleX = (metaLimit / actualW).coerceIn(0.72f, 1f)
        }
        canvas.drawText(rawTitle, leftPadX, 350f * u, titlePaint)
        titlePaint.textScaleX = 1f
    } else {
        var multiLayout: StaticLayout? = null
        for (szU in listOf(19.5f, 18.2f, 17.0f)) {
            titlePaint.textSize = szU * u
            val candidate = StaticLayout.Builder.obtain(rawTitle, 0, rawTitle.length, titlePaint, metaLimit.roundToInt())
                .setMaxLines(2)
                .setEllipsize(android.text.TextUtils.TruncateAt.END)
                .setIncludePad(false)
                .setLineSpacing(0f, 1.08f)
                .build()
            multiLayout = candidate
            val last = candidate.lineCount - 1
            if (candidate.getEllipsisCount(last) == 0 && candidate.getLineEnd(last) == rawTitle.length) break
        }
        if (multiLayout != null) {
            val titleTop = 344f * u - multiLayout.height * 0.5f
            canvas.save()
            canvas.translate(leftPadX, titleTop)
            multiLayout.draw(canvas)
            canvas.restore()
        }
    }

    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF666861.toInt()
        textSize = 13f * u
        typeface = Typeface.SANS_SERIF
    }
    val durationSec = (options.song?.durationMs ?: 0L) / 1000L
    val timeText = if (durationSec > 0L) {
        val mins = durationSec / 60L
        val secs = (durationSec % 60L).toString().padStart(2, '0')
        "  ·  $mins:$secs"
    } else ""
    val sourceMarkBmp = options.song?.let { song ->
        runCatching { DailyPhotoSourceMark.forSong(song).bitmap(context.resources) }.getOrNull()
    }
    val sourceSlotW = if (sourceMarkBmp != null && !sourceMarkBmp.isRecycled) 21f * u else 0f
    val artistAvailW = max(120f, metaLimit - artistPaint.measureText(timeText) - sourceSlotW)
    val cleanArtist = options.song?.displayArtist?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
    val artistLine = if (cleanArtist.isNotEmpty()) {
        ellipsizeSingleLine(cleanArtist, artistPaint, artistAvailW) + timeText
    } else {
        timeText.trimStart(' ', '·')
    }
    val artistBaseline = if (singleLineTitle) 374f * u else 381f * u
    if (artistLine.isNotEmpty()) {
        canvas.drawText(artistLine, leftPadX, artistBaseline, artistPaint)
    }
    if (sourceMarkBmp != null && !sourceMarkBmp.isRecycled) {
        val markX = leftPadX + (if (artistLine.isNotEmpty()) artistPaint.measureText(artistLine) + 6f * u else 0f)
        canvas.drawBitmap(
            sourceMarkBmp,
            null,
            RectF(markX, artistBaseline - 12.5f * u, markX + 15f * u, artistBaseline + 2.5f * u),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
    }

    // Exact Daily Recommendation embossed cream-paper circular relief medallion on the right
    drawDailyEmbossedPlayMedallion(
        context = context,
        canvas = canvas,
        cx = 258f * u,
        cy = 357f * u,
        radius = 21.5f * u,
    )

    // 7. Whisper-delicate gold divider + Selected Lyrics seamlessly continuing on the same cotton sheet
    canvas.drawLine(
        leftPadX,
        dividerY,
        283f * u,
        dividerY,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 1.6f
            shader = LinearGradient(
                leftPadX, dividerY, 283f * u, dividerY,
                intArrayOf(0x1EA57839, 0x5EA57839, 0x1EA57839),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )

    var y = lyricsTopY
    val lyricsBottomLimit = height - bottomPad + 16f
    canvas.save()
    canvas.clipRect(leftPadX - 4f, y - 34f, width - leftPadX + 4f, max(y + 100f, lyricsBottomLimit))
    for (entry in entries) {
        y = drawLyricEntryWithRuby(canvas, entry, leftPadX, y, mainPaint, rubyPaint, subGap)
        y += lineGap
    }
    canvas.restore()

    // 8. Crisp museum archival sheet edge bevel matching DailyPhotoFallback's 0.5dp border
    canvas.drawRect(
        0.9f, 0.9f, width - 0.9f, height - 0.9f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            color = 0x3376613A
        },
    )

    return bitmap
}

// =================================================================================================
// Template 3: VINYL COLLECTOR (黑胶唱片 — 暗房柔光典藏封套 + 12寸微纹炫彩黑胶 + 居中画册轴线)
// =================================================================================================
private fun renderVinylSpecPoster(
    context: Context,
    options: LyricPosterRenderOptions,
    cover: Bitmap?,
    diffused: Bitmap?,
): Bitmap {
    val width = 1080
    val padX = 84f
    val padTop = 86f
    val padBottom = 74f
    val textWidth = (width - padX * 2f).toInt()

    val mainSize = resolvePosterMainFontPx(options.lines, 0.96f)
    val mainPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF7F3EA.toInt()
        textSize = mainSize
        typeface = EditorialSerifTypefaces.regular
        letterSpacing = -0.005f
    }
    val rubyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD0F5F0E4.toInt()
        textSize = mainSize * 0.34f
        typeface = EditorialSerifTypefaces.bold
        textAlign = Paint.Align.CENTER
    }
    val romanPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xA8CFC9BC.toInt()
        textSize = (mainSize * 0.46f).coerceIn(21f, 25f)
        typeface = EditorialSerifTypefaces.regular
    }
    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xC8E1DACB.toInt()
        textSize = (mainSize * 0.56f).coerceIn(25f, 30f)
        typeface = EditorialSerifTypefaces.regular
    }

    val lineGap = (mainSize * 0.62f).coerceIn(24f, 34f)
    val subGap = 10f
    val entries = measureLyricEntries(
        options, mainPaint, subPaint, romanPaint, textWidth, lineGap, subGap,
        alignment = Layout.Alignment.ALIGN_CENTER,
        lineSpacingMultiplier = 1.36f,
    )
    val lyricsHeight = (entries.sumOf { it.totalHeight.toDouble() }.toFloat() - lineGap).coerceAtLeast(70f)

    val sleeveSize = 452f
    val titleBlockH = 124f
    val ornamentH = 42f
    val footerH = 44f
    val naturalH = padTop + sleeveSize + 52f + titleBlockH + ornamentH + 42f + lyricsHeight + 76f + footerH + padBottom
    val height = naturalH.roundToInt().coerceIn(1300, 3600)

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    // 1. Moody studio darkroom infused with real album hue (rich velvet depth, never flat dead black)
    val triad = extractPosterTriad(
        cover = cover,
        paletteColors = options.paletteColors,
        minLuma = 0.16f,
        maxLuma = 0.34f,
        saturationBoost = 1.25f,
    )
    val darkTop = blendArgb(0xFF171615.toInt(), triad.primary, 0.30f)
    val darkBot = blendArgb(0xFF0E0E10.toInt(), triad.secondary, 0.22f)
    canvas.drawRect(
        0f, 0f, width.toFloat(), height.toFloat(),
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, width * 0.4f, height.toFloat(), darkTop, darkBot, Shader.TileMode.CLAMP)
        },
    )
    if (diffused != null && !diffused.isRecycled) {
        drawScaledCoverBackground(canvas, diffused, width.toFloat(), height.toFloat(), alpha = 108, saturation = 1.22f)
    }
    // Overhead warm studio halo behind the vinyl & sleeve, fading to rich darkroom vignette at edges
    val stageCy = padTop + sleeveSize * 0.50f
    canvas.drawRect(
        0f, 0f, width.toFloat(), height.toFloat(),
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                width * 0.50f, stageCy, height * 0.72f,
                intArrayOf(
                    withAlpha(triad.highlight, 42),
                    AndroidColor.argb(122, 13, 12, 12),
                    AndroidColor.argb(218, 10, 10, 11),
                ),
                floatArrayOf(0f, 0.46f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    drawSubtleGrain(canvas, RectF(0f, 0f, width.toFloat(), height.toFloat()), alphaMax = 6)

    // 2. Photorealistic 12" 180g Vinyl Record Emerging from Die-Cut Cardboard Jacket
    val discRadius = sleeveSize * 0.484f
    val discProtrusion = discRadius * 1.18f
    val compositeWidth = sleeveSize + discProtrusion
    val sleeveLeft = (width - compositeWidth) * 0.5f
    val sleeveTop = padTop + 4f
    val sleeveRect = RectF(sleeveLeft, sleeveTop, sleeveLeft + sleeveSize, sleeveTop + sleeveSize)
    val discCx = sleeveRect.right + discProtrusion - discRadius
    val discCy = sleeveRect.centerY()

    drawPhotorealisticVinylDisc(
        canvas = canvas,
        cover = cover,
        discCx = discCx,
        discCy = discCy,
        discRadius = discRadius,
        sleeveRight = sleeveRect.right,
        sleeveTop = sleeveRect.top,
        sleeveBottom = sleeveRect.bottom,
        fallbackColor = withAlpha(triad.primary, 235),
        holeBgColor = darkTop,
    )

    drawPhysicalCardboardSleeve(
        canvas = canvas,
        cover = cover,
        sleeveRect = sleeveRect,
        fallbackColor = withAlpha(triad.primary, 225),
    )

    // 3. Symmetrical Centered Title, Artist & Champagne-Gold Ornament
    var y = sleeveRect.bottom + 54f
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFAF6EE.toInt()
        textSize = 44f
        typeface = EditorialSerifTypefaces.bold
        textAlign = Paint.Align.CENTER
    }
    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB8E2DACB.toInt()
        textSize = 26f
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.04f
    }
    val titleText = options.song?.title?.takeIf(String::isNotBlank) ?: "松果 SONG"
    val artistText = buildList {
        options.song?.displayArtist?.takeIf(String::isNotBlank)?.let(::add)
        options.song?.album?.takeIf { it.isNotBlank() && it != Song.UNKNOWN_ALBUM }?.let(::add)
    }.joinToString(" · ")
    canvas.drawText(ellipsizeSingleLine(titleText, titlePaint, width - padX * 2f), width * 0.5f, y + 38f, titlePaint)
    y += 56f
    if (artistText.isNotEmpty()) {
        canvas.drawText(ellipsizeSingleLine(artistText, artistPaint, width - padX * 2f), width * 0.5f, y + 26f, artistPaint)
        y += 46f
    }
    // Delicate champagne-gold tapered ornament rule
    val ruleY = y + 24f
    val ruleHalfW = 240f
    canvas.drawLine(
        width * 0.5f - ruleHalfW, ruleY, width * 0.5f - 18f, ruleY,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 1.3f
            shader = LinearGradient(
                width * 0.5f - ruleHalfW, ruleY, width * 0.5f - 18f, ruleY,
                intArrayOf(0x00E4CCA0, 0x8CE4CCA0.toInt()),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    canvas.drawLine(
        width * 0.5f + 18f, ruleY, width * 0.5f + ruleHalfW, ruleY,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 1.3f
            shader = LinearGradient(
                width * 0.5f + 18f, ruleY, width * 0.5f + ruleHalfW, ruleY,
                intArrayOf(0x8CE4CCA0.toInt(), 0x00E4CCA0),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    val diamond = Path().apply {
        moveTo(width * 0.5f, ruleY - 5f)
        lineTo(width * 0.5f + 5f, ruleY)
        lineTo(width * 0.5f, ruleY + 5f)
        lineTo(width * 0.5f - 5f, ruleY)
        close()
    }
    canvas.drawPath(diamond, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xBCE4CCA0.toInt() })
    y = ruleY + 52f

    // 4. Centered Literary Lyrics (unified symmetry with the vinyl showcase — zero clunky vertical bar!)
    val footerTop = height - padBottom - footerH
    val lyricsBottomLimit = footerTop - 26f
    val extraLead = ((lyricsBottomLimit - y - lyricsHeight) * 0.40f).coerceAtLeast(0f)
    y += extraLead
    canvas.save()
    canvas.clipRect(padX - 6f, y - 34f, width - padX + 6f, max(y + 100f, lyricsBottomLimit))
    for (entry in entries) {
        y = drawLyricEntryWithRuby(canvas, entry, padX, y, mainPaint, rubyPaint, subGap)
        y += lineGap
    }
    canvas.restore()

    // 5. Collector Edition Colophon Footer
    val footerBaseline = height - padBottom - 4f
    drawPineconeBrandSignature(
        context = context,
        canvas = canvas,
        leftX = padX,
        baselineY = footerBaseline,
        markSize = 27f,
        textSize = 21f,
        tintColor = 0xC4E7D8B9.toInt(),
        metallicGold = false,
        label = "松果 SONG",
    )
    val rpmPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x8CE3D2B2.toInt()
        textSize = 20f
        letterSpacing = 0.14f
    }
    val rpmLabel = "33⅓ RPM · STEREO"
    canvas.drawText(rpmLabel, width - padX - rpmPaint.measureText(rpmLabel), footerBaseline, rpmPaint)

    return bitmap
}

/**
 * Renders a studio-lit 12" 180g audiophile LP record:
 * - Deep piano-gloss obsidian PVC body with raised beveled grooveguard outer lip
 * - Four distinct track bands with organic modulated micro-groove density & mirror-black rill gaps
 * - Annular-clipped anisotropic bow-tie specular wedges (primary key light + softer bounce fill)
 *   with micro-diffraction warm/cool fringes strictly across the V-grooved playing surface
 * - Mirror-gloss dead-wax run-out area with wide-spaced spiral run-out & locked groove
 * - Matte printed paper center label with authentic 3D hydraulic stamper press-ring indentation
 *   and accurate 7.2mm punched spindle hole (zero cartoon brass ring)
 * - Directional cast pocket shadow where the record emerges from inside the cardboard jacket
 */
private fun drawPhotorealisticVinylDisc(
    canvas: Canvas,
    cover: Bitmap?,
    discCx: Float,
    discCy: Float,
    discRadius: Float,
    sleeveRight: Float,
    sleeveTop: Float,
    sleeveBottom: Float,
    fallbackColor: Int,
    holeBgColor: Int,
) {
    // 1. Grounded studio drop shadow + tight lower-right contact shadow
    canvas.drawCircle(
        discCx + 10f, discCy + 22f, discRadius + 24f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                discCx + 10f, discCy + 22f, discRadius + 24f,
                intArrayOf(
                    AndroidColor.argb(176, 0, 0, 0),
                    AndroidColor.argb(96, 0, 0, 0),
                    AndroidColor.argb(0, 0, 0, 0),
                ),
                floatArrayOf(0.68f, 0.86f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )

    val discClipPath = Path().apply { addCircle(discCx, discCy, discRadius, Path.Direction.CW) }
    val deadWaxOuterR = discRadius * 0.455f
    val grooveOuterR = discRadius * 0.962f
    val labelRadius = discRadius * 0.332f

    canvas.save()
    canvas.clipPath(discClipPath)

    // 2. Deep jet-black 180g obsidian PVC base (real vinyl is dark mirror-gloss black, not flat grey)
    canvas.drawCircle(
        discCx, discCy, discRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                discCx, discCy, discRadius,
                intArrayOf(
                    0xFF0A0A0D.toInt(),
                    0xFF050507.toInt(), // glossy dead-wax depth
                    0xFF101115.toInt(), // grooved zone slight diffuse scatter
                    0xFF0A0B0E.toInt(),
                    0xFF141519.toInt(), // outer raised grooveguard lip
                    0xFF050507.toInt(),
                ),
                floatArrayOf(0f, 0.44f, 0.48f, 0.93f, 0.975f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )

    // 3. Four organic track bands with subtly varying groove modulation + 3 glossy black track-gap rills
    val rill1 = discRadius * 0.585f
    val rill2 = discRadius * 0.725f
    val rill3 = discRadius * 0.855f
    val rillHalfW = 4.2f
    val bandTonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    // Subtle band-level diffuse tone difference (loud vs quiet tracks on a real pressed LP)
    val bandSpecs = arrayOf(
        Triple(deadWaxOuterR + 4f, rill1 - rillHalfW, 11),
        Triple(rill1 + rillHalfW, rill2 - rillHalfW, 18),
        Triple(rill2 + rillHalfW, rill3 - rillHalfW, 13),
        Triple(rill3 + rillHalfW, grooveOuterR - 2f, 20),
    )
    for ((innerB, outerB, bandAlpha) in bandSpecs) {
        val midR = (innerB + outerB) * 0.5f
        bandTonePaint.strokeWidth = (outerB - innerB).coerceAtLeast(1f)
        bandTonePaint.color = AndroidColor.argb(bandAlpha, 210, 214, 224)
        canvas.drawCircle(discCx, discCy, midR, bandTonePaint)
    }

    // Fine organic micro-grooves (~1.9px spacing) with per-groove modulated brightness
    val grooveRng = Random(33)
    val microGroovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    var r = deadWaxOuterR + 3.5f
    while (r < grooveOuterR - 2.5f) {
        val inRill = kotlin.math.abs(r - rill1) <= rillHalfW ||
            kotlin.math.abs(r - rill2) <= rillHalfW ||
            kotlin.math.abs(r - rill3) <= rillHalfW
        if (!inRill) {
            val isBrightEdge = grooveRng.nextFloat() > 0.42f
            val alpha = if (isBrightEdge) grooveRng.nextInt(10, 29) else grooveRng.nextInt(6, 16)
            microGroovePaint.strokeWidth = if (isBrightEdge) 0.75f else 0.95f
            microGroovePaint.color = if (isBrightEdge) {
                AndroidColor.argb(alpha, 255, 250, 240)
            } else {
                AndroidColor.argb(alpha, 0, 0, 0)
            }
            canvas.drawCircle(discCx, discCy, r, microGroovePaint)
        }
        r += 1.95f
    }

    // Mirror-smooth dark track-separator rills with razor-fine shoulder catchlights
    val rillDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = rillHalfW * 1.75f
        color = 0xE6040406.toInt()
    }
    val rillShoulderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f
        color = AndroidColor.argb(26, 255, 248, 236)
    }
    for (rillR in floatArrayOf(rill1, rill2, rill3)) {
        canvas.drawCircle(discCx, discCy, rillR, rillDarkPaint)
        canvas.drawCircle(discCx, discCy, rillR + rillHalfW * 0.9f, rillShoulderPaint)
    }

    // 4. Signature Anisotropic Bow-Tie Light Sheen clipped STRICTLY to the grooved playing annulus
    val grooveAnnulus = Path().apply {
        addCircle(discCx, discCy, grooveOuterR, Path.Direction.CW)
        op(Path().apply { addCircle(discCx, discCy, deadWaxOuterR, Path.Direction.CW) }, Path.Op.DIFFERENCE)
    }
    canvas.save()
    canvas.clipPath(grooveAnnulus)
    // Pass 1: Broad anisotropic studio softbox sheen (key upper-right ~1:30 + softer warm bounce ~4:30)
    canvas.drawCircle(
        discCx, discCy, grooveOuterR,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = SweepGradient(
                discCx, discCy,
                intArrayOf(
                    AndroidColor.argb(0, 255, 250, 240),   // 0.00 (3:00 deep obsidian valley)
                    AndroidColor.argb(22, 215, 228, 255),  // 0.06 cool micro-diffraction edge
                    AndroidColor.argb(88, 255, 247, 230),  // 0.125 (4:30 warm studio fill lobe)
                    AndroidColor.argb(26, 255, 224, 185),  // 0.18 warm gold fringe
                    AndroidColor.argb(0, 255, 250, 240),   // 0.25 (6:00 shadow)
                    AndroidColor.argb(0, 255, 250, 240),   // 0.30
                    AndroidColor.argb(72, 255, 248, 235),  // 0.375 (7:30 opposing key lobe)
                    AndroidColor.argb(0, 255, 250, 240),   // 0.46
                    AndroidColor.argb(0, 255, 250, 240),   // 0.74 (12:00 shadow)
                    AndroidColor.argb(28, 198, 224, 255),  // 0.80 cool prism edge
                    AndroidColor.argb(148, 255, 252, 245), // 0.865 (1:25 bright anisotropic key wedge)
                    AndroidColor.argb(34, 255, 222, 182),  // 0.925 warm amber prism edge
                    AndroidColor.argb(0, 255, 250, 240),   // 1.00 (3:00 valley)
                ),
                floatArrayOf(0.00f, 0.06f, 0.125f, 0.18f, 0.25f, 0.30f, 0.375f, 0.46f, 0.74f, 0.80f, 0.865f, 0.925f, 1.00f),
            )
        },
    )
    // Pass 2: Crisp narrow specular highlight spine inside the primary 1:25 & secondary 4:30 wedges
    canvas.drawCircle(
        discCx, discCy, grooveOuterR,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = SweepGradient(
                discCx, discCy,
                intArrayOf(
                    AndroidColor.argb(0, 255, 255, 255),
                    AndroidColor.argb(0, 255, 255, 255),
                    AndroidColor.argb(54, 255, 252, 244),
                    AndroidColor.argb(0, 255, 255, 255),
                    AndroidColor.argb(0, 255, 255, 255),
                    AndroidColor.argb(102, 255, 254, 250),
                    AndroidColor.argb(0, 255, 255, 255),
                    AndroidColor.argb(0, 255, 255, 255),
                ),
                floatArrayOf(0.00f, 0.105f, 0.125f, 0.145f, 0.840f, 0.865f, 0.890f, 1.00f),
            )
        },
    )
    // Re-etch ultra-fine dark micro-rings over the sheen so specular light shatters across individual grooves
    var sg = deadWaxOuterR + 4.5f
    val sheenGrooveCut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.7f
        color = AndroidColor.argb(38, 4, 4, 6)
    }
    while (sg < grooveOuterR - 2f) {
        canvas.drawCircle(discCx, discCy, sg, sheenGrooveCut)
        sg += 3.1f
    }
    // Keep the 3 track-gap rills deep glassy obsidian even across the highlight wedges (signature real-LP cue!)
    for (rillR in floatArrayOf(rill1, rill2, rill3)) {
        canvas.drawCircle(
            discCx, discCy, rillR,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = rillHalfW * 1.45f
                color = 0xAA050507.toInt()
            },
        )
    }
    canvas.restore()

    // 5. Mirror-Gloss Dead-Wax (Run-Out Zone) + Wide Run-Out Spiral & Locked Inner Groove
    canvas.drawCircle(
        discCx, discCy, deadWaxOuterR,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                discCx, discCy, deadWaxOuterR,
                intArrayOf(0xFF0A0A0D.toInt(), 0xFF050507.toInt(), 0xFF0B0B0E.toInt()),
                floatArrayOf(0.72f, 0.88f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    // Soft glassy mirror sweep on the ungrooved dead-wax (subtler & broader than grooved bow-tie)
    canvas.save()
    canvas.clipPath(Path().apply { addCircle(discCx, discCy, deadWaxOuterR, Path.Direction.CW) })
    canvas.drawCircle(
        discCx, discCy, deadWaxOuterR,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = SweepGradient(
                discCx, discCy,
                intArrayOf(
                    AndroidColor.argb(0, 255, 250, 240),
                    AndroidColor.argb(26, 255, 248, 236),
                    AndroidColor.argb(0, 255, 250, 240),
                    AndroidColor.argb(0, 255, 250, 240),
                    AndroidColor.argb(44, 255, 252, 245),
                    AndroidColor.argb(0, 255, 250, 240),
                ),
                floatArrayOf(0.00f, 0.13f, 0.24f, 0.76f, 0.865f, 0.98f),
            )
        },
    )
    canvas.restore()
    // Subtle wide-spaced run-out groove + inner locked groove
    canvas.drawCircle(
        discCx, discCy, discRadius * 0.415f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 0.8f; color = AndroidColor.argb(24, 255, 250, 240)
        },
    )
    canvas.drawCircle(
        discCx, discCy, discRadius * 0.370f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 0.9f; color = AndroidColor.argb(30, 255, 250, 240)
        },
    )
    // Raised glossy PVC shoulder stepping up to the center paper label
    canvas.drawCircle(
        discCx, discCy, labelRadius + 2.2f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.4f; color = AndroidColor.argb(66, 0, 0, 0)
        },
    )

    // 6. Raised Glossy Outer Lead-In Grooveguard Bevel Rim
    canvas.drawCircle(
        discCx, discCy, grooveOuterR,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.4f; color = AndroidColor.argb(38, 255, 250, 240)
        },
    )
    canvas.drawCircle(
        discCx, discCy, discRadius - 2.4f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
            shader = LinearGradient(
                discCx - discRadius * 0.4f, discCy - discRadius,
                discCx + discRadius * 0.8f, discCy + discRadius,
                intArrayOf(
                    AndroidColor.argb(106, 255, 252, 246),
                    AndroidColor.argb(24, 255, 250, 240),
                    AndroidColor.argb(64, 255, 248, 236),
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )

    // 7. Authentic Matte-Paper Center Record Label with 3D Hydraulic Stamper Press-Ring
    drawRoundedCover(
        canvas, cover,
        RectF(discCx - labelRadius, discCy - labelRadius, discCx + labelRadius, discCy + labelRadius),
        labelRadius, fallbackColor,
    )
    // Gentle paper matte sheen & subtle warm paper perimeter frame
    canvas.save()
    canvas.clipPath(Path().apply { addCircle(discCx, discCy, labelRadius, Path.Direction.CW) })
    canvas.drawCircle(
        discCx, discCy, labelRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                discCx - labelRadius, discCy - labelRadius,
                discCx + labelRadius, discCy + labelRadius,
                intArrayOf(AndroidColor.argb(24, 255, 252, 246), AndroidColor.argb(28, 0, 0, 0)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    drawSubtleGrain(
        canvas,
        RectF(discCx - labelRadius, discCy - labelRadius, discCx + labelRadius, discCy + labelRadius),
        alphaMax = 8,
    )
    canvas.restore()
    // Clean cut-paper perimeter ring
    canvas.drawCircle(
        discCx, discCy, labelRadius - 0.8f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.6f; color = AndroidColor.argb(68, 255, 248, 234)
        },
    )
    // Iconic 3D Hydraulic Stamper Press-Ring Indentation (~52% of label radius)
    val pressRingR = labelRadius * 0.52f
    canvas.drawCircle(
        discCx - 0.8f, discCy - 0.8f, pressRingR,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.0f; color = AndroidColor.argb(88, 0, 0, 0)
        },
    )
    canvas.drawCircle(
        discCx + 0.9f, discCy + 0.9f, pressRingR,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.4f; color = AndroidColor.argb(72, 255, 250, 240)
        },
    )

    // Accurate 7.2mm Punched Center Spindle Hole (shows darkroom table through the center, crisp paper rim)
    val holeRadius = (discRadius * 0.052f).coerceIn(10f, 12.5f)
    canvas.drawCircle(
        discCx, discCy, holeRadius + 1.4f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                discCx - holeRadius, discCy - holeRadius,
                discCx + holeRadius, discCy + holeRadius,
                intArrayOf(AndroidColor.argb(110, 0, 0, 0), AndroidColor.argb(92, 255, 248, 236)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    canvas.drawCircle(
        discCx, discCy, holeRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = darkenArgb(holeBgColor, 0.45f) },
    )
    canvas.drawCircle(
        discCx + 0.6f, discCy + 0.6f, holeRadius - 0.6f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.2f; color = AndroidColor.argb(120, 0, 0, 0)
        },
    )

    // 8. Real Physical Cast Shadow from the Cardboard Jacket Overlapping the Emerging Vinyl
    canvas.drawRect(
        sleeveRight - 4f, sleeveTop - 8f, sleeveRight + 44f, sleeveBottom + 8f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                sleeveRight - 2f, discCy, sleeveRight + 44f, discCy,
                intArrayOf(
                    AndroidColor.argb(215, 0, 0, 0),
                    AndroidColor.argb(112, 0, 0, 0),
                    AndroidColor.argb(32, 0, 0, 0),
                    AndroidColor.argb(0, 0, 0, 0),
                ),
                floatArrayOf(0f, 0.28f, 0.62f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )

    canvas.restore()
}

/**
 * Renders a realistic 350gsm die-cut 12" cardboard LP jacket:
 * - Crisp 5px die-cut corners (real cardboard board, never squishy smartphone-app corners)
 * - Whisper-thin archival ivory inner paper sleeve lip peeking out of the right opening mouth
 * - Pressed vertical left spine crease + subtle top/bottom glue-seam bevels + matte paper grain
 * - Whisper-soft circular LP impression + directional overhead studio sheen
 */
private fun drawPhysicalCardboardSleeve(
    canvas: Canvas,
    cover: Bitmap?,
    sleeveRect: RectF,
    fallbackColor: Int,
) {
    val corner = 5.5f

    // 1. Peeking archival ivory inner paper sleeve edge tucked right inside the right jacket mouth
    val innerSleeveLip = RectF(
        sleeveRect.right - 2f,
        sleeveRect.top + 8f,
        sleeveRect.right + 4.5f,
        sleeveRect.bottom - 8f,
    )
    canvas.drawRoundRect(
        innerSleeveLip, 1.5f, 1.5f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                innerSleeveLip.left, innerSleeveLip.top,
                innerSleeveLip.left, innerSleeveLip.bottom,
                intArrayOf(0xFFBDB6A8.toInt(), 0xFFEAE3D5.toInt(), 0xFFC5BEB0.toInt()),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )

    // 2. True Gaussian studio softbox shadow + tight lower contact shadow (zero stepped bands)
    canvas.drawRoundRect(
        sleeveRect, corner, corner,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF0A0A0C.toInt()
            setShadowLayer(44f, 4f, 20f, AndroidColor.argb(172, 0, 0, 0))
        },
    )
    canvas.drawRoundRect(
        sleeveRect, corner, corner,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF0A0A0C.toInt()
            setShadowLayer(12f, 2f, 6f, AndroidColor.argb(148, 0, 0, 0))
        },
    )

    // 3. Full-bleed cover print clipped to crisp 5.5px die-cut cardboard jacket corners
    drawRoundedCover(canvas, cover, sleeveRect, corner, fallbackColor)

    canvas.save()
    canvas.clipPath(Path().apply { addRoundRect(sleeveRect, corner, corner, Path.Direction.CW) })

    // 4. Pressed left cardboard spine crease (wrapped left edge + recessed valley + ridge catchlight)
    canvas.drawRect(
        sleeveRect.left, sleeveRect.top, sleeveRect.left + 22f, sleeveRect.bottom,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                sleeveRect.left, sleeveRect.top, sleeveRect.left + 22f, sleeveRect.top,
                intArrayOf(
                    AndroidColor.argb(42, 255, 252, 246),
                    AndroidColor.argb(62, 0, 0, 0),
                    AndroidColor.argb(26, 255, 252, 246),
                    AndroidColor.argb(0, 255, 255, 255),
                ),
                floatArrayOf(0f, 0.40f, 0.58f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )

    // 5. Subtle top & bottom folded gatefold cardboard seam bevels
    canvas.drawRect(
        sleeveRect.left, sleeveRect.top, sleeveRect.right, sleeveRect.top + 10f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                sleeveRect.left, sleeveRect.top, sleeveRect.left, sleeveRect.top + 10f,
                intArrayOf(AndroidColor.argb(30, 255, 252, 246), AndroidColor.argb(0, 255, 255, 255)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    canvas.drawRect(
        sleeveRect.left, sleeveRect.bottom - 12f, sleeveRect.right, sleeveRect.bottom,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                sleeveRect.left, sleeveRect.bottom - 12f, sleeveRect.left, sleeveRect.bottom,
                intArrayOf(AndroidColor.argb(0, 0, 0, 0), AndroidColor.argb(46, 0, 0, 0)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )

    // 6. Whisper-subtle studio softbox sheen + barely perceptible LP cardstock ring impression
    canvas.drawRect(
        sleeveRect,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                sleeveRect.left, sleeveRect.top, sleeveRect.right, sleeveRect.bottom,
                intArrayOf(
                    AndroidColor.argb(18, 255, 252, 246),
                    AndroidColor.argb(0, 255, 255, 255),
                    AndroidColor.argb(24, 0, 0, 0),
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    canvas.drawCircle(
        sleeveRect.centerX() + 6f, sleeveRect.centerY(), sleeveRect.width() * 0.46f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 14f
            color = AndroidColor.argb(10, 255, 250, 242)
        },
    )

    // 7. Right cardboard cut-edge thickness + fine matte 350gsm cardstock paper grain
    canvas.drawRect(
        sleeveRect.right - 3.5f, sleeveRect.top, sleeveRect.right, sleeveRect.bottom,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                sleeveRect.right - 3.5f, sleeveRect.top, sleeveRect.right, sleeveRect.top,
                intArrayOf(AndroidColor.argb(0, 0, 0, 0), AndroidColor.argb(56, 255, 250, 240)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    drawSubtleGrain(canvas, sleeveRect, alphaMax = 5)
    canvas.restore()

    // Crisp hairline laminated cardboard perimeter catchlight
    canvas.drawRoundRect(
        sleeveRect, corner, corner,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.1f
            shader = LinearGradient(
                sleeveRect.left, sleeveRect.top, sleeveRect.right, sleeveRect.bottom,
                intArrayOf(AndroidColor.argb(64, 255, 252, 246), AndroidColor.argb(22, 255, 255, 255)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
}

// =================================================================================================
// Template 4: MINIMAL EDITORIAL (极简画报 — 博物馆纯净留白 + 大字衬线排版 + 封面微光)
// =================================================================================================
private fun renderMinimalEditorialPoster(
    context: Context,
    options: LyricPosterRenderOptions,
    cover: Bitmap?,
): Bitmap {
    val width = 1080
    val padX = 92f
    val padTop = 104f
    val padBottom = 86f
    val textWidth = (width - padX * 2f).toInt()

    val mainSize = resolvePosterMainFontPx(options.lines, 1.12f)
    val mainPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF151817.toInt()
        textSize = mainSize
        typeface = EditorialSerifTypefaces.bold
        letterSpacing = -0.01f
    }
    val rubyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xC02A3431.toInt()
        textSize = mainSize * 0.34f
        typeface = EditorialSerifTypefaces.bold
        textAlign = Paint.Align.CENTER
    }
    val romanPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xA86E706D.toInt()
        textSize = (mainSize * 0.45f).coerceIn(21f, 25f)
        typeface = EditorialSerifTypefaces.regular
    }
    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD0525653.toInt()
        textSize = (mainSize * 0.54f).coerceIn(25f, 30f)
        typeface = EditorialSerifTypefaces.regular
    }
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF151817.toInt()
        textSize = 35f
        typeface = EditorialSerifTypefaces.bold
    }
    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6E716D.toInt()
        textSize = 24f
    }

    val lineGap = (mainSize * 0.66f).coerceIn(28f, 40f)
    val subGap = 11f
    val entries = measureLyricEntries(
        options, mainPaint, subPaint, romanPaint, textWidth, lineGap, subGap,
        lineSpacingMultiplier = 1.38f,
    )
    val lyricsHeight = (entries.sumOf { it.totalHeight.toDouble() }.toFloat() - lineGap).coerceAtLeast(80f)

    val topMetaH = 44f
    val coverSize = 114f
    val footerBlockH = 44f + coverSize
    val naturalH = padTop + topMetaH + 82f + lyricsHeight + 96f + footerBlockH + padBottom
    val height = max(1240, naturalH.roundToInt()).coerceAtMost(3600)

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    // 1. Pure gallery alabaster paper + delicate cover-tinted sunlight wash in top-right corner
    val triad = extractPosterTriad(
        cover = cover,
        paletteColors = options.paletteColors,
        minLuma = 0.40f,
        maxLuma = 0.62f,
        saturationBoost = 1.15f,
    )
    canvas.drawRect(
        0f, 0f, width.toFloat(), height.toFloat(),
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                intArrayOf(0xFFFAF9F6.toInt(), 0xFFF5F3EE.toInt()),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    canvas.drawCircle(
        width * 0.88f, height * 0.10f, width * 0.72f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                width * 0.88f, height * 0.10f, width * 0.72f,
                intArrayOf(withAlpha(triad.primary, 46), withAlpha(triad.primary, 0)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        },
    )
    val grainTile = buildPaperGrainTile()
    canvas.drawRect(
        0f, 0f, width.toFloat(), height.toFloat(),
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            alpha = 130
            shader = BitmapShader(grainTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        },
    )
    grainTile.recycle()

    // 2. Minimalist Editorial Header Bar (subtle accent dot + SONG ARCHIVE + duration)
    val headerY = padTop + 26f
    canvas.drawCircle(padX + 6f, headerY - 8f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(triad.primary, 210) })
    val kikerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7A7B76.toInt()
        textSize = 21f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        letterSpacing = 0.20f
    }
    canvas.drawText("LYRIC NOTE", padX + 24f, headerY, kikerPaint)
    val durTag = formatSongDurationTag(options.song)
    if (durTag != null) {
        val durPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF8C8C86.toInt()
            textSize = 21f
            typeface = EditorialSerifTypefaces.regular
            letterSpacing = 0.08f
        }
        canvas.drawText(durTag, width - padX - durPaint.measureText(durTag), headerY, durPaint)
    }

    // 3. Oversized Hero Serif Lyrics anchored with Swiss-editorial gravity
    val lyricsTopBound = padTop + topMetaH + 56f
    val dividerY = height - padBottom - footerBlockH
    val availableH = (dividerY - 56f) - lyricsTopBound
    val extraLead = ((availableH - lyricsHeight) * 0.38f).coerceAtLeast(0f)
    var y = lyricsTopBound + extraLead
    canvas.save()
    canvas.clipRect(padX - 6f, lyricsTopBound - 36f, width - padX + 6f, max(y + 100f, dividerY - 32f))
    for (entry in entries) {
        y = drawLyricEntryWithRuby(canvas, entry, padX, y, mainPaint, rubyPaint, subGap)
        y += lineGap
    }
    canvas.restore()

    // 4. Crisp Hairline Rule + Cover Thumbnail + Song Meta + Minimalist Brand
    canvas.drawLine(
        padX, dividerY, width - padX, dividerY,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.4f; color = 0x22151817 },
    )
    val metaTop = dividerY + 42f
    val coverRect = RectF(padX, metaTop, padX + coverSize, metaTop + coverSize)
    drawSoftRoundedShadow(canvas, coverRect, 18f, baseAlpha = 26, yShift = 8f, spread = 10f)
    drawRoundedCover(canvas, cover, coverRect, 18f, 0xFFE5E2DC.toInt())
    canvas.drawRoundRect(
        coverRect, 18f, 18f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.2f; color = 0x1E151817
        },
    )

    val metaLeft = coverRect.right + 28f
    val brandReserve = 178f
    val metaWidth = (width - padX - metaLeft - brandReserve).toInt().coerceAtLeast(180)
    val titleText = options.song?.title?.takeIf(String::isNotBlank) ?: "松果 SONG"
    val artistText = buildList {
        options.song?.displayArtist?.takeIf(String::isNotBlank)?.let(::add)
        options.song?.album?.takeIf { it.isNotBlank() && it != Song.UNKNOWN_ALBUM }?.let(::add)
    }.joinToString(" · ")
    val titleLayout = StaticLayout.Builder.obtain(titleText, 0, titleText.length, titlePaint, metaWidth)
        .setMaxLines(2).setEllipsize(android.text.TextUtils.TruncateAt.END).setIncludePad(false).build()
    val artistH = if (artistText.isNotEmpty()) 30f else 0f
    val metaGroupTop = coverRect.centerY() - (titleLayout.height + artistH) * 0.5f + 2f
    canvas.save()
    canvas.translate(metaLeft, metaGroupTop)
    titleLayout.draw(canvas)
    canvas.restore()
    if (artistText.isNotEmpty()) {
        canvas.drawText(
            ellipsizeSingleLine(artistText, artistPaint, metaWidth.toFloat()),
            metaLeft,
            metaGroupTop + titleLayout.height + 26f,
            artistPaint,
        )
    }

    // Right-aligned minimalist pinecone signature aligned cleanly with the cover's vertical center
    drawPineconeBrandSignatureRightAligned(
        context = context,
        canvas = canvas,
        rightX = width - padX,
        baselineY = coverRect.centerY() + 8f,
        markSize = 26f,
        textSize = 20f,
        tintColor = 0x99151817.toInt(),
        label = "SONG",
    )

    return bitmap
}

// =================================================================================================
// Shared Graphic Craft Helpers
// =================================================================================================

private fun formatSongDurationTag(song: Song?): String? {
    val ms = song?.durationMs?.takeIf { it > 0L } ?: return null
    val totalSec = ms / 1000L
    return "${(totalSec / 60).toString().padStart(2, '0')}:${(totalSec % 60).toString().padStart(2, '0')}"
}

private fun drawScaledCoverBackground(
    canvas: Canvas,
    bitmap: Bitmap,
    width: Float,
    height: Float,
    alpha: Int,
    saturation: Float,
) {
    val scale = max(width / bitmap.width.coerceAtLeast(1), height / bitmap.height.coerceAtLeast(1))
    val dstW = scale * bitmap.width
    val dstH = scale * bitmap.height
    val left = (width - dstW) * 0.5f
    val top = (height - dstH) * 0.5f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        this.alpha = alpha.coerceIn(0, 255)
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(saturation) })
    }
    canvas.drawBitmap(bitmap, null, RectF(left, top, left + dstW, top + dstH), paint)
}

private fun drawSoftRoundedShadow(
    canvas: Canvas,
    rect: RectF,
    radius: Float,
    baseAlpha: Int,
    yShift: Float,
    spread: Float,
) {
    val layers = arrayOf(
        Triple(spread * 1.15f, yShift * 1.25f, (baseAlpha * 0.30f).roundToInt()),
        Triple(spread * 0.58f, yShift * 0.72f, (baseAlpha * 0.46f).roundToInt()),
        Triple(spread * 0.16f, yShift * 0.28f, (baseAlpha * 0.62f).roundToInt()),
    )
    for ((pad, dy, alpha) in layers) {
        val r = RectF(rect.left - pad, rect.top - pad * 0.35f + dy, rect.right + pad, rect.bottom + pad * 0.65f + dy)
        canvas.drawRoundRect(
            r, radius + pad * 0.45f, radius + pad * 0.45f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(alpha.coerceIn(0, 255), 8, 10, 14) },
        )
    }
}

private fun drawPineconeBrandSignatureRightAligned(
    context: Context,
    canvas: Canvas,
    rightX: Float,
    baselineY: Float,
    markSize: Float,
    textSize: Float,
    tintColor: Int,
    label: String,
) {
    val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tintColor
        this.textSize = textSize
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        letterSpacing = if (label == "SONG") 0.22f else 0.10f
    }
    val textW = brandPaint.measureText(label)
    val totalW = markSize + 10f + textW
    drawPineconeBrandSignature(
        context = context,
        canvas = canvas,
        leftX = rightX - totalW,
        baselineY = baselineY,
        markSize = markSize,
        textSize = textSize,
        tintColor = tintColor,
        metallicGold = false,
        label = label,
    )
}

private fun drawPineconeBrandSignature(
    context: Context,
    canvas: Canvas,
    leftX: Float,
    baselineY: Float,
    markSize: Float,
    textSize: Float,
    tintColor: Int,
    metallicGold: Boolean,
    label: String,
): Float {
    var cursorX = leftX
    val pinecone = runCatching {
        BitmapFactory.decodeResource(context.resources, R.drawable.song_widget_pinecone_mark)
    }.getOrNull()
    if (pinecone != null) {
        val alphaMask = runCatching { pinecone.extractAlpha() }.getOrNull()
        val dst = RectF(cursorX, baselineY - markSize * 0.86f, cursorX + markSize, baselineY + markSize * 0.14f)
        if (alphaMask != null) {
            val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                if (metallicGold) {
                    shader = LinearGradient(
                        dst.left, dst.top, dst.right, dst.bottom,
                        intArrayOf(0xFF784A20.toInt(), 0xFFDFB86E.toInt(), 0xFF7B4B20.toInt()),
                        floatArrayOf(0f, 0.52f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                } else {
                    color = tintColor
                }
            }
            canvas.drawBitmap(alphaMask, null, dst, markPaint)
            alphaMask.recycle()
        } else {
            canvas.drawBitmap(
                pinecone, null, dst,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    colorFilter = PorterDuffColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
                },
            )
        }
        pinecone.recycle()
        cursorX += markSize + 11f
    }
    val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tintColor
        this.textSize = textSize
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        letterSpacing = if (label == "SONG") 0.22f else 0.10f
    }
    canvas.drawText(label, cursorX, baselineY, brandPaint)
    return cursorX + brandPaint.measureText(label)
}

private fun drawSubtleGrain(canvas: Canvas, rect: RectF, alphaMax: Int) {
    val size = 64
    val tile = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val rng = Random(91)
    val bound = alphaMax.coerceAtLeast(2)
    val pixels = IntArray(size * size) {
        val bright = if (rng.nextBoolean()) 0x00FFFFFF else 0x00000000
        (rng.nextInt(bound) shl 24) or bright
    }
    tile.setPixels(pixels, 0, size, 0, 0, size, size)
    canvas.drawRect(
        rect,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        },
    )
    tile.recycle()
}

private fun drawRoundedCover(
    canvas: Canvas,
    cover: Bitmap?,
    rect: RectF,
    radius: Float,
    fallbackColor: Int,
) {
    canvas.save()
    val path = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
    canvas.clipPath(path)
    if (cover != null && !cover.isRecycled) {
        val side = min(cover.width, cover.height)
        val sx = (cover.width - side) / 2
        val sy = (cover.height - side) / 2
        val src = Rect(sx, sy, sx + side, sy + side)
        canvas.drawBitmap(cover, src, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    } else {
        canvas.drawRect(rect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fallbackColor })
    }
    canvas.restore()
}

private fun buildPaperGrainTile(maxAlpha: Int = 14): Bitmap {
    val size = 64
    val tile = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val rng = Random(47)
    val bound = maxAlpha.coerceAtLeast(2)
    val pixels = IntArray(size * size) { (rng.nextInt(bound) shl 24) or 0x00847257 }
    tile.setPixels(pixels, 0, size, 0, 0, size, size)
    return tile
}

private fun ellipsizeSingleLine(text: String, paint: TextPaint, maxWidth: Float): String {
    if (paint.measureText(text) <= maxWidth) return text
    var end = text.length
    while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
        end--
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) {
            end--
        }
    }
    return text.substring(0, end.coerceAtLeast(0)) + "…"
}

private fun darkenArgb(argb: Int, factor: Float): Int {
    val r = (AndroidColor.red(argb) * factor).toInt().coerceIn(0, 255)
    val g = (AndroidColor.green(argb) * factor).toInt().coerceIn(0, 255)
    val b = (AndroidColor.blue(argb) * factor).toInt().coerceIn(0, 255)
    return AndroidColor.rgb(r, g, b)
}

private fun blendArgb(a: Int, b: Int, ratio: Float): Int {
    val t = ratio.coerceIn(0f, 1f)
    val r = (AndroidColor.red(a) * (1f - t) + AndroidColor.red(b) * t).toInt().coerceIn(0, 255)
    val g = (AndroidColor.green(a) * (1f - t) + AndroidColor.green(b) * t).toInt().coerceIn(0, 255)
    val bl = (AndroidColor.blue(a) * (1f - t) + AndroidColor.blue(b) * t).toInt().coerceIn(0, 255)
    return AndroidColor.rgb(r, g, bl)
}

private fun withAlpha(argb: Int, alpha: Int): Int =
    AndroidColor.argb(alpha.coerceIn(0, 255), AndroidColor.red(argb), AndroidColor.green(argb), AndroidColor.blue(argb))
