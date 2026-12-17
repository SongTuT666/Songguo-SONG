package com.songguomusic.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.*
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.visibleSurfaceAnchor
import com.songguomusic.app.ui.motion.trackSurfaceSource
import com.songguomusic.app.ui.motion.rememberPagerTapTarget
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import com.songguomusic.app.ui.motion.AccountCardOpeningStiffness
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SongMotionScheme
import com.songguomusic.app.ui.motion.SongMotionDurations
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.songguomusic.app.ui.glass.GlassParameters
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.glass.demoGlassPressGrowth
import com.songguomusic.app.ui.glass.demoGlassSpringSpec
import kotlin.math.abs

/** Elastic contact feedback. Draw transforms never resize hit targets or add shadows. */
internal enum class GlassPressKind { Automatic, Icon, Capsule, Row, Card, Action }

internal fun glassActionPressScale(amount: Float, relativeTravel: Float = 1f): Float =
    1f - amount.coerceIn(-1f, 1.08f) * .135f * relativeTravel

internal fun glassActionPressSpec(motion: SongMotionScheme, rebound: Boolean) = motion.spatialSpring(
    dampingRatio = if (rebound) .63f else 1f,
    stiffness = if (rebound) AccountCardOpeningStiffness else 1530f,
    visibilityThreshold = .002f,
)

internal fun glassActionReleaseVelocity(amount: Float, velocity: Float, speed: Float): Float {
    // A held control has more distance to travel through rest before the outward peak.
    // A re-tap during that peak needs less impulse because it is already stretched.
    val travel = amount.coerceIn(-1f, 1f)
    val impulse = -(33f + 24f * travel) * speed
    val carry = (1f - abs(travel)) * 6f * speed
    return velocity.coerceIn(impulse - carry, impulse)
}

private data class GlassPressIndication(val motion: SongMotionScheme, val kind: GlassPressKind = GlassPressKind.Automatic, val recordSourceAnchor: Boolean = true, val parameters: GlassParameters? = null) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = GlassPressNode(interactionSource, motion, kind, recordSourceAnchor, parameters)
}

