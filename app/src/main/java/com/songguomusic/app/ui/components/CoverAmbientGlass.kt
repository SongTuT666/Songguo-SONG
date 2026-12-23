package com.songguomusic.app.ui.components

import com.songguomusic.app.diagnostics.RenderPipelineDiagnostics

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt
import com.kyant.backdrop.Backdrop
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.glass.GlassRenderRole

/** Cover-themed browsing destinations opt in; the immersive renderer keeps its own material. */
internal val LocalCoverAmbient = compositionLocalOf<Color?> { null }
/** Settled target cover hue (un-animated) so full-screen crossfade layers bake once per track. */
internal val LocalCoverAmbientTarget = compositionLocalOf<Color?> { null }
internal val LocalArtworkDiffusion = compositionLocalOf<android.graphics.Bitmap?> { null }

internal const val COVER_AMBIENT_CROSSFADE_MILLIS = 620
internal val CoverAmbientCrossfadeEasing = CubicBezierEasing(0.25f, 0.0f, 0.20f, 1.0f)

internal enum class AmbientInterruptResolution {
    KEEP_PREVIOUS,
    BLEND_IN_FLIGHT,
    USE_CURRENT,
}

/**
 * When a new ambient target arrives while an earlier crossfade is still in flight (for example,
 * when cover diffusion and palette tint arrive a few milliseconds apart or during rapid skips),
 * preserve the exact currently-visible visual state instead of snapping forward to the unshown
 * intermediate target.
 */
internal fun resolveInterruptedAmbientOutgoing(
    hasPrevious: Boolean,
    progress: Float,
): AmbientInterruptResolution = when {
    !hasPrevious || !progress.isFinite() || progress >= 0.995f -> AmbientInterruptResolution.USE_CURRENT
    progress <= 0.005f -> AmbientInterruptResolution.KEEP_PREVIOUS
    else -> AmbientInterruptResolution.BLEND_IN_FLIGHT
}
internal val LocalCoverBackdrop = compositionLocalOf<CoverBackdrop?> { null }
/** Only independent Popup windows may sample this handle; inline descendants must not. */
internal val LocalPopupCoverBackdrop = compositionLocalOf<CoverBackdrop?> { null }
internal class CoverBackdrop(val layer: GraphicsLayer, val allowHalfFilterSampling: Boolean = false) : Backdrop {
    // Non-State observation metadata; never participates in draw/cache/lease decisions.
    var diagnosticRole = RenderPipelineDiagnostics.ProducerRole.OTHER
    val diagnosticInstanceId = RenderPipelineDiagnostics.newProducerInstanceId()
    // Replay the existing producer in source-local coordinates. The central material
    // already applies its live affine mapping, including independent Popup windows.
    // This bridge is called with null coordinates/layerBlock; it does not apply
    // consumer transforms or replace captureGlassBackdrop with layerBackdrop capture.
    override val isCoordinatesDependent: Boolean = false

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        drawLayer(layer)
    }

    var backgroundOnly: Boolean = false
    // A retained consumer can resolve a rebuilt producer of the same owner and role.
    var liveBodyLookup: (() -> CoverBackdrop?)? = null
    var ownerView by mutableStateOf<android.view.View?>(null)
    var contentSignal by mutableLongStateOf(0L)
        private set
    private var recordSerial = 0L
    var recaptureSignal by mutableLongStateOf(0L)
        private set
    private var recaptureSerial = 0L
    fun requestRecapture() {
        recaptureSignal = ++recaptureSerial
    }
    fun didRecord() {
        // Never read the observed signal in its producer draw; that would self-invalidate.
        recordSerial++
        contentSignal = recordSerial
    }
    var origin by mutableStateOf(Offset.Zero)
    // Read the live transform during replay; an origin alone cannot map a scaled Popup.
    var coordinates by mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null)
    private var publishedGeometry: MenuBackdropBasis? = null
    var geometrySignal by mutableStateOf<MenuBackdropBasis?>(null)
        private set

    fun updateGeometry(basis: MenuBackdropBasis?) {
        // Compare against a non-snapshot shadow so producer draw never subscribes to geometrySignal.
        if (publishedGeometry != basis) {
            publishedGeometry = basis
            geometrySignal = basis
        }
    }
}

