package com.songguomusic.app.ui.screens.home

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.songguomusic.app.data.prefs.HomeModule
import com.songguomusic.app.ui.components.ClearGlassInk
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassReveal
import com.songguomusic.app.ui.components.LocalPlaybackGlassOptics
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PlaybackGlassBackground
import com.songguomusic.app.ui.components.ReferenceButtonCardBackground
import com.songguomusic.app.ui.components.paintOnlyRetiringScene
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.motion.LocalPagerTapRecovery
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.consumeReorderRelease
import com.songguomusic.app.ui.theme.SongText as Text
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.sqrt

private val TrayShape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
private val LiftedCardShape = RoundedCornerShape(24.dp)

internal data class HomeTrayDragPreview(
    val module: HomeModule,
    val cardBounds: Rect,
    val pointerInWindow: Offset,
    val canDrop: Boolean,
)

private class TrayDrag(
    val module: HomeModule,
    val touchWithinCard: Offset,
    val cardSize: IntSize,
    firstPoint: Offset,
    val homeBounds: Rect,
    val restingTrayTop: Float,
) {
    var position by mutableStateOf(firstPoint)
    var canDrop by mutableStateOf(false)
    val dropTarget = HomeTrayDropTarget(firstPoint.y)

    fun bounds() = Rect(position - touchWithinCard, Size(cardSize.width.toFloat(), cardSize.height.toFloat()))
    fun preview() = HomeTrayDragPreview(module, bounds(), position, canDrop)
}

