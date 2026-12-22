package com.songguomusic.app.ui.screens.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.supportsSongComments
import com.songguomusic.app.lyrics.LyricsStageHeaderHeight
import com.songguomusic.app.lyrics.LyricsStageTopPadding
import com.songguomusic.app.ui.PlayerViewModel
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import com.songguomusic.app.ui.components.ProvideGlassArtworkBackdrop
import com.songguomusic.app.ui.components.deriveBarColor
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.motion.LocalPlayerCoverPresentation
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.NowPlayingArtworkIdentity
import com.songguomusic.app.ui.motion.NowPlayingArtworkIdentityKey
import com.songguomusic.app.ui.motion.immersiveFullControlsAlpha
import com.songguomusic.app.ui.theme.DeepBackground
import java.util.UUID

/**
 * 静态沉浸式正在播放页。
 *
 * 封面只作为上半屏的沉浸背景，不运行粒子、频谱、漂移、呼吸或封面轮播动画；
 * 底部控制从上到下依次为歌曲信息、进度、核心播放控制和工具栏。
 *
 * 职责已拆分为独立同包组件：
 * - [PlayerAmbientStage.kt]：背景弥散层、封面裁切与下滑手势物理
 * - [PlayerUpperStage.kt]：歌词时钟/声学对齐、队列舞台、逐字舞台与歌曲信息行
 * - [PlayerTransportBar.kt]：进度条、核心播控、救火换源条、底部工具栏与附属弹窗
 */