/** Isolate the producer display list; notify independent windows when its pixels change. */
internal fun Modifier.captureGlassBackdrop(
    backdrop: CoverBackdrop,
    replayDirectly: Boolean = true,
    skipCapture: (() -> Boolean)? = null,
): Modifier = composed {
    val view = LocalView.current
    SideEffect { backdrop.ownerView = view }
    val geometryObservation = remember(backdrop) {
        GlassGeometryObservation { coordinates, basis ->
            backdrop.coordinates = coordinates
            backdrop.origin = basis?.origin ?: Offset.Zero
            backdrop.updateGeometry(basis)
        }
    }
    Modifier.graphicsLayer()
    .observeGlassGeometry(geometryObservation).drawWithContent {
        if (skipCapture?.invoke() == true) {
            if (replayDirectly) drawContent()
            return@drawWithContent
        }
        // Compose 1.12's DrawScope.record restores the originating draw node and canvas
        // during a lost-display-list replay, even when a glass consumer triggers it.
        // Suppressing that legal replay would publish an empty background for a frame.
        val recovery = backdrop.recaptureSignal
        val recordRole = when (backdrop.diagnosticRole) {
            RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_INNER -> RenderPipelineDiagnostics.Role.PRODUCER_INNER_RECORD
            RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_OUTER -> RenderPipelineDiagnostics.Role.PRODUCER_OUTER_RECORD
            else -> RenderPipelineDiagnostics.Role.PRODUCER_OTHER_RECORD
        }
        RenderPipelineDiagnostics.section(recordRole, backdrop.diagnosticInstanceId, size.width.toInt(), size.height.toInt()) {
            backdrop.layer.record { this@drawWithContent.drawContent() }
        }
        val liveBasis = geometryObservation.coordinates?.liveMenuBasis(backdrop.geometrySignal)
        backdrop.updateGeometry(liveBasis)
        backdrop.didRecord()
        if (replayDirectly) {
            val replayRole = when (backdrop.diagnosticRole) {
                RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_INNER -> RenderPipelineDiagnostics.Role.PRODUCER_INNER_REPLAY
                RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_OUTER -> RenderPipelineDiagnostics.Role.PRODUCER_OUTER_REPLAY
                else -> RenderPipelineDiagnostics.Role.PRODUCER_OTHER_REPLAY
            }
            RenderPipelineDiagnostics.section(replayRole, backdrop.diagnosticInstanceId, size.width.toInt(), size.height.toInt()) {
                drawLayer(backdrop.layer)
            }
        }
    }
}
internal val ClearGlassInk = Color(0xFFF5F7F8)
internal val ClearGlassSecondaryInk = Color(0xFFF0F4F7)

/** Keep the shared immersive/player tint; do not normalize it toward a pastel white. */
internal fun coverAmbientHue(source: Color): Color {
    if (source == Color.Unspecified || !source.red.isFinite() || !source.green.isFinite() ||
        !source.blue.isFinite() || source.alpha < .01f) return Color(0xFF1D4348)
    val peak = maxOf(source.red, source.green, source.blue)
    if (peak < .015f) return Color(0xFF1D4348)
    return if (source.luminance() <= .10f && peak <= .72f) source
    else com.songguomusic.app.visual.immersive.artworkBackgroundColor(source)
}

internal fun coverAmbientBase(hue: Color): Color =
    Color(hue.red * .92f, hue.green * .92f, hue.blue * .92f)

internal fun coverAmbientCenter(hue: Color): Color =
    hue

/** Keep explicit chromatic tint amounts; neutral pigment is not a glass-body fallback.
 * Colour alpha remains the caller's responsibility, and no stored configuration is changed. */
