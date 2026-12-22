package com.songguomusic.app.ui.screens.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Transition
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.CustomPageBackgroundImage
import com.songguomusic.app.ui.components.ImmersiveArtworkBackground
import com.songguomusic.app.ui.components.LocalArtworkDiffusion
import com.songguomusic.app.ui.components.LocalCustomPageBackground
import com.songguomusic.app.ui.components.onboardingAnchor
import com.songguomusic.app.ui.components.pageSceneBackground
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.glass.UiLayerSpec
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.PlayerCoverPresentation
import kotlin.math.abs

internal enum class PlayerUpperStage {
    ARTWORK,
    LYRICS,
    QUEUE_FROM_ARTWORK,
    QUEUE_FROM_LYRICS,
}

internal const val LyricsArtworkBlendMillis = 290
internal const val LyricsExitMillis = 135
internal const val ArtworkReturnMillis = 255

internal val PlayerUpperStage.isQueue: Boolean
    get() = this == PlayerUpperStage.QUEUE_FROM_ARTWORK ||
        this == PlayerUpperStage.QUEUE_FROM_LYRICS

internal val PlayerUpperStage.lyricsModeSelected: Boolean
    get() = this == PlayerUpperStage.LYRICS || this == PlayerUpperStage.QUEUE_FROM_LYRICS

internal val PlayerUpperStage.usesHomeBackground: Boolean
    get() = this != PlayerUpperStage.ARTWORK

internal const val ARTWORK_DISMISS_DIRECTION_DOMINANCE = 1.2f

internal enum class ArtworkDismissDirection {
    PENDING,
    VERTICAL_DOWN,
    VERTICAL_UP,
    REJECTED,
}

/** Stable Full accepts a downward drag; a moving surface can be caught in either vertical direction. */
internal fun classifyArtworkDismissDirection(
    totalX: Float,
    totalY: Float,
    touchSlop: Float,
    allowUpward: Boolean = false,
): ArtworkDismissDirection {
    val horizontal = abs(totalX)
    val vertical = abs(totalY)
    if (maxOf(horizontal, vertical) < touchSlop) return ArtworkDismissDirection.PENDING

    return when {
        horizontal >= vertical * ARTWORK_DISMISS_DIRECTION_DOMINANCE ->
            ArtworkDismissDirection.REJECTED
        totalY < 0f && vertical >= horizontal * ARTWORK_DISMISS_DIRECTION_DOMINANCE ->
            if (allowUpward) ArtworkDismissDirection.VERTICAL_UP else ArtworkDismissDirection.REJECTED
        totalY > 0f && vertical >= horizontal * ARTWORK_DISMISS_DIRECTION_DOMINANCE ->
            ArtworkDismissDirection.VERTICAL_DOWN
        else -> ArtworkDismissDirection.PENDING
    }
}

/** Any real drag must cancel the artwork tap, even when it is horizontal or upward. */
internal fun shouldConsumeArtworkDrag(
    totalX: Float,
    totalY: Float,
    touchSlop: Float,
): Boolean = maxOf(abs(totalX), abs(totalY)) >= touchSlop

internal class LyricsFooterGeometry {
    var lyricStageTopPx by mutableFloatStateOf(Float.NaN)
    var footerTopPx by mutableFloatStateOf(Float.NaN)
    var footerBottomPx by mutableFloatStateOf(Float.NaN)
}

/** Draw only the prior diffuse layer over an opaque new background, avoiding a brightness dip. */
@Composable
internal fun PlayerTrackAmbient() {
    val next by rememberUpdatedState(LocalArtworkDiffusion.current)
    val motion = LocalSongMotion.current
    var current by remember { mutableStateOf(next) }
    var outgoing by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val fade = remember { Animatable(0f) }
    // The queue and lyrics share one opaque ambient scene. Finish a visible
    // pair before taking the latest prepared bitmap during a rapid skip.
    LaunchedEffect(motion) {
        if (outgoing != null) {
            fade.animateTo(0f, motion.optical(390))
            outgoing = null
        }
        snapshotFlow { next }.collect { incoming ->
            if (incoming !== current) {
                val previous = current.takeIf { motion.animationsEnabled && incoming != null }
                fade.snapTo(1f)
                outgoing = previous
                current = incoming
                if (previous != null) {
                    fade.animateTo(0f, motion.optical(390))
                    outgoing = null
                }
            }
        }
    }
    CompositionLocalProvider(LocalArtworkDiffusion provides current) {
        Box(Modifier.fillMaxSize().pageSceneBackground(null))
    }
    outgoing?.let { old ->
        CompositionLocalProvider(LocalArtworkDiffusion provides old) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }.pageSceneBackground(null))
        }
    }
}

