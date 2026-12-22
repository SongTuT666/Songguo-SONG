package com.songguomusic.app.ui

import android.net.Uri
import android.os.SystemClock
import android.view.View
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.prefs.browsingBuiltinSource
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.components.chrome.*
import com.songguomusic.app.ui.motion.*
import com.songguomusic.app.ui.screens.catalog.LocalArtistPickerPlaybackOwner
import com.songguomusic.app.ui.screens.home.RootImmersiveEntryDecorationOverlay
import com.songguomusic.app.ui.screens.home.RootImmersiveEntryOverlay
import com.songguomusic.app.ui.screens.mine.HomeAccountsPopup
import com.songguomusic.app.ui.screens.mine.HomeAccountsSourceKey
import com.songguomusic.app.ui.screens.mine.MineViewModel
import com.songguomusic.app.ui.screens.player.ImmersivePlaybackCard
import com.songguomusic.app.ui.screens.player.NowPlayingScreen
import com.songguomusic.app.ui.screens.player.NowPlayingViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

@Composable
internal fun playerCoverPresentation(
    session: PlayerSurfaceSession?, uri: Uri?, hostSize: IntSize, hostOrigin: Offset,
): PlayerCoverPresentation? {
    val cover = session?.cover ?: return null
    val pixels = preparedPlayerCoverPixels(uri)
    val uriKey = uri?.toString()
    val active = remember(session, cover) {
        derivedStateOf {
            val p = session.progress
            p > 0f && p < 1f && cover.surfaceSourceInRoot != null && cover.surfaceTarget != null
        }
    }
    // Source, measured anchor and ownership switch together with composition; progress
    // remains live. Artwork and native-size controls share progress, not a scale transform.
    val activeNow = active.value
    val sourceNow = cover.surfaceSourceInRoot
    val targetNow = cover.nativeTarget
    val anchorNow = cover.surfaceTarget
    val wholePage = sourceNow != null && cover.surfaceTarget != null
    val awaitingDecision = !cover.surfaceDecisionMade
    val composedActive = remember(activeNow) { mutableStateOf(activeNow) }
    return remember(cover, pixels, uriKey, composedActive, sourceNow, targetNow, anchorNow, wholePage, awaitingDecision, hostOrigin, hostSize) {
        PlayerCoverPresentation(
            cover, uriKey, pixels, composedActive, { session.progress }, hostOrigin,
            renderInsideArtwork = false,
            parentOffset = {
                playerSurfaceBounds(
                    sourceNow?.translate(-hostOrigin) ?: session.source,
                    hostSize.width.toFloat(), hostSize.height.toFloat(), session.progress,
                ).topLeft
            },
            renderTarget = { targetNow }, renderSurfaceSource = { sourceNow },
            renderPageAnchor = { anchorNow },
            awaitingSurfaceDecision = awaitingDecision, artworkOnlyScaled = wholePage,
        )
    }
}

private data class BrowsingSourceSummary(
    val selection: String?,
    val label: String?,
    val avatarUrl: String?,
)

/**
 * Isolates all 7 account/source `collectAsStateWithLifecycle` subscriptions from `AppRootContent`
 * so background session refreshes / VIP checks / Kugou benefit ticks only recompose the
 * bottom dock account avatar and account popup description.
 */
@Composable
private fun rememberBrowsingSourceSummary(rootAccountViewModel: MineViewModel?): BrowsingSourceSummary {
    val selection = rootAccountViewModel?.browsingSourceSelection?.collectAsStateWithLifecycle()?.value?.selection
    val builtin = browsingBuiltinSource(selection)
    val plugin = rootAccountViewModel?.activePluginSource?.collectAsStateWithLifecycle()?.value
        ?.takeIf { selection == "plugin:${it.id}" }
    val label = builtin?.displayName ?: plugin?.name
    val avatarUrl = when (builtin) {
        MusicSource.NETEASE -> rootAccountViewModel?.neteaseSession?.collectAsStateWithLifecycle()?.value?.profile?.avatarUrl
        MusicSource.QQ -> rootAccountViewModel?.qqSession?.collectAsStateWithLifecycle()?.value
            ?.takeIf { it.loggedIn }?.avatarUrl
        MusicSource.KUGOU -> rootAccountViewModel?.kugouSession?.collectAsStateWithLifecycle()?.value
            ?.takeIf { it.loggedIn }?.avatarUrl
        MusicSource.QISHUI -> rootAccountViewModel?.qishuiSession?.collectAsStateWithLifecycle()?.value
            ?.takeIf { it.loggedIn }?.avatarUrl
        MusicSource.BODIAN -> rootAccountViewModel?.bodianSession?.collectAsStateWithLifecycle()?.value
            ?.takeIf { it.loggedIn }?.avatarUrl
        else -> plugin?.avatarUrl
    }
    return BrowsingSourceSummary(selection = selection, label = label, avatarUrl = avatarUrl)
}

/** Lightweight browsing source label collector (avoids subscribing to platform session/avatar flows). */
@Composable
private fun rememberBrowsingSourceLabel(rootAccountViewModel: MineViewModel?): String? {
    val selection = rootAccountViewModel?.browsingSourceSelection?.collectAsStateWithLifecycle()?.value?.selection
    val builtin = browsingBuiltinSource(selection)
    val plugin = rootAccountViewModel?.activePluginSource?.collectAsStateWithLifecycle()?.value
        ?.takeIf { selection == "plugin:${it.id}" }
    return builtin?.displayName ?: plugin?.name
}

/** Movable slot for `ImmersivePlaybackCard` shared between inline Immersive stage and sibling bar. */
@Composable
internal fun BoxScope.AppImmersivePlaybackBarSlot(
    immersiveOwner: String,
    linkedBar: Boolean,
    immersiveBarSlots: MutableMap<String, @Composable (@Composable () -> Unit) -> Unit>,
    immersiveCatalogBar: ImmersiveCatalogBarHandoff?,
    playerSessions: SnapshotStateMap<String, PlayerSurfaceSession>,
    immersiveCoverSources: SnapshotStateMap<String, PlayerCoverSource>,
    playerHostOrigins: SnapshotStateMap<String, Offset>,
    playerHostSize: IntSize,
    song: Song?,
    transportSongKey: String?,
    transportArtworkUri: String?,
    playerOwner: String,
    immersivePlayerVisible: Boolean,
    queueSurfacePresent: Boolean,
    queueInputOwner: String?,
    queueOwnsInput: Boolean,
    queueTrackMorph: QueueTrackMorph,
    immersivePlaybackViewModel: NowPlayingViewModel,
    immersivePlaybackBarLink: ImmersivePlaybackBarLink,
    immersiveSourceCardBounds: Rect?,
    onImmersiveSourceCardBoundsChange: (Rect) -> Unit,
    immersivePlayerHeight: Dp,
    immersivePlayerLift: Dp,
    onImmersivePlayerHeightChange: (Dp) -> Unit,
    playerLyricsSelected: Boolean,
    miniBarColor: Color,
    allEntries: List<NavBackStackEntry>,
    chromeView: View,
    surfaceSource: SurfaceSource,
    songPlayerOrigins: SongPlayerOrigins,
    appScope: CoroutineScope,
    onCancelPendingSongOpen: () -> Unit,
    closePlayerSession: (String) -> Unit,
    openQueueFromBar: (String, (() -> SurfaceAnchor?)?, Boolean) -> Unit,
    isCurrentOwner: (String?) -> Boolean,
    navigateTo: (String, String?, Boolean) -> Unit,
) {
    val motion = LocalSongMotion.current
    val slot = immersiveBarSlots.getOrPut(immersiveOwner) {
        movableContentOf<@Composable () -> Unit> { content -> content() }
    }
    slot {
        val catalogTransfer = immersiveCatalogBar?.takeIf { it.sourceOwner == immersiveOwner }
        val session = playerSessions[immersiveOwner]
        val holdingMiniGesture = session?.gestureOrigin == PlayerSurfaceGestureOrigin.MINI
        val coverPresentation = playerCoverPresentation(
            session, song?.albumArtUri,
            playerHostSize, playerHostOrigins[immersiveOwner] ?: Offset.Zero,
        )
        val awaitingCoverDecision = coverPresentation?.awaitingSurfaceDecision == true
        val sourceInteractive = immersivePlayerVisible && (session == null || holdingMiniGesture)
        val queueSourceKey = "immersive-queue:$immersiveOwner"
        val ownsQueueSource = if (queueSurfacePresent) queueInputOwner == immersiveOwner
        else immersiveOwner == playerOwner && immersivePlayerVisible
        CompositionLocalProvider(LocalQueueTrackMorph provides queueTrackMorph.takeIf { ownsQueueSource }) {
            ImmersivePlaybackCard(
                queueSourceKey = queueSourceKey,
                viewModel = immersivePlaybackViewModel,
                playbackBarLink = if (catalogTransfer?.ready == true) catalogTransfer.link
                else if (linkedBar) immersivePlaybackBarLink else null,
                active = immersivePlayerVisible && session == null,
                sharpArtworkHidden = shouldHideMiniPlayerSharpArtwork(coverPresentation, song?.albumArtUri?.toString()),
                onArtworkGeometry = { uri, bounds, rootSize, prepared ->
                    if (immersiveOwner == playerOwner)
                        immersiveCoverSources[immersiveOwner] = PlayerCoverSource(
                            immersiveOwner, uri?.toString(), bounds, rootSize, prepared,
                        )
                },
                onExpandDragStart = if (!queueOwnsInput) ({
                    onCancelPendingSongOpen()
                    songPlayerOrigins.cancelPending()
                    val dragging = playerSessions.getOrPut(immersiveOwner) {
                        val cover = usablePlayerCoverSource(
                            immersiveCoverSources[immersiveOwner], immersiveOwner,
                            song?.albumArtUri?.toString(),
                        )
                        PlayerSurfaceSession(immersiveSourceCardBounds, cover?.let(::PlayerCoverTransition))
                    }
                    dragging.beginDrag(PlayerSurfaceGestureOrigin.MINI)
                }) else null,
                onExpandDrag = { distance ->
                    playerSessions[immersiveOwner]?.takeIf { it.gestureOrigin == PlayerSurfaceGestureOrigin.MINI }
                        ?.drag(distance, chromeView.height * .72f)
                },
                onExpandDragEnd = { velocity, cancelled, threshold ->
                    playerSessions[immersiveOwner]?.takeIf { it.gestureOrigin == PlayerSurfaceGestureOrigin.MINI }?.let { dragging ->
                        dragging.endDragTarget(velocity, chromeView.height * .72f, cancelled, threshold)?.let { target ->
                            dragging.settle(appScope, target, motion) { closePlayerSession(immersiveOwner) }
                        }
                    }
                },
                playerGlassColor = miniBarColor,
                onOpenQueue = {
                    openQueueFromBar(
                        immersiveOwner,
                        { surfaceSource.returnAnchor(queueSourceKey) },
                        true,
                    )
                },
                onOpenPlayer = {
                    if (isCurrentOwner(immersiveOwner)) {
                        onCancelPendingSongOpen()
                        songPlayerOrigins.cancelPending()
                        navigateTo(Routes.PLAYER, immersiveOwner, false)
                    }
                },
                onHeightChanged = { measured ->
                    if (measured >= 96.dp && abs(measured.value - immersivePlayerHeight.value) >= 1f) {
                        onImmersivePlayerHeightChange(measured)
                    }
                },
                modifier = Modifier.paintOnlyRetiringScene {
                    allEntries.none { it.id == immersiveOwner } || catalogTransfer != null && !sourceInteractive
                }
                    .testTag("mini_player").align(Alignment.BottomCenter)
                    .navigationBarsPadding().padding(
                        start = PlaybackDockHorizontalPadding, end = PlaybackDockHorizontalPadding,
                        top = 8.dp, bottom = 14.dp + immersivePlayerLift,
                    )
                    .onGloballyPositioned { if (immersiveOwner == playerOwner) onImmersiveSourceCardBoundsChange(it.boundsInRoot()) }
                    .graphicsLayer {
                        alpha = if (awaitingCoverDecision) 1f else
                            immersiveCompactControlsAlpha(
                                if (session != null && !playerLyricsSelected &&
                                    motion.spatialMotionEnabled) {
                                    session.immersiveTransportPhase(
                                        transportSongKey, transportArtworkUri,
                                        playerHostSize, coverPresentation,
                                    )
                                } else session?.progress ?: 0f,
                            )
                    }
                    .sourceInputEnabled(sourceInteractive)
                    .then(if (!sourceInteractive) Modifier.clearAndSetSemantics { } else Modifier),
            )
        }
    }
}

