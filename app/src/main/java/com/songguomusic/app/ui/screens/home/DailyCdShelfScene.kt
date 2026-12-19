package com.songguomusic.app.ui.screens.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.motion.LocalSongMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal fun dailyCdRackItemOpening(opening: Float, extraction: Float): Float =
    opening.coerceIn(0f, 1f) * dailyCdRackSmoothStep((extraction - .9f) / .1f)

/** One local GL scene displays the shelf. Compose retains all browsing and playback intent. */
@Composable
internal fun DailyCdShelfScene(
    songs: List<Song>,
    rendererOwnerKey: String,
    position: Float,
    openings: Map<String, Float>,
    extractions: Map<String, Float>,
    rackCompact: Float,
    cardSize: Dp,
    spacingPx: Float,
    touchIntensity: Float,
    touchColor: Color,
    touchColorReady: Boolean,
    touchSourceKey: String,
    artworkFocusIndex: Int,
    onSelect: (Int) -> Unit,
    interruptEntrance: Boolean = false,
) {
    val context = LocalContext.current
    val motion = LocalSongMotion.current
    val retainedHost = LocalRetainedDailyCdScene.current
    var attempt by remember(rendererOwnerKey) { mutableIntStateOf(0) }
    val lease = remember(context, rendererOwnerKey, attempt) {
        DailyCdSceneRetainer.acquire(context, rendererOwnerKey)
    }
    val density = LocalDensity.current
    val cardPx = with(density) { cardSize.toPx() }
    val entranceLiftPx = with(density) { 8.dp.toPx() }
    val entranceTrailStepPx = with(density) { 18.dp.toPx() }
    val contactIntensity = if (touchIntensity.isFinite()) touchIntensity.coerceIn(0f, 1f) else 0f
    val contactRadius = with(density) { 72.dp.toPx() }
    val contactLayerPaint = remember { Paint() }
    val contactColorValid = listOf(touchColor.red, touchColor.green, touchColor.blue).all { it.isFinite() }
    val contactColor = if (contactColorValid) Color(
        touchColor.red.coerceIn(0f, 1f), touchColor.green.coerceIn(0f, 1f),
        touchColor.blue.coerceIn(0f, 1f),
    ) else Color.White
    val contactBrightness = maxOf(contactColor.red, contactColor.green, contactColor.blue)
    val contactTint = if (contactBrightness > .001f) Color(
        .45f + .55f * contactColor.red / contactBrightness,
        .45f + .55f * contactColor.green / contactBrightness,
        .45f + .55f * contactColor.blue / contactBrightness,
    ) else Color.White
    val contactActive = contactIntensity > 0f
    val selected = clampDailyCoverShelfPosition(position, songs.size).roundToInt()
    val catalog = lease.catalog
    var viewport by remember(lease) { mutableStateOf(IntSize(lease.view.width, lease.view.height)) }
    val rackWidth = viewport.width.toFloat().coerceAtLeast(0f)
    val compact = rackCompact.coerceIn(0f, 1f)
    val rowWidth = lerp(cardPx, minOf(cardPx, viewport.height * .30f * (142f / 125f)), compact)
    val fullTurn = extractions.values.maxOfOrNull { dailyCdRackTurn(it) } ?: 0f
    val previewGap = (rowWidth * .60f - spacingPx).coerceAtLeast(0f) * (1f - fullTurn)
    val edgeInset = remember(rowWidth, rackWidth, viewport.height) {
        dailyCdRackEdgeInset(rowWidth, rackWidth, viewport.height.toFloat())
    }
    val rackCenter = dailyCdRackCenter(position, songs.size,
        (rackWidth - previewGap).coerceAtLeast(spacingPx), spacingPx, edgeInset)
    val selectedLightX = viewport.width * .5f + (position - rackCenter) * spacingPx
    val radius = ceil(rackWidth / spacingPx * .5f).toInt().coerceIn(1, 14) + 1
    val indices = dailyCoverShelfVisibleIndices(rackCenter, songs.size, radius)
    val caseHeight = rowWidth * (125f / 142f)
    val rackY = lerp(viewport.height * .5f, viewport.height * .04f + caseHeight * .5f, compact)
    val contactPoint = Offset(selectedLightX, rackY)
    val rackBottom = rackY + caseHeight * .5f
    val beamHeight = with(density) { 6.dp.toPx() }
    val rackGap = with(density) { 12.dp.toPx() }
    val displayTop = rackBottom + beamHeight + rackGap
    val displayBottom = viewport.height * .98f
    val displayBounds = JSONObject().apply {
        put("left", viewport.width * .08f)
        put("right", viewport.width * .92f)
        put("top", displayTop)
        put("bottom", displayBottom)
    }
    var sceneView by remember(lease) { mutableStateOf<DailyCdSceneView?>(null) }
    var presented by remember(lease) { mutableStateOf(false) }
    var failure by remember(lease) { mutableStateOf<String?>(null) }
    val skipSpatialEntrance = !motion.animationsEnabled || !motion.spatialMotionEnabled ||
        compact > 0.01f || extractions.values.any { it > 0.01f }
    val entranceAlpha = remember(lease) { Animatable(if (!motion.animationsEnabled) 1f else 0f) }
    val entranceProgress = remember(lease) { Animatable(if (skipSpatialEntrance) 1f else 0f) }
    LaunchedEffect(lease, presented, failure, motion.animationsEnabled, motion.spatialMotionEnabled) {
        val ready = presented || failure != null
        if (!ready) return@LaunchedEffect
        if (!motion.animationsEnabled) {
            entranceAlpha.snapTo(1f)
            entranceProgress.snapTo(1f)
            return@LaunchedEffect
        }
        launch {
            if (entranceAlpha.value < 0.999f) {
                entranceAlpha.animateTo(1f, motion.optical(durationMillis = 180))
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
                entranceProgress.animateTo(
                    1f,
                    motion.spatialSpring(
                        dampingRatio = 0.86f,
                        stiffness = 190f,
                        visibilityThreshold = 0.001f,
                    ),
                )
            }
        }
    }
    LaunchedEffect(lease, interruptEntrance) {
        if (interruptEntrance && (presented || failure != null)) {
            launch { if (entranceAlpha.value < 0.999f) entranceAlpha.animateTo(1f, motion.response(80)) }
            launch { if (entranceProgress.value < 0.999f) entranceProgress.animateTo(1f, motion.response(110)) }
        }
    }
    val leadIndex = indices.first.coerceAtLeast(0)
    val heroSlotX = dailyCdRackSlotOffset(selected, position, rackCenter, spacingPx, previewGap)
    val heroSlideDistance = dailyCdRackRightSlideDistance(rackWidth, viewport.width * .5f + heroSlotX)
    val heroOrder = (selected - leadIndex).coerceAtLeast(0)
    val heroEase = dailyCdRackEntranceProgress(entranceProgress.value, heroOrder)
    val heroSlideOffset = (heroSlideDistance + minOf(heroOrder, 10) * entranceTrailStepPx) * (1f - heroEase)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Start the WebGL scene as soon as the destination enters STARTED (during card expansion)
    // instead of waiting ~300ms for NavHost's enter transition to reach RESUMED, while still
    // pausing cleanly whenever the destination or Activity moves to CREATED (covered/background).
    var active by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    val currentSelect by rememberUpdatedState<(String) -> Unit> { key ->
        val index = songs.indexOfFirst { it.stableKey == key }
        if (index >= 0) onSelect(index)
    }
    val currentView by rememberUpdatedState(sceneView)
    val currentPresented by rememberUpdatedState(presented)
    val currentLease by rememberUpdatedState(lease)
    val scene = JSONObject().apply {
        put("catalog", catalog)
        put("width", viewport.width)
        put("height", viewport.height)
        put("position", position)
        put("selectedIndex", selected)
        put("selectedKey", songs[selected].stableKey)
        put("textureWidthPx", cardPx)
        put("showcase", compact)
        put("rackMode", when {
            compact <= .001f -> "tall"
            compact >= .999f -> "compact"
            else -> "transition"
        })
        put("selectionLight", JSONObject().apply {
            put("xPx", selectedLightX + heroSlideOffset)
            put("topPx", rackY - caseHeight * .5f - with(density) { 2.dp.toPx() })
            put("bottomPx", rackBottom + beamHeight + with(density) { 8.dp.toPx() })
            put("widthPx", spacingPx * 3f)
            put("intensity", lerp(0.28f, 1f, heroEase.coerceIn(0f, 1f)))
        })
        put("touchLight", if (contactActive) JSONObject().apply {
            put("xPx", contactPoint.x)
            put("yPx", contactPoint.y)
            put("radiusPx", contactRadius)
            put("intensity", contactIntensity)
            put("colorRGB", JSONArray().put(contactColor.red).put(contactColor.green).put(contactColor.blue))
            put("sourceColorReady", touchColorReady && contactColorValid)
            put("sourceKey", touchSourceKey)
        } else JSONObject.NULL)
        put("rackGapPx", rackGap)
        put("displayBounds", displayBounds)
        put("rackLayout", JSONObject().apply {
            put("leftPx", maxOf(0f, viewport.width * .5f - rackCenter * spacingPx - spacingPx * .6f))
            put("rightPx", minOf(rackWidth, viewport.width * .5f + (songs.lastIndex - rackCenter) * spacingPx + spacingPx * .6f))
            put("bottomPx", rackBottom)
            put("caseWidthPx", rowWidth)
            put("heightPx", beamHeight)
            put("sideHeightPx", with(density) { 19.dp.toPx() })
        })
        put("items", JSONArray().apply {
            for (index in indices) {
                val itemExtraction = (extractions[songs[index].stableKey] ?: 0f).coerceIn(0f, 1f)
                val peek = dailyCdRackSelectionPeek(index, position)
                val fullPull = dailyCdRackPull(itemExtraction)
                val pull = dailyCdRackPreviewPull(itemExtraction, peek)
                val turn = dailyCdRackPreviewTurn(itemExtraction, peek)
                val slotX = dailyCdRackSlotOffset(index, position, rackCenter, spacingPx, previewGap)
                val itemOpening = dailyCdRackItemOpening(openings[songs[index].stableKey] ?: 0f, itemExtraction)
                val itemOrder = (index - leadIndex).coerceAtLeast(0)
                val itemEase = dailyCdRackEntranceProgress(entranceProgress.value, itemOrder)
                val itemSettle = (1f - itemEase) * (1f - fullPull)
                val xOffset = (heroSlideDistance + minOf(itemOrder, 10) * entranceTrailStepPx) * itemSettle
                val yOffset = entranceLiftPx * itemSettle
                val yawOffset = (if (index == selected) 14f else 6f) * itemSettle
                val pitchOffset = -2f * itemSettle
                val closedYaw = (90f * (1f - turn) + yawOffset).coerceIn(0f, 89.5f)
                put(JSONObject().apply {
                    put("index", index)
                    put("key", songs[index].stableKey)
                    put("rackSlotXPx", viewport.width * .5f + slotX + xOffset)
                    put("x", viewport.width * .5f + (slotX + xOffset) * (1f - fullPull))
                    put("y", lerp(rackY + yOffset, (displayTop + displayBottom) * .5f, pull))
                    put("width", lerp(rowWidth, cardPx, pull))
                    put("fitBounds", displayBounds)
                    put("fitWeight", fullPull)
                    put("viewerRelativeYaw", true)
                    put("closedYaw", closedYaw)
                    put("closedPitch", pitchOffset)
                    put("closedRoll", 0f)
                    put("yaw", closedYaw)
                    put("pitch", -12f * itemOpening + pitchOffset)
                    put("roll", 0f)
                    put("extraction", itemExtraction)
                    put("pull", pull)
                    put("opening", itemOpening)
                    put("alpha", 1f)
                    put("z", 1f)
                })
            }
        })
    }
    val covers = songs.mapIndexed { index, song ->
        val priority = when {
            index == artworkFocusIndex -> 0
            (extractions[song.stableKey] ?: 0f) > .001f -> 1
            abs(index - artworkFocusIndex) <= 3 -> 2 + abs(index - artworkFocusIndex)
            else -> 100 + abs(index - artworkFocusIndex)
        }
        DailyCdArtworkInput(song.stableKey, song.albumArtUri, song.albumId, title = song.title,
            coverPriority = priority)
    }.sortedBy { it.coverPriority }
    DisposableEffect(lease) {
        onDispose { lease.release() }
    }
    DisposableEffect(lifecycle, sceneView, lease) {
        val view = sceneView
        val observer = LifecycleEventObserver { _, _ ->
            active = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (lease.isCurrent) view?.setActive(active)
        }
        lifecycle.addObserver(observer)
        if (lease.isCurrent) view?.setActive(active)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lease.isCurrent) view?.setActive(false)
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }
        .testTag("daily_cd_renderer_status").semantics {
            stateDescription = when {
                failure != null -> "唱片兼容显示"
                presented -> "三维唱片已显示"
                else -> "正在准备三维唱片"
            }
        }) {
        if (failure == null) {
            key(lease) {
                val projectionModifier = Modifier.fillMaxSize()
                    .graphicsLayer {
                        val a = entranceAlpha.value.coerceIn(0f, 1f)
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
                        onView = { sceneView = it },
                        onPresented = { if (lease.isCurrent) presented = true },
                        onError = { stage -> if (lease.isCurrent) failure = stage },
                    )
                } else {
                AndroidView(
                    factory = { lease.view.also { sceneView = it } },
                    modifier = projectionModifier,
                    onRelease = { view ->
                        if (sceneView === view) sceneView = null
                        lease.release()
                    },
                    update = { view ->
                        if (!lease.isCurrent) return@AndroidView
                        view.onPresented = { if (lease.isCurrent) presented = true }
                        view.onError = { stage -> if (lease.isCurrent) failure = stage }
                        view.submitScene(scene, covers)
                        view.setActive(active)
                    },
                )
                }
            }
            // The native gesture surface covers AndroidView, keeping drag ownership stable.
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { point ->
                    val owner = currentLease
                    if (currentPresented && owner.isCurrent) currentView?.pick(point.x, point.y) { key ->
                        if (owner.isCurrent) key?.let(currentSelect)
                    }
                }
            })
            val showPlaceholderGlow = !presented || entranceAlpha.value < 0.999f
            if (showPlaceholderGlow) {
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
                val glowFade = (1f - entranceAlpha.value).coerceIn(0f, 1f)
                val reflection = MaterialTheme.colorScheme.onSurface.copy(alpha = glowBreath * glowFade)
                // Use the rack's own light position while the WebGL rack fades in over the stand-in.
                Canvas(Modifier.matchParentSize().clearAndSetSemantics { }) {
                    val radius = minOf(spacingPx * 3f, size.width * .18f)
                    if (viewport.width > 0 && viewport.height > 0 && radius > 0f) {
                        val center = Offset(selectedLightX, rackBottom + beamHeight / 2f)
                        scale(1f, (beamHeight * 1.5f / radius).coerceAtMost(1f), pivot = center) {
                            drawCircle(Brush.radialGradient(listOf(reflection, Color.Transparent), center, radius),
                                radius = radius, center = center)
                        }
                    }
                }
            }
        } else {
            // Keep the existing minSdk-compatible drawing available if GL cannot be restored.
            DailyShelfContactShadow(cardPx * 1.08f, cardPx * (125f / 142f), Modifier.fillMaxSize())
            for (index in indices) {
                val itemExtraction = (extractions[songs[index].stableKey] ?: 0f).coerceIn(0f, 1f)
                val peek = dailyCdRackSelectionPeek(index, position)
                val fullPull = dailyCdRackPull(itemExtraction)
                val pull = dailyCdRackPreviewPull(itemExtraction, peek)
                val turn = dailyCdRackPreviewTurn(itemExtraction, peek)
                val itemOpening = (openings[songs[index].stableKey] ?: 0f).coerceIn(0f, 1f) *
                    dailyCdRackTurn(itemExtraction)
                val itemOrder = (index - leadIndex).coerceAtLeast(0)
                val itemEase = dailyCdRackEntranceProgress(entranceProgress.value, itemOrder)
                val itemSettle = (1f - itemEase) * (1f - fullPull)
                val xOffset = (heroSlideDistance + minOf(itemOrder, 10) * entranceTrailStepPx) * itemSettle
                val yaw = (90f * (1f - turn) + (if (index == selected) 14f else 6f) * itemSettle).coerceIn(0f, 89.5f)
                val pitch = -12f * itemOpening - 2f * itemSettle
                val localBounds = remember(cardPx, yaw, pitch, itemOpening) {
                    val projection = DailyCdProjection(cardPx, cardPx * (125f / 142f),
                        yaw, pitch, 0f, itemOpening)
                    // Bound the same rigid base and hinged lid used by the Native drawing.
                    val corners = buildList {
                        for (x in listOf(0f, 142f)) for (y in listOf(0f, 125f)) {
                            for (z in listOf(-5.2f, 0f)) add(projection.project(CdPoint(x, y, z)))
                            for (z in listOf(-1.3f, 5.2f)) add(projection.project(CdPoint(x, y, z), lid = true))
                        }
                    }
                    Rect(corners.minOf { it.x }, corners.minOf { it.y },
                        corners.maxOf { it.x }, corners.maxOf { it.y })
                }
                val scale = lerp(rowWidth, cardPx, pull) / cardPx.coerceAtLeast(1f)
                val slotX = dailyCdRackSlotOffset(index, position, rackCenter, spacingPx, previewGap)
                val centerX = viewport.width * .5f + slotX * (1f - fullPull)
                val centerY = lerp(rackY, (displayTop + displayBottom) * .5f, pull)
                val halfWidth = cardPx * .5f
                val halfHeight = cardPx * (125f / 142f) * .5f
                val fitScale = minOf(1f,
                    (viewport.width * .84f).coerceAtLeast(1f) / (localBounds.width * scale).coerceAtLeast(1f),
                    (displayBottom - displayTop).coerceAtLeast(1f) / (localBounds.height * scale).coerceAtLeast(1f))
                val left = centerX + (localBounds.left - halfWidth) * scale * fitScale
                val right = centerX + (localBounds.right - halfWidth) * scale * fitScale
                val top = centerY + (localBounds.top - halfHeight) * scale * fitScale
                val bottom = centerY + (localBounds.bottom - halfHeight) * scale * fitScale
                val minimumShiftX = viewport.width * .08f - left
                val maximumShiftX = maxOf(minimumShiftX, viewport.width * .92f - right)
                val minimumShiftY = displayTop - top
                val maximumShiftY = maxOf(minimumShiftY, displayBottom - bottom)
                val shiftX = 0f.coerceIn(minimumShiftX, maximumShiftX)
                val shiftY = 0f.coerceIn(minimumShiftY, maximumShiftY)
                val drawingScale = scale * lerp(1f, fitScale, fullPull)
                val contactInAlbum = contactPoint.takeIf { drawingScale.isFinite() && drawingScale > 0f }?.let {
                    Offset(
                        (it.x - centerX - shiftX * fullPull) / drawingScale + halfWidth,
                        (it.y - centerY - shiftY * fullPull) / drawingScale + halfHeight,
                    )
                }
                val drawContact = contactActive && contactInAlbum != null
                DailyCdAlbum(
                    song = songs[index], caseWidth = cardSize, opening = itemOpening,
                    yaw = yaw, pitch = pitch, roll = 0f,
                    onSelect = { onSelect(index) },
                    modifier = Modifier.align(Alignment.Center)
                        .size(cardSize, cardSize * (125f / 142f)).zIndex(pull)
                        .graphicsLayer {
                            translationX = centerX - viewport.width * .5f + shiftX * fullPull + xOffset
                            translationY = centerY - viewport.height * .5f + shiftY * fullPull + entranceLiftPx * itemSettle
                            scaleX = drawingScale
                            scaleY = drawingScale
                            alpha = entranceAlpha.value.coerceIn(0f, 1f)
                        }.drawWithContent {
                            if (drawContact && contactInAlbum != null) {
                                val localRadius = contactRadius / drawingScale
                                // Bound the offscreen pass by the projected case, including its open lid.
                                drawContext.canvas.saveLayer(localBounds, contactLayerPaint)
                                drawContent()
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        0f to contactTint.copy(alpha = .38f * contactIntensity),
                                        .35f to contactTint.copy(alpha = .30f * contactIntensity),
                                        .7f to contactTint.copy(alpha = .13f * contactIntensity),
                                        1f to contactTint.copy(alpha = 0f),
                                        center = contactInAlbum,
                                        radius = localRadius,
                                    ),
                                    radius = localRadius,
                                    center = contactInAlbum,
                                    blendMode = BlendMode.SrcAtop,
                                )
                                drawContext.canvas.restore()
                            } else drawContent()
                        }.clearAndSetSemantics { },
                )
            }
            Text("三维唱片暂不可用，轻点重试", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .8f),
                modifier = Modifier.align(Alignment.BottomCenter).clickable {
                    presented = false
                    failure = null
                    attempt++
                }.padding(12.dp))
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
