package com.songguomusic.app.visual.immersive

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.SystemClock
import com.songguomusic.app.ui.components.LiquidGlassMaterialOptics
import com.songguomusic.app.ui.glass.demoGlassSamplingInsetDp
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** All methods are called exclusively by the owning EGL thread. */
internal class ImmersiveRenderer(val backgroundOnly: Boolean = false) {
    private val background = StageProgram(StageShaders.backgroundVertex, StageShaders.backgroundFragment)
    private val particlesResource = lazy(LazyThreadSafetyMode.NONE) { StageProgram(StageShaders.particleVertex, StageShaders.particleFragment) }
    private val planesResource = lazy(LazyThreadSafetyMode.NONE) { StageProgram(StageShaders.planeVertex, StageShaders.textureFragment) }
    private val glassResource = lazy(LazyThreadSafetyMode.NONE) { StageProgram(StageShaders.glassVertex, StageShaders.glassFragment) }
    private val playbackGlassResource = lazy(LazyThreadSafetyMode.NONE) { StageProgram(StageShaders.glassVertex, StageShaders.playbackGlassFragment) }
    private val texturesResource = lazy(LazyThreadSafetyMode.NONE) { StageTextures() }
    private val particles by particlesResource
    private val planes by planesResource
    private val glass by glassResource
    private val playbackGlass by playbackGlassResource
    private val textures by texturesResource
    private val songTransition = StageSongTransition(SystemClock::elapsedRealtime)
    private val shelfSpring = StageShelfSpring()
    private val playbackMotion = StagePlaybackMotion(SystemClock::elapsedRealtime)
    private val musicMotion = StageMusicMotion(SystemClock::elapsedRealtime)
    private var backdropId = 0
    private var backdropWidth = 0
    private var backdropHeight = 0
    private var backdropY = 0
    private val buffers = IntArray(if (backgroundOnly) 1 else 3)
    private val cloud by lazy(LazyThreadSafetyMode.NONE) { FloatArray(GRID * GRID * PARTICLE_FLOATS) }
    private val cloudUpload by lazy(LazyThreadSafetyMode.NONE) {
        ByteBuffer.allocateDirect(cloud.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
    var backgroundDrawState: StageBackgroundDrawState? = null
        private set
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val tint = floatArrayOf(0.35f, 0.57f, 0.67f)
    private val desiredTint = tint.copyOf()
    private var time = 0f
    private var shelfBreathPhase = 0f
    private var motion = 0f
    private var shelf = 0f
    private var detail = 0f
    private var shelfPosition = Float.NaN
    private var shelfCenter = 0.72f
    private var shelfHeight = 0.14f
    private var shelfAspect = StageShelfLayout.CARD_ASPECT
    private var lyricBottom = 0.82f
    private var stageCenterY = 0f
    private var stageWidthFraction = 1f
    private var coverScale = 1.06f
    private var stageScale = 1f
    private var userOrbitX = 0f
    private var userOrbitY = 0f
    private var artworkBlend = 1f
    private val artworkResponse = StageScalarResponse(1f, 160)
    private val backdrop = StageBackdropTransition()
    private val detailResponse = StageScalarResponse(0f)
    private val tintResponses = Array(3) { StageScalarResponse(tint[it], 160) }
    private var halfHeight = 3f
    private var viewportAspect = 1f
    private var width = 1
    private var viewportHeight = 1
    private val cameraZ = StageShelfLayout.CAMERA_DISTANCE
    private var lyricSignature = 0
    private var lyricsInitialized = false
    private val lyricRows = LinkedHashMap<String, LyricRow>()
    val hasPendingSpatialMotion: Boolean get() = backdrop.isRunning || artworkResponse.isRunning || detailResponse.isRunning ||
        shelfSpring.isRunning || ((!backgroundOnly || !hasArtwork) && tintResponses.any { it.isRunning }) ||
        lyricRows.values.any {
            it.offsetResponse.isRunning || it.opacityResponse.isRunning || it.yResponse?.isRunning == true
        }
    // This front cache follows the same keys and twelve-entry insertion order as StageTextures.
    // Only prepareShelfTexture calls textures.card, so an evicted GL id cannot remain here.
    private val preparedCards = LinkedHashMap<StageCardTextureKey, StageTexture>()
    private var textColorArgb: Int? = null
    private var artworkUploaded = false
    private var hasArtwork = false
    private var tintInitialized = false

    private class LyricRow(
        val key: String,
        var text: String,
        var translation: String?,
        var offset: Float,
        var desiredOffset: Float,
        var opacity: Float,
        var desiredOpacity: Float,
        var y: Float = Float.NaN,
        var progress: Float = 0f,
        var timedProgress: Boolean = false,
        var desiredPhraseLight: Float = 0f,
    ) {
        val offsetResponse = StageScalarResponse(offset)
        val opacityResponse = StageScalarResponse(opacity, 120)
        var yResponse: StageScalarResponse? = null
        val phraseLightResponse = StageScalarResponse(0f, 160)
    }

    init {
        GLES20.glGenBuffers(buffers.size, buffers, 0)
        check(buffers.all { it != 0 }) { "Unable to create the stage geometry" }
        upload(buffers[0], floatArrayOf(
            -0.5f, -0.5f, 0f, 0f, 1f,
             0.5f, -0.5f, 0f, 1f, 1f,
            -0.5f,  0.5f, 0f, 0f, 0f,
             0.5f,  0.5f, 0f, 1f, 0f
        ))
        if (!backgroundOnly) {
            createCloud()
            val driftRandom = Random(7301)
            val drift = FloatArray(56 * PARTICLE_FLOATS)
            for (i in 0 until 56) {
                val offset = i * PARTICLE_FLOATS
                drift[offset] = driftRandom.nextFloat() * 2f - 1f
                drift[offset + 1] = driftRandom.nextFloat()
                for (c in 3..8) drift[offset + c] = .82f
                drift[offset + 9] = driftRandom.nextFloat()
            }
            upload(buffers[2], drift)
        }
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glClearColor(0.01f, 0.015f, 0.025f, 1f)
    }

    private var ambientArtwork = 0
    private var previousAmbientArtwork = 0

    private var previousPixels: IntArray? = null
    private var currentPixels: IntArray? = null

    private fun uploadAmbientArtwork(sample: Bitmap) {
        // Blur a tiny independent texture once per cover, not eighteen full-screen samples per frame.
        val soft = Bitmap.createScaledBitmap(sample, 48, 48, true)
        var pixels = IntArray(48 * 48)
        soft.getPixels(pixels, 0, 48, 0, 0, 48, 48)
        repeat(3) { pixels = com.songguomusic.app.ui.components.boxBlurArgb(pixels, 48, 48, 3) }
        if (backgroundOnly) {
            // A → B → C mid-fade: rebase the old texture once, without reading back the screen.
            val a = previousPixels
            val b = currentPixels
            previousPixels = if (a != null && b != null && artworkBlend < 1f) {
                val visible = visibleBackdropPixels(a, b, artworkBlend)
                soft.setPixels(visible, 0, 48, 0, 0, 48, 48)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ambientArtwork)
                android.opengl.GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, soft)
                visible
            } else b
            currentPixels = pixels
        }
        if (previousAmbientArtwork != 0) GLES20.glDeleteTextures(1, intArrayOf(previousAmbientArtwork), 0)
        previousAmbientArtwork = ambientArtwork
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        ambientArtwork = ids[0]
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ambientArtwork)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        soft.setPixels(pixels, 0, 48, 0, 0, 48, 48)
        android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, soft, 0)
        soft.recycle()
    }

    private var bridge: StageBackdropMix.Sample? = null
    private val startTint = FloatArray(3)
    private val endTint = FloatArray(3)

    // Front and back textures are the same two 48 px images used by the normal
    // stage. Promote B once, independently of the title and the main cover callback.
    fun updateArtwork(bitmap: Bitmap?, changed: Boolean, mix: StageBackdropMix.Sample?, key: String) {
        val old = bridge
        if (mix != null && (old != null || hasArtwork) && !mix.bitmap.isRecycled) {
            if (old?.bitmap !== mix.bitmap) setArtwork(mix.bitmap)
            bridge = mix
            return
        }
        bridge = null
        if (old != null) {
            if (key == old.from) {
                // Rewind or cancelled mix. Reverse the two texture roles at the visible weight.
                val prior = previousAmbientArtwork
                previousAmbientArtwork = ambientArtwork
                ambientArtwork = prior
                val pixels = previousPixels
                previousPixels = currentPixels
                currentPixels = pixels
                for (i in 0..2) {
                    val channel = startTint[i]
                    startTint[i] = endTint[i]
                    endTint[i] = channel
                }
                artworkBlend = 1f - artworkBlend
            }
            backdrop.settleFrom(artworkBlend)
            if (key == old.from || key == old.to) return
        }
        if (changed || old != null) setArtwork(bitmap)
    }

    private fun setArtwork(bitmap: Bitmap?) {
        // A loading gap is not a new cover. Preserve the current cloud and its transition.
        if ((bitmap == null || bitmap.isRecycled) && hasArtwork) return
        val sample = if (bitmap != null && !bitmap.isRecycled) {
            Bitmap.createBitmap(GRID, GRID, Bitmap.Config.ARGB_8888).also { output ->
                withSoftwareBitmap(bitmap) { readable ->
                    val scale = max(GRID.toFloat() / readable.width, GRID.toFloat() / readable.height)
                    val scaledWidth = readable.width * scale
                    val scaledHeight = readable.height * scale
                    Canvas(output).drawBitmap(
                        readable, null,
                        RectF((GRID-scaledWidth)/2f, (GRID-scaledHeight)/2f, (GRID+scaledWidth)/2f, (GRID+scaledHeight)/2f),
                        Paint(Paint.FILTER_BITMAP_FLAG)
                    )
                }
            }
        } else null
        val pixels = sample?.takeUnless { backgroundOnly }?.let {
            IntArray(GRID * GRID).also { data -> it.getPixels(data, 0, GRID, 0, 0, GRID, GRID) }
        }
        updateArtworkTint(sample)
        sample?.let(::uploadAmbientArtwork)
        sample?.recycle()
        if (!backgroundOnly) for (index in 0 until GRID * GRID) {
            val base = index * PARTICLE_FLOATS
            for (channel in 0..2) {
                cloud[base + 3 + channel] += (cloud[base + 6 + channel] - cloud[base + 3 + channel]) * artworkBlend
            }
            if (pixels != null) {
                val color = pixels[index]
                val alpha = ((color ushr 24) and 255) / 255f
                val red = ((color ushr 16) and 255) / 255f * alpha
                val green = ((color ushr 8) and 255) / 255f * alpha
                val blue = (color and 255) / 255f * alpha
                cloud[base + 6] = red
                cloud[base + 7] = green
                cloud[base + 8] = blue
            } else {
                val x = cloud[base]
                val y = cloud[base + 1]
                val weave = (sin(x * 1.8f + y * 2.1f) * 0.5f + 0.5f)
                cloud[base + 6] = 0.22f + weave * 0.18f
                cloud[base + 7] = 0.38f + weave * 0.18f
                cloud[base + 8] = 0.47f + weave * 0.17f
            }
        }
        artworkBlend = if (hasArtwork) 0f else 1f
        if (backgroundOnly) backdrop.settleFrom(artworkBlend) else artworkResponse.snap(artworkBlend)
        hasArtwork = sample != null
        if (!backgroundOnly) {
            cloudUpload.clear()
            cloudUpload.put(cloud).position(0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffers[1])
            GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, cloud.size * 4, cloudUpload)
        }
        artworkUploaded = true
    }

    private fun updateArtworkTint(sample: Bitmap?) {
        val color = stageArtworkTint(sample)
        if (backgroundOnly && sample != null) {
            // Resolve luminance/hue once per endpoint. A late player palette must not
            // recolour the retained cover or sweep through an unrelated intermediate hue.
            val target = artworkBackgroundColor(androidx.compose.ui.graphics.Color(color))
            tint.copyInto(startTint)
            endTint[0] = target.red
            endTint[1] = target.green
            endTint[2] = target.blue
        } else applyTint(color)
    }

    private fun applyTint(color: Int) {
        desiredTint[0] = Color.red(color) / 255f
        desiredTint[1] = Color.green(color) / 255f
        desiredTint[2] = Color.blue(color) / 255f
    }

    fun render(frame: StageFrame, width: Int, height: Int, delta: Float, snapLyrics: Boolean = false) {
        check(!backgroundOnly || !frame.renderMusicStage && frame.shelfCards.isEmpty())
        this.width = width
        viewportHeight = height
        textColorArgb = frame.textColorArgb
        if (!backgroundOnly || !hasArtwork) frame.artworkTint?.let(::applyTint)
        if (!tintInitialized) {
            desiredTint.copyInto(tint)
            for (channel in 0..2) tintResponses[channel].snap(tint[channel])
            tintInitialized = true
        }
        val animated = frame.playing && !frame.reducedMotion
        val motionDelta = stageMotionDelta(delta, frame.manualMotionDurationScale, frame.reducedMotion)
        if (!frame.reducedMotion) shelfBreathPhase = (shelfBreathPhase + motionDelta * (6.2831853f / 4.8f)) % 6.2831853f
        // The music field freezes on pause; a separate slow breathing envelope keeps
        // lyrics and artwork alive without inventing beats or running audio analysis.
        musicMotion.advance(frame, delta)
        playbackMotion.advance(frame, delta)
        motion = if (frame.reducedMotion) 0f else 1f
        songTransition.advance(delta, frame.songKey, frame.playing, frame.reducedMotion,
            frame.manualMotionDurationScale)
        if (frame.reducedMotion) {
            motion = 0f
        }
        // Reduced motion stops autonomous animation; an explicit user rotation remains available.
        userOrbitX = frame.orbitX.signedUnit()
        userOrbitY = frame.orbitY.signedUnit()
        val requestedScale = if (frame.stageScale.isFinite()) frame.stageScale.coerceIn(.65f, 1.65f) else 1f
        stageScale = requestedScale
        shelf = frame.shelfReveal?.coerceIn(0f, 1f)
            ?: shelfSpring.advance(frame.shelfOpen, motionDelta, frame.reducedMotion).coerceIn(0f, 1f)
        detail = frame.detailReveal?.coerceIn(0f, 1f)
            ?: detailResponse.advance(if (frame.detailOpen) 1f else 0f, motionDelta, frame.reducedMotion)
        if (frame.shelfCards.isNotEmpty()) {
            val desiredPosition = if (frame.shelfPosition.isFinite()) frame.shelfPosition.coerceIn(0f, frame.shelfCards.lastIndex.toFloat()) else 0f
            // Compose already owns the finger and Pager settling. A second GL follow filter
            // made the visible shelf lag behind its real hit region and selected card.
            shelfPosition = desiredPosition
        } else shelfPosition = Float.NaN
        val bottomInset = if (frame.bottomInsetFraction.isFinite()) frame.bottomInsetFraction.coerceIn(0f, 0.45f) else 0f
        shelfHeight = if (frame.shelfHeightFraction.isFinite()) frame.shelfHeightFraction.coerceIn(0.035f, 0.30f) else 0.14f
        shelfCenter = (if (frame.shelfCenterFraction.isFinite()) frame.shelfCenterFraction else 0.72f)
            .coerceIn(0.20f + shelfHeight * 0.5f, 1f - bottomInset - shelfHeight * 0.5f)
        val safeBottom = 1f - bottomInset - 0.018f
        val shelfTopInset = frame.shelfTopInsetFraction.takeIf { it.isFinite() }?.coerceIn(0f, .3f) ?: 0f
        val shelfTop = shelfCenter - shelfHeight * 0.5f - shelfTopInset - 0.020f
        lyricBottom = safeBottom + (min(safeBottom, shelfTop) - safeBottom) * shelf
        artworkBlend = if (backgroundOnly) {
            backdrop.advance(motionDelta, delta, frame.reducedMotion, bridge?.progress)
        } else artworkResponse.advance(1f, motionDelta, frame.reducedMotion)
        if (backgroundOnly && hasArtwork) {
            for (i in 0..2) tint[i] = startTint[i] + (endTint[i] - startTint[i]) * artworkBlend
        } else {
            for (channel in 0..2) tint[channel] = tintResponses[channel]
                .advance(desiredTint[channel], motionDelta, frame.reducedMotion)
        }
        if (animated) time += motionDelta
        val aspect = width.toFloat() / height
        viewportAspect = aspect
        shelfAspect = frame.shelfWidthFraction.takeIf { it.isFinite() && it > 0f }?.let {
            aspect * it.coerceIn(.1f, 1f) / shelfHeight
        } ?: StageShelfLayout.CARD_ASPECT
        halfHeight = max(2.8f, 1.52f / aspect)
        val stageTop = frame.stageTopFraction.takeIf { it.isFinite() }?.coerceIn(0.02f, 0.25f) ?: 0.06f
        val availableHeight = (lyricBottom - stageTop).coerceAtLeast(0.18f)
        val sideInset = frame.stageHorizontalInsetFraction.takeIf { it.isFinite() }?.coerceIn(0f, .20f) ?: 0f
        stageWidthFraction = 1f - sideInset * 2f
        val squareHeightFraction = min(aspect * stageWidthFraction, availableHeight * 0.94f)
        // The larger playback card can make height the limiting dimension. Lyrics must
        // follow that automatic fit just as they follow the user's shared pinch scale.
        stageWidthFraction = squareHeightFraction / aspect
        val stageCenterFraction = stageTop + squareHeightFraction * 0.5f
        stageCenterY = halfHeight * (1f - 2f * stageCenterFraction)
        coverScale = squareHeightFraction * 2f * halfHeight * (cameraZ + 0.30f) / cameraZ / 2.54f
        val fieldOfView = (atan(halfHeight / 6.8f) * 360f / Math.PI).toFloat()
        Matrix.perspectiveM(projection, 0, fieldOfView, aspect, 0.35f, 35f)
        // A fixed, front-facing camera keeps the square artwork boundary stable in every
        // playback state. The lower shelf moves independently within this same projection.
        Matrix.setLookAtM(view, 0, 0f, 0f, cameraZ, 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)
        // Warm the focused card first, then its neighbors even while the rail is closed.
        // A cold opening no longer creates and uploads seven 768x384 textures in one frame.
        // A visible focused card belongs to this output, even when the main artwork was
        // uploaded in the same frame. Otherwise a new scene presents an empty rail first.
        val front = frame.shelfCards.getOrNull(
            (if (shelfPosition.isFinite()) shelfPosition else 0f).roundToInt().coerceAtLeast(0))
        val visibleFrontMissing = shelf > 0.008f && front != null &&
            !preparedCards.containsKey(cardTextureKey(front, StagePlaybackGlass.darkInk(frame.playbackGlassParameters), frame.textColorArgb))
        if (!artworkUploaded || visibleFrontMissing) prepareShelfTexture(frame)
        artworkUploaded = false
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDepthMask(true)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        drawBackground(aspect)
        if (frame.renderMusicStage && (hasArtwork || !frame.artworkPending)) {
            drawCover()
        }
        if (frame.renderMusicStage && shelf < .99f && !frame.reducedMotion) {
            Matrix.setIdentityM(model, 0)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
            drawParticles(buffers[2], 56, true, .28f * (1f - shelf) * (1f - detail), width * .0038f, 1f)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        }
        updateLyrics(if (frame.renderMusicStage) frame.lyrics else emptyList())
        if (snapLyrics) {
            // Lyrics may have advanced while the retained surface was asleep. Prepare
            // the current window directly instead of replaying missed scrolling on return.
            lyricRows.values.forEach { row ->
                row.offset = row.desiredOffset
                row.opacity = row.desiredOpacity
                row.y = Float.NaN
                row.offsetResponse.snap(row.desiredOffset)
                row.opacityResponse.snap(row.desiredOpacity)
                row.phraseLightResponse.snap(if (frame.playing && !frame.reducedMotion) row.desiredPhraseLight else 0f)
                row.yResponse = null
            }
        }
        if (frame.renderMusicStage) drawLyrics(motionDelta, frame.reducedMotion, delta, frame.playing)
        if (shelf > 0.008f && frame.shelfCards.isNotEmpty()) {
            captureShelfBackdrop(width, height, frame)
            drawShelf(frame)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private var backgroundTintKey = 0
    private var backgroundColor = androidx.compose.ui.graphics.Color(0xFF33573E)

    private fun drawBackground(aspect: Float) {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        background.use()
        val resolved = backgroundOnly && hasArtwork
        if (!resolved) {
            val key = Color.rgb((tint[0] * 255).toInt(), (tint[1] * 255).toInt(), (tint[2] * 255).toInt())
            if (key != backgroundTintKey) {
                backgroundTintKey = key
                backgroundColor = artworkBackgroundColor(androidx.compose.ui.graphics.Color(key))
            }
        }
        val turn = (Math.PI * 2.0).toFloat()
        val state = StageBackgroundDrawState(
            width, viewportHeight, ambientArtwork, previousAmbientArtwork.takeIf { it != 0 } ?: ambientArtwork,
            if (resolved) tint[0] else backgroundColor.red,
            if (resolved) tint[1] else backgroundColor.green,
            if (resolved) tint[2] else backgroundColor.blue,
            if (previousAmbientArtwork == 0) 1f else artworkBlend,
            if (ambientArtwork != 0) 1f else 0f, aspect, musicMotion.intensity * motion,
            time * .13f % turn, time * .091f % turn, time * .0819f % turn,
            shelf, detail, shelfCenter + shelfHeight * 0.5f + 0.016f,
        )
        background.vector("uTint", state.red, state.green, state.blue)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, state.artwork)
        GLES20.glUniform1i(background.uniform("uArtwork"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, state.previousArtwork)
        GLES20.glUniform1i(background.uniform("uPreviousArtwork"), 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        background.scalar("uArtworkBlend", state.artworkBlend)
        background.scalar("uHasArtwork", state.hasArtwork)
        background.scalar("uAspect", state.aspect)
        background.scalar("uEnergy", state.energy)
        // Fragment mediump precision stays useful on long listening sessions when each
        // trigonometric phase is wrapped independently, without a visible loop reset.
        background.vector("uFlowPhase", state.flowX, state.flowY, state.flowZ)
        background.scalar("uShelf", state.shelf)
        background.scalar("uDetail", state.detail)
        background.scalar("uShelfFloor", state.shelfFloor)
        bindQuad(background)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        unbindQuad(background)
        GLES20.glEnable(GLES20.GL_BLEND)
        backgroundDrawState = state
    }

    private fun drawCover() {
        setStageModel()
        // The foreground lyric and background square share one screen centre and both fit
        // above the lower shelf, including when the global navigation expands underneath it.
        Matrix.translateM(model, 0, 0f, stageCenterY * 0.30f / cameraZ, -0.30f)
        // Subtle diaphragm pulse tied tightly to low-frequency kick/bass; lyrics and shelf never bounce.
        val beatPulse = 1f + motion * (playbackMotion.kick * 0.022f + musicMotion.body * 0.012f)
        val scale = coverScale * beatPulse
        Matrix.scaleM(model, 0, scale, scale, scale)
        val opacity = (0.78f - shelf * 0.07f) * (1f - detail * 0.68f) * (1f - abs(userOrbitX) * 0.22f)
        val pointSize = width * (0.88f / GRID) * 6.8f * coverScale * stageScale * playbackMotion.scale
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
        // Upload shared particle uniforms once and reuse for both halo and core passes.
        val percussionLight = playbackMotion.kick * .018f + playbackMotion.snare * .016f
        val haloOpacity = (0.022f + musicMotion.intensity * motion * 0.024f + percussionLight) * (1f - detail * 0.7f)
        drawCoverParticles(buffers[1], GRID * GRID, haloOpacity, pointSize * 1.62f, opacity, pointSize * 0.62f)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
    }

    private fun drawCoverParticles(
        buffer: Int,
        count: Int,
        haloOpacity: Float,
        haloPointSize: Float,
        coreOpacity: Float,
        corePointSize: Float,
    ) {
        bindParticleProgram(buffer, stars = false, ambient = false)
        // Pass 1: soft luminous halo sampled at stride 2 (every 2nd particle) to cut overdraw by 50%.
        particles.scalar("uPointSize", haloPointSize)
        particles.scalar("uOpacity", haloOpacity * 1.35f)
        particles.scalar("uHalo", 1f)
        val stride2 = PARTICLE_FLOATS * 4 * 2
        bindAttribute(particles, "aPosition", 3, stride2, 0)
        bindAttribute(particles, "aOldColor", 3, stride2, 12)
        bindAttribute(particles, "aNewColor", 3, stride2, 24)
        bindAttribute(particles, "aSeed", 1, stride2, 36)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, (count + 1) / 2)

        // Pass 2: crisp full-resolution cover cloud.
        particles.scalar("uPointSize", corePointSize)
        particles.scalar("uOpacity", coreOpacity)
        particles.scalar("uHalo", 0f)
        val stride1 = PARTICLE_FLOATS * 4
        bindAttribute(particles, "aPosition", 3, stride1, 0)
        bindAttribute(particles, "aOldColor", 3, stride1, 12)
        bindAttribute(particles, "aNewColor", 3, stride1, 24)
        bindAttribute(particles, "aSeed", 1, stride1, 36)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, count)
        disableAttribute(particles, "aPosition")
        disableAttribute(particles, "aOldColor")
        disableAttribute(particles, "aNewColor")
        disableAttribute(particles, "aSeed")
    }

    private fun bindParticleProgram(buffer: Int, stars: Boolean, ambient: Boolean) {
        particles.use()
        updateMvp()
        particles.matrix("uMvp", mvp)
        particles.scalar("uTime", time)
        GLES20.glUniform4f(particles.uniform("uMusic"), musicMotion.body, musicMotion.flow,
            musicMotion.brightness, musicMotion.intensity)
        particles.scalar("uFlowTime", musicMotion.flowTime)
        particles.scalar("uMotion", motion)
        particles.scalar("uArtworkBlend", artworkBlend)
        particles.scalar("uStars", if (stars) 1f else 0f)
        particles.scalar("uSongProgress", max(songTransition.progress, playbackMotion.resumeProgress))
        particles.vector("uDrums", playbackMotion.kick, playbackMotion.snare, playbackMotion.hat)
        particles.scalar("uSnareY", playbackMotion.snareY)
        particles.scalar("uRippleAge", playbackMotion.rippleAge)
        particles.scalar("uRippleX", playbackMotion.rippleX)
        particles.scalar("uRippleY", playbackMotion.rippleY)
        particles.scalar("uPreviousRippleAge", playbackMotion.previousRippleAge)
        particles.scalar("uPreviousRippleStrength", if (ambient) playbackMotion.previousRippleStrength * .22f else playbackMotion.previousRippleStrength)
        particles.scalar("uPreviousRippleX", playbackMotion.previousRippleX)
        particles.scalar("uPreviousRippleY", playbackMotion.previousRippleY)
        particles.scalar("uRippleStrength", if (ambient) playbackMotion.rippleStrength * .22f else playbackMotion.rippleStrength)
        particles.scalar("uAmbient", if (ambient) 1f else 0f)
        particles.scalar("uLyricLocalY", -stageCenterY * (LYRIC_DEPTH + 0.30f) / cameraZ / coverScale)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffer)
    }

    private fun drawParticles(buffer: Int, count: Int, stars: Boolean, opacity: Float, pointSize: Float, halo: Float, ambient: Boolean = false) {
        bindParticleProgram(buffer, stars, ambient)
        particles.scalar("uPointSize", pointSize)
        particles.scalar("uOpacity", opacity)
        particles.scalar("uHalo", halo)
        bindAttribute(particles, "aPosition", 3, PARTICLE_FLOATS * 4, 0)
        bindAttribute(particles, "aOldColor", 3, PARTICLE_FLOATS * 4, 12)
        bindAttribute(particles, "aNewColor", 3, PARTICLE_FLOATS * 4, 24)
        bindAttribute(particles, "aSeed", 1, PARTICLE_FLOATS * 4, 36)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, count)
        disableAttribute(particles, "aPosition")
        disableAttribute(particles, "aOldColor")
        disableAttribute(particles, "aNewColor")
        disableAttribute(particles, "aSeed")
    }

    private fun updateLyrics(lyrics: List<StageLyric>) {
        var signature = 1
        for (line in lyrics) {
            lyricRows[line.key]?.let { row ->
                row.progress = line.progress.unit()
                row.timedProgress = line.timedProgress
                row.desiredPhraseLight = line.phraseLight.unit()
            }
            signature = 31 * signature + line.key.hashCode()
            signature = 31 * signature + line.text.hashCode()
            signature = 31 * signature + (line.translation?.hashCode() ?: 0)
            signature = 31 * signature + line.offset
        }
        if (lyricsInitialized && signature == lyricSignature) return
        // A seek into a completely different window should replace rows, not accumulate old textures.
        if (lyricRows.isNotEmpty() && lyrics.none { lyricRows.containsKey(it.key) }) lyricRows.clear()
        val firstWindow = !lyricsInitialized || lyricRows.isEmpty()
        lyricsInitialized = true
        lyricSignature = signature
        for (row in lyricRows.values) {
            row.desiredOpacity = 0f
            row.desiredPhraseLight = 0f
            row.desiredOffset = if (row.offset < 0f) -2f else 2f
        }
        for (line in lyrics) {
            if (line.offset !in -1..5 || line.text.isBlank()) continue
            val offset = line.offset.toFloat()
            val opacity = when (line.offset) { 0 -> 1f; -1, 1 -> 0.46f; 2 -> 0.36f; 3 -> 0.30f; 4 -> 0.25f; else -> 0.20f }
            val existing = lyricRows[line.key]
            if (existing == null) {
                lyricRows[line.key] = LyricRow(
                    line.key, line.text, line.translation, if (firstWindow) offset else offset + 0.65f,
                    offset, 0f, opacity, progress = line.progress.unit(),
                    timedProgress = line.timedProgress, desiredPhraseLight = line.phraseLight.unit(),
                )
            } else {
                existing.text = line.text
                existing.translation = line.translation
                existing.desiredOffset = offset
                existing.desiredOpacity = opacity
                existing.progress = line.progress.unit()
                existing.timedProgress = line.timedProgress
                existing.desiredPhraseLight = line.phraseLight.unit()
            }
        }
        while (lyricRows.size > 12) {
            val oldestFading = lyricRows.values.firstOrNull { it.desiredOpacity == 0f } ?: break
            lyricRows.remove(oldestFading.key)
        }
    }

    private fun drawLyrics(delta: Float, reducedMotion: Boolean, audioDelta: Float, playing: Boolean) {
        if (lyricRows.isEmpty()) return
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        val iterator = lyricRows.entries.iterator()
        while (iterator.hasNext()) {
            val row = iterator.next().value
            row.offset = row.offsetResponse.advance(row.desiredOffset, delta, reducedMotion)
            row.opacity = row.opacityResponse.advance(row.desiredOpacity, delta, reducedMotion)
            if (row.desiredOpacity == 0f && row.opacity < 0.005f) {
                iterator.remove()
                continue
            }
            val texture = textures.lyric(row.text, row.translation, textColorArgb)
            val depth = abs(row.offset)
            val phraseLight = row.phraseLightResponse.advance(
                if (playing && !reducedMotion) row.desiredPhraseLight else 0f,
                audioDelta, reducedMotion).unit() * (1f - depth).coerceIn(0f, 1f)
            val planeWidth = lyricWidth(depth, texture)
            val planeHeight = planeWidth * texture.height.toFloat() / texture.width
            val translationHeight = planeWidth * (texture.height - texture.primaryHeight).toFloat() / texture.width
            val translationOpacity = (1f - depth * 1.6f).coerceIn(0f, 1f)
            val targetY = lyricY(row.desiredOffset.roundToInt())
            val yResponse = row.yResponse ?: StageScalarResponse(targetY).also { row.yResponse = it }
            row.y = yResponse.advance(targetY, delta, reducedMotion)
            // Upcoming rows occupy the space released by the shelf, with the same spring
            // and lower clipping boundary. The cover and active line keep their anchors.
            val extension = if (row.desiredOffset > 1f) 1f - shelf else 1f
            val opacity = row.opacity * extension * (1f - shelf * 0.12f) * (1f - detail * 0.77f)
            if (opacity < 0.003f) continue
            setStageModel()
            // Anchor the original lyric, not the combined text+translation rectangle. Fading
            // a translation therefore never moves or resizes the primary glyphs.
            // All rows face forward and share the same centre. Only deliberate scene
            // rotation changes their angle; extending the lyrics must not twist each row.
            Matrix.translateM(model, 0, 0f, row.y - translationHeight * 0.5f, LYRIC_DEPTH - depth * 0.20f)
            Matrix.scaleM(model, 0, planeWidth, planeHeight, 1f)
            // Reading stays anchored to lyric timing, without percussion-driven
            // width/position or rapid high-frequency changes to the glyph core.
            val emphasis = phraseLight
            val phraseProgress = if (row.timedProgress) row.progress else .5f
            if (depth < 0.8f) {
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
                drawTexture(texture, opacity * (0.26f + phraseLight * .18f + playbackMotion.entrance * .25f + playbackMotion.breathing * .07f), true,
                    stageLyricGlowChannel(tint[0], textColorArgb, 16), stageLyricGlowChannel(tint[1], textColorArgb, 8), stageLyricGlowChannel(tint[2], textColorArgb, 0),
                    lyric = true, translationOpacity = translationOpacity, progress = phraseProgress, emphasis = emphasis,
                    customText = textColorArgb != null)
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            }
            // Keep glyphs readable over both dark ink and the brighter diffuse margins.
            val colorWeight = stageLyricArtworkColorWeight(depth, textColorArgb)
            drawTexture(texture, opacity, false,
                1f - colorWeight + tint[0] * colorWeight,
                1f - colorWeight + tint[1] * colorWeight,
                1f - colorWeight + tint[2] * colorWeight, lyric = true,
                translationOpacity = translationOpacity, progress = phraseProgress, emphasis = emphasis,
                customText = textColorArgb != null)
        }
    }

    private fun lyricWidth(depth: Float, texture: StageTexture): Float =
        2.60f * stageWidthFraction * (1f - min(depth, 2.4f) * 0.025f) * min(1f, texture.width * 0.40f / texture.height)

    /** Uses both neighbors' actual primary/translation heights, so long rows cannot collide. */
    private fun lyricHalfHeight(offset: Int, below: Boolean): Float {
        val row = lyricRows.values.firstOrNull { it.desiredOpacity > 0f && it.desiredOffset.roundToInt() == offset }
            ?: lyricRows.values.firstOrNull { it.desiredOpacity > 0f && it.desiredOffset == 0f }
            ?: return 0.22f
        val texture = textures.lyric(row.text, row.translation, textColorArgb)
        val translation = if (below && offset == 0) texture.height - texture.primaryHeight else 0
        return lyricWidth(abs(offset.toFloat()), texture) * (texture.primaryHeight * 0.5f + translation) / texture.width
    }

    private fun lyricY(offset: Int): Float {
        var y = -stageCenterY * LYRIC_DEPTH / cameraZ
        val direction = if (offset < 0) -1 else 1
        for (step in 1..abs(offset)) {
            val from = (step - 1) * direction
            val to = step * direction
            val spacing = if (direction > 0) lyricHalfHeight(from, true) + lyricHalfHeight(to, false)
                else lyricHalfHeight(from, false) + lyricHalfHeight(to, true)
            y -= direction * (spacing + 0.11f * stageWidthFraction)
        }
        return y
    }

    private fun setStageModel() {
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, 0f, stageCenterY, 0f)
        // A deliberate drag rotates the lyrics and point cloud as one spatial scene.
        Matrix.rotateM(model, 0, userOrbitX * 80f, 0f, 1f, 0f)
        Matrix.rotateM(model, 0, userOrbitY * 80f, 1f, 0f, 0f)
        val scale = stageScale * playbackMotion.scale
        Matrix.scaleM(model, 0, scale, scale, scale)
    }

    private fun drawShelf(frame: StageFrame) {
        val position = if (shelfPosition.isFinite()) shelfPosition.coerceIn(0f, frame.shelfCards.lastIndex.toFloat()) else 0f
        val center = position.roundToInt()
        val first = max(0, center - 1)
        val last = min(frame.shelfCards.lastIndex, center + 1)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(true)
        // Curved glass faces write depth; far cards precede the focused card.
        for (distance in 1 downTo 0) {
            val left = center - distance
            val right = center + distance
            if (left in first..last) drawCard(frame.shelfCards[left], left - position, frame)
            if (distance > 0 && right in first..last) drawCard(frame.shelfCards[right], right - position, frame)
        }
        GLES20.glDepthMask(false)
    }

    private fun cardTextureKey(card: StageCard, darkInk: Boolean, textColorArgb: Int?): StageCardTextureKey {
        val artwork = card.artwork?.takeUnless { it.isRecycled }
        return StageCardTextureKey(card.key, card.title, card.subtitle, artwork, artwork?.generationId ?: 0,
            (386f * shelfAspect).roundToInt().coerceIn(512, 4096), darkInk, textColorArgb, card.sourceMark)
    }

    /** Rasterize/upload at most one missing visible card per frame, without a worker owning bitmaps. */
    private fun prepareShelfTexture(frame: StageFrame) {
        if (frame.shelfCards.isEmpty()) return
        val center = (if (shelfPosition.isFinite()) shelfPosition else 0f).roundToInt()
            .coerceIn(frame.shelfCards.indices)
        for (distance in 0..3) {
            for (side in 0..1) {
                if (distance == 0 && side == 1) continue
                val index = center + if (side == 0) -distance else distance
                if (index !in frame.shelfCards.indices) continue
                val card = frame.shelfCards[index]
                val key = cardTextureKey(card, StagePlaybackGlass.darkInk(frame.playbackGlassParameters), frame.textColorArgb)
                if (preparedCards.containsKey(key)) continue
                preparedCards[key] = textures.card(card, key.width, key.darkInk, key.textColorArgb)
                if (preparedCards.size > 12) preparedCards.remove(preparedCards.keys.first())
                return
            }
        }
    }

    private fun drawCard(card: StageCard, distance: Float, frame: StageFrame) {
        val depth = abs(distance)
        val focus = exp(-distance * distance * 2.1f)
        val texture = preparedCards[cardTextureKey(card, StagePlaybackGlass.darkInk(frame.playbackGlassParameters), frame.textColorArgb)] ?: return
        val placement = StageShelfLayout.card(distance, halfHeight, viewportAspect, shelfCenter, shelfHeight, detail,
            leftInsetFraction = frame.stageHorizontalInsetFraction.takeIf { it > 0f }, cardAspect = shelfAspect)
        val edgeFade = 1f - ((depth - 1f) * 2f).coerceIn(0f, 1f)
        val opacity = shelf * (1f - detail * 0.94f) * (1f - min(depth, 3.5f) * 0.11f) * edgeFade
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, placement.x, placement.y - (1f - shelf) * placement.height * 0.85f, placement.z)
        Matrix.rotateM(model, 0, placement.yaw, 0f, 1f, 0f)
        Matrix.scaleM(model, 0, placement.width, placement.height, 1f)
        Matrix.translateM(model, 0, 0f, 0f, StageShelfLayout.FACE_OFFSET)
        val p = frame.playbackGlassParameters
        val material = if (p == null) glass else playbackGlass
        material.use()
        updateMvp()
        material.matrix("uMvp", mvp)
        val color = frame.playerGlassTint
        material.vector("uCapture", backdropWidth.toFloat(), backdropHeight.toFloat(), backdropY.toFloat())
        material.scalar("uOpacity", opacity)
        material.scalar("uCardAspect", shelfAspect)
        val light = frame.playbackLightTint
        material.vector("uPlaybackLight", Color.red(light) / 255f, Color.green(light) / 255f, Color.blue(light) / 255f)
        val density = frame.displayDensity.takeIf { it.isFinite() && it > 0f } ?: 1f
        if (p == null) {
            material.vector("uTint", Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f)
            material.scalar("uMaterialMode", frame.glassMaterialMode.shaderValue)
            material.scalar("uBlurPx", LiquidGlassMaterialOptics.FloatingBlurDp * density)
            material.scalar("uRefractionPx", LiquidGlassMaterialOptics.RefractionDp * density)
        } else StagePlaybackGlass.bind(p, density, material::uniform)
        val playingAccent = if (card.key == frame.playingPlaylistKey) {
            if (frame.reducedMotion) .45f else .5f + sin(shelfBreathPhase) * .5f
        } else 0f
        material.scalar("uPlayingAccent", playingAccent)
        // The quad is one model-space unit high. Fragment reciprocal clip-W follows
        // the yawed face, keeping the vertical 16dp bloom in real screen units.
        material.scalar("uProjectedHeightDp", abs(mvp[5]) * viewportHeight * .5f / density)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backdropId)
        GLES20.glUniform1i(material.uniform("uBackdrop"), 0)
        bindQuad(material)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        unbindQuad(material)
        // Keep artwork and glyphs just in front of their curved glass face.
        Matrix.translateM(model, 0, 0f, 0f, .008f)
        val brightness = 0.68f + focus * 0.32f
        drawTexture(texture, opacity, false, brightness, brightness, brightness)
    }

    private fun drawTexture(texture: StageTexture, opacity: Float, glow: Boolean, red: Float, green: Float, blue: Float,
                            lyric: Boolean = false, translationOpacity: Float = 1f, progress: Float = 0f, emphasis: Float = 0f,
                            customText: Boolean = false) {
        planes.use()
        updateMvp()
        planes.matrix("uMvp", mvp)
        planes.scalar("uOpacity", opacity)
        planes.scalar("uGlow", if (glow) 1f else 0f)
        planes.scalar("uLyricFade", if (lyric) 1f else 0f)
        planes.scalar("uLyricBottom", lyricBottom)
        planes.scalar("uTranslationStart", if (texture.primaryHeight < texture.height) (texture.primaryHeight - 12f) / texture.height else 1f)
        planes.scalar("uTranslationOpacity", translationOpacity)
        planes.scalar("uLineProgress", progress)
        planes.scalar("uEmphasis", emphasis)
        planes.scalar("uCustomText", if (customText) 1f else 0f)
        planes.vector("uTint", red, green, blue)
        GLES20.glUniform2f(planes.uniform("uTexel"), 1f / texture.width, 1f / texture.height)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture.id)
        GLES20.glUniform1i(planes.uniform("uTexture"), 0)
        bindQuad(planes)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        unbindQuad(planes)
    }

    private fun createCloud() {
        val random = Random(0x5016)
        for (row in 0 until GRID) for (column in 0 until GRID) {
            val index = (row * GRID + column) * PARTICLE_FLOATS
            // Stratified samples keep the artwork coherent without forming solid white lattice rows.
            val jitterX = if (column == 0 || column == GRID - 1) 0f else (random.nextFloat() - 0.5f) * 0.80f
            val jitterY = if (row == 0 || row == GRID - 1) 0f else (random.nextFloat() - 0.5f) * 0.80f
            val x = (column / (GRID - 1f) - 0.5f) * 2.54f + jitterX * 2.54f / GRID
            val y = (0.5f - row / (GRID - 1f)) * 2.54f + jitterY * 2.54f / GRID
            cloud[index] = x
            cloud[index + 1] = y
            cloud[index + 2] = 0f
            val weave = sin(x * 1.8f + y * 2.1f) * 0.5f + 0.5f
            cloud[index + 3] = 0.22f + weave * 0.18f
            cloud[index + 4] = 0.38f + weave * 0.18f
            cloud[index + 5] = 0.47f + weave * 0.17f
            cloud[index + 6] = cloud[index + 3]
            cloud[index + 7] = cloud[index + 4]
            cloud[index + 8] = cloud[index + 5]
            cloud[index + 9] = random.nextFloat()
        }
        upload(buffers[1], cloud, GLES20.GL_DYNAMIC_DRAW)
    }

    /** Copy only the rail's screen band on the GPU, once for every visible shelf frame. */
    private fun captureShelfBackdrop(width: Int, height: Int, frame: StageFrame) {
        val density = frame.displayDensity.takeIf { it.isFinite() && it > 0f } ?: 1f
        val inset = frame.playbackGlassParameters?.let { demoGlassSamplingInsetDp(it) * density } ?: 0f
        val y = min(height * (1f - shelfCenter - shelfHeight * 1.8f),
            height * (1f - shelfCenter - shelfHeight * .5f) - inset).toInt().coerceIn(0, height - 1)
        val top = max(height * (1f - shelfCenter + shelfHeight),
            height * (1f - shelfCenter + shelfHeight * .5f) + inset).toInt().coerceIn(y + 1, height)
        val bandHeight = top - y
        if (backdropId == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            backdropId = ids[0]
            check(backdropId != 0) { "Unable to allocate shelf backdrop" }
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, backdropId)
        if (backdropWidth != width || backdropHeight != bandHeight) {
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, bandHeight, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            backdropWidth = width
            backdropHeight = bandHeight
        }
        backdropY = y
        GLES20.glCopyTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, 0, y, width, bandHeight)
    }

    private fun bindQuad(program: StageProgram) {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffers[0])
        bindAttribute(program, "aPosition", 3, 20, 0)
        bindAttribute(program, "aUv", 2, 20, 12)
    }

    private fun unbindQuad(program: StageProgram) {
        disableAttribute(program, "aPosition")
        disableAttribute(program, "aUv")
    }

    private fun bindAttribute(program: StageProgram, name: String, count: Int, stride: Int, offset: Int) {
        val location = program.attribute(name)
        if (location >= 0) {
            GLES20.glEnableVertexAttribArray(location)
            GLES20.glVertexAttribPointer(location, count, GLES20.GL_FLOAT, false, stride, offset)
        }
    }

    private fun disableAttribute(program: StageProgram, name: String) {
        val location = program.attribute(name)
        if (location >= 0) GLES20.glDisableVertexAttribArray(location)
    }

    private fun updateMvp() = Matrix.multiplyMM(mvp, 0, viewProjection, 0, model, 0)

    private fun upload(buffer: Int, data: FloatArray, usage: Int = GLES20.GL_STATIC_DRAW) {
        val storage = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        storage.put(data).position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffer)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.size * 4, storage, usage)
    }

    fun release() {
        if (ambientArtwork != 0) GLES20.glDeleteTextures(1, intArrayOf(ambientArtwork), 0)
        if (previousAmbientArtwork != 0) GLES20.glDeleteTextures(1, intArrayOf(previousAmbientArtwork), 0)
        ambientArtwork = 0
        previousAmbientArtwork = 0
        if (backdropId != 0) GLES20.glDeleteTextures(1, intArrayOf(backdropId), 0)
        backdropId = 0
        if (texturesResource.isInitialized()) texturesResource.value.release()
        background.release()
        for (resource in listOf(particlesResource, planesResource, glassResource, playbackGlassResource)) {
            if (resource.isInitialized()) resource.value.release()
        }
        GLES20.glDeleteBuffers(buffers.size, buffers, 0)
        lyricRows.clear()
        preparedCards.clear()
    }

    private fun Float.unit(): Float = if (isFinite()) coerceIn(0f, 1f) else 0f
    private fun Float.signedUnit(): Float = if (isFinite()) coerceIn(-1f, 1f) else 0f

    companion object {
        // 112x112 (12,544 pts) preserves crisp cover fidelity while cutting vertex/overdraw load by ~44%.
        private const val GRID = 112
        private const val PARTICLE_FLOATS = 10
        private const val LYRIC_DEPTH = 0.48f
    }
}
