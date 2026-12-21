package com.songguomusic.app.lyrics

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.util.Log
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import com.songguomusic.app.data.model.LyricWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private const val TAG = "SongLyricsInk"
private var reportedShader = false
private var reportedCanvas = false
private var shaderFailed = false

/** 同一份字形蒙版供两个后端共用，仅随 TextLayoutResult 变化重建。 */
internal class LyricGlyphs(
    val face: Bitmap,
    val layoutWidth: Int,
    val left: Int,
    val glow: Bitmap?,
    val glowLeft: Float,
    val glowTop: Float,
    val glowScale: Float,
    val edges: IntArray,
    val color: Color,
    val maxWordEndMs: Double,
    val coversAllInk: Boolean,
    val liftPx: Float = 0f,
    val overhangPadPx: Int = 0,
)

// Keep at most one pending blur on a worker. The UI still owns the original
// TextLayoutResult, mask painting, shader pool, and all cache publication.
private val lyricMaskWorker = Dispatchers.Default.limitedParallelism(1)

/** 缓存仅覆盖正在唱的行和即将起唱的至多两行。合成层变化不重做字形。 */
internal class LyricInkCache {
    private var layout: TextLayoutResult? = null
    private var cached: LyricInkRenderer? = null
    private var revision = 0L

    suspend fun prepare(
        result: TextLayoutResult, words: List<LyricWord>, color: Color, feather: Float, radius: Float,
        liftPx: Float = 0f,
        stillCurrent: () -> Boolean,
    ) {
        if (layout === result) return
        val expected = revision
        val finish = lyricInkMask(result, words, color, feather, radius, liftPx) ?: return
        val ready = withContext(lyricMaskWorker) { finish() }
        // A seek, a layout change, or a synchronous draw can win this race.
        if (expected != revision || !stillCurrent()) return
        release()
        cached = ready
        layout = result
        ready.prepare()
    }

    fun renderer(
        result: TextLayoutResult, words: List<LyricWord>, color: Color, feather: Float, radius: Float,
        liftPx: Float = 0f,
    ): LyricInkRenderer? {
        if (layout !== result) {
            release()
            cached = lyricInkMask(result, words, color, feather, radius, liftPx)?.invoke()
            layout = result
        }
        return cached
    }

    fun release() {
        revision++
        cached?.release()
        cached = null
        layout = null
    }
}