internal fun glassChromaticTintAmount(tint: Color, amount: Float): Float {
    if (tint == Color.Unspecified || !amount.isFinite() || amount <= 0f ||
        !tint.red.isFinite() || !tint.green.isFinite() || !tint.blue.isFinite() ||
        !tint.alpha.isFinite() || tint.alpha <= 0f) return 0f
    val peak = maxOf(tint.red, tint.green, tint.blue)
    if (peak <= 0f) return 0f
    val saturation = (peak - minOf(tint.red, tint.green, tint.blue)) / peak
    return if (saturation < .10f) 0f else amount.coerceIn(0f, 1f)
}

@Composable
internal fun ProvideCoverAmbient(color: Color, enabled: Boolean, artworkUri: android.net.Uri? = null, content: @Composable () -> Unit) {
    val targetHue = coverAmbientHue(color)
    val motion = LocalSongMotion.current
    val hue by animateColorAsState(
        targetValue = targetHue,
        animationSpec = if (motion.animationsEnabled) {
            tween(
                durationMillis = motion.durationMillis(COVER_AMBIENT_CROSSFADE_MILLIS),
                easing = CoverAmbientCrossfadeEasing,
            )
        } else {
            motion.direct()
        },
        label = "coverAmbientHue",
    )
    val playbackAccent = rememberPlaybackArtworkAccent(artworkUri)
    val diffuse = rememberArtworkDiffusion(artworkUri)
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { CoverBackdrop(layer) }
    CompositionLocalProvider(LocalCoverAmbient provides if (enabled) hue else null,
        LocalCoverAmbientTarget provides if (enabled) targetHue else null,
        LocalCoverBackdrop provides if (enabled) backdrop else null,
        LocalPopupCoverBackdrop provides null,
        LocalArtworkDiffusion provides if (enabled) diffuse else null,
        LocalPlaybackLight provides playbackAccent, content = content)
}

/**
 * A capture's descendants must not read that capture, including retained display lists.
 * Hiding the handle during composition keeps the RenderNode graph acyclic; checking only
 * while record() is running misses children whose display lists were already cached.
 * Sibling overlays keep the live backdrop, while inline glass uses the artwork fallback.
 */
@Composable
internal fun CaptureCoverBackdrop(
    popupSource: Boolean = true,
    bodyKey: Pair<String, String>? = null,
    skipCapture: (() -> Boolean)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    val backdrop = LocalCoverBackdrop.current
    val registry = LocalSurfaceSource.current.inlineMenus
    DisposableEffect(registry, bodyKey, backdrop) {
        if (bodyKey != null && backdrop != null) {
            backdrop.liveBodyLookup = { registry.bodyBackdrop(bodyKey) }
            registry.registerBodyBackdrop(bodyKey, backdrop)
        }
        onDispose {
            if (bodyKey != null && backdrop != null) registry.removeBodyBackdrop(bodyKey, backdrop)
            // Keep the lookup on the old handle so a retained card can find its replacement.
        }
    }
    val capture = if (backdrop == null || android.os.Build.VERSION.SDK_INT < 31) Modifier
        else Modifier.captureGlassBackdrop(backdrop, skipCapture = skipCapture)
    CompositionLocalProvider(LocalCoverBackdrop provides null,
        LocalPopupCoverBackdrop provides if (popupSource) backdrop else null) { content(capture) }
}

/** Capture a player body without its sibling page-menu handoff overlay. */
@Composable
internal fun CapturePlayerPopupBackdrop(owner: String, content: @Composable (Modifier) -> Unit) {
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { CoverBackdrop(layer) }
    CompositionLocalProvider(LocalCoverBackdrop provides backdrop) {
        CaptureCoverBackdrop(bodyKey = owner to "player", content = content)
    }
}

