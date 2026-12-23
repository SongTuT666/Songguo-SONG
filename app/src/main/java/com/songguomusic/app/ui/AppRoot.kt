package com.songguomusic.app.ui

import android.net.Uri
import android.os.Build
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSavedStateRegistryOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.catalog.isPublicPlaylistResult
import com.songguomusic.app.followDisplayRefreshRate
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.components.chrome.*
import com.songguomusic.app.ui.glass.GlassTuningViewModel
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.motion.*
import com.songguomusic.app.ui.screens.catalog.CatalogNavigationHost
import com.songguomusic.app.ui.screens.catalog.CatalogRoutes
import com.songguomusic.app.ui.screens.catalog.LocalArtistPickerPlaybackOwner
import com.songguomusic.app.ui.screens.home.LocalRootImmersiveEntryOverlay
import com.songguomusic.app.ui.screens.home.RetainedDailyCdSceneHost
import com.songguomusic.app.ui.screens.home.RootImmersiveEntryOverlay
import com.songguomusic.app.ui.screens.home.observeRootImmersiveEntryTouch
import com.songguomusic.app.ui.screens.immersive.ImmersiveViewModel
import com.songguomusic.app.ui.screens.mine.HomeAccountsSourceKey
import com.songguomusic.app.ui.screens.mine.MineViewModel
import com.songguomusic.app.ui.screens.player.NowPlayingViewModel
import com.songguomusic.app.ui.screens.playlist.CoverPreviewOverlayHost
import com.songguomusic.app.ui.screens.playlist.LocalCoverPreviewOverlayHost
import com.songguomusic.app.ui.screens.search.SearchViewModel
import com.songguomusic.app.ui.screens.search.searchResultKey
import com.songguomusic.app.update.UpdateViewModel
import com.songguomusic.app.visual.emily.RememberNextStagePrewarm
import com.songguomusic.app.visual.emily.RememberStageCurvePrewarm
import com.songguomusic.app.visual.emily.RetainedEmilySceneHost
import com.songguomusic.app.widget.WidgetLaunchRouter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun AppRoot(
    measureHomeStartup: Boolean = true,
    motionSettingsReady: Boolean = true,
    widgetLaunchRouter: WidgetLaunchRouter? = null,
) {
    // The saved material configuration remains the rendering source after removal of its editor UI.
    val glassViewModel: GlassTuningViewModel = hiltViewModel()
    val glassState by glassViewModel.state.collectAsStateWithLifecycle()
    val surfaceSource = remember { SurfaceSource() }
    var settingsPopupVisible by rememberSaveable { mutableStateOf(false) }
    CompositionLocalProvider(
        LocalGlassConfiguration provides glassState.configuration,
        LocalSurfaceSource provides surfaceSource,
    ) {
        GlassMaterialTheme {
            ProvideSharedDecorativeClock {
                Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    RetainedDailyCdSceneHost {
                        RetainedEmilySceneHost {
                            AppRootContent(
                                measureHomeStartup = measureHomeStartup,
                                motionSettingsReady = motionSettingsReady,
                                surfaceSource = surfaceSource,
                                settingsPopupVisible = settingsPopupVisible,
                                onSettingsVisibilityChanged = { settingsPopupVisible = it },
                                widgetLaunchRouter = widgetLaunchRouter,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Isolated foreground AI Stage prewarm host: silently prewarms native C++/NEON AI Stage curve
 * and 4-band beat data on any foreground tab without exposing `isPlaying` to `AppRootContent`.
 */
@Composable
private fun AppStagePrewarmHost(
    isPlayingState: State<Boolean>,
    song: Song?,
    sessionMetadataReady: Boolean,
    appForegroundStarted: Boolean,
    immersiveRouteVisible: Boolean,
) {
    val isPlaying = isPlayingState.value
    RememberStageCurvePrewarm(
        song = song,
        active = sessionMetadataReady && appForegroundStarted && isPlaying && !immersiveRouteVisible,
        immediate = false,
    )
    RememberNextStagePrewarm(
        active = sessionMetadataReady && appForegroundStarted && isPlaying,
    )
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
private fun AppRootContent(
    measureHomeStartup: Boolean,
    motionSettingsReady: Boolean,
    surfaceSource: SurfaceSource,
    settingsPopupVisible: Boolean,
    onSettingsVisibilityChanged: (Boolean) -> Unit,
    widgetLaunchRouter: WidgetLaunchRouter? = null,
) {
    val motion = LocalSongMotion.current
    val navController = rememberNavController()
    val queueBackDispatcherOwner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
    val queueNavigationEventDispatcherOwner = checkNotNull(LocalNavigationEventDispatcherOwner.current)
    val appScope = rememberCoroutineScope()
    val archiveRetention = remember(appScope) { RootArchiveRetention(appScope) }
    val topLevelPagerState = rememberPagerState(initialPage = 0) { SongChromeDestination.entries.size }
    val topLevelPagerDragged = topLevelPagerState.interactionSource.collectIsDraggedAsState()
    val archiveWasComposed = remember(topLevelPagerState) { mutableStateOf(false) }
    val rootScrollAtTop = remember { mutableStateMapOf(0 to true, 1 to true, 2 to true, 3 to true) }
    val chromeSceneSerial = remember { mutableLongStateOf(0L) }
    val chromeSceneRevision = remember(topLevelPagerState) {
        derivedStateOf {
            (chromeSceneSerial.longValue shl 32) xor
                (topLevelPagerState.currentPage.toLong() shl 60) xor
                (topLevelPagerState.currentPageOffsetFraction.toRawBits().toLong() and 0xffffffffL)
        }
    }
    val chromeScrollMotion = rememberSongChromeScrollMotion(
        resetKey = topLevelPagerState.settledPage,
        atTop = { rootScrollAtTop[topLevelPagerState.settledPage] != false },
        reducedMotion = !motion.animationsEnabled,
        onSceneMotion = { chromeSceneSerial.longValue++ },
    )
    val pagerTapRecovery = remember { PagerTapRecoveryController() }
    val pagerPageRequests = remember { RootPagerPageRequestCoordinator() }
    DisposableEffect(pagerPageRequests) { onDispose { pagerPageRequests.interrupt() } }
    val rootCardHost = rememberGlassDialogSiblingOverlayHost()?.takeIf {
        Build.VERSION.SDK_INT >= 33 && it.canAttach()
    }
    val rootCardState = rememberRootAccountSettingsState()
    val homeBackdropExposedState = remember(topLevelPagerState) {
        derivedStateOf(structuralEqualityPolicy()) {
            isPagerPageExposed(
                page = 0,
                currentPage = topLevelPagerState.currentPage,
                targetPage = topLevelPagerState.targetPage,
                currentPageOffsetFraction = topLevelPagerState.currentPageOffsetFraction,
            )
        }
    }
    val libraryPagerExposedState = remember(topLevelPagerState) {
        derivedStateOf(structuralEqualityPolicy()) {
            isPagerPageExposed(
                page = 1,
                currentPage = topLevelPagerState.currentPage,
                targetPage = topLevelPagerState.targetPage,
                currentPageOffsetFraction = topLevelPagerState.currentPageOffsetFraction,
            )
        }
    }
    val archivePagerExposedState = remember(topLevelPagerState) {
        derivedStateOf(structuralEqualityPolicy()) {
            isPagerPageExposed(
                2, topLevelPagerState.currentPage, topLevelPagerState.targetPage,
                topLevelPagerState.currentPageOffsetFraction,
            )
        }
    }
    val immersiveViewModel: ImmersiveViewModel = hiltViewModel()
    val immersivePlaybackViewModel: NowPlayingViewModel = hiltViewModel()
    val immersiveSaveableState = rememberSaveableStateHolder()
    var immersiveOrigin by remember { mutableStateOf<Offset?>(null) }
    var immersiveOriginAnchor by remember { mutableStateOf<SurfaceAnchor?>(null) }
    var immersivePlayerOpener by remember { mutableStateOf<Pair<String, PlayerSurfaceSession>?>(null) }
    val immersivePlaybackBarLink = remember { ImmersivePlaybackBarLink() }
    // Only an inline stage bar needs a dedicated stage-only producer. The
    // external Home-linked bar already samples Root's chrome-free scene.
    val immersiveStageBackdrops = remember { mutableStateMapOf<String, CoverBackdrop>() }
    val homePlaybackBarAnchorRef = remember { arrayOfNulls<SurfaceAnchor>(1) }
    val homePlaybackArtworkRef = remember { arrayOfNulls<Rect>(1) }
    // A covered entry is recomposed when it returns. Its opener belongs to that
    // actual entry, never to the last catalog click made in a child destination.
    val catalogOriginAnchors = remember { mutableStateMapOf<String, SurfaceAnchor?>() }
    val catalogOriginPages = remember { mutableStateMapOf<String, Int>() }
    // Full and picker sources retain their existing page-local Mini handoff.
    val catalogLocalMiniOwners = remember { mutableStateMapOf<String, Boolean>() }
    val catalogSongReturnTargets = remember { mutableStateMapOf<String, () -> SurfaceAnchor?>() }
    val catalogReturnPlaylistOwners = remember { mutableStateMapOf<String, String>() }
    val catalogMenuHandoffs = remember { mutableStateMapOf<String, SurfaceHandoff>() }
    val catalogPickerPageHandoffs = remember { mutableStateMapOf<String, GlassDialogPageHandoff>() }
    var immersiveCatalogBar by remember { mutableStateOf<ImmersiveCatalogBarHandoff?>(null) }
    val immersiveBarSlots = remember { mutableMapOf<String, @Composable (@Composable () -> Unit) -> Unit>() }
    LaunchedEffect(immersiveCatalogBar) {
        val transfer = immersiveCatalogBar ?: return@LaunchedEffect
        val prepared = withTimeoutOrNull(600) {
            snapshotFlow { transfer.ready }.first { it }
        } == true
        // Missing live geometry must not keep a real catalog page waiting forever.
        if (!prepared && immersiveCatalogBar === transfer) immersiveCatalogBar = null
    }
    var immersiveReturnKey by rememberSaveable { mutableStateOf("immersive:home") }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val visibleEntries by navController.visibleEntries.collectAsStateWithLifecycle()
    val allEntries by navController.currentBackStack.collectAsStateWithLifecycle()
    LaunchedEffect(allEntries, visibleEntries) {
        val retainedOwners = (allEntries + visibleEntries).map { it.id }.toSet()
        immersiveCatalogBar?.let { transfer ->
            if (transfer.sourceOwner !in retainedOwners || transfer.destinationOwner?.let { it !in retainedOwners } == true)
                immersiveCatalogBar = null
        }
        immersiveBarSlots.keys.filter { it !in retainedOwners }.toList().forEach(immersiveBarSlots::remove)
        immersiveStageBackdrops.keys.filter { it !in retainedOwners }.forEach(immersiveStageBackdrops::remove)
        catalogPickerPageHandoffs.keys.filter { it !in retainedOwners }.forEach(catalogPickerPageHandoffs::remove)
        catalogOriginAnchors.keys.filter { it !in retainedOwners }.forEach(catalogOriginAnchors::remove)
        catalogOriginPages.keys.filter { it !in retainedOwners }.forEach(catalogOriginPages::remove)
        catalogLocalMiniOwners.keys.filter { it !in retainedOwners }.forEach(catalogLocalMiniOwners::remove)
        catalogSongReturnTargets.keys.filter { it !in retainedOwners }.forEach(catalogSongReturnTargets::remove)
        catalogReturnPlaylistOwners.keys.filter { it !in retainedOwners }.forEach(catalogReturnPlaylistOwners::remove)
        catalogMenuHandoffs.keys.filter { it !in retainedOwners }.forEach { owner ->
            val handoff = catalogMenuHandoffs.remove(owner)
            if (handoff?.retainForReturn == true && !handoff.completed &&
                navController.currentBackStackEntry?.id == handoff.retainedOwner) handoff.finishReturn()
            else handoff?.complete()
        }
    }
    val pageBackGesture = remember { PageBackGesture() }
    val rootEntry = allEntries.firstOrNull { it.destination.route == Routes.ROOT }
    val rootLifecycleState = rootEntry?.lifecycle?.currentStateAsState()?.value
    val rootProjectionVisible = remember { mutableStateMapOf<String, Boolean>() }
    // A canceled predictive preview can leave a CREATED Root in visibleEntries after its
    // actual projection disappears. Record only for a live visible projection, a STARTED
    // prepared entry, or an active local mid-entry predictive-back preview.
    val rootInNavigation = rootEntry == null || rootProjectionVisible[rootEntry.id] == true ||
        rootLifecycleState?.isAtLeast(Lifecycle.State.STARTED) == true ||
        pageBackGesture.localPreviewActive
    val rootBodyState = rememberSaveableStateHolder()
    val rootBodyOwners = remember { mutableSetOf<String>() }
    val rootSceneLayer = rememberGraphicsLayer()
    val rootSceneFrames = remember(rootSceneLayer) { RecordedSceneFrames() }
    val currentRoute = backStackEntry?.destination?.route
    val committedImmersiveReturnToRoot = rootEntry != null && backStackEntry?.id == rootEntry.id &&
        currentRoute == Routes.ROOT &&
        rootLifecycleState?.isAtLeast(Lifecycle.State.STARTED) == true &&
        visibleEntries.any { it.destination.route == Routes.IMMERSIVE && allEntries.none { live -> live.id == it.id } } &&
        visibleEntries.filter { it.id != rootEntry.id }.all { retiring ->
            retiring.destination.route == Routes.IMMERSIVE && allEntries.none { it.id == retiring.id }
        }
    val committedDailyReturnToRoot = rootEntry != null && backStackEntry?.id == rootEntry.id &&
        currentRoute == Routes.ROOT &&
        rootLifecycleState?.isAtLeast(Lifecycle.State.STARTED) == true &&
        visibleEntries.any {
            it.destination.route in DailyRecommendationPageRoutes &&
                allEntries.none { live -> live.id == it.id }
        } &&
        visibleEntries.filter { it.id != rootEntry.id }.all { retiring ->
            retiring.destination.route in DailyRecommendationPageRoutes &&
                allEntries.none { it.id == retiring.id }
        }
    val committedOrdinaryReturnToRoot = rootEntry != null && backStackEntry?.id == rootEntry.id &&
        currentRoute == Routes.ROOT &&
        rootLifecycleState?.isAtLeast(Lifecycle.State.STARTED) == true &&
        visibleEntries.any { it.id != rootEntry.id && allEntries.none { live -> live.id == it.id } } &&
        visibleEntries.filter { it.id != rootEntry.id }.all { retiring ->
            retiring.destination.route != Routes.PLAYER && retiring.destination.route != Routes.IMMERSIVE &&
                allEntries.none { it.id == retiring.id }
        }
    val committedPageReturnToRoot = committedImmersiveReturnToRoot || committedDailyReturnToRoot ||
        committedOrdinaryReturnToRoot
    val rootInputReady = rootEntry != null && backStackEntry?.id == rootEntry.id &&
        currentRoute == Routes.ROOT && (rootLifecycleState == Lifecycle.State.RESUMED ||
            committedPageReturnToRoot)
    val rootDirectDraw = rootEntry != null && currentRoute == Routes.ROOT &&
        rootLifecycleState == Lifecycle.State.RESUMED &&
        visibleEntries.none { it.id != rootEntry.id }
    val playerSessions = rememberSaveable(
        saver = listSaver(
            save = { sessions: SnapshotStateMap<String, PlayerSurfaceSession> -> sessions.keys.toList() },
            restore = { keys ->
                mutableStateMapOf<String, PlayerSurfaceSession>().apply {
                    keys.forEach { key ->
                        put(
                            key,
                            PlayerSurfaceSession(null).apply {
                                finish(beginSettle(), 1f) { }
                            },
                        )
                    }
                }
            },
        ),
    ) { mutableStateMapOf<String, PlayerSurfaceSession>() }
    val playerSaveableState = rememberSaveableStateHolder()
    // A Full changes drawing parents when its owner becomes the retained source of a
    // catalog page. Keep its remembered artwork/measurements through that same-frame move.
    val playerSurfaceSlots = remember {
        mutableMapOf<String, @Composable (@Composable () -> Unit) -> Unit>()
    }
    // Count actual composed navigation projections; the visible-entry flow can
    // lag them when a source is prepared for predictive or committed Back.
    val navigationPlayerHosts = remember { mutableStateMapOf<String, Int>() }
    val songPlayerOrigins = remember { SongPlayerOrigins() }
    var pendingSongPlayerOpen by remember { mutableStateOf<SongPlayerLaunch?>(null) }
    val miniCoverSources = remember { mutableStateMapOf<String, PlayerCoverSource>() }
    val immersiveCoverSources = remember { mutableStateMapOf<String, PlayerCoverSource>() }
    val playerHostOrigins = remember { mutableStateMapOf<String, Offset>() }
    var playerLyricsSelected by rememberSaveable { mutableStateOf(false) }
    fun closePlayerSession(owner: String) {
        playerSessions.remove(owner)?.dispose()
        playerSurfaceSlots.remove(owner)
        playerHostOrigins.remove(owner)
        playerSaveableState.removeState(owner)
    }
    LaunchedEffect(motion) {
        playerSessions.values.toList().forEach { it.updateMotionPolicy(motion) }
    }
    val playerOwner = backStackEntry?.id ?: "root"
    LaunchedEffect(playerOwner) {
        pendingSongPlayerOpen = null
        songPlayerOrigins.cancelPending()
    }
    val playerSession = playerSessions[playerOwner]?.takeIf { it.present }
    val nextForegroundMenuOwner = backStackEntry?.id?.takeIf { playerSession == null }
    SideEffect { surfaceSource.inlineMenus.foregroundOwner = nextForegroundMenuOwner }
    val foregroundMenuOwner = surfaceSource.inlineMenus.foregroundOwner
    val retainedCatalogPlayerUnderlay = catalogMenuHandoffs.values.any { handoff ->
        handoff.retainForReturn && !handoff.completed && handoff.retainedOwner == playerOwner
    } || catalogPickerPageHandoffs.values.any { handoff ->
        handoff.sourceOwner == playerOwner && playerSession != null
    }
    val currentPlayerInsideNavigation = retainedCatalogPlayerUnderlay || shouldKeepCurrentPlayerInNavigation(
        currentOwner = playerOwner,
        visibleOwners = visibleEntries.map { it.id },
        backStackOwners = allEntries.map { it.id },
    )
    val currentPlayerOwner by rememberUpdatedState(playerOwner)
    val currentPlayerInNavigation by rememberUpdatedState(currentPlayerInsideNavigation)
    fun playerSurfaceHost(owner: String): PlayerSurfaceHost = when {
        owner == currentPlayerOwner && currentPlayerInNavigation -> PlayerSurfaceHost.NAVIGATION
        owner == currentPlayerOwner -> PlayerSurfaceHost.FLOATING
        (navigationPlayerHosts[owner] ?: 0) > 0 -> PlayerSurfaceHost.NAVIGATION
        else -> PlayerSurfaceHost.PARKED
    }
    var miniSourceCardBounds by remember { mutableStateOf<Rect?>(null) }
    var immersiveSourceCardBounds by remember { mutableStateOf<Rect?>(null) }
    var playerHostSize by remember { mutableStateOf(IntSize.Zero) }
    DisposableEffect(Unit) {
        onDispose { playerSessions.values.forEach { it.dispose() } }
    }
    LaunchedEffect(allEntries, visibleEntries) {
        if (allEntries.isNotEmpty()) {
            val liveOwners = allEntries.map { it.id }.toSet()
            val playerOwners = liveOwners + visibleEntries.map { it.id }.filter { owner ->
                playerSessions[owner]?.inputRetiring == true
            }
            rootProjectionVisible.keys.toList().filter { it !in liveOwners }.forEach { rootProjectionVisible.remove(it) }
            rootBodyOwners.toList().filter { it !in liveOwners }.forEach { owner ->
                rootBodyOwners.remove(owner)
                rootBodyState.removeState(owner)
            }
            miniCoverSources.keys.toList().filter { it !in playerOwners }.forEach { miniCoverSources.remove(it) }
            immersiveCoverSources.keys.toList().filter { it !in playerOwners }.forEach { immersiveCoverSources.remove(it) }
            playerSessions.keys.toList().filter { it !in playerOwners }.forEach { owner ->
                closePlayerSession(owner)
            }
        }
    }

    val playerViewModel: PlayerViewModel = hiltViewModel()
    val updateViewModel: UpdateViewModel = hiltViewModel()
    val uiBackgroundViewModel: UiBackgroundViewModel = hiltViewModel()
    val customBackgroundUri by uiBackgroundViewModel.image.collectAsStateWithLifecycle()
    var customPageViewport by remember { mutableStateOf(IntSize.Zero) }
    val customPageBackground = rememberPreparedCustomPageBackground(customBackgroundUri, customPageViewport)
    val song by playerViewModel.song.collectAsStateWithLifecycle()
    val (transportSongKey, transportArtworkUri) = remember(song) { song?.stableKey to song?.albumArtUri?.toString() }
    val sessionMetadataReady by playerViewModel.sessionMetadataReady.collectAsStateWithLifecycle()
    var homeContentReady by remember { mutableStateOf(false) }
    val topLevelSearchViewModel: SearchViewModel = hiltViewModel()
    var homeSearchActive by remember { mutableStateOf(false) }
    var homeModuleTrayVisible by remember { mutableStateOf(false) }
    var homeAccountsActive by remember { mutableStateOf(false) }
    var rootAccountsVisible by remember { mutableStateOf(false) }
    var legacyAccountPanel by remember { mutableStateOf<GlassPanelMotion?>(null) }
    var sourceLoginRequest by remember { mutableStateOf<String?>(null) }
    var rootCardOpenedOwner by remember { mutableStateOf<String?>(null) }
    val rootAccountViewModel: MineViewModel? = rootEntry?.let { hiltViewModel(viewModelStoreOwner = it) }
    val appLifecycle = LocalLifecycleOwner.current.lifecycle
    val appLifecycleState = appLifecycle.currentStateAsState().value
    val topEntryLifecycleState = backStackEntry?.lifecycle?.currentStateAsState()?.value
    val topEntrySettling = motion.animationsEnabled &&
        appLifecycleState == Lifecycle.State.RESUMED &&
        currentRoute != null &&
        currentRoute != Routes.ROOT &&
        currentRoute != Routes.PLAYER &&
        topEntryLifecycleState != Lifecycle.State.RESUMED
    DisposableEffect(pageBackGesture, topEntrySettling) {
        if (topEntrySettling) {
            pageBackGesture.entryInFlightCount++
            onDispose { pageBackGesture.entryInFlightCount = (pageBackGesture.entryInFlightCount - 1).coerceAtLeast(0) }
        } else {
            onDispose { }
        }
    }
    LaunchedEffect(appLifecycle, rootAccountViewModel) {
        rootAccountViewModel?.let { accountModel ->
            appLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                accountModel.maintainKugouConceptBenefitInForeground()
            }
        }
    }
    LaunchedEffect(
        rootAccountsVisible, rootCardState.present,
        rootCardState.target, rootCardState.closing,
    ) {
        homeAccountsActive = if (rootCardHost != null && rootCardState.present)
            rootCardState.target == RootCardTarget.ACCOUNT && !rootCardState.closing
        else rootAccountsVisible
    }
    val accountOwnsInput = if (rootCardHost != null)
        rootCardState.present && rootCardState.target == RootCardTarget.ACCOUNT && !rootCardState.closing
    else homeAccountsActive
    var librarySearchActive by remember { mutableStateOf(false) }
    var immersiveInteractionActive by remember { mutableStateOf(false) }
    var settledMiniArtwork by remember { mutableStateOf<Uri?>(null) }
    val startupReady = homeContentReady && sessionMetadataReady &&
        (song?.albumArtUri == null || song?.albumArtUri == settledMiniArtwork)
    // Kept as State<Boolean> and read ONLY inside `.motionFrameRate { ... }` lambda (never in root composition).
    val isPlayingState = playerViewModel.isPlaying.collectAsStateWithLifecycle()
    val paletteColors by playerViewModel.paletteColors.collectAsStateWithLifecycle()
    PrefetchPlaybackNeighbors(
        neighborsFlow = playerViewModel.playbackPrefetchNeighbors,
        countFlow = playerViewModel.neighborPrefetchCount,
        qualitySwitchingFlow = playerViewModel.qualitySwitching,
        sessionMetadataReady = sessionMetadataReady,
        prefetchAudio = playerViewModel::prefetchNeighborAudio,
        prefetchLyrics = playerViewModel::prefetchNeighborLyrics,
    )
    val miniBarColor = remember(paletteColors) { deriveBarColor(paletteColors) }

    val isTopLevelRoute = currentRoute == Routes.ROOT
    val ordinaryBoundary = rootEntry?.let { root ->
        allEntries.dropWhile { it.id != root.id }.drop(1).firstOrNull {
            it.destination.route != null && it.destination.route !in setOf(Routes.PLAYER, Routes.IMMERSIVE, Routes.SETTINGS)
        }
    }
    var retainedChromeBoundary by remember { mutableStateOf<String?>(null) }
    val chromeBoundaryOwner = ordinaryBoundary?.id ?: retainedChromeBoundary?.takeIf { old ->
        visibleEntries.any { it.id == old }
    }
    val currentChromeBoundary by rememberUpdatedState(chromeBoundaryOwner)
    val routeChromeMotion = rememberSongChromeRouteMotion(initialRoot = isTopLevelRoute)
    val routeChromeInputHidden by remember(routeChromeMotion) {
        derivedStateOf(structuralEqualityPolicy()) { routeChromeMotion.value() <= .04f }
    }
    SideEffect {
        retainedChromeBoundary = chromeBoundaryOwner
        if (currentRoute != null) routeChromeMotion.updateTarget(
            chromeBoundaryOwner,
            ordinaryBoundary == null && (isTopLevelRoute || currentRoute in setOf(Routes.PLAYER, Routes.IMMERSIVE)),
        )
    }
    val liveMiniCover = remember { arrayOfNulls<PlayerCoverSource>(1) }
    val publishedMiniOwner = remember { arrayOfNulls<String>(1) }
    val playerTransitionVisible = playerSession != null || currentRoute == Routes.PLAYER ||
        visibleEntries.any { it.destination.route == Routes.PLAYER }
    val homeChromeSettled by remember(topLevelPagerState) {
        derivedStateOf {
            topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal &&
                !topLevelPagerState.isScrollInProgress && topLevelPagerState.currentPageOffsetFraction == 0f
        }
    }
    val reuseRootChromeMapping: () -> Boolean = {
        rootDirectDraw && homeChromeSettled && !playerTransitionVisible
    }
    val playerOwnsInput = playerSession?.let { !it.inputRetiring } ?: (
        currentRoute == Routes.PLAYER || visibleEntries.any { it.destination.route == Routes.PLAYER }
    )
    fun dockAccountHaloOpacity(): Float = when {
        !isTopLevelRoute || playerOwnsInput || rootEntry == null ||
            homeModuleTrayVisible -> 0f
        rootCardHost != null -> 1f
        else -> 1f - referenceCardSmoothPhase(legacyAccountPanel?.visualProgress ?: 0f, .015f, .30f)
    }
    val accountHaloPhase = rememberAccountHaloPhase {
        dockAccountHaloOpacity() > .001f && (
            !rootCardState.present ||
                rootCardState.pose?.let(::accountHaloCarrierOpacity)?.let { it > .001f } != false
            )
    }
    val legacyPlayerPresenceState = animateFloatAsState(
        targetValue = if (playerTransitionVisible && playerSession == null) 1f else 0f,
        animationSpec = motion.surface(), label = "legacyPlayerChromePresence",
    )
    val showMiniPlayer = shouldShowMiniPlayer(
        currentRoute = currentRoute,
        visibleRoutes = visibleEntries.map { it.destination.route },
        playerRoute = Routes.PLAYER,
    )
    val widgetStudioCurrent = currentRoute == Routes.WIDGET_STUDIO_PATTERN
    val widgetStudioVisible = widgetStudioCurrent || visibleEntries.any { it.destination.route == Routes.WIDGET_STUDIO_PATTERN }
    val catalogOwnsPlaybackBar = currentRoute in listOf(
        CatalogRoutes.SONG_PATTERN, CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN,
    )
    val immersivePlayerVisible = currentRoute == Routes.IMMERSIVE
    val immersiveRouteVisible = immersivePlayerVisible || visibleEntries.any { it.destination.route == Routes.IMMERSIVE }
    val appForegroundStarted = appLifecycleState.isAtLeast(Lifecycle.State.STARTED)
    AppStagePrewarmHost(
        isPlayingState = isPlayingState,
        song = song,
        sessionMetadataReady = sessionMetadataReady,
        appForegroundStarted = appForegroundStarted,
        immersiveRouteVisible = immersiveRouteVisible,
    )
    val homeBarSourceAvailable by remember(immersivePlaybackBarLink) {
        derivedStateOf(structuralEqualityPolicy()) { immersivePlaybackBarLink.source?.visual?.available == true }
    }
    val linkedHomeImmersiveBar = immersiveRouteVisible && immersiveReturnKey == "immersive:home" &&
        homeBarSourceAvailable
    val topImmersiveId = backStackEntry?.id?.takeIf { immersivePlayerVisible }
    var presentedImmersiveId by rememberSaveable { mutableStateOf<String?>(null) }
    val topResumed = topEntryLifecycleState == Lifecycle.State.RESUMED
    if (topImmersiveId != null && topResumed) SideEffect { presentedImmersiveId = topImmersiveId }
    val immersiveOwnsBottom = immersiveOwnsBottomBar(
        topImmersiveId, presentedImmersiveId, topResumed,
        returning = pageBackGesture.dragging || pageBackGesture.localPreviewActive,
        catalogHandoff = immersiveCatalogBar != null,
    )
    val settledBarOwner by rememberUpdatedState(topImmersiveId.takeIf { immersiveOwnsBottom })
    val immersiveScenePresence = remember { mutableStateOf(0f) }
    val immersiveSceneOwner = topImmersiveId ?: (
        allEntries.lastOrNull { it.destination.route == Routes.IMMERSIVE }
            ?: visibleEntries.lastOrNull { it.destination.route == Routes.IMMERSIVE }
        )?.id
    val currentImmersiveSceneOwner by rememberUpdatedState(immersiveSceneOwner)
    LaunchedEffect(immersiveSceneOwner) { if (immersiveSceneOwner == null) immersiveScenePresence.value = 0f }
    val homeMiniInputAvailable = !immersiveRouteVisible || committedImmersiveReturnToRoot ||
        immersiveCatalogBar?.let { it.destinationOwner != null && playerOwner != it.sourceOwner } == true
    val immersiveCardProgress = if (immersivePlayerVisible) 1f else 0f
    val homeBarUncovered by remember { derivedStateOf { immersiveScenePresence.value < 1f } }
    val chromeView = LocalView.current
    UpdateTopLevelPagerSystemBars(currentRoute, topLevelPagerState, chromeView)
    val currentImmersiveCardProgress by rememberUpdatedState(immersiveCardProgress)
    var immersivePlayerHeight by remember { mutableStateOf(136.dp) }
    val immersivePlayerLift = 16.dp
    val immersivePlayerExtra = (immersivePlayerHeight - 72.dp).coerceAtLeast(0.dp) + immersivePlayerLift
    val miniPlayerBottomPadding = miniPlayerBottomPaddingTargetDp().dp
    val topLevelContentBottomPadding = 176.dp
    val homeMiniHeight = remember { miniPlayerChromeGeometry(referenceChrome = true, compactProgress = 0f).heightDp.dp }
    val homeBrowseBottomPadding = remember(chromeScrollMotion, homeMiniHeight) {
        { songChromeMiniBottomPadding(chromeScrollMotion.verticalProgress) + homeMiniHeight + 12.dp }
    }
    LaunchedEffect(isTopLevelRoute, playerOwnsInput) {
        if (!rootCardState.present && (!isTopLevelRoute || playerOwnsInput)) rootAccountsVisible = false
    }

    var showQueue by remember { mutableStateOf(false) }
    var queueSurfacePresent by remember { mutableStateOf(false) }
    var queueInputOwner by remember { mutableStateOf<String?>(null) }
    val queueOwnsInput = showQueue && queueInputOwner == playerOwner
    val queueOwnsInputNow = rememberUpdatedState<() -> Boolean> {
        showQueue && queueInputOwner == navController.currentBackStackEntry?.id
    }
    RootCardBackGuard(
        active = rootCardState.present || rootAccountsVisible,
        scopeRootEligible = (rootDirectDraw || committedPageReturnToRoot) && !playerOwnsInput,
    )
    var queueSurfaceBounds by remember { mutableStateOf<Rect?>(null) }
    val miniQueueBarSourceRef = remember { arrayOfNulls<Pair<String, SurfaceAnchor>>(1) }
    var queueBarMorphActive by remember { mutableStateOf(false) }
    var queuePreserveSourceCorners by remember { mutableStateOf(false) }
    var queueSourceReturnPending by remember { mutableStateOf(false) }
    val rootArchiveRim = if (Build.VERSION.SDK_INT >= 33 && motion.spatialMotionEnabled)
        remember { RootArchiveSelectedRim() } else null
    val rootHomeRim = if (Build.VERSION.SDK_INT >= 33 && motion.spatialMotionEnabled)
        remember { RootArchiveSelectedRim() } else null
    val rootImmersiveEntryOverlay = if (Build.VERSION.SDK_INT >= 33 && motion.spatialMotionEnabled)
        remember { RootImmersiveEntryOverlay() } else null
    val rootWindowInfo = LocalWindowInfo.current
    val rootSettingsOverviewIdle = remember { mutableStateOf<State<Boolean>?>(null) }
    var queueDrawStart by remember { mutableStateOf<SurfaceDrawStart?>(null) }
    var queueButtonAnchor by remember { mutableStateOf<SurfaceAnchor?>(null) }
    var queueButtonReturnTarget by remember { mutableStateOf<(() -> SurfaceAnchor?)?>(null) }
    val queueProgressReader = remember { mutableStateOf<() -> Float>({ 0f }) }
    val queueTrackMorph = remember { QueueTrackMorph { queueProgressReader.value() } }
    SideEffect { queueTrackMorph.songKey = song?.stableKey }

    val rootPageRequestAllowed = rememberUpdatedState<() -> Boolean> {
        rootPagerUserInputEnabled(
            rootInputReady && !playerOwnsInput,
            homeSearchActive, accountOwnsInput, librarySearchActive, immersiveInteractionActive && immersivePlayerVisible,
        )
    }
    val currentPageRequestMotion by rememberUpdatedState(motion)
    DisposableEffect(pagerPageRequests, rootEntry?.id) {
        onDispose {
            archiveRetention.release()
            pagerPageRequests.interrupt()
        }
    }
    val rootPagerCovered = !rootPageRequestAllowed.value() || homeModuleTrayVisible || queueOwnsInput
    LaunchedEffect(rootPagerCovered, rootEntry?.id) {
        if (rootPagerCovered) {
            val pendingDockTarget = pagerPageRequests.dockTarget
            archiveRetention.release()
            pagerPageRequests.interrupt()
            settleCoveredRootPager(
                pager = topLevelPagerState,
                pendingTargetPage = pendingDockTarget,
                motion = currentPageRequestMotion,
            )
        } else if (!topLevelPagerState.isScrollInProgress &&
            abs(topLevelPagerState.currentPageOffsetFraction) > 0.001f
        ) {
            settleCoveredRootPager(
                pager = topLevelPagerState,
                pendingTargetPage = null,
                motion = currentPageRequestMotion,
            )
        }
    }

    val openPixels = preparedPlayerCoverPixels(song?.albumArtUri)
    val preparedNow = rememberUpdatedState(openPixels)
    val rootFocusManager = LocalFocusManager.current
    val rootKeyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(playerOwnsInput, pendingSongPlayerOpen != null) {
        if (playerOwnsInput || pendingSongPlayerOpen != null) {
            rootFocusManager.clearFocus(force = true)
            rootKeyboardController?.hide()
        }
    }

    fun openPlayer() {
        rootFocusManager.clearFocus(force = true)
        rootKeyboardController?.hide()
        val actualSong = playerViewModel.song.value ?: return
        val pending = songPlayerOrigins.pending
        if (pending != null && pending.owner == playerOwner) {
            if (pending.songKey == actualSong.stableKey) {
                pendingSongPlayerOpen = songPlayerOrigins.takeLaunch(playerOwner, actualSong.stableKey)
                return
            }
            songPlayerOrigins.cancelPending()
        }
        val fromImmersive = immersiveCardProgress >= .5f
        val sourceBounds = if (fromImmersive) immersiveSourceCardBounds else miniSourceCardBounds
        val session = playerSessions.getOrPut(playerOwner) {
            val source = if (fromImmersive) immersiveCoverSources[playerOwner] else miniCoverSources[playerOwner]
            val cover = usablePlayerCoverSource(source, playerOwner, actualSong.albumArtUri?.toString())
            PlayerSurfaceSession(sourceBounds, cover?.let(::PlayerCoverTransition))
        }
        session.settle(appScope, 1f, motion)
    }

    fun preparePlayerReturn(owner: String, session: PlayerSurfaceSession) {
        if (owner != playerOwner || session.targetProgress != 1f || session.gestureOrigin != null) return
        if (session.stableProgress != 1f && session.progress < MINI_PLAYER_RETURN_RETARGET_MIN_PROGRESS) return
        val actual = playerViewModel.song.value ?: return
        val uri = actual.albumArtUri?.toString()
        val fromImmersive = currentRoute == Routes.IMMERSIVE
        val targetNow = session.cover?.nativeTarget
            ?: session.latestCoverTarget?.takeIf { it.first == uri }?.second
        val pixelsReady = preparedNow.value?.fullyOpaque == true ||
            session.cover?.source?.takeIf { it.uri == uri }?.prepared == true ||
            targetNow?.hasJoinedMirrors() == true
        val source = if (fromImmersive) {
            usablePlayerCoverSource(immersiveCoverSources[owner], owner, uri)
        } else {
            resolveMiniPlayerReturnCoverSource(
                owner = owner,
                uri = uri,
                ownerMiniSource = miniCoverSources[owner],
                liveMiniSource = liveMiniCover[0],
                pixelsPrepared = pixelsReady,
            )
        }
        val samePaintedSong = song?.stableKey == actual.stableKey && song?.albumArtUri == actual.albumArtUri
        val next = source?.takeIf { samePaintedSong && targetNow != null }?.let(::PlayerCoverTransition)
        targetNow?.let { next?.reportTarget(uri, true, it, 1f) }
        session.retarget(if (fromImmersive) immersiveSourceCardBounds else miniSourceCardBounds, next)
    }

    fun isCurrentOwner(expectedOwner: String?): Boolean {
        val current = navController.currentBackStackEntry ?: return false
        return expectedOwner != null && current.id == expectedOwner &&
            current.lifecycle.currentState != Lifecycle.State.DESTROYED
    }

    fun finishRetiringRootCard() {
        if (rootCardHost != null && rootCardState.closing) rootCardState.finishImmediately()
    }

    fun openRootAccounts() {
        val owner = rootEntry?.id ?: return
        if (!isCurrentOwner(owner) || !(rootDirectDraw || committedPageReturnToRoot) ||
            homeSearchActive || librarySearchActive || homeModuleTrayVisible ||
            queueOwnsInputNow.value() || playerOwnsInput) return
        if (rootCardHost == null) {
            chromeScrollMotion.reveal()
            surfaceSource.returnAnchor(HomeAccountsSourceKey)?.let { anchor ->
                surfaceSource.recordAnchor(anchor) { surfaceSource.returnAnchor(HomeAccountsSourceKey) }
            }
            rootAccountsVisible = true
            return
        }
        val anchor = surfaceSource.returnAnchor(HomeAccountsSourceKey) ?: return
        if (rootCardState.present && rootCardOpenedOwner != owner) rootCardState.finishImmediately()
        chromeScrollMotion.hold()
        rootCardOpenedOwner = owner
        rootCardState.select(RootCardTarget.ACCOUNT, anchor)
        rootAccountsVisible = true
        homeAccountsActive = true
    }

    LaunchedEffect(isTopLevelRoute, rootEntry?.id, rootCardOpenedOwner, playerOwnsInput) {
        if (rootCardState.present && (!isTopLevelRoute || playerOwnsInput ||
            rootCardOpenedOwner != rootEntry?.id)) rootCardState.finishImmediately()
    }

    AppWidgetLaunchEffect(
        widgetLaunchRouter = widgetLaunchRouter,
        playerViewModel = playerViewModel,
        onPrepareWidgetLaunch = {
            showQueue = false
            finishRetiringRootCard()
            rootAccountsVisible = false
            homeAccountsActive = false
        },
        onOpenPlayer = ::openPlayer,
        onOpenArchive = {
            playerSessions[playerOwner]?.takeIf { it.present }?.settle(appScope, 0f, motion)
            if (currentRoute != Routes.ROOT) {
                navController.popBackStack(Routes.ROOT, inclusive = false)
            }
            topLevelPagerState.scrollToPage(SongChromeDestination.Archive.ordinal)
        },
        onOpenDailyRecommendation = { source ->
            playerSessions[playerOwner]?.takeIf { it.present }?.settle(appScope, 0f, motion)
            val targetRoute = Routes.daily(source)
            if (currentRoute != Routes.DAILY_PATTERN) {
                navController.navigate(targetRoute) {
                    launchSingleTop = true
                }
            }
        },
    )

    fun navigateTo(route: String, expectedOwner: String? = playerOwner, prepareCollectionArtwork: Boolean = false) {
        if (!isCurrentOwner(expectedOwner) || navController.currentBackStackEntry?.id != playerOwner) return
        finishRetiringRootCard()
        if (route == Routes.PLAYER) {
            showQueue = false
            if (prepareCollectionArtwork) playerViewModel.song.value?.let { current ->
                songPlayerOrigins.launchCollection(playerOwner, current.stableKey, current.albumArtUri?.toString())
            }
            openPlayer()
        } else {
            val localMiniSource = playerSessions[playerOwner]?.present == true ||
                catalogLocalMiniOwners[playerOwner] == true || catalogPickerPageHandoffs[playerOwner] != null
            navController.navigate(route)
            navController.currentBackStackEntry?.takeIf {
                it.id != expectedOwner &&
                    it.destination.route in setOf(CatalogRoutes.SONG_PATTERN, CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN)
            }?.let { destination ->
                if (localMiniSource) catalogLocalMiniOwners[destination.id] = true
            }
        }
    }

    fun navigateBack(expectedOwner: String): Boolean {
        val current = navController.currentBackStackEntry ?: return false
        if (current.id != expectedOwner || current.destination.route == Routes.ROOT ||
            current.lifecycle.currentState == Lifecycle.State.DESTROYED) return false
        return navController.popBackStack()
    }

    fun NavBackStackEntry.catalogRouteArgument(): String? =
        arguments?.getString(if (destination.route == CatalogRoutes.SONG_PATTERN) "request" else "ref")

    fun NavBackStackEntry.catalogIdentity(): String? {
        val route = destination.route
        if (route == Routes.SEARCH_PLAYLIST_PATTERN) {
            val source = arguments?.getString("source") ?: return null
            val id = arguments?.getString("playlistId") ?: return null
            return "playlist:$source:$id"
        }
        return CatalogRoutes.destinationKey(route, catalogRouteArgument())
            ?: if (route == CatalogRoutes.SONG_PATTERN &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                savedStateHandle.get<String>("resolvedCatalogIdentity")
            } else null
    }

    fun existingCatalogEntry(
        identity: String,
        beforeOwner: String? = null,
        stack: List<NavBackStackEntry> = navController.currentBackStack.value,
    ): NavBackStackEntry? = stack.asSequence()
        .takeWhile { it.id != beforeOwner }
        .lastOrNull { it.catalogIdentity() == identity }

    fun resumeCatalogEntry(entry: NavBackStackEntry) {
        if (navController.currentBackStackEntry?.id == entry.id) return
        CatalogRoutes.entryRoute(
            entry.destination.route, entry.catalogRouteArgument(),
            entry.arguments?.getFloat("x", .5f) ?: .5f,
            entry.arguments?.getFloat("y", 1f) ?: 1f,
        )?.let { navController.popBackStack(it, inclusive = false) }
    }

    fun showTopLevelPage(page: Int, fromDock: Boolean = false) {
        if (homeSearchActive || librarySearchActive || queueOwnsInputNow.value()) return
        chromeScrollMotion.reveal()
        finishRetiringRootCard()
        if (playerSessions[playerOwner]?.inputRetiring != true) closePlayerSession(playerOwner)
        if (currentRoute != Routes.ROOT) {
            archiveRetention.release()
            pagerPageRequests.interrupt()
            topLevelPagerState.requestScrollToPage(page)
            if (!navController.popBackStack(Routes.ROOT, inclusive = false)) {
                navController.navigate(Routes.ROOT) { launchSingleTop = true }
            }
            return
        }
        val requestOwner = rootEntry?.id
        pagerPageRequests.request(
            scope = appScope,
            page = page,
            owner = requestOwner,
            isCurrentOwner = ::isCurrentOwner,
            isCurrent = { rootPageRequestAllowed.value() && !queueOwnsInputNow.value() },
            fromDock = fromDock,
        ) { target ->
            val request = archiveRetention.accept(requestOwner, topLevelPagerState, target, fromDock)
            var settled = false
            try {
                moveRootPagerToTab(topLevelPagerState, target, currentPageRequestMotion)
                settled = topLevelPagerState.exactlySettledPage() == target
            } finally {
                if (request != null) archiveRetention.finish(request, settled)
            }
        }
    }

    LaunchedEffect(settingsPopupVisible, rootInputReady, currentRoute) {
        if (settingsPopupVisible && rootInputReady && currentRoute == Routes.ROOT) {
            topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
            onSettingsVisibilityChanged(false)
        }
    }

    val cardPageOpeners = remember { mutableStateMapOf<String, CardPageOpener>() }
    LaunchedEffect(allEntries, visibleEntries) {
        val retained = (allEntries + visibleEntries).map { it.id }.toSet() +
            listOfNotNull(navController.currentBackStackEntry?.id)
        cardPageOpeners.keys.toList().filter { it !in retained }.forEach { cardPageOpeners.remove(it) }
    }
    fun pagerShiftForOrigin(originPage: Int?): Float {
        if (originPage == null || currentRoute != Routes.ROOT) return 0f
        val livePosition = topLevelPagerState.currentPage + topLevelPagerState.currentPageOffsetFraction
        return originPage - livePosition
    }

    fun openCardPage(route: String, sourceKey: String, expectedOwner: String?) {
        val current = navController.currentBackStackEntry
        if (current?.destination?.route != Routes.ROOT || current.id != playerOwner || !isCurrentOwner(expectedOwner)) return
        finishRetiringRootCard()
        val originPage = topLevelPagerState.currentPage
        val anchor = surfaceSource.returnAnchor(sourceKey)
        val artworkAnchor = surfaceSource.returnAnchor(playlistArtworkSourceKey(sourceKey))
        navController.navigate(route)
        navController.currentBackStackEntry?.let { entry ->
            if (entry.id != expectedOwner) {
                cardPageOpeners[entry.id] = CardPageOpener(sourceKey, anchor, artworkAnchor, originPage = originPage)
            }
        }
    }
    fun openLocalLibraryDetail(stableKey: String, owner: String?) {
        openCardPage(Routes.localLibraryDetail(stableKey), "catalog:$stableKey", owner)
    }
    fun openImmersive(fromPlayer: Boolean, expectedOwner: String?) {
        if (!isCurrentOwner(expectedOwner) || expectedOwner != playerOwner) return
        if (currentRoute == Routes.IMMERSIVE) {
            playerSession?.settle(appScope, 0f, motion) { closePlayerSession(playerOwner) }
            return
        }
        if (visibleEntries.any {
                it.destination.route == Routes.IMMERSIVE &&
                    allEntries.none { live -> live.id == it.id }
            }) return
        immersiveReturnKey = if (fromPlayer) "immersive:player" else "immersive:home"
        immersivePlaybackBarLink.begin(
            if (fromPlayer) null else homePlaybackBarAnchorRef[0],
            if (fromPlayer) null else homePlaybackArtworkRef[0],
        )
        immersiveOrigin = surfaceSource.recent() ?: surfaceSource.returnTarget(immersiveReturnKey)
        immersiveOriginAnchor = surfaceSource.returnAnchor(immersiveReturnKey) ?: surfaceSource.recentAnchor()
        val opener = if (fromPlayer) playerSession else null
        navigateTo(Routes.IMMERSIVE)
        navController.currentBackStackEntry?.takeIf { it.destination.route == Routes.IMMERSIVE }?.let { entry ->
            immersivePlayerOpener = opener?.let { entry.id to it }
        }
    }
    var queueSourcePoint by remember { mutableStateOf<Offset?>(null) }
    var queueSourceAnchor by remember { mutableStateOf<SurfaceAnchor?>(null) }
    var queueAnchorTarget by remember { mutableStateOf<(() -> SurfaceAnchor?)?>(null) }
    var immersiveStageGestureBounds by remember { mutableStateOf<Rect?>(null) }
    var rootGestureOrigin by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(currentRoute) { showQueue = false }
    LaunchedEffect(playerSession) { if (playerSession != null) showQueue = false }
    LaunchedEffect(showMiniPlayer) { if (!showMiniPlayer) showQueue = false }
    LaunchedEffect(playerOwner, homeMiniInputAvailable, showMiniPlayer, immersivePlayerVisible) {
        if (!homeMiniInputAvailable || !showMiniPlayer || immersivePlayerVisible ||
            miniQueueBarSourceRef[0]?.first != playerOwner) miniQueueBarSourceRef[0] = null
    }

    fun openQueueFromBar(
        owner: String,
        barProvider: (() -> SurfaceAnchor?)?,
        preserveSourceCorners: Boolean = false,
    ) {
        if (!isCurrentOwner(owner)) return
        finishRetiringRootCard()
        val ownerChanged = queueInputOwner != owner
        queueInputOwner = owner
        if (!showQueue && (!queueSurfacePresent || ownerChanged)) {
            queueSourcePoint = surfaceSource.recent()
            queueButtonAnchor = surfaceSource.recentAnchor()
            queueButtonReturnTarget = surfaceSource.recentAnchorReturnTarget()
            val bar = barProvider?.invoke()
            queueBarMorphActive = bar != null
            queuePreserveSourceCorners = bar != null && preserveSourceCorners
            queueDrawStart = if (bar != null && motion.spatialMotionEnabled && !queueSurfacePresent)
                SurfaceDrawStart() else null
            queueTrackMorph.prepareSharedTransition()
            if (bar == null || !motion.spatialMotionEnabled || queueDrawStart == null)
                queueTrackMorph.commitSharedTransition(false)
            queueSourceAnchor = bar ?: queueButtonAnchor
            queueAnchorTarget = if (bar != null) barProvider else queueButtonReturnTarget
        }
        if (!showQueue && queueBarMorphActive) {
            queueSourceReturnPending = true
            queueTrackMorph.expansion?.reclaimSource()
        }
        showQueue = !showQueue
    }

    val immersivePlaybackContent: @Composable androidx.compose.foundation.layout.BoxScope.(String, Boolean) -> Unit = { immersiveOwner, linkedBar ->
        AppImmersivePlaybackBarSlot(
            immersiveOwner = immersiveOwner,
            linkedBar = linkedBar,
            immersiveBarSlots = immersiveBarSlots,
            immersiveCatalogBar = immersiveCatalogBar,
            playerSessions = playerSessions,
            immersiveCoverSources = immersiveCoverSources,
            playerHostOrigins = playerHostOrigins,
            playerHostSize = playerHostSize,
            song = song,
            transportSongKey = transportSongKey,
            transportArtworkUri = transportArtworkUri,
            playerOwner = playerOwner,
            immersivePlayerVisible = immersivePlayerVisible,
            queueSurfacePresent = queueSurfacePresent,
            queueInputOwner = queueInputOwner,
            queueOwnsInput = queueOwnsInput,
            queueTrackMorph = queueTrackMorph,
            immersivePlaybackViewModel = immersivePlaybackViewModel,
            immersivePlaybackBarLink = immersivePlaybackBarLink,
            immersiveSourceCardBounds = immersiveSourceCardBounds,
            onImmersiveSourceCardBoundsChange = { immersiveSourceCardBounds = it },
            immersivePlayerHeight = immersivePlayerHeight,
            immersivePlayerLift = immersivePlayerLift,
            onImmersivePlayerHeightChange = { immersivePlayerHeight = it },
            playerLyricsSelected = playerLyricsSelected,
            miniBarColor = miniBarColor,
            allEntries = allEntries,
            chromeView = chromeView,
            surfaceSource = surfaceSource,
            songPlayerOrigins = songPlayerOrigins,
            appScope = appScope,
            onCancelPendingSongOpen = { pendingSongPlayerOpen = null },
            closePlayerSession = ::closePlayerSession,
            openQueueFromBar = ::openQueueFromBar,
            isCurrentOwner = ::isCurrentOwner,
            navigateTo = ::navigateTo,
        )
    }

    val miniPlayerContent: @Composable (String, Modifier, Boolean, () -> Boolean, Boolean) -> Unit = {
        miniOwner, modifier, sourceIndependent, hostVisible, inheritChromeMaterial ->
        AppMiniPlayerSlot(
            miniOwner = miniOwner,
            modifier = modifier,
            sourceIndependent = sourceIndependent,
            hostVisible = hostVisible,
            inheritChromeMaterial = inheritChromeMaterial,
            song = song,
            miniBarColor = miniBarColor,
            playerViewModel = playerViewModel,
            playerSessions = playerSessions,
            miniCoverSources = miniCoverSources,
            liveMiniCover = liveMiniCover,
            playerHostOrigins = playerHostOrigins,
            playerHostSize = playerHostSize,
            playerOwner = playerOwner,
            homeMiniInputAvailable = homeMiniInputAvailable,
            immersivePlayerVisible = immersivePlayerVisible,
            isTopLevelRoute = isTopLevelRoute,
            linkedHomeImmersiveBar = linkedHomeImmersiveBar,
            immersiveCatalogBar = immersiveCatalogBar,
            catalogLocalMiniOwners = catalogLocalMiniOwners,
            catalogPickerPageHandoffs = catalogPickerPageHandoffs,
            chromeScrollMotion = chromeScrollMotion,
            routeChromeMotion = routeChromeMotion,
            immersivePlaybackBarLink = immersivePlaybackBarLink,
            homePlaybackBarAnchorRef = homePlaybackBarAnchorRef,
            homePlaybackArtworkRef = homePlaybackArtworkRef,
            miniQueueBarSourceRef = miniQueueBarSourceRef,
            miniSourceCardBounds = miniSourceCardBounds,
            queueTrackMorph = queueTrackMorph,
            queueSurfacePresent = queueSurfacePresent,
            queueInputOwner = queueInputOwner,
            queueOwnsInput = queueOwnsInput,
            reuseRootChromeMapping = reuseRootChromeMapping,
            chromeView = chromeView,
            songPlayerOrigins = songPlayerOrigins,
            appScope = appScope,
            onArtworkSettled = { settledMiniArtwork = it },
            onCancelPendingSongOpen = { pendingSongPlayerOpen = null },
            finishRetiringRootCard = ::finishRetiringRootCard,
            closePlayerSession = ::closePlayerSession,
            openQueueFromBar = ::openQueueFromBar,
            isCurrentOwner = ::isCurrentOwner,
            navigateTo = ::navigateTo,
        )
    }

    val currentViewportReporter = rememberUpdatedState<(IntSize) -> Unit> { size ->
        if (customPageViewport != size) customPageViewport = size
    }
    val stableViewportReporter = remember { { size: IntSize -> currentViewportReporter.value(size) } }
    val currentArtworkHidden = rememberUpdatedState<(String, String, String?, Any?) -> Boolean> { owner, key, uri, token ->
        val session = playerSessions[owner]
        session != null && session.songLaunch != null && key == playerViewModel.song.value?.stableKey &&
            uri == session.cover?.source?.uri && session.cover?.source?.originToken === token &&
            session.progress > 0f && session.progress < 1f &&
            session.cover?.surfaceSourceInRoot != null
    }
    val stableArtworkHidden = remember {
        { owner: String, key: String, uri: String?, token: Any? ->
            currentArtworkHidden.value(owner, key, uri, token)
        }
    }
    val coverPreviewOverlayHost = remember { CoverPreviewOverlayHost() }
    CompositionLocalProvider(
        LocalSurfaceSource provides surfaceSource,
        LocalCoverPreviewOverlayHost provides coverPreviewOverlayHost,
        LocalChromeSceneRevision provides chromeSceneRevision,
        LocalCustomPageBackground provides customPageBackground,
        LocalCustomPageBackgroundFrameAspectRatio provides customPageViewport.takeIf {
            it.width > 0 && it.height > 0
        }?.let { it.width.toFloat() / it.height },
        LocalCustomPageBackgroundViewportReporter provides stableViewportReporter,
        LocalSongPlayerOrigins provides songPlayerOrigins,
        LocalSongPlayerArtworkHidden provides stableArtworkHidden,
    ) {
        ProvidePreparedPlayerArtwork(song?.albumArtUri) {
            val backgroundReady = preparedPlayerBackgroundReady(song?.albumArtUri)
            val startupVisualReady = startupReady && backgroundReady && motionSettingsReady
            PrepareImmersiveEnvironment(
                eligible = startupVisualReady && song != null && isTopLevelRoute &&
                    !rootCardState.present && !homeSearchActive && !accountOwnsInput &&
                    !queueOwnsInput && !playerTransitionVisible && !immersiveRouteVisible && pendingSongPlayerOpen == null,
                pager = topLevelPagerState,
                viewModel = immersiveViewModel,
            )
            HoldInitialBackgroundDrawUntil((song != null || sessionMetadataReady) && backgroundReady && motionSettingsReady)
            if (measureHomeStartup) ReportDrawnWhen { startupVisualReady }
            val preparationSettled = preparedPlayerArtworkLoadSettled(song?.albumArtUri)
            val settledNow = rememberUpdatedState(preparationSettled)
            val collectionSettledNow = rememberUpdatedState(
                preparedPlayerArtworkLoadSettled(song?.albumArtUri, requireComplete = true),
            )
            val songNow = rememberUpdatedState(song)
            LaunchedEffect(pendingSongPlayerOpen, playerOwner) {
                val launch = pendingSongPlayerOpen ?: return@LaunchedEffect
                if (launch.owner != playerOwner) return@LaunchedEffect
                fun matchesSong(candidate: Song?): Boolean = if (launch.collectionEntry) {
                    launch.matchesArtwork(candidate?.stableKey, candidate?.albumArtUri?.toString())
                } else {
                    candidate?.stableKey == launch.songKey
                }
                withTimeoutOrNull(900L) {
                    snapshotFlow {
                        val settled = if (launch.collectionEntry) collectionSettledNow.value else settledNow.value
                        matchesSong(songNow.value) && settled
                    }.first { it }
                }
                if (pendingSongPlayerOpen !== launch || playerOwner != launch.owner) return@LaunchedEffect
                val actual = playerViewModel.song.value
                if (!songPlayerOrigins.isCurrent(launch) || !matchesSong(actual)) {
                    if (pendingSongPlayerOpen === launch) pendingSongPlayerOpen = null
                    return@LaunchedEffect
                }
                val uri = actual?.albumArtUri?.toString()
                val pixels = preparedNow.value
                val pixelsReady = matchesSong(songNow.value) && pixels?.fullyOpaque == true &&
                    (!launch.collectionEntry || (pixels.topExtension != null && pixels.bottomExtension != null))
                val liveRow = songPlayerOrigins.launchOrigin(launch, actual?.stableKey, uri)
                val mini = miniCoverSources[playerOwner]
                val source = if (pixelsReady) liveRow?.source ?: usablePlayerCoverSource(mini, playerOwner, uri) else null
                val session = playerSessions.getOrPut(playerOwner) {
                    val rowLaunch = launch.takeUnless { it.collectionEntry }
                    val sourceBounds = if (rowLaunch != null) source?.boundsInRoot ?: miniSourceCardBounds else miniSourceCardBounds
                    PlayerSurfaceSession(sourceBounds, source?.let(::PlayerCoverTransition), rowLaunch)
                }
                pendingSongPlayerOpen = null
                session.settle(appScope, 1f, motion)
            }
            var touchRefreshBoost by remember { mutableStateOf(false) }
            val touchRefreshBoostJob = remember { arrayOfNulls<Job>(1) }
            val rootBodyActivity = remember { RootBodyActivityTracker() }
            DisposableEffect(rootBodyActivity) {
                onDispose {
                    touchRefreshBoostJob[0]?.cancel(); touchRefreshBoostJob[0] = null
                    rootBodyActivity.clear()
                }
            }
            ProvideCoverAmbient(miniBarColor, enabled = true, artworkUri = song?.albumArtUri) {
                ProvideLiquidGlassMaterial {
                    Scaffold(
                        modifier = Modifier
                            .followDisplayRefreshRate()
                            .pointerInput(appScope, rootBodyActivity) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    touchRefreshBoostJob[0]?.cancel()
                                    touchRefreshBoostJob[0] = null
                                    touchRefreshBoost = true
                                    rootBodyActivity.beginTouch()
                                    try {
                                        do {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                        } while (event.changes.any { it.pressed })
                                    } finally {
                                        rootBodyActivity.endTouch()
                                        touchRefreshBoostJob[0]?.cancel()
                                        touchRefreshBoostJob[0] = appScope.launch {
                                            delay(600L)
                                            touchRefreshBoost = false
                                        }
                                    }
                                }
                            }
                            .motionFrameRate {
                                touchRefreshBoost ||
                                    rootCardState.motionActive ||
                                    topLevelPagerState.isScrollInProgress ||
                                    topLevelPagerDragged.value ||
                                    (playerSession != null && (playerSession.progress in 0.001f..0.999f || playerSession.gestureOrigin != null || playerSession.backPreviewFraction > 0.0001f)) ||
                                    (immersiveRouteVisible && !playerOwnsInput && (isPlayingState.value || immersiveScenePresence.value in 0.001f..0.999f ||
                                        (linkedHomeImmersiveBar && immersivePlaybackBarLink.progress() in 0.001f..0.999f))) ||
                                    (!chromeScrollMotion.isHeld && chromeScrollMotion.horizontalProgress in 0.001f..0.999f) ||
                                    (!chromeScrollMotion.isHeld && chromeScrollMotion.verticalProgress in 0.001f..0.999f) ||
                                    (queueSurfacePresent && (showQueue != queueSurfacePresent || queueSourceReturnPending))
                            },
                        containerColor = LocalCoverAmbient.current?.let(::coverAmbientBase)
                            ?: coverAmbientBase(coverAmbientHue(miniBarColor)),
                        contentWindowInsets = WindowInsets(0.dp),
                        bottomBar = {},
                    ) { padding ->
                        GlassBackgroundSurface(
                            allowHalfFilterSampling = true,
                            replayDirectly = false,
                            modifier = Modifier
                                .fillMaxSize()
                                .trackSurfaceSource()
                                .semantics { testTagsAsResourceId = true }
                                .testTag(
                                    when {
                                        !measureHomeStartup -> "startup_not_sampled"
                                        startupVisualReady -> "startup_ready"
                                        else -> "startup_loading"
                                    },
                                )
                                .padding(padding)
                                .onGloballyPositioned { rootGestureOrigin = it.positionInRoot() }
                                .then(
                                    if (rootArchiveRim != null && isTopLevelRoute)
                                        Modifier.observeRootArchiveRimTouch(rootArchiveRim) {
                                            topLevelPagerState.currentPage == SongChromeDestination.Archive.ordinal
                                        } else Modifier,
                                )
                                .then(
                                    if (rootHomeRim != null && isTopLevelRoute)
                                        Modifier.observeRootArchiveRimTouch(rootHomeRim) {
                                            topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal
                                        } else Modifier,
                                )
                                .then(
                                    if (rootImmersiveEntryOverlay != null && isTopLevelRoute)
                                        Modifier.observeRootImmersiveEntryTouch(rootImmersiveEntryOverlay) {
                                            topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal
                                        } else Modifier,
                                )
                                .pointerInput(currentRoute, isTopLevelRoute, playerOwnsInput) {
                                    awaitEachGesture {
                                        val firstDown = awaitFirstDown(
                                            requireUnconsumed = false,
                                            pass = PointerEventPass.Initial,
                                        )
                                        pagerTapRecovery.cancelGesture()
                                        val downInRoot = firstDown.position + rootGestureOrigin
                                        val playbackBounds = if (currentImmersiveCardProgress >= .5f)
                                            immersiveSourceCardBounds else miniSourceCardBounds
                                        if (queueOwnsInputNow.value() &&
                                            queueSurfaceBounds?.contains(downInRoot) != true &&
                                            playbackBounds?.contains(downInRoot) != true) {
                                            firstDown.consume()
                                            showQueue = false
                                            do {
                                                val outsideEvent = awaitPointerEvent(PointerEventPass.Initial)
                                                outsideEvent.changes.forEach { it.consume() }
                                            } while (outsideEvent.changes.any { it.pressed })
                                            return@awaitEachGesture
                                        }
                                        if ((!isTopLevelRoute && !immersivePlayerVisible) || playerOwnsInput || firstDown.isConsumed)
                                            return@awaitEachGesture
                                        val stageBoundsAtStart = immersiveStageGestureBounds
                                        val stageOwnsPinch = immersivePlayerVisible && !showQueue &&
                                            stageBoundsAtStart?.contains(firstDown.position + rootGestureOrigin) == true
                                        var stageGestureCancelled = false
                                        var maximumPointerCount = 1

                                        do {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            val pressed = event.changes.filter { it.pressed }
                                            maximumPointerCount = maxOf(maximumPointerCount, pressed.size)

                                            if (stageOwnsPinch && maximumPointerCount >= 2) {
                                                if (pressed.any {
                                                        !it.previousPressed &&
                                                            stageBoundsAtStart?.contains(it.position + rootGestureOrigin) != true
                                                    }) {
                                                    stageGestureCancelled = true
                                                }
                                                if (stageGestureCancelled) event.changes.forEach { it.consume() }
                                            }

                                            if (maximumPointerCount >= 2 && !stageOwnsPinch) {
                                                // 第二根手指出现后立即拦截整段手势，避免缩放同时点中下层卡片。
                                                event.changes.forEach { it.consume() }
                                            }
                                        } while (event.changes.any { it.pressed })
                                    }
                                },
                        ) {
                            val rootBodyBackdrop = LocalCoverBackdrop.current
                            val commentsBodyOwnerView = LocalView.current
                            val commentsBodyOwnerLocation = remember { IntArray(2) }
                            val commentsBodyEntry = backStackEntry
                            val currentEntryLifecycle = commentsBodyEntry?.lifecycle?.currentStateAsState()?.value
                            val rasterizeCommentsBodyState = remember { mutableStateOf(false) }
                            val selectedCommentsRequest = remember { mutableStateOf(false) }
                            val commentsBodyEnvironmentEligible = Build.VERSION.SDK_INT >= 33 &&
                                currentRoute == CatalogRoutes.ALBUM_PATTERN &&
                                currentEntryLifecycle == Lifecycle.State.RESUMED &&
                                commentsBodyEntry != null && visibleEntries.isNotEmpty() &&
                                visibleEntries.all { it.id == commentsBodyEntry.id } && !playerTransitionVisible
                            CompositionLocalProvider(
                                LocalGlassBackgroundBackdrop provides rootBodyBackdrop,
                                LocalCoverBackdrop provides rootBodyBackdrop,
                                LocalPopupCoverBackdrop provides rootBodyBackdrop,
                            ) {
                                IsolatedAppRootScope {
                                    AppGlobalDialogsHost(
                                        updateViewModel = updateViewModel,
                                        topLevelPagerState = topLevelPagerState,
                                        currentRoute = currentRoute,
                                        startupReady = startupReady,
                                        startupVisualReady = startupVisualReady,
                                        accountOwnsInput = accountOwnsInput,
                                        homeSearchActive = homeSearchActive,
                                        homeModuleTrayVisible = homeModuleTrayVisible,
                                        queueOwnsInput = queueOwnsInput,
                                        playerTransitionVisible = playerTransitionVisible,
                                        playerOwnsInput = playerOwnsInput,
                                        miniBarColor = miniBarColor,
                                    )
                                }
                            }
                            Box(Modifier.fillMaxSize()) {
                                CatalogNavigationHost(
                                    commentsVisibilityRequest = selectedCommentsRequest,
                                    onOpenArtist = openArtist@{
                                        existingCatalogEntry(it.stableKey)?.let { entry ->
                                            resumeCatalogEntry(entry)
                                            return@openArtist
                                        }
                                        val anchor = surfaceSource.recentAnchor()
                                        val fromEntry = navController.currentBackStackEntry
                                        val from = fromEntry?.id
                                        val fromRootPage = topLevelPagerState.currentPage.takeIf { fromEntry?.destination?.route == Routes.ROOT }
                                        navigateTo(CatalogRoutes.artist(it))
                                        navController.currentBackStackEntry?.id?.takeIf { id -> id != from }?.let { id ->
                                            catalogOriginAnchors[id] = anchor
                                            if (fromRootPage != null) catalogOriginPages[id] = fromRootPage
                                        }
                                    },
                                    onOpenAlbum = openAlbum@{
                                        existingCatalogEntry(it.stableKey)?.let { entry ->
                                            resumeCatalogEntry(entry)
                                            return@openAlbum
                                        }
                                        val anchor = surfaceSource.recentAnchor()
                                        val fromEntry = navController.currentBackStackEntry
                                        val from = fromEntry?.id
                                        val fromRootPage = topLevelPagerState.currentPage.takeIf { fromEntry?.destination?.route == Routes.ROOT }
                                        navigateTo(CatalogRoutes.album(it))
                                        navController.currentBackStackEntry?.id?.takeIf { id -> id != from }?.let { id ->
                                            catalogOriginAnchors[id] = anchor
                                            if (fromRootPage != null) catalogOriginPages[id] = fromRootPage
                                        }
                                    },
                                    onOpenPublicPlaylist = openPlaylist@{ selected ->
                                        val from = navController.currentBackStackEntry ?: return@openPlaylist
                                        if (from.destination.route !in setOf(Routes.ROOT, Routes.SEARCH) || !isCurrentOwner(from.id)) return@openPlaylist
                                        if (!selected.isPublicPlaylistResult()) return@openPlaylist
                                        val key = "catalog:${selected.searchResultKey}"
                                        val anchor = surfaceSource.returnAnchor(key)
                                        val fromRootPage = topLevelPagerState.currentPage.takeIf { from.destination.route == Routes.ROOT }
                                        navigateTo(Routes.platformPlaylist(selected, fromSearch = true), from.id)
                                        navController.currentBackStackEntry?.takeIf { it.id != from.id }?.let {
                                            cardPageOpeners[it.id] = CardPageOpener(key, anchor, originPage = fromRootPage)
                                        }
                                    },
                                    onPrepareSongOpen = { target, album, pickerHandoff, returnSource ->
                                        val requestOwner = navController.currentBackStackEntry?.id
                                        val anchor = pickerHandoff?.entryAnchor
                                            ?: returnSource?.menuHandoff?.takeIf { it.retainForReturn }?.entryAnchor
                                            ?: surfaceSource.recentAnchor()
                                        val returnTarget = returnSource?.anchor ?: surfaceSource.recentAnchorReturnTarget()
                                        val point = anchor?.center ?: surfaceSource.recent()
                                        val x = (point?.x ?: chromeView.width / 2f) / chromeView.width.coerceAtLeast(1)
                                        val y = (point?.y ?: chromeView.height.toFloat()) / chromeView.height.coerceAtLeast(1)
                                        val open: (CatalogArtist?) -> Unit = open@{ selectedArtist ->
                                            val sourceEntry = navController.currentBackStackEntry
                                            val from = sourceEntry?.id
                                            if (from == null || from != requestOwner || !isCurrentOwner(requestOwner)) {
                                                returnSource?.menuHandoff?.complete()
                                                return@open
                                            }
                                            val identity = CatalogRoutes.songDestinationKey(target, album, selectedArtist)
                                            identity?.let { existingCatalogEntry(it) }?.let { existing ->
                                                returnSource?.menuHandoff?.complete()
                                                resumeCatalogEntry(existing)
                                                return@open
                                            }
                                            val barTransfer = sourceEntry.takeIf {
                                                it.destination.route == Routes.IMMERSIVE &&
                                                    surfaceSource.returnAnchor("immersive-queue:${it.id}") != null
                                            }?.let { ImmersiveCatalogBarHandoff(it.id, linkedHomeImmersiveBar) }
                                            if (barTransfer != null) immersiveCatalogBar = barTransfer
                                            navigateTo(CatalogRoutes.song(target, album, x, y, selectedArtist), requestOwner)
                                            val destinationId = navController.currentBackStackEntry?.id?.takeIf { id -> id != from }
                                            if (destinationId != null) barTransfer?.destinationOwner = destinationId
                                            else if (immersiveCatalogBar === barTransfer) immersiveCatalogBar = null
                                            destinationId?.let { id ->
                                                returnSource?.onPageOpened?.invoke()
                                                catalogOriginAnchors[id] = anchor
                                                if (sourceEntry.destination.route == Routes.ROOT) {
                                                    catalogOriginPages[id] = topLevelPagerState.currentPage
                                                }
                                                catalogSongReturnTargets[id] = returnTarget
                                                returnSource?.menuHandoff?.let { catalogMenuHandoffs[id] = it }
                                                if (returnSource?.menuHandoff?.retainForReturn == false &&
                                                    sourceEntry.destination.route in setOf(
                                                        Routes.PLAYLIST_PATTERN, Routes.NETEASE_PLAYLIST_PATTERN, Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN,
                                                    )
                                                ) catalogReturnPlaylistOwners[id] = sourceEntry.id
                                            }
                                            if (destinationId == null) returnSource?.menuHandoff?.complete()
                                            if (pickerHandoff != null && selectedArtist != null) {
                                                navController.currentBackStackEntry?.id?.let { destination ->
                                                    pickerHandoff.bindDestination(destination)
                                                    if (pickerHandoff.destinationOwner == destination && destination != pickerHandoff.sourceOwner) {
                                                        catalogPickerPageHandoffs[destination] = pickerHandoff
                                                    }
                                                }
                                            }
                                        }
                                        open
                                    },
                                    routeKey = backStackEntry?.id,
                                    entryKeyProvider = { navController.currentBackStackEntry?.id },
                                    currentDetailMatches = { navController.currentBackStackEntry?.catalogIdentity() == it },
                                    liveEntryKeys = allEntries.map { it.id }.toSet(),
                                    visibleEntryKeys = visibleEntries.map { it.id }.toSet(),
                                    glassColor = miniBarColor,
                                    hasSourcePlaybackBar = { owner ->
                                        immersiveCatalogBar == null && owner == playerOwner && showMiniPlayer && !immersiveRouteVisible &&
                                            song != null && playerSessions[owner]?.present != true
                                    },
                                    sourcePlaybackBar = { owner, modifier ->
                                        val bottomPadding = remember(owner) { miniPlayerBottomPadding }
                                        miniPlayerContent(
                                            owner,
                                            modifier.testTag("artist_picker_mini_player")
                                                .padding(
                                                    start = PlaybackDockHorizontalPadding, end = PlaybackDockHorizontalPadding,
                                                    top = 8.dp, bottom = bottomPadding,
                                                )
                                                .sourceInputEnabled(false).clearAndSetSemantics { },
                                            true, { true }, false,
                                        )
                                    },
                                ) {
                                    ReducedBackPreview(gesture = pageBackGesture) {
                                        val nativeBackGesture = LocalPageBackGesture.current
                                        Box(Modifier.fillMaxSize()) {
                                            val renderPlayerSurface: @Composable (String) -> Unit = { owner ->
                                                AppFullPlayerSurface(
                                                    owner = owner,
                                                    playerSessions = playerSessions,
                                                    playerSurfaceSlots = playerSurfaceSlots,
                                                    playerSaveableState = playerSaveableState,
                                                    playerHostOrigins = playerHostOrigins,
                                                    playerHostSize = playerHostSize,
                                                    onPlayerHostSizeChange = { playerHostSize = it },
                                                    playerOwner = playerOwner,
                                                    song = song,
                                                    transportSongKey = transportSongKey,
                                                    transportArtworkUri = transportArtworkUri,
                                                    playerLyricsSelected = playerLyricsSelected,
                                                    onPlayerLyricsSelectedChange = { playerLyricsSelected = it },
                                                    playerViewModel = playerViewModel,
                                                    navController = navController,
                                                    appScope = appScope,
                                                    preparePlayerReturn = ::preparePlayerReturn,
                                                    closePlayerSession = ::closePlayerSession,
                                                    isCurrentOwner = ::isCurrentOwner,
                                                    navigateBack = ::navigateBack,
                                                    openImmersive = ::openImmersive,
                                                )
                                            }
                                            val rootInputActive = rootInputReady && !playerOwnsInput
                                            val rootPagerInputAllowed = rootPagerUserInputEnabled(
                                                rootInputActive, homeSearchActive || homeModuleTrayVisible, accountOwnsInput, librarySearchActive,
                                                immersiveInteractionActive && immersivePlayerVisible,
                                            )
                                            val rootTapAllowedNow = rememberUpdatedState<() -> Boolean> {
                                                rootPagerUserInputEnabled(
                                                    rootInputActive, homeSearchActive || homeModuleTrayVisible, accountOwnsInput,
                                                    librarySearchActive, immersiveInteractionActive && immersivePlayerVisible,
                                                )
                                            }
                                            AppArchiveMonthObservationLease(
                                                rootEntry = rootEntry,
                                                topLevelPagerState = topLevelPagerState,
                                                appLifecycle = appLifecycle,
                                                eligible = rootDirectDraw && rootPagerInputAllowed && !rootCardState.present &&
                                                    !playerTransitionVisible && !queueSurfacePresent && !queueOwnsInput && !rootAccountsVisible,
                                            )
                                            val renderRootBody: @Composable () -> Unit = {
                                                AppRootPagerBody(
                                                    rootEntry = rootEntry,
                                                    rootAccountViewModel = rootAccountViewModel,
                                                    topLevelSearchViewModel = topLevelSearchViewModel,
                                                    updateViewModel = updateViewModel,
                                                    topLevelPagerState = topLevelPagerState,
                                                    topLevelPagerDragged = topLevelPagerDragged,
                                                    archiveWasComposed = archiveWasComposed,
                                                    archiveRetention = archiveRetention,
                                                    pagerTapRecovery = pagerTapRecovery,
                                                    pagerPageRequests = pagerPageRequests,
                                                    chromeScrollMotion = chromeScrollMotion,
                                                    rootScrollAtTop = rootScrollAtTop,
                                                    rootSettingsOverviewIdle = rootSettingsOverviewIdle,
                                                    rootCardState = rootCardState,
                                                    rootHomeRim = rootHomeRim,
                                                    rootArchiveRim = rootArchiveRim,
                                                    homeBackdropExposedState = homeBackdropExposedState,
                                                    libraryPagerExposedState = libraryPagerExposedState,
                                                    archivePagerExposedState = archivePagerExposedState,
                                                    isTopLevelRoute = isTopLevelRoute,
                                                    rootDirectDraw = rootDirectDraw,
                                                    rootPagerInputAllowed = rootPagerInputAllowed,
                                                    rootTapAllowedNow = rootTapAllowedNow,
                                                    queueOwnsInputNow = queueOwnsInputNow,
                                                    playerOwnsInput = playerOwnsInput,
                                                    playerTransitionVisible = playerTransitionVisible,
                                                    accountOwnsInput = accountOwnsInput,
                                                    homeSearchActive = homeSearchActive,
                                                    librarySearchActive = librarySearchActive,
                                                    homeModuleTrayVisible = homeModuleTrayVisible,
                                                    widgetStudioVisible = widgetStudioVisible,
                                                    miniBarColor = miniBarColor,
                                                    song = song,
                                                    homeMiniHeight = homeMiniHeight,
                                                    topLevelContentBottomPadding = topLevelContentBottomPadding,
                                                    homeBrowseBottomPadding = homeBrowseBottomPadding,
                                                    appScope = appScope,
                                                    isCurrentOwner = ::isCurrentOwner,
                                                    finishRetiringRootCard = ::finishRetiringRootCard,
                                                    navigateTo = ::navigateTo,
                                                    openCardPage = ::openCardPage,
                                                    openLocalLibraryDetail = ::openLocalLibraryDetail,
                                                    openImmersive = ::openImmersive,
                                                    showTopLevelPage = ::showTopLevelPage,
                                                    openRootAccounts = ::openRootAccounts,
                                                    onHomeContentReady = { homeContentReady = it },
                                                    onHomeSearchVisibilityChanged = { homeSearchActive = it },
                                                    onHomeTrayVisibilityChanged = { homeModuleTrayVisible = it },
                                                    onLibrarySearchVisibilityChanged = { librarySearchActive = it },
                                                    onSourceLoginRequest = { sourceLoginRequest = it },
                                                )
                                            }
                                            val cardUnderlayLayer = rememberGraphicsLayer()
                                            val cardUnderlay = remember(cardUnderlayLayer) {
                                                CoverBackdrop(cardUnderlayLayer, allowHalfFilterSampling = true)
                                            }
                                            val foregroundMenuVisible = foregroundMenuOwner?.let {
                                                surfaceSource.inlineMenus.forHost(it, foreground = true).isNotEmpty()
                                            } == true
                                            val rootButtonCardBackdrop = cardUnderlay.takeIf { Build.VERSION.SDK_INT >= 31 }
                                            DisposableEffect(surfaceSource, rootButtonCardBackdrop) {
                                                surfaceSource.inlineMenus.rootButtonCardBackdrop = rootButtonCardBackdrop
                                                onDispose {
                                                    if (surfaceSource.inlineMenus.rootButtonCardBackdrop === rootButtonCardBackdrop) {
                                                        surfaceSource.inlineMenus.rootButtonCardBackdrop = null
                                                    }
                                                }
                                            }
                                            var actionNoticePresent by remember { mutableStateOf(false) }
                                            val buttonCardBackdrop = rootButtonCardBackdrop.takeIf {
                                                rootCardState.present || rootAccountsVisible || showQueue || queueSourceReturnPending ||
                                                    queueSurfacePresent || foregroundMenuVisible || actionNoticePresent ||
                                                    coverPreviewOverlayHost.content != null ||
                                                    surfaceSource.inlineMenus.hasStandaloneBackdropConsumers
                                            }
                                            if (rootImmersiveEntryOverlay != null) {
                                                val overlayDensity = LocalDensity.current
                                                val statusBarTopPx = WindowInsets.statusBars.getTop(overlayDensity).toFloat()
                                                val topSafeBottomPx = statusBarTopPx + with(overlayDensity) { 108.dp.toPx() }
                                                val bottomApronPx = with(overlayDensity) { 40.dp.toPx() }
                                                SideEffect { rootImmersiveEntryOverlay.bottomApronPx = bottomApronPx }
                                                val canProjectImmersiveEntry by rememberUpdatedState<() -> Boolean> {
                                                    val homePage = SongChromeDestination.Home.ordinal
                                                    rootDirectDraw && rootInputActive && rootWindowInfo.isWindowFocused &&
                                                        motion.spatialMotionEnabled && !playerTransitionVisible &&
                                                        buttonCardBackdrop == null && !foregroundMenuVisible && !accountOwnsInput &&
                                                        !settingsPopupVisible && !homeModuleTrayVisible && !actionNoticePresent &&
                                                        !homeSearchActive && !librarySearchActive && !immersiveRouteVisible &&
                                                        routeChromeMotion.value() == 1f && !topLevelPagerState.isScrollInProgress &&
                                                        !topLevelPagerDragged.value &&
                                                        topLevelPagerState.currentPage == homePage && topLevelPagerState.targetPage == homePage &&
                                                        topLevelPagerState.settledPage == homePage && topLevelPagerState.currentPageOffsetFraction == 0f
                                                }
                                                val topSafeBottomReader by rememberUpdatedState<() -> Float> { topSafeBottomPx }
                                                val bottomChromeTopReader by rememberUpdatedState<() -> Float> {
                                                    miniSourceCardBounds?.top ?: Float.NaN
                                                }
                                                val requireBottomChromeReader by rememberUpdatedState<() -> Boolean> { showMiniPlayer }
                                                DisposableEffect(rootImmersiveEntryOverlay, rootHomeRim) {
                                                    val ready = { canProjectImmersiveEntry() }
                                                    val topSafe = { topSafeBottomReader() }
                                                    val chromeTop = { bottomChromeTopReader() }
                                                    val requireChrome = { requireBottomChromeReader() }
                                                    val outsideSamples = rootHomeRim?.let { rim -> { target: Rect -> rim.isOutsideGlassSamples(target) } }
                                                    rootImmersiveEntryOverlay.pageReady = ready
                                                    rootImmersiveEntryOverlay.topSafeBottomProvider = topSafe
                                                    rootImmersiveEntryOverlay.bottomChromeTopProvider = chromeTop
                                                    rootImmersiveEntryOverlay.requireBottomChromeTop = requireChrome
                                                    rootImmersiveEntryOverlay.outsideGlassSamplesProvider = outsideSamples
                                                    onDispose {
                                                        if (rootImmersiveEntryOverlay.pageReady === ready) rootImmersiveEntryOverlay.pageReady = null
                                                        if (rootImmersiveEntryOverlay.topSafeBottomProvider === topSafe) {
                                                            rootImmersiveEntryOverlay.topSafeBottomProvider = null
                                                        }
                                                        if (rootImmersiveEntryOverlay.bottomChromeTopProvider === chromeTop) {
                                                            rootImmersiveEntryOverlay.bottomChromeTopProvider = null
                                                        }
                                                        if (rootImmersiveEntryOverlay.requireBottomChromeTop === requireChrome) {
                                                            rootImmersiveEntryOverlay.requireBottomChromeTop = null
                                                        }
                                                        if (rootImmersiveEntryOverlay.outsideGlassSamplesProvider === outsideSamples) {
                                                            rootImmersiveEntryOverlay.outsideGlassSamplesProvider = null
                                                        }
                                                    }
                                                }
                                            }
                                            if (rootHomeRim != null) {
                                                val canMoveHomeRim by rememberUpdatedState<() -> Boolean> {
                                                    val homePage = SongChromeDestination.Home.ordinal
                                                    rootDirectDraw && rootInputActive && rootWindowInfo.isWindowFocused &&
                                                        motion.spatialMotionEnabled && dockAccountHaloOpacity() > .001f &&
                                                        !playerTransitionVisible &&
                                                        buttonCardBackdrop == null && !foregroundMenuVisible && !accountOwnsInput && !settingsPopupVisible &&
                                                        !homeModuleTrayVisible && !actionNoticePresent && !homeSearchActive && !librarySearchActive &&
                                                        routeChromeMotion.value() == 1f && !topLevelPagerState.isScrollInProgress && !topLevelPagerDragged.value &&
                                                        topLevelPagerState.currentPage == homePage && topLevelPagerState.targetPage == homePage &&
                                                        topLevelPagerState.settledPage == homePage && topLevelPagerState.currentPageOffsetFraction == 0f
                                                }
                                                DisposableEffect(rootHomeRim) {
                                                    val ready = { canMoveHomeRim() }
                                                    rootHomeRim.peerGeometryReady = ready
                                                    onDispose { if (rootHomeRim.peerGeometryReady === ready) rootHomeRim.peerGeometryReady = null }
                                                }
                                            }
                                            if (rootArchiveRim != null) {
                                                val canMoveRim by rememberUpdatedState<() -> Boolean> {
                                                    val archivePage = SongChromeDestination.Archive.ordinal
                                                    rootDirectDraw && rootInputActive && rootWindowInfo.isWindowFocused &&
                                                        motion.spatialMotionEnabled && dockAccountHaloOpacity() > .001f &&
                                                        !playerTransitionVisible &&
                                                        buttonCardBackdrop == null && !foregroundMenuVisible && !accountOwnsInput && !settingsPopupVisible &&
                                                        !homeModuleTrayVisible && !actionNoticePresent && !homeSearchActive && !librarySearchActive &&
                                                        routeChromeMotion.value() == 1f && !topLevelPagerState.isScrollInProgress && !topLevelPagerDragged.value &&
                                                        topLevelPagerState.currentPage == archivePage && topLevelPagerState.targetPage == archivePage &&
                                                        topLevelPagerState.settledPage == archivePage && topLevelPagerState.currentPageOffsetFraction == 0f
                                                }
                                                DisposableEffect(rootArchiveRim) {
                                                    val ready = { canMoveRim() }
                                                    rootArchiveRim.peerGeometryReady = ready
                                                    onDispose { if (rootArchiveRim.peerGeometryReady === ready) rootArchiveRim.peerGeometryReady = null }
                                                }
                                            }
                                            val barTransfer = immersiveCatalogBar
                                            val externalBarEntry = if (linkedHomeImmersiveBar || barTransfer != null) {
                                                (visibleEntries + allEntries).lastOrNull {
                                                    it.destination.route == Routes.IMMERSIVE && (barTransfer == null || barTransfer.sourceOwner == it.id)
                                                }
                                            } else null
                                            CompositionLocalProvider(
                                                LocalRootButtonCardBackdrop provides rootButtonCardBackdrop,
                                                LocalRootImmersiveEntryOverlay provides rootImmersiveEntryOverlay,
                                            ) {
                                                Box(
                                                    Modifier.fillMaxSize().then(
                                                        buttonCardBackdrop?.let { Modifier.captureGlassBackdrop(it) } ?: Modifier,
                                                    ),
                                                ) {
                                                    val skipRootBodyCapture: () -> Boolean = {
                                                        !linkedHomeImmersiveBar && immersiveRouteVisible &&
                                                            immersiveScenePresence.value >= 0.999f && !playerTransitionVisible &&
                                                            buttonCardBackdrop == null && !showQueue && !queueSurfacePresent
                                                    }
                                                    CaptureCoverBackdrop(popupSource = false, skipCapture = skipRootBodyCapture) { capture ->
                                                        val currentPlayerVisible = rememberUpdatedState<(String) -> Boolean> { owner -> playerSessions[owner]?.present == true }
                                                        val stablePlayerVisible = remember { { owner: String -> currentPlayerVisible.value(owner) } }
                                                        val currentPlayerInputActive = rememberUpdatedState<(String) -> Boolean> { owner ->
                                                            playerSessions[owner]?.let { it.present && !it.inputRetiring } == true ||
                                                                pendingSongPlayerOpen?.owner == owner
                                                        }
                                                        val stablePlayerInputActive = remember { { owner: String -> currentPlayerInputActive.value(owner) } }
                                                        val currentPlayerNavHost = rememberUpdatedState<(String) -> Boolean> { owner ->
                                                            playerSurfaceHost(owner) == PlayerSurfaceHost.NAVIGATION
                                                        }
                                                        val stablePlayerNavHost = remember { { owner: String -> currentPlayerNavHost.value(owner) } }
                                                        val currentCatalogPlaybackBar = rememberUpdatedState<@Composable (String, Modifier) -> Unit> { owner, modifier ->
                                                            if ((catalogLocalMiniOwners[owner] == true || catalogPickerPageHandoffs[owner] != null) &&
                                                                immersiveCatalogBar == null &&
                                                                owner != LocalArtistPickerPlaybackOwner.current) {
                                                                val session = playerSessions[owner]?.takeIf { it.present }
                                                                val holdingMiniGesture = session?.gestureOrigin == PlayerSurfaceGestureOrigin.MINI
                                                                val awaitingCover = session?.cover?.surfaceDecisionMade == false
                                                                val interactive = owner == playerOwner && (session == null || session.inputRetiring || holdingMiniGesture)
                                                                miniPlayerContent(
                                                                    owner,
                                                                    modifier.testTag("mini_player").navigationBarsPadding()
                                                                        .padding(
                                                                            start = PlaybackDockHorizontalPadding, end = PlaybackDockHorizontalPadding,
                                                                            top = 8.dp, bottom = miniPlayerBottomPaddingTargetDp().dp,
                                                                        )
                                                                        .onGloballyPositioned { if (owner == playerOwner) miniSourceCardBounds = it.boundsInRoot() }
                                                                        .graphicsLayer {
                                                                            alpha = if (awaitingCover) 1f else
                                                                                1f - playerControlsReveal(session?.progress ?: 0f)
                                                                        }
                                                                        .sourceInputEnabled(interactive)
                                                                        .then(if (interactive) Modifier else Modifier.clearAndSetSemantics { }),
                                                                    false, { true }, false,
                                                                )
                                                            }
                                                        }
                                                        val stableCatalogPlaybackBar = remember<@Composable (String, Modifier) -> Unit> {
                                                            { owner, modifier -> currentCatalogPlaybackBar.value(owner, modifier) }
                                                        }
                                                        val currentPlayerSurface = rememberUpdatedState<@Composable (String) -> Unit> { owner ->
                                                            if (playerSessions[owner]?.present == true) {
                                                                DisposableEffect(owner) {
                                                                    navigationPlayerHosts[owner] = (navigationPlayerHosts[owner] ?: 0) + 1
                                                                    onDispose {
                                                                        val remaining = (navigationPlayerHosts[owner] ?: 1) - 1
                                                                        if (remaining <= 0) navigationPlayerHosts.remove(owner)
                                                                        else navigationPlayerHosts[owner] = remaining
                                                                    }
                                                                }
                                                                if (playerSurfaceHost(owner) == PlayerSurfaceHost.NAVIGATION) renderPlayerSurface(owner)
                                                            }
                                                        }
                                                        val stablePlayerSurface = remember<@Composable (String) -> Unit> {
                                                            { owner -> currentPlayerSurface.value(owner) }
                                                        }
                                                        CompositionLocalProvider(
                                                            LocalPlayerSurfaceVisible provides stablePlayerVisible,
                                                            LocalPlayerSurfaceInputActive provides stablePlayerInputActive,
                                                            LocalPlayerSurfaceNavigationHost provides stablePlayerNavHost,
                                                            LocalOwnerInlineMenuExclusion provides playerOwner.takeIf {
                                                                playerSession != null && !currentPlayerInsideNavigation
                                                            },
                                                            LocalCatalogPlaybackBar provides stableCatalogPlaybackBar,
                                                            LocalPlayerSurface provides stablePlayerSurface,
                                                        ) {
                                                            val commentsBodyBasisCache = remember { arrayOfNulls<MenuBackdropBasis>(1) }
                                                            val rootOccludedByFullPlayer: () -> Boolean = {
                                                                val session = playerSession
                                                                session != null && session.present && !session.inputRetiring &&
                                                                    session.progress >= 0.999f && session.targetProgress >= 0.999f &&
                                                                    session.gestureOrigin == null &&
                                                                    session.backPreviewFraction <= 0.0001f &&
                                                                    !nativeBackGesture.dragging &&
                                                                    session.cover?.surfaceDecisionMade != false &&
                                                                    playerSurfaceHost(playerOwner) == PlayerSurfaceHost.FLOATING &&
                                                                    buttonCardBackdrop == null
                                                            }
                                                            // Kept as State<Boolean> so `rootBodyActivity.isBusy` touch/scroll flips
                                                            // only recompose `UpdateCommentsBodyRasterPolicy`, never `AppRootContent`.
                                                            val idleRootBodyEligibleState = remember(
                                                                currentRoute, currentEntryLifecycle, commentsBodyEntry, visibleEntries,
                                                                topLevelPagerState, playerTransitionVisible, immersiveRouteVisible,
                                                                homeSearchActive, librarySearchActive, accountOwnsInput, showQueue,
                                                                homeModuleTrayVisible, buttonCardBackdrop, rootWindowInfo, rootBodyActivity,
                                                            ) {
                                                                derivedStateOf {
                                                                    Build.VERSION.SDK_INT >= 33 &&
                                                                        currentRoute == Routes.ROOT &&
                                                                        rootWindowInfo.isWindowFocused &&
                                                                        currentEntryLifecycle == Lifecycle.State.RESUMED &&
                                                                        commentsBodyEntry != null && visibleEntries.isNotEmpty() &&
                                                                        visibleEntries.all { it.id == commentsBodyEntry.id } &&
                                                                        !playerTransitionVisible &&
                                                                        !immersiveRouteVisible &&
                                                                        !homeSearchActive && !librarySearchActive &&
                                                                        !accountOwnsInput && !showQueue && !homeModuleTrayVisible &&
                                                                        buttonCardBackdrop == null &&
                                                                        !nativeBackGesture.dragging &&
                                                                        !topLevelPagerState.isScrollInProgress &&
                                                                        topLevelPagerState.currentPageOffsetFraction == 0f &&
                                                                        !rootBodyActivity.isBusy
                                                                }
                                                            }
                                                            UpdateCommentsBodyRasterPolicy(
                                                                rootBodyBackdrop, rasterizeCommentsBodyState,
                                                                selectedCommentsRequest, commentsBodyEnvironmentEligible,
                                                                idleRootBodyEligibleState, rootBodyActivity,
                                                            )
                                                            Box(
                                                                Modifier.fillMaxSize().testTag("root_body_backdrop_source")
                                                                    .drawWithContent {
                                                                        if (rootOccludedByFullPlayer()) return@drawWithContent
                                                                        rootBodyActivity.liveTransformSerial
                                                                        val rasterizeCommentsBody = rasterizeCommentsBodyState.value
                                                                        val layer = rootBodyBackdrop?.layer
                                                                        val width = size.width
                                                                        val height = size.height
                                                                        val bounded = width.isFinite() && height.isFinite() &&
                                                                            width > 0f && height > 0f && width <= 4096f && height <= 4096f &&
                                                                            kotlin.math.ceil(width.toDouble()).toLong() *
                                                                            kotlin.math.ceil(height.toDouble()).toLong() * 4L <= 20L * 1024L * 1024L
                                                                        val coordinates = if (rasterizeCommentsBody) rootBodyBackdrop?.coordinates else null
                                                                        val ownerView = if (rasterizeCommentsBody) rootBodyBackdrop?.ownerView else null
                                                                        val attached = coordinates?.isAttached == true && ownerView === commentsBodyOwnerView &&
                                                                            ownerView?.isAttachedToWindow == true
                                                                        val basis = if (attached) coordinates?.liveMenuBasis(commentsBodyBasisCache[0]).also { commentsBodyBasisCache[0] = it } else null
                                                                        val unitIntegerBasis = basis != null &&
                                                                            basis.x == Offset(1f, 0f) && basis.y == Offset(0f, 1f) &&
                                                                            basis.origin.x % 1f == 0f && basis.origin.y % 1f == 0f
                                                                        val sourceSize = if (attached) coordinates?.size else null
                                                                        val sameRecordedSize = sourceSize != null && layer?.size == sourceSize &&
                                                                            sourceSize.width.toFloat() == width && sourceSize.height.toFloat() == height
                                                                        if (attached) ownerView?.getLocationOnScreen(commentsBodyOwnerLocation)
                                                                        val fullViewport = attached && basis != null &&
                                                                            basis.origin == Offset(commentsBodyOwnerLocation[0].toFloat(), commentsBodyOwnerLocation[1].toFloat()) &&
                                                                            ownerView?.width?.toFloat() == width && ownerView?.height?.toFloat() == height
                                                                        val strategy = if (rasterizeCommentsBody && bounded && unitIntegerBasis &&
                                                                            sameRecordedSize && fullViewport) LayerCompositingStrategy.Offscreen
                                                                        else LayerCompositingStrategy.Auto
                                                                        if (layer != null && layer.compositingStrategy != strategy)
                                                                            layer.compositingStrategy = strategy
                                                                        drawContent()
                                                                    }.then(capture),
                                                            ) {
                                                                if (rootEntry != null) {
                                                                    CompositionLocalProvider(
                                                                        LocalRootBodyActivityTracker provides rootBodyActivity,
                                                                    ) {
                                                                        val rootInteractive = rootInputActive
                                                                        Box(
                                                                            Modifier.fillMaxSize()
                                                                                .testTag(if (rootInNavigation) "retained_root_host" else "retained_root_parking")
                                                                                .drawWithContent {
                                                                                    if (rootDirectDraw) drawContent()
                                                                                    else if (rootInNavigation) {
                                                                                        rootSceneLayer.record {
                                                                                            this@drawWithContent.drawContent()
                                                                                        }
                                                                                        rootSceneFrames.didRecord()
                                                                                    }
                                                                                }
                                                                                .sourceInputEnabled(rootInteractive)
                                                                                .observePagerTapRecovery(
                                                                                    controller = pagerTapRecovery,
                                                                                    pagerBusy = { topLevelPagerState.isScrollInProgress },
                                                                                    allowed = { rootTapAllowedNow.value() && !queueOwnsInputNow.value() },
                                                                                    onUserInput = { busyAtDown ->
                                                                                        finishRetiringRootCard()
                                                                                        archiveRetention.release()
                                                                                        pagerPageRequests.onUserInput(busyAtDown)
                                                                                    },
                                                                                )
                                                                                .then(if (rootInteractive) Modifier else Modifier.clearAndSetSemantics { invisibleToUser() }),
                                                                        ) {
                                                                            key(rootEntry.id) {
                                                                                rootBodyOwners.add(rootEntry.id)
                                                                                RetainedRootBody(rootEntry, rootBodyState) {
                                                                                    val homeRasterSettled = remember(topLevelPagerState) {
                                                                                        derivedStateOf(structuralEqualityPolicy()) {
                                                                                            topLevelPagerState.currentPage == 0 && topLevelPagerState.targetPage == 0 &&
                                                                                                !topLevelPagerState.isScrollInProgress && topLevelPagerState.currentPageOffsetFraction == 0f
                                                                                        }
                                                                                    }
                                                                                    NavigationDestinationSurface(
                                                                                        retainedChrome = false,
                                                                                        rasterizeBody = rootDirectDraw && rootInteractive && accountOwnsInput && homeRasterSettled.value,
                                                                                    ) {
                                                                                        renderRootBody()
                                                                                    }
                                                                                }
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                                AppNavigationGraph(
                                                                    navController = navController,
                                                                    surfaceSource = surfaceSource,
                                                                    nativeBackGesture = nativeBackGesture,
                                                                    rootEntry = rootEntry,
                                                                    backStackEntry = backStackEntry,
                                                                    allEntries = allEntries,
                                                                    rootDirectDraw = rootDirectDraw,
                                                                    rootSceneLayer = rootSceneLayer,
                                                                    rootSceneFrames = rootSceneFrames,
                                                                    rootProjectionVisible = rootProjectionVisible,
                                                                    routeChromeMotion = routeChromeMotion,
                                                                    currentChromeBoundary = currentChromeBoundary,
                                                                    cardPageOpeners = cardPageOpeners,
                                                                    catalogOriginAnchors = catalogOriginAnchors,
                                                                    catalogOriginPages = catalogOriginPages,
                                                                    catalogSongReturnTargets = catalogSongReturnTargets,
                                                                    catalogReturnPlaylistOwners = catalogReturnPlaylistOwners,
                                                                    catalogMenuHandoffs = catalogMenuHandoffs,
                                                                    catalogPickerPageHandoffs = catalogPickerPageHandoffs,
                                                                    playerSessions = playerSessions,
                                                                    immersiveViewModel = immersiveViewModel,
                                                                    immersiveSaveableState = immersiveSaveableState,
                                                                    immersiveStageBackdrops = immersiveStageBackdrops,
                                                                    immersiveOrigin = immersiveOrigin,
                                                                    immersiveOriginAnchor = immersiveOriginAnchor,
                                                                    immersiveReturnKey = immersiveReturnKey,
                                                                    immersivePlayerOpener = immersivePlayerOpener,
                                                                    onClearImmersivePlayerOpener = { immersivePlayerOpener = null },
                                                                    linkedHomeImmersiveBar = linkedHomeImmersiveBar,
                                                                    immersiveCatalogBar = immersiveCatalogBar,
                                                                    immersivePlaybackBarLink = immersivePlaybackBarLink,
                                                                    immersiveScenePresence = immersiveScenePresence,
                                                                    currentImmersiveSceneOwner = currentImmersiveSceneOwner,
                                                                    settledBarOwner = settledBarOwner,
                                                                    immersivePlayerVisible = immersivePlayerVisible,
                                                                    playerTransitionVisible = playerTransitionVisible,
                                                                    immersivePlayerExtra = immersivePlayerExtra,
                                                                    showQueue = showQueue,
                                                                    song = song,
                                                                    paletteColors = paletteColors,
                                                                    miniBarColor = miniBarColor,
                                                                    appScope = appScope,
                                                                    pagerShiftForOrigin = ::pagerShiftForOrigin,
                                                                    isCurrentOwner = ::isCurrentOwner,
                                                                    navigateTo = ::navigateTo,
                                                                    navigateBack = ::navigateBack,
                                                                    showTopLevelPage = ::showTopLevelPage,
                                                                    existingCatalogEntry = ::existingCatalogEntry,
                                                                    resumeCatalogEntry = ::resumeCatalogEntry,
                                                                    onImmersiveInteractionChange = { immersiveInteractionActive = it },
                                                                    onImmersiveStageGestureBoundsChange = { immersiveStageGestureBounds = it },
                                                                    immersivePlaybackContent = immersivePlaybackContent,
                                                                )
                                                            }
                                                        }
                                                    }
                                                    AppRootRimOverlays(
                                                        isTopLevelRoute = isTopLevelRoute,
                                                        topLevelPagerState = topLevelPagerState,
                                                        archivePagerExposedState = archivePagerExposedState,
                                                        rootArchiveRim = rootArchiveRim,
                                                        rootHomeRim = rootHomeRim,
                                                        rootImmersiveEntryOverlay = rootImmersiveEntryOverlay,
                                                    )
                                                    AppPlayerDockOverlay(
                                                        rootEntry = rootEntry,
                                                        rootAccountViewModel = rootAccountViewModel,
                                                        topLevelPagerState = topLevelPagerState,
                                                        topLevelPagerDragged = topLevelPagerDragged,
                                                        archivePagerExposedState = archivePagerExposedState,
                                                        rootHomeRim = rootHomeRim,
                                                        rootArchiveRim = rootArchiveRim,
                                                        rootBodyBackdrop = rootBodyBackdrop,
                                                        buttonCardBackdrop = buttonCardBackdrop,
                                                        rootBodyActivity = rootBodyActivity,
                                                        rootCardHost = rootCardHost,
                                                        rootCardState = rootCardState,
                                                        rootWindowInfo = rootWindowInfo,
                                                        rootSettingsOverviewIdle = rootSettingsOverviewIdle,
                                                        playerOwner = playerOwner,
                                                        playerSession = playerSession,
                                                        playerSessions = playerSessions,
                                                        playerTransitionVisible = playerTransitionVisible,
                                                        playerOwnsInput = playerOwnsInput,
                                                        legacyPlayerPresenceState = legacyPlayerPresenceState,
                                                        catalogOwnsPlaybackBar = catalogOwnsPlaybackBar,
                                                        catalogLocalMiniOwners = catalogLocalMiniOwners,
                                                        catalogPickerPageHandoffs = catalogPickerPageHandoffs,
                                                        showMiniPlayer = showMiniPlayer,
                                                        immersiveCatalogBar = immersiveCatalogBar,
                                                        immersiveRouteVisible = immersiveRouteVisible,
                                                        immersiveReturnKey = immersiveReturnKey,
                                                        immersiveScenePresence = immersiveScenePresence,
                                                        immersiveOwnsBottom = immersiveOwnsBottom,
                                                        linkedHomeImmersiveBar = linkedHomeImmersiveBar,
                                                        homeBarUncovered = homeBarUncovered,
                                                        immersivePlaybackBarLink = immersivePlaybackBarLink,
                                                        homeMiniInputAvailable = homeMiniInputAvailable,
                                                        isTopLevelRoute = isTopLevelRoute,
                                                        rootDirectDraw = rootDirectDraw,
                                                        rootInputReady = rootInputReady,
                                                        homeModuleTrayVisible = homeModuleTrayVisible,
                                                        widgetStudioCurrent = widgetStudioCurrent,
                                                        widgetStudioVisible = widgetStudioVisible,
                                                        homeSearchActive = homeSearchActive,
                                                        librarySearchActive = librarySearchActive,
                                                        accountOwnsInput = accountOwnsInput,
                                                        rootAccountsVisible = rootAccountsVisible,
                                                        settingsPopupVisible = settingsPopupVisible,
                                                        queueOwnsInput = queueOwnsInput,
                                                        queueOwnsInputNow = queueOwnsInputNow,
                                                        chromeScrollMotion = chromeScrollMotion,
                                                        routeChromeMotion = routeChromeMotion,
                                                        routeChromeInputHidden = routeChromeInputHidden,
                                                        miniPlayerBottomPadding = miniPlayerBottomPadding,
                                                        song = song,
                                                        publishedMiniOwner = publishedMiniOwner,
                                                        liveMiniCover = liveMiniCover,
                                                        miniCoverSources = miniCoverSources,
                                                        accountHaloPhase = accountHaloPhase,
                                                        dockAccountHaloOpacity = ::dockAccountHaloOpacity,
                                                        reuseRootChromeMapping = reuseRootChromeMapping,
                                                        onMiniSourceCardBoundsChange = { miniSourceCardBounds = it },
                                                        showTopLevelPage = ::showTopLevelPage,
                                                        openRootAccounts = ::openRootAccounts,
                                                        miniPlayerContent = miniPlayerContent,
                                                    )
                                                    externalBarEntry?.let { entry ->
                                                        val homeLinked = barTransfer?.sourceLinkedToHome ?: linkedHomeImmersiveBar
                                                        val sourceBackdrop = if (homeLinked) rootBodyBackdrop
                                                        else immersiveStageBackdrops[entry.id] ?: rootBodyBackdrop
                                                        CompositionLocalProvider(
                                                            LocalViewModelStoreOwner provides entry,
                                                            LocalLifecycleOwner provides entry,
                                                            LocalSavedStateRegistryOwner provides entry,
                                                            LocalSurfaceOwner provides entry.id,
                                                            LocalOwnerInlineMenuExclusion provides playerOwner.takeIf {
                                                                playerSession != null && !currentPlayerInsideNavigation
                                                            },
                                                            LocalCoverBackdrop provides sourceBackdrop,
                                                            LocalPopupCoverBackdrop provides sourceBackdrop,
                                                            LocalGlassBackgroundBackdrop provides sourceBackdrop,
                                                        ) {
                                                            if (playerSessions[entry.id]?.present != true) PageMenuUnderlay(entry.id)
                                                            immersivePlaybackContent(entry.id, homeLinked)
                                                        }
                                                    }
                                                }
                                            }
                                            rootEntry?.let { OwnerInlineMenuHost("root-chrome:${it.id}") }
                                            if (externalBarEntry != null) {
                                                CompositionLocalProvider(
                                                    LocalOwnerInlineMenuExclusion provides playerOwner.takeIf {
                                                        playerSession != null && !currentPlayerInsideNavigation
                                                    },
                                                ) {
                                                    OwnerInlineMenuHost(externalBarEntry.id)
                                                }
                                            }
                                            AppQueueOverlayHost(
                                                queueBackDispatcherOwner = queueBackDispatcherOwner,
                                                queueNavigationEventDispatcherOwner = queueNavigationEventDispatcherOwner,
                                                playerViewModel = playerViewModel,
                                                navController = navController,
                                                chromeView = chromeView,
                                                song = song,
                                                miniBarColor = miniBarColor,
                                                showQueue = showQueue,
                                                onShowQueueChange = { showQueue = it },
                                                showMiniPlayer = showMiniPlayer,
                                                queueOwnsInput = queueOwnsInput,
                                                queueOwnsInputNow = queueOwnsInputNow,
                                                queueInputOwner = queueInputOwner,
                                                queueBarMorphActive = queueBarMorphActive,
                                                queuePreserveSourceCorners = queuePreserveSourceCorners,
                                                queueSourceReturnPending = queueSourceReturnPending,
                                                onQueueSourceReturnPendingChange = { queueSourceReturnPending = it },
                                                queueDrawStart = queueDrawStart,
                                                queueSourcePoint = queueSourcePoint,
                                                queueSourceAnchor = queueSourceAnchor,
                                                queueAnchorTarget = queueAnchorTarget,
                                                queueButtonAnchor = queueButtonAnchor,
                                                queueButtonReturnTarget = queueButtonReturnTarget,
                                                queueProgressReader = queueProgressReader,
                                                queueTrackMorph = queueTrackMorph,
                                                onQueueSurfacePresentChange = { queueSurfacePresent = it },
                                                onQueueSurfaceBoundsChange = { queueSurfaceBounds = it },
                                                catalogOwnsPlaybackBar = catalogOwnsPlaybackBar,
                                                miniPlayerBottomPadding = miniPlayerBottomPadding,
                                                immersivePlayerVisible = immersivePlayerVisible,
                                                immersivePlayerExtra = immersivePlayerExtra,
                                                buttonCardBackdrop = buttonCardBackdrop,
                                                immersiveStageBackdrops = immersiveStageBackdrops,
                                                rootBodyBackdrop = rootBodyBackdrop,
                                                playerOwnsInput = playerOwnsInput,
                                                accountOwnsInput = accountOwnsInput,
                                                homeSearchActive = homeSearchActive,
                                                librarySearchActive = librarySearchActive,
                                            )
                                            AppAccountPopupHost(
                                                rootAccountViewModel = rootAccountViewModel,
                                                rootCardHost = rootCardHost,
                                                rootCardState = rootCardState,
                                                surfaceSource = surfaceSource,
                                                buttonCardBackdrop = buttonCardBackdrop,
                                                rootBodyBackdrop = rootBodyBackdrop,
                                                miniBarColor = miniBarColor,
                                                eligible = (rootDirectDraw || committedPageReturnToRoot) && !homeSearchActive && !librarySearchActive &&
                                                    !homeModuleTrayVisible && !queueOwnsInput && !playerOwnsInput,
                                                rootAccountsVisible = rootAccountsVisible,
                                                isTopLevelRoute = isTopLevelRoute,
                                                sourceLoginRequest = sourceLoginRequest,
                                                accountHaloPhase = accountHaloPhase,
                                                onSelect = { openRootAccounts() },
                                                onCardClosed = {
                                                    chromeScrollMotion.releaseHold(resumeMotion = false)
                                                    rootCardOpenedOwner = null
                                                    rootAccountsVisible = false
                                                    sourceLoginRequest = null
                                                    homeAccountsActive = false
                                                },
                                                onLegacyDismiss = {
                                                    rootAccountsVisible = false
                                                    homeAccountsActive = false
                                                    sourceLoginRequest = null
                                                },
                                                onLoginRequestConsumed = { sourceLoginRequest = null },
                                                onLegacyPanelChanged = { legacyAccountPanel = it },
                                            )

                                            val retainedMenuOwners = catalogMenuHandoffs.values.mapNotNull { handoff ->
                                                handoff.retainedOwner?.takeIf { handoff.retainForReturn && !handoff.completed }
                                            }
                                            val retainedPickerOwners = catalogPickerPageHandoffs.values.map { it.sourceOwner }
                                            (retainedMenuOwners + retainedPickerOwners).distinct().filter { owner ->
                                                playerSessions[owner]?.present == true && playerSurfaceHost(owner) == PlayerSurfaceHost.PARKED
                                            }.forEach { owner ->
                                                allEntries.firstOrNull { it.id == owner }?.let { parkedEntry ->
                                                    key("catalog-player-parking", owner) {
                                                        CompositionLocalProvider(
                                                            LocalViewModelStoreOwner provides parkedEntry,
                                                            LocalLifecycleOwner provides parkedEntry,
                                                            LocalSavedStateRegistryOwner provides parkedEntry,
                                                            LocalSurfaceOwner provides owner,
                                                            LocalOwnerInlineMenuExclusion provides null,
                                                            LocalCoverBackdrop provides null,
                                                            LocalPopupCoverBackdrop provides null,
                                                        ) {
                                                            Box(Modifier.paintOnlyRetiringScene(true).fillMaxSize().graphicsLayer { alpha = 0f }) {
                                                                renderPlayerSurface(owner)
                                                                OwnerInlineMenuHost(owner)
                                                            }
                                                        }
                                                    }
                                                }
                                            }

                                            backStackEntry?.takeIf {
                                                it.id == playerOwner && playerSession != null &&
                                                    playerSurfaceHost(it.id) == PlayerSurfaceHost.FLOATING
                                            }?.let { entry ->
                                                CompositionLocalProvider(
                                                    LocalViewModelStoreOwner provides entry,
                                                    LocalLifecycleOwner provides entry,
                                                    LocalSavedStateRegistryOwner provides entry,
                                                    LocalSurfaceOwner provides entry.id,
                                                    LocalCoverBackdrop provides null,
                                                    LocalPopupCoverBackdrop provides null,
                                                    LocalDemoGlassRasterScale provides .5f,
                                                ) {
                                                    renderPlayerSurface(entry.id)
                                                    OwnerInlineMenuHost(entry.id)
                                                }
                                            }
                                            OwnerInlineMenuHost(foregroundMenuOwner, foreground = true, foregroundBackdrop = buttonCardBackdrop)
                                            coverPreviewOverlayHost.content?.let { coverPreview ->
                                                CompositionLocalProvider(
                                                    LocalGlassBackgroundBackdrop provides (buttonCardBackdrop ?: rootBodyBackdrop),
                                                ) {
                                                    Box(Modifier.fillMaxSize().zIndex(15f)) {
                                                        coverPreview()
                                                    }
                                                }
                                            }
                                            val coverPreviewBackdrop = coverPreviewOverlayHost.backdrop
                                            val noticeBackdrop = if (coverPreviewBackdrop != null) {
                                                coverPreviewBackdrop
                                            } else if (playerOwnsInput) {
                                                surfaceSource.inlineMenus.bodyBackdrop(playerOwner to "player")
                                            } else if (currentRoute == Routes.IMMERSIVE) {
                                                immersiveStageBackdrops[playerOwner]
                                            } else null
                                            CompositionLocalProvider(
                                                LocalGlassBackgroundBackdrop provides (noticeBackdrop ?: buttonCardBackdrop ?: rootBodyBackdrop),
                                                LocalGlassDarkInk provides if (coverPreviewBackdrop != null && coverPreviewOverlayHost.preferLightNoticeInk) {
                                                    false
                                                } else {
                                                    LocalGlassDarkInk.current
                                                },
                                            ) {
                                                TopActionNoticeHost(
                                                    modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 8.dp).zIndex(16f),
                                                    onPresentationChanged = { actionNoticePresent = it },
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
        }
    }
}
