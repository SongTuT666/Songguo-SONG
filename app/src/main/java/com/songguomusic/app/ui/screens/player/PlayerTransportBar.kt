package com.songguomusic.app.ui.screens.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.actualAudioSourceLabel
import com.songguomusic.app.data.model.isUsingAlternateAudioSource
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.supportsSongComments
import com.songguomusic.app.player.PlayMode
import com.songguomusic.app.ui.QueueSongFavorite
import com.songguomusic.app.ui.components.EmilySettingsReturnKey
import com.songguomusic.app.ui.components.GlassDropdownMenuItem as DropdownMenuItem
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.LocalGlassMenuRetainedChildKeys
import com.songguomusic.app.ui.components.LocalGlassMenuRetainsChildren
import com.songguomusic.app.ui.components.LocalLiquidGlassMaterialMode
import com.songguomusic.app.ui.components.LocalPlaybackLight
import com.songguomusic.app.ui.components.OfficialTrackMenuItems
import com.songguomusic.app.ui.components.PlaybackModeIcon
import com.songguomusic.app.ui.components.PlaybackMusicSourceMark
import com.songguomusic.app.ui.components.PlaybackProgressBrushCache
import com.songguomusic.app.ui.components.PlayerMenuMaterialMode
import com.songguomusic.app.ui.components.SaveSongCoverMenuItem
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.SoftLiquidFavoriteButton
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.SongRowMoreGlyph
import com.songguomusic.app.ui.components.demoGlassForegroundColor
import com.songguomusic.app.ui.components.demoLiquidGlass
import com.songguomusic.app.ui.components.drawPlaybackProgress
import com.songguomusic.app.ui.components.onboardingAnchor
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.motion.trackSurfaceSource
import com.songguomusic.app.ui.screens.catalog.CatalogSongMenuItems
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.util.formatTime
import kotlin.math.abs

internal const val PLAYER_EDGE_ACTION_SLOT_DP = 48f
internal const val PLAYER_TRANSPORT_ACTION_SLOT_DP = 58f
internal const val PLAYER_CONTROL_GLYPH_DP = 27f
internal const val PLAYER_EDGE_GLYPH_INSET_DP =
    (PLAYER_EDGE_ACTION_SLOT_DP - PLAYER_CONTROL_GLYPH_DP) / 2f

internal val PlayerEdgeActionSlotSize = PLAYER_EDGE_ACTION_SLOT_DP.dp
internal val PlayerTransportActionSlotSize = PLAYER_TRANSPORT_ACTION_SLOT_DP.dp
internal val PlayerControlGlyphSize = PLAYER_CONTROL_GLYPH_DP.dp
internal val PlayerEdgeGlyphInset = PLAYER_EDGE_GLYPH_INSET_DP.dp

internal fun Modifier.alignToPlayerStartEdge(): Modifier = offset(x = -PlayerEdgeGlyphInset)

internal fun Modifier.alignToPlayerEndEdge(): Modifier = offset(x = PlayerEdgeGlyphInset)

internal fun playerQueueTitle(queueSource: String, song: Song, playlistKey: String? = null): String? {
    val label = queueSource.trim().takeIf(String::isNotEmpty) ?: return null
    val sourceName = if (song.source == MusicSource.PLUGIN) {
        song.platformData["pluginName"]?.takeIf(String::isNotBlank) ?: song.pluginId
    } else song.source.displayName
    if (sourceName.isNullOrBlank()) return label
    if (playlistKey != null) return when {
        playlistKey.startsWith("PLUGIN:") -> label.removePrefix("$sourceName · ")
        // The plugin management queue stores only the provider for its preview playback.
        song.source == MusicSource.PLUGIN && playlistKey.startsWith("plugin:") && label == sourceName -> null
        // Native playlist queues already store the actual title.
        else -> label
    }
    return when (val suffix = label.removePrefix(sourceName)) {
        "" -> null
        "每日推荐", "私人雷达", "搜索" -> suffix
        else -> label.removePrefix("$sourceName · ")
    }
}

/** Isolated seek section: subscribes to `positionMs` & `durationMs` without recomposing root. */
@Composable
internal fun NowPlayingSeekSection(
    viewModel: NowPlayingViewModel,
) {
    val positionState = viewModel.positionMs.collectAsStateWithLifecycle()
    val durationMs by viewModel.durationMs.collectAsStateWithLifecycle()
    LiveNowPlayingSeekArea(
        viewModel = viewModel,
        position = positionState,
        durationMs = durationMs,
        onSeek = viewModel::seekTo,
    )
}

/** Isolated transport row: subscribes to pause, playMode, and favorite state locally. */
@Composable
internal fun NowPlayingCoreControlsSection(
    song: Song?,
    favoriteState: State<QueueSongFavorite?>,
    transportGlyphObserver: ((LayoutCoordinates) -> Unit)?,
    viewModel: NowPlayingViewModel,
) {
    val playbackControlShowsPause by viewModel.playbackControlShowsPause.collectAsStateWithLifecycle()
    val playMode by viewModel.playMode.collectAsStateWithLifecycle()
    val favorite = favoriteState.value
    CorePlaybackControls(
        songAvailable = song != null,
        isPlaying = playbackControlShowsPause,
        favorite = favorite,
        playMode = playMode,
        onCyclePlayMode = viewModel::cyclePlayMode,
        onPrevious = viewModel::previous,
        onTogglePlay = viewModel::togglePlay,
        onNext = viewModel::next,
        onToggleFavorite = { song?.let { viewModel.togglePlayerFavorite(it, favorite) } },
        observePrimaryGlyph = transportGlyphObserver,
        favoriteSongKey = song?.platformRowKey(),
    )
}