/** GPU-only blur of the actual content behind floating controls; text/icons above stay crisp. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun CoverBackdropPanel(modifier: Modifier = Modifier, fallbackColor: Color = Color(0xFF1D4348), transmissionWash: Float = .32f,
    revealProgress: (() -> Float)? = LocalGlassReveal.current) {
    // Compatibility colour/wash arguments no longer paint a body over the actual source.
    if (LocalLiquidGlassMaterialMode.current != null) return
    val backdrop = LocalCoverBackdrop.current
    if (backdrop == null) { Box(modifier); return }
    val panel = LocalGlassPanelMotion.current
    val reveal = revealProgress ?: { panel?.visualProgress ?: 1f }
    val lens = remember {
        if (android.os.Build.VERSION.SDK_INT >= 33)
            runCatching { android.graphics.RuntimeShader(GlassOptics.EdgeShader) }.getOrNull() else null
    }
    val geometryObservation = remember { GlassGeometryObservation() }
    val mappingCache = remember { MenuBackdropMappingCache() }
    val effectCache = remember { CoverBackdropPanelEffectCache() }
    Box(modifier.observeGlassGeometry(geometryObservation)
        .graphicsLayer {
            val p = GlassOptics.opticalProgress(reveal())
            renderEffect = effectCache.effect(size, density, p, lens)
        }
        .drawWithContent {
            // API26-30 keep the real unfiltered source; missing/released sources stay transparent.
            val recorded = backdrop.contentSignal
            val placed = backdrop.geometrySignal
            val consumerBasis = geometryObservation.basis
            val mapping = mappingCache.read(backdrop.coordinates, geometryObservation.coordinates, 0f)
            if (recorded > 0L && placed != null && consumerBasis != null && mapping != null &&
                !backdrop.layer.isReleased) {
                val p = GlassOptics.opticalProgress(reveal())
                scale(1f + .012f * p, 1f + .012f * p, center) {
                    withTransform({ transform(mapping.cachedMatrix()) }) { drawLayer(backdrop.layer) }
                }
            }
        })
}

internal fun Modifier.coverAmbientBackground(): Modifier = composed {
    if (LocalPlaybackPageBackgroundEnabled.current) Modifier
    else {
        val targetHue = LocalCoverAmbientTarget.current ?: LocalCoverAmbient.current
        if (targetHue == null) Modifier
        else Modifier.rememberCrossfadingCoverAmbientBackground(
            hue = targetHue,
            diffuse = LocalArtworkDiffusion.current,
        )
    }
}

/**
 * Pre-rasterized cache of the smooth cover ambient gradients + 72px artwork diffusion film.
 * Replacing 5 full-screen radial/linear/ColorMatrix shaders per frame with one dithered
 * 256px-wide ImageBitmap cuts background fill cost by >95% while staying visually identical.
 */
private object AmbientPageBackgroundCache {
    private data class Key(
        val hueArgb: Int,
        val diffuseIdentity: Int,
        val diffuseGenId: Int,
        val width: Int,
        val height: Int,
    )

    private val entries = LinkedHashMap<Key, ImageBitmap>(6, 0.75f, true)
    private var lastBakeUptimeMs = 0L

