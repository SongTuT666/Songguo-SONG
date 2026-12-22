package com.songguomusic.app.ui.screens.search

import com.songguomusic.app.ui.theme.songTextColor
import com.songguomusic.app.ui.screens.catalog.catalogEntrySource

import com.songguomusic.app.ui.components.LiquidGlassOverlay
import com.songguomusic.app.ui.components.LocalPlaybackPageBackgroundEnabled
import androidx.activity.compose.BackHandler
import android.net.Uri
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.focus.onFocusChanged
import com.songguomusic.app.ui.components.rememberGlassPanelMotion
import com.songguomusic.app.ui.components.ButtonGlassExpansion
import com.songguomusic.app.ui.components.ButtonGlassExpansionProfile
import com.songguomusic.app.ui.components.ReferenceButtonCardBackground
import com.songguomusic.app.ui.components.paintOnlyRetiringScene
import com.songguomusic.app.ui.motion.sourceSurfaceMotion
import com.songguomusic.app.ui.motion.contentArrival
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.songguomusic.app.ui.components.songMetadataMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongOutlinedTextField as OutlinedTextField
import androidx.compose.material3.Scaffold
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.constrainHeight
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.R
import com.songguomusic.app.ui.components.ClearGlassInk
import com.songguomusic.app.ui.components.ClearGlassSecondaryInk
import com.songguomusic.app.ui.components.playbackGlassForegroundColor
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.CatalogCollectionSourceMark
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.liquidTouchLight
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.favoriteCelebration
import com.songguomusic.app.ui.components.rememberFavoriteCelebration
import com.songguomusic.app.ui.components.SongRowMoreGlyph
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.model.officialTrackUrl
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.model.platformIdentityKeys
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.plugins.InstalledMusicPlugin
import com.songguomusic.app.data.plugins.MusicPluginStore
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.plugins.PluginAppSource
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.supportsArtistSearch
import com.songguomusic.app.data.model.supportsAlbumSearch
import com.songguomusic.app.data.prefs.MineLayoutRepository
import com.songguomusic.app.data.prefs.SearchHistoryRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.bodianTrackId
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.ui.screens.player.writableForPlayerSong
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.belongsToQishuiLibrary
import com.songguomusic.app.data.remote.supportsSongComments
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.MusicCatalogRepository
import com.songguomusic.app.data.remote.catalog.PublicPlaylistCatalog
import com.songguomusic.app.data.remote.catalog.QishuiCatalogSearch
import com.songguomusic.app.data.remote.catalog.QishuiSearchResultsWithheld
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.LocalGlassMenuImmediate
import com.songguomusic.app.ui.components.GlassDropdownMenuItem as DropdownMenuItem
import com.songguomusic.app.ui.components.MusicSourceMark
import com.songguomusic.app.ui.components.musicSourceMarkSelection
import com.songguomusic.app.ui.components.PlatformAddToPlaylistDialog
import com.songguomusic.app.ui.components.OfficialTrackMenuItems
import com.songguomusic.app.ui.components.shouldShowOfficialTrackMenuItems
import com.songguomusic.app.ui.components.SongVipBadge
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.searchCardOpeningSpring
import com.songguomusic.app.ui.motion.referenceCardSourceIconAlpha
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.screens.catalog.CatalogSongCommentsMenuItem
import com.songguomusic.app.ui.screens.catalog.CatalogSongMenuItems
import com.songguomusic.app.ui.screens.catalog.catalogSongLinks
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val STANDALONE_SEARCH_OWNER = "standalone-search"

private class BoundSearchUiState(
    val localResults: List<Song>,
    val onlineResults: List<Song>,
    val artistResults: List<CatalogArtist>,
    val albumResults: List<CatalogAlbum>,
    val playlistResults: List<PlatformPlaylist>,
    val resultKind: SearchResultKind,
    val searchError: String?,
    val songCreditKey: CatalogSearchKey?,
    val loadMoreError: String?,
    val onlineLoading: Boolean,
    val loadingMore: Boolean,
    val hasMoreResults: Boolean,
    val onlineEnabled: Boolean,
    val playingOnlineId: String?,
    val localFavoriteIds: Set<Long>,
    val searchFavorites: Map<String, SearchFavoriteRows>,
    val history: List<String>,
    val sourceScope: SearchSourceScope,
    val onlineResultKey: CatalogSearchKey?,
    val availableSourceOptions: List<SearchSourceOption>,
    val queryText: String,
) {
    val activeSourceOption: SearchSourceOption
        get() = SearchSourceOption(sourceScope.source, sourceScope.pluginId, sourceScope.pluginName)
}

@Composable
private fun rememberBoundSearchUiState(viewModel: SearchViewModel): BoundSearchUiState = BoundSearchUiState(
    localResults = viewModel.localResults.collectAsStateWithLifecycle().value,
    onlineResults = viewModel.onlineResults.collectAsStateWithLifecycle().value,
    artistResults = viewModel.artistResults.collectAsStateWithLifecycle().value,
    albumResults = viewModel.albumResults.collectAsStateWithLifecycle().value,
    playlistResults = viewModel.playlistResults.collectAsStateWithLifecycle().value,
    resultKind = viewModel.resultKind.collectAsStateWithLifecycle().value,
    searchError = viewModel.searchError.collectAsStateWithLifecycle().value,
    songCreditKey = viewModel.songCreditKey.collectAsStateWithLifecycle().value,
    loadMoreError = viewModel.loadMoreError.collectAsStateWithLifecycle().value,
    onlineLoading = viewModel.onlineLoading.collectAsStateWithLifecycle().value,
    loadingMore = viewModel.loadingMore.collectAsStateWithLifecycle().value,
    hasMoreResults = viewModel.hasMoreResults.collectAsStateWithLifecycle().value,
    onlineEnabled = viewModel.onlineEnabled.collectAsStateWithLifecycle().value,
    playingOnlineId = viewModel.playingOnlineId.collectAsStateWithLifecycle().value,
    localFavoriteIds = viewModel.localFavoriteIds.collectAsStateWithLifecycle().value,
    searchFavorites = viewModel.searchFavorites.collectAsStateWithLifecycle().value,
    history = viewModel.history.collectAsStateWithLifecycle().value,
    sourceScope = viewModel.sourceScope.collectAsStateWithLifecycle().value,
    onlineResultKey = viewModel.onlineResultKey.collectAsStateWithLifecycle().value,
    availableSourceOptions = viewModel.availableSourceOptions.collectAsStateWithLifecycle().value,
    queryText = viewModel.queryText.collectAsStateWithLifecycle().value,
)

@Composable
private fun BoundSearchResultsContent(
    viewModel: SearchViewModel,
    state: BoundSearchUiState,
    modifier: Modifier,
    onUseHistory: (String) -> Unit,
    onPlayLocal: (Int) -> Unit,
    onPlayOnline: (List<Song>, Int) -> Unit,
    onAddToPlaylist: (Song, SearchFavoriteAccount?) -> Unit,
    playlistPicker: @Composable () -> Unit,
    onSelectKind: (SearchResultKind) -> Unit,
    onOpenArtist: (CatalogArtist, SearchListPosition) -> Unit,
    onOpenAlbum: (CatalogAlbum, SearchListPosition) -> Unit,
    onOpenPlaylist: (PlatformPlaylist, SearchListPosition, CatalogSearchKey) -> Unit,
    songReturnOwner: String?,
    restoredSearch: SearchDetailReturn?,
    inputAllowed: () -> Boolean = { true },
) {
    SearchResultsContent(
        queryText = state.queryText,
        resultKind = state.resultKind,
        artistResults = state.artistResults,
        albumResults = state.albumResults,
        playlistResults = state.playlistResults,
        searchError = state.searchError,
        songCreditKey = state.songCreditKey,
        loadMoreError = state.loadMoreError,
        localResults = state.localResults,
        onlineResults = state.onlineResults,
        onlineLoading = state.onlineLoading,
        loadingMore = state.loadingMore,
        hasMoreResults = state.hasMoreResults,
        onlineEnabled = state.onlineEnabled,
        playingOnlineId = state.playingOnlineId,
        canStartOnlinePlayback = { viewModel.playingOnlineId.value == null },
        localFavoriteIds = state.localFavoriteIds,
        searchFavorites = state.searchFavorites,
        sourceScope = state.sourceScope,
        onlineResultKey = state.onlineResultKey,
        history = state.history,
        modifier = modifier,
        onClearHistory = viewModel::clearHistory,
        onUseHistory = onUseHistory,
        onPlayLocal = onPlayLocal,
        onPlayOnline = onPlayOnline,
        onToggleFavorite = viewModel::toggleFavorite,
        prepareQishuiFavorites = viewModel::prepareQishuiSearchFavorites,
        onPlayNext = viewModel::playNext,
        onAddToPlaylist = onAddToPlaylist,
        playlistPicker = playlistPicker,
        onLoadMore = viewModel::loadMore,
        onRetry = viewModel::retrySearch,
        onSelectKind = onSelectKind,
        onOpenArtist = onOpenArtist,
        onOpenAlbum = onOpenAlbum,
        onOpenPlaylist = onOpenPlaylist,
        songReturnOwner = songReturnOwner,
        prepareSongPageReturn = viewModel::prepareSongPageReturn,
        restoredSearch = restoredSearch,
        inputAllowed = inputAllowed,
    )
}