/** Isolated playback error / 30s trial rescue banner. */
@Composable
internal fun NowPlayingPlaybackStatusBanner(
    song: Song?,
    viewModel: NowPlayingViewModel,
    onOpenSourceSwitcher: () -> Unit,
) {
    val playbackError by viewModel.playbackError.collectAsStateWithLifecycle()
    if (playbackError != null || (song != null && song.isTrial && !song.isLocal)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = playbackError?.let { "播放出错：$it" } ?: "当前仅 30 秒试听片段",
                style = MaterialTheme.typography.labelSmall,
                color = if (playbackError != null) Color(0xFFFF7B7B) else Color(0xFFFFCF75),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (song != null && !song.isLocal) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f))
                        .surfaceReturnTarget("audio-source:${song.stableKey}")
                        .trackSurfaceSource(captureBounds = true, cornerRadius = 16.dp)
                        .clickable { onOpenSourceSwitcher() }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                        .testTag("player_inline_switch_source_btn"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.SwapHoriz,
                        contentDescription = null,
                        tint = SoftLiquidPearlWhite,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = if (song.isTrial) "换源播完整版" else "换源播放",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = SoftLiquidPearlWhite,
                    )
                }
            }
        }
    }
}

/** Isolated bottom toolbar: reads `queueSource`, `queuePlaylistKey`, and `sleepTimerState.isActive` locally. */
@Composable
internal fun NowPlayingBottomToolbarSection(
    song: Song?,
    playerGlassColor: Color,
    menuOpen: Boolean,
    lyricsModeSelected: Boolean,
    onOpenTimer: () -> Unit,
    onOpenImmersive: () -> Unit,
    immersiveButtonScale: () -> Float,
    onMenuChange: (Boolean) -> Unit,
    onAddToPlaylist: () -> Unit,
    onToggleLyrics: () -> Unit,
    onRemoveCurrent: () -> Unit,
    onOpenComments: () -> Unit,
    onOpenSourceSwitcher: (() -> Unit)?,
    viewModel: NowPlayingViewModel,
) {
    val queueSource by viewModel.queueSource.collectAsStateWithLifecycle()
    val queuePlaylistKey by viewModel.queuePlaylistKey.collectAsStateWithLifecycle()
    val sleepTimerState by viewModel.sleepTimerState.collectAsStateWithLifecycle()
    BottomPlayerToolbar(
        queueTitle = song?.let { playerQueueTitle(queueSource, it, queuePlaylistKey) },
        timerActive = sleepTimerState.isActive,
        menuGlassColor = playerGlassColor,
        menuOpen = menuOpen,
        showLyrics = lyricsModeSelected,
        song = song,
        onOpenTimer = onOpenTimer,
        onOpenImmersive = onOpenImmersive,
        immersiveButtonScale = immersiveButtonScale,
        onMenuChange = onMenuChange,
        onAddToPlaylist = onAddToPlaylist,
        onToggleLyrics = onToggleLyrics,
        onRemoveCurrent = onRemoveCurrent,
        onOpenComments = onOpenComments,
        onOpenSourceSwitcher = onOpenSourceSwitcher,
    )
}

/** Isolated auxiliary sheets host: reads `sleepTimerState` & `favoriteState` only here. */
@Composable
internal fun NowPlayingAuxiliarySheetsHost(
    song: Song?,
    favoriteState: State<QueueSongFavorite?>,
    showTimerSheet: Boolean,
    showCommentsSheet: Boolean,
    showSourceSwitchSheet: Boolean,
    addTarget: Song?,
    glassColor: Color,
    viewModel: NowPlayingViewModel,
    onDismissTimer: () -> Unit,
    onDismissComments: () -> Unit,
    onDismissSourceSwitch: () -> Unit,
    onDismissAddTarget: () -> Unit,
) {
    val sleepTimerState = if (showTimerSheet) {
        viewModel.sleepTimerState.collectAsStateWithLifecycle().value
    } else {
        com.songguomusic.app.player.SleepTimerState()
    }
    PlayerAuxiliarySheets(
        song = song,
        favorite = if (showCommentsSheet) favoriteState.value else null,
        sleepTimerState = sleepTimerState,
        showTimerSheet = showTimerSheet,
        showCommentsSheet = showCommentsSheet,
        showSourceSwitchSheet = showSourceSwitchSheet,
        addTarget = addTarget,
        glassColor = glassColor,
        viewModel = viewModel,
        onDismissTimer = onDismissTimer,
        onDismissComments = onDismissComments,
        onDismissSourceSwitch = onDismissSourceSwitch,
        onDismissAddTarget = onDismissAddTarget,
        rasterizeRepliesBackdrop = true,
    )
}

@Composable
internal fun CorePlaybackControls(
    songAvailable: Boolean,
    isPlaying: Boolean,
    favorite: QueueSongFavorite?,
    playMode: PlayMode,
    onCyclePlayMode: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    observePrimaryGlyph: ((LayoutCoordinates) -> Unit)? = null,
    favoriteSongKey: String? = null,
) {
    val controlInk = demoGlassForegroundColor(SoftLiquidPearlWhite)
    Row(
        modifier = modifier.fillMaxWidth().then(if (compact) Modifier.height(40.dp) else Modifier),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerEdgeActionSlot(if (compact) 40.dp else PlayerEdgeActionSlotSize) {
            IconButton(onClick = onCyclePlayMode, elasticTap = true, modifier = Modifier.fillMaxSize()) {
                PlaybackModeIcon(
                    mode = playMode,
                    contentDescription = stringResource(R.string.play_mode),
                    tint = if (playMode == PlayMode.LIST_LOOP) {
                        controlInk.copy(alpha = 0.72f)
                    } else {
                        SoftLiquidActiveTint
                    },
                    modifier = Modifier
                        .size(if (compact) 22.dp else PlayerControlGlyphSize)
                        .then(if (compact) Modifier.offset(x = (-9).dp) else Modifier.alignToPlayerStartEdge()),
                )
            }
        }
        IconButton(
            onClick = onPrevious,
            elasticTap = true,
            enabled = songAvailable,
            modifier = Modifier.size(if (compact) 40.dp else PlayerTransportActionSlotSize),
        ) {
            SoftLiquidIcon(
                glyph = SoftLiquidGlyph.PREVIOUS,
                contentDescription = "上一首",
                tint = controlInk.copy(alpha = if (songAvailable) 1f else 0.25f),
                modifier = Modifier.size(if (compact) 22.dp else PlayerControlGlyphSize),
            )
        }
        IconButton(
            onClick = onTogglePlay,
            elasticTap = true,
            enabled = songAvailable,
            modifier = Modifier.size(if (compact) 40.dp else PlayerTransportActionSlotSize),
        ) {
            SoftLiquidIcon(
                glyph = if (isPlaying) SoftLiquidGlyph.PAUSE else SoftLiquidGlyph.PLAY,
                contentDescription = if (isPlaying) "暂停" else "播放",
                tint = controlInk.copy(alpha = if (songAvailable) 1f else 0.25f),
                modifier = Modifier.size(if (compact) 22.dp else PlayerControlGlyphSize)
                    .then(if (observePrimaryGlyph == null) Modifier else Modifier.onGloballyPositioned(observePrimaryGlyph)),
            )
        }
        IconButton(
            onClick = onNext,
            elasticTap = true,
            enabled = songAvailable,
            modifier = Modifier.size(if (compact) 40.dp else PlayerTransportActionSlotSize),
        ) {
            SoftLiquidIcon(
                glyph = SoftLiquidGlyph.NEXT,
                contentDescription = "下一首",
                tint = controlInk.copy(alpha = if (songAvailable) 1f else 0.25f),
                modifier = Modifier.size(if (compact) 22.dp else PlayerControlGlyphSize),
            )
        }
        PlayerEdgeActionSlot(if (compact) 40.dp else PlayerEdgeActionSlotSize) {
            key(favorite?.owner, favorite?.credentialGeneration) {
                SoftLiquidFavoriteButton(
                    songKey = favoriteSongKey,
                    isFavorite = favorite?.liked,
                    enabled = songAvailable && favorite != null,
                    idleTint = controlInk.copy(alpha = if (songAvailable) .74f else .25f),
                    onToggleFavorite = onToggleFavorite,
                    modifier = Modifier.fillMaxSize(),
                    iconModifier = Modifier
                        .size(if (compact) 22.dp else PlayerControlGlyphSize)
                        .then(if (compact) Modifier.offset(x = 2.dp) else Modifier.alignToPlayerEndEdge()),
                )
            }
        }
    }
}

