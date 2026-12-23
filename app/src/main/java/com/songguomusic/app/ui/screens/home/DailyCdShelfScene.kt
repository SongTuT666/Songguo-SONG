package com.songguomusic.app.ui.screens.home

import android.content.res.Resources
import android.graphics.Bitmap
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.components.onboardingAnchor
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.musicSourceMarkSelection
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.components.transparentMusicSourceResource
import com.songguomusic.app.ui.motion.LocalSongMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** A fixed set of local asset paths shared by WebGL and the native paper renderer. */
internal class DailyPhotoSourceMark private constructor(name: String, @DrawableRes private val drawable: Int) {
    val path = "mark/$name.png"

    private var pixels: Bitmap? = null

    @Synchronized
    fun bitmap(resources: Resources): Bitmap {
        pixels?.let { return it }
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val mark = resources.getDrawable(drawable, null).mutate()
        mark.setBounds(0, 0, bitmap.width, bitmap.height)
        mark.draw(android.graphics.Canvas(bitmap))
        pixels = bitmap
        return bitmap
    }

    companion object {
        private val builtins = MusicSource.entries.mapNotNull { source ->
            transparentMusicSourceResource(musicSourceMarkSelection(source))?.let {
                source to DailyPhotoSourceMark(source.name.lowercase(), it)
            }
        }.toMap()
        private val youtube = DailyPhotoSourceMark("youtube", R.drawable.youtube_music_source_mark)
        private val plugin = DailyPhotoSourceMark("plugin", R.drawable.soft_liquid_library)
        val routes = (builtins.values + listOf(youtube, plugin)).associateBy { "/daily_cd/" + it.path }

        // Follow PlaybackMusicSourceMark: actual audio provider takes priority over the catalog.
        fun forSong(song: Song): DailyPhotoSourceMark {
            if (song.source != MusicSource.PLUGIN) return builtins[song.source] ?: plugin
            val provider = song.platformData["pluginActualSource"]?.takeIf(String::isNotBlank)
            if (provider.equals("YouTube Music", ignoreCase = true)) return youtube
            if (provider != null) return builtins.entries.firstOrNull {
                it.key.displayName.equals(provider, ignoreCase = true)
            }?.value ?: plugin
            return when (song.pluginId ?: song.platformData["pluginId"]) {
                "netease" -> builtins[MusicSource.NETEASE] ?: plugin
                else -> plugin
            }
        }
    }
}

internal fun dailyCdRackItemOpening(opening: Float, extraction: Float): Float =
    opening.coerceIn(0f, 1f) * dailyCdRackSmoothStep((extraction - .9f) / .1f)

// Only a hit on paper waits for a possible second tap. The inlaid key bypasses this gate.
internal class DailyPaperTaps(private val scope: CoroutineScope, private val slop: Float) {
    private var first: Pair<String, Offset>? = null
    private var timer: Job? = null

    fun clear() {
        timer?.cancel()
        timer = null
        first = null
    }

    fun down(point: Offset) {
        val previous = first ?: return
        if ((previous.second - point).getDistance() > slop) clear()
        else timer?.cancel() // A second finger-down inside the window owns the pending tap.
    }

    fun tap(key: String, point: Offset, select: () -> Unit, heart: () -> Unit) {
        val previous = first
        clear()
        if (previous?.first == key && (previous.second - point).getDistance() <= slop) {
            heart()
            return
        }
        first = key to point
        timer = scope.launch {
            delay(215)
            first = null
            timer = null
            select()
        }
    }
}

private class PaperHeartTouch(val key: String, val origin: Offset, val adding: Boolean?)

