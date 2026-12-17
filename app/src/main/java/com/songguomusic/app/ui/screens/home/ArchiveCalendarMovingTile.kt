package com.songguomusic.app.ui.screens.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.musicarchive.MusicArchiveTrackReference
import com.songguomusic.app.ui.theme.SongText as Text
import java.time.LocalDate
import kotlin.math.roundToInt

internal const val ArchiveMovingDateFadeStart = .72f

private fun movingDateAlpha(q: Float): Float {
    val value = ((q - ArchiveMovingDateFadeStart) / .28f).coerceIn(0f, 1f)
    return value * value * (3f - 2f * value)
}

private class MovingTileCoordinates(var value: LayoutCoordinates? = null)

/** Layer callbacks for the same size and spring sample reuse an immutable outline shape. */
internal class ArchiveCalendarMovingShape(private val sourceSide: Float, private val decodeSide: Float) {
    private val decode = decodeSide.roundToInt().coerceAtLeast(1)
    private val monthShape = shapeAt(0f)
    private val weekShape = shapeAt(1f)
    private var lastProgress = -1f
    private var lastShape = monthShape

    private fun shapeAt(q: Float): RoundedCornerShape {
        val scale = (sourceSide + (decodeSide - sourceSide) * q).coerceAtLeast(1f) / decode
        return RoundedCornerShape((4f + 6f * q).dp / scale)
    }

    fun at(progress: Float): RoundedCornerShape {
        if (progress == 0f) return monthShape
        if (progress == 1f) return weekShape
        if (progress != lastProgress) {
            lastShape = shapeAt(progress)
            lastProgress = progress
        }
        return lastShape
    }
}

