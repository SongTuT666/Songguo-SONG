package com.songguomusic.app.lyrics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Size
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.Song
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Pure formatting helper for copying selected lyric lines cleanly to the system clipboard. */
internal fun formatLyricsForClipboard(
    song: Song?,
    lines: List<LyricLine>,
    includeSubtitle: Boolean,
    roman: Boolean,
): String = buildString {
    lines.forEachIndexed { idx, line ->
        if (idx > 0) append('\n')
        append(line.text.trim())
        if (includeSubtitle) {
            line.playerSubtitle(roman)?.trim()?.takeIf(String::isNotBlank)?.let { sub ->
                append('\n').append(sub)
            }
        }
    }
    if (song != null && song.title.isNotBlank()) {
        append("\n\n——《").append(song.title.trim()).append('》')
        val artist = song.displayArtist.trim()
        if (artist.isNotBlank()) append(' ').append(artist)
    }
}.trim()

internal fun copyLyricsToClipboard(
    context: Context,
    song: Song?,
    lines: List<LyricLine>,
    includeSubtitle: Boolean,
    roman: Boolean,
): Boolean {
    if (lines.isEmpty()) return false
    val text = formatLyricsForClipboard(song, lines, includeSubtitle, roman)
    if (text.isBlank()) return false
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
    clipboard.setPrimaryClip(ClipData.newPlainText(song?.title ?: "松果歌词", text))
    return true
}

/**
 * Renders a high-resolution soft-liquid-glass lyric share card PNG using the song's real album
 * artwork and ambient palette colors, caches it under `cacheDir/lyric-shares/`, and launches the
 * system share sheet via the existing FileProvider.
 */
internal suspend fun shareLyricsCard(
    context: Context,
    song: Song?,
    lines: List<LyricLine>,
    includeSubtitle: Boolean,
    roman: Boolean,
    paletteColors: List<Color>,
): Boolean {
    if (lines.isEmpty()) return false
    val file = withContext(Dispatchers.IO) {
        runCatching {
            val cover = song?.albumArtUri?.let { loadShareArtworkBitmap(context, it.toString()) }
            val bitmap = renderLyricSharePoster(
                song = song,
                lines = lines,
                includeSubtitle = includeSubtitle,
                roman = roman,
                paletteColors = paletteColors,
                cover = cover,
            )
            val dir = File(context.cacheDir, "lyric-shares").apply { if (!exists()) mkdirs() }
            // Keep at most 4 recent share posters in cache.
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach { it.delete() }
            val out = File(dir, "song_lyric_${System.currentTimeMillis()}.png")
            FileOutputStream(out).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 96, stream)
            }
            bitmap.recycle()
            out
        }.getOrNull()
    } ?: return false

    return runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, formatLyricsForClipboard(song, lines, includeSubtitle, roman))
            clipData = android.content.ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "分享歌词卡片").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(chooser)
        true
    }.getOrDefault(false)
}

private suspend fun loadShareArtworkBitmap(context: Context, uri: String): Bitmap? = runCatching {
    val request = ImageRequest.Builder(context)
        .data(uri)
        .size(Size(360, 360))
        .allowHardware(false)
        .crossfade(false)
        .build()
    val result = context.imageLoader.execute(request) as? SuccessResult ?: return@runCatching null
    val drawable = result.image.asDrawable(context.resources)
    (drawable as? BitmapDrawable)?.bitmap ?: drawable.toBitmap()
}.getOrNull()

