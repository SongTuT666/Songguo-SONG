@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.songguomusic.app.player

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.app.ForegroundServiceStartNotAllowedException
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.metadata.MetadataRenderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import com.songguomusic.app.network.NetworkQualityAdvisor
import com.songguomusic.app.network.SongHttpClients
import com.songguomusic.app.data.db.RecentDao
import com.songguomusic.app.data.db.RecentPlayEntity
import com.songguomusic.app.data.model.CrossSourceMatchCandidate
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_ACTUAL_STREAM_TYPE_KEY
import com.songguomusic.app.data.model.PreferredAudioSourceRecord
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_BITRATE_KEY
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_CAP_KEY
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.actualAudioRemoteId
import com.songguomusic.app.data.model.actualAudioSource
import com.songguomusic.app.data.model.actualAudioSourceLabel
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.defaultPlaybackQuality
import com.songguomusic.app.data.model.effectiveAudioSource
import com.songguomusic.app.data.model.entitlementDeniedPlaybackQualities
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.data.model.isUsingAlternateAudioSource
import com.songguomusic.app.data.model.mergeEntitlementDeniedQualities
import com.songguomusic.app.data.model.mergePlaybackQualityAvailability
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.playbackQualityCap
import com.songguomusic.app.data.model.playbackQualityLongLabel
import com.songguomusic.app.data.model.playbackQualityRank
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.requestedPlaybackQuality
import com.songguomusic.app.data.model.supportsPlaybackQuality
import com.songguomusic.app.data.model.unavailablePlaybackQualities
import com.songguomusic.app.data.model.withoutAlternateAudioSource
import com.songguomusic.app.data.remote.PlaybackFailureKind
import com.songguomusic.app.data.remote.hasFreshNeteaseQualityCatalog
import com.songguomusic.app.data.remote.withNeteaseAvailabilityFrom
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import com.songguomusic.app.data.listening.ListeningRecordRepository
import com.songguomusic.app.data.listening.ListeningTrackMetadata
import com.songguomusic.app.data.remote.NETEASE_PERSONAL_FM_PLAYLIST_KEY
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.QishuiSongProvider
import com.songguomusic.app.player.listening.*
import com.songguomusic.app.player.history.HistoryPlaybackGuard
import com.songguomusic.app.player.history.HistoryReplayEngine
import com.songguomusic.app.player.history.historyReplayDayQueueSource
import com.songguomusic.app.player.history.historyReplayTrackMatches
import com.songguomusic.app.player.history.planHistorySingleReplay
import com.songguomusic.app.player.history.restoredHistoryReplayDay
import com.songguomusic.app.data.prefs.PlaybackSessionRepository
import com.songguomusic.app.data.prefs.RecentSession
import com.songguomusic.app.data.prefs.recentQueueSourceKey
import com.songguomusic.app.data.prefs.recentSourceKey
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.AudioDecoderPreference
import com.songguomusic.app.data.prefs.PlaybackInterruptionSettings
import com.songguomusic.app.data.prefs.MAX_NEIGHBOR_PREFETCH_COUNT
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.data.local.resolveSavedPlaybackQueue
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.ui.components.warmPlayerAndSharedArtwork
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.usesPrivatePlaybackAccount
import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.songguomusic.app.data.prefs.AudioTransitionMode
import com.songguomusic.app.player.fusion.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.ZoneId
import java.security.MessageDigest
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton


/** Session restore/persistence, listening history ledger, history day replay, sleep timer, and service runtime hooks. */
internal fun PlayerController.restoreSavedPlayMode() {
    val modeRestoreVersion = explicitPlayModeVersion
    playModeRestoreJob = scope.launch {
        val restoredMode = decodePlayMode(settingsRepository.playModeName.first())
        if (explicitPlayModeVersion != modeRestoreVersion) return@launch
        if (historyDayOriginalPlayMode != null) {
            historyDayOriginalPlayMode = restoredMode
            return@launch
        }
        // Restore the observable state without eagerly constructing ExoPlayer. The real player
        // inherits this mode in buildPlayer(), and session restore re-applies it after the
        // local/online queue type is known.
        if (restoredMode != _playMode.value) queueAdvance?.cancel()
        _playMode.value = restoredMode
        _repeatMode.value = if (restoredMode == PlayMode.REPEAT_ONE) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_ALL
        }
    }
}