@Composable
private fun PlayerEdgeActionSlot(
    size: Dp = PlayerEdgeActionSlotSize,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
internal fun BottomPlayerToolbar(
    queueTitle: String?,
    timerActive: Boolean,
    menuGlassColor: Color,
    menuOpen: Boolean,
    showLyrics: Boolean,
    song: Song?,
    onOpenTimer: () -> Unit,
    onOpenImmersive: () -> Unit,
    immersiveButtonScale: () -> Float,
    onMenuChange: (Boolean) -> Unit,
    onAddToPlaylist: () -> Unit,
    onToggleLyrics: () -> Unit,
    onRemoveCurrent: () -> Unit,
    onOpenComments: (() -> Unit)? = null,
    onOpenSourceSwitcher: (() -> Unit)? = null,
) {
    val materialMode = LocalLiquidGlassMaterialMode.current
    val toolbarInk = demoGlassForegroundColor(SoftLiquidPearlWhite)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .testTag("player_bottom_toolbar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerEdgeActionSlot {
            IconButton(
                onClick = onOpenImmersive,
                modifier = Modifier.fillMaxSize().onboardingAnchor("player_immersive").surfaceReturnTarget("immersive:player"),
            ) {
                SoftLiquidIcon(
                    glyph = SoftLiquidGlyph.IMMERSIVE,
                    contentDescription = "进入沉浸",
                    tint = toolbarInk.copy(alpha = 0.88f),
                    modifier = Modifier
                        .size(PlayerControlGlyphSize)
                        .alignToPlayerStartEdge()
                        .graphicsLayer {
                            val scale = immersiveButtonScale()
                            scaleX = scale
                            scaleY = scale
                        },
                )
            }
        }

        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (song != null) {
                Text(
                    text = stringResource(R.string.playing_from),
                    style = MaterialTheme.typography.labelSmall,
                    color = toolbarInk.copy(alpha = 0.50f),
                )
                PlaybackMusicSourceMark(song, Modifier.size(15.dp).testTag("player_toolbar_source_icon"))
                if (queueTitle != null) {
                    Text(
                        text = queueTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = toolbarInk.copy(alpha = 0.76f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).songMetadataMarquee().testTag("player_toolbar_queue_title"),
                    )
                }
            }
        }

        PlayerMoreAction(
            menuGlassColor, menuOpen, showLyrics, song,
            onMenuChange, onAddToPlaylist, onToggleLyrics, onRemoveCurrent,
            onOpenSleepTimer = onOpenTimer, timerActive = timerActive,
            onOpenComments = onOpenComments,
            onOpenSourceSwitcher = onOpenSourceSwitcher,
            retainMoreOnReturn = true,
            playerMenuMaterial = materialMode ?: PlayerMenuMaterialMode.OFF,
        )
    }
}

