package com.songguomusic.app.ui.motion

import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import kotlin.math.abs
import kotlin.math.roundToInt

/** A measured clear image, frozen when its owner creates the modal session. */
internal data class PlayerCoverSource(
    val owner: String,
    val uri: String?,
    val boundsInRoot: Rect,
    val rootSize: Size,
    val prepared: Boolean,
    val originToken: Any? = null,
    val artworkCornerDp: Float? = null,
)

internal data class PlayerCoverTintStop(val fraction: Float, val color: Color)

/** Coordinates belong to the untransformed full-player host, never its moving graphics layer. */
internal data class PlayerCoverTarget(
    val bounds: Rect,
    val container: Rect,
    val hostSize: Size,
    val tint: List<PlayerCoverTintStop> = emptyList(),
    val topTransitionBounds: Rect? = null,
    val bottomTransitionBounds: Rect? = null,
    val topExtensionBounds: Rect? = null,
    val bottomExtensionBounds: Rect? = null,
    /** Native song-information top, measured before the controls' drawing translation. */
    val controlsTop: Float? = null,
)

internal data class PlayerCoverPose(val bounds: Rect, val sourceWindow: Rect, val radius: Float)

internal data class PlayerPagePose(val scale: Float, val translation: Offset,
    val coverBounds: Rect, val pageBounds: Rect)

/** Uniform artwork transform, anchored by its real sharp image. */
internal fun playerPagePose(source: Rect, target: Rect, hostSize: Size, progress: Float): PlayerPagePose? {
    if (!source.validCoverRect() || !target.validCoverRect() || !hostSize.validCoverSize() ||
        !progress.isFinite()) return null
    val startScale = source.width / target.width
    val p = progress.coerceIn(0f, 1f)
    val scale = startScale + (1f - startScale) * p
    val left = source.left + (target.left - source.left) * p
    val top = source.top + (target.top - source.top) * p
    val translation = Offset(left - target.left * scale, top - target.top * scale)
    val height = source.height + (target.height - source.height) * p
    val cover = when (p) {
        0f -> source
        1f -> target
        else -> Rect(left, top, left + target.width * scale, top + height)
    }
    return PlayerPagePose(scale, translation, cover, Rect(translation, hostSize * scale))
}

/** The native Image changes only its crop viewport; its containing artwork uses one scale. */
internal fun playerArtworkCropBounds(source: Rect, target: Rect, scale: Float, progress: Float): Rect? {
    if (!source.validCoverRect() || !target.validCoverRect() || !scale.isFinite() || scale <= 0f ||
        !progress.isFinite()) return null
    val p = progress.coerceIn(0f, 1f)
    if (p == 1f) return target
    // A start endpoint is the source aspect at native target width. Dividing by the
    // rounded reciprocal scale can otherwise turn an exact square into 1439.9999 px.
    val height = if (p == 0f) target.width * (source.height / source.width)
        else (source.height + (target.height - source.height) * p) / scale
    return Rect(target.left, target.top, target.right, target.top + height)
}

/** Centered Crop always uses a single scale and never reads beyond the prepared source. */
internal fun playerCoverCropWindow(bounds: Rect, bitmapWidth: Float, bitmapHeight: Float): Rect? {
    if (!bounds.validCoverRect() || !bitmapWidth.isFinite() || !bitmapHeight.isFinite() ||
        bitmapWidth <= 0f || bitmapHeight <= 0f) return null
    val sourceIsWider = bitmapWidth.toDouble() * bounds.height > bitmapHeight.toDouble() * bounds.width
    val width = if (sourceIsWider)
        (bitmapHeight.toDouble() * bounds.width / bounds.height).toFloat().coerceAtMost(bitmapWidth) else bitmapWidth
    val height = if (sourceIsWider) bitmapHeight else
        (bitmapWidth.toDouble() * bounds.height / bounds.width).toFloat().coerceAtMost(bitmapHeight)
    val left = (bitmapWidth - width) * .5f
    val top = (bitmapHeight - height) * .5f
    return Rect(left, top, bitmapWidth - left, bitmapHeight - top)
}

internal data class PlayerArtworkFeatherBand(val bounds: Rect, val scaleY: Float, val translationY: Float)
internal data class PlayerArtworkFeatherPose(val top: PlayerArtworkFeatherBand?, val bottom: PlayerArtworkFeatherBand?)

