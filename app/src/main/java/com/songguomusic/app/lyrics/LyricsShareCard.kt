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
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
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
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_LABEL_KEY
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.player.RealAudioStreamInfo
import com.songguomusic.app.player.formatSampleRateKhz
import com.songguomusic.app.player.pcmEncodingBitDepth
import com.songguomusic.app.player.pcmEncodingDisplayName
import com.songguomusic.app.util.CoverSaveCategory
import com.songguomusic.app.util.CoverSaveResult
import com.songguomusic.app.util.resolveOriginalCoverUri
import com.songguomusic.app.util.saveBitmapToAppPictures
import java.io.File
import java.io.FileOutputStream
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Multi-style Lyrics & Cover Share Poster engine:
 * - [LyricPosterStyle.LIQUID_GLASS]: Ambient palette blooms + frosted Liquid Glass card + Ruby + 3-line lyrics + signal chain pill.
 * - [LyricPosterStyle.PHOTO_PAPER]: Warm archival cream paper matching 每日推荐「相纸歌片」+ subtle cover color bounce + serif typography + gold pinecone stamp.
 * - [LyricPosterStyle.VINYL_SPEC]: Dark audiophile chassis + peeking 12" vinyl disc + dual-color「真实信号链」spec footer.
 */
internal enum class LyricPosterStyle(val id: String, val label: String) {
    LIQUID_GLASS("liquid_glass", "液态玻璃"),
    PHOTO_PAPER("photo_paper", "相纸歌片"),
    VINYL_SPEC("vinyl_spec", "黑胶规格"),
}

internal data class LyricPosterRenderOptions(
    val song: Song?,
    val lines: List<LyricLine>,
    val style: LyricPosterStyle = LyricPosterStyle.LIQUID_GLASS,
    val includeSubtitle: Boolean = true,
    val subtitleMode: LyricSubtitleMode = LyricSubtitleMode.TRANSLATION,
    val hasTranslation: Boolean = true,
    val hasRomanization: Boolean = false,
    val includeSignalChain: Boolean = true,
    val realStreamInfo: RealAudioStreamInfo? = null,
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
        style = LyricPosterStyle.LIQUID_GLASS,
        includeSubtitle = includeSubtitle,
        subtitleMode = if (roman) LyricSubtitleMode.ROMANIZATION else LyricSubtitleMode.TRANSLATION,
        hasTranslation = !roman,
        hasRomanization = roman,
        includeSignalChain = false,
        paletteColors = paletteColors,
    )
    val bitmap = renderLyricPosterBitmap(context, options) ?: return false
    return try {
        shareRenderedPosterBitmap(context, bitmap, song)
    } finally {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}

