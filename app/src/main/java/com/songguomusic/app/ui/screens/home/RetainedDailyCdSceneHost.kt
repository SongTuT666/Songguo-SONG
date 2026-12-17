package com.songguomusic.app.ui.screens.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toIntSize
import androidx.compose.ui.viewinterop.AndroidView
import com.songguomusic.app.ui.motion.RecordedSceneFrames
import org.json.JSONObject

/** The producer stays in the Activity's Compose owner while navigation projects its pixels. */
internal val LocalRetainedDailyCdScene = staticCompositionLocalOf<RetainedDailyCdScene?> { null }

internal class RetainedDailyCdScene(private val layer: GraphicsLayer) {
    private val frames = RecordedSceneFrames()
    private var currentLease by mutableStateOf<DailyCdSceneRetainer.Lease?>(null)
    var viewport by mutableStateOf(IntSize.Zero)
        private set
    private var recordedLease: DailyCdSceneRetainer.Lease? = null
    private var recordedDensity = 1f
    private var recordedFontScale = 1f
    private var recordedLayoutDirection = LayoutDirection.Ltr
    private var recordedSize = IntSize.Zero

    fun bind(lease: DailyCdSceneRetainer.Lease) {
        if (lease.isCurrent) currentLease = lease
    }

    fun resize(lease: DailyCdSceneRetainer.Lease, size: IntSize) {
        if (lease.isCurrent && currentLease === lease) viewport = size
    }

    fun release(lease: DailyCdSceneRetainer.Lease) {
        if (currentLease === lease) currentLease = null
        lease.release()
    }

    fun close() {
        currentLease?.release()
        currentLease = null
        recordedLease = null
    }

    fun forget(producer: DailyCdSceneView) {
        if (recordedLease?.view !== producer) return
        recordedLease = null
        if (layer.isReleased) return
        layer.record(Density(recordedDensity, recordedFontScale), recordedLayoutDirection, recordedSize) { }
    }

    fun record(scope: androidx.compose.ui.graphics.drawscope.ContentDrawScope, producer: DailyCdSceneView) {
        val lease = currentLease
        if (lease?.isCurrent != true || lease.view !== producer ||
            viewport.width <= 0 || viewport.height <= 0) return
        // DrawScope's wrapper redirects drawContent's canvas into the recording layer.
        with(scope) { layer.record { this@with.drawContent() } }
        recordedDensity = scope.density
        recordedFontScale = scope.fontScale
        recordedLayoutDirection = scope.layoutDirection
        recordedSize = scope.size.toIntSize()
        recordedLease = lease
        frames.didRecord()
    }

    fun draw(lease: DailyCdSceneRetainer.Lease, scope: DrawScope) {
        // Only the projection observes this signal. The producer never subscribes to its writes.
        frames.contentSignal
        if (lease.isCurrent && currentLease === lease && recordedLease === lease &&
            !layer.isReleased &&
            layer.size.width.toFloat() == scope.size.width &&
            layer.size.height.toFloat() == scope.size.height) {
            with(scope) { drawLayer(layer) }
        }
    }
}

/**
 * Owns one real AndroidView position outside the navigation destinations. Its draw commands are
 * recorded without painting here, then replayed inside the destination's existing transforms.
 */
@Composable
internal fun RetainedDailyCdSceneHost(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val retainer = remember(context) { DailyCdSceneRetainer.attachedHost(context) }
    if (retainer == null) {
        content()
        return
    }
    val layer = rememberGraphicsLayer()
    val scene = remember(retainer, layer) { RetainedDailyCdScene(layer) }
    DisposableEffect(retainer, scene) {
        onDispose {
            scene.close()
            retainer.detachHost()
        }
    }
    CompositionLocalProvider(LocalRetainedDailyCdScene provides scene) {
        Box(Modifier.fillMaxSize()) {
            RetainedDailyCdSceneProducer(retainer, scene)
            content()
        }
    }
}

@Composable
private fun RetainedDailyCdSceneProducer(
    retainer: DailyCdSceneRetainer,
    scene: RetainedDailyCdScene,
) {
    val retainedView = retainer.retainedView ?: return
    key(retainedView) {
        DisposableEffect(scene, retainedView) {
            onDispose { scene.forget(retainedView) }
        }
        Layout(
            modifier = Modifier.testTag("retained_daily_cd_host")
                .clearAndSetSemantics { }
                .drawWithContent { scene.record(this, retainedView) },
            content = {
                AndroidView(
                    factory = { retainedView },
                    modifier = Modifier.clearAndSetSemantics { },
                    // The retainer owns resource disposal, account changes and memory eviction.
                    onRelease = { },
                )
            },
        ) { measurables, constraints ->
            val viewport = scene.viewport
            val width = viewport.width.coerceIn(1, constraints.maxWidth.coerceAtLeast(1))
            val height = viewport.height.coerceIn(1, constraints.maxHeight.coerceAtLeast(1))
            val placeable = measurables.single().measure(Constraints.fixed(width, height))
            layout(width, height) { placeable.place(0, 0) }
        }
    }
}

/** Projects the real renderer at the original scene slot, keeping picking in the route's space. */
@Composable
internal fun RetainedDailyCdSceneProjection(
    host: RetainedDailyCdScene,
    lease: DailyCdSceneRetainer.Lease,
    scene: JSONObject,
    covers: List<DailyCdArtworkInput>,
    active: Boolean,
    modifier: Modifier,
    onView: (DailyCdSceneView?) -> Unit,
    onPresented: (Long) -> Unit,
    onError: (String) -> Unit,
) {
    val currentOnView by rememberUpdatedState(onView)
    val currentOnPresented by rememberUpdatedState(onPresented)
    val currentOnError by rememberUpdatedState(onError)
    DisposableEffect(host, lease) {
        host.bind(lease)
        currentOnView(lease.view)
        onDispose {
            if (lease.isCurrent) currentOnView(null)
            host.release(lease)
        }
    }
    SideEffect {
        if (lease.isCurrent) {
            lease.view.onPresented = { if (lease.isCurrent) currentOnPresented(it) }
            lease.view.onError = { if (lease.isCurrent) currentOnError(it) }
            lease.view.submitScene(scene, covers)
            lease.view.setActive(active)
        }
    }
    Box(modifier.onSizeChanged { host.resize(lease, it) }
        .drawWithContent { host.draw(lease, this) })
}