/** Map only the original Full mask's intersection with actual Fit pixels to the live Crop. */
internal fun playerArtworkFeatherPose(crop: Rect, fullClear: Rect, frame: Size,
    progress: Float): PlayerArtworkFeatherPose? {
    if (!crop.validCoverRect() || !fullClear.validCoverRect() || !frame.validCoverSize() ||
        !progress.isFinite()) return null
    val p = progress.coerceIn(0f, 1f)
    val scale = crop.height / fullClear.height * p
    val topStart = maxOf(0f, fullClear.top)
    val topEnd = minOf(frame.height * .04f, fullClear.bottom)
    val bottomStart = maxOf(frame.height * .95f, fullClear.top)
    val bottomEnd = minOf(frame.height, fullClear.bottom)
    val top = if (p > 0f && topEnd > topStart) {
        val translation = crop.top - fullClear.top * scale
        PlayerArtworkFeatherBand(Rect(crop.left, translation + topStart * scale,
            crop.right, translation + topEnd * scale), scale, translation)
    } else null
    val bottom = if (p > 0f && bottomEnd > bottomStart) {
        val translation = crop.bottom - fullClear.bottom * scale
        PlayerArtworkFeatherBand(Rect(crop.left, translation + bottomStart * scale,
            crop.right, translation + bottomEnd * scale), scale, translation)
    } else null
    return PlayerArtworkFeatherPose(top, bottom)
}

/** Full Fit rounds both drawn axes to native pixels; accept only that raster tolerance. */
internal fun playerCoverHasFitRasterAspect(target: Rect, bitmapWidth: Float, bitmapHeight: Float): Boolean {
    if (!target.validCoverRect() || !bitmapWidth.isFinite() || !bitmapHeight.isFinite() ||
        bitmapWidth <= 0f || bitmapHeight <= 0f) return false
    val x = target.width.toDouble() / bitmapWidth
    val y = target.height.toDouble() / bitmapHeight
    if (abs(x - y) <= maxOf(x, y) * .000001) return true
    // One limiting axis is exact and the other is an IntSize rounding of its Fit result.
    return abs(target.height - bitmapHeight * x) <= .5001 ||
        abs(target.width - bitmapWidth * y) <= .5001
}

private fun Rect.validCoverRect(): Boolean =
    left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
        width.isFinite() && height.isFinite() && width > 0f && height > 0f

private fun Size.validCoverSize(): Boolean = width.isFinite() && height.isFinite() && width > 0f && height > 0f

/** Compose 1.7.2 PainterNode/BitmapPainter align and draw rounded IntSize values. */
internal fun playerCoverFitPaintBounds(container: Rect, bitmapWidth: Float, bitmapHeight: Float): Rect? {
    if (!container.validCoverRect() || !bitmapWidth.isFinite() || !bitmapHeight.isFinite() ||
        bitmapWidth <= 0f || bitmapHeight <= 0f
    ) return null
    val scale = minOf(container.width / bitmapWidth, container.height / bitmapHeight)
    val width = (bitmapWidth * scale).roundToInt()
    val height = (bitmapHeight * scale).roundToInt()
    if (width <= 0 || height <= 0) return null
    val left = container.left + ((container.width - width) * .5f).roundToInt()
    val top = container.top + ((container.height - height) * .5f).roundToInt()
    return Rect(left, top, left + width, top + height)
}

internal fun playerCoverSquareContainer(hostWidthPx: Int, mainTopPx: Int, mainSizePx: Int): Rect? {
    if (hostWidthPx <= 0 || mainSizePx <= 0 || mainSizePx > hostWidthPx) return null
    val left = ((hostWidthPx - mainSizePx) * .5f).roundToInt().toFloat()
    return Rect(left, mainTopPx.toFloat(), left + mainSizePx, mainTopPx + mainSizePx.toFloat())
}

internal fun usablePlayerCoverSource(source: PlayerCoverSource?, owner: String, uri: String?): PlayerCoverSource? =
    source?.takeIf {
        it.owner == owner && uri != null && it.uri == uri && it.prepared &&
            it.boundsInRoot.validCoverRect() && it.rootSize.validCoverSize() &&
            Rect(Offset.Zero, it.rootSize).contains(it.boundsInRoot.topLeft) &&
            Rect(Offset.Zero, it.rootSize).contains(it.boundsInRoot.bottomRight - Offset(.01f, .01f))
    }

