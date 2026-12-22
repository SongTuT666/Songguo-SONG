package com.songguomusic.app.ui

import android.view.View
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.view.ViewCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.LocalOnboardingAnchors
import com.songguomusic.app.ui.components.OnboardingGuideOverlay
import com.songguomusic.app.ui.components.OnboardingGuideViewModel
import com.songguomusic.app.ui.components.OnboardingScene
import com.songguomusic.app.ui.components.RootBodyActivityTracker
import com.songguomusic.app.ui.components.chrome.SongChromeDestination
import com.songguomusic.app.ui.components.prepareSoftLiquidPlaybackArtwork
import com.songguomusic.app.ui.components.resolveDailyOnboardingScene
import com.songguomusic.app.ui.screens.home.HomeListeningWallViewModel
import com.songguomusic.app.ui.screens.immersive.ImmersiveViewModel
import com.songguomusic.app.ui.screens.settings.AppStatementViewModel
import com.songguomusic.app.ui.screens.settings.FirstLaunchStatementDialog
import com.songguomusic.app.update.AppUpdateHost
import com.songguomusic.app.update.CurrentVersionReleaseNotes
import com.songguomusic.app.update.POST_UPDATE_NOTES_SETTLE_DELAY_MS
import com.songguomusic.app.update.PostUpdateReleaseNotesDialog
import com.songguomusic.app.update.PostUpdateReleaseNotesViewModel
import com.songguomusic.app.update.UpdateViewModel
import com.songguomusic.app.update.shouldKeepPostUpdateReleaseNotesVisible
import com.songguomusic.app.update.shouldShowPostUpdateReleaseNotes
import com.songguomusic.app.visual.emily.EmilySceneRetainer
import com.songguomusic.app.widget.WidgetLaunchDestination
import com.songguomusic.app.widget.WidgetLaunchRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate

/**
 * Unit return is deliberate: this reader needs its own restartable composition scope so
 * `commentsRequest` and `idleRootBodyEligible` (which flips on touch/scroll) never
 * invalidate the entire `AppRootContent` tree.
 */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun UpdateCommentsBodyRasterPolicy(
    backdrop: CoverBackdrop?,
    output: MutableState<Boolean>,
    commentsRequest: State<Boolean>,
    commentsEnvironmentEligible: Boolean,
    idleRootBodyEligible: State<Boolean>,
    rootBodyActivity: RootBodyActivityTracker? = null,
) {
    val enabled = (commentsEnvironmentEligible && commentsRequest.value) || idleRootBodyEligible.value
    // Publish after a successful apply; the caller never reads this State during composition.
    SideEffect {
        output.value = enabled
        rootBodyActivity?.rootBodyRasterized = enabled
    }
    // Release immediately on close/focus/lifecycle/route changes, without waiting for source draw.
    DisposableEffect(backdrop, enabled) {
        if (!enabled) backdrop?.layer?.let {
            if (it.compositingStrategy != LayerCompositingStrategy.Auto)
                it.compositingStrategy = LayerCompositingStrategy.Auto
        }
        onDispose {
            backdrop?.layer?.let {
                if (it.compositingStrategy != LayerCompositingStrategy.Auto)
                    it.compositingStrategy = LayerCompositingStrategy.Auto
            }
        }
    }
}

/** Unit return keeps the system-bar page subscription in this small restartable scope. */
@Composable
internal fun UpdateTopLevelPagerSystemBars(
    currentRoute: String?,
    topLevelPagerState: PagerState,
    chromeView: View,
) {
    val configuration = LocalConfiguration.current
    LaunchedEffect(currentRoute, topLevelPagerState.settledPage, configuration) {
        androidx.compose.runtime.withFrameNanos { }
        val darkBackground = usesCoverAmbientRoute(currentRoute)
        ViewCompat.getWindowInsetsController(chromeView)?.let {
            it.isAppearanceLightStatusBars = !darkBackground
            it.isAppearanceLightNavigationBars = !darkBackground
        }
    }
}

@Composable
internal fun PrepareImmersiveEnvironment(
    eligible: Boolean,
    pager: PagerState,
    viewModel: ImmersiveViewModel,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val homeSettled by remember(pager) {
        derivedStateOf {
            pager.currentPage == 0 && !pager.isScrollInProgress && pager.currentPageOffsetFraction == 0f
        }
    }
    var attempted by remember(context) { mutableStateOf(false) }
    LaunchedEffect(eligible, homeSettled, lifecycleState, context, resources) {
        if (!eligible || !homeSettled || attempted || lifecycleState != Lifecycle.State.RESUMED)
            return@LaunchedEffect
        // Keep Home's initial draw/navigation free of WebView startup work. Any
        // route, pager, overlay or lifecycle change cancels this pending warmup.
        delay(1_200L)
        attempted = true
        launch(Dispatchers.Default) { prepareSoftLiquidPlaybackArtwork(resources) }
        EmilySceneRetainer.prewarm(context, viewModel.emilyHttpClient)
    }
}

