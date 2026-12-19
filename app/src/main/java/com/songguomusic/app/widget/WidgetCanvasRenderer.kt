package com.songguomusic.app.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class RenderedWidgetSurface(
    val bitmap: Bitmap,
    val primaryTextColor: Int,
    val secondaryTextColor: Int,
    val lyricTextColor: Int,
    val iconTintColor: Int,
    val useLightInk: Boolean,
)

internal data class WidgetExtractedColors(
    val primary: Int,
    val secondary: Int,
    val accent: Int,
)

internal fun resolveEffectiveDark(tone: WidgetToneMode, isSystemDark: Boolean): Boolean = when (tone) {
    WidgetToneMode.AUTO -> isSystemDark
    WidgetToneMode.DARK -> true
    WidgetToneMode.LIGHT -> false
}

internal fun computeRelativeLuminance(argb: Int): Double {
    fun channel(c: Int): Double {
        val s = (c and 0xFF) / 255.0
        return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * channel(argb shr 16) + 0.7152 * channel(argb shr 8) + 0.0722 * channel(argb)
}

internal fun shouldUseLightInkForStyle(
    style: PlaybackWidgetStyle,
    effectiveDark: Boolean,
    opacityPercent: Int,
): Boolean = when (style) {
    PlaybackWidgetStyle.FULL_COVER -> true
    PlaybackWidgetStyle.AMBIENT_GLASS -> effectiveDark || opacityPercent < 62
    PlaybackWidgetStyle.FROSTED_GLASS -> effectiveDark
}

internal object WidgetCanvasRenderer {

    private val defaultDarkColors = WidgetExtractedColors(
        primary = 0xFF28425E.toInt(),
        secondary = 0xFF1A2538.toInt(),
        accent = 0xFF68B6FF.toInt(),
    )

    private val defaultLightColors = WidgetExtractedColors(
        primary = 0xFFD9E8F6.toInt(),
        secondary = 0xFFEDE6F6.toInt(),
        accent = 0xFF2C6CB0.toInt(),
    )

    @Volatile private var cachedPaletteKey: Long = 0L
    @Volatile private var cachedPaletteDark: Boolean = false
    @Volatile private var cachedPaletteColors: WidgetExtractedColors? = null
    @Volatile private var cachedWashKey: Long = 0L
    @Volatile private var cachedWashBitmap: Bitmap? = null

    private fun coverCacheKey(cover: Bitmap): Long =
        (System.identityHashCode(cover).toLong() shl 32) xor
            ((cover.width.toLong() and 0xFFFFL) shl 16) xor
            (cover.height.toLong() and 0xFFFFL)

    fun extractColors(cover: Bitmap?, effectiveDark: Boolean): WidgetExtractedColors {
        if (cover == null || cover.isRecycled || cover.width <= 0 || cover.height <= 0) {
            return if (effectiveDark) defaultDarkColors else defaultLightColors
        }
        val key = coverCacheKey(cover)
        cachedPaletteColors?.takeIf { cachedPaletteKey == key && cachedPaletteDark == effectiveDark }?.let {
            return it
        }
        return runCatching {
            val palette = Palette.from(cover).maximumColorCount(12).generate()
            val fallback = if (effectiveDark) defaultDarkColors else defaultLightColors
            val primary = if (effectiveDark) {
                palette.getDarkVibrantColor(
                    palette.getDarkMutedColor(
                        palette.getDominantColor(fallback.primary),
                    ),
                )
            } else {
                palette.getLightMutedColor(
                    palette.getLightVibrantColor(
                        palette.getDominantColor(fallback.primary),
                    ),
                )
            }
            val secondary = if (effectiveDark) {
                palette.getDarkMutedColor(
                    palette.getMutedColor(ColorUtils.blendARGB(primary, 0xFF0E131C.toInt(), 0.45f)),
                )
            } else {
                palette.getMutedColor(
                    ColorUtils.blendARGB(primary, 0xFFF4F6FA.toInt(), 0.55f),
                )
            }
            val accent = palette.getVibrantColor(
                palette.getLightVibrantColor(
                    palette.getDominantColor(fallback.accent),
                ),
            )
            WidgetExtractedColors(primary = primary, secondary = secondary, accent = accent).also {
                cachedPaletteKey = key
                cachedPaletteDark = effectiveDark
                cachedPaletteColors = it
            }
        }.getOrElse {
            if (effectiveDark) defaultDarkColors else defaultLightColors
        }
    }

    /** Renders the liquid-glass backdrop Bitmap for the Playback widget in any of the 3 styles. */
    fun renderPlaybackCardBackdrop(
        widthPx: Int,
        heightPx: Int,
        cornerRadiusPx: Float,
        style: PlaybackWidgetStyle,
        coverBitmap: Bitmap?,
        opacityPercent: Int,
        isSystemDark: Boolean,
        tone: WidgetToneMode,
        bottomAnchoredOverlay: Boolean = false,
        clipAndDrawRim: Boolean = true,
    ): RenderedWidgetSurface {
        val w = widthPx.coerceAtLeast(64)
        val h = heightPx.coerceAtLeast(64)
        val clampedOpacity = clampWidgetOpacity(opacityPercent)
        val opacityFrac = clampedOpacity / 100f
        val effectiveDark = resolveEffectiveDark(tone, isSystemDark)
        val useLightInk = shouldUseLightInkForStyle(style, effectiveDark, clampedOpacity)
        val colors = extractColors(coverBitmap, effectiveDark)

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())

        canvas.save()
        if (clipAndDrawRim && cornerRadiusPx > 0.5f) {
            val clipPath = Path().apply { addRoundRect(rect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW) }
            canvas.clipPath(clipPath)
        }

        when (style) {
            PlaybackWidgetStyle.AMBIENT_GLASS -> {
                drawAmbientGlassBackdrop(canvas, rect, coverBitmap, colors, opacityFrac, useLightInk)
            }
            PlaybackWidgetStyle.FROSTED_GLASS -> {
                drawFrostedGlassBackdrop(canvas, rect, colors, opacityFrac, useLightInk)
            }
            PlaybackWidgetStyle.FULL_COVER -> {
                drawFullCoverBackdrop(canvas, rect, coverBitmap, colors, opacityFrac, bottomAnchoredOverlay)
            }
        }

        // Signature Liquid Glass specular rim & top inner sheen (when not handled by system outline overlay)
        if (clipAndDrawRim) {
            drawLiquidGlassRim(canvas, rect, cornerRadiusPx, useLightInk, style == PlaybackWidgetStyle.FULL_COVER, opacityFrac)
        }
        canvas.restore()

        val primaryText = if (useLightInk) 0xFFFFFFFF.toInt() else 0xFF151922.toInt()
        val secondaryText = if (useLightInk) 0xCCFFFFFF.toInt() else 0xB3151922.toInt()
        val lyricText = if (useLightInk) {
            ColorUtils.blendARGB(0xFFFFFFFF.toInt(), brightenColor(colors.accent, 0.55f), 0.25f)
        } else {
            ColorUtils.blendARGB(0xFF1B2432.toInt(), darkenColor(colors.accent, 0.35f), 0.28f)
        }
        val iconTint = if (useLightInk) 0xF5FFFFFF.toInt() else 0xEB151922.toInt()

        return RenderedWidgetSurface(
            bitmap = out,
            primaryTextColor = primaryText,
            secondaryTextColor = secondaryText,
            lyricTextColor = lyricText,
            iconTintColor = iconTint,
            useLightInk = useLightInk,
        )
    }

    private fun drawAmbientGlassBackdrop(
        canvas: Canvas,
        rect: RectF,
        coverBitmap: Bitmap?,
        colors: WidgetExtractedColors,
        opacityFrac: Float,
        useLightInk: Boolean,
    ) {
        if (opacityFrac <= 0.001f) return
        val w = rect.width()
        val h = rect.height()
        val baseStart = if (useLightInk) {
            ColorUtils.blendARGB(colors.primary, 0xFF111722.toInt(), 0.38f)
        } else {
            ColorUtils.blendARGB(colors.primary, 0xFFF7F9FD.toInt(), 0.52f)
        }
        val baseEnd = if (useLightInk) {
            ColorUtils.blendARGB(colors.secondary, 0xFF0A0F18.toInt(), 0.55f)
        } else {
            ColorUtils.blendARGB(colors.secondary, 0xFFEEF2F8.toInt(), 0.58f)
        }

        val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    applyAlpha(baseStart, (opacityFrac * 0.94f).coerceIn(0f, 0.98f)),
                    applyAlpha(baseEnd, (opacityFrac * 0.98f).coerceIn(0f, 1.0f)),
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(rect, gradPaint)

        // Cached blurred cover wash for smooth 120Hz transparency scrubbing
        val blurred = coverBitmap?.let { obtainCachedBlurredWash(it, 42, 4) }
        if (blurred != null && !blurred.isRecycled) {
            val washPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = ((if (useLightInk) 0.54f else 0.30f) * opacityFrac * 255f).roundToInt().coerceIn(0, 175)
            }
            drawCenterCrop(canvas, blurred, rect, washPaint)
        }

        // Dual soft aurora glow lobes (vibrant cover-driven diffusion even on light albums)
        val lobe1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.16f, h * 0.14f, max(w, h) * 0.78f,
                intArrayOf(
                    applyAlpha(
                        if (useLightInk) brightenColor(colors.accent, 0.25f) else colors.accent,
                        ((if (useLightInk) 0.42f else 0.34f) * opacityFrac).coerceIn(0f, 0.46f),
                    ),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(rect, lobe1)

        val lobe2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.86f, h * 0.85f, max(w, h) * 0.74f,
                intArrayOf(
                    applyAlpha(
                        if (useLightInk) colors.primary else ColorUtils.blendARGB(colors.accent, colors.primary, 0.45f),
                        ((if (useLightInk) 0.34f else 0.24f) * opacityFrac).coerceIn(0f, 0.38f),
                    ),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(rect, lobe2)

        // Contrast veil so foreground typography always stays razor crisp
        val veilColor = if (useLightInk) 0xFF0A0E16.toInt() else 0xFFFFFFFF.toInt()
        val veilAlpha = if (useLightInk) (0.28f * opacityFrac) else (0.26f * opacityFrac)
        canvas.drawColor(applyAlpha(veilColor, veilAlpha))

        // Subtle glass specular top wash
        val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h * 0.55f,
                intArrayOf(
                    applyAlpha(0xFFFFFFFF.toInt(), (if (useLightInk) 0.14f else 0.36f) * opacityFrac),
                    Color.TRANSPARENT,
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(rect, sheenPaint)
    }

    private fun drawFrostedGlassBackdrop(
        canvas: Canvas,
        rect: RectF,
        colors: WidgetExtractedColors,
        opacityFrac: Float,
        useLightInk: Boolean,
    ) {
        if (opacityFrac <= 0.001f) return
        val w = rect.width()
        val h = rect.height()
        val topBase = if (useLightInk) 0xFF1F242E.toInt() else 0xFFFDFEFF.toInt()
        val bottomBase = if (useLightInk) 0xFF131720.toInt() else 0xFFEFF3FA.toInt()
        val alphaTop = ((if (useLightInk) 0.78f else 0.86f) * opacityFrac).coerceIn(0f, 0.94f)
        val alphaBottom = ((if (useLightInk) 0.84f else 0.90f) * opacityFrac).coerceIn(0f, 0.96f)

        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w * 0.4f, h,
                intArrayOf(applyAlpha(topBase, alphaTop), applyAlpha(bottomBase, alphaBottom)),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(rect, basePaint)

        // Whisper-soft album color tint in top-left corner
        val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.16f, h * 0.22f, max(w, h) * 0.65f,
                intArrayOf(
                    applyAlpha(colors.accent, if (useLightInk) 0.16f * opacityFrac else 0.12f * opacityFrac),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(rect, tintPaint)

        // Soft frost top sheen
        val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h * 0.48f,
                intArrayOf(
                    applyAlpha(0xFFFFFFFF.toInt(), (if (useLightInk) 0.12f else 0.34f) * opacityFrac),
                    Color.TRANSPARENT,
                ),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(rect, sheenPaint)
    }

    private fun drawFullCoverBackdrop(
        canvas: Canvas,
        rect: RectF,
        coverBitmap: Bitmap?,
        colors: WidgetExtractedColors,
        opacityFrac: Float,
        bottomAnchoredOverlay: Boolean = false,
    ) {
        if (opacityFrac <= 0.001f) return
        val h = rect.height()
        if (coverBitmap != null && !coverBitmap.isRecycled) {
            val coverPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (opacityFrac.coerceIn(0f, 1.0f) * 255f).roundToInt()
            }
            drawCenterCrop(canvas, coverBitmap, rect, coverPaint)
        } else {
            val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, rect.width(), h,
                    intArrayOf(
                        applyAlpha(defaultDarkColors.primary, opacityFrac),
                        applyAlpha(defaultDarkColors.secondary, opacityFrac),
                    ),
                    null,
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(rect, fallbackPaint)
        }

        val scrimDeep = ColorUtils.blendARGB(colors.secondary, 0xFF06090F.toInt(), 0.74f)
        val topLuminance = sampleTopRegionLuminance(coverBitmap)
        val scrimPaint = if (bottomAnchoredOverlay) {
            // 2×2 Full-Cover square card: dual-end adaptive scrim protects top Title/Artist/Lyric even on bright
            // white covers, opens up across the center to showcase album artwork, and cradles bottom 3 controls.
            val topAlpha = ((0.38f + ((topLuminance - 0.30).coerceIn(0.0, 0.70).toFloat() * 0.42f))
                .coerceIn(0.38f, 0.68f)) * opacityFrac
            val upperMidAlpha = (topAlpha * 0.82f)
            val centerAlpha = (topAlpha * 0.52f)
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(
                        applyAlpha(scrimDeep, topAlpha),
                        applyAlpha(scrimDeep, upperMidAlpha),
                        applyAlpha(scrimDeep, centerAlpha),
                        applyAlpha(scrimDeep, 0.74f * opacityFrac),
                    ),
                    floatArrayOf(0f, 0.42f, 0.68f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
        } else {
            // 4×2 Full-Cover card: adaptive top + bottom scrim protects white top typography on bright covers.
            val topScrimAlpha = ((0.22f + ((topLuminance - 0.35).coerceIn(0.0, 0.65).toFloat() * 0.48f))
                .coerceIn(0.22f, 0.54f)) * opacityFrac
            val midScrimAlpha = (topScrimAlpha + 0.12f * opacityFrac).coerceIn(0f, 0.62f * opacityFrac)
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(
                        applyAlpha(scrimDeep, topScrimAlpha),
                        applyAlpha(scrimDeep, midScrimAlpha),
                        applyAlpha(scrimDeep, 0.76f * opacityFrac),
                        applyAlpha(scrimDeep, 0.92f * opacityFrac),
                    ),
                    floatArrayOf(0f, 0.36f, 0.72f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
        }
        canvas.drawRect(rect, scrimPaint)
    }

    private fun sampleTopRegionLuminance(bitmap: Bitmap?): Double {
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return 0.2
        val w = bitmap.width
        val h = (bitmap.height * 0.5f).roundToInt().coerceAtLeast(1)
        val stepX = (w / 10).coerceAtLeast(1)
        val stepY = (h / 6).coerceAtLeast(1)
        var sum = 0.0
        var count = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                sum += computeRelativeLuminance(bitmap.getPixel(x, y))
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count > 0) sum / count else 0.2
    }

    private fun drawLiquidGlassRim(
        canvas: Canvas,
        rect: RectF,
        cornerRadiusPx: Float,
        useLightInk: Boolean,
        isFullCover: Boolean,
        opacityFrac: Float = 1f,
    ) {
        val rimFade = (opacityFrac / 0.18f).coerceIn(0f, 1f)
        if (rimFade <= 0.001f) return
        val strokeWidth = max(1.25f, min(rect.width(), rect.height()) * 0.009f)
        val inset = strokeWidth * 0.5f
        val borderRect = RectF(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset)
        val topAlpha = (when {
            isFullCover -> 0.34f
            useLightInk -> 0.38f
            else -> 0.72f
        }) * rimFade
        val midAlpha = (when {
            isFullCover -> 0.12f
            useLightInk -> 0.14f
            else -> 0.26f
        }) * rimFade
        val bottomAlpha = (when {
            isFullCover -> 0.20f
            useLightInk -> 0.22f
            else -> 0.16f
        }) * rimFade
        val rimColor = if (useLightInk || isFullCover) 0xFFFFFFFF.toInt() else 0xFFFFFFFF.toInt()
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            shader = LinearGradient(
                borderRect.left, borderRect.top, borderRect.right, borderRect.bottom,
                intArrayOf(
                    applyAlpha(rimColor, topAlpha),
                    applyAlpha(rimColor, midAlpha),
                    applyAlpha(rimColor, bottomAlpha),
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(
            borderRect,
            (cornerRadiusPx - inset).coerceAtLeast(0f),
            (cornerRadiusPx - inset).coerceAtLeast(0f),
            borderPaint,
        )
    }

    /** Renders a crisp rounded square cover thumbnail with subtle glass rim. */
    fun renderRoundedCover(
        source: Bitmap?,
        sizePx: Int,
        cornerRadiusPx: Float,
        isDark: Boolean,
    ): Bitmap {
        val size = sizePx.coerceAtLeast(32)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        val path = Path().apply { addRoundRect(rect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW) }

        canvas.save()
        canvas.clipPath(path)
        if (source != null && !source.isRecycled) {
            drawCenterCrop(canvas, source, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size.toFloat(), size.toFloat(),
                    if (isDark) intArrayOf(0xFF2D3C52.toInt(), 0xFF1A2230.toInt())
                    else intArrayOf(0xFFDDE7F3.toInt(), 0xFFCBD9EC.toInt()),
                    null,
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(rect, bg)
            // Minimal geometric music note emblem
            val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isDark) 0xA8FFFFFF.toInt() else 0x80253447.toInt()
                style = Paint.Style.FILL
            }
            val cx = size * 0.46f
            val cy = size * 0.62f
            val r = size * 0.11f
            canvas.drawCircle(cx, cy, r, notePaint)
            canvas.drawRect(cx + r * 0.45f, size * 0.28f, cx + r * 1.15f, cy, notePaint)
            val flag = Path().apply {
                moveTo(cx + r * 0.45f, size * 0.28f)
                lineTo(cx + r * 2.5f, size * 0.22f)
                lineTo(cx + r * 2.5f, size * 0.35f)
                lineTo(cx + r * 0.45f, size * 0.41f)
                close()
            }
            canvas.drawPath(flag, notePaint)
        }
        // Hairline inner specular stroke
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, size * 0.012f)
            color = if (isDark) 0x38FFFFFF.toInt() else 0x4DFFFFFF.toInt()
        }
        canvas.drawRoundRect(
            RectF(0.6f, 0.6f, size - 0.6f, size - 0.6f),
            cornerRadiusPx,
            cornerRadiusPx,
            rim,
        )
        canvas.restore()
        return out
    }

    /**
     * Renders the complete Listening Wall composite glass card (backdrop + real cover grid).
     * Text metrics on the left (4x2) or top (4x4) remain crisp native TextViews overlaid in RemoteViews.
     */
    fun renderListeningWallCard(
        widthPx: Int,
        heightPx: Int,
        cornerRadiusPx: Float,
        compact4x2: Boolean,
        today: LocalDate,
        dayCovers: Map<LocalDate, Bitmap>,
        opacityPercent: Int,
        isSystemDark: Boolean,
        tone: WidgetToneMode,
        clipAndDrawRim: Boolean = true,
    ): RenderedWidgetSurface {
        val w = widthPx.coerceAtLeast(120)
        val h = heightPx.coerceAtLeast(100)
        val effectiveDark = resolveEffectiveDark(tone, isSystemDark)
        val opacityFrac = clampWidgetOpacity(opacityPercent) / 100f
        val heroCover = dayCovers[today] ?: dayCovers.entries.maxByOrNull { it.key }?.value
        val colors = extractColors(heroCover, effectiveDark)

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())

        canvas.save()
        if (clipAndDrawRim && cornerRadiusPx > 0.5f) {
            val clipPath = Path().apply { addRoundRect(rect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW) }
            canvas.clipPath(clipPath)
        }
        drawFrostedGlassBackdrop(canvas, rect, colors, opacityFrac, effectiveDark)

        // Subtle second aurora tint from the latest listening cover
        if (heroCover != null) {
            val wash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.78f, h * 0.55f, max(w, h) * 0.65f,
                    intArrayOf(
                        applyAlpha(colors.primary, (if (effectiveDark) 0.24f else 0.14f) * opacityFrac),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(rect, wash)
        }

        if (compact4x2) {
            drawCompactListeningGrid(canvas, w, h, today, dayCovers, effectiveDark)
        } else {
            drawCalendarListeningGrid(canvas, w, h, today, dayCovers, effectiveDark, colors.accent)
        }

        if (clipAndDrawRim) {
            drawLiquidGlassRim(canvas, rect, cornerRadiusPx, effectiveDark, isFullCover = false, opacityFrac = opacityFrac)
        }
        canvas.restore()

        val primaryText = if (effectiveDark) 0xFFFFFFFF.toInt() else 0xFF151922.toInt()
        val secondaryText = if (effectiveDark) 0xC2FFFFFF.toInt() else 0xAD151922.toInt()
        val accentText = if (effectiveDark) brightenColor(colors.accent, 0.45f) else darkenColor(colors.accent, 0.22f)
        val iconTint = if (effectiveDark) 0xEEFFFFFF.toInt() else 0xE6151922.toInt()

        return RenderedWidgetSurface(
            bitmap = out,
            primaryTextColor = primaryText,
            secondaryTextColor = secondaryText,
            lyricTextColor = accentText,
            iconTintColor = iconTint,
            useLightInk = effectiveDark,
        )
    }

    /** 4x2 right-side mosaic: 5 cols x 3 rows of the most recent 15 calendar days (ending today). */
    private fun drawCompactListeningGrid(
        canvas: Canvas,
        w: Int,
        h: Int,
        today: LocalDate,
        dayCovers: Map<LocalDate, Bitmap>,
        isDark: Boolean,
    ) {
        val cols = 5
        val rows = 3
        val gridLeft = w * 0.435f
        val gridRight = w * 0.948f
        val gridTop = h * 0.11f
        val gridBottom = h * 0.89f
        val gap = max(6f, w * 0.013f)
        val cellW = (gridRight - gridLeft - gap * (cols - 1)) / cols
        val cellH = (gridBottom - gridTop - gap * (rows - 1)) / rows
        val cellSize = min(cellW, cellH)
        val totalGridW = cellSize * cols + gap * (cols - 1)
        val totalGridH = cellSize * rows + gap * (rows - 1)
        val startX = gridLeft + ((gridRight - gridLeft) - totalGridW) * 0.5f
        val startY = gridTop + ((gridBottom - gridTop) - totalGridH) * 0.5f
        val cellRadius = cellSize * 0.21f

        val emptyFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) 0x22FFFFFF.toInt() else 0x1A151922.toInt()
        }
        val emptyBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.2f, cellSize * 0.015f)
            color = if (isDark) 0x2AFFFFFF.toInt() else 0x24151922.toInt()
        }
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val totalCells = cols * rows
        val startDate = today.minusDays((totalCells - 1).toLong())

        for (index in 0 until totalCells) {
            val row = index / cols
            val col = index % cols
            val left = startX + col * (cellSize + gap)
            val top = startY + row * (cellSize + gap)
            val cellRect = RectF(left, top, left + cellSize, top + cellSize)
            val date = startDate.plusDays(index.toLong())
            val bmp = dayCovers[date]
            if (bmp != null && !bmp.isRecycled) {
                canvas.save()
                val p = Path().apply { addRoundRect(cellRect, cellRadius, cellRadius, Path.Direction.CW) }
                canvas.clipPath(p)
                drawCenterCrop(canvas, bmp, cellRect, imgPaint)
                canvas.restore()
                // Crisp subtle border on cover tiles
                canvas.drawRoundRect(cellRect, cellRadius, cellRadius, emptyBorder)
            } else {
                canvas.drawRoundRect(cellRect, cellRadius, cellRadius, emptyFill)
            }
            if (date == today) {
                val todayRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = max(2.2f, cellSize * 0.044f)
                    color = if (isDark) 0xE6FFFFFF.toInt() else 0xD91A2433.toInt()
                }
                canvas.drawRoundRect(cellRect, cellRadius, cellRadius, todayRing)
            }
        }
    }

    /** 4x4 expanded listening calendar: 7 columns (Mon..Sun) x 5 recent weeks ending on today's week. */
    private fun drawCalendarListeningGrid(
        canvas: Canvas,
        w: Int,
        h: Int,
        today: LocalDate,
        dayCovers: Map<LocalDate, Bitmap>,
        isDark: Boolean,
        accentColor: Int,
    ) {
        val cols = 7
        val rows = 5
        val horizontalPad = w * 0.046f
        val gap = max(6f, w * 0.0135f)
        val availW = w - horizontalPad * 2f
        val gridAreaTop = h * 0.215f
        val gridBottom = h * 0.946f
        val availH = gridBottom - gridAreaTop
        val cellSize = min((availW - gap * (cols - 1)) / cols, (availH - gap * (rows - 1)) / rows)
        val totalGridW = cellSize * cols + gap * (cols - 1)
        val totalGridH = cellSize * rows + gap * (rows - 1)
        val startX = (w - totalGridW) * 0.5f
        val startY = gridAreaTop + (availH - totalGridH) * 0.42f
        val weekdayY = startY - max(14f, cellSize * 0.24f)
        val cellRadius = cellSize * 0.20f

        // Weekday labels positioned cleanly above row 0
        val labels = arrayOf("一", "二", "三", "四", "五", "六", "日")
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = if (isDark) 0xA6FFFFFF.toInt() else 0x99151922.toInt()
            textSize = max(14f, cellSize * 0.255f)
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        for (c in 0 until cols) {
            val cx = startX + c * (cellSize + gap) + cellSize * 0.5f
            canvas.drawText(labels[c], cx, weekdayY, labelPaint)
        }

        // Compute Monday of today's week, then go back 4 weeks -> 5 weeks (35 cells)
        val mondayOfThisWeek = today.with(DayOfWeek.MONDAY)
        val firstCellDate = mondayOfThisWeek.minusWeeks((rows - 1).toLong())

        val emptyFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) 0x20FFFFFF.toInt() else 0x17151922.toInt()
        }
        val futureFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) 0x0FFFFFFF.toInt() else 0x0B151922.toInt()
        }
        val tileStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.1f, cellSize * 0.013f)
            color = if (isDark) 0x2DFFFFFF.toInt() else 0x24151922.toInt()
        }
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val dayNumPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = max(14f, cellSize * 0.255f)
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val date = firstCellDate.plusDays((r * cols + c).toLong())
                val left = startX + c * (cellSize + gap)
                val top = startY + r * (cellSize + gap)
                val cellRect = RectF(left, top, left + cellSize, top + cellSize)
                val isFuture = date.isAfter(today)
                val bmp = if (isFuture) null else dayCovers[date]

                if (bmp != null && !bmp.isRecycled) {
                    canvas.save()
                    val p = Path().apply { addRoundRect(cellRect, cellRadius, cellRadius, Path.Direction.CW) }
                    canvas.clipPath(p)
                    drawCenterCrop(canvas, bmp, cellRect, imgPaint)
                    // Soft localized bottom-right corner scrim ONLY for real cover tiles
                    scrimPaint.shader = RadialGradient(
                        cellRect.right - cellSize * 0.05f,
                        cellRect.bottom - cellSize * 0.05f,
                        cellSize * 0.62f,
                        intArrayOf(0xAA000000.toInt(), 0x45000000.toInt(), Color.TRANSPARENT),
                        floatArrayOf(0f, 0.56f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    canvas.drawRect(cellRect, scrimPaint)
                    canvas.restore()
                    canvas.drawRoundRect(cellRect, cellRadius, cellRadius, tileStroke)
                    dayNumPaint.color = 0xF5FFFFFF.toInt()
                } else {
                    canvas.drawRoundRect(cellRect, cellRadius, cellRadius, if (isFuture) futureFill else emptyFill)
                    dayNumPaint.color = when {
                        isFuture -> if (isDark) 0x45FFFFFF.toInt() else 0x3D151922.toInt()
                        else -> if (isDark) 0x8CFFFFFF.toInt() else 0x7A151922.toInt()
                    }
                }
                val textX = cellRect.right - cellSize * 0.11f
                val textY = cellRect.bottom - cellSize * 0.11f
                canvas.drawText(date.dayOfMonth.toString(), textX, textY, dayNumPaint)

                if (date == today) {
                    val todayRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = max(2.4f, cellSize * 0.040f)
                        color = if (isDark) brightenColor(accentColor, 0.48f) else darkenColor(accentColor, 0.15f)
                    }
                    canvas.drawRoundRect(cellRect, cellRadius, cellRadius, todayRing)
                }
            }
        }
    }

    /** Renders a Discovery tile background (rounded cover with soft gradient scrim + glass rim). */
    fun renderDiscoveryTileBackdrop(
        coverBitmap: Bitmap?,
        widthPx: Int,
        heightPx: Int,
        cornerRadiusPx: Float,
        startColor: Int,
        endColor: Int,
        activeHighlight: Boolean,
    ): Bitmap {
        val w = widthPx.coerceAtLeast(48)
        val h = heightPx.coerceAtLeast(48)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())
        val path = Path().apply { addRoundRect(rect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW) }

        canvas.save()
        canvas.clipPath(path)

        val baseGrad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                intArrayOf(startColor, endColor),
                null,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(rect, baseGrad)

        if (coverBitmap != null && !coverBitmap.isRecycled) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = 215
            }
            drawCenterCrop(canvas, coverBitmap, rect, paint)
            val scrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    intArrayOf(
                        applyAlpha(startColor, 0.25f),
                        applyAlpha(endColor, 0.58f),
                        applyAlpha(0xFF0A0D14.toInt(), 0.78f),
                    ),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(rect, scrim)
        } else {
            val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    w * 0.2f, h * 0.15f, max(w, h) * 0.8f,
                    intArrayOf(0x36FFFFFF.toInt(), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(rect, sheen)
        }

        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = if (activeHighlight) 2.2f else 1.1f
            color = if (activeHighlight) 0xD9FFFFFF.toInt() else 0x42FFFFFF.toInt()
        }
        canvas.drawRoundRect(
            RectF(1f, 1f, w - 1f, h - 1f),
            cornerRadiusPx,
            cornerRadiusPx,
            rim,
        )
        canvas.restore()
        return out
    }

    private fun drawCenterCrop(canvas: Canvas, bitmap: Bitmap, dst: RectF, paint: Paint) {
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val scale = max(dst.width() / bw, dst.height() / bh)
        val dx = dst.left + (dst.width() - bw * scale) * 0.5f
        val dy = dst.top + (dst.height() - bh * scale) * 0.5f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        canvas.drawBitmap(bitmap, matrix, paint)
    }

    private fun obtainCachedBlurredWash(source: Bitmap, maxSide: Int, radius: Int): Bitmap? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        val key = coverCacheKey(source) xor (maxSide.toLong() shl 4) xor radius.toLong()
        cachedWashBitmap?.takeIf { !it.isRecycled && cachedWashKey == key }?.let { return it }
        val built = createBlurredWash(source, maxSide, radius) ?: return null
        cachedWashKey = key
        cachedWashBitmap = built
        return built
    }

    /** Fast pure-Kotlin 2-pass separable box blur on a tiny downsampled bitmap (API 26+, <2ms). */
    private fun createBlurredWash(source: Bitmap, maxSide: Int, radius: Int): Bitmap? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        val scale = maxSide.toFloat() / max(source.width, source.height).toFloat()
        val sw = (source.width * scale).roundToInt().coerceAtLeast(8)
        val sh = (source.height * scale).roundToInt().coerceAtLeast(8)
        val scaled = Bitmap.createScaledBitmap(source, sw, sh, true)
        val mutable = if (scaled.config == Bitmap.Config.ARGB_8888 && scaled.isMutable) {
            scaled
        } else {
            val copy = scaled.copy(Bitmap.Config.ARGB_8888, true)
            if (scaled !== source) scaled.recycle()
            copy
        }
        val pixels = IntArray(sw * sh)
        mutable.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        val scratch = IntArray(sw * sh)
        repeat(2) {
            boxBlurHorizontal(pixels, scratch, sw, sh, radius)
            boxBlurVertical(scratch, pixels, sw, sh, radius)
        }
        mutable.setPixels(pixels, 0, sw, 0, 0, sw, sh)
        return mutable
    }

    private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val div = radius * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (i in -radius..radius) {
                val p = src[row + i.coerceIn(0, w - 1)]
                rSum += (p shr 16) and 0xFF
                gSum += (p shr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val outP = src[row + (x - radius).coerceIn(0, w - 1)]
                val inP = src[row + (x + radius + 1).coerceIn(0, w - 1)]
                rSum += ((inP shr 16) and 0xFF) - ((outP shr 16) and 0xFF)
                gSum += ((inP shr 8) and 0xFF) - ((outP shr 8) and 0xFF)
                bSum += (inP and 0xFF) - (outP and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
        val div = radius * 2 + 1
        for (x in 0 until w) {
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (i in -radius..radius) {
                val p = src[i.coerceIn(0, h - 1) * w + x]
                rSum += (p shr 16) and 0xFF
                gSum += (p shr 8) and 0xFF
                bSum += p and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val outP = src[(y - radius).coerceIn(0, h - 1) * w + x]
                val inP = src[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                rSum += ((inP shr 16) and 0xFF) - ((outP shr 16) and 0xFF)
                gSum += ((inP shr 8) and 0xFF) - ((outP shr 8) and 0xFF)
                bSum += (inP and 0xFF) - (outP and 0xFF)
            }
        }
    }

    private val softLiquidIconCache = object : LruCache<String, Bitmap>(32) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    /**
     * Renders an in-app 3D Soft Liquid WebP control icon onto a compact ARGB_8888 Bitmap using
     * multiplicative modulation (matching Compose BlendMode.Modulate in SoftLiquidIcons.kt) so
     * all pearlescent 3D highlights & beveled shadows stay 100% consistent with the in-app player.
     * When [lightSurfaceShadow] is true (light glass cards), adds a delicate soft elevation shadow
     * behind the luminous pearl-white / coral-pink icon so it keeps exact in-app colors with crisp contrast.
     */
    fun renderSoftLiquidIcon(
        context: Context,
        @DrawableRes drawableRes: Int,
        tintArgb: Int?,
        alphaFrac: Float = 1f,
        sizePx: Int = 76,
        lightSurfaceShadow: Boolean = false,
    ): Bitmap? {
        val alphaInt = (alphaFrac.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        val cacheKey = "${drawableRes}_${tintArgb ?: 0}_${alphaInt}_${sizePx}_$lightSurfaceShadow"
        softLiquidIconCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }

        val src = runCatching {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            BitmapFactory.decodeResource(context.resources, drawableRes, opts)
        }.getOrNull() ?: return null

        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        // Leave subtle 4px breathing inset when adding soft shadow so blur never clips at bitmap edges
        val inset = if (lightSurfaceShadow) 4f else 0f
        val dst = RectF(inset, inset, sizePx - inset, sizePx - inset)

        if (lightSurfaceShadow) {
            val shadowAlpha = (0x58 * alphaFrac.coerceIn(0.45f, 1f)).roundToInt().coerceIn(0, 255)
            val shadowExtractPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                maskFilter = BlurMaskFilter(2.8f, BlurMaskFilter.Blur.NORMAL)
            }
            val shadowDrawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                color = (shadowAlpha shl 24) or 0x0F1520
            }
            val scaledIcon = Bitmap.createScaledBitmap(
                src,
                (dst.width()).roundToInt().coerceAtLeast(16),
                (dst.height()).roundToInt().coerceAtLeast(16),
                true,
            )
            val offset = IntArray(2)
            val alphaMask = runCatching { scaledIcon.extractAlpha(shadowExtractPaint, offset) }.getOrNull()
            if (alphaMask != null) {
                canvas.drawBitmap(alphaMask, dst.left + offset[0], dst.top + offset[1] + 1.2f, shadowDrawPaint)
                alphaMask.recycle()
            }
            if (scaledIcon !== src) scaledIcon.recycle()
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = alphaInt
            if (tintArgb != null) {
                colorFilter = PorterDuffColorFilter(tintArgb, PorterDuff.Mode.MULTIPLY)
            }
        }
        canvas.drawBitmap(src, null, dst, paint)
        src.recycle()
        softLiquidIconCache.put(cacheKey, out)
        return out
    }

    /**
     * Measures how much [text] overflows [slotWidthDp] as a fraction of slot width (<= 0f means it
     * fits cleanly on a single line and should remain a static TextView).
     */
    fun measureTextOverflowRatio(
        text: String,
        slotWidthDp: Float,
        textSizeSp: Float,
        bold: Boolean,
        fontScale: Float = 1f,
    ): Float {
        val clean = text.replace('\n', ' ').trim()
        if (clean.isEmpty() || slotWidthDp <= 1f) return 0f
        val clampedFontScale = fontScale.coerceIn(0.85f, 1.15f)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            textSize = textSizeSp * clampedFontScale
        }
        val measuredDp = paint.measureText(clean)
        val overflowDp = measuredDp - slotWidthDp * 0.98f
        return if (overflowDp <= 0f) 0f else overflowDp / slotWidthDp
    }

    private fun applyAlpha(argb: Int, alphaFrac: Float): Int {
        val a = (alphaFrac.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        return (argb and 0x00FFFFFF) or (a shl 24)
    }

    private fun brightenColor(argb: Int, ratio: Float): Int =
        ColorUtils.blendARGB(argb, 0xFFFFFFFF.toInt(), ratio.coerceIn(0f, 1f))

    private fun darkenColor(argb: Int, ratio: Float): Int =
        ColorUtils.blendARGB(argb, 0xFF0A0E16.toInt(), ratio.coerceIn(0f, 1f))
}