/** The real image keeps one decode/layout size while the layer owns its moving geometry. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ArchiveCalendarMovingTile(
    value: LocalDate,
    today: LocalDate,
    date: LocalDate,
    reference: MusicArchiveTrackReference?,
    covered: Boolean,
    sourceSide: Float,
    decodeSide: Float,
    progress: () -> Float,
    interactive: Boolean,
    sourceEnabled: Boolean,
    viewport: Rect,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onBounds: (String, Rect) -> Unit,
    position: GraphicsLayerScope.() -> Unit,
    visible: () -> Boolean = { true },
    showSelectionBorder: Boolean = true,
    replayOpener: String? = null,
    sharedShape: ArchiveCalendarMovingShape? = null,
    showDateDetails: Boolean = true,
    retainLayerModifiers: Boolean = false,
) {
    val density = LocalDensity.current
    val ink = MaterialTheme.colorScheme.onSurface
    val future = value > today
    val hasArtwork = !reference?.metadata?.coverUri.isNullOrBlank() && !future
    val decode = decodeSide.roundToInt().coerceAtLeast(1)
    val sourceKey = remember(reference, value) { reference?.let { archiveReferenceKey(it, "calendar:$value") } }
    val artworkStore = LocalArchiveCalendarArtwork.current
    val pixelsReady = !hasArtwork || reference?.metadata?.coverUri.isNullOrBlank() || artworkStore == null ||
        artworkStore.isSettled(calendarArtworkKey(reference!!, decodeSide))
    val hidden = reference?.let { LocalArchiveHiddenSources.current[it.accountScopeKey to it.trackKey] }.orEmpty()
    // Keep the coordinate handle across native/flow ownership changes for real sources.
    val needsSourceBounds = sourceEnabled && covered && sourceKey != null
    val coordinates = if (needsSourceBounds || hidden.isNotEmpty()) {
        remember { MovingTileCoordinates() }
    } else null
    fun scale(q: Float): Float = (sourceSide + (decodeSide - sourceSide) * q).coerceAtLeast(1f) / decode
    val movingShape = sharedShape ?: remember(sourceSide, decodeSide) { ArchiveCalendarMovingShape(sourceSide, decodeSide) }
    fun refreshSource() {
        if (!sourceEnabled || !pixelsReady || !covered || sourceKey == null || !visible()) return
        val bounds = coordinates?.value?.takeIf { it.isAttached }?.boundsInWindow() ?: return
        if (bounds.right > viewport.left && bounds.left < viewport.right &&
            bounds.bottom > viewport.top && bounds.top < viewport.bottom) onBounds(sourceKey, bounds)
    }
    // State changes can hand a source back without changing its final coordinates.
    val sourceGeometry = if (coordinates != null) {
        if (needsSourceBounds) SideEffect { refreshSource() }
        Modifier.onGloballyPositioned {
            coordinates.value = it
            refreshSource()
        }
    } else Modifier
    // A layer can move without placement. Resolve its actual bounds when hiding or opening
    // a detail, rather than forcing every animation frame back through composition.
    val identity = if (hidden.isNotEmpty()) Modifier.drawWithContent {
        val bounds = coordinates?.value?.takeIf { it.isAttached }?.boundsInWindow()
        if (bounds !in hidden) drawContent()
    } else Modifier
    val input = if (interactive && pixelsReady && covered && !future) Modifier.combinedClickable(
        role = Role.Button, onClick = { if (visible()) { refreshSource(); onClick() } },
        onLongClick = onLongClick?.let { action -> { if (visible()) { refreshSource(); action() } } }) else Modifier
    val needsLayerPosition = needsSourceBounds || replayOpener != null || hidden.isNotEmpty()
    val applyMotionLayer: GraphicsLayerScope.() -> Unit = motion@{
        val ownsPixels = visible()
        alpha = if (pixelsReady && ownsPixels) 1f else 0f
        // Keep the backup tile mounted for handoff without moving its invisible layer.
        if (!ownsPixels && !needsLayerPosition) return@motion
        val q = progress().coerceIn(0f, 1f)
        val resize = scale(q)
        position()
        scaleX = resize
        scaleY = resize
        transformOrigin = TransformOrigin(0f, 0f)
        shape = movingShape.at(q)
        clip = true
    }
    val motionLayer = if (retainLayerModifiers) {
        // Date decoration and semantics can change without replacing the cover's layer callback.
        remember(visible, pixelsReady, needsLayerPosition, progress, position, sourceSide, decodeSide, decode, movingShape) {
            Modifier.graphicsLayer(applyMotionLayer)
        }
    } else Modifier.graphicsLayer(applyMotionLayer)
    Box(Modifier.size(with(density) { decode.toDp() })
        .then(motionLayer)
        .then(sourceGeometry)
        .then(if (replayOpener == null) Modifier else Modifier.surfaceReturnTarget(replayOpener, cornerRadius = 10.dp))
        .then(if (showDateDetails && !hasArtwork) Modifier.drawBehind {
            if (pixelsReady && visible()) {
                val q = progress().coerceIn(0f, 1f)
                val resize = scale(q)
                val radius = with(density) { (4f + 6f * q).dp.toPx() } / resize
                drawRoundRect(ink.copy(alpha = (if (future) .018f else .045f) * movingDateAlpha(q)),
                    cornerRadius = CornerRadius(radius))
            }
        } else Modifier)
        .then(if (!showSelectionBorder) Modifier else Modifier.drawWithContent {
            drawContent()
            if (value == date && pixelsReady && visible()) {
                val q = progress().coerceIn(0f, 1f)
                val resize = scale(q)
                val stroke = with(density) { (1f + q).dp.toPx() } / resize
                val inset = stroke / 2f
                val radius = (with(density) { (4f + 6f * q).dp.toPx() } / resize - inset).coerceAtLeast(0f)
                drawRoundRect(ink.copy(alpha = .65f), topLeft = Offset(inset, inset),
                    size = Size((size.width - stroke).coerceAtLeast(0f), (size.height - stroke).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius(radius), style = Stroke(stroke))
            }
        })
        .then(input)
        .semantics {
            selected = value == date
            contentDescription = buildString {
                append(value)
                if (future) append("，尚未到来")
                else if (!covered) append("，读取中")
                else if (reference == null) append("，暂无聆听封面")
                if (reference != null) append("，" + reference.metadata.title)
            }
        }.testTag("archive_calendar_day_$value").then(identity)) {
        if (hasArtwork) ArchiveCalendarArtwork(reference!!, decodeSide,
            Modifier.fillMaxSize().testTag("archive_week_cover_$value"), cornerRadius = 0.dp)
        if (showDateDetails) {
            // Counter-scale the typography so it keeps the original physical 10sp size.
            Box(Modifier.align(Alignment.BottomEnd).width(24.dp).height(18.dp)
                .graphicsLayer {
                    if (!pixelsReady || !visible()) {
                        alpha = 0f
                        return@graphicsLayer
                    }
                    val q = progress().coerceIn(0f, 1f)
                    alpha = movingDateAlpha(q)
                    val resize = scale(q)
                    scaleX = 1f / resize
                    scaleY = 1f / resize
                    transformOrigin = TransformOrigin(1f, 1f)
                }) {
                if (hasArtwork) {
                    val dateShade = remember { Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .62f))) }
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(4.dp)).background(dateShade))
                }
                Text(value.dayOfMonth.toString(), color = if (hasArtwork) Color.White else ink,
                    fontWeight = FontWeight.Medium, style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp, lineHeight = 12.sp,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 4.dp, bottom = 3.dp))
            }
            if (!covered && !future) CircularProgressIndicator(Modifier.align(Alignment.Center).size(14.dp)
                .graphicsLayer {
                    if (!pixelsReady || !visible()) {
                        alpha = 0f
                        return@graphicsLayer
                    }
                    val q = progress().coerceIn(0f, 1f)
                    alpha = movingDateAlpha(q)
                    val resize = scale(q)
                    scaleX = 1f / resize
                    scaleY = 1f / resize
                }, color = ink, strokeWidth = 1.5.dp)
        }
    }
}