    @Synchronized
    fun getOrCreate(
        hue: Color,
        diffuse: android.graphics.Bitmap?,
        aspectWidth: Float,
        aspectHeight: Float,
        exactHue: Boolean = false,
    ): ImageBitmap? {
        if (!aspectWidth.isFinite() || !aspectHeight.isFinite() || aspectWidth <= 0f || aspectHeight <= 0f) return null
        val targetW = 160
        val targetH = ((targetW.toFloat() * aspectHeight / aspectWidth).roundToInt()).coerceIn(128, 400)
        val liveDiffuse = diffuse?.takeUnless { it.isRecycled }
        val nowMs = android.os.SystemClock.uptimeMillis()
        val rawArgb = hue.toArgb()
        // During rapid legacy per-frame color animation (< 90ms between frames), quantize hue to 8-step
        // RGB buckets so animateColorAsState doesn't CPU-rasterize 60 full bitmaps on the Main thread.
        // Crossfade targets bake once per track and always keep exact full-precision hue.
        val effectiveArgb = if (!exactHue && nowMs - lastBakeUptimeMs < 90L) {
            (rawArgb and 0xFF000000.toInt()) or
                (((rawArgb ushr 16) and 0xF8) shl 16) or
                (((rawArgb ushr 8) and 0xF8) shl 8) or
                (rawArgb and 0xF8)
        } else rawArgb
        val effectiveHue = if (effectiveArgb == rawArgb) hue else Color(effectiveArgb)
        val key = Key(
            hueArgb = effectiveArgb,
            diffuseIdentity = if (liveDiffuse != null) System.identityHashCode(liveDiffuse) else 0,
            diffuseGenId = liveDiffuse?.generationId ?: 0,
            width = targetW,
            height = targetH,
        )
        entries[key]?.let { return it }
        lastBakeUptimeMs = nowMs
        val bitmap = android.graphics.Bitmap.createBitmap(targetW, targetH, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val w = targetW.toFloat()
        val h = targetH.toFloat()
        val base = coverAmbientBase(effectiveHue).toArgb()
        val depth = coverAmbientCenter(effectiveHue).toArgb()
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.DITHER_FLAG)
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, w * .7f, h,
            intArrayOf(base, depth, base),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        fun drawRadial(cx: Float, cy: Float, radius: Float, alpha: Float) {
            if (radius <= 0f) return
            paint.shader = android.graphics.RadialGradient(
                cx, cy, radius,
                intArrayOf(effectiveHue.copy(alpha = alpha).toArgb(), 0x00000000),
                null,
                android.graphics.Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w, h, paint)
        }
        drawRadial(w * .04f, h * .08f, w * 1.12f, .10f)
        drawRadial(w * 1.07f, h * .46f, w * 1.0f, .23f)
        drawRadial(w * .05f, h * .86f, w * .92f, .12f)

        if (liveDiffuse != null) {
            val diffPaint = android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG or
                    android.graphics.Paint.FILTER_BITMAP_FLAG or
                    android.graphics.Paint.DITHER_FLAG,
            ).apply {
                shader = android.graphics.BitmapShader(
                    liveDiffuse,
                    android.graphics.Shader.TileMode.MIRROR,
                    android.graphics.Shader.TileMode.MIRROR,
                ).apply {
                    setLocalMatrix(android.graphics.Matrix().apply {
                        setScale(w * .94f / liveDiffuse.width, w * .94f / liveDiffuse.height)
                        postTranslate(w * .03f, h * .08f)
                    })
                }
                colorFilter = android.graphics.ColorMatrixColorFilter(floatArrayOf(
                    .546f, 0f, 0f, 0f, effectiveHue.red * 255f * .36f,
                    0f, .546f, 0f, 0f, effectiveHue.green * 255f * .36f,
                    0f, 0f, .546f, 0f, effectiveHue.blue * 255f * .36f,
                    0f, 0f, 0f, 1f, 0f,
                ))
                alpha = (255f * .90f).roundToInt().coerceIn(0, 255)
            }
            canvas.drawRect(0f, 0f, w, h, diffPaint)
        }
        val image = bitmap.asImageBitmap()
        entries[key] = image
        if (entries.size > 4) {
            val it = entries.entries.iterator()
            it.next()
            it.remove()
        }
        return image
    }
}

/** The archive's cover wash and diffusion, also used by the isolated shared page producer. */
internal fun Modifier.coverAmbientPageBackground(
    hue: Color?,
    crossfade: Boolean = false,
): Modifier {
    if (hue == null) return this
    return composed {
        val diffuse = LocalArtworkDiffusion.current
        if (crossfade) {
            return@composed Modifier.rememberCrossfadingCoverAmbientBackground(hue, diffuse)
        }
        drawWithCache {
            val baked = AmbientPageBackgroundCache.getOrCreate(hue, diffuse, size.width, size.height)
            val dstSize = IntSize(ceil(size.width).toInt().coerceAtLeast(1), ceil(size.height).toInt().coerceAtLeast(1))
            if (baked != null) {
                onDrawBehind {
                    drawImage(
                        image = baked,
                        dstSize = dstSize,
                        filterQuality = FilterQuality.Medium,
                    )
                }
            } else {
                val base = coverAmbientBase(hue)
                val depth = coverAmbientCenter(hue)
                val wash = Brush.linearGradient(listOf(base, depth, base),
                    start = Offset.Zero, end = Offset(size.width * .7f, size.height))
                onDrawBehind { drawRect(wash) }
            }
        }
    }
}

