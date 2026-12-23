package com.songguomusic.app.ui.screens.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.net.Uri
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.SystemClock
import android.text.TextPaint
import com.songguomusic.app.R
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin

internal data class DailyPhotoCardInput(
    val index: Int,
    val key: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val sourceMark: DailyPhotoSourceMark,
    val vip: Boolean,
    val locked: Boolean,
    val favorite: Boolean,
    val favoriteAmount: Float,
    val foilTilt: Float,
    val playing: Boolean,
    val connecting: Boolean,
    val x: Float,
    val y: Float,
    val width: Float,
    val yaw: Float,
    val pitch: Float,
    val roll: Float,
    val depth: Float,
    val light: Float,
    val focus: Float,
    val coverUri: Uri?,
    val fallbackSeed: Long,
)

internal data class DailyPhotoSceneFrame(
    val revision: Long,
    val ownerKey: String,
    val position: Float,
    val selectedIndex: Int,
    val selectedKey: String,
    val paperLift: Float,
    val keyPressure: Float,
    val touchIntensity: Float,
    val accentR: Float,
    val accentG: Float,
    val accentB: Float,
    val unit: Float,
    val settled: Boolean,
    val motion: Boolean,
    val viewportWidth: Int,
    val viewportHeight: Int,
    val items: List<DailyPhotoCardInput>,
)

internal data class DailyPhotoHitInstance(
    val key: String,
    val seal: Float,
    val playCenterX: Float,
    val playCenterY: Float,
    val playHitRadius: Float,
    val corners: FloatArray, // 8 floats: x0,y0, x1,y1, x2,y2, x3,y3
)

internal data class DailyPhotoCoverPixels(
    val key: String,
    val identity: String,
    val bitmap: Bitmap?, // null => genuine fallback paper
    val paperLight: FloatArray,
    val revision: Long,
)

/**
 * Pure Kotlin geometric hit-testing identical to renderer.js's photoCards pick().
 * Safe to invoke synchronously from the UI thread on the latest published frame snapshot.
 */
internal fun pickDailyPhotoHitInstance(
    instances: List<DailyPhotoHitInstance>,
    x: Float,
    y: Float,
): String? {
    if (!x.isFinite() || !y.isFinite() || instances.isEmpty()) return null
    for (i in instances.lastIndex downTo 0) {
        val it = instances[i]
        if (it.seal > 0.48f && hypot((x - it.playCenterX).toDouble(), (y - it.playCenterY).toDouble()) <= it.playHitRadius) {
            return "@inlay:${it.key}"
        }
        if (insideDailyPhotoQuad(it.corners, x, y)) {
            return it.key
        }
    }
    return null
}

internal fun insideDailyPhotoQuad(corners: FloatArray, x: Float, y: Float): Boolean {
    if (corners.size < 8) return false
    var direction = 0f
    var area = 0f
    for (index in 0 until 4) {
        val next = (index + 1) and 3
        val x1 = corners[index * 2]
        val y1 = corners[index * 2 + 1]
        val x2 = corners[next * 2]
        val y2 = corners[next * 2 + 1]
        val cross = (x2 - x1) * (y - y1) - (y2 - y1) * (x - x1)
        area += x1 * y2 - x2 * y1
        if (abs(cross) < 0.001f) continue
        val nextDirection = sign(cross)
        if (direction != 0f && nextDirection != direction) return false
        direction = nextDirection
    }
    return abs(area) > 1f
}

/**
 * Exact Kotlin port of renderer.js samplePaperLight(image): 4-quadrant weighted bright samples
 * on a 16×16 downscale, run off-main-thread once per decoded cover.
 */
internal fun sampleDailyPhotoPaperLight(source: Bitmap): FloatArray {
    val neutral = FloatArray(12) { 1f }
    if (source.isRecycled || source.width <= 0 || source.height <= 0) return neutral
    val scaled = Bitmap.createScaledBitmap(source, 16, 16, true)
    return try {
        val pixels = IntArray(256)
        scaled.getPixels(pixels, 0, 16, 0, 0, 16, 16)
        val light = FloatArray(12)
        for (q in 0 until 4) {
            var r = 0.0
            var g = 0.0
            var b = 0.0
            var weight = 0.0
            for (y in 0 until 11) {
                for (x in 0 until 12) {
                    val px = if ((q and 1) != 0) 15 - x else x
                    val py = if ((q and 2) != 0) 15 - y else y
                    val argb = pixels[px + 16 * py]
                    val alpha = ((argb ushr 24) and 0xFF).toDouble()
                    val red = ((argb ushr 16) and 0xFF) / 255.0
                    val green = ((argb ushr 8) and 0xFF) / 255.0
                    val blue = (argb and 0xFF) / 255.0
                    val value = maxOf(red, green, blue)
                    val chroma = value - minOf(red, green, blue)
                    val w = alpha * (0.25 + value) * (1.0 + 3.0 * chroma) * (12 - x) * (11 - y)
                    r += w * red
                    g += w * green
                    b += w * blue
                    weight += w
                }
            }
            val peak = maxOf(r, g, b)
            val scale = 1.38 / maxOf(peak, 0.21 * weight, 1.0)
            val white = 0.92 + 0.08 * peak / maxOf(weight, 1.0)
            light[q * 3 + 0] = max(0.12, white - (peak - r) * scale).toFloat()
            light[q * 3 + 1] = max(0.12, white - (peak - g) * scale).toFloat()
            light[q * 3 + 2] = max(0.12, white - (peak - b) * scale).toFloat()
        }
        light
    } finally {
        if (scaled !== source && !scaled.isRecycled) scaled.recycle()
    }
}

/**
 * Resolves a genuine literary Serif typeface (Latin NotoSerif + CJK NotoSerifCJK / Oplus-Serif)
 * even on OEM ROMs (such as ColorOS/OnePlus) where the user's sans-serif theme overrides Typeface.SERIF.
 * Safe across Android 8 (API 26) through Android 17 with graceful fallback to Typeface.SERIF.
 */
internal object EditorialSerifTypefaces {
    val regular: Typeface by lazy { buildSerif(bold = false) }
    val bold: Typeface by lazy { buildSerif(bold = true) }

    private fun buildSerif(bold: Boolean): Typeface {
        val fallback = Typeface.create(Typeface.SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return runCatching {
                val latinFile = listOf(
                    if (bold) "/system/fonts/NotoSerif-Bold.ttf" else "/system/fonts/NotoSerif-Regular.ttf",
                    "/system/fonts/NotoSerif-Regular.ttf",
                ).map(::File).firstOrNull { it.isFile && it.canRead() }
                val cjkFile = listOf(
                    "/system/fonts/NotoSerifCJK-Regular.ttc",
                    "/system/fonts/Oplus-Serif.ttf",
                ).map(::File).firstOrNull { it.isFile && it.canRead() }

                val primaryFamily = latinFile?.let { file ->
                    FontFamily.Builder(Font.Builder(file).build()).build()
                }
                val cjkFamily = cjkFile?.let { file ->
                    val font = if (file.name.endsWith(".ttc", ignoreCase = true)) {
                        runCatching { Font.Builder(file).setTtcIndex(2).build() }
                            .getOrElse { Font.Builder(file).build() }
                    } else {
                        Font.Builder(file).build()
                    }
                    FontFamily.Builder(font).build()
                }

                when {
                    primaryFamily != null && cjkFamily != null -> Typeface.CustomFallbackBuilder(primaryFamily)
                        .addCustomFallback(cjkFamily)
                        .setSystemFallback("serif")
                        .build()
                    cjkFamily != null -> Typeface.CustomFallbackBuilder(cjkFamily)
                        .setSystemFallback("serif")
                        .build()
                    primaryFamily != null -> Typeface.CustomFallbackBuilder(primaryFamily)
                        .setSystemFallback("serif")
                        .build()
                    else -> fallback
                }.let { built ->
                    if (bold && latinFile?.name?.contains("Bold", ignoreCase = true) != true) {
                        Typeface.create(built, Typeface.BOLD)
                    } else {
                        built
                    }
                }
            }.getOrElse { fallback }
        }
        return runCatching {
            val file = listOf(
                "/system/fonts/NotoSerifCJK-Regular.ttc",
                "/system/fonts/Oplus-Serif.ttf",
                if (bold) "/system/fonts/NotoSerif-Bold.ttf" else "/system/fonts/NotoSerif-Regular.ttf",
            ).map(::File).firstOrNull { it.isFile && it.canRead() }
            if (file != null) {
                val base = Typeface.createFromFile(file)
                if (bold) Typeface.create(base, Typeface.BOLD) else base
            } else {
                fallback
            }
        }.getOrElse { fallback }
    }
}