@Composable
internal fun PlayerMoreAction(
    menuGlassColor: Color, menuOpen: Boolean, showLyrics: Boolean, song: Song?,
    onMenuChange: (Boolean) -> Unit, onAddToPlaylist: () -> Unit,
    onToggleLyrics: () -> Unit, onRemoveCurrent: () -> Unit,
    startAligned: Boolean = false,
    openPlayerAction: Boolean = false,
    compact: Boolean = false,
    menuBottomLimitPx: Int? = null,
    onOpenSleepTimer: (() -> Unit)? = null,
    timerActive: Boolean = false,
    onOpenComments: (() -> Unit)? = null,
    playerMenuMaterial: PlayerMenuMaterialMode? = null,
    anchoredButtonMorph: Boolean = false,
    retainMoreOnReturn: Boolean = false,
    onOpenEmilySettings: (() -> Unit)? = null,
    onOpenSourceSwitcher: (() -> Unit)? = null,
) {
    val actionInk = demoGlassForegroundColor(Color.White)
    val owner = LocalSurfaceOwner.current
    val moreReturnKey = remember(owner, compact, startAligned, openPlayerAction) {
        owner?.let { "player-more:$it:$compact:$startAligned:$openPlayerAction" }
    }
    val moreVisual = if (moreReturnKey != null) rememberSurfaceVisual(recordOnDemand = true) else null
    SideEffect {
        moreVisual?.foreground = moreVisual
        if (menuOpen) moreVisual?.captureArmed = true
    }
    val glyphSize = if (compact) 22.dp else PlayerControlGlyphSize
    val slotSize = if (compact) 36.dp else PlayerEdgeActionSlotSize
    val timerKey = "sleep-timer"
    val commentsKey = "comments:${song?.stableKey.orEmpty()}"
    val playlistKey = "collect:${song?.stableKey.orEmpty()}"
    val sourceSwitchKey = "audio-source:${song?.stableKey.orEmpty()}"
    val emilyKey = EmilySettingsReturnKey
    val childReturnKeys = remember(commentsKey, playlistKey, sourceSwitchKey) {
        setOf(timerKey, commentsKey, playlistKey, sourceSwitchKey, emilyKey)
    }
    PlayerEdgeActionSlot(slotSize) {
        IconButton(
            onClick = { onMenuChange(true) },
            trackSource = moreVisual == null,
            modifier = Modifier.fillMaxSize()
                .then(if (moreVisual != null) Modifier.armSurfaceVisualOnTouch(moreVisual) else Modifier)
                .then(
                    if (compact && moreVisual != null && moreReturnKey != null)
                        Modifier.surfaceControlSource(moreVisual, listOf(moreReturnKey), 24.dp, embeddedIcon = true) else Modifier,
                ),
        ) {
            val modifier = Modifier.size(glyphSize)
                .then(if (compact) Modifier else if (startAligned) Modifier.alignToPlayerStartEdge() else Modifier.alignToPlayerEndEdge())
            val tint = actionInk.copy(alpha = 0.76f)
            if (moreVisual != null && moreReturnKey != null) {
                Box(modifier) {
                    val glyphSource = if (compact) Modifier else Modifier.surfaceControlSource(
                        moreVisual, listOf(moreReturnKey), glyphSize / 2, embeddedIcon = true,
                    )
                    SongRowMoreGlyph(
                        moreVisual, "更多", Modifier.fillMaxSize().then(glyphSource),
                        tint = tint, horizontal = true,
                    )
                }
            } else Icon(Icons.Rounded.MoreHoriz, contentDescription = "更多", tint = tint, modifier = modifier)
        }
        LiquidGlassDropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { onMenuChange(false) },
            glassColor = menuGlassColor,
            bottomLimitPx = if (anchoredButtonMorph) null else menuBottomLimitPx,
            playerMenuMaterial = playerMenuMaterial,
            playbackBarMaterial = true,
            returnTargetKey = moreReturnKey,
            anchorToReturnTarget = anchoredButtonMorph,
            ownerInline = true,
            songRowFluidMorph = true,
            stableEmbeddedGlyphReturn = true,
            embeddedGlyphMorphScale = if (compact) glyphSize / slotSize else 1f,
            referenceChildCards = true,
            retainMenuOnChildReturn = retainMoreOnReturn,
            retainChildReturnKeys = childReturnKeys,
        ) {
            val retainMenu = LocalGlassMenuRetainsChildren.current
            val retainedChildren = LocalGlassMenuRetainedChildKeys.current
            fun openChild(key: String, action: () -> Unit) {
                if (!retainMenu && key !in retainedChildren) onMenuChange(false)
                action()
            }
            onOpenEmilySettings?.let { openSettings ->
                DropdownMenuItem(
                    text = { Text("沉浸舞台调参") },
                    opensChildSurface = true,
                    childSurfaceKey = emilyKey,
                    leadingIcon = { Icon(Icons.Filled.Tune, contentDescription = null) },
                    onClick = { openChild(emilyKey, openSettings) },
                )
            }
            onOpenSleepTimer?.let { openTimer ->
                DropdownMenuItem(
                    text = { Text(if (timerActive) "定时关闭 · 已开启" else "定时关闭") },
                    opensChildSurface = true,
                    childSurfaceKey = timerKey,
                    leadingIcon = { Icon(Icons.Filled.Timer, contentDescription = null) },
                    onClick = { openChild(timerKey, openTimer) },
                )
            }
            onOpenComments?.takeIf { song?.supportsSongComments() == true }?.let { openComments ->
                DropdownMenuItem(
                    text = { Text("评论区") },
                    opensChildSurface = true,
                    childSurfaceKey = commentsKey,
                    leadingIcon = { Icon(Icons.Filled.ChatBubbleOutline, contentDescription = null) },
                    onClick = { openChild(commentsKey, openComments) },
                )
            }
            onOpenSourceSwitcher?.takeIf { song != null && !song.isLocal }?.let { openSwitcher ->
                val switchLabel = if (song?.isUsingAlternateAudioSource == true) {
                    "换源播放 · ${song.actualAudioSourceLabel ?: "已换源"}"
                } else {
                    "换源播放"
                }
                DropdownMenuItem(
                    text = { Text(switchLabel) },
                    opensChildSurface = true,
                    childSurfaceKey = sourceSwitchKey,
                    leadingIcon = { Icon(Icons.Filled.SwapHoriz, contentDescription = null) },
                    onClick = { openChild(sourceSwitchKey, openSwitcher) },
                )
            }
            if (song != null) {
                CatalogSongMenuItems(
                    song = song, onDismiss = { onMenuChange(false) },
                    includeComments = onOpenComments == null && song.supportsSongComments(),
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.add_to_playlist)) },
                    opensChildSurface = true,
                    childSurfaceKey = playlistKey,
                    leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    onClick = { openChild(playlistKey, onAddToPlaylist) },
                )
                SaveSongCoverMenuItem(
                    song = song,
                    onDismiss = { onMenuChange(false) },
                )
                OfficialTrackMenuItems(song, onDismiss = { onMenuChange(false) })
            }
            if (openPlayerAction) {
                DropdownMenuItem(
                    text = { Text("打开完整播放器") },
                    leadingIcon = { Icon(Icons.Filled.Lyrics, contentDescription = null) },
                    onClick = {
                        onMenuChange(false)
                        onToggleLyrics()
                    },
                )
            }
            if (song != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.remove_from_playlist)) },
                    leadingIcon = { Icon(Icons.Filled.Close, contentDescription = null) },
                    onClick = {
                        onMenuChange(false)
                        onRemoveCurrent()
                    },
                )
            }
        }
    }
}