internal suspend fun renderLyricPosterBitmap(
    context: Context,
    options: LyricPosterRenderOptions,
): Bitmap? {
    if (options.lines.isEmpty()) return null
    val appContext = context.applicationContext
    return withContext(Dispatchers.IO) {
        val cover = options.song?.albumArtUri?.let { loadShareArtworkBitmap(appContext, it) }
        try {
            when (options.style) {
                LyricPosterStyle.LIQUID_GLASS -> renderLiquidGlassPoster(appContext, options, cover)
                LyricPosterStyle.PHOTO_PAPER -> renderPhotoPaperPoster(appContext, options, cover)
                LyricPosterStyle.VINYL_SPEC -> renderVinylSpecPoster(appContext, options, cover)
            }
        } catch (_: Throwable) {
            null
        } finally {
            cover?.let { if (!it.isRecycled) it.recycle() }
        }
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
                clipData = ClipData.newRawUri("松果 SONG 歌词海报", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "分享歌词海报").apply {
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
        append(song?.title?.takeIf(String::isNotBlank) ?: "歌词海报")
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

internal fun resolveSignalChainBadgeLines(
    song: Song?,
    realStreamInfo: RealAudioStreamInfo?,
    includeBluetoothInOutput: Boolean = true,
): Pair<String?, String?> {
    val info = realStreamInfo?.takeIf { it.hasVerifiedStream }
    if (info != null) {
        val inputLine = info.formatInputSummary()
        val outputParts = buildList {
            val rateText = formatSampleRateKhz(info.outputSampleRateHz.takeIf { it > 0 } ?: info.inputSampleRateHz)
            when {
                info.usbBitPerfectActive -> {
                    add("USB 独占")
                    if (rateText.isNotEmpty()) add(rateText)
                    val bits = pcmEncodingBitDepth(info.outputEncoding)
                    if (bits > 0) add("${bits}bit")
                }
                info.outputOffload -> {
                    add("DSP 硬件直通")
                    if (rateText.isNotEmpty()) add(rateText)
                }
                info.outputEncoding != androidx.media3.common.C.ENCODING_INVALID -> {
                    add(pcmEncodingDisplayName(info.outputEncoding))
                    if (rateText.isNotEmpty()) add(rateText)
                }
            }
            if (includeBluetoothInOutput) {
                info.formatBluetoothSummary()?.let { add("蓝牙 $it") }
            }
        }.joinToString(" · ").takeIf(String::isNotBlank)
        return inputLine to outputParts
    }
    val fallbackQuality = song?.platformData?.get(PLAYBACK_QUALITY_LABEL_KEY)?.takeIf(String::isNotBlank)
    return fallbackQuality to null
}

private suspend fun loadShareArtworkBitmap(context: Context, uri: Uri): Bitmap? {
    val loader = context.imageLoader
    val candidates = listOf(resolveOriginalCoverUri(uri), uri).distinct()
    for (target in candidates) {
        val bmp = try {
            val request = ImageRequest.Builder(context)
                .data(target)
                .size(Size(900, 900))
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
): List<MeasuredLyricEntry> {
    return options.lines.take(8).map { line ->
        val hasRuby = line.rubySpans.isNotEmpty()
        val lineSpacingMult = if (hasRuby) 1.56f else 1.24f
        val rubyTopPad = if (hasRuby) mainPaint.textSize * 0.46f else 0f
        val mainLayout = StaticLayout.Builder
            .obtain(line.text.trim(), 0, line.text.trim().length, mainPaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, lineSpacingMult)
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
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.18f)
                .setIncludePad(false)
                .build()
        }
        val transLayout = subs.translation?.takeIf(String::isNotBlank)?.let { text ->
            StaticLayout.Builder.obtain(text, 0, text.length, subPaint, textWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.20f)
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
        val baseline = layout.getLineBaseline(row) - mainFontPx * 0.96f
        canvas.drawText(span.text, centerX, baseline, rubyPaint)
    }
}

// =================================================================================================
// Template 1: LIQUID GLASS (液态玻璃)
// =================================================================================================
private fun renderLiquidGlassPoster(
    context: Context,
    options: LyricPosterRenderOptions,
    cover: Bitmap?,
): Bitmap {
    val width = 1080
    val outerPad = 68f
    val cardPad = 62f
    val textWidth = (width - (outerPad + cardPad) * 2).toInt()

    val mainPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(246, 250, 247, 240)
        textSize = 48f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val rubyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(206, 250, 247, 240)
        textSize = mainPaint.textSize * 0.36f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    val romanPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(166, 232, 238, 245)
        textSize = 26f
        typeface = Typeface.DEFAULT
    }
    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(188, 246, 241, 230)
        textSize = 31f
        typeface = Typeface.DEFAULT
    }
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(244, 252, 250, 246)
        textSize = 39f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(176, 246, 241, 230)
        textSize = 29f
    }
    val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(148, 255, 255, 255)
        textSize = 25f
        letterSpacing = 0.08f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    val lineGap = 32f
    val subGap = 11f
    val entries = measureLyricEntries(options, mainPaint, subPaint, romanPaint, textWidth, lineGap, subGap)
    val lyricsHeight = entries.sumOf { it.totalHeight.toDouble() }.toFloat() - lineGap
    val (sigIn, sigOut) = if (options.includeSignalChain) {
        resolveSignalChainBadgeLines(options.song, options.realStreamInfo)
    } else (null to null)
    val signalSectionHeight = if (sigIn != null || sigOut != null) 78f else 0f

    val coverSize = 148f
    val headerHeight = coverSize + 68f
    val footerHeight = 64f + signalSectionHeight
    val cardHeight = cardPad + headerHeight + lyricsHeight + 44f + footerHeight + cardPad
    val height = (outerPad * 2 + cardHeight).toInt().coerceIn(980, 3200)

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    val primary = options.paletteColors.getOrNull(0)?.toArgb() ?: AndroidColor.rgb(34, 58, 74)
    val accent = options.paletteColors.getOrNull(1)?.toArgb() ?: darkenArgb(primary, 0.65f)
    val bgTop = darkenArgb(primary, 0.46f)
    val bgBottom = darkenArgb(accent, 0.28f)
    canvas.drawRect(
        0f, 0f, width.toFloat(), height.toFloat(),
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), bgTop, bgBottom, Shader.TileMode.CLAMP)
        },
    )
    canvas.drawCircle(
        width * 0.20f, height * 0.16f, width * 0.72f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                width * 0.20f, height * 0.16f, width * 0.72f,
                intArrayOf(withAlpha(primary, 138), withAlpha(primary, 0)),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
        },
    )
    canvas.drawCircle(
        width * 0.86f, height * 0.82f, width * 0.66f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                width * 0.86f, height * 0.82f, width * 0.66f,
                intArrayOf(withAlpha(accent, 118), withAlpha(accent, 0)),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
        },
    )

    // Frosted Liquid Glass card + specular rim + inner hairline
    val cardRect = RectF(outerPad, outerPad, width - outerPad, height - outerPad)
    val cardRadius = 52f
    canvas.drawRoundRect(
        cardRect, cardRadius, cardRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
                intArrayOf(AndroidColor.argb(66, 255, 255, 255), AndroidColor.argb(26, 255, 255, 255)),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
        },
    )
    canvas.drawRoundRect(
        cardRect, cardRadius, cardRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.6f
            shader = LinearGradient(
                cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
                intArrayOf(
                    AndroidColor.argb(148, 255, 255, 255),
                    AndroidColor.argb(28, 255, 255, 255),
                    AndroidColor.argb(40, 0, 0, 0),
                    AndroidColor.argb(112, 255, 255, 255),
                ),
                floatArrayOf(0f, 0.35f, 0.68f, 1f), Shader.TileMode.CLAMP,
            )
        },
    )
    val innerRect = RectF(cardRect.left + 4f, cardRect.top + 4f, cardRect.right - 4f, cardRect.bottom - 4f)
    canvas.drawRoundRect(
        innerRect, cardRadius - 4f, cardRadius - 4f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
            color = AndroidColor.argb(22, 255, 255, 255)
        },
    )

    val contentLeft = cardRect.left + cardPad
    var y = cardRect.top + cardPad

    // Header: HD Cover + Title + Artist
    val coverRect = RectF(contentLeft, y, contentLeft + coverSize, y + coverSize)
    drawRoundedCover(canvas, cover, coverRect, 26f, withAlpha(primary, 200))
    val metaLeft = coverRect.right + 30f
    val metaWidth = (cardRect.right - cardPad - metaLeft).toInt().coerceAtLeast(180)
    val titleText = options.song?.title?.takeIf(String::isNotBlank) ?: "松果 SONG"
    val artistText = options.song?.displayArtist?.takeIf(String::isNotBlank).orEmpty()
    val titleLayout = StaticLayout.Builder.obtain(titleText, 0, titleText.length, titlePaint, metaWidth)
        .setMaxLines(2).setEllipsize(android.text.TextUtils.TruncateAt.END).setIncludePad(false).build()
    canvas.save()
    canvas.translate(metaLeft, y + 18f)
    titleLayout.draw(canvas)
    canvas.restore()
    if (artistText.isNotEmpty()) {
        val artistLayout = StaticLayout.Builder.obtain(artistText, 0, artistText.length, artistPaint, metaWidth)
            .setMaxLines(1).setEllipsize(android.text.TextUtils.TruncateAt.END).setIncludePad(false).build()
        canvas.save()
        canvas.translate(metaLeft, y + 26f + titleLayout.height)
        artistLayout.draw(canvas)
        canvas.restore()
    }

    y += coverSize + 34f
    canvas.drawLine(
        contentLeft, y, cardRect.right - cardPad, y,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(46, 255, 255, 255); strokeWidth = 1.8f },
    )
    y += 34f

    // Lyrics block
    val lyricsBottomLimit = cardRect.bottom - cardPad - footerHeight
    canvas.save()
    canvas.clipRect(contentLeft, y - 32f, cardRect.right - cardPad, lyricsBottomLimit)
    for (entry in entries) {
        y = drawLyricEntryWithRuby(canvas, entry, contentLeft, y, mainPaint, rubyPaint, subGap)
        y += lineGap
    }
    canvas.restore()

    // Signal chain pill (optional)
    var footerY = cardRect.bottom - cardPad
    if (sigIn != null || sigOut != null) {
        val pillH = 54f
        val pillTop = footerY - 56f - pillH
        val pillRect = RectF(contentLeft, pillTop, cardRect.right - cardPad, pillTop + pillH)
        canvas.drawRoundRect(
            pillRect, 27f, 27f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(48, 0, 0, 0) },
        )
        canvas.drawRoundRect(
            pillRect, 27f, 27f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.4f
                color = AndroidColor.argb(44, 143, 232, 255)
            },
        )
        val sigText = listOfNotNull(sigIn, sigOut).joinToString("  →  ")
        val sigPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.argb(214, 143, 232, 255)
            textSize = 22f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }
        val clippedSig = ellipsizeSingleLine(sigText, sigPaint, pillRect.width() - 40f)
        canvas.drawText(clippedSig, pillRect.left + 22f, pillRect.centerY() + 8f, sigPaint)
    }

    canvas.drawText("松果 SONG", contentLeft, footerY - 6f, brandPaint)
    return bitmap
}