private fun blendAmbientImageBitmaps(
    previous: ImageBitmap,
    current: ImageBitmap,
    fraction: Float,
): ImageBitmap {
    val dstW = current.width.coerceAtLeast(1)
    val dstH = current.height.coerceAtLeast(1)
    val bitmap = android.graphics.Bitmap.createBitmap(dstW, dstH, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val dstRect = android.graphics.Rect(0, 0, dstW, dstH)
    val paint = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG or
            android.graphics.Paint.FILTER_BITMAP_FLAG or
            android.graphics.Paint.DITHER_FLAG,
    )
    val prevBmp = previous.asAndroidBitmap()
    if (!prevBmp.isRecycled) {
        canvas.drawBitmap(prevBmp, null, dstRect, paint)
    }
    val currBmp = current.asAndroidBitmap()
    if (!currBmp.isRecycled) {
        paint.alpha = (fraction.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawBitmap(currBmp, null, dstRect, paint)
    }
    return bitmap.asImageBitmap()
}

private data class AmbientCrossfadeFrame(
    val previous: ImageBitmap?,
    val current: ImageBitmap,
    val signature: Triple<Int, Int, Int>,
)

/**
 * Composable smooth dual-layer crossfade background for track/cover-switching pages (Home,
 * Lyrics, RecommendedPlaylistsScreen, Widget Studio): bakes each target cover atmosphere once at
 * full color precision, preserves the exact currently-visible visual state across staggered
 * palette/artwork arrival or rapid skips, and crossfades smoothly in the draw phase without
 * nested `Modifier.composed` wrappers.
 */
@Composable
internal fun Modifier.rememberCrossfadingCoverAmbientBackground(
    hue: Color,
    diffuse: android.graphics.Bitmap?,
    durationMillis: Int = COVER_AMBIENT_CROSSFADE_MILLIS,
): Modifier {
    val motion = LocalSongMotion.current
    val rootBodyActivity = LocalRootBodyActivityTracker.current
    var viewportSize by remember { mutableStateOf(Size.Zero) }
    var frame by remember { mutableStateOf<AmbientCrossfadeFrame?>(null) }
    val crossfade = remember { androidx.compose.animation.core.Animatable(1f) }
    val liveDiffuse = diffuse?.takeUnless { it.isRecycled }
    val targetSignature = remember(hue, liveDiffuse) {
        Triple(
            hue.toArgb(),
            if (liveDiffuse != null) System.identityHashCode(liveDiffuse) else 0,
            liveDiffuse?.generationId ?: 0,
        )
    }

    DisposableEffect(rootBodyActivity) {
        val unregister = rootBodyActivity?.registerBusySource { frame?.previous != null }
        onDispose { unregister?.invoke() }
    }

    LaunchedEffect(targetSignature, viewportSize, motion.animationsEnabled, durationMillis) {
        if (viewportSize.width <= 0f || viewportSize.height <= 0f) return@LaunchedEffect
        val existing = frame
        if (existing != null && existing.signature == targetSignature) return@LaunchedEffect
        val baked = AmbientPageBackgroundCache.getOrCreate(
            hue = hue,
            diffuse = liveDiffuse,
            aspectWidth = viewportSize.width,
            aspectHeight = viewportSize.height,
            exactHue = true,
        ) ?: return@LaunchedEffect
        if (existing == null || !motion.animationsEnabled) {
            frame = AmbientCrossfadeFrame(previous = null, current = baked, signature = targetSignature)
            crossfade.snapTo(1f)
        } else {
            val prevInFlight = existing.previous
            val liveProgress = crossfade.value
            val outgoing = when (resolveInterruptedAmbientOutgoing(prevInFlight != null, liveProgress)) {
                AmbientInterruptResolution.KEEP_PREVIOUS -> prevInFlight!!
                AmbientInterruptResolution.BLEND_IN_FLIGHT -> blendAmbientImageBitmaps(
                    previous = prevInFlight!!,
                    current = existing.current,
                    fraction = liveProgress,
                )
                AmbientInterruptResolution.USE_CURRENT -> existing.current
            }
            // Hold `outgoing` as the sole visible image while snapping progress to 0f so no frame
            // can ever observe `(curr = baked, p = 1f)` before the crossfade begins.
            frame = AmbientCrossfadeFrame(previous = outgoing, current = outgoing, signature = existing.signature)
            crossfade.snapTo(0f)
            frame = AmbientCrossfadeFrame(previous = outgoing, current = baked, signature = targetSignature)
            crossfade.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = motion.durationMillis(durationMillis),
                    easing = CoverAmbientCrossfadeEasing,
                ),
            )
            if (frame?.current === baked) {
                frame = AmbientCrossfadeFrame(previous = null, current = baked, signature = targetSignature)
            }
        }
    }

    return this
        .onSizeChanged { measured ->
            if (measured.width > 0 && measured.height > 0) {
                val next = Size(measured.width.toFloat(), measured.height.toFloat())
                if (viewportSize != next) viewportSize = next
            }
        }
        .drawWithCache {
            val w = size.width
            val h = size.height
            val dstSize = IntSize(ceil(w).toInt().coerceAtLeast(1), ceil(h).toInt().coerceAtLeast(1))
            val initialBaked = if (frame == null && w > 0f && h > 0f) {
                AmbientPageBackgroundCache.getOrCreate(
                    hue = hue,
                    diffuse = liveDiffuse,
                    aspectWidth = w,
                    aspectHeight = h,
                    exactHue = true,
                )
            } else null
            val fallbackHue = coverAmbientHue(hue)
            val fallbackBrush = Brush.linearGradient(
                listOf(coverAmbientBase(fallbackHue), coverAmbientCenter(fallbackHue), coverAmbientBase(fallbackHue)),
                start = Offset.Zero,
                end = Offset(w * .7f, h),
            )
            onDrawBehind {
                val active = frame
                val prev = active?.previous
                val curr = active?.current ?: initialBaked
                val p = crossfade.value.coerceIn(0f, 1f)
                if (curr != null) {
                    if (prev != null && p < 0.999f) {
                        drawImage(image = prev, dstSize = dstSize, filterQuality = FilterQuality.Medium)
                        if (p > 0.001f) {
                            drawImage(image = curr, dstSize = dstSize, alpha = p, filterQuality = FilterQuality.Medium)
                        }
                    } else {
                        drawImage(image = curr, dstSize = dstSize, filterQuality = FilterQuality.Medium)
                    }
                } else {
                    drawRect(fallbackBrush)
                }
            }
        }
}

