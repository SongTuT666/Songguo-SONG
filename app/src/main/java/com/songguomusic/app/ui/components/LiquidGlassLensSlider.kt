/*
 * Shared GPU backdrop-refracting Liquid Glass optical lens slider adapted from
 * Glass Island Android demo 1.4.0 MusicGlassSlider.kt. Apache-2.0 upstream
 * attribution remains in components/chrome/NOTICE.txt and LICENSE-APACHE-2.0.txt.
 */
package com.songguomusic.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.songguomusic.app.ui.components.chrome.ChromeMaterialRole
import com.songguomusic.app.ui.components.chrome.ChromeReadySource
import com.songguomusic.app.ui.components.chrome.SongChromeQuality
import com.songguomusic.app.ui.components.chrome.chromeReferenceGlass
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SongMotionScheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val LensSliderCapsule = RoundedCornerShape(percent = 50)
private val LensSliderRect = RoundedCornerShape(0.dp)
private val PearlCapsuleCalmBrush = Brush.verticalGradient(
    listOf(Color(0xFFFFFFFF), Color(0xFFF5F3EE), Color(0xFFE3DFD7)),
)

@Immutable
internal data class LiquidGlassLensSliderStyle(
    val height: Dp = 48.dp,
    val trackInset: Dp = 14.dp,
    val edgeExtent: Dp = 24.dp,
    val grabRadius: Dp = 24.dp,
    val trackBaseWidth: Dp = 4.dp,
    val trackPressDelta: Dp = 1.5.dp,
    val restThumbWidth: Dp = 8.dp,
    val restThumbHeight: Dp = 8.dp,
    val pressedThumbWidth: Dp = 40.dp,
    val pressedThumbHeight: Dp = 28.dp,
    val thicknessDelta: Float = 0.32f,
    val fallbackAlpha: Float = 0.18f,
    val glowAlpha: Float = 0.27f,
    val forceDarkLens: Boolean = false,
    val usePearlCalmFill: Boolean = false,
    val rimAlphaRest: Float = 0f,
    val rimAlphaPressed: Float = 0f,
) {
    companion object {
        val CompactDot = LiquidGlassLensSliderStyle()
        val PearlCapsule = LiquidGlassLensSliderStyle(
            height = 44.dp,
            trackInset = 16.dp,
            edgeExtent = 22.dp,
            grabRadius = 26.dp,
            trackBaseWidth = 5.dp,
            trackPressDelta = 1.8.dp,
            restThumbWidth = 26.dp,
            restThumbHeight = 16.dp,
            pressedThumbWidth = 44.dp,
            pressedThumbHeight = 28.dp,
            thicknessDelta = 0.34f,
            fallbackAlpha = 0.22f,
            glowAlpha = 0.30f,
            forceDarkLens = true,
            usePearlCalmFill = true,
            rimAlphaRest = 0.84f,
            rimAlphaPressed = 0.56f,
        )
    }
}

/** Skip unready backdrop recordings rather than briefly drawing an unrelated/grey optical input. */
internal fun Modifier.readyChromeGlassSource(source: Backdrop): Modifier = composed {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    onGloballyPositioned { coordinates = it }.drawWithContent {
        if (coordinates?.isAttached == true && (source as? ChromeReadySource)?.isReady(coordinates) != false) {
            drawContent()
        }
    }
}

/**
 * Real GPU backdrop-refracting Liquid Glass optical lens slider with continuous 120Hz tracking,
 * magnifying droplet morph on touch, and rubber-band elastic edge stretch.
 */
