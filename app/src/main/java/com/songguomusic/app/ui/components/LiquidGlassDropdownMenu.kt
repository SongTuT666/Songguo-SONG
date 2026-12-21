package com.songguomusic.app.ui.components

import android.os.Build
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.motion.cardSurfaceSpec
import com.songguomusic.app.ui.motion.SurfaceSourceRole
import com.songguomusic.app.ui.motion.sourceSurfaceMotion
import com.songguomusic.app.ui.motion.rememberSurfaceOpener
import com.songguomusic.app.ui.motion.trackSurfaceSource
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.LocalRetainedPlayerMenuHandoff
import com.songguomusic.app.ui.motion.SurfaceHandoff
import com.songguomusic.app.ui.motion.SurfaceDrawStart
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.PageMenuSnapshot
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.SongRowGlyphTravel
import com.songguomusic.app.ui.motion.OwnerInlineMenuSlot
import com.songguomusic.app.ui.motion.LocalForegroundMenuBackdrop
import com.songguomusic.app.ui.motion.rememberStandaloneButtonCardBackdrop
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.motion.ReducedBackOwner
import com.songguomusic.app.ui.motion.cardBackPreviewProgress
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.Layout
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.songguomusic.app.FollowDisplayRefreshRate
import com.songguomusic.app.followDisplayRefreshRate
import androidx.compose.ui.unit.*
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.anchoredSurfacePlacement
import com.songguomusic.app.ui.motion.referenceCardMorphTarget
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.glass.rememberDemoGlassShape
import kotlin.math.roundToInt

private val FallbackLiquidGlassColor = Color(0xFF33573E)

/**
 * The current artwork tint used by small contextual surfaces.
 *
 * Playlist glass cards provide this value to their row menus, while standalone surfaces can pass
 * a color explicitly. Keeping only a Color here avoids coupling shared components to screen models.
 */
val LocalLiquidGlassColor = compositionLocalOf { FallbackLiquidGlassColor }

/** Keys actually supported by this menu's current same-window child carrier. */
internal val LocalGlassMenuRetainedChildKeys = compositionLocalOf { emptySet<String>() }