// =================================================================================================
// Template 2: PHOTO PAPER (相纸歌片 — matching 每日推荐相纸歌片美学)
// =================================================================================================
private fun renderPhotoPaperPoster(
    context: Context,
    options: LyricPosterRenderOptions,
    cover: Bitmap?,
): Bitmap {
    val width = 1080
    val outerMargin = 54f
    val paperPad = 64f
    val coverFrameSize = width - (outerMargin + paperPad) * 2f
    val textWidth = coverFrameSize.toInt()

    val mainPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1C2624.toInt()
        textSize = 46f
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        letterSpacing = -0.015f
    }
    val rubyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC253C38.toInt()
        textSize = mainPaint.textSize * 0.36f
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    val romanPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB86A665E.toInt()
        textSize = 25f
        typeface = Typeface.SERIF
    }
    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDE474F4B.toInt()
        textSize = 30f
        typeface = Typeface.SERIF
    }
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1C2624.toInt()
        textSize = 38f
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    }
    val creditPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF70716B.toInt()
        textSize = 27f
        typeface = Typeface.SERIF
    }

    val lineGap = 30f
    val subGap = 10f
    val entries = measureLyricEntries(options, mainPaint, subPaint, romanPaint, textWidth, lineGap, subGap)
    val lyricsHeight = entries.sumOf { it.totalHeight.toDouble() }.toFloat() - lineGap
    val (sigIn, sigOut) = if (options.includeSignalChain) {
        resolveSignalChainBadgeLines(options.song, options.realStreamInfo)
    } else (null to null)
    val hasSig = sigIn != null || sigOut != null

    val titleBlockH = 114f
    val footerH = if (hasSig) 142f else 98f
    val paperHeight = paperPad + coverFrameSize + 44f + titleBlockH + 34f + lyricsHeight + 48f + footerH + paperPad * 0.72f
    val height = (outerMargin * 2f + paperHeight).toInt().coerceIn(1380, 3600)

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    // Subtle matte gallery backdrop behind the photo paper sheet
    val dominant = options.paletteColors.getOrNull(0)?.toArgb() ?: 0xFF3E4C46.toInt()
    val backdropTop = blendArgb(0xFFECE6DA.toInt(), dominant, 0.24f)
    val backdropBot = blendArgb(0xFFDCD3C2.toInt(), dominant, 0.32f)
    canvas.drawRect(
        0f, 0f, width.toFloat(), height.toFloat(),
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), backdropTop, backdropBot, Shader.TileMode.CLAMP)
        },
    )

    // Elevated archival cream photo paper card
    val paperRect = RectF(outerMargin, outerMargin, width - outerMargin, height - outerMargin)
    val paperRadius = 16f
    // Soft paper drop shadow
    canvas.drawRoundRect(
        RectF(paperRect.left + 2f, paperRect.top + 14f, paperRect.right + 2f, paperRect.bottom + 14f),
        paperRadius, paperRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(38, 32, 24, 14) },
    )
    canvas.drawRoundRect(
        paperRect, paperRadius, paperRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                paperRect.left, paperRect.top, paperRect.right, paperRect.bottom,
                intArrayOf(0xFFFFFDF7.toInt(), 0xFFFCF9F1.toInt(), 0xFFF5F0E6.toInt()),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
        },
    )

    // Deterministic warm paper grain tile (matching DailyPhotoFallback)
    val grainTile = buildPaperGrainTile()
    canvas.save()
    val paperPath = Path().apply { addRoundRect(paperRect, paperRadius, paperRadius, Path.Direction.CW) }
    canvas.clipPath(paperPath)
    canvas.drawRect(
        paperRect,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(grainTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        },
    )
    // Soft diluted cover color bounce onto paper margins
    val bounceColor = blendArgb(0xFFFFFDF7.toInt(), dominant, 0.42f)
    canvas.drawCircle(
        paperRect.centerX(), paperRect.top + paperPad + coverFrameSize * 0.5f, coverFrameSize * 0.85f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                paperRect.centerX(), paperRect.top + paperPad + coverFrameSize * 0.5f, coverFrameSize * 0.85f,
                intArrayOf(withAlpha(bounceColor, 95), withAlpha(bounceColor, 0)),
                floatArrayOf(0.52f, 1f), Shader.TileMode.CLAMP,
            )
        },
    )
    canvas.restore()
    grainTile.recycle()

    // Fine archival paper border
    canvas.drawRoundRect(
        paperRect, paperRadius, paperRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
            color = 0x3876613A
        },
    )

    // Large square archival photo cover
    val contentLeft = paperRect.left + paperPad
    var y = paperRect.top + paperPad
    val coverRect = RectF(contentLeft, y, contentLeft + coverFrameSize, y + coverFrameSize)
    drawRoundedCover(canvas, cover, coverRect, 6f, 0xFFDDD4C4.toInt())
    canvas.drawRect(
        coverRect,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
            color = 0x3A90724B
        },
    )

    // Song title + artist + ornamental gold hairline divider
    y = coverRect.bottom + 42f
    val titleText = options.song?.title?.takeIf(String::isNotBlank) ?: "松果 SONG"
    val artistText = buildList {
        options.song?.displayArtist?.takeIf(String::isNotBlank)?.let(::add)
        options.song?.album?.takeIf { it.isNotBlank() && it != Song.UNKNOWN_ALBUM }?.let(::add)
    }.joinToString(" · ")
    val titleLayout = StaticLayout.Builder.obtain(titleText, 0, titleText.length, titlePaint, textWidth)
        .setMaxLines(1).setEllipsize(android.text.TextUtils.TruncateAt.END).setIncludePad(false).build()
    canvas.save()
    canvas.translate(contentLeft, y)
    titleLayout.draw(canvas)
    canvas.restore()
    y += titleLayout.height + 12f
    if (artistText.isNotEmpty()) {
        val clippedArtist = ellipsizeSingleLine(artistText, creditPaint, textWidth.toFloat())
        canvas.drawText(clippedArtist, contentLeft, y + 26f, creditPaint)
        y += 42f
    }

    y += 18f
    canvas.drawLine(
        contentLeft, y, paperRect.right - paperPad, y,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 2.0f
            shader = LinearGradient(
                contentLeft, y, paperRect.right - paperPad, y,
                intArrayOf(0x5C805520, 0x85BF9457.toInt(), 0x53785126),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
        },
    )
    y += 38f

    // Serif lyrics with Ruby furigana
    val lyricsBottomLimit = paperRect.bottom - paperPad * 0.72f - footerH
    canvas.save()
    canvas.clipRect(contentLeft, y - 32f, paperRect.right - paperPad, lyricsBottomLimit)
    for (entry in entries) {
        y = drawLyricEntryWithRuby(canvas, entry, contentLeft, y, mainPaint, rubyPaint, subGap)
        y += lineGap
    }
    canvas.restore()

    // Footer: optional archival signal-chain seal + metallic gold pinecone mark + SONG
    val footerBaseY = paperRect.bottom - paperPad * 0.72f
    if (hasSig) {
        val stampText = listOfNotNull(sigIn, sigOut).joinToString("  ·  ")
        val stampPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF8C6239.toInt()
            textSize = 21f
            letterSpacing = 0.04f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }
        val clipped = ellipsizeSingleLine(stampText, stampPaint, textWidth - 28f)
        val badgeW = (stampPaint.measureText(clipped) + 28f).coerceAtMost(textWidth.toFloat())
        val badgeRect = RectF(contentLeft, footerBaseY - 102f, contentLeft + badgeW, footerBaseY - 62f)
        canvas.drawRoundRect(
            badgeRect, 8f, 8f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.6f
                color = 0x66AA8056
            },
        )
        canvas.drawText(clipped, badgeRect.left + 14f, badgeRect.centerY() + 7f, stampPaint)
    }

    // Metallic gold pinecone mark + SONG brand footer
    val brandTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF88653D.toInt()
        textSize = 25f
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.23f
    }
    var markOffsetX = contentLeft
    val pinecone = runCatching {
        BitmapFactory.decodeResource(context.resources, R.drawable.song_widget_pinecone_mark)
    }.getOrNull()
    if (pinecone != null) {
        val alphaMask = runCatching { pinecone.extractAlpha() }.getOrNull()
        val markSize = 34f
        val dst = RectF(markOffsetX, footerBaseY - 30f, markOffsetX + markSize, footerBaseY + 4f)
        if (alphaMask != null) {
            val goldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    dst.left, dst.top, dst.right, dst.bottom,
                    intArrayOf(0xFF754923.toInt(), 0xFFE3BD76.toInt(), 0xFF744521.toInt()),
                    floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP,
                )
            }
            canvas.drawBitmap(alphaMask, null, dst, goldPaint)
            alphaMask.recycle()
        } else {
            canvas.drawBitmap(
                pinecone, null, dst,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    colorFilter = PorterDuffColorFilter(0xFF88653D.toInt(), PorterDuff.Mode.SRC_IN)
                },
            )
        }
        pinecone.recycle()
        markOffsetX += markSize + 12f
    }
    canvas.drawText("SONG", markOffsetX, footerBaseY - 4f, brandTextPaint)
    return bitmap
}

