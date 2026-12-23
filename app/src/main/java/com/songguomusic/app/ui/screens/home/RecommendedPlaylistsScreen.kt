package com.songguomusic.app.ui.screens.home

import androidx.lifecycle.compose.currentStateAsState

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.NeteaseRecommendedPlaylist
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformDiscoveryRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.catalog.KugouCatalogProvider
import com.songguomusic.app.data.remote.catalog.NeteaseCatalogProvider
import com.songguomusic.app.data.remote.catalog.QqCatalogProvider
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.collectionPlaybackStartIndex
import com.songguomusic.app.ui.components.AccountPlaylistSongRow
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.CatalogCollectionSourceMark
import com.songguomusic.app.ui.components.ClearGlassInk
import com.songguomusic.app.ui.components.ClearGlassSecondaryInk
import com.songguomusic.app.ui.components.GlassBackgroundSurface
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.LocalDemoGlassBackgroundCoverage
import com.songguomusic.app.ui.components.LocalDemoGlassRasterScale
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalLiquidGlassColor
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.PlatformAddToPlaylistDialog
import com.songguomusic.app.ui.components.ProvideCoverAmbient
import com.songguomusic.app.ui.components.SoftLiquidFavoriteButton
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.TintedGlassContent
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.coverAmbientHue
import com.songguomusic.app.ui.components.crossfadingCoverAmbientPageBackground
import com.songguomusic.app.ui.components.deriveBarColor
import com.songguomusic.app.ui.components.loadArtworkDiffusionBitmap
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.components.tintedGlassCard
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.mine.LibraryEdgeBounceViewport
import com.songguomusic.app.ui.screens.mine.libraryPullListOffset
import com.songguomusic.app.ui.screens.mine.rememberLibraryPullRefreshState
import com.songguomusic.app.ui.screens.playlist.PlaylistBatchBar
import com.songguomusic.app.ui.screens.playlist.PlaylistPlaybackBinding
import com.songguomusic.app.ui.screens.playlist.PlaylistSelectableSongRow
import com.songguomusic.app.ui.screens.playlist.PlaylistSongDivider
import com.songguomusic.app.ui.screens.playlist.TopBarMorphGlass
import com.songguomusic.app.ui.screens.playlist.playlistDetailGlassColors
import com.songguomusic.app.ui.screens.playlist.rememberTopBarRefreshPullDriver
import com.songguomusic.app.ui.screens.playlist.playlistHeroTitleStyle
import com.songguomusic.app.ui.screens.playlist.rememberPlaylistBatchSelection
import com.songguomusic.app.ui.screens.playlist.rememberPlaylistPlaybackControls
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.util.loadArtworkStageTint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.absoluteValue
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val RECOMMENDED_KIND_EXCLUSIVE = "exclusive"
internal const val RECOMMENDED_KIND_RADAR = "radar"
internal const val RECOMMENDED_KIND_KUGOU = "kugou_recommended"
internal const val RECOMMENDED_KIND_QQ = "qq_recommended"

