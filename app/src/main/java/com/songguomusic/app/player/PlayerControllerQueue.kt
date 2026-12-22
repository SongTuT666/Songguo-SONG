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


/** Queue mutations, lazy online queue navigation, Personal FM endless extension, and unavailable track skipping. */
internal fun PlayerController.resetPersonalFmExtension() {
    personalFmQueueEpoch++
    personalFmExtendJob?.cancel()
    personalFmExtendJob = null
    personalFmTailAdvanceJob?.cancel()
    personalFmTailAdvanceJob = null
    personalFmLastFailedAtElapsedMs = 0L
}

internal fun PlayerController.isEndlessQueueKey(key: String?): Boolean =
    key == NETEASE_PERSONAL_FM_PLAYLIST_KEY || platformDiscovery.get().isEndlessDiscoveryKey(key)

/** Proactively or reactively loads fresh FM / discovery radio batches and appends them to the tail of the queue. */
internal fun PlayerController.maybeExtendPersonalFmQueue(
    currentIndex: Int? = lazyOnlineQueueIndex,
    force: Boolean = false,
): Deferred<Int>? {
    val activePlaylistKey = _queuePlaylistKey.value ?: return null
    if (!isEndlessQueueKey(activePlaylistKey)) return null
    val index = currentIndex?.takeIf { it in queueSongs.indices } ?: return null
    if (lazyOnlineQueueIndex == null) return null
    if (!force) {
        val shuffleRemaining = if (_playMode.value == PlayMode.SHUFFLE) {
            onlineShuffleNavigator.remainingCount(queueSongs.size, index)
        } else {
            0
        }
        if (!shouldProactivelyExtendPersonalFm(
                playlistKey = activePlaylistKey,
                fmPlaylistKey = activePlaylistKey,
                queueSize = queueSongs.size,
                currentIndex = index,
                playMode = _playMode.value,
                shuffleRemainingCount = shuffleRemaining,
            )
        ) {
            return null
        }
        val now = SystemClock.elapsedRealtime()
        if (personalFmLastFailedAtElapsedMs > 0L && now - personalFmLastFailedAtElapsedMs < 15_000L) {
            return null
        }
    }
    personalFmExtendJob?.takeIf { it.isActive }?.let { return it }
    val expectedEpoch = personalFmQueueEpoch
    val existingNeteaseIds = queueSongs.mapNotNullTo(HashSet(queueSongs.size)) { it.neteaseServiceId() }
    val existingStableKeys = queueSongs.mapTo(HashSet(queueSongs.size)) { it.stableKey }
    val deferred = scope.async {
        val fetched = try {
            if (activePlaylistKey == NETEASE_PERSONAL_FM_PLAYLIST_KEY) {
                neteaseAccounts.loadPersonalFm(
                    batches = 3,
                    excludeSongIds = existingNeteaseIds,
                    updatePreviewCache = true,
                )
            } else {
                platformDiscovery.get().fetchEndlessDiscoveryBatch(
                    playlistKey = activePlaylistKey,
                    excludeKeys = existingStableKeys,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (personalFmQueueEpoch == expectedEpoch) {
                personalFmLastFailedAtElapsedMs = SystemClock.elapsedRealtime()
            }
            Log.w(TAG, "Endless radio auto-extend failed ($activePlaylistKey): ${error.message}")
            return@async 0
        }
        if (personalFmQueueEpoch != expectedEpoch ||
            _queuePlaylistKey.value != activePlaylistKey ||
            lazyOnlineQueueIndex == null
        ) {
            return@async 0
        }
        val fresh = filterFreshPersonalFmSongs(fetched, queueSongs)
        if (fresh.isEmpty()) return@async 0
        fresh.forEach { song ->
            queueSongs.add(song.restoredQueueMetadata(activePlaylistKey))
            queueItemUids.add(nextQueueItemUid())
        }
        val liveIndex = lazyOnlineQueueIndex?.takeIf { it in queueSongs.indices } ?: 0
        if (_playMode.value == PlayMode.SHUFFLE) {
            onlineShuffleNavigator.appendRange(queueSongs.size, liveIndex)
        }
        personalFmLastFailedAtElapsedMs = 0L
        _queue.value = queueSongs.toList()
        prefetchNavigationRevision.value++
        persistCurrentQueue()
        prefetchOnlineQueueAround(liveIndex)
        Log.d(TAG, "Endless radio extended ($activePlaylistKey) +${fresh.size} tracks (total=${queueSongs.size})")
        fresh.size
    }
    personalFmExtendJob = deferred
    deferred.invokeOnCompletion {
        if (personalFmExtendJob === deferred) personalFmExtendJob = null
    }
    return deferred
}

internal fun PlayerController.shouldAwaitPersonalFmTail(currentIndex: Int): Boolean {
    val activePlaylistKey = _queuePlaylistKey.value ?: return false
    if (!isEndlessQueueKey(activePlaylistKey)) return false
    val shuffleRemaining = if (_playMode.value == PlayMode.SHUFFLE) {
        onlineShuffleNavigator.remainingCount(queueSongs.size, currentIndex)
    } else {
        0
    }
    return shouldAwaitPersonalFmAtTail(
        playlistKey = activePlaylistKey,
        fmPlaylistKey = activePlaylistKey,
        queueSize = queueSongs.size,
        currentIndex = currentIndex,
        playMode = _playMode.value,
        shuffleRemainingCount = shuffleRemaining,
    )
}

/** Awaits an urgent FM tail fetch before advancing so hitting Next or finishing the last song keeps roaming smoothly. */
internal fun PlayerController.advancePersonalFmAtTail(
    currentIndex: Int,
    fromAutoAdvance: Boolean,
    fadeInDurationMs: Long = AUDIO_FADE_MANUAL_SWITCH_IN_MS,
) {
    personalFmTailAdvanceJob?.cancel()
    val expectedEpoch = personalFmQueueEpoch
    val expectedRequest = lazyOnlineQueueRequest
    val previousSize = queueSongs.size
    val job = scope.launch {
        val added = maybeExtendPersonalFmQueue(currentIndex, force = true)?.await() ?: 0
        if (personalFmQueueEpoch != expectedEpoch ||
            lazyOnlineQueueRequest != expectedRequest ||
            lazyOnlineQueueIndex != currentIndex ||
            queueSongs.isEmpty()
        ) {
            return@launch
        }
        val target = if (added > 0 && _playMode.value != PlayMode.SHUFFLE && previousSize in queueSongs.indices) {
            previousSize
        } else {
            nextLazyQueueIndex(currentIndex)
        }
        if (target in queueSongs.indices) {
            playLazyOnlineQueueAt(
                target,
                fadeInDurationMs = fadeInDurationMs,
                fromAutoAdvance = fromAutoAdvance,
            )
        }
    }
    personalFmTailAdvanceJob = job
    job.invokeOnCompletion {
        if (personalFmTailAdvanceJob === job) personalFmTailAdvanceJob = null
    }
}

internal fun PlayerController.supportsCancelableQueueResolution(source: MusicSource): Boolean =
    source == MusicSource.NETEASE || source == MusicSource.QQ || source == MusicSource.KUGOU ||
        source == MusicSource.QISHUI || source == MusicSource.BODIAN || source == MusicSource.PLUGIN

internal fun PlayerController.ownQueueAdvance(advance: UnavailableQueueAdvance?) {
    if (queueAdvance === advance) return
    val previous = queueAdvance
    queueAdvance = advance
    previous?.cancel(wholeSelection = true)
}

/** Invalidate the old generation before cancelling its obsolete URL reads. */
internal fun PlayerController.advanceLazyOnlineQueueRequest(
    preserveNeteaseKey: String? = null,
    invalidateNeighborAudio: Boolean = true,
    advanceChain: UnavailableQueueAdvance? = null,
    pendingAutoplay: Boolean = false,
): Long {
    if (invalidateNeighborAudio) cancelFusion()
    firstStreamReconnect?.cancel()
    firstStreamReconnect = null
    emptyTimelineRecoveryProgress = null
    pendingManualSeekHold = null
    playbackFailureNotices.dismiss()
    val request = ++lazyOnlineQueueRequest
    _onlineTransitionPending.value = pendingAutoplay
    if (!pendingAutoplay) onlineRefreshHoldingForeground = false
    miniReplacementRequest = request.takeIf { pendingAutoplay }
    ownQueueAdvance(advanceChain)
    if (invalidateNeighborAudio) neighborAudioRevision.value++
    val keepQueueResolution = pendingQueueResolutionSharesFlight &&
        preserveNeteaseKey != null && pendingQueueResolutionKey == preserveNeteaseKey
    if (!keepQueueResolution) {
        val previous = pendingQueueResolution
        pendingQueueResolution = null
        pendingQueueResolutionKey = null
        pendingQueueResolutionSharesFlight = false
        previous?.cancel()
    }
    // A user pause cancels autoplay, but the same authorized neighbor reads can finish.
    if (invalidateNeighborAudio) cancelQueuePrefetch(preserveNeteaseKey)
    cancelPrewarmOnlineUrl()
    return request
}

// A waiter for the next selection may share an existing same-song resolution.
internal fun PlayerController.cancelQueuePrefetch(preserveNeteaseKey: String? = null) {
    val stalePrefetch = pendingQueuePrefetch
        .filterValues { (key, sharesFlight) ->
            !sharesFlight || preserveNeteaseKey == null || key != preserveNeteaseKey
        }
        .keys.toList()
    stalePrefetch.forEach { job -> pendingQueuePrefetch.remove(job); job.cancel() }
}

internal fun PlayerController.reportUnavailableSong(message: String) {
    AppNoticeCenter.post(message, failure = true)
}

internal fun PlayerController.unavailableQueueRow(song: Song, index: Int?): String? = queuePlaybackUnavailableReason(song,
    index != null && queueItemUids.getOrNull(index)?.let(conflictingQishuiItemUids::contains) == true)

internal fun PlayerController.rejectQishuiPlayback(song: Song, index: Int? = null): Boolean {
    val reason = unavailableQueueRow(song, index) ?: return false
    reportUnavailableSong(reason)
    return true
}

internal fun PlayerController.detachCurrentMedia() {
    val active = playerInstance ?: return
    active.pause()
    if (active.mediaItemCount > 0) {
        active.stop()
        active.clearMediaItems()
    }
    _isPlaying.value = false
}

internal suspend fun PlayerController.handleOnlineUnplayableAdvance(
    resolution: RemoteMusicRepository.PlaybackResolution,
    itemUid: String,
    advance: UnavailableQueueAdvance?,
    selectedIndex: () -> Int?,
    autoplay: Boolean,
    fromAutoAdvance: Boolean,
): Boolean {
    if (advance == null || resolution.externalStarted || resolution.song != null) return false
    val index = selectedIndex() ?: return true
    val row = queueSongs[index]
    val isQq = row.source == MusicSource.QQ
    if (resolution.queueFailure(row.source) != QueueFailure.SKIP_TRACK) return false
    if (isQq) qqPlaybackReads.finishRead(currentCoroutineContext()[Job])
    if (isQq && resolution.vipRequired) {
        val observed = resolution.qqVipDeniedMetadata(row, queueSongs) ?: run {
            detachCurrentMedia()
            playbackFailureNotices.report("QQ 音乐返回的权限资料与所选歌曲不符，请重试")
            return true
        }
        if (row != observed) {
            queueSongs[index] = observed
            val snapshot = queueSongs.toList()
            _queue.value = snapshot
            _currentSong.value = observed
            checkpointWriter.enqueue { playbackSessionRepository.saveQueueMetadata(snapshot) }
        }
    }
    if (!autoplay || suppressPendingAutoplay || _sleepTimerState.value.waitingForTrackEnd) return false
    val fallbackNotice = if (isQq && resolution.vipRequired) {
        "当前 QQ 音乐账号没有这首歌的会员播放权益"
    } else {
        "${row.source.displayName}当前无法播放这首歌"
    }
    val next = advance.nextAfterDenial(
        itemUid, queueItemUids, selectedIndex,
        enabled = { settingsRepository.autoSkipUnavailableSongs.first() },
        mode = _playMode.value, navigator = onlineShuffleNavigator,
        postNotice = {
            val reason = resolution.message?.takeIf(String::isNotBlank) ?: fallbackNotice
            if (skipUnavailable && advance.canAdvance && queueSongs.size > 1) {
                AppNoticeCenter.post("跳过无法播放的歌曲「${row.title}」", failure = true)
            } else playbackFailureNotices.report(reason)
        },
    )
    if (next != null && advance.canAdvance && !suppressPendingAutoplay && selectedIndex() != null) {
        listeningIntent(ListeningEndReason.NEXT)
        playLazyOnlineQueueAt(next, continueAdvance = advance, fromAutoAdvance = fromAutoAdvance)
    } else {
        if (selectedIndex() != null) detachCurrentMedia()
        if (advance.exhausted(queueItemUids) && queueSongs.size > 1 && selectedIndex() != null) {
            playbackFailureNotices.report("当前队列没有可播放的歌曲")
            sharedAudioFocus.abandonFocus()
        }
    }
    return true
}

/** 在线队列只解析目标歌曲；单首播放结束后也由这里按队列顺序解析下一首。 */
internal fun PlayerController.playLazyOnlineQueueAt(
    index: Int, positionMs: Long = 0L, autoplay: Boolean = true, continueAdvance: UnavailableQueueAdvance? = null,
    allowQueueAdvance: Boolean = true,
    fadeInDurationMs: Long = AUDIO_FADE_MANUAL_SWITCH_IN_MS,
    fromAutoAdvance: Boolean = false,
    initialFailure: RemoteMusicRepository.PlaybackResolution? = null,
    bypassDiskCache: Boolean = false,
    resumeSeekTarget: Boolean = false,
) {
    if (lazyOnlineQueueIndex == null || index !in queueSongs.indices) return
    val rowToPlay = queueSongs[index]
    val unavailable = unavailableQueueRow(rowToPlay, index)
    val isQq = rowToPlay.source == MusicSource.QQ
    val target = rowToPlay.restoredQueueMetadata()
    val advanceChain = continueAdvance ?: if (!target.isLocal) {
        UnavailableQueueAdvance(allowQueueAdvance, automatic = fromAutoAdvance || initialFailure != null || unavailable != null)
    } else null
    val itemUid = queueItemUids[index]
    if (itemUid != firstOnlineQueuePrefetchUid) firstOnlineQueuePrefetchUid = null
    pendingSeekPositionMs = null
    // A matching prefetch may already own the same shared flight: let the new caller join it.
    val request = advanceLazyOnlineQueueRequest(preserveNeteaseKey = target.stableKey, advanceChain = advanceChain,
        pendingAutoplay = autoplay && !suppressPendingAutoplay)
    if (isQq) qqAwaitingInstallRequest = request else if (qqAwaitingInstallRequest >= 0L) qqAwaitingInstallRequest = -1L
    // A replacement pause is not a user pause: retain the existing foreground service
    // while resolving the next URL, including the brief BUFFERING/play() hand-off.
    val activeForFade = playerInstance
    val manualOverlapAlreadyActive = audioFadeController.canContinueManualOverlap(activeForFade) &&
        activeForFade?.mediaItemCount == 0
    val manualOverlap = unavailable == null && initialFailure == null && autoplay && !suppressPendingAutoplay &&
        (manualOverlapAlreadyActive || handoffCurrentPlayerForManualCrossfade(target))
    if (manualOverlap) {
        // Outgoing deck continues fading out untouched while the newly promoted primary deck
        // prepares the incoming track silently at 0f and swells in as soon as playback starts.
    } else if (unavailable == null && initialFailure == null && activeForFade != null && activeForFade.isPlaying && audioFadeController.enabled) {
        audioFadeController.fadeOutOutgoingAsync(activeForFade, AUDIO_FADE_MANUAL_SWITCH_OUT_MS) {
            if (request == lazyOnlineQueueRequest && playerInstance === activeForFade &&
                _onlineTransitionPending.value &&
                activeForFade.currentMediaItem?.mediaId != target.stableKey
            ) {
                activeForFade.pause()
            }
        }
    } else {
        // Keep Media3's timeline non-empty during QQ URL resolution (instead of stop()+clearMediaItems())
        // so MediaNotificationManager never observes EMPTY/STATE_IDLE and demotes FGS in background.
        audioFadeController.cancelAll(activeForFade, restoreVolume = true)
        if (unavailable != null || initialFailure != null) detachCurrentMedia() else player.pause()
    }
    publishMiniPlayPause()
    playbackFailureNotices.clear()
    fusionFailedPairKey = null
    lazyOnlineQueueIndex = index
    maybeExtendPersonalFmQueue(index)
    if (rowToPlay != target) {
        queueSongs[index] = target
        _queue.value = queueSongs.toList()
    }
    _currentSong.value = target
    prefetchNavigationRevision.value++
    _positionMs.value = positionMs
    _durationMs.value = target.durationMs.coerceAtLeast(0L)
    // Save the requested index immediately, but streaming must not wait for whole-queue I/O.
    // Only the corresponding writer jobs read and publish this selection's proof.
    var selectionCommit: PlaybackSessionRepository.OnlineQueueCommit? = null
    persistCurrentQueue(positionMs) { snapshot, recent ->
        selectionCommit = playbackSessionRepository.saveSelectedOnlineQueue(snapshot, recent)
    }
    suspend fun resolve(qqAccount: Long) {
        val selection = PendingQueueSelection(request, itemUid, qqAccount.takeIf { isQq && advanceChain != null })
        fun selectedIndex(): Int? = if (continueAdvance?.canAdvance == false) null else
            selection.index(lazyOnlineQueueRequest, qqPlaybackAccountRevision, queueItemUids, lazyOnlineQueueIndex)
        val allowSmartRescueOfUnavailable = unavailable != null &&
            target.title.isNotBlank() &&
            !target.isLocal &&
            target.source != MusicSource.SPOTIFY &&
            runCatching { settingsRepository.smartSourceFallbackEnabled.first() }.getOrDefault(false)
        val rejected = initialFailure ?: unavailable?.takeIf { !allowSmartRescueOfUnavailable }?.let {
            RemoteMusicRepository.PlaybackResolution(null, it,
                failureKind = com.songguomusic.app.data.remote.PlaybackFailureKind.TRACK_UNAVAILABLE)
        }
        if (rejected != null) {
            if (!handleOnlineUnplayableAdvance(rejected, itemUid, advanceChain, ::selectedIndex, autoplay, fromAutoAdvance)
                && autoplay) reportUnavailableSong(rejected.message ?: "这首歌无法播放")
            return
        }
        val explicitOfflineKey = target.platformData[PLAYBACK_OFFLINE_CACHE_KEY]?.takeIf(::isAudioDiskCacheKey)
        val hasPinnedLocal = explicitOfflineKey == null && !target.isLocal &&
            !bypassDiskCache && !networkQualityAdvisor.isConnected() &&
            settingsRepository.preferredAudioSource(target.stableKey)?.musicSource == MusicSource.LOCAL
        val explicitOfflineSong = if (explicitOfflineKey != null && !bypassDiskCache) {
            offlineAudioCacheIndex.findCompleteByCacheKey(explicitOfflineKey)?.toOfflinePlayableSong(target)
        } else if (!target.isLocal && !bypassDiskCache && !hasPinnedLocal && !networkQualityAdvisor.isConnected()) {
            offlineAudioCacheIndex.findCompleteEntry(target.stableKey)?.toOfflinePlayableSong(target)
        } else null
        val cached = if (explicitOfflineSong != null) null else liveNeighborAudioResolution(selectedIndex() ?: return, target)
        if (selectedIndex() == null) return
        val resolved = if (explicitOfflineSong != null) {
            explicitOfflineSong
        } else if (cached != null && !isQq && target.source != MusicSource.PLUGIN) {
            cached.song
        } else if (target.isLocal || hasFreshPrefetchedStreamUrl(target, itemUid)) {
            target
        } else {
            suspend fun resolveOnce(forceFresh: Boolean): RemoteMusicRepository.PlaybackResolution {
                if (forceFresh) remoteMusicRepository.invalidatePlaybackCache(target)
                return try {
                    remoteMusicRepository.resolvePlayback(
                        song = target.copy(remoteStreamUrl = null),
                        allowOfflineCacheFallback = !bypassDiskCache,
                    )
                }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { RemoteMusicRepository.PlaybackResolution(null, "播放地址暂时无法读取，请重试") }
            }
            var resolution = resolveOnce(forceFresh = false)
            if (selectedIndex() == null) return
            if (resolution.song == null && autoplay && !suppressPendingAutoplay &&
                shouldRetryOnlinePlaybackResolution(resolution, target.source)
            ) {
                for (delayMs in ONLINE_RESOLUTION_RETRY_DELAYS_MS) {
                    delay(delayMs)
                    if (selectedIndex() == null || suppressPendingAutoplay) return
                    resolution = resolveOnce(forceFresh = true)
                    if (selectedIndex() == null) return
                    if (resolution.song != null || !shouldRetryOnlinePlaybackResolution(resolution, target.source)) break
                }
            }
            resolution.song ?: run {
                // Graceful offline fallback: if network resolution failed, play complete cached track if present.
                val offlineFallback = if (!target.isLocal && !bypassDiskCache) {
                    offlineAudioCacheIndex.findCompleteEntry(target.stableKey)?.toOfflinePlayableSong(target)
                } else null
                if (offlineFallback != null) {
                    offlineFallback
                } else {
                    if (handleOnlineUnplayableAdvance(resolution, itemUid, advanceChain, ::selectedIndex, autoplay, fromAutoAdvance)) return
                    detachCurrentMedia()
                    playbackResolutionFailureNotice(
                        resolution.message, resolution.externalStarted,
                        "这首歌暂时无法播放，请选择其他歌曲或重试",
                    )?.let(playbackFailureNotices::report)
                    return
                }
            }
        }
        val row = queueSongs[selectedIndex() ?: return]
        val playable = if (isQq) authorizedQqQueueSong(row, resolved, queueSongs) ?: run {
            detachCurrentMedia()
            playbackFailureNotices.report("QQ 音乐返回的播放资料与所选歌曲不符，请重试")
            return
        } else resolvedQueueSong(row, resolved, queueSongs) ?: run {
            detachCurrentMedia()
            playbackFailureNotices.report("返回的播放资料与所选歌曲不符，请重试")
            return
        }
        val rawCacheKey = if (bypassDiskCache) {
            resolveStreamCacheKey(playable)
        } else {
            cached?.takeIf { candidate ->
                neighborAudioKey(playable, candidate.authority) == candidate.cacheKey &&
                    ((!isQq && target.source != MusicSource.PLUGIN) || readNeighborAudioAuthority(playable) == candidate.authority)
            }?.cacheKey ?: resolveStreamCacheKey(playable)
        }
        val cacheKey = if (bypassDiskCache) {
            if (rawCacheKey != null) {
                scope.launch { evictNeighborAudioCache(context, rawCacheKey) }
            }
            null
        } else {
            rawCacheKey
        }
        val liveIndex = selectedIndex() ?: return
        currentCoroutineContext().ensureActive()
        if (queueAdvance === advanceChain) queueAdvance = null
        mediaFailureChain = advanceChain?.takeIf { it.hasFailures }
        queueSongs[liveIndex] = playable
        val issuedMs = when {
            resolved === cached?.song -> cached?.completedAtMs
            resolved === target -> queueUrlResolvedAtMs[itemUid]
            else -> null
        }
        markQueueUrlResolved(itemUid, playable, issuedMs)
        _queue.value = queueSongs.toList()
        _currentSong.value = playable
        val installPosition = when {
            isQq -> _positionMs.value
            pendingSeekPositionMs != null -> pendingSeekPositionMs!!
            else -> positionMs
        }.coerceAtLeast(0L)
        pendingSeekPositionMs = null
        if (resumeSeekTarget && installPosition > 1_500L) {
            pendingResumeSeekTarget = playable.stableKey to installPosition
            pendingResumeSeekIssued = false
        }
        if (autoplay && !suppressPendingAutoplay) {
            audioFadeController.armTimelineFadeIn(
                player, fadeInDurationMs, continueManualOverlap = manualOverlap,
                resume = fadeInDurationMs == AUDIO_FADE_RESUME_MS,
            )
        } else {
            audioFadeController.cancelAll(player, restoreVolume = true)
        }
        preservedTransitionPositionMs = playable.stableKey to installPosition
        if (qqAwaitingInstallRequest == request) qqAwaitingInstallRequest = -1L
        registerPlayableForOfflineCache(playable, cacheKey)
        player.setMediaItem(playable.toMediaItem(cacheKey), installPosition)
        player.repeatMode = if (_playMode.value == PlayMode.REPEAT_ONE) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_OFF
        }
        player.prepare()
        if (autoplay && !suppressPendingAutoplay) {
            if (startOrResumePlayer(player, prepareIfIdle = false, forceFocusRequest = !fromAutoAdvance)) {
                startPlaybackService()
            }
        } else {
            player.pause()
        }
        _positionMs.value = installPosition
        persistCurrentQueue(installPosition) { snapshot, recent ->
            playbackSessionRepository.saveResolvedOnlineQueue(snapshot, recent, selectionCommit)
        }
        prefetchOnlineQueueAround(liveIndex)
    }
    val resolutionJob = scope.launch(start = CoroutineStart.LAZY) {
        try {
            readSelectedPlayback(target, request, itemUid, ::resolve)
        } finally {
            // Clear pendingQueueResolution BEFORE startPendingFadeIfCurrent so the fade guard
            // does not treat this finishing coroutine itself as still in-flight!
            val myJob = coroutineContext[Job]
            if (pendingQueueResolution === myJob) {
                pendingQueueResolution = null
                pendingQueueResolutionKey = null
                pendingQueueResolutionSharesFlight = false
            }
            if (request == lazyOnlineQueueRequest) {
                if (qqAwaitingInstallRequest == request) qqAwaitingInstallRequest = -1L
                if (queueAdvance === advanceChain) queueAdvance = null
                _onlineTransitionPending.value = false
                miniReplacementRequest = null
                val livePlayer = playerInstance
                if (livePlayer == null || livePlayer.mediaItemCount == 0 || !livePlayer.playWhenReady) {
                    _isPlaying.value = false
                }
                // Immediately release any armed fade-in if Media3 already started playing while
                // the transition flag was still true (otherwise background playback waits 4.5s).
                livePlayer?.let({ startPendingFadeIfCurrent(it) })
                wakePositionTicker()
                // The same sample sees Media3's accepted play intent when the URL request hands off.
                publishMiniPlayPause()
            }
        }
    }
    advanceChain?.attach(resolutionJob)
    if (supportsCancelableQueueResolution(target.source) && (target.remoteStreamUrl == null || target.source == MusicSource.PLUGIN)) {
        pendingQueueResolution = resolutionJob
        pendingQueueResolutionKey = target.stableKey
        pendingQueueResolutionSharesFlight = target.source != MusicSource.SPOTIFY && target.source != MusicSource.PLUGIN
    }
    resolutionJob.start()
}

internal fun PlayerController.playOnlineQueueImpl(
    songs: List<Song>,
    startIndex: Int,
    playableCurrent: Song,
    source: String,
    startPositionMs: Long,
    playlistKey: String?,
    orderedHistoryDay: Boolean,
    playlistArtworkUrl: String?,
    shuffle: Boolean?,
    replayDay: LocalDate?,
    restoringSavedQueue: Boolean,
): Boolean {
    val (rows, index) = lazyQueueSelection(songs, startIndex, playlistKey, restoringSavedQueue,
        skipUnavailable = false, onUnavailable = { reportUnavailableSong(it) }) ?: return false
    val selected = rows[index]
    val current = resolvedQueueSong(selected, playableCurrent, rows) ?: return false
    if (selected.source == MusicSource.QQ && !current.isOfflineCachedPlaybackStream()) {
        val queue = rows.toMutableList().also { it[index] = current.restoredQueueMetadata() }
        return playQueue(queue, index, shuffle, source, startPositionMs, playlistKey, orderedHistoryDay, playlistArtworkUrl,
            replayDay, restoringSavedQueue)
    }
    replaceStartupRestoration()
    val requestedMode = if (orderedHistoryDay) null else shuffle?.let {
        if (it) PlayMode.SHUFFLE else PlayMode.LIST_LOOP
    }
    if (requestedMode != null) {
        explicitPlayModeVersion++
        historyDayOriginalPlayMode = null
    } else {
        configureHistoryDayOrder(orderedHistoryDay)
    }

    listeningIntent(ListeningEndReason.REPLACED_INTENT)
    prepareForExplicitPlayback()
    playbackFailureNotices.clear()
    advanceLazyOnlineQueueRequest()
    lazyOnlineQueueIndex = index

    queueSongs.clear()
    rows.mapTo(queueSongs) { it.restoredQueueMetadata(playlistKey) }
    resetListeningQueue(restoringPlaylist = playlistKey)
    queueSongs[index] = current
    markQueueUrlResolved(queueItemUids.getOrNull(index), current)
    _queueSource.value = source
    _queuePlaylistKey.value = playlistKey
    _historyReplayDay.value = replayDay
    queuePlaylistArtworkUrl = playlistArtworkUrl?.takeIf { playlistKey != null && it.isNotBlank() }
    queueRecentAccountOwner = recentAccountOwner(current)
    _queue.value = queueSongs.toList()
    _currentSong.value = current
    _positionMs.value = startPositionMs
    _durationMs.value = current.durationMs.coerceAtLeast(0L)
    applyPlayMode(requestedMode ?: _playMode.value, persist = requestedMode != null)
    maybeExtendPersonalFmQueue(index)

    // Let the first stream start before resolving neighbouring items. The UID follows the
    // current entry through queue edits and remains pending if playback is paused first.
    firstOnlineQueuePrefetchUid = queueItemUids.getOrNull(index)
    val activePlayer = player
    val firstCacheKey = resolveCachedStreamKeySync(current)
    registerPlayableForOfflineCache(current, firstCacheKey)
    val firstItem = current.toMediaItem(firstCacheKey)
    // Warm authority cache in background for subsequent sync lookups if not yet populated.
    if (cachedAudioAuthorityBySource[current.effectiveAudioSource] == null && current.canPrefetchNeighborAudio()) {
        scope.launch { readNeighborAudioAuthority(current) }
    }
    audioFadeController.armTimelineFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
    preservedTransitionPositionMs = current.stableKey to startPositionMs
    activePlayer.setMediaItem(firstItem, startPositionMs)
    activePlayer.prepare()
    val started = startOrResumePlayer(activePlayer, prepareIfIdle = false, forceFocusRequest = true)
    if (started) startPendingFadeIfCurrent(activePlayer)
    if (firstItem.localConfiguration?.uri?.scheme in setOf("http", "https")) {
        reconnectEmptyFirstStream(activePlayer, firstItem, startPositionMs)
    }
    persistCurrentQueue()
    if (started) startPlaybackService()
    return true
}

internal fun PlayerController.reconnectEmptyFirstStream(activePlayer: ExoPlayer, firstItem: MediaItem, startPositionMs: Long) {
    val firstUid = firstOnlineQueuePrefetchUid ?: return
    firstStreamReconnect = scope.launch {
        delay(3_000L)
        firstStreamReconnect = null
        val index = lazyOnlineQueueIndex ?: return@launch
        if (playerInstance !== activePlayer || queueItemUids.getOrNull(index) != firstUid ||
            activePlayer.currentMediaItem != firstItem || !activePlayer.playWhenReady ||
            activePlayer.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE ||
            activePlayer.playbackState != Player.STATE_BUFFERING ||
            activePlayer.currentPosition != startPositionMs ||
            activePlayer.bufferedPosition > startPositionMs
        ) return@launch
        // This first connection delivered no media. Reopen it once with the same URL and headers.
        Log.d(TAG, "initialStreamReconnect")
        activePlayer.stop()
        activePlayer.setMediaItem(firstItem, startPositionMs)
        activePlayer.prepare()
        startOrResumePlayer(activePlayer, prepareIfIdle = false)
    }
}

internal fun PlayerController.startDeferredOnlineQueuePrefetch(activePlayer: Player) {
    val firstUid = firstOnlineQueuePrefetchUid ?: return
    val index = lazyOnlineQueueIndex ?: return
    if (playerInstance !== activePlayer || !activePlayer.isPlaying) return
    if (queueItemUids.getOrNull(index) != firstUid) return
    val current = queueSongs.getOrNull(index) ?: return
    if (activePlayer.currentMediaItem?.mediaId != current.stableKey) return
    firstOnlineQueuePrefetchUid = null
    firstStreamReconnect?.cancel()
    firstStreamReconnect = null
    prefetchOnlineQueueAround(index)
}

internal fun PlayerController.playQueueImpl(
    songs: List<Song>,
    startIndex: Int,
    shuffle: Boolean?,
    source: String,
    startPositionMs: Long,
    playlistKey: String?,
    orderedHistoryDay: Boolean,
    playlistArtworkUrl: String?,
    replayDay: LocalDate?,
    restoringSavedQueue: Boolean,
    initialFailure: RemoteMusicRepository.PlaybackResolution?,
): Boolean {
    val (rows, index) = lazyQueueSelection(songs, startIndex, playlistKey, restoringSavedQueue,
        skipUnavailable, { reportUnavailableSong(it) }) ?: return false
    replaceStartupRestoration()
    configureHistoryDayOrder(orderedHistoryDay)
    listeningIntent(ListeningEndReason.REPLACED_INTENT)
    prepareForExplicitPlayback()
    val manualCrossfadeReady = !restoringSavedQueue && initialFailure == null &&
        queuePlaybackUnavailableReason(rows[index]) == null && handoffCurrentPlayerForManualCrossfade()
    if (!manualCrossfadeReady && rows[index].source == MusicSource.QQ) detachCurrentMedia()
    lazyOnlineQueueIndex = null
    onlineShuffleNavigator.clear()
    advanceLazyOnlineQueueRequest()
    playbackFailureNotices.clear()
    fusionFailedPairKey = null
    if (shuffle != null && !orderedHistoryDay) {
        explicitPlayModeVersion++
        applyPlayMode(
            if (shuffle) PlayMode.SHUFFLE else PlayMode.LIST_LOOP,
            persist = true,
        )
    } else {
        applyPlayMode(_playMode.value, persist = false)
    }
    queueSongs.clear()
    rows.mapTo(queueSongs) { it.restoredQueueMetadata(playlistKey) }
    resetListeningQueue(restoringPlaylist = playlistKey)
    _queueSource.value = source
    _queuePlaylistKey.value = playlistKey
    _historyReplayDay.value = replayDay
    queuePlaylistArtworkUrl = playlistArtworkUrl?.takeIf { playlistKey != null && it.isNotBlank() }
    queueRecentAccountOwner = recentAccountOwner(rows[index])
    // Online metadata has no file URI until resolved. Keep the complete logical queue,
    // but only send the selected playable item to Media3 (also handles mixed queues).
    if (rows.any { !it.isLocal }) {
        lazyOnlineQueueIndex = index
        _queue.value = queueSongs.toList()
        resetOnlineShuffleNavigation()
        playLazyOnlineQueueAt(index, startPositionMs, initialFailure = initialFailure)
        return true
    }
    val items = rows.map { it.toMediaItem() }
    Log.d(TAG, "playQueue: ${items.size} items, start=$index, pos=$startPositionMs, uri=${items.getOrNull(index)?.localConfiguration?.uri}")
    audioFadeController.armTimelineFadeIn(
        player, AUDIO_FADE_MANUAL_SWITCH_IN_MS, continueManualOverlap = manualCrossfadeReady,
    )
    preservedTransitionPositionMs = rows[index].stableKey to startPositionMs
    player.setMediaItems(items, index, startPositionMs)
    player.prepare()
    val started = startOrResumePlayer(player, prepareIfIdle = false, forceFocusRequest = true)
    if (started) startPendingFadeIfCurrent(player)
    updateCurrentSong()
    _queue.value = rows
    // 本地与在线队列都持久化；在线播放 URL 会剥离，恢复时重新按账号权益解析。
    val orderedDaySnapshot = historyDayOriginalPlayMode != null
    val queueSnapshot = rows.toList()
    val ids = queueSnapshot.map(Song::id)
    val accountOwner = verifiedQueueRecentOwner(queueSnapshot, ids)
    checkpointWriter.enqueue {
        playbackSessionRepository.saveQueue(
            songs = queueSnapshot,
            index = index,
            source = source,
            positionMs = startPositionMs,
            playlistKey = playlistKey,
            orderedHistoryDay = orderedDaySnapshot,
            accountOwner = accountOwner,
            replayEpochDay = replayDay?.toEpochDay(),
            recentSession = RecentSession(
                source = source,
                songIds = ids,
                index = index,
                positionMs = startPositionMs,
                playedAt = System.currentTimeMillis(),
                songs = queueSnapshot.map { it.copy(remoteStreamUrl = null) },
                playlistKey = playlistKey,
                playlistArtworkUrl = playlistArtworkUrl?.takeIf { playlistKey != null && it.isNotBlank() },
                accountOwner = accountOwner,
            ),
        )
    }
    if (started) startPlaybackService()
    return true
}

internal fun PlayerController.placeNext(song: Song, identities: PlayNextQueueIdentities) {
    cancelFusion(realign = true)
    historyPlaybackIntentEpoch++
    val currentIndex = currentQueueIndex()
    val plan = planPlayNextQueueMutation(queueSongs, currentIndex, song, identities)
    if (plan.insertionIndex != null || plan.removalIndexesDescending.isNotEmpty()) queueAdvance?.cancel()
    if (!song.isLocal && lazyOnlineQueueIndex == null) {
        // Keep the native current item and its clock. Any online row added to a local queue
        // must obtain its own fresh URL/grant on arrival instead of expiring in a native timeline.
        val active = playerInstance
        lazyOnlineQueueIndex = currentIndex.coerceAtLeast(0)
        if (active != null && currentIndex in 0 until active.mediaItemCount) {
            if (currentIndex + 1 < active.mediaItemCount) active.removeMediaItems(currentIndex + 1, active.mediaItemCount)
            if (currentIndex > 0) active.removeMediaItems(0, currentIndex)
            active.repeatMode = if (_playMode.value == PlayMode.REPEAT_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        }
    }
    val pendingPosition = if (_onlineTransitionPending.value || pendingQueueResolution?.isActive == true) {
        _positionMs.value
    } else null
    if (plan.currentIsTarget && plan.removalIndexesDescending.isEmpty()) {
        if (!suppressPlayNextCheckpoint) persistCurrentQueue(pendingPosition)
        return
    }
    if (lazyOnlineQueueIndex != null) {
        // Row UIDs follow moves. A neighbor insertion must NEVER cancel the currently
        // resolving track switch or URL recovery for ANY source.
        neighborAudioRevision.value++
        cancelQueuePrefetch()
        plan.applyTo(queueSongs, queueItemUids, song.restoredQueueMetadata(), { nextQueueItemUid() })
        val forcedNextIndex = plan.insertionIndex
        val finalCurrentIndex = plan.currentIndexAfterRemoval.coerceIn(0, queueSongs.lastIndex)
        lazyOnlineQueueIndex = finalCurrentIndex
        if (_playMode.value == PlayMode.SHUFFLE && forcedNextIndex != null) {
            onlineShuffleNavigator.remapForPlayNext(
                newQueueSize = queueSongs.size,
                removalsDescending = plan.removalIndexesDescending,
                insertionIndex = forcedNextIndex,
                newCurrentIndex = finalCurrentIndex,
            )
            onlineShuffleNavigator.forceNext(
                queueSize = queueSongs.size,
                currentIndex = finalCurrentIndex,
                targetIndex = forcedNextIndex,
            )
        } else {
            resetOnlineShuffleNavigation()
        }
        _currentSong.value = queueSongs[finalCurrentIndex]
        _queue.value = queueSongs.toList()
        prefetchNavigationRevision.value++
        if (!suppressPlayNextCheckpoint) persistCurrentQueue(pendingPosition)
        prefetchOnlineQueueAround(finalCurrentIndex)
        publishMiniPlayPause()
        return
    }

    audioFadeController.releasePreArmedIncoming()
    val previousSize = queueSongs.size
    val liveDeck = playerInstance?.takeIf { it.mediaItemCount == previousSize }
    plan.applyTo(queueSongs, queueItemUids, song, { nextQueueItemUid() },
        removeMediaItem = { liveDeck?.removeMediaItem(it) },
        addMediaItem = { liveDeck?.addMediaItem(it, song.toMediaItem()) },
    )
    _queue.value = queueSongs.toList()
    if (previousSize == 0 && queueSongs.isNotEmpty() && _currentSong.value == null) {
        _currentSong.value = queueSongs[0]
    } else {
        updateCurrentSong()
    }
    if (!suppressPlayNextCheckpoint) persistCurrentQueue()
}

/** Insert a selected group in playlist order without starting playback. */
internal fun PlayerController.playNextBatchImpl(songs: List<Song>) {
    cancelFusion(realign = true)
    if (songs.isEmpty()) return
    songs.firstNotNullOfOrNull { queuePlaybackUnavailableReason(it) }?.let { reason ->
        reportUnavailableSong(reason)
        return
    }
    if (deferStartupAction(startsPlayback = false) { playNextBatch(songs) }) return
    val identities = PlayNextQueueIdentities(queueSongs, songs)
    val ordered = playNextBatchInsertionOrder(identities.distinctTargets(songs), queueSongs.isEmpty())
    val previousSuppression = suppressPlayNextCheckpoint
    var finished = false
    try {
        ordered.forEachIndexed { index, song ->
            // Keep each existing queue/Media3 mutation and shuffle decision in order; one
            // final checkpoint is sufficient for this single synchronous user action.
            suppressPlayNextCheckpoint = previousSuppression || index != ordered.lastIndex
            placeNext(song, identities)
        }
        finished = true
    } finally {
        suppressPlayNextCheckpoint = previousSuppression
        // If an exception interrupted the batch, retain the actual partially changed queue.
        if (!finished && !previousSuppression) persistCurrentQueue()
    }
}

internal fun PlayerController.removeAtImpl(index: Int) {
    cancelFusion(realign = true)
    if (deferStartupAction(startsPlayback = false) { removeAt(index) }) return
    if (index < 0 || index >= queueSongs.size) return
    queueAdvance?.cancel()
    historyPlaybackIntentEpoch++
    if (index == currentQueueIndex()) listeningIntent(
        if (queueSongs.size == 1) ListeningEndReason.STOP else ListeningEndReason.REPLACED_INTENT,
    )
    audioFadeController.releasePreArmedIncoming()
    val restoredIndex = lazyOnlineQueueIndex
    if (restoredIndex != null) {
        val wasPlaying = !suppressPendingAutoplay && !audioFadeController.isFadingOutToPause &&
            (player.playWhenReady || _onlineTransitionPending.value || emptyTimelineResumeJob?.isActive == true)
        queueSongs.removeAt(index)
        conflictingQishuiItemUids.remove(queueItemUids.removeAt(index))
        if (queueSongs.isEmpty()) {
            resetPersonalFmExtension()
            audioFadeController.cancelAll(playerInstance, restoreVolume = true)
            advanceLazyOnlineQueueRequest()
            _onlineTransitionPending.value = false
            miniReplacementRequest = null
            lazyOnlineQueueIndex = null
            firstOnlineQueuePrefetchUid = null
            onlineShuffleNavigator.clear()
            suppressPendingAutoplay = true
            pausedByAudioFocusLoss = false
            playerInstance?.pause()
            playerInstance?.clearMediaItems()
            sharedAudioFocus.abandonFocus()
            _currentSong.value = null
            _positionMs.value = 0L
            _durationMs.value = 0L
            _isPlaying.value = false
            publishMiniPlayPause()
        } else {
            val nextIndex = when {
                index < restoredIndex -> restoredIndex - 1
                index == restoredIndex -> index.coerceAtMost(queueSongs.lastIndex)
                else -> restoredIndex
            }
            lazyOnlineQueueIndex = nextIndex
            resetOnlineShuffleNavigation()
            if (index == restoredIndex) playLazyOnlineQueueAt(nextIndex, autoplay = wasPlaying)
            else {
                _currentSong.value = queueSongs[nextIndex]
                maybeExtendPersonalFmQueue(nextIndex)
            }
        }
        _queue.value = queueSongs.toList()
        persistCurrentQueue()
        return
    }
    val previousSize = queueSongs.size
    val removingActive = index == currentQueueIndex()
    queueSongs.removeAt(index)
    conflictingQishuiItemUids.remove(queueItemUids.removeAt(index))
    if (queueSongs.isEmpty() || removingActive) {
        audioFadeController.cancelAll(playerInstance, restoreVolume = true)
    }
    if (queueSongs.isEmpty()) {
        suppressPendingAutoplay = true
        pausedByAudioFocusLoss = false
        playerInstance?.pause()
        playerInstance?.clearMediaItems()
        sharedAudioFocus.abandonFocus()
        _queue.value = emptyList()
        _currentSong.value = null
        _positionMs.value = 0L
        _durationMs.value = 0L
        _isPlaying.value = false
        publishMiniPlayPause()
        persistCurrentQueue()
        return
    }
    playerInstance?.takeIf { it.mediaItemCount == previousSize }?.removeMediaItem(index)
    _queue.value = queueSongs.toList()
    updateCurrentSong()
    if (queueSongs.isNotEmpty()) persistCurrentQueue()
}

/** 把队列中 fromIndex 的歌曲移动到 toIndex（拖动排序用） */
internal fun PlayerController.moveItemImpl(fromIndex: Int, toIndex: Int) {
    cancelFusion(realign = true)
    if (deferStartupAction(startsPlayback = false) { moveItem(fromIndex, toIndex) }) return
    historyPlaybackIntentEpoch++
    if (fromIndex !in queueSongs.indices || toIndex !in queueSongs.indices || fromIndex == toIndex) return
    queueAdvance?.cancel()
    audioFadeController.releasePreArmedIncoming()
    val restoredIndex = lazyOnlineQueueIndex
    if (restoredIndex == null) {
        playerInstance?.takeIf { it.mediaItemCount == queueSongs.size }?.moveMediaItem(fromIndex, toIndex)
    }
    val song = queueSongs.removeAt(fromIndex)
    val uid = queueItemUids.removeAt(fromIndex)
    queueSongs.add(toIndex, song)
    queueItemUids.add(toIndex, uid)
    if (restoredIndex != null) {
        val nextActiveIndex = when {
            restoredIndex == fromIndex -> toIndex
            fromIndex < restoredIndex && toIndex >= restoredIndex -> restoredIndex - 1
            fromIndex > restoredIndex && toIndex <= restoredIndex -> restoredIndex + 1
            else -> restoredIndex
        }
        lazyOnlineQueueIndex = nextActiveIndex
        resetOnlineShuffleNavigation()
        neighborAudioRevision.value++
        prefetchNavigationRevision.value++
        cancelQueuePrefetch()
        prefetchOnlineQueueAround(nextActiveIndex)
    }
    _queue.value = queueSongs.toList()
    updateCurrentSong()
    persistCurrentQueue()
}

internal fun PlayerController.playAtImpl(index: Int) {
    if (deferStartupAction { playAt(index) }) return
    val selected = queueSongs.getOrNull(index) ?: return
    if ((!skipUnavailable || lazyOnlineQueueIndex == null || queueSongs.size == 1) &&
        rejectQishuiPlayback(selected, index)) return
    cancelFusion()
    listeningIntent(if (index == currentQueueIndex()) ListeningEndReason.EXPLICIT_REPLAY else ListeningEndReason.REPLACED_INTENT)
    prepareForExplicitPlayback()
    playbackFailureNotices.clear()
    val lazyIndex = lazyOnlineQueueIndex
    if (lazyIndex != null) {
        if (_playMode.value == PlayMode.SHUFFLE) {
            onlineShuffleNavigator.select(queueSongs.size, lazyIndex, index)
        }
        playLazyOnlineQueueAt(index)
        return
    }
    val activePlayer = player
    val started = if (activePlayer.mediaItemCount == 0 && queueSongs.isNotEmpty()) {
        audioFadeController.cancelAll(activePlayer, restoreVolume = false)
        audioFadeController.armTimelineFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
        activePlayer.setMediaItems(queueSongs.map(Song::toMediaItem), index, 0L)
        applyPlayMode(_playMode.value, persist = false)
        activePlayer.prepare()
        startOrResumePlayer(activePlayer, prepareIfIdle = false, forceFocusRequest = true).also {
            if (it) startPendingFadeIfCurrent(activePlayer)
        }
    } else if (index != currentQueueIndex() && activePlayer.mediaItemCount > 0 && handoffCurrentPlayerForManualCrossfade(queueSongs.getOrNull(index))) {
        val items = List(activePlayer.mediaItemCount) { activePlayer.getMediaItemAt(it) }
        val shuffleCopy = activePlayer.shuffleModeEnabled
        val repeatCopy = activePlayer.repeatMode
        val shuffleOrder = captureShuffleOrder(activePlayer)
        val incoming = player
        incoming.volume = 0f
        incoming.setMediaItems(items, index, 0L)
        if (shuffleOrder != null) incoming.setShuffleOrder(shuffleOrder)
        incoming.shuffleModeEnabled = shuffleCopy
        incoming.repeatMode = repeatCopy
        incoming.prepare()
        startOrResumePlayer(incoming, prepareIfIdle = false, forceFocusRequest = true)
    } else {
        audioFadeController.cancelAll(activePlayer, restoreVolume = false)
        audioFadeController.armFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
        activePlayer.seekTo(index, 0L)
        startOrResumePlayer(activePlayer, prepareIfIdle = true, forceFocusRequest = true).also {
            if (it) startPendingFadeIfCurrent(activePlayer)
        }
    }
    updateCurrentSong()
    _positionMs.value = 0L
    if (started) startPlaybackService()
}

internal fun PlayerController.applyPlayMode(mode: PlayMode, persist: Boolean) {
    if (mode != _playMode.value) cancelFusion(realign = true)
    if (mode != _playMode.value) queueAdvance?.cancel()
    _playMode.value = mode
    when (mode) {
        PlayMode.LIST_LOOP -> {
            player.shuffleModeEnabled = false
            player.repeatMode = if (lazyOnlineQueueIndex == null) {
                Player.REPEAT_MODE_ALL
            } else {
                Player.REPEAT_MODE_OFF
            }
        }
        PlayMode.SHUFFLE -> {
            player.shuffleModeEnabled = true
            player.repeatMode = if (lazyOnlineQueueIndex == null) {
                Player.REPEAT_MODE_ALL
            } else {
                Player.REPEAT_MODE_OFF
            }
        }
        PlayMode.REPEAT_ONE -> {
            player.shuffleModeEnabled = false
            player.repeatMode = Player.REPEAT_MODE_ONE
        }
    }
    _repeatMode.value = player.repeatMode
    resetOnlineShuffleNavigation()
    if (persist) {
        scope.launch { settingsRepository.setPlayModeName(mode.name) }
    }
}

internal fun PlayerController.skipTrack(forward: Boolean) {
    cancelFusion()
    val deferred = if (forward) this::next else this::previous
    if (deferStartupAction(action = deferred) || navigateLazyQueue(forward = forward)) return
    listeningIntent(if (forward) ListeningEndReason.NEXT else ListeningEndReason.PREVIOUS)
    prepareForExplicitPlayback()
    val activePlayer = player
    if (activePlayer.mediaItemCount == 0 && queueSongs.isNotEmpty()) {
        val currentIdx = currentQueueIndex().coerceIn(0, queueSongs.lastIndex)
        val targetIdx = if (queueSongs.size > 1) {
            if (forward) (currentIdx + 1) % queueSongs.size else (currentIdx - 1 + queueSongs.size) % queueSongs.size
        } else 0
        audioFadeController.cancelAll(activePlayer, restoreVolume = false)
        audioFadeController.armTimelineFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
        activePlayer.setMediaItems(queueSongs.map(Song::toMediaItem), targetIdx, 0L)
        applyPlayMode(_playMode.value, persist = false)
        activePlayer.prepare()
        val started = startOrResumePlayer(activePlayer, prepareIfIdle = false, forceFocusRequest = true)
        if (started) startPendingFadeIfCurrent(activePlayer)
        updateCurrentSong()
        _positionMs.value = 0L
        if (started) startPlaybackService()
        return
    }
    val targetIndex = if (forward) {
        activePlayer.nextMediaItemIndex.takeUnless { it == C.INDEX_UNSET } ?: 0
    } else {
        activePlayer.previousMediaItemIndex.takeUnless { it == C.INDEX_UNSET }
            ?: if (activePlayer.mediaItemCount > 1) activePlayer.mediaItemCount - 1 else 0
    }
    if (activePlayer.mediaItemCount > 1 && targetIndex != activePlayer.currentMediaItemIndex &&
        handoffCurrentPlayerForManualCrossfade(queueSongs.getOrNull(targetIndex))
    ) {
        val items = List(activePlayer.mediaItemCount) { activePlayer.getMediaItemAt(it) }
        val shuffleCopy = activePlayer.shuffleModeEnabled
        val repeatCopy = activePlayer.repeatMode
        val shuffleOrder = captureShuffleOrder(activePlayer)
        val incoming = player
        incoming.volume = 0f
        incoming.setMediaItems(items, targetIndex, 0L)
        if (shuffleOrder != null) incoming.setShuffleOrder(shuffleOrder)
        incoming.shuffleModeEnabled = shuffleCopy
        incoming.repeatMode = repeatCopy
        incoming.prepare()
        val started = startOrResumePlayer(incoming, prepareIfIdle = false, forceFocusRequest = true)
        updateCurrentSong()
        _positionMs.value = 0L
        if (started) startPlaybackService()
        return
    }
    audioFadeController.cancelAll(activePlayer, restoreVolume = false)
    audioFadeController.armFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
    if (forward) {
        if (activePlayer.hasNextMediaItem()) activePlayer.seekToNextMediaItem()
        else activePlayer.seekTo(0, 0L)
    } else {
        // “上一首”始终切歌；首项按列表循环回到末项，单曲队列才回到开头。
        if (activePlayer.hasPreviousMediaItem()) activePlayer.seekToPreviousMediaItem()
        else if (activePlayer.mediaItemCount > 1) activePlayer.seekTo(activePlayer.mediaItemCount - 1, 0L)
        else activePlayer.seekTo(0, 0L)
    }
    if (startOrResumePlayer(activePlayer, prepareIfIdle = true, forceFocusRequest = true)) {
        startPendingFadeIfCurrent(activePlayer)
        startPlaybackService()
    }
}

internal fun PlayerController.navigateLazyQueue(forward: Boolean): Boolean {
    val index = lazyOnlineQueueIndex?.takeIf { it in queueSongs.indices } ?: return false
    if (forward && shouldAwaitPersonalFmTail(index)) {
        listeningIntent(ListeningEndReason.NEXT)
        prepareForExplicitPlayback()
        advancePersonalFmAtTail(index, fromAutoAdvance = false)
        return true
    }
    val target = if (forward) nextLazyQueueIndex(index) else previousLazyQueueIndex(index)
    if ((!skipUnavailable || !forward || queueSongs.size == 1) && rejectQishuiPlayback(queueSongs[target], target)) {
        // Keep a legacy catalog-only neighbor from moving the real shuffle cursor or ending the playing track.
        if (_playMode.value == PlayMode.SHUFFLE && target != index) {
            if (forward) onlineShuffleNavigator.previous(queueSongs.size, target) else onlineShuffleNavigator.next(queueSongs.size, target)
        }
        return true
    }
    listeningIntent(if (forward) ListeningEndReason.NEXT else ListeningEndReason.PREVIOUS)
    prepareForExplicitPlayback()
    playLazyOnlineQueueAt(target)
    return true
}

internal fun PlayerController.nextLazyQueueIndex(currentIndex: Int): Int =
    if (_playMode.value == PlayMode.SHUFFLE) {
        onlineShuffleNavigator.next(queueSongs.size, currentIndex)
    } else {
        nextOnlineQueueIndex(queueSongs.size, currentIndex)
    }

internal fun PlayerController.previousLazyQueueIndex(currentIndex: Int): Int =
    if (_playMode.value == PlayMode.SHUFFLE) {
        onlineShuffleNavigator.previous(queueSongs.size, currentIndex)
    } else {
        (currentIndex - 1 + queueSongs.size) % queueSongs.size
    }

internal fun PlayerController.resetOnlineShuffleNavigation() {
    val currentIndex = lazyOnlineQueueIndex
    if (
        _playMode.value == PlayMode.SHUFFLE &&
        currentIndex != null &&
        currentIndex in queueSongs.indices
    ) {
        onlineShuffleNavigator.reset(queueSongs.size, currentIndex)
    } else {
        onlineShuffleNavigator.clear()
    }
    prefetchNavigationRevision.value++
}

internal fun PlayerController.advanceAfterMediaFailure(p: ExoPlayer, index: Int, playIntent: Boolean): Boolean {
    if (!playIntent || !skipUnavailable || suppressPendingAutoplay || pausedByAudioFocusLoss ||
        _sleepTimerState.value.waitingForTrackEnd || playerInstance !== p || currentQueueIndex() != index ||
        queueItemUids.size <= 1 || audioFadeController.isFadingOutToPause) return false
    val uid = queueItemUids.getOrNull(index) ?: return false
    val chain = mediaFailureChain ?: UnavailableQueueAdvance(automatic = true)
    if (!chain.canAdvance) return false
    val local = lazyOnlineQueueIndex == null
    if (local && (p.mediaItemCount != queueItemUids.size || p.currentMediaItemIndex != index ||
            p.currentMediaItem?.mediaId != queueSongs[index].stableKey)) return false
    val next = chain.nextAfterMediaFailure(uid, queueItemUids, index, _playMode.value, onlineShuffleNavigator,
        nativeNext = if (local) { from ->
            p.currentTimeline.getNextWindowIndex(from, Player.REPEAT_MODE_ALL, p.shuffleModeEnabled)
        } else null) ?: return false
    mediaFailureChain = chain
    endListening(ListeningEndReason.PLAYBACK_ERROR)
    if (chain.failureCount == 1) AppNoticeCenter.post("跳过无法播放的歌曲「${queueSongs[index].title}」", failure = true)
    listeningIntent(ListeningEndReason.NEXT)
    if (!local) {
        playLazyOnlineQueueAt(next, continueAdvance = chain, fromAutoAdvance = true)
    } else {
        audioFadeController.armTimelineFadeIn(p, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
        p.seekTo(next, 0L)
        p.prepare()
        if (startOrResumePlayer(p, prepareIfIdle = false)) startPlaybackService()
    }
    return true
}
