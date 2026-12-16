package com.songguomusic.app.ui.components.chrome

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.ceil
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.LocalSongMotion

@Composable
internal fun rememberAccountHaloPhase(visible: () -> Boolean): AccountHaloPhase {
    val motion = LocalSongMotion.current
    val phase = remember { AccountHaloPhase() }
    val latestVisible by rememberUpdatedState(visible)
    val needsFrames by remember { derivedStateOf { latestVisible() } }
    val period = (6_800_000_000.0 * motion.manualDurationScale).coerceAtLeast(1.0)
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animate = motion.animationsEnabled && LocalDecorativeMotionAllowed.current &&
        LocalWindowInfo.current.isWindowFocused && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && needsFrames
    val sharedClock = com.songguomusic.app.ui.motion.LocalSharedDecorativeClock.current
    if (sharedClock != null) {
        DisposableEffect(sharedClock, animate, period, phase) {
            if (!animate) return@DisposableEffect onDispose { }
            var previous = 0L
            val listener: (Long) -> Unit = { now ->
                if (previous != 0L) {
                    val elapsed = (now - previous).coerceIn(0L, 100_000_000L)
                    if (elapsed > 0L) phase.advance(elapsed, period)
                }
                previous = now
            }
            sharedClock.addDirectListener(listener)
            onDispose { sharedClock.removeDirectListener(listener) }
        }
    } else {
        LaunchedEffect(animate, period) {
            if (!animate) return@LaunchedEffect
            var previous = withFrameNanos { it }
            while (true) {
                delay(ACCOUNT_HALO_FRAME_INTERVAL_MS)
                withFrameNanos { now ->
                    val elapsed = now - previous
                    if (elapsed > 0L) phase.advance(elapsed, period)
                    previous = now
                }
            }
        }
    }
    return phase
}

private const val ACCOUNT_HALO_FRAME_INTERVAL_MS = 33L

@Composable
internal fun AccountButtonHalo(
    modifier: Modifier,
    phase: AccountHaloPhase,
    @Suppress("UNUSED_PARAMETER") bounded: Boolean,
    opacity: () -> Float,
) {
    // Always draw inside an isolated Compose graphicsLayer() with the 8dp bleed layout instead of
    // maintaining a raw android.graphics.RenderNode bypass. Nested Compose GraphicsLayer wrappers
    // (paintOnlyRetiringScene, captureGlassBackdrop, search overlays, Activity surface rebuilds)
    // can drop a parent display list without discarding a raw RenderNode, causing the bypass to
    // suppress phase invalidation permanently and make the rainbow ring disappear intermittently.
    val latestOpacity by rememberUpdatedState(opacity)
    val anchor = modifier.testTag("chrome_account_halo")
    Box(anchor) {
        Box(
            Modifier
                .matchParentSize()
                .layout { measurable, constraints ->
                    val width = constraints.maxWidth
                    val height = constraints.maxHeight
                    val bleed = ceil(AccountHaloOutset.toPx()).toInt() + 1
                    val paint = measurable.measure(Constraints.fixed(width + 2 * bleed, height + 2 * bleed))
                    layout(width, height) { paint.place(-bleed, -bleed) }
                }
                .accountHaloPaint(phase) {
                    val alpha = latestOpacity()
                    if (alpha <= .001f) {
                        null
                    } else {
                        val bleed = ceil(AccountHaloOutset.toPx()).toInt() + 1
                        val radius = ((size.minDimension - 2 * bleed) * .5f).coerceAtLeast(0f)
                        AccountHaloPaint(center, radius, alpha)
                    }
                },
        )
    }
}

private val AccountHaloOutset = 8.dp

@Stable
internal class AccountHaloPhase : FloatState {
    private val current = mutableFloatStateOf(.07f)
    override val floatValue: Float get() = current.floatValue
    override val value: Float get() = floatValue

    fun advance(elapsedNanos: Long, period: Double) {
        val phase = ((current.floatValue + elapsedNanos / period) % 1.0).toFloat()
        current.floatValue = phase
    }
}

internal data class AccountHaloPaint(val center: Offset, val radius: Float, val opacity: Float)