internal fun PlayerController.observeListeningAccounts() {
    scope.launch {
        musicPlugins.accountChanges.collect { pluginId ->
            mutableRecentAccountRevision.value++
            if (fusionPair?.let { queueSongs.getOrNull(it.index)?.pluginId == pluginId ||
                    queueSongs.getOrNull(it.next)?.pluginId == pluginId } == true) {
                fusionPreparation.forget()
                cancelFusion(realign = true)
                audioFadeController.releasePreArmedIncoming()
            }
            if (_currentSong.value?.pluginId == pluginId) {
                historyPlaybackIntentEpoch++
                submitListening(captureListeningState(), listeningClock.now(), ListeningBoundary(
                    UUID.randomUUID().toString(), ListeningBoundaryKind.ACCOUNT_SCOPE_CHANGED, lastListeningState,
                ))
            }
        }
    }
    scope.launch {
        var previousNeteaseKey: String? = null
        var observedNetease = false
        neteaseAccounts.session.flowOn(Dispatchers.IO).collect { session ->
            val source = MusicSource.NETEASE
            val neteaseKey = "${session?.profile?.userId}:${session?.profile?.vipType}:${session?.profile?.svipActive}:${session?.cookie?.hashCode()}"
            if (observedNetease && previousNeteaseKey != neteaseKey) {
                invalidateSourcePlaybackStreams(source, reResolveIfTrialOrFailed = true)
            }
            previousNeteaseKey = neteaseKey
            observedNetease = true
            val account = when {
                // This API also emits null after an unreadable session; it cannot prove logout.
                session == null -> ListeningAccountScope.Unresolved(source.name)
                session.profile.userId > 0 -> ListeningAccountScope.Online(source.name, session.profile.userId.toString())
                else -> ListeningAccountScope.Unresolved(source.name)
            }
            updateListeningAccount(source, account)
        }
    }
    MusicSource.entries.filter { it != MusicSource.LOCAL && it != MusicSource.NETEASE && it != MusicSource.PLUGIN }.forEach { source ->
        scope.launch {
            var previousQishui: PlatformSession? = null
            var observedQishui = false
            var previousPlatformKey: String? = null
            var observedPlatform = false
            platformAccounts.session(source).flowOn(Dispatchers.IO).collect { session ->
                if (source == MusicSource.QISHUI) {
                    val changed = observedQishui && !sameQishuiPlaybackAccount(previousQishui, session)
                    val gainedAccess = gainedQishuiPlaybackAccess(previousQishui, session)
                    qishuiLoginActive = session?.loggedIn == true
                    previousQishui = session
                    observedQishui = true
                    if (changed) refreshQishuiPlaybackAccount()
                    else if (gainedAccess && _currentSong.value?.needsQishuiTrialRefresh(qishuiLoginActive) == true) {
                        invalidateSourcePlaybackStreams(MusicSource.QISHUI, reResolveIfTrialOrFailed = true)
                    }
                }
                if (source == MusicSource.QQ) {
                    val changed = qqPlaybackAccountObserved && !sameQqPlaybackAccount(qqPlaybackAccount, session)
                    qqPlaybackAccount = session
                    qqPlaybackAccountObserved = true
                    if (changed) refreshQqPlaybackAccount()
                }
                if (source == MusicSource.KUGOU || source == MusicSource.BODIAN) {
                    val platformKey = "${session?.loggedIn}:${session?.userId}:${session?.credentialGeneration}:${session?.vipType}:${session?.kugouEdition}:${session?.checkedInToday}"
                    if (observedPlatform && previousPlatformKey != platformKey) {
                        invalidateSourcePlaybackStreams(source, reResolveIfTrialOrFailed = true)
                    }
                    previousPlatformKey = platformKey
                    observedPlatform = true
                }
                val account = when {
                    session == null -> ListeningAccountScope.Unresolved(source.name)
                    !session.loggedIn -> ListeningAccountScope.Guest(source.name)
                    session.userId.isNotBlank() -> ListeningAccountScope.Online(source.name, session.userId)
                    else -> ListeningAccountScope.Unresolved(source.name)
                }
                updateListeningAccount(source, account)
            }
        }
    }
}

internal fun PlayerController.updateListeningAccount(source: MusicSource, account: ListeningAccountScope) {
    if (listeningAccountScopes[source] == account) return
    val before = captureListeningState()
    val sampledAt = listeningClock.now()
    listeningAccountScopes[source] = account
    mutableRecentAccountRevision.value++
    if (_currentSong.value?.source == source) {
        submitListening(
            captureListeningState(), sampledAt,
            ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.ACCOUNT_SCOPE_CHANGED, before),
        )
    }
}

internal fun PlayerController.recentAccountOwnerImpl(song: Song): String? {
    val sourceKey = song.recentSourceKey() ?: return null
    val account = when (song.source) {
        MusicSource.LOCAL -> return null
        MusicSource.PLUGIN -> musicPlugins.accountScope(song.pluginId.orEmpty())
        else -> when (val scope = listeningAccountScopes[song.source]) {
            is ListeningAccountScope.Online -> "account:${scope.userId}"
            is ListeningAccountScope.Guest -> "guest"
            else -> return null
        }
    }
    return "$sourceKey|$account"
}

internal fun PlayerController.verifiedQueueRecentOwner(songs: List<Song>, ids: List<Long>): String? {
    val source = recentQueueSourceKey(ids, songs) ?: return null
    return queueRecentAccountOwner?.takeIf { it.startsWith("$source|") }
}

internal fun PlayerController.listeningTrackIdentity(song: Song): TrackIdentity? = if (song.isLocal) {
    listeningDeviceScope?.let { device -> TrackIdentity.Local(device, song.id) }
} else {
    TrackIdentity.Online(song.sourceIdentity, song.remoteId?.takeIf(String::isNotBlank) ?: song.id.toString(),
        song.remoteId.isNullOrBlank())
}

