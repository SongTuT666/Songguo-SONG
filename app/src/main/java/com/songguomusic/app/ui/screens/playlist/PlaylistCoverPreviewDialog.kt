package com.songguomusic.app.ui.screens.playlist

import android.net.Uri
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp as lerpFloat
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Size as CoilSize
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalGlassReveal
import com.songguomusic.app.ui.components.LocalLiquidGlassMaterialMode
import com.songguomusic.app.ui.components.ProvideNestedGlassBackdrop
import com.songguomusic.app.ui.components.captureGlassBackdrop
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.rememberCachedArtworkPainter
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.glass.UiLayerSpec
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.PlaylistCoverLandingCorner
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.util.CoverSaveCategory
import com.songguomusic.app.util.resolveOriginalCoverUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Same-window root overlay host so the cover preview lifts directly off the hero tile on Frame 0. */
@Stable
internal class CoverPreviewOverlayHost {
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)
    var backdrop by mutableStateOf<CoverBackdrop?>(null)
    var preferLightNoticeInk by mutableStateOf(false)
}

internal val LocalCoverPreviewOverlayHost = staticCompositionLocalOf<CoverPreviewOverlayHost?> { null }

internal enum class CoverPreviewSaveState {
    IDLE,
    SAVING,
    SAVED,
    FAILED,
}

/** Normalized vertical drag dismiss progress in [0, 1]. */
internal fun computeCoverPreviewDismissFraction(dragOffsetPx: Float, thresholdPx: Float): Float {
    if (thresholdPx <= 0f) return 0f
    return (abs(dragOffsetPx) / thresholdPx).coerceIn(0f, 1f)
}

/** Gentle optical shrink while dragging the cover preview toward dismissal. */
internal fun coverPreviewDragScale(dismissFraction: Float): Float =
    1f - 0.14f * dismissFraction.coerceIn(0f, 1f)

/**
 * Fallback hero-cover source estimate when the wall has not reported live tile bounds yet.
 * Matches [PlaylistFrontCoverPose] (`width = 0.66f`, centered horizontally).
 */
internal fun estimateHeroCoverSourceBounds(heroAreaBounds: Rect?): Rect? {
    val area = heroAreaBounds ?: return null
    if (area.width <= 0f || area.height <= 0f) return null
    val side = area.width * 0.66f
    val left = area.left + (area.width - side) * 0.5f
    val top = (area.top + (area.height - side) * 0.35f).coerceAtLeast(area.top)
    return Rect(left, top, left + side, top + side)
}

/**
 * Computes the uncropped destination rectangle for the original-aspect-ratio cover image
 * inside the full-screen viewport, leaving balanced room for the single centered save button.
 */
internal fun computeCoverPreviewTargetRect(
    viewportWidth: Float,
    viewportHeight: Float,
    aspectRatio: Float,
    isLandscape: Boolean,
    buttonReservePx: Float,
    topInsetPx: Float,
    bottomInsetPx: Float,
    edgePaddingPx: Float = 0f,
): Rect {
    val safeRatio = aspectRatio.takeIf { it.isFinite() && it > 0.05f }?.coerceIn(0.25f, 4f) ?: 1f
    if (viewportWidth <= 0f || viewportHeight <= 0f) return Rect.Zero
    return if (isLandscape) {
        val availW = (viewportWidth - buttonReservePx - edgePaddingPx * 2f).coerceAtLeast(1f)
        val availH = (viewportHeight - topInsetPx - bottomInsetPx - edgePaddingPx * 2f).coerceAtLeast(1f)
        val w: Float
        val h: Float
        if (availW / availH >= safeRatio) {
            h = availH
            w = h * safeRatio
        } else {
            w = availW
            h = w / safeRatio
        }
        val groupW = w + buttonReservePx
        val left = ((viewportWidth - groupW) * 0.5f).coerceAtLeast(edgePaddingPx)
        val top = topInsetPx + (viewportHeight - topInsetPx - bottomInsetPx - h) * 0.5f
        Rect(left, top, left + w, top + h)
    } else {
        val availW = (viewportWidth - edgePaddingPx * 2f).coerceAtLeast(1f)
        val availH = (viewportHeight - topInsetPx - bottomInsetPx - buttonReservePx).coerceAtLeast(1f)
        val w: Float
        val h: Float
        if (availW / availH >= safeRatio) {
            h = availH
            w = h * safeRatio
        } else {
            w = availW
            h = w / safeRatio
        }
        val groupH = h + buttonReservePx
        val left = (viewportWidth - w) * 0.5f
        val top = (topInsetPx + (viewportHeight - topInsetPx - bottomInsetPx - groupH) * 0.5f)
            .coerceAtLeast(topInsetPx)
        Rect(left, top, left + w, top + h)
    }
}