internal data class DailyPhotoDrawResult(
    val hitInstances: List<DailyPhotoHitInstance>,
    val wantsContinuousAnimation: Boolean,
    val allVisibleCoversReady: Boolean,
    val selectedDrawn: Boolean,
)

/**
 * Native OpenGL ES 2.0 renderer faithfully porting daily_cd/renderer.js createPhotoPass().
 * Zero WebView IPC, zero offscreen DstIn copy, strict Choreographer lockstep.
 * All GL calls happen strictly on the owning EGL render thread.
 */
internal class DailyPhotoGlRenderer(private val appContext: Context) {

    private class SpringState(var value: Float, var speed: Float = 0f)

    private class TransportState(
        val key: String,
        var at: Double,
        var target: Float,
        val icon: SpringState,
        val paper: SpringState,
        var waitAt: Double?,
        val ring: SpringState,
    )

    private class ReadingState(
        val label: LabelTexture,
        var at: Double?,
        var elapsed: Double,
    )

    private class LabelTexture(
        val textureId: Int,
        val tailTextureId: Int,
        val period: Float,
    )

    private class CoverTexture(
        val textureId: Int,
        val identity: String,
        val revision: Long,
        val ready: Boolean,
        val paperLight: FloatArray,
        var lastUsedFrame: Long,
    )

    private class DrawInstance(
        val item: DailyPhotoCardInput,
        val centerY: Float,
        val axes: FloatArray,
        val live: Float,
        val seal: Float,
        val distance: Float,
        val hit: DailyPhotoHitInstance,
        val cover: CoverTexture?,
        var label: LabelTexture? = null,
        var marqueeOffset: Float = 0f,
    )

    private val program: Int
    private val vbo: Int
    private val meshVertexCount: Int
    private val fallbackTextureId: Int
    private var playGlyphTexId: Int = 0
    private var pauseGlyphTexId: Int = 0
    private val maxTextureSize: Int
    private val maxAnisotropy: Float

    private val locScreen: Int
    private val locPose: Int
    private val locAxes: Int
    private val locStates: Int
    private val locLight: Int
    private val locFinish: Int
    private val locCoating: Int
    private val locTint: Int
    private val locClockTime: Int
    private val locUnit: Int
    private val locArt: Int
    private val locLabelMap: Int
    private val locTailMap: Int
    private val locPlayMap: Int
    private val locPauseMap: Int
    private val locGlyphsReady: Int
    private val locMarquee: Int
    private val locPass: Int
    private val locPaperLight: Int
    private val locRimLight: Int
    private val attrShape: Int
    private val attrNormal: Int

    private val neutralLight = FloatArray(12) { 1f }
    private val coverTextures = HashMap<String, CoverTexture>(64)
    private val labels = LinkedHashMap<String, LabelTexture>(24, 0.75f, true)
    private val labelBitmap = Bitmap.createBitmap(1024, 376, Bitmap.Config.ARGB_8888)
    private val labelCanvas = Canvas(labelBitmap)
    private val pineconeBitmap: Bitmap? = runCatching {
        BitmapFactory.decodeResource(appContext.resources, R.drawable.song_widget_pinecone_mark)
    }.getOrNull()

    private var frameCounter = 0L
    private var transport: TransportState? = null
    private var reading: ReadingState? = null
    private var released = false

    init {
        program = compileProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        locScreen = GLES20.glGetUniformLocation(program, "screen")
        locPose = GLES20.glGetUniformLocation(program, "pose")
        locAxes = GLES20.glGetUniformLocation(program, "axes")
        locStates = GLES20.glGetUniformLocation(program, "states")
        locLight = GLES20.glGetUniformLocation(program, "light")
        locFinish = GLES20.glGetUniformLocation(program, "finish")
        locCoating = GLES20.glGetUniformLocation(program, "coating")
        locTint = GLES20.glGetUniformLocation(program, "tint")
        locClockTime = GLES20.glGetUniformLocation(program, "clockTime")
        locUnit = GLES20.glGetUniformLocation(program, "unit")
        locArt = GLES20.glGetUniformLocation(program, "art")
        locLabelMap = GLES20.glGetUniformLocation(program, "labelMap")
        locTailMap = GLES20.glGetUniformLocation(program, "tailMap")
        locPlayMap = GLES20.glGetUniformLocation(program, "playMap")
        locPauseMap = GLES20.glGetUniformLocation(program, "pauseMap")
        locGlyphsReady = GLES20.glGetUniformLocation(program, "glyphsReady")
        locMarquee = GLES20.glGetUniformLocation(program, "marquee")
        locPass = GLES20.glGetUniformLocation(program, "pass")
        locPaperLight = GLES20.glGetUniformLocation(program, "paperLight[0]").let {
            if (it >= 0) it else GLES20.glGetUniformLocation(program, "paperLight")
        }
        locRimLight = GLES20.glGetUniformLocation(program, "rimLight")
        attrShape = GLES20.glGetAttribLocation(program, "shape")
        attrNormal = GLES20.glGetAttribLocation(program, "normal")

        val maxTex = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
        maxTextureSize = maxTex[0].coerceIn(1024, 8192)

        val exts = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
        maxAnisotropy = if (exts.contains("GL_EXT_texture_filter_anisotropic")) {
            val maxA = FloatArray(1)
            GLES20.glGetFloatv(GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, maxA, 0)
            min(8f, maxA[0].coerceAtLeast(1f))
        } else 0f

        val vertexData = buildGeometryVertices()
        meshVertexCount = vertexData.size / 6 - SHADOW_VERTEX_COUNT
        val vboIds = IntArray(1)
        GLES20.glGenBuffers(1, vboIds, 0)
        vbo = vboIds[0]
        val buf: FloatBuffer = ByteBuffer.allocateDirect(vertexData.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(vertexData)
        buf.position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, vertexData.size * 4, buf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)

        fallbackTextureId = createSolidFallbackTexture()
        playGlyphTexId = loadDrawableTexture(R.drawable.soft_liquid_play)
        pauseGlyphTexId = loadDrawableTexture(R.drawable.soft_liquid_pause)
    }

    fun syncCovers(readyPixels: Map<String, DailyPhotoCoverPixels>, visibleKeys: Set<String>) {
        if (released) return
        var uploaded = 0
        // Prioritize visible cards first, then background prewarm up to 2 per frame.
        val orderedKeys = readyPixels.keys.sortedBy { if (it in visibleKeys) 0 else 1 }
        for (key in orderedKeys) {
            val incoming = readyPixels[key] ?: continue
            val existing = coverTextures[key]
            if (existing != null && existing.identity == incoming.identity && existing.revision == incoming.revision) {
                continue
            }
            if (uploaded >= 2 && key !in visibleKeys) break
            val bmp = incoming.bitmap
            val texId = if (bmp != null && !bmp.isRecycled) {
                uploadBitmapTexture(bmp, generateMipmaps = true)
            } else {
                0
            }
            if (existing != null && existing.textureId != 0) {
                deleteTexture(existing.textureId)
            }
            coverTextures[key] = CoverTexture(
                textureId = texId,
                identity = incoming.identity,
                revision = incoming.revision,
                ready = texId != 0,
                paperLight = incoming.paperLight,
                lastUsedFrame = frameCounter,
            )
            uploaded++
        }
        trimCoverTextures()
    }