internal fun PlayerController.captureListeningState(): ListeningPlaybackState {
    val song = _currentSong.value
    val active = playerInstance?.takeIf { player ->
        val item = player.currentMediaItem
        song != null && item != null && item.mediaId == song.stableKey &&
            (song.source != MusicSource.QQ || item.mediaMetadata.extras?.getString(SYSTEM_FAVORITE_ROW_KEY) == song.platformRowKey())
    }
    val uid = queueItemUids.getOrNull(currentQueueIndex())
    val scope = listeningDeviceScope
    val identity = song?.let({ listeningTrackIdentity(it) })
    val account = song?.let {
        if (it.isLocal) scope?.let { device -> ListeningAccountScope.Local(device) }
        else if (it.source == MusicSource.PLUGIN) {
            val owner = musicPlugins.accountScope(it.pluginId.orEmpty())
            if (owner == "guest") ListeningAccountScope.Guest(it.sourceIdentity)
            else ListeningAccountScope.Online(it.sourceIdentity, owner)
        }
        else listeningAccountScopes[it.source] ?: ListeningAccountScope.Unresolved(it.source.name)
    }
    val context = if (identity != null && account != null && uid != null) {
        ListeningContext(identity, account, uid, listeningGeneration)
    } else null
    return ListeningPlaybackState(
        context = context,
        isActuallyPlaying = active?.isPlaying == true,
        positionMs = active?.takeIf { it.mediaItemCount > 0 }?.currentPosition?.coerceAtLeast(0L) ?: _positionMs.value.coerceAtLeast(0L),
        completeDurationMs = song?.durationMs?.takeIf { it > 0L },
        mediaDurationMs = active?.duration?.takeIf { it > 0L },
        isTrial = song?.isTrial == true,
    )
}

internal fun PlayerController.listeningMetadata(): ListeningTrackMetadata? = _currentSong.value?.let { song ->
    val coverUri = if (song.isLocal) {
        song.albumId.takeIf { it > 0L }?.let { ContentUris.withAppendedId(Song.ARTWORK_BASE_URI, it).toString() }
    } else {
        song.remoteArtworkUrl?.takeIf(String::isNotBlank)
    }
    ListeningTrackMetadata(song.title, song.artist, song.album, coverUri)
}

internal fun PlayerController.listeningInput(
    state: ListeningPlaybackState,
    sampledAt: ListeningTime = listeningClock.now(),
    boundary: ListeningBoundary? = null,
): ListeningInput {
    lastListeningState = state
    lastListeningTime = sampledAt
    return ListeningInput(listeningProcessId, ++listeningInputSequence, state, boundary, sampledAt)
}

internal fun PlayerController.submitListening(
    state: ListeningPlaybackState = captureListeningState(),
    sampledAt: ListeningTime = listeningClock.now(),
    boundary: ListeningBoundary? = null,
    fromPositionTicker: Boolean = false,
) {
    listeningRecorder.submit(listeningInput(state, sampledAt, boundary), listeningMetadata())
    if (!fromPositionTicker) wakePositionTicker()
}

internal fun PlayerController.listeningIntent(reason: ListeningEndReason, before: ListeningPlaybackState = captureListeningState()) {
    val time = listeningClock.now()
    listeningGeneration++
    listeningSemanticPending = true
    listeningEnded = false
    val after = before.copy(isActuallyPlaying = false, context = before.context?.copy(playbackGeneration = listeningGeneration))
    submitListening(after, time, ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.INTENT_CHANGED, before, reason))
}

internal fun PlayerController.endListening(reason: ListeningEndReason) {
    val before = captureListeningState()
    listeningSemanticPending = true
    listeningEnded = true
    submitListening(
        before.copy(isActuallyPlaying = false), listeningClock.now(),
        ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.END, before, reason),
    )
}

internal fun PlayerController.resourceListeningBoundary(before: ListeningPlaybackState, time: ListeningTime) {
    listeningSemanticPending = true
    submitListening(captureListeningState(), time, ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.RESOURCE_REPLACED, before))
}

internal fun PlayerController.nextQueueItemUid(): String = "$listeningProcessId:${++queueItemUidSequence}"

internal fun PlayerController.resetListeningQueue(restoringPlaylist: String? = null) {
    resetPersonalFmExtension()
    historyPlaybackIntentEpoch++
    firstOnlineQueuePrefetchUid = null
    queueItemUids.clear()
    queueUrlResolvedAtMs.clear()
    conflictingQishuiItemUids.clear()
    queueSongs.forEach { song ->
        val uid = nextQueueItemUid()
        queueItemUids += uid
        if (song.conflictsWithQishuiPlaylist(restoringPlaylist)) conflictingQishuiItemUids += uid
    }
}