/** A rounded, translucent menu which preserves Material menu semantics and item callbacks. */
@Composable
fun LiquidGlassDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    glassColor: Color = LocalLiquidGlassColor.current,
    bottomLimitPx: Int? = null,
    playerMenuMaterial: PlayerMenuMaterialMode? = null,
    playbackBarMaterial: Boolean = true,
    returnTargetKey: String? = null,
    ownerInline: Boolean = false,
    paneTitle: String = "更多操作",
    shape: Shape? = null,
    alignToAnchorEnd: Boolean = false,
    drawGlassSurface: Boolean = true,
    referenceButtonMorph: Boolean = true,
    songRowFluidMorph: Boolean = false,
    stableEmbeddedGlyphReturn: Boolean = false,
    embeddedGlyphMorphScale: Float = 1f,
    sourceCapsuleMorph: Boolean = false,
    matchSourceCapsuleBackdrop: Boolean = false,
    capsuleOpeningDamping: Float? = null,
    capsuleClosingDamping: Float? = null,
    capsuleClosingStiffness: Float? = null,
    smoothCapsuleClosing: Boolean = false,
    morphCornerRadiusDp: Float = 30f,
    referenceSourceMaxSize: Dp = 72.dp,
    liveReferenceAnchor: Boolean = false,
    onInputOwnershipChanged: (Boolean) -> Unit = {},
    sourceRole: SurfaceSourceRole = SurfaceSourceRole.AUTO,
    anchorToReturnTarget: Boolean = false,
    anchorOpensDown: Boolean = false,
    expandToLeft: Boolean = false,
    sourceShadowElevationDp: Float? = null,
    referenceChildCards: Boolean = false,
    retainMenuOnChildReturn: Boolean = false,
    retainChildReturnKeys: Set<String> = emptySet(),
    onImmediateSelectionSettled: (() -> Unit)? = null,
    verticalContentPadding: Dp = 8.dp,
    minWidth: Dp = 112.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    // A host can retain one new child without changing the existing actions' return policy.
    val canRetainChildReturn = retainMenuOnChildReturn || retainChildReturnKeys.isNotEmpty()
    val sessionChildHandoff = LocalRetainedPlayerMenuHandoff.current
    val hasRetainedHandoff = canRetainChildReturn && sessionChildHandoff?.value != null
    // Defer GraphicsLayer, CoroutineScope, effects, and onGloballyPositioned tracking until
    // the menu is actually opened (or restored from a retained child handoff). Once opened,
    // keep mounted so close/return/child-handoff animations stay identical.
    var everOpened by remember { mutableStateOf(expanded || hasRetainedHandoff) }
    if ((expanded || hasRetainedHandoff) && !everOpened) {
        everOpened = true
    }
    if (!everOpened) return
    val configuration = LocalGlassConfiguration.current
    // The outer clip and the live lens must share the menu's contour rather than
    // inheriting the parent player's or card's radius inside the shader.
    val motion = LocalSongMotion.current
    val completion = remember { GlassExitCompletion() }
    var token by remember { mutableStateOf(0) }
    var immediateSelectionToken by remember { mutableStateOf<Int?>(null) }
    var settledSelectionToken by remember { mutableStateOf<Int?>(null) }
    val currentImmediateSelectionSettled by rememberUpdatedState(onImmediateSelectionSettled)
    var selectionPending by remember { mutableStateOf(false) }
    var menuBackInProgress by remember { mutableStateOf(false) }
    var actionClosing by remember { mutableStateOf(false) }
    var springBackDismissal by remember { mutableStateOf(false) }
    var sourceReturnPending by remember { mutableStateOf(false) }
    var continuousCatalog by remember { mutableStateOf(false) }
    val localChildHandoff = remember { mutableStateOf<SurfaceHandoff?>(null) }
    var childHandoff by (sessionChildHandoff.takeIf { canRetainChildReturn } ?: localChildHandoff)
    val returningCarries = remember { mutableStateListOf<SurfaceHandoff>() }
    var coveredByChild by remember { mutableStateOf(false) }
    var pageHandoffActive by remember { mutableStateOf(false) }
    var restoreOpenOnRemount by remember {
        mutableStateOf(glassMenuRestoresOpenOnRemount(expanded, childHandoff))
    }
    val source = LocalSurfaceSource.current
    val keyedReturnTarget: (() -> SurfaceAnchor?)? = remember(source, returnTargetKey) {
        returnTargetKey?.let { key -> { source.returnAnchor(key) } }
    }
    val buttonSourceTarget: (() -> SurfaceAnchor?)? = remember(anchorToReturnTarget, canRetainChildReturn,
        referenceButtonMorph, ownerInline, keyedReturnTarget) {
        if (anchorToReturnTarget || canRetainChildReturn || (referenceButtonMorph && ownerInline)) keyedReturnTarget else null
    }
    val popupBackdrop = LocalPopupCoverBackdrop.current
    val capsuleBackdrop = if (matchSourceCapsuleBackdrop) {
        LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current ?: popupBackdrop
    } else popupBackdrop
    val pageOwner = LocalSurfaceOwner.current
    val inlineRegistry = source.inlineMenus
    val inlineSlot = remember(source, pageOwner, ownerInline) {
        if (ownerInline) pageOwner?.let(::OwnerInlineMenuSlot) else null
    }
    val inlineToken = remember { Any() }
    val ownerHasHost = ownerInline && pageOwner != null && inlineRegistry.hasHost(pageOwner)
    var inlineCarrier by remember { mutableStateOf<Boolean?>(null) }
    // A single open never migrates back to a separate Window if its owner disappears.
    // A recreated, already-open player menu must wait for its same-window host;
    // opening a separate Popup over the child would change its z-order and input.
    val inline = inlineCarrier ?: (ownerInline && (ownerHasHost || (restoreOpenOnRemount && pageOwner != null)))
    val callerLocals = currentCompositionLocalContext
    var anchorBounds by remember { mutableStateOf(IntRect.Zero) }
    if (ownerInline) {
        // Match Popup's calling Box, including semantic opens without a pointer DOWN.
        Box(Modifier.size(0.dp).onGloballyPositioned { coordinates ->
            val anchor = coordinates.parentLayoutCoordinates ?: coordinates
            if (anchor.isAttached) {
                val topLeft = anchor.localToScreen(Offset.Zero)
                anchorBounds = IntRect(topLeft.x.toInt(), topLeft.y.toInt(),
                    topLeft.x.toInt() + anchor.size.width, topLeft.y.toInt() + anchor.size.height)
            }
        })
    }
    // The real, live menu display list is also the source identity for a child.
    // Its capture samples only the caller's body, never the destination glass.
    val menuVisual = rememberSurfaceVisual()
    val menuForeground = if (canRetainChildReturn) rememberSurfaceVisual() else null
    val menuLayer = menuVisual.layer
    val pageHandoffScope = rememberCoroutineScope()
    var menuPosition by remember { mutableStateOf(Offset.Zero) }
    var menuBounds by remember { mutableStateOf<Rect?>(null) }
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val currentInputOwnership by rememberUpdatedState(onInputOwnershipChanged)
    val retainedChildReturning = childHandoff?.let { it.retainForReturn && it.returningToParent } == true
    val childReturningToBrowse = referenceChildCards && childHandoff?.let {
        it.referenceChildCard && it.referenceReturningToBrowse && !it.retainForReturn
    } == true
    val ownsBackgroundInput = !childReturningToBrowse &&
        glassMenuOwnsBackgroundInput(expanded, actionClosing, selectionPending, childHandoff != null)
    SideEffect { currentInputOwnership(ownsBackgroundInput) }
    val completedCarries = returningCarries.count { it.completed }
    SideEffect { if (completedCarries > 0) returningCarries.removeAll { it.completed } }
    DisposableEffect(Unit) { onDispose { currentInputOwnership(false) } }
    LaunchedEffect(expanded) {
        if (expanded) {
            // A new More open owns this menu again, while its old child keeps
            // retiring independently. Detach first so old coverage cannot hide it.
            val retiringChild = childHandoff?.takeIf {
                referenceChildCards && !pageHandoffActive &&
                    it.referenceChildCard && !it.retainForReturn &&
                        (it.referenceReturningToBrowse || it.returningToParent)
            }
            if (retiringChild != null && childHandoff === retiringChild) {
                childHandoff = null
                retiringChild.complete()
            }
            // External false -> true reverses a dismissal at the current reveal progress.
            // A selected business action is never cancelled by a visibility rebind.
            if (selectionPending) completion.finish(token) else completion.cancel()
            selectionPending = false
            actionClosing = false
            springBackDismissal = false
            continuousCatalog = false
            coveredByChild = false
            pageHandoffActive = false
        } else restoreOpenOnRemount = false
    }
    val opener = rememberSurfaceOpener(expanded, sourceTarget = buttonSourceTarget)
    // Bottom controls retain their lower-edge limit. A top toolbar button needs
    // the full viewport below it rather than a menu squeezed above that edge.
    val effectiveBottomLimitPx = if (anchorToReturnTarget && !anchorOpensDown) opener.entry?.bounds?.bottom?.roundToInt()
        else bottomLimitPx
    val useReferenceButtonMorph = glassMenuUsesReferenceMorph(referenceButtonMorph, inline,
        drawGlassSurface && sourceRole != SurfaceSourceRole.COEXIST, opener.entry,
        with(LocalDensity.current) { referenceSourceMaxSize.toPx() })
    val capsuleSource = useReferenceButtonMorph && sourceCapsuleMorph
    val sourceStrip = useReferenceButtonMorph && expandToLeft
    val elasticOutline = capsuleSource || sourceStrip
    val embeddedIcon = useReferenceButtonMorph && opener.entry?.embeddedIcon == true
    val compactButtonCard = useReferenceButtonMorph && !elasticOutline && isFluidButtonCardAnchor(opener.entry)
    val useFluidButton = compactButtonCard && motion.spatialMotionEnabled
    val flowSongRowDots = useFluidButton && embeddedIcon && songRowFluidMorph
    val releaseOrdinaryDismissalInput = (useFluidButton || (sourceStrip && motion.spatialMotionEnabled) ||
        anchorToReturnTarget || referenceChildCards) &&
        inline && useReferenceButtonMorph
    val currentDismissalScope by rememberUpdatedState(releaseOrdinaryDismissalInput)
    val currentExpanded by rememberUpdatedState(expanded)
    val currentReferenceChildCards by rememberUpdatedState(referenceChildCards)
    // Read logical ownership in the layer callback, before a new composition
    // replaces this owner's menu scene. A reference child can return this lease too.
    val ordinaryRetiring: () -> Boolean = remember {
        { ((actionClosing || !currentExpanded) && !selectionPending && childHandoff == null &&
                !continuousCatalog && !pageHandoffActive ||
                currentReferenceChildCards && childHandoff?.let {
                    it.referenceChildCard && !it.retainForReturn &&
                        (it.referenceReturningToBrowse || it.returningToParent)
                } == true) }
    }
    val sourceCanReopen: () -> Boolean = remember {
        { currentDismissalScope && currentExpanded && actionClosing && !selectionPending &&
            childHandoff == null && !continuousCatalog && !pageHandoffActive }
    }
    val effectiveShape = shape ?: if (useReferenceButtonMorph) RoundedCornerShape(com.songguomusic.app.ui.glass.UiLayerSpec.PopoverMorphCornerRadius)
        else if (playbackBarMaterial && configuration != null) {
            rememberDemoGlassShape(com.songguomusic.app.ui.glass.UiLayerSpec.PopoverFallbackCornerRadius.value,
                configuration.effective(GlassComponent.MINI_PLAYER).cornerSmoothing)
        } else RoundedCornerShape(com.songguomusic.app.ui.glass.UiLayerSpec.PopoverFallbackCornerRadius)
    // A player host can be recreated while the retained child owns the screen.
    // Its logically open menu resumes at its open endpoint, not at the More button.
    val clock = remember { Animatable(if (restoreOpenOnRemount) 1f else 0f) }
    var backPreviewExit by remember { mutableFloatStateOf(0f) }
    var backRebound by remember { mutableStateOf<Job?>(null) }
    val backScope = rememberCoroutineScope()
    var reachedOpenEndpoint by remember { mutableStateOf(restoreOpenOnRemount) }
    var drawStart by remember { mutableStateOf(SurfaceDrawStart()) }
    val requestedVisible = (expanded && !actionClosing) || childHandoff != null
    val opening = requestedVisible && (drawStart.hasDrawn || !motion.animationsEnabled || restoreOpenOnRemount)
    val menuTarget = if (opening) 1f else 0f
    val currentOpening by rememberUpdatedState(opening)
    val fluidOpening by rememberUpdatedState(opening && !menuBackInProgress)
    fun menuInMotion() = clock.isRunning || clock.value != (if (currentOpening) 1f else 0f)
    LaunchedEffect(
        menuTarget, useFluidButton, elasticOutline, springBackDismissal,
        capsuleOpeningDamping, capsuleClosingDamping, capsuleClosingStiffness, smoothCapsuleClosing, motion,
    ) {
        if (!opening && backPreviewExit > 0f) {
            // Use the same painted clock value at the handoff from finger to animation.
            backRebound?.cancel()
            clock.snapTo(clock.value * (1f - backPreviewExit))
            backPreviewExit = 0f
        }
        if (!motion.animationsEnabled) clock.snapTo(menuTarget)
        else if (clock.value != menuTarget) {
            // The painted progress is the only start for an interrupted close/open.
            val spec: FiniteAnimationSpec<Float> = when {
                useFluidButton -> {
                    // The fluid pose already samples its own spring under this linear clock.
                    val millis = when {
                        opening -> ButtonCardOpenMillis
                        stableEmbeddedGlyphReturn -> playerMoreReturnDurationMillis(clock.value)
                        else -> ButtonCardCloseMillis
                    }
                    tween(motion.durationMillis(millis), easing = LinearEasing)
                }
                elasticOutline && (capsuleOpeningDamping != null || capsuleClosingDamping != null || smoothCapsuleClosing) ->
                    motion.capsuleSurface(
                        opening = opening,
                        openingDamping = capsuleOpeningDamping ?: com.songguomusic.app.ui.motion.AccountCardOpeningDamping,
                        closingDamping = capsuleClosingDamping ?: if (smoothCapsuleClosing) 1f else com.songguomusic.app.ui.motion.AccountCardClosingDamping,
                        closingStiffness = capsuleClosingStiffness ?: if (smoothCapsuleClosing) 540f else 300f,
                        closingThreshold = if (smoothCapsuleClosing) .0005f else .0025f,
                    )
                elasticOutline || (!opening && springBackDismissal) -> motion.capsuleSurface(opening)
                else -> cardSurfaceSpec(motion, opening, SourceSurfaceKind.MENU)
            }
            clock.animateTo(menuTarget, spec)
        }
        reachedOpenEndpoint = opening
    }
    val currentAnimationsEnabled by rememberUpdatedState(motion.animationsEnabled)
    val currentRequestedVisible by rememberUpdatedState(requestedVisible)
    val readReveal: () -> Float = remember(clock) {
        {
            if (currentAnimationsEnabled) clock.value * (1f - backPreviewExit)
            else if (currentRequestedVisible) 1f else 0f
        }
    }
    // Placement and touch use the registered control. The glass travels to the visible glyph.
    fun morphAnchor(visible: Boolean): SurfaceAnchor? = opener.anchor(visible)?.fitEmbeddedGlyph(embeddedGlyphMorphScale)
    val currentAnchor by rememberUpdatedState(morphAnchor((expanded && !actionClosing) || childHandoff != null))
    val liveAnchorReader = if (liveReferenceAnchor) rememberUpdatedState<() -> SurfaceAnchor?>({
        morphAnchor((currentExpanded && !actionClosing) || childHandoff != null)
    }) else null
    val currentDrawStart by rememberUpdatedState(drawStart)
    val referenceDensity = LocalDensity.current
    val fluid = remember(useFluidButton, referenceDensity.density, sourceShadowElevationDp) {
        if (!useFluidButton) null else with(referenceDensity) {
            ButtonCardPopoverMotion((sourceShadowElevationDp ?: 6f).dp.toPx(), 12.dp.toPx(), 30.dp.toPx())
        }
    }
    LaunchedEffect(fluid) {
        if (fluid == null) return@LaunchedEffect
        snapshotFlow {
            val sourceAnchor = liveAnchorReader?.value?.invoke() ?: currentAnchor
            Triple(sourceAnchor to fluid.destination, readReveal() to fluidOpening, backPreviewExit)
        }.collect { (geometry, clockState, previewExit) ->
            val bodyProgress = if (flowSongRowDots) songRowMenuBodyProgress(clockState.first) else clockState.first
            fluid.advance(geometry.first, geometry.second, bodyProgress, clockState.second, previewExit)
        }
    }
    val referenceExpansion = remember(useReferenceButtonMorph, motion.spatialMotionEnabled, referenceDensity.density,
        sourceShadowElevationDp, liveReferenceAnchor, fluid, embeddedIcon, songRowFluidMorph, capsuleSource, sourceStrip, smoothCapsuleClosing, morphCornerRadiusDp) {
        if (!useReferenceButtonMorph || (!motion.spatialMotionEnabled && !capsuleSource)) null else ButtonGlassExpansion(
            readReveal, { if (liveAnchorReader != null) liveAnchorReader.value() else currentAnchor },
            { currentDrawStart.markDrawn() },
            with(referenceDensity) { morphCornerRadiusDp.dp.toPx() }, referenceDensity.density,
            profile = if (elasticOutline) ButtonGlassExpansionProfile.POPOVER else ButtonGlassExpansionProfile.DEFAULT,
            expandedElevationDp = 12f,
            sourceShadowElevationDp = sourceShadowElevationDp,
            sourceIdentityEnabled = !embeddedIcon && !sourceStrip,
            suppressSourceGlass = embeddedIcon || sourceStrip,
            preserveSourceCorners = capsuleSource,
            elasticCapsule = elasticOutline,
            poseProvider = fluid?.let { { it.pose } },
            accountFusionEnabled = fluid != null && (!embeddedIcon || songRowFluidMorph),
            alignCarrierToOutline = fluid != null || elasticOutline,
            waitForPose = embeddedIcon && fluid != null,
            rimSoftening = fluid?.let { { accountCardRimSoftening(it.pose?.opticalProgress ?: 0f) } },
            onDestinationChanged = fluid?.let { { bounds -> it.destination = bounds } },
            softCapsuleContentFade = smoothCapsuleClosing)
    }
    val menuDark = LocalSongChromeDark.current
    SideEffect {
        menuVisual.fixedGlassDark = referenceExpansion?.sourceAppearanceDark() ?: menuDark
        menuVisual.foreground = menuForeground.takeIf { referenceExpansion != null }
    }
    fun liveMenuAnchor(): SurfaceAnchor? {
        val placed = menuBounds ?: return null
        val pose = referenceExpansion?.paintedPoseInScreen()
        val bounds = pose?.bounds ?: placed
        if (!menuVisual.available || menuLayer.isReleased || menuLayer.size.width <= 0 || menuLayer.size.height <= 0 ||
            bounds.width <= 0f || bounds.height <= 0f) return null
        // The menu may still be opening; its painted shell can be off-centre in
        // the final-size recording. Keep its real screen position when replayed.
        menuVisual.recordedVisualOffset = bounds.center - placed.center
        menuVisual.recordedVisualSize = bounds.size
        val radius = pose?.cornerRadiusPx ?: with(referenceDensity) { 20.dp.toPx() }
        return SurfaceAnchor(bounds, radius, visual = menuVisual, continuousPanel = true)
    }
    // A new Full host may recreate the menu while its child is still visible.
    // Resolve the returning card against that new live menu, not a released layer.
    val liveMenuKey = returnTargetKey?.takeIf { canRetainChildReturn }?.let { "retained-menu:$it" }
    val liveMenuToken = remember { Any() }
    val currentLiveMenuAnchor by rememberUpdatedState<() -> SurfaceAnchor?> { liveMenuAnchor() }
    DisposableEffect(source, liveMenuKey, menuVisual) {
        if (liveMenuKey != null) source.registerAnchorTarget(liveMenuToken, liveMenuKey) { currentLiveMenuAnchor() }
        onDispose { source.unregisterReturnTarget(liveMenuToken) }
    }
    fun currentMenuAnchor(): SurfaceAnchor? = liveMenuKey?.let(source::returnAnchor) ?: liveMenuAnchor()
    LaunchedEffect(requestedVisible, referenceExpansion) {
        if (requestedVisible) {
            // Arm the return lease during entry too: an immediate external close
            // can arrive before Transition has ever reached currentState=true.
            sourceReturnPending = referenceExpansion != null
            referenceExpansion?.reclaimSource()
        } else if (referenceExpansion != null && clock.value > 0f) {
            sourceReturnPending = true
        }
    }
    var origin by remember { mutableStateOf(TransformOrigin.Center) }
    fun adoptReturningChild() {
        if (menuBackInProgress) return
        val returning = childHandoff?.takeIf { it.retainForReturn && it.returningToParent } ?: return
        // The departing child still paints its real progress while the menu accepts
        // a new action. Its completion cannot retire that newer action's handoff.
        if (returning !in returningCarries) returningCarries.add(returning)
        childHandoff = null
        continuousCatalog = false
        selectionPending = false
        actionClosing = false
        coveredByChild = false
        sourceReturnPending = referenceExpansion != null
    }
    val requestExit: (() -> Unit) -> Unit = { action ->
        adoptReturningChild()
        if (!menuBackInProgress && !actionClosing && childHandoff == null && expanded &&
            (!capsuleSource || !menuInMotion() && reachedOpenEndpoint)) {
            token = completion.request(action)
            selectionPending = true
            actionClosing = true
            sourceReturnPending = referenceExpansion != null
        }
    }
    val requestImmediate: (() -> Unit) -> Unit = { action ->
        adoptReturningChild()
        if (!menuBackInProgress && !actionClosing && childHandoff == null && expanded) {
            // Freeze input before the action can synchronously re-enter this owner. Keep
            // the actual menu mounted until its last frame, then release caller visibility.
            selectionPending = true
            actionClosing = true
            sourceReturnPending = referenceExpansion != null
            token = completion.requestImmediate(action) { currentDismiss() }
            immediateSelectionToken = token.takeIf { currentImmediateSelectionSettled != null }
        }
    }
    val requestCatalog: (CoverBackdrop?, () -> Unit) -> Unit = { childBackdrop, action ->
        adoptReturningChild()
        if (!menuBackInProgress && !actionClosing && childHandoff == null && expanded) {
            // Unlike pageMenu, this handoff keeps the actual menu and selected row alive.
            // The destination's real progress retires these pixels; no second exit animation runs.
            actionClosing = true
            continuousCatalog = true
            selectionPending = false
            completion.cancel()
            val retainCatalogReturn = retainMenuOnChildReturn && referenceChildCards && inline
            val selectedRow = source.recentAnchorReturnTarget()
            val selectedRowFallback = source.recentAnchor()
            val launcherTarget = keyedReturnTarget ?: opener.live
            val launcherFallback = (launcherTarget() ?: opener.entry)?.copy(visual = null)
            val sourceMenu = if (retainCatalogReturn) liveMenuAnchor() else null
            val sourceShadow = if (sourceMenu != null)
                referenceExpansion?.paintedPoseInScreen()?.elevationPx?.div(referenceDensity.density) else null
            val sourceOptical = if (sourceMenu != null) referenceExpansion?.visualProgress() else null
            lateinit var pending: SurfaceHandoff
            pending = source.beginHandoff(
                returnAnchor = if (retainCatalogReturn) ({
                    if (sourceMenu != null) currentMenuAnchor() ?: sourceMenu else selectedRow() ?: selectedRowFallback
                })
                    else ({ launcherTarget() ?: launcherFallback }),
                referenceChildCard = referenceChildCards,
                referenceChildBackdrop = childBackdrop,
                retainForReturn = retainCatalogReturn,
                retainedOwner = pageOwner.takeIf { retainCatalogReturn },
                entryAnchorOverride = sourceMenu, sourceShadowElevationDp = sourceShadow,
                sourceOpticalProgress = sourceOptical) {
                if (childHandoff === pending) {
                    childHandoff = null
                    if (pending.retainForReturn || pending.returningToParent) {
                        // The real page has returned, or an unclaimed request was
                        // cancelled. Restore the same open menu in either case.
                        coveredByChild = false
                        continuousCatalog = false
                        actionClosing = false
                        sourceReturnPending = referenceExpansion != null
                    } else coveredByChild = true
                }
            }
            childHandoff = pending
            try { action() } finally {
                // A stale NavBackStackEntry can refuse the action. Retire only this unclaimed
                // token; an accepted resolver claims it synchronously and owns its lifetime.
                source.completeUnclaimedHandoff(pending)
            }
        }
    }
    fun requestChild(childBackdrop: CoverBackdrop?, underlay: CoverBackdrop?, childSurfaceKey: String?, action: () -> Unit) {
        adoptReturningChild()
        if (!menuBackInProgress && !actionClosing && childHandoff == null && expanded) {
            val retainChildReturn = (retainMenuOnChildReturn ||
                childSurfaceKey?.let(retainChildReturnKeys::contains) == true) && referenceChildCards && inline
            val selectedRow = source.recentAnchorReturnTarget()
            val selectedRowFallback = source.recentAnchor()
            val sourceMenu = if (retainChildReturn) liveMenuAnchor() else null
            // The child that takes over the actual More card filters the same player pixels once.
            val samplingSource = if (!retainChildReturn || sourceMenu?.visual?.foreground != null)
                underlay ?: childBackdrop else childBackdrop
            val sourceShadow = if (sourceMenu != null)
                referenceExpansion?.paintedPoseInScreen()?.elevationPx?.div(referenceDensity.density) else null
            val sourceOptical = if (sourceMenu != null) referenceExpansion?.visualProgress() else null
            if (retainChildReturn) {
                actionClosing = true
                selectionPending = false
                completion.cancel()
            }
            val registryKey = if (referenceChildCards) childSurfaceKey?.let { key ->
                pageOwner?.let { owner -> "menu-child:$owner:$key" }
            } else null
            lateinit var pending: SurfaceHandoff
            pending = source.beginHandoff(returnAnchor = if (retainChildReturn)
                    ({ if (sourceMenu != null) currentMenuAnchor() ?: sourceMenu else selectedRow() ?: selectedRowFallback })
                    else keyedReturnTarget ?: opener.live,
                referenceChildCard = referenceChildCards, referenceChildKey = registryKey,
                referenceChildBackdrop = samplingSource, retainForReturn = retainChildReturn,
                retainedOwner = pageOwner.takeIf { retainChildReturn },
                entryAnchorOverride = sourceMenu, sourceShadowElevationDp = sourceShadow,
                sourceOpticalProgress = sourceOptical) {
                if (childHandoff === pending) {
                    childHandoff = null
                    if (pending.retainForReturn) {
                        coveredByChild = false
                        actionClosing = false
                        sourceReturnPending = referenceExpansion != null
                    } else coveredByChild = true
                }
            }
            childHandoff = pending
            if (registryKey != null) source.reopenReferenceChild(registryKey, pending)
            action() // The next card starts now, while this menu stays at full size underneath.
        }
    }
    val requestPage: (Boolean, () -> Unit) -> Unit = { samplesRootScene, action ->
        adoptReturningChild()
        if (!menuBackInProgress && !actionClosing && childHandoff == null && expanded) {
            // A menu sampling the root scene cannot be replayed inside that same scene.
            val snapshot = pageOwner?.takeUnless { samplesRootScene }?.let { PageMenuSnapshot(it, menuLayer, menuPosition) }
            source.pageMenu = snapshot
            childHandoff = source.beginHandoff {
                if (source.pageMenu === snapshot) source.pageMenu = null
                childHandoff = null
            }
            pageHandoffScope.launch {
                // Popup and Activity submit frames independently. Keep the original window visible
                // until its replacement has actually drawn, then let that frame reach the screen.
                if (snapshot != null) {
                    withTimeoutOrNull(250) { snapshot.painted.await() }
                    withFrameNanos { }
                    withFrameNanos { }
                }
                coveredByChild = true
                pageHandoffActive = true
                action()
            }
        }
    }
    LaunchedEffect(childHandoff, continuousCatalog) {
        val pending = childHandoff ?: return@LaunchedEffect
        // CatalogHost owns cancellation while an asynchronous artist request has no child yet.
        if (continuousCatalog) return@LaunchedEffect
        // No child (unsupported action), or an interrupted owner, must not leave an invisible blocker.
        delay(1200)
        if (pending.retainForReturn) source.completeUnclaimedHandoff(pending)
        else pending.complete()
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose {
        // The claimed child owns a retained transfer while Full changes hosts.
        // Its real destination (or resolver) completes that token, not this host.
        childHandoff?.takeUnless { canRetainChildReturn && currentExpanded && it.retainForReturn }?.complete()
    } }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(completion, lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) completion.finishPending()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            completion.finishPending()
        }
    }
    val reachedClosedEndpoint by remember(clock) {
        androidx.compose.runtime.derivedStateOf { !menuInMotion() && clock.value == 0f }
    }
    LaunchedEffect(reachedClosedEndpoint, actionClosing, token, motion.animationsEnabled,
        requestedVisible, menuBackInProgress) {
        if (!requestedVisible && !menuBackInProgress &&
            (!motion.animationsEnabled || reachedClosedEndpoint)) {
            val closingToken = token
            referenceExpansion?.finishSourceReturn()
            // Returning the source waits for a draw. A reopen can reverse while that
            // wait is running, and an old close must never finish its newer token.
            if (!glassMenuCanFinishReturn(closingToken, token,
                    currentExpanded && !actionClosing || childHandoff != null, menuBackInProgress)) return@LaunchedEffect
            sourceReturnPending = false
            if (drawStart.hasDrawn) drawStart = SurfaceDrawStart()
            if (actionClosing && completion.finish(closingToken) && immediateSelectionToken == closingToken) {
                settledSelectionToken = closingToken
            }
        }
    }
    val density = LocalDensity.current
    val margin = with(density) { 12.dp.roundToPx() }
    val position = remember(margin, effectiveBottomLimitPx, alignToAnchorEnd, expandToLeft) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                val placement = anchoredSurfacePlacement(anchorBounds, windowSize, popupContentSize, layoutDirection,
                    margin, effectiveBottomLimitPx, preferEnd = alignToAnchorEnd, expandToLeft = expandToLeft)
                origin = placement.origin
                return placement.offset
            }
        }
    }
    val windowMaxHeight = (LocalConfiguration.current.screenHeightDp - 48).coerceAtLeast(48).dp
    val maxHeight = effectiveBottomLimitPx?.let { with(density) { (it - margin).coerceAtLeast(1).toDp() } }
        ?.coerceAtMost(windowMaxHeight) ?: windowMaxHeight
    val showMenu = (!coveredByChild || (pageHandoffActive && childHandoff != null)) &&
        (requestedVisible || sourceReturnPending || (motion.animationsEnabled && !reachedClosedEndpoint))
    LaunchedEffect(showMenu, settledSelectionToken) {
        val settled = settledSelectionToken ?: return@LaunchedEffect
        if (!showMenu) {
            // Let the inline slot publish its removal before opening the next surface.
            withFrameNanos { }
            if (settledSelectionToken == settled) {
                settledSelectionToken = null
                if (!currentExpanded) currentImmediateSelectionSettled?.invoke()
            }
        }
    }
    val movingGlyph = opener.entry?.visual?.takeIf { showMenu && flowSongRowDots }
    DisposableEffect(movingGlyph, fluid, stableEmbeddedGlyphReturn) {
        val readTravel = {
            val source = currentAnchor ?: opener.entry
            val destination = fluid?.destination
            val delta = if (source != null && destination != null) destination.center - source.center else Offset.Zero
            val distance = delta.getDistance()
            val playerReturn = stableEmbeddedGlyphReturn && reachedOpenEndpoint
            val reveal = if (playerReturn) clock.value else readReveal()
            // Full and immersive use the song-row split and ink curves. Sample the
            // same body spring from the clock so placement changes cannot delay their dots.
            val bodyProgress = if (playerReturn) playerMoreReturnBodyProgress(reveal)
                else fluid?.pose?.opticalProgress
            SongRowGlyphTravel(songRowGlyphProgress(reveal, bodyProgress ?: 0f),
                if (distance > 0f) delta / distance else Offset.Zero,
                returningBodyProgress = bodyProgress.takeIf { reachedOpenEndpoint })
        }
        if (movingGlyph != null) movingGlyph.songRowGlyphTravel = readTravel
        onDispose {
            if (movingGlyph != null && movingGlyph.songRowGlyphTravel === readTravel) movingGlyph.songRowGlyphTravel = null
        }
    }
    val standaloneBackdrop = rememberStandaloneButtonCardBackdrop(showMenu && !inline && drawGlassSurface)
    SideEffect { if (showMenu && inlineCarrier == null) inlineCarrier = inline }
    LaunchedEffect(showMenu) { if (!showMenu) inlineCarrier = null }
    LaunchedEffect(inline, ownerHasHost, showMenu, retainMenuOnChildReturn, expanded, childHandoff?.retainForReturn) {
        if (inline && showMenu && !ownerHasHost) {
            // Full is allowed to move between its navigation and parking hosts.
            // Keep its session-owned menu open until the actual host returns.
            if (expanded && (retainMenuOnChildReturn || childHandoff?.retainForReturn == true)) return@LaunchedEffect
            childHandoff?.complete()
            completion.finishPending()
            coveredByChild = true
            currentDismiss()
        }
    }
    val dismiss: (fromBack: Boolean) -> Unit = { fromBack ->
        adoptReturningChild()
        val cancelSelection = fromBack && capsuleSource && selectionPending
        if ((fromBack || !menuBackInProgress) && (!actionClosing || cancelSelection) &&
            childHandoff == null && currentExpanded) {
            // A Back event delivered just after a tap may still cancel that pending row.
            if (cancelSelection) completion.cancel()
            // An ordinary Popup has its own window; publish the closed state now
            // so its real opener can reverse the still-mounted transition.
            token = completion.request {
                // Return the local gate with the outgoing surface. The caller can
                // close and reopen in a single frame without an expanded=false composition.
                actionClosing = false
                springBackDismissal = false
                if (releaseOrdinaryDismissalInput) currentDismiss()
            }
            selectionPending = false
            springBackDismissal = fromBack && opener.entry != null
            actionClosing = true
            sourceReturnPending = referenceExpansion != null
            if (!releaseOrdinaryDismissalInput) currentDismiss()
        }
    }
    val reopenDismissal = {
        if (useReferenceButtonMorph && expanded && actionClosing && !selectionPending && childHandoff == null) {
            completion.cancel()
            referenceExpansion?.reclaimSource()
            sourceReturnPending = referenceExpansion != null
            actionClosing = false
            springBackDismissal = false
        }
    }
    val startBack = {
        backRebound?.cancel()
        menuBackInProgress = true
    }
    val updateBack: (Float) -> Unit = { peek ->
        if (motion.animationsEnabled && !actionClosing && childHandoff == null) {
            // Ordinary menus use their outline curve directly, so keep their visual travel small.
            backPreviewExit = if (fluid == null) peek * .5f else peek
        }
    }
    val finishBack: (Boolean) -> Unit = { confirmed ->
        menuBackInProgress = false
        if (confirmed) dismiss(true)
        if (!actionClosing && backPreviewExit > 0f) {
            backRebound = backScope.launch {
                Animatable(backPreviewExit).animateTo(0f, motion.referenceSurface(opening = true)) {
                    backPreviewExit = value.coerceAtLeast(0f)
                }
            }
        }
    }
    val menuScene: @Composable (Modifier, CoverBackdrop?) -> Unit = { surfaceModifier, foregroundBackdrop ->
        val underlay = foregroundBackdrop ?: popupBackdrop
        val drawMenu: @Composable (Modifier, CoverBackdrop?) -> Unit = { parentCapture, childBackdrop ->
            LiquidGlassOverlay(shape = effectiveShape, glassColor = glassColor, playerMenuMaterial = playerMenuMaterial,
                playbackBarMaterial = playbackBarMaterial,
                drawGlassSurface = drawGlassSurface && !useReferenceButtonMorph,
                modifier = modifier.then(surfaceModifier).then(parentCapture)
                    // Keep child RenderNodes alive until the target covers this actual scene.
                    .graphicsLayer {
                        alpha = if (coveredByChild || pageHandoffActive) 0f else
                            returningCarries.fold(childHandoff?.parentAlpha ?: 1f) { current, handoff ->
                                minOf(current, handoff.parentAlpha)
                            }
                    }
                    .onGloballyPositioned {
                        menuPosition = it.localToScreen(Offset.Zero)
                        val placed = Rect(menuPosition, Size(it.size.width.toFloat(), it.size.height.toFloat()))
                        menuBounds = placed
                        // The capsule stays visible until the foreground has a real destination.
                        if (elasticOutline) referenceExpansion?.updateDestination(placed)
                    }
                    .recordSurfaceVisual(menuVisual)
                    .widthIn(min = minWidth, max = 280.dp).width(IntrinsicSize.Max)
                    .heightIn(max = maxHeight)
                    .pointerInput(expanded, actionClosing, retainedChildReturning) {
                        if ((!expanded || actionClosing) && !retainedChildReturning) awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.any { it.pressed && !it.previousPressed }) reopenDismissal()
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                    .then(referenceExpansion?.motionModifier(trackSource = !releaseOrdinaryDismissalInput)
                        ?: Modifier.sourceSurfaceMotion(readReveal, fallbackOrigin = origin,
                        anchor = opener.anchor((expanded && !actionClosing) || childHandoff != null),
                        exitToBottom = opener.exitsDown((expanded && !actionClosing) || childHandoff != null),
                        drawStart = drawStart,
                        sourceRole = if (inline && sourceRole == SurfaceSourceRole.AUTO)
                            SurfaceSourceRole.REPLACE else sourceRole,
                        cardMorph = true))
                    .pointerInput(fluid, elasticOutline, capsuleSource, opener.entry != null) {
                        if (fluid != null || elasticOutline || opener.entry != null) awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (menuBackInProgress || ((fluid != null || elasticOutline) && menuInMotion()) ||
                                    (capsuleSource && (actionClosing || !currentExpanded))) {
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }
                    .then(if (releaseOrdinaryDismissalInput) Modifier else Modifier.trackSurfaceSource())
                    .semantics { this.paneTitle = paneTitle },
            ) {
                if (useReferenceButtonMorph) ReferenceButtonCardBackground(
                    referenceExpansion?.carrierShape() ?: effectiveShape,
                    Modifier.matchParentSize().then(referenceExpansion?.carrierModifier() ?: Modifier),
                    referenceExpansion, restingBackdrop = capsuleBackdrop.takeIf { capsuleSource })
                CompositionLocalProvider(LocalGlassMenuExit provides requestExit,
                    LocalGlassMenuImmediate provides requestImmediate,
                    LocalGlassMenuChild provides { key, action -> requestChild(childBackdrop, underlay, key, action) },
                    LocalGlassMenuPage provides { action -> requestPage(foregroundBackdrop != null, action) },
                    LocalGlassMenuCatalog provides { action -> requestCatalog(childBackdrop, action) },
                    LocalGlassMenuRetainsChildren provides (retainMenuOnChildReturn && referenceChildCards && inline),
                    LocalGlassMenuRetainedChildKeys provides (if (referenceChildCards && inline) retainChildReturnKeys else emptySet()),
                    LocalGlassMenuReturnTarget provides (keyedReturnTarget ?: opener.live)) {
                    Column(Modifier.then(if (menuForeground != null) Modifier.recordSurfaceVisual(menuForeground) else Modifier)
                        // The lens clips this embedded horizontal row as it opens.
                        // Keep the logos fixed to their actual slots while the glass moves.
                        .then(referenceExpansion?.contentModifier(preserveContentOrigin = elasticOutline,
                            refractContent = !sourceStrip)
                        ?: Modifier.graphicsLayer { alpha = if (useReferenceButtonMorph) 1f else GlassOptics.contentAlpha(readReveal()) })
                        .then(if (expandToLeft) Modifier else
                            Modifier.verticalScroll(rememberScrollState()).padding(vertical = verticalContentPadding)), content = content)
                }
            }
        }
        CompositionLocalProvider(LocalGlassReveal provides readReveal,
            LocalGlassBackgroundBackdrop provides underlay, LocalCoverBackdrop provides underlay) {
            if (underlay != null && drawGlassSurface) {
                ProvideNestedGlassBackdrop(body = underlay) { capture, completedMenu ->
                    // Avoid recording a full-screen nested composite FBO on every frame of ordinary
                    // menu open/close or non-retained child handoffs that sample the root underlay directly.
                    val captureNested = childHandoff?.retainForReturn == true ||
                        childHandoff?.referenceChildBackdrop === completedMenu || returningCarries.isNotEmpty() ||
                        (childHandoff == null && canRetainChildReturn && expanded && !actionClosing && reachedOpenEndpoint)
                    if (!captureNested) SideEffect {
                        completedMenu.coordinates = null
                        completedMenu.updateGeometry(null)
                    }
                    drawMenu(if (captureNested) capture else Modifier, if (captureNested) completedMenu else underlay)
                }
            } else {
                drawMenu(Modifier, underlay)
            }
        }
    }
    DisposableEffect(inline, inlineSlot, showMenu) {
        if (inline && showMenu && inlineSlot != null) inlineRegistry.register(inlineToken, inlineSlot)
        onDispose { inlineRegistry.remove(inlineToken) }
    }
    SideEffect {
        inlineSlot?.aboveChrome = compactButtonCard || embeddedIcon || capsuleSource
        inlineSlot?.content = if (inline && showMenu) ({
            val renderedBackdrop = LocalForegroundMenuBackdrop.current
            CompositionLocalProvider(callerLocals) {
                // Keep the settled menu at its entry button's edge while its returning shell
                // follows the live button. Never use a parent's last-touch or whole-bar top.
                val placementAnchor = if (anchorToReturnTarget) opener.entry?.bounds?.let {
                    IntRect(it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt())
                } ?: anchorBounds else anchorBounds
                OwnerInlineMenuScene(placementAnchor, margin, effectiveBottomLimitPx, alignToAnchorEnd,
                    expandToLeft = expandToLeft,
                    referenceButtonMorph = useReferenceButtonMorph,
                    attachToSourceEdge = anchorToReturnTarget && useReferenceButtonMorph,
                    anchorOpensDown = anchorOpensDown,
                    retiringInput = ordinaryRetiring,
                    reopenInputNow = sourceCanReopen.takeIf { releaseOrdinaryDismissalInput },
                    shieldBackground = !useReferenceButtonMorph || ownsBackgroundInput,
                    reopenSource = useReferenceButtonMorph && expanded && actionClosing && !selectionPending && childHandoff == null,
                    sourceAnchor = { opener.live() ?: opener.entry },
                    movingBounds = { referenceExpansion?.paintedBoundsInScreen() }, onReopen = reopenDismissal,
                    canDismiss = (expanded && !actionClosing && childHandoff == null) || retainedChildReturning,
                    backCancelsSelection = capsuleSource && expanded && selectionPending && childHandoff == null,
                    onBackStarted = startBack, onBackProgressed = updateBack, onBackFinished = finishBack,
                    onDismiss = { dismiss(false) },
                    onPlacement = { origin = it }) { menuScene(it, renderedBackdrop) }
            }
        }) else null
    }
    if (showMenu && !inline) {
        Popup(popupPositionProvider = position, onDismissRequest = { dismiss(false) },
            properties = if (ordinaryRetiring()) PopupProperties(
                flags = android.view.WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            ) else PopupProperties(focusable = !continuousCatalog)) {
            FollowDisplayRefreshRate()
            if (Build.VERSION.SDK_INT >= 34 && !continuousCatalog && !ordinaryRetiring()) {
                GlassPopupBackPreview(startBack, updateBack, finishBack)
            }
            menuScene(Modifier.followDisplayRefreshRate(), standaloneBackdrop)
        }
    }
}