// =================================================================================================
// Template 3: AUDIOPHILE VINYL SPEC CARD (发烧黑胶规格卡 + 多行分色真实信号链)
// =================================================================================================
private fun renderVinylSpecPoster(
    context: Context,
    options: LyricPosterRenderOptions,
    cover: Bitmap?,
): Bitmap {
    val width = 1080
    val pad = 74f
    val textWidth = (width - pad * 2).toInt()

    val mainPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF5F3EE.toInt()
        textSize = 46f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val rubyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCF5F3EE.toInt()
        textSize = mainPaint.textSize * 0.36f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    val romanPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB0B6C2CE.toInt()
        textSize = 25f
    }
    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xC8D8DDE3.toInt()
        textSize = 30f
    }

    val lineGap = 30f
    val subGap = 10f
    val entries = measureLyricEntries(options, mainPaint, subPaint, romanPaint, textWidth, lineGap, subGap)
    val lyricsHeight = entries.sumOf { it.totalHeight.toDouble() }.toFloat() - lineGap

    val sleeveSize = 376f
    val heroHeight = sleeveSize + 190f
    val (sigIn, sigOut) = resolveSignalChainBadgeLines(options.song, options.realStreamInfo, includeBluetoothInOutput = false)
    val showSpecPanel = options.includeSignalChain && (sigIn != null || sigOut != null || options.realStreamInfo?.formatBluetoothSummary() != null)
    val specPanelH = if (showSpecPanel) {
        val rows = listOfNotNull(sigIn, sigOut, options.realStreamInfo?.formatBluetoothSummary()).size.coerceAtLeast(1)
        78f + rows * 44f
    } else 0f
    val footerH = 70f + if (showSpecPanel) specPanelH + 28f else 0f
    val height = (pad + heroHeight + 28f + lyricsHeight + 46f + footerH + pad).toInt().coerceIn(1180, 3400)

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    // Deep obsidian audiophile chassis + cover aura glow
    val primary = options.paletteColors.getOrNull(0)?.toArgb() ?: 0xFF284654.toInt()
    canvas.drawRect(
        0f, 0f, width.toFloat(), height.toFloat(),
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, height.toFloat(), 0xFF141619.toInt(), 0xFF0C0D0F.toInt(), Shader.TileMode.CLAMP)
        },
    )
    canvas.drawCircle(
        width * 0.56f, pad + sleeveSize * 0.5f, width * 0.65f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                width * 0.56f, pad + sleeveSize * 0.5f, width * 0.65f,
                intArrayOf(withAlpha(primary, 96), withAlpha(primary, 0)),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
        },
    )

    // Album Sleeve + Peeking 12" Vinyl Disc (horizontally centered as a balanced composite)
    val discRadius = sleeveSize * 0.475f
    val compositeWidth = sleeveSize + discRadius * 1.34f
    val sleeveLeft = (width - compositeWidth) * 0.5f
    val sleeveTop = pad + 12f
    val sleeveRect = RectF(sleeveLeft, sleeveTop, sleeveLeft + sleeveSize, sleeveTop + sleeveSize)
    val discCx = sleeveRect.right + discRadius * 0.34f
    val discCy = sleeveRect.centerY()

    // Vinyl disc body
    canvas.drawCircle(discCx, discCy, discRadius + 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(120, 0, 0, 0) })
    canvas.drawCircle(
        discCx, discCy, discRadius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                discCx, discCy, discRadius,
                intArrayOf(0xFF1E2024.toInt(), 0xFF101114.toInt(), 0xFF181A1E.toInt(), 0xFF0D0E10.toInt()),
                floatArrayOf(0f, 0.45f, 0.82f, 1f), Shader.TileMode.CLAMP,
            )
        },
    )
    // Concentric micro-grooves
    val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f
        color = AndroidColor.argb(18, 255, 255, 255)
    }
    var r = discRadius * 0.44f
    while (r < discRadius - 10f) {
        canvas.drawCircle(discCx, discCy, r, groovePaint)
        r += 7.5f
    }
    // Diagonal vinyl specular reflection wedges
    canvas.save()
    canvas.clipPath(Path().apply { addCircle(discCx, discCy, discRadius, Path.Direction.CW) })
    val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            discCx - discRadius, discCy - discRadius, discCx + discRadius, discCy + discRadius,
            intArrayOf(
                AndroidColor.argb(0, 255, 255, 255),
                AndroidColor.argb(30, 255, 255, 255),
                AndroidColor.argb(0, 255, 255, 255),
            ),
            floatArrayOf(0.32f, 0.50f, 0.68f), Shader.TileMode.CLAMP,
        )
    }
    canvas.drawCircle(discCx, discCy, discRadius, sheenPaint)
    canvas.restore()
    // Outer bevel + Center label + Spindle hole
    canvas.drawCircle(
        discCx, discCy, discRadius - 1f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2f; color = AndroidColor.argb(42, 255, 255, 255)
        },
    )
    val labelRadius = discRadius * 0.34f
    drawRoundedCover(
        canvas, cover,
        RectF(discCx - labelRadius, discCy - labelRadius, discCx + labelRadius, discCy + labelRadius),
        labelRadius, withAlpha(primary, 230),
    )
    canvas.drawCircle(discCx, discCy, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF141619.toInt() })
    canvas.drawCircle(
        discCx, discCy, 14f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0xFF8C9296.toInt() },
    )

    // Sharp sleeve shadow + square HD cover
    canvas.drawRoundRect(
        RectF(sleeveRect.left + 8f, sleeveRect.top + 14f, sleeveRect.right + 14f, sleeveRect.bottom + 14f),
        18f, 18f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(135, 0, 0, 0) },
    )
    drawRoundedCover(canvas, cover, sleeveRect, 16f, withAlpha(primary, 220))
    canvas.drawRoundRect(
        sleeveRect, 16f, 16f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2f; color = AndroidColor.argb(56, 255, 255, 255)
        },
    )

    // Track title & artist below sleeve
    var y = sleeveRect.bottom + 40f
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF7F5F0.toInt()
        textSize = 42f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB8D4DAE0.toInt()
        textSize = 28f
    }
    val titleText = options.song?.title?.takeIf(String::isNotBlank) ?: "松果 SONG"
    val artistText = options.song?.displayArtist?.takeIf(String::isNotBlank).orEmpty()
    canvas.drawText(ellipsizeSingleLine(titleText, titlePaint, textWidth.toFloat()), pad, y + 36f, titlePaint)
    y += 50f
    if (artistText.isNotEmpty()) {
        canvas.drawText(ellipsizeSingleLine(artistText, artistPaint, textWidth.toFloat()), pad, y + 26f, artistPaint)
        y += 42f
    }
    y += 22f
    canvas.drawLine(
        pad, y, width - pad, y,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(34, 255, 255, 255); strokeWidth = 1.6f },
    )
    y += 38f

    // Lyrics
    val lyricsBottomLimit = height - pad - footerH
    canvas.save()
    canvas.clipRect(pad, y - 32f, width - pad, lyricsBottomLimit)
    for (entry in entries) {
        y = drawLyricEntryWithRuby(canvas, entry, pad, y, mainPaint, rubyPaint, subGap)
        y += lineGap
    }
    canvas.restore()

    // Dedicated Audiophile Real Signal Chain Spec Panel
    val footerBaseY = height - pad
    if (showSpecPanel) {
        val panelTop = footerBaseY - 64f - specPanelH
        val panelRect = RectF(pad, panelTop, width - pad, panelTop + specPanelH)
        canvas.drawRoundRect(
            panelRect, 26f, 26f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.argb(170, 24, 27, 32) },
        )
        canvas.drawRoundRect(
            panelRect, 26f, 26f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 1.8f; color = AndroidColor.argb(46, 255, 255, 255)
            },
        )
        val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.argb(150, 232, 238, 245)
            textSize = 21f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.08f
        }
        canvas.drawText("真实信号链 · AUDIOPHILE SIGNAL CHAIN", panelRect.left + 26f, panelRect.top + 38f, headerPaint)
        var rowY = panelRect.top + 82f
        val btSummary = options.realStreamInfo?.formatBluetoothSummary()
        val usbActive = options.realStreamInfo?.usbBitPerfectActive == true
        sigIn?.let {
            drawSpecChainRow(canvas, panelRect, rowY, "源", 0xFF8FE8FF.toInt(), it)
            rowY += 44f
        }
        sigOut?.let {
            val outColor = if (usbActive) 0xFFFFDE82.toInt() else 0xFF8DF5C6.toInt()
            drawSpecChainRow(canvas, panelRect, rowY, "出", outColor, it)
            rowY += 44f
        }
        btSummary?.let {
            drawSpecChainRow(canvas, panelRect, rowY, "蓝", 0xFFAEC8FF.toInt(), it)
        }
    }

    val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(140, 255, 255, 255)
        textSize = 23f
        letterSpacing = 0.14f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    canvas.drawText("松果 SONG · AUDIOPHILE", pad, footerBaseY - 4f, brandPaint)
    return bitmap
}

