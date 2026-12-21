package com.songguomusic.app.ui.screens.home

import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.miniPlayerBottomPaddingTargetDp
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSongPlayerListScope
import com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin
import com.songguomusic.app.util.artworkMemoryMatchIdentity
import com.songguomusic.app.util.loadArtworkStageTint
import com.songguomusic.app.util.withReadOnlyArtworkBitmap
import com.songguomusic.app.visual.immersive.stageArtworkTint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class DailyCdSwitchPhase(val description: String) {
    RETURNING("收回"), MOVING("移动"),
    COMPACTING("准备抽出"), IDLE("停稳"),
}

/** Shared luminous blurred cover atmosphere reused by both the CD shelf and the list underlay. */
@Composable
internal fun DailyCoverShelfAtmosphereLayer(
    tint: () -> Color,
    diffuse: android.graphics.Bitmap?,
    modifier: Modifier = Modifier,
    paper: (DrawScope.() -> Unit)? = null,
) {
    val motion = LocalSongMotion.current
    Box(modifier.drawWithCache {
        val glowCenter = androidx.compose.ui.geometry.Offset(size.width * .5f, size.height * .32f)
        val glowRadius = maxOf(size.width, size.height) * .72f
        var cachedTint = Color.Unspecified
        var cachedGlow: Brush? = null
        onDrawBehind {
            val currentTint = tint()
            drawRect(currentTint)
            val glow = cachedGlow?.takeIf { cachedTint == currentTint }
                ?: Brush.radialGradient(
                    colors = listOf(lerp(currentTint, Color.White, .18f).copy(alpha = .45f), Color.Transparent),
                    center = glowCenter,
                    radius = glowRadius,
                ).also {
                    cachedTint = currentTint
                    cachedGlow = it
                }
            drawRect(glow)
            paper?.invoke(this)
        }
    }) {
        if (paper != null) {
            // Keep the sides in the artwork's hue. Shade only as much as the white chrome needs.
            Box(Modifier.fillMaxSize().drawWithCache {
                val foot = Brush.verticalGradient(
                    0f to Color(0x74090D13), .14f to Color(0x53090D13), .35f to Color(0x10090D13),
                    .59f to Color(0x48090D13), .755f to Color(0xAB090D13), 1f to Color(0xDE090D13))
                val softbox = Brush.radialGradient(listOf(Color(0x2AFFF9EC), Color.Transparent),
                    androidx.compose.ui.geometry.Offset(size.width * .03f, size.height * .22f), size.width * .87f)
                onDrawBehind { drawRect(softbox); drawRect(foot) }
            })
        } else {
            Crossfade(diffuse, animationSpec = motion.color(), label = "dailyShelfArtworkAtmosphere") { bitmap ->
                if (bitmap != null) Image(
                    bitmap.asImageBitmap(), null,
                    Modifier.fillMaxSize().graphicsLayer { alpha = .78f },
                    contentScale = ContentScale.Crop,
                )
            }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                Color.Black.copy(alpha = .36f), Color.Black.copy(alpha = .16f),
                Color.Black.copy(alpha = .54f),
            ))))
        }
    }
}

private data class PaperAtmosphere(val ground: Color, val diffuse: ImageBitmap)

private data class PaperBlend(val a: PaperAtmosphere, val b: PaperAtmosphere, val fraction: Float) {
    val tint = if (a === b || fraction == 0f) a.ground else lerp(a.ground, b.ground, fraction)
}

private fun DrawScope.drawPaperImage(bitmap: ImageBitmap, opacity: Float, filter: ColorFilter) {
    if (opacity <= 0f) return
    // Match the centred crop of the static background, including non-square covers.
    val scale = maxOf(size.width / bitmap.width, size.height / bitmap.height)
    val width = (scale * bitmap.width).roundToInt()
    val height = (scale * bitmap.height).roundToInt()
    drawImage(bitmap, dstSize = IntSize(width, height),
        dstOffset = IntOffset((size.width.roundToInt() - width) / 2, (size.height.roundToInt() - height) / 2),
        alpha = opacity, colorFilter = filter)
}