@RequiresApi(34)
@Composable
private fun GlassPopupBackPreview(onStarted: () -> Unit, onProgressed: (Float) -> Unit,
    onFinished: (Boolean) -> Unit) {
    val view = LocalView.current
    val start by rememberUpdatedState(onStarted)
    val update by rememberUpdatedState(onProgressed)
    val finish by rememberUpdatedState(onFinished)
    DisposableEffect(view) {
        var dispatcher: OnBackInvokedDispatcher? = null
        var started = false
        val callback = object : OnBackAnimationCallback {
            override fun onBackStarted(backEvent: BackEvent) { started = true; start() }
            override fun onBackProgressed(backEvent: BackEvent) { update(cardBackPreviewProgress(backEvent.progress)) }
            override fun onBackCancelled() { started = false; finish(false) }
            override fun onBackInvoked() { started = false; finish(true) }
        }
        // Compose installs a commit-only callback at popup attach. Add actual progress
        // at the same priority afterwards, keeping Compose's older Back/Escape fallback.
        val connect = Runnable {
            dispatcher = view.findOnBackInvokedDispatcher()?.also {
                it.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
            }
        }
        view.post(connect)
        onDispose {
            view.removeCallbacks(connect)
            dispatcher?.unregisterOnBackInvokedCallback(callback)
            if (started) finish(false)
        }
    }
}