/** Trace the foil edge at the contact point, then press in the ink. Lift the ink first on removal. */
@Composable
private fun PaperHeartFeedback(touch: PaperHeartTouch, finish: () -> Unit) {
    val motion = LocalSongMotion.current
    val phase = remember(touch) { Animatable(0f) }
    val move = motion.spatialMotionEnabled
    val removing = touch.adding == false
    LaunchedEffect(touch, move) {
        if (move) phase.animateTo(1f, tween(motion.durationMillis(if (removing) 440 else 665), easing = LinearEasing))
        else delay(230)
        finish()
    }
    Box(Modifier.size(96.dp).zIndex(100f).graphicsLayer {
        val t = phase.value
        val press = dailyCdRackSmoothStep(t / .26f)
        val release = dailyCdRackSmoothStep((t - .26f) / .24f)
        val scale = when {
            !move -> .92f
            removing -> 1f - .38f * dailyCdRackSmoothStep((t - .18f) / .82f)
            else -> .66f + .42f * press - .08f * release
        }
        translationX = touch.origin.x - size.width / 2f
        translationY = touch.origin.y - size.height / 2f - 5.dp.toPx() * release
        rotationZ = if (move) -4f + 3f * press else 0f
        scaleX = scale
        scaleY = scale
        alpha = if (move) dailyCdRackSmoothStep(t / .08f) * (1f - dailyCdRackSmoothStep((t - .64f) / .36f)) else 1f
    }.drawWithCache {
        val u = size.width / 100f
        val outline = Path().apply {
            moveTo(50.5f * u, 72.5f * u)
            cubicTo(42f * u, 66f * u, 24f * u, 55f * u, 24f * u, 41f * u)
            cubicTo(24f * u, 27f * u, 41f * u, 22f * u, 50f * u, 36f * u)
            cubicTo(59f * u, 21f * u, 76f * u, 27f * u, 76f * u, 40f * u)
            cubicTo(76f * u, 53f * u, 58f * u, 66f * u, 50.5f * u, 72.5f * u)
            close()
        }
        val measure = PathMeasure().apply { setPath(outline, true) }
        val trace = Path()
        val edge = Stroke(2.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val foil = Stroke(1.15f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val rose = Brush.linearGradient(
            listOf(Color(0xFFF88481), Color(0xFFD53950), Color(0xFFA51D39)),
            Offset(31f, 27f) * u, Offset(62f, 72f) * u,
        )
        val gold = Brush.linearGradient(
            listOf(Color(0xFFFFF3C9), Color(0xFFDEAD6B), Color(0xFFFFF6DC), Color(0xFFDF9A58)),
            Offset(24f, 48f) * u, Offset(76f, 53f) * u,
        )
        val glints = arrayOf(Offset(-31f, -23f), Offset(13f, -36f), Offset(36f, -7f),
            Offset(25f, 24f), Offset(-20f, 31f), Offset(-37f, 5f))
        onDrawBehind {
            val t = phase.value
            val amount = when {
                touch.adding == null -> 0f
                !move -> if (removing) 0f else 1f
                removing -> 1f - dailyCdRackSmoothStep((t - .08f) / .36f)
                else -> dailyCdRackSmoothStep((t - .15f) / .24f)
            }
            val progress = when {
                !move -> 1f
                removing -> 1f - dailyCdRackSmoothStep((t - .39f) / .52f)
                else -> dailyCdRackSmoothStep(t / .28f)
            }
            trace.reset()
            measure.getSegment(0f, measure.length * progress, trace, startWithMoveTo = true)
            if (amount > 0f) drawPath(outline, rose, alpha = amount * .94f)
            drawPath(trace, Color(0xCF902D34), style = edge)
            drawPath(trace, gold, style = foil)
            if (move) glints.forEachIndexed { index, direction ->
                val p = ((t - .12f - (index % 3) * .047f) / .59f).coerceIn(0f, 1f)
                val shine = 4f * p * (1f - p)
                if (shine > 0f) {
                    val travel = if (removing) 1f - p else p * (2f - p)
                    val at = center + direction * (u * (.70f + .43f * travel))
                    val r = u * shine
                    val highlight = Color(0xFFFFE7B0).copy(alpha = shine)
                    drawCircle(highlight, r, at)
                    if (index % 2 == 0) {
                        val ray = Offset(0f, 3.6f * r)
                        val cross = Offset(2.3f * r, 0f)
                        drawLine(highlight, at - ray, at + ray, r)
                        drawLine(highlight, at - cross, at + cross, r)
                    }
                }
            }
        }
    })
}

private data class PaperFinish(val liked: Boolean, val amount: Float, val tilt: Float)

/** One local GL scene displays the shelf. Compose retains all browsing and playback intent. */
@Composable
internal fun DailyCdShelfScene(
    songs: List<Song>,
    badgeSongs: List<Song>,
    rendererOwnerKey: String,
    position: Float,
    openings: Map<String, Float>,
    extractions: Map<String, Float>,
    rackCompact: Float,
    cardSize: Dp,
    spacingPx: Float,
    touchIntensity: Float,
    touchColor: Color,
    artworkFocusIndex: Int,
    onSelect: (Int) -> Unit,
    playingSongKey: String?,
    playbackRequestKey: String?,
    settled: Boolean,
    playEnabled: Boolean,
    onPlay: () -> Unit,
    favoriteFor: (Song) -> Boolean?,
    onHeart: (Song) -> Boolean,
    inputMoving: Boolean,
    onFirstPaper: () -> Unit,
    interruptEntrance: Boolean = false,
    dragging: Boolean = inputMoving,
) {
    val context = LocalContext.current
    val motion = LocalSongMotion.current
    var attempt by remember(rendererOwnerKey) { mutableIntStateOf(0) }
    val sessionKey = remember(rendererOwnerKey, attempt) { Any() }
    val density = LocalDensity.current
    val cardPx = with(density) { cardSize.toPx() }
    val contact = resolveDailyShelfContactColor(touchIntensity, touchColor)
    val contactIntensity = contact.intensity
    val contactTint = contact.tint
    val selected = clampDailyCoverShelfPosition(position, songs.size).roundToInt()
    var viewport by remember(sessionKey) { mutableStateOf(IntSize.Zero) }
    val rackWidth = viewport.width.toFloat().coerceAtLeast(0f)
    val compact = rackCompact.coerceIn(0f, 1f)
    val geometry = DailyPhotoGeometry(rackWidth, viewport.height.toFloat(), position, songs.size, rackCompact, cardPx)
    val selectedLightX = geometry.center
    val rackBottom = geometry.rail
    val beamHeight = with(density) { 6.dp.toPx() }
    val indices = dailyCoverShelfVisibleIndices(position, songs.size, radius = 2)
    fun metadataAt(index: Int): Song = badgeSongs.getOrNull(index)
        ?.takeIf { it.stableKey == songs[index].stableKey } ?: songs[index]
    var photoView by remember(sessionKey) { mutableStateOf<DailyPhotoGlView?>(null) }
    var presented by remember(sessionKey) { mutableStateOf(false) }
    var failure by remember(sessionKey) { mutableStateOf<String?>(null) }
    val skipSpatialEntrance = !motion.animationsEnabled || !motion.spatialMotionEnabled ||
        compact > 0.01f || extractions.values.any { it > 0.01f }
    val entranceAlpha = remember(sessionKey) { Animatable(if (!motion.animationsEnabled) 1f else 0f) }
    val entranceProgress = remember(sessionKey) { Animatable(if (skipSpatialEntrance) 1f else 0f) }
    LaunchedEffect(sessionKey, presented, failure, motion.animationsEnabled, motion.spatialMotionEnabled) {
        val ready = presented || failure != null
        if (!ready) return@LaunchedEffect
        onFirstPaper()
        if (!motion.animationsEnabled) {
            entranceAlpha.snapTo(1f)
            entranceProgress.snapTo(1f)
            return@LaunchedEffect
        }
        launch {
            if (entranceAlpha.value < 0.999f) {
                entranceAlpha.animateTo(1f, motion.optical(durationMillis = 145))
            }
        }
        launch {
            if (!motion.spatialMotionEnabled || interruptEntrance || compact > 0.01f ||
                extractions.values.any { it > 0.01f }
            ) {
                if (entranceProgress.value < 0.999f) {
                    entranceProgress.animateTo(1f, motion.response(110))
                }
            } else if (entranceProgress.value < 0.999f) {
                // Each paper has its own damped response to this shared time axis.
                entranceProgress.animateTo(1f, tween(motion.durationMillis(700), easing = LinearEasing))
            }
        }
    }
    LaunchedEffect(sessionKey, interruptEntrance) {
        if (interruptEntrance && (presented || failure != null)) {
            launch { if (entranceAlpha.value < 0.999f) entranceAlpha.animateTo(1f, motion.response(80)) }
            launch { if (entranceProgress.value < 0.999f) entranceProgress.animateTo(1f, motion.response(110)) }
        }
    }
    val poses = indices.associateWith { index ->
        geometry.arrivalPose(index, entranceProgress.value)
    }
    // New, re-entering and first-resolved cards start at their real value. Only changes
    // on an already mounted print animate, with the same clock for GL and native drawing.
    val finishes = indices.associateWith { index ->
        val song = songs[index]
        val liked = favoriteFor(song)
        val target = if (liked == true) 1f else 0f
        val amount = if (liked != null && motion.spatialMotionEnabled) key(rendererOwnerKey, song.stableKey) {
            animateFloatAsState(target, motion.optical(495), label = "dailyPaperFoil").value
        } else target
        // Use signed travel as well as yaw. A lifted sheet turns back towards
        // the stack before the finger stops, and either card can cross centre.
        val tilt = .93f * (index - position) - .009f * poses.getValue(index).yaw
        PaperFinish(liked == true, amount, tilt)
    }
    val focusPose = poses.getValue(selected)
    val latestPose by rememberUpdatedState(focusPose)
    var pressingKey by remember(sessionKey) { mutableStateOf(false) }
    val keyPressure by animateFloatAsState(if (pressingKey) 1f else 0f,
        motion.spatialSpring(dampingRatio = .77f, stiffness = 780f, visibilityThreshold = .005f),
        label = "dailyPhotoKeyPressure")
    val focusedKey = songs[selected].stableKey
    val canPlay = playEnabled && selected == artworkFocusIndex && abs(position - selected) < .24f
    val playLabel = when (focusedKey) {
        playbackRequestKey -> "正在连接"
        playingSongKey -> "暂停"
        else -> "播放这首"
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var active by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycle, photoView) {
        val observer = LifecycleEventObserver { _, _ ->
            active = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            photoView?.setActive(active)
        }
        lifecycle.addObserver(observer)
        photoView?.setActive(active)
        onDispose {
            lifecycle.removeObserver(observer)
            photoView?.setActive(false)
        }
    }
    val tapScope = rememberCoroutineScope()
    val taps = remember(sessionKey, density) { DailyPaperTaps(tapScope, with(density) { 46.dp.toPx() }) }
    val haptic = LocalHapticFeedback.current
    var heart by remember(sessionKey, focusedKey) { mutableStateOf<PaperHeartTouch?>(null) }
    LaunchedEffect(dragging, active) {
        if (dragging || !active) heart = null
    }
    // Only an active finger drag or lifecycle loss cancels a pending tap — letting the
    // settle animation finish or cross a card boundary never drops a mid-motion tap.
    DisposableEffect(taps, dragging, active, failure) {
        onDispose { taps.clear() }
    }
    val latestSelect by rememberUpdatedState(onSelect)
    val latestSongs by rememberUpdatedState(songs)
    val currentSelect by rememberUpdatedState<(String, Offset) -> Unit> { key, point ->
        val index = songs.indexOfFirst { it.stableKey == key }
        if (key.startsWith("@inlay:")) {
            taps.clear()
            if (canPlay && key == "@inlay:$focusedKey") onPlay()
        } else if (index >= 0 && !dragging && active) {
            taps.tap(key, point, select = {
                if (latestSongs.getOrNull(index)?.stableKey == key &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) latestSelect(index)
            }, heart = {
                val wasLiked = favoriteFor(songs[index])
                if (onHeart(songs[index])) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    heart = PaperHeartTouch(key, point, wasLiked?.not())
                }
            })
        }
    }
    val currentView by rememberUpdatedState(photoView)
    val currentPresented by rememberUpdatedState(presented)
    val scene = DailyPhotoSceneFrame(
        revision = 0L,
        ownerKey = rendererOwnerKey,
        position = position,
        selectedIndex = selected,
        selectedKey = focusedKey,
        paperLift = rackCompact,
        keyPressure = keyPressure,
        touchIntensity = contactIntensity,
        accentR = contactTint.red,
        accentG = contactTint.green,
        accentB = contactTint.blue,
        unit = density.density,
        settled = settled && entranceProgress.value >= .999f,
        motion = motion.animationsEnabled && motion.spatialMotionEnabled,
        viewportWidth = viewport.width,
        viewportHeight = viewport.height,
        items = indices.map { index ->
            val item = songs[index]
            val pose = poses.getValue(index)
            val metadata = metadataAt(index)
            val finish = finishes.getValue(index)
            DailyPhotoCardInput(
                index = index,
                key = item.stableKey,
                title = item.title,
                artist = item.displayArtist,
                durationSec = item.durationMs.coerceAtLeast(0L) / 1000L,
                sourceMark = DailyPhotoSourceMark.forSong(metadata),
                vip = metadata.requiresVipBadge(),
                locked = metadata.dailyUnavailableReason() != null,
                favorite = finish.liked,
                favoriteAmount = finish.amount,
                foilTilt = if (finish.amount > 0f) finish.tilt else 0f,
                playing = item.stableKey == playingSongKey,
                connecting = item.stableKey == playbackRequestKey,
                x = pose.x,
                y = pose.y,
                width = pose.width,
                yaw = pose.yaw,
                pitch = pose.pitch,
                roll = pose.roll,
                depth = pose.depth,
                light = pose.light,
                focus = pose.focus,
                coverUri = item.albumArtUri,
                fallbackSeed = item.albumId,
            )
        },
    )
    // Only the focus can be lifted. Fractional motion never changes artwork priority.
    val covers = remember(songs, artworkFocusIndex) {
        songs.mapIndexed { index, song ->
            val distance = abs(index - artworkFocusIndex)
            val priority = when {
                distance == 0 -> 0
                distance <= 3 -> 2 + distance
                else -> 100 + distance
            }
            DailyCdArtworkInput(song.stableKey, song.albumArtUri, song.albumId, title = song.title,
                coverPriority = priority)
        }.sortedBy { it.coverPriority }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }
        .testTag("daily_cd_renderer_status").semantics {
            stateDescription = when {
                failure != null -> "歌片兼容显示"
                presented -> "三维歌片已显示"
                else -> "正在准备三维歌片"
            }
        }) {
        if (failure == null) {
            key(sessionKey) {
                AndroidView(
                    factory = { ctx ->
                        DailyPhotoGlView(ctx, rendererOwnerKey).also { view ->
                            view.onPresented = { presented = true }
                            view.onError = { stage -> failure = stage }
                            view.setActive(active)
                            view.submit(scene, covers)
                            photoView = view
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                        .graphicsLayer {
                            alpha = entranceAlpha.value.coerceIn(0f, 1f)
                        }
                        .clearAndSetSemantics { },
                    update = { view ->
                        view.onPresented = { presented = true }
                        view.onError = { stage -> failure = stage }
                        view.setActive(active)
                        view.submit(scene, covers)
                    },
                    onRelease = { view ->
                        if (photoView === view) photoView = null
                        view.release()
                    },
                )
            }
            // The native gesture surface covers AndroidView, keeping drag ownership stable.
            Box(Modifier.fillMaxSize().pointerInput(taps) {
                detectTapGestures(onPress = { point ->
                    taps.down(point)
                    val pose = latestPose
                    val keyCenter = Offset(pose.x + pose.width * .36f, pose.y + pose.width * .52333f)
                    val inlay = (point - keyCenter).getDistance() <= maxOf(27.dp.toPx(), pose.width * .115f)
                    if (inlay) pressingKey = true
                    try {
                        if (!tryAwaitRelease()) taps.clear()
                    } finally { if (inlay) pressingKey = false }
                }) { point ->
                    val view = currentView
                    if (currentPresented && view != null) {
                        val key = view.pick(point.x, point.y)
                        if (key == null) taps.clear() else currentSelect(key, point)
                    }
                }
            })
            // The optical button is part of the same GL mesh. Pointer picks use the
            // last presented face. This separate semantics node supports keyboard/TalkBack.
            if (presented && selected == artworkFocusIndex) {
                Box(Modifier.size(56.dp).graphicsLayer {
                    translationX = focusPose.x + focusPose.width * .36f - size.width / 2
                    translationY = focusPose.y + focusPose.width * .52333f - size.height / 2
                }.testTag("daily_shelf_play").semantics {
                    role = Role.Button
                    contentDescription = "$playLabel ${songs[selected].title}"
                    stateDescription = if (playingSongKey == focusedKey) "播放中" else playLabel
                    if (!canPlay) disabled()
                    onClick(playLabel) { if (canPlay) onPlay(); canPlay }
                })
            }
            DailyCdWaitingGlow(
                visible = !presented || entranceAlpha.value < 0.999f,
                entranceAlpha = entranceAlpha.value,
                viewport = viewport,
                spacingPx = spacingPx,
                selectedLightX = selectedLightX,
                rackBottom = rackBottom,
                beamHeight = beamHeight,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            // Same slot geometry, gestures and playback routing on devices without WebGL.
            for (index in indices) {
                val pose = poses.getValue(index)
                val item = songs[index]
                val cardWidth = with(density) { pose.width.toDp() }
                key(item.stableKey) {
                    DailyPhotoFallback(
                        song = metadataAt(index), index = index,
                        focused = index == selected && selected == artworkFocusIndex,
                        playing = item.stableKey == playingSongKey,
                        connecting = item.stableKey == playbackRequestKey,
                        settled = settled && entranceProgress.value >= .999f,
                        favorite = finishes.getValue(index).liked,
                        favoriteAmount = finishes.getValue(index).amount,
                        foilTilt = finishes.getValue(index).tilt,
                        playEnabled = canPlay, onPlay = { taps.clear(); onPlay() },
                        onSelect = { currentSelect(item.stableKey, Offset(pose.x, pose.y)) },
                        modifier = Modifier.align(Alignment.Center)
                            .size(cardWidth, cardWidth * (4f / 3f)).zIndex(pose.depth)
                            .graphicsLayer {
                                translationX = pose.x - viewport.width * .5f
                                translationY = pose.y - viewport.height * .5f
                                rotationY = pose.yaw
                                rotationX = pose.pitch
                                rotationZ = pose.roll
                                cameraDistance = viewport.width * (1450f / 390f) + 1f
                                alpha = entranceAlpha.value.coerceIn(0f, 1f) *
                                    (1f - dailyCdRackSmoothStep((abs(position - index) - 2.03f) / .8f))
                            },
                    )
                }
            }
            Text("三维歌片暂不可用，轻点重试", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .8f),
                modifier = Modifier.align(Alignment.BottomCenter).clickable {
                    presented = false
                    failure = null
                    attempt++
                }.padding(12.dp))
        }
        if ((presented || failure != null) && selected == artworkFocusIndex &&
            viewport.width > 0 && viewport.height > 0 && focusPose.width > 1f
        ) {
            val cardHeightPx = focusPose.width * (4f / 3f)
            Box(
                Modifier
                    .offset {
                        IntOffset(
                            (focusPose.x - focusPose.width * 0.5f).roundToInt(),
                            (focusPose.y - cardHeightPx * 0.5f).roundToInt(),
                        )
                    }
                    .size(
                        with(density) { focusPose.width.toDp() },
                        with(density) { cardHeightPx.toDp() },
                    )
                    .onboardingAnchor("daily_paper_card"),
            )
            val playSizePx = maxOf(with(density) { 44.dp.toPx() }, focusPose.width * 0.16f)
            val playCenterX = focusPose.x + focusPose.width * 0.36f
            val playCenterY = focusPose.y + focusPose.width * 0.52333f
            Box(
                Modifier
                    .offset {
                        IntOffset(
                            (playCenterX - playSizePx * 0.5f).roundToInt(),
                            (playCenterY - playSizePx * 0.5f).roundToInt(),
                        )
                    }
                    .size(with(density) { playSizePx.toDp() })
                    .onboardingAnchor("daily_paper_play"),
            )
        }
        heart?.let { touch ->
            if (indices.any { songs[it].stableKey == touch.key }) PaperHeartFeedback(touch) {
                if (heart === touch) heart = null
            }
        }
    }
}

/** The parent describes preparation throughout. Brief waits need no extra visible copy. */
@Composable
internal fun DailyCdPreparationLabel(text: String, modifier: Modifier = Modifier) {
    var showLabel by remember(text) { mutableStateOf(false) }
    val alpha = remember(text) { Animatable(0f) }
    val motion = LocalSongMotion.current
    LaunchedEffect(text) {
        delay(750)
        showLabel = true
        if (motion.animationsEnabled) alpha.animateTo(1f, motion.optical(240))
        else alpha.snapTo(1f)
    }
    if (showLabel) Text(
        text = text,
        modifier = modifier
            .graphicsLayer { this.alpha = alpha.value }
            .clearAndSetSemantics { },
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .72f),
    )
}

internal data class DailyShelfContactStyle(
    val intensity: Float,
    val colorValid: Boolean,
    val color: Color,
    val tint: Color,
)

internal fun resolveDailyShelfContactColor(touchIntensity: Float, touchColor: Color): DailyShelfContactStyle {
    val intensity = if (touchIntensity.isFinite()) touchIntensity.coerceIn(0f, 1f) else 0f
    val valid = touchColor.red.isFinite() && touchColor.green.isFinite() && touchColor.blue.isFinite()
    val color = if (valid) Color(
        touchColor.red.coerceIn(0f, 1f),
        touchColor.green.coerceIn(0f, 1f),
        touchColor.blue.coerceIn(0f, 1f),
    ) else Color.White
    val brightness = maxOf(color.red, color.green, color.blue)
    val tint = if (brightness > .001f) Color(
        .45f + .55f * color.red / brightness,
        .45f + .55f * color.green / brightness,
        .45f + .55f * color.blue / brightness,
    ) else Color.White
    return DailyShelfContactStyle(intensity, valid, color, tint)
}

/** Shared WebGL lease & lifecycle STARTED observer reused by both Paper and CD 3D shelves. */
@Composable
internal fun rememberDailyCdLifecycleActive(
    lifecycle: Lifecycle,
    lease: DailyCdSceneRetainer.Lease,
    sceneView: DailyCdSceneView?,
): Boolean {
    var active by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lease) {
        onDispose { lease.release() }
    }
    DisposableEffect(lifecycle, sceneView, lease) {
        val observer = LifecycleEventObserver { _, _ ->
            active = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (lease.isCurrent) sceneView?.setActive(active)
        }
        lifecycle.addObserver(observer)
        if (lease.isCurrent) sceneView?.setActive(active)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lease.isCurrent) sceneView?.setActive(false)
        }
    }
    return active
}