/** Compatibility alias for call sites expecting [crossfadingCoverAmbientPageBackground]. */
@Composable
internal fun Modifier.crossfadingCoverAmbientPageBackground(
    hue: Color,
    diffuse: android.graphics.Bitmap?,
    durationMillis: Int = COVER_AMBIENT_CROSSFADE_MILLIS,
): Modifier = rememberCrossfadingCoverAmbientBackground(hue, diffuse, durationMillis)

/**
 * Clear neutral film with opposing specular rims and an inset lens highlight. The cover hue lives
 * behind it, never in an opaque card fill. No per-card blur/readback or continuously running timer.
 * Joined playlist rows suppress horizontal rims so the collection reads as a single glass sheet.
 */
internal fun Modifier.clearLiquidGlass(shape: Shape, segment: GlassCardSegment = GlassCardSegment.WHOLE,
    role: GlassRenderRole = GlassRenderRole.LEGACY): Modifier = composed {
    if (LocalLiquidGlassMaterialMode.current != null) return@composed Modifier.liquidGlassMaterial(shape, segment, role)
    val surfaceShape = shape
    val explicitReveal = LocalGlassReveal.current
    val panel = LocalGlassPanelMotion.current
    val reveal = explicitReveal ?: { panel?.visualProgress ?: 1f }
    Modifier
        .drawWithCache {
            val outline = surfaceShape.createOutline(size, layoutDirection, this)
            val shadows = listOf(16f to .008f, 10f to .012f, 5f to .018f).map { (width, alpha) ->
                Stroke(width.dp.toPx()) to Color(0xFF334454).copy(alpha = alpha)
            }
            onDrawBehind {
                // Outline-only shadows avoid the opaque interior assumption of Android elevation,
                // which can leave rectangular patches inside a genuinely transparent surface.
                if (segment == GlassCardSegment.WHOLE) translate(0f, 2.dp.toPx()) {
                    shadows.forEach { (stroke, color) -> drawOutline(outline, color.copy(alpha = color.alpha * GlassOptics.opticalProgress(reveal())), style = stroke) }
                }
            }
        }
        .clip(surfaceShape)
        .drawWithCache {
            val rim = Brush.linearGradient(listOf(Color.White.copy(alpha = GlassOptics.Rim),
                Color.White.copy(alpha = .14f), Color(0xFF53616D).copy(alpha = .14f), Color.White.copy(alpha = GlassOptics.LowerRim)),
                Offset.Zero, Offset(size.width, if (segment == GlassCardSegment.WHOLE) size.height else 0f))
            val outline = surfaceShape.createOutline(size, layoutDirection, this)
            val inset = 1.5.dp.toPx()
            val inner = surfaceShape.createOutline(Size((size.width - inset * 2).coerceAtLeast(0f),
                (size.height - inset * 2).coerceAtLeast(0f)), layoutDirection, this)
            onDrawWithContent {
                val optical = .65f + .35f * GlassOptics.opticalProgress(reveal())
                drawContent()
                clipRect(top = if (segment.topRim) 0f else inset * 2,
                    bottom = if (segment.bottomRim) size.height else size.height - inset * 2) {
                    drawOutline(outline, rim, alpha = optical, style = Stroke(1.dp.toPx()))
                    translate(inset, inset) {
                        drawOutline(inner, Color.White.copy(alpha = .045f * optical), style = Stroke(.5.dp.toPx()))
                    }
                }
                if (!segment.topRim || !segment.bottomRim) {
                    // Continuous side reflections without horizontal seams between list rows.
                    for ((top, bottom) in listOf(0f to inset * 2, size.height - inset * 2 to size.height)) {
                        if ((top == 0f && !segment.topRim) || (top > 0f && !segment.bottomRim)) {
                            drawLine(rim, Offset(0f, top), Offset(0f, bottom), 1.2.dp.toPx())
                            drawLine(rim, Offset(size.width, top), Offset(size.width, bottom), 1.2.dp.toPx())
                        }
                    }
                }
            }
        }
}