@Composable
internal fun LiquidGlassLensSlider(
    value: () -> Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
    trackAlpha: Float = 0.24f,
    disabledTrackAlpha: Float = 0.10f,
    fillAlpha: Float = 0.90f,
    disabledFillAlpha: Float = 0.30f,
    enabled: Boolean = true,
    guideFraction: Float? = null,
    style: LiquidGlassLensSliderStyle = LiquidGlassLensSliderStyle.CompactDot,
    onInteractionChange: (Boolean) -> Unit = {},
    onHorizontalDragChange: (Boolean) -> Unit = {},
    onValueStepHaptic: ((logical: Float, lastLogical: Float) -> Unit)? = null,
    onDragOrTapHaptic: (() -> Unit)? = null,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val material = rememberSongChromeNavigationMaterial()
    val policy = LocalSongMotion.current
    val reduced = !policy.spatialMotionEnabled || material?.quality == SongChromeQuality.Efficient
    val motion = remember(scope, reduced, policy) { GlassSliderPressure(scope, reduced, policy) }
    val currentValue by rememberUpdatedState(value)
    val currentChange by rememberUpdatedState(onValueChange)
    val currentInteraction by rememberUpdatedState(onInteractionChange)
    val currentHorizontalDrag by rememberUpdatedState(onHorizontalDragChange)
    val currentStepHaptic by rememberUpdatedState(onValueStepHaptic)
    val currentStartTapHaptic by rememberUpdatedState(onDragOrTapHaptic)
    val haptics = LocalHapticFeedback.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val trackBackdrop = rememberLayerBackdrop()
    val thumbBackdrop = material?.source?.let { rememberCombinedBackdrop(it, trackBackdrop) }
    val opticalSize = remember { mutableStateOf(Size.Zero) }
    val showGlass by remember(motion) { derivedStateOf { motion.pressure > 0.001f } }

    DisposableEffect(motion) {
        onDispose {
            currentHorizontalDrag(false)
            currentInteraction(false)
            motion.cancel()
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(style.height),
        contentAlignment = Alignment.CenterStart,
    ) {
        val inset = with(density) { style.trackInset.toPx() }.coerceAtMost(constraints.maxWidth / 3f)
        val length = (constraints.maxWidth - inset * 2f).coerceAtLeast(1f)
        val edgeExtent = with(density) { style.edgeExtent.toPx() }
        val grabRadius = with(density) { style.grabRadius.toPx() }
        fun clampedLogical(): Float = currentValue().coerceIn(0f, 1f)
        fun physicalFraction(): Float = if (isLtr) clampedLogical() else 1f - clampedLogical()
        fun centerX(): Float = inset + physicalFraction() * length + motion.edgeOffset

        Canvas(
            Modifier
                .fillMaxSize()
                .then(
                    if (showGlass && material != null && material.quality != SongChromeQuality.Efficient) {
                        Modifier.layerBackdrop(trackBackdrop)
                    } else Modifier,
                ),
        ) {
            val y = size.height / 2f
            val p = motion.pressure.coerceIn(0f, 1f)
            val width = (style.trackBaseWidth.value + style.trackPressDelta.value * p).dp.toPx()
            val end = inset + length
            drawLine(
                color = tint.copy(alpha = if (enabled) trackAlpha else disabledTrackAlpha),
                start = Offset(inset, y),
                end = Offset(end, y),
                strokeWidth = width,
                cap = StrokeCap.Round,
            )
            val fillX = inset + physicalFraction() * length
            val activeColor = tint.copy(alpha = if (enabled) fillAlpha else disabledFillAlpha)
            if (isLtr) {
                drawLine(activeColor, Offset(inset, y), Offset(fillX, y), width, StrokeCap.Round)
            } else {
                drawLine(activeColor, Offset(fillX, y), Offset(end, y), width, StrokeCap.Round)
            }
            if (enabled && guideFraction != null) {
                val guide = inset + (if (isLtr) guideFraction else 1f - guideFraction) * length
                drawCircle(Color.Black.copy(alpha = 0.34f), 3.25.dp.toPx(), Offset(guide, y))
                drawCircle(Color.White.copy(alpha = 0.96f), 2.dp.toPx(), Offset(guide, y))
            }
        }

        // Stable full-track pointer surface: local touch coordinates stay stable while the lens grows.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(enabled, isLtr, length, inset, motion) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                        val visualCenter = centerX()
                        val grabOffset = if (abs(down.position.x - visualCenter) <= grabRadius) {
                            down.position.x - visualCenter
                        } else 0f
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        val touchSlop = viewConfiguration.touchSlop
                        var horizontalOwner = false
                        currentInteraction(true)
                        try {
                            motion.press()
                            var lastLogical = clampedLogical()
                            fun fireStartOrTapTick() {
                                val custom = currentStartTapHaptic
                                if (custom != null) custom()
                                else haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            fun applyX(x: Float) {
                                val physical = x - inset - grabOffset
                                val bounded = physical.coerceIn(0f, length)
                                motion.dragEdge(physical - bounded, edgeExtent)
                                val logical = (if (isLtr) bounded / length else 1f - bounded / length).coerceIn(0f, 1f)
                                val stepHaptic = currentStepHaptic
                                if (stepHaptic != null) {
                                    stepHaptic(logical, lastLogical)
                                } else if ((logical == 0f && lastLogical > 0f) || (logical == 1f && lastLogical < 1f)) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                lastLogical = logical
                                currentChange(logical)
                            }
                            motion.updateTouch(down.position.x - centerX(), down.position.y - size.height / 2f)
                            while (true) {
                                val change = awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull {
                                    it.id == down.id
                                } ?: break
                                tracker.addPosition(change.uptimeMillis, change.position)
                                if (change.isConsumed) break
                                val dx = abs(change.position.x - down.position.x)
                                val dy = abs(change.position.y - down.position.y)
                                if (!horizontalOwner) {
                                    if (dy >= touchSlop && dy >= dx) break
                                    if (dx >= touchSlop && dx > dy) {
                                        horizontalOwner = true
                                        currentHorizontalDrag(true)
                                        fireStartOrTapTick()
                                    }
                                }
                                if (horizontalOwner) {
                                    applyX(change.position.x)
                                    motion.updateTouch(change.position.x - centerX(), change.position.y - size.height / 2f)
                                    change.consume()
                                } else if (!change.pressed) {
                                    applyX(change.position.x)
                                    fireStartOrTapTick()
                                    change.consume()
                                }
                                if (!change.pressed) break
                            }
                        } finally {
                            currentHorizontalDrag(false)
                            try {
                                motion.release(if (horizontalOwner) tracker.calculateVelocity().x else 0f)
                            } finally {
                                currentInteraction(false)
                            }
                        }
                    }
                },
        )

        Layout(
            modifier = Modifier
                .offset {
                    val p = motion.pressure.coerceIn(0f, 1f)
                    val width = with(density) { lerp(style.restThumbWidth.value, style.pressedThumbWidth.value, p).dp.toPx() }
                    val logicalX = inset + clampedLogical() * length +
                        (if (isLtr) motion.edgeOffset else -motion.edgeOffset)
                    IntOffset((logicalX - width / 2f).roundToInt(), 0)
                }
                .layout { measurable, _ ->
                    val p = motion.pressure.coerceIn(0f, 1f)
                    val width = with(density) { lerp(style.restThumbWidth.value, style.pressedThumbWidth.value, p).dp.roundToPx() }.coerceAtLeast(1)
                    val height = with(density) { lerp(style.restThumbHeight.value, style.pressedThumbHeight.value, p).dp.roundToPx() }.coerceAtLeast(1)
                    val child = measurable.measure(Constraints.fixed(width, height))
                    layout(width, height) { child.place(0, 0) }
                }
                .graphicsLayer { shape = LensSliderCapsule; clip = true },
            content = {
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (showGlass && material != null && thumbBackdrop != null) {
                                Modifier
                                    .readyChromeGlassSource(material.source)
                                    .chromeReferenceGlass(
                                        backdrop = thumbBackdrop,
                                        quality = material.quality,
                                        dark = if (style.forceDarkLens) true else material.dark,
                                        shape = LensSliderRect,
                                        role = ChromeMaterialRole.Lens,
                                        thickness = { 1f + style.thicknessDelta * motion.pressure.coerceIn(0f, 1f) },
                                        opticalSize = { opticalSize.value },
                                        opticalShape = { LensSliderCapsule },
                                    )
                            } else if (showGlass) {
                                Modifier
                                    .clearLiquidGlass(LensSliderCapsule)
                                    .background(Color.White.copy(alpha = style.fallbackAlpha), LensSliderCapsule)
                            } else Modifier,
                        )
                        .drawWithCache {
                            val maxRadius = size.maxDimension.coerceAtLeast(1f)
                            val glowBrush = Brush.radialGradient(
                                listOf(Color.White.copy(alpha = style.glowAlpha), Color.Transparent),
                                center = Offset.Zero,
                                radius = maxRadius,
                            )
                            val clipRoundPath = Path()
                            onDrawWithContent {
                                drawContent()
                                val p = motion.pressure.coerceIn(0f, 1f)
                                val actual = opticalSize.value
                                if (actual.width <= 0f || actual.height <= 0f) return@onDrawWithContent
                                val radius = CornerRadius(actual.minDimension / 2f)
                                if (p < 1f) {
                                    if (style.usePearlCalmFill) {
                                        drawRoundRect(
                                            brush = PearlCapsuleCalmBrush,
                                            size = actual,
                                            cornerRadius = radius,
                                            alpha = 1f - p,
                                        )
                                    } else {
                                        drawRoundRect(
                                            color = tint.copy(alpha = (1f - p) * if (enabled) 1f else 0.35f),
                                            size = actual,
                                            cornerRadius = radius,
                                        )
                                    }
                                }
                                if (p > 0.001f) {
                                    clipRoundPath.reset()
                                    clipRoundPath.addRoundRect(RoundRect(0f, 0f, actual.width, actual.height, radius))
                                    val cx = (actual.width / 2f + motion.touchX).coerceIn(0f, actual.width)
                                    val cy = (actual.height / 2f + motion.touchY).coerceIn(0f, actual.height)
                                    clipPath(clipRoundPath) {
                                        translate(cx, cy) {
                                            drawCircle(glowBrush, radius = actual.maxDimension, center = Offset.Zero, alpha = p)
                                        }
                                    }
                                }
                                if (style.rimAlphaRest > 0f || style.rimAlphaPressed > 0f) {
                                    drawRoundRect(
                                        color = Color.White.copy(alpha = lerp(style.rimAlphaRest, style.rimAlphaPressed, p)),
                                        size = actual,
                                        cornerRadius = radius,
                                        style = Stroke(width = 0.85.dp.toPx()),
                                    )
                                }
                            }
                        },
                )
            },
        ) { children, parentConstraints ->
            opticalSize.value = Size(parentConstraints.maxWidth.toFloat(), parentConstraints.maxHeight.toFloat())
            val child = children.single().measure(
                Constraints.fixed(
                    with(density) { style.pressedThumbWidth.roundToPx() },
                    with(density) { style.pressedThumbHeight.roundToPx() },
                ),
            )
            layout(parentConstraints.maxWidth, parentConstraints.maxHeight) { child.place(0, 0) }
        }
    }
}