@Composable
fun NowPlayingScreen(
    onBack: () -> Unit,
    onOpenImmersive: () -> Unit,
    initialLyricsSelected: Boolean = false,
    onLyricsSelectedChange: (Boolean) -> Unit = {},
    onDismissDragStart: () -> Unit = {},
    onDismissDrag: (Float) -> Unit = {},
    onDismissDragEnd: (Float, Boolean) -> Unit = { _, cancelled -> if (!cancelled) onBack() },
    canReverseDismissGesture: () -> Boolean = { false },
    moreMenuOpenState: MutableState<Boolean>? = null,
    viewModel: NowPlayingViewModel = hiltViewModel(),
    playerViewModel: PlayerViewModel = hiltViewModel(),
    immersiveButtonScale: () -> Float = { 1f },
    immersiveControlsProgress: (() -> Float)? = null,
    observeImmersiveTransportViewport: ((
        songKey: String?,
        artworkUri: String?,
        viewport: IntSize,
        clearancePx: Float,
    ) -> Unit)? = null,
    calibrateImmersiveTransportViewport: Boolean = false,
    immersiveLyricsFooterOffset: ((footerTopPx: Float, footerBottomPx: Float, headerBottomPx: Float) -> Offset)? = null,
) {
    val song by viewModel.currentSong.collectAsStateWithLifecycle()
    LaunchedEffect(song?.stableKey) {
        viewModel.refreshPlaybackAvailability()
    }
    val favoriteState = rememberPlayerSongFavoriteState(song, viewModel)
    val palette by viewModel.paletteColors.collectAsStateWithLifecycle()
    val barPalette by playerViewModel.paletteColors.collectAsStateWithLifecycle()
    val playerGlassColor = remember(barPalette) { deriveBarColor(barPalette) }

    var upperStage by rememberSaveable { mutableStateOf(if (initialLyricsSelected) PlayerUpperStage.LYRICS else PlayerUpperStage.ARTWORK) }
    val showLyrics = upperStage == PlayerUpperStage.LYRICS
    val lyricsModeSelected = upperStage.lyricsModeSelected
    LaunchedEffect(lyricsModeSelected) { onLyricsSelectedChange(lyricsModeSelected) }
    val motion = LocalSongMotion.current
    val upperStageTransition = updateTransition(
        targetState = upperStage,
        label = "nowPlayingUpperStageTransition",
    )
    val homeBackgroundProgress = upperStageTransition.animateFloat(
        transitionSpec = {
            when {
                initialState.isQueue || targetState.isQueue -> motion.optical(180)
                initialState == PlayerUpperStage.LYRICS && targetState == PlayerUpperStage.ARTWORK ->
                    motion.optical(ArtworkReturnMillis, delayMillis = LyricsExitMillis - 30)
                else -> motion.optical(LyricsArtworkBlendMillis)
            }
        },
        label = "playerHomeBackgroundProgress",
    ) { stage -> if (stage.usesHomeBackground) 1f else 0f }

    // Only the internal queue consumes Back. Lyrics and artwork both dismiss the player host;
    // the host retains the chosen viewing mode for the next opening.
    BackHandler(enabled = upperStage.isQueue) {
        upperStage = when (upperStage) {
            PlayerUpperStage.QUEUE_FROM_ARTWORK -> PlayerUpperStage.ARTWORK
            PlayerUpperStage.QUEUE_FROM_LYRICS -> PlayerUpperStage.LYRICS
            PlayerUpperStage.LYRICS -> { onBack(); return@BackHandler }
            PlayerUpperStage.ARTWORK -> {
                onBack()
                return@BackHandler
            }
        }
    }

    val localMenuOpenState = remember { mutableStateOf(false) }
    var menuOpen by (moreMenuOpenState ?: localMenuOpenState)
    var qualityMenuOpen by remember { mutableStateOf(false) }
    var showTimerSheet by rememberSaveable { mutableStateOf(false) }
    var showCommentsSheet by rememberSaveable { mutableStateOf(false) }
    var showSourceSwitchSheet by rememberSaveable { mutableStateOf(false) }
    var addTarget by remember(song?.platformRowKey()) { mutableStateOf<Song?>(null) }

    // NavHost can dispose the retained destination while its catalog child is open.
    // Keep the measured artwork anchor in the existing owner's saveable state so
    // returning to Full does not draw one frame with the fallback artwork layout.
    var playerRootHeightPx by rememberSaveable { mutableIntStateOf(0) }
    val playerCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val gestureCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    var songInformationTopPx by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val geometryConfiguration = "${configuration.screenWidthDp}:${configuration.screenHeightDp}:${density.density}:${density.fontScale}"
    val lyricsFooter = remember(immersiveLyricsFooterOffset != null, geometryConfiguration) {
        if (immersiveLyricsFooterOffset != null) LyricsFooterGeometry() else null
    }
    val lyricHeaderExtentPx = with(density) {
        (LyricsStageTopPadding.roundToPx() + LyricsStageHeaderHeight.roundToPx()).toFloat()
    }
    val isSettledArtwork = upperStageTransition.currentState == PlayerUpperStage.ARTWORK &&
        upperStageTransition.targetState == PlayerUpperStage.ARTWORK
    // Reattach the observer when arriving at the stable Full endpoint. Animation by itself
    // updates draw-layer properties and is not guaranteed to trigger layout callbacks.
    val coverTransportObserver = observeImmersiveTransportViewport?.takeIf {
        calibrateImmersiveTransportViewport && isSettledArtwork
    }
    if (observeImmersiveTransportViewport != null && !isSettledArtwork) {
        SideEffect { observeImmersiveTransportViewport(null, null, IntSize.Zero, 0f) }
    }
    val transportGlyphObserver = coverTransportObserver?.let { observer ->
        val (renderedSongKey, renderedArtworkUri) = remember(song) { song?.stableKey to song?.albumArtUri?.toString() }
        val bottomInset = with(density) { 4.dp.toPx() }
        remember(observer, renderedSongKey, renderedArtworkUri, bottomInset) {
            { glyph: LayoutCoordinates ->
                val root = playerCoordinates[0]
                if (root != null && root.isAttached && glyph.isAttached) {
                    val bottom = root.localPositionOf(glyph, Offset(0f, glyph.size.height.toFloat())).y
                    observer(renderedSongKey, renderedArtworkUri, root.size, root.size.height - bottom - bottomInset)
                }
            }
        }
    }
    fun nativeTopInPlayer(coordinates: LayoutCoordinates): Float {
        val root = playerCoordinates[0]
        return if (root != null && root.isAttached && coordinates.isAttached) {
            root.localPositionOf(coordinates, Offset.Zero).y
        } else Float.NaN
    }
    fun lyricsFooterOffset(): Offset {
        val geometry = lyricsFooter ?: return Offset.Zero
        if (!showLyrics || upperStageTransition.currentState != PlayerUpperStage.LYRICS) return Offset.Zero
        return immersiveLyricsFooterOffset?.invoke(
            geometry.footerTopPx,
            geometry.footerBottomPx,
            geometry.lyricStageTopPx + lyricHeaderExtentPx,
        ) ?: Offset.Zero
    }
    var measuredGeometryConfiguration by rememberSaveable { mutableStateOf(geometryConfiguration) }
    if (measuredGeometryConfiguration != geometryConfiguration) {
        playerRootHeightPx = 0
        songInformationTopPx = Float.NaN
        measuredGeometryConfiguration = geometryConfiguration
    }
    LaunchedEffect(song?.stableKey) {
        qualityMenuOpen = false
        showSourceSwitchSheet = false
        if (showCommentsSheet) {
            val current = song
            if (current?.supportsSongComments() == true) {
                if (current.source == MusicSource.NETEASE) viewModel.ensureComments(current)
            } else {
                showCommentsSheet = false
            }
        }
    }
    val artworkGeometryReady = playerRootHeightPx > 0 && songInformationTopPx.isFinite() && songInformationTopPx > 0f
    val artworkAreaEndFraction = if (artworkGeometryReady) {
        (songInformationTopPx / playerRootHeightPx).coerceIn(0f, 1f)
    } else {
        0.68f
    }

    val coverPresentation = LocalPlayerCoverPresentation.current
    val playerPopupBackdrop = LocalPopupCoverBackdrop.current
    ProvideGlassArtworkBackdrop { artworkCapture ->
        val commentSurfaceSource = LocalSurfaceSource.current
        val commentOwner = LocalSurfaceOwner.current
        val commentsButtonSourceKey = remember(commentOwner) {
            "player-comments:$commentOwner:${UUID.randomUUID()}"
        }
        val commentsBodyBackdrop = LocalGlassBackgroundBackdrop.current
        val openComments: () -> Unit = {
            qualityMenuOpen = false
            val current = song
            if (current?.supportsSongComments() == true) {
                if (current.source == MusicSource.NETEASE) viewModel.ensureComments(current)
                showCommentsSheet = true
            }
        }
        val openCommentsFromButton: () -> Unit = {
            val current = song
            if (current?.supportsSongComments() == true) {
                commentSurfaceSource.returnAnchor(commentsButtonSourceKey)?.let { live ->
                    commentSurfaceSource.recordAnchor(live) {
                        commentSurfaceSource.returnAnchor(commentsButtonSourceKey)
                    }
                    val childKey = "menu-child:$commentOwner:comments:${current.stableKey}"
                    val incoming = commentSurfaceSource.beginHandoff(
                        returnAnchor = { commentSurfaceSource.returnAnchor(commentsButtonSourceKey) },
                        referenceChildCard = true,
                        referenceChildKey = childKey,
                        referenceChildBackdrop = commentsBodyBackdrop,
                        entryAnchorOverride = live,
                    ) {}
                    commentSurfaceSource.reopenReferenceChild(childKey, incoming)
                }
            }
            openComments()
        }
        val openCommentsFromMenu: () -> Unit = {
            // The menu row has already supplied its precise source and parent token.
            if (song?.supportsSongComments() != true) commentSurfaceSource.claimHandoff()?.complete()
            openComments()
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    // Prepared artwork already supplies the single fading opaque backdrop.
                    // A second fading DeepBackground would compound that fade before the handoff.
                    if (coverPresentation?.artworkOnlyScaled != true &&
                        (coverPresentation?.wholePageScaled == true || coverPresentation?.active?.value != true))
                        drawRect(DeepBackground)
                }
                .semantics {
                    this[NowPlayingArtworkIdentityKey] = NowPlayingArtworkIdentity(
                        song?.stableKey, song?.albumArtUri?.toString(),
                        palette.firstOrNull()?.toArgb(), barPalette.firstOrNull()?.toArgb(),
                    )
                }
                // Mirror extensions deliberately extend beyond the artwork viewport. They must
                // never paint outside the moving page and cover the revealed destination below.
                .graphicsLayer { clip = true }
                .onSizeChanged { playerRootHeightPx = it.height }
                .onGloballyPositioned { playerCoordinates[0] = it },
        ) {
            PlayerBackdropLayer(
                song = song,
                upperStage = upperStage,
                upperStageTransition = upperStageTransition,
                homeBackgroundProgress = homeBackgroundProgress,
                coverPresentation = coverPresentation,
                commentsBodyBackdrop = commentsBodyBackdrop,
                artworkCapture = artworkCapture,
                artworkAreaEndFraction = artworkAreaEndFraction,
                artworkGeometryReady = artworkGeometryReady,
            )
            if (upperStage == PlayerUpperStage.ARTWORK) {
                PlayerArtworkDismissGestureLayer(
                    coverPresentation = coverPresentation,
                    gestureCoordinates = gestureCoordinates,
                    playerRootHeightPxProvider = { playerRootHeightPx },
                    onDismissDragStart = onDismissDragStart,
                    onDismissDrag = onDismissDrag,
                    onDismissDragEnd = onDismissDragEnd,
                    canReverseDismissGesture = canReverseDismissGesture,
                    onTapArtwork = { upperStage = PlayerUpperStage.LYRICS },
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp)
                    .testTag("player_controls")
                    .graphicsLayer {
                        alpha = immersiveControlsProgress?.let { immersiveFullControlsAlpha(it()) }
                            ?: coverPresentation?.bodyAlpha() ?: 1f
                        translationY = coverPresentation?.controlsOffset()?.y ?: 0f
                    },
            ) {
                PlayerUpperStageHost(
                    song = song,
                    palette = palette,
                    playerGlassColor = playerGlassColor,
                    upperStage = upperStage,
                    upperStageTransition = upperStageTransition,
                    homeBackgroundProgress = homeBackgroundProgress,
                    overlayBlocksLyrics = showCommentsSheet || showTimerSheet || showSourceSwitchSheet || addTarget != null,
                    qualityMenuOpen = qualityMenuOpen,
                    onQualityMenuChange = {
                        if (it) menuOpen = false
                        qualityMenuOpen = it
                    },
                    onUpperStageChange = { upperStage = it },
                    onOpenCommentsFromButton = openCommentsFromButton,
                    commentsButtonSourceKey = commentsButtonSourceKey,
                    playerCoordinates = playerCoordinates,
                    coverPresentation = coverPresentation,
                    lyricsFooter = lyricsFooter,
                    nativeTopInPlayer = ::nativeTopInPlayer,
                    lyricsFooterOffset = ::lyricsFooterOffset,
                    onSongInformationTopChanged = { songInformationTopPx = it },
                    viewModel = viewModel,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.height(14.dp))
                CompositionLocalProvider(LocalGlassComponent provides GlassComponent.PLAYER_CONTROLS) {
                    Column(Modifier.fillMaxWidth()) {
                        val seekAndTransport: @Composable () -> Unit = {
                            NowPlayingSeekSection(viewModel = viewModel)
                            Spacer(Modifier.height(12.dp))
                            NowPlayingCoreControlsSection(
                                song = song,
                                favoriteState = favoriteState,
                                transportGlyphObserver = transportGlyphObserver,
                                viewModel = viewModel,
                            )
                        }
                        if (lyricsFooter == null) {
                            seekAndTransport()
                        } else {
                            Box(
                                Modifier.fillMaxWidth().onGloballyPositioned {
                                    // Measure this fixed wrapper so the geometry stays in the original local space.
                                    val top = nativeTopInPlayer(it)
                                    lyricsFooter.footerTopPx = top
                                    lyricsFooter.footerBottomPx = top + it.size.height
                                },
                            ) {
                                Column(
                                    Modifier.fillMaxWidth().graphicsLayer {
                                        val offset = lyricsFooterOffset()
                                        translationX = offset.x
                                        translationY = offset.y
                                    },
                                ) {
                                    seekAndTransport()
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))

                        NowPlayingPlaybackStatusBanner(
                            song = song,
                            viewModel = viewModel,
                            onOpenSourceSwitcher = {
                                menuOpen = false
                                qualityMenuOpen = false
                                showSourceSwitchSheet = true
                            },
                        )

                        // The More host draws outside this capture. It can transmit the full player,
                        // and its child cards can reuse that same scene as their parent fades.
                        CompositionLocalProvider(LocalPopupCoverBackdrop provides (playerPopupBackdrop ?: commentsBodyBackdrop)) {
                            NowPlayingBottomToolbarSection(
                                song = song,
                                playerGlassColor = playerGlassColor,
                                menuOpen = menuOpen,
                                lyricsModeSelected = lyricsModeSelected,
                                onOpenTimer = { showTimerSheet = true },
                                onOpenImmersive = onOpenImmersive,
                                immersiveButtonScale = immersiveButtonScale,
                                onMenuChange = {
                                    if (it) qualityMenuOpen = false
                                    menuOpen = it
                                },
                                onAddToPlaylist = { addTarget = song },
                                onToggleLyrics = {
                                    upperStage = if (lyricsModeSelected) {
                                        PlayerUpperStage.ARTWORK
                                    } else {
                                        PlayerUpperStage.LYRICS
                                    }
                                },
                                onRemoveCurrent = viewModel::removeCurrentSong,
                                onOpenComments = openCommentsFromMenu,
                                onOpenSourceSwitcher = if (song?.let { !it.isLocal } == true) {
                                    {
                                        qualityMenuOpen = false
                                        showSourceSwitchSheet = true
                                    }
                                } else null,
                                viewModel = viewModel,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(40.dp))
            }
        }
    }
    NowPlayingAuxiliarySheetsHost(
        song = song,
        favoriteState = favoriteState,
        showTimerSheet = showTimerSheet,
        showCommentsSheet = showCommentsSheet,
        showSourceSwitchSheet = showSourceSwitchSheet,
        addTarget = addTarget,
        glassColor = playerGlassColor,
        viewModel = viewModel,
        onDismissTimer = { showTimerSheet = false },
        onDismissComments = { showCommentsSheet = false },
        onDismissSourceSwitch = { showSourceSwitchSheet = false },
        onDismissAddTarget = { addTarget = null },
    )
}
