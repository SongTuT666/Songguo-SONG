package com.songguomusic.app.ui.screens.home

import android.annotation.SuppressLint
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.plugins.PluginHomeCard
import com.songguomusic.app.data.prefs.MineLayoutRepository
import com.songguomusic.app.data.prefs.HomeModule
import com.songguomusic.app.data.prefs.DailyHeartRepository
import com.songguomusic.app.data.prefs.PlaybackSessionRepository
import com.songguomusic.app.data.prefs.RecentSession
import com.songguomusic.app.data.prefs.recentQueueSourceKey
import com.songguomusic.app.data.prefs.RecommendationLayoutRepository
import com.songguomusic.app.data.prefs.RecommendationProvider
import com.songguomusic.app.data.remote.BodianDiscoveryMode
import com.songguomusic.app.data.remote.BODIAN_MODE_PLAYLIST_PREFIX
import com.songguomusic.app.data.remote.KugouBrushMode
import com.songguomusic.app.data.remote.KugouBrushScene
import com.songguomusic.app.data.remote.KugouBrushSelection
import com.songguomusic.app.data.remote.KUGOU_BRUSH_PLAYLIST_PREFIX
import com.songguomusic.app.data.remote.KUGOU_GUESS_LIKE_PLAYLIST_KEY
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.NeteaseRecommendedPlaylist
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformDiscoveryRepository
import com.songguomusic.app.data.remote.QqBrushOption
import com.songguomusic.app.data.remote.QqBrushSelection
import com.songguomusic.app.data.remote.QQ_BRUSH_PLAYLIST_PREFIX
import com.songguomusic.app.data.remote.QQ_GUESS_LIKE_PLAYLIST_KEY
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.DailyRecommendationRefresh
import com.songguomusic.app.data.remote.NeteaseRecommendationRefresh
import com.songguomusic.app.data.remote.RecommendationPreview
import com.songguomusic.app.data.remote.PrivateRadarPreview
import com.songguomusic.app.data.local.canResolveLocalSongIds
import com.songguomusic.app.data.local.RestoredPlaybackQueue
import com.songguomusic.app.data.local.resolveSavedPlaybackQueue
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.PlayNextQueueIdentities
import com.songguomusic.app.player.conflictsWithQishuiPlaylist
import com.songguomusic.app.player.queuePlaybackUnavailableReason
import com.songguomusic.app.player.resolvedQueueSong
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.player.collectionPlaybackStartIndex
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject

internal data class HomeRecentPlayback(
    val session: RecentSession,
    val artworkUri: Uri?,
    val fallbackSeed: Any,
    val sourceKey: String?,
)

internal data class HomeBrowsingSource(val key: String?)

/** Playback labels are user-visible names. Only actual snapshots and playlist keys prove provenance. */
internal fun recentPlaybackSourceKey(session: RecentSession, pluginIdForPlaylist: (String) -> String?): String? {
    val source = recentQueueSourceKey(session.songIds, session.songs) ?: return null
    val playlist = session.playlistKey ?: return source
    val playlistId = playlist.substringAfter(':', "")
    if (playlistId.isBlank()) return null
    val playlistSource = when (val provider = playlist.substringBefore(':')) {
        "PLUGIN" -> pluginIdForPlaylist(playlistId)?.let { "plugin:$it" }
        "plugin" -> "plugin:${playlistId.substringBefore(':')}"
        else -> "builtin:$provider"
    }
    return source.takeIf { playlistSource == source }
}

private fun sameRecentQueue(stored: List<Song>, recent: List<Song>): Boolean {
    if (stored.isEmpty() || stored.size != recent.size) return false
    if (stored === recent) return true
    val identities = PlayNextQueueIdentities(stored, recent)
    return stored.indices.all { identities.matches(stored[it], recent[it]) }
}

internal fun recentPlaylistSession(
    recent: RecentSession,
    current: PlaybackSessionRepository.Session?,
    cachedArtwork: (String) -> String?,
): RecentSession {
    val currentKey = current?.takeIf { stored ->
        stored.source == recent.source && stored.songIds == recent.songIds && stored.accountOwner == recent.accountOwner &&
            (recent.accountOwner != null || recent.songs.all(Song::isLocal)) &&
            sameRecentQueue(stored.songs, recent.songs)
    }?.playlistKey
    val playlistKey = recent.playlistKey ?: currentKey
    val artwork = recent.playlistArtworkUrl ?: playlistKey?.let(cachedArtwork)
    return recent.copy(playlistKey = playlistKey, playlistArtworkUrl = artwork)
}

internal fun recentWithSavedQueue(
    sessions: List<RecentSession>,
    current: PlaybackSessionRepository.Session?,
    pluginIdForPlaylist: (String) -> String?,
): List<RecentSession> {
    val stored = current?.takeIf { it.index in it.songs.indices } ?: return sessions
    val saved = RecentSession(stored.source, stored.songIds, stored.index, stored.positionMs, 0L,
        songs = stored.songs, playlistKey = stored.playlistKey, accountOwner = stored.accountOwner)
    val source = recentPlaybackSourceKey(saved, pluginIdForPlaylist) ?: return sessions
    val alreadyRecorded = sessions.any { existing ->
        existing.accountOwner == saved.accountOwner && recentPlaybackSourceKey(existing, pluginIdForPlaylist) == source &&
            if (saved.playlistKey != null && existing.playlistKey != null) existing.playlistKey == saved.playlistKey
            else sameRecentQueue(saved.songs, existing.songs)
    }
    // Older builds did not save a timestamp for the last queue. Leave it after timed history.
    return if (alreadyRecorded) sessions else sessions + saved
}

internal fun recentSessionBelongsToCurrentAccount(session: RecentSession, ownerFor: (Song) -> String?): Boolean =
    session.accountOwner == null || session.songs.firstOrNull()?.let(ownerFor) == session.accountOwner

internal suspend fun restoreRecentPlayback(
    session: RecentSession,
    loadLocalSongs: suspend () -> List<Song>,
    resolveSong: suspend (Song) -> RemoteMusicRepository.PlaybackResolution,
    stillCurrent: () -> Boolean,
    startPlayback: (RestoredPlaybackQueue, Song?) -> Boolean,
): Boolean {
    if (!stillCurrent()) return false
    val queue = resolveSavedPlaybackQueue(session.songs, session.songIds, session.index, session.playlistKey, loadLocalSongs)
    currentCoroutineContext().ensureActive()
    if (!stillCurrent()) return false
    checkNotNull(queue) { "这条最近播放记录中的歌曲已不可用" }
    val target = queue.songs[queue.index]
    queuePlaybackUnavailableReason(target, target.conflictsWithQishuiPlaylist(session.playlistKey))?.let { error(it) }
    val playable = if (queue.songs.any { !it.isLocal }) {
        val result = try {
            resolveSong(target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!stillCurrent()) return false
            throw error
        }
        currentCoroutineContext().ensureActive()
        if (!stillCurrent() || result.externalStarted) return false
        val resolved = checkNotNull(result.song) { result.message ?: "《${target.title}》暂时无法播放" }
        checkNotNull(resolvedQueueSong(target, resolved, queue.songs)) { "歌曲信息已变化，请重新选择" }
    } else null
    return stillCurrent() && startPlayback(queue, playable)
}

private fun needsLocalHistorySongs(ids: List<Long>, embedded: List<Song>, index: Int, playlistKey: String?): Boolean =
    needsLegacyHistoryLookup(ids.size, embedded.size, index) && canResolveLocalSongIds(playlistKey, embedded)