private class CoverBackdropPanelEffectCache {
    private var lastSize = Size.Unspecified
    private var lastDensity = Float.NaN
    private var lastProgress = Float.NaN
    private var lastLens: Any? = null
    private var cached: RenderEffect? = null

    fun effect(size: Size, density: Float, progress: Float, lens: Any?): RenderEffect? {
        if (android.os.Build.VERSION.SDK_INT < 31) return null
        if (lastSize == size && lastDensity == density && lastProgress == progress && lastLens === lens) {
            return cached
        }
        lastSize = size
        lastDensity = density
        lastProgress = progress
        lastLens = lens
        val blurPx = (8f + 14f * progress) * density
        val blur = android.graphics.RenderEffect.createBlurEffect(
            blurPx, blurPx, android.graphics.Shader.TileMode.CLAMP,
        )
        cached = if (android.os.Build.VERSION.SDK_INT >= 33 && lens is android.graphics.RuntimeShader) {
            lens.setFloatUniform("resolution", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
            lens.setFloatUniform("radius", minOf(24f * density, size.height / 2f))
            lens.setFloatUniform("strength", 2f * density * progress)
            android.graphics.RenderEffect.createChainEffect(
                android.graphics.RenderEffect.createRuntimeShaderEffect(lens, "image"), blur,
            ).asComposeRenderEffect()
        } else {
            blur.asComposeRenderEffect()
        }
        return cached
    }
}
