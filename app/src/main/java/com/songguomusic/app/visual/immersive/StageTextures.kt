package com.songguomusic.app.visual.immersive

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import java.util.LinkedHashMap
import kotlin.math.max

internal data class StageTexture(val id: Int, val width: Int, val height: Int, val primaryHeight: Int = height)

/** Small, bounded caches. Canvas is used only when text/artwork changes, never during animation. */
internal class StageTextures {
    private val lyrics = LinkedHashMap<StageLyricTextureKey, StageTexture>(16, 0.75f, true)
    private val cards = LinkedHashMap<StageCardTextureKey, StageTexture>(12, 0.75f, true)

    fun lyric(text: String, translation: String?, textColorArgb: Int? = null): StageTexture {
        val key = StageLyricTextureKey(text, translation, textColorArgb)
        return lyrics[key] ?: makeLyric(text, translation, textColorArgb).also {
            lyrics[key] = it
            trim(lyrics, 16)
        }
    }

    fun hasCard(key: StageCardTextureKey): Boolean = cards.containsKey(key)

    fun peekCard(key: StageCardTextureKey): StageTexture? = cards[key]

    fun card(card: StageCard, width: Int = 1024, darkInk: Boolean = false, textColorArgb: Int? = null): StageTexture {
        val artwork = card.artwork?.takeUnless { it.isRecycled }
        val key = StageCardTextureKey(card.key, card.title, card.subtitle, artwork, artwork?.generationId ?: 0, width,
            darkInk, textColorArgb, card.sourceMark)
        return cards[key] ?: makeCard(card, width, darkInk, textColorArgb).also {
            cards[key] = it
            trim(cards, 12)
        }
    }

    private fun makeLyric(text: String, translation: String?, textColorArgb: Int?): StageTexture {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = stageTextColor(Color.WHITE, textColorArgb)
            textSize = 96f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        // Keep the current phrase readable without turning the whole artwork into a text panel.
        // Measure before truncating so long Chinese and Latin phrases share the same rule.
        fun measure() = StaticLayout.Builder.obtain(text, 0, text.length, paint, 928)
            .setIncludePad(false).setLineSpacing(3f, 1f).build()
        while (paint.textSize > 76f && measure().lineCount > 2) paint.textSize -= 4f
        // Layout's API 23 constant is the same value as the API 29 LineBreaker alias.
        // Keep the older symbol for Android 8 while SDK 34's IntDef names only the alias.
        @SuppressLint("WrongConstant")
        val primary = StaticLayout.Builder.obtain(text, 0, text.length, paint, 928)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setIncludePad(false)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setLineSpacing(3f, 1f)
            .build()
        val secondary = translation?.takeIf { it.isNotBlank() && it != text }?.let {
            val translationPaint = TextPaint(paint).apply {
                color = stageTextColor(Color.argb(225, 242, 246, 250), textColorArgb)
                textSize = 49f
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            }
            StaticLayout.Builder.obtain(it, 0, it.length, translationPaint, 912)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
        }
        val primaryHeight = primary.height + 56
        val height = primaryHeight + (secondary?.height?.plus(16) ?: 0)
        val bitmap = Bitmap.createBitmap(1024, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            save()
            translate(48f, 28f)
            // A narrow dark contour keeps the bright glyph edge legible across light artwork.
            paint.color = Color.argb(115, 0, 0, 0)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            paint.strokeJoin = Paint.Join.ROUND
            primary.draw(this)
            paint.style = Paint.Style.FILL
            paint.color = stageTextColor(Color.WHITE, textColorArgb)
            primary.draw(this)
            restore()
            if (secondary != null) {
                save()
                translate(56f, 44f + primary.height)
                secondary.draw(this)
                // The stage glow also samples this texture's alpha. Keep that footprint,
                // and sharpen only the translated glyph's inner edge instead of adding
                // a shadow that the existing glow pass would brighten into another halo.
                val translationPaint = secondary.paint
                val translationColor = translationPaint.color
                translationPaint.style = Paint.Style.STROKE
                translationPaint.strokeWidth = 1.4f
                translationPaint.strokeJoin = Paint.Join.ROUND
                translationPaint.color = Color.argb(100, 0, 0, 0)
                translationPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
                secondary.draw(this)
                translationPaint.xfermode = null
                translationPaint.style = Paint.Style.FILL
                translationPaint.color = translationColor
                restore()
            }
        }
        return uploadAndRecycle(bitmap).copy(primaryHeight = primaryHeight)
    }

    private fun makeCard(card: StageCard, width: Int, darkInk: Boolean, textColorArgb: Int?): StageTexture =
        uploadAndRecycle(makeStageCardBitmap(card, width, darkInk, textColorArgb))

    private fun uploadAndRecycle(bitmap: Bitmap): StageTexture {
        val names = IntArray(1)
        GLES20.glGenTextures(1, names, 0)
        check(names[0] != 0) { "Unable to allocate a stage texture" }
        try {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, names[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            check(GLES20.glGetError() == GLES20.GL_NO_ERROR) { "Unable to upload a stage texture" }
            return StageTexture(names[0], bitmap.width, bitmap.height)
        } catch (error: Throwable) {
            GLES20.glDeleteTextures(1, names, 0)
            throw error
        } finally {
            bitmap.recycle()
        }
    }

    private fun <K> trim(cache: LinkedHashMap<K, StageTexture>, limit: Int) {
        while (cache.size > limit) {
            val iterator = cache.entries.iterator()
            val texture = iterator.next().value
            delete(texture)
            iterator.remove()
        }
    }

    private fun delete(texture: StageTexture) = GLES20.glDeleteTextures(1, intArrayOf(texture.id), 0)

    fun release() {
        lyrics.values.forEach(::delete)
        cards.values.forEach(::delete)
        lyrics.clear()
        cards.clear()
    }
}

/** Hardware bitmaps cannot be drawn into a software Canvas. Only our own temporary copy is recycled. */
internal inline fun withSoftwareBitmap(bitmap: Bitmap, action: (Bitmap) -> Unit) {
    if (bitmap.isRecycled) return
    val readable = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
    if (readable == null) return
    try {
        action(readable)
    } finally {
        if (readable !== bitmap) readable.recycle()
    }
}

internal class StageProgram(vertex: String, fragment: String) {
    val id: Int
    private val uniforms = HashMap<String, Int>()
    private val attributes = HashMap<String, Int>()