/**
 * Isolated MiniPlayer slot: collects `miniPlayPauseShowsPause`, `positionMs`, `durationMs`,
 * and `favoriteFrame` locally so playback/progress/heart ticks never recompose `AppRootContent`.
 */
@Composable
internal fun AppMiniPlayerSlot(
    miniOwner: String,
    modifier: Modifier,
    sourceIndependent: Boolean,
    hostVisible: () -> Boolean,
    inheritChromeMaterial: Boolean,
    song: Song?,
    miniBarColor: Color,
    playerViewModel: PlayerViewModel,
    playerSessions: SnapshotStateMap<String, PlayerSurfaceSession>,
    miniCoverSources: SnapshotStateMap<String, PlayerCoverSource>,
    liveMiniCover: Array<PlayerCoverSource?>,
    playerHostOrigins: SnapshotStateMap<String, Offset>,
    playerHostSize: IntSize,
    playerOwner: String,
    homeMiniInputAvailable: Boolean,
    immersivePlayerVisible: Boolean,
    isTopLevelRoute: Boolean,
    linkedHomeImmersiveBar: Boolean,
    immersiveCatalogBar: ImmersiveCatalogBarHandoff?,
    catalogLocalMiniOwners: SnapshotStateMap<String, Boolean>,
    catalogPickerPageHandoffs: SnapshotStateMap<String, GlassDialogPageHandoff>,
    chromeScrollMotion: SongChromeScrollMotion,
    routeChromeMotion: SongChromeRouteMotion,
    immersivePlaybackBarLink: ImmersivePlaybackBarLink,
    homePlaybackBarAnchorRef: Array<SurfaceAnchor?>,
    homePlaybackArtworkRef: Array<Rect?>,
    miniQueueBarSourceRef: Array<Pair<String, SurfaceAnchor>?>,
    miniSourceCardBounds: Rect?,
    queueTrackMorph: QueueTrackMorph,
    queueSurfacePresent: Boolean,
    queueInputOwner: String?,
    queueOwnsInput: Boolean,
    reuseRootChromeMapping: () -> Boolean,
    chromeView: View,
    songPlayerOrigins: SongPlayerOrigins,
    appScope: CoroutineScope,
    onArtworkSettled: (Uri?) -> Unit,
    onCancelPendingSongOpen: () -> Unit,
    finishRetiringRootCard: () -> Unit,
    closePlayerSession: (String) -> Unit,
    openQueueFromBar: (String, (() -> SurfaceAnchor?)?, Boolean) -> Unit,
    isCurrentOwner: (String?) -> Boolean,
    navigateTo: (String, String?, Boolean) -> Unit,
) {
    val motion = LocalSongMotion.current
    val miniPlayPauseShowsPause = playerViewModel.miniPlayPauseShowsPause.collectAsStateWithLifecycle()
    val positionMs = playerViewModel.positionMs.collectAsStateWithLifecycle()
    val durationMs = playerViewModel.durationMs.collectAsStateWithLifecycle()
    val favoriteFrameState = playerViewModel.favoriteFrame.collectAsStateWithLifecycle()

    val miniSession = playerSessions[miniOwner]?.takeIf { it.present }
    val currentHostVisible by rememberUpdatedState(hostVisible)
    // Alpha keeps following every scene frame in its layer; text only observes visibility.
    val metadataMotionAllowed = remember(miniSession, sourceIndependent) {
        derivedStateOf(structuralEqualityPolicy()) {
            shouldAnimateMiniPlayerMetadata(
                sourceIndependent = sourceIndependent,
                hostVisible = currentHostVisible(),
                hasPresentSession = miniSession != null,
                fullProgress = miniSession?.progress ?: 0f,
                awaitingCover = miniSession?.cover?.surfaceDecisionMade == false,
                holdingMiniGesture = miniSession?.gestureOrigin == PlayerSurfaceGestureOrigin.MINI,
            )
        }
    }
    val coverPresentation = playerCoverPresentation(
        miniSession, song?.albumArtUri,
        playerHostSize, playerHostOrigins[miniOwner] ?: Offset.Zero,
    )
    val canUseMiniQueueBar = homeMiniInputAvailable && !immersivePlayerVisible &&
        miniOwner == playerOwner && !sourceIndependent
    val renderMiniBody: @Composable () -> Unit = {
        CompositionLocalProvider(
            LocalQueueTrackMorph provides queueTrackMorph.takeIf {
                canUseMiniQueueBar && (!queueSurfacePresent || queueInputOwner == miniOwner)
            },
        ) {
            val miniSong = song
            val miniFavorite = miniSong?.let { favoriteFrameState.value[it] }
            MiniPlayer(
                song = miniSong,
                isPlaying = miniPlayPauseShowsPause.value,
                isFavorite = miniFavorite?.liked,
                barColor = miniBarColor,
                progressProvider = { miniPlayerProgressFraction(positionMs.value, durationMs.value) },
                onClick = {
                    if (isCurrentOwner(miniOwner)) {
                        onCancelPendingSongOpen()
                        songPlayerOrigins.cancelPending()
                        navigateTo(Routes.PLAYER, miniOwner, false)
                    }
                },
                onTogglePlay = playerViewModel::toggleMiniPlayback,
                onToggleFavorite = {
                    if (miniSong != null && miniFavorite != null) playerViewModel.toggleFavorite(miniSong, miniFavorite, requireCurrent = true)
                },
                onOpenQueue = {
                    openQueueFromBar(
                        miniOwner,
                        if (canUseMiniQueueBar) ({
                            miniQueueBarSourceRef[0]?.takeIf { (owner, anchor) ->
                                owner == miniOwner && isCurrentOwner(owner) && anchor.visual?.available == true
                            }?.second
                        }) else null,
                        true,
                    )
                },
                onPrevious = playerViewModel::previous,
                onNext = playerViewModel::next,
                onArtworkSettled = { onArtworkSettled(song?.albumArtUri) },
                sharpArtworkHidden = shouldHideMiniPlayerSharpArtwork(coverPresentation, song?.albumArtUri?.toString()),
                onArtworkGeometry = { uri, bounds, rootSize, prepared ->
                    if (miniOwner == playerOwner) {
                        val measured = PlayerCoverSource(miniOwner, uri?.toString(), bounds, rootSize, prepared, artworkCornerDp = 9f)
                        miniCoverSources[miniOwner] = measured
                        if (!sourceIndependent && catalogLocalMiniOwners[miniOwner] != true &&
                            catalogPickerPageHandoffs[miniOwner] == null) liveMiniCover[0] = measured
                    }
                },
                onExpandDragStart = if (!queueOwnsInput) ({
                    finishRetiringRootCard()
                    onCancelPendingSongOpen()
                    songPlayerOrigins.cancelPending()
                    val session = playerSessions.getOrPut(miniOwner) {
                        val cover = usablePlayerCoverSource(miniCoverSources[miniOwner], miniOwner, song?.albumArtUri?.toString())
                        PlayerSurfaceSession(miniSourceCardBounds, cover?.let(::PlayerCoverTransition))
                    }
                    session.beginDrag(PlayerSurfaceGestureOrigin.MINI)
                }) else null,
                onExpandDrag = { distance ->
                    playerSessions[miniOwner]?.takeIf { it.gestureOrigin == PlayerSurfaceGestureOrigin.MINI }
                        ?.drag(distance, chromeView.height.coerceAtLeast(1) * .72f)
                },
                onExpandDragEnd = { velocity, cancelled, threshold ->
                    playerSessions[miniOwner]?.takeIf { it.gestureOrigin == PlayerSurfaceGestureOrigin.MINI }?.let { session ->
                        session.endDragTarget(velocity, chromeView.height.coerceAtLeast(1) * .72f, cancelled, threshold)?.let { target ->
                            session.settle(appScope, target, motion) { closePlayerSession(miniOwner) }
                        }
                    }
                },
                metadataMotionAllowed = { metadataMotionAllowed.value },
                referenceChrome = true,
                compactProgress = {
                    if (sourceIndependent) {
                        if (isTopLevelRoute || linkedHomeImmersiveBar) chromeScrollMotion.horizontalProgress else 0f
                    } else if (immersiveCatalogBar != null) 0f
                    else if (catalogLocalMiniOwners[miniOwner] == true || catalogPickerPageHandoffs[miniOwner] != null) 0f
                    else {
                        val scrollCompact = chromeScrollMotion.horizontalProgress
                        if (scrollCompact <= 0f) 0f else scrollCompact * routeChromeMotion.value()
                    }
                },
                onPlaybackBarAnchor = { anchor ->
                    if (!sourceIndependent && immersiveCatalogBar == null &&
                        (isTopLevelRoute || immersivePlayerVisible && linkedHomeImmersiveBar)) {
                        homePlaybackBarAnchorRef[0] = anchor
                        if (linkedHomeImmersiveBar) immersivePlaybackBarLink.updateHomeSource(anchor)
                    }
                    if (!sourceIndependent) immersiveCatalogBar?.takeIf {
                        it.destinationOwner != null && miniOwner != it.sourceOwner
                    }?.bindMini(anchor)
                },
                onPlaybackArtworkBounds = { bounds ->
                    if (!sourceIndependent && immersiveCatalogBar == null &&
                        (isTopLevelRoute || immersivePlayerVisible && linkedHomeImmersiveBar)) {
                        homePlaybackArtworkRef[0] = bounds
                        if (linkedHomeImmersiveBar) immersivePlaybackBarLink.updateHomeArtwork(bounds)
                    }
                    if (!sourceIndependent) immersiveCatalogBar?.takeIf {
                        it.destinationOwner != null && miniOwner != it.sourceOwner
                    }?.bindArtwork(bounds)
                },
                onQueueBarAnchor = if (canUseMiniQueueBar) {
                    { anchor -> if (isCurrentOwner(miniOwner)) miniQueueBarSourceRef[0] = miniOwner to anchor }
                } else null,
                modifier = modifier,
            )
        }
    }
    if (inheritChromeMaterial) {
        renderMiniBody()
    } else {
        ProvideSongChromePlaybackMaterial(
            source = LocalGlassBackgroundBackdrop.current,
            dark = !LocalGlassDarkInk.current, reducedMotion = !motion.animationsEnabled,
            reuseReadyMapping = reuseRootChromeMapping() && !sourceIndependent,
        ) {
            renderMiniBody()
        }
    }
}

