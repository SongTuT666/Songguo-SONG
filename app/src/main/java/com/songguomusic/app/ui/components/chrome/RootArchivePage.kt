package com.songguomusic.app.ui.components.chrome

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import java.util.WeakHashMap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import com.songguomusic.app.ui.motion.LocalRootArchiveRetentionSlot
import androidx.compose.ui.unit.Dp
import com.songguomusic.app.ui.components.CaptureCoverBackdrop
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.playbackPageBackground
import com.songguomusic.app.ui.screens.home.HomeListeningWallViewModel
import com.songguomusic.app.ui.screens.home.LocalRootListeningCoverReader
import com.songguomusic.app.ui.screens.home.MusicTimeArchiveScreen

/** The real archive is the third Root body, with its own record search in the content. */
@Composable
internal fun RootArchivePage(
    playbackGlassColor: Color,
    isPageActive: Boolean,
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    onScrollAtTopChanged: (Boolean) -> Unit = {},
    contentBottomPadding: Dp,
    browseBottomPadding: (() -> Dp)? = null,
    ownsBack: Boolean = isPageActive,
    selectedRim: RootArchiveSelectedRim? = null,
) {
    val archiveSlot = LocalRootArchiveRetentionSlot.current
    val retainedOffscreen = archiveSlot?.offscreen?.value == true
    val semantics = if (retainedOffscreen) Modifier.clearAndSetSemantics { hideFromAccessibility() }
    else Modifier.testTag("root_archive_page")
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { CoverBackdrop(layer) }
    val homeCoverReader: HomeListeningWallViewModel = hiltViewModel()
    CompositionLocalProvider(LocalCoverBackdrop provides backdrop, LocalRootArchiveSelectedRim provides selectedRim,
        LocalRootListeningCoverReader provides homeCoverReader) {
        Box(Modifier.fillMaxSize().then(semantics)) {
            CaptureCoverBackdrop { capture ->
                Box(Modifier.fillMaxSize().then(capture).playbackPageBackground(cacheMapping = true)) {
                    MusicTimeArchiveScreen(
                        onBack = onBack,
                        onOpenPlayer = onOpenPlayer,
                        playbackGlassColor = playbackGlassColor,
                        isPageActive = isPageActive,
                        ownsBack = ownsBack,
                        contentBottomPadding = contentBottomPadding,
                        browseBottomPadding = browseBottomPadding,
                        onScrollAtTopChanged = onScrollAtTopChanged,
                    )
                }
            }
        }
    }
}


internal val LocalRootArchiveSelectedRim = staticCompositionLocalOf<RootArchiveSelectedRim?> { null }

/** One visible selected tile can sit outside the sampled Root body when it cannot affect its glass. */
internal enum class ArchiveRimConsumer { Mini, Dock, Replica, Lens, Account }

internal data class ArchiveRimFootprint(val role: ArchiveRimConsumer?, val coordinates: Any, val bounds: Rect)

/** Every known live consumer must provide a distinct complete source footprint. */
internal fun archiveRimOutsideSamples(rim: Rect, samples: List<ArchiveRimFootprint>): Boolean {
    if (samples.size != ArchiveRimConsumer.entries.size || rim.isEmpty) return false
    val coordinates = HashSet<Any>()
    val roles = HashSet<ArchiveRimConsumer>()
    for (sample in samples) {
        val role = sample.role ?: return false
        if (!roles.add(role) || !coordinates.add(sample.coordinates)) return false
        val bounds = sample.bounds
        if (!bounds.left.isFinite() || !bounds.top.isFinite() || !bounds.right.isFinite() ||
            !bounds.bottom.isFinite() || bounds.isEmpty || bounds.inflate(1f).overlaps(rim)) return false
    }
    return true
}

internal class RootArchiveSelectedRim {
    private val main = Handler(Looper.getMainLooper())
    private var touchInProgress by mutableStateOf(false)
    private var touchEpoch = 0L
    var selectedRim by mutableStateOf<ArchiveRimDrawing?>(null)
    private var overlayGeometry by mutableStateOf<ArchiveRimGeometry?>(null)
    var peerGeometryReady by mutableStateOf<(() -> Boolean)?>(null)
    var wallPageReady by mutableStateOf<(() -> Boolean)?>(null)
    private data class Sample(val local: Rect, val positioned: Rect)
    private val measuredFootprints = mutableMapOf<ArchiveRimConsumer?, WeakHashMap<LayoutCoordinates, Sample>>()
    private var footprintRevision by mutableStateOf(0)
    private var publishPending = false

    fun beginTouch() {
        touchEpoch++
        touchInProgress = true
    }

    fun endTouch() {
        val epoch = ++touchEpoch
        // Let an accepted click or the initial fling update its native pose before checking again.
        main.postDelayed({ if (touchEpoch == epoch) touchInProgress = false }, 120)
    }

    fun placeOverlay(coordinates: LayoutCoordinates?) {
        overlayGeometry = coordinates?.let(::archiveRimGeometry)
    }

    fun noteGlassSample(role: ArchiveRimConsumer?, coordinates: LayoutCoordinates?, footprint: Rect) {
        if (coordinates == null || !coordinates.isAttached) return
        val sample = Sample(footprint, coordinates.boundsInWindow())
        val byCoordinates = measuredFootprints.getOrPut(role) { WeakHashMap() }
        if (byCoordinates.put(coordinates, sample) == sample || publishPending) return
        publishPending = true
        // This callback is part of recording. Notify the draw observers after recording returns.
        main.post {
            publishPending = false
            measuredFootprints.values.forEach { samples -> samples.entries.removeAll { !it.key.isAttached } }
            footprintRevision++
        }
    }