/** The viewport changes its aspect while revealing a centered Crop window, without stretching. */
internal fun playerCoverPose(
    source: Rect,
    target: Rect,
    bitmapWidth: Float,
    bitmapHeight: Float,
    progress: Float,
    sourceRadius: Float,
): PlayerCoverPose? {
    if (!source.validCoverRect() || !target.validCoverRect() || !progress.isFinite() ||
        !bitmapWidth.isFinite() || !bitmapHeight.isFinite() || bitmapWidth <= 0f || bitmapHeight <= 0f ||
        !sourceRadius.isFinite() || sourceRadius < 0f
    ) return null
    if (!playerCoverHasFitRasterAspect(target, bitmapWidth, bitmapHeight)) return null
    val p = progress.coerceIn(0f, 1f)
    fun blend(a: Float, b: Float) = a + (b - a) * p
    val bounds = when (p) {
        0f -> source
        1f -> target
        else -> Rect(blend(source.left, target.left), blend(source.top, target.top),
            blend(source.right, target.right), blend(source.bottom, target.bottom))
    }
    if (p == 1f) return PlayerCoverPose(bounds, Rect(0f, 0f, bitmapWidth, bitmapHeight), 0f)
    val window = playerCoverCropWindow(bounds, bitmapWidth, bitmapHeight) ?: return null
    return PlayerCoverPose(bounds, window, sourceRadius * (1f - p))
}

internal class PlayerCoverTransition(val source: PlayerCoverSource) {
    var target by mutableStateOf<PlayerCoverTarget?>(null)
        private set
    var nativeTarget by mutableStateOf<PlayerCoverTarget?>(null)
        private set
    var artworkEnabled by mutableStateOf(false)
        private set
    /** Accepted once: a fast cover change must not widen the ongoing outline back to the dock. */
    var surfaceSourceInRoot by mutableStateOf<Rect?>(null)
        private set
    var surfaceTarget by mutableStateOf<PlayerCoverTarget?>(null)
        private set

    var sharedInterrupted by mutableStateOf(false)
        private set

    var surfaceDecisionMade by mutableStateOf(false)
        private set

    fun reportTarget(uri: String?, artwork: Boolean, measured: PlayerCoverTarget?, progress: Float = 0f) {
        artworkEnabled = artwork && uri != null && uri == source.uri
        nativeTarget = measured?.takeIf { artwork && uri != null && it.bounds.validCoverRect() &&
            it.container.validCoverRect() && it.hostSize.validCoverSize() }
        target = nativeTarget?.takeIf { artworkEnabled }
        val current = target
        if (!surfaceDecisionMade) {
            surfaceDecisionMade = true
            if (source.prepared && current != null && current.hasJoinedMirrors() &&
                source.boundsInRoot.validCoverRect() &&
                Rect(Offset.Zero, source.rootSize).contains(source.boundsInRoot.topLeft) &&
                Rect(Offset.Zero, source.rootSize).contains(source.boundsInRoot.bottomRight - Offset(.01f, .01f)) &&
                Rect(Offset.Zero, current.hostSize).contains(current.bounds.topLeft) &&
                Rect(Offset.Zero, current.hostSize).contains(current.bounds.bottomRight - Offset(.01f, .01f)) &&
                abs(source.rootSize.width - current.hostSize.width) <= 1f &&
                abs(source.rootSize.height - current.hostSize.height) <= 1f) {
                surfaceSourceInRoot = source.boundsInRoot
                surfaceTarget = current
            }
        }
        if (surfaceSourceInRoot != null && progress > .001f && progress < .999f &&
            (current == null || !current.hasJoinedMirrors())) sharedInterrupted = true
        // Stable Full has exactly the original image geometry, so reclaiming here cannot
        // jump from Full paint to a smaller intermediate shared image (e.g. fast A→B→A).
        if (progress >= .999f && current != null && current.hasJoinedMirrors()) sharedInterrupted = false
    }