internal fun PlayerController.restoreSessionImpl() {
    if (startupRestoreJob?.isActive == true) return
    if (queueSongs.isNotEmpty()) {
        _sessionMetadataReady.value = true
        return // 本次进程已播放过，不覆盖
    }
    startupActions.begin()
    startupRestoreJob = scope.launch(start = CoroutineStart.LAZY) {
        try {
            val startup = try {
                playbackSessionRepository.startupSession.first()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Failed to read startup session preview", error)
                null
            }
            if (queueSongs.isNotEmpty() || _currentSong.value != null) {
                _sessionMetadataReady.value = true
                return@launch
            }
            if (startup != null) {
                startupPreviewKey = startup.song.stableKey
                _currentSong.value = startup.song.restoredQueueMetadata(startup.playlistKey)
                _queueSource.value = startup.source
                _queuePlaylistKey.value = startup.playlistKey
                queuePlaylistArtworkUrl = null
                _positionMs.value = startup.positionMs
                _durationMs.value = startup.song.durationMs.coerceAtLeast(0L)
            }
            val session = try {
                playbackSessionRepository.session.first()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Failed to read saved playback session", error)
                null
            }
            if (session == null) {
                if (queueSongs.isEmpty() && _currentSong.value?.stableKey == startupPreviewKey) {
                    _currentSong.value = null
                }
                _sessionMetadataReady.value = true
                return@launch
            }
            val restored = try {
                resolveSavedPlaybackQueue(session.songs, session.songIds, session.index, session.playlistKey,
                    musicRepository::loadSongsForPlayback)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (restored == null) {
                if (queueSongs.isEmpty() && _currentSong.value?.stableKey == startupPreviewKey) {
                    _currentSong.value = null
                }
                _sessionMetadataReady.value = true
                return@launch
            }

            val index = restored.index
            val songs = restored.songs.map { it.restoredQueueMetadata(session.playlistKey) }
            // Publishing our own preview is not a user-selected queue. A replacement queue is.
            if (queueSongs.isNotEmpty() ||
                (_currentSong.value != null && _currentSong.value?.stableKey != startupPreviewKey)) {
                _sessionMetadataReady.value = true
                return@launch
            }
            val position = session.positionMs
            val expectedKeys = songs.map(Song::stableKey)
            queueSongs.clear()
            queueSongs.addAll(songs)
            resetListeningQueue(restoringPlaylist = session.playlistKey)
            val itemUid = queueItemUids[index]
            _queueSource.value = session.source
            _queuePlaylistKey.value = session.playlistKey
            _historyReplayDay.value = restoredHistoryReplayDay(
                session.source, session.playlistKey, session.orderedHistoryDay, session.replayEpochDay,
            )
            queuePlaylistArtworkUrl = null
            queueRecentAccountOwner = session.accountOwner
            _queue.value = songs
            _currentSong.value = songs[index]
            _positionMs.value = position
            _durationMs.value = songs[index].durationMs.coerceAtLeast(0L)
            // Visible metadata never waits for favourite restoration, play mode, or a URL.
            startupFavoriteRestorer.restore(songs[index])
            playModeRestoreJob?.join()
            if (queueItemUids.getOrNull(index) != itemUid || queueSongs.map(Song::stableKey) != expectedKeys ||
                _currentSong.value?.stableKey != songs[index].stableKey) {
                _sessionMetadataReady.value = true
                return@launch
            }
            _sessionMetadataReady.value = true
            val nativeLocalQueue = songs.all(Song::isLocal) && conflictingQishuiItemUids.isEmpty()
            lazyOnlineQueueIndex = if (nativeLocalQueue) null else index
            configureHistoryDayOrder(session.orderedHistoryDay)
            // Re-apply after the queue type is known: online lazy queues intentionally use
            // Media3 repeat-off while their logical loop/shuffle is handled by this controller.
            applyPlayMode(_playMode.value, persist = false)
            if (!nativeLocalQueue) maybeExtendPersonalFmQueue(index)
            Log.d(TAG, "restoreSession metadata: ${songs.size} songs, index=$index, pos=$position")
            checkpointWriter.enqueue { playbackSessionRepository.ensureStartupSong(session) }

            if (nativeLocalQueue) {
                preservedTransitionPositionMs = songs[index].stableKey to position
                player.setMediaItems(songs.map { it.toMediaItem() }, index, position)
                player.prepare() // 只准备不播放，保持暂停
                updateCurrentSong()
                _positionMs.value = position
                dispatchStartupActions()
                return@launch
            }

            // An early tap is an explicit intent against the full queue, never the preview.
            // Its existing recovery path resolves/prepares the requested item only once.
            if (dispatchStartupActions()) return@launch

            // 在线队列先只解析当前歌曲。播放条、播放页和队列元数据已经显示，
            // 无需等待整份歌单逐首换取短期播放地址。
            val selectedIndex = currentQueueItemIndex(queueItemUids, lazyOnlineQueueIndex, itemUid) ?: return@launch
            val request = advanceLazyOnlineQueueRequest()
            val restoring = queueSongs[selectedIndex]
            if (!restoring.isUsingAlternateAudioSource && unavailableQueueRow(restoring, selectedIndex) != null) return@launch
            readSelectedPlayback(restoring, request, itemUid) { account ->
                val selection = PendingQueueSelection(request, itemUid, account.takeIf { restoring.source == MusicSource.QQ })
                val explicitOfflineKey = restoring.platformData[PLAYBACK_OFFLINE_CACHE_KEY]?.takeIf(::isAudioDiskCacheKey)
                val offlineReady = when {
                    explicitOfflineKey != null -> offlineAudioCacheIndex.findCompleteByCacheKey(explicitOfflineKey)?.toOfflinePlayableSong(restoring)
                    !restoring.isLocal && !networkQualityAdvisor.isConnected() -> offlineAudioCacheIndex.findCompleteEntry(restoring.stableKey)?.toOfflinePlayableSong(restoring)
                    else -> null
                }
                val resolution = offlineReady
                    ?: remoteMusicRepository.resolvePlayback(restoring).song
                    ?: offlineAudioCacheIndex.findCompleteEntry(restoring.stableKey)?.toOfflinePlayableSong(restoring)
                    ?: return@readSelectedPlayback
                val liveIndex = selection.index(lazyOnlineQueueRequest, qqPlaybackAccountRevision, queueItemUids, lazyOnlineQueueIndex) ?: return@readSelectedPlayback
                val row = queueSongs[liveIndex]
                val playable = if (row.source == MusicSource.QQ) authorizedQqQueueSong(row, resolution, queueSongs) ?: return@readSelectedPlayback else resolution
                queueSongs[liveIndex] = playable
                markQueueUrlResolved(itemUid, playable)
                _queue.value = queueSongs.toList()
                _currentSong.value = playable
                val installPosition = if (row.source == MusicSource.QQ) _positionMs.value else position
                val streamCacheKey = resolveStreamCacheKey(playable)
                registerPlayableForOfflineCache(playable, streamCacheKey)
                preservedTransitionPositionMs = playable.stableKey to installPosition
                pendingResumeSeekTarget = (playable.stableKey to installPosition).takeIf { installPosition > 1_500L }
                pendingResumeSeekIssued = false
                player.setMediaItems(listOf(playable.toMediaItem(streamCacheKey)), 0, installPosition)
                player.repeatMode = if (_playMode.value == PlayMode.REPEAT_ONE) {
                    Player.REPEAT_MODE_ONE
                } else {
                    Player.REPEAT_MODE_OFF
                }
                player.prepare()
                _positionMs.value = installPosition
                prefetchOnlineQueueAround(liveIndex)
            }
        } finally {
            startupPreviewKey = null
            _sessionMetadataReady.value = true
            startupActions.abandon()
        }
    }
    startupRestoreJob?.start()
}

internal fun PlayerController.triggerAutoPlayOnAppLaunchImpl(isForegroundActivity: () -> Boolean) {
    val pauseRevAtLaunch = explicitPauseRevision
    scope.launch {
        val enabled = try {
            settingsRepository.autoPlayOnLaunch.first()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!shouldAutoPlayOnAppLaunch(
                enabled = enabled,
                isForegroundActivity = isForegroundActivity(),
                pausedDuringLaunch = explicitPauseRevision != pauseRevAtLaunch,
                alreadyPlaying = _isPlaying.value || miniPlayPauseShowsPause.value,
                hasPendingPlayback = hasPendingStartupPlayback,
                sessionMetadataReady = _sessionMetadataReady.value,
                hasRestorableQueue = queueSongs.isNotEmpty() || _currentSong.value != null,
            )
        ) {
            return@launch
        }
        val startIfStillEligible: () -> Unit = {
            if (shouldAutoPlayOnAppLaunch(
                    enabled = true,
                    isForegroundActivity = isForegroundActivity(),
                    pausedDuringLaunch = explicitPauseRevision != pauseRevAtLaunch,
                    alreadyPlaying = _isPlaying.value || miniPlayPauseShowsPause.value,
                    hasPendingPlayback = hasPendingStartupPlayback,
                    sessionMetadataReady = _sessionMetadataReady.value,
                    hasRestorableQueue = queueSongs.isNotEmpty() || _currentSong.value != null,
                )
            ) {
                Log.d(TAG, "Auto-playing restored session on app launch")
                resumePlayback()
            }
        }
        if (deferStartupAction(startsPlayback = true, action = startIfStillEligible)) {
            return@launch
        }
        startIfStillEligible()
    }
}

internal fun PlayerController.deferStartupAction(startsPlayback: Boolean = true, action: () -> Unit): Boolean {
    if (!_sessionMetadataReady.value && queueSongs.isEmpty() && startupRestoreJob == null) {
        restoreSession()
    }
    return startupActions.defer(startsPlayback, action)
}

internal fun PlayerController.dispatchStartupActions(): Boolean = startupActions.finish()

internal fun PlayerController.replaceStartupRestoration() {
    startupActions.abandon()
    startupRestoreJob?.cancel()
    startupPreviewKey = null
    _sessionMetadataReady.value = true
}

internal fun PlayerController.playHistorySongIfCurrentImpl(guard: HistoryPlaybackGuard, song: Song): Boolean {
    if (!isHistoryPlaybackGuardCurrent(guard)) return false
    val orderedDay = historyDayOriginalPlayMode != null
    val replayDay = _historyReplayDay.value
    if (song.source == MusicSource.QQ) {
        val ids = song.qqSongIdentifiers()
        if (ids.id == null && ids.mid == null) return false
    }
    val plan = planHistorySingleReplay(queueSongs, currentQueueIndex(), song)
    val source = _queueSource.value.ifBlank { "历史回听" }
    return if (plan.songs.any { !it.isLocal }) {
        playOnlineQueue(plan.songs, plan.startIndex, song, source, playlistKey = _queuePlaylistKey.value,
            orderedHistoryDay = orderedDay, playlistArtworkUrl = queuePlaylistArtworkUrl, replayDay = replayDay)
    } else {
        playQueue(plan.songs, plan.startIndex, source = source, playlistKey = _queuePlaylistKey.value,
            orderedHistoryDay = orderedDay, playlistArtworkUrl = queuePlaylistArtworkUrl, replayDay = replayDay)
    }
}

/** Inserting next keeps native audio and the current position untouched. */
internal fun PlayerController.enqueueHistoryNextIfCurrentImpl(guard: HistoryPlaybackGuard, song: Song): Boolean {
    if (!isHistoryPlaybackGuardCurrent(guard)) return false
    if (queueSongs.isEmpty() || currentQueueIndex() !in queueSongs.indices || rejectQishuiPlayback(song)) return false
    playNext(song)
    return true
}

/** Caller must obtain the user's explicit day-queue replacement confirmation first. */
internal fun PlayerController.playHistoryDayIfCurrentImpl(guard: HistoryPlaybackGuard, songs: List<Song>, date: LocalDate): Boolean {
    if (!isHistoryPlaybackGuardCurrent(guard) || songs.isEmpty() || songs.size > HistoryReplayEngine.MAX_DAY_QUEUE_ITEMS) return false
    val source = historyReplayDayQueueSource(date)
    if (songs.any { !it.isLocal }) return playOnlineQueue(songs, 0, songs.first(), source, orderedHistoryDay = true, replayDay = date)
    return playQueue(songs, source = source, orderedHistoryDay = true, replayDay = date)
}

internal fun PlayerController.persistCurrentQueue(
    positionOverride: Long? = null,
    writeOnlineQueue: (suspend (PlaybackSessionRepository.Session, () -> RecentSession) -> Unit)? = null,
): Deferred<Unit>? {
    if (queueSongs.isEmpty()) return null
    val index = currentQueueIndex().coerceIn(0, queueSongs.lastIndex)
    val position = positionOverride ?: effectiveSavedPositionMs(playerInstance)
    val source = _queueSource.value
    val playlistKey = _queuePlaylistKey.value
    val playlistArtworkUrl = queuePlaylistArtworkUrl
    val snapshot = queueSongs.toList()
    val media = playerInstance?.takeIf { it.playWhenReady }?.currentMediaItem
    val conflicting = queueItemUids.getOrNull(index)?.let(conflictingQishuiItemUids::contains) == true
    val recordRecent = canRecordRecentQueueSelection(snapshot[index], conflicting,
        media?.mediaId, media?.mediaMetadata?.extras?.getString(SYSTEM_FAVORITE_ROW_KEY))
    val ids = snapshot.map(Song::id)
    val accountOwner = verifiedQueueRecentOwner(snapshot, ids)
    val orderedDaySnapshot = historyDayOriginalPlayMode != null
    val replayEpochDay = _historyReplayDay.value?.toEpochDay()
    return checkpointWriter.enqueue {
        val recent = {
            RecentSession(
                source = source,
                songIds = ids,
                index = index,
                positionMs = position,
                playedAt = System.currentTimeMillis(),
                songs = snapshot.map { it.copy(remoteStreamUrl = null) },
                playlistKey = playlistKey,
                playlistArtworkUrl = playlistArtworkUrl,
                accountOwner = accountOwner,
            )
        }
        if (writeOnlineQueue != null && recordRecent) {
            writeOnlineQueue(PlaybackSessionRepository.Session(ids, index, source, position, snapshot,
                playlistKey, orderedDaySnapshot, accountOwner, replayEpochDay), recent)
        } else {
            playbackSessionRepository.saveQueue(
                songs = snapshot,
                index = index,
                source = source,
                positionMs = position,
                playlistKey = playlistKey,
                orderedHistoryDay = orderedDaySnapshot,
                accountOwner = accountOwner,
                replayEpochDay = replayEpochDay,
                recentSession = if (recordRecent) recent() else null,
            )
        }
    }
}

internal fun PlayerController.configureHistoryDayOrder(enabled: Boolean) {
    if (enabled) {
        if (historyDayOriginalPlayMode == null) historyDayOriginalPlayMode = _playMode.value
        applyPlayMode(PlayMode.LIST_LOOP, persist = false)
    } else restoreHistoryDayPlayMode()
}

internal fun PlayerController.restoreHistoryDayPlayMode() {
    val original = historyDayOriginalPlayMode ?: return
    historyDayOriginalPlayMode = null
    applyPlayMode(original, persist = false)
}

internal fun PlayerController.setSleepTimerImpl(minutes: Int?, finishCurrentTrack: Boolean) {
    if (minutes == null || minutes <= 0) {
        ++sleepTimerGeneration
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        playerInstance?.setPauseAtEndOfMediaItems(false)
        _sleepTimerState.value = _sleepTimerState.value.asInactive()
        FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_SLEEP_TIMER)
        return
    }
    val targetEpochMs = System.currentTimeMillis() + minutes * 60_000L
    scheduleSleepTimerCountdown(targetEpochMs, minutes, finishCurrentTrack)
}

