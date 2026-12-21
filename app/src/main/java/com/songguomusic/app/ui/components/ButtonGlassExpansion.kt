/*
 * Live-shell adaptation of Glass Island Android demo 1.4.0, Apache-2.0.
 * See app/src/main/assets/licenses/Glass-Island-1.4-SONG-chrome-Apache-2.0.txt.
 * SONG keeps its existing clocks, input handoffs and business content.
 */
package com.songguomusic.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.SettingsLiquidLight
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.referenceCardMorphRadius
import com.songguomusic.app.ui.motion.trackSurfaceSource
import com.songguomusic.app.ui.motion.referenceCardSourceIdentity
import com.songguomusic.app.ui.motion.anchoredSearchCardBounds
import com.songguomusic.app.ui.motion.anchoredSearchGlassFlow
import com.songguomusic.app.ui.motion.anchoredSearchLowerCorner
import com.songguomusic.app.ui.motion.referenceCardMorphFrame
import com.songguomusic.app.ui.motion.elasticCapsuleMenuBounds
import com.songguomusic.app.ui.motion.referencePanelMorphFrame
import com.songguomusic.app.ui.motion.referencePanelBodyOffset
import com.songguomusic.app.ui.motion.referencePanelOpticalThickness
import com.songguomusic.app.ui.motion.referenceCardOpticalThickness
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import android.os.Build
import com.songguomusic.app.ui.motion.SourceReturnHandoff
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** A single source-bound outline for opening, reversal and predictive Back. */
@Composable
internal fun rememberButtonGlassExpansion(
    panel: GlassPanelMotion,
    enabled: Boolean,
    light: SettingsLiquidLight = LocalSurfaceSource.current.settingsLiquidLight,
    profile: ButtonGlassExpansionProfile = ButtonGlassExpansionProfile.DEFAULT,
    expandedElevationDp: Float = 18f,
    poseProvider: (() -> ButtonGlassPose?)? = null,
    sourceIdentityEnabled: Boolean = true,
    keepOpenerVisible: Boolean = false,
    elasticCapsule: Boolean = false,
): ButtonGlassExpansion? {
    if (!enabled || !LocalSongMotion.current.spatialMotionEnabled) return null
    val density = LocalDensity.current
    val radius = with(density) { 30.dp.toPx() }
    val sourceShadow = panel.parentHandoff?.sourceShadowElevationDp
    val sourceOptical = panel.parentHandoff?.sourceOpticalProgress
    DisposableEffect(panel, light, poseProvider) {
        light.bind(panel) { poseProvider?.invoke()?.takeIf { it.valid() }?.opticalProgress ?: panel.visualProgress }
        onDispose { light.unbind(panel) }
    }
    return remember(panel, radius, density.density, profile, expandedElevationDp, poseProvider,
        sourceIdentityEnabled, keepOpenerVisible, sourceShadow, sourceOptical, elasticCapsule) {
        panel.referenceCardMotion = true
        ButtonGlassExpansion(panel, radius, density.density, profile, expandedElevationDp,
            poseProvider, sourceIdentityEnabled, sourceShadow, sourceOptical, keepOpenerVisible, elasticCapsule)
    }
}

/**
 * The animation owner supplies presentation values. This renderer has no clock
 * or visibility lifecycle of its own, and can also serve an inline dropdown.
 * Its background follows the live size while the final body keeps native text
 * metrics centered behind the moving outline.
 */