@Composable
internal fun LiveNowPlayingSeekArea(
    viewModel: NowPlayingViewModel,
    position: State<Long>,
    durationMs: Long,
    onSeek: (Long) -> Unit,
) {
    SeekArea(positionProvider = { position.value }, durationMs = durationMs, onSeek = onSeek) {
        PlayerMixCue(viewModel)
    }
}

@Composable
internal fun SeekArea(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    compact: Boolean = false,
) {
    val latestPosition by rememberUpdatedState(positionMs)
    SeekArea(positionProvider = { latestPosition }, durationMs = durationMs, onSeek = onSeek, compact = compact)
}

@Composable
private fun SeekArea(
    positionProvider: () -> Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    compact: Boolean = false,
    centerLabel: (@Composable () -> Unit)? = null,
) {
    val timeInk = demoGlassForegroundColor(Color.White)
    var isDragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val durationKnown = durationMs > 0L
    val maxValue = durationMs.coerceAtLeast(1L).toFloat()
    val latestPositionProvider by rememberUpdatedState(positionProvider)
    val shownProvider = remember(durationKnown, maxValue) {
        {
            if (isDragging && durationKnown) dragValue.coerceIn(0f, maxValue)
            else if (durationKnown) latestPositionProvider().toFloat().coerceIn(0f, maxValue)
            else latestPositionProvider().coerceAtLeast(0L).toFloat()
        }
    }
    val progressValueProvider = remember(durationKnown, shownProvider) {
        { if (durationKnown) shownProvider() else 0f }
    }
    val timeColor = timeInk.copy(alpha = if (isDragging) 0.84f else 0.64f)
    val timeStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")

    if (compact) {
        Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
            SeekElapsedLabel(shownProvider, timeColor, fontSize = 10.sp)
            AppleMusicProgressBar(
                progressValueProvider, maxValue, isDragging,
                onDragStart = { if (durationKnown) isDragging = true }, onValueChange = { if (durationKnown) dragValue = it },
                onCommit = { if (durationKnown) onSeek(dragValue.toLong()); isDragging = false },
                onCancel = { isDragging = false },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            SeekRemainingLabel(shownProvider, durationMs, durationKnown, timeColor, fontSize = 10.sp)
        }
        return
    }

    Column {
        AppleMusicProgressBar(
            valueProvider = progressValueProvider,
            max = maxValue,
            isDragging = isDragging,
            onDragStart = { if (durationKnown) isDragging = true },
            onValueChange = { if (durationKnown) dragValue = it },
            onCommit = {
                if (durationKnown) onSeek(dragValue.toLong())
                isDragging = false
            },
            onCancel = { isDragging = false },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SeekElapsedLabel(shownProvider, timeColor, style = timeStyle)
            Box(Modifier.weight(1f).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                if (!isDragging) centerLabel?.invoke()
            }
            SeekRemainingLabel(shownProvider, durationMs, durationKnown, timeColor, style = timeStyle)
        }
    }
}

@Composable
private fun SeekElapsedLabel(
    shownProvider: () -> Float,
    color: Color,
    style: TextStyle = TextStyle(fontFeatureSettings = "tnum"),
    fontSize: TextUnit = TextUnit.Unspecified,
) {
    val shownSec by remember(shownProvider) { derivedStateOf { (shownProvider().toLong().coerceAtLeast(0L)) / 1000L } }
    Text(
        text = formatTime(shownSec * 1000L),
        style = style,
        color = color,
        fontSize = fontSize,
        maxLines = 1,
    )
}

@Composable
private fun SeekRemainingLabel(
    shownProvider: () -> Float,
    durationMs: Long,
    durationKnown: Boolean,
    color: Color,
    style: TextStyle = TextStyle(fontFeatureSettings = "tnum"),
    fontSize: TextUnit = TextUnit.Unspecified,
) {
    val remSec by remember(shownProvider, durationMs, durationKnown) {
        derivedStateOf {
            if (!durationKnown) 0L else ((durationMs - shownProvider().toLong()).coerceAtLeast(0L)) / 1000L
        }
    }
    Text(
        text = "-${formatTime(remSec * 1000L)}",
        style = style,
        color = color,
        fontSize = fontSize,
        maxLines = 1,
    )
}

