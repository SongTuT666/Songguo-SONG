package com.songguomusic.app.ui.components

import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

internal val QueueCurrentAccent = Color(0xFFE8C9A0)
internal const val QueueEqualizerBarCount = 4

internal fun shouldAnimateQueuePlayback(
    currentItemVisible: Boolean,
    isPlaying: Boolean,
    scrolling: Boolean,
    motionAllowed: Boolean,
): Boolean = currentItemVisible && isPlaying && !scrolling && motionAllowed

/** Decorative playback indicator, not an audio-spectrum measurement. Each column is out of phase. */
internal fun queueEqualizerLevel(bar: Int, phase: Float): Float {
    require(bar in 0 until QueueEqualizerBarCount)
    val normalized = if (phase.isFinite()) phase - floor(phase) else 0f
    val angle = normalized * (2 * PI).toFloat()
    return (0.5f + 0.33f * sin(angle + bar * 1.6f) +
        0.17f * sin(angle * 2f + bar * 0.85f)).coerceIn(0.12f, 0.96f)
}

/** One small draw-only clock per visible queue, stopped on pause, scrolling or backgrounding. */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun rememberQueuePlaybackPhase(animate: Boolean, songKey: String?): State<Float> {
    val phase = remember { mutableFloatStateOf(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val motion = LocalSongMotion.current
    val allowed = animate && windowFocused && motion.spatialMotionEnabled && LocalDecorativeMotionAllowed.current
    LaunchedEffect(allowed, lifecycle, motion) {
        if (!allowed) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Pause, scroll, rate changes and a different current song retain the visible phase.
            // This is decorative motion rather than audio timing, so its clock follows App speed.
            var previous = withFrameNanos { it }
            while (true) {
                delay(16L)
                withFrameNanos { now ->
                    val seconds = ((now - previous) / 1_000_000_000f).coerceIn(0f, .1f)
                    phase.floatValue = (phase.floatValue + seconds /
                        (1.6f * motion.manualDurationScale.coerceAtLeast(.01f))) % 1f
                    previous = now
                }
            }
        }
    }
    return phase
}

/** The artwork slot stays 44 dp in every state, so playback never shifts the song text sideways. */
@Composable
internal fun QueueSongArtwork(
    uri: Uri?,
    albumId: Long,
    isCurrent: Boolean,
    isPlaying: Boolean,
    animate: Boolean,
    phase: () -> Float,
    highlightAlpha: () -> Float = { 1f },
    usePreparedArtwork: Boolean = false,
    emphasis: State<Float>? = null,
) {
    Box(Modifier.size(44.dp)) {
        ArtworkImage(uri = uri, modifier = Modifier.matchParentSize(), cornerRadius = 10.dp, fallbackSeed = albumId,
            usePreparedPlayerArtwork = usePreparedArtwork,
            holdPreviousPlayerArtworkWhileLoading = usePreparedArtwork)
        // Keep the previous badge alive only until its own row has faded out.
        // A second skip can reverse that fade without resetting the shared phase.
        val stillVisible = emphasis?.let { remember(it) { derivedStateOf { it.value > .001f } } }
        if (isCurrent || stillVisible?.value == true) {
            val motion = LocalSongMotion.current
            val activity = animateFloatAsState(
                targetValue = if (isPlaying) 1f else 0f,
                animationSpec = motion.fade(),
                label = "queuePlaybackActivity",
            )
            Canvas(Modifier.matchParentSize().graphicsLayer {
                val focus = emphasis?.value ?: 1f
                alpha = highlightAlpha().coerceIn(0f, 1f) * focus
                scaleX = .90f + .10f * focus
                scaleY = scaleX
            }) {
                // Read the clock here, not in composition: artwork/text do not recompose each frame.
                val retainPhase = animate || emphasis != null
                val progress = if (retainPhase) phase() else 0.12f
                val pulse = if (retainPhase) (0.5f - 0.5f * cos(progress * (2 * PI).toFloat())) * activity.value else 0f
                val inset = 0.6.dp.toPx()
                drawRoundRect(
                    color = QueueCurrentAccent.copy(alpha = 0.34f + 0.18f * pulse),
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - inset * 2, size.height - inset * 2),
                    cornerRadius = CornerRadius(10.dp.toPx()),
                    style = Stroke((0.8f + pulse * 0.25f).dp.toPx()),
                )
                val badgeWidth = 22.dp.toPx()
                val badgeHeight = 15.dp.toPx()
                val badgeX = size.width - badgeWidth - 2.dp.toPx()
                val badgeY = size.height - badgeHeight - 2.dp.toPx()
                val badgeSize = Size(badgeWidth, badgeHeight)
                val badgeRadius = CornerRadius(5.dp.toPx())
                drawRoundRect(Color.Black.copy(alpha = 0.64f), Offset(badgeX, badgeY), badgeSize, badgeRadius)
                drawRoundRect(
                    Color.White.copy(alpha = 0.23f), Offset(badgeX, badgeY), badgeSize, badgeRadius,
                    style = Stroke(0.5.dp.toPx()),
                )
                val centerY = badgeY + badgeHeight * 0.5f
                repeat(QueueEqualizerBarCount) { bar ->
                    val height = (3.1f + 7f * queueEqualizerLevel(bar, progress) * activity.value).dp.toPx()
                    val x = badgeX + (5f + bar * 4f).dp.toPx()
                    drawLine(
                        color = QueueCurrentAccent.copy(alpha = 0.78f + 0.22f * activity.value),
                        start = Offset(x, centerY - height / 2),
                        end = Offset(x, centerY + height / 2),
                        strokeWidth = 1.7.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}
