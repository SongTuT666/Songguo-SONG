package com.songguomusic.app.ui.components

import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.palette.graphics.Palette
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.util.SuspendingLruCache
import com.songguomusic.app.util.artworkDisplayIdentity
import com.songguomusic.app.util.withReadOnlyArtworkBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private val HOME_FLOW_COLOR_UNIFORMS = arrayOf("color0", "color1", "color2")

/** One Home-only scene; state is observed by drawing, never by the page's content composition. */
internal class HomeFlowScene(initialColors: List<Color>) {
    var colors by mutableStateOf(initialColors)
    var phase by mutableFloatStateOf(0f)
    var coordinates: LayoutCoordinates? = null
    var viewport = Size.Zero
}

internal val LocalHomeFlowScene = staticCompositionLocalOf<HomeFlowScene?> { null }

/** One linear gain preserves real cover hue and relative gray tones under the white-ink ceiling. */
private fun homeFlowReadableColors(colors: List<Color>): List<Color> {
    fun linear(channel: Float): Float = if (channel <= .04045f) channel / 12.92f
        else ((channel + .055f) / 1.055f).pow(2.4f)
    fun encoded(channel: Float): Float = if (channel <= .0031308f) channel * 12.92f
        else 1.055f * channel.pow(1f / 2.4f) - .055f
    val channels = colors.map { color ->
        val valid = color != Color.Unspecified && color.red.isFinite() && color.green.isFinite() &&
            color.blue.isFinite() && color.alpha > .01f
        val source = if (valid) color else Color(0xFF303030)
        floatArrayOf(linear(source.red.coerceIn(0f, 1f)), linear(source.green.coerceIn(0f, 1f)),
            linear(source.blue.coerceIn(0f, 1f)))
    }
    val maximumLuminance = channels.maxOf { it[0] * .2126f + it[1] * .7152f + it[2] * .0722f }
    val gain = if (maximumLuminance > .14f) .14f / maximumLuminance else 1f
    return channels.map { Color(encoded(it[0] * gain), encoded(it[1] * gain), encoded(it[2] * gain), 1f) }
}

private fun homeFlowFallback(color: Color): List<Color> = homeFlowReadableColors(List(3) { color })

/** Keeps population-weighted real cover colors, including neutral artwork without invented hues. */
internal fun homeFlowColorsFromBitmap(bitmap: Bitmap): List<Color> {
    val palette = Palette.from(bitmap).clearFilters().maximumColorCount(12)
        .resizeBitmapArea(96 * 96).generate()
    val sorted = palette.swatches.sortedByDescending { it.population }
    if (sorted.isEmpty()) return homeFlowFallback(Color(0xFF303030))
    val total = sorted.sumOf { it.population }.coerceAtLeast(1).toFloat()
    val candidates = sorted.filter { it.population >= total * .045f }.ifEmpty { sorted.take(1) }
    fun distance(a: Palette.Swatch, b: Palette.Swatch): Float {
        val first = Color(a.rgb)
        val second = Color(b.rgb)
        val red = first.red - second.red
        val green = first.green - second.green
        val blue = first.blue - second.blue
        return red * red + green * green + blue * blue
    }
    val selected = mutableListOf(candidates.first())
    repeat(2) {
        val next = candidates.filter { it !in selected }.maxByOrNull { candidate ->
            selected.minOf { distance(candidate, it) } * sqrt(candidate.population / total)
        }
        if (next != null && selected.minOf { distance(next, it) } > .012f) selected += next
    }
    return homeFlowReadableColors(List(3) { Color(selected[it.coerceAtMost(selected.lastIndex)].rgb) })
}

private val homeFlowColorsCache = SuspendingLruCache<String, List<Color>>(32, 10 * 60_000L)