internal sealed interface RecommendedTracksState {
    data object Loading : RecommendedTracksState
    data class Loaded(val songs: List<Song>) : RecommendedTracksState
    data class Failed(val message: String) : RecommendedTracksState
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@HiltViewModel
class RecommendedPlaylistsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val platformDiscoveryRepository: PlatformDiscoveryRepository,
    private val neteaseCatalogProvider: NeteaseCatalogProvider,
    private val kugouCatalogProvider: KugouCatalogProvider,
    private val qqCatalogProvider: QqCatalogProvider,
    private val remoteMusicRepository: RemoteMusicRepository,
    internal val playerController: PlayerController,
) : ViewModel() {
    val initialIndex: Int = (savedStateHandle.get<Int>("initialIndex") ?: 0).coerceAtLeast(0)
    val kind: String = savedStateHandle.get<String>("kind")
        ?.takeIf(String::isNotBlank) ?: RECOMMENDED_KIND_EXCLUSIVE
    val source: MusicSource = when (kind) {
        RECOMMENDED_KIND_KUGOU -> MusicSource.KUGOU
        RECOMMENDED_KIND_QQ -> MusicSource.QQ
        else -> MusicSource.NETEASE
    }
    val isRadar: Boolean = kind == RECOMMENDED_KIND_RADAR
    val canCollectPlaylist: Boolean = source == MusicSource.NETEASE
    val screenTitle: String = when (kind) {
        RECOMMENDED_KIND_RADAR -> "雷达歌单"
        RECOMMENDED_KIND_KUGOU, RECOMMENDED_KIND_QQ -> "推荐歌单"
        else -> "专属歌单"
    }
    val playlists: StateFlow<List<NeteaseRecommendedPlaylist>> = when (kind) {
        RECOMMENDED_KIND_RADAR -> neteaseAccountRepository.radarPlaylists
        RECOMMENDED_KIND_KUGOU -> platformDiscoveryRepository.kugouRecommendedPlaylists
        RECOMMENDED_KIND_QQ -> platformDiscoveryRepository.qqRecommendedPlaylists
        else -> neteaseAccountRepository.recommendedPlaylists
    }
    val playlistsLoading = MutableStateFlow(false)
    val pullRefreshing = MutableStateFlow(false)
    val playlistsError = MutableStateFlow<String?>(null)
    val accountId: StateFlow<String?> = when (source) {
        MusicSource.NETEASE -> neteaseAccountRepository.session
            .map { it?.profile?.userId?.toString() }
        else -> platformAccountRepository.session(source)
            .map { session -> session?.takeIf { it.loggedIn }?.userId?.takeIf(String::isNotBlank) }
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val collectedPlaylistIds: StateFlow<Set<Long>> = when (source) {
        MusicSource.NETEASE -> neteaseAccountRepository.playlistCatalog
            .map { rows -> rows.mapTo(HashSet()) { it.id } }
        else -> platformAccountRepository.playlistCatalog
            .map { bySource -> bySource[source].orEmpty().mapNotNullTo(HashSet()) { it.id.toLongOrNull() } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    internal val favoriteRevision: StateFlow<Long> = when (source) {
        MusicSource.NETEASE -> neteaseAccountRepository.favoriteRevision
        else -> platformAccountRepository.favoriteSnapshots
            .map { snapshots -> snapshots[source]?.hashCode()?.toLong() ?: 0L }
            .stateIn(viewModelScope, SharingStarted.Eagerly, 0L)
    }
    internal val tracksByPlaylistId = MutableStateFlow<Map<Long, RecommendedTracksState>>(emptyMap())
    val resolvingSongKey = MutableStateFlow<String?>(null)
    val collectingPlaylistId = MutableStateFlow<Long?>(null)
    val batchBusy = MutableStateFlow(false)
    val writablePlaylists = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    val writablePlaylistsLoading = MutableStateFlow(false)
    val writablePlaylistsError = MutableStateFlow<String?>(null)

    private val inFlightLoads = mutableSetOf<Long>()
    private var writableJob: kotlinx.coroutines.Job? = null
    private var writableRequest = 0L

    init {
        viewModelScope.launch {
            when (source) {
                MusicSource.NETEASE -> {
                    neteaseAccountRepository.restoreCachedPlaylists()
                    neteaseAccountRepository.restoreLikedSongs()
                    if (isRadar) {
                        neteaseAccountRepository.restoreRadarPlaylistsDiskCache()
                    } else {
                        neteaseAccountRepository.restoreRecommendedPlaylistsDiskCache()
                    }
                }
                else -> {
                    platformAccountRepository.restoreCachedPlaylists(source)
                    platformAccountRepository.restoreLiked(source)
                    platformDiscoveryRepository.restoreDiskCaches()
                }
            }
            if (playlists.value.isEmpty()) {
                refreshPlaylists(forceRefresh = false)
            }
        }
        viewModelScope.launch {
            var initialized = false
            var lastAccount: String? = null
            accountId.collect { owner ->
                if (initialized && lastAccount != owner) {
                    writableRequest++
                    writableJob?.cancel()
                    writableJob = null
                    writablePlaylistsLoading.value = false
                    writablePlaylists.value = emptyList()
                    writablePlaylistsError.value = null
                }
                initialized = true
                lastAccount = owner
            }
        }
    }

    internal fun playbackBinding(playlistId: Long): PlaylistPlaybackBinding =
        PlaylistPlaybackBinding(playerController, "${source.name}:$playlistId")

    fun refreshPlaylists(forceRefresh: Boolean = true) {
        if (playlistsLoading.value) return
        playlistsLoading.value = true
        playlistsError.value = null
        viewModelScope.launch {
            try {
                when (kind) {
                    RECOMMENDED_KIND_RADAR -> neteaseAccountRepository.loadRadarPlaylists(forceRefresh = forceRefresh)
                    RECOMMENDED_KIND_KUGOU -> platformDiscoveryRepository.loadKugouRecommendedPlaylists(forceRefresh = forceRefresh)
                    RECOMMENDED_KIND_QQ -> platformDiscoveryRepository.loadQqRecommendedPlaylists(forceRefresh = forceRefresh)
                    else -> neteaseAccountRepository.loadRecommendedPlaylists(forceRefresh = forceRefresh)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                playlistsError.value = error.message ?: "${screenTitle}加载失败，请稍后重试"
            } finally {
                playlistsLoading.value = false
            }
        }
    }

    fun ensureLoadedAround(index: Int) {
        val list = playlists.value
        val current = list.getOrNull(index) ?: return
        loadPlaylistTracks(current.id, forceRefresh = false)
        list.getOrNull(index + 1)?.let { loadPlaylistTracks(it.id, forceRefresh = false) }
        list.getOrNull(index - 1)?.let { loadPlaylistTracks(it.id, forceRefresh = false) }
    }

    fun reloadPlaylistTracks(playlistId: Long) {
        loadPlaylistTracks(playlistId, forceRefresh = true)
    }

    /** Pull-to-refresh reloads both the recommended playlist shelf and the active playlist's tracks without collapsing the glass song card. */
    fun pullRefresh(currentPlaylistId: Long?) {
        if (pullRefreshing.value || playlistsLoading.value || batchBusy.value) return
        pullRefreshing.value = true
        playlistsError.value = null
        viewModelScope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                try {
                    when (kind) {
                        RECOMMENDED_KIND_RADAR -> neteaseAccountRepository.loadRadarPlaylists(forceRefresh = true)
                        RECOMMENDED_KIND_KUGOU -> platformDiscoveryRepository.loadKugouRecommendedPlaylists(forceRefresh = true)
                        RECOMMENDED_KIND_QQ -> platformDiscoveryRepository.loadQqRecommendedPlaylists(forceRefresh = true)
                        else -> neteaseAccountRepository.loadRecommendedPlaylists(forceRefresh = true)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (playlists.value.isEmpty()) {
                        playlistsError.value = error.message ?: "${screenTitle}加载失败，请稍后重试"
                    } else {
                        AppNoticeCenter.post(error.message ?: "${screenTitle}刷新失败，请稍后重试", failure = true)
                    }
                }
                val latest = playlists.value
                val targetId = currentPlaylistId?.takeIf { id -> latest.any { it.id == id } }
                    ?: latest.firstOrNull()?.id
                if (targetId != null) {
                    fetchPlaylistTracks(
                        playlistId = targetId,
                        forceRefresh = true,
                        preserveLoadedOnFailure = true,
                    )
                }
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                if (elapsed < 320L) delay(320L - elapsed)
            } finally {
                pullRefreshing.value = false
            }
        }
    }

    private fun loadPlaylistTracks(playlistId: Long, forceRefresh: Boolean) {
        val existing = tracksByPlaylistId.value[playlistId]
        if (!forceRefresh && (existing is RecommendedTracksState.Loaded || playlistId in inFlightLoads)) return
        if (playlistId in inFlightLoads) return
        viewModelScope.launch {
            fetchPlaylistTracks(
                playlistId = playlistId,
                forceRefresh = forceRefresh,
                preserveLoadedOnFailure = existing is RecommendedTracksState.Loaded,
            )
        }
    }

    private suspend fun fetchPlaylistTracks(
        playlistId: Long,
        forceRefresh: Boolean,
        preserveLoadedOnFailure: Boolean,
    ) {
        val existing = tracksByPlaylistId.value[playlistId]
        if (!forceRefresh && existing is RecommendedTracksState.Loaded) return
        if (playlistId in inFlightLoads) return
        inFlightLoads += playlistId
        // Keep already-loaded songs visible during refresh so the liquid-glass song card never collapses or flashes.
        if (existing !is RecommendedTracksState.Loaded) {
            tracksByPlaylistId.update { it + (playlistId to RecommendedTracksState.Loading) }
        }
        try {
            val songs = when (source) {
                MusicSource.KUGOU -> kugouCatalogProvider.publicPlaylist(playlistId.toString()).second
                MusicSource.QQ -> {
                    val discovered = runCatching {
                        platformDiscoveryRepository.loadQqRecommendedPlaylistSongs(playlistId)
                    }.getOrDefault(emptyList())
                    discovered.ifEmpty {
                        qqCatalogProvider.publicPlaylist(playlistId.toString()).second
                    }
                }
                else -> {
                    val loggedIn = neteaseAccountRepository.session.first() != null
                    if (loggedIn) {
                        try {
                            neteaseAccountRepository.loadPlaylistSongs(playlistId, forceRefresh = forceRefresh).second
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            neteaseCatalogProvider.publicPlaylist(playlistId.toString()).second
                        }
                    } else {
                        neteaseCatalogProvider.publicPlaylist(playlistId.toString()).second
                    }
                }
            }
            tracksByPlaylistId.update { it + (playlistId to RecommendedTracksState.Loaded(songs)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val message = error.message ?: "歌单歌曲加载失败，请重试"
            if (preserveLoadedOnFailure && existing is RecommendedTracksState.Loaded) {
                AppNoticeCenter.post(message, failure = true)
            } else {
                tracksByPlaylistId.update { it + (playlistId to RecommendedTracksState.Failed(message)) }
            }
        } finally {
            inFlightLoads -= playlistId
        }
    }

    fun isSongFavorite(song: Song): Boolean? {
        val owner = accountId.value ?: return null
        return when (source) {
            MusicSource.NETEASE -> {
                val id = song.neteaseServiceId() ?: return null
                neteaseAccountRepository.cachedLiked(id, owner)
            }
            else -> platformAccountRepository.cachedLiked(song)
        }
    }

    fun playAll(playlist: NeteaseRecommendedPlaylist, songs: List<Song>, onStarted: () -> Unit) {
        val startIndex = collectionPlaybackStartIndex(songs.size, playerController.playMode.value) ?: return
        playSong(playlist, songs, startIndex, onStarted)
    }

    fun playSong(
        playlist: NeteaseRecommendedPlaylist,
        songs: List<Song>,
        index: Int,
        onStarted: () -> Unit,
    ) {
        if (resolvingSongKey.value != null || batchBusy.value) return
        val target = songs.getOrNull(index) ?: return
        val guard = playerController.captureHistoryPlaybackGuard()
        resolvingSongKey.value = target.stableKey
        viewModelScope.launch {
            try {
                playerController.warmTrackForPlayback(target)
                val resolution = remoteMusicRepository.resolvePlayback(target)
                if (!playerController.isHistoryPlaybackGuardCurrent(guard)) return@launch
                val key = "${source.name}:${playlist.id}"
                val playable = resolution.song
                if (playable == null) {
                    if (playerController.playAfterUnavailable(
                            songs, index, resolution, playlist.name,
                            playlistKey = key, playlistArtworkUrl = playlist.coverUrl,
                        )
                    ) {
                        onStarted()
                    } else {
                        AppNoticeCenter.post(resolution.message ?: "当前歌曲暂时无法播放", failure = true)
                    }
                    return@launch
                }
                if (playerController.playOnlineQueue(
                        songs = songs,
                        startIndex = index,
                        playableCurrent = playable,
                        source = playlist.name,
                        playlistKey = key,
                        playlistArtworkUrl = playlist.coverUrl,
                    )
                ) {
                    resolution.message?.let { AppNoticeCenter.post(it) }
                    onStarted()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.post(error.message ?: "播放失败，请稍后重试", failure = true)
            } finally {
                if (resolvingSongKey.value == target.stableKey) resolvingSongKey.value = null
            }
        }
    }

    fun playNext(song: Song) {
        if (resolvingSongKey.value != null || batchBusy.value) return
        val guard = playerController.captureHistoryPlaybackGuard()
        resolvingSongKey.value = song.stableKey
        viewModelScope.launch {
            try {
                playerController.warmTrackForPlayback(song)
                val resolution = remoteMusicRepository.resolvePlayback(song)
                if (!playerController.isHistoryPlaybackGuardCurrent(guard)) return@launch
                val playable = resolution.song
                if (playable == null) {
                    AppNoticeCenter.post(resolution.message ?: "当前歌曲暂时无法播放", failure = true)
                    return@launch
                }
                playerController.playNext(playable)
                AppNoticeCenter.post("《${song.title}》已设为下一首")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.post(error.message ?: "设为下一首失败", failure = true)
            } finally {
                if (resolvingSongKey.value == song.stableKey) resolvingSongKey.value = null
            }
        }
    }

    fun playNextBatch(selected: List<Song>, onCompleted: () -> Unit) {
        if (batchBusy.value || resolvingSongKey.value != null) return
        val tracks = selected.distinctBy(Song::platformRowKey)
        if (tracks.isEmpty()) return
        val guard = playerController.captureHistoryPlaybackGuard()
        batchBusy.value = true
        viewModelScope.launch {
            val ready = mutableListOf<Song>()
            try {
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    val res = try {
                        remoteMusicRepository.resolvePlayback(song)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    res?.song?.let { ready += it }
                }
                currentCoroutineContext().ensureActive()
                if (!playerController.isHistoryPlaybackGuardCurrent(guard)) return@launch
                if (ready.isNotEmpty()) {
                    playerController.playNextBatch(ready)
                    AppNoticeCenter.post("已将 ${ready.size} 首歌曲设为下一首")
                    if (ready.size == tracks.size) onCompleted()
                } else {
                    AppNoticeCenter.post("所选歌曲暂时无法播放", failure = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppNoticeCenter.post("批量加入下一首失败", failure = true)
            } finally {
                batchBusy.value = false
            }
        }
    }

    fun toggleFavorite(song: Song, displayedLiked: Boolean?) {
        val owner = accountId.value
        if (owner == null) {
            AppNoticeCenter.post("请先登录${source.displayName}账号", failure = true)
            return
        }
        if (resolvingSongKey.value != null || batchBusy.value) return
        resolvingSongKey.value = song.stableKey
        viewModelScope.launch {
            try {
                val desired = displayedLiked != true
                when (source) {
                    MusicSource.NETEASE -> {
                        val songId = song.neteaseServiceId() ?: return@launch
                        neteaseAccountRepository.setSongLiked(songId, desired, expectedOwner = owner)
                        AppNoticeCenter.post(if (desired) "已添加到网易云我喜欢" else "已从网易云我喜欢移除")
                    }
                    else -> {
                        val next = platformAccountRepository.toggleFavoriteFromUi(
                            song = song,
                            expectedOwner = owner,
                            displayedLiked = displayedLiked,
                        )
                        AppNoticeCenter.post(if (next) "已添加到${source.displayName}我喜欢" else "已从${source.displayName}我喜欢移除")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.post(error.message ?: "红心操作失败", failure = true)
            } finally {
                if (resolvingSongKey.value == song.stableKey) resolvingSongKey.value = null
            }
        }
    }

    fun toggleCollectPlaylist(playlist: NeteaseRecommendedPlaylist) {
        if (!canCollectPlaylist) return
        if (accountId.value == null) {
            AppNoticeCenter.post("请先登录${source.displayName}账号", failure = true)
            return
        }
        if (collectingPlaylistId.value != null) return
        val collect = playlist.id !in collectedPlaylistIds.value
        collectingPlaylistId.value = playlist.id
        viewModelScope.launch {
            try {
                when (source) {
                    MusicSource.NETEASE -> neteaseAccountRepository.setPlaylistCollected(playlist.id, collect)
                    else -> platformAccountRepository.setPlaylistCollected(source, playlist.id.toString(), collect)
                }
                AppNoticeCenter.post(
                    if (collect) "已收藏歌单《${playlist.name}》" else "已取消收藏歌单《${playlist.name}》",
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.post(
                    error.message ?: if (collect) "收藏歌单失败" else "取消收藏歌单失败",
                    failure = true,
                )
            } finally {
                if (collectingPlaylistId.value == playlist.id) collectingPlaylistId.value = null
            }
        }
    }

    fun loadWritablePlaylists(forceRefresh: Boolean = false) {
        val owner = accountId.value
        if (owner == null) {
            AppNoticeCenter.post("请先登录${source.displayName}账号", failure = true)
            return
        }
        val request = ++writableRequest
        writableJob?.cancel()
        writablePlaylistsLoading.value = true
        writablePlaylistsError.value = null
        writableJob = viewModelScope.launch {
            try {
                val loaded = when (source) {
                    MusicSource.NETEASE -> neteaseAccountRepository.loadPlaylists(forceRefresh = forceRefresh)
                        .filter { it.owned }
                        .map { row ->
                            PlatformPlaylist(
                                source = MusicSource.NETEASE,
                                id = row.id.toString(),
                                name = row.name,
                                artworkUrl = row.coverUrl,
                                trackCount = row.trackCount,
                                owned = row.owned,
                                writable = row.owned,
                                favorite = row.favorite,
                                creatorName = row.creatorName,
                            )
                        }
                    else -> platformAccountRepository.loadPlaylists(source, forceRefresh = forceRefresh)
                        .filter { it.writable }
                }
                if (request == writableRequest && accountId.value == owner) {
                    writablePlaylists.value = loaded
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (request == writableRequest && accountId.value == owner) {
                    writablePlaylistsError.value = error.message ?: "加载可写入歌单失败"
                }
            } finally {
                if (request == writableRequest) {
                    writablePlaylistsLoading.value = false
                }
            }
        }
    }

    fun addSongsToPlaylist(target: PlatformPlaylist, songs: List<Song>, onCompleted: () -> Unit = {}) {
        val owner = accountId.value ?: return
        val tracks = songs.distinctBy(Song::platformRowKey)
        if (tracks.isEmpty() || batchBusy.value) return
        batchBusy.value = true
        viewModelScope.launch {
            var done = 0
            try {
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    when (source) {
                        MusicSource.NETEASE -> {
                            val playlistId = target.id.toLongOrNull() ?: continue
                            val songId = song.neteaseServiceId() ?: continue
                            try {
                                neteaseAccountRepository.addSongToPlaylist(playlistId, songId, expectedOwner = owner)
                                done++
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                            }
                        }
                        else -> {
                            try {
                                platformAccountRepository.addToPlaylist(target, song, expectedOwner = owner)
                                done++
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
                if (done == tracks.size) {
                    AppNoticeCenter.post(
                        if (tracks.size == 1) "已加入《${target.name}》"
                        else "已收藏 $done 首歌曲到《${target.name}》",
                    )
                    onCompleted()
                } else {
                    AppNoticeCenter.post("已收藏 $done/${tracks.size} 首歌曲", failure = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                batchBusy.value = false
            }
        }
    }
}

private const val REC_ITEM_CAROUSEL = "rec_carousel"
private const val REC_ITEM_ACTION_BAR = "rec_action_bar"
private const val REC_ITEM_SONGS_STATUS = "rec_songs_status"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecommendedPlaylistsScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    fallbackGlassColor: Color = Color(0xFF33573E),
    bottomMiniPlayerPadding: Dp = 96.dp,
    viewModel: RecommendedPlaylistsViewModel = hiltViewModel(),
) {
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    val pullRefreshing by viewModel.pullRefreshing.collectAsStateWithLifecycle()
    val playlistsError by viewModel.playlistsError.collectAsStateWithLifecycle()
    val tracksMap by viewModel.tracksByPlaylistId.collectAsStateWithLifecycle()
    val resolvingSongKey by viewModel.resolvingSongKey.collectAsStateWithLifecycle()
    val collectingPlaylistId by viewModel.collectingPlaylistId.collectAsStateWithLifecycle()
    val batchBusy by viewModel.batchBusy.collectAsStateWithLifecycle()
    val collectedIds by viewModel.collectedPlaylistIds.collectAsStateWithLifecycle()
    val accountId by viewModel.accountId.collectAsStateWithLifecycle()
    val favoriteRevision by viewModel.favoriteRevision.collectAsStateWithLifecycle()
    val writablePlaylists by viewModel.writablePlaylists.collectAsStateWithLifecycle()
    val writableLoading by viewModel.writablePlaylistsLoading.collectAsStateWithLifecycle()
    val writableError by viewModel.writablePlaylistsError.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val motion = LocalSongMotion.current
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current

    val safeInitialPage = remember(playlists.size, viewModel.initialIndex) {
        if (playlists.isEmpty()) 0 else viewModel.initialIndex.coerceIn(0, playlists.lastIndex)
    }
    val pagerState = rememberPagerState(
        initialPage = safeInitialPage,
        pageCount = { playlists.size.coerceAtLeast(1) },
    )
    var initializedToStart by remember { mutableStateOf(false) }
    LaunchedEffect(playlists.size) {
        if (!initializedToStart && playlists.isNotEmpty()) {
            val target = viewModel.initialIndex.coerceIn(0, playlists.lastIndex)
            if (pagerState.currentPage != target) pagerState.scrollToPage(target)
            initializedToStart = true
        }
    }

    val currentPage = pagerState.currentPage.coerceIn(0, (playlists.size - 1).coerceAtLeast(0))
    val selectedPlaylist = playlists.getOrNull(currentPage)
    val selectedCoverUri = remember(selectedPlaylist?.coverUrl) {
        selectedPlaylist?.coverUrl?.takeIf(String::isNotBlank)?.let(Uri::parse)
    }

    var lastBatchSignature by remember { mutableStateOf<String?>(null) }
    val batchSignature = remember(playlists) { playlists.joinToString(",") { it.id.toString() } }
    LaunchedEffect(batchSignature) {
        if (playlists.isEmpty()) return@LaunchedEffect
        val previous = lastBatchSignature
        lastBatchSignature = batchSignature
        if (previous != null && previous != batchSignature) {
            if (pagerState.currentPage != 0) {
                pagerState.scrollToPage(0)
            }
            viewModel.ensureLoadedAround(0)
        }
    }

    val listState = rememberLazyListState()
    var lastHapticPage by remember { mutableStateOf(-1) }
    LaunchedEffect(pagerState, playlists.size) {
        if (playlists.isEmpty()) return@LaunchedEffect
        snapshotFlow { pagerState.currentPage.coerceIn(0, playlists.lastIndex) }
            .distinctUntilChanged()
            .collect { page ->
                if (lastHapticPage >= 0 && lastHapticPage != page) {
                    if (!view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
                lastHapticPage = page
                viewModel.ensureLoadedAround(page)
            }
    }

    // Atomically prepare (barColor, diffuseBitmap) for current + adjacent covers so switching playlists
    // crossfades smoothly without 1-frame bitmap snaps or double-jump color flashes.
    val preparedAtmospheres = remember { mutableStateMapOf<String, Pair<Color, Bitmap?>>() }
    var activeBarColor by remember { mutableStateOf(fallbackGlassColor) }
    var activeDiffuse by remember { mutableStateOf<Bitmap?>(null) }
    val appContext = context.applicationContext
    LaunchedEffect(currentPage, playlists) {
        val currentUrl = playlists.getOrNull(currentPage)?.coverUrl?.takeIf(String::isNotBlank)
        if (currentUrl != null) {
            val cached = preparedAtmospheres[currentUrl]
            if (cached != null && cached.second?.isRecycled != true) {
                activeBarColor = cached.first
                activeDiffuse = cached.second
            } else {
                val uri = Uri.parse(currentUrl)
                val prepared = withContext(Dispatchers.IO) {
                    try {
                        val tint = loadArtworkStageTint(appContext, uri)?.let { deriveBarColor(listOf(Color(it))) }
                            ?: fallbackGlassColor
                        val diffuse = loadArtworkDiffusionBitmap(appContext, uri)
                        tint to diffuse
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
                if (prepared != null) {
                    preparedAtmospheres[currentUrl] = prepared
                    if (preparedAtmospheres.size > 10) {
                        val keep = buildSet {
                            add(currentUrl)
                            playlists.getOrNull(currentPage + 1)?.coverUrl?.let(::add)
                            playlists.getOrNull(currentPage - 1)?.coverUrl?.let(::add)
                        }
                        preparedAtmospheres.keys.filter { it !in keep }.take(preparedAtmospheres.size - 8)
                            .forEach { preparedAtmospheres.remove(it) }
                    }
                    activeBarColor = prepared.first
                    activeDiffuse = prepared.second
                }
            }
        }
        // Gently pre-warm immediate neighbor atmospheres in background for instant 0ms crossfades.
        for (neighborIdx in listOf(currentPage + 1, currentPage - 1)) {
            val url = playlists.getOrNull(neighborIdx)?.coverUrl?.takeIf(String::isNotBlank) ?: continue
            if (preparedAtmospheres[url]?.second?.isRecycled == false) continue
            val uri = Uri.parse(url)
            val prewarmed = withContext(Dispatchers.IO) {
                try {
                    val tint = loadArtworkStageTint(appContext, uri)?.let { deriveBarColor(listOf(Color(it))) }
                        ?: fallbackGlassColor
                    val diffuse = loadArtworkDiffusionBitmap(appContext, uri)
                    tint to diffuse
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            if (prewarmed != null) preparedAtmospheres[url] = prewarmed
        }
    }

    val pullRefreshState = rememberLibraryPullRefreshState()
    val pullReadyHapticFired = remember { booleanArrayOf(false) }
    LaunchedEffect(pullRefreshState, pullRefreshing) {
        snapshotFlow {
            val fraction = pullRefreshState.distanceFraction
            when {
                !pullRefreshing && fraction >= 1f -> 1
                fraction < 0.65f -> -1
                else -> 0
            }
        }.distinctUntilChanged().collect { crossing ->
            if (crossing == 1 && !pullReadyHapticFired[0]) {
                pullReadyHapticFired[0] = true
                if (!view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            } else if (crossing == -1 && pullReadyHapticFired[0]) {
                pullReadyHapticFired[0] = false
            }
        }
    }

    val refreshDriver = rememberTopBarRefreshPullDriver(
        pullProgress = { pullRefreshState.distanceFraction },
        refreshing = pullRefreshing,
    )

    val palette = animateListeningCardPalette(
        remember(activeBarColor) { deriveAmbientCollectionPalette(activeBarColor) },
    )
    val active = selectedPlaylist
    val tracksState = active?.let { tracksMap[it.id] } ?: RecommendedTracksState.Loading
    val loadedSongs = (tracksState as? RecommendedTracksState.Loaded)?.songs.orEmpty()
    val visibleSongs = remember(loadedSongs) { loadedSongs.mapIndexed { idx, s -> idx to s } }
    val selection = rememberPlaylistBatchSelection(loadedSongs, resetKey = active?.id)
    var addTargetSongs by remember { mutableStateOf<Pair<List<Song>, Boolean>?>(null) }
    LaunchedEffect(accountId) { addTargetSongs = null }

    val playbackBinding = remember(active?.id) {
        active?.let { viewModel.playbackBinding(it.id) }
    }
    val playAllAction = {
        val current = active
        if (current != null && loadedSongs.isNotEmpty()) {
            viewModel.playAll(current, loadedSongs, onOpenPlayer)
        }
    }
    val playbackControls = playbackBinding?.let { binding ->
        rememberPlaylistPlaybackControls(
            binding = binding,
            songs = loadedSongs,
            list = listState,
            searchActive = false,
            onResume = { rowIndex, _ ->
                val current = active
                if (current != null && rowIndex in loadedSongs.indices) {
                    viewModel.playSong(current, loadedSongs, rowIndex, onStarted = {})
                }
            },
            onPlayAll = playAllAction,
            itemIndexOffset = 2,
        )
    }

    val songRowKeys = remember(active?.id, loadedSongs) {
        val pid = active?.id ?: 0L
        loadedSongs.mapIndexed { idx, song -> "rec_song:$pid:$idx:${song.stableKey}" }
    }
    val songGroupKeySet = remember(songRowKeys) {
        buildSet {
            add(REC_ITEM_SONGS_STATUS)
            addAll(songRowKeys)
        }
    }

    ProvideCoverAmbient(
        color = activeBarColor,
        enabled = true,
        artworkUri = selectedCoverUri,
    ) {
        GlassBackgroundSurface(
            allowHalfFilterSampling = true,
            modifier = Modifier
                .fillMaxSize()
                .testTag("recommended_playlists_screen"),
            background = Modifier
                .background(MaterialTheme.colorScheme.background)
                .crossfadingCoverAmbientPageBackground(coverAmbientHue(activeBarColor), activeDiffuse),
        ) {
            TintedGlassContent {
                val topBackdrop = LocalGlassBackgroundBackdrop.current
                val topDark = !LocalGlassDarkInk.current
                CompositionLocalProvider(LocalLiquidGlassColor provides palette.accent) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding(),
                    ) {
                        // Top bar: Left「推荐歌单」(PageTitleSize matching other pages, no back button),
                        //          Center playlist count (x / N), Right elastic glass Refresh button
                        ProvideSongChromePlaybackMaterial(
                            source = topBackdrop,
                            dark = topDark,
                            reducedMotion = !motion.spatialMotionEnabled,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                                    .padding(
                                        start = PageCardMetrics.HorizontalPadding,
                                        end = PageCardMetrics.HorizontalPadding - PageHeaderMetrics.ButtonSurfaceInset,
                                    ),
                            ) {
                                Text(
                                    text = viewModel.screenTitle,
                                    style = MaterialTheme.typography.headlineMedium.copy(
                                        fontSize = PageHeaderMetrics.PageTitleSize,
                                        lineHeight = PageHeaderMetrics.PageTitleLineHeight,
                                        fontWeight = PageHeaderMetrics.TitleWeight,
                                    ),
                                    color = ClearGlassInk,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .testTag("recommended_playlists_title"),
                                )

                                if (playlists.isNotEmpty()) {
                                    Text(
                                        text = "${currentPage + 1} / ${playlists.size}",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.Medium,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = ClearGlassInk.copy(alpha = 0.88f),
                                        maxLines = 1,
                                        modifier = Modifier
                                            .align(Alignment.Center)
                                            .testTag("recommended_playlists_center_badge"),
                                    )
                                }

                                val canRefresh = !pullRefreshing && !playlistsLoading && !selection.active &&
                                    !batchBusy && resolvingSongKey == null && collectingPlaylistId == null
                                GlassIconButton(
                                    onClick = {
                                        viewModel.pullRefresh(active?.id)
                                    },
                                    enabled = canRefresh,
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .size(PageHeaderMetrics.TouchSize)
                                        .graphicsLayer {
                                            val pose = refreshDriver.currentPose()
                                            translationY = pose.buttonTranslationYDp.dp.toPx()
                                            scaleX = pose.buttonScaleX
                                            scaleY = pose.buttonScaleY
                                        }
                                        .testTag("recommended_playlists_refresh"),
                                    elasticTap = true,
                                ) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        TopBarMorphGlass(Modifier.matchParentSize().padding(PageHeaderMetrics.ButtonSurfaceInset))
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = "刷新",
                                            tint = ClearGlassInk,
                                            modifier = Modifier
                                                .size(20.dp)
                                                .graphicsLayer {
                                                    val pose = refreshDriver.currentPose()
                                                    rotationZ = pose.iconRotationZ
                                                    scaleX = pose.iconScale
                                                    scaleY = pose.iconScale
                                                },
                                        )
                                    }
                                }
                            }
                        }

                        if (playlists.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (playlistsLoading) {
                                    CircularProgressIndicator(color = ClearGlassInk)
                                } else {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Text(
                                            text = playlistsError ?: "暂时没有可显示的${viewModel.screenTitle}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = ClearGlassSecondaryInk,
                                        )
                                        TextButton(onClick = { viewModel.refreshPlaylists(forceRefresh = true) }) {
                                            Text("重新加载", color = ClearGlassInk)
                                        }
                                    }
                                }
                            }
                        } else {
                            val canRefresh = !pullRefreshing && !playlistsLoading && !selection.active &&
                                !batchBusy && resolvingSongKey == null && collectingPlaylistId == null
                            val onPullRefresh = {
                                if (canRefresh) viewModel.pullRefresh(active?.id)
                            }
                            // Unified edge-bounce + pull-to-refresh viewport: BOTH RecommendedSongsGlassCarrier
                            // (the liquid-glass song list card) AND LazyColumn (carousel + title + action bar + songs)
                            // live inside the exact same translated & stretched layer so they move 1:1 together.
                            LibraryEdgeBounceViewport(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                enabled = true,
                            ) { nativeOverscrollEnabled ->
                                val childOverscrollFactory = LocalOverscrollFactory.current
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .testTag("recommended_pull_to_refresh")
                                        .pullToRefresh(
                                            isRefreshing = pullRefreshing,
                                            state = pullRefreshState,
                                            enabled = canRefresh,
                                            onRefresh = onPullRefresh,
                                        )
                                        .semantics {
                                            if (canRefresh) {
                                                customActions = listOf(
                                                    CustomAccessibilityAction("刷新${viewModel.screenTitle}") {
                                                        onPullRefresh()
                                                        true
                                                    },
                                                )
                                            }
                                        },
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer {
                                                if (motion.spatialMotionEnabled) {
                                                    translationY = libraryPullListOffset(pullRefreshState.distanceFraction).dp.toPx()
                                                }
                                            },
                                    ) {
                                        // Dynamic glass backdrop spanning strictly the songs section (grows/shrinks to exact track count)
                                        RecommendedSongsGlassCarrier(
                                            state = listState,
                                            songGroupKeys = songGroupKeySet,
                                            palette = palette,
                                            modifier = Modifier.matchParentSize(),
                                        )

                                        CompositionLocalProvider(
                                            LocalOverscrollFactory provides if (nativeOverscrollEnabled) childOverscrollFactory else null,
                                        ) {
                                            LazyColumn(
                                                state = listState,
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .testTag("recommended_playlist_scroll"),
                                                contentPadding = PaddingValues(
                                                    top = 6.dp,
                                                    bottom = bottomMiniPlayerPadding + 28.dp,
                                                ),
                                            ) {
                                                // 1. Upper horizontal swipeable playlist carousel + title/subtitle
                                                item(key = REC_ITEM_CAROUSEL, contentType = "rec_carousel") {
                                                    Column(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalAlignment = Alignment.CenterHorizontally,
                                                    ) {
                                                        CompositionLocalProvider(LocalOverscrollFactory provides childOverscrollFactory) {
                                                            HorizontalPager(
                                                state = pagerState,
                                                contentPadding = PaddingValues(horizontal = 82.dp),
                                                pageSpacing = 14.dp,
                                                beyondViewportPageCount = 1,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .testTag("recommended_playlists_pager"),
                                            ) { page ->
                                                val item = playlists.getOrNull(page) ?: return@HorizontalPager
                                                val coverUri = remember(item.coverUrl) {
                                                    item.coverUrl.takeIf(String::isNotBlank)?.let(Uri::parse)
                                                }
                                                val cardShape = remember { RoundedCornerShape(22.dp) }
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .aspectRatio(1f)
                                                        .graphicsLayer {
                                                            val pageOffset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                                                                .absoluteValue.coerceIn(0f, 1f)
                                                            val cardScale = lerp(1f, 0.87f, pageOffset)
                                                            scaleX = cardScale
                                                            scaleY = cardScale
                                                            alpha = lerp(1f, 0.58f, pageOffset)
                                                            translationY = lerp(0f, 10f, pageOffset).dp.toPx()
                                                        }
                                                        .clip(cardShape)
                                                        .border(
                                                            width = 0.9.dp,
                                                            color = Color.White.copy(alpha = 0.34f),
                                                            shape = cardShape,
                                                        )
                                                        .testTag("recommended_playlist_card_$page"),
                                                ) {
                                                    ArtworkImage(
                                                        uri = coverUri,
                                                        modifier = Modifier.fillMaxSize(),
                                                        cornerRadius = 0.dp,
                                                        fallbackSeed = "netease_rec:${item.id}",
                                                    )
                                                    if (item.playCount > 0L) {
                                                        Box(
                                                            modifier = Modifier
                                                                .align(Alignment.TopEnd)
                                                                .padding(10.dp)
                                                                .clip(CircleShape)
                                                                .background(Color.Black.copy(alpha = 0.46f))
                                                                .border(0.6.dp, Color.White.copy(alpha = 0.24f), CircleShape)
                                                                .padding(horizontal = 8.dp, vertical = 3.dp),
                                                        ) {
                                                            Text(
                                                                text = formatRecommendedPlayCount(item.playCount),
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = Color.White.copy(alpha = 0.94f),
                                                                maxLines = 1,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                                        }

                                            if (playlists.size > 1) {
                                                val maxDots = playlists.size.coerceAtMost(9)
                                                val windowStart = when {
                                                    playlists.size <= maxDots -> 0
                                                    currentPage <= maxDots / 2 -> 0
                                                    currentPage >= playlists.size - (maxDots - maxDots / 2) -> playlists.size - maxDots
                                                    else -> currentPage - maxDots / 2
                                                }
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(top = 12.dp, bottom = 8.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    for (slot in 0 until maxDots) {
                                                        val idx = windowStart + slot
                                                        val selected = idx == currentPage
                                                        val w by animateDpAsState(
                                                            targetValue = if (selected) 20.dp else 5.dp,
                                                            animationSpec = motion.spatialSpring(dampingRatio = 0.65f, stiffness = 520f),
                                                            label = "recDetailDotW",
                                                        )
                                                        val c by animateColorAsState(
                                                            targetValue = if (selected) ClearGlassInk.copy(alpha = 0.92f)
                                                            else ClearGlassInk.copy(alpha = 0.30f),
                                                            animationSpec = motion.color(),
                                                            label = "recDetailDotC",
                                                        )
                                                        Box(
                                                            Modifier
                                                                .width(w)
                                                                .height(4.dp)
                                                                .clip(CircleShape)
                                                                .background(c),
                                                        )
                                                    }
                                                }
                                            } else {
                                                Spacer(Modifier.height(10.dp))
                                            }

                                            active?.let { current ->
                                                // Fixed single-line marquee title so switching playlists never causes layout jump
                                                androidx.compose.runtime.key(current.id) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .height(34.dp)
                                                            .padding(horizontal = PageCardMetrics.HorizontalPadding),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            text = current.name,
                                                            modifier = Modifier.songMetadataMarquee(),
                                                            style = playlistHeroTitleStyle(),
                                                            textAlign = TextAlign.Center,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                            overflow = TextOverflow.Clip,
                                                        )
                                                    }
                                                }
                                                // Fixed-height source mark + creator row matching PlaylistDetailHero
                                                val creatorOrReason = current.creatorName
                                                    .ifBlank { current.copywriter }
                                                    .ifBlank { viewModel.source.displayName }
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(26.dp)
                                                        .padding(horizontal = PageCardMetrics.HorizontalPadding),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                                ) {
                                                    CatalogCollectionSourceMark(
                                                        source = viewModel.source,
                                                        modifier = Modifier.testTag("recommended_playlist_source_mark"),
                                                    )
                                                    Text(
                                                        text = creatorOrReason,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    // 2. Action Bar: Play All (left) + Merged [Heart Collect | Multi-Select] Liquid-Glass Capsule (right)
                                    //    with continuous metaball liquid-glass split/merge morph into batch multi-select mode!
                                    item(key = REC_ITEM_ACTION_BAR, contentType = "rec_action_bar") {
                                        val current = active ?: playlists.first()
                                        val countLabel = when {
                                            loadedSongs.isNotEmpty() -> "${loadedSongs.size} 首"
                                            current.trackCount > 0 -> "${current.trackCount} 首"
                                            else -> "加载中"
                                        }
                                        val collected = current.id in collectedIds
                                        val collecting = collectingPlaylistId == current.id
                                        val operationBusy = batchBusy || resolvingSongKey != null || collecting

                                        PlaylistBatchBar(
                                            selection = selection,
                                            visibleSongs = visibleSongs,
                                            countLabel = countLabel,
                                            canPlay = loadedSongs.isNotEmpty() && !operationBusy,
                                            onPlayAll = playAllAction,
                                            busy = operationBusy,
                                            canRemove = false,
                                            onPlayNext = {
                                                viewModel.playNextBatch(selection.selectedSongs(loadedSongs), selection::finish)
                                            },
                                            onCollect = {
                                                val picked = selection.selectedSongs(loadedSongs)
                                                if (picked.isNotEmpty()) {
                                                    addTargetSongs = picked to true
                                                    viewModel.loadWritablePlaylists(forceRefresh = false)
                                                }
                                            },
                                            canCollect = accountId != null,
                                            playback = playbackControls,
                                            restingLeadingAction = if (accountId != null && viewModel.canCollectPlaylist) {
                                                { slotEnabled ->
                                                    if (collecting) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(16.dp),
                                                            strokeWidth = 2.dp,
                                                            color = SoftLiquidPearlWhite,
                                                        )
                                                    } else {
                                                        SoftLiquidFavoriteButton(
                                                            songKey = "rec_playlist:${current.id}",
                                                            isFavorite = collected,
                                                            enabled = slotEnabled && !operationBusy,
                                                            idleTint = SoftLiquidPearlWhite,
                                                            onToggleFavorite = { viewModel.toggleCollectPlaylist(current) },
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .testTag("recommended_playlist_collect_heart"),
                                                            iconModifier = Modifier.size(21.dp),
                                                        )
                                                    }
                                                }
                                            } else null,
                                        )
                                    }

                                    // 3. Songs list inside the dynamic self-sizing glass card
                                    when (tracksState) {
                                        RecommendedTracksState.Loading -> {
                                            item(key = REC_ITEM_SONGS_STATUS, contentType = "rec_status") {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = PageCardMetrics.HorizontalPadding)
                                                        .height(140.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(28.dp),
                                                        strokeWidth = 2.4.dp,
                                                        color = ClearGlassInk,
                                                    )
                                                }
                                            }
                                        }
                                        is RecommendedTracksState.Failed -> {
                                            item(key = REC_ITEM_SONGS_STATUS, contentType = "rec_status") {
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = PageCardMetrics.HorizontalPadding)
                                                        .padding(vertical = 32.dp, horizontal = 20.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Text(
                                                        text = tracksState.message,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = ClearGlassSecondaryInk,
                                                    )
                                                    active?.let { current ->
                                                        TextButton(onClick = { viewModel.reloadPlaylistTracks(current.id) }) {
                                                            Text("重新加载", color = ClearGlassInk)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        is RecommendedTracksState.Loaded -> {
                                            if (tracksState.songs.isEmpty()) {
                                                item(key = REC_ITEM_SONGS_STATUS, contentType = "rec_status") {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = PageCardMetrics.HorizontalPadding)
                                                            .height(120.dp),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            text = "该歌单暂无可播放歌曲",
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            color = ClearGlassSecondaryInk,
                                                        )
                                                    }
                                                }
                                            } else {
                                                val currentPlaylist = active ?: playlists.first()
                                                itemsIndexed(
                                                    items = tracksState.songs,
                                                    key = { idx, _ -> songRowKeys[idx] },
                                                    contentType = { _, _ -> "playlist_song" },
                                                ) { idx, song ->
                                                    val favoriteState = remember(song.id, favoriteRevision, accountId) {
                                                        viewModel.isSongFavorite(song)
                                                    }
                                                    val topPad = if (idx == 0) 6.dp else 0.dp
                                                    val bottomPad = if (idx == tracksState.songs.lastIndex) 6.dp else 0.dp
                                                    Column(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = PageCardMetrics.HorizontalPadding)
                                                            .padding(top = topPad, bottom = bottomPad),
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .then(playbackControls?.highlight(idx) ?: Modifier),
                                                        ) {
                                                            PlaylistSelectableSongRow(
                                                                selection = selection,
                                                                index = idx,
                                                                song = song,
                                                                enabled = !batchBusy && resolvingSongKey == null,
                                                            ) {
                                                                AccountPlaylistSongRow(
                                                                    song = song,
                                                                    isFavorite = favoriteState == true,
                                                                    favoriteStatusKnown = favoriteState != null,
                                                                    busy = resolvingSongKey == song.stableKey,
                                                                    selectionMode = selection.active,
                                                                    canRemoveFromCurrent = false,
                                                                    canStartPlayback = {
                                                                        !selection.active && !batchBusy && resolvingSongKey == null
                                                                    },
                                                                    onPlay = {
                                                                        viewModel.playSong(
                                                                            currentPlaylist,
                                                                            tracksState.songs,
                                                                            idx,
                                                                            onOpenPlayer,
                                                                        )
                                                                    },
                                                                    onPlayNext = { viewModel.playNext(song) },
                                                                    onToggleFavorite = { viewModel.toggleFavorite(song, favoriteState) },
                                                                    onAddToPlaylist = {
                                                                        addTargetSongs = listOf(song) to false
                                                                        viewModel.loadWritablePlaylists(forceRefresh = false)
                                                                    },
                                                                    onRemoveFromCurrent = {},
                                                                    isCurrentTrack = playbackControls?.isCurrentRow(idx) == true,
                                                                    isPlaying = playbackControls?.playing == true,
                                                                    playbackPhase = { playbackControls?.playbackPhase() ?: 0f },
                                                                )
                                                            }
                                                        }
                                                        if (idx < tracksState.songs.lastIndex) {
                                                            PlaylistSongDivider(palette = palette, contentStartPadding = 80.dp)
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
                    }
                }
            }
        }
    }

    addTargetSongs?.let { (pickedSongs, isBatch) ->
        val first = pickedSongs.firstOrNull()
        if (first != null) {
            PlatformAddToPlaylistDialog(
                source = viewModel.source,
                playlists = writablePlaylists,
                loading = writableLoading,
                errorMessage = writableError,
                onAddTo = { target ->
                    addTargetSongs = null
                    viewModel.addSongsToPlaylist(target, pickedSongs) {
                        if (isBatch) selection.finish()
                    }
                },
                onRefresh = { viewModel.loadWritablePlaylists(forceRefresh = true) },
                onDismiss = { addTargetSongs = null },
                song = first.takeUnless { isBatch },
                expectedOwner = accountId,
                glassColor = activeBarColor,
            )
        }
    }
}

private data class RecommendedGlassBounds(val top: Float, val bottom: Float)

/**
 * 自适应长度的实时液态玻璃曲目卡片背景：
 * 参照音乐库 UnifiedPlaylistGlassGroup，仅覆盖当前可见曲目区并随真实曲目总长度自然延展，
 * 滑至最底首歌曲即平滑呈现卡片圆角底边，兼顾任意长度歌单与虚拟化 120Hz 滚动性能。
 */
@Composable
private fun RecommendedSongsGlassCarrier(
    state: LazyListState,
    songGroupKeys: Set<String>,
    palette: ListeningCardPalette,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val parameters = LocalGlassConfiguration.current?.effective(LocalGlassComponent.current)
    val edgeMargin = with(density) {
        (2f * (parameters?.cornerRadiusDp ?: 24f) + (parameters?.edgeDepthDp ?: 20f) + 2f).dp.toPx()
    }
    val boundsState = remember(state, songGroupKeys, edgeMargin) {
        derivedStateOf {
            val layout = state.layoutInfo
            val visible = layout.visibleItemsInfo.filter { it.key in songGroupKeys }
            if (visible.isEmpty() || layout.viewportSize.height <= 0) {
                null
            } else {
                val origin = layout.viewportStartOffset
                val firstSongIndex = 2 // 0=carousel, 1=action_bar, 2+=songs
                val top = visible.firstOrNull { it.index == firstSongIndex }
                    ?.let { (it.offset - origin).toFloat() }
                    ?: -edgeMargin
                val bottom = visible.firstOrNull { it.index == layout.totalItemsCount - 1 }
                    ?.let { (it.offset + it.size - origin).toFloat() }
                    ?: (layout.viewportSize.height + edgeMargin)
                RecommendedGlassBounds(
                    top = top.coerceAtLeast(-edgeMargin),
                    bottom = bottom.coerceAtMost(layout.viewportSize.height + edgeMargin),
                ).takeIf { it.bottom > it.top }
            }
        }
    }
    val hasBounds by remember(boundsState) { derivedStateOf { boundsState.value != null } }
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer {
                clip = true
                val width = size.width
                val height = size.height
                val bounded = width.isFinite() && height.isFinite() &&
                    width > 0f && height > 0f && width <= 4096f && height <= 4096f &&
                    kotlin.math.ceil(width.toDouble()).toLong() *
                    kotlin.math.ceil(height.toDouble()).toLong() * 4L <= 20L * 1024L * 1024L
                compositingStrategy = if (android.os.Build.VERSION.SDK_INT >= 33 && bounded) {
                    CompositingStrategy.Offscreen
                } else {
                    CompositingStrategy.Auto
                }
            },
    ) {
        if (hasBounds) {
            val inheritedRasterScale = LocalDemoGlassRasterScale.current
            CompositionLocalProvider(
                LocalDemoGlassBackgroundCoverage provides true,
                LocalDemoGlassRasterScale provides if (inheritedRasterScale == .75f) .5f else inheritedRasterScale,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PageCardMetrics.HorizontalPadding)
                        .layout { measurable, constraints ->
                            val rect = boundsState.value
                            val h = rect?.let { (it.bottom - it.top).roundToInt().coerceAtLeast(0) } ?: 0
                            val y = rect?.top?.roundToInt() ?: 0
                            val placeable = measurable.measure(
                                constraints.copy(minHeight = h, maxHeight = h),
                            )
                            layout(placeable.width, h.coerceIn(constraints.minHeight, constraints.maxHeight)) {
                                placeable.place(0, y)
                            }
                        }
                        .tintedGlassCard(
                            colors = playlistDetailGlassColors(palette),
                            accent = palette.accent,
                            shape = RoundedCornerShape(24.dp),
                            role = GlassRenderRole.CONTENT,
                        )
                        .testTag("recommended_playlist_songs_card"),
                )
            }
        }
    }
}