/** Isolated widget deep-link collector so `widgetLaunchRouter.pending` never recomposes `AppRootContent`. */
@Composable
internal fun AppWidgetLaunchEffect(
    widgetLaunchRouter: WidgetLaunchRouter?,
    playerViewModel: PlayerViewModel,
    onPrepareWidgetLaunch: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenArchive: suspend () -> Unit,
    onOpenDailyRecommendation: (com.songguomusic.app.data.model.MusicSource) -> Unit,
) {
    if (widgetLaunchRouter == null) return
    val pendingWidgetLaunch by widgetLaunchRouter.pending.collectAsStateWithLifecycle()
    val latestPrepareWidgetLaunch by rememberUpdatedState(onPrepareWidgetLaunch)
    val latestOpenPlayer by rememberUpdatedState(onOpenPlayer)
    val latestOpenArchive by rememberUpdatedState(onOpenArchive)
    val latestOpenDailyRecommendation by rememberUpdatedState(onOpenDailyRecommendation)
    LaunchedEffect(pendingWidgetLaunch) {
        val event = pendingWidgetLaunch ?: return@LaunchedEffect
        try {
            latestPrepareWidgetLaunch()
            when (val dest = event.destination) {
                WidgetLaunchDestination.OpenPlayer -> {
                    if (playerViewModel.song.value == null) {
                        withTimeoutOrNull(2_500L) {
                            playerViewModel.song.first { it != null }
                        }
                    }
                    if (playerViewModel.song.value != null) {
                        latestOpenPlayer()
                    }
                }
                WidgetLaunchDestination.OpenArchive -> {
                    latestOpenArchive()
                }
                is WidgetLaunchDestination.OpenDailyRecommendation -> {
                    latestOpenDailyRecommendation(dest.source)
                }
            }
        } finally {
            widgetLaunchRouter.consume(event.id)
        }
    }
}

/** Isolated archive month-observation lease so Library->Archive pager settling never recomposes `AppRootContent`. */
@Composable
internal fun AppArchiveMonthObservationLease(
    rootEntry: NavBackStackEntry?,
    topLevelPagerState: PagerState,
    appLifecycle: Lifecycle,
    eligible: Boolean,
) {
    val libraryPage = SongChromeDestination.Library.ordinal
    val archivePage = SongChromeDestination.Archive.ordinal
    val settledLibrary by remember(topLevelPagerState) {
        derivedStateOf { topLevelPagerState.settledPage == libraryPage }
    }
    val adjacentArchivePath by remember(topLevelPagerState) {
        derivedStateOf {
            settledLibrary && topLevelPagerState.currentPage in libraryPage..archivePage &&
                topLevelPagerState.targetPage in libraryPage..archivePage
        }
    }
    val observationLeaseUsed = remember(rootEntry?.id, settledLibrary) { mutableStateOf(false) }
    if (adjacentArchivePath && eligible) {
        val coverReader = rootEntry?.let { hiltViewModel<HomeListeningWallViewModel>(viewModelStoreOwner = it) }
        LaunchedEffect(coverReader, appLifecycle, observationLeaseUsed) {
            if (coverReader == null) return@LaunchedEffect
            appLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // Search, an overlay, or a pause may cancel this lease. Only a new Library visit can rearm it.
                if (!observationLeaseUsed.value) {
                    observationLeaseUsed.value = true
                    coverReader.retainCompletedMonthObservation(LocalDate.now())
                }
            }
        }
    }
}