@Composable
internal fun BoxScope.PlayerBackdropLayer(
    song: Song?,
    upperStage: PlayerUpperStage,
    upperStageTransition: Transition<PlayerUpperStage>,
    homeBackgroundProgress: State<Float>,
    coverPresentation: PlayerCoverPresentation?,
    commentsBodyBackdrop: CoverBackdrop?,
    artworkCapture: Modifier,
    artworkAreaEndFraction: Float,
    artworkGeometryReady: Boolean,
) {
    Box(
        Modifier
            .fillMaxSize()
            .drawWithContent {
                // Flatten static multi-layer artwork + mirrors + scrims into one GPU texture while settled.
                val artworkSettledOffscreen = upperStage == PlayerUpperStage.ARTWORK &&
                    !upperStageTransition.isRunning &&
                    coverPresentation?.active?.value != true &&
                    homeBackgroundProgress.value <= 0.001f
                val layer = commentsBodyBackdrop?.layer
                if (layer != null && !layer.isReleased) {
                    val w = size.width
                    val h = size.height
                    val bounded = w.isFinite() && h.isFinite() && w > 0f && h > 0f &&
                        w <= 4096f && h <= 4096f &&
                        kotlin.math.ceil(w.toDouble()).toLong() * kotlin.math.ceil(h.toDouble()).toLong() * 4L <= 20L * 1024L * 1024L
                    val target = if (artworkSettledOffscreen && bounded) {
                        CompositingStrategy.Offscreen
                    } else {
                        CompositingStrategy.Auto
                    }
                    if (layer.compositingStrategy != target) layer.compositingStrategy = target
                }
                drawContent()
            }
            .then(artworkCapture),
    ) {
        if (upperStageTransition.currentState.usesHomeBackground || upperStage.usesHomeBackground) {
            val customBackground = LocalCustomPageBackground.current
            Box(Modifier.matchParentSize().testTag("player_lyrics_home_background")) {
                if (customBackground == null) {
                    PlayerTrackAmbient()
                } else {
                    Box(Modifier.matchParentSize().pageSceneBackground(customBackground)) {
                        customBackground.let { CustomPageBackgroundImage(it) }
                    }
                }
            }
        }
        // Fade the complete artwork scene over the shared page background, keeping both
        // mirror seams in the same layer as the sharp cover throughout the handoff.
        ImmersiveArtworkBackground(
            uri = song?.albumArtUri,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                alpha = 1f - homeBackgroundProgress.value.coerceIn(0f, 1f)
            },
            fallbackSeed = song?.albumId ?: 0,
            artworkAreaEndFraction = artworkAreaEndFraction,
            transitionGeometryReady = upperStage != PlayerUpperStage.ARTWORK || artworkGeometryReady,
            backgroundOnly = upperStage != PlayerUpperStage.ARTWORK,
            // Lyrics and both in-player queue entries use the same scene fade.
            backgroundOnlyProgress = 0f,
        )
    }
}