    fun canRender(uri: String?, bitmapWidth: Int, bitmapHeight: Int, hostSize: Size, hostOrigin: Offset): Boolean {
        val measured = target ?: return false
        if (!artworkEnabled || uri == null || uri != source.uri || !source.prepared ||
            bitmapWidth <= 0 || bitmapHeight <= 0 || !hostSize.validCoverSize() ||
            !hostOrigin.x.isFinite() || !hostOrigin.y.isFinite()
        ) return false
        // A restored or resized screen must not reuse an old pixel anchor.
        if (abs(source.rootSize.width - hostSize.width) > 1f || abs(source.rootSize.height - hostSize.height) > 1f ||
            abs(measured.hostSize.width - hostSize.width) > 1f || abs(measured.hostSize.height - hostSize.height) > 1f
        ) return false
        val local = source.boundsInRoot.translate(-hostOrigin)
        val viewport = Rect(Offset.Zero, hostSize)
        val edgesContained = listOfNotNull(measured.topTransitionBounds, measured.bottomTransitionBounds).all {
            it.validCoverRect() && measured.bounds.contains(it.topLeft) &&
                measured.bounds.contains(it.bottomRight - Offset(.01f, .01f))
        }
        return local.validCoverRect() && viewport.contains(local.topLeft) &&
            viewport.contains(local.bottomRight - Offset(.01f, .01f)) &&
            viewport.contains(measured.bounds.topLeft) && viewport.contains(measured.bounds.bottomRight - Offset(.01f, .01f)) &&
            edgesContained && playerCoverPose(local, measured.bounds, bitmapWidth.toFloat(), bitmapHeight.toFloat(), 1f, 0f) != null
    }
}

/** The compact outline begins at Mini's physical radius and reaches the four system corners. */
internal fun playerCoverSurfaceCorners(corners: AbsoluteRoundedCornerShape, size: Size, density: Density,
    sourceRadius: Float, progress: Float): AbsoluteRoundedCornerShape {
    val p = progress.coerceIn(0f, 1f)
    if (p == 1f) return corners
    fun blend(end: Float) = CornerSize(sourceRadius + (end - sourceRadius) * p)
    return AbsoluteRoundedCornerShape(blend(corners.topStart.toPx(size, density)),
        blend(corners.topEnd.toPx(size, density)), blend(corners.bottomEnd.toPx(size, density)),
        blend(corners.bottomStart.toPx(size, density)))
}

/** The compact source uses the same four native corner proportions as expanding Artwork. */
internal fun playerCompactArtworkCorners(corners: AbsoluteRoundedCornerShape, nativeSize: Size,
    compactSize: Size, density: Density): AbsoluteRoundedCornerShape {
    if (!nativeSize.validCoverSize() || !compactSize.validCoverSize()) return AbsoluteRoundedCornerShape(0.dp)
    val scale = compactSize.width / nativeSize.width
    fun radius(corner: CornerSize) = CornerSize(corner.toPx(nativeSize, density) * scale)
    return AbsoluteRoundedCornerShape(radius(corners.topStart), radius(corners.topEnd),
        radius(corners.bottomEnd), radius(corners.bottomStart))
}

/**
 * The reveal is clipped before the artwork's uniform transform. A measured Mini radius
 * therefore needs the inverse live scale here to keep its physical p=0 corner exact.
 * Null keeps every legacy source on its original native-system profile.
 */
internal fun playerSharedArtworkRevealCorners(
    corners: AbsoluteRoundedCornerShape,
    nativeSize: Size,
    revealSize: Size,
    density: Density,
    sourceCornerDp: Float?,
    pageScale: Float,
    progress: Float,
): AbsoluteRoundedCornerShape {
    val legacy = playerCompactArtworkCorners(corners, nativeSize, revealSize, density)
    if (sourceCornerDp == null || !sourceCornerDp.isFinite() || sourceCornerDp < 0f ||
        !pageScale.isFinite() || pageScale <= 0f || !progress.isFinite() ||
        !nativeSize.validCoverSize() || !revealSize.validCoverSize()) return legacy
    val p = progress.coerceIn(0f, 1f)
    if (p == 1f) return legacy
    val sourceRadius = with(density) { sourceCornerDp.dp.toPx() } / pageScale
    if (!sourceRadius.isFinite() || sourceRadius < 0f) return legacy
    return playerCoverSurfaceCorners(legacy, revealSize, density, sourceRadius, p)
}

/** Existing prepared pixels only: the transition neither decodes nor derives another image. */
internal data class PlayerCoverPixels(
    val bitmap: Bitmap,
    val topTransition: Bitmap?,
    val bottomTransition: Bitmap?,
    val topEdgeFeather: Float,
    val bottomEdgeFeather: Float,
    val fullyOpaque: Boolean,
    val topExtension: Bitmap? = null,
    val bottomExtension: Bitmap? = null,
)