/** Isolated global dialogs & onboarding host (statement, post-update notes, update check, onboarding spotlight). */
@Composable
internal fun AppGlobalDialogsHost(
    updateViewModel: UpdateViewModel,
    topLevelPagerState: PagerState,
    currentRoute: String?,
    startupReady: Boolean,
    startupVisualReady: Boolean,
    accountOwnsInput: Boolean,
    homeSearchActive: Boolean,
    homeModuleTrayVisible: Boolean,
    queueOwnsInput: Boolean,
    playerTransitionVisible: Boolean,
    playerOwnsInput: Boolean,
    miniBarColor: Color,
) {
    val statementViewModel: AppStatementViewModel = hiltViewModel()
    val postUpdateNotesViewModel: PostUpdateReleaseNotesViewModel = hiltViewModel()
    val onboardingGuideViewModel: OnboardingGuideViewModel = hiltViewModel()

    val statementAcknowledged by statementViewModel.acknowledged.collectAsStateWithLifecycle()
    val statementDialogVisible = statementAcknowledged == false
    val lastSeenReleaseNotesVersionCode by postUpdateNotesViewModel.lastSeenVersionCode.collectAsStateWithLifecycle()
    val shouldShowPostUpdateNotes = shouldShowPostUpdateReleaseNotes(
        statementAcknowledged = statementAcknowledged,
        lastSeenVersionCode = lastSeenReleaseNotesVersionCode,
        currentVersionCode = BuildConfig.VERSION_CODE,
        notesVersionCode = CurrentVersionReleaseNotes.VERSION_CODE,
        notesBody = CurrentVersionReleaseNotes.MARKDOWN,
    )
    val canOpenPostUpdateNotes = startupVisualReady &&
        !statementDialogVisible &&
        currentRoute == Routes.ROOT &&
        !accountOwnsInput &&
        !homeSearchActive &&
        !homeModuleTrayVisible &&
        !queueOwnsInput &&
        !playerTransitionVisible &&
        shouldShowPostUpdateNotes
    var postUpdateNotesLatched by remember { mutableStateOf(false) }
    LaunchedEffect(canOpenPostUpdateNotes, shouldShowPostUpdateNotes, statementDialogVisible) {
        if (!shouldShowPostUpdateNotes || statementDialogVisible) {
            postUpdateNotesLatched = false
        } else if (!postUpdateNotesLatched && canOpenPostUpdateNotes) {
            // Debounce briefly so cold-start artwork/playlist hydration settles
            // before presenting the dialog; once latched, transient readiness
            // dips never unmount and re-open it.
            delay(POST_UPDATE_NOTES_SETTLE_DELAY_MS)
            postUpdateNotesLatched = true
        }
    }
    val postUpdateNotesVisible = shouldKeepPostUpdateReleaseNotesVisible(
        alreadyPresented = postUpdateNotesLatched,
        shouldShowNotes = shouldShowPostUpdateNotes,
        statementDialogVisible = statementDialogVisible,
    )
    val postUpdateNotesBlocking = postUpdateNotesVisible ||
        (shouldShowPostUpdateNotes && !statementDialogVisible)
    val seenOnboardingState by onboardingGuideViewModel.seenState.collectAsStateWithLifecycle()
    val onboardingAnchors = LocalOnboardingAnchors.current
    val accountSheetExpanded = onboardingAnchors.accountSheetExpanded.value
    val playerActiveForOnboarding = playerOwnsInput && currentRoute != Routes.IMMERSIVE
    val accountActiveForOnboarding = accountOwnsInput && currentRoute == Routes.ROOT && !playerTransitionVisible
    val activeOnboardingScene = when {
        currentRoute == Routes.IMMERSIVE -> OnboardingScene.IMMERSIVE
        playerActiveForOnboarding -> OnboardingScene.PLAYER
        accountActiveForOnboarding -> if (accountSheetExpanded) OnboardingScene.ACCOUNT_EXPANDED else OnboardingScene.ACCOUNT
        currentRoute == Routes.DAILY_PATTERN || currentRoute == Routes.DAILY_COLLECTION_PATTERN ->
            resolveDailyOnboardingScene(onboardingAnchors.dailyShelfMode.value)
        currentRoute == Routes.PLAYLIST_PATTERN ||
            currentRoute == Routes.NETEASE_PLAYLIST_PATTERN ||
            currentRoute == Routes.PLATFORM_PLAYLIST_PATTERN || currentRoute == Routes.SEARCH_PLAYLIST_PATTERN -> OnboardingScene.PLAYLIST
        currentRoute == Routes.ROOT -> when (topLevelPagerState.currentPage) {
            SongChromeDestination.Home.ordinal -> OnboardingScene.HOME
            SongChromeDestination.Library.ordinal -> OnboardingScene.LIBRARY
            SongChromeDestination.Archive.ordinal -> OnboardingScene.ARCHIVE
            else -> null
        }
        else -> null
    }
    val onboardingAllowed = startupReady &&
        statementAcknowledged == true &&
        !postUpdateNotesBlocking &&
        (!accountOwnsInput || accountActiveForOnboarding) &&
        !homeSearchActive &&
        !homeModuleTrayVisible &&
        !queueOwnsInput &&
        (!playerTransitionVisible || playerActiveForOnboarding || currentRoute == Routes.IMMERSIVE)
    AppUpdateHost(
        viewModel = updateViewModel,
        allowAutomaticCheck = startupReady && !statementDialogVisible && !postUpdateNotesBlocking &&
            currentRoute == Routes.ROOT &&
            topLevelPagerState.currentPage != SongChromeDestination.Settings.ordinal,
        canShowDialog = !statementDialogVisible && !postUpdateNotesBlocking &&
            currentRoute == Routes.ROOT && !accountOwnsInput,
        glassColor = miniBarColor,
    )
    if (statementDialogVisible) {
        FirstLaunchStatementDialog(
            glassColor = miniBarColor,
            onAcknowledge = statementViewModel::acknowledge,
        )
    }
    if (postUpdateNotesVisible) {
        PostUpdateReleaseNotesDialog(
            versionName = CurrentVersionReleaseNotes.VERSION_NAME,
            releaseNotes = CurrentVersionReleaseNotes.MARKDOWN,
            glassColor = miniBarColor,
            onDismiss = postUpdateNotesViewModel::markSeen,
        )
    }
    OnboardingGuideOverlay(
        scene = activeOnboardingScene,
        seenState = seenOnboardingState,
        enabled = onboardingAllowed,
        glassColor = miniBarColor,
        onAcknowledge = onboardingGuideViewModel::markSeen,
        onSkipAll = onboardingGuideViewModel::skipAll,
    )
}