@Composable
internal fun HomeFlowBackgroundSurface(
    artworkUri: Uri?,
    fallbackColor: Color,
    active: Boolean,
    content: @Composable () -> Unit,
) {
    // These pages now inherit Full's real artwork background and its isolated sibling source.
    if (LocalPlaybackPageBackgroundEnabled.current) {
        content()
        return
    }
    val context = LocalContext.current
    val scene = remember { HomeFlowScene(homeFlowFallback(fallbackColor)) }
    val currentFallback by rememberUpdatedState(fallbackColor)
    var target by remember { mutableStateOf(scene.colors) }
    // A new non-null cover keeps the currently painted group while Coil/Palette prepare it.
    val fallbackKey = if (artworkUri == null) fallbackColor else Color.Unspecified
    LaunchedEffect(context, artworkUri, fallbackKey) {
        val prepared = if (artworkUri == null) null else withContext(Dispatchers.IO) {
            try {
                val key = artworkDisplayIdentity(artworkUri.toString())
                homeFlowColorsCache.getOrLoad(key) {
                    withReadOnlyArtworkBitmap(context.applicationContext, artworkUri, 192) { bitmap ->
                        homeFlowColorsFromBitmap(bitmap)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        target = prepared ?: homeFlowFallback(currentFallback)
    }
    val motion = LocalSongMotion.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val running = active && motion.spatialMotionEnabled && LocalDecorativeMotionAllowed.current &&
        LocalWindowInfo.current.isWindowFocused && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(scene, target, running, motion) {
        val from = scene.colors
        if (from == target) return@LaunchedEffect
        // Hidden Home does not keep a second animation clock alive while artwork changes.
        if (!running) scene.colors = target else {
            Animatable(0f).animateTo(1f, motion.optical(durationMillis = 900)) {
                scene.colors = homeFlowReadableColors(List(3) { lerp(from[it], target[it], value) })
            }
        }
    }
    LaunchedEffect(scene, running, motion.manualDurationScale) {
        if (!running) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (true) {
            kotlinx.coroutines.delay(28L)
            withFrameNanos { now ->
                val seconds = ((now - previous) / 1_000_000_000f).coerceIn(0f, .1f)
                scene.phase = ((scene.phase + seconds /
                    (28.0 * motion.manualDurationScale.toDouble().coerceAtLeast(.001))) % 1.0).toFloat()
                previous = now
            }
        }
    }
    CompositionLocalProvider(LocalHomeFlowScene provides scene) {
        GlassBackgroundSurface(
            modifier = Modifier.fillMaxSize().onGloballyPositioned {
                scene.coordinates = it
                scene.viewport = Size(it.size.width.toFloat(), it.size.height.toFloat())
            },
            background = Modifier.homeFlowBackground(),
            allowHalfFilterSampling = true,
        ) { content() }
    }
}

internal const val HomeFlowShader = """
    uniform float2 resolution;
    uniform float2 origin;
    uniform float phase;
    uniform float3 color0;
    uniform float3 color1;
    uniform float3 color2;
    half4 main(float2 xy) {
        float2 uv = (xy + origin) / max(resolution, float2(1.0));
        float t = phase * 6.28318530718;
        float2 a = float2(0.28 + 0.22*sin(t), 0.30 + 0.20*cos(t + 0.7));
        float2 b = float2(0.70 + 0.20*cos(t + 0.9), 0.72 + 0.22*sin(t + 2.1));
        float2 da = (uv-a) * float2(1.10 + 0.12*sin(t+0.4), 0.90);
        float2 db = (uv-b) * float2(0.90, 1.10 + 0.12*cos(t+0.8));
        float first = exp(-dot(da,da)*3.4);
        float second = exp(-dot(db,db)*3.1);
        float3 base = toLinearSrgb(color0) * 0.42;
        float3 field = mix(base,toLinearSrgb(color1),first*0.80);
        field = mix(field,toLinearSrgb(color2),second*0.76);
        // Broad opaque color fields, without light additive peaks or a moving bitmap texture.
        return half4(fromLinearSrgb(field),1.0);
    }
"""

/** Each draw target owns its shader; the scene shares only colors, phase and viewport coordinates. */
internal fun Modifier.homeFlowBackground(): Modifier = composed {
    if (LocalPlaybackPageBackgroundEnabled.current) return@composed Modifier.playbackPageBackground(cacheMapping = true)
    val scene = LocalHomeFlowScene.current
    if (scene == null) return@composed this
    var coordinates: LayoutCoordinates? by remember { mutableStateOf(null) }
    val preparedShader: Any? = remember {
        if (Build.VERSION.SDK_INT >= 33) runCatching { android.graphics.RuntimeShader(HomeFlowShader) as Any }.getOrNull() else null
    }
    val shaderBrush = remember(preparedShader) { (preparedShader as? android.graphics.Shader)?.let { ShaderBrush(it) } }
    this.onGloballyPositioned { coordinates = it }.drawWithCache {
        var cachedRadius = Float.NaN
        var cachedColor1 = Color.Unspecified
        var cachedColor2 = Color.Unspecified
        var cachedBrush1: Brush? = null
        var cachedBrush2: Brush? = null
        onDrawBehind {
            val colors = scene.colors
            val phase = scene.phase
            val viewport = scene.viewport.takeIf { it.width > 0f && it.height > 0f } ?: size
            val position = runCatching {
                scene.coordinates?.takeIf { it.isAttached }?.localPositionOf(
                    coordinates?.takeIf { it.isAttached } ?: return@runCatching Offset.Zero, Offset.Zero)
                    ?: Offset.Zero
            }.getOrDefault(Offset.Zero)
            if (Build.VERSION.SDK_INT >= 33 && preparedShader != null && shaderBrush != null) {
                val shader = preparedShader as android.graphics.RuntimeShader
                shader.setFloatUniform("resolution", viewport.width, viewport.height)
                shader.setFloatUniform("origin", position.x, position.y)
                shader.setFloatUniform("phase", phase)
                for (index in colors.indices) {
                    val color = colors[index]
                    shader.setFloatUniform(HOME_FLOW_COLOR_UNIFORMS[index], color.red, color.green, color.blue)
                }
                drawRect(shaderBrush)
            } else {
                val t = phase * (2f * Math.PI).toFloat()
                drawRect(Color(colors[0].red * .66f, colors[0].green * .66f, colors[0].blue * .66f))
                val radius = maxOf(viewport.width, viewport.height) * .82f
                if (radius <= 0f) return@onDrawBehind
                if (cachedRadius != radius || cachedColor1 != colors[1] || cachedColor2 != colors[2] ||
                    cachedBrush1 == null || cachedBrush2 == null) {
                    cachedRadius = radius
                    cachedColor1 = colors[1]
                    cachedColor2 = colors[2]
                    cachedBrush1 = Brush.radialGradient(
                        listOf(colors[1].copy(alpha = .80f), colors[1].copy(alpha = 0f)),
                        Offset.Zero, radius,
                    )
                    cachedBrush2 = Brush.radialGradient(
                        listOf(colors[2].copy(alpha = .76f), colors[2].copy(alpha = 0f)),
                        Offset.Zero, radius,
                    )
                }
                val c1x = viewport.width * (.28f + .22f * sin(t)) - position.x
                val c1y = viewport.height * (.30f + .20f * cos(t + .7f)) - position.y
                translate(c1x, c1y) { drawCircle(cachedBrush1!!, radius, Offset.Zero) }
                val c2x = viewport.width * (.70f + .20f * cos(t + .9f)) - position.x
                val c2y = viewport.height * (.72f + .22f * sin(t + 2.1f)) - position.y
                translate(c2x, c2y) { drawCircle(cachedBrush2!!, radius, Offset.Zero) }
            }
        }
    }
}