@Composable
internal fun DailyCdWebGlProjection(
    retainedHost: RetainedDailyCdScene?,
    lease: DailyCdSceneRetainer.Lease,
    scene: JSONObject,
    covers: List<DailyCdArtworkInput>,
    active: Boolean,
    alphaProvider: () -> Float,
    onViewChange: (DailyCdSceneView?) -> Unit,
    onReleaseView: (DailyCdSceneView) -> Unit,
    onPresented: () -> Unit,
    onError: (String) -> Unit,
) {
    key(lease) {
        val projectionModifier = Modifier.fillMaxSize()
            .graphicsLayer {
                val a = alphaProvider().coerceIn(0f, 1f)
                alpha = a
                compositingStrategy = if (a in 0.001f..0.999f) {
                    CompositingStrategy.Offscreen
                } else {
                    CompositingStrategy.Auto
                }
            }
            .clearAndSetSemantics { }
        if (retainedHost != null) {
            RetainedDailyCdSceneProjection(
                host = retainedHost,
                lease = lease,
                scene = scene,
                covers = covers,
                active = active,
                modifier = projectionModifier,
                onView = onViewChange,
                onPresented = { onPresented() },
                onError = onError,
            )
        } else {
            AndroidView(
                factory = { lease.view.also(onViewChange) },
                modifier = projectionModifier,
                onRelease = { view ->
                    onReleaseView(view)
                    lease.release()
                },
                update = { view ->
                    if (!lease.isCurrent) return@AndroidView
                    view.onPresented = { onPresented() }
                    view.onError = onError
                    view.submitScene(scene, covers)
                    view.setActive(active)
                },
            )
        }
    }
}

@Composable
internal fun DailyCdWaitingGlow(
    visible: Boolean,
    entranceAlpha: Float,
    viewport: IntSize,
    spacingPx: Float,
    selectedLightX: Float,
    rackBottom: Float,
    beamHeight: Float,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    val glowTransition = rememberInfiniteTransition(label = "dailyCdWaitingGlow")
    val glowBreath by glowTransition.animateFloat(
        initialValue = 0.11f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dailyCdWaitingGlowAlpha",
    )
    val glowFade = (1f - entranceAlpha).coerceIn(0f, 1f)
    val reflection = MaterialTheme.colorScheme.onSurface.copy(alpha = glowBreath * glowFade)
    Canvas(modifier.clearAndSetSemantics { }) {
        val radius = minOf(spacingPx * 3f, size.width * .18f)
        if (viewport.width > 0 && viewport.height > 0 && radius > 0f) {
            val center = Offset(selectedLightX, rackBottom + beamHeight / 2f)
            scale(1f, (beamHeight * 1.5f / radius).coerceAtMost(1f), pivot = center) {
                drawCircle(
                    Brush.radialGradient(listOf(reflection, Color.Transparent), center, radius),
                    radius = radius,
                    center = center,
                )
            }
        }
    }
}