private fun RecentSession.legacyArtworkSource(): MusicSource? =
    songs.firstOrNull()?.source?.takeIf { source ->
        songs.size == songIds.size && songs.all { it.source == source }
    }

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
@SuppressLint("UnsafeOptInUsageError")
class HomeViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val playerController: PlayerController,
    private val playbackSessionRepository: PlaybackSessionRepository,
    private val dailyHeartRepository: DailyHeartRepository,
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val platformDiscoveryRepository: PlatformDiscoveryRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val recommendationLayoutRepository: RecommendationLayoutRepository,
    private val pluginAppRepository: PluginAppRepository,
    mineLayoutRepository: MineLayoutRepository,
    private val mainActivityStartState: com.songguomusic.app.MainActivityStartState,
) : ViewModel() {

    private val allSongs = MutableStateFlow<List<Song>?>(null)
    private val localHistoryLoadLock = Mutex()
    private val mutableContentReadiness = MutableStateFlow(HomeContentReadiness())
    internal val contentReadiness = mutableContentReadiness.asStateFlow()
    internal val browsingSource: StateFlow<HomeBrowsingSource?> = mineLayoutRepository.sourceSwitcherSelection
        .map(::HomeBrowsingSource)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private fun contentLoaded(part: HomeContentPart) {
        mutableContentReadiness.update { it.copy(loaded = it.loaded + part) }
    }

    private fun contentPending(part: HomeContentPart) {
        mutableContentReadiness.update { it.copy(loaded = it.loaded - part) }
    }
    val neteaseLoggedIn = MutableStateFlow(false)
    val neteaseDailyCount = MutableStateFlow<Int?>(null)
    val neteaseDailySongs = MutableStateFlow<List<Song>>(emptyList())
    val neteaseRadarPlaylists: StateFlow<List<NeteaseRecommendedPlaylist>> =
        neteaseAccountRepository.radarPlaylists
    val neteaseRecommendedPlaylists: StateFlow<List<NeteaseRecommendedPlaylist>> =
        neteaseAccountRepository.recommendedPlaylists
    val neteaseExclusiveRefreshing = MutableStateFlow(false)
    val neteaseRoamBusy = MutableStateFlow(false)
    val neteaseHeartbeatBusy = MutableStateFlow(false)
    val activeNeteaseMode: StateFlow<String?> = playerController.queuePlaylistKey
        .map { key ->
            when (key) {
                NETEASE_FM_PLAYLIST_KEY -> "FM"
                NETEASE_HEARTBEAT_PLAYLIST_KEY -> "HEARTBEAT"
                else -> null
            }
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    val neteaseRoamCoverUrl: StateFlow<String?> = combine(
        activeNeteaseMode,
        playerController.currentSong,
        neteaseAccountRepository.personalFmPreviewSongs,
    ) { mode, current, preview ->
        if (mode == "FM") {
            current?.remoteArtworkUrl?.takeIf(String::isNotBlank)
                ?: preview.firstNotNullOfOrNull { it.remoteArtworkUrl?.takeIf(String::isNotBlank) }
        } else {
            preview.firstNotNullOfOrNull { it.remoteArtworkUrl?.takeIf(String::isNotBlank) }
        }
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    val neteaseHeartbeatCoverUrl: StateFlow<String?> = combine(
        activeNeteaseMode,
        playerController.currentSong,
        neteaseAccountRepository.heartbeatPreviewSongs,
        neteaseAccountRepository.likedPlaylistCoverUrl,
    ) { mode, current, preview, likedCover ->
        val likedCoverKey = likedCover?.substringAfterLast('/')?.substringBefore('?')?.takeIf(String::isNotBlank)
        val previewCover = preview
            .firstNotNullOfOrNull { song ->
                song.remoteArtworkUrl?.takeIf { url ->
                    url.isNotBlank() &&
                        (likedCoverKey == null || url.substringAfterLast('/').substringBefore('?') != likedCoverKey)
                }
            }
            ?: preview.firstNotNullOfOrNull { it.remoteArtworkUrl?.takeIf(String::isNotBlank) }
        if (mode == "HEARTBEAT") {
            current?.remoteArtworkUrl?.takeIf(String::isNotBlank) ?: previewCover ?: likedCover
        } else {
            previewCover ?: likedCover
        }
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    val playerIsPlaying: StateFlow<Boolean> = playerController.isPlaying
    val kugouRecommendedPlaylists: StateFlow<List<NeteaseRecommendedPlaylist>> =
        platformDiscoveryRepository.kugouRecommendedPlaylists
    val qqRecommendedPlaylists: StateFlow<List<NeteaseRecommendedPlaylist>> =
        platformDiscoveryRepository.qqRecommendedPlaylists
    val kugouRecommendedRefreshing = MutableStateFlow(false)
    val qqRecommendedRefreshing = MutableStateFlow(false)
    val kugouBrushScenes: StateFlow<List<KugouBrushScene>> = platformDiscoveryRepository.kugouBrushScenes
    val kugouBrushSelection: StateFlow<KugouBrushSelection> = platformDiscoveryRepository.kugouBrushSelection
    val qqBrushOptions: StateFlow<List<QqBrushOption>> = platformDiscoveryRepository.qqBrushOptions
    val qqBrushSelection: StateFlow<QqBrushSelection> = platformDiscoveryRepository.qqBrushSelection
    val discoveryPreviewCovers: StateFlow<Map<String, String>> = platformDiscoveryRepository.previewCovers
    val kugouBrushBusy = MutableStateFlow(false)
    val kugouGuessBusy = MutableStateFlow(false)
    val qqGuessBusy = MutableStateFlow(false)
    val qqBrushBusy = MutableStateFlow(false)
    val bodianBusyMode = MutableStateFlow<BodianDiscoveryMode?>(null)
    val activeDiscoveryModeKey: StateFlow<String?> = combine(
        playerController.queuePlaylistKey,
        kugouBrushSelection,
        qqBrushSelection,
    ) { key, kugouSel, qqSel ->
        when {
            key == null -> null
            key == kugouSel.playlistKey -> "KUGOU_BRUSH"
            key == KUGOU_GUESS_LIKE_PLAYLIST_KEY -> "KUGOU_GUESS"
            key == QQ_GUESS_LIKE_PLAYLIST_KEY -> "QQ_GUESS"
            key == qqSel.playlistKey -> "QQ_BRUSH"
            key.startsWith(BODIAN_MODE_PLAYLIST_PREFIX) -> key
            else -> null
        }
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    val activeDiscoveryCoverUrls: StateFlow<Map<String, String>> = combine(
        activeDiscoveryModeKey,
        playerController.currentSong,
        discoveryPreviewCovers,
    ) { modeKey, current, cached ->
        val art = current?.remoteArtworkUrl?.takeIf(String::isNotBlank)
        if (art == null || modeKey == null) {
            cached
        } else {
            val slot = when {
                modeKey == "KUGOU_BRUSH" -> "kugou_brush"
                modeKey == "KUGOU_GUESS" -> "kugou_guess"
                modeKey == "QQ_GUESS" -> "qq_guess"
                modeKey == "QQ_BRUSH" -> "qq_brush"
                modeKey.startsWith(BODIAN_MODE_PLAYLIST_PREFIX) ->
                    "bodian_${modeKey.removePrefix(BODIAN_MODE_PLAYLIST_PREFIX)}"
                else -> null
            }
            if (slot != null) cached + (slot to art) else cached
        }
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyMap())
    val qqLoggedIn = MutableStateFlow(false)
    val qqDailyCount = MutableStateFlow<Int?>(null)
    val qqDailySongs = MutableStateFlow<List<Song>>(emptyList())
    val kugouLoggedIn = MutableStateFlow(false)
    val kugouDailyCount = MutableStateFlow<Int?>(null)
    val kugouDailySongs = MutableStateFlow<List<Song>>(emptyList())
    val qishuiLoggedIn = MutableStateFlow(false)
    val qishuiDailyCount = MutableStateFlow<Int?>(null)
    val qishuiDailySongs = MutableStateFlow<List<Song>>(emptyList())
    val bodianLoggedIn = MutableStateFlow(false)
    val bodianDailyCount = MutableStateFlow<Int?>(null)
    val bodianDailySongs = MutableStateFlow<List<Song>>(emptyList())
    internal val recommendationPlaying = MutableStateFlow<RecommendationProvider?>(null)
    internal val recommendationPlaybackNotice = MutableStateFlow<String?>(null)
    private var recommendationPlayJob: Job? = null
    private var recommendationPlayGeneration = 0L
    internal val pluginRecommendationPlaying = MutableStateFlow<String?>(null)
    internal val activePluginSource = pluginAppRepository.activeSource
    internal val pluginSelection = pluginAppRepository.activeSelection
    internal val pluginHomeState = MutableStateFlow(PluginHomeState())
    private val pluginHomeVisibility = HomeListeningVisibility()
    private val pluginHomeRefresh = MutableStateFlow(0L)
    private val pluginHomeCacheReload = MutableStateFlow(0L)
    private var consumedPluginHomeRefresh = 0L
    internal val recommendationMosaicSnapshots = MutableStateFlow<Map<MusicSource, RecommendationMosaicSnapshot>>(emptyMap())
    private val recommendationWindow = MutableStateFlow(DailyRecommendationRefresh.currentWindowDate())
    private val neteaseHomeResume = MutableStateFlow(0L)
    private val neteaseDailyCheck = neteaseHomeResume.flatMapLatest { resume ->
        flow {
            while (true) {
                mainActivityStartState.started.first { it }
                val now = Instant.now()
                emit(NeteaseRecommendationRefresh.dailyWindowDate(now) to resume)
                delay(NeteaseRecommendationRefresh.millisUntilNextDailyWindow(now))
            }
        }
    }
    val homeModuleOrder: StateFlow<List<HomeModule>?> =
        recommendationLayoutRepository.homeModuleOrder.onEach { contentLoaded(HomeContentPart.ORDER) }.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            null,
        )

    /** 上次播放会话（继续播放模块） */
    val lastSession: StateFlow<PlaybackSessionRepository.Session?> =
        playbackSessionRepository.session
            .onEach { session ->
                mutableContentReadiness.update { it.copy(loaded = it.loaded + HomeContentPart.SESSION,
                    legacySessionLookup = session?.let { s -> needsLocalHistorySongs(s.songIds, s.songs, s.index, s.playlistKey) } == true) }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Ignore periodic positionMs ticks so Home cards do not rebuild/recompose every 15s/60s. */
    private val lastSessionStructure = lastSession.distinctUntilChanged { a, b ->
        a?.copy(positionMs = 0L) == b?.copy(positionMs = 0L)
    }

    private val recentSessions: StateFlow<List<RecentSession>?> =
        playbackSessionRepository.recentSessions
            .onEach { recent ->
                mutableContentReadiness.update { it.copy(
                    legacyRecentLookup = recent.any { s -> needsLocalHistorySongs(s.songIds, s.songs, s.index, s.playlistKey) }) }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Playlist cards keep their own artwork while the queue's current track moves. */
    internal val recentPlayback: StateFlow<List<HomeRecentPlayback>> =
        combine(allSongs, recentSessions, lastSessionStructure,
            neteaseAccountRepository.playlistCatalog, platformAccountRepository.playlistCatalog) { all, sessions, current, _, _ ->
            val needsLegacy = sessions.orEmpty().any { s -> needsLocalHistorySongs(s.songIds, s.songs, s.index, s.playlistKey) }
            if (!canPublishRecentProjection(sessions != null, needsLegacy, all != null)) return@combine null
            val byId = all.orEmpty().associateBy { it.id }
            recentWithSavedQueue(sessions.orEmpty(), current, pluginAppRepository::pluginIdForPlaylist).map { recent ->
                val recovered = if (recent.songs.isEmpty() && recent.playlistKey?.startsWith("LOCAL:") == true) {
                    val known = recent.songIds.mapNotNull(byId::get)
                    if (known.size == recent.songIds.size) recent.copy(songs = known) else recent
                } else recent
                val session = recentPlaylistSession(recovered, current) { key ->
                    if (recent.accountOwner != null && recentSessionBelongsToCurrentAccount(recovered, playerController::recentAccountOwner))
                        cachedRecentPlaylistCover(key) else null
                }
                val playlistCover = session.playlistArtworkUrl?.takeIf(String::isNotBlank)
                val representative = if (playlistCover != null) null else {
                    val index = session.index.coerceIn(0, (session.songIds.size - 1).coerceAtLeast(0))
                    session.songs.getOrNull(index) ?: session.songIds.getOrNull(index)
                        ?.takeIf { canResolveLocalSongIds(session.playlistKey, session.songs) }?.let(byId::get)
                }
                HomeRecentPlayback(session,
                    playlistCover?.toUri() ?: representative?.albumArtUri,
                    session.playlistKey ?: representative?.albumId ?: 0,
                    recentPlaybackSourceKey(session, pluginAppRepository::pluginIdForPlaylist),
                )
            }
        }.filterNotNull().combine(playerController.recentAccountRevision) { entries, _ ->
            entries.filter { recentSessionBelongsToCurrentAccount(it.session, playerController::recentAccountOwner) }
        }
            .onEach { contentLoaded(HomeContentPart.RECENT) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private fun cachedRecentPlaylistCover(key: String): String? {
        val id = key.substringAfter(':', "").takeIf(String::isNotBlank) ?: return null
        return when (val source = MusicSource.entries.firstOrNull { it.name == key.substringBefore(':') }) {
            MusicSource.NETEASE -> id.toLongOrNull()?.let(neteaseAccountRepository::cachedPlaylist)?.coverUrl
            MusicSource.KUGOU, MusicSource.QQ, MusicSource.QISHUI, MusicSource.BODIAN, MusicSource.PLUGIN ->
                platformAccountRepository.cachedPlaylist(source, id)?.artworkUrl
            else -> null
        }?.takeIf(String::isNotBlank)
    }


    internal fun setPluginHomeSurfaceActive(owner: Any, active: Boolean) {
        pluginHomeVisibility.setActive(owner, active)
    }

    private var lastNeteaseRecheckAtMs = 0L
    private var deferredNeteaseRecheckJob: kotlinx.coroutines.Job? = null

    internal fun recheckNeteaseRecommendations() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastNeteaseRecheckAtMs != 0L && now - lastNeteaseRecheckAtMs < 60_000L) return
        lastNeteaseRecheckAtMs = now
        deferredNeteaseRecheckJob?.cancel()
        deferredNeteaseRecheckJob = viewModelScope.launch {
            kotlinx.coroutines.delay(380L)
            neteaseHomeResume.update { it + 1L }
        }
    }

    internal fun refreshPluginHome() {
        if (activePluginSource.value != null) pluginHomeRefresh.value++
    }

    /** Counts confirmed actions on this device; old cloud favorites have no reliable dates. */
    internal val dailyHeartHistory = dailyHeartRepository.history.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(60_000L), null,
    )

    init {
        viewModelScope.launch {
            var displayedIdentity: Triple<String, String, String>? = null
            combine(activePluginSource, pluginHomeVisibility.active, pluginHomeRefresh, pluginHomeCacheReload) { source, visible, refresh, _ ->
                Triple(source, visible, refresh)
            }.collectLatest { (source, visible, refresh) ->
                val identity = source?.let { Triple(it.id, it.scope, it.contentHash) }
                if (identity != displayedIdentity) {
                    pluginHomeState.value = PluginHomeState()
                    displayedIdentity = identity
                }
                if (source == null) {
                    pluginHomeState.value = PluginHomeState()
                    return@collectLatest
                }
                if (!visible) return@collectLatest
                val previous = pluginHomeState.value
                val retained = previous.cards.takeIf { previous.pluginId == source.id && previous.scope == source.scope &&
                    previous.contentHash == source.contentHash }.orEmpty()
                pluginHomeState.value = PluginHomeState(source.id, source.scope, retained, loading = true,
                    contentHash = source.contentHash, refreshState = previous.refreshState.copy(isRefreshing = true, errorMessage = null))
                try {
                    val forceRefresh = refresh > consumedPluginHomeRefresh
                    consumedPluginHomeRefresh = refresh
                    val snapshot = pluginAppRepository.homeSnapshot(source, force = forceRefresh)
                    val cards = snapshot.value
                    currentCoroutineContext().ensureActive()
                    val current = activePluginSource.value
                    if (current?.id == source.id && current.scope == source.scope && current.contentHash == source.contentHash) {
                        val stateMethod = if ("home" in source.capabilities) "home" else "playlists"
                        val state = pluginAppRepository.snapshotRefreshState(source, stateMethod)
                            .let { it.copy(updatedAtMs = snapshot.updatedAtMs,
                                isCached = it.isCached || it.updatedAtMs != snapshot.updatedAtMs) }
                        pluginHomeState.value = PluginHomeState(source.id, source.scope, cards,
                            loading = state.isRefreshing, error = state.errorMessage,
                            contentHash = source.contentHash, refreshState = state)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val current = activePluginSource.value
                    if (current?.id == source.id && current.scope == source.scope && current.contentHash == source.contentHash) {
                        val stateMethod = if ("home" in source.capabilities) "home" else "playlists"
                        val state = pluginAppRepository.snapshotRefreshState(source, stateMethod)
                        pluginHomeState.value = PluginHomeState(source.id, source.scope, retained,
                            error = error.message ?: "此音源推荐加载失败，请刷新后重试",
                            contentHash = source.contentHash,
                            refreshState = state.copy(isRefreshing = false, errorMessage = error.message))
                    }
                }
            }
        }
        viewModelScope.launch {
            pluginAppRepository.snapshotChanges.collect { change ->
                val source = activePluginSource.value ?: return@collect
                val method = if ("home" in source.capabilities) "home" else "playlists"
                if (!pluginAppRepository.isCurrent(change) || change.pluginId != source.id ||
                    change.contentHash != source.contentHash || change.method != method ||
                    change.accountScope != null && change.accountScope != source.scope) return@collect
                pluginHomeState.update { previous ->
                    if (previous.pluginId == source.id && previous.scope == source.scope && previous.contentHash == source.contentHash) {
                        previous.copy(loading = change.state.isRefreshing, error = change.state.errorMessage,
                            refreshState = change.state)
                    } else previous
                }
                if (change.contentUpdated && pluginHomeVisibility.active.value) pluginHomeCacheReload.update { it + 1L }
            }
        }
        viewModelScope.launch {
            pluginAppRepository.contentChanges.collect { id ->
                if (activePluginSource.value?.id == id) refreshPluginHome()
            }
        }
        viewModelScope.launch {
            browsingSource.drop(1).collect {
                if (recommendationPlayJob?.isActive == true) {
                    recommendationPlayGeneration++
                    recommendationPlayJob?.cancel()
                    recommendationPlaying.value = null
                    pluginRecommendationPlaying.value = null
                }
            }
        }
        viewModelScope.launch {
            activePluginSource.map { it?.let { source -> source.id to source.scope } }
                .distinctUntilChanged().collect {
                    if (pluginRecommendationPlaying.value != null) {
                        recommendationPlayGeneration++
                        recommendationPlayJob?.cancel()
                        pluginRecommendationPlaying.value = null
                    }
                }
        }
        viewModelScope.launch { dailyHeartRepository.ensureStarted() }
        viewModelScope.launch {
            // Only consult existing catalog caches. Restoring artwork never fetches tracks or
            // changes the active queue, and does not delay Home's first content projection.
            combine(lastSessionStructure, recentSessions) { current, recents ->
                buildSet {
                    current?.playlistKey?.let { key ->
                        MusicSource.entries.firstOrNull { it.name == key.substringBefore(':') }?.let(::add)
                    }
                    recents.orEmpty().forEach { recent ->
                        recent.legacyArtworkSource()?.let(::add)
                    }
                }
            }.distinctUntilChanged().collect { sources ->
                for (source in sources) when (source) {
                    MusicSource.NETEASE -> neteaseAccountRepository.restoreCachedPlaylists()
                    MusicSource.KUGOU, MusicSource.QQ, MusicSource.QISHUI, MusicSource.BODIAN ->
                        platformAccountRepository.restoreCachedPlaylists(source)
                    else -> Unit
                }
            }
        }
        // QQ and Kugou retain their existing local-time recommendation window.
        viewModelScope.launch {
            while (isActive) {
                delay(DailyRecommendationRefresh.millisUntilNextWindow())
                mainActivityStartState.started.first { it }
                recommendationWindow.value = DailyRecommendationRefresh.currentWindowDate()
            }
        }
        viewModelScope.launch {
            // Recent online/local queues already contain the song snapshots needed by Home.
            // Only legacy records without the representative song require a MediaStore query.
            // Initial null/empty states are not treated as missing records.
            combine(lastSessionStructure, recentSessions) { session, recent ->
                session?.let {
                    needsLocalHistorySongs(it.songIds, it.songs, it.index, it.playlistKey)
                } == true || recent.orEmpty().any {
                    needsLocalHistorySongs(it.songIds, it.songs, it.index, it.playlistKey)
                }
            }.distinctUntilChanged().collect { needsLookup ->
                if (needsLookup) loadLocalHistorySongs()
            }
        }
        viewModelScope.launch {
            var currentNeteaseAccountId = ""
            combine(
                neteaseAccountRepository.session
                    .map { it?.profile?.userId?.takeIf { id -> id > 0 }?.toString().orEmpty() },
                neteaseDailyCheck,
            ) { accountId, (window, resume) -> Triple(accountId, window, resume) }
                .distinctUntilChanged()
                .collectLatest { (accountId, window) ->
                    neteaseLoggedIn.value = accountId.isNotBlank()
                    if (accountId.isBlank()) {
                        recommendationMosaicSnapshots.update { it - MusicSource.NETEASE }
                        currentNeteaseAccountId = ""
                        neteaseDailyCount.value = null
                        neteaseDailySongs.value = emptyList()
                        contentLoaded(HomeContentPart.NETEASE)
                        return@collectLatest
                    }
                    if (currentNeteaseAccountId != accountId) {
                        contentPending(HomeContentPart.NETEASE)
                        recommendationMosaicSnapshots.update { it - MusicSource.NETEASE }
                        currentNeteaseAccountId = accountId
                        neteaseDailyCount.value = null
                        neteaseDailySongs.value = emptyList()
                    }
                    coroutineScope {
                        fun publish(songs: List<Song>, preview: RecommendationPreview<Song>?) {
                            updateMosaicSnapshot(MusicSource.NETEASE, accountId, window, songs, preview)
                            neteaseDailySongs.value = songs
                            neteaseDailyCount.value = songs.size
                            contentLoaded(HomeContentPart.NETEASE)
                        }

                        launch(start = CoroutineStart.UNDISPATCHED) {
                            neteaseAccountRepository.dailySongsPreview.collect { preview ->
                                if (preview?.accountId == accountId) publish(preview.songs, preview)
                            }
                        }
                        try {
                            val songs = neteaseAccountRepository.loadDailySongs()
                            currentCoroutineContext().ensureActive()
                            if (neteaseAccountRepository.dailySongsPreview.value?.accountId != accountId) {
                                publish(songs, null)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            if (neteaseDailySongs.value.isEmpty()) neteaseDailyCount.value = -1
                            contentLoaded(HomeContentPart.NETEASE)
                        }
                        // The watcher stays attached so a refresh in the detail page updates Home.
                    }
                }
        }
        observeNeteaseRadar()
        observeNeteaseRecommendedPlaylists()
        observePlatformDiscovery()
        observePlatformDaily(MusicSource.QQ, qqLoggedIn, qqDailyCount, qqDailySongs)
        observePlatformDaily(MusicSource.KUGOU, kugouLoggedIn, kugouDailyCount, kugouDailySongs)
        observePlatformDaily(MusicSource.QISHUI, qishuiLoggedIn, qishuiDailyCount, qishuiDailySongs)
        observePlatformDaily(MusicSource.BODIAN, bodianLoggedIn, bodianDailyCount, bodianDailySongs)
    }

    /** Loads and caches personalized Netease recommended playlists and Roam/Heartbeat card artwork. */
    private fun observeNeteaseRecommendedPlaylists() {
        viewModelScope.launch {
            combine(
                neteaseAccountRepository.session
                    .map { it?.profile?.userId?.takeIf { id -> id > 0 }?.toString().orEmpty() },
                neteaseHomeResume,
            ) { accountId, resume -> accountId to resume }
                .distinctUntilChanged()
                .collectLatest { (accountId, _) ->
                    runCatching { neteaseAccountRepository.restoreRecommendedPlaylistsDiskCache() }
                    if (accountId.isNotBlank()) {
                        runCatching { neteaseAccountRepository.restoreCachedPlaylists() }
                        runCatching { neteaseAccountRepository.restorePersonalFmPreviewDiskCache() }
                        runCatching { neteaseAccountRepository.restoreHeartbeatPreviewDiskCache() }
                    }
                    coroutineScope {
                        launch {
                            try {
                                neteaseAccountRepository.loadRecommendedPlaylists(forceRefresh = false)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // Keep cached playlists if network is temporarily unavailable.
                            }
                        }
                        if (accountId.isNotBlank()) {
                            launch {
                                try {
                                    neteaseAccountRepository.loadPersonalFmPreview(forceRefresh = false)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    // Keep cached FM preview cover if network is temporarily unavailable.
                                }
                            }
                            if (neteaseAccountRepository.playlistCatalog.value.none { it.favorite && it.coverUrl.isNotBlank() }) {
                                launch {
                                    try {
                                        neteaseAccountRepository.loadPlaylists(forceRefresh = false)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        // Best-effort cover load for 心动模式 card.
                                    }
                                    try {
                                        neteaseAccountRepository.loadHeartbeatPreview(forceRefresh = false)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        // Best-effort cover load for 心动模式 card.
                                    }
                                }
                            } else {
                                launch {
                                    try {
                                        neteaseAccountRepository.loadHeartbeatPreview(forceRefresh = false)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        // Best-effort cover load for 心动模式 card.
                                    }
                                }
                            }
                        }
                    }
                }
        }
    }

    internal suspend fun playNeteasePersonalFm(requestCurrent: () -> Boolean): Boolean {
        if (activeNeteaseMode.value == "FM") {
            playerController.togglePlay()
            return true
        }
        if (neteaseRoamBusy.value || neteaseHeartbeatBusy.value) return false
        val guard = playerController.captureHistoryPlaybackGuard()
        neteaseRoamBusy.value = true
        try {
            val songs = neteaseAccountRepository.loadPersonalFm(batches = 3)
            currentCoroutineContext().ensureActive()
            if (!requestCurrent() || !playerController.isHistoryPlaybackGuardCurrent(guard)) return false
            return startNeteaseModeQueue(
                songs = songs,
                label = "私人漫游",
                playlistKey = NETEASE_FM_PLAYLIST_KEY,
                guardCurrent = { playerController.isHistoryPlaybackGuardCurrent(guard) },
                requestCurrent = requestCurrent,
            )
        } finally {
            neteaseRoamBusy.value = false
        }
    }

    internal suspend fun playNeteaseHeartbeat(requestCurrent: () -> Boolean): Boolean {
        if (activeNeteaseMode.value == "HEARTBEAT") {
            playerController.togglePlay()
            return true
        }
        if (neteaseRoamBusy.value || neteaseHeartbeatBusy.value) return false
        val guard = playerController.captureHistoryPlaybackGuard()
        neteaseHeartbeatBusy.value = true
        try {
            val preferredSeed = playerController.currentSong.value
                ?.takeIf { it.source == MusicSource.NETEASE }
                ?.neteaseServiceId()
            val songs = neteaseAccountRepository.loadHeartbeatSongs(preferredSeedSongId = preferredSeed)
            currentCoroutineContext().ensureActive()
            if (!requestCurrent() || !playerController.isHistoryPlaybackGuardCurrent(guard)) return false
            return startNeteaseModeQueue(
                songs = songs,
                label = "心动模式",
                playlistKey = NETEASE_HEARTBEAT_PLAYLIST_KEY,
                guardCurrent = { playerController.isHistoryPlaybackGuardCurrent(guard) },
                requestCurrent = requestCurrent,
            )
        } finally {
            neteaseHeartbeatBusy.value = false
        }
    }

    private suspend fun startNeteaseModeQueue(
        songs: List<Song>,
        label: String,
        playlistKey: String,
        guardCurrent: () -> Boolean,
        requestCurrent: () -> Boolean,
    ): Boolean {
        val first = songs.firstOrNull() ?: error("${label}暂无可播放歌曲")
        playerController.warmTrackForPlayback(first)
        val resolution = remoteMusicRepository.resolvePlayback(first)
        currentCoroutineContext().ensureActive()
        if (!requestCurrent() || !guardCurrent() || resolution.externalStarted) return false
        val coverUrl = first.remoteArtworkUrl
        val playable = resolution.song
        if (playable == null) {
            if (playerController.playAfterUnavailable(
                    songs, 0, resolution, label,
                    playlistKey = playlistKey, playlistArtworkUrl = coverUrl,
                )
            ) {
                return true
            }
            error(resolution.message ?: "${label}歌曲暂时无法播放")
        }
        val started = playerController.playOnlineQueue(
            songs = songs,
            startIndex = 0,
            playableCurrent = playable,
            source = label,
            playlistKey = playlistKey,
            playlistArtworkUrl = coverUrl,
        )
        if (started) resolution.message?.let { AppNoticeCenter.post(it) }
        return started
    }

    /** Fast disk restore gates initial readiness; background network refresh never stalls Home. */
    private fun observeNeteaseRadar() {
        viewModelScope.launch {
            var currentAccountId = ""
            combine(
                neteaseAccountRepository.session
                    .map { it?.profile?.userId?.takeIf { id -> id > 0 }?.toString().orEmpty() },
                neteaseHomeResume,
            ) { accountId, resume -> accountId to resume }
                .distinctUntilChanged()
                .collectLatest { (accountId, _) ->
                    if (accountId.isBlank()) {
                        currentAccountId = ""
                        runCatching { neteaseAccountRepository.restoreRadarPlaylistsDiskCache() }
                        contentLoaded(HomeContentPart.NETEASE_RADAR)
                        return@collectLatest
                    }
                    if (currentAccountId != accountId) {
                        contentPending(HomeContentPart.NETEASE_RADAR)
                        currentAccountId = accountId
                    }
                    runCatching { neteaseAccountRepository.restoreRadarPlaylistsDiskCache() }
                    currentCoroutineContext().ensureActive()
                    contentLoaded(HomeContentPart.NETEASE_RADAR)
                    try {
                        neteaseAccountRepository.loadRadarPlaylists(forceRefresh = false)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Keep cached radar playlists if network is temporarily unavailable.
                    }
                }
        }
    }

    fun refreshNeteaseExclusivePlaylists() {
        if (neteaseExclusiveRefreshing.value) return
        neteaseExclusiveRefreshing.value = true
        viewModelScope.launch {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            try {
                neteaseAccountRepository.loadRecommendedPlaylists(forceRefresh = true)
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                if (elapsed < 300L) delay(300L - elapsed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.post(error.message ?: "专属歌单刷新失败，请稍后重试", failure = true)
            } finally {
                neteaseExclusiveRefreshing.value = false
            }
        }
    }

    private fun observePlatformDiscovery() {
        viewModelScope.launch {
            try {
                platformDiscoveryRepository.restoreDiskCaches()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            val accountKeys = combine(
                platformAccountRepository.session(MusicSource.KUGOU)
                    .map { s -> s?.takeIf { it.loggedIn }?.userId.orEmpty() },
                platformAccountRepository.session(MusicSource.QQ)
                    .map { s -> s?.takeIf { it.loggedIn }?.userId.orEmpty() },
                platformAccountRepository.session(MusicSource.BODIAN)
                    .map { s -> s?.takeIf { it.loggedIn }?.userId.orEmpty() },
            ) { kugou, qq, bodian ->
                mapOf(
                    MusicSource.KUGOU to kugou,
                    MusicSource.QQ to qq,
                    MusicSource.BODIAN to bodian,
                )
            }
            val lastObservedAccount = mutableMapOf<MusicSource, String>()
            combine(
                browsingSource.map { it?.key },
                accountKeys,
            ) { sourceKey, accounts ->
                val activeSource = when (sourceKey) {
                    "builtin:KUGOU" -> MusicSource.KUGOU
                    "builtin:QQ" -> MusicSource.QQ
                    "builtin:BODIAN" -> MusicSource.BODIAN
                    else -> null
                }
                sourceKey to (activeSource?.let { accounts[it].orEmpty() }.orEmpty())
            }
                .distinctUntilChanged()
                .collectLatest { (sourceKey, activeAccount) ->
                    val activeSource = when (sourceKey) {
                        "builtin:KUGOU" -> MusicSource.KUGOU
                        "builtin:QQ" -> MusicSource.QQ
                        "builtin:BODIAN" -> MusicSource.BODIAN
                        else -> null
                    } ?: return@collectLatest
                    val previousAccount = lastObservedAccount.put(activeSource, activeAccount)
                    val accountChanged = previousAccount != null && previousAccount != activeAccount
                    if (accountChanged) {
                        platformDiscoveryRepository.clearForAccountChange(activeSource)
                    }
                    when (activeSource) {
                        MusicSource.KUGOU -> coroutineScope {
                            launch {
                                try {
                                    platformDiscoveryRepository.loadKugouRecommendedPlaylists(forceRefresh = accountChanged)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                }
                            }
                            launch {
                                try {
                                    platformDiscoveryRepository.ensureKugouScenesLoaded()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                }
                            }
                            launch {
                                try {
                                    platformDiscoveryRepository.warmKugouModeCovers()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                }
                            }
                        }
                        MusicSource.QQ -> coroutineScope {
                            launch {
                                try {
                                    platformDiscoveryRepository.loadQqRecommendedPlaylists(forceRefresh = accountChanged)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                }
                            }
                            launch {
                                try {
                                    platformDiscoveryRepository.warmQqModeCovers()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                }
                            }
                        }
                        MusicSource.BODIAN -> {
                            try {
                                platformDiscoveryRepository.warmBodianModeCovers()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                            }
                        }
                        else -> Unit
                    }
                }
        }
    }

    fun refreshKugouRecommendedPlaylists() {
        if (kugouRecommendedRefreshing.value) return
        kugouRecommendedRefreshing.value = true
        viewModelScope.launch {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            try {
                platformDiscoveryRepository.loadKugouRecommendedPlaylists(forceRefresh = true)
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                if (elapsed < 300L) delay(300L - elapsed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.post(error.message ?: "推荐歌单刷新失败，请稍后重试", failure = true)
            } finally {
                kugouRecommendedRefreshing.value = false
            }
        }
    }

    fun refreshQqRecommendedPlaylists() {
        if (qqRecommendedRefreshing.value) return
        qqRecommendedRefreshing.value = true
        viewModelScope.launch {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            try {
                platformDiscoveryRepository.loadQqRecommendedPlaylists(forceRefresh = true)
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                if (elapsed < 300L) delay(300L - elapsed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.post(error.message ?: "推荐歌单刷新失败，请稍后重试", failure = true)
            } finally {
                qqRecommendedRefreshing.value = false
            }
        }
    }

    fun ensureKugouScenes() {
        viewModelScope.launch {
            runCatching { platformDiscoveryRepository.ensureKugouScenesLoaded() }
        }
    }

    fun selectKugouBrushMode(mode: KugouBrushMode) {
        val next = KugouBrushSelection(modeId = mode.id)
        viewModelScope.launch {
            platformDiscoveryRepository.selectKugouBrush(next)
        }
    }

    fun selectKugouBrushScene(scene: KugouBrushScene) {
        val next = KugouBrushSelection(
            modeId = kugouBrushSelection.value.modeId,
            sceneId = scene.id,
            sceneName = scene.name,
            sceneTagId = scene.tagId,
        )
        viewModelScope.launch {
            platformDiscoveryRepository.selectKugouBrush(next)
        }
    }

    internal suspend fun playKugouBrush(requestCurrent: () -> Boolean): Boolean =
        startKugouBrush(kugouBrushSelection.value, forceRestart = false, requestCurrent = requestCurrent)

    private suspend fun startKugouBrush(
        selection: KugouBrushSelection,
        forceRestart: Boolean,
        requestCurrent: () -> Boolean,
    ): Boolean {
        if (!forceRestart && playerController.queuePlaylistKey.value == selection.playlistKey) {
            playerController.togglePlay()
            return true
        }
        if (kugouBrushBusy.value || kugouGuessBusy.value) return false
        val guard = playerController.captureHistoryPlaybackGuard()
        kugouBrushBusy.value = true
        try {
            val songs = platformDiscoveryRepository.loadKugouBrushSongs(selection)
            currentCoroutineContext().ensureActive()
            if (!requestCurrent() || !playerController.isHistoryPlaybackGuardCurrent(guard)) return false
            return startNeteaseModeQueue(
                songs = songs,
                label = "酷狗刷歌 · ${selection.displayLabel}",
                playlistKey = selection.playlistKey,
                guardCurrent = { playerController.isHistoryPlaybackGuardCurrent(guard) },
                requestCurrent = requestCurrent,
            )
        } finally {
            kugouBrushBusy.value = false
        }
    }

    internal suspend fun playKugouGuessLike(requestCurrent: () -> Boolean): Boolean {
        if (playerController.queuePlaylistKey.value == KUGOU_GUESS_LIKE_PLAYLIST_KEY) {
            playerController.togglePlay()
            return true
        }
        if (kugouBrushBusy.value || kugouGuessBusy.value) return false
        val guard = playerController.captureHistoryPlaybackGuard()
        kugouGuessBusy.value = true
        try {
            val songs = platformDiscoveryRepository.loadKugouGuessLikeSongs()
            currentCoroutineContext().ensureActive()
            if (!requestCurrent() || !playerController.isHistoryPlaybackGuardCurrent(guard)) return false
            return startNeteaseModeQueue(
                songs = songs,
                label = "猜你喜欢",
                playlistKey = KUGOU_GUESS_LIKE_PLAYLIST_KEY,
                guardCurrent = { playerController.isHistoryPlaybackGuardCurrent(guard) },
                requestCurrent = requestCurrent,
            )
        } finally {
            kugouGuessBusy.value = false
        }
    }

    internal suspend fun playQqGuessLike(requestCurrent: () -> Boolean): Boolean {
        if (playerController.queuePlaylistKey.value == QQ_GUESS_LIKE_PLAYLIST_KEY) {
            playerController.togglePlay()
            return true
        }
        if (qqGuessBusy.value || qqBrushBusy.value) return false
        val guard = playerController.captureHistoryPlaybackGuard()
        qqGuessBusy.value = true
        try {
            val songs = platformDiscoveryRepository.loadQqGuessLikeSongs(firstPlay = true)
            currentCoroutineContext().ensureActive()
            if (!requestCurrent() || !playerController.isHistoryPlaybackGuardCurrent(guard)) return false
            return startNeteaseModeQueue(
                songs = songs,
                label = "猜你喜欢",
                playlistKey = QQ_GUESS_LIKE_PLAYLIST_KEY,
                guardCurrent = { playerController.isHistoryPlaybackGuardCurrent(guard) },
                requestCurrent = requestCurrent,
            )
        } finally {
            qqGuessBusy.value = false
        }
    }

    fun selectQqBrushOption(option: QqBrushOption) {
        viewModelScope.launch {
            platformDiscoveryRepository.selectQqBrush(option)
        }
    }

    internal suspend fun playQqBrush(requestCurrent: () -> Boolean): Boolean =
        startQqBrush(qqBrushSelection.value, forceRestart = false, requestCurrent = requestCurrent)

    private suspend fun startQqBrush(
        selection: QqBrushSelection,
        forceRestart: Boolean,
        requestCurrent: () -> Boolean,
    ): Boolean {
        if (!forceRestart && playerController.queuePlaylistKey.value == selection.playlistKey) {
            playerController.togglePlay()
            return true
        }
        if (qqGuessBusy.value || qqBrushBusy.value) return false
        val guard = playerController.captureHistoryPlaybackGuard()
        qqBrushBusy.value = true
        try {
            val songs = platformDiscoveryRepository.loadQqBrushSongs(selection, firstPlay = true)
            currentCoroutineContext().ensureActive()
            if (!requestCurrent() || !playerController.isHistoryPlaybackGuardCurrent(guard)) return false
            return startNeteaseModeQueue(
                songs = songs,
                label = "QQ 刷歌 · ${selection.label}",
                playlistKey = selection.playlistKey,
                guardCurrent = { playerController.isHistoryPlaybackGuardCurrent(guard) },
                requestCurrent = requestCurrent,
            )
        } finally {
            qqBrushBusy.value = false
        }
    }

    internal suspend fun playBodianMode(mode: BodianDiscoveryMode, requestCurrent: () -> Boolean): Boolean {
        if (playerController.queuePlaylistKey.value == mode.playlistKey) {
            playerController.togglePlay()
            return true
        }
        if (bodianBusyMode.value != null) return false
        val guard = playerController.captureHistoryPlaybackGuard()
        bodianBusyMode.value = mode
        try {
            val songs = platformDiscoveryRepository.loadBodianModeSongs(mode, nextPage = false)
            currentCoroutineContext().ensureActive()
            if (!requestCurrent() || !playerController.isHistoryPlaybackGuardCurrent(guard)) return false
            return startNeteaseModeQueue(
                songs = songs,
                label = mode.title,
                playlistKey = mode.playlistKey,
                guardCurrent = { playerController.isHistoryPlaybackGuardCurrent(guard) },
                requestCurrent = requestCurrent,
            )
        } finally {
            if (bodianBusyMode.value == mode) bodianBusyMode.value = null
        }
    }

    private fun observePlatformDaily(
        source: MusicSource,
        loggedIn: MutableStateFlow<Boolean>,
        count: MutableStateFlow<Int?>,
        songs: MutableStateFlow<List<Song>>,
    ) {
        val contentPart = when (source) {
            MusicSource.QQ -> HomeContentPart.QQ
            MusicSource.QISHUI -> HomeContentPart.QISHUI
            MusicSource.BODIAN -> HomeContentPart.BODIAN
            else -> HomeContentPart.KUGOU
        }
        viewModelScope.launch {
            var currentAccountId = ""
            combine(
                platformAccountRepository.session(source)
                    .map { session ->
                        if (session == null || !session.loggedIn) ""
                        else if (source == MusicSource.QISHUI) {
                            session.userId.ifBlank {
                                session.credentialGeneration.takeIf(String::isNotBlank)?.let { "pending:$it" }.orEmpty()
                            }
                        } else session.userId
                    },
                recommendationWindow,
            ) { accountId, window -> accountId to window }
                .distinctUntilChanged()
                .collectLatest { (active, window) ->
                    contentPending(contentPart)
                    loggedIn.value = active.isNotBlank()
                    if (active.isBlank()) {
                        recommendationMosaicSnapshots.update { it - source }
                        currentAccountId = ""
                        count.value = null
                        songs.value = emptyList()
                        contentLoaded(contentPart)
                        return@collectLatest
                    }
                    if (source == MusicSource.QISHUI && active.startsWith("pending:")) {
                        try {
                            val loaded = platformAccountRepository.loadDailySongs(source)
                            if (loaded.isNotEmpty() && songs.value.isEmpty()) {
                                songs.value = loaded
                                count.value = loaded.size
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            if (songs.value.isEmpty()) count.value = -1
                        } finally {
                            contentLoaded(contentPart)
                        }
                        return@collectLatest
                    }
                    if (currentAccountId != active || source == MusicSource.QQ) {
                        // The QQ collector is restarted for each account/window pair.
                        recommendationMosaicSnapshots.update { it - source }
                        currentAccountId = active
                        count.value = null
                        songs.value = emptyList()
                    }
                    if (source == MusicSource.QQ) {
                        observeQqDailyPreview(active, window, platformAccountRepository.dailySongsPreview(source),
                            load = { platformAccountRepository.loadDailySongs(source) }) { preview ->
                            val rows = preview?.songs.orEmpty()
                            updateMosaicSnapshot(source, active, window, rows, preview)
                            songs.value = rows
                            count.value = preview?.songs?.size ?: -1
                            contentLoaded(contentPart)
                        }
                        return@collectLatest
                    }
                    if (active.isNotBlank()) {
                        try {
                            loadWithRecommendationPreview(active, platformAccountRepository.dailySongsPreview(source),
                                load = { platformAccountRepository.loadDailySongs(source) },
                                publish = {
                                    updateMosaicSnapshot(source, active, window, it,
                                        platformAccountRepository.dailySongsPreview(source).value)
                                    songs.value = it
                                    count.value = it.size
                                    contentLoaded(contentPart)
                                })
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            if (songs.value.isEmpty()) count.value = -1
                            contentLoaded(contentPart)
                        }
                    }
                }
        }
    }

    internal fun canOpenQqDaily(identity: RecommendationMosaicIdentity?, displayed: List<Song>): Boolean {
        if (identity == null) return displayed.isEmpty()
        val window = DailyRecommendationRefresh.currentWindowDate()
        return identity.windowDate == window && platformAccountRepository.dailySongsPreview(MusicSource.QQ).value
            .matchesQqDailyBatch(identity.accountId, window, displayed)
    }

    private fun updateMosaicSnapshot(source: MusicSource, accountId: String, window: LocalDate,
        songs: List<Song>, preview: RecommendationPreview<Song>?) {
        val snapshot = preview?.takeIf { it.accountId == accountId && it.windowDate == window &&
            it.songs == songs && (songs.isNotEmpty() || source == MusicSource.QQ) }?.let {
            RecommendationMosaicSnapshot(RecommendationMosaicIdentity(source.name, accountId, it.windowDate), songs)
        }
        recommendationMosaicSnapshots.update { snapshots ->
            if (snapshot == null) snapshots - source else snapshots + (source to snapshot)
        }
    }

    internal suspend fun playPluginRecommendation(card: PluginHomeCard, requestCurrent: () -> Boolean) {
        val source = activePluginSource.value ?: return
        val sourceKey = "plugin:${source.id}"
        if (!requestCurrent() || browsingSource.value?.key != sourceKey) return
        val home = pluginHomeState.value
        if (home.pluginId != source.id || home.scope != source.scope || home.contentHash != source.contentHash || card !in home.cards) return
        if (card.playlist.platformData["pluginId"] != source.id || pluginRecommendationPlaying.value == card.playlist.id) return
        val generation = ++recommendationPlayGeneration
        recommendationPlayJob?.cancel()
        recommendationPlayJob = currentCoroutineContext()[Job]
        recommendationPlaying.value = null
        pluginRecommendationPlaying.value = card.playlist.id
        recommendationPlaybackNotice.value = null
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        fun stillCurrent(): Boolean {
            val current = activePluginSource.value ?: return false
            return requestCurrent() && generation == recommendationPlayGeneration && browsingSource.value?.key == sourceKey &&
                current.id == source.id && current.scope == source.scope && current.contentHash == source.contentHash &&
                source.hasLiveScope(current.liveScopeForCache()) && playerController.isHistoryPlaybackGuardCurrent(playerGuard)
        }
        try {
            val songs = pluginAppRepository.playlistSongs(card.playlist)
            currentCoroutineContext().ensureActive()
            if (!stillCurrent()) return
            check(songs.all { it.source == MusicSource.PLUGIN && it.pluginId == source.id }) { "推荐歌曲来源已变化，请刷新后重试" }
            val index = collectionPlaybackStartIndex(songs.size, playerController.playMode.value)
                ?: error("这个推荐暂无可播放歌曲")
            val resolution = remoteMusicRepository.resolvePlayback(songs[index])
            currentCoroutineContext().ensureActive()
            if (!stillCurrent() || resolution.externalStarted) return
            val label = "${source.name} · ${card.playlist.name}"
            val key = "PLUGIN:${card.playlist.id}"
            val playable = resolution.song
            if (playable == null) {
                if (!playerController.playAfterUnavailable(songs, index, resolution, label,
                        playlistKey = key, playlistArtworkUrl = card.playlist.artworkUrl)) {
                    error(resolution.message ?: "这首歌暂时无法播放")
                }
            } else if (playerController.playOnlineQueue(songs, index, playable, label,
                    playlistKey = key, playlistArtworkUrl = card.playlist.artworkUrl)) {
                recommendationPlaybackNotice.value = resolution.message
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (stillCurrent()) recommendationPlaybackNotice.value = error.message ?: "此推荐暂时无法播放，请稍后重试"
        } finally {
            if (generation == recommendationPlayGeneration) {
                recommendationPlayJob = null
                pluginRecommendationPlaying.value = null
            }
        }
    }

    suspend fun playSession(session: RecentSession, requestCurrent: () -> Boolean): Boolean {
        val source = browsingSource.value ?: return false
        if (source.key != null && recentPlaybackSourceKey(session, pluginAppRepository::pluginIdForPlaylist) != source.key) return false
        val guard = playerController.captureHistoryPlaybackGuard()
        val target = session.songs.getOrNull(session.index)
        val requestedOwner = target?.let(playerController::recentAccountOwner)
        val pluginAccountRevision = playerController.recentAccountRevision.value.takeIf { target?.source == MusicSource.PLUGIN }
        val latestSession = lastSession.value
        val effectivePositionMs = if (latestSession != null &&
            latestSession.playlistKey == session.playlistKey &&
            latestSession.source == session.source &&
            latestSession.index == session.index &&
            latestSession.songIds == session.songIds
        ) latestSession.positionMs else session.positionMs
        return restoreRecentPlayback(session, ::loadLocalHistorySongs, { remoteMusicRepository.resolvePlayback(it) },
            stillCurrent = { requestCurrent() && browsingSource.value == source && playerController.isHistoryPlaybackGuardCurrent(guard) &&
                (pluginAccountRevision == null || playerController.recentAccountRevision.value == pluginAccountRevision) &&
                target?.let(playerController::recentAccountOwner) == requestedOwner &&
                recentSessionBelongsToCurrentAccount(session, playerController::recentAccountOwner) },
        ) { queue, playable ->
            val label = session.source.ifBlank { "播放队列" }
            if (playable != null) {
                playerController.playOnlineQueue(queue.songs, queue.index, playable, source = label,
                    startPositionMs = effectivePositionMs, playlistKey = session.playlistKey,
                    playlistArtworkUrl = session.playlistArtworkUrl, restoringSavedQueue = true)
            } else {
                playerController.playQueue(queue.songs, queue.index, source = label, startPositionMs = effectivePositionMs,
                    playlistKey = session.playlistKey, playlistArtworkUrl = session.playlistArtworkUrl, restoringSavedQueue = true)
            }
        }
    }

    fun moveHomeModule(module: HomeModule, target: HomeModule) {
        viewModelScope.launch { recommendationLayoutRepository.moveHomeModule(module, target) }
    }

    fun hideHomeModule(module: HomeModule) {
        viewModelScope.launch { recommendationLayoutRepository.hideHomeModule(module) }
    }

    fun addHomeModule(module: HomeModule, before: HomeModule?, placementMessage: String?) {
        viewModelScope.launch {
            try {
                recommendationLayoutRepository.addHomeModule(module, before)
                if (placementMessage != null) AppNoticeCenter.post(placementMessage)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.postFailure("主页卡片未能保存，请重试", error)
            }
        }
    }

    private suspend fun loadLocalHistorySongs(): List<Song> = localHistoryLoadLock.withLock {
        val songs = try {
            musicRepository.loadSongsForPlayback()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        allSongs.value = songs
        mutableContentReadiness.update { it.copy(localHistoryLoaded = true) }
        songs
    }

    private companion object {
        const val NETEASE_FM_PLAYLIST_KEY = com.songguomusic.app.data.remote.NETEASE_PERSONAL_FM_PLAYLIST_KEY
        const val NETEASE_HEARTBEAT_PLAYLIST_KEY = "NETEASE:HEARTBEAT"
    }
}