private fun drawSpecChainRow(
    canvas: Canvas,
    panelRect: RectF,
    baselineY: Float,
    tag: String,
    accent: Int,
    text: String,
) {
    val badgeRect = RectF(panelRect.left + 26f, baselineY - 24f, panelRect.left + 64f, baselineY + 8f)
    canvas.drawRoundRect(
        badgeRect, 8f, 8f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(accent, 46) },
    )
    val tagPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        textSize = 20f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText(tag, badgeRect.centerX(), badgeRect.centerY() + 7f, tagPaint)
    val valPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        textSize = 23f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    }
    val maxW = (panelRect.right - 26f) - (badgeRect.right + 16f)
    canvas.drawText(ellipsizeSingleLine(text, valPaint, maxW), badgeRect.right + 16f, baselineY, valPaint)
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
        val side = minOf(cover.width, cover.height)
        val sx = (cover.width - side) / 2
        val sy = (cover.height - side) / 2
        val src = Rect(sx, sy, sx + side, sy + side)
        canvas.drawBitmap(cover, src, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    } else {
        canvas.drawRect(rect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fallbackColor })
    }
    canvas.restore()
}

private fun buildPaperGrainTile(): Bitmap {
    val size = 64
    val tile = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val rng = Random(47)
    val pixels = IntArray(size * size) { (rng.nextInt(18) shl 24) or 0x00847257 }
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
