package com.songguomusic.app.ui.screens.player

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.player.MixKind
import com.songguomusic.app.player.displayName
import com.songguomusic.app.player.MixStage
import com.songguomusic.app.player.MixStatus
import com.songguomusic.app.ui.components.LocalPlaybackLight
import com.songguomusic.app.ui.components.demoGlassForegroundColor
import com.songguomusic.app.ui.components.QueueEqualizerBarCount
import com.songguomusic.app.ui.components.queueEqualizerLevel
import com.songguomusic.app.ui.components.rememberQueuePlaybackPhase
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text

internal fun MixStatus.cueText(): String {
    if (stage == MixStage.PREPARING) return if (kind == MixKind.AI) "正在准备 AI 混音" else "正在准备智能混音"
    val mode = when {
        ai -> MixKind.AI
        kind == MixKind.ADAPTIVE -> MixKind.ADAPTIVE
        else -> MixKind.SMART
    }
    return mode.displayName() + if (stage == MixStage.MIXING) "中" else "就绪"
}

// Keep the visualizer and its phase generator on a single bar count.
internal inline fun forEachMixBar(phase: Float, balance: Float, draw: (Float, Float, Float) -> Unit) {
    for (i in 0 until QueueEqualizerBarCount) {
        val x = (i + .5f) / QueueEqualizerBarCount
        val strength = (1f - balance) * (1f - x) + balance * x
        draw(x, queueEqualizerLevel(i, phase), strength)
    }
}

// Only this time-label slot observes mix ticks. Never key a text transition
// by progress: a change of outgoing/incoming balance is not a new caption.
@Composable
internal fun PlayerMixCue(viewModel: NowPlayingViewModel) {
    val status by viewModel.mixStatus.collectAsStateWithLifecycle()
    val playing by viewModel.isPlaying.collectAsStateWithLifecycle()
    val motion = LocalSongMotion.current
    val ink = demoGlassForegroundColor(Color.White)
    val accent = LocalPlaybackLight.current
    val phase = rememberQueuePlaybackPhase(playing && status?.stage == MixStage.MIXING, null)
    val progress = animateFloatAsState(status?.progress ?: 0f, motion.optical(160), label = "mixBalance")
    AnimatedContent(
        targetState = status?.let { it.stage to it.cueText() },
        transitionSpec = {
            (fadeIn(motion.optical(210)) + slideInVertically(motion.spatialSpring(.68f, 525f)) { it / 2 })
                .togetherWith(fadeOut(motion.optical(135)) + slideOutVertically(motion.optical(160)) { -it / 2 })
                .using(SizeTransform(clip = false) { _, _ -> motion.spatialSpring(.86f, 540f) })
        },
        contentAlignment = Alignment.Center,
        label = "playerMixStage",
    ) { cue ->
        if (cue == null) return@AnimatedContent
        val active = cue.first == MixStage.MIXING
        Row(
            Modifier.testTag("player_mix_" + cue.first.name.lowercase())
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            // Two strands exchange emphasis with the actual audible handover.
            Canvas(Modifier.size(14.dp, 11.dp)) {
                val balance = if (active) progress.value.coerceIn(0f, 1f) else .5f
                forEachMixBar(if (active) phase.value else .08f, balance) { fraction, level, strength ->
                    val x = size.width * fraction
                    val extent = size.height * (.10f + level * .32f)
                    drawLine(
                        lerp(ink, accent, fraction * .30f), Offset(x, center.y - extent), Offset(x, center.y + extent),
                        strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round,
                        alpha = if (active) .48f + .52f * strength else .74f,
                    )
                }
            }
            val shimmer = active && playing && motion.animationsEnabled
            Text(
                cue.second,
                modifier = if (!shimmer) Modifier else Modifier
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithCache {
                        val radius = size.width * .38f
                        val dim = Color.White.copy(alpha = .68f)
                        val shimmerBrush = if (radius > 0f) {
                            Brush.horizontalGradient(listOf(dim, Color.White, dim), -radius, radius)
                        } else null
                        onDrawWithContent {
                            drawContent()
                            if (shimmerBrush != null) {
                                val x = (size.width + 2f * radius) * phase.value - radius
                                translate(left = x) {
                                    drawRect(
                                        brush = shimmerBrush,
                                        topLeft = Offset(-x, 0f),
                                        size = size,
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                            }
                        }
                    },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                color = ink.copy(alpha = if (active) 1f else .79f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