/** Contact lifts the handle; the existing drag detector owns progress and commits. */
@Composable
private fun AppleMusicProgressBar(
    valueProvider: () -> Float,
    max: Float,
    isDragging: Boolean,
    onDragStart: () -> Unit,
    onValueChange: (Float) -> Unit,
    onCommit: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progressHue = LocalPlaybackLight.current
    val progressInk = demoGlassForegroundColor(Color.White)
    val materialMode = LocalLiquidGlassMaterialMode.current
    val haptic = LocalHapticFeedback.current
    val safeMax = max.coerceAtLeast(1f)
    val latestValueProvider by rememberUpdatedState(valueProvider)
    val motion = LocalSongMotion.current
    var isTouched by remember { mutableStateOf(false) }
    val lifted = isTouched || isDragging
    val sliderParameters = LocalGlassConfiguration.current?.effective(GlassComponent.SLIDER)
    val stableLensParameters = remember(sliderParameters) {
        sliderParameters?.copy(
            // Clear optical lens: crisp refraction & rim specular rather than heavy frost.
            blurDp = sliderParameters.blurDp.coerceAtMost(2.5f),
            extraBlurMix = 0f,
            refractionDp = (sliderParameters.refractionDp * 1.15f).coerceAtLeast(36f),
            highlightIntensity = (sliderParameters.highlightIntensity * 1.15f).coerceAtMost(1.4f),
            cornerRadiusDp = 12f,
        )
    }
    var slotWidth by remember { mutableIntStateOf(0) }
    var slideSpeed by remember { mutableFloatStateOf(0f) }
    var boundaryPush by remember { mutableFloatStateOf(0f) }
    val sliderDensity = LocalDensity.current
    val grab = remember { SeekHandleGrabContact() }
    val handle = animateFloatAsState(
        targetValue = if (lifted) 1f else 0f,
        animationSpec = if (!motion.animationsEnabled) motion.direct() else spring(
            dampingRatio = if (lifted) 0.62f else 0.72f,
            stiffness = if (lifted) 440f else 360f,
            visibilityThreshold = 0.001f,
        ),
        label = "seekHandleLift",
    )
    val smoothSpeed = animateFloatAsState(
        targetValue = if (isDragging) slideSpeed else 0f,
        animationSpec = if (!motion.animationsEnabled) motion.direct() else spring(
            dampingRatio = 0.78f,
            stiffness = 340f,
        ),
        label = "seekHandleVelocity",
    )
    val smoothBoundary = animateFloatAsState(
        targetValue = if (isDragging) boundaryPush else 0f,
        animationSpec = if (!motion.animationsEnabled) motion.direct() else spring(
            dampingRatio = 0.65f,
            stiffness = 420f,
        ),
        label = "seekHandleBoundary",
    )
    val baseLensWidthDp = 40.dp
    val baseLensHeightDp = 24.dp
    val baseLensWidthPx = with(sliderDensity) { baseLensWidthDp.toPx() }
    val startDrag by rememberUpdatedState(onDragStart)
    val changeValue by rememberUpdatedState(onValueChange)
    val commit by rememberUpdatedState(onCommit)
    val cancel by rememberUpdatedState(onCancel)
    val latestSafeMax by rememberUpdatedState(safeMax)

    Box(
        modifier = modifier
            .height(28.dp)
            .onSizeChanged { slotWidth = it.width }
            .semantics {
                contentDescription = "播放进度"
                val quantizedMs = ((latestValueProvider().coerceIn(0f, safeMax) / 1000f).toInt() * 1000f).coerceIn(0f, safeMax)
                progressBarRangeInfo = ProgressBarRangeInfo(quantizedMs, 0f..safeMax)
                setProgress { next -> startDrag(); changeValue(next.coerceIn(0f, safeMax)); commit(); true }
            }
            .pointerInput(Unit) {
                // Feedback begins immediately at contact without blocking parent vertical swipe-to-dismiss.
                try {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                        isTouched = true
                        grab.begin(down.id.value, down.position, size.width, size.height)
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Final)
                            val primary = event.changes.firstOrNull { it.id == down.id }
                            val ended = primary == null || !primary.pressed ||
                                event.changes.count { it.pressed } > 1
                            val claimedMovement = primary != null && primary.isConsumed &&
                                primary.position != primary.previousPosition
                            if (ended || claimedMovement) break
                        } while (true)
                        isTouched = false
                        grab.clearContact()
                    }
                } finally { isTouched = false; grab.clearContact() }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { offset ->
                        if (size.width <= 0) return@detectTapGestures
                        val maxNow = latestSafeMax
                        val target = (offset.x / size.width * maxNow).coerceIn(0f, maxNow)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        startDrag()
                        changeValue(target)
                        commit()
                    },
                )
            }
            .pointerInput(Unit) {
                var grabbedPointer = Long.MIN_VALUE
                var pointerToLogicalX = 0f
                var lastLogicalX = 0f
                var previousDragTime = 0L
                var wasAtEdge = false
                var dragActive = false
                fun valueAt(x: Float): Float {
                    val maxNow = latestSafeMax
                    val rawX = x - pointerToLogicalX
                    val clamped = rawX.coerceIn(0f, size.width.toFloat())
                    val over = rawX - clamped
                    val edgeRatio = (abs(over) / (48f * sliderDensity.density)).coerceIn(0f, 1f)
                    boundaryPush = if (over != 0f) edgeRatio * kotlin.math.sign(over) else 0f
                    val atEdge = rawX <= 0f || rawX >= size.width.toFloat()
                    if (atEdge && !wasAtEdge) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    wasAtEdge = atEdge
                    val next = (clamped / size.width * maxNow).coerceIn(0f, maxNow)
                    lastLogicalX = next / maxNow * size.width
                    return next
                }
                try {
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragActive = true
                            slideSpeed = 0f
                            boundaryPush = 0f
                            wasAtEdge = false
                            previousDragTime = 0L
                            grabbedPointer = grab.pointerId
                            pointerToLogicalX = if (grab.hasContact) grab.pointerToLogicalX else 0f
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            startDrag()
                            changeValue(valueAt(offset.x))
                        },
                        onDragEnd = {
                            dragActive = false
                            slideSpeed = 0f; boundaryPush = 0f; wasAtEdge = false
                            grabbedPointer = Long.MIN_VALUE; pointerToLogicalX = 0f; lastLogicalX = 0f
                            commit()
                        },
                        onDragCancel = {
                            dragActive = false
                            slideSpeed = 0f; boundaryPush = 0f; wasAtEdge = false
                            grabbedPointer = Long.MIN_VALUE; pointerToLogicalX = 0f; lastLogicalX = 0f
                            cancel()
                        },
                    ) { change, _ ->
                        if (previousDragTime > 0L) {
                            val elapsed = (change.uptimeMillis - previousDragTime).coerceAtLeast(1L)
                            val measured = (change.position.x - change.previousPosition.x) / sliderDensity.density * 1000f / elapsed
                            slideSpeed += (measured - slideSpeed) * .36f
                        }
                        previousDragTime = change.uptimeMillis
                        change.consume()
                        if (grabbedPointer == Long.MIN_VALUE) {
                            grabbedPointer = change.id.value
                        } else if (change.id.value != grabbedPointer) {
                            pointerToLogicalX = change.previousPosition.x - lastLogicalX
                            grabbedPointer = change.id.value
                        }
                        changeValue(valueAt(change.position.x))
                    }
                } finally {
                    if (dragActive) {
                        dragActive = false
                        slideSpeed = 0f; boundaryPush = 0f; wasAtEdge = false
                        cancel()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val progressBrushCache = remember { PlaybackProgressBrushCache() }
        val fallbackLensCache = remember { SeekHandleLensBrushCache() }
        Canvas(Modifier.fillMaxWidth().height(28.dp)) {
            val fraction = (latestValueProvider() / safeMax).coerceIn(0f, 1f)
            val lift = handle.value.coerceIn(0f, 1.15f)
            val trackHeight = (5f + 3.5f * lift.coerceIn(0f, 1f)).dp.toPx()
            drawPlaybackProgress(fraction, progressHue, trackHeight, foregroundInk = progressInk, cache = progressBrushCache)
            if (stableLensParameters == null) drawSeekHandleLens(fraction, lift.coerceIn(0f, 1f), materialMode, grab, fallbackLensCache)
            else {
                grab.width = size.width; grab.height = size.height
                grab.logicalX = size.width * fraction
                grab.geometryReady = size.width > 0f && size.height > 0f
                grab.halfWidth = (baseLensWidthPx / 2f).coerceAtMost(size.width / 2f)
                grab.paintedCenterX = grab.logicalX.coerceIn(grab.halfWidth, (size.width - grab.halfWidth).coerceAtLeast(grab.halfWidth))
            }
        }
        val showDroplet by remember { derivedStateOf { handle.value > 0.002f } }
        if (stableLensParameters != null && slotWidth > 0 && showDroplet) {
            CompositionLocalProvider(LocalGlassComponent provides GlassComponent.SLIDER) {
                val dropletOverlayModifier = remember(progressHue, progressInk) {
                    Modifier.drawWithCache {
                        val radius = size.height * 0.5f
                        val strokePx = 0.9.dp.toPx()
                        val trackColors = listOf(
                            progressHue.copy(alpha = 0.42f),
                            progressInk.copy(alpha = 0.72f),
                        )
                        val specularBrush = Brush.verticalGradient(
                            0.0f to Color.White.copy(alpha = 0.48f),
                            0.26f to Color.White.copy(alpha = 0.14f),
                            0.55f to Color.Transparent,
                            0.84f to progressHue.copy(alpha = 0.10f),
                            1.0f to Color.White.copy(alpha = 0.24f),
                        )
                        val rimStrokeBrush = Brush.verticalGradient(
                            0.0f to Color.White.copy(alpha = 0.78f),
                            0.45f to Color.White.copy(alpha = 0.16f),
                            1.0f to Color.White.copy(alpha = 0.52f),
                        )
                        var cachedSplitBucket = -1
                        var cachedTrackBrush: Brush? = null
                        onDrawWithContent {
                            drawContent()
                            val clampedLift = handle.value.coerceIn(0f, 1f)
                            if (clampedLift <= 0.01f) return@onDrawWithContent
                            // Magnified refracted track inside the liquid droplet lens.
                            val lensTrackH = 10.5.dp.toPx() * (0.82f + 0.18f * clampedLift)
                            val trackTop = (size.height - lensTrackH) * 0.5f
                            val innerSplitX = (grab.logicalX - (grab.paintedCenterX - size.width * 0.5f))
                                .coerceIn(0f, size.width)
                            clipRect(0f, 0f, size.width, size.height) {
                                if (innerSplitX > 0.5f) {
                                    val splitBucket = kotlin.math.round(innerSplitX).toInt()
                                    val trackBrush = cachedTrackBrush?.takeIf { cachedSplitBucket == splitBucket }
                                        ?: Brush.horizontalGradient(trackColors, startX = 0f, endX = innerSplitX).also {
                                            cachedSplitBucket = splitBucket
                                            cachedTrackBrush = it
                                        }
                                    drawRoundRect(
                                        brush = trackBrush,
                                        topLeft = Offset(-radius * 0.4f, trackTop),
                                        size = Size(innerSplitX + radius * 0.4f, lensTrackH),
                                        cornerRadius = CornerRadius(lensTrackH * 0.5f, lensTrackH * 0.5f),
                                        alpha = clampedLift,
                                    )
                                }
                                if (innerSplitX < size.width - 0.5f) {
                                    drawRoundRect(
                                        color = progressInk.copy(alpha = 0.16f * clampedLift),
                                        topLeft = Offset(innerSplitX, trackTop),
                                        size = Size(size.width - innerSplitX + radius * 0.4f, lensTrackH),
                                        cornerRadius = CornerRadius(lensTrackH * 0.5f, lensTrackH * 0.5f),
                                    )
                                }
                            }
                            // Top specular crescent + bottom caustic tint for clear droplet optics.
                            drawRoundRect(
                                brush = specularBrush,
                                cornerRadius = CornerRadius(radius, radius),
                                alpha = clampedLift,
                            )
                            drawRoundRect(
                                brush = rimStrokeBrush,
                                topLeft = Offset(strokePx * 0.5f, strokePx * 0.5f),
                                size = Size(size.width - strokePx, size.height - strokePx),
                                cornerRadius = CornerRadius(radius - strokePx * 0.5f, radius - strokePx * 0.5f),
                                style = Stroke(strokePx),
                                alpha = clampedLift,
                            )
                        }
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .width(baseLensWidthDp)
                        .height(baseLensHeightDp)
                        .graphicsLayer {
                            val lift = handle.value.coerceAtLeast(0f)
                            val clampedLift = lift.coerceIn(0f, 1f)
                            val velStretch = if (motion.spatialMotionEnabled) {
                                (abs(smoothSpeed.value) * 0.00028f).coerceAtMost(0.24f) * clampedLift
                            } else 0f
                            val edgeSquish = if (motion.spatialMotionEnabled) {
                                abs(smoothBoundary.value) * 0.13f * clampedLift
                            } else 0f
                            val sx = (0.38f + 0.62f * lift) * (1f + velStretch - edgeSquish)
                            val sy = (0.34f + 0.66f * lift) / kotlin.math.sqrt(1f + velStretch) * (1f + edgeSquish * 0.65f)
                            val effectiveHalf = (baseLensWidthPx * sx * 0.5f).coerceAtMost(slotWidth * 0.5f)
                            val fraction = (latestValueProvider() / safeMax).coerceIn(0f, 1f)
                            val centerX = (slotWidth * fraction).coerceIn(
                                effectiveHalf,
                                (slotWidth - effectiveHalf).coerceAtLeast(effectiveHalf),
                            )
                            translationX = centerX - baseLensWidthPx * 0.5f + smoothBoundary.value * 2.5.dp.toPx() * clampedLift
                            scaleX = sx
                            scaleY = sy
                            alpha = (clampedLift * 1.25f).coerceIn(0f, 1f)
                        }
                        .drawWithContent {
                            if (handle.value > 0.001f) drawContent()
                        }
                        .demoLiquidGlass(CircleShape, stableLensParameters)
                        .then(dropletOverlayModifier),
                )
            }
        }
    }
}

/** Main-thread primitive receipt of the last Canvas geometry; no observable frame state. */
private class SeekHandleGrabContact {
    var width = 0f
    var height = 0f
    var logicalX = 0f
    var paintedCenterX = 0f
    var halfWidth = 0f
    var geometryReady = false
    var pointerId = Long.MIN_VALUE
    var pointerToLogicalX = 0f
    var hasContact = false
    fun begin(id: Long, point: Offset, currentWidth: Int, currentHeight: Int) {
        clearContact()
        if (!geometryReady || width != currentWidth.toFloat() || height != currentHeight.toFloat() ||
            !point.x.isFinite() || !point.y.isFinite() || point.y !in 0f..height ||
            abs(point.x - paintedCenterX) > halfWidth) return
        pointerId = id
        // Hit classification uses painted geometry; mapping preserves logicalValueAtDown
        // plus pointer delta, including the lens's endpoint paint clamp.
        pointerToLogicalX = point.x - logicalX
        hasContact = true
    }
    fun clearContact() { pointerId = Long.MIN_VALUE; pointerToLogicalX = 0f; hasContact = false }
}

private class SeekHandleLensBrushCache {
    private var heightBucket = -1
    private var reflectionBucket = -1
    lateinit var film: Brush
    lateinit var reflection: Brush
    lateinit var rim: Brush

    fun ensure(lensHeight: Float, reflectionFraction: Float) {
        val hBucket = kotlin.math.round(lensHeight * 2f).toInt()
        val rBucket = kotlin.math.round(reflectionFraction * 1000f).toInt()
        if (heightBucket == hBucket && reflectionBucket == rBucket) return
        heightBucket = hBucket
        reflectionBucket = rBucket
        film = Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = .07f),
                Color.White.copy(alpha = .018f),
                Color.Black.copy(alpha = .018f),
            ),
            startY = 0f,
            endY = lensHeight,
        )
        reflection = Brush.verticalGradient(
            0f to Color.White.copy(alpha = .14f),
            reflectionFraction * .22f to Color.White.copy(alpha = .035f),
            reflectionFraction to Color.Transparent,
            (1f - reflectionFraction) to Color.Transparent,
            (1f - reflectionFraction * .22f) to Color.White.copy(alpha = .024f),
            1f to Color.White.copy(alpha = .105f),
            startY = 0f,
            endY = lensHeight,
        )
        rim = Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = .52f),
                Color.White.copy(alpha = .08f),
                Color.Black.copy(alpha = .12f),
                Color.White.copy(alpha = .42f),
            ),
            startY = 0f,
            endY = lensHeight,
        )
    }
}