    fun clearCovers() {
        for (entry in coverTextures.values) {
            if (entry.textureId != 0) deleteTexture(entry.textureId)
        }
        coverTextures.clear()
    }

    fun draw(scene: DailyPhotoSceneFrame, viewportWidth: Int, viewportHeight: Int): DailyPhotoDrawResult {
        if (released || viewportWidth <= 0 || viewportHeight <= 0) {
            return DailyPhotoDrawResult(emptyList(), wantsContinuousAnimation = false, allVisibleCoversReady = false, selectedDrawn = false)
        }
        frameCounter++
        GLES20.glViewport(0, 0, viewportWidth, viewportHeight)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        val width = viewportWidth.toFloat()
        val height = viewportHeight.toFloat()
        val scaleX = if (scene.viewportWidth > 0) width / scene.viewportWidth.toFloat() else 1f
        val scaleY = if (scene.viewportHeight > 0) height / scene.viewportHeight.toFloat() else 1f
        val unit = (scene.unit.takeIf { it > 0f } ?: 1f) * scaleX
        val camera = width * (1450f / 390f)
        val time = if (scene.motion) SystemClock.uptimeMillis() * 0.001 else 0.0
        val lift = scene.paperLift.coerceIn(0f, 1f)

        val selectedItem = scene.items.firstOrNull { it.key == scene.selectedKey }
        val target = if (selectedItem != null && selectedItem.playing) 1f else 0f
        val pending = selectedItem != null && selectedItem.connecting && target == 0f

        var tr = transport
        if (tr == null || tr.key != scene.selectedKey || !scene.motion) {
            tr = TransportState(
                key = scene.selectedKey,
                at = time,
                target = target,
                icon = SpringState(target),
                paper = SpringState(target),
                waitAt = null,
                ring = SpringState(if (pending && !scene.motion) 1f else 0f),
            )
            transport = tr
        }
        val dt = max(0.0, time - tr.at).toFloat()
        tr.at = time
        val icon = respondSpring(tr.icon, tr.target, 16f, dt)
        val breath = respondSpring(tr.paper, tr.target, 10f, dt)
        val waitAt = tr.waitAt
        val showSpinner = waitAt != null && time >= waitAt
        val ringDt = if (waitAt != null && time >= waitAt) min(dt, (time - waitAt).toFloat()) else dt
        val ring = if (scene.motion) {
            respondSpring(
                tr.ring,
                if (showSpinner) 1f else 0f,
                if (showSpinner) 23f else 32f,
                ringDt,
            )
        } else {
            tr.ring.value
        }
        tr.waitAt = if (pending) (waitAt ?: (time + 0.105)) else null
        tr.target = target

        val instances = ArrayList<DrawInstance>(scene.items.size)
        for (item in scene.items) {
            val itemX = item.x * scaleX
            val itemY = item.y * scaleY
            val w = item.width * scaleX
            if (w < 1f || itemX < -0.76f * w || itemX > width + 0.76f * w) continue
            val distance = abs(item.index - scene.position)
            if (distance >= 2.83f) continue
            val f = ((0.50f - distance) / 0.36f).coerceIn(0f, 1f)
            val seal = if (item.key == scene.selectedKey) f * f * (3f - 2f * f) else 0f
            val live = if (scene.motion) seal * breath else 0f
            val sway = lift * live
            val centerY = itemY - w * sway * (0.0048f + 0.0038f * sin(time * 1.58).toFloat())
            val yaw = ((item.yaw + 0.61f * sway * sin(time * 1.24).toFloat()) * PI / 180.0).toFloat()
            val pitch = ((item.pitch - 0.38f * sway * cos(time * 1.58).toFloat()) * PI / 180.0).toFloat()
            val roll = (item.roll * PI / 180.0).toFloat()
            val c = cos(yaw); val s = sin(yaw)
            val a = cos(pitch); val b = sin(pitch)
            val r = cos(roll); val t = sin(roll)
            val m = floatArrayOf(
                r * c, t * c, -s,
                r * s * b - t * a, t * s * b + r * a, c * b,
                r * s * a + t * b, t * s * a - r * b, c * a,
            )

            fun projectLocal(lx: Float, ly: Float, out: FloatArray, offset: Int) {
                val lz = 0.0095f
                val denom = 1f - (m[2] * lx + m[5] * ly + m[8] * lz) * w / camera
                val k = w / denom.coerceAtLeast(0.01f)
                out[offset] = itemX + k * (m[0] * lx + m[3] * ly + m[6] * lz)
                out[offset + 1] = centerY + k * (m[1] * lx + m[4] * ly + m[7] * lz)
            }

            // Hit coordinates stay in Compose logical viewport coordinates (unscaled).
            val corners = FloatArray(8)
            projectLocal(-0.5f, -2f / 3f, corners, 0)
            projectLocal(0.5f, -2f / 3f, corners, 2)
            projectLocal(0.5f, 2f / 3f, corners, 4)
            projectLocal(-0.5f, 2f / 3f, corners, 6)
            val minX = minOf(corners[0], corners[2], corners[4], corners[6])
            val maxX = maxOf(corners[0], corners[2], corners[4], corners[6])
            if (maxX < 0f || minX > width) continue

            val playCenter = FloatArray(2)
            projectLocal(0.36f, 0.52333333f, playCenter, 0)

            val invScaleX = if (scaleX > 0f) 1f / scaleX else 1f
            val invScaleY = if (scaleY > 0f) 1f / scaleY else 1f
            val logicalCorners = floatArrayOf(
                corners[0] * invScaleX, corners[1] * invScaleY,
                corners[2] * invScaleX, corners[3] * invScaleY,
                corners[4] * invScaleX, corners[5] * invScaleY,
                corners[6] * invScaleX, corners[7] * invScaleY,
            )
            val hit = DailyPhotoHitInstance(
                key = item.key,
                seal = seal,
                playCenterX = playCenter[0] * invScaleX,
                playCenterY = playCenter[1] * invScaleY,
                playHitRadius = max(27f * scene.unit, item.width * 0.115f),
                corners = logicalCorners,
            )
            val cover = coverTextures[item.key]?.also { it.lastUsedFrame = frameCounter }
            instances.add(
                DrawInstance(
                    item = item,
                    centerY = centerY,
                    axes = m,
                    live = live,
                    seal = seal,
                    distance = distance,
                    hit = hit,
                    cover = cover,
                ),
            )
        }

        instances.sortBy { it.item.depth }
        val focus = instances.firstOrNull { it.item.key == scene.selectedKey }
            ?: return DailyPhotoDrawResult(
                hitInstances = instances.map { it.hit },
                wantsContinuousAnimation = false,
                allVisibleCoversReady = false,
                selectedDrawn = false,
            )

        for (inst in instances) {
            if (inst.distance <= 1.1f) {
                inst.label = obtainLabelTexture(inst.item, scene.motion)
            }
        }

        val focusLabel = focus.label
        val period = focusLabel?.period ?: 0f
        if (period > 0f && scene.motion && focusLabel != null) {
            var rd = reading
            if (rd == null || rd.label !== focusLabel) {
                rd = ReadingState(focusLabel, at = time, elapsed = 0.0)
                reading = rd
            }
            if (scene.settled && rd.at != null) {
                rd.elapsed += max(0.0, time - rd.at!!)
            }
            rd.at = if (scene.settled) time else null
            val travel = period / 29.0
            val ramp = 0.42
            val cycle = 1.45 + travel + ramp
            val elapsed = max(0.0, (rd.elapsed % cycle) - 1.45)
            val tVal = min(elapsed, travel + ramp - elapsed)
            val xOff = 29.0 * if (tVal < ramp) tVal * tVal / (2.0 * ramp) else tVal - ramp * 0.5
            focus.marqueeOffset = (if (elapsed <= travel * 0.5 + ramp * 0.5) xOff else period - xOff).toFloat()
        } else {
            reading = null
        }

        val fastAnim = icon != target || (if (pending) showSpinner && ring != 1f else ring != 0f)
        val iridescent = scene.motion && focus.item.favorite
        val wantsAnimate = scene.motion &&
            (fastAnim || breath != target || target > 0f || pending || reading != null || iridescent) &&
            (fastAnim || scene.settled)

        val turn = sin(lift * PI).toFloat()
        val angle = time * (2.0 * PI / 9.0)
        val dx = cos(angle).toFloat()
        val dy = sin(angle).toFloat()
        val extent = max(abs(dx), abs(dy)).coerceAtLeast(0.001f)

        GLES20.glUseProgram(program)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glEnableVertexAttribArray(attrShape)
        GLES20.glVertexAttribPointer(attrShape, 3, GLES20.GL_FLOAT, false, 24, 0)
        GLES20.glEnableVertexAttribArray(attrNormal)
        GLES20.glVertexAttribPointer(attrNormal, 3, GLES20.GL_FLOAT, false, 24, 12)

        GLES20.glUniform2f(locScreen, width, height)
        GLES20.glUniform1f(locUnit, unit)
        GLES20.glUniform3f(locTint, scene.accentR, scene.accentG, scene.accentB)
        GLES20.glUniform1f(locClockTime, time.toFloat())
        GLES20.glUniform1i(locArt, 0)
        GLES20.glUniform1i(locLabelMap, 1)
        GLES20.glUniform1i(locTailMap, 2)
        GLES20.glUniform1i(locPlayMap, 3)
        GLES20.glUniform1i(locPauseMap, 4)
        GLES20.glUniform1f(locGlyphsReady, if (playGlyphTexId != 0 && pauseGlyphTexId != 0) 1f else 0f)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (playGlyphTexId != 0) playGlyphTexId else fallbackTextureId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (pauseGlyphTexId != 0) pauseGlyphTexId else fallbackTextureId)

        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFuncSeparate(
            GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA,
            GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA,
        )
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)

        val count = instances.size
        for (i in 0 until count) {
            val it = instances[i]
            val p = it.item
            val opacity = 1f - smoothStep((it.distance - 2.03f) / 0.8f)
            val printed = 1f - smoothStep((it.distance - 0.41f) / 0.51f)
            val tap = it.seal * scene.keyPressure
            GLES20.glUniform4f(locPose, p.x * scaleX, it.centerY, p.width * scaleX, camera)
            GLES20.glUniformMatrix3fv(locAxes, 1, false, it.axes, 0)
            GLES20.glUniform4f(locStates, it.live, ring, it.seal, icon)
            val phase = -0.37f + 1.49f * lift + (p.index - scene.position) * 1.21f +
                it.live * (0.46f * sin(time * 1.24).toFloat() + 0.56f - 1.49f * lift)
            val coverReady = it.cover?.ready == true
            GLES20.glUniform4f(locLight, p.light, scene.touchIntensity, phase, if (coverReady) 1f else 0f)
            GLES20.glUniform4f(locFinish, opacity, turn, printed, tap)

            val amount = p.favoriteAmount.coerceIn(0f, 1f)
            val tilt = p.foilTilt
            val idle = if (scene.motion && it === focus) (1f - smoothStep(abs(tilt) / 0.18f)) * amount else 0f
            GLES20.glUniform2f(locCoating, amount, tilt)
            GLES20.glUniform3f(locRimLight, 0.49f * dx / extent, 0.6567f * dy / extent, idle)
            GLES20.glUniform3fv(locPaperLight, 4, it.cover?.paperLight ?: neutralLight, 0)

            val coverTexId = it.cover?.takeIf { c -> c.ready }?.textureId ?: fallbackTextureId
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, coverTexId)
            val lbl = it.label
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lbl?.textureId ?: fallbackTextureId)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (lbl != null && lbl.tailTextureId != 0) lbl.tailTextureId else fallbackTextureId)
            GLES20.glUniform2f(locMarquee, lbl?.period ?: 0f, it.marqueeOffset)

            GLES20.glDepthRangef(1f - (i + 1f) / count, 1f - i.toFloat() / count)
            GLES20.glDepthMask(false)
            GLES20.glUniform1f(locPass, -1f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, SHADOW_VERTEX_COUNT)

            GLES20.glDepthMask(true)
            GLES20.glUniform1f(locPass, 0f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, SHADOW_VERTEX_COUNT, meshVertexCount)
        }

        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthRangef(0f, 1f)
        GLES20.glDepthFunc(GLES20.GL_LESS)
        GLES20.glDisableVertexAttribArray(attrShape)
        GLES20.glDisableVertexAttribArray(attrNormal)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)

        val allReady = instances.all { it.cover != null }
        return DailyPhotoDrawResult(
            hitInstances = instances.map { it.hit },
            wantsContinuousAnimation = wantsAnimate,
            allVisibleCoversReady = allReady,
            selectedDrawn = true,
        )
    }

    fun release() {
        if (released) return
        released = true
        clearCovers()
        for (lbl in labels.values) {
            deleteLabelTexture(lbl)
        }
        labels.clear()
        deleteTexture(fallbackTextureId)
        if (playGlyphTexId != 0) deleteTexture(playGlyphTexId)
        if (pauseGlyphTexId != 0) deleteTexture(pauseGlyphTexId)
        GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
        GLES20.glDeleteProgram(program)
        if (!labelBitmap.isRecycled) labelBitmap.recycle()
        pineconeBitmap?.let { if (!it.isRecycled) it.recycle() }
    }

    private fun obtainLabelTexture(item: DailyPhotoCardInput, motion: Boolean): LabelTexture {
        val markPath = item.sourceMark.path
        val hasLogo = pineconeBitmap != null && !pineconeBitmap.isRecycled
        val cacheKey = "${item.key}|${item.index}|${item.title}|${item.artist}|${item.durationSec}|${item.vip}|${item.locked}|$markPath|$hasLogo|$motion"
        labels[cacheKey]?.let { return it }

        val canvas = labelCanvas
        labelBitmap.eraseColor(0)
        canvas.save()
        canvas.scale(1024f / 300f, 376f / 110f)
        canvas.translate(0f, -290f)

        // 1. Metallic gold pinecone mark
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val logoBmp = pineconeBitmap?.takeIf { !it.isRecycled }
        if (logoBmp != null) {
            val layer = canvas.saveLayer(14f, 298f, 36f, 320f, null)
            canvas.drawBitmap(logoBmp, null, RectF(16f, 301f, 31f, 316f), paint)
            val foilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                shader = LinearGradient(
                    17f, 304f, 32f, 313f,
                    intArrayOf(0xFF784A20.toInt(), 0xFFDBB268.toInt(), 0xFF805020.toInt()),
                    floatArrayOf(0f, 0.53f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(15f, 299f, 34f, 318f, foilPaint)
            canvas.restoreToCount(layer)
        }

        // 2. "SONG" brand + hairline + "No XX"
        val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF866337.toInt()
            textSize = 8.8f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        var pos = if (hasLogo) 38f else 17f
        for (ch in "SONG") {
            val s = ch.toString()
            canvas.drawText(s, pos, 311.7f, brandPaint)
            pos += brandPaint.measureText(s) + 2.1f
        }
        val numText = "No " + (item.index + 1).toString().padStart(2, '0')
        val numPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF866337.toInt()
            textSize = 10.4f
            typeface = EditorialSerifTypefaces.regular
        }
        val right = 282f - numPaint.measureText(numText)
        canvas.drawText(numText, right, 312f, numPaint)

        val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x94A57839.toInt()
        }
        if (right - pos - 18f > 1f) {
            canvas.drawRect(pos + 8f, 308.1f, right - 10f, 308.72f, rulePaint)
        }

        // 3. Song Title (1-line / 2-line / GPU marquee tail strip)
        val name = item.title.replace(WHITESPACE_REGEX, " ").trim()
        val limit = 195f
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1C2624.toInt()
            textSize = 25f
            typeface = EditorialSerifTypefaces.regular
        }
        var tailTexId = 0
        var period = 0f
        val rawTitleWidth = max(1f, titlePaint.measureText(name))
        val fitted = min(25f, 25f * limit / rawTitleWidth * 1.075f)
        if (fitted >= 19.6f) {
            titlePaint.textSize = fitted
            drawFitText(canvas, name, 17f, 350f, limit, titlePaint)
        } else {
            val chars = splitGraphemes(name)
            var first: String? = null
            var second = ""
            var overflow = false
            for (sz in 20 downTo 17) {
                titlePaint.textSize = sz.toFloat()
                var best = Float.POSITIVE_INFINITY
                val total = titlePaint.measureText(name)
                for (j in 1 until chars.size) {
                    val left = chars.subList(0, j).joinToString("").trim()
                    val w = titlePaint.measureText(left)
                    if (w > limit) break
                    val join = isAsciiWord(chars[j - 1]) && isAsciiWord(chars[j])
                    if (join && sz > 17) continue
                    val rightStr = chars.subList(j, chars.size).joinToString("").trim()
                    val rest = if (total > limit * 2.2f) total - w else titlePaint.measureText(rightStr)
                    if (rest > limit && sz > 17) continue
                    val cost = abs(rest - w) + (if (join) 500f else 0f) + (if (rest > limit) 1000f else 0f)
                    if (cost < best) {
                        best = cost
                        first = left
                        second = rightStr
                    }
                }
                if (first != null) {
                    overflow = titlePaint.measureText(second) > limit
                    break
                }
            }
            if (first == null) {
                titlePaint.textSize = 17f
                first = name
                second = ""
                overflow = false
            }
            if (overflow && !motion) {
                val rows = if (titlePaint.measureText(name) * 14f / 17f < limit * 3f) 3 else 4
                val step = 46f / rows
                titlePaint.textSize = step - 1f
                val remChars = chars.toMutableList()
                for (row in 0 until rows) {
                    if (remChars.isEmpty()) break
                    val remaining = rows - row
                    var end = remChars.size
                    if (remaining > 1) {
                        val goal = titlePaint.measureText(remChars.joinToString("")) / remaining
                        var best = Float.POSITIVE_INFINITY
                        for (j in 1 until remChars.size) {
                            val w = titlePaint.measureText(remChars.subList(0, j).joinToString(""))
                            val cut = isAsciiWord(remChars[j - 1]) && isAsciiWord(remChars[j])
                            val cost = abs(w - goal) + (if (cut) 24f else 0f)
                            if (cost < best) {
                                best = cost
                                end = j
                            }
                            if (w > goal + 25f) break
                        }
                    }
                    val chunk = remChars.subList(0, end).joinToString("").trim()
                    remChars.subList(0, end).clear()
                    drawFitText(canvas, chunk, 17f, 316f + step * (row + 1), limit, titlePaint)
                }
            } else {
                drawFitText(canvas, first, 17f, 337f, limit, titlePaint)
                if (!overflow) {
                    drawFitText(canvas, second, 17f, 358f, limit, titlePaint)
                } else {
                    period = ceil(titlePaint.measureText(second)) + 32f
                    val stripW = min(maxTextureSize, ceil(period * 1024f / 300f).toInt()).coerceAtLeast(16)
                    val stripBmp = Bitmap.createBitmap(stripW, 82, Bitmap.Config.ARGB_8888)
                    try {
                        val stripCanvas = Canvas(stripBmp)
                        stripCanvas.scale(stripW / period, 82f / 24f)
                        stripCanvas.drawText(second, 0f, 17f, titlePaint)
                        tailTexId = uploadBitmapTexture(stripBmp, generateMipmaps = false)
                    } finally {
                        stripBmp.recycle()
                    }
                }
            }
        }

        // 4. Artist · duration + source mark + VIP + Lock
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF666861.toInt()
            textSize = 13f
            typeface = Typeface.SANS_SERIF
        }
        val timeText = if (item.durationSec > 0L) {
            val mins = item.durationSec / 60L
            val secs = (item.durationSec % 60L).toString().padStart(2, '0')
            "  ·  $mins:$secs"
        } else ""
        val available = limit - artistPaint.measureText(timeText) -
            (if (item.vip) 30f else 0f) - (if (item.locked) 16f else 0f) - 21f
        val cleanArtist = item.artist.take(240).replace(WHITESPACE_REGEX, " ").trim()
        val line = trimToWidth(cleanArtist, max(12f, available), artistPaint) + timeText
        val baseline = if (fitted >= 19.6f) 374f else 381f
        canvas.drawText(line, 17f, baseline, artistPaint)

        var x = 17f + artistPaint.measureText(line) + 6f
        val markBmp = runCatching { item.sourceMark.bitmap(appContext.resources) }.getOrNull()
        if (markBmp != null && !markBmp.isRecycled) {
            canvas.drawBitmap(markBmp, null, RectF(x, baseline - 12.5f, x + 15f, baseline + 2.5f), paint)
        }
        x += 21f
        if (item.vip) {
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 0.68f
                color = 0xFFC6A879.toInt()
            }
            canvas.drawRect(x, baseline - 10.2f, x + 21.5f, baseline + 1.6f, strokePaint)
            val vipPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF925E30.toInt()
                textSize = 8.2f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            canvas.drawText("VIP", x + 4f, baseline - 1.4f, vipPaint)
            x += 28f
        }
        if (item.locked) {
            val lockStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.3f
                color = 0xFF766851.toInt()
            }
            val lockFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = 0xFF766851.toInt()
            }
            canvas.drawArc(RectF(x + 2f, baseline - 10f, x + 8f, baseline - 4f), 180f, 180f, false, lockStroke)
            canvas.drawRect(x, baseline - 7f, x + 10f, baseline, lockFill)
        }
        canvas.restore()

        val labelTexId = uploadBitmapTexture(labelBitmap, generateMipmaps = false)
        val entry = LabelTexture(labelTexId, tailTexId, period)
        labels[cacheKey] = entry
        if (labels.size > 18) {
            val iter = labels.entries.iterator()
            if (iter.hasNext()) {
                val oldest = iter.next().value
                iter.remove()
                deleteLabelTexture(oldest)
            }
        }
        return entry
    }

    private fun drawFitText(canvas: Canvas, text: String, x: Float, y: Float, maxWidth: Float, paint: TextPaint) {
        val w = paint.measureText(text)
        if (w <= maxWidth || w <= 0f) {
            canvas.drawText(text, x, y, paint)
        } else {
            val prevScale = paint.textScaleX
            paint.textScaleX = (maxWidth / w).coerceIn(0.6f, 1f)
            canvas.drawText(text, x, y, paint)
            paint.textScaleX = prevScale
        }
    }

    private fun trimToWidth(value: String, maxWidth: Float, paint: TextPaint): String {
        if (paint.measureText(value) <= maxWidth) return value
        val chars = splitGraphemes(value)
        var lo = 0
        var hi = chars.size
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (paint.measureText(chars.subList(0, mid).joinToString("") + "…") <= maxWidth) lo = mid else hi = mid
        }
        return chars.subList(0, lo).joinToString("") + "…"
    }

    private fun splitGraphemes(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val iterator = BreakIterator.getCharacterInstance(Locale.getDefault())
        iterator.setText(text)
        val result = ArrayList<String>(text.length)
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            result.add(text.substring(start, end))
            start = end
            end = iterator.next()
        }
        return result
    }

    private fun isAsciiWord(token: String): Boolean =
        token.length == 1 && (token[0] in 'A'..'Z' || token[0] in 'a'..'z' || token[0] in '0'..'9')

    private fun trimCoverTextures() {
        if (coverTextures.size <= COVER_TEXTURE_LIMIT) return
        val unused = coverTextures.entries.filter { it.value.lastUsedFrame < frameCounter }
            .sortedBy { it.value.lastUsedFrame }
        for (entry in unused) {
            if (coverTextures.size <= COVER_TEXTURE_LIMIT) break
            if (entry.value.textureId != 0) deleteTexture(entry.value.textureId)
            coverTextures.remove(entry.key)
        }
    }

    private fun deleteLabelTexture(lbl: LabelTexture) {
        if (lbl.textureId != 0) deleteTexture(lbl.textureId)
        if (lbl.tailTextureId != 0) deleteTexture(lbl.tailTextureId)
    }

    private fun deleteTexture(id: Int) {
        if (id != 0) GLES20.glDeleteTextures(1, intArrayOf(id), 0)
    }

    private fun createSolidFallbackTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        val buf = ByteBuffer.allocateDirect(4).put(byteArrayOf(-1, -1, -1, -1))
        buf.position(0)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        return id
    }

    private fun loadDrawableTexture(resId: Int): Int {
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPremultiplied = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = runCatching { BitmapFactory.decodeResource(appContext.resources, resId, opts) }.getOrNull() ?: return 0
        return try {
            val width = bmp.width
            val height = bmp.height
            if (width <= 0 || height <= 0) return 0
            val bytes = ByteBuffer.allocateDirect(width * height * 4)
            bmp.copyPixelsToBuffer(bytes)
            bytes.position(0)
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            val id = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes,
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            if (isPowerOfTwo(width) && isPowerOfTwo(height)) {
                GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            } else {
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            }
            id
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun uploadBitmapTexture(bitmap: Bitmap, generateMipmaps: Boolean): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        val pot = isPowerOfTwo(bitmap.width) && isPowerOfTwo(bitmap.height)
        if (generateMipmaps && pot) {
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            if (maxAnisotropy > 1f) {
                GLES20.glTexParameterf(GLES20.GL_TEXTURE_2D, GL_TEXTURE_MAX_ANISOTROPY_EXT, maxAnisotropy)
            }
        } else {
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        }
        return id
    }

    private fun isPowerOfTwo(v: Int): Boolean = v > 0 && (v and (v - 1)) == 0

    private fun respondSpring(state: SpringState, target: Float, rate: Float, dt: Float): Float {
        val delta = state.value - target
        val v = state.speed + rate * delta
        val decay = exp((-rate * dt).toDouble()).toFloat()
        state.value = target + (delta + v * dt) * decay
        state.speed = (state.speed - rate * v * dt) * decay
        if (abs(state.value - target) < 0.001f && abs(state.speed) < 0.018f) {
            state.value = target
            state.speed = 0f
        }
        return state.value
    }

    private fun smoothStep(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun buildGeometryVertices(): FloatArray {
        val list = ArrayList<Float>(12000)
        // Tight shadow quad (6 vertices = 2 triangles): local xy in [-1, 1] scaled by (0.71, 0.92) in VS.
        val shadowQuad = floatArrayOf(
            -1f, -1f, 0f, 0f, 0f, 1f,
             1f, -1f, 0f, 0f, 0f, 1f,
             1f,  1f, 0f, 0f, 0f, 1f,
            -1f, -1f, 0f, 0f, 0f, 1f,
             1f,  1f, 0f, 0f, 0f, 1f,
            -1f,  1f, 0f, 0f, 0f, 1f,
        )
        for (v in shadowQuad) list.add(v)

        fun ring(inset: Float, z: Float, angle: Float): List<FloatArray> {
            val points = ArrayList<FloatArray>(28)
            val sa = sin(angle)
            val ca = cos(angle)
            for (j in 0 until 4) {
                for (i in 0..6) {
                    val t = ((j - 1 + i / 6.0) * PI * 0.5).toFloat()
                    val c = cos(t)
                    val s = sin(t)
                    val cx = (if (j < 2) 1f else -1f) * 0.485f + c * (0.015f - inset)
                    val cy = (if (j == 0 || j == 3) -1f else 1f) * (0.66666667f - 0.015f) + s * (0.015f - inset)
                    points.add(floatArrayOf(cx, cy, z, c * sa, s * sa, ca))
                }
            }
            return points
        }

        val rings = listOf(
            ring(0.006f, 0.0095f, 0f),
            ring(0.0015f, 0.008f, 0.88f),
            ring(0f, 0.005f, 1.47f),
            ring(0f, -0.006f, 1.57f),
            ring(0.004f, -0.009f, 2.65f),
        )
        val nPts = rings[0].size
        fun push(p: FloatArray) { for (v in p) list.add(v) }
        for (i in 0 until nPts) {
            val j = (i + 1) % nPts
            list.add(0f); list.add(0f); list.add(0.0095f); list.add(0f); list.add(0f); list.add(1f)
            push(rings[0][i])
            push(rings[0][j])
            for (k in 1 until rings.size) {
                val a = rings[k - 1]
                val b = rings[k]
                push(a[i]); push(b[i]); push(b[j])
                push(a[i]); push(b[j]); push(a[j])
            }
        }
        return list.toFloatArray()
    }

    private fun compileProgram(vsSource: String, fsSource: String): Int {
        fun compile(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            check(shader != 0) { "glCreateShader failed" }
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                error("DailyPhoto shader compile failed: $log")
            }
            return shader
        }
        val vs = compile(GLES20.GL_VERTEX_SHADER, vsSource)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fsSource)
        val prog = GLES20.glCreateProgram()
        check(prog != 0) { "glCreateProgram failed" }
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(prog)
            GLES20.glDeleteProgram(prog)
            error("DailyPhoto program link failed: $log")
        }
        return prog
    }

    private companion object {
        const val SHADOW_VERTEX_COUNT = 6
        const val COVER_TEXTURE_LIMIT = 64
        const val GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE
        const val GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FF
        val WHITESPACE_REGEX = Regex("""\s+""")

        const val VERTEX_SHADER = """
            attribute vec3 shape;
            attribute vec3 normal;
            uniform vec2 screen;
            uniform vec4 pose;
            uniform mat3 axes;
            uniform float pass;
            varying vec3 n;
            varying vec2 uv;
            varying float vScreenY;
            void main() {
                n = axes * normal;
                uv = vec2(shape.x + 0.5, shape.y * 0.75 + 0.5);
                vec3 local = shape;
                if (pass < 0.0) {
                    local = vec3(shape.xy * vec2(0.71, 0.92), 0.0);
                    uv = local.xy;
                }
                vec3 v = axes * local * pose.z;
                float q = 1.0 - v.z / pose.w;
                vec2 p = pose.xy * q + v.xy;
                vScreenY = (p.y / max(0.001, q)) / max(1.0, screen.y);
                gl_Position = vec4((2.0 * p / screen - q) * vec2(1.0, -1.0), -v.z / pose.w, q);
            }
        """

        const val FRAGMENT_SHADER = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform vec2 screen;
            uniform vec4 pose, states, light, finish;
            uniform vec3 tint;
            uniform sampler2D art, labelMap, tailMap, playMap, pauseMap;
            uniform float glyphsReady;
            uniform vec2 marquee;
            uniform float pass, unit, clockTime;
            uniform vec2 coating;
            uniform vec3 paperLight[4], rimLight;
            varying vec3 n;
            varying vec2 uv;
            varying float vScreenY;

            float bell(float x) { return exp(-x * x); }
            float grain(vec2 p) {
                vec3 v = fract(vec3(p.xyx) * 0.1031);
                v += dot(v, v.yzx + 33.33);
                return fract((v.x + v.y) * v.z) - 0.5;
            }
            float edgeAt(vec2 p, vec2 size, float radius) {
                vec2 d = abs(p) - size + radius;
                return radius - length(max(d, 0.0)) - min(max(d.x, d.y), 0.0);
            }

            void main() {
                float vFade = smoothstep(0.0, 0.025, vScreenY) * (1.0 - smoothstep(0.965, 1.0, vScreenY));
                if (vFade <= 0.001) discard;
                if (pass < 0.0) {
                    if (finish.x > 0.99 && edgeAt(uv, vec2(0.478, 0.644), 0.018) > 0.0) discard;
                    float h = finish.y;
                    float offset = 0.027 + 0.033 * h;
                    float edge = edgeAt(uv - vec2(0.0, offset), vec2(0.477, 0.642), 0.035);
                    float soft = 1.0 - smoothstep(-0.138 - 0.028 * h, 0.082, -edge);
                    float contact = edgeAt(uv - vec2(0.0, 0.014), vec2(0.495, 0.66), 0.019);
                    float alpha = 0.29 * soft + 0.23 * smoothstep(-0.032, 0.012, contact);
                    if (alpha <= 0.001) discard;
                    gl_FragColor = vec4(0.049, 0.044, 0.032, alpha * finish.x * vFade);
                    return;
                }
                vec2 paper = vec2(uv.x, uv.y * 1.33333333);
                vec2 rel = paper - vec2(0.5, 0.66666667);
                float edge = edgeAt(rel, vec2(0.5, 0.66666667), 0.015);
                float px = 0.72 / max(1.0, pose.z);
                vec3 N = normalize(n);
                float live = states.x, waiting = states.y, seal = states.z;
                float pulse = 0.5 + 0.5 * sin(clockTime * 1.58);
                float play = states.w;
                float highlight = bell((0.805 * uv.x + 0.44 * uv.y - light.z) * 6.7);
                float fiber = grain(floor(paper * 833.0)) * 0.037 + grain(floor(paper * 1531.0)) * 0.019;
                vec3 sheet = mix(vec3(1.0, 0.994, 0.97), vec3(0.956, 0.936, 0.894), 0.63 * uv.y + 0.37 * uv.x);
                vec3 base = sheet + fiber;
                float inset = edgeAt(paper - vec2(0.5), vec2(0.46666667), 0.004);
                float foil = coating.x;
                if (foil < 1.0 && inset < px) {
                    vec2 f = smoothstep(vec2(0.05), vec2(0.95), paper);
                    vec3 bounce = mix(mix(paperLight[0], paperLight[1], f.x),
                                      mix(paperLight[2], paperLight[3], f.x), f.y);
                    float spill = 0.086 + 0.29 * exp(9.0 * min(inset, 0.0));
                    base -= spill * (1.0 - bounce);
                }
                vec3 spectral = vec3(0.0);
                float gloss = 0.0, glint = 0.0, travel = 0.0;
                if (foil > 0.001) {
                    float tilt = coating.y;
                    float axis = rel.x + (0.36 + 0.085 * clamp(tilt, -1.0, 1.0)) * rel.y;
                    float drift = rimLight.z * (0.096 * sin(clockTime * 0.698) + 0.022 * sin(clockTime * 1.396));
                    float view = axis + tilt + 0.064 * rel.y * rel.y + 0.028 * rel.x * rel.y + drift;
                    float band = 1.17 * (fract((view - 0.035) / 1.17 + 0.5) - 0.5);
                    float aqua = bell((band + 0.15) * 7.2);
                    float violet = bell((band - 0.083) * 8.6);
                    float gold = bell((band - 0.318) * 6.7);
                    spectral = vec3(0.91, 0.858, 0.814) + aqua * vec3(-0.55, 0.12, 0.135)
                        + violet * vec3(-0.20, -0.32, 0.21) + gold * vec3(0.10, 0.008, -0.313);
                    float ruling = sin(436.0 * (rel.x + 0.302 * rel.y + 0.085 * rel.y * rel.y));
                    float grooves = (1.0 - smoothstep(0.002, 0.004, px)) * ruling;
                    float lobe = bell(band * 5.25);
                    glint = bell((band + 0.013) * 32.0) + 0.34 * bell((band + 0.074) * 102.0);
                    gloss = 0.035 + 0.15 * aqua + 0.165 * violet + 0.062 * gold + 0.064 * lobe;
                    gloss *= 1.0 + 0.095 * grooves + fiber * 3.0;
                    travel = bell((0.805 * uv.x + 0.44 * uv.y + 0.24 - 1.74 * foil) * 6.5) * sin(foil * 3.14159265);
                    vec3 film = mix(vec3(0.97, 0.957, 0.947), spectral, 0.51)
                        + 0.19 * glint + 0.057 * lobe + grooves * (0.008 + 0.012 * lobe) + fiber * 1.33;
                    float cut = 0.5 + 0.5 * cos(17.0 * view + 0.7);
                    vec3 metal = mix(vec3(0.57, 0.361, 0.222), vec3(1.0, 0.946, 0.764), cut);
                    metal += 0.28 * bell((edge - 0.010) * 460.0) + 0.28 * glint;
                    float rim = 1.0 - smoothstep(0.008, 0.020, edge);
                    float pin = bell((edge - 0.021) * 620.0);
                    base = mix(base, mix(film, metal, rim + 0.79 * pin) + 0.14 * travel, foil);
                    if (rimLight.z > 0.0 && edge < 0.034) {
                        vec2 d = rel - rimLight.xy;
                        float corona = exp(-dot(d, d) * 26.0);
                        float spark = exp(-dot(d, d) * 220.0);
                        base += foil * rimLight.z * vec3(1.0, 0.965, 0.88) * (1.0 - smoothstep(0.016, 0.034, edge)) *
                            (0.21 * corona + 0.54 * spark + 0.16 * pin * corona);
                    }
                }
                if (inset > -2.0 * px) {
                    vec2 cover = (paper - vec2(0.03333333)) / 0.93333333;
                    vec3 pigment = texture2D(art, clamp(cover, 0.0, 1.0)).rgb;
                    pigment = mix(pigment, vec3(1.0, 0.975, 0.92), 0.011) + fiber * 0.42;
                    base = mix(base, pigment, smoothstep(-px, px, inset) * light.w);
                    base -= vec3(0.108, 0.115, 0.125) * bell(inset * 435.0);
                    vec3 printInk = base;
                    if (foil > 0.001) {
                        float tilt = smoothstep(0.0, 0.26, abs(coating.y));
                        float reflectance = mix(0.38 * (1.0 - smoothstep(0.0, 0.04, inset)), 1.0, tilt);
                        vec3 lightInk = mix(printInk, spectral, gloss * (0.84 + 0.30 * dot(printInk, vec3(0.299, 0.587, 0.114))));
                        lightInk += glint * 0.151 * (1.0 - 0.48 * printInk);
                        vec3 coated = mix(printInk, lightInk, reflectance);
                        coated = mix(coated, vec3(1.0, 0.85, 0.64), 0.87 * bell(inset * 500.0));
                        base = mix(base, coated, foil) + travel * 0.165 * vec3(1.0, 0.94, 0.85) * (1.0 - 0.55 * printInk);
                    }
                } else if (paper.y > 0.96666667) {
                    vec4 ink = texture2D(labelMap, vec2(uv.x, (paper.y - 0.96666667) / 0.36666667));
                    vec2 line = paper * 300.0 - vec2(17.0, 341.0);
                    if (marquee.x > 0.0 && line.x >= 0.0 && line.x < 195.0 && line.y > 0.0 && line.y < 24.0) {
                        float u = fract((line.x + marquee.y) / marquee.x);
                        ink = texture2D(tailMap, vec2(u, line.y / 24.0));
                        ink.a *= smoothstep(0.0, 5.0, 195.0 - line.x) * smoothstep(0.0, min(4.0, marquee.y) + 0.01, line.x);
                    }
                    // Android Canvas bitmaps uploaded via GLUtils have premultiplied RGB.
                    vec3 unpremulInk = ink.a > 0.001 ? clamp(ink.rgb / ink.a, 0.0, 1.0) : vec3(0.0);
                    if (paper.y < 1.058) {
                        float gild = bell((uv.x - 0.5 - 0.63 * sin(clockTime * 1.24)) * 7.5);
                        unpremulInk += vec3(0.26, 0.19, 0.085) * highlight + vec3(0.49, 0.36, 0.16) * gild * live;
                        ink.a = mix(ink.a, min(1.0, ink.a * 1.85), gild * live);
                        if (foil > 0.001) {
                            vec2 q = abs(paper * 300.0 - vec2(158.0, 308.4));
                            ink.a *= 1.0 - foil * (1.0 - smoothstep(12.5, 13.5, q.x));
                            vec2 a = q / vec2(5.0, 6.6);
                            float d = a.x + a.y + 3.6 * a.x * a.y;
                            float side = abs(q.x - 9.0) / 1.46 + q.y / 1.95;
                            float star = 1.0 - smoothstep(0.83, 1.17, min(d, side));
                            vec3 stamp = mix(vec3(0.56, 0.267, 0.115), vec3(0.94, 0.69, 0.31),
                                             bell((paper.y * 300.0 - 308.0 + 0.38 * (paper.x * 300.0 - 158.0)) * 0.43));
                            base = mix(base, stamp + gild * live * 0.21, star * foil * finish.z);
                        }
                    }
                    base = mix(base, unpremulInk, ink.a * finish.z);
                }
                vec2 key = paper - vec2(0.86, 1.19);
                float r = length(key);
                if (seal > 0.001 && r < 0.112) {
                    float change = 4.0 * play * (1.0 - play);
                    float press = clamp(finish.w + 0.24 * change, 0.0, 1.0);
                    vec2 z = key * (1.0 + 0.060 * press);
                    r = length(z);
                    float ang = atan(z.y, z.x + 0.00001);
                    float radius = 0.071667;
                    float lamp = dot(z, vec2(-0.57, -0.82));
                    float lit = clamp(0.5 + 0.5 * lamp / max(r, 0.001), 0.0, 1.0);
                    float d = length(z - vec2(0.004, 0.0065) * (1.0 - 0.82 * press)) - radius;
                    float shade = 0.155 * bell(max(d, 0.0) * 67.0) + 0.105 * bell(max(d, 0.0) * 185.0);
                    vec3 surround = base - vec3(0.91, 0.94, 0.98) * shade * (1.0 - 0.66 * press);
                    surround += vec3(0.11, 0.105, 0.09) * lit * bell((r - radius - 0.003) * 285.0);
                    vec3 disk = mix(vec3(0.865, 0.808, 0.764), vec3(1.0, 0.991, 0.965), clamp(0.57 + lamp * 7.8, 0.0, 1.0));
                    disk += fiber * 0.42 + 0.027 * highlight - 0.055 * press;
                    disk += 0.053 * lit * bell((r - radius + 0.009) * 155.0);
                    disk += vec3(0.091, 0.088, 0.077) * (1.0 - lit) * bell((r - radius + 0.005) * 350.0);
                    vec3 edgeInk = mix(vec3(0.785, 0.693, 0.586), vec3(1.0, 1.0, 0.984), lit);
                    float gleam = pow(0.5 + 0.5 * cos(ang + clockTime * 1.43), 12.0);
                    edgeInk += vec3(0.32, 0.27, 0.18) * (gleam * live + 0.4 * change);
                    disk = mix(disk, edgeInk, smoothstep(radius - 0.002 - px, radius - 0.002 + px, r));
                    float icon;
                    vec3 inkColor = vec3(0.145, 0.235, 0.220);
                    if (glyphsReady > 0.5) {
                        vec2 q = z - vec2(0.00045, 0.001);
                        float side = q.x < 0.0 ? -1.0 : 1.0;
                        float startWidth = side < 0.0 ? 0.024 : 0.0329;
                        float endWidth = side < 0.0 ? 0.024 : 0.02354;
                        float slot = side < 0.0 ? 0.00593 : 0.00524;
                        float gap = slot * smoothstep(0.14, 0.93, play);
                        float u = (abs(q.x) - gap) / (mix(startWidth, endWidth, play) - gap);
                        float fromX = side * startWidth * u;
                        float toX = side * mix(slot, endWidth, u);
                        float x = clamp(u, 0.0, 1.0), cap = 4.0 * x * (1.0 - x), x4 = x * x * x * x;
                        float fromH = side < 0.0 ? 0.02845 + 0.005 * cap - 0.003 * x4
                            : max(0.004, 0.02845 - 0.0213 * x - 0.004 * x4 * x4 * x4);
                        float toH = 0.020 + 0.009 * sqrt(cap);
                        float y = q.y / mix(fromH, toH, play);
                        vec2 uvPlay = 0.5 + vec2(fromX - 0.00435, y * fromH) / 0.077;
                        vec2 uvPause = 0.5 + vec2(toX, y * toH) / 0.067;
                        vec4 start = texture2D(playMap, clamp(uvPlay, 0.0, 1.0));
                        vec4 stop = texture2D(pauseMap, clamp(uvPause, 0.0, 1.0));
                        float blend = smoothstep(0.0, 1.0, play);
                        float weight = mix(start.a, stop.a, blend);
                        icon = weight * smoothstep(gap - 2.0 * px, gap, abs(q.x));
                        vec3 pearl = mix(start.rgb * start.a, stop.rgb * stop.a, blend) / max(0.001, weight);
                        float lightness = dot(pearl, vec3(0.30, 0.59, 0.11));
                        inkColor = vec3(0.085, 0.159, 0.157) + vec3(0.33, 0.347, 0.354) * smoothstep(0.76, 1.0, lightness);
                        inkColor += 0.09 * bell((q.y + 0.017) * 85.0) * smoothstep(0.83, 0.98, lightness);
                    } else {
                        vec2 v = vec2(abs(z.y) - 0.025, z.x - 0.002 + 0.025 / 1.73205);
                        if (v.x + 1.73205 * v.y > 0.0) v = 0.5 * vec2(v.x - 1.73205 * v.y, -1.73205 * v.x - v.y);
                        v.x -= clamp(v.x, -0.05, 0.0);
                        float triangle = -length(v) * sign(v.y) - 0.0055;
                        float bars = length(vec2(abs(z.x) - 0.0125, max(0.0, abs(z.y) - 0.018))) - 0.0065;
                        float gap = 0.006 * play - 0.003 * (1.0 - play) - abs(z.x);
                        icon = 1.0 - smoothstep(-px, px, max(gap, mix(triangle, bars, play)));
                    }
                    float ring = bell((r - 0.051) * 395.0) * (0.58 + 0.42 * cos(ang - clockTime * 6.0));
                    disk = mix(disk, vec3(0.145, 0.235, 0.220), ring * waiting * 0.86);
                    disk = mix(disk, inkColor, icon * (1.0 - 0.35 * waiting));
                    base = mix(base, mix(disk, surround, smoothstep(radius - px, radius + px, r)), seal);
                }
                float shine = 0.008 + 0.115 * finish.y + 0.062 * light.y + 0.046 * live * (0.35 + 0.65 * pulse);
                base += highlight * shine + (0.009 * live * pulse + 0.008 * light.y) * tint;
                if (edge < 0.016) {
                    float bevel = 1.0 - smoothstep(0.001, 0.007, edge);
                    float side = clamp(0.54 - 0.32 * N.x - 0.54 * N.y, 0.0, 1.0);
                    base = mix(base, mix(vec3(0.627, 0.584, 0.498), vec3(1.0, 0.99, 0.94), side), bevel);
                    base += 0.043 * bell((edge - 0.004) * 530.0);
                }
                float edgeAa = smoothstep(-0.35 * px, 1.15 * px, edge);
                gl_FragColor = vec4(base * light.x, finish.x * vFade * edgeAa);
            }
        """
    }
}
