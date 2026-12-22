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

internal fun searchSongFavoriteRows(
    songs: List<Song>,
    accountFor: (Song) -> SearchFavoriteAccount?,
    lookup: (Song, SearchFavoriteAccount) -> Boolean?,
): Map<String, SearchFavoriteRows> = songs.groupBy(Song::sourceIdentity).mapValues { (_, rows) ->
    val first = rows.first()
    val account = accountFor(first)?.takeIf { it.source == first.source }
    val known = buildMap {
        if (account != null) for (song in rows) {
            lookup(song, account)?.let { put(song.platformRowKey(), it) }
        }
    }
    SearchFavoriteRows(account, known)
}

internal suspend fun toggleNeteaseSearchFavorite(
    song: Song,
    owner: String,
    cached: (Long, String) -> Boolean?,
    refresh: suspend () -> Unit,
    stillCurrent: () -> Boolean,
    setLiked: suspend (Long, Boolean, String) -> Boolean,
): Boolean? {
    if (!stillCurrent()) return null
    val id = requireNotNull(song.neteaseServiceId()) { "网易云歌曲标识无效" }
    val liked = cached(id, owner) ?: run {
        refresh()
        if (!stillCurrent()) return null
        checkNotNull(cached(id, owner)) { "网易云未确认这首歌的红心状态" }
    }
    if (!stillCurrent()) return null
    check(setLiked(id, !liked, owner)) { "网易云未确认红心操作" }
    return !liked
}

enum class SearchResultKind { SONGS, ARTISTS, ALBUMS, PLAYLISTS }

internal fun searchResultKinds(source: MusicSource): List<SearchResultKind> = buildList {
    add(SearchResultKind.SONGS)
    if (source.supportsArtistSearch) add(SearchResultKind.ARTISTS)
    if (source.supportsAlbumSearch) add(SearchResultKind.ALBUMS)
    if (source == MusicSource.NETEASE || source == MusicSource.QQ || source == MusicSource.KUGOU ||
        source == MusicSource.QISHUI || source == MusicSource.BODIAN) add(SearchResultKind.PLAYLISTS)
}

internal fun resolveSearchResultKind(source: MusicSource, requested: SearchResultKind): SearchResultKind =
    requested.takeIf { it in searchResultKinds(source) } ?: SearchResultKind.SONGS

internal fun pluginSearchPage(songs: List<Song>, offset: Int): CatalogPage<Song> =
    CatalogPage(songs, (offset + SEARCH_PAGE_SIZE).takeIf { it > offset && songs.size >= SEARCH_PAGE_SIZE })

internal suspend fun CatalogPage<Song>.loadNextSongSearchPage(load: suspend (Int) -> CatalogPage<Song>): CatalogPage<Song> {
    val offset = nextOffset ?: return this
    return appendSongSearchPage(items, load(offset), offset)
}

private fun CatalogPage<*>.requireAdvancingCursor(requestedOffset: Int) {
    if (nextOffset != null && nextOffset <= requestedOffset) {
        throw CatalogLoadException("搜索返回的分页位置无效，请重试")
    }
}

internal val PlatformPlaylist.searchResultKey: String get() = "playlist:${source.name}:$id"

internal suspend fun loadPlaylistSearchPage(
    key: CatalogSearchKey,
    existing: List<PlatformPlaylist>,
    offset: Int,
    isCurrent: () -> Boolean,
    load: suspend (MusicSource, String, Int, Int) -> CatalogPage<PlatformPlaylist>,
): CatalogPage<PlatformPlaylist>? {
    if (!isCurrent()) return null
    val page = load(key.source, key.query, offset, SEARCH_PAGE_SIZE)
    if (!isCurrent()) return null
    page.requireAdvancingCursor(offset)
    if (page.items.any { !key.acceptsPlaylist(it) }) {
        throw CatalogLoadException("公开歌单来源或标识不匹配，请重试")
    }
    val rows = if (offset == 0) page.items else existing.filter(key::acceptsPlaylist) + page.items
    return page.copy(items = rows.distinctBy(PlatformPlaylist::searchResultKey))
}