private fun paperGround(source: Color): Color {
    val ink = deriveBarColor(listOf(source))
    val grey = .213f * ink.red + .715f * ink.green + .072f * ink.blue
    fun channel(c: Float) = (grey * 1.12f + (c - grey) * 1.62f).coerceIn(.035f, .92f)
    return Color(channel(ink.red), channel(ink.green), channel(ink.blue))
}

internal fun dailyPaperAtmosphereKey(song: Song): String =
    song.remoteArtworkUrl?.takeIf(String::isNotBlank)?.let(::artworkMemoryMatchIdentity)
        ?: "local:${song.albumId}"

internal fun dailyPaperEvictionKey(
    cachedKeys: Set<String>,
    protectedKeys: Set<String>,
    songKeysByIndex: List<String>,
    currentPosition: Float,
    maxEntries: Int = 16,
): String? {
    if (cachedKeys.size <= maxEntries) return null
    val evictable = cachedKeys.filter { it !in protectedKeys }
    if (evictable.isEmpty()) return null
    return evictable.maxByOrNull { key ->
        var best = Float.POSITIVE_INFINITY
        for (i in songKeysByIndex.indices) {
            if (songKeysByIndex[i] == key) {
                best = minOf(best, abs(i - currentPosition))
            }
        }
        best
    }
}