internal class PlayerCoverPresentation(
    val transition: PlayerCoverTransition,
    val uri: String?,
    val pixels: PlayerCoverPixels?,
    val active: State<Boolean>,
    val progress: () -> Float,
    val hostOrigin: Offset,
    val renderInsideArtwork: Boolean = false,
    val parentOffset: () -> Offset = { Offset.Zero },
    val renderTarget: () -> PlayerCoverTarget? = { transition.target },
    val renderSurfaceSource: () -> Rect? = { transition.surfaceSourceInRoot },
    val awaitingSurfaceDecision: Boolean = false,
    val wholePageScaled: Boolean = false,
    val renderPageAnchor: () -> PlayerCoverTarget? = { transition.surfaceTarget ?: renderTarget() },
    val artworkOnlyScaled: Boolean = false,
) {
    fun hidesSharp(uri: String?): Boolean = active.value && uri != null && uri == this.uri

    // The sole moving cover stays opaque. The native controls reveal behind it on the same
    // reversible spatial phase, with zero-slope optical endpoints rather than a hard early fade.
    fun bodyAlpha(): Float = if (artworkOnlyScaled || renderInsideArtwork && !wholePageScaled && active.value)
        playerControlsReveal(progress()) else 1f

    /** Native-size information unfolds below the same moving cover, on its reversible clock. */
    fun controlsOffset(): Offset {
        val distance = controlsTravelY()
        if (distance == 0f) return Offset.Zero
        return Offset(0f, distance * (1f - progress().coerceIn(0f, 1f)))
    }

    fun controlsTravelY(): Float {
        if (!artworkOnlyScaled) return 0f
        val source = surfaceSource(null) ?: return 0f
        val informationTop = renderPageAnchor()?.let { target ->
            target.controlsTop?.takeIf { it.isFinite() && it > 0f && it < target.hostSize.height }
        }
        // A song-row launch retains its existing journey. Mini's information starts at the
        // compact image's lower edge, rather than taking a second screen-height detour.
        return if (transition.source.originToken == null && informationTop != null)
            source.bottom - informationTop else source.top
    }

    fun surfaceSource(fallback: Rect?): Rect? = renderSurfaceSource()?.translate(-hostOrigin) ?: fallback

    fun pagePose(): PlayerPagePose? {
        if (!wholePageScaled && !artworkOnlyScaled) return null
        val anchor = renderPageAnchor() ?: return null
        val actual = renderTarget() ?: anchor
        val page = playerPagePose(transition.source.boundsInRoot.translate(-hostOrigin), anchor.bounds,
            actual.hostSize, progress()) ?: return null
        val crop = playerArtworkCropBounds(transition.source.boundsInRoot.translate(-hostOrigin),
            actual.bounds, page.scale, progress()) ?: return null
        // The transform anchor is frozen; report the current actual Crop viewport, including
        // its changing height, rather than the full Fit image hidden behind that viewport.
        return page.copy(coverBounds = Rect(page.translation + crop.topLeft * page.scale,
            page.translation + crop.bottomRight * page.scale))
    }

    fun artworkCropBounds(): Rect? {
        if (!artworkOnlyScaled) return null
        val target = renderTarget() ?: renderPageAnchor() ?: return null
        val page = pagePose() ?: return null
        return playerArtworkCropBounds(transition.source.boundsInRoot.translate(-hostOrigin),
            target.bounds, page.scale, progress())
    }

    fun artworkCropPose(): PlayerCoverPose? {
        val crop = artworkCropBounds() ?: return null
        val pixels = pixels ?: return null
        val window = playerCoverCropWindow(crop, pixels.bitmap.width.toFloat(), pixels.bitmap.height.toFloat()) ?: return null
        return PlayerCoverPose(crop, window, 0f)
    }

    /** Reveal original reflection pixels by extending their visible geometry, without a fade. */
    fun artworkRevealBounds(): Rect? {
        if (!artworkOnlyScaled) return null
        val target = renderTarget() ?: renderPageAnchor() ?: return null
        val crop = artworkCropBounds() ?: return null
        val p = progress().coerceIn(0f, 1f)
        return Rect(crop.left * (1f - p), crop.top * (1f - p),
            crop.right + (target.hostSize.width - crop.right) * p,
            crop.bottom + (target.hostSize.height - crop.bottom) * p)
    }

    /** The painted Artwork gesture region in host coordinates, including its enclosing Back scale. */
    fun artworkGestureBounds(backScale: Float = 1f): Rect? {
        if (!artworkOnlyScaled || !backScale.isFinite() || backScale <= 0f) return null
        val host = (renderTarget() ?: renderPageAnchor())?.hostSize ?: return null
        val bounds = if (active.value) {
            val page = pagePose() ?: return null
            val reveal = artworkRevealBounds() ?: return null
            Rect(page.translation + reveal.topLeft * page.scale,
                Size(reveal.width * page.scale, reveal.height * page.scale))
        } else Rect(0f, 0f, host.width, (host.height * .72f).roundToInt().toFloat())
        if (backScale == 1f) return bounds
        val center = Offset(host.width * .5f, host.height * .5f)
        return Rect(center + (bounds.topLeft - center) * backScale,
            center + (bounds.bottomRight - center) * backScale)
    }

    fun pose(radius: Float): PlayerCoverPose? {
        val target = renderTarget() ?: return null
        val pixels = pixels ?: return null
        val source = transition.source.boundsInRoot.translate(-hostOrigin)
        return playerCoverPose(source, target.bounds, pixels.bitmap.width.toFloat(), pixels.bitmap.height.toFloat(), progress(), radius)
    }
}