@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenPublicPlaylist: (PlatformPlaylist) -> Unit,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val ui = rememberBoundSearchUiState(viewModel)
    val localResults = ui.localResults
    val resultKind = ui.resultKind
    val sourceScope = ui.sourceScope
    val availableSourceOptions = ui.availableSourceOptions
    val queryText = ui.queryText
    var sourceMenuExpanded by remember { mutableStateOf(false) }
    val activeSourceOption = remember(sourceScope) { ui.activeSourceOption }
    LaunchedEffect(availableSourceOptions.size) {
        if (availableSourceOptions.size <= 1) sourceMenuExpanded = false
    }
    val motion = LocalSongMotion.current
    val sourceExpandProgress by animateFloatAsState(
        targetValue = if (sourceMenuExpanded && availableSourceOptions.size > 1) 1f else 0f,
        animationSpec = searchSourceTrayAnimationSpec(sourceMenuExpanded, motion.spatialMotionEnabled),
        label = "standaloneSearchSourceExpand",
    )
    val leftContentAlpha = searchSourceTrayLeftContentAlpha(sourceExpandProgress)

    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val catalogNavigation = com.songguomusic.app.ui.screens.catalog.rememberSourceCatalogNavigation()

    val restoredSearch = remember(viewModel) { viewModel.takeCatalogReturn(STANDALONE_SEARCH_OWNER) }
    var needsInitialFocus by rememberSaveable { mutableStateOf(restoredSearch == null) }
    fun openCatalogResult(itemKey: String, position: SearchListPosition,
        key: CatalogSearchKey = sourceScope.key(queryText, resultKind), open: () -> Unit) {
        if (!viewModel.isCurrentCatalogResult(key, itemKey)) return
        val origin = SearchDetailReturn(STANDALONE_SEARCH_OWNER, key, sourceScope.selectionKey, position)
        viewModel.rememberQuery(queryText)
        keyboard?.hide()
        open()
        if (catalogNavigation.isCurrentDetail(itemKey)) viewModel.rememberCatalogReturn(origin)
    }
    LaunchedEffect(Unit) {
        if (needsInitialFocus) {
            delay(120)
            focusRequester.requestFocus()
            keyboard?.show()
            needsInitialFocus = false
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = if (LocalPlaybackPageBackgroundEnabled.current) Color.Transparent
            else MaterialTheme.colorScheme.background,
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Box(
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    OutlinedTextField(
                        value = queryText,
                        onValueChange = { next ->
                            if (sourceMenuExpanded) sourceMenuExpanded = false
                            viewModel.setQuery(next)
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = leftContentAlpha),
                        ),
                        placeholder = {
                            Text(
                                text = searchPlaceholder(sourceScope),
                                modifier = Modifier.graphicsLayer {
                                    alpha = leftContentAlpha
                                    translationX = -10.dp.toPx() * sourceExpandProgress.coerceIn(0f, 1f)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Filled.Search,
                                contentDescription = null,
                                modifier = Modifier.graphicsLayer {
                                    alpha = leftContentAlpha
                                    translationX = -10.dp.toPx() * sourceExpandProgress.coerceIn(0f, 1f)
                                },
                            )
                        },
                        trailingIcon = { Spacer(Modifier.size(PageHeaderMetrics.TouchSize)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            sourceMenuExpanded = false
                            viewModel.rememberQuery(queryText)
                            viewModel.submitQuery(queryText)
                        }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    )
                    InlineSearchSourceSwitcher(
                        selectedOption = activeSourceOption,
                        availableOptions = availableSourceOptions,
                        expanded = sourceMenuExpanded,
                        expandProgress = sourceExpandProgress,
                        onExpandedChange = { open ->
                            sourceMenuExpanded = open && availableSourceOptions.size > 1
                        },
                        onSelect = viewModel::selectSearchSource,
                        iconSize = 25.dp,
                        slotHeight = PageHeaderMetrics.TouchSize,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    )
                }
            }

            BoundSearchResultsContent(
                viewModel = viewModel,
                state = ui,
                modifier = Modifier.fillMaxSize(),
                onUseHistory = { query ->
                    viewModel.submitQuery(query)
                    viewModel.rememberQuery(query)
                },
                onPlayLocal = { index ->
                    keyboard?.hide()
                    focusManager.clearFocus(force = true)
                    viewModel.rememberQuery(queryText)
                    if (viewModel.playLocal(localResults, index)) onOpenPlayer()
                },
                onPlayOnline = { list, index ->
                    keyboard?.hide()
                    focusManager.clearFocus(force = true)
                    viewModel.rememberQuery(queryText)
                    viewModel.playOnline(list, index, onOpenPlayer)
                },
                onAddToPlaylist = { song, account ->
                    keyboard?.hide()
                    viewModel.openPlaylistPicker(song, account)
                },
                playlistPicker = { SearchPlaylistPicker(viewModel) },
                onSelectKind = viewModel::setResultKind,
                onOpenArtist = { artist, position ->
                    openCatalogResult(artist.stableKey, position) { catalogNavigation.openArtist(artist) }
                },
                onOpenAlbum = { album, position ->
                    openCatalogResult(album.stableKey, position) { catalogNavigation.openAlbum(album) }
                },
                onOpenPlaylist = { playlist, position, key ->
                    openCatalogResult(playlist.searchResultKey, position, key) { onOpenPublicPlaylist(playlist) }
                },
                songReturnOwner = STANDALONE_SEARCH_OWNER,
                restoredSearch = restoredSearch,
            )
        }
    }
}

internal val SearchResultRowHeight = 70.dp
internal val SearchResultsMaxHeight = 480.dp + SearchResultRowHeight

/** Synchronous ownership handoff; a retiring instance cannot unbind its replacement. */
internal class SearchOverlayReopenController {
    private var owner: Any? = null
    private var action: (() -> Boolean)? = null

    fun bind(owner: Any, action: () -> Boolean) {
        this.owner = owner
        this.action = action
    }

    fun unbind(owner: Any) {
        if (this.owner === owner) {
            this.owner = null
            action = null
        }
    }

    fun reopen(): Boolean = action?.invoke() == true
    fun isReturning(): Boolean = (owner as? com.songguomusic.app.ui.components.GlassPanelMotion)
        ?.let { it.closing && it.canReopen } == true
}

private val SearchCardCornerRadius = 27.dp