/** The moving carrier and dock use the same light phase and the same optical profile. */
@Composable
internal fun Modifier.accountHaloPaint(phase: FloatState, geometry: DrawScope.() -> AccountHaloPaint?): Modifier {
    val optics = remember {
        if (Build.VERSION.SDK_INT >= 33) runCatching { AccountHaloOptics() }.getOrNull() else null
    }
    val currentGeometry by rememberUpdatedState(geometry)
    return graphicsLayer().drawWithCache {
        val innerRim = .35.dp.toPx()
        if (Build.VERSION.SDK_INT >= 33 && optics != null) {
            onDrawBehind {
                val halo = currentGeometry() ?: return@onDrawBehind
                drawAccountHaloOptics(optics, phase.floatValue, halo)
            }
        } else {
            val prism = Brush.sweepGradient(
                0f to Color(0x8090DFFF),
                .12f to Color(0xD0E4FFFF),
                .23f to Color(0xF0FFD779),
                .34f to Color(0x99FF5652),
                .45f to Color(0x604F49A8),
                .56f to Color(0xCD689DFF),
                .68f to Color(0xFFE4FEFF),
                .77f to Color(0xEDFFEC88),
                .86f to Color(0xBAFF977A),
                .94f to Color(0x634E6BC4),
                1f to Color(0x8090DFFF),
                center = Offset.Zero,
            )
            val glow = Stroke(5.dp.toPx())
            val edge = Stroke(1.3.dp.toPx())
            onDrawBehind {
                val halo = currentGeometry() ?: return@onDrawBehind
                val radius = (halo.radius - innerRim).coerceAtLeast(0f)
                translate(halo.center.x, halo.center.y) {
                    rotate(phase.floatValue * 360f, pivot = Offset.Zero) {
                        drawCircle(prism, radius, center = Offset.Zero, alpha = .28f * halo.opacity, style = glow)
                        drawCircle(prism, radius, center = Offset.Zero, alpha = halo.opacity, style = edge)
                    }
                }
            }
        }
    }
}

@RequiresApi(33)
private fun DrawScope.drawAccountHaloOptics(optics: AccountHaloOptics, phase: Float, halo: AccountHaloPaint) =
    drawAccountHaloOptics(optics, phase, halo.center, halo.radius, halo.opacity)

@RequiresApi(33)
private fun DrawScope.drawAccountHaloOptics(
    optics: AccountHaloOptics, phase: Float, center: Offset, radius: Float, opacity: Float,
) {
    val rimRadius = (radius - .35.dp.toPx()).coerceAtLeast(0f)
    val reach = rimRadius + AccountHaloOutset.toPx()
    translate(center.x, center.y) {
        optics.geometry(rimRadius, 1.dp.toPx())
        optics.phase(phase)
        drawRect(optics.brush, topLeft = Offset(-reach, -reach), size = Size(reach * 2f, reach * 2f),
            alpha = opacity)
    }
}

@RequiresApi(33)
private class AccountHaloOptics {
    private val shader = RuntimeShader(AccountHaloShader)
    val brush = ShaderBrush(shader)
    private var radius = Float.NaN
    private var density = Float.NaN

    fun geometry(radius: Float, pixelsPerDp: Float) {
        if (radius == this.radius && pixelsPerDp == density) return
        this.radius = radius
        density = pixelsPerDp
        shader.setFloatUniform("radius", radius)
        shader.setFloatUniform("pixelsPerDp", pixelsPerDp)
    }

    fun phase(phase: Float) = shader.setFloatUniform("phase", phase)
}

// The long reflected arcs and the spectral fringe travel independently around the same rim.
private const val AccountHaloShader = """
    uniform float radius;
    uniform float pixelsPerDp;
    uniform float phase;

    half4 main(float2 p) {
        float across = (length(p) - radius) / pixelsPerDp;
        float d = abs(across);
        if (d > 8.0) return half4(0.0);
        float angle = atan(p.y, p.x);
        float time = phase * 6.2831853;
        float sweep = angle - time - .34 * sin(2.0 * time);
        float reflection = pow(.5 + .5 * cos(sweep), 2.5 + .85 * sin(time * 2.0));
        float returning = pow(.5 + .5 * cos(angle - time + 2.9 + .50 * sin(3.0 * time)), 4.2);
        float light = clamp(.86 * reflection + .76 * returning, 0.0, 1.0);
        float fringe = angle * 4.0 - 2.0 * time + 1.14 * sin(2.0 * angle + time)
            + .30 * sin(5.0 * angle - 3.0 * time) + .53 * clamp(across, -3.0, 3.0);
        float3 wave = .5 + .5 * cos(fringe + float3(.0, -2.0943951, 2.0943951));
        float3 rainbow = clamp(wave * 1.52 - .28, .0, 1.0);
        float specular = smoothstep(.46, .87, light) * (.84 + .14 * cos(sweep * 3.0));
        float white = specular * (1.0 - smoothstep(.2, 1.55, d));
        float3 color = mix(rainbow, float3(1.0, .985, .94), white);
        float core = 1.0 - smoothstep(.26, 1.05, d);
        float shoulder = exp(-.41 * d * d);
        float glow = exp(-.063 * d * d);
        float alpha = clamp(core * (.17 + .83 * light)
            + shoulder * (.05 + .22 * light) + glow * (.012 + .18 * light), .0, 1.0);
        return half4(color * alpha, alpha);
    }
"""