@Composable
internal fun PlaylistCoverPreviewDialog(
    coverUri: Uri,
    title: String,
    category: CoverSaveCategory,
    palette: ListeningCardPalette,
    sourceBounds: Rect?,
    saveState: CoverPreviewSaveState,
    onLiftedChanged: (Boolean) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val host = LocalCoverPreviewOverlayHost.current
    val token = remember { Any() }
    val latestCoverUri by rememberUpdatedState(coverUri)
    val latestTitle by rememberUpdatedState(title)
    val latestCategory by rememberUpdatedState(category)
    val latestPalette by rememberUpdatedState(palette)
    val latestSourceBounds by rememberUpdatedState(sourceBounds)
    val latestSaveState by rememberUpdatedState(saveState)
    val latestOnLiftedChanged by rememberUpdatedState(onLiftedChanged)
    val latestOnSave by rememberUpdatedState(onSave)
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    if (host != null) {
        val overlayBlock = remember(token) {
            @Composable {
                PlaylistCoverPreviewOverlayContent(
                    coverUri = latestCoverUri,
                    title = latestTitle,
                    category = latestCategory,
                    palette = latestPalette,
                    sourceBounds = latestSourceBounds,
                    saveState = latestSaveState,
                    onLiftedChanged = { latestOnLiftedChanged(it) },
                    onSave = { latestOnSave() },
                    onDismiss = { latestOnDismiss() },
                )
            }
        }
        SideEffect {
            if (host.content !== overlayBlock) host.content = overlayBlock
        }
        DisposableEffect(host, overlayBlock) {
            onDispose {
                if (host.content === overlayBlock) {
                    host.content = null
                    host.backdrop = null
                    host.preferLightNoticeInk = false
                }
                latestOnLiftedChanged(false)
            }
        }
    } else {
        PlaylistCoverPreviewOverlayContent(
            coverUri = coverUri,
            title = title,
            category = category,
            palette = palette,
            sourceBounds = sourceBounds,
            saveState = saveState,
            onLiftedChanged = onLiftedChanged,
            onSave = onSave,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun PlaylistCoverPreviewOverlayContent(
    coverUri: Uri,
    title: String,
    category: CoverSaveCategory,
    palette: ListeningCardPalette,
    sourceBounds: Rect?,
    saveState: CoverPreviewSaveState,
    onLiftedChanged: (Boolean) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val motion = LocalSongMotion.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnSave by rememberUpdatedState(onSave)
    val currentOnLiftedChanged by rememberUpdatedState(onLiftedChanged)

    val reveal = remember { Animatable(0f) }
    val dragY = remember { Animatable(0f) }
    val backPreview = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    var dismissJob by remember { mutableStateOf<Job?>(null) }
    var rootOriginInScreen by remember { mutableStateOf(Offset.Zero) }

    // Same-frame handoff: hide the tilted hero tile on the wall while this single lifted entity owns its pixels.
    DisposableEffect(Unit) {
        currentOnLiftedChanged(true)
        onDispose { currentOnLiftedChanged(false) }
    }

    LaunchedEffect(Unit) {
        if (!motion.animationsEnabled) {
            reveal.snapTo(1f)
        } else {
            reveal.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.82f, stiffness = 310f, visibilityThreshold = 0.002f),
            )
        }
    }

    fun triggerDismiss() {
        if (closing) return
        closing = true
        dismissJob?.cancel()
        dismissJob = scope.launch {
            if (motion.animationsEnabled) {
                val startDrag = dragY.value
                reveal.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = motion.durationMillis(230), easing = FastOutSlowInEasing),
                ) {
                    if (startDrag != 0f) {
                        val factor = value.coerceIn(0f, 1f)
                        launch { dragY.snapTo(startDrag * factor) }
                    }
                }
            } else {
                reveal.snapTo(0f)
            }
            currentOnLiftedChanged(false)
            currentOnDismiss()
        }
    }

    PredictiveBackHandler(enabled = !closing) { backEvents ->
        try {
            backEvents.collect { event ->
                if (!closing && motion.animationsEnabled) {
                    backPreview.snapTo(event.progress.coerceIn(0f, 1f))
                }
            }
            triggerDismiss()
        } catch (_: CancellationException) {
            if (!closing) {
                backPreview.animateTo(0f, spring(dampingRatio = 0.82f, stiffness = 420f))
            }
        }
    }

    val originalUri = remember(coverUri) { resolveOriginalCoverUri(coverUri) }
    val cachedPainter = rememberCachedArtworkPainter(coverUri)
    val cachedRatio = remember(cachedPainter) {
        cachedPainter?.intrinsicSize?.let { s ->
            if (s.width.isFinite() && s.height.isFinite() && s.width > 0f && s.height > 0f) s.width / s.height else null
        } ?: 1f
    }
    var naturalAspectRatio by remember(originalUri) { mutableFloatStateOf(cachedRatio) }
    val animatedAspectRatio by animateFloatAsState(
        targetValue = naturalAspectRatio,
        animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f),
        label = "coverPreviewAspectRatio",
    )

    // Always request the un-resized full-resolution original artwork (bypassing ArtworkRequest downscaling).
    var originalFailed by remember(originalUri) { mutableStateOf(false) }
    val fullResRequest = remember(context, originalUri) {
        ImageRequest.Builder(context)
            .data(originalUri)
            .size(CoilSize.ORIGINAL)
            .precision(Precision.EXACT)
            .crossfade(false)
            .build()
    }
    val fallbackOriginalRequest = remember(context, coverUri) {
        ImageRequest.Builder(context)
            .data(coverUri)
            .size(CoilSize.ORIGINAL)
            .precision(Precision.EXACT)
            .crossfade(false)
            .build()
    }

    val dismissThresholdPx = with(density) { 108.dp.toPx() }
    val dragFraction = computeCoverPreviewDismissFraction(dragY.value, dismissThresholdPx)
    val openProgress = (reveal.value * (1f - backPreview.value * 0.35f)).coerceIn(0f, 1.06f)
    val clampedOpen = openProgress.coerceIn(0f, 1f)
    val travel = (1f - clampedOpen).coerceIn(0f, 1f)
    val scrimAlpha = (clampedOpen * (1f - dragFraction * 0.55f) * (1f - backPreview.value * 0.45f)).coerceIn(0f, 1f)

    val host = LocalCoverPreviewOverlayHost.current
    val parentBackdrop = LocalGlassBackgroundBackdrop.current
    val fallbackBackdropLayer = rememberGraphicsLayer()
    val fallbackOverlayBackdrop = remember(fallbackBackdropLayer) {
        CoverBackdrop(fallbackBackdropLayer, allowHalfFilterSampling = true).also { it.backgroundOnly = true }
    }
    val scrimBase = remember(palette.accent) { lerp(Color(0xFF06080B), palette.accent, 0.12f) }
    val bloomColor = remember(palette.accent) { lerp(palette.accent, Color.White, 0.10f) }

    val topInsetPx = WindowInsets.statusBars.getTop(density).toFloat()
    val bottomInsetPx = WindowInsets.navigationBars.getBottom(density).toFloat()
    val buttonGapPx = with(density) { 26.dp.toPx() }
    val buttonHeightPx = with(density) { 48.dp.toPx() }
    val portraitButtonReservePx = buttonGapPx + buttonHeightPx + with(density) { 16.dp.toPx() }
    val landscapeButtonReservePx = with(density) { 172.dp.toPx() }

    @Composable
    fun RenderOverlay(backdropCapture: Modifier, overlayBackdrop: CoverBackdrop) {
        SideEffect {
            if (host != null) {
                if (host.backdrop !== overlayBackdrop) host.backdrop = overlayBackdrop
                val lightInk = scrimAlpha > 0.35f
                if (host.preferLightNoticeInk != lightInk) host.preferLightNoticeInk = lightInk
            }
        }
        DisposableEffect(host, overlayBackdrop) {
            onDispose {
                if (host != null && host.backdrop === overlayBackdrop) {
                    host.backdrop = null
                    host.preferLightNoticeInk = false
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        rootOriginInScreen = coords.localToScreen(Offset.Zero)
                    }
                }
                .semantics { testTagsAsResourceId = true }
                .testTag("cover_preview_dialog"),
        ) {
            val viewportWidthPx = constraints.maxWidth.toFloat()
            val viewportHeightPx = constraints.maxHeight.toFloat()
            val isLandscape = viewportWidthPx > viewportHeightPx

            val targetRect = computeCoverPreviewTargetRect(
                viewportWidth = viewportWidthPx,
                viewportHeight = viewportHeightPx,
                aspectRatio = animatedAspectRatio,
                isLandscape = isLandscape,
                buttonReservePx = if (isLandscape) landscapeButtonReservePx else portraitButtonReservePx,
                topInsetPx = topInsetPx,
                bottomInsetPx = bottomInsetPx,
                edgePaddingPx = if (isLandscape) with(density) { 20.dp.toPx() } else 0f,
            )

            val localSourceRect = sourceBounds?.let { screenRect ->
                Rect(
                    left = screenRect.left - rootOriginInScreen.x,
                    top = screenRect.top - rootOriginInScreen.y,
                    right = screenRect.right - rootOriginInScreen.x,
                    bottom = screenRect.bottom - rootOriginInScreen.y,
                )
            }

            // Capture Layer 1 (ambient dark scrim) + Layer 2 (lifted full-res cover) together over the
            // real page backdrop so both the centered save button and the top action toast refract the
            // actual dimmed cover-preview scene instead of bleeding the bright playlist wall underneath.
            Box(Modifier.fillMaxSize().then(backdropCapture)) {
                // Layer 1: Same-window ambient dark backdrop.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = scrimAlpha }
                        .drawWithCache {
                            val centerGlow = Brush.radialGradient(
                                colors = listOf(
                                    bloomColor.copy(alpha = 0.28f),
                                    scrimBase.copy(alpha = 0.88f),
                                    Color(0xEB040608),
                                ),
                                center = Offset(size.width * 0.5f, size.height * 0.45f),
                                radius = maxOf(size.width, size.height) * 0.72f,
                            )
                            onDrawBehind {
                                drawRect(scrimBase.copy(alpha = 0.82f))
                                drawRect(centerGlow)
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = { triggerDismiss() })
                        },
                )

                // Layer 2: Seamless single-entity lifted cover transitioning from hero tile -> unrounded original artwork.
                val liveWidthPx: Float
                val liveHeightPx: Float
                val liveCenterX: Float
                val liveCenterY: Float
                val dragScale = coverPreviewDragScale(dragFraction)
                if (localSourceRect != null && localSourceRect.width > 0f && localSourceRect.height > 0f) {
                    liveWidthPx = lerpFloat(localSourceRect.width, targetRect.width, openProgress) * dragScale
                    liveHeightPx = lerpFloat(localSourceRect.height, targetRect.height, openProgress) * dragScale
                    liveCenterX = lerpFloat(localSourceRect.center.x, targetRect.center.x, openProgress)
                    liveCenterY = lerpFloat(localSourceRect.center.y, targetRect.center.y, openProgress) + dragY.value
                } else {
                    val fallbackScale = lerpFloat(0.76f, 1f, openProgress) * dragScale
                    liveWidthPx = targetRect.width * fallbackScale
                    liveHeightPx = targetRect.height * fallbackScale
                    liveCenterX = targetRect.center.x
                    liveCenterY = targetRect.center.y + dragY.value
                }
                val liveCornerDp = PlaylistCoverLandingCorner * travel
                val liveShape = if (liveCornerDp.value <= 0.05f) androidx.compose.ui.graphics.RectangleShape
                else RoundedCornerShape(liveCornerDp)
                val liveShadeAlpha = PlaylistWallShade.alpha * travel

                Box(
                    modifier = Modifier
                        .layout { measurable, _ ->
                            val w = liveWidthPx.roundToInt().coerceAtLeast(1)
                            val h = liveHeightPx.roundToInt().coerceAtLeast(1)
                            val placeable = measurable.measure(Constraints.fixed(w, h))
                            val x = (liveCenterX - w * 0.5f).roundToInt()
                            val y = (liveCenterY - h * 0.5f).roundToInt()
                            layout(w, h) { placeable.place(x, y) }
                        }
                        .graphicsLayer {
                            rotationZ = -6f * travel
                            shadowElevation = with(density) { (10.dp + 18.dp * clampedOpen).toPx() } *
                                (1f - dragFraction * 0.45f)
                            shape = liveShape
                            clip = true
                        }
                        .pointerInput(Unit) {
                            // Swallow taps on the artwork so only background tap dismisses.
                            detectTapGestures(onTap = {})
                        }
                        .pointerInput(dismissThresholdPx) {
                            var lastDeltaY = 0f
                            detectVerticalDragGestures(
                                onDragStart = { lastDeltaY = 0f },
                                onVerticalDrag = { change, dragAmount ->
                                    if (closing) return@detectVerticalDragGestures
                                    change.consume()
                                    lastDeltaY = dragAmount
                                    scope.launch { dragY.snapTo(dragY.value + dragAmount) }
                                },
                                onDragCancel = {
                                    scope.launch {
                                        dragY.animateTo(0f, spring(dampingRatio = 0.74f, stiffness = 420f))
                                    }
                                },
                                onDragEnd = {
                                    if (abs(dragY.value) > dismissThresholdPx || abs(lastDeltaY) > 36f) {
                                        triggerDismiss()
                                    } else {
                                        scope.launch {
                                            dragY.animateTo(0f, spring(dampingRatio = 0.74f, stiffness = 420f))
                                        }
                                    }
                                },
                            )
                        }
                        .drawWithContent {
                            drawContent()
                            // Seamless brightness handoff from PlaylistWallShade (40% dark tint) to full vibrant colors.
                            if (liveShadeAlpha > 0.002f) {
                                drawRect(Color.Black.copy(alpha = liveShadeAlpha))
                            }
                        }
                        .testTag("cover_preview_image"),
                ) {
                    if (cachedPainter != null) {
                        Image(
                            painter = cachedPainter,
                            contentDescription = title.ifBlank { "${category.displayLabel}封面" },
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    AsyncImage(
                        model = if (originalFailed && originalUri != coverUri) fallbackOriginalRequest else fullResRequest,
                        contentDescription = if (cachedPainter == null) title.ifBlank { "${category.displayLabel}封面" } else null,
                        contentScale = ContentScale.Crop,
                        onSuccess = { state ->
                            val img = state.result.image
                            if (img.width > 0 && img.height > 0) {
                                naturalAspectRatio = img.width.toFloat() / img.height.toFloat()
                            }
                        },
                        onError = {
                            if (!originalFailed && originalUri != coverUri) {
                                originalFailed = true
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // Layer 3: Single centered real liquid-glass "保存封面" button right beside the full-res cover.
            val buttonAlpha = ((scrimAlpha - 0.22f) / 0.78f).coerceIn(0f, 1f)
            val buttonRisePx = with(density) { (1f - buttonAlpha) * 14.dp.toPx() }
            CompositionLocalProvider(
                LocalGlassBackgroundBackdrop provides overlayBackdrop,
                LocalCoverBackdrop provides overlayBackdrop,
                LocalGlassDarkInk provides false,
                LocalGlassReveal provides { scrimAlpha },
            ) {
                ProvideSongChromePlaybackMaterial(
                    source = overlayBackdrop,
                    dark = true,
                    reducedMotion = !motion.spatialMotionEnabled,
                ) {
                    Box(
                        modifier = Modifier
                            .layout { measurable, constraints ->
                                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                                val x: Int
                                val y: Int
                                if (isLandscape) {
                                    x = (targetRect.right + (landscapeButtonReservePx - placeable.width) * 0.5f).roundToInt()
                                    y = (targetRect.center.y - placeable.height * 0.5f).roundToInt()
                                } else {
                                    x = ((viewportWidthPx - placeable.width) * 0.5f).roundToInt()
                                    y = (targetRect.bottom + buttonGapPx).roundToInt()
                                }
                                layout(placeable.width, placeable.height) { placeable.place(x, y) }
                            }
                            .graphicsLayer {
                                alpha = buttonAlpha
                                translationY = buttonRisePx + dragY.value * 0.22f
                            },
                    ) {
                        CoverPreviewSavePillButton(
                            saveState = saveState,
                            onClick = { currentOnSave() },
                        )
                    }
                }
            }
        }
    }

    if (parentBackdrop != null) {
        CompositionLocalProvider(LocalGlassReveal provides { scrimAlpha }) {
            ProvideNestedGlassBackdrop(body = parentBackdrop) { capture, nestedBackdrop ->
                RenderOverlay(capture, nestedBackdrop)
            }
        }
    } else {
        RenderOverlay(Modifier.captureGlassBackdrop(fallbackOverlayBackdrop), fallbackOverlayBackdrop)
    }
}

@Composable
private fun CoverPreviewSavePillButton(
    saveState: CoverPreviewSaveState,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 540f),
        label = "coverSavePillScale",
    )
    val enabled = saveState != CoverPreviewSaveState.SAVING
    val hasLiquidGlass = LocalLiquidGlassMaterialMode.current != null
    val accentTint = when (saveState) {
        CoverPreviewSaveState.SAVED -> Color(0xFF34D399).copy(alpha = 0.16f)
        CoverPreviewSaveState.FAILED -> Color(0xFFEF4444).copy(alpha = 0.16f)
        else -> Color.Transparent
    }
    val borderColor = when (saveState) {
        CoverPreviewSaveState.SAVED -> Color(0xFF7CF2B0).copy(alpha = 0.45f)
        CoverPreviewSaveState.FAILED -> Color(0xFFFFB4AB).copy(alpha = 0.45f)
        else -> Color.White.copy(alpha = 0.34f)
    }

    Box(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .height(48.dp)
            .clip(CircleShape)
            .then(
                if (hasLiquidGlass) {
                    Modifier.clearLiquidGlass(CircleShape, role = UiLayerSpec.FloatingControlRole)
                } else {
                    Modifier.background(Color.White.copy(alpha = 0.14f))
                },
            )
            .background(accentTint)
            .border(1.dp, borderColor, CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 26.dp)
            .testTag("cover_preview_save_button"),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = saveState,
            transitionSpec = {
                (fadeIn(tween(160)) + scaleIn(initialScale = 0.92f, animationSpec = tween(160))) togetherWith
                    (fadeOut(tween(120)) + scaleOut(targetScale = 0.92f, animationSpec = tween(120)))
            },
            label = "coverSaveButtonState",
        ) { state ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (state) {
                    CoverPreviewSaveState.IDLE -> {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(19.dp),
                        )
                        Text(
                            text = "保存封面",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    CoverPreviewSaveState.SAVING -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                        Text(
                            text = "正在保存…",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = Color.White.copy(alpha = 0.92f),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    CoverPreviewSaveState.SAVED -> {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = Color(0xFF7CF2B0),
                            modifier = Modifier.size(19.dp),
                        )
                        Text(
                            text = "已保存",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFF9DF5C4),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    CoverPreviewSaveState.FAILED -> {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = Color(0xFFFFB4AB),
                            modifier = Modifier.size(19.dp),
                        )
                        Text(
                            text = "重新保存",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFFFFB4AB),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
