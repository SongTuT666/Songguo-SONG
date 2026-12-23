package com.songguomusic.app.lyrics

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricSubtitleMode
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.ClearGlassInk
import com.songguomusic.app.ui.components.ClearGlassSecondaryInk
import com.songguomusic.app.ui.components.CommentGlassBackground
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalPlaybackGlassOptics
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.SourceModalSheet
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.glassForegroundReveal
import com.songguomusic.app.ui.components.playbackGlassForegroundColor
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.components.rememberGlassPanelMotion
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationLens
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationMotion
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.glass.GlassTabItem
import com.songguomusic.app.ui.glass.UiLayerSpec
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.motion.rootPagerAwareClickable
import com.songguomusic.app.ui.theme.SongText as Text
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

private val posterExportAppScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

private data class PosterCacheKey(
    val style: LyricPosterStyle,
    val includeSubtitle: Boolean,
)

private data class PosterStageSnapshot(
    val key: PosterCacheKey,
    val bitmap: Bitmap,
)

/**
 * Floating real-optical Liquid Glass Lyrics Share Studio sheet sharing the exact
 * [ProvideSongChromePlaybackMaterial], [MenuChildSheetGlass], [SongChromeNavigationLens],
 * and [songChromePlaybackMaterial] optical controls as [EmilySettingsSheet] and [SleepTimerSheet].
 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
internal fun LyricsShareSheet(
    song: Song?,
    lines: List<LyricLine>,
    initialIncludeSubtitle: Boolean,
    subtitleMode: LyricSubtitleMode,
    hasTranslation: Boolean,
    hasRomanization: Boolean,
    paletteColors: List<Color>,
    glassColor: Color,
    onCompleted: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val policy = LocalSongMotion.current
    val reduced = !policy.spatialMotionEnabled
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnCompleted by rememberUpdatedState(onCompleted)
    val panelMotion = rememberGlassPanelMotion(
        returnKey = "lyrics-share:${song?.stableKey.orEmpty()}",
        kind = SourceSurfaceKind.PANEL,
    )

    var selectedStyle by remember { mutableStateOf(LyricPosterStyle.PHOTO_PAPER) }
    var transitionDir by remember { mutableIntStateOf(1) }
    var lastTransitionWasStyleSwitch by remember { mutableStateOf(true) }
    fun selectPosterStyle(next: LyricPosterStyle) {
        if (next == selectedStyle) return
        transitionDir = if (next.ordinal > selectedStyle.ordinal) 1 else -1
        lastTransitionWasStyleSwitch = true
        selectedStyle = next
    }
    val styleItems = remember { LyricPosterStyle.entries.map { GlassTabItem(it.label, SoftLiquidGlyph.HOME) } }
    val hasAnySub = hasTranslation || hasRomanization ||
        lines.any { !it.translation.isNullOrBlank() || !it.romanization.isNullOrBlank() }
    var includeSubtitle by remember { mutableStateOf(initialIncludeSubtitle && hasAnySub) }

    var sharedAssets by remember(song?.stableKey) { mutableStateOf<PosterRenderAssets?>(null) }
    val posterCache = remember(
        song?.stableKey, lines, subtitleMode, hasTranslation, hasRomanization, paletteColors,
    ) {
        mutableStateMapOf<PosterCacheKey, Bitmap>()
    }
    var lastShownSnapshot by remember { mutableStateOf<PosterStageSnapshot?>(null) }
    var busyAction by remember { mutableStateOf(false) }

    val activeKey = PosterCacheKey(
        style = selectedStyle,
        includeSubtitle = includeSubtitle,
    )
    val activeBitmap = posterCache[activeKey]?.takeUnless(Bitmap::isRecycled)
    val currentSnapshot = if (activeBitmap != null) {
        PosterStageSnapshot(activeKey, activeBitmap)
    } else {
        lastShownSnapshot
    }
    if (activeBitmap != null && lastShownSnapshot?.key != activeKey) {
        SideEffect {
            lastShownSnapshot = PosterStageSnapshot(activeKey, activeBitmap)
        }
    }
    val initialLoading = currentSnapshot == null

    fun buildOptions(style: LyricPosterStyle): LyricPosterRenderOptions = LyricPosterRenderOptions(
        song = song,
        lines = lines,
        style = style,
        includeSubtitle = includeSubtitle,
        subtitleMode = subtitleMode,
        hasTranslation = hasTranslation,
        hasRomanization = hasRomanization,
        paletteColors = paletteColors,
    )

    // Render active style immediately on first open / option toggle, then silently pre-warm the
    // remaining styles so switching across all 3 posters triggers at 0ms latency with zero spinner flash.
    LaunchedEffect(
        song?.stableKey, lines, includeSubtitle,
        subtitleMode, hasTranslation, hasRomanization, paletteColors,
    ) {
        val assets = sharedAssets ?: preparePosterRenderAssets(context, song).also { sharedAssets = it }
        val priorityOrder = listOf(selectedStyle) + LyricPosterStyle.entries.filter { it != selectedStyle }
        for (style in priorityOrder) {
            val key = PosterCacheKey(style, includeSubtitle)
            if (posterCache[key]?.takeUnless(Bitmap::isRecycled) != null) continue
            val rendered = renderLyricPosterBitmap(context, buildOptions(style), assets)
            if (rendered != null) {
                posterCache[key] = rendered
            }
            yield()
        }
    }

    // Also guarantee on-demand render if user switches rapidly before background pre-warm finishes.
    LaunchedEffect(activeKey) {
        if (posterCache[activeKey]?.takeUnless(Bitmap::isRecycled) != null) return@LaunchedEffect
        val assets = sharedAssets ?: preparePosterRenderAssets(context, song).also { sharedAssets = it }
        val rendered = renderLyricPosterBitmap(context, buildOptions(activeKey.style), assets)
        if (rendered != null) {
            posterCache[activeKey] = rendered
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            lastShownSnapshot = null
            posterCache.clear()
            sharedAssets = null
        }
    }

    val dismissWithAnimation = {
        panelMotion.dismiss { currentOnDismiss() }
    }

    val completeWithAnimation = {
        panelMotion.dismiss { currentOnCompleted() }
    }

    SourceModalSheet(
        panelMotion = panelMotion,
        onDismissRequest = dismissWithAnimation,
        scrimColor = Color.Black.copy(alpha = 0.16f),
        title = "分享歌词卡片",
    ) {
        val backdrop = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current
        ProvideSongChromePlaybackMaterial(
            source = backdrop,
            dark = LocalSongChromeDark.current,
            reducedMotion = reduced,
        ) {
            val ink = playbackGlassForegroundColor(ClearGlassInk)
            val secondary = playbackGlassForegroundColor(ClearGlassSecondaryInk)
            val dark = LocalSongChromeDark.current
            Box(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                CompositionLocalProvider(LocalPlaybackGlassOptics provides true) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(0.86f)
                            .clip(UiLayerSpec.ModalSheetShape),
                    ) {
                        // Reading-surface frosted Liquid Glass shell (prevents sharp lyrics from bleeding through header)
                        CommentGlassBackground(
                            shape = UiLayerSpec.ModalSheetShape,
                            modifier = Modifier.matchParentSize(),
                            glassColor = glassColor,
                            opticalProgress = null,
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .glassForegroundReveal()
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .testTag("lyrics_share_poster_sheet"),
                        ) {
                        // Standard sheet handle identical to EmilySettingsSheet & SleepTimerSheet
                        Box(
                            Modifier
                                .align(Alignment.CenterHorizontally)
                                .width(UiLayerSpec.SheetHandleWidth)
                                .height(UiLayerSpec.SheetHandleHeight)
                                .clip(UiLayerSpec.SheetHandleShape)
                                .background(UiLayerSpec.SheetHandleColor),
                        )
                        Spacer(Modifier.height(6.dp))

                        // Header matching EmilySettingsSheet: title + subtitle + real optical glass close capsule
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "分享歌词",
                                    color = ink,
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                val meta = buildString {
                                    append("已选 ${lines.size.coerceAtMost(8)} 句")
                                    song?.title?.takeIf(String::isNotBlank)?.let { append(" · $it") }
                                }
                                Text(
                                    text = meta,
                                    color = secondary,
                                    fontSize = 11.5.sp,
                                    lineHeight = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            PosterHeaderCloseCapsule(
                                enabled = !busyAction,
                                ink = ink,
                                onClose = dismissWithAnimation,
                            )
                        }

                        Spacer(Modifier.height(8.dp))

                        // Generous gallery preview stage: choreographed optical depth-of-field transition
                        // synchronized with SongChromeNavigationLens + direct horizontal card swipe.
                        val stageHaptics = LocalHapticFeedback.current
                        val density = LocalDensity.current
                        val dragOffset = remember { Animatable(0f) }
                        val currentStyleState by rememberUpdatedState(selectedStyle)
                        val currentBusyState by rememberUpdatedState(busyAction)
                        val swipeThresholdPx = with(density) { 44.dp.toPx() }
                        val maxDragPx = with(density) { 120.dp.toPx() }
                        BoxWithConstraints(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp)
                                .pointerInput(Unit) {
                                    detectHorizontalDragGestures(
                                        onHorizontalDrag = { change, dragAmount ->
                                            if (currentBusyState) return@detectHorizontalDragGestures
                                            change.consume()
                                            val styles = LyricPosterStyle.entries
                                            val idx = currentStyleState.ordinal
                                            val cur = dragOffset.value
                                            val resistance = if (
                                                (idx == 0 && cur + dragAmount > 0f) ||
                                                (idx == styles.lastIndex && cur + dragAmount < 0f)
                                            ) 0.28f else 0.85f
                                            val next = (cur + dragAmount * resistance).coerceIn(-maxDragPx, maxDragPx)
                                            scope.launch { dragOffset.snapTo(next) }
                                        },
                                        onDragEnd = {
                                            val delta = dragOffset.value
                                            val styles = LyricPosterStyle.entries
                                            val idx = currentStyleState.ordinal
                                            if (!currentBusyState && abs(delta) >= swipeThresholdPx) {
                                                val targetIdx = if (delta < 0f) {
                                                    (idx + 1).coerceAtMost(styles.lastIndex)
                                                } else {
                                                    (idx - 1).coerceAtLeast(0)
                                                }
                                                if (targetIdx != idx) {
                                                    stageHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    selectPosterStyle(styles[targetIdx])
                                                }
                                            }
                                            scope.launch {
                                                dragOffset.animateTo(
                                                    0f,
                                                    policy.spatialSpring(dampingRatio = 0.96f, stiffness = 480f),
                                                )
                                            }
                                        },
                                        onDragCancel = {
                                            scope.launch {
                                                dragOffset.animateTo(
                                                    0f,
                                                    policy.spatialSpring(dampingRatio = 0.82f, stiffness = 460f),
                                                )
                                            }
                                        },
                                    )
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            val stageMaxW = maxWidth
                            val stageMaxH = (maxHeight - 8.dp).coerceAtLeast(210.dp)
                            val scrollState = rememberScrollState()
                            val dragNorm = (dragOffset.value / maxDragPx).coerceIn(-1f, 1f)
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(scrollState)
                                    .padding(vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                AnimatedContent(
                                    targetState = currentSnapshot,
                                    contentKey = { it?.key },
                                    transitionSpec = {
                                        val prev = initialState
                                        val next = targetState
                                        when {
                                            prev == null || next == null || !policy.spatialMotionEnabled -> {
                                                fadeIn(policy.optical(180)) togetherWith fadeOut(policy.optical(140))
                                            }
                                            prev.key.style != next.key.style -> {
                                                val dir = if (next.key.style.ordinal > prev.key.style.ordinal) 1 else -1
                                                val enter = slideInHorizontally(
                                                    animationSpec = policy.spatialSpring(dampingRatio = 0.84f, stiffness = 380f),
                                                    initialOffsetX = { w -> (w * 0.16f * dir).roundToInt() },
                                                ) + scaleIn(
                                                    initialScale = 0.91f,
                                                    animationSpec = policy.spatialSpring(dampingRatio = 0.82f, stiffness = 370f),
                                                ) + fadeIn(
                                                    animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                                                )
                                                val exit = slideOutHorizontally(
                                                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                                    targetOffsetX = { w -> (-w * 0.12f * dir).roundToInt() },
                                                ) + scaleOut(
                                                    targetScale = 0.92f,
                                                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                                ) + fadeOut(
                                                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                                                )
                                                (enter togetherWith exit).using(
                                                    SizeTransform(clip = false) { _, _ ->
                                                        policy.spatialSpring(dampingRatio = 0.86f, stiffness = 360f)
                                                    },
                                                )
                                            }
                                            else -> {
                                                val enter = fadeIn(tween(200, easing = FastOutSlowInEasing)) +
                                                    scaleIn(
                                                        initialScale = 0.978f,
                                                        animationSpec = policy.spatialSpring(dampingRatio = 0.88f, stiffness = 420f),
                                                    )
                                                val exit = fadeOut(tween(155, easing = FastOutSlowInEasing))
                                                (enter togetherWith exit).using(
                                                    SizeTransform(clip = false) { _, _ ->
                                                        policy.spatialSpring(dampingRatio = 0.88f, stiffness = 400f)
                                                    },
                                                )
                                            }
                                        }
                                    },
                                    label = "lyricsSharePosterGalleryTransition",
                                ) { snapshot ->
                                    val cardShape = RoundedCornerShape(
                                        if (snapshot?.key?.style == LyricPosterStyle.PHOTO_PAPER) 5.dp else 20.dp,
                                    )
                                    val focusBlurDp by transition.animateFloat(
                                        transitionSpec = { tween(durationMillis = 230, easing = FastOutSlowInEasing) },
                                        label = "posterFocusBlurDp",
                                    ) { state ->
                                        if (!policy.spatialMotionEnabled || !lastTransitionWasStyleSwitch || Build.VERSION.SDK_INT < 31) {
                                            0f
                                        } else when (state) {
                                            EnterExitState.PreEnter -> 3.0f
                                            EnterExitState.Visible -> 0f
                                            EnterExitState.PostExit -> 3.8f
                                        }
                                    }
                                    val tiltDeg by transition.animateFloat(
                                        transitionSpec = { policy.spatialSpring(dampingRatio = 0.84f, stiffness = 380f) },
                                        label = "posterGalleryTilt",
                                    ) { state ->
                                        if (!policy.spatialMotionEnabled || !lastTransitionWasStyleSwitch) 0f
                                        else when (state) {
                                            EnterExitState.PreEnter -> 4.2f * transitionDir
                                            EnterExitState.Visible -> 0f
                                            EnterExitState.PostExit -> -3.8f * transitionDir
                                        }
                                    }
                                    val bmp = snapshot?.bitmap
                                    if (bmp != null && !bmp.isRecycled) {
                                        val ratio = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat())
                                            .coerceIn(0.28f, 1.15f)
                                        val fitWidth = if (ratio >= 0.48f) {
                                            minOf(stageMaxW, stageMaxH * ratio)
                                        } else {
                                            stageMaxW
                                        }
                                        Box(
                                            modifier = Modifier
                                                .widthIn(max = fitWidth)
                                                .fillMaxWidth()
                                                .graphicsLayer {
                                                    cameraDistance = 18f * this.density
                                                    translationX = dragOffset.value * 0.24f
                                                    rotationY = tiltDeg + dragNorm * 4.5f
                                                    val blurPx = focusBlurDp * this.density
                                                    if (Build.VERSION.SDK_INT >= 31 && blurPx > 0.4f) {
                                                        renderEffect = BlurEffect(blurPx, blurPx, TileMode.Decal)
                                                    }
                                                }
                                                .shadow(
                                                    elevation = 16.dp,
                                                    shape = cardShape,
                                                    ambientColor = Color.Black.copy(alpha = 0.28f),
                                                    spotColor = Color.Black.copy(alpha = 0.36f),
                                                )
                                                .clip(cardShape)
                                                .border(
                                                    width = 0.5.dp,
                                                    color = Color.White.copy(alpha = if (dark) 0.11f else 0.28f),
                                                    shape = cardShape,
                                                ),
                                        ) {
                                            Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = "歌词卡片预览",
                                                contentScale = ContentScale.FillWidth,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(ratio),
                                            )
                                        }
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .widthIn(max = minOf(stageMaxW, stageMaxH * 0.76f))
                                                .fillMaxWidth()
                                                .height(320.dp)
                                                .clip(cardShape)
                                                .background(ink.copy(alpha = 0.06f)),
                                        )
                                    }
                                }
                            }

                            if (initialLoading) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.34f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                        color = SoftLiquidPearlWhite,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        // 1. Real optical Backdrop refracting segmented lens identical to 沉浸舞台调参
                        SongChromeNavigationLens(
                            selectedIndex = selectedStyle.ordinal,
                            items = styleItems,
                            onSelect = { index -> selectPosterStyle(LyricPosterStyle.entries[index]) },
                            onReveal = {},
                            collapse = { 0f },
                            verticalCollapse = { 0f },
                            enabled = !busyAction,
                            navigationLabel = "歌词卡片风格",
                            itemTestTag = { "lyrics_poster_style_${LyricPosterStyle.entries[it].id}" },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                            itemContent = { index, tint ->
                                Text(
                                    text = LyricPosterStyle.entries[index].label,
                                    color = tint,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selectedStyle.ordinal == index) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            },
                        )

                        // 2. Real optical glass option pill (显示译文 / 音译 / 三行字幕)
                        if (hasAnySub) {
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PosterOpticalTogglePill(
                                    label = when (subtitleMode) {
                                        LyricSubtitleMode.BOTH -> "三行字幕"
                                        LyricSubtitleMode.ROMANIZATION -> "显示音译"
                                        LyricSubtitleMode.TRANSLATION -> "显示译文"
                                    },
                                    checked = includeSubtitle,
                                    enabled = !busyAction,
                                    ink = ink,
                                    secondary = secondary,
                                    onClick = {
                                        lastTransitionWasStyleSwitch = false
                                        includeSubtitle = !includeSubtitle
                                    },
                                )
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        // 3. Pure crystal-clear optical Liquid Glass Save & Share pills matching EmilyHeaderActionCapsule & TimerGlassAction
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            PosterOpticalActionPill(
                                label = "保存相册",
                                icon = Icons.Rounded.Download,
                                accentHighlight = false,
                                enabled = !busyAction && activeBitmap != null,
                                ink = ink,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("lyrics_poster_save_btn"),
                                onClick = {
                                    val bmp = activeBitmap ?: return@PosterOpticalActionPill
                                    val appCtx = context.applicationContext
                                    busyAction = true
                                    posterExportAppScope.launch {
                                        try {
                                            val res = saveRenderedPosterToGallery(appCtx, bmp, song, selectedStyle)
                                            res.onSuccess { saved ->
                                                AppNoticeCenter.post("已保存至 ${saved.displayFolder}")
                                                if (scope.isActive) completeWithAnimation()
                                            }.onFailure {
                                                AppNoticeCenter.post("保存失败，请重试", failure = true)
                                            }
                                        } finally {
                                            if (scope.isActive) busyAction = false
                                        }
                                    }
                                },
                            )

                            PosterOpticalActionPill(
                                label = "分享卡片",
                                icon = Icons.Rounded.Share,
                                accentHighlight = true,
                                enabled = !busyAction && activeBitmap != null,
                                ink = ink,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("lyrics_poster_share_btn"),
                                onClick = {
                                    val bmp = activeBitmap ?: return@PosterOpticalActionPill
                                    busyAction = true
                                    scope.launch {
                                        try {
                                            val ok = shareRenderedPosterBitmap(context, bmp, song)
                                            if (ok) {
                                                completeWithAnimation()
                                            } else if (isActive) {
                                                AppNoticeCenter.post("分享失败，请重试", failure = true)
                                            }
                                        } finally {
                                            busyAction = false
                                        }
                                    }
                                },
                            )
                        }
                        }
                    }
                }
            }
        }
    }
}

/** Real optical Liquid Glass header close button identical to [EmilyHeaderActionCapsule]. */
@Composable
private fun PosterHeaderCloseCapsule(
    enabled: Boolean,
    ink: Color,
    onClose: () -> Unit,
) {
    val policy = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val pressure = remember(scope) { SongChromeNavigationMotion(scope, 0f, 2, policy) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val indication = rememberGlassIconIndication(GlassPressKind.Action, recordSourceAnchor = false)
    SideEffect { pressure.updateMotion(policy) }
    LaunchedEffect(pressed, enabled) { if (pressed && enabled) pressure.press() else pressure.release() }
    DisposableEffect(pressure) { onDispose { pressure.cancel() } }

    Box(
        modifier = Modifier
            .heightIn(min = UiLayerSpec.ActionCapsuleTouchMinHeight)
            .width(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(UiLayerSpec.ActionCapsuleHeight)
                .graphicsLayer {
                    val p = if (policy.spatialMotionEnabled) pressure.pressProgress else 0f
                    scaleX = 1f + 0.045f * p
                    scaleY = 1f + 0.045f * p
                }
                .then(
                    posterOpticalGlassSurface(UiLayerSpec.FloatingCapsuleShape) {
                        0.76f + 0.56f * pressure.pressProgress.coerceIn(0f, 1f)
                    },
                ),
        )
        Box(
            modifier = Modifier
                .size(UiLayerSpec.ActionCapsuleTouchMinHeight)
                .clip(UiLayerSpec.FloatingCapsuleShape)
                .alpha(if (enabled) 1f else 0.4f)
                .rootPagerAwareClickable(
                    interactionSource = interaction,
                    indication = indication,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClose,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "关闭",
                tint = ink.copy(alpha = 0.90f),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/** Pure crystal-clear optical Liquid Glass option toggle pill matching [EmilyHeaderActionCapsule] & [SongChromeNavigationLens]. */
@Composable
private fun PosterOpticalTogglePill(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    ink: Color,
    secondary: Color,
    onClick: () -> Unit,
) {
    val policy = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val pressure = remember(scope) { SongChromeNavigationMotion(scope, 0f, 2, policy) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val indication = rememberGlassIconIndication(GlassPressKind.Capsule, recordSourceAnchor = false)
    SideEffect { pressure.updateMotion(policy) }
    LaunchedEffect(pressed, enabled) { if (pressed && enabled) pressure.press() else pressure.release() }
    DisposableEffect(pressure) { onDispose { pressure.cancel() } }

    val dotColor by animateColorAsState(
        targetValue = if (checked) SoftLiquidActiveTint else secondary.copy(alpha = 0.36f),
        animationSpec = policy.optical(160),
        label = "posterOpticalDotColor",
    )
    val labelColor by animateColorAsState(
        targetValue = if (checked) ink else secondary,
        animationSpec = policy.optical(160),
        label = "posterOpticalToggleText",
    )

    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(UiLayerSpec.FloatingCapsuleShape)
            .rootPagerAwareClickable(
                interactionSource = interaction,
                indication = indication,
                enabled = enabled,
                role = Role.Checkbox,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Dedicated empty optical glass background sibling (pure crystal glass, zero muddy tint wash)
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val p = if (policy.spatialMotionEnabled) pressure.pressProgress else 0f
                    scaleX = 1f + 0.04f * p
                    scaleY = 1f + 0.04f * p
                }
                .then(
                    posterOpticalGlassSurface(
                        shape = UiLayerSpec.FloatingCapsuleShape,
                        thickness = { 0.72f + 0.52f * pressure.pressProgress.coerceIn(0f, 1f) },
                    ),
                ),
        )
        Row(
            modifier = Modifier
                .alpha(if (enabled) 1f else 0.44f)
                .padding(horizontal = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = label,
                color = labelColor,
                fontSize = 12.sp,
                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** Pure crystal-clear optical Liquid Glass action pill identical to [EmilyHeaderActionCapsule] and [TimerGlassAction]. */
@Composable
private fun PosterOpticalActionPill(
    label: String,
    icon: ImageVector,
    accentHighlight: Boolean,
    enabled: Boolean,
    ink: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val policy = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val pressure = remember(scope) { SongChromeNavigationMotion(scope, 0f, 2, policy) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val indication = rememberGlassIconIndication(GlassPressKind.Capsule, recordSourceAnchor = false)
    SideEffect { pressure.updateMotion(policy) }
    LaunchedEffect(pressed, enabled) { if (pressed && enabled) pressure.press() else pressure.release() }
    DisposableEffect(pressure) { onDispose { pressure.cancel() } }

    val contentTint = if (accentHighlight) SoftLiquidActiveTint else ink.copy(alpha = 0.92f)

    Box(
        modifier = modifier
            .height(48.dp)
            .clip(UiLayerSpec.FloatingCapsuleShape)
            .rootPagerAwareClickable(
                interactionSource = interaction,
                indication = indication,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Dedicated empty pure crystal-clear optical glass background sibling
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val p = if (policy.spatialMotionEnabled) pressure.pressProgress else 0f
                    scaleX = 1f + 0.035f * p
                    scaleY = 1f + 0.035f * p
                }
                .then(
                    posterOpticalGlassSurface(
                        shape = UiLayerSpec.FloatingCapsuleShape,
                        thickness = { 0.78f + 0.58f * pressure.pressProgress.coerceIn(0f, 1f) },
                    ),
                ),
        )
        Row(
            modifier = Modifier
                .alpha(if (enabled) 1f else 0.42f)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentTint,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                color = contentTint,
                fontSize = 14.5.sp,
                fontWeight = if (accentHighlight) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun posterOpticalGlassSurface(
    shape: RoundedCornerShape,
    surfaceTint: () -> Color = { Color.Transparent },
    thickness: () -> Float = { 1f },
): Modifier = if (rememberSongChromeNavigationMaterial() != null) {
    Modifier.songChromePlaybackMaterial(shape, thickness = thickness, surfaceTint = surfaceTint)
} else {
    Modifier.clearLiquidGlass(shape)
}