/** 修改“播完本曲再停止”；若计时已到，关闭该选项会立即停止。 */
internal fun PlayerController.setSleepTimerFinishCurrentTrackImpl(enabled: Boolean) {
    val current = _sleepTimerState.value
    if (current.waitingForTrackEnd && !enabled) {
        completeSleepTimerStop(playerInstance)
        _sleepTimerState.value = _sleepTimerState.value.copy(finishCurrentTrack = false)
        return
    }
    _sleepTimerState.value = current.copy(finishCurrentTrack = enabled)
}

/** Extends an active sleep timer from the Fluid Cloud / Live Update action without clearing finish-track preference. */
internal fun PlayerController.extendSleepTimerImpl(extraMinutes: Int) {
    if (extraMinutes <= 0) return
    val current = _sleepTimerState.value
    val now = System.currentTimeMillis()
    val remainingMs = if (current.waitingForTrackEnd) 0L else ((current.endEpochMs ?: now) - now).coerceAtLeast(0L)
    val extraMs = extraMinutes * 60_000L
    val targetEpochMs = now + remainingMs + extraMs
    val totalMinutes = ((remainingMs + extraMs + 59_999L) / 60_000L).toInt().coerceAtLeast(extraMinutes)
    scheduleSleepTimerCountdown(targetEpochMs, totalMinutes, current.finishCurrentTrack)
}