private class GlassPressNode(private val source: InteractionSource, private val motion: SongMotionScheme, private val kind: GlassPressKind, private val recordSourceAnchor: Boolean, private val parameters: GlassParameters?) :
    Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode, CompositionLocalConsumerModifierNode, PointerInputModifierNode {
    private val spatial = motion.spatialMotionEnabled
    private val animated = motion.animationsEnabled
    private var coordinates: LayoutCoordinates? = null
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) { this.coordinates = coordinates }
    private var amount = Animatable(0f)
    private var focus = Animatable(0f)
    private val contactTracker = GlassPressContactTracker()
    private val contactSamplesScratch = ArrayList<GlassPressContactSample>(4)
    private var contact by mutableStateOf<Offset?>(null)
    private var previousPointerTime = 0L
    private var pointerSpeed by mutableFloatStateOf(0f)
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (kind == GlassPressKind.Action || pass != PointerEventPass.Initial) return
        // Observation only: clickable still owns press eligibility, cancellation and click.
        contactSamplesScratch.clear()
        val changes = pointerEvent.changes
        for (i in changes.indices) {
            val change = changes[i]
            contactSamplesScratch.add(
                GlassPressContactSample(
                    id = change.id.value,
                    position = GlassPressContactPoint(change.position.x, change.position.y),
                    pressed = change.pressed,
                    changedToDown = change.changedToDownIgnoreConsumed(),
                    changedToUp = change.changedToUpIgnoreConsumed(),
                ),
            )
        }
        val observed = contactTracker.observe(contactSamplesScratch)
        val next = observed?.toOffset()
        val sample = pointerEvent.changes.firstOrNull { it.pressed }
        if (sample?.changedToDownIgnoreConsumed() == true) {
            // A new finger has no measured speed yet; never borrow the old gesture's tail.
            pointerSpeed = 0f
        } else if (sample != null && contact != null && next != null && previousPointerTime > 0L) {
            val elapsed = (sample.uptimeMillis - previousPointerTime).coerceAtLeast(1L)
            val speed = (next - checkNotNull(contact)).getDistance() * 1000f / elapsed
            pointerSpeed = if (elapsed > 100L || !speed.isFinite()) 0f
                else pointerSpeed + (speed - pointerSpeed) * .3f
        } else if (sample != null || amount.value == 0f) pointerSpeed = 0f
        // UP retains the bounded optical speed; the existing press amount supplies its
        // release decay instead of dropping the axis stretch in one pointer frame.
        previousPointerTime = sample?.uptimeMillis ?: 0L
        contact = next
    }
    override fun onCancelPointerInput() { resetPointerObservation() }
    override fun onDetach() { resetPointerObservation(clearContact = true) }
    override fun onReset() { resetPointerObservation(clearContact = true) }
    private val layerPaint = Paint()
    private var cachedGlowRadius = -1f
    private var cachedGlowBrush: Brush? = null

    private fun whiteRadialGlow(radius: Float): Brush {
        val existing = cachedGlowBrush
        if (existing != null && kotlin.math.abs(cachedGlowRadius - radius) < 0.5f) return existing
        val created = Brush.radialGradient(listOf(Color.White, Color.Transparent), center = Offset.Zero, radius = radius)
        cachedGlowRadius = radius
        cachedGlowBrush = created
        return created
    }

    private fun resetPointerObservation(clearContact: Boolean = false) {
        contactTracker.reset()
        previousPointerTime = 0L
        if (clearContact) {
            pointerSpeed = 0f
            contact = null
        }
    }
    private fun GlassPressContactPoint.toOffset(): Offset? =
        if (isFinite) Offset(x, y) else null
    override fun onAttach() {
        // The old node scope was cancelled on detach. Replace its presentation state
        // synchronously: suspending to reset it could delay this new source subscription.
        val attachedAmount = Animatable(0f)
        val attachedFocus = Animatable(0f)
        amount = attachedAmount
        focus = attachedFocus
        coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            // A detached/reused node can miss the old source's Release/Unfocus. Its new
            // collector owns no such contacts, so start neutral instead of keeping that pose.
            // Each collector captures its own instances; old cleanup cannot touch the new pose.
            val presses = mutableSetOf<PressInteraction.Press>()
            val focuses = mutableSetOf<FocusInteraction.Focus>()
            var animation: Job? = null
            var focusAnimation: Job? = null
            source.interactions.collect { event ->
                val wasPressed = presses.isNotEmpty()
                when (event) {
                    is PressInteraction.Press -> {
                        presses.add(event)
                        contact = contactTracker.press(event,
                            GlassPressContactPoint(event.pressPosition.x, event.pressPosition.y)).toOffset()
                        if (recordSourceAnchor) {
                            val opener = coordinates
                            val radius = with(currentValueOf(LocalDensity)) {
                                (if (kind == GlassPressKind.Row) 12.dp else 24.dp).toPx()
                            }
                            opener?.visibleSurfaceAnchor(radius)?.let { anchor ->
                                currentValueOf(LocalSurfaceSource).recordAnchor(anchor) { opener.visibleSurfaceAnchor(radius) }
                            }
                        }
                    }
                    is PressInteraction.Release -> {
                        presses.remove(event.press)
                        contact = contactTracker.release(event.press)?.toOffset()
                    }
                    is PressInteraction.Cancel -> {
                        presses.remove(event.press)
                        contact = contactTracker.cancel(event.press)?.toOffset()
                    }
                    is FocusInteraction.Focus -> focuses.add(event)
                    is FocusInteraction.Unfocus -> focuses.remove(event.focus)
                    else -> return@collect
                }
                if (event is FocusInteraction.Focus || event is FocusInteraction.Unfocus) {
                    focusAnimation?.cancel()
                    focusAnimation = launch {
                        attachedFocus.animateTo(if (focuses.isNotEmpty()) .55f else 0f, motion.fade())
                    }
                    return@collect
                }
                val pressed = presses.isNotEmpty()
                if (pressed == wasPressed) return@collect
                // Capture BEFORE cancellation: Animatable resets velocity when its job ends.
                val velocity = attachedAmount.velocity
                val currentAmount = attachedAmount.value
                animation?.cancel()
                animation = launch(start = CoroutineStart.UNDISPATCHED) {
                    when {
                        !animated -> attachedAmount.snapTo(if (pressed) 1f else 0f)
                        !spatial -> attachedAmount.animateTo(if (pressed) 1f else 0f,
                            motion.micro(SongMotionDurations.MICRO_SHORT))
                        kind == GlassPressKind.Action -> {
                            val released = event is PressInteraction.Release
                            // Scrollable controls can emit Press and Release in the same frame.
                            // Give a successful short tap the same rebound even before it squashes.
                            val initialVelocity = when (event) {
                                is PressInteraction.Release -> glassActionReleaseVelocity(
                                    currentAmount, velocity, motion.effectiveAnimationSpeed,
                                )
                                is PressInteraction.Cancel -> 0f
                                else -> velocity
                            }
                            attachedAmount.animateTo(
                                if (pressed) 1f else 0f, glassActionPressSpec(motion, rebound = released),
                                initialVelocity = initialVelocity,
                            )
                        }
                        else -> attachedAmount.animateTo(if (pressed) 1f else 0f,
                            // Retarget from the actual value/velocity. A short tap must not inject
                            // a minimum outward velocity and grow again after the finger lifts.
                            parameters?.let { p ->
                                val response = if (event is PressInteraction.Cancel) p.copy(releaseBounce = 0f) else p
                                demoGlassSpringSpec(response, animated, release = !pressed,
                                    animationSpeed = motion.normalizedAnimationSpeed)
                            } ?: motion.control(pressed || event is PressInteraction.Cancel, .001f),
                            initialVelocity = velocity)
                    }
                }
            }
        }
    }
    override fun ContentDrawScope.draw() {
        // Identity pivot transforms can still change subpixel text rasterization.
        // At the exact neutral state, render the original content directly.
        if (amount.value == 0f && focus.value == 0f) {
            drawContent()
            return
        }
        if (kind == GlassPressKind.Action) {
            // Match the travel of a round control on each edge, even for a wide play button.
            val displacement = if (spatial) amount.value else 0f
            val horizontal = glassActionPressScale(displacement, size.minDimension / size.width.coerceAtLeast(1f))
            val vertical = glassActionPressScale(displacement, size.minDimension / size.height.coerceAtLeast(1f))
            scale(horizontal, vertical, pivot = center) {
                this@draw.drawContent()
                if (focus.value > .001f) {
                    drawRoundRect(Color.White.copy(alpha = focus.value * .4f),
                        cornerRadius = CornerRadius(size.minDimension / 2), style = Stroke(1.dp.toPx()))
                }
            }
            return
        }
        val strength = maxOf(amount.value, focus.value).coerceIn(0f, 1f)
        val smallControl = kind == GlassPressKind.Icon || kind == GlassPressKind.Capsule ||
            (kind == GlassPressKind.Automatic && size.height <= 64.dp.toPx() && size.width <= 180.dp.toPx())
        val compactCard = size.height <= 240.dp.toPx()
        val rowControl = kind == GlassPressKind.Row ||
            (kind == GlassPressKind.Automatic && !smallControl && size.height <= 88.dp.toPx())
        val expansion = parameters?.let { demoGlassPressGrowth(it, size.width / density, size.height / density) } ?: when {
            smallControl && kind == GlassPressKind.Capsule -> .035f
            smallControl -> .045f
            kind == GlassPressKind.Row -> .010f
            compactCard -> .008f
            else -> .004f
        }
        val zoom = if (spatial) 1f + amount.value * expansion else 1f
        val touch = contact?.let { Offset(it.x.coerceIn(0f, size.width), it.y.coerceIn(0f, size.height)) } ?: center
        val directionX = (touch.x - center.x) / size.width.coerceAtLeast(1f)
        val directionY = (touch.y - center.y) / size.height.coerceAtLeast(1f)
        // A small expansion and axis stretch follow contact; source geometry and input stay fixed.
        val directional = if (spatial) amount.value * expansion * .65f else 0f
        val speedStretch = if (spatial) parameters?.let { p ->
            // User velocity parameters remain gain/ceiling; this only bounds additional
            // axis distortion by the current surface, without reducing its pressScale.
            val shapeLimit = when {
                smallControl -> maxOf(expansion * .65f, .015f)
                rowControl -> maxOf(expansion * .45f, .004f)
                else -> maxOf(expansion * .35f, .003f)
            }
            (pointerSpeed / density * p.velocityStretch)
                .coerceIn(0f, minOf(p.maxVelocityStretch, shapeLimit)) * amount.value.coerceIn(0f, 1f)
        } ?: 0f else 0f
        val horizontal = kotlin.math.abs(directionX) * directional + speedStretch
        val vertical = kotlin.math.abs(directionY) * directional
        val travel = if (spatial) amount.value * (if (smallControl) 1.8.dp else .5.dp).toPx() else 0f
        val pivot = if (spatial) center - (touch - center) * .20f else center
        val reflectionRadius = (size.minDimension * .95f).coerceIn(36.dp.toPx(), 144.dp.toPx())
        translate(directionX * travel, directionY * travel) {
            scale(zoom + horizontal - vertical * .5f,
                zoom + vertical - horizontal * .5f, pivot) {
                if (smallControl && strength > .001f) drawContext.canvas.saveLayer(Rect(Offset.Zero, size), layerPaint)
                this@draw.drawContent()
                if (smallControl && strength > .001f) {
                    val glowAlpha = (strength * .18f * (parameters?.glowIntensity ?: 1f)).coerceIn(0f, 1f)
                    val glowBrush = whiteRadialGlow(reflectionRadius)
                    translate(touch.x, touch.y) {
                        drawRect(brush = glowBrush, topLeft = Offset(-touch.x, -touch.y), size = size, alpha = glowAlpha, blendMode = BlendMode.SrcAtop)
                    }
                    drawContext.canvas.restore()
                }
                if (smallControl && focus.value > .001f) {
                    drawRoundRect(Color.White.copy(alpha = focus.value * .4f),
                        cornerRadius = CornerRadius(size.minDimension / 2), style = Stroke(1.dp.toPx()))
                }
                // The glyph responds without introducing a backing disc or rectangular surface.
                if (strength > .001f && !smallControl) {
                    val reflectionGain = if (rowControl) .08f else if (compactCard) .055f else .04f
                    val glowAlpha = (strength * reflectionGain * (parameters?.glowIntensity ?: 1f)).coerceIn(0f, 1f)
                    val glowBrush = whiteRadialGlow(reflectionRadius)
                    translate(touch.x, touch.y) {
                        drawRoundRect(
                            brush = glowBrush,
                            topLeft = Offset(-touch.x, -touch.y),
                            size = size,
                            cornerRadius = CornerRadius(minOf(20.dp.toPx(), size.minDimension / 2)),
                            alpha = glowAlpha,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun rememberGlassIconIndication(
    kind: GlassPressKind = GlassPressKind.Icon,
    recordSourceAnchor: Boolean = true,
): IndicationNodeFactory {
    val motion = LocalSongMotion.current
    val parameters = LocalGlassConfiguration.current?.effective(LocalGlassComponent.current)
    return remember(motion, kind, recordSourceAnchor, parameters) {
        GlassPressIndication(motion, kind, recordSourceAnchor, parameters)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlassMaterialTheme(colorScheme: ColorScheme = MaterialTheme.colorScheme, content: @Composable () -> Unit) {
    val motion = LocalSongMotion.current
    val parameters = LocalGlassConfiguration.current?.effective(LocalGlassComponent.current)
    val indication = remember(motion, parameters) { GlassPressIndication(motion, parameters = parameters) }
    MaterialTheme(colorScheme = colorScheme) {
        CompositionLocalProvider(
            LocalIndication provides indication,
            // Material controls own their ripple; use a quiet white reflection instead of a dark scrim.
            LocalRippleConfiguration provides RippleConfiguration(color = Color.White,
                rippleAlpha = RippleAlpha(draggedAlpha = .04f, focusedAlpha = .08f, hoveredAlpha = .04f, pressedAlpha = .065f)),
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    interactionSource: MutableInteractionSource? = null,
    trackSource: Boolean = true,
    elasticTap: Boolean = false,
    content: @Composable () -> Unit,
) {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val pagerTarget = rememberPagerTapTarget(onClick, enabled, source)
    val indication = rememberGlassIconIndication(
        kind = if (elasticTap) GlassPressKind.Action else GlassPressKind.Icon,
        recordSourceAnchor = trackSource,
    )
    CompositionLocalProvider(LocalRippleConfiguration provides null) {
        IconButton(pagerTarget.onClick, modifier.then(pagerTarget.modifier)
            .then(if (trackSource) Modifier.trackSurfaceSource(captureBounds = true) else Modifier)
            .indication(source, indication), enabled, colors, source, content = content)
    }
}