/** Keep the original short alpha-layer window; only soften its optical start and landing. */
internal fun playerControlsReveal(progress: Float): Float {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val phase = (p / .18f).coerceIn(0f, 1f)
    return phase * phase * (3f - 2f * phase)
}

/** Shift only the existing alpha handoff if the Full glyph would meet the window edge first. */
internal fun immersiveTransportFadeProgress(progress: Float, travelY: Float, clearanceY: Float): Float {
    if (!progress.isFinite() || progress <= 0f || progress >= 1f ||
        !travelY.isFinite() || travelY <= 0f || !clearanceY.isFinite() || clearanceY <= 0f) return progress
    val clipProgress = 1f - clearanceY / travelY
    // At this phase Compact is already at 26% and Full is fading behind it.
    // Preserve the existing curve widths and decline very early/degenerate clips.
    val lead = clipProgress - .132f
    if (lead <= 0f || lead > .45f) return progress
    return (progress - lead).coerceAtLeast(0f)
}

internal fun immersiveCompactControlsAlpha(progress: Float): Float =
    1f - (progress / .18f).coerceIn(0f, 1f)

/** Separate the two sets of controls near the small cover without changing the cover motion. */
internal fun immersiveFullControlsAlpha(progress: Float): Float =
    referenceCardSmoothPhase(progress, .105f, .205f)

/** Height-constrained or unjoined mirrors retain the complete original player path. */
internal fun PlayerCoverTarget.hasJoinedMirrors(): Boolean {
    val top = topExtensionBounds ?: return false
    val bottom = bottomExtensionBounds ?: return false
    return top.validCoverRect() && bottom.validCoverRect() &&
        listOf(top, bottom).all { abs(it.left - bounds.left) <= 1f && abs(it.right - bounds.right) <= 1f } &&
        abs(top.bottom - bounds.top) <= 1f && abs(bottom.top - bounds.bottom) <= 1f
}

/** Attach prepared reflections to the current image; retain the measured optical endpoint. */
internal fun playerMirrorBounds(clear: Rect, targetClear: Rect, mirror: Rect, progress: Float, top: Boolean): Rect {
    val scale = clear.width / targetClear.width
    val p = progress.coerceIn(0f, 1f)
    val left = clear.left + (mirror.left - targetClear.left) * scale * p
    val width = clear.width + (mirror.width - targetClear.width) * scale * p
    val height = mirror.height * scale
    val start = if (top) clear.top - height + (mirror.bottom - targetClear.top) * scale * p
        else clear.bottom + (mirror.top - targetClear.bottom) * scale * p
    return Rect(left, start, left + width, start + height)
}