private fun renderLyricSharePoster(
    song: Song?,
    lines: List<LyricLine>,
    includeSubtitle: Boolean,
    roman: Boolean,
    paletteColors: List<Color>,
    cover: Bitmap?,
): Bitmap {
    val width = 1080
    val outerPad = 72f
    val cardPad = 64f
    val textWidth = (width - (outerPad + cardPad) * 2f).toInt().coerceAtLeast(300)

    val mainPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(245, 255, 255, 255)
        textSize = 50f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(178, 255, 255, 255)
        textSize = 32f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(242, 255, 255, 255)
        textSize = 40f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(175, 255, 255, 255)
        textSize = 30f
    }
    val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(135, 255, 255, 255)
        textSize = 26f
        letterSpacing = 0.08f
    }

    val measuredRows = lines.map { line ->
        val mainLayout = StaticLayout.Builder.obtain(line.text.trim(), 0, line.text.trim().length, mainPaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(10f, 1.12f)
            .build()
        val subText = if (includeSubtitle) line.playerSubtitle(roman)?.trim()?.takeIf(String::isNotBlank) else null
        val subLayout = subText?.let {
            StaticLayout.Builder.obtain(it, 0, it.length, subPaint, textWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(6f, 1.08f)
                .build()
        }
        mainLayout to subLayout
    }

    val headerHeight = 148f
    val lyricsHeight = measuredRows.fold(0f) { acc, (main, sub) ->
        acc + main.height + (sub?.let { 10f + it.height } ?: 0f) + 34f
    }.coerceAtLeast(160f)
    val footerHeight = 84f
    val cardHeight = cardPad + headerHeight + 40f + lyricsHeight + footerHeight + cardPad
    val height = (cardHeight + outerPad * 2f).toInt().coerceIn(960, 2800)

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    // 1. Rich ambient gradient background derived from real song palette.
    val primaryArgb = paletteColors.getOrNull(0)?.toArgb() ?: AndroidColor.rgb(34, 52, 68)
    val accentArgb = paletteColors.getOrNull(1)?.toArgb() ?: AndroidColor.rgb(58, 76, 94)
    val deepTop = darkenArgb(primaryArgb, 0.48f)
    val deepBottom = darkenArgb(accentArgb, 0.30f)
    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), deepTop, deepBottom, Shader.TileMode.CLAMP)
    }
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

    // Soft ambient color blooms behind the glass card.
    val bloomPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    bloomPaint.shader = RadialGradient(
        width * 0.22f, height * 0.18f, width * 0.65f,
        intArrayOf(withAlpha(primaryArgb, 130), withAlpha(primaryArgb, 0)),
        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
    )
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bloomPaint)
    bloomPaint.shader = RadialGradient(
        width * 0.82f, height * 0.82f, width * 0.62f,
        intArrayOf(withAlpha(accentArgb, 115), withAlpha(accentArgb, 0)),
        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
    )
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bloomPaint)

    // 2. Frosted liquid-glass card shell + top specular rim highlight.
    val cardRect = RectF(outerPad, outerPad, width - outerPad, height - outerPad)
    val cornerRadius = 48f
    val glassFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
            AndroidColor.argb(56, 255, 255, 255),
            AndroidColor.argb(26, 255, 255, 255),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRoundRect(cardRect, cornerRadius, cornerRadius, glassFill)
    val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        shader = LinearGradient(
            cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
            AndroidColor.argb(128, 255, 255, 255),
            AndroidColor.argb(38, 255, 255, 255),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRoundRect(cardRect, cornerRadius, cornerRadius, rimPaint)

    // 3. Song artwork + title + artist header.
    val innerLeft = cardRect.left + cardPad
    var y = cardRect.top + cardPad
    val artSize = 128f
    val artRect = RectF(innerLeft, y, innerLeft + artSize, y + artSize)
    if (cover != null && !cover.isRecycled) {
        val clipPath = Path().apply { addRoundRect(artRect, 24f, 24f, Path.Direction.CW) }
        val save = canvas.save()
        canvas.clipPath(clipPath)
        val scale = maxOf(artSize / cover.width, artSize / cover.height)
        val dx = artRect.left + (artSize - cover.width * scale) * 0.5f
        val dy = artRect.top + (artSize - cover.height * scale) * 0.5f
        canvas.translate(dx, dy)
        canvas.scale(scale, scale)
        canvas.drawBitmap(cover, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        canvas.restoreToCount(save)
    } else {
        val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(primaryArgb, 180)
        }
        canvas.drawRoundRect(artRect, 24f, 24f, placeholderPaint)
    }
    val metaLeft = innerLeft + artSize + 32f
    val metaWidth = (cardRect.right - cardPad - metaLeft).toInt().coerceAtLeast(120)
    val titleText = song?.title?.takeIf(String::isNotBlank) ?: "松果 SONG"
    val artistText = song?.displayArtist.orEmpty()
    val titleLayout = StaticLayout.Builder.obtain(titleText, 0, titleText.length, titlePaint, metaWidth)
        .setMaxLines(1)
        .setEllipsize(android.text.TextUtils.TruncateAt.END)
        .build()
    val artistLayout = StaticLayout.Builder.obtain(artistText, 0, artistText.length, artistPaint, metaWidth)
        .setMaxLines(1)
        .setEllipsize(android.text.TextUtils.TruncateAt.END)
        .build()
    val metaTotalH = titleLayout.height + 10f + artistLayout.height
    val metaTop = y + (artSize - metaTotalH) * 0.5f
    canvas.save()
    canvas.translate(metaLeft, metaTop)
    titleLayout.draw(canvas)
    canvas.translate(0f, titleLayout.height + 10f)
    artistLayout.draw(canvas)
    canvas.restore()

    y += headerHeight
    // Hairline separator
    val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(42, 255, 255, 255)
        strokeWidth = 2f
    }
    canvas.drawLine(innerLeft, y, cardRect.right - cardPad, y, dividerPaint)
    y += 42f

    // 4. Selected lyric lines + subtitles, strictly clipped above footer mark.
    val footerY = cardRect.bottom - cardPad + 6f
    val lyricsMaxBottom = (footerY - 48f).coerceAtLeast(y)
    canvas.save()
    canvas.clipRect(innerLeft, y, cardRect.right - cardPad, lyricsMaxBottom)
    for ((main, sub) in measuredRows) {
        if (y >= lyricsMaxBottom) break
        canvas.save()
        canvas.translate(innerLeft, y)
        main.draw(canvas)
        y += main.height
        if (sub != null) {
            y += 10f
            canvas.translate(0f, main.height + 10f)
            sub.draw(canvas)
            y += sub.height
        }
        canvas.restore()
        y += 34f
    }
    canvas.restore()

    // 5. Subtle 松果 SONG footer mark.
    canvas.drawText("松果 SONG", innerLeft, footerY, brandPaint)

    return bitmap
}

private fun darkenArgb(argb: Int, factor: Float): Int {
    val r = (AndroidColor.red(argb) * factor).toInt().coerceIn(8, 255)
    val g = (AndroidColor.green(argb) * factor).toInt().coerceIn(10, 255)
    val b = (AndroidColor.blue(argb) * factor).toInt().coerceIn(14, 255)
    return AndroidColor.rgb(r, g, b)
}

private fun withAlpha(argb: Int, alpha: Int): Int =
    AndroidColor.argb(alpha.coerceIn(0, 255), AndroidColor.red(argb), AndroidColor.green(argb), AndroidColor.blue(argb))