/** Local transparent thumb; the original track stays visible without another backdrop pass. */
private fun DrawScope.drawSeekHandleLens(
    fraction: Float,
    lift: Float,
    materialMode: PlayerMenuMaterialMode?,
    grab: SeekHandleGrabContact,
    brushCache: SeekHandleLensBrushCache,
) {
    grab.width = size.width
    grab.height = size.height
    grab.logicalX = size.width * fraction
    grab.geometryReady = size.width > 0f && size.height > 0f
    if (lift <= .001f) {
        // At neutral there is no painted thumb. Protect a DOWN near the fill endpoint
        // using the full lens's 15dp half-width; this does not draw an invisible entity.
        grab.paintedCenterX = grab.logicalX
        grab.halfWidth = 15.dp.toPx().coerceAtMost(size.width / 2f)
        return
    }

    // Keep the existing OFF (and unread/null mode) circle exactly, including its endpoint.
    if (materialMode == null || materialMode == PlayerMenuMaterialMode.OFF) {
        grab.paintedCenterX = grab.logicalX
        grab.halfWidth = 5.5.dp.toPx() * lift
        drawCircle(
            color = Color.White.copy(alpha = lift),
            radius = 5.5.dp.toPx() * lift,
            center = Offset(size.width * fraction, size.height / 2f),
        )
        return
    }

    if (size.width <= 0f || size.height <= 0f) return
    val lensWidth = (30.dp.toPx() * lift).coerceAtMost(size.width)
    val lensHeight = (18.dp.toPx() * lift).coerceAtMost(size.height)
    val halfWidth = lensWidth / 2f
    val halfHeight = lensHeight / 2f
    // Only painted geometry is clamped. The caller's fraction, pointer and seek value stay direct.
    val centerX = (size.width * fraction).coerceIn(halfWidth, size.width - halfWidth)
    grab.paintedCenterX = centerX
    grab.halfWidth = halfWidth
    val topLeft = Offset(centerX - halfWidth, size.height / 2f - halfHeight)
    val lensSize = Size(lensWidth, lensHeight)
    val reflectionDepth = minOf(4.5.dp.toPx(), lensHeight * .22f)
    val reflectionFraction = (reflectionDepth / lensHeight).coerceIn(.001f, .25f)
    brushCache.ensure(lensHeight, reflectionFraction)
    val rimWidth = (.8.dp.toPx() * lift).coerceAtMost(minOf(lensWidth, lensHeight) * .25f)
    val inset = rimWidth / 2f
    val innerRadius = (halfHeight - inset).coerceAtLeast(0f)

    translate(topLeft.x, topLeft.y) {
        // Both BASIC and LIGHT_REFRACTION share this local transparent film. The original track
        // remains below it and is never redrawn, sampled, displaced or replaced by an opaque fill.
        drawRoundRect(
            brush = brushCache.film,
            topLeft = Offset.Zero,
            size = lensSize,
            cornerRadius = CornerRadius(halfHeight, halfHeight),
            alpha = lift,
        )

        // Keep the paired reflections close to this small thumb's top/bottom shoulders.
        // This is local decoration: the existing track and grab geometry stay direct.
        drawRoundRect(
            brush = brushCache.reflection,
            topLeft = Offset.Zero,
            size = lensSize,
            cornerRadius = CornerRadius(halfHeight, halfHeight),
            alpha = lift,
        )

        // One thin rim, kept inside the lens so the 24dp vertical slot and narrow widths are safe.
        drawRoundRect(
            brush = brushCache.rim,
            topLeft = Offset(inset, inset),
            size = Size(lensWidth - rimWidth, lensHeight - rimWidth),
            cornerRadius = CornerRadius(innerRadius, innerRadius),
            style = Stroke(rimWidth),
            alpha = lift,
        )
    }
}