internal class ButtonGlassExpansion(
    private val progress: () -> Float,
    private val anchor: () -> SurfaceAnchor?,
    private val markDrawn: () -> Unit,
    private val radius: Float,
    private val density: Float,
    private val profile: ButtonGlassExpansionProfile = ButtonGlassExpansionProfile.DEFAULT,
    private val expandedElevationDp: Float = 18f,
    private val velocity: () -> Float = { 0f },
    private val returnHandoff: SourceReturnHandoff = SourceReturnHandoff(),
    private val poseProvider: (() -> ButtonGlassPose?)? = null,
    private val sourceIdentityEnabled: Boolean = true,
    private val suppressSourceGlass: Boolean = false,
    private val preserveSourceCorners: Boolean = false,
    private val elasticCapsule: Boolean = false,
    private val elasticBottomDocked: Boolean = false,
    private val sourceShadowElevationDp: Float? = null,
    private val sourceOpticalProgress: Float? = null,
    val alignCarrierToOutline: Boolean = false,
    val rimSoftening: (() -> Float)? = null,
    val accountFusionEnabled: Boolean = false,
    private val waitForPose: Boolean = false,
    private val onDestinationChanged: ((Rect) -> Unit)? = null,
    private val blendCompleteSource: Boolean = false,
    private val elasticSearchOutline: Boolean = false,
    private val softCapsuleContentFade: Boolean = false,
) {
    val refractionScaleAtPose: (() -> Float)? = if (elasticSearchOutline) {
        { 1f + .20f * anchoredSearchGlassFlow(currentProgress()) }
    } else null

    constructor(
        panel: GlassPanelMotion,
        radius: Float,
        density: Float,
        profile: ButtonGlassExpansionProfile = ButtonGlassExpansionProfile.DEFAULT,
        expandedElevationDp: Float = 18f,
        poseProvider: (() -> ButtonGlassPose?)? = null,
        sourceIdentityEnabled: Boolean = true,
        sourceShadowElevationDp: Float? = null,
        sourceOpticalProgress: Float? = null,
        keepOpenerVisible: Boolean = false,
        elasticCapsule: Boolean = false,
    ) : this({ panel.visualProgress }, { panel.anchor }, { panel.drawStart.markDrawn() },
        radius, density, profile, expandedElevationDp, { panel.visualVelocity }, panel.sourceReturnHandoff,
        poseProvider, sourceIdentityEnabled = sourceIdentityEnabled && !keepOpenerVisible,
        suppressSourceGlass = keepOpenerVisible, preserveSourceCorners = keepOpenerVisible,
        elasticCapsule = elasticCapsule, alignCarrierToOutline = elasticCapsule,
        sourceShadowElevationDp = sourceShadowElevationDp,
        sourceOpticalProgress = sourceOpticalProgress)

    private var topLeft by mutableStateOf(Offset.Zero)
    private var finalSize by mutableStateOf(Size.Zero)
    private var placementOwnsDestination by mutableStateOf(false)
    // The owner may assemble a pose from several animated components. Cache one
    // snapshot result for the clip, optics, allocation and input readers alike.
    private fun suppressEmbeddedSource(): Boolean = suppressSourceGlass || anchor()?.embeddedIcon == true

    private val providedPresentation by derivedStateOf(structuralEqualityPolicy()) {
        poseProvider?.invoke()?.takeIf { it.valid() }?.let { pose ->
            if (suppressEmbeddedSource()) pose.withEmbeddedSourceContour() else pose
        }
    }

    private fun ButtonGlassPose.withEmbeddedSourceContour(): ButtonGlassPose {
        val source = anchor()
        val shape = accountFusion
        if (!accountFusionEnabled || source == null || shape == null) return copy(accountFusion = null)

        val p = opticalProgress
        val shoulder = referenceCardSmoothPhase(p, .07f, .24f) *
            (1f - referenceCardSmoothPhase(p, .66f, .94f))
        val tipRadius = minOf(shape.sourceRadius * .67f,
            source.bounds.size.minDimension * .24f, bounds.size.minDimension * .27f) * shoulder
        if (tipRadius <= .001f) return copy(accountFusion = null)

        // The tip extends from the moving body toward the glyph. It always
        // overlaps that body and never draws the entire hit area as a source disc.
        val bodyRadius = embeddedSourceRadius(bounds, cornerRadiusPx, p)
        val tip = connectedDisc(bounds, bodyRadius, source.center, tipRadius, outsideFraction = .10f)
        val contour = AccountCardFusion(bounds, bodyRadius, tip, tipRadius, minOf(shape.smoothness, tipRadius * 1.85f))
        return copy(cornerRadiusPx = bodyRadius, accountFusion = contour)
    }
    private val carrierFusion by derivedStateOf(structuralEqualityPolicy()) {
        providedPose()?.accountFusion?.let { it.translate(-it.bounds.topLeft) }
    }
    private val contentLens = if (profile.foregroundLens) ReferenceCardContentOptics() else null
    private val travelContentBlur: Array<RenderEffect?> get() = sharedTravelContentBlur(density)
    // These reference cards' measured endpoints are known before the carrier is laid
    // out. Observe its raster allocation, rather than every presentation value,
    // during measure; exact live geometry remains a placement/draw dependency.
    private val referenceCarrierAllocation by derivedStateOf(structuralEqualityPolicy()) {
        val live = carrierLiveSize(finalSize)
        IntSize(carrierAllocation(live.width, 256), carrierAllocation(live.height, 256))
    }

    /** The measured endpoint is supplied before a moving RenderNode is transformed. */
    fun updateDestination(destination: Rect) {
        if (!destination.valid()) return
        placementOwnsDestination = true
        recordDestination(destination)
    }

    private fun recordDestination(destination: Rect) {
        if (topLeft == destination.topLeft && finalSize == destination.size) return
        topLeft = destination.topLeft
        finalSize = destination.size
        onDestinationChanged?.invoke(destination)
    }

    /** Exact screen-space painted bounds, also used by the existing input handoff. */
    fun paintedBoundsInScreen(): Rect? {
        if (returnHandoff.sourceOwnsPixels) return Rect.Zero
        if (!ready() || finalSize.width <= 0f || finalSize.height <= 0f) return null
        val p = currentProgress()
        val source = anchor()
        if (shellAlpha(p, source != null) <= .001f) return Rect.Zero
        val destination = Rect(topLeft, finalSize)
        return liveBounds(destination, p)
    }

    /** Capture before cancelling a clock; destination layout changes do not rebase this pose. */
    fun paintedPoseInScreen(): ButtonGlassPose? {
        if (returnHandoff.sourceOwnsPixels || !ready() || !Rect(topLeft, finalSize).valid()) return null
        providedPose()?.let { pose ->
            return pose.copy(
                cornerRadiusPx = liveRadius(pose.bounds, pose.opticalProgress),
                elevationPx = pose.elevationPx.coerceAtLeast(0f),
                opticalProgress = pose.opticalProgress.coerceIn(0f, 1f),
                shellAlpha = shellAlpha(pose.opticalProgress, anchor() != null),
                contentAlpha = pose.contentAlpha.coerceIn(0f, 1f),
            )
        }
        val p = currentProgress()
        val bounds = liveBounds(Rect(topLeft, finalSize), p)
        return ButtonGlassPose(bounds, liveRadius(bounds, p), elevationPx(p), p,
            currentVelocity(), shellAlpha(p, anchor() != null), contentAlpha(p))
    }

    private fun ready(): Boolean = profile.canStart(placementOwnsDestination) &&
        (!waitForPose || providedPose() != null)
    private fun providedPose(): ButtonGlassPose? = providedPresentation
    private fun currentProgress(): Float = (providedPose()?.opticalProgress ?: progress())
        .let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
    private fun currentVelocity(): Float = providedPose()?.opticalVelocity ?: velocity()
    private fun shellAlpha(p: Float, hasSource: Boolean): Float {
        val alpha = providedPose()?.shellAlpha?.coerceIn(0f, 1f) ?: profile.shellAlpha(p, hasSource)
        // A glyph-only source has no independent glass at the ends of travel.
        return if (suppressEmbeddedSource()) alpha * referenceCardSmoothPhase(p, .025f, .14f) else alpha
    }
    private fun contentAlpha(p: Float): Float =
        providedPose()?.contentAlpha?.coerceIn(0f, 1f) ?: if (softCapsuleContentFade) {
            referenceCardSmoothPhase(p, .48f, .90f)
        } else {
            profile.contentAlpha(p)
        }
    private fun elevationPx(p: Float): Float {
        providedPose()?.let { return it.elevationPx.coerceAtLeast(0f) }
        val embedded = suppressEmbeddedSource()
        val sourceElevation = if (embedded) 0f else sourceShadowElevationDp?.takeIf { it.isFinite() }
        val elevation = if (sourceElevation == null) profile.shadowElevationDp(p, expandedElevationDp) else {
            val start = sourceElevation.coerceAtLeast(0f)
            val end = (expandedElevationDp.takeIf { it.isFinite() } ?: 0f).coerceAtLeast(0f)
            start + (end - start) * referenceCardSmoothPhase(p)
        }
        return elevation * density
    }
    fun visualProgress(): Float = currentProgress()
    fun detailDiffusionProgress(): Float = buttonCardDiffusionProgress(currentProgress(), sourceOpticalProgress)
    fun contentRevealAlpha(): Float = contentAlpha(currentProgress())
    fun sourceAppearanceDark(): Boolean? = anchor()?.visual?.fixedGlassDark
    fun accountFusionInCarrier(): AccountCardFusion? = carrierFusion
    fun sourceHasReturned(): Boolean = returnHandoff.sourceOwnsPixels
    suspend fun finishSourceReturn() = returnHandoff.handBack()
    fun reclaimSource() = returnHandoff.reclaim()
    fun usesMenuOptics(): Boolean = !profile.panelGeometry
    /** Continue the actual source card's material before joining this card's optical path. */
    fun materialProgress(): Float {
        val p = currentProgress()
        val source = sourceOpticalProgress?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: return p
        val join = referenceCardSmoothPhase(p, 0f, .6f)
        return source + (p - source) * join
    }
    fun opticalThickness(): Float = if (usesMenuOptics()) referenceCardOpticalThickness(materialProgress())
        else referencePanelOpticalThickness(currentProgress(), currentVelocity())

    private fun liveBounds(destination: Rect, p: Float): Rect = providedPose()?.shellBounds ?: anchor()?.let { source ->
        when {
            elasticSearchOutline -> anchoredSearchCardBounds(source, destination, progress(), density)
            elasticCapsule -> elasticCapsuleMenuBounds(source.bounds, destination, progress(), density,
                bottomDocked = elasticBottomDocked, allowNegativeOvertravel = !softCapsuleContentFade)
            profile.panelGeometry -> referencePanelMorphFrame(source, destination, p, radius).bounds
            else -> referenceCardMorphFrame(source, destination, p, radius, density).bounds
        }
    } ?: destination

    private fun liveRadius(bounds: Rect, p: Float): Float {
        val bodyRadius = geometryRadius(bounds, p)
        return if (suppressEmbeddedSource()) embeddedSourceRadius(bounds, bodyRadius, p) else bodyRadius
    }

    private fun embeddedSourceRadius(bounds: Rect, bodyRadius: Float, p: Float): Float {
        val shortSide = bounds.size.minDimension
        if (shortSide <= 0f) return bodyRadius
        // The old half-radius also shows up as a circular cap just before the
        // outline becomes square. Keep the moving card's flat edges through that phase.
        val moving = 1f - referenceCardSmoothPhase(p, .46f, .88f)
        return minOf(bodyRadius, shortSide * (.5f - .18f * moving))
    }

    private fun geometryRadius(bounds: Rect, p: Float): Float {
        providedPose()?.let { return it.cornerRadiusPx.coerceIn(0f, bounds.size.minDimension / 2f) }
        if (preserveSourceCorners) {
            val sourceRadius = anchor()?.radius?.takeIf { it.isFinite() && it >= 0f }
            if (sourceRadius != null) {
                val phase = com.songguomusic.app.ui.motion.referenceCardSmoothPhase(p)
                return (sourceRadius + (radius - sourceRadius) * phase)
                    .coerceIn(0f, bounds.size.minDimension / 2f)
            }
        }
        return if (profile.panelGeometry)
            profile.panelCornerRadius(anchor()?.radius, anchor()?.bounds?.size?.minDimension ?: bounds.size.minDimension,
                bounds.size.minDimension, radius, p)
        else {
            val base = referenceCardMorphRadius(bounds.size, p, density, expandedRadiusDp = radius / density)
            val continued = anchor()?.takeIf { it.continuousPanel || profile == ButtonGlassExpansionProfile.PLAYBACK_BAR }
            if (continued == null) base else {
                val sourceHalf = continued.bounds.size.minDimension / 2f
                val remaining = 1f - com.songguomusic.app.ui.motion.referenceCardSmoothPhase(p, 0f, .35f)
                (base + (continued.radius - sourceHalf) * remaining)
                    .coerceIn(0f, bounds.size.minDimension / 2f)
            }
        }
    }

    private fun centeredClip(live: Rect, canvasSize: Size): Rect = Rect(
        (canvasSize.width - live.width) / 2f, (canvasSize.height - live.height) / 2f,
        (canvasSize.width + live.width) / 2f, (canvasSize.height + live.height) / 2f,
    )

    private fun shellOutline(bounds: Rect, live: Rect, p: Float): Outline.Rounded {
        val radius = liveRadius(live, p)
        val top = CornerRadius(radius)
        if (!elasticSearchOutline) return Outline.Rounded(RoundRect(bounds, top))
        val bottom = CornerRadius(anchoredSearchLowerCorner(radius, live.height, live.width, p, density))
        return Outline.Rounded(RoundRect(bounds, top, top, bottom, bottom))
    }

    private fun outline(live: Rect, canvasSize: Size, p: Float): Outline =
        shellOutline(centeredClip(live, canvasSize), live, p)

    /**
     * Native-scale final content is clipped by one moving outline. A separate
     * outer layer owns the continuous platform shadow, so the clip cannot cut
     * it or hand off to a different shadow at the source endpoint.
     */
    @Composable
    fun motionModifier(trackSource: Boolean = true): Modifier = Modifier.onGloballyPositioned {
        if (!placementOwnsDestination) {
            val destination = Rect(it.localToScreen(Offset.Zero),
                Size(it.size.width.toFloat(), it.size.height.toFloat()))
            if (destination.valid()) recordDestination(destination)
        }
    }.drawWithContent {
        // This flag and the source consumer release change in the same Snapshot.
        // Keep the owner mounted until the real source has drawn again; disposal
        // must never be the operation which first restores the source pixels.
        if (!returnHandoff.sourceOwnsPixels) drawContent()
        if (ready()) markDrawn()
    }.graphicsLayer {
        val p = currentProgress()
        val source = anchor()
        val destination = Rect(topLeft, size)
        val live = liveBounds(destination, p)
        alpha = if (ready()) shellAlpha(p, source != null) else 0f
        transformOrigin = TransformOrigin.Center
        translationX = live.center.x - destination.center.x
        translationY = live.center.y - destination.center.y
        scaleX = 1f
        scaleY = 1f
        clip = false
        renderEffect = null
        val movingOutline = carrierFusion?.outline(centeredClip(live, size).topLeft)
            ?: outline(live, size, p)
        shape = StaticOutlineShape(movingOutline)
        shadowElevation = elevationPx(p)
        // Keep the same renderer and neutral shadow at both endpoints.
        ambientShadowColor = Color.Black.copy(alpha = .22f)
        spotShadowColor = Color.Black.copy(alpha = .22f)
    }.then(if (blendCompleteSource) sourceIdentity() else Modifier).graphicsLayer {
        val p = currentProgress()
        val destination = Rect(topLeft, size)
        val live = liveBounds(destination, p)
        // Source pixels and pointer ownership return together. The retained node
        // may await a draw acknowledgement, but must not shield the visible source.
        val movingOutline = when {
            returnHandoff.sourceOwnsPixels -> Outline.Rectangle(Rect.Zero)
            carrierFusion != null -> Outline.Rectangle(centeredClip(live, size))
            else -> outline(live, size, p)
        }
        shape = StaticOutlineShape(movingOutline)
        clip = true
    }.then(if (!blendCompleteSource) sourceIdentity() else Modifier)
        .then(if (trackSource) Modifier.trackSurfaceSource() else Modifier)

    @Composable
    private fun sourceIdentity(): Modifier =
        if (sourceIdentityEnabled) Modifier.referenceCardSourceIdentity({ currentProgress() },
            { anchor()?.takeUnless { it.embeddedIcon } },
            { paintedBoundsInScreen() }, { Rect(topLeft, finalSize) }, returnHandoff,
            ready = { ready() }, sampledPose = if (accountFusionEnabled) ({ providedPose() }) else null,
            blendCompleteSource = blendCompleteSource)
        else Modifier

    /** Only the empty glass carrier is measured to the shell's true live dimensions. */
    fun carrierModifier(): Modifier = Modifier.layout { measurable, constraints ->
        // Menus ask their content for intrinsic width. A decorative match-parent
        // backdrop contributes no extent to that query; Infinity is not a surface size.
        if (!constraints.hasBoundedWidth || !constraints.hasBoundedHeight) {
            val child = measurable.measure(Constraints.fixed(1, 1))
            return@layout layout(1, 1) { child.place(0, 0) }
        }
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val destinationSize = IntSize(width, height)
        val referenceAllocation = carrierAllocationFor(destinationSize, Build.VERSION.SDK_INT)
        if (referenceAllocation != null) {
            val lens = measurable.measure(Constraints.fixed(referenceAllocation.width, referenceAllocation.height))
            return@layout layout(width, height) {
                // This read belongs to placement. A same-bucket progress change
                // moves the true optical origin without remeasuring the carrier.
                val offset = carrierPlacementFor(destinationSize)
                lens.place(offset.x, offset.y)
            }
        }
        val live = carrierLiveSize(Size(width.toFloat(), height.toFloat()))
        val bucket = if (Build.VERSION.SDK_INT >= 33) 256 else 1
        val lens = measurable.measure(Constraints.fixed(carrierAllocation(live.width, bucket), carrierAllocation(live.height, bucket)))
        layout(width, height) {
            val offset = if (alignCarrierToOutline) carrierPlacementFor(destinationSize)
                else IntOffset((width - live.width) / 2, (height - live.height) / 2)
            lens.place(offset.x, offset.y)
        }
    }

    /** Null retains the existing measure path until the actual endpoint agrees. */
    internal fun carrierAllocationFor(destinationSize: IntSize, apiLevel: Int): IntSize? {
        if ((profile != ButtonGlassExpansionProfile.PLAYBACK_BAR && profile != ButtonGlassExpansionProfile.POPOVER) ||
            apiLevel < 33 || !placementOwnsDestination ||
            finalSize.width != destinationSize.width.toFloat() || finalSize.height != destinationSize.height.toFloat()) return null
        return referenceCarrierAllocation
    }

    internal fun carrierPlacementFor(destinationSize: IntSize): IntOffset {
        if (alignCarrierToOutline) {
            val origin = alignedCarrierOrigin(destinationSize)
            return IntOffset(floor(origin.x).toInt(), floor(origin.y).toInt())
        }
        val live = carrierLiveSize(Size(destinationSize.width.toFloat(), destinationSize.height.toFloat()))
        return IntOffset((destinationSize.width - live.width) / 2, (destinationSize.height - live.height) / 2)
    }

    private fun alignedCarrierOrigin(destinationSize: IntSize): Offset {
        val canvasSize = Size(destinationSize.width.toFloat(), destinationSize.height.toFloat())
        return centeredClip(liveBounds(Rect(topLeft, canvasSize), currentProgress()), canvasSize).topLeft
    }

    // The lens is placed on integer pixels. Shift its optical field and mask by
    // the remaining fraction so they land on the same outline without a new layer.
    fun carrierOpticalOffset(): Offset {
        val size = IntSize(finalSize.width.roundToInt(), finalSize.height.roundToInt())
        return fractionalPart(alignedCarrierOrigin(size))
    }

    private fun fractionalPart(position: Offset): Offset =
        Offset(position.x - floor(position.x), position.y - floor(position.y))

    private fun carrierLiveSize(destinationSize: Size): IntSize {
        val destination = Rect(topLeft, destinationSize)
        val live = liveBounds(destination, currentProgress())
        if (alignCarrierToOutline) {
            val offset = fractionalPart(centeredClip(live, destinationSize).topLeft)
            return IntSize(ceil(live.width + offset.x).toInt().coerceAtLeast(1),
                ceil(live.height + offset.y).toInt().coerceAtLeast(1))
        }
        return IntSize(live.width.roundToInt().coerceAtLeast(1), live.height.roundToInt().coerceAtLeast(1))
    }

    private fun carrierAllocation(value: Int, bucket: Int): Int = ((value + bucket - 1) / bucket) * bucket

    /** The optical contour is expressed in the live carrier, never final text coordinates. */
    fun carrierShape(): Shape = object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
            if (Build.VERSION.SDK_INT < 31) {
                carrierFusion?.let {
                    return it.outline(if (alignCarrierToOutline) carrierOpticalOffset() else Offset.Zero)
                }
            }
            val p = currentProgress()
            return shellOutline(Rect(Offset.Zero, size), Rect(Offset.Zero, opticalSize()), p)
        }
    }

    /** Exact optical geometry stays continuous while only allocation is bucketed. */
    fun opticalSize(): Size {
        val destination = Rect(topLeft, finalSize)
        return liveBounds(destination, currentProgress()).size
    }

    fun carrierCornerRadiusDp(): Float {
        if (finalSize.width <= 0f || finalSize.height <= 0f) return 0f
        val destination = Rect(topLeft, finalSize)
        val p = currentProgress()
        val live = liveBounds(destination, p)
        return liveRadius(live, p) / density
    }

    /** Native layout is measured once. A sampled popover may scale its already laid-out body. */
    fun contentModifier(
        revealContent: Boolean = true,
        preserveContentOrigin: Boolean = false,
        refractContent: Boolean = true,
    ): Modifier = Modifier.graphicsLayer {
        val p = currentProgress()
        val destination = Rect(topLeft, size)
        val live = liveBounds(destination, p)
        val sampled = providedPose()?.takeIf { it.accountContentScale != null }
        // A separately replayed source identity is already visible. Its sibling
        // rows own their reveal while this layer supplies their optical plane.
        alpha = if (revealContent) contentAlpha(p) else 1f
        // A top-anchored field must not inherit the full card's center translation
        // when the IME changes its results viewport. The optical shell still morphs.
        val offset = when {
            sampled != null -> sampled.bounds.center - live.center
            profile.panelGeometry || preserveContentOrigin -> referencePanelBodyOffset(destination, live)
            else -> Offset.Zero
        }
        translationX = offset.x
        translationY = offset.y
        val bodyScale = sampled?.accountContentScale?.coerceAtLeast(.001f)
            ?: if (softCapsuleContentFade) (0.84f + 0.16f * referenceCardSmoothPhase(p, .40f, 1f)) else 1f
        scaleX = bodyScale
        scaleY = bodyScale
        if (sampled != null) {
            // The inner layer clips its ink to the body; the outer lens also has a button lobe.
            val bodyWidth = sampled.bounds.width / bodyScale
            val bodyHeight = sampled.bounds.height / bodyScale
            val topLeft = Offset((size.width - bodyWidth) / 2f, (size.height - bodyHeight) / 2f)
            val aperture = Rect(topLeft, Size(bodyWidth, bodyHeight))
            val contentRadius = if (suppressEmbeddedSource()) liveRadius(sampled.bounds, p) else sampled.cornerRadiusPx
            val corners = CornerRadius(contentRadius / bodyScale)
            shape = StaticOutlineShape(Outline.Rounded(RoundRect(aperture, corners)))
            clip = true
            val blur = sampled.accountContentBlur?.coerceIn(0f, 1f) ?: 0f
            renderEffect = if (blur > 0f)
                travelContentBlur[(blur * travelContentBlur.lastIndex).roundToInt()] else null
        } else {
            shape = RectangleShape
            clip = false
            val softBlur = if (softCapsuleContentFade && Build.VERSION.SDK_INT >= 31) {
                ((1f - referenceCardSmoothPhase(p, .48f, .94f)) * .45f).coerceIn(0f, 1f)
            } else 0f
            renderEffect = when {
                softBlur > 0.01f -> travelContentBlur[(softBlur * travelContentBlur.lastIndex).roundToInt()]
                refractContent -> contentLens?.effect(live.size, liveRadius(live, p),
                    Offset((live.width - size.width) / 2f, (live.height - size.height) / 2f) + offset, p, density)
                else -> null
            }
        }
    }

    private fun Rect.valid(): Boolean = width > 0f && height > 0f &&
        left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()
}

private class StaticOutlineShape(private val precomputed: Outline) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = precomputed
}

private val sharedTravelBlurByDensity = HashMap<Int, Array<RenderEffect?>>(4)

internal fun sharedTravelContentBlur(density: Float): Array<RenderEffect?> {
    val key = density.toRawBits()
    sharedTravelBlurByDensity[key]?.let { return it }
    return Array<RenderEffect?>(17) { level ->
        if (level == 0) null else {
            val radius = level * .5f * density
            BlurEffect(radius, radius, TileMode.Decal)
        }
    }.also { sharedTravelBlurByDensity[key] = it }
}
