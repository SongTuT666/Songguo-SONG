package com.songguomusic.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import com.songguomusic.app.ui.glass.UiLayerSpec
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.songguomusic.app.FollowDisplayRefreshRate
import com.songguomusic.app.followDisplayRefreshRate
import com.songguomusic.app.ui.motion.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Only the first sheet claimed from a reference More menu supplies this carrier. */
internal val LocalReferenceMenuSheetExpansion = staticCompositionLocalOf<ButtonGlassExpansion?> { null }

/** Measure the real glass boundary outside its moving child, retaining native body metrics. */
@Composable
internal fun MenuChildSheetGlass(
    shape: Shape,
    modifier: Modifier = Modifier,
    glassColor: Color = LocalLiquidGlassColor.current,
    backdropCapture: Modifier? = null,
    foregroundOverlay: (@Composable BoxScope.() -> Unit)? = null,
    surfaceTint: () -> Color = { Color.Transparent },
    content: @Composable BoxScope.() -> Unit,
) {
    val expansion = LocalReferenceMenuSheetExpansion.current
    if (expansion == null) {
        LiquidGlassOverlay(shape, modifier, glassColor, playbackBarMaterial = true, content = content)
        return
    }
    CompositionLocalProvider(LocalGlassReveal provides { 1f }, LocalPlaybackGlassOptics provides true) {
        TintedGlassContent {
            Layout(modifier = modifier.onGloballyPositioned { coordinates ->
                if (!coordinates.isAttached) return@onGloballyPositioned
                // This owner is never transformed: the child applies the only moving geometry.
                expansion.updateDestination(Rect(coordinates.localToScreen(Offset.Zero),
                    Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())))
            }, content = {
                Box(Modifier.then(expansion.motionModifier(trackSource = false))) {
                    val glassBody: @Composable BoxScope.() -> Unit = {
                        ReferenceButtonCardBackground(expansion.carrierShape(),
                            Modifier.matchParentSize().then(expansion.carrierModifier()), expansion,
                            surfaceTint = surfaceTint)
                        Box(Modifier.then(expansion.contentModifier()), content = content)
                    }
                    if (backdropCapture == null) glassBody() else Box(backdropCapture, content = glassBody)
                    if (foregroundOverlay != null) {
                        Box(Modifier.matchParentSize().then(expansion.contentModifier()), content = foregroundOverlay)
                    }
                }
            }) { measurables, constraints ->
                val body = measurables.single().measure(constraints)
                layout(body.width, body.height) { body.place(0, 0) }
            }
        }
    }
}