@Composable
internal fun BoxScope.PlayerArtworkDismissGestureLayer(
    coverPresentation: PlayerCoverPresentation?,
    gestureCoordinates: Array<LayoutCoordinates?>,
    playerRootHeightPxProvider: () -> Int,
    onDismissDragStart: () -> Unit,
    onDismissDrag: (Float) -> Unit,
    onDismissDragEnd: (Float, Boolean) -> Unit,
    canReverseDismissGesture: () -> Boolean,
    onTapArtwork: () -> Unit,
) {
    val currentDragStart by rememberUpdatedState(onDismissDragStart)
    val currentDrag by rememberUpdatedState(onDismissDrag)
    val currentDragEnd by rememberUpdatedState(onDismissDragEnd)
    val currentCanReverseDismissGesture by rememberUpdatedState(canReverseDismissGesture)
    val dismissHaptics by rememberUpdatedState(LocalHapticFeedback.current)
    val latestHeightProvider by rememberUpdatedState(playerRootHeightPxProvider)

    // Zero-input anchor matching the sharp square album artwork area for onboarding spotlight.
    Box(
        Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 18.dp, start = 24.dp, end = 24.dp)
            .fillMaxWidth()
            .aspectRatio(1f)
            .onboardingAnchor("player_cover"),
    )
    // Preserve the original artwork tap target exactly; only the layer behind it changed.
    Box(
        Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .fillMaxHeight(0.72f)
            .graphicsLayer {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = 1f
                scaleY = 1f
                translationX = 0f
                translationY = 0f
                val bounds = coverPresentation?.artworkGestureBounds()
                if (bounds != null && size.width > 0f && size.height > 0f) {
                    translationX = bounds.left
                    translationY = bounds.top
                    scaleX = bounds.width / size.width
                    scaleY = bounds.height / size.height
                }
            }
            .onGloballyPositioned { gestureCoordinates[0] = it }
            .then(Modifier.testTag("player_artwork_gesture"))
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                    val trackedPointer = down.id
                    var completionSent = false
                    try {
                        // Freeze eligibility before grabbing the running session. A stable
                        // Full still reserves upward swipes; a moving Full can be caught
                        // in either vertical direction without restarting its gesture node.
                        val allowUpward = currentCanReverseDismissGesture()
                        currentDragStart()
                        fun rootPosition(position: androidx.compose.ui.geometry.Offset) =
                            gestureCoordinates[0]?.localToRoot(position) ?: position
                        var previousRoot = rootPosition(down.position)
                        val velocityTracker = VelocityTracker().apply {
                            addPosition(down.uptimeMillis, previousRoot)
                        }
                        var totalX = 0f
                        var totalY = 0f
                        var direction = ArtworkDismissDirection.PENDING
                        var cancelled = false
                        var pointerReleased = false
                        var dismissDetentFired = false
                        val dismissThresholdPx = ((latestHeightProvider().takeIf { it > 0 } ?: 1800) * 0.72f *
                            UiLayerSpec.PlayerPullDismissThresholdFraction)
                            .coerceAtLeast(1f)

                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } > 1) {
                                cancelled = true
                            }
                            val change = event.changes.firstOrNull { it.id == trackedPointer }
                            if (change == null) {
                                cancelled = true
                                break
                            }
                            // Compose turns native ACTION_CANCEL into a consumed synthetic
                            // release. Observe it before this detector consumes its own drag.
                            if (!change.pressed && change.isConsumed) cancelled = true

                            val root = rootPosition(change.position)
                            val delta = root - previousRoot
                            previousRoot = root
                            totalX += delta.x
                            totalY += delta.y
                            velocityTracker.addPosition(change.uptimeMillis, root)

                            if (!cancelled && direction == ArtworkDismissDirection.PENDING) {
                                direction = classifyArtworkDismissDirection(
                                    totalX = totalX,
                                    totalY = totalY,
                                    touchSlop = viewConfiguration.touchSlop,
                                    allowUpward = allowUpward,
                                )
                            }

                            // The transparent artwork layer is also the tap target for lyrics.
                            // Consume every established drag so a rejected horizontal/upward
                            // swipe cannot turn into a false click when the finger is released.
                            if (!cancelled && shouldConsumeArtworkDrag(
                                    totalX = totalX,
                                    totalY = totalY,
                                    touchSlop = viewConfiguration.touchSlop,
                                )
                            ) {
                                change.consume()
                            }

                            if (!cancelled && (direction == ArtworkDismissDirection.VERTICAL_DOWN ||
                                    direction == ArtworkDismissDirection.VERTICAL_UP)) {
                                currentDrag(totalY)
                                if (direction == ArtworkDismissDirection.VERTICAL_DOWN) {
                                    if (!dismissDetentFired && totalY >= dismissThresholdPx) {
                                        dismissDetentFired = true
                                        dismissHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    } else if (dismissDetentFired && totalY < dismissThresholdPx * 0.72f) {
                                        dismissDetentFired = false
                                    }
                                }
                            }
                            pointerReleased = !change.pressed
                        } while (!pointerReleased && !cancelled)

                        if (!cancelled &&
                            pointerReleased &&
                            (direction == ArtworkDismissDirection.VERTICAL_DOWN ||
                                direction == ArtworkDismissDirection.VERTICAL_UP)
                        ) {
                            val velocity = velocityTracker.calculateVelocity()
                            completionSent = true
                            currentDragEnd(velocity.y, false)
                        } else {
                            completionSent = true
                            currentDragEnd(0f, true)
                        }
                    } finally {
                        // Density, mode or node disposal can cancel awaitPointerEvent
                        // directly. Release its session once even without a final event.
                        if (!completionSent) currentDragEnd(0f, true)
                    }
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onTapArtwork() },
    )
}