@Stable
internal class GlassSliderPressure(
    private val scope: CoroutineScope,
    private val reduced: Boolean,
    private val policy: SongMotionScheme,
) {
    private val press = Animatable(0f)
    private val edge = Animatable(0f)
    private var pressJob: Job? = null
    private var edgeJob: Job? = null
    private var directEdge by mutableFloatStateOf(Float.NaN)
    private var edgeDerivative = 1f
    var touchX by mutableFloatStateOf(0f)
        private set
    var touchY by mutableFloatStateOf(0f)
        private set
    val pressure: Float get() = press.value
    val edgeOffset: Float get() = if (directEdge.isNaN()) edge.value else directEdge

    fun updateTouch(x: Float, y: Float) {
        touchX = x
        touchY = y
    }

    fun press() {
        edgeJob?.cancel()
        directEdge = edgeOffset
        animatePressure(1f)
    }

    fun dragEdge(overrun: Float, extent: Float) {
        val ratio = abs(overrun) / extent.coerceAtLeast(1f)
        directEdge = if (reduced) 0f else sign(overrun) * extent * 0.35f * ratio / (1f + ratio)
        edgeDerivative = if (reduced) 0f else 0.35f / ((1f + ratio) * (1f + ratio))
    }

    fun release(velocity: Float) {
        animatePressure(0f)
        val shown = edgeOffset
        val speed = if (abs(shown) > 0.01f) velocity * edgeDerivative else 0f
        edgeJob?.cancel()
        edgeJob = scope.launch {
            edge.snapTo(shown)
            directEdge = Float.NaN
            if (reduced) edge.snapTo(0f)
            else edge.animateTo(
                0f,
                policy.spatialSpring(1f, 480f, 0.01f),
                initialVelocity = speed.coerceIn(-1600f, 1600f),
            )
        }
    }

    private fun animatePressure(target: Float) {
        val velocity = press.velocity
        pressJob?.cancel()
        pressJob = scope.launch {
            if (reduced) press.snapTo(target)
            else press.animateTo(
                target,
                policy.spatialSpring(
                    if (target > 0f) 0.92f else 0.84f,
                    if (target > 0f) 1050f else 500f,
                    0.001f,
                ),
                initialVelocity = velocity,
            )
        }
    }

    fun cancel() {
        pressJob?.cancel()
        edgeJob?.cancel()
    }
}