/** Live owner-local placement uses Popup's existing geometry and keeps row interaction. */
@Composable
private fun OwnerInlineMenuScene(
    anchor: IntRect, margin: Int, bottomLimitPx: Int?, alignToAnchorEnd: Boolean, canDismiss: Boolean,
    referenceButtonMorph: Boolean = false,
    expandToLeft: Boolean = false,
    attachToSourceEdge: Boolean = false,
    anchorOpensDown: Boolean = false,
    retiringInput: (() -> Boolean)? = null,
    reopenInputNow: (() -> Boolean)? = null,
    shieldBackground: Boolean = true,
    reopenSource: Boolean = false,
    backCancelsSelection: Boolean = false,
    onBackStarted: () -> Unit, onBackProgressed: (Float) -> Unit, onBackFinished: (Boolean) -> Unit,
    sourceAnchor: () -> SurfaceAnchor? = { null }, movingBounds: () -> Rect? = { null },
    onReopen: () -> Unit = {},
    onDismiss: () -> Unit, onPlacement: (TransformOrigin) -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    var hostOrigin by remember { mutableStateOf(Offset.Zero) }
    val fromReducedBridge = LocalOnBackPressedDispatcherOwner.current is ReducedBackOwner
    val start by rememberUpdatedState(onBackStarted)
    val update by rememberUpdatedState(onBackProgressed)
    val finish by rememberUpdatedState(onBackFinished)
    PredictiveBackHandler(enabled = canDismiss || backCancelsSelection) { events ->
        var confirmed = false
        start()
        try {
            events.collect { update(cardBackPreviewProgress(it.progress, fromReducedBridge)) }
            confirmed = true
        } finally {
            finish(confirmed)
        }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { hostOrigin = it.localToScreen(Offset.Zero) }) {
        val menuContent: @Composable () -> Unit = {
        // Retired source controls never receive taps through a closing/waiting menu.
        // The actual new destination is a later sibling and receives its own input normally.
        if (shieldBackground) Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null,
            onClick = { if (canDismiss) onDismiss() }).clearAndSetSemantics { })
        Layout(content = {
            // The blank card consumes taps while child rows retain their own click handling.
            content(Modifier.pointerInput(Unit) { detectTapGestures(onTap = {}) })
        }, modifier = Modifier.fillMaxSize()) { measurables, constraints ->
            val localAnchor = IntRect(anchor.left - hostOrigin.x.toInt(), anchor.top - hostOrigin.y.toInt(),
                anchor.right - hostOrigin.x.toInt(), anchor.bottom - hostOrigin.y.toInt())
            val availableHeight = if (attachToSourceEdge) minOf(constraints.maxHeight - margin * 2,
                (bottomLimitPx?.minus(hostOrigin.y.toInt()) ?: constraints.maxHeight - margin) - margin)
                .coerceAtLeast(1) else (constraints.maxHeight - margin * 2).coerceAtLeast(1)
            val child = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0,
                maxWidth = (constraints.maxWidth - margin * 2).coerceAtLeast(1),
                maxHeight = availableHeight))
            val placement = anchoredSurfacePlacement(localAnchor,
                IntSize(constraints.maxWidth, constraints.maxHeight), IntSize(child.width, child.height),
                layoutDirection, margin, bottomLimitPx?.minus(hostOrigin.y.toInt()),
                preferEnd = alignToAnchorEnd, expandToLeft = expandToLeft)
            onPlacement(placement.origin)
            val offset = if (referenceButtonMorph && !expandToLeft) {
                val safe = Rect(margin.toFloat(), margin.toFloat(), (constraints.maxWidth - margin).toFloat(),
                    minOf(constraints.maxHeight - margin, bottomLimitPx?.minus(hostOrigin.y.toInt()) ?: Int.MAX_VALUE).toFloat())
                val source = Rect(localAnchor.left.toFloat(), localAnchor.top.toFloat(),
                    localAnchor.right.toFloat(), localAnchor.bottom.toFloat())
                val target = referenceCardMorphTarget(source, safe, child.width.toFloat(), child.height.toFloat(),
                    preferUp = !anchorOpensDown,
                    iconInset = if (attachToSourceEdge) localAnchor.width / 2f else 28.dp.toPx(),
                    rowInset = if (attachToSourceEdge) localAnchor.height / 2f else 30.dp.toPx()).target
                IntOffset(target.left.toInt(), target.top.toInt())
            } else placement.offset
            layout(constraints.maxWidth, constraints.maxHeight) { child.place(offset) }
        }
        }
        if (retiringInput != null) {
            // Includes the scrim, blank-card tap node, retiring motion clip and
            // every business row/scroll node; the original opener stays outside.
            Box(Modifier.paintOnlyRetiringScene(retiringInput).fillMaxSize()) { menuContent() }
        } else menuContent()
        SourceSurfaceReopenTarget(enabled = reopenSource || reopenInputNow != null,
            sourceAnchor = sourceAnchor,
            movingCardBounds = if (reopenInputNow != null) ({ Rect.Zero }) else movingBounds,
            onReopen = onReopen, sharedReopenOwner = true,
            // Keep exact source pieces placed while open, but outside hit testing
            // until a plain dismissal. A DOWN can reverse before the next frame.
            modifier = if (reopenInputNow != null)
                Modifier.paintOnlyRetiringScene { !reopenInputNow() } else Modifier,
            contentDescription = "重新展开菜单", testTag = "reference_menu_reopen_target")
    }
}

