package com.songguomusic.app.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.songguomusic.app.lyrics.LyricsSettingsFluidPose
import com.songguomusic.app.lyrics.computeLyricsSettingsFluidPose
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SourceReturnHandoff
import com.songguomusic.app.ui.motion.SourceReturnReceipt
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.cardBackPreviewProgress
import com.songguomusic.app.ui.motion.motionFrameRate
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Shared spring-coupled state for source-anchored liquid-glass overlay cards. */
@Stable
internal class FluidAnchorGlassCardState<K : Any>(initialKind: K) {
    var present by mutableStateOf(false)
        private set
    var kind by mutableStateOf(initialKind)
        private set
    var closing by mutableStateOf(false)
        private set
    var session by mutableIntStateOf(0)
        private set
    var revision by mutableIntStateOf(0)
        private set
    var sourceAnchor by mutableStateOf<SurfaceAnchor?>(null)
        private set
    var targetBounds by mutableStateOf<Rect?>(null)
        private set
    var previewExit by mutableFloatStateOf(0f)
        private set
    var backGestureActive by mutableStateOf(false)
    private var needsReset = false
    private var pendingCommitAction: (() -> Unit)? = null

    val morphX = Animatable(0f)
    val morphY = Animatable(0f)
    val returnHandoff = SourceReturnHandoff()

    val motionActive: Boolean
        get() = present && (morphX.isRunning || morphY.isRunning || previewExit > 0f)

    fun consumeReset(): Boolean {
        if (!needsReset) return false
        needsReset = false
        return true
    }

    fun open(nextKind: K, anchor: SurfaceAnchor?) {
        if (anchor == null) return
        val sameCardReopen = present && kind == nextKind
        kind = nextKind
        sourceAnchor = anchor
        pendingCommitAction = null
        returnHandoff.reclaim()
        previewExit = 0f
        backGestureActive = false
        closing = false
        revision++
        if (!sameCardReopen) {
            session++
            needsReset = true
            targetBounds = null
            present = true
        }
    }

    fun reopen(anchor: SurfaceAnchor?) {
        if (anchor != null) sourceAnchor = anchor
        pendingCommitAction = null
        returnHandoff.reclaim()
        previewExit = 0f
        backGestureActive = false
        closing = false
        revision++
    }

    fun updateAnchor(anchor: SurfaceAnchor?) {
        if (anchor != null) sourceAnchor = anchor
    }

    fun reportTarget(bounds: Rect) {
        if (bounds.width > 0f && bounds.height > 0f && targetBounds != bounds) {
            targetBounds = bounds
        }
    }

    fun close(afterClose: (() -> Unit)? = null) {
        if (!present || closing) return
        backGestureActive = false
        pendingCommitAction = afterClose
        closing = true
        revision++
    }

    fun beginPreview() {
        if (!present || closing) return
        backGestureActive = true
    }

    fun setPreview(progress: Float) {
        if (!present || closing) return
        previewExit = progress.coerceIn(0f, 1f)
    }

    fun cancelPreview() {
        backGestureActive = false
        previewExit = 0f
    }

    fun commitPreview() {
        backGestureActive = false
        close()
    }

    suspend fun finishClosed(onDismissed: ((K) -> Unit)? = null) {
        if (!closing) return
        returnHandoff.handBack()
        if (!closing) return
        val finishedKind = kind
        val commit = pendingCommitAction
        pendingCommitAction = null
        present = false
        closing = false
        previewExit = 0f
        targetBounds = null
        if (commit != null) commit() else onDismissed?.invoke(finishedKind)
    }