/** A bottom-aligned modal whose entire surface returns to its initiating screen coordinate. */
// Retain scrimColor for caller compatibility; only the sheet itself changes appearance.
@Suppress("UNUSED_PARAMETER")
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun SourceModalSheet(
    panelMotion: GlassPanelMotion,
    onDismissRequest: () -> Unit,
    scrimColor: Color,
    title: String = "评论",
    overlayHost: GlassDialogSiblingOverlayHost? = null,
    overlayTag: String = GlassDialogSiblingOverlayTag,
    rasterizeBackdrop: Boolean = false,
    parentBackdrop: CoverBackdrop? = null,
    focusContainerOnOpen: Boolean = false,
    contentRequestsFocusOnOpen: Boolean = false,
    softInputAdjustMode: Int? = null,
    content: @Composable () -> Unit,
) {
    val currentDismiss by rememberUpdatedState(onDismissRequest)
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val motion = LocalSongMotion.current
    val currentMotion by rememberUpdatedState(motion)
    val scope = rememberCoroutineScope()
    var drag by remember { mutableFloatStateOf(0f) }
    var crossedDismissThreshold by remember { mutableStateOf(false) }
    var height by remember { mutableFloatStateOf(1f) }
    var settling by remember { mutableStateOf<Job?>(null) }
    val threshold = with(density) { UiLayerSpec.SheetDismissThresholdDp.toPx() }
    val velocityThreshold = with(density) { UiLayerSpec.SheetDismissVelocityDpPerSec.toPx() }
    val referenceChild = panelMotion.isReferenceMenuChild
    val referenceInput = panelMotion.referenceChildInput
    val automaticHost = if (referenceChild && android.os.Build.VERSION.SDK_INT >= 33)
        rememberGlassDialogSiblingOverlayHost() else null
    // Choose a real Window once per presentation; host loss never migrates this sheet.
    val siblingHost = remember {
        (overlayHost ?: automaticHost)?.takeIf { android.os.Build.VERSION.SDK_INT >= 33 && it.canAttach() }
    }
    // Reply floors and other ordinary sibling sheets need the same immediate
    // handoff as reference-menu children; they do not own a reference binding.
    val canReturnInput = siblingHost != null && (!referenceChild || referenceInput != null)
    val retiringInput: () -> Boolean = remember(canReturnInput, referenceChild, referenceInput, panelMotion) {
        { canReturnInput && if (referenceChild) referenceInput?.returningToBrowse == true else panelMotion.closing }
    }
    val paintOnly = retiringInput()
    val progressReader: () -> Float = remember(panelMotion, threshold) {
        { panelMotion.visualProgress * (1f - sheetPullPreviewProgress(drag, threshold)) }
    }
    val embeddedVisual = panelMotion.anchor?.takeIf { it.embeddedIcon }?.visual
    val commentVisual = embeddedVisual?.takeIf { it.commentGlyph }
    val elasticOutline = panelMotion.elasticReferenceChild
    val referenceExpansion = remember(panelMotion, referenceChild, motion.spatialMotionEnabled, density.density,
        elasticOutline) {
        if (!referenceChild || !motion.spatialMotionEnabled) null else ButtonGlassExpansion(
            progress = progressReader, anchor = { panelMotion.anchor },
            markDrawn = { panelMotion.drawStart.markDrawn() }, radius = with(density) { 30.dp.toPx() },
            density = density.density, profile = ButtonGlassExpansionProfile.POPOVER,
            expandedElevationDp = 12f, velocity = { panelMotion.visualVelocity },
            returnHandoff = panelMotion.sourceReturnHandoff,
            // ButtonGlassExpansion checks anchor()?.embeddedIcon dynamically so switching
            // from the menu row (open) to the 3-dot icon (close) never recreates the carrier.
            sourceIdentityEnabled = true,
            suppressSourceGlass = false,
            elasticCapsule = elasticOutline,
            elasticBottomDocked = elasticOutline,
            alignCarrierToOutline = elasticOutline,
            sourceShadowElevationDp = panelMotion.parentHandoff?.sourceShadowElevationDp,
            sourceOpticalProgress = panelMotion.parentHandoff?.sourceOpticalProgress)
    }
    DisposableEffect(referenceExpansion, commentVisual, embeddedVisual) {
        // Read the same signed spring as the shell. Its optical progress clamps out the
        // small negative travel that compresses the glyph as it catches the closing card.
        val readProgress = {
            if (panelMotion.drawStart.hasDrawn) progressReader() else 0f
        }
        if (referenceExpansion != null) commentVisual?.commentGlassProgress = readProgress
        if (embeddedVisual != null && commentVisual == null) embeddedVisual.embeddedReturnProgress = readProgress
        onDispose {
            if (commentVisual != null && commentVisual.commentGlassProgress === readProgress)
                commentVisual.commentGlassProgress = null
            if (embeddedVisual != null && embeddedVisual.embeddedReturnProgress === readProgress)
                embeddedVisual.embeddedReturnProgress = null
        }
    }
    val liquidLight = LocalSurfaceSource.current.settingsLiquidLight
    DisposableEffect(panelMotion, referenceChild, referenceInput, progressReader) {
        if (referenceChild) {
            panelMotion.referenceProgressReader = progressReader
            referenceInput?.bind(panelMotion, reopen = { panelMotion.reopen() })
        }
        onDispose {
            if (referenceChild) {
                if (panelMotion.referenceProgressReader === progressReader) panelMotion.referenceProgressReader = null
                referenceInput?.unbind(panelMotion)
            }
        }
    }
    DisposableEffect(panelMotion, referenceExpansion, liquidLight) {
        if (referenceExpansion != null) {
            panelMotion.referenceCardMotion = true
            panelMotion.elasticButtonMotion = elasticOutline
            liquidLight.bind(panelMotion, progressReader)
        }
        onDispose {
            if (referenceExpansion != null) liquidLight.unbind(panelMotion)
        }
    }
    val changeDrag: (Float) -> Float = { delta ->
        if (panelMotion.closing || panelMotion.parentBackGestureActive) 0f else {
            if (delta > 0f && drag == 0f) panelMotion.prepareReturn()
            settling?.cancel()
            val before = drag
            // Track raw pull distance cleanly for the dismiss threshold while sheetPullPreviewProgress
            // bounds the visible return excursion so the panel never collapses full-screen while held.
            val maxRawDrag = maxOf(threshold * 2.8f, height * 0.45f)
            drag = (drag + delta).coerceIn(0f, maxRawDrag)
            val nowCrossed = drag >= threshold
            if (nowCrossed != crossedDismissThreshold) {
                crossedDismissThreshold = nowCrossed
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            drag - before
        }
    }
    val finishDrag: (Float) -> Unit = { velocity ->
        if (!panelMotion.closing && drag > 0f) {
            crossedDismissThreshold = false
            if (drag >= threshold || velocity > velocityThreshold) {
                settling?.cancel()
                settling = scope.launch {
                    val p = panelMotion.visualProgress * (1f - sheetPullPreviewProgress(drag, threshold))
                    panelMotion.commitDrag(p, (-velocity / height).coerceIn(-4f, 0f)) { drag = 0f; currentDismiss() }
                }
            }
            else {
                settling?.cancel()
                settling = scope.launch {
                    val rebound = Animatable(drag)
                    var reboundVelocity = velocity
                    coroutineScope {
                        val complete = CompletableDeferred<Unit>()
                        val policy = launch {
                            snapshotFlow { currentMotion }.collectLatest { latestMotion ->
                                // Unified L5 cancel/rebound spring matching side-back cancelPreview.
                                rebound.animateTo(0f, latestMotion.referenceSurface(opening = true), initialVelocity = reboundVelocity) {
                                    drag = value.coerceAtLeast(0f)
                                    reboundVelocity = this.velocity
                                }
                                complete.complete(Unit)
                            }
                        }
                        try {
                            complete.await()
                        } finally {
                            policy.cancel()
                        }
                    }
                }
            }
        }
    }
    val currentChange by rememberUpdatedState(changeDrag)
    val currentFinish by rememberUpdatedState(finishDrag)
    val nested = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                if (source == NestedScrollSource.UserInput && available.y < 0f && drag > 0f)
                    Offset(0f, currentChange(available.y)) else Offset.Zero
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (source == NestedScrollSource.UserInput && available.y > 0f)
                    Offset(0f, currentChange(available.y)) else Offset.Zero
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (drag <= 0f) return Velocity.Zero
                currentFinish(available.y)
                return Velocity(0f, available.y)
            }
        }
    }
    val sceneContent: @Composable () -> Unit = {
        ProvideFloatingGlassBackdrop {
        BoundedReplyBackdropRasterization(rasterizeBackdrop && parentBackdrop == null)
        val entryFocus = remember { FocusRequester() }
        val currentContentFocusIntent by rememberUpdatedState(contentRequestsFocusOnOpen)
        val currentPaintOnly by rememberUpdatedState(paintOnly)
        // Give native modal entry a non-editor destination. This runs before the
        // content's explicit reply-focus effects, and never re-runs on re-grab.
        LaunchedEffect(focusContainerOnOpen) {
            if (focusContainerOnOpen && !currentContentFocusIntent && !currentPaintOnly)
                entryFocus.requestFocus()
        }
        var backJob by remember { mutableStateOf<Job?>(null) }
        DisposableEffect(panelMotion) { onDispose { panelMotion.parentBackGestureActive = false } }
        if (!paintOnly) ModalSheetBackInterceptor(
            onBack = {
                panelMotion.parentBackGestureActive = false
                backJob?.cancel()
                if (panelMotion.usesSpringBack) {
                    // A short vertical drag can coexist with a held Back. Carry its
                    // painted offset into the committed close without a jump.
                    if (drag > 0f) {
                        settling?.cancel()
                        val progress = panelMotion.visualProgress * (1f - sheetPullPreviewProgress(drag, threshold))
                        backJob = scope.launch { panelMotion.commitDrag(progress, 0f) {
                            drag = 0f
                            crossedDismissThreshold = false
                            panelMotion.dismissFromCompletedBack { currentDismiss() }
                        } }
                    } else panelMotion.dismissFromCompletedBack { currentDismiss() }
                } else backJob = scope.launch { panelMotion.commitPreview { currentDismiss() } }
            },
            onStarted = {
                backJob?.cancel()
                panelMotion.parentBackGestureActive = true
                settling?.cancel()
                val paintedStart = panelMotion.visualProgress * (1f - sheetPullPreviewProgress(drag, threshold))
                panelMotion.beginPreview(paintedStart)
                drag = 0f
                crossedDismissThreshold = false
            },
            onProgressed = {
                if (motion.animationsEnabled) panelMotion.preview(cardBackPreviewProgress(it))
            },
            onCancelled = {
                panelMotion.parentBackGestureActive = false
                backJob?.cancel()
                backJob = scope.launch { panelMotion.cancelPreview(motion) }
            },
        )
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        DisposableEffect(window, view, softInputAdjustMode) {
            window?.apply {
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(this, false)
                // Compose owns IME insets. Platform pan would lift the entire window as well,
                // leaving a second keyboard-sized gap underneath the comment composer.
                setSoftInputMode(softInputAdjustMode ?: android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                    android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    attributes = attributes.apply {
                        layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    attributes = attributes.apply { setFitInsetsTypes(0) }
                }
                statusBarColor = android.graphics.Color.TRANSPARENT
                navigationBarColor = android.graphics.Color.TRANSPARENT
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    isStatusBarContrastEnforced = false
                    isNavigationBarContrastEnforced = false
                }
                androidx.core.view.WindowCompat.getInsetsController(this, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
                setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.MATCH_PARENT)
                setDimAmount(0f)
                setWindowAnimations(0)
            }
            onDispose { }
        }
        // The native Dialog fallback must keep drawing during its close, but must
        // stop owning touch and focus as soon as the close is committed. Restore
        // only flags added by this lease if the same panel is reopened.
        DisposableEffect(window, siblingHost, panelMotion.closing) {
            if (window == null || siblingHost != null || !panelMotion.closing) {
                onDispose { }
            } else {
                val imeVisible = androidx.core.view.ViewCompat.getRootWindowInsets(view)
                    ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
                val flags = android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    (if (imeVisible) android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM else 0)
                val added = flags and window.attributes.flags.inv()
                if (added != 0) window.addFlags(added)
                // A normally closed Dialog is about to leave the window manager;
                // do not briefly give it focus again while it is being disposed.
                onDispose { if (added != 0 && !panelMotion.closing) window.clearFlags(added) }
            }
        }
        Box(Modifier.fillMaxSize().followDisplayRefreshRate()
            .then(if (focusContainerOnOpen) Modifier.focusRequester(entryFocus).focusable() else Modifier)
            .semantics { testTagsAsResourceId = true }) {
            // Keep the real page unchanged; this transparent layer still owns modal dismissal.
            if (!paintOnly) Box(Modifier.matchParentSize()
                .clickable(interactionSource = null, indication = null,
                    enabled = !panelMotion.closing, onClick = onDismissRequest)
                .clearAndSetSemantics { })
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .then(if (canReturnInput) Modifier.paintOnlyRetiringScene(retiringInput) else Modifier)
                    .onSizeChanged { height = it.height.toFloat().coerceAtLeast(1f) }
                    .then(if (referenceChild) {
                        if (referenceExpansion == null) Modifier.drawWithContent {
                            drawContent()
                            panelMotion.drawStart.markDrawn()
                        } else Modifier
                    } else Modifier.sourceSurfaceMotion(
                        progress = progressReader,
                        source = panelMotion.source,
                        exitToBottom = panelMotion.exitToBottom,
                        anchor = panelMotion.anchor,
                        cornerRadius = UiLayerSpec.ModalSheetCornerRadius,
                        drawStart = panelMotion.drawStart,
                        sourceRole = com.songguomusic.app.ui.motion.SurfaceSourceRole.REPLACE,
                        cardMorph = true,
                    )
                    .then(if (referenceExpansion != null &&
                        (elasticOutline || panelMotion.parentHandoff?.retainForReturn == true)) Modifier else Modifier.graphicsLayer {
                        val departure = 1f - progressReader()
                        val bottomRadius = (UiLayerSpec.ModalSheetCornerRadius.value * (departure * 6f).coerceIn(0f, 1f)).dp
                        shape = RoundedCornerShape(topStart = UiLayerSpec.ModalSheetCornerRadius, topEnd = UiLayerSpec.ModalSheetCornerRadius,
                            bottomStart = bottomRadius, bottomEnd = bottomRadius)
                        clip = true
                    })
                    .trackSurfaceSource())
                    .nestedScroll(nested)
                    .draggable(rememberDraggableState { currentChange(it) }, Orientation.Vertical,
                        enabled = !panelMotion.closing, onDragStopped = { currentFinish(it) })
                    .pointerInput(panelMotion.closing) {
                        if (panelMotion.closing) awaitPointerEventScope {
                            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    }
                    .testTag("source_modal_sheet")
                    .semantics {
                        paneTitle = title
                        dismiss { if (!panelMotion.closing) currentDismiss(); true }
                    },
                ) {
                    CompositionLocalProvider(
                        LocalGlassReveal provides (if (referenceChild) ({ 1f }) else progressReader),
                        // A nested, unrelated reply sheet must not borrow its parent's carrier.
                        LocalReferenceMenuSheetExpansion provides referenceExpansion,
                    ) {
                        content()
                    }
                }
            }
        }
    }
    }
    val backdrop = parentBackdrop?.takeIf { it.geometrySignal != null && !it.layer.isReleased }
        ?: rememberFloatingButtonCardBackdrop(
        retained = panelMotion.referenceChildBackdrop,
        allowRootCapture = true,
        inherited = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current,
    )
    val scene: @Composable () -> Unit = {
        if (backdrop != null || referenceChild) CompositionLocalProvider(
            LocalPopupCoverBackdrop provides backdrop, LocalCoverBackdrop provides backdrop,
        ) { sceneContent() } else sceneContent()
    }
    if (siblingHost != null) {
        GlassDialogSiblingOverlay(siblingHost,
            onHostLost = { currentDismiss() }, overlayTag = overlayTag,
            retiringInput = if (canReturnInput) retiringInput else null,
            softInputAdjustMode = softInputAdjustMode, content = scene)
    } else {
        Dialog(
            onDismissRequest = onDismissRequest,
            // The sheet's window back interceptor lets the IME consume the first Back.
            // 1.7.x's non-default-width branch caps height to screenHeightDp (excludes status bars).
            // Use window measurements and explicitly size the window, like Material's sheet host.
            properties = DialogProperties(usePlatformDefaultWidth = true, decorFitsSystemWindows = false,
                dismissOnBackPress = false, dismissOnClickOutside = false),
            content = {
                FollowDisplayRefreshRate()
                scene()
            },
        )
    }
}