internal fun PlayerController.scheduleSleepTimerCountdown(targetEpochMs: Long, durationMinutes: Int, finishCurrentTrack: Boolean) {
    val generation = ++sleepTimerGeneration
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    playerInstance?.setPauseAtEndOfMediaItems(false)
    fluidLiveUpdates.get().attachSleepTimer(this)
    _sleepTimerState.value = SleepTimerState(
        endEpochMs = targetEpochMs,
        durationMinutes = durationMinutes,
        finishCurrentTrack = finishCurrentTrack,
        waitingForTrackEnd = false,
    )
    sleepTimerJob = scope.launch {
        while (true) {
            val remainingMs = targetEpochMs - System.currentTimeMillis()
            if (remainingMs <= 0L) break
            delay(minOf(remainingMs, 15_000L))
            if (generation != sleepTimerGeneration) return@launch
        }
        if (generation != sleepTimerGeneration) return@launch
        sleepTimerJob = null
        val activePlayer = playerInstance
        if (
            _sleepTimerState.value.finishCurrentTrack &&
            activePlayer?.playWhenReady == true &&
            activePlayer.mediaItemCount > 0
        ) {
            _sleepTimerState.value = _sleepTimerState.value.copy(
                endEpochMs = null,
                waitingForTrackEnd = true,
            )
            cancelFusion(realign = true)
            activePlayer.setPauseAtEndOfMediaItems(true)
            if (activePlayer.playbackState == Player.STATE_ENDED) {
                completeSleepTimerStop(activePlayer)
            }
        } else {
            completeSleepTimerStop(activePlayer)
        }
    }
}