/** 首页搜索：搜索框保持原位，结果玻璃层只在其下方展开。 */
@Composable
internal fun SearchGlassOverlay(
    glassColor: Color,
    onDismiss: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenPublicPlaylist: (PlatformPlaylist) -> Unit,
    viewModel: SearchViewModel = hiltViewModel(),
    searchFieldSideInset: Dp = 0.dp,
    searchFieldHeight: Dp = 46.dp,
    compactSourceSelector: Boolean = false,
    searchFieldShape: Shape? = null,
    searchFieldExpanded: Boolean = true,
    returningToBrowse: Boolean = false,
    onReturnToBrowsing: (() -> Unit)? = null,
    reopenRequest: Int = 0,
    reopenController: SearchOverlayReopenController? = null,
    searchFieldStartInset: Dp = searchFieldSideInset,
    searchFieldEndInset: Dp = searchFieldSideInset,
    sourceKey: String? = null,
    restoredSearch: SearchDetailReturn? = null,
) {
    val ui = rememberBoundSearchUiState(viewModel)
    val localResults = ui.localResults
    val resultKind = ui.resultKind
    val sourceScope = ui.sourceScope
    val availableSourceOptions = ui.availableSourceOptions
    val queryText = ui.queryText
    val activeSourceOption = remember(sourceScope) { ui.activeSourceOption }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val catalogNavigation = com.songguomusic.app.ui.screens.catalog.rememberSourceCatalogNavigation()
    val hostView = androidx.compose.ui.platform.LocalView.current
    val motion = LocalSongMotion.current
    val panelMotion = rememberGlassPanelMotion(sourceKey = sourceKey,
        openingSpec = if (sourceKey != null) ::searchCardOpeningSpring else null)
    val shellDensity = LocalDensity.current
    // On Android 12+ both endpoints sample the same live playback glass. Keep one moving
    // rim and transfer only the ink. Older devices still need their distinct source material.
    val sharedGlass = android.os.Build.VERSION.SDK_INT >= 31
    val searchExpansion = if (sourceKey != null) remember(panelMotion, shellDensity.density, sharedGlass) {
        ButtonGlassExpansion(
            progress = { panelMotion.visualProgress }, anchor = { panelMotion.anchor },
            markDrawn = { panelMotion.drawStart.markDrawn() },
            radius = with(shellDensity) { SearchCardCornerRadius.toPx() }, density = shellDensity.density,
            profile = ButtonGlassExpansionProfile.PLAYBACK_BAR, expandedElevationDp = 12f,
            velocity = { panelMotion.visualVelocity }, returnHandoff = panelMotion.sourceReturnHandoff,
            preserveSourceCorners = true, blendCompleteSource = !sharedGlass,
            elasticSearchOutline = true, alignCarrierToOutline = true,
        )
    } else null
    SideEffect {
        if (searchExpansion != null) {
            panelMotion.referenceCardMotion = true
            panelMotion.elasticButtonMotion = true
        }
    }
    val closing = panelMotion.closing
    val ordinaryRetiring = searchExpansion != null && panelMotion.closing && panelMotion.canReopen
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnReturnToBrowsing by rememberUpdatedState(onReturnToBrowsing)
    val currentReturningToBrowse by rememberUpdatedState(returningToBrowse)
    DisposableEffect(panelMotion, reopenController) {
        reopenController?.bind(panelMotion) {
            panelMotion.reopen().also { accepted ->
                if (accepted) searchExpansion?.reclaimSource()
            }
        }
        onDispose { reopenController?.unbind(panelMotion) }
    }
    var sourceMenuExpanded by remember { mutableStateOf(false) }
    val fieldInk = if (compactSourceSelector) playbackGlassForegroundColor(ClearGlassInk) else ClearGlassInk
    val fieldSecondaryInk = if (compactSourceSelector) playbackGlassForegroundColor(ClearGlassSecondaryInk) else ClearGlassSecondaryInk
    val sourceSelectorInputAllowed by remember(panelMotion, compactSourceSelector) {
        derivedStateOf {
            !panelMotion.closing && (!compactSourceSelector || panelMotion.visualProgress >= .12f)
        }
    }
    LaunchedEffect(sourceSelectorInputAllowed, availableSourceOptions.size) {
        if (!sourceSelectorInputAllowed || availableSourceOptions.size <= 1) sourceMenuExpanded = false
    }
    val sourceExpandProgress by animateFloatAsState(
        targetValue = if (sourceMenuExpanded && sourceSelectorInputAllowed && availableSourceOptions.size > 1) 1f else 0f,
        animationSpec = searchSourceTrayAnimationSpec(sourceMenuExpanded, motion.spatialMotionEnabled),
        label = "overlaySearchSourceExpand",
    )
    val leftContentAlpha = searchSourceTrayLeftContentAlpha(sourceExpandProgress)

    DisposableEffect(Unit) {
        onDispose {
            // A cancellation already cleared search focus when it returned input. Do not
            // clear a new browsing owner's focus when the retiring card finally leaves.
            if (!currentReturningToBrowse) {
                keyboard?.hide()
                focusManager.clearFocus(force = true)
            }
        }
    }

    fun close(afterClose: (() -> Unit)? = null) {
        if (panelMotion.closing) return
        sourceMenuExpanded = false
        // Only a cancellation may reverse. A result already chosen must retain its handoff.
        panelMotion.dismiss(allowReopen = afterClose == null) { currentOnDismiss(); afterClose?.invoke() }
        if (afterClose == null) currentOnReturnToBrowsing?.invoke()
        keyboard?.hide()
        focusManager.clearFocus(force = true)
    }

    fun openCatalogResult(itemKey: String, position: SearchListPosition,
        key: CatalogSearchKey = sourceScope.key(queryText, resultKind), open: () -> Unit) {
        if (!viewModel.isCurrentCatalogResult(key, itemKey)) return
        val origin = sourceKey?.let { SearchDetailReturn(it, key, sourceScope.selectionKey, position) }
        viewModel.rememberQuery(queryText)
        close {
            if (viewModel.isCurrentCatalogResult(key, itemKey)) {
                open()
                if (origin != null && catalogNavigation.isCurrentDetail(itemKey)) viewModel.rememberCatalogReturn(origin)
            }
        }
    }

    LaunchedEffect(Unit) {
        if (restoredSearch == null) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
    LaunchedEffect(reopenRequest) {
        // The same input remains placed through the return, including its scroll position.
        if (reopenRequest > 0 && !currentReturningToBrowse && !panelMotion.closing) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }

    fun handleBack() {
        if (closing) return
        val imeVisible = androidx.core.view.ViewCompat.getRootWindowInsets(hostView)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
        when (
            searchBackAction(
                searchVisible = true,
                sourcePickerVisible = sourceMenuExpanded,
                imeVisible = imeVisible,
            )
        ) {
            SearchBackAction.HIDE_IME -> {
                keyboard?.hide()
                focusManager.clearFocus(force = true)
            }
            SearchBackAction.CLOSE_SEARCH -> close()
            SearchBackAction.COLLAPSE_SOURCE_PICKER -> sourceMenuExpanded = false
            SearchBackAction.PROPAGATE,
            -> Unit
        }
    }

    // Keep this anchored surface in the Activity's composition/window. A focusable Popup
    // owns a second back dispatcher on some OEMs: edge-back can bypass its key handler and
    // expose the anchor between two window frames. One window has one IME/back owner.
    BackHandler(enabled = !returningToBrowse && !ordinaryRetiring, onBack = ::handleBack)
    Box(Modifier.then(if (searchExpansion == null)
        Modifier.paintOnlyRetiringScene { panelMotion.closing && panelMotion.canReopen } else Modifier)
        .fillMaxSize().testTag("search_overlay")) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // A full-window clickable treats an unconsumed sideways drag as a click.
                // Only genuine stationary, non-edge taps dismiss the scrim. System back
                // owns edge gestures; child fields/results retain their own pointer handling.
                .then(if (ordinaryRetiring || returningToBrowse) Modifier else Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        var maxDistance = 0f
                        var consumedByChild = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            maxDistance = maxOf(maxDistance, (change.position - down.position).getDistance())
                            consumedByChild = consumedByChild || change.isConsumed || event.changes.size > 1
                            if (!change.pressed) {
                                if (!consumedByChild && isSearchDismissTap(
                                        startX = down.position.x,
                                        width = size.width.toFloat(),
                                        edgeInset = 24.dp.toPx(),
                                        maxDistance = maxDistance,
                                        touchSlop = viewConfiguration.touchSlop,
                                    )
                                ) {
                                    if (sourceMenuExpanded) sourceMenuExpanded = false else close()
                                }
                                break
                            }
                        }
                    }
                }),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(
                        WindowInsets.ime.union(
                            WindowInsets.navigationBars.add(WindowInsets(bottom = 144.dp)),
                        ),
                    )
                    .statusBarsPadding()
                    // 与主页锚点完全同坐标，打开和收起不重新定位搜索框。
                    .padding(horizontal = PageCardMetrics.HorizontalPadding)
                    .padding(top = 8.dp),
            ) {
                val searchShape = searchFieldShape ?: RoundedCornerShape(23.dp)
                Box(Modifier.fillMaxWidth()
                    .onGloballyPositioned { coordinates ->
                        searchExpansion?.updateDestination(Rect(coordinates.localToScreen(Offset.Zero),
                            Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())))
                    }.then(searchExpansion?.motionModifier(trackSource = false) ?: Modifier)) {
                if (searchExpansion != null) ReferenceButtonCardBackground(searchExpansion.carrierShape(),
                    Modifier.matchParentSize().then(searchExpansion.carrierModifier()), searchExpansion)
                // The field keeps native text at its measured origin as the glass moves.
                Column(Modifier.fillMaxWidth().then(
                    searchExpansion?.contentModifier(revealContent = false, preserveContentOrigin = true,
                        refractContent = false) ?: Modifier)) {
                // An unplaced text field drops its nested display lists, so a single recording
                // can go blank before the source label arrives. Keep the small field live and
                // hand its hit region back immediately, independently of the frozen results.
                val fieldInkLayer = if (sharedGlass && searchExpansion != null) Modifier.graphicsLayer {
                    val progress = searchExpansion.visualProgress()
                    val visual = panelMotion.anchor?.visual
                    alpha = if (visual?.hasRecordedPixels == true && visual.foreground?.hasRecordedPixels == true)
                        1f - referenceCardSourceIconAlpha(progress) else 1f
                } else Modifier
                Box(Modifier.fillMaxWidth().then(fieldInkLayer).then(if (searchExpansion != null)
                    Modifier.paintOnlyRetiringScene { panelMotion.closing && panelMotion.canReopen } else Modifier)) {
                if (returningToBrowse && searchExpansion == null) {
                    // Keep the retiring results card in exactly its former layout slot.
                    // The persistent Root lens now owns this field's browsing content/input.
                    Spacer(Modifier.fillMaxWidth().height(searchFieldHeight))
                } else {
                Box(
                    modifier = Modifier
                        .padding(start = searchFieldStartInset, end = searchFieldEndInset)
                        .fillMaxWidth()
                        .height(searchFieldHeight)
                        // Home keeps the actual glass lens mounted. This layer only provides
                        // input; no second tint, rim, or persistent focus wash may cover it.
                        .liquidTouchLight(searchShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = panelMotion.canReopen,
                        ) {
                            if (sourceMenuExpanded) {
                                sourceMenuExpanded = false
                            } else if (panelMotion.reopen()) {
                                focusRequester.requestFocus()
                                keyboard?.show()
                            }
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .matchParentSize()
                            .padding(
                                start = 14.dp,
                                end = if (compactSourceSelector) PageHeaderMetrics.TouchSize else 56.dp,
                            )
                            .graphicsLayer {
                                alpha = leftContentAlpha
                                val shift = sourceExpandProgress.coerceIn(0f, 1f)
                                translationX = -10.dp.toPx() * shift
                                val scale = 1f - 0.04f * shift
                                scaleX = scale
                                scaleY = scale
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = null,
                            tint = fieldSecondaryInk,
                            modifier = Modifier.size(PageHeaderMetrics.IconSize),
                        )
                        Spacer(Modifier.width(PageHeaderMetrics.ButtonContentGap))
                        BasicTextField(
                            value = queryText,
                            onValueChange = { next ->
                                if (sourceMenuExpanded) sourceMenuExpanded = false
                                viewModel.setQuery(next)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("search_input")
                                .pointerInput(panelMotion) {
                                    awaitEachGesture {
                                        // Observe explicit contact before BasicTextField consumes it.
                                        // Automatic focus must not reverse an accepted dismissal.
                                        awaitFirstDown(
                                            requireUnconsumed = false,
                                            pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial,
                                        )
                                        if (panelMotion.closing && panelMotion.canReopen && panelMotion.reopen()) {
                                            focusRequester.requestFocus()
                                            keyboard?.show()
                                        }
                                    }
                                }
                                .focusRequester(focusRequester)
                                .onFocusChanged { focus ->
                                    if (focus.isFocused && !panelMotion.closing) panelMotion.reopen()
                                },
                            enabled = panelMotion.canReopen,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = PageHeaderMetrics.ButtonLabelSize,
                                lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
                                color = songTextColor(fieldInk),
                            ),
                            cursorBrush = SolidColor((if (compactSourceSelector) fieldInk else Color.White).copy(alpha = 0.92f)),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                sourceMenuExpanded = false
                                viewModel.rememberQuery(queryText)
                                viewModel.submitQuery(queryText)
                            }),
                            decorationBox = { innerTextField ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    if (queryText.isBlank()) {
                                        Text(
                                            text = searchPlaceholder(sourceScope),
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontSize = PageHeaderMetrics.ButtonLabelSize,
                                                lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
                                            ),
                                            // 与主页关闭态完全同亮度，切换成输入控件时不闪。
                                            color = fieldSecondaryInk,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    innerTextField()
                                }
                            },
                        )
                    }
                    InlineSearchSourceSwitcher(
                        selectedOption = activeSourceOption,
                        availableOptions = availableSourceOptions,
                        expanded = sourceMenuExpanded && sourceSelectorInputAllowed,
                        expandProgress = sourceExpandProgress,
                        onExpandedChange = { open ->
                            if (!open || (sourceSelectorInputAllowed && availableSourceOptions.size > 1)) {
                                sourceMenuExpanded = open
                            }
                        },
                        onSelect = viewModel::selectSearchSource,
                        enabled = sourceSelectorInputAllowed,
                        iconSize = if (compactSourceSelector) PageHeaderMetrics.IconSize else 25.dp,
                        slotHeight = searchFieldHeight,
                        anchorIconModifier = if (compactSourceSelector) Modifier.drawWithContent {
                            val pose = searchSourceIconPose(panelMotion.visualProgress)
                            val offsetY = pose.offsetYDp.dp.toPx()
                            withTransform({
                                translate(0f, offsetY)
                                scale(pose.scaleX, pose.scaleY, center)
                            }) { this@drawWithContent.drawContent() }
                        } else Modifier,
                        anchorContainerModifier = if (compactSourceSelector) Modifier.graphicsLayer {
                            // This slot is present from the first frame. Its sharp icon
                            // follows the same panel clock instead of mounting at p=1.
                            val t = ((panelMotion.visualProgress - .04f) / .56f).coerceIn(0f, 1f)
                            alpha = t * t * (3f - 2f * t)
                        } else Modifier,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = if (compactSourceSelector) 0.dp else 10.dp),
                    )
                }
                }
                }

                SearchRetiringBody(
                    enabled = searchExpansion != null,
                    retiring = { panelMotion.closing && panelMotion.canReopen },
                    // Keep fading the recorded results after their input nodes are unplaced.
                    modifier = if (searchExpansion != null) Modifier.fillMaxWidth().graphicsLayer {
                        alpha = searchExpansion.contentRevealAlpha()
                    } else Modifier,
                ) {
                Box((if (searchExpansion != null) Modifier else Modifier.sourceSurfaceMotion({ panelMotion.progress.value },
                    fallbackOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f, 0f),
                    drawStart = panelMotion.drawStart)).pointerInput(closing) {
                    if (closing) awaitPointerEventScope {
                        while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                            .changes.forEach { it.consume() }
                    }
                }) {
                    // The input is a pill, while the tall results panel has fixed corners.
                    val resultsShape = RoundedCornerShape(if (searchExpansion != null) SearchCardCornerRadius else 18.dp)
                    val resultsModifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .heightIn(min = 132.dp, max = SearchResultsMaxHeight)
                            .clip(resultsShape)
                            .clickable(interactionSource = null, indication = null, onClick = {})
                    val resultsSurface: @Composable (@Composable () -> Unit) -> Unit = { body ->
                        LiquidGlassOverlay(shape = resultsShape, glassColor = glassColor,
                            revealProgress = { panelMotion.visualProgress }, modifier = resultsModifier,
                            drawGlassSurface = searchExpansion == null) { body() }
                    }
                    resultsSurface {
                        // The shared overlay samples Home and gives only the results and
                        // their nested controls the Mini's optics and matching foreground.
                        BoundSearchResultsContent(
                            viewModel = viewModel,
                            state = ui,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 132.dp, max = SearchResultsMaxHeight),
                            onUseHistory = { query ->
                                sourceMenuExpanded = false
                                viewModel.submitQuery(query)
                                viewModel.rememberQuery(query)
                                focusRequester.requestFocus()
                            },
                            onPlayLocal = { index ->
                                keyboard?.hide()
                                focusManager.clearFocus(force = true)
                                viewModel.rememberQuery(queryText)
                                if (viewModel.playLocal(localResults, index)) close(onOpenPlayer)
                            },
                            onPlayOnline = { list, index ->
                                keyboard?.hide()
                                focusManager.clearFocus(force = true)
                                viewModel.rememberQuery(queryText)
                                viewModel.playOnline(list, index) {
                                    close(onOpenPlayer)
                                }
                            },
                            onAddToPlaylist = { song, account ->
                                keyboard?.hide()
                                viewModel.openPlaylistPicker(song, account)
                            },
                            playlistPicker = {
                                SearchPlaylistPicker(viewModel, inputAllowed = { !panelMotion.closing && !currentReturningToBrowse })
                            },
                            onSelectKind = { kind ->
                                sourceMenuExpanded = false
                                viewModel.setResultKind(kind)
                            },
                            onOpenArtist = { artist, position ->
                                openCatalogResult(artist.stableKey, position) { catalogNavigation.openArtist(artist) }
                            },
                            onOpenAlbum = { album, position ->
                                openCatalogResult(album.stableKey, position) { catalogNavigation.openAlbum(album) }
                            },
                            onOpenPlaylist = { playlist, position, key ->
                                openCatalogResult(playlist.searchResultKey, position, key) { onOpenPublicPlaylist(playlist) }
                            },
                            songReturnOwner = sourceKey,
                            restoredSearch = restoredSearch,
                            inputAllowed = { !panelMotion.closing && !currentReturningToBrowse },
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

/** Sharp content is retained independently from the real, still-live glass carrier. */
private class SearchBodyRecording(val layer: GraphicsLayer) {
    var recordedSize by mutableStateOf(IntSize.Zero)
    var measuredSize = IntSize.Zero
    var capturedForRetire by mutableStateOf(false)
}

@Composable
private fun SearchRetiringBody(
    enabled: Boolean,
    retiring: () -> Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(modifier) { content() }
        return
    }
    val layer = rememberGraphicsLayer()
    val recording = remember(layer) { SearchBodyRecording(layer) }
    val currentRetiring by rememberUpdatedState(retiring)
    Layout(modifier = modifier.drawWithContent {
        val isRetiring = currentRetiring()
        if (!isRetiring) {
            if (recording.capturedForRetire) recording.capturedForRetire = false
            drawContent()
        } else if (!recording.capturedForRetire) {
            drawContent()
            val recorded = recording.recordedSize
            if (!layer.isReleased && recorded.width > 0 && recorded.height > 0) {
                drawLayer(layer)
            }
        } else {
            val recorded = recording.recordedSize
            if (!layer.isReleased && recorded.width > 0 && recorded.height > 0) {
                drawLayer(layer)
            }
        }
    }, content = {
        Box(Modifier.drawWithContent {
            if (currentRetiring()) {
                layer.record { this@drawWithContent.drawContent() }
                if (recording.recordedSize != layer.size) recording.recordedSize = layer.size
                if (!recording.capturedForRetire) recording.capturedForRetire = true
            } else {
                drawContent()
            }
        }) { content() }
    }) { measurables, constraints ->
        val body = measurables.single().measure(constraints)
        val isRetiring = currentRetiring()
        val live = !isRetiring
        val held = recording.recordedSize.takeIf { it.width > 0 && it.height > 0 }
            ?: recording.measuredSize
        val extent = if (live || held.width <= 0 || held.height <= 0) IntSize(body.width, body.height) else held
        if (live) recording.measuredSize = extent
        layout(constraints.constrainWidth(extent.width), constraints.constrainHeight(extent.height)) {
            val placeInput = live || !recording.capturedForRetire
            if (placeInput) body.place(0, 0)
        }
    }
}

@Composable
private fun SearchResultsContent(
    queryText: String,
    resultKind: SearchResultKind,
    artistResults: List<CatalogArtist>,
    albumResults: List<CatalogAlbum>,
    playlistResults: List<PlatformPlaylist>,
    searchError: String?,
    songCreditKey: CatalogSearchKey?,
    loadMoreError: String?,
    localResults: List<Song>,
    onlineResults: List<Song>,
    onlineLoading: Boolean,
    loadingMore: Boolean,
    hasMoreResults: Boolean,
    onlineEnabled: Boolean,
    playingOnlineId: String?,
    canStartOnlinePlayback: () -> Boolean,
    localFavoriteIds: Set<Long>,
    searchFavorites: Map<String, SearchFavoriteRows>,
    sourceScope: SearchSourceScope,
    onlineResultKey: CatalogSearchKey?,
    history: List<String>,
    modifier: Modifier,
    onClearHistory: () -> Unit,
    onUseHistory: (String) -> Unit,
    onPlayLocal: (Int) -> Unit,
    onPlayOnline: (List<Song>, Int) -> Unit,
    onToggleFavorite: (Song, SearchFavoriteAccount?, Boolean?) -> Unit,
    prepareQishuiFavorites: suspend (Song, SearchFavoriteAccount) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToPlaylist: (Song, SearchFavoriteAccount?) -> Unit,
    playlistPicker: @Composable () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onSelectKind: (SearchResultKind) -> Unit,
    onOpenArtist: (CatalogArtist, SearchListPosition) -> Unit,
    onOpenAlbum: (CatalogAlbum, SearchListPosition) -> Unit,
    onOpenPlaylist: (PlatformPlaylist, SearchListPosition, CatalogSearchKey) -> Unit,
    songReturnOwner: String?,
    prepareSongPageReturn: (Song, SearchDetailReturn) -> (() -> Unit)?,
    restoredSearch: SearchDetailReturn? = null,
    inputAllowed: () -> Boolean = { true },
) {
    playlistPicker()
    val currentKey = sourceScope.key(queryText, resultKind)
    val selectedSource = currentKey.source
    val currentKind = currentKey.kind
    val canSearchOnline = selectedSource != MusicSource.LOCAL && onlineEnabled &&
        sourceScope.unavailableMessage == null && currentKey.query.isNotBlank()
    val currentOnlineState = canSearchOnline && onlineResultKey == currentKey
    val artists = remember(artistResults, currentOnlineState, selectedSource) {
        if (currentOnlineState) artistResults.filter { it.source == selectedSource } else emptyList()
    }
    val albums = remember(albumResults, currentOnlineState, selectedSource) {
        if (currentOnlineState) albumResults.filter { it.source == selectedSource } else emptyList()
    }
    val playlists = remember(playlistResults, currentOnlineState, currentKey) {
        if (currentOnlineState) playlistResults.filter(currentKey::acceptsPlaylist) else emptyList()
    }
    val sourceResults = remember(onlineResults, currentOnlineState, sourceScope) {
        if (currentOnlineState) onlineResults.filter(sourceScope::includes) else emptyList()
    }
    val firstQishui = sourceResults.firstOrNull()?.takeIf { it.source == MusicSource.QISHUI && inputAllowed() }
    val favoriteAccount = firstQishui?.let { searchFavorites[it.sourceIdentity]?.account }
    LaunchedEffect(currentKey, firstQishui?.stableKey, favoriteAccount) {
        if (firstQishui != null && favoriteAccount?.source == MusicSource.QISHUI) {
            prepareQishuiFavorites(firstQishui, favoriteAccount)
        }
    }
    val requestLoading = canSearchOnline && (!currentOnlineState || onlineLoading)
    val currentSearchError = searchError.takeIf { currentOnlineState }
    val currentLoadMoreError = loadMoreError.takeIf { currentOnlineState }
    var showLoading by remember(currentKey) { mutableStateOf(false) }
    LaunchedEffect(requestLoading, currentKey) {
        showLoading = false
        if (requestLoading) { kotlinx.coroutines.delay(160); showLoading = true }
    }
    val resultCount = when (currentKind) {
        SearchResultKind.SONGS -> if (selectedSource == MusicSource.LOCAL) localResults.size else sourceResults.size
        SearchResultKind.ARTISTS -> artists.size
        SearchResultKind.ALBUMS -> albums.size
        SearchResultKind.PLAYLISTS -> playlists.size
    }
    val resultsEmpty = resultCount == 0
    val moreAvailable = hasMoreResults && (selectedSource == MusicSource.LOCAL || currentOnlineState)
    val arrival = Modifier.contentArrival(currentKey, hasContent = !resultsEmpty, loading = requestLoading)
    Column(modifier) {
        val kinds = searchResultKinds(selectedSource)
        if (kinds.size > 1) {
            SearchResultKindSelector(currentKind, onSelectKind, selectedSource, inputAllowed, kinds)
        }
        val contentModifier = Modifier.fillMaxWidth().weight(1f, fill = false)
        key(currentKey) {
            val initialPosition = restoredSearch?.takeIf { it.key == currentKey }?.position
            val listState = rememberLazyListState(initialPosition?.index ?: 0, initialPosition?.offset ?: 0)
            LaunchedEffect(restoredSearch) {
                if (initialPosition != null && (listState.firstVisibleItemIndex != initialPosition.index ||
                        listState.firstVisibleItemScrollOffset != initialPosition.offset)) {
                    listState.requestScrollToItem(initialPosition.index, initialPosition.offset)
                }
            }
            var autoLoadedCount by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
            fun position() = SearchListPosition(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
            when {
                sourceScope.unavailableMessage != null -> {
                    Text(
                        text = sourceScope.unavailableMessage,
                        modifier = contentModifier.padding(24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                queryText.isBlank() -> {
                    SearchHistoryPanel(
                        history = history,
                        onClear = onClearHistory,
                        onQueryClick = onUseHistory,
                        modifier = contentModifier,
                    )
                }
                resultsEmpty && !requestLoading && !moreAvailable -> {
                    Column(
                        modifier = contentModifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = when {
                                selectedSource == MusicSource.LOCAL -> "本地音乐中没有找到相关歌曲"
                                !onlineEnabled -> "在线音源已关闭，请在设置中开启后再搜索"
                                currentSearchError != null -> currentSearchError
                                currentKind == SearchResultKind.ARTISTS -> "没有找到相关歌手，试试其他名字"
                                currentKind == SearchResultKind.ALBUMS -> "没有找到相关专辑，试试专辑或歌手名称"
                                selectedSource == MusicSource.QISHUI && currentKind == SearchResultKind.PLAYLISTS ->
                                    "汽水音乐中没有找到相关歌单，也可输入「歌单ID:编号」"
                                currentKind == SearchResultKind.PLAYLISTS -> "${selectedSource.displayName}中没有找到相关歌单"
                                else -> "${sourceScope.pluginName ?: selectedSource.displayName}中没有找到相关歌曲"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (currentSearchError != null && onlineEnabled) {
                            TextButton(onClick = onRetry, modifier = Modifier.padding(top = 8.dp)) { Text("重新搜索") }
                        }
                    }
                }
                else -> LazyColumn(contentModifier.then(arrival), state = listState, contentPadding = PaddingValues(top = 8.dp)) {
                    if (currentOnlineState && songCreditKey == currentKey) {
                        item(key = "qishui_recording_credits") {
                            Text("来自歌曲署名", modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (currentKind == SearchResultKind.SONGS && selectedSource == MusicSource.LOCAL && localResults.isNotEmpty()) {
                        itemsIndexed(localResults, key = { _, song -> song.stableKey }, contentType = { _, _ -> "search_local_song" }) { index, song ->
                            SearchSongRow(
                                song = song,
                                isFavorite = song.id in localFavoriteIds,
                                busy = playingOnlineId == song.platformRowKey(),
                                showDivider = index < localResults.lastIndex,
                                canStartPlayback = inputAllowed,
                                inputAllowed = inputAllowed,
                                onPlay = { if (inputAllowed()) onPlayLocal(index) },
                                onToggleFavorite = { onToggleFavorite(song, null, null) },
                                onPlayNext = { if (inputAllowed()) onPlayNext(song) },
                            )
                        }
                    }
                    if (selectedSource != MusicSource.LOCAL && onlineEnabled) {
                        if (requestLoading && resultsEmpty) {
                            item {
                                Row(
                                    Modifier.fillMaxWidth().padding(24.dp),
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    androidx.compose.animation.AnimatedVisibility(showLoading,
                                        enter = androidx.compose.animation.fadeIn(com.songguomusic.app.ui.motion.LocalSongMotion.current.fade()),
                                        exit = androidx.compose.animation.fadeOut(com.songguomusic.app.ui.motion.LocalSongMotion.current.fade())) {
                                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                    }
                                }
                            }
                        }
                        if (currentKind == SearchResultKind.ARTISTS) {
                            itemsIndexed(artists, key = { _, artist -> artist.stableKey }, contentType = { _, _ -> "search_artist" }) { index, artist ->
                                SearchArtistRow(
                                    artist = artist,
                                    showDivider = index < artists.lastIndex,
                                    onClick = { if (inputAllowed()) onOpenArtist(artist, position()) },
                                )
                            }
                        } else if (currentKind == SearchResultKind.ALBUMS) {
                            itemsIndexed(albums, key = { _, album -> album.stableKey }, contentType = { _, _ -> "search_album" }) { index, album ->
                                SearchAlbumRow(album, showDivider = index < albums.lastIndex,
                                    onClick = { if (inputAllowed()) onOpenAlbum(album, position()) })
                            }
                        } else if (currentKind == SearchResultKind.PLAYLISTS) {
                            itemsIndexed(playlists, key = { _, playlist -> playlist.searchResultKey }, contentType = { _, _ -> "search_playlist" }) { index, playlist ->
                                SearchPlaylistRow(playlist, showDivider = index < playlists.lastIndex,
                                    onClick = { if (inputAllowed()) onOpenPlaylist(playlist, position(), currentKey) })
                            }
                        } else if (sourceResults.isNotEmpty()) {
                            itemsIndexed(sourceResults, key = { _, song -> song.platformRowKey() }, contentType = { _, _ -> "search_online_song" }) { index, song ->
                                val favorites = searchFavorites[song.sourceIdentity]
                                SearchSongRow(
                                    song = song,
                                    isFavorite = favorites?.known?.get(song.platformRowKey()),
                                    busy = playingOnlineId == song.platformRowKey(),
                                    canStartPlayback = { inputAllowed() && canStartOnlinePlayback() },
                                    grouped = sourceResults.size > 1,
                                    showDivider = index < sourceResults.lastIndex,
                                    onPlay = { onPlayOnline(sourceResults, index) },
                                    onToggleFavorite = { onToggleFavorite(song, favorites?.account, favorites?.known?.get(song.platformRowKey())) },
                                    inputAllowed = inputAllowed,
                                    preparePageReturn = songReturnOwner?.let { owner ->
                                        {
                                            if (inputAllowed()) prepareSongPageReturn(song,
                                                SearchDetailReturn(owner, currentKey, sourceScope.selectionKey, position()))
                                            else null
                                        }
                                    },
                                    onPlayNext = { if (inputAllowed()) onPlayNext(song) },
                                    onAddToPlaylist = if (song.source == MusicSource.PLUGIN || song.source == MusicSource.QQ || song.source == MusicSource.QISHUI || song.source == MusicSource.BODIAN) ({
                                        if (inputAllowed()) onAddToPlaylist(song, favorites?.account)
                                    }) else null,
                                )
                            }
                        }
                    }
                    if (currentSearchError != null) {
                        item(key = "search_refresh_error") {
                            Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(currentSearchError, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                                TextButton(onClick = onRetry) { Text("重新搜索") }
                            }
                        }
                    }
                    if (moreAvailable && !requestLoading) {
                        item(key = "load_more_${selectedSource.name}_${currentKind.name}_$resultCount") {
                            // Automatically fill a visible list once per displayed length. A fully filtered
                            // intermediate page still offers its next cursor without an unbounded fetch loop.
                            LaunchedEffect(currentKey, resultCount) {
                                if (resultCount > 0 && resultCount != autoLoadedCount && inputAllowed() &&
                                    currentLoadMoreError == null && currentSearchError == null) {
                                    autoLoadedCount = resultCount
                                    onLoadMore()
                                }
                            }
                            Column(
                                Modifier.fillMaxWidth().padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                when {
                                    currentOnlineState && loadingMore -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                                    currentLoadMoreError != null -> {
                                        Text(currentLoadMoreError, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                                        TextButton(onClick = onLoadMore) { Text("重试加载") }
                                    }
                                    else -> TextButton(onClick = onLoadMore) { Text("加载更多") }
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

@Composable
private fun SearchPlaylistPicker(viewModel: SearchViewModel, inputAllowed: () -> Boolean = { true }) {
    val target by viewModel.playlistTarget.collectAsStateWithLifecycle()
    val playlists by viewModel.writablePlaylists.collectAsStateWithLifecycle()
    val loading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    val adding by viewModel.playlistAdding.collectAsStateWithLifecycle()
    val allowed = inputAllowed()
    LaunchedEffect(allowed) {
        if (!allowed) viewModel.dismissPlaylistPicker()
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.dismissPlaylistPicker() }
    }
    target?.takeIf { allowed }?.let { action ->
        PlatformAddToPlaylistDialog(
            source = action.song.source,
            playlists = playlists,
            loading = loading || adding,
            song = action.song,
            expectedOwner = action.owner,
            allowCreate = action is PluginSearchAction,
            onAddTo = { viewModel.addSearchSongToPlaylist(it, action) },
            onRefresh = viewModel::refreshPlaylistPicker,
            onDismiss = viewModel::dismissPlaylistPicker,
        )
    }
}

@Composable
private fun SearchArtistRow(artist: CatalogArtist, showDivider: Boolean, onClick: () -> Unit) {
    val artworkUri = remember(artist.artworkUrl) { artist.artworkUrl?.let(Uri::parse) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().catalogEntrySource(artist.stableKey).clickable(onClick = onClick)
                .padding(horizontal = SearchResultRowMetrics.ContentStart, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkImage(
                uri = artworkUri,
                modifier = Modifier.size(SearchResultRowMetrics.ArtworkSize),
                cornerRadius = SearchResultRowMetrics.ArtworkSize / 2,
                fallbackSeed = artist.stableKey,
            )
            Column(Modifier.weight(1f).padding(start = SearchResultRowMetrics.ArtworkGap, end = 8.dp)) {
                Text(
                    artist.name,
                    modifier = Modifier.fillMaxWidth().songMetadataMarquee(iterations = Int.MAX_VALUE),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildList {
                        artist.songCount?.let { add("${it} 首歌曲") }
                        artist.albumCount?.let { add("${it} 张专辑") }
                    }.joinToString(" · ").ifBlank { "歌手" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            CatalogCollectionSourceMark(artist.source, Modifier.testTag("search_artist_source_mark"))
        }
        if (showDivider) SearchResultDivider()
    }
}

@Composable
private fun SearchAlbumRow(album: CatalogAlbum, showDivider: Boolean, onClick: () -> Unit) {
    val subtitle = buildList {
        album.artistName.takeIf(String::isNotBlank)?.let(::add)
        album.releaseDate?.takeIf(String::isNotBlank)?.let(::add)
        album.songCount?.takeIf { it > 0 }?.let { add("${it} 首") }
    }.joinToString(" · ").ifBlank { "专辑" }
    SearchCollectionRow(album.stableKey, album.artworkUrl, album.name, subtitle, album.source,
        sourceTag = "search_album_source_mark", showDivider = showDivider, onClick = onClick)
}

@Composable
private fun SearchPlaylistRow(playlist: PlatformPlaylist, showDivider: Boolean, onClick: () -> Unit) {
    val subtitle = buildList {
        playlist.creatorName.takeIf(String::isNotBlank)?.let(::add)
        if (playlist.trackCount > 0) add("${playlist.trackCount} 首")
    }.joinToString(" · ").ifBlank { "歌单" }
    SearchCollectionRow(playlist.searchResultKey, playlist.artworkUrl, playlist.name, subtitle, playlist.source,
        sourceTag = "search_playlist_source_mark", showDivider = showDivider, onClick = onClick)
}

@Composable
private fun SearchCollectionRow(
    itemKey: String, artworkUrl: String?, title: String, subtitle: String, source: MusicSource,
    sourceTag: String, showDivider: Boolean, onClick: () -> Unit,
) {
    val artworkUri = remember(artworkUrl) { artworkUrl?.takeIf(String::isNotBlank)?.let(Uri::parse) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().catalogEntrySource(itemKey).clickable(onClick = onClick)
            .padding(horizontal = SearchResultRowMetrics.ContentStart, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            ArtworkImage(uri = artworkUri, modifier = Modifier.size(SearchResultRowMetrics.ArtworkSize), cornerRadius = 10.dp,
                fallbackSeed = itemKey)
            Column(Modifier.weight(1f).padding(start = SearchResultRowMetrics.ArtworkGap, end = 8.dp)) {
                Text(
                    title,
                    modifier = Modifier.fillMaxWidth().songMetadataMarquee(iterations = Int.MAX_VALUE),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
            }
            CatalogCollectionSourceMark(source, Modifier.testTag(sourceTag))
        }
        if (showDivider) SearchResultDivider()
    }
}

@Composable
private fun SearchResultDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = SearchResultRowMetrics.TextStart, end = SearchResultRowMetrics.ContentStart),
        color = MaterialTheme.colorScheme.outline.copy(alpha = .16f),
        thickness = com.songguomusic.app.ui.components.MusicListRowMetrics.DividerThickness,
    )
}

internal val searchSourceOptions = listOf(
    MusicSource.NETEASE,
    MusicSource.KUGOU,
    MusicSource.QQ,
    MusicSource.QISHUI,
    MusicSource.BODIAN,
    MusicSource.PLUGIN,
    MusicSource.LOCAL,
)

internal fun searchPlaceholder(scope: SearchSourceScope): String =
    if (scope.browsingSelection == null && scope.unavailableMessage != null) {
        "请先登录搜索源..."
    } else {
        searchPlaceholder(scope.source, scope.pluginName)
    }

fun searchPlaceholder(source: MusicSource, pluginSourceName: String? = null): String = when (source) {
    MusicSource.NETEASE -> "搜索网易云音乐..."
    MusicSource.KUGOU -> "搜索酷狗音乐..."
    MusicSource.QQ -> "搜索 QQ 音乐..."
    MusicSource.QISHUI -> "搜索汽水音乐..."
    MusicSource.BODIAN -> "搜索波点音乐..."
    MusicSource.LOCAL -> "搜索本地歌曲 / 歌手 / 专辑..."
    MusicSource.SPOTIFY -> "搜索 Spotify..."
    MusicSource.PLUGIN -> pluginSourceName?.let { "搜索${it}..." } ?: "搜索已启用的插件音源..."
}

private fun searchSourceTrayAnimationSpec(
    expanding: Boolean,
    spatialMotion: Boolean,
): androidx.compose.animation.core.AnimationSpec<Float> = when {
    !spatialMotion -> tween(durationMillis = 160)
    expanding -> spring(dampingRatio = 0.56f, stiffness = 340f, visibilityThreshold = 0.001f)
    else -> spring(dampingRatio = 0.76f, stiffness = 460f, visibilityThreshold = 0.001f)
}

@Composable
internal fun InlineSearchSourceSwitcher(
    selectedOption: SearchSourceOption,
    availableOptions: List<SearchSourceOption>,
    expanded: Boolean,
    expandProgress: Float,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (SearchSourceOption) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconSize: Dp = PageHeaderMetrics.IconSize,
    slotHeight: Dp = PageHeaderMetrics.TouchSize,
    anchorIconModifier: Modifier = Modifier,
    anchorContainerModifier: Modifier = Modifier,
) {
    val canExpand = availableOptions.size > 1
    var frozenOptions by remember { mutableStateOf<List<SearchSourceOption>>(emptyList()) }
    val orderedFromLive = remember(availableOptions, selectedOption.selectionKey) {
        val active = availableOptions.firstOrNull { it.selectionKey == selectedOption.selectionKey }
            ?: selectedOption
        availableOptions.filterNot { it.selectionKey == active.selectionKey } + active
    }
    LaunchedEffect(expanded, availableOptions) {
        if (expanded) frozenOptions = orderedFromLive
    }
    LaunchedEffect(expanded, expandProgress <= 0.002f) {
        if (!expanded && expandProgress <= 0.002f) frozenOptions = emptyList()
    }
    val trayVisible = expanded || expandProgress > 0.002f
    val displayedOptions = if (trayVisible) frozenOptions.ifEmpty { orderedFromLive } else listOf(selectedOption)
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth().height(slotHeight),
        contentAlignment = Alignment.CenterEnd,
    ) {
        if (availableOptions.isEmpty()) {
            Spacer(Modifier.align(Alignment.CenterEnd).size(slotHeight))
            return@BoxWithConstraints
        }
        if (!trayVisible) {
            if (!canExpand) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(slotHeight)
                        .then(anchorContainerModifier)
                        .testTag("topbar_search_source"),
                    contentAlignment = Alignment.Center,
                ) {
                    SearchSourceIcon(
                        source = selectedOption.source,
                        modifier = Modifier.size(iconSize).then(anchorIconModifier),
                        animateChanges = true,
                        pluginSourceName = selectedOption.pluginName,
                        pluginSourceId = selectedOption.pluginId,
                    )
                }
            } else {
                IconButton(
                    onClick = { if (enabled) onExpandedChange(true) },
                    enabled = enabled,
                    elasticTap = true,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(slotHeight)
                        .then(anchorContainerModifier)
                        .testTag("topbar_search_source"),
                ) {
                    SearchSourceIcon(
                        source = selectedOption.source,
                        modifier = Modifier.size(iconSize).then(anchorIconModifier),
                        animateChanges = true,
                        pluginSourceName = selectedOption.pluginName,
                        pluginSourceId = selectedOption.pluginId,
                    )
                }
            }
            return@BoxWithConstraints
        }

        val count = displayedOptions.size.coerceAtLeast(1)
        val horizontalReserve = 8.dp
        val naturalSlot = slotHeight
        val fittedSlot = if (naturalSlot * count <= maxWidth - horizontalReserve) {
            naturalSlot
        } else {
            ((maxWidth - horizontalReserve) / count).coerceAtLeast(42.dp)
        }
        val needsScroll = fittedSlot * count > maxWidth - horizontalReserve
        val slotStepPx = with(density) { fittedSlot.toPx() }

        if (expanded) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onExpandedChange(false) },
            )
        }

        val rowModifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxWidth()
            .height(slotHeight)

        Box(modifier = rowModifier, contentAlignment = Alignment.CenterEnd) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    modifier = if (needsScroll) {
                        Modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true)
                    } else {
                        Modifier
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    displayedOptions.forEachIndexed { index, option ->
                        key(option.selectionKey) {
                            val distFromRight = displayedOptions.lastIndex - index
                            val isAnchor = distFromRight == 0
                            val shownOption = if (isAnchor && !expanded) selectedOption else option
                            val isSelected = if (expanded) {
                                option.selectionKey == selectedOption.selectionKey
                            } else {
                                isAnchor
                            }
                            val pose = searchSourceTrayItemPose(expandProgress, distFromRight, slotStepPx)
                            val optionTag = if (option.source == MusicSource.PLUGIN && !option.pluginId.isNullOrBlank()) {
                                "topbar_search_source_option_PLUGIN_${option.pluginId}"
                            } else {
                                "topbar_search_source_option_${option.source.name}"
                            }
                            Box(
                                modifier = Modifier
                                    .width(fittedSlot)
                                    .height(slotHeight)
                                    .zIndex(if (isAnchor) 2f else 1f - distFromRight * 0.05f)
                                    .graphicsLayer {
                                        translationX = pose.translationXPx
                                        scaleX = pose.scaleX
                                        scaleY = pose.scaleY
                                        alpha = pose.alpha
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                IconButton(
                                    enabled = enabled && (expanded || isAnchor),
                                    elasticTap = true,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .then(if (isAnchor) anchorContainerModifier else Modifier)
                                        .testTag(if (expanded) optionTag else "topbar_search_source")
                                        .semantics { selected = isSelected },
                                    onClick = {
                                        if (expanded) {
                                            if (option.selectionKey != selectedOption.selectionKey) {
                                                onSelect(option)
                                            }
                                            onExpandedChange(false)
                                        } else if (canExpand && enabled) {
                                            onExpandedChange(true)
                                        }
                                    },
                                ) {
                                    SearchSourceIcon(
                                        source = shownOption.source,
                                        modifier = Modifier.size(iconSize).then(if (isAnchor) anchorIconModifier else Modifier),
                                        animateChanges = isAnchor,
                                        pluginSourceName = shownOption.pluginName,
                                        pluginSourceId = shownOption.pluginId,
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

@Composable
fun SearchSourceIcon(
    source: MusicSource,
    modifier: Modifier = Modifier,
    animateChanges: Boolean = false,
    pluginSourceName: String? = null,
    pluginSourceId: String? = null,
) {
    val sourceName = if (source == MusicSource.PLUGIN) pluginSourceName ?: source.displayName else source.displayName
    val selection = musicSourceMarkSelection(source, pluginSourceId)
    val markModifier = modifier.testTag("search_source_mark")
    val fallbackTint = MaterialTheme.colorScheme.onSurfaceVariant
    if (!animateChanges) {
        MusicSourceMark(selection, markModifier, contentDescription = sourceName,
            tint = fallbackTint, transparentBackground = true)
        return
    }
    val motion = LocalSongMotion.current
    Crossfade(targetState = selection, animationSpec = motion.fade(), label = "searchSourceLogo",
        modifier = markModifier.clearAndSetSemantics {
            contentDescription = sourceName
            role = Role.Image
        }) { displayedSelection ->
        MusicSourceMark(displayedSelection, Modifier.fillMaxSize(),
            tint = fallbackTint, transparentBackground = true)
    }
}

@Composable
private fun SearchSongRow(
    song: Song,
    isFavorite: Boolean?,
    busy: Boolean,
    showDivider: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onPlayNext: () -> Unit,
    grouped: Boolean = false,
    canStartPlayback: () -> Boolean = { true },
    inputAllowed: () -> Boolean = { true },
    preparePageReturn: (() -> (() -> Unit)?)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
) {
    val favoriteFeedback = rememberFavoriteCelebration(song.platformRowKey(), isFavorite)
    val canAddToPlaylist = onAddToPlaylist != null
    val hasMenu = remember(song, canAddToPlaylist) { song.hasSearchRowMenu(canAddToPlaylist) }
    var menuExpanded by remember(song.platformRowKey(), hasMenu) { mutableStateOf(false) }
    val canOpenMenu = if (song.source == MusicSource.QISHUI || song.source == MusicSource.QQ || song.source == MusicSource.BODIAN) inputAllowed else canStartPlayback
    if (!canOpenMenu() && menuExpanded) SideEffect { menuExpanded = false }
    val canPlayHere = song.canPlayFromSearch()
    val playerOriginToken = remember(song.stableKey, song.albumArtUri) { Any() }
    val launchPlayer = com.songguomusic.app.ui.motion.rememberSongPlayerLaunch(song, onPlay, playerOriginToken)
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (song.canPlayFromSearch(grouped)) Modifier.clickable(enabled = !busy && canStartPlayback()) {
                    if (canStartPlayback()) launchPlayer()
                } else Modifier)
                .padding(start = SearchResultRowMetrics.ContentStart, end = SearchResultRowMetrics.ContentEnd,
                    top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkImage(
                uri = song.albumArtUri,
                modifier = Modifier.size(SearchResultRowMetrics.ArtworkSize),
                cornerRadius = 10.dp,
                fallbackSeed = song.stableKey,
                originSong = song,
                originInstance = playerOriginToken,
            )
            Spacer(Modifier.width(SearchResultRowMetrics.ArtworkGap))
            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                Text(
                    song.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth().songMetadataMarquee(iterations = Int.MAX_VALUE),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (song.source == MusicSource.PLUGIN)
                            "${song.displayArtist} · ${song.sourceDisplayName}" else song.displayArtist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false).songMetadataMarquee(iterations = Int.MAX_VALUE),
                    )
                    if (song.requiresVipBadge()) {
                        Spacer(Modifier.width(5.dp))
                        SongVipBadge(song)
                    }
                }
            }
            IconButton(onClick = { if (inputAllowed()) favoriteFeedback.toggle(isFavorite, onToggleFavorite) },
                enabled = !busy, modifier = Modifier.size(36.dp)) {
                val idleTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .78f)
                SoftLiquidIcon(
                    glyph = if (isFavorite == true) SoftLiquidGlyph.FAVORITE_FILLED else SoftLiquidGlyph.FAVORITE_OUTLINE,
                    contentDescription = when (isFavorite) {
                        true -> "取消红心"
                        false -> "添加红心"
                        null -> "红心状态待确认，点击查询并切换"
                    },
                    modifier = Modifier.size(21.dp).favoriteCelebration(favoriteFeedback).drawWithContent {
                        drawContent()
                        if (isFavorite == null) for (dot in -1..1) drawCircle(idleTint,
                            radius = size.minDimension * .038f,
                            center = Offset(size.width * (.5f + dot * .12f), size.height * .48f))
                    },
                    tint = if (isFavorite == true) SoftLiquidActiveTint else idleTint,
                )
            }
            if (canPlayHere) IconButton(onClick = onPlayNext, enabled = !busy && canStartPlayback(),
                modifier = Modifier.size(SearchResultRowMetrics.NextActionSize)) {
                Icon(
                    painter = painterResource(R.drawable.ic_play_next_add),
                    contentDescription = "下一首播放",
                    modifier = Modifier.size(SearchResultRowMetrics.NextIconSize),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (hasMenu) {
                Box {
                    val menuKey = "search-song-actions:${LocalSurfaceOwner.current}:${song.platformRowKey()}"
                    val source = rememberSurfaceVisual(recordOnDemand = true)
                    val glyph = rememberSurfaceVisual(recordOnDemand = true)
                    SideEffect {
                        source.foreground = glyph
                        glyph.recordingOwner = source
                        if (menuExpanded) source.captureArmed = true
                    }
                    IconButton(onClick = { if (canOpenMenu()) menuExpanded = true }, enabled = !busy && canOpenMenu(),
                        trackSource = false, modifier = Modifier.size(36.dp)
                            .armSurfaceVisualOnTouch(source)
                            .surfaceControlSource(source, listOf(menuKey), cornerRadius = 18.dp, embeddedIcon = true)) {
                        Box(Modifier.fillMaxSize().recordSurfaceVisual(glyph), contentAlignment = Alignment.Center) {
                            SongRowMoreGlyph(source, contentDescription = "${song.title}更多操作")
                        }
                    }
                    LiquidGlassDropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false },
                        ownerInline = true, returnTargetKey = menuKey, anchorOpensDown = true,
                        sourceShadowElevationDp = 0f, songRowFluidMorph = true, referenceChildCards = true) {
                        if (song.source == MusicSource.QQ || song.source == MusicSource.QISHUI || song.source == MusicSource.BODIAN) {
                            CatalogSongMenuItems(song, onDismiss = { menuExpanded = false }, preparePageReturn = preparePageReturn)
                        } else if (song.source == MusicSource.KUGOU) {
                            CatalogSongCommentsMenuItem(song, onDismiss = { menuExpanded = false })
                        }
                        if (onAddToPlaylist != null) {
                            DropdownMenuItem(
                                text = { Text("收藏到歌单") },
                                leadingIcon = { Icon(Icons.Filled.PlaylistAdd, null) },
                                opensChildSurface = true,
                                onClick = { menuExpanded = false; onAddToPlaylist() },
                            )
                        }
                        com.songguomusic.app.ui.components.SaveSongCoverMenuItem(
                            song = song,
                            onDismiss = { menuExpanded = false },
                        )
                        if (song.source != MusicSource.QISHUI && song.source != MusicSource.BODIAN) {
                            OfficialTrackMenuItems(song = song, onDismiss = { menuExpanded = false })
                        }
                    }
                }
            }
        }
        if (showDivider) SearchResultDivider()
    }
}