internal val LocalPlayerCoverPresentation = staticCompositionLocalOf<PlayerCoverPresentation?> { null }
internal val LocalPlayerCoverTargetReporter = staticCompositionLocalOf<((String?, Boolean, PlayerCoverTarget?) -> Unit)?> { null }
internal val PlayerCoverBoundsKey = SemanticsPropertyKey<Rect>("PlayerCoverPaintBounds")
internal val PlayerCoverSourceBoundsKey = SemanticsPropertyKey<Rect>("PlayerCoverSourceBounds")
internal val PlayerCoverCornerRadiiKey = SemanticsPropertyKey<List<Float>>("PlayerCoverCornerRadii")
internal val PlayerCoverTargetBoundsKey = SemanticsPropertyKey<Rect>("PlayerCoverTargetBounds")
internal val PlayerCoverProgressKey = SemanticsPropertyKey<Float>("PlayerCoverProgress")
internal val PlayerCoverUriKey = SemanticsPropertyKey<String>("PlayerCoverUri")
internal val PlayerCoverSharpHiddenKey = SemanticsPropertyKey<Boolean>("PlayerCoverSharpHidden")
internal val PlayerCoverOriginKey = SemanticsPropertyKey<String>("PlayerCoverOrigin")
internal val PlayerCoverDecisionKey = SemanticsPropertyKey<String>("PlayerCoverDecision")
internal val PlayerCoverSourcePreparedKey = SemanticsPropertyKey<Boolean>("PlayerCoverSourcePrepared")