internal fun PlayerController.describePlaybackRuntimeImpl(): String {
    val p = playerInstance
    val port = p?.let(fusionPorts::get)
    val mix = _mixStatus.value
    val vm = Runtime.getRuntime()
    val heapHeadroom = vm.maxMemory() - vm.totalMemory() + vm.freeMemory()
    return "mode=${audioFadeController.transitionMode} fusion=${port?.state} fusionMs=${port?.renderedMs} " +
        "mixStage=${mix?.stage} mixAi=${mix?.ai} mixPercent=${mix?.progress?.times(100f)?.toInt()} fusionAudibleMs=${port?.audibleMs} " +
        "fusionEntryMs=${port?.enteredMs} fusionResult=${port?.reuse} fusionPrepMs=${port?.prepareMs} " +
        "fusionReadMs=${port?.readMs} fusionParallel=${port?.parallelWindows} fusionCapacity=${port?.capacity} fusionSafetyMs=${port?.outputSafetyMs} " +
        "heapMaxMiB=${vm.maxMemory() shr 20} heapAvailableMiB=${heapHeadroom shr 20} " +
        "mixKind=${mix?.kind} fusionLastFailure=${port?.lastFailure} fusionStrategy=${port?.strategy} fusionRetries=${port?.retries} fusionWindowMs=${port?.windowMs} " +
        "fusionReadAheadMs=${port?.consumedAheadUs?.div(1000)} fusionExitMs=${port?.exitMs} fusionStartMs=${port?.startMs} fusionLengthMs=${port?.lengthMs} fusionGrid=${port?.grid} fusionChoice=${port?.choice} " +
        "fusionLayerMs=${port?.layerMs} fusionDualMs=${port?.dualMs} " +
        "fusionArmedPrint=${port?.offered?.get()?.printId} fusionAcceptedPrint=${port?.acceptedPrint} fusionAcceptedFrames=${port?.acceptedFrames} " +
        "pickupPrint=${port?.pickupPrint} pickupFrames=${port?.pickupFrames} pickupStatus=${port?.pickupStatus} pickupSync=${port?.pickupSync} " +
        "fusionCueMs=${port?.cueMs} fusionHandoffMs=${port?.handoffMs} " +
        "fusionJoins=${port?.joins} fusionPcm=${port?.playable} elapsedMs=${SystemClock.elapsedRealtime()} uptimeMs=${SystemClock.uptimeMillis()} " +
        "serviceAttached=$playbackServiceAttached playerPresent=${p != null} " +
        "uiPlaying=${_isPlaying.value} uiPositionMs=${_positionMs.value} uiDurationMs=${_durationMs.value} " +
        "clockIntervalMs=$positionTickerIntervalMs clockChecks=$positionTickerChecks " +
        "clockIdleSamplesSkipped=$positionTickerIdleSamplesSkipped listeningSequence=$listeningInputSequence " +
        "transitionPending=${_onlineTransitionPending.value} crossfadeHold=${_crossfadeForegroundHold.value} interruptionPending=${_interruptionResumePending.value} " +
        "lastPause=$lastPauseReason@$lastPauseEventElapsedMs focus=[${sharedAudioFocus.describeState()}] " +
        if (p == null) "" else "state=${p.playbackState} playWhenReady=${p.playWhenReady} " +
            "isPlaying=${p.isPlaying} suppression=${p.playbackSuppressionReason} " +
            "positionMs=${p.currentPosition} durationMs=${p.duration} bufferedPositionMs=${p.bufferedPosition} " +
            "mediaItems=${p.mediaItemCount} currentIdentityMatches=${p.currentMediaItem?.mediaId == _currentSong.value?.stableKey} " +
            "gain=${p.volume} overlap=${audioFadeController.isOverlapCrossfadeActive} ramp=${audioFadeController.isRampActive} " +
            "pausing=${audioFadeController.isFadingOutToPause} audioSession=${p.audioSessionId} " +
            "rendered=${p.audioDecoderCounters?.renderedOutputBufferCount} decoder=${_activeAudioDecoder.value?.kind} " +
            "visualObserver=${spectrumProcessor.hasActiveObserver} offloadDeferred=${activeAudioRenderer?.offloadDeferred} " +
            "${activeAudioRenderer?.outputDiagnostics?.describe().orEmpty()} errorCode=${p.playerError?.errorCode ?: 0}"
}

