package com.songguomusic.app.ui.screens.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.IntSize
import com.songguomusic.app.ui.components.CoverBackdrop
import kotlin.math.roundToInt

internal val PlaylistWallShade = Color.Black.copy(alpha = .40f)

/** Live display list, not a bitmap cache. Content and lost-list recovery belong to the producer. */
internal class PlaylistWallDrawingState(
    val wall: GraphicsLayer,
) {
    init {
        // A backdrop may be sampled by the page, Mini and an independent dialog in one
        // frame. Replay the full-resolution collage/shadows into one retained GPU surface;
        // replaying their native shadow paths for every lens grows Skia's path listeners.
        // Child RenderNode invalidation still updates this surface without a CPU bitmap.
        wall.compositingStrategy = CompositingStrategy.Offscreen
    }
    val source = CoverBackdrop(wall, allowHalfFilterSampling = true)
    var producerRecordCount = 0L
        private set
    private var recovery: () -> Unit = {}

    fun updateRecovery(callback: () -> Unit) { recovery = callback }
    fun requestRecapture() {
        source.requestRecapture()
        recovery()
    }
    fun recordedProducer() {
        producerRecordCount++
        source.didRecord()
    }
}

@Composable
internal fun rememberPlaylistWallDrawingState(): PlaylistWallDrawingState {
    val wall = rememberGraphicsLayer()
    return remember(wall) { PlaylistWallDrawingState(wall) }
}

/** Keeps the original full-resolution wall commands independent of scroll consumers. */
@Composable
internal fun playlistWallDrawing(
    state: PlaylistWallDrawingState,
    floor: Color,
    hasArtwork: Boolean,
    collapsedPx: () -> Float,
    onWallReplayRecovery: () -> Unit,
    frontCoverHidden: () -> Boolean = { false },
): Modifier {
    val currentCollapse by rememberUpdatedState(collapsedPx)
    val currentFrontCoverHidden by rememberUpdatedState(frontCoverHidden)
    SideEffect { state.updateRecovery(onWallReplayRecovery) }
    // Remember the producer node itself: caller recomposition may replace progress lambdas,
    // but that must not replace this static draw block or subscribe it to those lambdas.
    val producer = remember(state) {
        Modifier.graphicsLayer().drawWithCache {
            val worldSize = IntSize(
                size.width.roundToInt().coerceAtLeast(1),
                (size.height * 1.32f).roundToInt().coerceAtLeast(1),
            )
            onDrawWithContent {
                @Suppress("UNUSED_VARIABLE")
                val recovery = state.source.recaptureSignal
                @Suppress("UNUSED_VARIABLE")
                val lifted = currentFrontCoverHidden()
                // Compose restores this producer's draw node on a retained replay.
                state.wall.record(size = worldSize) {
                    this@onDrawWithContent.drawContent()
                    drawRect(PlaylistWallShade)
                }
                state.recordedProducer()
                drawLayer(state.wall)
            }
        }
    }
    val consumer = remember(state, floor, hasArtwork) {
        Modifier.drawWithCache {
            onDrawWithContent {
                drawRect(floor)
                if (hasArtwork) {
                    @Suppress("UNUSED_VARIABLE")
                    val content = state.source.contentSignal
                    // The producer is a real sibling display-list dependency even while hidden.
                    // Its public draw path prepares dirty/recovered content before replay below.
                    clipRect(0f, 0f, 0f, 0f) { this@onDrawWithContent.drawContent() }
                    val collapse = currentCollapse().takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
                    withTransform({ translate(0f, -collapse) }) { drawLayer(state.wall) }
                }
            }
        }
    }
    return consumer.then(producer)
}