@Composable
internal fun BoxScope.HomeModuleTray(
    choices: List<HomeModule>,
    glassColor: Color,
    returningCard: HomeModuleReturn?,
    onRestore: (HomeModule, Rect?, Offset?) -> Boolean,
    onDismiss: () -> Unit,
    onDragPreview: (HomeTrayDragPreview?) -> Unit = {},
    cardContent: @Composable (HomeModule) -> Unit,
) {
    var homeBounds by remember { mutableStateOf(Rect.Zero) }
    var restingTrayBounds by remember { mutableStateOf(Rect.Zero) }
    var titleHeightPx by remember { mutableIntStateOf(0) }
    var originInWindow by remember { mutableStateOf(Offset.Zero) }
    var dragging by remember { mutableStateOf<TrayDrag?>(null) }
    var closing by remember { mutableStateOf(false) }
    var retreatOnClose by remember { mutableStateOf<Float?>(null) }
    var choicesOnClose by remember { mutableStateOf<List<HomeModule>?>(null) }
    var sentModule by remember { mutableStateOf<HomeModule?>(null) }
    val dismiss by rememberUpdatedState(onDismiss)
    val previewChanged by rememberUpdatedState(onDragPreview)
    val motion = LocalSongMotion.current
    val haptics = LocalHapticFeedback.current
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val backdrop = LocalCoverBackdrop.current ?: LocalGlassBackgroundBackdrop.current
    val referenceMaterial = Build.VERSION.SDK_INT >= 31 && backdrop != null
    val playbackMaterial = LocalGlassConfiguration.current != null
    val density = LocalDensity.current
    val sheetHeightPx = restingTrayBounds.height
    val measured = sheetHeightPx > 0f
    val targetReboundPx = with(density) { 12.dp.toPx() }
    val maxReboundPx = with(density) { 14.dp.toPx() }
    // Translate a normalized spring by the measured height. Tune its first rebound in physical pixels.
    val dampingDecay = -ln((targetReboundPx / sheetHeightPx.coerceAtLeast(1f)).coerceIn(.02f, .14f))
    val halfCycle = PI.toFloat()
    val openingDamping = dampingDecay / sqrt(dampingDecay * dampingDecay + halfCycle * halfCycle)
    val reveal = animateFloatAsState(
        targetValue = if (measured && !closing) 1f else 0f,
        animationSpec = motion.spatialSpring(
            dampingRatio = if (closing) .94f else openingDamping,
            stiffness = if (closing) 500f else 430f,
            visibilityThreshold = .001f,
        ),
        label = "homeTrayOpen",
    )
    val retreat = animateFloatAsState(
        targetValue = if (dragging != null) 1f else 0f,
        animationSpec = motion.spatialSpring(dampingRatio = .86f, stiffness = 430f, visibilityThreshold = .001f),
        label = "homeTrayRetreat",
    )
    fun clearDrag() {
        if (dragging == null) return
        dragging = null
        previewChanged(null)
    }
    DisposableEffect(Unit) {
        onDispose { clearDrag() }
    }
    val requestDismiss: () -> Unit = {
        if (!closing) {
            // Keep the retiring sheet at the height it had before the saved order changed.
            choicesOnClose = choices
            retreatOnClose = retreat.value.coerceIn(0f, 1f)
            clearDrag()
            closing = true
        }
    }
    val latestRequestDismiss by rememberUpdatedState(requestDismiss)
    val sheetClosed by remember(reveal) { derivedStateOf { reveal.value == 0f } }
    LaunchedEffect(closing, sheetClosed, returningCard != null) {
        if (closing && sheetClosed && returningCard == null) dismiss()
    }
    BackHandler(onBack = requestDismiss)

    val headerPx = with(density) { 68.dp.toPx() } + WindowInsets.statusBars.getTop(density)
    val navInsetPx = WindowInsets.navigationBars.getBottom(density)
    val dropGap = with(density) { 10.dp.toPx() }
    val bodyHeightPx = (sheetHeightPx - titleHeightPx - navInsetPx).coerceAtLeast(0f)
    fun retreatOffset() = (retreatOnClose ?: retreat.value.coerceIn(0f, 1f)) * bodyHeightPx
    fun restore(module: HomeModule, origin: Rect?, dropPoint: Offset? = null): Boolean {
        if (closing || !onRestore(module, origin, dropPoint)) return false
        sentModule = module
        requestDismiss()
        return true
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().zIndex(2f).onGloballyPositioned { coordinates ->
            homeBounds = coordinates.boundsInWindow()
            originInWindow = coordinates.localToWindow(Offset.Zero)
        },
    ) {
        fun updateDrag(drag: TrayDrag, point: Offset) {
            // The panel moves underneath a held pointer. Only a new pointer position can enter a drop target.
            if (point == drag.position) return
            drag.position = point
            // The playback dock is hidden while the drawer is up; its old padding is not a drop boundary.
            val canDrop = drag.dropTarget.update(point, drag.homeBounds, headerPx, navInsetPx.toFloat(),
                drag.restingTrayTop + retreatOffset(), dropGap, touchSlop)
            if (canDrop && !drag.canDrop) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            drag.canDrop = canDrop
            previewChanged(drag.preview())
        }

        Box(Modifier.fillMaxSize().graphicsLayer {
            val lifted = dragging != null || (retreatOnClose ?: 0f) > 0f
            alpha = reveal.value.coerceIn(0f, 1f) * if (lifted) .09f else .30f
        }
            .background(Color.Black).pointerInput(Unit) { detectTapGestures { latestRequestDismiss() } })

        CompositionLocalProvider(
            LocalPagerTapRecovery provides null,
            LocalGlassBackgroundBackdrop provides backdrop,
            LocalGlassReveal provides { reveal.value.coerceIn(0f, 1f) },
            LocalPlaybackGlassOptics provides (referenceMaterial || playbackMaterial),
        ) {
            // Keep the layout and the held card attached while the visible sheet slides down.
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = maxHeight * .52f)
                .onGloballyPositioned { restingTrayBounds = it.boundsInWindow() }) {
                Box(Modifier.fillMaxWidth()
                    .graphicsLayer {
                        alpha = if (measured && (motion.spatialMotionEnabled || !closing)) 1f else 0f
                        val openOffset = if (motion.spatialMotionEnabled) {
                            ((1f - reveal.value) * sheetHeightPx).coerceAtLeast(-maxReboundPx)
                        } else 0f
                        translationY = retreatOffset() + openOffset
                    }.clip(TrayShape)
                    .testTag("home_add_modules").semantics { paneTitle = "添加卡片" }
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
                    if (referenceMaterial) {
                        ReferenceButtonCardBackground(TrayShape, Modifier.matchParentSize(),
                            standaloneMenuProgress = if (motion.spatialMotionEnabled) ({ reveal.value.coerceIn(0f, 1f) }) else null)
                    } else {
                        PlaybackGlassBackground(TrayShape, Modifier.matchParentSize(), glassColor, readingSurface = true)
                    }
                    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                        Row(Modifier.fillMaxWidth().testTag("home_tray_header")
                            .onSizeChanged { titleHeightPx = it.height }
                            .padding(start = 20.dp, top = 4.dp, end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "添加卡片",
                                modifier = Modifier.weight(1f).then(
                                    if (dragging?.canDrop == true) Modifier.testTag("home_tray_valid_drop") else Modifier,
                                ),
                                color = ClearGlassInk,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            GlassIconButton(requestDismiss, Modifier.testTag("home_tray_close"), trackSource = false) {
                                Icon(Icons.Rounded.Close, contentDescription = "关闭添加卡片", tint = ClearGlassInk)
                            }
                        }
                        val displayedChoices = choicesOnClose ?: choices
                        if (displayedChoices.isNotEmpty()) {
                            LazyColumn(
                                Modifier.fillMaxWidth().testTag("home_tray_cards").drawWithContent {
                                    // Preserve the held item's layout, but leave only the header above the nav area.
                                    val retreatBy = retreatOffset()
                                    if (retreatBy == 0f) {
                                        drawContent()
                                    } else if (retreatBy < size.height) {
                                        clipRect(bottom = size.height - retreatBy) { this@drawWithContent.drawContent() }
                                    }
                                },
                                contentPadding = PaddingValues(top = 6.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                userScrollEnabled = !closing,
                            ) {
                                items(displayedChoices, key = HomeModule::id, contentType = { "home_tray_card" }) { module ->
                                    StoredHomeCard(
                                        module = module,
                                        enabled = !closing,
                                        lifted = dragging?.module == module,
                                        sent = sentModule == module,
                                        onClick = { origin -> restore(module, origin) },
                                        onLift = { position, touchWithinCard, size ->
                                            val drag = TrayDrag(module, touchWithinCard, size, position, homeBounds, restingTrayBounds.top)
                                            dragging = drag
                                            previewChanged(drag.preview())
                                        },
                                        onDrag = { point ->
                                            dragging?.takeIf { it.module == module }?.let { drag ->
                                                updateDrag(drag, point)
                                            }
                                        },
                                        onRelease = { completed ->
                                            val drag = dragging?.takeIf { it.module == module }
                                            if (drag != null &&
                                                !(completed && drag.canDrop && restore(module, drag.bounds(), drag.position))) {
                                                clearDrag()
                                            }
                                        },
                                        cardContent = cardContent,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val drag = dragging
        val flyingModule = returningCard?.module ?: drag?.module
        val cardSize = returningCard?.origin?.size ?: drag?.let { Size(it.cardSize.width.toFloat(), it.cardSize.height.toFloat()) }
        if (flyingModule != null && cardSize != null) key(flyingModule) {
            val width = with(density) { cardSize.width.toDp() }
            val height = with(density) { cardSize.height.toDp() }
            // Keep the same live preview at the same size when a drag becomes a return.
            Box(Modifier.align(AbsoluteAlignment.TopLeft).requiredSize(width, height).graphicsLayer {
                val pose = if (returningCard != null) {
                    val origin = returningCard.origin
                    homeModuleReturnPose(origin, returningCard.destination ?: origin,
                        returningCard.progress.value, maxReboundPx)
                } else checkNotNull(drag).bounds()
                translationX = pose.left - originInWindow.x
                translationY = pose.top - originInWindow.y
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = pose.width / cardSize.width
                scaleY = pose.height / cardSize.height
            }.then(if (returningCard != null) Modifier.testTag("home_tray_returning")
            else Modifier.testTag("home_tray_dragged").semantics { contentDescription = "正在拖动${flyingModule.title()}" })) {
                Box(Modifier.paintOnlyRetiringScene(true)) { cardContent(flyingModule) }
                if (returningCard == null && drag != null) {
                    Box(Modifier.matchParentSize()
                        .padding(horizontal = if (flyingModule.isCompact) 0.dp else PageCardMetrics.HorizontalPadding)
                        .border(
                            1.4.dp,
                            Color.White.copy(alpha = .56f),
                            if (flyingModule.isCompact) RoundedCornerShape(18.dp) else LiftedCardShape,
                        ))
                }
            }
        }
    }
}

@Composable
private fun StoredHomeCard(
    module: HomeModule,
    enabled: Boolean,
    lifted: Boolean,
    sent: Boolean,
    onClick: (Rect?) -> Unit,
    onLift: (Offset, Offset, IntSize) -> Unit,
    onDrag: (Offset) -> Unit,
    onRelease: (Boolean) -> Unit,
    cardContent: @Composable (HomeModule) -> Unit,
) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val tap by rememberUpdatedState(onClick)
    val lift by rememberUpdatedState(onLift)
    val updateDrag by rememberUpdatedState(onDrag)
    val release by rememberUpdatedState(onRelease)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compactHalfWidth = ((maxWidth - PageCardMetrics.HorizontalPadding * 2 - 6.dp) * 0.5f).coerceAtLeast(120.dp)
        val slotModifier = if (module.isCompact) {
            Modifier.padding(start = PageCardMetrics.HorizontalPadding).requiredSize(width = compactHalfWidth, height = 100.dp)
        } else {
            Modifier.fillMaxWidth()
        }
        Box(slotModifier) {
            Box(Modifier.graphicsLayer {
                alpha = when {
                    sent -> 0f
                    lifted -> .24f
                    else -> 1f
                }
            }.clearAndSetSemantics {}) { cardContent(module) }
            // The stored card is painted at its normal size. One overlay owns tap and lift input,
            // including over the preview's nested play, date and track controls.
            Box(Modifier.matchParentSize().testTag("home_module_add_${module.id}")
            .onGloballyPositioned { coordinates = it }
            .pointerInput(module, enabled) {
                if (!enabled) return@pointerInput
                fun windowPoint(local: Offset): Offset? = coordinates?.takeIf { it.isAttached }
                    ?.localToWindow(local)?.takeIf { it.x.isFinite() && it.y.isFinite() }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var heldAt = down.position
                    val handledBeforeHold = withTimeoutOrNull<Unit>(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull
                            // A swipe gets out of the way before scroll consumption, even on a list
                            // whose cards already fit. A return to the start cannot re-arm this press.
                            if (change.isConsumed || event.changes.count { it.pressed } > 1 ||
                                (change.position - down.position).getDistance() >= viewConfiguration.touchSlop
                            ) return@withTimeoutOrNull
                            if (!change.pressed) {
                                if (consumeReorderRelease(change)) tap(coordinates?.homeModuleBoundsInWindow())
                                return@withTimeoutOrNull
                            }
                            heldAt = change.position
                            val final = awaitPointerEvent(PointerEventPass.Final)
                            if (final.changes.firstOrNull { it.id == down.id }?.isConsumed != false) return@withTimeoutOrNull
                        }
                    }
                    if (handledBeforeHold != null) return@awaitEachGesture
                    val point = windowPoint(heldAt) ?: return@awaitEachGesture
                    val size = coordinates?.size ?: return@awaitEachGesture
                    lift(point, heldAt, size)
                    var completed = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (event.changes.count { it.pressed } > 1) break
                            if (!change.pressed) {
                                completed = consumeReorderRelease(change)
                                if (completed) windowPoint(change.position)?.let(updateDrag)
                                break
                            }
                            windowPoint(change.position)?.let(updateDrag)
                            change.consume()
                        }
                    } finally {
                        release(completed)
                    }
                }
            }
            .semantics {
                contentDescription = module.title()
                role = Role.Button
                if (!enabled) disabled()
                onClick(label = "添加${module.title()}") {
                    if (enabled) tap(coordinates?.homeModuleBoundsInWindow())
                    enabled
                }
            })
        }
    }
}