// Only the private, already painted bitmap and immutable cue data cross
// the dispatcher boundary. Never draw the same Compose paragraph off-thread.
private fun lyricInkMask(
    layout: TextLayoutResult,
    words: List<LyricWord>,
    color: Color,
    feather: Float,
    radius: Float,
    liftPx: Float = 0f,
): (() -> LyricInkRenderer)? {
    val startedAt = System.nanoTime()
    val width = layout.size.width
    val height = layout.size.height
    // 防止异常长文本撑破低内存机型的纹理和位图上限。
    if (width !in 1..4096 || height !in 1..4096 || width * height > 2_097_152) return null
    val cues = layout.lyricInkCues(words)
    if (cues.isEmpty()) return null
    val edges = IntArray(layout.lineCount + 1) { row ->
        if (row == layout.lineCount) height else layout.getLineTop(row).roundToInt().coerceIn(0, height)
    }
    var left = width.toFloat()
    var right = 0f
    var lineHeight = 0
    for (row in 0 until layout.lineCount) {
        left = minOf(left, layout.getLineLeft(row))
        right = maxOf(right, layout.getLineRight(row))
        lineHeight = maxOf(lineHeight, edges[row + 1] - edges[row])
    }
    // Older HWUI samplers change the fallback gradient when the texture is resized.
    val span = if (Build.VERSION.SDK_INT >= 33 && !shaderFailed)
        lyricMaskSpan(width, left, right, lineHeight, radius) else LyricMaskSpan(0, width)
    val face = Bitmap.createBitmap(span.width, height, Bitmap.Config.ALPHA_8)
    face.density = Bitmap.DENSITY_NONE
    // Keep the original layout, hinting and coordinates. Only the bitmap origin moves.
    val canvas = Canvas(face).apply { translate(-span.left.toFloat(), 0f) }
    CanvasDrawScope().draw(
        layout.layoutInput.density, layout.layoutInput.layoutDirection,
        androidx.compose.ui.graphics.Canvas(canvas), Size(width.toFloat(), height.toFloat()),
    ) {
        drawText(layout, color = Color.White)
    }
    val needsGlow = cues.isNotEmpty()
    val maxWordEndMs = cues.maxOfOrNull {
        it.word.timeMs.toDouble() + it.word.durationMs.toDouble() + lyricWordTailMs(it.word.durationMs).toDouble()
    } ?: 0.0
    val coversAllInk = wordsCoverAllInk(layout.layoutInput.text.text, words)
    val overhangPadPx = if (layout.layoutInput.style.fontStyle == FontStyle.Italic) {
        maxOf(6, (lineHeight * 0.24f).roundToInt()).coerceAtMost(18)
    } else {
        maxOf(2, (lineHeight * 0.06f).roundToInt()).coerceAtMost(6)
    }
    return {
        val glow: Bitmap?
        val glowLeft: Float
        val glowTop: Float
        val glowScale: Float
        if (needsGlow && radius > 0.5f) {
            val halfRes = face.width >= 64 && face.height >= 24 && radius >= 2f
            val scale = if (halfRes) 0.5f else 1f
            val offsets = IntArray(2)
            val source = if (halfRes) {
                val sw = ((face.width + 1) / 2).coerceAtLeast(1)
                val sh = ((face.height + 1) / 2).coerceAtLeast(1)
                Bitmap.createBitmap(sw, sh, Bitmap.Config.ALPHA_8).also { down ->
                    down.density = Bitmap.DENSITY_NONE
                    Canvas(down).apply {
                        scale(scale, scale)
                        drawBitmap(face, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                    }
                }
            } else face
            val blurred = source.extractAlpha(
                Paint().apply { maskFilter = BlurMaskFilter(radius * scale, BlurMaskFilter.Blur.NORMAL) }, offsets,
            ).also { it.density = Bitmap.DENSITY_NONE }
            if (source !== face) source.recycle()
            glow = blurred
            glowScale = 1f / scale
            glowLeft = offsets[0] * glowScale
            glowTop = offsets[1] * glowScale
        } else {
            glow = null
            glowLeft = 0f
            glowTop = 0f
            glowScale = 1f
        }
        LyricInkRenderer(
            LyricGlyphs(
                face = face,
                layoutWidth = width,
                left = span.left,
                glow = glow,
                glowLeft = glowLeft,
                glowTop = glowTop,
                glowScale = glowScale,
                edges = edges,
                color = color,
                maxWordEndMs = maxWordEndMs,
                coversAllInk = coversAllInk,
                liftPx = liftPx,
                overhangPadPx = overhangPadPx,
            ),
            cues,
            feather,
            (System.nanoTime() - startedAt) / 1_000,
        )
    }
}

private fun wordsCoverAllInk(text: String, words: List<LyricWord>): Boolean {
    var cursor = 0
    for (word in words) {
        for (i in cursor until word.startChar) {
            if (!text[i].isWhitespace()) return false
        }
        cursor = word.endChar
    }
    for (i in cursor until text.length) {
        if (!text[i].isWhitespace()) return false
    }
    return words.isNotEmpty()
}

internal fun interface LyricInkBackend {
    fun draw(canvas: Canvas, now: Double, gain: Float, enhanced: Boolean)
    fun release() = Unit
}

/** Canvas 也用于关闭硬件加速、异常长的时间轴或拒绝编译着色器的驱动。 */
internal class LyricInkRenderer(
    private val glyphs: LyricGlyphs,
    private val cues: List<LyricInkCue>,
    private val feather: Float,
    private val prepareUs: Long,
) : LyricInkBackend {
    private var gpu: LyricInkBackend? = null
    private var triedShader = false
    private var fallback: LyricInkBackend? = null
    private val maskBytes get() = glyphs.face.allocationByteCount + (glyphs.glow?.allocationByteCount ?: 0)

    override fun release() {
        gpu?.release()
        gpu = null
        fallback = null
    }

    /** Schedule immutable mask uploads before the focus, never on every frame. */
    fun prepare() {
        try {
            glyphs.face.prepareToDraw()
            glyphs.glow?.prepareToDraw()
            if (Build.VERSION.SDK_INT >= 33 && !shaderFailed && !triedShader) {
                triedShader = true
                gpu = createLyricInkShader(glyphs, cues, feather, warm = true)
            }
        } catch (_: RuntimeException) {
            // Preloading is optional. A driver can still use the ordinary Canvas backend.
        }
    }

    override fun draw(canvas: Canvas, now: Double, gain: Float, enhanced: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated && !shaderFailed) {
            try {
                val start = if (!reportedShader) System.nanoTime() else 0L
                if (!triedShader) {
                    triedShader = true
                    gpu = createLyricInkShader(glyphs, cues, feather)
                }
                gpu?.let {
                    it.draw(canvas, now, gain, enhanced)
                    if (!reportedShader) {
                        reportedShader = true
                        val drawUs = (System.nanoTime() - start) / 1_000
                        Log.i(TAG, "AGSL prepareUs=$prepareUs firstSubmitUs=$drawUs maskBytes=$maskBytes")
                    }
                    return
                }
            } catch (error: RuntimeException) {
                // 遇到驱动不支持的着色器特性，当前进程内不再反复编译。
                shaderFailed = true
                gpu = null
                Log.w(TAG, "AGSL fallback " + error.javaClass.simpleName)
            }
        }
        val backend = fallback ?: CanvasLyricInk(glyphs, cues, feather).also { fallback = it }
        backend.draw(canvas, now, gain, enhanced)
        if (!reportedCanvas) {
            reportedCanvas = true
            Log.i(TAG, "Canvas prepareUs=$prepareUs maskBytes=$maskBytes")
        }
    }
}

