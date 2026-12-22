package com.songguomusic.app.ui

import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.diagnostics.RenderPipelineDiagnostics
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.components.chrome.*
import com.songguomusic.app.ui.motion.*
import com.songguomusic.app.ui.screens.catalog.CatalogAlbumScreen
import com.songguomusic.app.ui.screens.catalog.CatalogArtistScreen
import com.songguomusic.app.ui.screens.catalog.CatalogEntryViewModel
import com.songguomusic.app.ui.screens.catalog.CatalogResolvingPage
import com.songguomusic.app.ui.screens.catalog.CatalogRoutes
import com.songguomusic.app.ui.screens.catalog.CatalogSongScreen
import com.songguomusic.app.ui.screens.catalog.rememberSourceCatalogNavigation
import com.songguomusic.app.ui.screens.home.DailyRecommendationScreen
import com.songguomusic.app.ui.screens.home.HomeScreen
import com.songguomusic.app.ui.screens.home.MoreRecommendationsCardSourceKey
import com.songguomusic.app.ui.screens.home.MusicTimeArchiveScreen
import com.songguomusic.app.ui.screens.home.RECOMMENDED_KIND_EXCLUSIVE
import com.songguomusic.app.ui.screens.home.RECOMMENDED_KIND_RADAR
import com.songguomusic.app.ui.screens.home.RadarPlaylistsCardSourceKey
import com.songguomusic.app.ui.screens.home.RecommendedPlaylistsScreen
import com.songguomusic.app.ui.screens.immersive.ImmersiveScreen
import com.songguomusic.app.ui.screens.immersive.ImmersiveViewModel
import com.songguomusic.app.ui.screens.library.LOCAL_CATALOG_KEY
import com.songguomusic.app.ui.screens.library.LibraryScreen
import com.songguomusic.app.ui.screens.library.OfflineCacheCardSourceKey
import com.songguomusic.app.ui.screens.library.OfflineCacheScreen
import com.songguomusic.app.ui.screens.mine.MineScreen
import com.songguomusic.app.ui.screens.mine.MineViewModel
import com.songguomusic.app.ui.screens.playlist.NeteasePlaylistScreen
import com.songguomusic.app.ui.screens.playlist.PlatformPlaylistScreen
import com.songguomusic.app.ui.screens.playlist.PlaylistScreen
import com.songguomusic.app.ui.screens.search.SearchScreen
import com.songguomusic.app.ui.screens.search.SearchViewModel
import com.songguomusic.app.ui.screens.settings.SettingsScreen
import com.songguomusic.app.ui.screens.settings.widgetStudioCardSourceKey
import com.songguomusic.app.update.UpdateViewModel
import com.songguomusic.app.widget.InAppWidgetStudioRoute
import com.songguomusic.app.widget.WidgetConfigureKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun rememberChromeRouteProgressReporter(
    motion: SongChromeRouteMotion,
    owner: String,
    eligible: Boolean,
): ((() -> Float)?) -> Unit {
    val token = remember(owner) { Any() }
    val currentEligible by rememberUpdatedState(eligible)
    var retainedProvider by remember(owner) { mutableStateOf<(() -> Float)?>(null) }
    val provider = retainedProvider
    SideEffect {
        if (eligible && provider != null) motion.bindSource(owner, token, provider)
        else motion.unbindSource(owner, token)
    }
    DisposableEffect(motion, owner, token) {
        onDispose { motion.unbindSource(owner, token) }
    }
    return remember(motion, owner, token) {
        { provider ->
            retainedProvider = provider
            if (provider == null) motion.unbindSource(owner, token)
            else if (currentEligible) motion.bindSource(owner, token, provider)
        }
    }
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun NavigationDestinationSurface(
    ambientContent: Boolean = false,
    playbackBar: Boolean = false,
    retainedChrome: Boolean = true,
    drawBackground: Boolean = true,
    rasterizeBody: Boolean = false,
    inlineChromeOutside: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val entry = LocalViewModelStoreOwner.current as? NavBackStackEntry
    val owner = entry?.id
    val playerVisible = owner != null && LocalPlayerSurfaceVisible.current(owner)
    val playerInputActive = owner != null && LocalPlayerSurfaceInputActive.current(owner)
    val rasterizeStableRootBody = rasterizeBody && android.os.Build.VERSION.SDK_INT >= 33 &&
        !retainedChrome && entry?.destination?.route == Routes.ROOT && !playerVisible &&
        !LocalWindowInfo.current.isWindowFocused
    // Root's projection replays its retained producer, which already includes this background.
    val sharedCoverBackground = entry?.destination?.route in SharedCoverBackgroundRoutes ||
        (entry?.destination?.route == Routes.ROOT && !retainedChrome)
    val customBackground = LocalCustomPageBackground.current.takeIf {
        entry?.destination?.route in CustomBackgroundPageRoutes
    }
    var pageViewport by remember { mutableStateOf(IntSize.Zero) }
    val reportViewport = LocalCustomPageBackgroundViewportReporter.current
    val backgroundFrameAspect = pageViewport.takeIf { it.width > 0 && it.height > 0 }
        ?.let { it.width.toFloat() / it.height } ?: LocalCustomPageBackgroundFrameAspectRatio.current
    val sampledBackground = sharedCoverBackground || customBackground != null
    val artworkBackground: (@Composable BoxScope.() -> Unit)? =
        if (drawBackground && customBackground != null) ({ CustomPageBackgroundImage(customBackground) }) else null
    CompositionLocalProvider(
        LocalSurfaceOwner provides owner,
        LocalDemoGlassRasterScale provides .5f,
        LocalPlaybackPageBackgroundEnabled provides sampledBackground,
        LocalCustomPageBackgroundFrameAspectRatio provides backgroundFrameAspect,
    ) {
        GlassBackgroundSurface(
            allowHalfFilterSampling = true,
            replayDirectly = !sampledBackground || !drawBackground,
            modifier = modifier
                .fillMaxSize()
                .onGloballyPositioned {
                    if (pageViewport != it.size) pageViewport = it.size
                    if (drawBackground && entry?.destination?.route in CustomBackgroundPageRoutes &&
                        it.size.width > 0 && it.size.height > 0) reportViewport(it.size)
                }
                .testTag(
                    if (retainedChrome) "navigation_surface_${entry?.destination?.route}"
                    else "retained_root_producer_surface",
                ),
            background = if (drawBackground) Modifier.pageSceneBackground(customBackground) else Modifier,
            backgroundContent = artworkBackground,
        ) {
            val pageContent: @Composable (Modifier) -> Unit = { capture ->
                CompositionLocalProvider(LocalPlayerOverlayCoversContent provides playerInputActive) {
                    Box(
                        Modifier.fillMaxSize().then(capture)
                            .then(if (drawBackground) Modifier.playbackPageBackground(cacheMapping = true) else Modifier)
                            .focusProperties {
                                if (playerInputActive) {
                                    canFocus = false
                                    enter = { FocusRequester.Cancel }
                                }
                            }
                            .then(if (playerInputActive) Modifier.clearAndSetSemantics { } else Modifier),
                    ) {
                        if (ambientContent && LocalCoverAmbient.current != null) TintedGlassContent(content) else content()
                    }
                }
            }
            // Every destination supplies its body to independent Popup windows. Keep playback bars,
            // the retained full player and PageMenuUnderlay outside this recording: a retained menu
            // snapshot reads this body and must never be captured back into the same layer.
            val layer = rememberGraphicsLayer()
            val backdrop = remember(layer) { CoverBackdrop(layer) }
            CompositionLocalProvider(LocalCoverBackdrop provides backdrop) {
                CaptureCoverBackdrop(bodyKey = owner?.let { it to "page" }) { capture ->
                    val stableRootBasisCache = remember { arrayOfNulls<MenuBackdropBasis>(1) }
                    val bodyCapture = if (!retainedChrome && entry?.destination?.route == Routes.ROOT) {
                        // Experimental original-resolution reuse for the stable Home account scene only.
                        // Geometry/attachment uncertainty returns to Auto; source cropping remains an
                        // experiment and is not claimed equivalent to the old unbounded display list.
                        Modifier.drawWithContent {
                            val width = size.width
                            val height = size.height
                            val bounded = width.isFinite() && height.isFinite() &&
                                width > 0f && height > 0f && width <= 4096f && height <= 4096f &&
                                kotlin.math.ceil(width.toDouble()).toLong() *
                                kotlin.math.ceil(height.toDouble()).toLong() * 4L <= 20L * 1024L * 1024L
                            // Read placement only, never this producer's content/recapture/geometry
                            // signals: didRecord() must not invalidate its own recording draw.
                            val sourceCoordinates = if (rasterizeStableRootBody) backdrop.coordinates else null
                            val sourceAttached = sourceCoordinates?.isAttached == true &&
                                backdrop.ownerView?.isAttachedToWindow == true
                            val basis = if (sourceAttached) sourceCoordinates?.liveMenuBasis(stableRootBasisCache[0]).also { stableRootBasisCache[0] = it } else null
                            val unitIntegerBasis = basis != null &&
                                basis.x == Offset(1f, 0f) && basis.y == Offset(0f, 1f) &&
                                basis.origin.x % 1f == 0f && basis.origin.y % 1f == 0f
                            val sameSize = sourceAttached && sourceCoordinates?.size?.let {
                                it.width.toFloat() == width && it.height.toFloat() == height && layer.size == it
                            } == true
                            // RGBA8 is a bounded estimate, not a guarantee about driver allocation.
                            layer.compositingStrategy = if (rasterizeStableRootBody && bounded && sameSize && unitIntegerBasis)
                                LayerCompositingStrategy.Offscreen else LayerCompositingStrategy.Auto
                            drawContent()
                        }.then(capture)
                    } else capture
                    pageContent(bodyCapture)
                }
                if (playbackBar) owner?.let {
                    CompositionLocalProvider(LocalGlassBackgroundBackdrop provides backdrop) {
                        LocalCatalogPlaybackBar.current(it, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
            if (retainedChrome) {
                owner?.let { LocalPlayerSurface.current(it) }
                // Full's movable slot already owns this carrier in either drawing host.
                // Pages without Full keep their ordinary owner-local menu underlay.
                if (!playerVisible && !inlineChromeOutside) PageMenuUnderlay(owner)
                // Catalog-capable menus are interactive owner-local chrome from first open. They
                // stay outside the sampled body and naturally underneath a newly pushed page.
                if (!inlineChromeOutside && (!playerVisible || owner != null && LocalPlayerSurfaceNavigationHost.current(owner)))
                    OwnerInlineMenuHost(owner)
            }
        }
    }
}

/** Top-level 4-tab pager body (Home / Library / Archive / Settings). */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun AppRootPagerBody(
    rootEntry: NavBackStackEntry?,
    rootAccountViewModel: MineViewModel?,
    topLevelSearchViewModel: SearchViewModel,
    updateViewModel: UpdateViewModel,
    topLevelPagerState: PagerState,
    topLevelPagerDragged: State<Boolean>,
    archiveWasComposed: MutableState<Boolean>,
    archiveRetention: RootArchiveRetention,
    pagerTapRecovery: PagerTapRecoveryController,
    pagerPageRequests: RootPagerPageRequestCoordinator,
    chromeScrollMotion: SongChromeScrollMotion,
    rootScrollAtTop: SnapshotStateMap<Int, Boolean>,
    rootSettingsOverviewIdle: MutableState<State<Boolean>?>,
    rootCardState: RootAccountSettingsState,
    rootHomeRim: RootArchiveSelectedRim?,
    rootArchiveRim: RootArchiveSelectedRim?,
    homeBackdropExposedState: State<Boolean>,
    libraryPagerExposedState: State<Boolean>,
    archivePagerExposedState: State<Boolean>,
    isTopLevelRoute: Boolean,
    rootDirectDraw: Boolean,
    rootPagerInputAllowed: Boolean,
    rootTapAllowedNow: State<() -> Boolean>,
    queueOwnsInputNow: State<() -> Boolean>,
    playerOwnsInput: Boolean,
    playerTransitionVisible: Boolean,
    accountOwnsInput: Boolean,
    homeSearchActive: Boolean,
    librarySearchActive: Boolean,
    homeModuleTrayVisible: Boolean,
    widgetStudioVisible: Boolean,
    miniBarColor: Color,
    song: Song?,
    homeMiniHeight: Dp,
    topLevelContentBottomPadding: Dp,
    homeBrowseBottomPadding: () -> Dp,
    appScope: CoroutineScope,
    isCurrentOwner: (String?) -> Boolean,
    finishRetiringRootCard: () -> Unit,
    navigateTo: (String, String?, Boolean) -> Unit,
    openCardPage: (String, String, String?) -> Unit,
    openLocalLibraryDetail: (String, String?) -> Unit,
    openImmersive: (Boolean, String?) -> Unit,
    showTopLevelPage: (Int, Boolean) -> Unit,
    openRootAccounts: () -> Unit,
    onHomeContentReady: (Boolean) -> Unit,
    onHomeSearchVisibilityChanged: (Boolean) -> Unit,
    onHomeTrayVisibilityChanged: (Boolean) -> Unit,
    onLibrarySearchVisibilityChanged: (Boolean) -> Unit,
    onSourceLoginRequest: (String) -> Unit,
) {
    val motion = LocalSongMotion.current
    val bodyOwner = (LocalViewModelStoreOwner.current as? NavBackStackEntry)?.id
    // Both pager surfaces share the root entry's real account controller.
    val accountViewModel = requireNotNull(rootAccountViewModel)
    ProgressivePagerMotion(topLevelPagerState) {
        val childOverscrollFactory = LocalOverscrollFactory.current
        val wallHandoff = rememberHomeWallPagerHandoff(topLevelPagerState, motion) {
            rootTapAllowedNow.value() && !queueOwnsInputNow.value()
        }
        // Native horizontal stretch can outlive its scroll mutation and claim
        // later taps as immediate drags. Pager travel still uses native physics;
        // only its edge stretch is disabled. Child lists keep their own effects.
        CompositionLocalProvider(
            LocalOverscrollFactory provides null,
            LocalHomeWallPagerHandoff provides wallHandoff,
            LocalDecorativeMotionAllowed provides (
                isTopLevelRoute && !playerOwnsInput && !accountOwnsInput &&
                    !homeSearchActive && !librarySearchActive && !homeModuleTrayVisible &&
                    LocalDecorativeMotionAllowed.current
                ),
        ) {
            val pageFling = rememberSongPagerFlingBehavior(topLevelPagerState, motion)
            HorizontalPager(
                state = topLevelPagerState,
                flingBehavior = pageFling,
                pageNestedScrollConnection = rememberSongPagerNestedScrollConnection(
                    topLevelPagerState, pageFling, wallHandoff,
                ),
                userScrollEnabled = rootPagerInputAllowed,
                modifier = Modifier.fillMaxSize().captureHomeWallPagerDrag(wallHandoff)
                    .nestedScroll(chromeScrollMotion.nestedScrollConnection),
                beyondViewportPageCount = RootPagerBeyondViewportPageCount,
            ) { page ->
                Box(
                    Modifier.fillMaxSize().drawWithContent {
                        val visibleOrMoving = page == topLevelPagerState.currentPage ||
                            topLevelPagerState.isScrollInProgress ||
                            topLevelPagerDragged.value ||
                            pagerTapRecovery.hasSynchronousHorizontalTouch ||
                            topLevelPagerState.currentPage != topLevelPagerState.settledPage ||
                            topLevelPagerState.currentPage != topLevelPagerState.targetPage ||
                            topLevelPagerState.currentPageOffsetFraction != 0f
                        if (visibleOrMoving) drawContent()
                    },
                ) {
                    ProgressivePagerPage(
                        pager = topLevelPagerState,
                        page = page,
                        allowDeferredMount = rootDirectDraw && rootPagerInputAllowed && motion.spatialMotionEnabled,
                        hasHorizontalTouch = { pagerTapRecovery.hasSynchronousHorizontalTouch },
                    ) {
                        CompositionLocalProvider(
                            LocalOverscrollFactory provides childOverscrollFactory,
                            LocalPagerTapRecovery provides rememberPagerTapRecoveryContext(
                                controller = pagerTapRecovery,
                                page = page,
                                owner = bodyOwner,
                                allowed = { rootTapAllowedNow.value() && !queueOwnsInputNow.value() && isCurrentOwner(bodyOwner) },
                                dispatch = { gestureId, targetPage, action ->
                                    val expectedGesture = gestureId ?: pagerTapRecovery.currentGestureId
                                    fun stillOwned(): Boolean = rootTapAllowedNow.value() && !queueOwnsInputNow.value() &&
                                        isCurrentOwner(bodyOwner) &&
                                        (expectedGesture == null || pagerTapRecovery.isCurrentGesture(expectedGesture))
                                    if (stillOwned()) {
                                        if (!topLevelPagerState.isScrollInProgress &&
                                            topLevelPagerState.currentPage == targetPage &&
                                            topLevelPagerState.currentPageOffsetFraction == 0f) {
                                            action()
                                        } else appScope.launch {
                                            if (!stillOwned()) return@launch
                                            // A deliberate short tap takes over the actual hit page.
                                            // Finish its small remaining travel before opening an
                                            // inline overlay that would otherwise stop at a partial page.
                                            if (alignRootPagerForTap(
                                                    pager = topLevelPagerState,
                                                    targetPage = targetPage,
                                                    durationMillis = motion.durationMillis(90).coerceAtMost(90),
                                                    isCurrent = { stillOwned() },
                                                )) {
                                                withFrameNanos { }
                                                if (stillOwned()) action()
                                            }
                                        }
                                    }
                                },
                            ),
                            LocalDemoGlassRasterScale provides .5f,
                            // Retained Root chrome keeps its appearance while covered or travelling.
                            // Input and accessibility ownership remain gated independently.
                            LocalKeepCoveredChromeAppearance provides true,
                            LocalDecorativeMotionAllowed provides (LocalDecorativeMotionAllowed.current && page == topLevelPagerState.currentPage),
                        ) {
                            when (page) {
                                0 -> CompositionLocalProvider(
                                    LocalRootArchiveSelectedRim provides rootHomeRim,
                                ) {
                                    HomeScreen(
                                        onOpenPlayer = { navigateTo(Routes.PLAYER, bodyOwner, false) },
                                        onOpenDaily = { source, collection ->
                                            val route = if (source == MusicSource.NETEASE) Routes.recommendation(source, collection.name)
                                            else Routes.daily(source)
                                            openCardPage(route, dailyCardSourceKey(source.name, collection.name), bodyOwner)
                                        },
                                        onOpenListeningHistory = { openCardPage(Routes.LISTENING_HISTORY, ListeningCardSourceKey, bodyOwner) },
                                        onOpenImmersive = { openImmersive(false, bodyOwner) },
                                        onContentReady = onHomeContentReady,
                                        onSearchVisibilityChanged = { if (it) finishRetiringRootCard(); onHomeSearchVisibilityChanged(it) },
                                        onTrayVisibilityChanged = onHomeTrayVisibilityChanged,
                                        onOpenMusicLibrary = { showTopLevelPage(1, false) },
                                        searchViewModel = topLevelSearchViewModel,
                                        accountViewModel = accountViewModel,
                                        onScrollAtTopChanged = { rootScrollAtTop[0] = it },
                                        isPageActive = isTopLevelRoute && !accountOwnsInput && topLevelPagerState.currentPage == 0 && !playerOwnsInput,
                                        isBackdropExposed = isTopLevelRoute && homeBackdropExposedState.value && !playerTransitionVisible,
                                        playbackGlassColor = miniBarColor,
                                        backgroundArtworkUri = song?.albumArtUri,
                                        contentBottomPadding = topLevelContentBottomPadding,
                                        browseBottomPadding = homeBrowseBottomPadding,
                                        onOpenPluginPlaylist = { playlist ->
                                            openCardPage(
                                                Routes.platformPlaylist(playlist),
                                                playlistCardSourceKey(playlist.source.name, playlist.id),
                                                bodyOwner,
                                            )
                                        },
                                        onOpenRecommendedPlaylists = { source, initialIndex, kind ->
                                            val sourceKey = if (kind == RECOMMENDED_KIND_RADAR) {
                                                RadarPlaylistsCardSourceKey
                                            } else {
                                                MoreRecommendationsCardSourceKey
                                            }
                                            openCardPage(
                                                Routes.recommendedPlaylists(source, initialIndex, kind),
                                                sourceKey,
                                                bodyOwner,
                                            )
                                        },
                                    )
                                }
                                1 -> {
                                    RetainRootLibraryForSettingsReturn(
                                        pager = topLevelPagerState,
                                        owner = bodyOwner,
                                        enabled = rootDirectDraw && rootPagerInputAllowed && motion.spatialMotionEnabled,
                                        dockSettingsRequest = { pagerPageRequests.dockTarget == SongChromeDestination.Settings.ordinal },
                                    )
                                    MineScreen(
                                        viewModel = accountViewModel,
                                        onScrollAtTopChanged = { rootScrollAtTop[1] = it },
                                        onOpenHome = { showTopLevelPage(0, false) },
                                        onOpenSourceLogin = { selection ->
                                            if (isCurrentOwner(bodyOwner)) {
                                                onSourceLoginRequest(selection)
                                                openRootAccounts()
                                            }
                                        },
                                        onOpenPlayer = { navigateTo(Routes.PLAYER, bodyOwner, false) },
                                        searchViewModel = topLevelSearchViewModel,
                                        onSearchVisibilityChanged = { if (it) finishRetiringRootCard(); onLibrarySearchVisibilityChanged(it) },
                                        isPageActive = isTopLevelRoute && !accountOwnsInput && libraryPagerExposedState.value && !playerOwnsInput,
                                        skipRetainedPageDraw = if (
                                            rootDirectDraw && rootPagerInputAllowed &&
                                            !rootCardState.present && !playerTransitionVisible
                                        ) {
                                            {
                                                // Keep the retained page ready for the first frame of horizontal travel.
                                                val homePage = SongChromeDestination.Home.ordinal
                                                !topLevelPagerState.isScrollInProgress &&
                                                    topLevelPagerState.currentPage == homePage &&
                                                    topLevelPagerState.settledPage == homePage &&
                                                    topLevelPagerState.targetPage == homePage &&
                                                    topLevelPagerState.currentPageOffsetFraction == 0f
                                            }
                                        } else null,
                                        onOpenLibrary = { openCardPage(Routes.LIBRARY, LibraryCardSourceKey, bodyOwner) },
                                        onOpenOfflineCache = {
                                            openCardPage(
                                                Routes.OFFLINE_CACHE,
                                                OfflineCacheCardSourceKey,
                                                bodyOwner,
                                            )
                                        },
                                        onOpenLocalAlbum = { openLocalLibraryDetail(it.stableKey, bodyOwner) },
                                        onOpenLocalArtist = { openLocalLibraryDetail(it.stableKey, bodyOwner) },
                                        onOpenPlaylist = { id -> openCardPage(Routes.playlist(id), playlistCardSourceKey("LOCAL", id.toString()), bodyOwner) },
                                        onOpenNeteasePlaylist = { id -> openCardPage(Routes.neteasePlaylist(id), playlistCardSourceKey("NETEASE", id.toString()), bodyOwner) },
                                        onOpenPlatformPlaylist = { playlist ->
                                            openCardPage(
                                                Routes.platformPlaylist(playlist),
                                                playlistCardSourceKey(playlist.source.name, playlist.id),
                                                bodyOwner,
                                            )
                                        },
                                        onOpenSettings = {
                                            if (isCurrentOwner(bodyOwner)) {
                                                showTopLevelPage(SongChromeDestination.Settings.ordinal, false)
                                            }
                                        },
                                        playbackGlassColor = miniBarColor,
                                        contentBottomPadding = topLevelContentBottomPadding,
                                        browseBottomPadding = homeBrowseBottomPadding,
                                    )
                                }
                                2 -> {
                                    val libraryPage = SongChromeDestination.Library.ordinal
                                    val homePage = SongChromeDestination.Home.ordinal
                                    fun canStayDeferred(firstHomeDrag: Boolean) = shouldDeferHiddenRootArchive(
                                        firstHomeDrag = firstHomeDrag,
                                        rootInputAvailable = isTopLevelRoute && rootPagerInputAllowed,
                                        archiveWasComposed = archiveWasComposed.value,
                                        archiveExposed = archivePagerExposedState.value,
                                        currentIsHome = topLevelPagerState.currentPage == homePage,
                                        settledIsHome = topLevelPagerState.settledPage == homePage,
                                        targetIsHomeOrLibrary = topLevelPagerState.targetPage == homePage ||
                                            topLevelPagerState.targetPage == libraryPage,
                                    )
                                    // Hold through the reverse/UP of this specific first gesture.
                                    val insertedByHomeDrag = remember(topLevelPagerState) {
                                        canStayDeferred(pagerTapRecovery.hasSynchronousHorizontalTouch)
                                    }
                                    val deferArchiveBody = canStayDeferred(insertedByHomeDrag)
                                    // This slot can enter the Pager as an extra page while Home moves
                                    // to Library. Its body is not needed for that trip's live pixels.
                                    var archiveBodyPrepared by remember(topLevelPagerState, deferArchiveBody) {
                                        mutableStateOf(
                                            topLevelPagerState.settledPage != SongChromeDestination.Home.ordinal ||
                                                topLevelPagerState.targetPage != libraryPage ||
                                                topLevelPagerDragged.value,
                                        )
                                    }
                                    val needsArchiveBody = if (deferArchiveBody) false else if (archiveBodyPrepared) true else {
                                        val needed by remember(topLevelPagerState) {
                                            derivedStateOf {
                                                archivePagerExposedState.value || topLevelPagerState.isScrollInProgress &&
                                                    (topLevelPagerDragged.value ||
                                                        topLevelPagerState.targetPage > libraryPage)
                                            }
                                        }
                                        needed
                                    }
                                    if (needsArchiveBody) {
                                        if (!archiveBodyPrepared) SideEffect { archiveBodyPrepared = true }
                                        val archiveSlot = rememberRootArchiveRetentionSlot(
                                            archiveRetention, topLevelPagerState, bodyOwner,
                                            rootDirectDraw && rootPagerInputAllowed && motion.spatialMotionEnabled,
                                        ) { rootTapAllowedNow.value() && !queueOwnsInputNow.value() && isCurrentOwner(bodyOwner) }
                                        if (archiveSlot.showArchiveBody.value) {
                                            if (!archiveWasComposed.value) {
                                                SideEffect { archiveWasComposed.value = true }
                                            }
                                            key(archiveSlot.bodyEpoch.intValue) {
                                                CompositionLocalProvider(LocalRootArchiveRetentionSlot provides archiveSlot) {
                                                    RootArchivePage(
                                                        playbackGlassColor = miniBarColor,
                                                        selectedRim = rootArchiveRim,
                                                        isPageActive = isTopLevelRoute && !accountOwnsInput && archivePagerExposedState.value && !playerOwnsInput,
                                                        ownsBack = isTopLevelRoute && !accountOwnsInput && topLevelPagerState.currentPage == 2 && !playerOwnsInput,
                                                        onBack = { showTopLevelPage(0, false) },
                                                        onOpenPlayer = { navigateTo(Routes.PLAYER, bodyOwner, false) },
                                                        onScrollAtTopChanged = { rootScrollAtTop[2] = it },
                                                        contentBottomPadding = topLevelContentBottomPadding,
                                                        browseBottomPadding = homeBrowseBottomPadding,
                                                    )
                                                }
                                            }
                                        } else {
                                            Box(Modifier.fillMaxSize())
                                        }
                                    } else {
                                        Box(Modifier.fillMaxSize())
                                    }
                                }
                                3 -> SettingsScreen(
                                    updateViewModel = updateViewModel,
                                    playbackGlassColor = miniBarColor,
                                    topLevelPage = true,
                                    pageActive = isTopLevelRoute && !accountOwnsInput && !playerOwnsInput &&
                                        topLevelPagerState.currentPage == SongChromeDestination.Settings.ordinal,
                                    pageRetained = topLevelPagerState.settledPage == SongChromeDestination.Settings.ordinal &&
                                        (isTopLevelRoute || widgetStudioVisible),
                                    contentBottomPadding = remember(homeMiniHeight) {
                                        songChromeMiniBottomPadding(0f) + homeMiniHeight + 10.dp
                                    },
                                    collapsedBottomPadding = remember(homeMiniHeight) {
                                        songChromeMiniBottomPadding(1f) + homeMiniHeight + 10.dp
                                    },
                                    browseBottomPadding = homeBrowseBottomPadding,
                                    onScrollAtTopChanged = { rootScrollAtTop[3] = it },
                                    topLevelOverviewIdle = rootSettingsOverviewIdle,
                                    onOpenWidgetStudio = { kind ->
                                        openCardPage(
                                            Routes.widgetStudio(kind.id),
                                            widgetStudioCardSourceKey(kind),
                                            rootEntry?.id,
                                        )
                                    },
                                    onOpenOfflineCache = {
                                        openCardPage(
                                            Routes.OFFLINE_CACHE,
                                            OfflineCacheCardSourceKey,
                                            rootEntry?.id,
                                        )
                                    },
                                    onDismiss = { showTopLevelPage(SongChromeDestination.Home.ordinal, false) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Complete Navigation graph for all destinations outside the retained Root body.
 * Reactive value/callback parameters are bridged through `rememberUpdatedState` into
 * [AppNavigationGraphHost] so popped/retiring `NavBackStackEntry` destinations (whose
 * `ComposeNavigator.Destination` lambdas are not replaced by `NavControllerImpl.setGraph`)
 * and one-shot callbacks (like `onProgressProviderChanged`) always observe live Compose state.
 */
@Composable
internal fun AppNavigationGraph(
    navController: NavHostController,
    surfaceSource: SurfaceSource,
    nativeBackGesture: PageBackGesture,
    rootEntry: NavBackStackEntry?,
    backStackEntry: NavBackStackEntry?,
    allEntries: List<NavBackStackEntry>,
    rootDirectDraw: Boolean,
    rootSceneLayer: GraphicsLayer,
    rootSceneFrames: RecordedSceneFrames,
    rootProjectionVisible: SnapshotStateMap<String, Boolean>,
    routeChromeMotion: SongChromeRouteMotion,
    currentChromeBoundary: String?,
    cardPageOpeners: SnapshotStateMap<String, CardPageOpener>,
    catalogOriginAnchors: SnapshotStateMap<String, SurfaceAnchor?>,
    catalogOriginPages: SnapshotStateMap<String, Int>,
    catalogSongReturnTargets: SnapshotStateMap<String, () -> SurfaceAnchor?>,
    catalogReturnPlaylistOwners: SnapshotStateMap<String, String>,
    catalogMenuHandoffs: SnapshotStateMap<String, SurfaceHandoff>,
    catalogPickerPageHandoffs: SnapshotStateMap<String, GlassDialogPageHandoff>,
    playerSessions: SnapshotStateMap<String, PlayerSurfaceSession>,
    immersiveViewModel: ImmersiveViewModel,
    immersiveSaveableState: SaveableStateHolder,
    immersiveStageBackdrops: SnapshotStateMap<String, CoverBackdrop>,
    immersiveOrigin: Offset?,
    immersiveOriginAnchor: SurfaceAnchor?,
    immersiveReturnKey: String,
    immersivePlayerOpener: Pair<String, PlayerSurfaceSession>?,
    onClearImmersivePlayerOpener: () -> Unit,
    linkedHomeImmersiveBar: Boolean,
    immersiveCatalogBar: ImmersiveCatalogBarHandoff?,
    immersivePlaybackBarLink: ImmersivePlaybackBarLink,
    immersiveScenePresence: MutableState<Float>,
    currentImmersiveSceneOwner: String?,
    settledBarOwner: String?,
    immersivePlayerVisible: Boolean,
    playerTransitionVisible: Boolean,
    immersivePlayerExtra: Dp,
    showQueue: Boolean,
    song: Song?,
    paletteColors: List<Color>,
    miniBarColor: Color,
    appScope: CoroutineScope,
    pagerShiftForOrigin: (Int?) -> Float,
    isCurrentOwner: (String?) -> Boolean,
    navigateTo: (String, String?, Boolean) -> Unit,
    navigateBack: (String) -> Boolean,
    showTopLevelPage: (Int, Boolean) -> Unit,
    existingCatalogEntry: (String, String?, List<NavBackStackEntry>) -> NavBackStackEntry?,
    resumeCatalogEntry: (NavBackStackEntry) -> Unit,
    onImmersiveInteractionChange: (Boolean) -> Unit,
    onImmersiveStageGestureBoundsChange: (Rect?) -> Unit,
    immersivePlaybackContent: @Composable BoxScope.(String, Boolean) -> Unit,
) {
    AppNavigationGraphHost(
        navController = navController,
        surfaceSource = surfaceSource,
        nativeBackGesture = nativeBackGesture,
        rootEntryState = rememberUpdatedState(rootEntry),
        backStackEntryState = rememberUpdatedState(backStackEntry),
        allEntriesState = rememberUpdatedState(allEntries),
        rootDirectDrawState = rememberUpdatedState(rootDirectDraw),
        rootSceneLayer = rootSceneLayer,
        rootSceneFrames = rootSceneFrames,
        rootProjectionVisible = rootProjectionVisible,
        routeChromeMotion = routeChromeMotion,
        currentChromeBoundaryState = rememberUpdatedState(currentChromeBoundary),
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
        immersiveOriginState = rememberUpdatedState(immersiveOrigin),
        immersiveOriginAnchorState = rememberUpdatedState(immersiveOriginAnchor),
        immersiveReturnKeyState = rememberUpdatedState(immersiveReturnKey),
        immersivePlayerOpenerState = rememberUpdatedState(immersivePlayerOpener),
        onClearImmersivePlayerOpenerState = rememberUpdatedState(onClearImmersivePlayerOpener),
        linkedHomeImmersiveBarState = rememberUpdatedState(linkedHomeImmersiveBar),
        immersiveCatalogBarState = rememberUpdatedState(immersiveCatalogBar),
        immersivePlaybackBarLink = immersivePlaybackBarLink,
        immersiveScenePresence = immersiveScenePresence,
        currentImmersiveSceneOwnerState = rememberUpdatedState(currentImmersiveSceneOwner),
        settledBarOwnerState = rememberUpdatedState(settledBarOwner),
        immersivePlayerVisibleState = rememberUpdatedState(immersivePlayerVisible),
        playerTransitionVisibleState = rememberUpdatedState(playerTransitionVisible),
        immersivePlayerExtraState = rememberUpdatedState(immersivePlayerExtra),
        showQueueState = rememberUpdatedState(showQueue),
        songState = rememberUpdatedState(song),
        paletteColorsState = rememberUpdatedState(paletteColors),
        miniBarColorState = rememberUpdatedState(miniBarColor),
        appScope = appScope,
        pagerShiftForOriginState = rememberUpdatedState(pagerShiftForOrigin),
        isCurrentOwnerState = rememberUpdatedState(isCurrentOwner),
        navigateToState = rememberUpdatedState(navigateTo),
        navigateBackState = rememberUpdatedState(navigateBack),
        showTopLevelPageState = rememberUpdatedState(showTopLevelPage),
        existingCatalogEntryState = rememberUpdatedState(existingCatalogEntry),
        resumeCatalogEntryState = rememberUpdatedState(resumeCatalogEntry),
        onImmersiveInteractionChangeState = rememberUpdatedState(onImmersiveInteractionChange),
        onImmersiveStageGestureBoundsChangeState = rememberUpdatedState(onImmersiveStageGestureBoundsChange),
        immersivePlaybackContentState = rememberUpdatedState(immersivePlaybackContent),
    )
}

@Composable
private fun AppNavigationGraphHost(
    navController: NavHostController,
    surfaceSource: SurfaceSource,
    nativeBackGesture: PageBackGesture,
    rootEntryState: State<NavBackStackEntry?>,
    backStackEntryState: State<NavBackStackEntry?>,
    allEntriesState: State<List<NavBackStackEntry>>,
    rootDirectDrawState: State<Boolean>,
    rootSceneLayer: GraphicsLayer,
    rootSceneFrames: RecordedSceneFrames,
    rootProjectionVisible: SnapshotStateMap<String, Boolean>,
    routeChromeMotion: SongChromeRouteMotion,
    currentChromeBoundaryState: State<String?>,
    cardPageOpeners: SnapshotStateMap<String, CardPageOpener>,
    catalogOriginAnchors: SnapshotStateMap<String, SurfaceAnchor?>,
    catalogOriginPages: SnapshotStateMap<String, Int>,
    catalogSongReturnTargets: SnapshotStateMap<String, () -> SurfaceAnchor?>,
    catalogReturnPlaylistOwners: SnapshotStateMap<String, String>,
    catalogMenuHandoffs: SnapshotStateMap<String, SurfaceHandoff>,
    catalogPickerPageHandoffs: SnapshotStateMap<String, GlassDialogPageHandoff>,
    playerSessions: SnapshotStateMap<String, PlayerSurfaceSession>,
    immersiveViewModel: ImmersiveViewModel,
    immersiveSaveableState: SaveableStateHolder,
    immersiveStageBackdrops: SnapshotStateMap<String, CoverBackdrop>,
    immersiveOriginState: State<Offset?>,
    immersiveOriginAnchorState: State<SurfaceAnchor?>,
    immersiveReturnKeyState: State<String>,
    immersivePlayerOpenerState: State<Pair<String, PlayerSurfaceSession>?>,
    onClearImmersivePlayerOpenerState: State<() -> Unit>,
    linkedHomeImmersiveBarState: State<Boolean>,
    immersiveCatalogBarState: State<ImmersiveCatalogBarHandoff?>,
    immersivePlaybackBarLink: ImmersivePlaybackBarLink,
    immersiveScenePresence: MutableState<Float>,
    currentImmersiveSceneOwnerState: State<String?>,
    settledBarOwnerState: State<String?>,
    immersivePlayerVisibleState: State<Boolean>,
    playerTransitionVisibleState: State<Boolean>,
    immersivePlayerExtraState: State<Dp>,
    showQueueState: State<Boolean>,
    songState: State<Song?>,
    paletteColorsState: State<List<Color>>,
    miniBarColorState: State<Color>,
    appScope: CoroutineScope,
    pagerShiftForOriginState: State<(Int?) -> Float>,
    isCurrentOwnerState: State<(String?) -> Boolean>,
    navigateToState: State<(String, String?, Boolean) -> Unit>,
    navigateBackState: State<(String) -> Boolean>,
    showTopLevelPageState: State<(Int, Boolean) -> Unit>,
    existingCatalogEntryState: State<(String, String?, List<NavBackStackEntry>) -> NavBackStackEntry?>,
    resumeCatalogEntryState: State<(NavBackStackEntry) -> Unit>,
    onImmersiveInteractionChangeState: State<(Boolean) -> Unit>,
    onImmersiveStageGestureBoundsChangeState: State<(Rect?) -> Unit>,
    immersivePlaybackContentState: State<@Composable BoxScope.(String, Boolean) -> Unit>,
) {
    val motion by rememberUpdatedState(LocalSongMotion.current)
    val rootEntry by rootEntryState
    val backStackEntry by backStackEntryState
    val allEntries by allEntriesState
    val rootDirectDraw by rootDirectDrawState
    val currentChromeBoundary by currentChromeBoundaryState
    val immersiveOrigin by immersiveOriginState
    val immersiveOriginAnchor by immersiveOriginAnchorState
    val immersiveReturnKey by immersiveReturnKeyState
    val immersivePlayerOpener by immersivePlayerOpenerState
    val onClearImmersivePlayerOpener by onClearImmersivePlayerOpenerState
    val linkedHomeImmersiveBar by linkedHomeImmersiveBarState
    val immersiveCatalogBar by immersiveCatalogBarState
    val currentImmersiveSceneOwner by currentImmersiveSceneOwnerState
    val settledBarOwner by settledBarOwnerState
    val immersivePlayerVisible by immersivePlayerVisibleState
    val playerTransitionVisible by playerTransitionVisibleState
    val immersivePlayerExtra by immersivePlayerExtraState
    val showQueue by showQueueState
    val song by songState
    val paletteColors by paletteColorsState
    val miniBarColor by miniBarColorState
    val pagerShiftForOrigin by pagerShiftForOriginState
    val isCurrentOwner by isCurrentOwnerState
    val navigateTo by navigateToState
    val navigateBack by navigateBackState
    val showTopLevelPage by showTopLevelPageState
    val existingCatalogEntry by existingCatalogEntryState
    val resumeCatalogEntry by resumeCatalogEntryState
    val onImmersiveInteractionChange by onImmersiveInteractionChangeState
    val onImmersiveStageGestureBoundsChange by onImmersiveStageGestureBoundsChangeState
    val immersivePlaybackContent by immersivePlaybackContentState
    val existingPopEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
        if (initialState.destination.route in SourceExpandedPageRoutes) EnterTransition.None else when (
            navigationMotionKind(
                slot = NavigationTransitionSlot.POP_ENTER,
                initialRoute = initialState.destination.route,
                targetRoute = targetState.destination.route,
                playerRoute = Routes.PLAYER,
                spatialMotionEnabled = motion.spatialMotionEnabled,
            )
        ) {
            NavigationMotionKind.UNDERLAY_REVEAL ->
                slideInHorizontally(
                    animationSpec = if (nativeBackGesture.dragging && motion.animationsEnabled)
                        tween(motion.durationMillis(SongMotionDurations.SURFACE_CLOSE), easing = LinearEasing)
                    else sourceSurfaceSpec(motion, false),
                ) { -it / 5 }
            NavigationMotionKind.UNDERLAY_RETREAT,
            NavigationMotionKind.NO_TRANSITION,
            NavigationMotionKind.PLAYER_VERTICAL_ENTER,
            NavigationMotionKind.PLAYER_VERTICAL_EXIT,
            NavigationMotionKind.STANDARD_FORWARD,
            NavigationMotionKind.STANDARD_BACK,
            -> EnterTransition.None
        }
    }
    val existingPopExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
        when (
            navigationMotionKind(
                slot = NavigationTransitionSlot.POP_EXIT,
                initialRoute = initialState.destination.route,
                targetRoute = targetState.destination.route,
                playerRoute = Routes.PLAYER,
                spatialMotionEnabled = motion.spatialMotionEnabled,
            )
        ) {
            NavigationMotionKind.PLAYER_VERTICAL_EXIT ->
                // Player back is not predictive; after confirmation the whole stage
                // closes straight down. Use the shorter exit token so dismissal feels
                // decisive instead of mirroring the deliberately slower entrance.
                slideOutVertically(animationSpec = sourceSurfaceSpec(motion, false)) { it }
            NavigationMotionKind.STANDARD_BACK ->
                // No fade and no scale: predictive progress moves the opaque current
                // page continuously from one edge to the other and reverses on cancel.
                slideOutHorizontally(
                    animationSpec = if (nativeBackGesture.dragging && motion.animationsEnabled)
                        tween(motion.durationMillis(SongMotionDurations.SURFACE_CLOSE), easing = LinearEasing)
                    else sourceSurfaceSpec(motion, false),
                ) { it }
            NavigationMotionKind.NO_TRANSITION,
            NavigationMotionKind.PLAYER_VERTICAL_ENTER,
            NavigationMotionKind.STANDARD_FORWARD,
            NavigationMotionKind.UNDERLAY_REVEAL,
            NavigationMotionKind.UNDERLAY_RETREAT,
            -> ExitTransition.None
        }
    }
    NavHost(
        navController = navController,
        startDestination = Routes.ROOT,
        modifier = Modifier
            .fillMaxSize()
            // Keep gaps between opaque moving destinations in the shared cover palette.
            .then(if (rootDirectDraw) Modifier else Modifier.coverAmbientBackground())
            .drawBehind {
                val currentRoot = rootEntry
                val previousIsRoot = currentRoot != null &&
                    allEntries.getOrNull(allEntries.lastIndex - 1)?.id == currentRoot.id
                if (nativeBackGesture.localPreviewActive && previousIsRoot && !rootDirectDraw) {
                    rootSceneFrames.contentSignal
                    drawLayer(rootSceneLayer)
                }
            },
        enterTransition = {
            when (
                navigationMotionKind(
                    slot = NavigationTransitionSlot.ENTER,
                    initialRoute = initialState.destination.route,
                    targetRoute = targetState.destination.route,
                    playerRoute = Routes.PLAYER,
                    spatialMotionEnabled = motion.spatialMotionEnabled,
                )
            ) {
                NavigationMotionKind.PLAYER_VERTICAL_ENTER ->
                    // The player is a modal stage: it only rises from the bottom.
                    slideInVertically(animationSpec = sourceSurfaceSpec(motion, true)) { it }
                NavigationMotionKind.STANDARD_FORWARD ->
                    // Ordinary destinations enter as one opaque sheet from the end edge.
                    slideInHorizontally(animationSpec = sourceSurfaceSpec(motion, true)) { it }
                NavigationMotionKind.NO_TRANSITION,
                NavigationMotionKind.PLAYER_VERTICAL_EXIT,
                NavigationMotionKind.STANDARD_BACK,
                NavigationMotionKind.UNDERLAY_REVEAL,
                NavigationMotionKind.UNDERLAY_RETREAT,
                -> EnterTransition.None
            }
        },
        exitTransition = {
            if (targetState.destination.route in SourceExpandedPageRoutes) ExitTransition.None else when (
                navigationMotionKind(
                    slot = NavigationTransitionSlot.EXIT,
                    initialRoute = initialState.destination.route,
                    targetRoute = targetState.destination.route,
                    playerRoute = Routes.PLAYER,
                    spatialMotionEnabled = motion.spatialMotionEnabled,
                )
            ) {
                NavigationMotionKind.UNDERLAY_RETREAT ->
                    slideOutHorizontally(animationSpec = sourceSurfaceSpec(motion, true)) { -it / 5 }
                NavigationMotionKind.NO_TRANSITION,
                NavigationMotionKind.PLAYER_VERTICAL_ENTER,
                NavigationMotionKind.PLAYER_VERTICAL_EXIT,
                NavigationMotionKind.STANDARD_FORWARD,
                NavigationMotionKind.STANDARD_BACK,
                NavigationMotionKind.UNDERLAY_REVEAL,
                -> ExitTransition.None
            }
        },
        popEnterTransition = existingPopEnter,
        popExitTransition = existingPopExit,
        predictivePopEnterTransition = { _ -> EnterTransition.None },
        predictivePopExitTransition = { _ ->
            when {
                !motion.spatialMotionEnabled || initialState.destination.route == Routes.PLAYER -> ExitTransition.None
                initialState.destination.route in SourceExpandedPageRoutes -> roundedPagePopExit(motion)
                else -> centeredPredictivePopExit(motion)
            }
        },
    ) {
        composable(Routes.ROOT) { entry ->
            val projectionVisible = transition.currentState == EnterExitState.Visible ||
                transition.targetState == EnterExitState.Visible
            SideEffect {
                if (projectionVisible) rootProjectionVisible[entry.id] = true
                else rootProjectionVisible.remove(entry.id)
            }
            DisposableEffect(entry.id) {
                onDispose { rootProjectionVisible.remove(entry.id) }
            }
            NavigationDestinationSurface(drawBackground = !rootDirectDraw) {
                // NavHost retains its original underlay/predictive transform. This
                // empty projection has no input nodes; steady Root pixels and touches
                // come from the real common layout. Only moving Root replays its layer.
                Box(
                    Modifier.fillMaxSize().testTag("retained_root_projection")
                        .drawWithContent {
                            // A new recording must invalidate this consumer's cached draw,
                            // including after its NavHost projection has been recreated.
                            if (!rootDirectDraw) {
                                rootSceneFrames.contentSignal
                                drawLayer(rootSceneLayer)
                            }
                        },
                )
            }
        }
        composable(
            Routes.IMMERSIVE,
            enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
            popExitTransition = { roundedPagePopExit(motion) },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
        ) { entry ->
            val linkedBar = linkedHomeImmersiveBar
            val sceneId = entry.id
            val progressLease = remember(sceneId, transition) { Any() }
            val committedExit = allEntries.none { it.id == entry.id }
            val stageBackdrop = if (!linkedBar) {
                val stageLayer = rememberGraphicsLayer()
                remember(stageLayer) {
                    CoverBackdrop(stageLayer, allowHalfFilterSampling = true).apply {
                        backgroundOnly = true
                        diagnosticRole = RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_OUTER
                    }
                }
            } else null
            DisposableEffect(entry.id, stageBackdrop) {
                if (stageBackdrop != null) immersiveStageBackdrops[entry.id] = stageBackdrop
                onDispose {
                    if (immersiveStageBackdrops[entry.id] === stageBackdrop)
                        immersiveStageBackdrops.remove(entry.id)
                }
            }
            Box(Modifier.paintOnlyRetiringScene(committedExit).fillMaxSize()) {
                val externalBar = linkedBar || immersiveCatalogBar?.sourceOwner == entry.id
                NavigationDestinationSurface(
                    inlineChromeOutside = externalBar,
                    modifier = immersivePageMotion(
                        immersiveOrigin, immersiveOriginAnchor,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = if (immersiveReturnKey == "immersive:home") ({
                            pagerShiftForOrigin(SongChromeDestination.Home.ordinal)
                        }) else null,
                        onPresenceChanged = { presence ->
                            if (currentImmersiveSceneOwner == entry.id) {
                                immersiveScenePresence.value = if (settledBarOwner == sceneId) 1f else presence
                            }
                            val opener = immersivePlayerOpener
                            if (opener != null && opener.first == entry.id && presence <= .06f &&
                                navController.currentBackStack.value.none { it.id == entry.id }) {
                                onClearImmersivePlayerOpener()
                                val visiblePlayer = navController.currentBackStackEntry?.id?.let(playerSessions::get)
                                if (visiblePlayer === opener.second) opener.second.reboundImmersiveButton(appScope, motion)
                            }
                        },
                        onProgressProviderChanged = { provider ->
                            // Bind before Home's source pixels become available. They may be recreated
                            // later without changing the transition or triggering another callback.
                            if (provider == null || currentImmersiveSceneOwner == entry.id) {
                                val liveClock = provider?.let { clock ->
                                    { if (settledBarOwner == sceneId) 1f else clock() }
                                }
                                immersivePlaybackBarLink.bindProgressProvider(progressLease, liveClock) {
                                    if (settledBarOwner == sceneId) 1f else immersiveScenePresence.value
                                }
                            }
                        },
                    ) {
                        surfaceSource.returnAnchor(immersiveReturnKey)
                    },
                ) {
                    Box(Modifier.fillMaxSize()) {
                        // This producer includes the actual stage and its content,
                        // never its sibling bar or queue. Do not provide the handle
                        // back to the producer's own descendants.
                        Box(Modifier.fillMaxSize().then(stageBackdrop?.let { Modifier.captureGlassBackdrop(it) } ?: Modifier)) {
                            immersiveSaveableState.SaveableStateProvider("immersive-scene") {
                                ImmersiveScreen(
                                    viewModel = immersiveViewModel,
                                    isPageActive = immersivePlayerVisible && !playerTransitionVisible,
                                    onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                                    onInteractionChange = onImmersiveInteractionChange,
                                    onStageGestureBoundsChange = onImmersiveStageGestureBoundsChange,
                                    artworkTint = paletteColors.firstOrNull()?.toArgb(),
                                    playerGlassColor = miniBarColor,
                                    globalQueueOpen = showQueue,
                                    contentBottomPadding = 118.dp + immersivePlayerExtra,
                                )
                            }
                        }
                        if (!externalBar) CompositionLocalProvider(
                            LocalGlassBackgroundBackdrop provides stageBackdrop,
                            LocalCoverBackdrop provides stageBackdrop,
                            LocalPopupCoverBackdrop provides stageBackdrop,
                        ) { immersivePlaybackContent(entry.id, false) }
                    }
                }
            }
        }
        for (libraryRoute in listOf(Routes.LIBRARY, Routes.LOCAL_LIBRARY_DETAIL)) {
            composable(
                route = libraryRoute,
                arguments = if (libraryRoute == Routes.LIBRARY) emptyList()
                else listOf(navArgument(LOCAL_CATALOG_KEY) { type = NavType.StringType }),
                enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                popExitTransition = { roundedPagePopExit(motion) },
            ) { entry ->
                val sourceKey = rememberSaveable {
                    cardPageOpeners[entry.id]?.sourceKey ?: entry.arguments?.getString(LOCAL_CATALOG_KEY)
                        ?.let { "catalog:$it" } ?: LibraryCardSourceKey
                }
                val opener = cardPageOpeners[entry.id] ?: CardPageOpener(sourceKey, null)
                val artworkEntry = rememberPlaylistCoverEntry(opener.artworkAnchor)
                NavigationDestinationSurface(
                    ambientContent = true, drawBackground = artworkEntry == null,
                    modifier = Modifier.paintOnlyRetiringScene {
                        allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                    }.then(
                        cardPageMotion(
                            opener,
                            artworkEntry = artworkEntry,
                            returning = allEntries.none { it.id == entry.id } || transition.targetState == EnterExitState.PostExit &&
                                LocalPageBackGesture.current.dragging,
                            returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                            onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id),
                        ) { surfaceSource.returnAnchor(opener.sourceKey) },
                    ),
                ) {
                    CompositionLocalProvider(LocalPlaylistCoverEntry provides artworkEntry) {
                        LibraryScreen(
                            onBack = { navigateBack(entry.id) },
                            onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                            onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, true) },
                            playbackGlassColor = miniBarColor,
                        )
                    }
                }
            }
        }
        composable(
            route = Routes.OFFLINE_CACHE,
            enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
            popExitTransition = { roundedPagePopExit(motion) },
        ) { entry ->
            val sourceKey = rememberSaveable {
                cardPageOpeners[entry.id]?.sourceKey ?: OfflineCacheCardSourceKey
            }
            val opener = cardPageOpeners[entry.id] ?: CardPageOpener(sourceKey, null)
            val artworkEntry = rememberPlaylistCoverEntry(opener.artworkAnchor)
            NavigationDestinationSurface(
                ambientContent = true,
                drawBackground = artworkEntry == null,
                modifier = Modifier.paintOnlyRetiringScene {
                    allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                }.then(
                    cardPageMotion(
                        opener,
                        artworkEntry = artworkEntry,
                        returning = allEntries.none { it.id == entry.id } ||
                            transition.targetState == EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(
                            routeChromeMotion,
                            entry.id,
                            currentChromeBoundary == entry.id,
                        ),
                    ) { surfaceSource.returnAnchor(opener.sourceKey) },
                ),
            ) {
                CompositionLocalProvider(LocalPlaylistCoverEntry provides artworkEntry) {
                    OfflineCacheScreen(
                        onBack = { navigateBack(entry.id) },
                        onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                        onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, true) },
                        playbackGlassColor = miniBarColor,
                    )
                }
            }
        }
        composable(Routes.SETTINGS) { entry ->
            // Older saved routes join the same top-level settings destination.
            LaunchedEffect(entry.id) { showTopLevelPage(SongChromeDestination.Settings.ordinal, false) }
        }
        composable(Routes.SEARCH) { entry ->
            val searchBackGesture = LocalPageBackGesture.current
            val searchScreenCorners = rememberSystemScreenCorners()
            val searchEntryInFlight = motion.animationsEnabled &&
                transition.currentState == EnterExitState.PreEnter &&
                transition.targetState == EnterExitState.Visible
            DisposableEffect(searchBackGesture, searchEntryInFlight) {
                if (searchEntryInFlight) {
                    searchBackGesture.entryInFlightCount++
                    onDispose { searchBackGesture.entryInFlightCount = (searchBackGesture.entryInFlightCount - 1).coerceAtLeast(0) }
                } else {
                    onDispose { }
                }
            }
            NavigationDestinationSurface(
                ambientContent = true,
                modifier = Modifier.paintOnlyRetiringScene {
                    allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                }.graphicsLayer {
                    if (searchBackGesture.localPreviewActive) {
                        val previewScale = roundedBackScale(limitedBackPreviewProgress(searchBackGesture.localPreviewProgress))
                        scaleX = previewScale
                        scaleY = previewScale
                        shape = searchScreenCorners
                        clip = true
                    }
                },
            ) {
                SearchScreen(
                    onBack = { navigateBack(entry.id) },
                    onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                    onOpenPublicPlaylist = rememberSourceCatalogNavigation().openPublicPlaylist,
                )
            }
        }
        composable(
            route = Routes.WIDGET_STUDIO_PATTERN,
            arguments = listOf(navArgument("kind") { type = NavType.StringType }),
            enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
            popExitTransition = { roundedPagePopExit(motion) },
        ) { entry ->
            val widgetKind = remember(entry) {
                WidgetConfigureKind.fromId(entry.arguments?.getString("kind")) ?: WidgetConfigureKind.PLAYBACK
            }
            val opener = cardPageOpeners[entry.id] ?: CardPageOpener(widgetStudioCardSourceKey(widgetKind), null)
            val committedReturn = allEntries.none { it.id == entry.id }
            val widgetBackGesture = LocalPageBackGesture.current
            NavigationDestinationSurface(
                ambientContent = false,
                drawBackground = false,
                modifier = Modifier
                    .paintOnlyRetiringScene { committedReturn && !widgetBackGesture.dragging }
                    .then(
                        cardPageMotion(
                            opener = opener,
                            returning = committedReturn || transition.targetState == EnterExitState.PostExit &&
                                widgetBackGesture.dragging,
                            liquidCardGeometry = true,
                            returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                            onProgressProviderChanged = rememberChromeRouteProgressReporter(
                                routeChromeMotion,
                                entry.id,
                                currentChromeBoundary == entry.id,
                            ),
                        ) { surfaceSource.returnAnchor(opener.sourceKey) ?: opener.entryAnchor },
                    ),
            ) {
                InAppWidgetStudioRoute(
                    kind = widgetKind,
                    initialSong = song,
                    onClose = { navigateBack(entry.id) },
                )
            }
        }
        // Keep the old destination pattern/identity for saved back stacks and old links.
        for (dailyPattern in DailyRecommendationPageRoutes) {
            composable(
                route = dailyPattern,
                arguments = listOf(
                    navArgument("source") { type = NavType.StringType },
                    navArgument("collection") { type = NavType.StringType; defaultValue = "DAILY" },
                ),
                enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                popExitTransition = { roundedPagePopExit(motion) },
            ) { entry ->
                val opener = cardPageOpeners[entry.id] ?: CardPageOpener(
                    dailyCardSourceKey(
                        entry.arguments?.getString("source").orEmpty(),
                        entry.arguments?.getString("collection") ?: "DAILY",
                    ),
                    null,
                )
                val committedReturn = allEntries.none { it.id == entry.id }
                val dailyBackGesture = LocalPageBackGesture.current
                NavigationDestinationSurface(
                    ambientContent = true,
                    modifier = Modifier.paintOnlyRetiringScene { committedReturn && !dailyBackGesture.dragging }
                        .then(
                            cardPageMotion(
                                opener,
                                returning = committedReturn || transition.targetState == EnterExitState.PostExit &&
                                    dailyBackGesture.dragging,
                                liquidCardGeometry = true,
                                returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                                onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id),
                            ) { surfaceSource.returnAnchor(opener.sourceKey) },
                        ),
                ) {
                    DailyRecommendationScreen(
                        onOpenMine = { if (isCurrentOwner(entry.id)) showTopLevelPage(1, false) },
                        onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                        playbackGlassColor = miniBarColor,
                    )
                }
            }
        }
        composable(
            route = Routes.RECOMMENDED_PLAYLISTS_PATTERN,
            arguments = listOf(
                navArgument("source") { type = NavType.StringType },
                navArgument("initialIndex") { type = NavType.IntType; defaultValue = 0 },
                navArgument("kind") { type = NavType.StringType; defaultValue = RECOMMENDED_KIND_EXCLUSIVE },
            ),
            enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
            popExitTransition = { roundedPagePopExit(motion) },
        ) { entry ->
            val defaultSourceKey = if (entry.arguments?.getString("kind") == RECOMMENDED_KIND_RADAR) {
                RadarPlaylistsCardSourceKey
            } else {
                MoreRecommendationsCardSourceKey
            }
            val opener = cardPageOpeners[entry.id] ?: CardPageOpener(defaultSourceKey, null)
            val committedReturn = allEntries.none { it.id == entry.id }
            val backGesture = LocalPageBackGesture.current
            NavigationDestinationSurface(
                ambientContent = true,
                drawBackground = false,
                modifier = Modifier.paintOnlyRetiringScene { committedReturn && !backGesture.dragging }
                    .then(
                        cardPageMotion(
                            opener = opener,
                            returning = committedReturn || transition.targetState == EnterExitState.PostExit &&
                                backGesture.dragging,
                            liquidCardGeometry = true,
                            returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                            onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id),
                        ) { surfaceSource.returnAnchor(opener.sourceKey) ?: opener.entryAnchor },
                    ),
            ) {
                RecommendedPlaylistsScreen(
                    onBack = { navigateBack(entry.id) },
                    onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                    fallbackGlassColor = miniBarColor,
                )
            }
        }
        composable(
            Routes.LISTENING_HISTORY,
            enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
            popExitTransition = { roundedPagePopExit(motion) },
        ) { entry ->
            val opener = cardPageOpeners[entry.id] ?: CardPageOpener(ListeningCardSourceKey, null)
            NavigationDestinationSurface(
                ambientContent = true,
                modifier = Modifier.paintOnlyRetiringScene {
                    allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                }.then(
                    cardPageMotion(
                        opener,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        liquidCardGeometry = true,
                        returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id),
                    ) {
                        // Home can attach its destination coordinates after the first Back frame.
                        // Its fixed card still occupies the measured opener footprint in the meantime.
                        surfaceSource.returnAnchor(opener.sourceKey) ?: opener.entryAnchor
                    },
                ),
            ) {
                MusicTimeArchiveScreen(
                    onBack = { navigateBack(entry.id) },
                    onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                    playbackGlassColor = miniBarColor,
                )
            }
        }
        composable(
            route = Routes.PLAYLIST_PATTERN,
            arguments = listOf(navArgument("playlistId") { type = NavType.LongType }),
            enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
            popExitTransition = { roundedPagePopExit(motion) },
        ) { entry ->
            val opener = cardPageOpeners[entry.id] ?: CardPageOpener(playlistCardSourceKey("LOCAL", entry.arguments?.getLong("playlistId").toString()), null)
            val artworkEntry = rememberPlaylistCoverEntry(opener.artworkAnchor)
            NavigationDestinationSurface(
                ambientContent = true, drawBackground = artworkEntry == null,
                modifier = Modifier.paintOnlyRetiringScene {
                    allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                }.then(
                    cardPageMotion(
                        opener,
                        artworkEntry = artworkEntry,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id),
                    ) { surfaceSource.returnAnchor(opener.sourceKey) },
                ),
            ) {
                CompositionLocalProvider(LocalPlaylistCoverEntry provides artworkEntry) {
                    PlaylistScreen(
                        onBack = { navigateBack(entry.id) },
                        onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                        playbackGlassColor = miniBarColor,
                        viewModel = hiltViewModel(),
                    )
                }
            }
        }
        composable(
            route = Routes.NETEASE_PLAYLIST_PATTERN,
            arguments = listOf(navArgument("playlistId") { type = NavType.LongType }),
            enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
            popExitTransition = { roundedPagePopExit(motion) },
        ) { entry ->
            val opener = cardPageOpeners[entry.id] ?: CardPageOpener(playlistCardSourceKey("NETEASE", entry.arguments?.getLong("playlistId").toString()), null)
            val artworkEntry = rememberPlaylistCoverEntry(opener.artworkAnchor)
            NavigationDestinationSurface(
                ambientContent = true, drawBackground = artworkEntry == null,
                modifier = Modifier.paintOnlyRetiringScene {
                    allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                }.then(
                    cardPageMotion(
                        opener,
                        artworkEntry = artworkEntry,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id),
                    ) { surfaceSource.returnAnchor(opener.sourceKey) },
                ),
            ) {
                CompositionLocalProvider(LocalPlaylistCoverEntry provides artworkEntry) {
                    NeteasePlaylistScreen(
                        onBack = { navigateBack(entry.id) },
                        onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                        onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, true) },
                        playbackGlassColor = miniBarColor,
                        viewModel = hiltViewModel(),
                    )
                }
            }
        }
        for (playlistPattern in listOf(Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN)) {
            composable(
                route = playlistPattern,
                arguments = listOf(
                    navArgument("fromPlaylistSearch") { type = NavType.BoolType; defaultValue = playlistPattern == Routes.SEARCH_PLAYLIST_PATTERN },
                    navArgument("source") { type = NavType.StringType },
                    navArgument("playlistId") { type = NavType.StringType },
                    navArgument("qqOwner") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("qqTitle") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("qqCreator") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("qqCover") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("qqCount") { type = NavType.IntType; defaultValue = -1 },
                    navArgument("qishuiOwner") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("qishuiGeneration") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
                enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                popExitTransition = { roundedPagePopExit(motion) },
            ) { entry ->
                val source = entry.arguments?.getString("source").orEmpty()
                val id = entry.arguments?.getString("playlistId").orEmpty()
                val sourceKey = if (playlistPattern == Routes.SEARCH_PLAYLIST_PATTERN) "catalog:playlist:$source:$id"
                else playlistCardSourceKey(source, id)
                val opener = cardPageOpeners[entry.id] ?: CardPageOpener(sourceKey, null)
                val artworkEntry = rememberPlaylistCoverEntry(opener.artworkAnchor)
                NavigationDestinationSurface(
                    ambientContent = true, drawBackground = artworkEntry == null,
                    modifier = Modifier.paintOnlyRetiringScene {
                        allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                    }.then(
                        cardPageMotion(
                            opener,
                            artworkEntry = artworkEntry,
                            returning = allEntries.none { it.id == entry.id } || transition.targetState == EnterExitState.PostExit &&
                                LocalPageBackGesture.current.dragging,
                            returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                            onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id),
                        ) { surfaceSource.returnAnchor(opener.sourceKey) },
                    ),
                ) {
                    CompositionLocalProvider(LocalPlaylistCoverEntry provides artworkEntry) {
                        PlatformPlaylistScreen(
                            onBack = { navigateBack(entry.id) },
                            onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                            onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, true) },
                            playbackGlassColor = miniBarColor,
                            viewModel = hiltViewModel(),
                        )
                    }
                }
            }
        }
        composable(
            route = CatalogRoutes.SONG_PATTERN,
            arguments = listOf(
                navArgument("request") { type = NavType.StringType },
                navArgument("x") { type = NavType.FloatType; defaultValue = .5f },
                navArgument("y") { type = NavType.FloatType; defaultValue = 1f },
            ),
            enterTransition = {
                slideInVertically(sourceSurfaceSpec(motion, true)) { 0 }
            },
            popExitTransition = { roundedPagePopExit(motion) },
        ) { entry ->
            val catalogAnchor = remember(entry) { catalogOriginAnchors[entry.id] }
            val catalogModel: CatalogEntryViewModel = hiltViewModel()
            val catalogState by catalogModel.state.collectAsStateWithLifecycle()
            val identity = catalogState.destination?.stableKey
            val duplicateEntry = identity?.let { existingCatalogEntry(it, entry.id, allEntries) }
            LaunchedEffect(entry.id, identity, duplicateEntry?.id) {
                if (identity == null || navController.currentBackStackEntry?.id != entry.id) return@LaunchedEffect
                val existing = existingCatalogEntry(identity, entry.id, navController.currentBackStack.value)
                if (existing != null) resumeCatalogEntry(existing)
                else entry.savedStateHandle["resolvedCatalogIdentity"] = identity
            }
            val pickerHandoff = remember(entry) { catalogPickerPageHandoffs[entry.id] }
            val pickerReturnAnchor = remember(entry, pickerHandoff) { pickerHandoff?.retainedReturnAnchor() }
            val returnTarget = remember(entry) { catalogSongReturnTargets[entry.id] }
            val playlistReturnOwner = remember(entry) { catalogReturnPlaylistOwners[entry.id] }
            val catalogRetiring = allEntries.none { it.id == entry.id }
            val catalogCurrent = backStackEntry?.id == entry.id
            val catalogOutlivedPlaylist = catalogRetiring && !catalogCurrent && playlistReturnOwner != null &&
                backStackEntry?.id != playlistReturnOwner
            val menuHandoff = remember(entry) { catalogMenuHandoffs[entry.id] }
            val barTransfer = immersiveCatalogBar?.takeIf { it.destinationOwner == entry.id }
            val reportChromeProgress = rememberChromeRouteProgressReporter(
                routeChromeMotion, entry.id, currentChromeBoundary == entry.id,
            )
            val pending = remember(entry) { menuHandoff ?: surfaceSource.claimHandoff() }
            val pageTransition = transition
            LaunchedEffect(pending) {
                if (pending != null && !pending.retainForReturn) {
                    snapshotFlow { pageTransition.currentState == pageTransition.targetState }
                        .first { it }
                    withFrameNanos { }
                    pending.complete()
                }
            }
            SideEffect {
                if (pending?.retainForReturn == true && allEntries.none { it.id == entry.id } &&
                    !nativeBackGesture.dragging) pending.beginReturn()
            }
            DisposableEffect(pending) {
                onDispose {
                    val stillInStack = navController.currentBackStack.value.any { it.id == entry.id }
                    if (pending?.retainForReturn == true && stillInStack) Unit
                    else if (pending?.returningToParent == true) pending.finishReturn()
                    else pending?.complete()
                }
            }
            NavigationDestinationSurface(
                ambientContent = true, playbackBar = true,
                modifier = Modifier.drawWithContent {
                    // Once the playlist itself has been left, its old catalog
                    // page must no longer be a foreground over the library.
                    if (!catalogOutlivedPlaylist) drawContent()
                }.paintOnlyRetiringScene {
                    catalogRetiring
                }.then(
                    immersivePageMotion(
                        catalogAnchor?.center, catalogAnchor,
                        nativeReturnIdentity = true,
                        nativeEntryIdentity = menuHandoff != null,
                        preserveEntryPoseOnReturn = menuHandoff?.retainForReturn == true ||
                            barTransfer != null ||
                            pickerHandoff?.sourceOwner?.let { playerSessions[it]?.present } == true,
                        liquidCardGeometry = menuHandoff?.retainForReturn == true,
                        entryReady = barTransfer?.ready != false,
                        returnSourceDrawn = playlistReturnOwner?.let { owner -> { surfaceSource.playlistHasDrawn(owner) } },
                        backPreviewAllowed = catalogCurrent && !catalogRetiring,
                        returnPagerShift = { pagerShiftForOrigin(catalogOriginPages[entry.id]) },
                        onProgressProviderChanged = { provider ->
                            reportChromeProgress(provider)
                            barTransfer?.bindProgress(entry.id, provider)
                        },
                        onPresenceChanged = { pending?.progress = it },
                        returning = catalogRetiring || transition.targetState == EnterExitState.PostExit &&
                            catalogCurrent && LocalPageBackGesture.current.dragging,
                    ) {
                        if (pickerReturnAnchor != null) pickerReturnAnchor()
                        else returnTarget?.invoke()
                    },
                ),
            ) {
                CompositionLocalProvider(LocalGlassDialogPageHandoff provides pickerHandoff) {
                    if (duplicateEntry != null) {
                        CatalogResolvingPage(catalogState, { navigateBack(entry.id) }, catalogModel::retry)
                    } else {
                        CatalogSongScreen(
                            state = catalogState,
                            onBack = { navigateBack(entry.id) },
                            onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                            onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, true) },
                            playbackGlassColor = miniBarColor,
                            viewModel = catalogModel,
                        )
                    }
                }
            }
        }
        composable(
            route = CatalogRoutes.ARTIST_PATTERN,
            arguments = listOf(navArgument("ref") { type = NavType.StringType }),
            enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
            popExitTransition = { roundedPagePopExit(motion) },
        ) { entry ->
            val catalogAnchor = remember(entry) { catalogOriginAnchors[entry.id] }
            val initialArtist = remember(entry) { CatalogRoutes.decodeArtist(entry.arguments?.getString("ref")) }
            val returnKey = initialArtist?.stableKey
            NavigationDestinationSurface(
                ambientContent = true, playbackBar = true,
                modifier = Modifier.paintOnlyRetiringScene {
                    allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                }.then(
                    immersivePageMotion(
                        catalogAnchor?.center, catalogAnchor,
                        nativeReturnIdentity = true,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = { pagerShiftForOrigin(catalogOriginPages[entry.id]) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id),
                    ) { returnKey?.let { surfaceSource.returnAnchor("catalog:$it") } },
                ),
            ) {
                CatalogArtistScreen(
                    onBack = { navigateBack(entry.id) },
                    onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                    onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, true) },
                    playbackGlassColor = miniBarColor,
                    initialArtist = initialArtist,
                )
            }
        }
        composable(
            route = CatalogRoutes.ALBUM_PATTERN,
            arguments = listOf(navArgument("ref") { type = NavType.StringType }),
            enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
            popExitTransition = { roundedPagePopExit(motion) },
        ) { entry ->
            val catalogAnchor = remember(entry) { catalogOriginAnchors[entry.id] }
            val initialAlbum = remember(entry) { CatalogRoutes.decodeAlbum(entry.arguments?.getString("ref")) }
            val returnKey = initialAlbum?.stableKey
            val albumArtwork = remember(initialAlbum) { initialAlbum?.artworkUrl?.takeIf(String::isNotBlank)?.let(Uri::parse) }
            val artworkEntry = rememberAlbumCoverEntry(catalogAnchor, albumArtwork)
            NavigationDestinationSurface(
                ambientContent = true, playbackBar = true,
                drawBackground = artworkEntry == null,
                modifier = Modifier.paintOnlyRetiringScene {
                    allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                }.then(
                    immersivePageMotion(
                        catalogAnchor?.center, catalogAnchor,
                        nativeReturnIdentity = true,
                        artworkEntry = artworkEntry,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = { pagerShiftForOrigin(catalogOriginPages[entry.id]) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id),
                    ) { returnKey?.let { surfaceSource.returnAnchor("catalog:$it") } },
                ),
            ) {
                CompositionLocalProvider(LocalAlbumCoverEntry provides artworkEntry) {
                    CatalogAlbumScreen(
                        onBack = { navigateBack(entry.id) },
                        onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id, false) },
                        onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, true) },
                        playbackGlassColor = miniBarColor,
                        initialAlbum = initialAlbum,
                    )
                }
            }
        }
        // Compatibility for a restored back stack from the earlier route-based player.
        // New opens never navigate here; both paths render exactly the same session.
        composable(
            Routes.PLAYER,
            enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None }, popExitTransition = { ExitTransition.None },
        ) { entry ->
            LaunchedEffect(entry.id) {
                playerSessions.getOrPut(entry.id) {
                    PlayerSurfaceSession(null).apply {
                        finish(beginSettle(), 1f) { }
                    }
                }
            }
            NavigationDestinationSurface { }
        }
    }
}
