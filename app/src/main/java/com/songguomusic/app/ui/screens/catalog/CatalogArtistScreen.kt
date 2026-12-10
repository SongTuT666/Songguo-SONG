package com.songguomusic.app.ui.screens.catalog

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailHero
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailScene
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailTopBar
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassListCard
import com.songguomusic.app.ui.screens.playlist.PlaylistOverflowAction
import com.songguomusic.app.ui.screens.playlist.PlaylistPlayAllControl
import com.songguomusic.app.ui.screens.playlist.SongCollectionRefresh

/** Direct artist references and song-resolved artists share the same collage and controls. */
@Composable
fun CatalogArtistScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: CatalogArtistViewModel = hiltViewModel(),
    onOpenCollectionPlayer: () -> Unit = onOpenPlayer,
    initialArtist: CatalogArtist? = null,
) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val playbackBusy by viewModel.playbackBusy.collectAsStateWithLifecycle()
    val artist = profile.artist ?: initialArtist
    val artistArtworkUri = remember(artist?.artworkUrl) {
        artist?.artworkUrl?.takeIf(String::isNotBlank)?.let(Uri::parse)
    }
    val sectionPager = key(artist?.stableKey) { rememberPagerState { 2 } }
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var searchActive by rememberSaveable(artist?.stableKey) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(artist?.stableKey) { mutableStateOf("") }
    var addTarget by remember(artist?.stableKey) { mutableStateOf<Song?>(null) }
    val descriptionMotion = rememberCatalogDescriptionMotion("catalog-artist-info:${artist?.stableKey.orEmpty()}")
    val navigation = LocalCatalogNavigation.current
    val canPlay = songs.items.isNotEmpty() && !playbackBusy
    val playAll = rememberPlayerLaunchWithoutSongOrigin { viewModel.playLoaded(onStarted = onOpenCollectionPlayer) }
    val shuffle = rememberPlayerLaunchWithoutSongOrigin { viewModel.playLoaded(true, onOpenCollectionPlayer) }


    PlaylistDetailScene(
        songs = songs.items,
        palette = palette,
        modifier = Modifier.testTag("catalog_artist_detail"),
        featuredArtworkUri = artistArtworkUri,
        featuredArtworkSeed = artist?.stableKey.orEmpty(),
        featuredArtworkOnTop = true,
        artworkDataReady = profile.artist != null && !profile.loading && (songs.initialized || songs.error != null),
        catalogArtworkArrival = true,
        travelingTitleOnCollapse = true,
        hasHeroContent = artist != null,
        refresh = SongCollectionRefresh(songs.refreshing,
            artist != null && !descriptionMotion.visible && addTarget == null &&
                sectionPager.settledPage == 0 && !sectionPager.isScrollInProgress && (songs.refreshing || !songs.loading),
            viewModel::refreshSongs),
        overlay = {
            if (descriptionMotion.visible && artist != null) {
                CatalogArtistDescriptionOverlay {
                    CatalogDescriptionDialog(
                        title = "歌手简介", heading = "关于 ${artist.name}", description = profile.description,
                        loading = profile.loading || profile.artist == null,
                        error = profile.error.takeIf { profile.artist != null }, onRetry = viewModel::loadProfile,
                        emptyMessage = "暂未获取到歌手简介", source = artist.source,
                        glassColor = palette.accent, motion = descriptionMotion,
                        testTag = "catalog_artist_description", openingBounce = true,
                    )
                }
            }
        },
    ) {
        Column(Modifier.weight(1f).fillMaxWidth().statusBarsPadding()) {
            PlaylistDetailTopBar(
                searchActive = searchActive, searchQuery = searchQuery,
                onSearchActiveChange = { searchActive = it },
                onSearchQueryChange = { searchQuery = it.take(200) }, onBack = onBack,
                menuGlassColor = palette.accent, modifier = Modifier.testTag("catalog_artist_topbar"),
                searchLabel = "搜索歌曲或专辑",
                showSearch = artist != null,
                glassControls = true,
                overflowActions = listOf(
                    PlaylistOverflowAction("随机播放", enabled = canPlay, onClick = shuffle),
                    PlaylistOverflowAction("重新加载", enabled = !profile.loading, onClick = viewModel::reload),
                ),
            )
            if (artist == null) {
                PlaylistGlassListCard(palette, Modifier.weight(1f)
                    .padding(horizontal = PageCardMetrics.HorizontalPadding)) {
                    CatalogStatus(profile.error ?: "歌手信息已失效，请返回重试")
                }
            } else {
                PlaylistDetailHero(
                    artworkUri = artistArtworkUri,
                    fallbackSeed = artist.stableKey, title = artist.name, source = artist.source,
                    creatorLabel = "", metadataLabel = "", canPlay = canPlay,
                    onPlayAll = playAll, onShuffle = shuffle,
                    modifier = Modifier.testTag("catalog_artist_hero"),
                    heroDetails = {
                        val metadata = buildList {
                            artist.aliases.firstOrNull()?.takeIf(String::isNotBlank)?.let(::add)
                            artist.albumCount?.takeIf { it > 0 }?.let { add("$it 张专辑") }
                        }.joinToString(" · ")
                        Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 6.dp),
                            contentAlignment = Alignment.Center) {
                            CatalogSourceMetadata(artist.source, metadata)
                        }
                    },
                )
                val count = when {
                    songs.loading && songs.items.isEmpty() -> artist.songCount?.takeIf { it > 0 }
                        ?.let { "$it 首 · 正在加载" } ?: "正在加载歌曲…"
                    songs.nextOffset != null -> (songs.total ?: artist.songCount)?.takeIf { it > songs.items.size }
                        ?.let { "${songs.items.size} / $it 首" } ?: "已加载 ${songs.items.size} 首"
                    else -> "${songs.items.size} 首"
                }
                Row(Modifier.fillMaxWidth().padding(
                    start = PageCardMetrics.HorizontalPadding - PageHeaderMetrics.ButtonSurfaceInset,
                    end = PageCardMetrics.HorizontalPadding - PageHeaderMetrics.ButtonSurfaceInset,
                    top = 10.dp,
                    bottom = 10.dp,
                ).heightIn(min = 52.dp).testTag("catalog_artist_actions"), verticalAlignment = Alignment.CenterVertically) {
                    PlaylistPlayAllControl(count, canPlay, playAll, buttonTag = "catalog_artist_play_all")
                    CatalogDescriptionButton("歌手简介", descriptionMotion::open, descriptionMotion.sourceKey,
                        Modifier.testTag("catalog_artist_description_button"))
                }
                CatalogSectionCard(
                    labels = listOf(catalogSongsTitle(artist.source, true), "专辑"),
                    contentKey = artist.stableKey, palette = palette, pager = sectionPager,
                    modifier = Modifier.weight(1f).testTag("catalog_artist_sections"),
                ) { section, active ->
                    when (section) {
                        0 -> CatalogSongSection(
                            source = artist.source, state = songs, palette = palette, viewModel = viewModel,
                            onOpenPlayer = onOpenPlayer, onLoadMore = { viewModel.loadSongs() },
                            onAddToPlaylist = { song -> addTarget = song },
                            emptyMessage = "暂未获取到这位歌手的歌曲",
                            showPagingHint = false,
                            searchActive = searchActive, searchQuery = searchQuery,
                            isPageActive = active,
                            showToolbar = false,
                        )
                        1 -> {
                            val albums by viewModel.albums.collectAsStateWithLifecycle()
                            val albumSort by viewModel.albumSort.collectAsStateWithLifecycle()
                            val albumGrid by viewModel.albumGrid.collectAsStateWithLifecycle()
                            CatalogAlbumSection(albums, palette, albumSort, albumGrid,
                                viewModel::setAlbumSort, viewModel::toggleAlbumLayout,
                                { viewModel.loadAlbums() }, navigation.openAlbum,
                                searchActive, searchQuery,
                                isPageActive = active)
                        }
                    }
                }
            }
        }
        addTarget?.let { target ->
            CatalogPlaylistDialog(target, palette.accent, viewModel) { addTarget = null }
        }
    }
}