    fun finishImmediately() {
        pendingCommitAction = null
        present = false
        closing = false
        previewExit = 0f
        backGestureActive = false
        targetBounds = null
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun <K : Any> FluidAnchorGlassOverlayHost(
    state: FluidAnchorGlassCardState<K>,
    host: GlassDialogSiblingOverlayHost,
    title: String,
    cardTag: String,
    glassColor: Color,
    sourceAnchor: () -> SurfaceAnchor?,
    cardCornerDp: Float,
    cardElevationDp: Float,
    cardMaxHeight: Dp,
    reopenContentDescription: String,
    reopenTestTag: String,
    dismissEnabled: Boolean = true,
    animateContentSize: Boolean = false,
    anchorSettledTopLeft: Boolean = false,
    requestInitialFocus: Boolean = false,
    outsideDismissOnDown: Boolean = false,
    reopenOutsideMotionScope: Boolean = false,
    glyphBoxSize: Dp = 44.dp,
    rotateGlyph: Boolean = false,
    onDismissed: ((K) -> Unit)? = null,
    glyphContent: @Composable BoxScope.(livePose: () -> LyricsSettingsFluidPose?) -> Unit,
    cardContent: @Composable ColumnScope.(canEdit: Boolean, requestClose: ((() -> Unit)?) -> Unit) -> Unit,
) {
    val latestSource by rememberUpdatedState(sourceAnchor)
    val latestMotion by rememberUpdatedState(LocalSongMotion.current)
    val latestDismissed by rememberUpdatedState(onDismissed)
    val latestDismissEnabled by rememberUpdatedState(dismissEnabled)
    val density = LocalDensity.current
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val backLease = remember(state) { GlassDialogBackLease() }

    SideEffect { state.updateAnchor(latestSource()) }
    DisposableEffect(state) {
        onDispose {
            backLease.dispose()
            state.backGestureActive = false
        }
    }

    val closeWithKeyboardCleanup: ((() -> Unit)?) -> Unit = { afterClose ->
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        state.close(afterClose)
    }

    LaunchedEffect(state.present, state.closing) {
        if (state.present && !state.closing && requestInitialFocus) {
            focus.requestFocus()
        } else if (state.closing) {
            keyboard?.hide()
            focusManager.clearFocus(force = true)
            host.ownerView.requestFocus()
        }
    }

    val targetReady = state.targetBounds != null
    LaunchedEffect(state.session, state.closing, targetReady, latestMotion.animationsEnabled) {
        if (!state.present) return@LaunchedEffect
        if (state.consumeReset()) {
            state.morphX.snapTo(0f)
            state.morphY.snapTo(0f)
        }
        if (!state.closing) {
            if (!targetReady) return@LaunchedEffect
            if (!latestMotion.animationsEnabled) {
                state.morphX.snapTo(1f)
                state.morphY.snapTo(1f)
            } else {
                coroutineScope {
                    launch {
                        state.morphX.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(0.68f, 360f, 0.0005f),
                        )
                    }
                    launch {
                        state.morphY.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(0.72f, 290f, 0.0005f),
                        )
                    }
                }
            }
        } else {
            val preview = state.previewExit
            if (preview > 0f) {
                val factor = 1f - 0.26f * preview
                state.morphX.snapTo((state.morphX.value * factor).coerceAtLeast(0f))
                state.morphY.snapTo((state.morphY.value * factor).coerceAtLeast(0f))
                state.cancelPreview()
            }
            if (!latestMotion.animationsEnabled || !targetReady) {
                state.morphX.snapTo(0f)
                state.morphY.snapTo(0f)
            } else {
                coroutineScope {
                    launch {
                        state.morphY.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(0.82f, 460f, 0.0005f),
                        )
                    }
                    launch {
                        state.morphX.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(0.80f, 390f, 0.0005f),
                        )
                    }
                }
            }
            if (state.closing && abs(state.morphX.value) <= 0.01f && abs(state.morphY.value) <= 0.01f) {
                state.finishClosed(latestDismissed)
            }
        }
    }

    val livePose by remember(state, density.density) {
        derivedStateOf {
            val source = state.sourceAnchor?.bounds ?: return@derivedStateOf null
            val target = state.targetBounds ?: source
            computeLyricsSettingsFluidPose(
                source = source,
                target = target,
                morphX = state.morphX.value,
                morphY = state.morphY.value,
                velocityX = state.morphX.velocity,
                velocityY = state.morphY.velocity,
                closing = state.closing,
                previewExit = state.previewExit,
                density = density.density,
            )
        }
    }

    val fullSource = state.sourceAnchor?.visual
    val sourceToken = remember { Any() }
    DisposableEffect(fullSource, state) {
        val conceal = {
            fullSource?.consumers?.set(sourceToken) { if (state.present) 1f else 0f }
            Unit
        }
        conceal()
        if (fullSource != null) {
            state.returnHandoff.bind(
                token = sourceToken,
                release = {
                    val painted = fullSource.awaitVisibleDraw(sourceToken)
                    fullSource.consumers.remove(sourceToken)
                    if (!fullSource.available || fullSource.replaced()) {
                        fullSource.cancelVisibleDraw(sourceToken, painted)
                        SourceReturnReceipt(null)
                    } else {
                        SourceReturnReceipt(painted) { fullSource.cancelVisibleDraw(sourceToken, painted) }
                    }
                },
                conceal = conceal,
            )
        }
        onDispose {
            state.returnHandoff.unbind(sourceToken)
            fullSource?.cancelVisibleDraw(sourceToken)
            fullSource?.consumers?.remove(sourceToken)
        }
    }

    val resolveBack = {
        val revision = state.revision
        GlassDialogBackTarget(
            onStarted = {
                if (latestDismissEnabled) {
                    keyboard?.hide()
                    state.beginPreview()
                }
            },
            onProgressed = {
                if (latestDismissEnabled && state.revision == revision && latestMotion.animationsEnabled) {
                    state.setPreview(cardBackPreviewProgress(it))
                }
            },
            onCancelled = { if (state.revision == revision) state.cancelPreview() },
            onCommitted = {
                if (latestDismissEnabled && state.revision == revision) {
                    focusManager.clearFocus(force = true)
                    state.commitPreview()
                }
            },
            onCommitWithoutPreview = {
                if (latestDismissEnabled && state.revision == revision) closeWithKeyboardCleanup(null)
            },
        )
    }
    val latestResolve by rememberUpdatedState(resolveBack)

    val focusContainerModifier = if (state.present && !state.closing) {
        if (requestInitialFocus) {
            Modifier.focusProperties { exit = { FocusRequester.Cancel } }
                .focusGroup()
                .focusRequester(focus)
                .focusable()
        } else {
            Modifier.focusGroup()
        }
    } else Modifier

    Box(Modifier.fillMaxSize().zIndex(105f).then(focusContainerModifier)) {
        key(state.session) {
            val bodyLayer = rememberGraphicsLayer()
            var recordedSize by remember { mutableStateOf(IntSize.Zero) }
            var overlayOrigin by remember { mutableStateOf(Offset.Zero) }

            CompositionLocalProvider(
                LocalModalSheetBackWindow provides host.window,
                LocalGlassComponent provides GlassComponent.OTHER,
                LocalPlaybackGlassOptics provides false,
                LocalGlassReveal provides { livePose?.glassPose?.opticalProgress ?: 0f },
            ) {
                ModalSheetBackInterceptor(
                    onBack = { backLease.commit { latestResolve() } },
                    onStarted = { backLease.start { latestResolve() } },
                    onProgressed = { backLease.progress(it) },
                    onCancelled = { backLease.cancel() },
                )

                ProvideFloatingGlassBackdrop {
                    Box(
                        Modifier.fillMaxSize()
                            .motionFrameRate { state.motionActive }
                            .onGloballyPositioned { overlayOrigin = it.localToScreen(Offset.Zero) },
                    ) {
                        if (!state.closing && dismissEnabled) {
                            FluidCardOutsideShield(
                                cardBounds = { livePose?.glassPose?.bounds },
                                dismissOnDown = outsideDismissOnDown,
                                onOutsideTap = { closeWithKeyboardCleanup(null) },
                            )
                        }

                        val glassAnchorProvider = remember(state) {
                            { state.sourceAnchor?.copy(embeddedIcon = false) }
                        }
                        val expansion = remember(state, density.density, cardCornerDp, cardElevationDp) {
                            ButtonGlassExpansion(
                                progress = { livePose?.glassPose?.opticalProgress ?: 0f },
                                anchor = glassAnchorProvider,
                                markDrawn = {},
                                radius = with(density) { cardCornerDp.dp.toPx() },
                                density = density.density,
                                profile = ButtonGlassExpansionProfile.POPOVER,
                                expandedElevationDp = cardElevationDp,
                                velocity = { livePose?.glassPose?.opticalVelocity ?: 0f },
                                returnHandoff = state.returnHandoff,
                                poseProvider = { livePose?.glassPose },
                                sourceIdentityEnabled = false,
                                alignCarrierToOutline = true,
                                accountFusionEnabled = true,
                            )
                        }
                        val contentPaint = remember { Paint() }
                        val aperturePath = remember { Path() }
                        val contentBlur = remember(density.density) { sharedTravelContentBlur(density.density) }

                        Layout(
                            modifier = Modifier.fillMaxSize(),
                            content = {
                                Box(
                                    Modifier.graphicsLayer {
                                        val pose = livePose
                                        scaleX = pose?.overshootScaleX ?: 1f
                                        scaleY = pose?.overshootScaleY ?: 1f
                                        clip = false
                                    }.then(expansion.motionModifier(trackSource = false)).drawWithContent {
                                        drawContent()
                                        val pose = livePose ?: return@drawWithContent
                                        val glass = pose.glassPose
                                        val alpha = glass.contentAlpha
                                        if (!bodyLayer.isReleased && recordedSize.width > 0 &&
                                            recordedSize.height > 0 && alpha > 0.001f
                                        ) {
                                            val aperture = glass.bounds.translate(center - glass.shellBounds.center)
                                            aperturePath.reset()
                                            aperturePath.addRoundRect(
                                                RoundRect(aperture, CornerRadius(glass.cornerRadiusPx)),
                                            )
                                            val blurIdx = (pose.contentBlur * (contentBlur.lastIndex.coerceAtMost(5)))
                                                .roundToInt().coerceIn(0, contentBlur.lastIndex)
                                            val blurEffect = contentBlur[blurIdx]
                                            if (bodyLayer.renderEffect !== blurEffect) {
                                                bodyLayer.renderEffect = blurEffect
                                            }
                                            clipPath(aperturePath) {
                                                val settledOpen = anchorSettledTopLeft && !state.closing &&
                                                    abs(glass.opticalProgress - 1f) < 0.015f
                                                val scaleFactor = if (settledOpen) 1f else pose.contentScale.coerceAtLeast(0.01f)
                                                val topLeft = if (settledOpen) {
                                                    aperture.topLeft
                                                } else {
                                                    aperture.center - Offset(
                                                        bodyLayer.size.width * scaleFactor * 0.5f,
                                                        bodyLayer.size.height * scaleFactor * 0.5f,
                                                    )
                                                }
                                                if (alpha < 0.999f) {
                                                    contentPaint.alpha = alpha
                                                    drawContext.canvas.saveLayer(aperture, contentPaint)
                                                }
                                                translate(topLeft.x, topLeft.y) {
                                                    if (scaleFactor == 1f) drawLayer(bodyLayer)
                                                    else scale(scaleFactor, scaleFactor, Offset.Zero) {
                                                        drawLayer(bodyLayer)
                                                    }
                                                }
                                                if (alpha < 0.999f) drawContext.canvas.restore()
                                            }
                                        }
                                    },
                                ) {
                                    SettingsReferenceGlassBackground(
                                        shape = RoundedCornerShape(cardCornerDp.dp),
                                        modifier = Modifier.matchParentSize().then(expansion.carrierModifier()),
                                        glassColor = glassColor,
                                        expansion = expansion,
                                        playbackMaterial = true,
                                        settingsTransmission = true,
                                    )
                                }
                            },
                        ) { measurables, constraints ->
                            val target = state.targetBounds ?: livePose?.glassPose?.bounds
                            val w = target?.width?.roundToInt()?.coerceAtLeast(1) ?: 1
                            val h = target?.height?.roundToInt()?.coerceAtLeast(1) ?: 1
                            val child = measurables.single().measure(Constraints.fixed(w, h))
                            if (target != null) expansion.updateDestination(target)
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                if (target != null) {
                                    child.place(
                                        (target.left - overlayOrigin.x).roundToInt(),
                                        (target.top - overlayOrigin.y).roundToInt(),
                                    )
                                }
                            }
                        }

                        CompositionLocalProvider(
                            LocalGlassDarkInk provides true,
                            LocalModalSheetBackWindow provides null,
                        ) {
                            GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
                                SettingsCardPlacement(
                                    anchor = { state.sourceAnchor },
                                    onPlaced = state::reportTarget,
                                    placeContent = { !state.closing },
                                    horizontalPadding = PageCardMetrics.HorizontalPadding,
                                ) {
                                    val morphClipShape = remember(state) {
                                        object : Shape {
                                            override fun createOutline(
                                                size: Size,
                                                layoutDirection: LayoutDirection,
                                                density: Density,
                                            ): Outline {
                                                val live = livePose?.glassPose
                                                    ?: return Outline.Rectangle(Rect(0f, 0f, size.width, size.height))
                                                val left = (size.width - live.bounds.width) * 0.5f
                                                val top = (size.height - live.bounds.height) * 0.5f
                                                return Outline.Rounded(
                                                    RoundRect(
                                                        Rect(left, top, left + live.bounds.width, top + live.bounds.height),
                                                        CornerRadius(live.cornerRadiusPx),
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                    val canEdit = !state.closing && !state.backGestureActive
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .heightIn(max = cardMaxHeight)
                                            .then(
                                                if (animateContentSize) {
                                                    Modifier.animateContentSize(
                                                        animationSpec = spring(dampingRatio = 0.68f, stiffness = 340f),
                                                    )
                                                } else Modifier,
                                            )
                                            .graphicsLayer {
                                                val live = livePose?.glassPose
                                                val native = state.targetBounds
                                                if (live == null || native == null) {
                                                    alpha = 0f
                                                } else {
                                                    val offset = live.bounds.center - native.center
                                                    translationX = offset.x
                                                    translationY = offset.y
                                                    alpha = 1f
                                                    shape = morphClipShape
                                                    clip = true
                                                }
                                            }
                                            .pointerInput(state) {
                                                awaitEachGesture {
                                                    val down = awaitFirstDown(
                                                        requireUnconsumed = false,
                                                        pass = PointerEventPass.Initial,
                                                    )
                                                    val interactive = !state.closing &&
                                                        (livePose?.glassPose?.contentAlpha ?: 0f) >= 0.45f
                                                    if (!interactive) {
                                                        down.consume()
                                                        do {
                                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                                            event.changes.forEach { it.consume() }
                                                        } while (event.changes.any { it.pressed })
                                                    }
                                                }
                                            }
                                            .drawWithContent {
                                                bodyLayer.record { this@drawWithContent.drawContent() }
                                                if (recordedSize != bodyLayer.size) recordedSize = bodyLayer.size
                                            }
                                            .then(if (!state.closing) Modifier else Modifier.clearAndSetSemantics {})
                                            .testTag(cardTag)
                                            .semantics { paneTitle = title },
                                    ) {
                                        cardContent(canEdit, closeWithKeyboardCleanup)
                                    }
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(glyphBoxSize)
                                .zIndex(110f)
                                .graphicsLayer {
                                    val pose = livePose
                                    if (state.returnHandoff.sourceOwnsPixels || pose == null || pose.glyphAlpha <= 0.001f) {
                                        alpha = 0f
                                        renderEffect = null
                                    } else {
                                        val localCenter = pose.glyphCenter - overlayOrigin
                                        translationX = localCenter.x - size.width * 0.5f
                                        translationY = localCenter.y - size.height * 0.5f
                                        scaleX = pose.glyphScale.coerceAtLeast(0.01f)
                                        scaleY = pose.glyphScale.coerceAtLeast(0.01f)
                                        if (rotateGlyph) rotationZ = pose.glyphRotationDeg
                                        alpha = pose.glyphAlpha
                                        val blurIdx = (pose.glyphBlur * (contentBlur.lastIndex.coerceAtMost(4)))
                                            .roundToInt().coerceIn(0, contentBlur.lastIndex)
                                        renderEffect = contentBlur[blurIdx]
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            glyphContent { livePose }
                        }

                        if (!reopenOutsideMotionScope) {
                            SourceSurfaceReopenTarget(
                                enabled = state.closing,
                                sourceAnchor = latestSource,
                                movingCardBounds = { livePose?.glassPose?.bounds ?: Rect.Zero },
                                keyboardSelectable = false,
                                contentDescription = reopenContentDescription,
                                testTag = reopenTestTag,
                                onReopen = { state.reopen(latestSource()) },
                            )
                        }
                    }
                }
            }
        }

        if (reopenOutsideMotionScope) {
            Box(Modifier.fillMaxSize().zIndex(120f)) {
                SourceSurfaceReopenTarget(
                    enabled = state.closing,
                    sourceAnchor = { latestSource() },
                    movingCardBounds = { Rect.Zero },
                    keyboardSelectable = state.present,
                    onReopen = { state.reopen(latestSource()) },
                    sharedReopenOwner = true,
                    contentDescription = reopenContentDescription,
                    testTag = reopenTestTag,
                )
            }
        }
    }
}

@Composable
internal fun FluidCardOutsideShield(
    cardBounds: () -> Rect?,
    dismissOnDown: Boolean,
    onOutsideTap: () -> Unit,
) {
    val latestBounds by rememberUpdatedState(cardBounds)
    val latestDismiss by rememberUpdatedState(onOutsideTap)
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val base = Modifier.fillMaxSize().onGloballyPositioned { coordinates[0] = it }
    if (dismissOnDown) {
        Box(
            base.clearAndSetSemantics {}.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Main)
                    val screenPoint = coordinates[0]?.takeIf { it.isAttached }?.localToScreen(down.position)
                    val bounds = latestBounds()
                    val inside = screenPoint != null && bounds != null && bounds.contains(screenPoint)
                    down.consume()
                    if (!inside) latestDismiss()
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            },
        )
    } else {
        Box(
            base.pointerInput(Unit) {
                detectTapGestures { offset ->
                    val screenPoint = coordinates[0]?.takeIf { it.isAttached }?.localToScreen(offset)
                        ?: return@detectTapGestures
                    val bounds = latestBounds()
                    if (bounds == null || !bounds.contains(screenPoint)) latestDismiss()
                }
            },
        )
    }
}
