package com.songguomusic.app.ui.screens.library

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.player.CachedAudioEntry
import com.songguomusic.app.player.OfflineAudioCacheIndex
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.StorageUsageBreakdown
import com.songguomusic.app.ui.components.AccountPlaylistSongRow
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin
import com.songguomusic.app.ui.screens.catalog.CatalogSourceMetadata
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import com.songguomusic.app.ui.screens.playlist.PlaylistActionBar
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailHero
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailScaffold
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailTopBar
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassLazyColumn
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassListCard
import com.songguomusic.app.ui.screens.playlist.PlaylistListEmptyState
import com.songguomusic.app.ui.screens.playlist.PlaylistOverflowAction
import com.songguomusic.app.ui.screens.playlist.PlaylistPlayAllControl
import com.songguomusic.app.ui.screens.playlist.PlaylistSongDivider
import com.songguomusic.app.ui.screens.playlist.SongCollectionRefresh
import com.songguomusic.app.ui.screens.playlist.playlistVisibleSongs
import com.songguomusic.app.ui.screens.playlist.rememberPlaylistSearchListState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

internal const val OfflineCacheCardSourceKey = "offline_cache_library"

@HiltViewModel
class OfflineCacheViewModel @Inject constructor(
    private val playerController: PlayerController,
) : ViewModel() {
    internal val entries: StateFlow<List<CachedAudioEntry>> = playerController.offlineCachedEntries
    internal val usage: StateFlow<StorageUsageBreakdown> = playerController.storageUsageBreakdown

    fun refresh() {
        viewModelScope.launch { playerController.refreshStorageUsageBreakdown() }
    }

    internal suspend fun refreshNow() {
        playerController.refreshStorageUsageBreakdown()
    }

    internal fun playAt(entries: List<CachedAudioEntry>, index: Int) {
        playerController.playOfflineCachedQueue(entries, index)
    }

    internal fun playNext(entry: CachedAudioEntry) {
        playerController.playNext(entry.toOfflinePlayableSong())
        AppNoticeCenter.post("已加入下一首播放")
    }

    internal fun removeEntry(entry: CachedAudioEntry) {
        viewModelScope.launch {
            playerController.removeOfflineCachedEntry(entry.cacheKey)
            AppNoticeCenter.post("已移除缓存：${entry.song.title}")
        }
    }

    internal suspend fun clearAll(): Long = playerController.clearOfflineAudioCache()
}

@Composable
internal fun OfflineCacheScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: OfflineCacheViewModel = hiltViewModel(),
    onOpenCollectionPlayer: () -> Unit = onOpenPlayer,
) {
    val scope = rememberCoroutineScope()
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val usage by viewModel.usage.collectAsStateWithLifecycle()
    var refreshing by remember { mutableStateOf(false) }
    var clearingAll by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.refresh()
    }

    val songs = remember(entries) {
        entries.map { it.song }
    }
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val listState = rememberPlaylistSearchListState(searchQuery)
    val playAll = rememberPlayerLaunchWithoutSongOrigin {
        if (entries.isNotEmpty()) {
            viewModel.playAt(entries, 0)
            onOpenCollectionPlayer()
        }
    }

    PlaylistDetailScaffold(
        songs = songs,
        palette = palette,
        backdropOwner = "LOCAL:offline_cache",
        localArtworkOnly = false,
        artworkDataReady = true,
        searching = searchQuery.isNotBlank(),
        refresh = SongCollectionRefresh(
            refreshing = refreshing,
            enabled = !refreshing,
            onRefresh = {
                refreshing = true
                scope.launch {
                    viewModel.refreshNow()
                    refreshing = false
                }
            },
        ),
    ) {
        PlaylistDetailTopBar(
            searchActive = searchActive,
            searchQuery = searchQuery,
            onSearchActiveChange = { searchActive = it },
            onSearchQueryChange = { searchQuery = it },
            searchLabel = "搜索已缓存歌曲",
            showSearch = entries.isNotEmpty() || searchActive,
            glassControls = true,
            onBack = onBack,
            menuGlassColor = palette.accent,
            overflowActions = buildList {
                add(PlaylistOverflowAction("刷新缓存列表") { viewModel.refresh() })
                if (entries.isNotEmpty() && !clearingAll) {
                    add(
                        PlaylistOverflowAction("清空离线音频缓存") {
                            if (clearingAll) return@PlaylistOverflowAction
                            clearingAll = true
                            scope.launch {
                                try {
                                    val freed = viewModel.clearAll()
                                    AppNoticeCenter.post(
                                        "已清空离线音频缓存（释放 ${OfflineAudioCacheIndex.formatByteSize(freed)}）",
                                    )
                                } finally {
                                    clearingAll = false
                                }
                            }
                        },
                    )
                }
            },
        )
        PlaylistDetailHero(title = "已缓存歌曲") {
            val summary = if (entries.isNotEmpty()) {
                "共 ${entries.size} 首整曲 · 占用 ${OfflineAudioCacheIndex.formatByteSize(usage.audioCacheBytes)} · 无网可播"
            } else {
                "开启边听边存后，听完的在线歌曲将自动保存在此"
            }
            CatalogSourceMetadata(
                source = MusicSource.LOCAL,
                text = summary,
                modifier = Modifier
                    .padding(horizontal = PageCardMetrics.HorizontalPadding)
                    .padding(top = 4.dp, bottom = 6.dp),
            )
        }
        if (entries.isNotEmpty()) {
            PlaylistActionBar {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    PlaylistPlayAllControl(stringResource(R.string.playlist_count, entries.size), true, playAll)
                }
            }
        }
        PlaylistGlassListCard(
            palette = palette,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = PageCardMetrics.HorizontalPadding),
            followSongListEnd = true,
        ) {
            if (entries.isEmpty()) {
                PlaylistListEmptyState("暂无已缓存的完整歌曲\n播放一首在线歌曲至缓冲完成后即会出现在这里")
            } else {
                val visibleSongs = remember(songs, searchQuery) { playlistVisibleSongs(songs, searchQuery) }
                if (visibleSongs.isEmpty()) {
                    PlaylistListEmptyState("没有找到匹配的已缓存歌曲")
                } else {
                    val searchFocusManager = LocalFocusManager.current
                    val searchKeyboard = LocalSoftwareKeyboardController.current
                    PlaylistGlassLazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        state = listState,
                        contentPadding = PaddingValues(bottom = 132.dp),
                    ) {
                        itemsIndexed(
                            visibleSongs,
                            key = { _, item -> entries[item.first].cacheKey },
                            contentType = { _, _ -> "offline_cached_song" },
                        ) { visibleIndex, (originalIndex, song) ->
                            val entry = entries[originalIndex]
                            AccountPlaylistSongRow(
                                song = song,
                                isFavorite = false,
                                busy = false,
                                canRemoveFromCurrent = true,
                                onPlay = {
                                    if (searchActive) {
                                        searchFocusManager.clearFocus(force = true)
                                        searchKeyboard?.hide()
                                    }
                                    viewModel.playAt(entries, originalIndex)
                                    onOpenPlayer()
                                },
                                onPlayNext = { viewModel.playNext(entry) },
                                onToggleFavorite = {},
                                onAddToPlaylist = {},
                                onRemoveFromCurrent = { viewModel.removeEntry(entry) },
                                favoriteStatusKnown = false,
                            )
                            if (visibleIndex < visibleSongs.lastIndex) {
                                PlaylistSongDivider(palette, contentStartPadding = 80.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}