/** A warm pair follows the same fractional position as the paper, including spring reversals. */
@Composable
internal fun DailyCoverShelfScene(
    songs: List<Song>, position: FloatState, focus: Int,
    playerListScope: String, fallbackColor: Color, content: @Composable () -> Unit,
) {
    val motion = LocalSongMotion.current
    val context = LocalContext.current
    // Key cached atmospheres by canonical artwork identity rather than `songs` list equality so
    // pull-to-refresh with unchanged tracks (or refreshed metadata/URL tokens) never wipes the
    // decoded background or flashes solid `fallbackColor`. Genuine cover changes keep `lastFocus`
    // painted until the new atmosphere finishes decoding and crossfades in.
    val samples = remember(context) { mutableStateMapOf<String, PaperAtmosphere>() }
    val printColor = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.42f) }) }
    val arrivals = remember(context) { mutableStateMapOf<String, PaperBlend>() }
    var lastFocus by remember(context) { mutableStateOf<PaperAtmosphere?>(null) }
    var lastFocusKey by remember(context) { mutableStateOf<String?>(null) }
    val latestSongs by rememberUpdatedState(songs)
    val focusKey = songs.getOrNull(focus)?.let(::dailyPaperAtmosphereKey)
    LaunchedEffect(samples, focusKey) {
        if (focusKey != null) {
            samples[focusKey]?.let {
                lastFocus = it
                lastFocusKey = focusKey
            }
        }
    }
    for (offset in intArrayOf(0, -1, 1, -2, 2, -3, 3)) {
        val index = focus + offset
        val song = songs.getOrNull(index) ?: continue
        val uri = song.albumArtUri
        val artworkKey = dailyPaperAtmosphereKey(song)
        key(index) {
            LaunchedEffect(samples, artworkKey, uri) {
                if (artworkKey in samples) return@LaunchedEffect
                val sample = try {
                    withContext(Dispatchers.Default) {
                        withReadOnlyArtworkBitmap(context.applicationContext, uri) { bitmap ->
                            val diffuse = createPlayerBackgroundPreview(bitmap).also { it.prepareToDraw() }
                            PaperAtmosphere(paperGround(Color(stageArtworkTint(bitmap))), diffuse.asImageBitmap())
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: return@LaunchedEffect
                val currentSongs = latestSongs
                val current = position.floatValue
                val near = clampDailyCoverShelfPosition(current, currentSongs.size).roundToInt()
                val currentIndex = currentSongs.indexOfFirst { dailyPaperAtmosphereKey(it) == artworkKey }
                val neighborIndex = when {
                    currentIndex < 0 -> -1
                    currentIndex > current -> currentIndex - 1
                    else -> currentIndex + 1
                }
                val previous = currentSongs.getOrNull(neighborIndex)?.let(::dailyPaperAtmosphereKey)
                    ?.let(samples::get)
                    ?: lastFocus
                samples[artworkKey] = sample
                if (currentSongs.getOrNull(near)?.let(::dailyPaperAtmosphereKey) == artworkKey) {
                    lastFocus = sample
                    lastFocusKey = artworkKey
                }
                val protectedKeys = buildSet {
                    add(artworkKey)
                    lastFocusKey?.let(::add)
                    for (d in -3..3) {
                        currentSongs.getOrNull(near + d)?.let(::dailyPaperAtmosphereKey)?.let(::add)
                    }
                }
                dailyPaperEvictionKey(
                    cachedKeys = samples.keys,
                    protectedKeys = protectedKeys,
                    songKeysByIndex = currentSongs.map(::dailyPaperAtmosphereKey),
                    currentPosition = current,
                )?.let(samples::remove)
                if (currentIndex >= 0 && abs(current - currentIndex) < 1f && previous != null && previous !== sample) try {
                    arrivals[artworkKey] = PaperBlend(previous, sample, 0f)
                    animate(0f, 1f, animationSpec = motion.optical(105)) { alpha, _ ->
                        arrivals[artworkKey] = PaperBlend(previous, sample, alpha)
                    }
                } finally {
                    arrivals.remove(artworkKey)
                }
            }
        }
    }
    val blend by remember(samples, arrivals, position) {
        derivedStateOf {
            val currentSongs = latestSongs
            val p = position.floatValue
            val span = dailyPaperSpan(p, currentSongs.size)
            val leftKey = currentSongs.getOrNull(span.left)?.let(::dailyPaperAtmosphereKey)
            val rightKey = currentSongs.getOrNull(span.right)?.let(::dailyPaperAtmosphereKey)
            val left = leftKey?.let(samples::get)
            val right = rightKey?.let(samples::get)
            if (span.fraction == 0f || leftKey == rightKey) {
                leftKey?.let(arrivals::get) ?: (left ?: lastFocus)?.let { PaperBlend(it, it, 0f) }
            } else if (left != null && right != null) {
                val t = span.fraction
                val weight = t * (arrivals[rightKey]?.fraction ?: 1f) +
                    (1f - t) * (1f - (arrivals[leftKey]?.fraction ?: 1f))
                PaperBlend(left, right, weight)
            } else {
                leftKey?.let(arrivals::get) ?: rightKey?.let(arrivals::get) ?:
                    (left ?: right ?: lastFocus)?.let { PaperBlend(it, it, 0f) }
            }
        }
    }
    DailyShelfBackdrop(
        playerListScope = playerListScope,
        fallbackColor = fallbackColor,
        tint = { blend?.tint ?: fallbackColor },
        diffuse = null,
        paper = {
            blend?.let { frame ->
                drawPaperImage(frame.a.diffuse, dailyPaperFirstAlpha(frame.fraction), printColor)
                drawPaperImage(frame.b.diffuse, DailyPaperInk * frame.fraction, printColor)
            }
        },
        content = content,
    )
}

@Composable
internal fun DailyShelfBackdrop(
    playerListScope: String,
    fallbackColor: Color,
    tint: () -> Color,
    diffuse: android.graphics.Bitmap?,
    paper: (DrawScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val motion = LocalSongMotion.current
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { CoverBackdrop(layer).also { it.backgroundOnly = true } }
    val floor = remember(fallbackColor) { lerp(Color.Black, fallbackColor, .28f) }
    val baseScheme = MaterialTheme.colorScheme
    val scheme = remember(baseScheme, floor) {
        baseScheme.copy(
            background = floor, surface = floor,
            onBackground = Color.White, onSurface = Color.White,
            onSurfaceVariant = Color.White.copy(alpha = .78f),
        )
    }
    com.songguomusic.app.ui.components.GlassMaterialTheme(colorScheme = scheme) {
        Box(Modifier.fillMaxSize().clipToBounds()) {
            CompositionLocalProvider(LocalGlassBackgroundBackdrop provides null, LocalCoverBackdrop provides null) {
                DailyCoverShelfAtmosphereLayer(
                    tint = tint,
                    diffuse = diffuse,
                    paper = paper,
                    modifier = Modifier.fillMaxSize().captureGlassBackdrop(backdrop),
                )
            }
            CompositionLocalProvider(
                LocalGlassBackgroundBackdrop provides backdrop,
                LocalCoverBackdrop provides backdrop,
                LocalPopupCoverBackdrop provides backdrop,
                LocalGlassDarkInk provides false,
                LocalSongPlayerListScope provides playerListScope,
            ) {
                ProvideSongChromePlaybackMaterial(
                    source = backdrop,
                    dark = true,
                    reducedMotion = !motion.animationsEnabled,
                    content = content,
                )
            }
        }
    }
}

internal data class DailyShelfTouchLight(
    val color: Color,
    val intensity: Float,
    val colorReady: Boolean,
)

@Composable
internal fun rememberDailyShelfTouchLight(
    albumArtUri: android.net.Uri,
    active: Boolean,
    resetOnUriChange: Boolean,
): DailyShelfTouchLight {
    val context = LocalContext.current
    val motion = LocalSongMotion.current
    var touchArtworkColor by if (resetOnUriChange) {
        remember(albumArtUri) { mutableStateOf<Color?>(null) }
    } else {
        remember { mutableStateOf<Color?>(null) }
    }
    LaunchedEffect(context, albumArtUri) {
        touchArtworkColor = try {
            loadArtworkStageTint(context, albumArtUri)?.let { Color(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    val touchColor by animateColorAsState(
        touchArtworkColor?.let { lerp(it, Color.White, .22f) } ?: Color.White,
        animationSpec = motion.optical(120),
        label = "dailyCdTouchColor",
    )
    val touchIntensity by animateFloatAsState(
        if (active) 1f else 0f,
        animationSpec = motion.response(if (active) 80 else 160),
        label = "dailyCdTouchLight",
    )
    return DailyShelfTouchLight(touchColor, touchIntensity, touchArtworkColor != null)
}

internal class DailyShelfGalleryTicker(
    initialIndex: Int,
    private val hapticsProvider: () -> androidx.compose.ui.hapticfeedback.HapticFeedback,
    private val countProvider: () -> Int,
) {
    private var feedbackIndex = initialIndex
    private var lastTickAt = 0L

    fun onDragStarted(position: Float) {
        feedbackIndex = clampDailyCoverShelfPosition(position, countProvider()).roundToInt()
        lastTickAt = SystemClock.uptimeMillis() - 55L
        tick()
    }

    fun onPositionChanged(target: Float) {
        val next = dailyRulerHapticIndex(target, feedbackIndex, countProvider())
        if (next != feedbackIndex) {
            feedbackIndex = next
            tick()
        }
    }

    private fun tick() {
        val now = SystemClock.uptimeMillis()
        if (countProvider() > 1 && now - lastTickAt >= 55L) {
            hapticsProvider().performHapticFeedback(HapticFeedbackType.TextHandleMove)
            lastTickAt = now
        }
    }
}

@Composable
internal fun rememberDailyGalleryTicker(
    ownerKey: String,
    initialIndex: Int,
    count: Int,
): DailyShelfGalleryTicker {
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val latestCount by rememberUpdatedState(count)
    return remember(ownerKey) { DailyShelfGalleryTicker(initialIndex, { haptics }, { latestCount }) }
}

internal fun dailyPaperCommentEntering(
    position: Float, selected: Int, landing: Int, dragging: Boolean, settling: Boolean,
): Boolean = !dragging && (!settling || (selected == landing && abs(position - selected) < .38f))

/** Browsing owns only this route's fractional cover position. Playback is an explicit action. */
@Composable
internal fun DailyCoverShelf(
    songs: List<Song>,
    badgeSongs: List<Song>,
    rendererOwnerKey: String,
    positionState: MutableFloatState,
    openedSongKey: String?,
    inspectedSongKey: String?,
    playingSongKey: String? = null,
    onInspect: (String?) -> Unit,
    favoriteFor: (Song) -> Boolean?,
    onHeart: (Song) -> Boolean,
    busy: Boolean,
    playbackRequestKey: String?,
    canStartPlayback: () -> Boolean,
    warmComment: (Song) -> Unit,
    lyrics: @Composable (Song, Boolean, Boolean, Modifier) -> Unit,
    onPlay: (Int) -> Unit,
    onShowList: () -> Unit,
    onboardingActive: Boolean = true,
    modifier: Modifier = Modifier,
    swipeProgress: () -> Float = { 0f },
) {
    if (songs.isEmpty()) return
    val position = positionState.floatValue
    val selected = clampDailyCoverShelfPosition(position, songs.size).roundToInt()
    val song = songs[selected]
    val viewing = inspectedSongKey != null
    val latestInspected by rememberUpdatedState(inspectedSongKey)
    val playBusy = playbackRequestKey != null
    val playSelected = rememberPlayerLaunchWithoutSongOrigin {
        if (!busy && !playBusy && canStartPlayback()) onPlay(selected)
    }
    val motion = LocalSongMotion.current
    val context = LocalContext.current
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val scope = rememberCoroutineScope()
    val latestCount by rememberUpdatedState(songs.size)
    val songKeys = remember(songs) { songs.map(Song::stableKey) }
    var settling by remember { mutableStateOf<Job?>(null) }
    var landingIndex by remember(rendererOwnerKey, songKeys) { mutableIntStateOf(selected) }
    var landingSpeed by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val galleryTicker = rememberDailyGalleryTicker(rendererOwnerKey, selected, songs.size)
    val touchLight = rememberDailyShelfTouchLight(song.albumArtUri, active = dragging, resetOnUriChange = false)
    val touchColor = touchLight.color
    val touchIntensity = touchLight.intensity
    // One fractional position drives the whole stack, even while it is pulled forward.
    // A swipe can take over a landing without waiting for a second rack animation.
    val rackCompact by animateFloatAsState(
        targetValue = if (viewing) 1f else 0f,
        animationSpec = motion.spatialSpring(dampingRatio = .818f, stiffness = 148f, visibilityThreshold = .001f),
        label = "dailyPhotoLift",
    )
    val inputMoving = dragging || settling?.isActive == true
    // Start the incoming quote while its existing positional fade is still in progress.
    // Never advance the random draw for intermediate cards on a long ruler jump.
    val entering = dailyPaperCommentEntering(position, selected, landingIndex, dragging, settling?.isActive == true)
    val latestWarm by rememberUpdatedState(warmComment)
    LaunchedEffect(rendererOwnerKey, songs, selected, entering) {
        if (!entering) return@LaunchedEffect
        delay(90)
        songs.getOrNull(selected + 1)?.let(latestWarm)
        songs.getOrNull(selected - 1)?.let(latestWarm)
    }
    val switchPhase = when {
        inputMoving -> DailyCdSwitchPhase.MOVING
        viewing && rackCompact < .999f -> DailyCdSwitchPhase.COMPACTING
        !viewing && rackCompact > .001f -> DailyCdSwitchPhase.RETURNING
        else -> DailyCdSwitchPhase.IDLE
    }
    fun focus(
        index: Int,
        velocity: Float = 0f,
        followInput: Boolean = false,
        preserveVelocity: Boolean = false,
    ) {
        val target = index.coerceIn(0, (latestCount - 1).coerceAtLeast(0)).toFloat()
        landingIndex = target.toInt()
        songs.getOrNull(landingIndex)?.let(latestWarm)
        if (latestInspected != null) onInspect(songs[target.toInt()].stableKey)
        if (abs(positionState.floatValue - target) < .001f && settling?.isActive != true) return
        val retarget = (viewing || preserveVelocity) && settling?.isActive == true && !followInput
        val initialSpeed = if (retarget) landingSpeed else velocity
        settling?.cancel()
        settling = scope.launch {
            try {
                val distance = abs(positionState.floatValue - target)
                val spec = when {
                    !motion.spatialMotionEnabled -> motion.direct<Float>()
                    (viewing || preserveVelocity) && (followInput || retarget) -> motion.spatialSpring(
                        dampingRatio = .88f, stiffness = 185f, visibilityThreshold = .001f)
                    followInput || distance <= .19f -> motion.spatialSpring(
                        dampingRatio = .846f, stiffness = 215f, visibilityThreshold = .001f)
                    else -> tween<Float>(motion.durationMillis(625 + (165f * (distance - 1f)).toInt().coerceIn(0, 375)),
                        easing = { t -> t * t * t * (10f + t * (6f * t - 15f)) })
                }
                animate(positionState.floatValue, target, initialVelocity = initialSpeed, animationSpec = spec) { value, speed ->
                    positionState.floatValue = clampDailyCoverShelfPosition(value, latestCount)
                    landingSpeed = speed
                }
            } finally {
                if (settling == currentCoroutineContext().job) settling = null
            }
        }
    }
    fun inspect(index: Int, velocity: Float = 0f) {
        val target = index.coerceIn(songs.indices)
        onInspect(songs[target].stableKey)
        focus(target, velocity, preserveVelocity = true)
    }
    // A changed account/list cancels its old landing. Returning from the list finishes the
    // saved fractional pose instead of leaving a half-turned cover permanently at rest.
    LaunchedEffect(songKeys, motion) {
        settling?.cancelAndJoin()
        val target = restoredDailyShelfPosition(songs, positionState.floatValue, latestInspected).roundToInt()
        if (!dragging && abs(positionState.floatValue - target) > .001f) focus(target)
    }
    LaunchedEffect(dragging, selected, viewing) {
        if (viewing && dragging && latestInspected != song.stableKey) onInspect(song.stableKey)
    }
    val lift = rackCompact.coerceIn(0f, 1f)
    val extractions = if (lift > 0f) mapOf(song.stableKey to lift) else emptyMap()
    var paperPresented by remember(rendererOwnerKey) { mutableStateOf(false) }
    val onboardingAnchors = LocalOnboardingAnchors.current
    DisposableEffect(onboardingAnchors, onboardingActive, paperPresented) {
        if (onboardingActive && paperPresented) {
            onboardingAnchors.dailyShelfMode.value = DailyShelfOnboardingMode.PAPER
        }
        onDispose {
            if (onboardingAnchors.dailyShelfMode.value == DailyShelfOnboardingMode.PAPER) {
                onboardingAnchors.dailyShelfMode.value = DailyShelfOnboardingMode.NONE
            }
        }
    }
    val chromeEntrance = remember(rendererOwnerKey) { Animatable(if (!motion.animationsEnabled) 1f else 0f) }
    LaunchedEffect(rendererOwnerKey, paperPresented, motion.animationsEnabled, motion.spatialMotionEnabled) {
        if (!motion.animationsEnabled || !motion.spatialMotionEnabled) {
            chromeEntrance.snapTo(1f)
        } else if (paperPresented && chromeEntrance.value < 0.999f) {
            // Follow the first real frame, even when creating the GL surface took longer.
            delay(motion.durationMillis(75).toLong())
            chromeEntrance.animateTo(
                1f,
                motion.spatialSpring(dampingRatio = 0.88f, stiffness = 270f, visibilityThreshold = 0.001f),
            )
        }
    }
    val opening by animateFloatAsState(
        if (openedSongKey == song.stableKey && viewing) 1f else 0f,
        motion.spatialSpring(stiffness = 160f, visibilityThreshold = .001f), label = "dailyPhotoPlay",
    )
    val openings = mapOf(song.stableKey to opening)
    val hintBottomClearance = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
        miniPlayerChromeGeometry(true, 0f).heightDp.dp + miniPlayerBottomPaddingTargetDp().dp + 6.dp
    BoxWithConstraints(modifier.fillMaxSize()) {
        // Keep the GL viewport fixed during the lift. Only the caption and ruler move.
        val available = (maxHeight - hintBottomClearance - DailyShelfListHintHeight).coerceAtLeast(0.dp)
        val captionBand = minOf(130.dp, (available * .29f).coerceAtLeast(76.dp))
        val stageHeight = (available - captionBand).coerceAtLeast(0.dp)
        val sheetWidth = minOf(maxWidth * (300f / 390f), stageHeight * (300f / 474f), 326.dp * (300f / 293f))
        val spread = dailyCdRackSmoothStep((rackCompact + .015f) / .96f)
        val actualWidth = sheetWidth * (.806f + .194f * spread)
        val rulerWidth = (actualWidth + 24.dp).coerceIn(minOf(maxWidth, 160.dp), maxWidth)
        val tuck = (sheetWidth - actualWidth) * .42f
        val captionHeight = (captionBand - 56.dp).coerceAtLeast(0.dp)
        Column(Modifier.fillMaxSize().padding(bottom = hintBottomClearance + DailyShelfListHintHeight)
            .testTag("daily_cd_switch_state").semantics {
            stateDescription = switchPhase.description
        }) {
            Column(Modifier.weight(1f).fillMaxWidth().testTag("daily_cd_case_state").semantics {
                stateDescription = when {
                    song.stableKey == playbackRequestKey -> "正在连接"
                    song.stableKey == playingSongKey -> "歌片播放中"
                    viewing -> "已抽出歌片"
                    else -> "歌片在架"
                }
                progressBarRangeInfo = ProgressBarRangeInfo(opening, 0f..1f)
            }) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                        clip = true
                    }
                    .drawWithCache {
                        val fadeBrush = Brush.verticalGradient(colorStops = arrayOf(
                            0f to Color.Transparent, .025f to Color.White,
                            .965f to Color.White, 1f to Color.Transparent,
                        ))
                        onDrawWithContent {
                            drawContent()
                            drawRect(fadeBrush, blendMode = BlendMode.DstIn)
                        }
                    }.onboardingAnchor("daily_cd_shelf").testTag("daily_cover_shelf")) {
                    val density = LocalDensity.current
                    val cardSize = minOf(maxWidth * .76f, maxHeight * .72f, 326.dp)
                    val spacing = androidx.compose.ui.unit.lerp(maxWidth * (164f / 390f),
                        maxWidth * (177f / 390f), lift)
                    val spacingPx = with(density) { spacing.toPx() }.coerceAtLeast(1f)
                    val drag = rememberDraggableState { delta ->
                        dragging = true
                        val target = clampDailyCoverShelfPosition(positionState.floatValue - delta / spacingPx, latestCount)
                        positionState.floatValue = target
                        galleryTicker.onPositionChanged(target)
                    }
                    Box(Modifier.fillMaxSize().draggable(
                        state = drag, orientation = Orientation.Horizontal,
                        // Keep startDragImmediately = false so tapping a settling card isn't
                        // immediately stolen as a zero-distance drag; real horizontal drags still
                        // cancel settling as soon as touch slop is crossed.
                        startDragImmediately = false,
                        onDragStarted = {
                            galleryTicker.onDragStarted(positionState.floatValue)
                            dragging = true
                            settling?.cancel()
                        },
                        onDragStopped = { velocity ->
                            dragging = false
                            if (latestInspected != null) {
                                val speed = dailyPhotoReleaseVelocity(velocity, spacingPx)
                                focus(dailyPhotoReleaseTarget(positionState.floatValue, speed), speed, followInput = true)
                            } else {
                                val speed = (-velocity / 1000f).coerceIn(-1.6f, 1.6f)
                                val target = (positionState.floatValue + speed * .235f).roundToInt()
                                focus(target, speed * 4.2f, followInput = true)
                            }
                        },
                    ).semantics {
                        contentDescription = "每日推荐歌片"
                        stateDescription = listOfNotNull(
                            "${selected + 1} / ${songs.size}，${song.title}，${song.displayArtist}",
                                "已收藏".takeIf { favoriteFor(song) == true },
                            (badgeSongs.getOrNull(selected)?.takeIf { it.stableKey == song.stableKey } ?: song)
                                .dailyUnavailableReason(),
                        ).joinToString("，")
                        progressBarRangeInfo = ProgressBarRangeInfo(position, 0f..songs.lastIndex.toFloat(),
                            (songs.size - 2).coerceAtLeast(0))
                        setProgress { value ->
                            focus(value.roundToInt())
                            true
                        }
                        customActions = buildList {
                            val action = if (favoriteFor(song) == true) "取消收藏这张歌片" else "收藏这张歌片"
                            add(CustomAccessibilityAction(action) { onHeart(song) })
                            add(CustomAccessibilityAction("上一首推荐") {
                                focus(selected - 1)
                                true
                            })
                            add(CustomAccessibilityAction("下一首推荐") {
                                focus(selected + 1)
                                true
                            })
                            if (viewing) {
                                add(CustomAccessibilityAction("放回歌片") { onInspect(null); true })
                            } else {
                                add(CustomAccessibilityAction("取出歌片") { inspect(selected); true })
                            }
                        }
                    }, contentAlignment = Alignment.Center) {
                        DailyCdShelfScene(songs, badgeSongs, rendererOwnerKey, position, openings, extractions, rackCompact,
                            cardSize, spacingPx, touchIntensity, touchColor,
                            artworkFocusIndex = selected, onSelect = { index ->
                                if (inspectedSongKey == songs[index].stableKey ||
                                    (extractions[songs[index].stableKey] ?: 0f) > .001f) onInspect(null)
                                else inspect(index)
                            },
                            playingSongKey = playingSongKey,
                            playbackRequestKey = playbackRequestKey,
                            settled = !inputMoving && abs(position - selected) < .001f &&
                                abs(rackCompact - if (viewing) 1f else 0f) < .001f,
                            playEnabled = !busy && !playBusy && !dragging && canStartPlayback(),
                            onPlay = playSelected,
                            favoriteFor = favoriteFor, onHeart = onHeart, inputMoving = inputMoving,
                            dragging = dragging,
                            onFirstPaper = { paperPresented = true },
                            interruptEntrance = dragging || settling?.isActive == true || inspectedSongKey != null)
                    }
                }
            }
            // The comment has its own fade and can be ready before the first GL frame.
            val metaEntrance = if (song.stableKey == playingSongKey)
                dailyShelfChromeStageProgress(chromeEntrance.value, 0) else 1f
            val rulerEntrance = dailyShelfChromeStageProgress(chromeEntrance.value, 1)
            key(rendererOwnerKey, song.stableKey) {
                Box(
                    Modifier.fillMaxWidth().height(captionHeight).graphicsLayer {
                        val leave = dailyCdRackSmoothStep(abs(position - selected) * 2f)
                        alpha = metaEntrance * (1f - leave)
                        translationX = (selected - position) * 36.dp.toPx()
                        translationY = 12.dp.toPx() * (1f - metaEntrance) - tuck.toPx()
                    },
                ) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .padding(horizontal = 20.dp)
                            .onboardingAnchor("daily_paper_caption", enabled = onboardingActive && paperPresented),
                    )
                    lyrics(song, !inputMoving && abs(position - selected) < .001f, entering, Modifier.fillMaxSize())
                }
            }
            Box(Modifier.align(Alignment.CenterHorizontally).width(rulerWidth)) {
                DailyShelfRuler(
                    position = position,
                    count = songs.size,
                    title = song.title,
                    modifier = Modifier.graphicsLayer {
                        alpha = rulerEntrance
                        translationY = 16.dp.toPx() * (1f - rulerEntrance) - tuck.toPx()
                    },
                    onBegin = {
                        settling?.cancel()
                        dragging = true
                    },
                    onDrag = {
                        val target = clampDailyCoverShelfPosition(it, latestCount)
                        positionState.floatValue = target
                    },
                    onFinish = { tappedIndex, velocity ->
                        dragging = false
                        val landingVelocity = dailyRulerReleaseVelocity(positionState.floatValue, velocity,
                            latestCount, motion.springStiffness(215f))
                        val target = tappedIndex ?: positionState.floatValue.roundToInt()
                        focus(target, landingVelocity, followInput = tappedIndex == null)
                    },
                    onSelect = { focus(it) },
                )
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = hintBottomClearance)
                .width(rulerWidth)
                .height(DailyShelfListHintHeight + 52.dp + tuck)
                .onboardingAnchor("daily_paper_bottom_nav", enabled = onboardingActive && paperPresented),
        )
        DailyShelfListHint(onShowList, swipeProgress,
            Modifier.align(Alignment.BottomCenter).padding(bottom = hintBottomClearance)
                .onboardingAnchor("daily_cd_list"))
    }
}