/** Movable Full Player host shared between navigation underlay, floating foreground, and parked state. */
@Composable
internal fun AppFullPlayerSurface(
    owner: String,
    playerSessions: SnapshotStateMap<String, PlayerSurfaceSession>,
    playerSurfaceSlots: MutableMap<String, @Composable (@Composable () -> Unit) -> Unit>,
    playerSaveableState: SaveableStateHolder,
    playerHostOrigins: SnapshotStateMap<String, Offset>,
    playerHostSize: IntSize,
    onPlayerHostSizeChange: (IntSize) -> Unit,
    playerOwner: String,
    song: Song?,
    transportSongKey: String?,
    transportArtworkUri: String?,
    playerLyricsSelected: Boolean,
    onPlayerLyricsSelectedChange: (Boolean) -> Unit,
    playerViewModel: PlayerViewModel,
    navController: NavHostController,
    appScope: CoroutineScope,
    preparePlayerReturn: (String, PlayerSurfaceSession) -> Unit,
    closePlayerSession: (String) -> Unit,
    isCurrentOwner: (String?) -> Boolean,
    navigateBack: (String) -> Boolean,
    openImmersive: (Boolean, String?) -> Unit,
) {
    val motion = LocalSongMotion.current
    playerSessions[owner]?.let { session ->
        val surfaceSlot = playerSurfaceSlots.getOrPut(owner) {
            movableContentOf<@Composable () -> Unit> { currentContent -> currentContent() }
        }
        surfaceSlot {
            val coverPresentation = playerCoverPresentation(
                session, song?.albumArtUri,
                playerHostSize, playerHostOrigins[owner] ?: Offset.Zero,
            )
            val regrab = remember(session) { PlayerSurfaceRegrabState() }
            val regrabCoordinates = remember(session) { arrayOfNulls<LayoutCoordinates>(1) }
            val regrabMotion by rememberUpdatedState(motion)
            val latestPlayerHostSize by rememberUpdatedState(playerHostSize)
            val latestClosePlayerSession by rememberUpdatedState(closePlayerSession)
            val latestNavigateBack by rememberUpdatedState(navigateBack)
            val screenCorners = rememberSystemScreenCorners()
            val backPreview = rememberRoundedBackState(enabled = owner == playerOwner && !session.inputRetiring, resetRevision = session.backResetRevision) { releaseVelocity ->
                preparePlayerReturn(owner, session)
                session.inheritBackVelocity(releaseVelocity)
                session.settle(appScope, 0f, motion) {
                    closePlayerSession(owner)
                    if (navController.currentBackStackEntry?.destination?.route == Routes.PLAYER) navigateBack(owner)
                }
            }
            SideEffect { session.backPreviewFraction = backPreview.fraction }
            Box(
                Modifier.paintOnlyRetiringScene(
                    paintOnly = { session.inputRetiring },
                    retainedInputBounds = {
                        regrab.hitBounds(
                            coverPresentation?.takeIf {
                                owner == playerOwner && it.transition.artworkEnabled
                            }?.artworkGestureBounds(roundedBackScale(backPreview.fraction)),
                            SystemClock.uptimeMillis(),
                        )
                    },
                ).fillMaxSize().zIndex(10f).pointerInput(session) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        if (!session.inputRetiring) return@awaitEachGesture
                        // Catch DOWN in the recent visible sweep before a faster child layer
                        // moves beyond it. This observer owns only a retiring-cover regrab.
                        regrab.pointerActive = true
                        session.beginDrag(PlayerSurfaceGestureOrigin.FULL)
                        down.consume()
                        fun physical(position: Offset) = regrabCoordinates[0]?.takeIf { it.isAttached }
                            ?.localToRoot(position) ?: position
                        var previous = physical(down.position)
                        val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, previous) }
                        var total = Offset.Zero
                        var vertical = false
                        var rejected = false
                        var cancelled = false
                        var released = false
                        try {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.count { it.pressed } > 1) cancelled = true
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null) { cancelled = true; break }
                                if (!change.pressed && change.isConsumed) cancelled = true
                                val position = physical(change.position)
                                total += position - previous
                                previous = position
                                velocity.addPosition(change.uptimeMillis, position)
                                val established = abs(total.x) > viewConfiguration.touchSlop ||
                                    abs(total.y) > viewConfiguration.touchSlop
                                if (!vertical && !rejected && established) {
                                    vertical = abs(total.y) > abs(total.x)
                                    rejected = !vertical
                                }
                                if (established) change.consume()
                                if (vertical && !cancelled) session.drag(total.y, latestPlayerHostSize.height * .72f)
                                released = !change.pressed
                            } while (!released && !cancelled)
                        } finally {
                            val speed = if (released && vertical && !cancelled) velocity.calculateVelocity().y else 0f
                            session.endDragTarget(
                                speed, latestPlayerHostSize.height * .72f,
                                cancelled = cancelled || !released || !vertical,
                            )?.let { target ->
                                session.settle(appScope, target, regrabMotion) {
                                    latestClosePlayerSession(owner)
                                    if (navController.currentBackStackEntry?.destination?.route == Routes.PLAYER)
                                        latestNavigateBack(owner)
                                }
                            }
                            regrab.pointerActive = false
                        }
                    }
                }.onSizeChanged { onPlayerHostSizeChange(it) }
                    .onGloballyPositioned {
                        regrabCoordinates[0] = it
                        playerHostOrigins[owner] = it.positionInRoot()
                    }
                    .testTag("full_player_surface"),
            ) {
                // Block the retained source from both touch and accessibility. This layer
                // is removed with the session, including the zero-animation close path.
                Box(
                    Modifier.fillMaxSize().pointerInput(session) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    },
                )
                CompositionLocalProvider(
                    LocalPlayerCoverPresentation provides coverPresentation,
                    LocalPlayerCoverTargetReporter provides remember(session) { session::reportLatestCoverTarget },
                    LocalRetainedPlayerMenuHandoff provides session.moreMenuHandoff,
                ) {
                    Box(
                        Modifier.fillMaxSize()
                            .sourceInputEnabled(session.gestureOrigin != PlayerSurfaceGestureOrigin.MINI)
                            .roundedBackSurface(backPreview),
                    ) {
                        Box(
                            Modifier.fillMaxSize().graphicsLayer {
                                val p = session.progress
                                val scaled = coverPresentation?.takeIf { it.wholePageScaled }?.pagePose()
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = scaled?.scale ?: 1f
                                scaleY = scaled?.scale ?: 1f
                                if (scaled != null) {
                                    translationX = scaled.translation.x
                                    translationY = scaled.translation.y
                                    // Preserve Full's native outline as part of the scaled page. A
                                    // fixed physical Mini radius would curve into the small sharp image.
                                    shape = screenCorners
                                } else if (coverPresentation?.artworkOnlyScaled == true) {
                                    translationX = 0f
                                    translationY = 0f
                                    shape = screenCorners
                                } else {
                                    val bounds = playerSurfaceBounds(session.source, size.width, size.height, p)
                                    translationX = bounds.left
                                    translationY = bounds.top
                                    shape = PlayerSurfaceClip(bounds.width, bounds.height, screenCorners)
                                }
                                clip = true
                                alpha = if (coverPresentation?.awaitingSurfaceDecision == true) 0f
                                else if (coverPresentation?.active?.value == true) 1f
                                else if (session.cover?.source?.originToken != null) (p / .18f).coerceIn(0f, 1f)
                                else playerControlsReveal(p)
                            }.testTag("player_surface_content").semantics {
                                this[PlayerCoverProgressKey] = session.progress
                                this[PlayerCoverOriginKey] = when {
                                    session.cover == null -> "FALLBACK"
                                    session.cover?.source?.originToken != null -> "SONG"
                                    else -> "MINI"
                                }
                                session.cover?.let { cover ->
                                    this[PlayerCoverSourceBoundsKey] = cover.source.boundsInRoot
                                    cover.nativeTarget?.let { this[PlayerCoverTargetBoundsKey] = it.bounds }
                                    this[PlayerCoverDecisionKey] = "prepared=${cover.source.prepared};decision=${cover.surfaceDecisionMade};accepted=${cover.surfaceSourceInRoot != null};sourceRoot=${cover.source.rootSize};targetRoot=${cover.nativeTarget?.hostSize};joined=${cover.nativeTarget?.hasJoinedMirrors()};uriMatch=${cover.source.uri == song?.albumArtUri?.toString()}"
                                }
                                song?.albumArtUri?.let { this[PlayerCoverUriKey] = it.toString() }
                            },
                        ) {
                            if (coverPresentation?.active?.value == true &&
                                (coverPresentation.wholePageScaled || coverPresentation.artworkOnlyScaled)) {
                                // Reports transformed paint geometry without painting a duplicate image.
                                Box(
                                    Modifier.fillMaxSize().testTag("player_cover_transition").semantics {
                                        if (coverPresentation.renderTarget() != null) {
                                            coverPresentation.pagePose()?.let { this[PlayerCoverBoundsKey] = it.coverBounds }
                                        }
                                        this[PlayerCoverSourceBoundsKey] = coverPresentation.transition.source.boundsInRoot
                                            .translate(-coverPresentation.hostOrigin)
                                        coverPresentation.renderTarget()?.let { this[PlayerCoverTargetBoundsKey] = it.bounds }
                                        this[PlayerCoverProgressKey] = coverPresentation.progress()
                                        this[PlayerCoverOriginKey] = if (coverPresentation.transition.source.originToken != null) "SONG" else "MINI"
                                        coverPresentation.uri?.let { this[PlayerCoverUriKey] = it }
                                    },
                                )
                            }
                            com.songguomusic.app.ui.components.CapturePlayerPopupBackdrop(owner) { playerCapture ->
                                Box(Modifier.fillMaxSize().testTag("full_player_popup_backdrop_source").then(playerCapture)) {
                                    playerSaveableState.SaveableStateProvider(owner) {
                                        val sourceOwner = checkNotNull(LocalViewModelStoreOwner.current) as HasDefaultViewModelProviderFactory
                                        val sessionOwner = remember(session, sourceOwner) {
                                            PlayerSessionViewModelOwner(session, sourceOwner)
                                        }
                                        val immersiveSource = sourceOwner is NavBackStackEntry &&
                                            sourceOwner.id == owner && sourceOwner.destination.route == Routes.IMMERSIVE
                                        val immersiveLyricsFooter = immersiveSource && session.songLaunch == null &&
                                            motion.spatialMotionEnabled
                                        val footerDensity = LocalDensity.current
                                        // Match the vertical padding of ImmersivePlaybackCard's controls.
                                        val compactFooterInset = with(footerDensity) { 6.dp.roundToPx().toFloat() }
                                        val footerEasingBand = with(footerDensity) { 8.dp.toPx() }
                                        val observeTransport = if (immersiveSource && session.songLaunch == null &&
                                            motion.spatialMotionEnabled) {
                                            remember(session) { session::measureImmersiveTransportViewport }
                                        } else null
                                        val calibrateTransport = observeTransport != null && remember(session) {
                                            derivedStateOf {
                                                session.progress == 1f && session.stableProgress == 1f &&
                                                    session.targetProgress == 1f && session.gestureOrigin == null
                                            }
                                        }.value
                                        NowPlayingScreen(
                                            viewModel = hiltViewModel(sessionOwner),
                                            playerViewModel = playerViewModel,
                                            moreMenuOpenState = session.moreMenuOpen,
                                            initialLyricsSelected = playerLyricsSelected,
                                            onLyricsSelectedChange = onPlayerLyricsSelectedChange,
                                            canReverseDismissGesture = {
                                                session.present && session.progress > 0f &&
                                                    (session.progress < 1f || session.targetProgress < 1f)
                                            },
                                            onBack = {
                                                if (isCurrentOwner(owner)) {
                                                    preparePlayerReturn(owner, session)
                                                    session.settle(appScope, 0f, motion) {
                                                        closePlayerSession(owner)
                                                        if (navController.currentBackStackEntry?.destination?.route == Routes.PLAYER) navigateBack(owner)
                                                    }
                                                }
                                            },
                                            onOpenImmersive = { openImmersive(true, owner) },
                                            immersiveButtonScale = { session.immersiveButtonScale },
                                            calibrateImmersiveTransportViewport = calibrateTransport,
                                            observeImmersiveTransportViewport = observeTransport,
                                            immersiveControlsProgress = if (immersiveSource && coverPresentation?.artworkOnlyScaled == true)
                                                ({
                                                    if (!playerLyricsSelected && motion.spatialMotionEnabled)
                                                        session.immersiveTransportPhase(
                                                            transportSongKey, transportArtworkUri,
                                                            playerHostSize, coverPresentation,
                                                        )
                                                    else session.progress
                                                }) else null,
                                            immersiveLyricsFooterOffset = if (immersiveLyricsFooter) {
                                                { top, bottom, headerBottom ->
                                                    val source = session.source
                                                    if (!session.inputRetiring || coverPresentation?.artworkOnlyScaled == true ||
                                                        coverPresentation?.wholePageScaled == true ||
                                                        coverPresentation?.awaitingSurfaceDecision == true ||
                                                        coverPresentation?.active?.value == true ||
                                                        source == null || source.left < 0f || source.top < 0f ||
                                                        source.right > playerHostSize.width || source.bottom > playerHostSize.height ||
                                                        !(source.width > 0f && source.height > 0f)
                                                    ) Offset.Zero else {
                                                        val progress = session.progress
                                                        val y = immersiveLyricsFooterTranslation(
                                                            progress, source.height, top, bottom, headerBottom,
                                                            compactFooterInset, footerEasingBand,
                                                        )
                                                        // The parent clip narrows about its centre. Match that centre
                                                        // so the native controls do not drift or lose their right edge.
                                                        if (y == 0f) Offset.Zero else Offset(
                                                            (source.width - playerHostSize.width) * .5f * (1f - progress),
                                                            y,
                                                        )
                                                    }
                                                }
                                            } else null,
                                            onDismissDragStart = {
                                                if (!regrab.pointerActive && session.gestureOrigin != PlayerSurfaceGestureOrigin.MINI) {
                                                    preparePlayerReturn(owner, session)
                                                    session.beginDrag(PlayerSurfaceGestureOrigin.FULL)
                                                }
                                            },
                                            onDismissDrag = { distance ->
                                                if (!regrab.pointerActive && session.gestureOrigin == PlayerSurfaceGestureOrigin.FULL)
                                                    session.drag(distance, playerHostSize.height * .72f)
                                            },
                                            onDismissDragEnd = { velocity, cancelled ->
                                                session.takeIf { !regrab.pointerActive && it.gestureOrigin == PlayerSurfaceGestureOrigin.FULL }
                                                    ?.endDragTarget(velocity, playerHostSize.height * .72f, cancelled)?.let { target ->
                                                        session.settle(appScope, target, motion) {
                                                            closePlayerSession(owner)
                                                            if (navController.currentBackStackEntry?.destination?.route == Routes.PLAYER) navigateBack(owner)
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
            // Keep the same Canvas and screen origin through Full's movable host.
            // This carrier stays above Full and outside its sampled body, while
            // the owning navigation entry remains below the child artist page.
            PageMenuUnderlay(owner)
        }
    }
}

/** Isolated rim & immersive entry overlays so `topLevelPagerState.currentPage` changes don't recompose `AppRootContent`. */
@Composable
internal fun BoxScope.AppRootRimOverlays(
    isTopLevelRoute: Boolean,
    topLevelPagerState: PagerState,
    archivePagerExposedState: State<Boolean>,
    rootArchiveRim: RootArchiveSelectedRim?,
    rootHomeRim: RootArchiveSelectedRim?,
    rootImmersiveEntryOverlay: RootImmersiveEntryOverlay?,
) {
    if (rootArchiveRim != null && isTopLevelRoute && archivePagerExposedState.value)
        RootArchiveRimOverlay(rootArchiveRim, Modifier.matchParentSize())
    if (rootHomeRim != null && isTopLevelRoute && topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal)
        RootArchiveRimOverlay(rootHomeRim, Modifier.matchParentSize())
    if (rootImmersiveEntryOverlay != null && isTopLevelRoute && topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal)
        RootImmersiveEntryDecorationOverlay(rootImmersiveEntryOverlay, Modifier.matchParentSize())
}

/** Floating MiniPlayer + Bottom Navigation Dock (isolated from `AppRootContent`). */
@Composable
internal fun BoxScope.AppPlayerDockOverlay(
    rootEntry: NavBackStackEntry?,
    rootAccountViewModel: MineViewModel?,
    topLevelPagerState: PagerState,
    topLevelPagerDragged: State<Boolean>,
    archivePagerExposedState: State<Boolean>,
    rootHomeRim: RootArchiveSelectedRim?,
    rootArchiveRim: RootArchiveSelectedRim?,
    rootBodyBackdrop: CoverBackdrop?,
    buttonCardBackdrop: CoverBackdrop?,
    rootBodyActivity: RootBodyActivityTracker,
    rootCardHost: GlassDialogSiblingOverlayHost?,
    rootCardState: RootAccountSettingsState,
    rootWindowInfo: WindowInfo,
    rootSettingsOverviewIdle: MutableState<State<Boolean>?>,
    playerOwner: String,
    playerSession: PlayerSurfaceSession?,
    playerSessions: SnapshotStateMap<String, PlayerSurfaceSession>,
    playerTransitionVisible: Boolean,
    playerOwnsInput: Boolean,
    legacyPlayerPresenceState: State<Float>,
    catalogOwnsPlaybackBar: Boolean,
    catalogLocalMiniOwners: SnapshotStateMap<String, Boolean>,
    catalogPickerPageHandoffs: SnapshotStateMap<String, GlassDialogPageHandoff>,
    showMiniPlayer: Boolean,
    immersiveCatalogBar: ImmersiveCatalogBarHandoff?,
    immersiveRouteVisible: Boolean,
    immersiveReturnKey: String,
    immersiveScenePresence: State<Float>,
    immersiveOwnsBottom: Boolean,
    linkedHomeImmersiveBar: Boolean,
    homeBarUncovered: Boolean,
    immersivePlaybackBarLink: ImmersivePlaybackBarLink,
    homeMiniInputAvailable: Boolean,
    isTopLevelRoute: Boolean,
    rootDirectDraw: Boolean,
    rootInputReady: Boolean,
    homeModuleTrayVisible: Boolean,
    widgetStudioCurrent: Boolean,
    widgetStudioVisible: Boolean,
    homeSearchActive: Boolean,
    librarySearchActive: Boolean,
    accountOwnsInput: Boolean,
    rootAccountsVisible: Boolean,
    settingsPopupVisible: Boolean,
    queueOwnsInput: Boolean,
    queueOwnsInputNow: State<() -> Boolean>,
    chromeScrollMotion: SongChromeScrollMotion,
    routeChromeMotion: SongChromeRouteMotion,
    routeChromeInputHidden: Boolean,
    miniPlayerBottomPadding: Dp,
    song: Song?,
    publishedMiniOwner: Array<String?>,
    liveMiniCover: Array<PlayerCoverSource?>,
    miniCoverSources: SnapshotStateMap<String, PlayerCoverSource>,
    accountHaloPhase: AccountHaloPhase,
    dockAccountHaloOpacity: () -> Float,
    reuseRootChromeMapping: () -> Boolean,
    onMiniSourceCardBoundsChange: (Rect) -> Unit,
    showTopLevelPage: (Int, Boolean) -> Unit,
    openRootAccounts: () -> Unit,
    miniPlayerContent: @Composable (String, Modifier, Boolean, () -> Boolean, Boolean) -> Unit,
) {
    val motion = LocalSongMotion.current
    val holdingMiniGesture = playerSession?.gestureOrigin == PlayerSurfaceGestureOrigin.MINI
    val awaitingMiniCover = playerSession?.cover?.surfaceDecisionMade == false
    val localCatalogMini = catalogOwnsPlaybackBar &&
        immersiveCatalogBar == null &&
        (catalogLocalMiniOwners[playerOwner] == true || catalogPickerPageHandoffs[playerOwner] != null)
    // Let the dock recede as the Home tray rises from the bottom of the same window.
    val homeTrayChrome = animateFloatAsState(
        if (homeModuleTrayVisible) 0f else 1f,
        motion.micro(durationMillis = if (homeModuleTrayVisible) 125 else 150),
        label = "homeTrayBottomChrome",
    )
    val paintHomeTrayChrome by remember(homeTrayChrome) { derivedStateOf { homeTrayChrome.value > .001f } }
    val renderGlobalMini = paintHomeTrayChrome && !localCatalogMini &&
        (showMiniPlayer || immersiveCatalogBar != null) && LocalArtistPickerPlaybackOwner.current != playerOwner
    if (rootEntry != null || renderGlobalMini) {
        IsolatedAppRootScope {
            val inheritedChromeTransform = LocalGlassTransformObserver.current
            val latestChromeTransformRead by rememberUpdatedState<() -> Unit> {
                inheritedChromeTransform?.invoke()
                playerSession?.progress
                rootEntry?.let { playerSessions[it.id]?.takeIf { session -> session.present }?.progress }
                legacyPlayerPresenceState.value
                immersiveScenePresence.value
                if (linkedHomeImmersiveBar) immersivePlaybackBarLink.progress()
                routeChromeMotion.value()
                homeTrayChrome.value
                chromeScrollMotion.horizontalProgress
                chromeScrollMotion.verticalProgress
                topLevelPagerState.currentPage
                topLevelPagerState.currentPageOffsetFraction
            }
            val rootChromeTransformObserver = remember { { latestChromeTransformRead() } }
            CompositionLocalProvider(
                LocalGlassBackgroundBackdrop provides rootBodyBackdrop,
                LocalGlassTransformObserver provides rootChromeTransformObserver,
            ) {
                ProvideSongChromePlaybackMaterial(
                    source = rootBodyBackdrop, dark = !LocalGlassDarkInk.current,
                    reducedMotion = !motion.animationsEnabled,
                    archiveRimSampling = when {
                        !isTopLevelRoute -> null
                        topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal -> rootHomeRim
                        archivePagerExposedState.value -> rootArchiveRim
                        else -> null
                    },
                    reuseReadyMapping = reuseRootChromeMapping() && !rootBodyActivity.isBusy,
                ) {
                    if (renderGlobalMini && (immersiveCatalogBar != null || shouldRenderHomeBarDuringImmersive(immersiveRouteVisible, immersiveReturnKey == "immersive:player", homeBarUncovered || linkedHomeImmersiveBar))) {
                        // A persistent Mini can switch owner without another layout pass.
                        // Publish once on owner transfer; independent/page-local sources keep their reports.
                        SideEffect {
                            if (publishedMiniOwner[0] != playerOwner || miniCoverSources[playerOwner] == null) {
                                publishedMiniOwner[0] = playerOwner
                                liveMiniCover[0]?.takeIf { it.uri == song?.albumArtUri?.toString() }?.let { measured ->
                                    miniCoverSources[playerOwner] = measured.copy(owner = playerOwner)
                                }
                            }
                        }
                        miniPlayerContent(
                            playerOwner,
                            Modifier
                                .testTag(if (immersiveRouteVisible) "home_mini_player_transition" else "mini_player")
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .songChromeMiniPlacement(
                                    chromeScrollMotion, isTopLevelRoute || linkedHomeImmersiveBar,
                                    PlaybackDockHorizontalPadding, miniPlayerBottomPadding,
                                    rootDockProgress = {
                                        when {
                                            immersiveCatalogBar != null -> 0f
                                            widgetStudioVisible -> 1f
                                            else -> routeChromeMotion.value()
                                        }
                                    },
                                )
                                .then(if (isTopLevelRoute) Modifier.songChromeInteractionHold(chromeScrollMotion) else Modifier)
                                .onGloballyPositioned { onMiniSourceCardBoundsChange(it.boundsInRoot()) }
                                .graphicsLayer {
                                    // Share the scene's actual travel, including gesture cancellation;
                                    // never remove/reinsert the Home bar at the route boundary.
                                    val t = (immersiveScenePresence.value / MiniPlayerImmersiveFadeEnd).coerceIn(0f, 1f)
                                    val covered = if (linkedHomeImmersiveBar || immersiveCatalogBar != null) 0f else t * t * (3f - 2f * t)
                                    // The shared shell owns source pixels through its return handoff.
                                    val widgetStudioFade = if (widgetStudioVisible) {
                                        chromeSmoothPhase(routeChromeMotion.value().coerceIn(0f, 1f), .04f, .82f)
                                    } else 1f
                                    val trayChrome = homeTrayChrome.value.coerceIn(0f, 1f) * widgetStudioFade
                                    alpha = if (immersiveOwnsBottom) 0f else trayChrome * (1f - covered) * (if (awaitingMiniCover) 1f else
                                        1f - playerControlsReveal(playerSession?.progress ?: 0f))
                                    translationY = (covered + 1f - trayChrome) * 12.dp.toPx()
                                }
                                .drawWithContent {
                                    val t = (immersiveScenePresence.value / MiniPlayerImmersiveFadeEnd).coerceIn(0f, 1f)
                                    val covered = if (linkedHomeImmersiveBar || immersiveCatalogBar != null) 0f else t * t * (3f - 2f * t)
                                    // When Home's Mini has finished morphing into ImmersivePlaybackCard (p == 1),
                                    // skip recording/blurring the concealed Home Mini until return begins (p < 1).
                                    val linkedSettled = linkedHomeImmersiveBar && immersiveCatalogBar == null &&
                                        immersivePlaybackBarLink.progress() >= 0.999f &&
                                        immersiveScenePresence.value >= 0.999f && !playerTransitionVisible
                                    val widgetStudioFade = if (widgetStudioVisible) {
                                        chromeSmoothPhase(routeChromeMotion.value().coerceIn(0f, 1f), .04f, .82f)
                                    } else 1f
                                    val trayChrome = homeTrayChrome.value.coerceIn(0f, 1f) * widgetStudioFade
                                    val visibleAlpha = if (immersiveOwnsBottom || linkedSettled) 0f else trayChrome * (1f - covered) * (if (awaitingMiniCover) 1f else
                                        1f - playerControlsReveal(playerSession?.progress ?: 0f))
                                    if (visibleAlpha > 0.001f) drawContent()
                                }
                                .sourceInputEnabled(!homeModuleTrayVisible && !widgetStudioCurrent && !homeSearchActive && !librarySearchActive && (!playerOwnsInput || holdingMiniGesture) && homeMiniInputAvailable)
                                .then(if (homeModuleTrayVisible || widgetStudioCurrent || homeSearchActive || librarySearchActive || playerOwnsInput || !homeMiniInputAvailable) Modifier.clearAndSetSemantics { } else Modifier),
                            false,
                            { !homeModuleTrayVisible && !widgetStudioCurrent && !immersiveOwnsBottom && !playerOwnsInput && immersiveScenePresence.value < MiniPlayerImmersiveFadeEnd },
                            true,
                        )
                    }
                    if (rootEntry != null && paintHomeTrayChrome) {
                        val chromeOwner = "root-chrome:${rootEntry.id}"
                        key(chromeOwner) {
                            CompositionLocalProvider(
                                LocalSurfaceOwner provides chromeOwner,
                                LocalCoverBackdrop provides rootBodyBackdrop,
                                LocalPopupCoverBackdrop provides rootBodyBackdrop,
                            ) {
                                IsolatedAppRootScope {
                                    val browsingSource = rememberBrowsingSourceSummary(rootAccountViewModel)
                                    SongChromeBottomNavigation(
                                        selected = SongChromeDestination.entries[topLevelPagerState.currentPage.coerceIn(SongChromeDestination.entries.indices)],
                                        selectionIsSettled = !topLevelPagerState.isScrollInProgress,
                                        pagePosition = { topLevelPagerState.currentPage + topLevelPagerState.currentPageOffsetFraction },
                                        pageDragged = { topLevelPagerDragged.value },
                                        followPageSelection = true,
                                        onSelect = { showTopLevelPage(it.ordinal, true) },
                                        collapse = {
                                            val scrollCompact = chromeScrollMotion.horizontalProgress
                                            if (scrollCompact == 1f) 1f else 1f - (1f - scrollCompact) * routeChromeMotion.value()
                                        },
                                        verticalCollapse = {
                                            val scrollCompact = chromeScrollMotion.verticalProgress
                                            if (scrollCompact == 1f) 1f else 1f - (1f - scrollCompact) * routeChromeMotion.value()
                                        },
                                        onReveal = { if (!homeSearchActive && !librarySearchActive && !queueOwnsInputNow.value()) chromeScrollMotion.reveal() },
                                        onInteractionStart = { if (!homeSearchActive && !librarySearchActive && !queueOwnsInputNow.value()) chromeScrollMotion.hold() },
                                        onInteractionEnd = { if (!rootCardState.present) chromeScrollMotion.releaseHold() },
                                        onAccountCenter = { openRootAccounts() },
                                        activeSourceSelection = browsingSource.selection,
                                        activeSourceLabel = browsingSource.label,
                                        activeSourceAvatarUrl = browsingSource.avatarUrl,
                                        accountSourceKeys = listOf(HomeAccountsSourceKey),
                                        accountHaloPhase = accountHaloPhase,
                                        accountHaloOpacity = dockAccountHaloOpacity,
                                        accountHaloOnCarrier = rootCardHost != null,
                                        boundedAccountHalo = {
                                            val settings = SongChromeDestination.Settings.ordinal
                                            val current = topLevelPagerState.currentPage
                                            val dockEndpoint = if (chromeScrollMotion.compactTarget) 1f else 0f
                                            rootDirectDraw && rootInputReady && rootWindowInfo.isWindowFocused &&
                                                current == topLevelPagerState.settledPage &&
                                                current == topLevelPagerState.targetPage &&
                                                topLevelPagerState.currentPageOffsetFraction == 0f &&
                                                !topLevelPagerState.isScrollInProgress && !topLevelPagerDragged.value &&
                                                (current != settings || rootSettingsOverviewIdle.value?.value == true) &&
                                                song != null &&
                                                !settingsPopupVisible && !playerTransitionVisible && !accountOwnsInput && !rootCardState.present &&
                                                !homeSearchActive && !librarySearchActive && !homeModuleTrayVisible &&
                                                buttonCardBackdrop == null && dockAccountHaloOpacity() == 1f &&
                                                motion.spatialMotionEnabled && motion.animationsEnabled &&
                                                homeTrayChrome.value == 1f && !widgetStudioVisible && routeChromeMotion.value() == 1f &&
                                                chromeScrollMotion.horizontalProgress == dockEndpoint &&
                                                chromeScrollMotion.verticalProgress == dockEndpoint
                                        },
                                        // Keep search-retiring targets attached; callbacks recheck the live lease.
                                        enabled = !homeModuleTrayVisible && !homeSearchActive && !librarySearchActive && isTopLevelRoute && !playerOwnsInput && !(if (rootCardHost != null) accountOwnsInput else rootAccountsVisible),
                                        modifier = Modifier.then(if (homeModuleTrayVisible || queueOwnsInput || homeSearchActive || librarySearchActive) Modifier.clearAndSetSemantics { } else Modifier)
                                            .align(Alignment.BottomCenter).navigationBarsPadding()
                                            .paintOnlyRetiringScene { homeModuleTrayVisible || homeSearchActive || librarySearchActive || !rootInputReady || playerOwnsInput || routeChromeInputHidden }
                                            .padding(horizontal = PlaybackDockHorizontalPadding, vertical = 10.dp)
                                            .graphicsLayer {
                                                // Follow the actual interruptible Full→Mini pose, so the
                                                // glass rises from below instead of being inserted at the end.
                                                val frame = songChromePlayerReturnFrame(
                                                    maxOf(
                                                        playerSession?.progress ?: legacyPlayerPresenceState.value,
                                                        rootEntry.let { playerSessions[it.id]?.takeIf { session -> session.present }?.progress } ?: 0f,
                                                        if (immersiveRouteVisible && immersiveReturnKey == "immersive:home")
                                                            if (linkedHomeImmersiveBar) immersivePlaybackBarLink.progress()
                                                            else immersiveScenePresence.value
                                                        else 0f,
                                                    ),
                                                    motion.spatialMotionEnabled,
                                                )
                                                val rootPresence = routeChromeMotion.value().coerceIn(0f, 1f)
                                                val merge = 1f - rootPresence
                                                val dockLift = (SongChromeExpandedDockHeight + SongChromeExpandedMiniGap).toPx() *
                                                    (1f - chromeScrollMotion.verticalProgress.coerceIn(0f, 1f))
                                                val dedicatedImmersive = immersiveRouteVisible && immersiveReturnKey == "immersive:player"
                                                val trayChrome = homeTrayChrome.value.coerceIn(0f, 1f)
                                                alpha = if (immersiveOwnsBottom || dedicatedImmersive) 0f else
                                                    trayChrome * frame.alpha * chromeSmoothPhase(rootPresence, .04f, .82f)
                                                translationY = frame.offsetFraction * 88.dp.toPx() - dockLift * rootPresence * merge +
                                                    (1f - trayChrome) * 12.dp.toPx()
                                                transformOrigin = TransformOrigin(.5f, 1f)
                                                scaleX = frame.scaleX * (.94f + .06f * rootPresence)
                                                scaleY = frame.scaleY * (.90f + .10f * rootPresence)
                                            }
                                            .drawWithContent {
                                                val frame = songChromePlayerReturnFrame(
                                                    maxOf(
                                                        playerSession?.progress ?: legacyPlayerPresenceState.value,
                                                        rootEntry.let { playerSessions[it.id]?.takeIf { session -> session.present }?.progress } ?: 0f,
                                                        if (immersiveRouteVisible && immersiveReturnKey == "immersive:home")
                                                            if (linkedHomeImmersiveBar) immersivePlaybackBarLink.progress()
                                                            else immersiveScenePresence.value
                                                        else 0f,
                                                    ),
                                                    motion.spatialMotionEnabled,
                                                )
                                                val rootPresence = routeChromeMotion.value().coerceIn(0f, 1f)
                                                val dedicatedImmersive = immersiveRouteVisible && immersiveReturnKey == "immersive:player"
                                                val trayChrome = homeTrayChrome.value.coerceIn(0f, 1f)
                                                val visibleAlpha = if (immersiveOwnsBottom || dedicatedImmersive) 0f else
                                                    trayChrome * frame.alpha * chromeSmoothPhase(rootPresence, .04f, .82f)
                                                if (visibleAlpha > 0.001f) drawContent()
                                            }.then(if (playerOwnsInput || !isTopLevelRoute) Modifier.clearAndSetSemantics { } else Modifier),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Isolated floating queue overlay: collects `queue`, `currentQueuePosition`, `isPlaying`,
 * `miniPlayPauseShowsPause`, and `favoriteFrame` ONLY while `queueMounted == true` so queue
 * mutations and playback ticks never recompose `AppRootContent`.
 */
@Composable
internal fun BoxScope.AppQueueOverlayHost(
    queueBackDispatcherOwner: OnBackPressedDispatcherOwner,
    queueNavigationEventDispatcherOwner: NavigationEventDispatcherOwner,
    playerViewModel: PlayerViewModel,
    navController: NavHostController,
    chromeView: View,
    song: Song?,
    miniBarColor: Color,
    showQueue: Boolean,
    onShowQueueChange: (Boolean) -> Unit,
    showMiniPlayer: Boolean,
    queueOwnsInput: Boolean,
    queueOwnsInputNow: State<() -> Boolean>,
    queueInputOwner: String?,
    queueBarMorphActive: Boolean,
    queuePreserveSourceCorners: Boolean,
    queueSourceReturnPending: Boolean,
    onQueueSourceReturnPendingChange: (Boolean) -> Unit,
    queueDrawStart: SurfaceDrawStart?,
    queueSourcePoint: Offset?,
    queueSourceAnchor: SurfaceAnchor?,
    queueAnchorTarget: (() -> SurfaceAnchor?)?,
    queueButtonAnchor: SurfaceAnchor?,
    queueButtonReturnTarget: (() -> SurfaceAnchor?)?,
    queueProgressReader: MutableState<() -> Float>,
    queueTrackMorph: QueueTrackMorph,
    onQueueSurfacePresentChange: (Boolean) -> Unit,
    onQueueSurfaceBoundsChange: (Rect) -> Unit,
    catalogOwnsPlaybackBar: Boolean,
    miniPlayerBottomPadding: Dp,
    immersivePlayerVisible: Boolean,
    immersivePlayerExtra: Dp,
    buttonCardBackdrop: CoverBackdrop?,
    immersiveStageBackdrops: SnapshotStateMap<String, CoverBackdrop>,
    rootBodyBackdrop: CoverBackdrop?,
    playerOwnsInput: Boolean,
    accountOwnsInput: Boolean,
    homeSearchActive: Boolean,
    librarySearchActive: Boolean,
) {
    val motion = LocalSongMotion.current
    // Keep WhileSubscribed(5_000L) queue position & favorite frame flows continuously warm
    // without reading `.value` in this outer scope (zero recompositions while closed), so
    // `hasCurrentRow`, frame-1 LazyColumn scroll position, and Immersive->Queue hearts are immediate.
    val currentQueuePositionState = playerViewModel.currentQueuePosition.collectAsStateWithLifecycle()
    val favoriteFrameState = playerViewModel.favoriteFrame.collectAsStateWithLifecycle()
    val liveShowQueue by rememberUpdatedState(showQueue)
    val liveQueueSourceAnchor by rememberUpdatedState(queueSourceAnchor)
    val liveQueueAnchorTarget by rememberUpdatedState(queueAnchorTarget)
    val liveQueueDrawStart by rememberUpdatedState(queueDrawStart)
    // Floating queue, Full and Root cards share this actual drawing parent.
    // Keep the queue's original native Back owner; the surrounding navigation
    // preview must not attenuate its already-reduced Back progress twice.
    CompositionLocalProvider(
        LocalOnBackPressedDispatcherOwner provides queueBackDispatcherOwner,
        LocalNavigationEventDispatcherOwner provides queueNavigationEventDispatcherOwner,
    ) {
        // Keep the settled queue layout while its Home shell grows from the whole Mini.
        LaunchedEffect(queueDrawStart, showQueue, song?.stableKey) {
            val draw = queueDrawStart
            if (showQueue && draw != null && !queueTrackMorph.sharedTransitionDecided()) {
                val hasCurrentRow = queueBarMorphActive && song != null &&
                    playerViewModel.queue.value.getOrNull(currentQueuePositionState.value)?.platformRowKey() == song.platformRowKey()
                val ready = withTimeoutOrNull(250L) {
                    draw.await()
                    if (hasCurrentRow) snapshotFlow { queueTrackMorph.readyForSharedTransition() }.first { it }
                    hasCurrentRow
                } == true
                if (liveShowQueue && liveQueueDrawStart === draw) {
                    if (!draw.hasDrawn) draw.markDrawn()
                    queueTrackMorph.commitSharedTransition(ready && queueTrackMorph.readyForSharedTransition())
                }
            }
        }
        val queueMotion = rememberQueueReturnMotion(
            targetVisible = queueBarAnimationTarget(
                showQueue, showMiniPlayer,
                queueDrawStart?.hasDrawn?.let { it && queueTrackMorph.sharedTransitionDecided() },
            ),
            backEnabled = queueOwnsInput && showMiniPlayer,
            onBackCommitted = { onShowQueueChange(false) },
            referenceCard = queueBarMorphActive,
        )
        val readQueueProgress = remember(queueMotion) { { queueMotion.value } }
        val queueDensity = LocalDensity.current
        val queueReferenceExpansion = if (queueBarMorphActive && motion.spatialMotionEnabled) {
            remember(queueDensity.density, queuePreserveSourceCorners) {
                ButtonGlassExpansion(
                    progress = { queueProgressReader.value() },
                    anchor = { if (liveShowQueue) liveQueueSourceAnchor else liveQueueAnchorTarget?.invoke() ?: liveQueueSourceAnchor },
                    markDrawn = { liveQueueDrawStart?.markDrawn() },
                    radius = with(queueDensity) { 26.dp.toPx() },
                    density = queueDensity.density,
                    profile = ButtonGlassExpansionProfile.PLAYBACK_BAR,
                    expandedElevationDp = 12f,
                    preserveSourceCorners = queuePreserveSourceCorners,
                    elasticCapsule = true,
                    elasticBottomDocked = true,
                    alignCarrierToOutline = true,
                )
            }
        } else null
        val queueMounted = showQueue || queueSourceReturnPending || queueMotion.present
        LaunchedEffect(showQueue, queueMotion.settledClosed, queueReferenceExpansion) {
            if (showQueue) {
                queueReferenceExpansion?.reclaimSource()
            } else if (queueMotion.settledClosed) {
                queueReferenceExpansion?.finishSourceReturn()
                onQueueSourceReturnPendingChange(false)
            }
        }
        SideEffect {
            onQueueSurfacePresentChange(queueMounted)
            queueProgressReader.value = readQueueProgress
            queueTrackMorph.expansion = queueReferenceExpansion.takeIf { queueMounted }
        }
        if (queueMounted) {
            val queueBarBottomPadding = if (queueReferenceExpansion != null) {
                val location = IntArray(2)
                chromeView.getLocationOnScreen(location)
                val sourceBottom = (queueAnchorTarget?.invoke() ?: queueSourceAnchor)?.bounds?.bottom
                    ?: (chromeView.height + location[1]).toFloat()
                with(queueDensity) {
                    (chromeView.height + location[1] - sourceBottom).coerceAtLeast(0f).toDp()
                }
            } else null
            Box(
                modifier = Modifier
                    .paintOnlyRetiringScene(paintOnly = { !queueOwnsInputNow.value() })
                    .testTag("mini_player_queue")
                    .align(Alignment.BottomCenter)
                    .then(if (queueReferenceExpansion == null) Modifier.navigationBarsPadding() else Modifier)
                    .padding(
                        start = PlaybackDockHorizontalPadding,
                        end = PlaybackDockHorizontalPadding,
                        bottom = queueBarBottomPadding ?: ((if (catalogOwnsPlaybackBar) miniPlayerBottomPaddingTargetDp().dp
                        else miniPlayerBottomPadding) + MINI_PLAYER_QUEUE_ANCHOR_GAP_DP.dp +
                            if (immersivePlayerVisible) immersivePlayerExtra else 0.dp),
                    )
                    .onGloballyPositioned {
                        onQueueSurfaceBoundsChange(it.boundsInRoot())
                        val destination = Rect(it.localToScreen(Offset.Zero), Size(it.size.width.toFloat(), it.size.height.toFloat()))
                        queueReferenceExpansion?.updateDestination(destination)
                        queueTrackMorph.destination = destination
                    }
                    .then(
                        queueReferenceExpansion?.motionModifier(trackSource = false) ?: Modifier.sourceSurfaceMotion(
                            { queueMotion.clampedValue }, source = queueSourcePoint,
                            anchor = if (showQueue) queueSourceAnchor else queueAnchorTarget?.invoke(), cornerRadius = 26.dp,
                            exitToBottom = !showQueue && queueSourceAnchor != null && queueAnchorTarget?.invoke() == null,
                            fallbackOrigin = TransformOrigin(.94f, 1.08f),
                            sourceRole = if (queueBarMorphActive) SurfaceSourceRole.COEXIST else SurfaceSourceRole.AUTO,
                            preserveCoexistingSource = queueBarMorphActive,
                            coexistingSurfaceAlpha = if (queueBarMorphActive) ::queueBarSurfaceAlpha else null,
                            drawStart = queueDrawStart,
                        ),
                    )
                    .sourceInputEnabled(
                        queueOwnsInput && queueDrawStart?.hasDrawn != false &&
                            queueTrackMorph.sharedTransitionDecided(),
                    ),
            ) {
                val queueBackdrop = buttonCardBackdrop ?: immersiveStageBackdrops[queueInputOwner] ?: rootBodyBackdrop
                CompositionLocalProvider(
                    LocalGlassReveal provides { queueMotion.clampedValue },
                    LocalGlassBackgroundBackdrop provides queueBackdrop,
                    LocalCoverBackdrop provides queueBackdrop,
                    LocalPopupCoverBackdrop provides queueBackdrop,
                    LocalQueueTrackMorph provides queueTrackMorph.takeIf { queueReferenceExpansion != null },
                ) {
                    val queue by playerViewModel.queue.collectAsStateWithLifecycle()
                    val currentIndex = currentQueuePositionState.value
                    val isPlaying by playerViewModel.isPlaying.collectAsStateWithLifecycle()
                    val playbackControlShowsPause by playerViewModel.miniPlayPauseShowsPause.collectAsStateWithLifecycle()
                    val currentFavoriteFrame = favoriteFrameState.value
                    AnchoredQueueCard(
                        queue = queue,
                        currentIndex = currentIndex,
                        isPlaying = isPlaying,
                        playbackControlShowsPause = playbackControlShowsPause,
                        barColor = miniBarColor,
                        favoriteKeys = currentFavoriteFrame.known,
                        onPauseToggle = playerViewModel::togglePlayAt,
                        onToggleFavorite = { track -> currentFavoriteFrame[track]?.let { playerViewModel.toggleFavorite(track, it) } },
                        onRemove = { playerViewModel.removeAt(it) },
                        onMove = playerViewModel::moveAt,
                        onDismiss = { onShowQueueChange(false) },
                        referenceExpansion = queueReferenceExpansion,
                    )
                }
            }

            // While the retiring sheet crosses its opener, the original list button can
            // re-grab the same seekable transition instead of waiting behind its clip.
            if (queueBarMorphActive && (!showQueue || queueDrawStart?.hasDrawn == false ||
                    !queueTrackMorph.sharedTransitionDecided()) &&
                motion.spatialMotionEnabled) {
                SourceSurfaceReopenTarget(
                    enabled = queueInputOwner == navController.currentBackStackEntry?.id &&
                        !playerOwnsInput && !accountOwnsInput &&
                        !homeSearchActive && !librarySearchActive,
                    sourceAnchor = { queueButtonReturnTarget?.invoke() ?: queueButtonAnchor },
                    movingCardBounds = { Rect.Zero },
                    onReopen = {
                        queueReferenceExpansion?.reclaimSource()
                        onQueueSourceReturnPendingChange(true)
                        onShowQueueChange(!showQueue)
                    },
                    contentDescription = "重新展开播放列表",
                    testTag = "home_queue_reopen_target",
                    sharedReopenOwner = true,
                )
            }
        }
    }
}

/** Isolated root account popup host (reads `browsingSourceName` locally instead of in `AppRootContent`). */
@Composable
internal fun AppAccountPopupHost(
    rootAccountViewModel: MineViewModel?,
    rootCardHost: GlassDialogSiblingOverlayHost?,
    rootCardState: RootAccountSettingsState,
    surfaceSource: SurfaceSource,
    buttonCardBackdrop: CoverBackdrop?,
    rootBodyBackdrop: CoverBackdrop?,
    miniBarColor: Color,
    eligible: Boolean,
    rootAccountsVisible: Boolean,
    isTopLevelRoute: Boolean,
    sourceLoginRequest: String?,
    accountHaloPhase: AccountHaloPhase,
    onSelect: () -> Unit,
    onCardClosed: () -> Unit,
    onLegacyDismiss: () -> Unit,
    onLoginRequestConsumed: () -> Unit,
    onLegacyPanelChanged: (GlassPanelMotion?) -> Unit,
) {
    rootAccountViewModel?.let { accountModel ->
        val accountBackdrop = buttonCardBackdrop ?: rootBodyBackdrop
        CompositionLocalProvider(
            LocalCoverBackdrop provides accountBackdrop,
            LocalPopupCoverBackdrop provides accountBackdrop,
            LocalGlassBackgroundBackdrop provides accountBackdrop,
        ) {
            if (rootCardHost != null) {
                val browsingSourceLabel = rememberBrowsingSourceLabel(accountModel)
                RootAccountSettingsCardHost(
                    state = rootCardState,
                    host = rootCardHost,
                    glassColor = miniBarColor,
                    sourceAnchor = { surfaceSource.returnAnchor(HomeAccountsSourceKey) },
                    eligible = eligible,
                    onSelect = { onSelect() },
                    onClosed = onCardClosed,
                    accountContent = {
                        HomeAccountsPopup(
                            visible = true, viewModel = accountModel,
                            playbackGlassColor = miniBarColor,
                            horizontalPadding = PlaybackDockHorizontalPadding,
                            loginRequestKey = sourceLoginRequest,
                            onLoginRequestConsumed = onLoginRequestConsumed,
                            onDismiss = { rootCardState.close() },
                            onSettingsDuringClose = { false },
                            onSettingsTransferFinished = { _, _ -> },
                        )
                    },
                    settingsContent = {},
                    sourceTargets = listOf(RootCardTarget.ACCOUNT),
                    accountDescription = browsingSourceLabel?.let { "音源，当前 $it" } ?: "切换音源并登录",
                    accountHaloPhase = accountHaloPhase,
                )
            } else HomeAccountsPopup(
                visible = rootAccountsVisible && isTopLevelRoute, viewModel = accountModel,
                playbackGlassColor = miniBarColor,
                horizontalPadding = PlaybackDockHorizontalPadding,
                onDismiss = onLegacyDismiss,
                loginRequestKey = sourceLoginRequest,
                onLoginRequestConsumed = onLoginRequestConsumed,
                onSettingsDuringClose = { false },
                onSettingsTransferFinished = { _, _ -> },
                onLegacyPanelChanged = onLegacyPanelChanged,
            )
        }
    }
}