internal fun appendSongSearchPage(existing: List<Song>, page: CatalogPage<Song>, requestedOffset: Int): CatalogPage<Song> {
    page.requireAdvancingCursor(requestedOffset)
    val rows = existing + page.items
    val merged = if (rows.firstOrNull()?.source == MusicSource.QQ) {
        // Resolve partial rows against unambiguous full identities. One shared identifier cannot
        // collapse two different explicit (ID, MID) pairs, even when the provider repeats a MID.
        val fullByAlias = mutableMapOf<String, Song?>()
        for (song in rows) {
            val (id, mid) = song.qqSongIdentifiers()
            if (id == null || mid == null) continue
            for (alias in song.platformIdentityKeys()) {
                if (alias !in fullByAlias) fullByAlias[alias] = song
                else if (fullByAlias[alias]?.matchesPlatformTrack(song) == false) fullByAlias[alias] = null
            }
        }
        rows.map { song ->
            song.platformIdentityKeys().firstNotNullOfOrNull { alias ->
                fullByAlias[alias]?.takeIf(song::matchesPlatformTrack)
            } ?: song
        }.distinctBy(Song::platformRowKey)
    } else rows.distinctBy(Song::stableKey)
    return page.copy(items = merged)
}

/** A provider may advance its cursor while repeating the previous page; stop without new rows. */
internal fun appendArtistSearchPage(
    existing: List<CatalogArtist>,
    page: CatalogPage<CatalogArtist>,
    requestedOffset: Int,
): CatalogPage<CatalogArtist> {
    val previous = existing.distinctBy(CatalogArtist::stableKey)
    val merged = (previous + page.items).distinctBy(CatalogArtist::stableKey)
    return page.copy(
        items = merged,
        nextOffset = page.nextOffset?.takeIf { it > requestedOffset && merged.size > previous.size },
    )
}

/** Stop paging if the provider repeats a page or does not advance its source cursor. */
internal fun appendAlbumSearchPage(
    existing: List<CatalogAlbum>,
    page: CatalogPage<CatalogAlbum>,
    requestedOffset: Int,
): CatalogPage<CatalogAlbum> {
    val previous = existing.distinctBy(CatalogAlbum::stableKey)
    val merged = (previous + page.items).distinctBy(CatalogAlbum::stableKey)
    return page.copy(items = merged,
        nextOffset = page.nextOffset?.takeIf { it > requestedOffset && merged.size > previous.size })
}

internal sealed interface SearchPlaylistAction {
    val song: Song
    val owner: String
}

internal data class QqSearchPlaylistAction(
    override val song: Song,
    val account: SearchFavoriteAccount,
    val generation: Long,
) : SearchPlaylistAction {
    override val owner: String = requireNotNull(account.owner)
}

internal data class QishuiSearchPlaylistAction(
    override val song: Song,
    val account: SearchFavoriteAccount,
    val generation: Long,
) : SearchPlaylistAction {
    override val owner: String = account.owner.orEmpty()
}

internal data class BodianSearchPlaylistAction(
    override val song: Song,
    val account: SearchFavoriteAccount,
    val generation: Long,
) : SearchPlaylistAction {
    override val owner: String = requireNotNull(account.owner)
}

internal data class PluginSearchAction(
    override val song: Song,
    val pluginId: String,
    val scope: String,
    override val owner: String,
    val generation: Long,
) : SearchPlaylistAction {
    fun belongsTo(displayed: SearchFavoriteAccount?): Boolean =
        displayed?.source == MusicSource.PLUGIN && displayed.owner == owner
}

internal fun Song.hasSearchRowMenu(canAddToPlaylist: Boolean): Boolean =
    canAddToPlaylist || !remoteArtworkUrl.isNullOrBlank() || when (source) {
        MusicSource.QQ, MusicSource.QISHUI, MusicSource.BODIAN -> catalogSongLinks().any || supportsSongComments()
        MusicSource.KUGOU -> true
        else -> shouldShowOfficialTrackMenuItems(this)
    }

internal fun Song.canPlayFromSearch(grouped: Boolean = false): Boolean = when (source) {
    MusicSource.QQ -> true
    MusicSource.QISHUI -> remoteId?.let(::isQishuiCatalogId) == true
    else -> platformData["unplayable_reason"] == null || grouped && when (source) {
        MusicSource.NETEASE -> neteaseServiceId() != null
        MusicSource.KUGOU -> !remoteId.isNullOrBlank()
        MusicSource.BODIAN -> bodianTrackId(this) != null
        MusicSource.PLUGIN -> !pluginId.isNullOrBlank() && !remoteId.isNullOrBlank()
        else -> false
    }
}

internal const val SEARCH_PAGE_SIZE = 20