    init {
        val vertexShader = compile(GLES20.GL_VERTEX_SHADER, vertex)
        val fragmentShader = try {
            compile(GLES20.GL_FRAGMENT_SHADER, fragment)
        } catch (error: Throwable) {
            GLES20.glDeleteShader(vertexShader)
            throw error
        }
        id = GLES20.glCreateProgram()
        try {
            GLES20.glAttachShader(id, vertexShader)
            GLES20.glAttachShader(id, fragmentShader)
            GLES20.glLinkProgram(id)
            val status = IntArray(1)
            GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, status, 0)
            check(status[0] == GLES20.GL_TRUE) { "Stage program: ${GLES20.glGetProgramInfoLog(id)}" }
        } catch (error: Throwable) {
            GLES20.glDeleteProgram(id)
            throw error
        } finally {
            GLES20.glDeleteShader(vertexShader)
            GLES20.glDeleteShader(fragmentShader)
        }
    }

    fun use() = GLES20.glUseProgram(id)
    fun attribute(name: String): Int = attributes.getOrPut(name) { GLES20.glGetAttribLocation(id, name) }
    fun uniform(name: String): Int = uniforms.getOrPut(name) { GLES20.glGetUniformLocation(id, name) }
    fun scalar(name: String, value: Float) = GLES20.glUniform1f(uniform(name), value)
    fun vector(name: String, x: Float, y: Float, z: Float) = GLES20.glUniform3f(uniform(name), x, y, z)
    fun matrix(name: String, matrix: FloatArray) = GLES20.glUniformMatrix4fv(uniform(name), 1, false, matrix, 0)
    fun release() = GLES20.glDeleteProgram(id)

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == GLES20.GL_FALSE) {
            val message = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            error("Stage shader: $message")
        }
        return shader
    }
}

/** Original shelf pixels, without GL upload. The caller owns only the returned bitmap. */
internal fun makeStageCardBitmap(card: StageCard, width: Int, darkInk: Boolean, textColorArgb: Int?): Bitmap {
    val artwork = card.artwork?.takeUnless { it.isRecycled }
    // The surface is rendered as live refractive glass. This texture holds only the
    // real cover and typography, leaving the curved body transparent to the stage.
    val bitmap = Bitmap.createBitmap(width, 386, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val artBounds = RectF(46f, 46f, 340f, 340f)
    canvas.save()
    canvas.clipPath(Path().apply { addRoundRect(artBounds, 32f, 32f, Path.Direction.CW) })
    if (artwork != null) {
        withSoftwareBitmap(artwork) { safeBitmap ->
            val scale = max(artBounds.width() / safeBitmap.width, artBounds.height() / safeBitmap.height)
            val w = safeBitmap.width * scale
            val h = safeBitmap.height * scale
            canvas.drawBitmap(safeBitmap, null, RectF(artBounds.centerX() - w / 2f,
                artBounds.centerY() - h / 2f, artBounds.centerX() + w / 2f, artBounds.centerY() + h / 2f), paint)
        }
    } else {
        paint.color = Color.argb(65, 139, 165, 181)
        canvas.drawRect(artBounds, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f
        paint.color = Color.argb(130, 208, 222, 231)
        canvas.drawCircle(193f, 193f, 100f, paint)
        canvas.drawCircle(193f, 193f, 78f, paint)
        canvas.drawCircle(193f, 193f, 15f, paint)
        paint.style = Paint.Style.FILL
    }
    canvas.restore()
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 2f
    paint.color = Color.argb(105, 255, 255, 255)
    canvas.drawRoundRect(artBounds, 32f, 32f, paint)
    val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = stageTextColor(if (darkInk) Color.rgb(22, 25, 28) else Color.rgb(248, 250, 255), textColorArgb)
        textSize = 54f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (!darkInk) setShadowLayer(3f, 0f, 2f, Color.argb(100, 0, 0, 0))
    }
    val title = StaticLayout.Builder.obtain(card.title, 0, card.title.length, textPaint, (width - 432).coerceAtLeast(120))
        .setIncludePad(false).setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END)
        .setLineSpacing(5f, 1f).build()
    canvas.save()
    canvas.translate(382f, 65f)
    title.draw(canvas)
    canvas.restore()
    textPaint.textSize = 44f
    textPaint.color = stageTextColor(if (darkInk) Color.rgb(58, 61, 64) else Color.rgb(212, 223, 235), textColorArgb)
    textPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val sourceMark = card.sourceMark?.takeUnless { it.isRecycled }
    val subtitleX = if (sourceMark != null) {
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawBitmap(sourceMark, null, RectF(382f, 273f, 434f, 325f), paint)
        452f
    } else 382f
    canvas.drawText(TextUtils.ellipsize(card.subtitle, textPaint, (width - subtitleX - 50f).coerceAtLeast(120f),
        TextUtils.TruncateAt.END).toString(), subtitleX, 316f, textPaint)
    return bitmap
}