    // Read pose and geometry only. Phase lives in the draw function and never invalidates the source.
    private fun calculatePlacement(): ArchiveRimPlacement? {
        if (touchInProgress) return null
        if (peerGeometryReady?.invoke() != true) return null
        val rim = selectedRim ?: return null
        val pose = rim.pose() ?: return null
        val gridGeometry = rim.geometry() ?: return null
        val rootGeometry = overlayGeometry ?: return null
        val gridOrigin = archiveRimUnitOrigin(gridGeometry.coordinates) ?: return null
        val rootOrigin = archiveRimUnitOrigin(rootGeometry.coordinates) ?: return null
        val footprint = Rect(gridOrigin + pose.origin, Size(pose.side, pose.side))
        val visible = gridGeometry.coordinates.boundsInWindow()
        // Only the complete, untransformed tile in the actual visible monthly viewport.
        if (!visible.encloses(footprint) || !rootGeometry.coordinates.boundsInWindow().encloses(footprint))
            return null
        if (footprint.left < gridOrigin.x + pose.clipLeft || footprint.right > gridOrigin.x + pose.clipRight)
            return null
        footprintRevision // invalidates only when a real optical consumer changes or appears
        val glassSamples = buildList {
            for ((role, byCoordinates) in measuredFootprints) for ((coordinate, sample) in byCoordinates) {
                if (!coordinate.isAttached) continue
                val origin = archiveRimUnitOrigin(coordinate) ?: return null
                add(ArchiveRimFootprint(role, coordinate, sample.local.translate(origin)))
            }
        }
        if (!archiveRimOutsideSamples(footprint, glassSamples)) return null
        return ArchiveRimPlacement(rim, pose, gridOrigin - rootOrigin)
    }


    val projection: ArchiveRimPlacement? by derivedStateOf {
        if (wallPageReady?.invoke() == true) calculatePlacement() else null
    }
}

internal fun Modifier.observeRootArchiveRimTouch(
    rim: RootArchiveSelectedRim,
    enabled: () -> Boolean = { true },
): Modifier = pointerInput(rim) {
    // Share the real pointer stream. All handling, hit tests and consumption stay with the original gestures.
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!enabled()) return@awaitEachGesture
        rim.beginTouch()
        try {
            do { val event = awaitPointerEvent(PointerEventPass.Initial) } while (event.changes.any { it.pressed })
        } finally {
            rim.endTouch()
        }
    }
}

internal class ArchiveRimDrawing(
    val geometry: () -> ArchiveRimGeometry?,
    val pose: () -> ArchiveRimPose?,
    val paint: DrawScope.(Float, Float) -> Unit,
)

internal data class ArchiveRimPose(
    val origin: Offset, val side: Float, val clipLeft: Float, val clipRight: Float, val tileSide: Int,
)

internal data class ArchiveRimPlacement(
    val rim: ArchiveRimDrawing, val pose: ArchiveRimPose, val gridOffset: Offset,
)

internal data class ArchiveRimGeometry(val coordinates: LayoutCoordinates, val visible: Rect, val origin: Offset)

internal fun archiveRimGeometry(coordinates: LayoutCoordinates): ArchiveRimGeometry? {
    val origin = archiveRimUnitOrigin(coordinates) ?: return null
    return ArchiveRimGeometry(coordinates, coordinates.boundsInWindow(), origin)
}

private fun Rect.encloses(other: Rect): Boolean =
    other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

private fun archiveRimUnitOrigin(coordinates: LayoutCoordinates): Offset? {
    if (!coordinates.isAttached || coordinates.size.width <= 0 || coordinates.size.height <= 0) return null
    val origin = coordinates.localToWindow(Offset.Zero)
    if (!origin.x.isFinite() || !origin.y.isFinite() || origin.x % 1f != 0f || origin.y % 1f != 0f) return null
    val width = coordinates.size.width.toFloat()
    val height = coordinates.size.height.toFloat()
    if (coordinates.localToWindow(Offset(width, 0f)) != origin + Offset(width, 0f) ||
        coordinates.localToWindow(Offset(0f, height)) != origin + Offset(0f, height) ||
        coordinates.localToWindow(Offset(width, height)) != origin + Offset(width, height)) return null
    return origin
}


@Composable
internal fun RootArchiveRimOverlay(rim: RootArchiveSelectedRim, modifier: Modifier) {
    DisposableEffect(rim) { onDispose { rim.placeOverlay(null) } }
    Box(modifier.onGloballyPositioned(rim::placeOverlay).graphicsLayer().drawBehind {
        val projection = rim.projection ?: return@drawBehind
        val pose = projection.pose
        val offset = projection.gridOffset + pose.origin
        val scale = pose.side / pose.tileSide
        clipRect(left = projection.gridOffset.x + pose.clipLeft) {
            withTransform({ translate(offset.x, offset.y); scale(scale, scale, pivot = Offset.Zero) }) {
                val previous = drawContext.size
                drawContext.size = Size(pose.tileSide.toFloat(), pose.tileSide.toFloat())
                try { projection.rim.paint(this, 0f, scale) }
                finally { drawContext.size = previous }
            }
        }
    })
}