private class CanvasRun(val cue: LyricInkCue, val slice: LyricInkSlice, val offset: Float)

/** API 26–32。先画一层底字，再合并已唱区域。仅在唱处使用渐变，所有裁剪均为矩形。 */
private class CanvasLyricInk(
    private val masks: LyricGlyphs,
    cues: List<LyricInkCue>,
    private val featherPx: Float,
) : LyricInkBackend {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { color = masks.color.toArgb() }
    private val gradient = LinearGradient(
        0f, 0f, 1f, 0f, masks.color.copy(alpha = 1f).toArgb(), masks.color.copy(alpha = 0f).toArgb(),
        Shader.TileMode.CLAMP,
    )
    private val transform = Matrix()
    private val alpha = masks.color.alpha * 255f
    private val glowRect = masks.glow?.let {
        RectF(masks.glowLeft, masks.glowTop, masks.glowLeft + it.width * masks.glowScale, masks.glowTop + it.height * masks.glowScale)
    }
    private val glowPad = masks.glow?.let { maxOf(-masks.glowLeft, -masks.glowTop, 1f) } ?: 0f
    private val runs = buildList {
        for (cue in cues) {
            var offset = 0f
            for (slice in cue.slices) {
                add(CanvasRun(cue, slice, offset))
                offset += slice.width
            }
        }
    }.sortedWith(compareBy({ it.slice.row }, { it.slice.left }))

    override fun draw(canvas: Canvas, now: Double, gain: Float, enhanced: Boolean) {
        // Move the canvas, not the bitmap. Hardware and software Android versions
        // use different paint shader origins for drawBitmap(mask, x, y, paint).
        if (masks.left == 0) return drawLocal(canvas, now, gain, enhanced)
        val save = canvas.save()
        try {
            canvas.translate(masks.left.toFloat(), 0f)
            drawLocal(canvas, now, gain, enhanced)
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun drawLocal(canvas: Canvas, now: Double, gain: Float, enhanced: Boolean) {
        paint.shader = null
        if (masks.coversAllInk && now >= masks.maxWordEndMs) {
            paint.alpha = (alpha * 1.00f).roundToInt().coerceIn(0, 255)
            canvas.drawBitmap(masks.face, 0f, 0f, paint)
            return
        }
        paint.alpha = (alpha * .42f).roundToInt()
        canvas.drawBitmap(masks.face, 0f, 0f, paint)
        var row = -1
        var left = 0f
        var right = 0f
        for (i in runs.indices) {
            val run = runs[i]
            val slice = run.slice
            val cue = run.cue
            val sung = lyricWordExpressiveCoverage(cue.word, now, cue.onset) * cue.width
            val halo = if (enhanced) lyricWordHaloStrength(cue.word, now) else 0f
            val tail = if (enhanced) lyricWordPostReleaseTail(cue.word, now) else 0f
            val steady = sung >= cue.width && tail <= 0.001f
            if (row >= 0 && (row != slice.row || !steady)) {
                paintCompleted(canvas, row, left, right)
                row = -1
            }
            if (steady) {
                if (row < 0) {
                    row = slice.row
                    left = slice.left
                }
                right = slice.right
            } else if (sung >= cue.width && tail > 0.001f) {
                paintSettling(canvas, run, gain, tail)
            } else if (sung > run.offset) {
                paintFront(canvas, run, sung, gain, halo)
            }
        }
        if (row >= 0) paintCompleted(canvas, row, left, right)
    }

    private fun paintCompleted(canvas: Canvas, row: Int, left: Float, right: Float) {
        val checkpoint = canvas.save()
        canvas.clipRect(left - masks.left, masks.edges[row].toFloat(), right - masks.left, masks.edges[row + 1].toFloat())
        paint.alpha = (alpha * 1.00f).roundToInt().coerceIn(0, 255)
        canvas.drawBitmap(masks.face, 0f, 0f, paint)
        canvas.restoreToCount(checkpoint)
    }

    private fun paintSettling(canvas: Canvas, run: CanvasRun, gain: Float, tail: Float) {
        val s = run.slice
        val glow = masks.glow
        val dst = glowRect
        if (glow != null && dst != null) {
            val haloSave = canvas.save()
            canvas.clipRect(
                s.left - masks.left - glowPad, masks.edges[s.row] - glowPad,
                s.right - masks.left + glowPad, masks.edges[s.row + 1] + glowPad,
            )
            paint.shader = null
            paint.alpha = (alpha * .26f * tail * gain).roundToInt().coerceIn(0, 255)
            canvas.drawBitmap(glow, null, dst, paint)
            canvas.restoreToCount(haloSave)
        }
        val checkpoint = canvas.save()
        canvas.clipRect(s.left - masks.left, masks.edges[s.row].toFloat(), s.right - masks.left, masks.edges[s.row + 1].toFloat())
        paint.shader = null
        paint.alpha = (alpha * 1.00f).roundToInt().coerceIn(0, 255)
        canvas.drawBitmap(masks.face, 0f, 0f, paint)
        canvas.restoreToCount(checkpoint)
    }

    private fun paintFront(canvas: Canvas, run: CanvasRun, sung: Float, gain: Float, halo: Float) {
        val s = run.slice
        val edge = if (s.rtl) s.right - (sung - run.offset) else s.left + sung - run.offset
        val left = if (s.rtl) maxOf(edge, s.left) else s.left
        val right = if (s.rtl) s.right else minOf(edge, s.right)
        val dynamicFeather = lyricWordDynamicFeather(featherPx, run.cue.word.durationMs)
        val width = lyricWordFeatherWidth(run.cue.width, sung, dynamicFeather)
        val span = if (s.rtl) -width else width
        val checkpoint = canvas.save()
        if (abs(span) > .001f) {
            transform.setScale(span, 1f)
            transform.postTranslate(edge - span - masks.left, 0f)
            gradient.setLocalMatrix(transform)
            paint.shader = gradient
        }
        val glow = masks.glow
        val dst = glowRect
        if (halo > 0f && glow != null && dst != null) {
            val haloSave = canvas.save()
            // Expand vertical and trailing clip so 3dp soft halo is never hard-cut while still
            // preventing glow from spilling ahead of the active sweep edge.
            val haloLeft = if (s.rtl) left - masks.left else left - masks.left - glowPad
            val haloRight = if (s.rtl) right - masks.left + glowPad else right - masks.left
            canvas.clipRect(haloLeft, masks.edges[s.row] - glowPad, haloRight, masks.edges[s.row + 1] + glowPad)
            paint.alpha = (alpha * .49f * halo * gain).roundToInt().coerceIn(0, 255)
            canvas.drawBitmap(glow, null, dst, paint)
            canvas.restoreToCount(haloSave)
        }
        canvas.clipRect(left - masks.left, masks.edges[s.row].toFloat(), right - masks.left, masks.edges[s.row + 1].toFloat())
        paint.alpha = (alpha * (.91f + .36f * halo * (gain - 1f))).roundToInt().coerceIn(0, 255)
        canvas.drawBitmap(masks.face, 0f, 0f, paint)
        paint.shader = null
        canvas.restoreToCount(checkpoint)
    }
}
