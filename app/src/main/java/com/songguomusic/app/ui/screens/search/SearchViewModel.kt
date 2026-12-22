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

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val playlistRepository: PlaylistRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val accountRepository: NeteaseAccountRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val catalogRepository: MusicCatalogRepository,
    private val publicPlaylistCatalog: PublicPlaylistCatalog,
    private val qishuiCatalogSearch: QishuiCatalogSearch,
    settingsRepository: SettingsRepository,
    mineLayoutRepository: MineLayoutRepository,
    private val searchHistoryRepository: SearchHistoryRepository,
    private val playerController: PlayerController,
    private val pluginStore: MusicPluginStore,
    private val musicPlugins: MusicPluginRepository,
    private val pluginAppRepository: PluginAppRepository,
) : ViewModel() {

    private val allSongs = MutableStateFlow<List<Song>>(emptyList())
    private val query = MutableStateFlow("")
    internal val queryText: StateFlow<String> = query
    private var pendingCatalogReturn: SearchDetailReturn? = null
    private val mutableOnlineResults = MutableStateFlow<List<Song>>(emptyList())
    private val mutableArtistResults = MutableStateFlow<List<CatalogArtist>>(emptyList())
    private val mutableAlbumResults = MutableStateFlow<List<CatalogAlbum>>(emptyList())
    private val mutablePlaylistResults = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    private val mutableResultKind = MutableStateFlow(SearchResultKind.SONGS)
    private val retryGeneration = MutableStateFlow(0L)
    private val searchDelay = SearchRequestDebouncer<CatalogSearchKey>()
    private val mutableSearchError = MutableStateFlow<String?>(null)
    private val mutableSongCreditKey = MutableStateFlow<CatalogSearchKey?>(null)
    internal val songCreditKey: StateFlow<CatalogSearchKey?> = mutableSongCreditKey
    private val mutableLoadMoreError = MutableStateFlow<String?>(null)
    private val mutableOnlineLoading = MutableStateFlow(false)
    private val mutableOnlineLoadingMore = MutableStateFlow(false)
    private val nextOnlineOffset = MutableStateFlow<Int?>(null)
    private val localVisibleLimit = MutableStateFlow(SEARCH_PAGE_SIZE)
    private var searchGeneration = 0L
    private var loadMoreJob: Job? = null
    private val mutablePlayingOnlineId = MutableStateFlow<String?>(null)
    private val browsingSelection = mineLayoutRepository.sourceSwitcherSelection
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val localSelectedSourceSelection = MutableStateFlow<String?>(null)
    private val rememberedSourceSelection: StateFlow<String?> = combine(
        localSelectedSourceSelection,
        searchHistoryRepository.selectedSourceSelection,
    ) { local, persisted -> local ?: persisted }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val mutableOnlineResultKey = MutableStateFlow<CatalogSearchKey?>(null)
    internal val onlineResultKey: StateFlow<CatalogSearchKey?> = mutableOnlineResultKey
    private val pluginResultScopes = mutableMapOf<String, String>()
    private var pluginResultsSelection: String? = null
    private var playlistLoadJob: Job? = null
    private var playlistLoadRevision = 0L
    internal val playlistTarget = MutableStateFlow<SearchPlaylistAction?>(null)
    internal val writablePlaylists = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    internal val playlistsLoading = MutableStateFlow(false)
    internal val playlistAdding = MutableStateFlow(false)

    val onlineResults = remoteMusicRepository.withQqPlaybackBadges(mutableOnlineResults)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), emptyList())
    val artistResults: StateFlow<List<CatalogArtist>> = mutableArtistResults
    val albumResults: StateFlow<List<CatalogAlbum>> = mutableAlbumResults
    val playlistResults: StateFlow<List<PlatformPlaylist>> = mutablePlaylistResults
    val searchError: StateFlow<String?> = mutableSearchError
    val loadMoreError: StateFlow<String?> = mutableLoadMoreError
    val onlineLoading: StateFlow<Boolean> = mutableOnlineLoading
    val loadingMore: StateFlow<Boolean> = mutableOnlineLoadingMore
    val playingOnlineId: StateFlow<String?> = mutablePlayingOnlineId
    val history: StateFlow<List<String>> = searchHistoryRepository.history
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    private val neteaseUserId = accountRepository.session.map { it?.profile?.userId }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val qqSession = platformAccountRepository.session(MusicSource.QQ)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val kugouSession = platformAccountRepository.session(MusicSource.KUGOU)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val qishuiSession = platformAccountRepository.session(MusicSource.QISHUI)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val bodianSession = platformAccountRepository.session(MusicSource.BODIAN)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val pluginsForSearch = combine(
        pluginStore.plugins,
        musicPlugins.accountChanges.onStart { emit("") },
    ) { installed, _ ->
        val searchableList = installed.filter { plugin ->
            plugin.enabled && "search" in plugin.capabilities
        }
        val searchableIds = searchableList.mapTo(mutableSetOf()) { it.manifest.id }
        val snapshots = buildMap {
            for (plugin in searchableList) {
                pluginAppRepository.snapshotForPlugin(plugin.manifest.id)?.let { put(plugin.manifest.id, it) }
            }
        }
        SearchPluginOptions(installed, searchableList, searchableIds, snapshots)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SearchPluginOptions())
    private val searchAvailability = combine(
        settingsRepository.onlyLoggedInSearchSources,
        browsingSelection,
        rememberedSourceSelection,
        pluginsForSearch,
    ) { onlyCurrentSource, browsing, remembered, plugins ->
        val options = buildSearchSourceOptions(
            onlyCurrentSource = onlyCurrentSource,
            browsingSelection = browsing,
            installedPlugins = plugins.installed,
            searchablePlugins = plugins.searchableList,
            fallbackSelection = remembered,
        )
        SearchAvailability(options, plugins)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SearchAvailability())
    internal val sourceScope = combine(
        rememberedSourceSelection,
        browsingSelection,
        searchAvailability,
    ) { selected, browsing, availability ->
        resolveSearchSourceScope(
            selectedSearchSelection = selected,
            browsingSelection = browsing,
            availableOptions = availability.options,
            installedPlugins = availability.plugins.installed,
            searchablePlugins = availability.plugins.searchable,
            pluginSnapshots = availability.plugins.snapshots,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SearchSourceScope(MusicSource.NETEASE, "builtin:NETEASE"))
    internal val availableSourceOptions: StateFlow<List<SearchSourceOption>> = searchAvailability
        .map { it.options }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SearchAvailability().options)
    val availableSources: StateFlow<List<MusicSource>> = availableSourceOptions
        .map { options -> options.map(SearchSourceOption::source).distinct() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SearchAvailability().options.map(SearchSourceOption::source))
    private val selectedSource = sourceScope.map { it.source }.distinctUntilChanged()
    val onlineEnabled: StateFlow<Boolean> = settingsRepository.onlineSourceEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)
    val resultKind: StateFlow<SearchResultKind> = combine(selectedSource, mutableResultKind) { source, kind ->
        resolveSearchResultKind(source, kind)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), SearchResultKind.SONGS)
    private val allLocalResults: StateFlow<List<Song>> = combine(allSongs, query, selectedSource) { all, text, source ->
        if (source != MusicSource.LOCAL || text.isBlank()) emptyList() else {
            val keyword = text.trim()
            all.filter {
                it.title.contains(keyword, ignoreCase = true) ||
                    it.artist.contains(keyword, ignoreCase = true) ||
                    it.album.contains(keyword, ignoreCase = true)
            }
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    val localResults: StateFlow<List<Song>> = combine(allLocalResults, localVisibleLimit) { all, limit ->
        all.take(limit)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    private val localHasMore = combine(allLocalResults, localVisibleLimit) { all, limit -> all.size > limit }
    val hasMoreResults: StateFlow<Boolean> = combine(selectedSource, localHasMore, nextOnlineOffset) { source, local, offset ->
        if (source == MusicSource.LOCAL) local else offset != null
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)
    val localFavoriteIds = playlistRepository.favoriteIdsForUi
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptySet())
    internal val searchFavorites = combine(
        onlineResultKey,
        neteaseUserId,
        combine(qqSession, kugouSession, qishuiSession, bodianSession) { _, _, _, _ -> Unit },
    ) { key, _, _ ->
        key?.takeIf { it.kind == SearchResultKind.SONGS }?.let { currentFavoriteAccount(it.source) }
    }.distinctUntilChanged().flatMapLatest { account ->
        flow {
            if (account != null) {
                if (account.source == MusicSource.QISHUI) emit(emptyMap())
                else emit(mapOf(account.source.name to SearchFavoriteRows(account)))
                try {
                    if (account.source == MusicSource.NETEASE) accountRepository.restoreLikedSongs()
                    else platformAccountRepository.restoreLiked(account.source)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
            }
            emitAll(combine(onlineResults, platformAccountRepository.favoriteSnapshots, accountRepository.favoriteRevision,
                platformAccountRepository.pluginFavoriteRevision) { songs, _, _, _ ->
                val bound = account?.takeIf { it.stillMatches(currentFavoriteAccount(it.source)) }
                searchSongFavoriteRows(songs, accountFor = { song ->
                    if (song.source == MusicSource.PLUGIN) currentPluginFavoriteAccount(song) else bound
                }, lookup = ::confirmedSearchFavorite)
            })
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), emptyMap())

    private fun currentFavoriteAccount(source: MusicSource): SearchFavoriteAccount? = when (source) {
        MusicSource.NETEASE -> neteaseUserId.value?.takeIf { it > 0 }?.let { SearchFavoriteAccount(source, it.toString(), null) }
        MusicSource.QQ -> qqSession.value.searchFavoriteAccount()
        MusicSource.KUGOU -> kugouSession.value?.takeIf { it.loggedIn }?.userId?.takeIf(String::isNotBlank)
            ?.let { SearchFavoriteAccount(source, it, null) }
        MusicSource.QISHUI -> qishuiSession.value.searchFavoriteAccount()
        MusicSource.BODIAN -> bodianSession.value?.takeIf { it.loggedIn }?.userId?.takeIf(String::isNotBlank)
            ?.let { SearchFavoriteAccount(source, it, null) }
        else -> null
    }

    private fun currentPluginFavoriteAccount(song: Song): SearchFavoriteAccount? {
        val pluginId = song.pluginId ?: return null
        if (pluginResultScopes[pluginId] != musicPlugins.accountScope(pluginId)) return null
        return platformAccountRepository.pluginSongAccountOwner(song)?.let { SearchFavoriteAccount(MusicSource.PLUGIN, it, null) }
    }

    private fun confirmedSearchFavorite(song: Song, account: SearchFavoriteAccount): Boolean? = when (song.source) {
        MusicSource.NETEASE -> account.owner?.let { owner -> song.neteaseServiceId()?.let { accountRepository.cachedLiked(it, owner) } }
        MusicSource.PLUGIN -> platformAccountRepository.cachedLiked(song).takeIf { account.owner == platformAccountRepository.pluginSongAccountOwner(song) }
        else -> platformAccountRepository.favoriteSnapshots.value[song.source]?.lookup(song, account.owner)
    }

    private fun currentFavoriteAccount(song: Song): SearchFavoriteAccount? =
        if (song.source == MusicSource.PLUGIN) currentPluginFavoriteAccount(song) else currentFavoriteAccount(song.source)

    private fun cachedSearchFavorite(song: Song, account: SearchFavoriteAccount): Boolean? {
        val current = currentFavoriteAccount(song)?.takeIf(account::stillMatches) ?: return null
        return confirmedSearchFavorite(song, current)
    }

    internal suspend fun prepareQishuiSearchFavorites(song: Song, account: SearchFavoriteAccount) {
        if (song.source != MusicSource.QISHUI || account.source != song.source ||
            !account.stillMatches(currentFavoriteAccount(song.source)) || !isCurrentResult(song) ||
            cachedSearchFavorite(song, account) != null) return
        try {
            platformAccountRepository.refreshLiked(song)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Unknown is actionable: the user's tap can retry the read and report its outcome.
        }
    }

    init {
        viewModelScope.launch {
            musicPlugins.accountChanges.collectLatest { id ->
                if (id in pluginResultScopes || (playlistTarget.value as? PluginSearchAction)?.pluginId == id) {
                    mutableOnlineResults.value = emptyList()
                    dismissPlaylistPicker()
                    retryGeneration.value++
                }
            }
        }
        viewModelScope.launch {
            playlistTarget.map { it as? QqSearchPlaylistAction }.distinctUntilChanged().collectLatest { action ->
                if (action == null) return@collectLatest
                qqSession.collect { session ->
                    if (!action.account.stillMatches(session.searchFavoriteAccount())) dismissPlaylistPicker()
                }
            }
        }
        viewModelScope.launch {
            playlistTarget.map { it as? QishuiSearchPlaylistAction }.distinctUntilChanged().collectLatest { action ->
                if (action == null) return@collectLatest
                qishuiSession.collect { session ->
                    if (!action.account.stillMatches(session.searchFavoriteAccount())) dismissPlaylistPicker()
                }
            }
        }
        viewModelScope.launch {
            // Home precomposes search; opening the app is not a request to scan MediaStore.
            combine(query, selectedSource) { text, source -> source == MusicSource.LOCAL && text.isNotBlank() }
                .distinctUntilChanged().collectLatest { needsLocalSongs ->
                    if (needsLocalSongs) {
                        musicRepository.observeSongs().collect { result ->
                            allSongs.value = result.getOrDefault(emptyList())
                            if (result.isFailure) {
                                AppNoticeCenter.post("本地音乐加载失败，请检查读取权限后重试", failure = true)
                            }
                        }
                    } else allSongs.value = emptyList()
                }
        }
        viewModelScope.launch {
            mineLayoutRepository.sourceSwitcherSelection.drop(1).collectLatest { selection ->
                if (selection != null && availableSourceOptions.value.any { it.selectionKey == selection }) {
                    localSelectedSourceSelection.value = selection
                    searchHistoryRepository.setSelectedSourceSelection(selection)
                }
            }
        }
        viewModelScope.launch {
            var lastRequestedSelection: String? = null
            combine(query, onlineEnabled, sourceScope, mutableResultKind, retryGeneration) { text, enabled, scope, kind, retry ->
                CatalogSearchRequest(scope.key(text, kind), enabled, scope, retry)
            }.distinctUntilChanged().collectLatest { request ->
                val (requestedKey, enabled, scope) = request
                val (text, source, kind) = requestedKey
                if (!enabled || scope.unavailableMessage != null || pendingCatalogReturn?.let {
                        it.key != requestedKey || it.browsingSelection != scope.selectionKey
                    } == true) pendingCatalogReturn = null
                // Cancel obsolete requests immediately, not after the next debounce window.
                searchGeneration++
                dismissPlaylistPicker()
                loadMoreJob?.cancel()
                loadMoreJob = null
                localVisibleLimit.value = SEARCH_PAGE_SIZE
                mutableOnlineLoadingMore.value = false
                mutableSearchError.value = null
                mutableLoadMoreError.value = null
                val retain = scope.unavailableMessage == null && retainSearchContent(mutableOnlineResultKey.value, requestedKey, enabled)
                if (!retain) {
                    nextOnlineOffset.value = null
                    clearOnlineResults()
                }
                if (!enabled || text.isBlank() || source == MusicSource.LOCAL || scope.unavailableMessage != null) {
                    mutableOnlineResultKey.value = null
                    mutableOnlineLoading.value = false
                    return@collectLatest
                }
                mutableOnlineResultKey.value = requestedKey
                mutableOnlineLoading.value = true
                val generation = searchGeneration
                val selection = scope.selectionKey
                val selectionChanged = selection != lastRequestedSelection
                lastRequestedSelection = selection
                try {
                    // A source switch reuses the entered keyword immediately.
                    if (!selectionChanged) searchDelay.await(requestedKey)
                    if (!isCurrentSearch(generation, requestedKey)) return@collectLatest
                    if (kind == SearchResultKind.ARTISTS && source.supportsArtistSearch) {
                        val page = catalogRepository.searchArtists(source, text, 0, SEARCH_PAGE_SIZE, qishuiCatalogSearch)
                        if (isCurrentSearch(generation, requestedKey)) {
                            mutableArtistResults.value = page.items.distinctBy(CatalogArtist::stableKey)
                            mutableSongCreditKey.value = null
                            nextOnlineOffset.value = page.nextOffset?.takeIf { it > 0 }
                        }
                    } else if (kind == SearchResultKind.ALBUMS) {
                        val page = catalogRepository.searchAlbums(source, text, 0, SEARCH_PAGE_SIZE, qishuiCatalogSearch)
                        if (isCurrentSearch(generation, requestedKey)) {
                            mutableAlbumResults.value = page.items.distinctBy(CatalogAlbum::stableKey)
                            mutableSongCreditKey.value = null
                            nextOnlineOffset.value = page.nextOffset?.takeIf { it > 0 }
                        }
                    } else if (kind == SearchResultKind.PLAYLISTS) {
                        loadPlaylistPage(requestedKey, generation, offset = 0)
                    } else {
                        val requestedScopes = capturePluginSearchScopes(source, scope.plugin)
                        val page = searchSongPage(text, 0, scope, requestedScopes)
                        if (isCurrentSearch(generation, requestedKey)) {
                            rememberPluginSearchScopes(page.items, requestedScopes, replace = true, selectionScope = scope.pluginScope)
                            val first = appendSongSearchPage(emptyList(), page, 0)
                            mutableOnlineResults.value = first.items
                            nextOnlineOffset.value = first.nextOffset
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (isCurrentSearch(generation, requestedKey)) {
                        if (!retain) clearOnlineResults()
                        showPreviouslyReadCredits(requestedKey, error)
                        mutableSearchError.value = (error as? CatalogLoadException)?.message
                            ?: "搜索暂时不可用，请检查网络后重试"
                    }
                } finally {
                    mutableOnlineLoading.finishSearchLoading(generation, searchGeneration)
                }
            }
        }
    }

    private fun showPreviouslyReadCredits(key: CatalogSearchKey, error: Exception) {
        if (key.source != MusicSource.QISHUI || (key.kind != SearchResultKind.ARTISTS && key.kind != SearchResultKind.ALBUMS)) return
        val previouslyCredited = mutableSongCreditKey.value == key
        if (error !is QishuiSearchResultsWithheld) {
            if (previouslyCredited) clearOnlineResults()
            return
        }
        if (!previouslyCredited && (mutableArtistResults.value.isNotEmpty() || mutableAlbumResults.value.isNotEmpty())) return
        val credits = catalogRepository.matchingQishuiSongCredits(key.query)
        val found = if (key.kind == SearchResultKind.ARTISTS) {
            mutableArtistResults.value = credits.artists
            credits.artists.isNotEmpty()
        } else {
            mutableAlbumResults.value = credits.albums
            credits.albums.isNotEmpty()
        }
        mutableSongCreditKey.value = key.takeIf { found }
        nextOnlineOffset.value = null
    }

    private fun clearOnlineResults() {
        mutableSongCreditKey.value = null
        mutableOnlineResults.value = emptyList()
        mutableArtistResults.value = emptyList()
        mutableAlbumResults.value = emptyList()
        mutablePlaylistResults.value = emptyList()
    }

    private suspend fun loadPlaylistPage(key: CatalogSearchKey, generation: Long, offset: Int) {
        val page = loadPlaylistSearchPage(key, mutablePlaylistResults.value, offset,
            isCurrent = { isCurrentSearch(generation, key) }, load = publicPlaylistCatalog::search) ?: return
        mutablePlaylistResults.value = page.items
        nextOnlineOffset.value = page.nextOffset
    }

    private fun isCurrentSearch(generation: Long, key: CatalogSearchKey): Boolean {
        val scope = sourceScope.value
        return generation == searchGeneration && onlineEnabled.value &&
            scope.unavailableMessage == null &&
            scope.key(query.value, mutableResultKind.value) == key
    }

    private fun currentSearchKey(): CatalogSearchKey = sourceScope.value.key(query.value, mutableResultKind.value)

    private fun isCurrentResult(song: Song): Boolean {
        val scope = sourceScope.value
        if (scope.unavailableMessage != null || !scope.includes(song)) return false
        return if (song.source == MusicSource.LOCAL) {
            localResults.value.any { it.stableKey == song.stableKey }
        } else onlineEnabled.value && mutableOnlineResultKey.value == currentSearchKey() &&
            mutableOnlineResults.value.any { it.platformRowKey() == song.platformRowKey() }
    }

    private fun capturePluginSearchScopes(source: MusicSource, selectedPlugin: PluginAppSource?): Map<String, String> =
        when {
            source != MusicSource.PLUGIN -> emptyMap()
            selectedPlugin != null -> mapOf(selectedPlugin.id to selectedPlugin.scope)
            else -> pluginStore.plugins.value.filter { it.enabled }.associate { plugin ->
                plugin.manifest.id to musicPlugins.accountScope(plugin.manifest.id)
            }
        }

    private fun retainCurrentPluginSearchSongs(songs: List<Song>, requestedScopes: Map<String, String>): List<Song> =
        songs.filter { song ->
            song.source != MusicSource.PLUGIN || song.pluginId?.let { id ->
                requestedScopes[id]?.let { scope -> musicPlugins.accountScope(id) == scope }
            } == true
        }

    private fun rememberPluginSearchScopes(songs: List<Song>, requestedScopes: Map<String, String>, replace: Boolean,
        selectionScope: String? = null) {
        if (replace) {
            pluginResultScopes.clear()
            pluginResultsSelection = selectionScope
        }
        songs.mapNotNull(Song::pluginId).distinct().forEach { pluginId ->
            requestedScopes[pluginId]?.let { pluginResultScopes[pluginId] = it }
        }
    }

    private fun capturePluginSearchAction(song: Song): PluginSearchAction? {
        val pluginId = song.pluginId ?: return null
        val scope = pluginResultScopes[pluginId]
        val owner = platformAccountRepository.pluginSongAccountOwner(song)
        val action = if (scope != null && owner != null) PluginSearchAction(song, pluginId, scope, owner, searchGeneration) else null
        if (action == null || !pluginSearchActionCurrent(action)) {
            AppNoticeCenter.post("音源或账号已变化，请重新搜索后操作", failure = true)
            return null
        }
        return action
    }

    private fun pluginSearchActionCurrent(action: PluginSearchAction): Boolean {
        val scope = sourceScope.value
        val selectedPlugin = scope.plugin
        return action.generation == searchGeneration && isCurrentResult(action.song) &&
            scope.pluginScope == pluginResultsSelection &&
            mutableOnlineResults.value.any { it.stableKey == action.song.stableKey } &&
            musicPlugins.accountScope(action.pluginId) == action.scope &&
            platformAccountRepository.pluginSongAccountOwner(action.song) == action.owner &&
            (selectedPlugin == null || (selectedPlugin.id == action.pluginId && selectedPlugin.scope == action.scope))
    }

    private suspend fun searchSongPage(text: String, offset: Int, scope: SearchSourceScope,
        requestedScopes: Map<String, String>): CatalogPage<Song> {
        val plugin = scope.plugin
        if (plugin == null) {
            check(scope.pluginId == null) { "所选音源尚不可用" }
            val page = remoteMusicRepository.searchSongPage(scope.source, text, SEARCH_PAGE_SIZE, offset)
            if (scope.source != MusicSource.PLUGIN) return page
            return pluginSearchPage(retainCurrentPluginSearchSongs(page.items, requestedScopes), offset)
        }
        check(pluginAppRepository.source(plugin.id).scope == plugin.scope) { "音源账号已变化，请重新搜索" }
        val response = musicPlugins.call(plugin.id, "search", buildJsonObject {
            put("query", text)
            put("kind", "tracks")
            put("offset", offset)
        }, expectedAccountScope = plugin.scope)
        check(pluginAppRepository.source(plugin.id).scope == plugin.scope) { "音源账号已变化，请重新搜索" }
        val songs = musicPlugins.songs(plugin.id, response).filter(scope::includes).take(SEARCH_PAGE_SIZE)
        return pluginSearchPage(retainCurrentPluginSearchSongs(songs, requestedScopes), offset)
    }

    internal fun beginNewSearch() {
        pendingCatalogReturn = null
        setQuery("")
        mutableResultKind.value = SearchResultKind.SONGS
    }

    internal fun isCurrentCatalogResult(key: CatalogSearchKey, itemKey: String): Boolean =
        isCurrentSearch(searchGeneration, key) && mutableOnlineResultKey.value == key && when (key.kind) {
            SearchResultKind.ARTISTS -> mutableArtistResults.value.any { it.stableKey == itemKey }
            SearchResultKind.ALBUMS -> mutableAlbumResults.value.any { it.stableKey == itemKey }
            SearchResultKind.PLAYLISTS -> mutablePlaylistResults.value.any { it.searchResultKey == itemKey && key.acceptsPlaylist(it) }
            SearchResultKind.SONGS -> mutableOnlineResults.value.any { it.platformRowKey() == itemKey }
        }

    internal fun prepareSongPageReturn(song: Song, origin: SearchDetailReturn): (() -> Unit)? {
        val generation = searchGeneration
        val songKey = song.platformRowKey()
        return origin.afterSongPageOpens(isCurrent = {
            generation == searchGeneration && origin.browsingSelection == sourceScope.value.selectionKey &&
                isCurrentCatalogResult(origin.key, songKey)
        }) { accepted ->
            rememberQuery(accepted.key.query)
            rememberCatalogReturn(accepted)
        }
    }

    internal fun rememberCatalogReturn(origin: SearchDetailReturn) {
        if (isCurrentSearch(searchGeneration, origin.key) && sourceScope.value.selectionKey == origin.browsingSelection) {
            pendingCatalogReturn = origin
        }
    }

    internal fun takeCatalogReturn(owner: String): SearchDetailReturn? {
        val origin = pendingCatalogReturn?.takeIf { it.owner == owner } ?: return null
        pendingCatalogReturn = null
        return origin.takeIf { it.matches(owner, currentSearchKey(), sourceScope.value.selectionKey) &&
            isCurrentSearch(searchGeneration, it.key) && mutableOnlineResultKey.value == it.key }
    }

    fun setQuery(text: String) {
        if (query.value != text) searchDelay.clearSubmit()
        query.value = text
    }

    fun submitQuery(text: String) {
        val sameQuery = query.value.trim() == text.trim()
        setQuery(text)
        val key = currentSearchKey()
        if (key.query.isNotBlank()) {
            if (sameQuery && !mutableOnlineLoading.value && onlineEnabled.value && key.source != MusicSource.LOCAL) {
                retrySearch()
            } else {
                searchDelay.submit(key)
            }
        }
    }

    fun setResultKind(kind: SearchResultKind) {
        mutableResultKind.value = resolveSearchResultKind(sourceScope.value.source, kind)
    }

    fun retrySearch() {
        if (query.value.isNotBlank()) {
            searchDelay.restart(currentSearchKey())
            retryGeneration.value++
        }
    }

    fun loadMore() {
        val scope = sourceScope.value
        val requestedKey = currentSearchKey()
        val (text, source, kind) = requestedKey
        if (source == MusicSource.LOCAL) {
            localVisibleLimit.value += SEARCH_PAGE_SIZE
            return
        }
        val generation = searchGeneration
        if (text.isBlank() || !isCurrentSearch(generation, requestedKey) ||
            mutableOnlineResultKey.value != requestedKey ||
            mutableOnlineLoadingMore.value || mutableOnlineLoading.value
        ) return
        val requestedOffset = nextOnlineOffset.value ?: return
        mutableOnlineLoadingMore.value = true
        mutableLoadMoreError.value = null
        loadMoreJob = viewModelScope.launch {
            try {
                if (kind == SearchResultKind.ARTISTS && source.supportsArtistSearch) {
                    val page = catalogRepository.searchArtists(source, text, requestedOffset, SEARCH_PAGE_SIZE, qishuiCatalogSearch)
                    if (isCurrentSearch(generation, requestedKey)) {
                        val appended = appendArtistSearchPage(mutableArtistResults.value, page, requestedOffset)
                        mutableArtistResults.value = appended.items
                        nextOnlineOffset.value = appended.nextOffset
                    }
                } else if (kind == SearchResultKind.ALBUMS) {
                    val page = catalogRepository.searchAlbums(source, text, requestedOffset, SEARCH_PAGE_SIZE, qishuiCatalogSearch)
                    if (isCurrentSearch(generation, requestedKey)) {
                        val appended = appendAlbumSearchPage(mutableAlbumResults.value, page, requestedOffset)
                        mutableAlbumResults.value = appended.items
                        nextOnlineOffset.value = appended.nextOffset
                    }
                } else if (kind == SearchResultKind.PLAYLISTS) {
                    loadPlaylistPage(requestedKey, generation, requestedOffset)
                } else {
                    val requestedScopes = capturePluginSearchScopes(source, scope.plugin)
                    val previous = CatalogPage(mutableOnlineResults.value, requestedOffset)
                    val appended = previous.loadNextSongSearchPage { offset ->
                        val incoming = searchSongPage(text, offset, scope, requestedScopes)
                        if (isCurrentSearch(generation, requestedKey)) {
                            rememberPluginSearchScopes(incoming.items, requestedScopes, replace = false)
                        }
                        incoming
                    }
                    if (isCurrentSearch(generation, requestedKey)) {
                        mutableOnlineResults.value = appended.items
                        nextOnlineOffset.value = appended.nextOffset
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrentSearch(generation, requestedKey)) mutableLoadMoreError.value = (error as? CatalogLoadException)?.message
                    ?: "更多搜索结果加载失败，请稍后重试"
            } finally {
                mutableOnlineLoadingMore.finishSearchLoading(generation, searchGeneration)
            }
        }
    }

    internal fun selectSearchSource(option: SearchSourceOption) {
        if (availableSourceOptions.value.none { it.selectionKey == option.selectionKey }) return
        val key = option.selectionKey
        localSelectedSourceSelection.value = key
        mutableResultKind.value = resolveSearchResultKind(option.source, mutableResultKind.value)
        viewModelScope.launch { searchHistoryRepository.setSelectedSourceSelection(key) }
    }

    fun rememberQuery(text: String) {
        viewModelScope.launch { searchHistoryRepository.rememberQuery(text) }
    }

    fun clearHistory() {
        viewModelScope.launch { searchHistoryRepository.clearHistory() }
    }

    fun playLocal(list: List<Song>, index: Int): Boolean {
        if (list.getOrNull(index)?.let(::isCurrentResult) != true) return false
        playerController.playQueue(list, index, source = "本地搜索")
        return true
    }

    fun playOnline(list: List<Song>, index: Int, onStarted: () -> Unit) {
        val song = list.getOrNull(index) ?: return
        if (song.source == MusicSource.QQ) {
            if (mutablePlayingOnlineId.value != null || !isCurrentResult(song)) return
            if (playerController.playQqQueueSelection(list, index, "${song.sourceDisplayName}搜索")) onStarted()
            else AppNoticeCenter.post("歌曲标识无法确认，请重新搜索", failure = true)
            return
        }
        val label = "${song.sourceDisplayName}搜索"
        resolveSearchPlayback(song, grouped = list.size > 1, onUnavailable = { failure ->
            playerController.playAfterUnavailable(list, index, failure, label).also { if (it) onStarted() }
        }) { playable, message ->
            val accepted = playerController.playOnlineQueue(list, index, playable, source = label)
            if (accepted) {
                message?.let { AppNoticeCenter.post(it) }
                onStarted()
            } else AppNoticeCenter.post("歌曲标识无法确认，请重新搜索", failure = true)
        }
    }

    fun playNext(song: Song) {
        if (song.source == MusicSource.LOCAL) {
            if (mutablePlayingOnlineId.value != null || !isCurrentResult(song)) return
            playerController.playNext(song)
            AppNoticeCenter.post("《${song.title}》已设为下一首")
        } else resolveSearchPlayback(song) { playable, _ ->
            playerController.playNext(playable)
            AppNoticeCenter.post("《${song.title}》已设为下一首")
        }
    }

    private fun resolveSearchPlayback(
        song: Song,
        grouped: Boolean = false,
        onUnavailable: ((RemoteMusicRepository.PlaybackResolution) -> Boolean)? = null,
        onReady: (Song, String?) -> Unit,
    ) {
        if (mutablePlayingOnlineId.value != null || !song.canPlayFromSearch(grouped) || !isCurrentResult(song)) return
        val generation = searchGeneration
        val key = currentSearchKey()
        val pluginAction = if (song.source == MusicSource.PLUGIN) capturePluginSearchAction(song) ?: return else null
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        fun current() = isCurrentSearch(generation, key) && isCurrentResult(song) &&
            playerController.isHistoryPlaybackGuardCurrent(playerGuard) &&
            (pluginAction == null || pluginSearchActionCurrent(pluginAction))
        mutablePlayingOnlineId.value = song.platformRowKey()
        viewModelScope.launch {
            try {
                if (!current()) return@launch
                Log.i("SongguoMusicPlayback", "resolve start source=${song.source}")
                val resolution = try {
                    remoteMusicRepository.resolvePlayback(song)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (current()) AppNoticeCenter.post("歌曲播放资料暂时无法读取，请重试", failure = true)
                    return@launch
                }
                if (!current()) return@launch
                val playable = resolution.song
                Log.i("SongguoMusicPlayback", "resolve finish source=${song.source} playable=${playable != null} external=${resolution.externalStarted}")
                when {
                    resolution.externalStarted && song.source == MusicSource.QISHUI ->
                        AppNoticeCenter.post("汽水音乐未返回可供松果播放的音频", failure = true)
                    resolution.externalStarted -> resolution.message?.let { AppNoticeCenter.post(it) }
                    playable == null -> if (onUnavailable?.invoke(resolution) != true) {
                        AppNoticeCenter.post(resolution.message ?: "这首歌暂时无法播放", failure = true)
                    }
                    !song.matchesPlatformTrack(playable) -> AppNoticeCenter.post("歌曲标识无法确认，请重新搜索", failure = true)
                    else -> onReady(playable, resolution.message)
                }
            } finally {
                mutablePlayingOnlineId.value = null
            }
        }
    }

    internal fun toggleFavorite(song: Song, displayedAccount: SearchFavoriteAccount?, displayedLiked: Boolean?) {
        if (mutablePlayingOnlineId.value != null || !isCurrentResult(song)) return
        val pluginAction = if (song.source == MusicSource.PLUGIN) capturePluginSearchAction(song) ?: return else null
        val generation = searchGeneration
        val key = currentSearchKey()
        fun currentAccountResult() = displayedAccount != null && isCurrentSearch(generation, key) &&
            if (pluginAction != null) pluginAction.belongsTo(displayedAccount) && pluginSearchActionCurrent(pluginAction)
            else displayedAccount.stillMatches(currentFavoriteAccount(song.source)) && isCurrentResult(song)
        mutablePlayingOnlineId.value = song.platformRowKey()
        viewModelScope.launch {
            try {
                if (pluginAction != null && !pluginSearchActionCurrent(pluginAction)) return@launch
                val message = when (song.source) {
                    MusicSource.LOCAL -> {
                        val wasLiked = song.id in localFavoriteIds.value
                        playlistRepository.toggleFavorite(song.id)
                        if (wasLiked) "已取消红心" else "已添加红心"
                    }
                    MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN, MusicSource.PLUGIN -> {
                        val account = checkNotNull(displayedAccount) {
                            if (pluginAction != null) "音源或账号已变化，请重新搜索后操作"
                            else if (currentFavoriteAccount(song.source) == null) "请先登录${song.source.displayName}再操作红心"
                            else "正在读取账号收藏状态，请稍后重试"
                        }
                        check(currentAccountResult()) { "音源或账号已变化，请重新搜索后操作" }
                        val nowLiked = if (song.source == MusicSource.NETEASE) {
                            toggleNeteaseSearchFavorite(song, requireNotNull(account.owner), accountRepository::cachedLiked,
                                refresh = { accountRepository.refreshLikedSongs() }, stillCurrent = ::currentAccountResult,
                                setLiked = { id, liked, owner -> accountRepository.setSongLikedConfirmed(id, liked, song, expectedOwner = owner) })
                        } else if (song.source == MusicSource.QISHUI) {
                            // Let the account-scoped write lane do the single required membership check.
                            platformAccountRepository.toggleFavoriteFromUi(song, expectedOwner = account.owner,
                                expectedCredentialGeneration = account.generation, displayedLiked = displayedLiked)
                        } else toggleConfirmedSearchFavorite(
                            cached = { cachedSearchFavorite(song, account) },
                            refresh = { platformAccountRepository.refreshLiked(song) },
                            stillCurrent = ::currentAccountResult,
                            toggle = {
                                val current = currentFavoriteAccount(song)?.takeIf(account::stillMatches)
                                    ?: throw CancellationException("音乐账号已切换")
                                platformAccountRepository.toggleFavoriteFromUi(song, expectedOwner = current.owner,
                                    expectedCredentialGeneration = current.generation)
                            },
                        )
                        if (nowLiked == null || !currentAccountResult()) return@launch
                        if (nowLiked) "已添加红心" else "已取消红心"
                    }
                    else -> null
                }
                if (message != null) {
                    AppNoticeCenter.post(message)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.postFailure("${song.source.displayName}红心操作未完成", error)
            } finally {
                mutablePlayingOnlineId.value = null
            }
        }
    }

    internal fun openPlaylistPicker(song: Song, displayedAccount: SearchFavoriteAccount?) {
        if (playlistAdding.value || !isCurrentResult(song)) return
        val action = when (song.source) {
            MusicSource.QQ -> {
                val active = currentFavoriteAccount(MusicSource.QQ)
                if (active == null) {
                    AppNoticeCenter.post("请先登录 QQ 音乐再收藏到歌单", failure = true)
                    return
                }
                if (displayedAccount == null || displayedAccount.owner == null || displayedAccount.generation == null ||
                    !displayedAccount.stillMatches(active)) return
                QqSearchPlaylistAction(song, displayedAccount, searchGeneration)
            }
            MusicSource.QISHUI -> {
                val active = currentFavoriteAccount(MusicSource.QISHUI)
                if (active == null) {
                    AppNoticeCenter.post("请先登录汽水音乐再收藏到歌单", failure = true)
                    return
                }
                if (displayedAccount == null || displayedAccount.generation == null ||
                    !displayedAccount.stillMatches(active)) return
                QishuiSearchPlaylistAction(song, displayedAccount, searchGeneration)
            }
            MusicSource.BODIAN -> {
                val active = currentFavoriteAccount(MusicSource.BODIAN)
                if (active == null) {
                    AppNoticeCenter.post("请先登录波点音乐再收藏到歌单", failure = true)
                    return
                }
                if (displayedAccount == null || displayedAccount.owner == null ||
                    !displayedAccount.stillMatches(active)) return
                BodianSearchPlaylistAction(song, displayedAccount, searchGeneration)
            }
            MusicSource.PLUGIN -> {
                val plugin = capturePluginSearchAction(song) ?: return
                if (!plugin.belongsTo(displayedAccount)) {
                    AppNoticeCenter.post("音源或账号已变化，请重新搜索后操作", failure = true)
                    return
                }
                plugin
            }
            else -> return
        }
        playlistTarget.value = action
        writablePlaylists.value = emptyList()
        refreshPlaylistPicker()
    }

    private fun playlistActionCurrent(action: SearchPlaylistAction): Boolean = when (action) {
        is QqSearchPlaylistAction -> action.generation == searchGeneration && isCurrentResult(action.song) &&
            action.account.stillMatches(currentFavoriteAccount(MusicSource.QQ))
        is QishuiSearchPlaylistAction -> action.generation == searchGeneration && isCurrentResult(action.song) &&
            action.account.stillMatches(currentFavoriteAccount(MusicSource.QISHUI))
        is BodianSearchPlaylistAction -> action.generation == searchGeneration && isCurrentResult(action.song) &&
            action.account.stillMatches(currentFavoriteAccount(MusicSource.BODIAN))
        is PluginSearchAction -> pluginSearchActionCurrent(action)
    }

    internal fun dismissPlaylistPicker() {
        playlistLoadRevision++
        playlistLoadJob?.cancel()
        playlistTarget.value = null
        writablePlaylists.value = emptyList()
        playlistsLoading.value = false
    }

    internal fun refreshPlaylistPicker() {
        val action = playlistTarget.value ?: return
        if (playlistAdding.value) return
        if (!playlistActionCurrent(action)) {
            dismissPlaylistPicker()
            return
        }
        val request = ++playlistLoadRevision
        playlistLoadJob?.cancel()
        playlistsLoading.value = true
        playlistLoadJob = viewModelScope.launch {
            fun current() = request == playlistLoadRevision && playlistTarget.value === action && playlistActionCurrent(action)
            try {
                val playlists = platformAccountRepository.loadPlaylists(action.song.source, forceRefresh = true,
                    pluginId = (action as? PluginSearchAction)?.pluginId)
                if (current()) {
                    writablePlaylists.value = playlists.filter { playlist ->
                        playlist.writableForPlayerSong(action.song) && when (action) {
                            is QqSearchPlaylistAction -> playlist.owned && playlist.platformData["qq_owner"] == action.owner
                            is QishuiSearchPlaylistAction -> playlist.owned &&
                                (action.owner.isBlank() || playlist.belongsToQishuiLibrary(action.owner, action.account.generation))
                            is BodianSearchPlaylistAction -> playlist.owned
                            is PluginSearchAction -> playlist.platformData["pluginScope"] == action.scope
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (current()) {
                    val message = error.message ?: "歌单加载失败，请刷新后重试"
                    when (action) {
                        is QqSearchPlaylistAction -> AppNoticeCenter.post("QQ 歌单读取失败，请刷新重试", failure = true)
                        is QishuiSearchPlaylistAction -> AppNoticeCenter.post("汽水歌单读取失败，请刷新重试", failure = true)
                        is BodianSearchPlaylistAction -> AppNoticeCenter.post("波点歌单读取失败，请刷新重试", failure = true)
                        is PluginSearchAction -> AppNoticeCenter.post(message, failure = true)
                    }
                }
            } finally {
                if (request == playlistLoadRevision && playlistTarget.value === action) playlistsLoading.value = false
            }
        }
    }

    internal fun addSearchSongToPlaylist(playlist: PlatformPlaylist, action: SearchPlaylistAction) {
        if (playlistTarget.value !== action || playlistAdding.value || !playlistActionCurrent(action)) {
            if (playlistTarget.value === action) dismissPlaylistPicker()
            return
        }
        if ((action is QqSearchPlaylistAction || action is QishuiSearchPlaylistAction || action is BodianSearchPlaylistAction) &&
            (playlistsLoading.value || playlist !in writablePlaylists.value)) {
            dismissPlaylistPicker()
            return
        }
        if (action is PluginSearchAction && (!playlist.writableForPlayerSong(action.song) ||
            playlist.platformData["pluginScope"] != action.scope)) {
            dismissPlaylistPicker()
            return
        }
        dismissPlaylistPicker()
        playlistAdding.value = true
        viewModelScope.launch {
            try {
                if (!playlistActionCurrent(action)) return@launch
                platformAccountRepository.addToPlaylist(
                    playlist = playlist,
                    song = action.song,
                    expectedOwner = action.owner.takeIf(String::isNotBlank),
                    expectedCredentialGeneration = when (action) {
                        is QqSearchPlaylistAction -> action.account.generation
                        is QishuiSearchPlaylistAction -> action.account.generation
                        is BodianSearchPlaylistAction -> null
                        is PluginSearchAction -> null
                    },
                )
                AppNoticeCenter.post("已加入《${playlist.name}》")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.postFailure("未能加入《${playlist.name}》", error)
            } finally {
                playlistAdding.value = false
            }
        }
    }
}

private data class SearchPluginOptions(
    val installed: List<InstalledMusicPlugin> = emptyList(),
    val searchableList: List<InstalledMusicPlugin> = emptyList(),
    val searchable: Set<String> = emptySet(),
    val snapshots: Map<String, PluginAppSource> = emptyMap(),
)

private data class SearchAvailability(
    val options: List<SearchSourceOption> = searchSourceOptions
        .filter { it != MusicSource.PLUGIN }
        .map { SearchSourceOption(it) },
    val plugins: SearchPluginOptions = SearchPluginOptions(),
)

private data class CatalogSearchRequest(
    val key: CatalogSearchKey,
    val enabled: Boolean,
    val scope: SearchSourceScope,
    val retry: Long,
)