/**
 * A light editorial glass derived from the current artwork tint.
 *
 * Menus remain readable with the app's existing dark Material menu-item colors, while alpha is
 * intentionally below one so the surrounding artwork/page still influences the result.
 */
internal fun liquidGlassSurfaceColors(input: Color): List<Color> {
    val base = input.takeIf(::isUsableLiquidGlassColor) ?: FallbackLiquidGlassColor
    val softened = lerp(base.copy(alpha = 1f), Color(0xFF6F7F70), 0.12f)
    return listOf(
        lerp(softened, Color(0xFFF8F3EA), 0.80f).copy(alpha = 0.94f),
        lerp(softened, Color(0xFFECE5DD), 0.72f).copy(alpha = 0.91f),
        lerp(softened, Color(0xFFDDE4DC), 0.66f).copy(alpha = 0.89f),
    )
}

internal fun liquidGlassBorderColors(input: Color): List<Color> {
    val base = input.takeIf(::isUsableLiquidGlassColor) ?: FallbackLiquidGlassColor
    return listOf(
        Color.White.copy(alpha = 0.72f),
        lerp(base.copy(alpha = 1f), Color.White, 0.58f).copy(alpha = 0.46f),
        Color.White.copy(alpha = 0.18f),
    )
}

private fun isUsableLiquidGlassColor(color: Color): Boolean =
    color != Color.Unspecified &&
        color.alpha.isFinite() && color.alpha > 0.01f &&
        color.red.isFinite() && color.green.isFinite() && color.blue.isFinite()