/** Behind controls. Native coordinates remain in the untransformed player host. */
@Composable
internal fun PlayerCoverCanvas(presentation: PlayerCoverPresentation, applyTint: Boolean = true) {
    val pixels = presentation.pixels ?: return
    if (!presentation.active.value) return
    val imagePaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val maskPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    } }
    val decorationPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val preserveImageAlpha = remember { PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP) }
    val borderPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE } }
    val clipPath = remember { Path() }
    val nativeRect = remember { RectF() }
    fun pose(radius: Float): PlayerCoverPose? = presentation.pose(radius)
    Canvas(Modifier.fillMaxSize().graphicsLayer {
        val parent = presentation.parentOffset()
        translationX = -parent.x
        translationY = -parent.y
    }.testTag("player_cover_transition").semantics {
        // The Canvas fills the host; this property reports the rect actually used by its painter.
        pose(0f)?.let { this[PlayerCoverBoundsKey] = it.bounds }
        this[PlayerCoverSourceBoundsKey] = presentation.transition.source.boundsInRoot.translate(-presentation.hostOrigin)
        presentation.renderTarget()?.let { this[PlayerCoverTargetBoundsKey] = it.bounds }
        this[PlayerCoverProgressKey] = presentation.progress()
        presentation.uri?.let { this[PlayerCoverUriKey] = it }
    }) {
        val target = presentation.renderTarget() ?: return@Canvas
        val p = presentation.progress().coerceIn(0f, 1f)
        val current = pose(13.dp.toPx()) ?: return@Canvas
        val bounds = current.bounds
        val window = current.sourceWindow
        val scale = bounds.width / window.width
        nativeRect.set(bounds.left, bounds.top, bounds.right, bounds.bottom)
        clipPath.reset()
        clipPath.addRoundRect(nativeRect, current.radius, current.radius, Path.Direction.CW)
        drawIntoCanvas { composeCanvas ->
            val canvas = composeCanvas.nativeCanvas
            val reveal = ((p - .08f) / .68f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
            fun reflection(bitmap: Bitmap?, measured: Rect?, top: Boolean) {
                if (bitmap == null || bitmap.isRecycled || measured == null || reveal <= 0f) return
                val mirror = playerMirrorBounds(bounds, target.bounds, measured, p, top)
                val destination = RectF(mirror.left, mirror.top, mirror.right, mirror.bottom)
                val layer = if (applyTint) canvas.saveLayer(destination, null) else canvas.save()
                decorationPaint.shader = null
                decorationPaint.xfermode = null
                decorationPaint.alpha = (reveal * 255f).roundToInt()
                canvas.drawBitmap(bitmap, null, destination, decorationPaint)
                if (applyTint && target.tint.size > 1) {
                    decorationPaint.alpha = (p * 255f).roundToInt()
                    decorationPaint.xfermode = preserveImageAlpha
                    decorationPaint.shader = LinearGradient(0f, 0f, 0f, target.hostSize.height,
                        target.tint.map { it.color.toArgb() }.toIntArray(),
                        target.tint.map { it.fraction }.toFloatArray(), Shader.TileMode.CLAMP)
                    canvas.drawRect(destination, decorationPaint)
                }
                decorationPaint.shader = null
                decorationPaint.xfermode = null
                decorationPaint.alpha = 255
                canvas.restoreToCount(layer)
            }
            reflection(pixels.topExtension, target.topExtensionBounds, true)
            reflection(pixels.bottomExtension, target.bottomExtensionBounds, false)
            if (pixels.bitmap.isRecycled) return@drawIntoCanvas
            val outer = canvas.save()
            canvas.clipPath(clipPath)
            val hasFeather = pixels.topEdgeFeather > .01f || pixels.bottomEdgeFeather > .01f
            val imageLayer = if (hasFeather) canvas.saveLayer(nativeRect, null) else canvas.save()
            val imageTransform = canvas.save()
            canvas.translate(bounds.left - window.left * scale, bounds.top - window.top * scale)
            canvas.scale(scale, scale)
            canvas.drawBitmap(pixels.bitmap, 0f, 0f, imagePaint)
            if (hasFeather) {
                // Match the original square Image's mask, including Fit letterbox offsets.
                val originalScale = target.bounds.height / pixels.bitmap.height
                val maskStart = (target.container.top - target.bounds.top) / originalScale
                val maskEnd = (target.container.bottom - target.bounds.top) / originalScale
                val top = pixels.topEdgeFeather * p
                val bottom = pixels.bottomEdgeFeather * p
                maskPaint.shader = LinearGradient(0f, maskStart, 0f, maskEnd,
                    intArrayOf(Color.White.copy(alpha = 1f - top * .96f).toArgb(),
                        Color.White.copy(alpha = 1f - top * .45f).toArgb(), Color.White.toArgb(),
                        Color.White.toArgb(), Color.White.copy(alpha = 1f - bottom * .45f).toArgb(),
                        Color.White.copy(alpha = 1f - bottom * .96f).toArgb()),
                    floatArrayOf(0f, .018f, .04f, .95f, .98f, 1f), Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, pixels.bitmap.width.toFloat(), pixels.bitmap.height.toFloat(), maskPaint)
            }
            canvas.restoreToCount(imageTransform)
            val edges = canvas.save()
            canvas.translate(bounds.left - window.left * scale, bounds.top - window.top * scale)
            canvas.scale(scale, scale)
            decorationPaint.shader = null
            decorationPaint.alpha = (p * 255f).roundToInt()
            val imageWidth = pixels.bitmap.width.toFloat()
            val fullScale = target.bounds.width / imageWidth
            fun edgeInSourceSpace(rect: Rect) = RectF((rect.left - target.bounds.left) / fullScale,
                (rect.top - target.bounds.top) / fullScale, (rect.right - target.bounds.left) / fullScale,
                (rect.bottom - target.bounds.top) / fullScale)
            pixels.topTransition?.takeUnless { it.isRecycled }?.let { edge ->
                target.topTransitionBounds?.let { rect ->
                    canvas.drawBitmap(edge, null, edgeInSourceSpace(rect), decorationPaint)
                }
            }
            pixels.bottomTransition?.takeUnless { it.isRecycled }?.let { edge ->
                target.bottomTransitionBounds?.let { rect ->
                    canvas.drawBitmap(edge, null, edgeInSourceSpace(rect), decorationPaint)
                }
            }
            canvas.restoreToCount(edges)
            if (applyTint && target.tint.size > 1) {
                decorationPaint.alpha = (p * 255f).roundToInt()
                // The body beneath already has this wash. Tint the masked image and its
                // inner bands without filling their transparent pixels a second time.
                decorationPaint.xfermode = if (hasFeather) preserveImageAlpha else null
                decorationPaint.shader = LinearGradient(0f, 0f, 0f, target.hostSize.height,
                    target.tint.map { it.color.toArgb() }.toIntArray(),
                    target.tint.map { it.fraction }.toFloatArray(), Shader.TileMode.CLAMP)
                canvas.drawRect(nativeRect, decorationPaint)
                decorationPaint.shader = null
                decorationPaint.xfermode = null
            }
            canvas.restoreToCount(imageLayer)
            canvas.restoreToCount(outer)
            // Mini's existing inset white rim dissolves into the borderless full clear image.
            val rimFraction = (current.radius / 13.dp.toPx()).coerceIn(0f, 1f)
            val stroke = .75.dp.toPx() * rimFraction
            if (stroke > .01f) {
                borderPaint.color = Color.White.copy(alpha = .26f * rimFraction).toArgb()
                borderPaint.strokeWidth = stroke
                nativeRect.inset(stroke * .5f, stroke * .5f)
                val radius = (current.radius - stroke * .5f).coerceAtLeast(0f)
                canvas.drawRoundRect(nativeRect, radius, radius, borderPaint)
            }
        }
    }
}