/** Confirm a fresh checkpoint before backup reads a coherent database snapshot. */
internal suspend fun PlayerController.flushForLocalBackupImpl() = listeningManagementMutex.withLock {
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
        val before = captureListeningState()
        submitListening(before, listeningClock.now(), ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.CHECKPOINT, before))
        listeningRecorder.flush()
        playerInstance?.let { flushPendingStats(_currentSong.value?.stableKey, it)?.await() }
        persistCurrentQueue()?.await()
    }
}

internal fun PlayerController.flushPendingStats(songStableKey: String?, player: ExoPlayer): Deferred<Unit>? {
    val index = currentQueueIndex()
    val currentKey = queueSongs.getOrNull(index)?.stableKey
    val position = effectiveSavedPositionMs(player)
    if (index < 0) return null
    lastProgressSaveMonotonicMs = SystemClock.elapsedRealtime()
    return checkpointWriter.enqueue {
        if (index >= 0) {
            playbackSessionRepository.saveProgress(index, position, currentKey)
        }
    }
}

internal fun PlayerController.startPlaybackService() {
    if (playbackServiceAttached) return // Media3 already owns the notification/service.
    try {
        ContextCompat.startForegroundService(
        context,
        Intent(context, PlaybackService::class.java),
        )
    } catch (error: IllegalStateException) {
        if (Build.VERSION.SDK_INT < 31 || error !is ForegroundServiceStartNotAllowedException) throw error
        Log.w(TAG, "Background playback service start rejected", error)
        onPlaybackServiceStartRejected()
    }
}

internal fun PlayerController.onPlaybackServiceStartRejectedImpl() {
    queueAdvance?.cancel(wholeSelection = true)
    historyPlaybackIntentEpoch++
    interruptionHandler?.cancelResume()
    pausedByAudioFocusLoss = false
    suppressPendingAutoplay = true
    cancelFusion()
    advanceLazyOnlineQueueRequest(invalidateNeighborAudio = false)
    emptyTimelineResumeJob?.cancel()
    emptyTimelineResumeJob = null
    recordPauseDiagnostic("fgs_start_rejected", playerInstance)
    _onlineTransitionPending.value = false
    crossfadeAdvancingTrack = false
    audioFadeController.cancelAll(playerInstance, restoreVolume = true)
    syncCrossfadeForegroundHold()
    playerInstance?.pause()
    sharedAudioFocus.abandonFocus()
    _isPlaying.value = false
    miniReplacementRequest = null
    publishMiniPlayPause()
    persistCurrentQueue()
    playbackFailureNotices.report("后台播放启动受限，请点击播放重试")
}

internal fun PlayerController.completeSleepTimerStop(targetPlayer: ExoPlayer?) {
    interruptionHandler?.cancelResume()
    _onlineTransitionPending.value = false
    sleepTimerGeneration++
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    pausedByAudioFocusLoss = false
    suppressPendingAutoplay = true
    recordPauseDiagnostic("sleep_timer_stop", targetPlayer)
    advanceLazyOnlineQueueRequest()
    emptyTimelineResumeJob?.cancel()
    emptyTimelineResumeJob = null
    audioFadeController.cancelAll(targetPlayer, restoreVolume = true)
    targetPlayer?.pause()
    targetPlayer?.setPauseAtEndOfMediaItems(false)
    sharedAudioFocus.abandonFocus()
    _isPlaying.value = false
    publishMiniPlayPause()
    _sleepTimerState.value = _sleepTimerState.value.asInactive()
}

internal fun SleepTimerState.asInactive(): SleepTimerState = copy(
    endEpochMs = null,
    waitingForTrackEnd = false,
)
