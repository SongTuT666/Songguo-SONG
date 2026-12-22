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


/** Core playback transport, pause/resume, seek, empty-timeline recovery, position ticker, stall watchdog, and local error recovery. */
internal fun PlayerController.observePlaybackSettings() {
    scope.launch {
        settingsRepository.autoSkipUnavailableSongs.distinctUntilChanged().collect { enabled ->
            skipUnavailable = enabled
            if (!enabled) {
                queueAdvance?.cancel()
                mediaFailureChain = null
            }
        }
    }
    scope.launch {
        settingsRepository.privatePlaybackAccountEnabled.distinctUntilChanged().drop(1).collectLatest {
            refreshPrivatePlaybackPolicy(it)
        }
    }
    scope.launch {
        settingsRepository.playbackInterruptionSettings.collectLatest {
            interruptionSettings = it
            interruptionHandler?.updateSettings(it)
            sharedAudioFocus.updateAllowConcurrentPlayback(
                allow = it.allowConcurrentPlayback,
                isActivelyPlaying = playerInstance?.playWhenReady == true,
            )
        }
    }
    scope.launch {
        settingsRepository.playbackQualityPreferences.collectLatest { updated ->
            val previous = _playbackQualityPreferences.value
            for (source in previous.keys + updated.keys) {
                if (previous[source] != updated[source]) {
                    cachedAudioAuthorityBySource.remove(source)
                }
            }
            _playbackQualityPreferences.value = updated
        }
    }
    scope.launch {
        settingsRepository.audioTransitionMode.collect { mode ->
            if (mode != audioFadeController.transitionMode) {
                cancelFusion(realign = true)
                fusionPreparation.forget()
                if (mode != AudioTransitionMode.SMART) fusionPreparation.releaseWarmWorker()
            }
            audioFadeController.setTransitionMode(mode, playerInstance)
            applyAudioDecoderPolicy(forceReapply = false)
        }
    }
    scope.launch {
        settingsRepository.crossfadeDurationSeconds.collect { seconds ->
            audioFadeController.setCrossfadeDurationSeconds(seconds)
        }
    }
}

internal fun PlayerController.publishMiniPlayPause(active: Player? = playerInstance) {
    if (audioFadeController.isFadingOutToPause) {
        _miniPlayPauseShowsPause.value = false
        return
    }
    val pending = !suppressPendingAutoplay && (
        miniReplacementRequest == lazyOnlineQueueRequest ||
            emptyTimelineResumeJob?.isActive == true ||
            _onlineTransitionPending.value
    )
    _miniPlayPauseShowsPause.value = shouldMiniPlayPauseShowPause(
        pendingAutoStart = pending,
        playWhenReady = active?.playWhenReady == true,
        playbackState = active?.playbackState ?: Player.STATE_IDLE,
        hasMediaItem = active?.currentMediaItem != null,
        playbackSuppressed = active != null &&
            active.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
        hasPlayerError = active?.playerError != null,
    )
}

internal fun PlayerController.wakePositionTicker() {
    // Player and intent events already record their actual event-time evidence.
    // Wake only a slow wait (background playback or idle health), without creating a second 250ms sampler.
    if (positionTickerIntervalMs > PlaybackClockCadence.PLAYING_INTERVAL_MS) {
        positionTickerWakeups.trySend(Unit)
    }
}

internal fun PlayerController.effectiveSavedPositionMs(active: Player?): Long {
    val existing = _positionMs.value.coerceAtLeast(0L)
    if (active == null || active.mediaItemCount <= 0) return existing
    val livePos = active.currentPosition.coerceAtLeast(0L)
    pendingManualSeekHold?.let { hold ->
        val now = SystemClock.elapsedRealtime()
        val currentSongKey = _currentSong.value?.stableKey
        when {
            hold.songKey != currentSongKey || now > hold.deadlineMs -> {
                pendingManualSeekHold = null
            }
            active.isPlaying -> {
                pendingManualSeekHold = null
            }
            kotlin.math.abs(livePos - hold.targetMs) > 2_500L -> {
                return hold.targetMs
            }
        }
    }
    val hasPendingSeek = pendingResumeSeekTarget?.first == _currentSong.value?.stableKey
    val recoveryActive = _onlineTransitionPending.value || emptyTimelineRecoveryProgress != null ||
        emptyTimelineResumeJob?.isActive == true || pendingQueueResolution?.isActive == true
    return if (shouldSyncPlayerPositionToUi(
            livePositionMs = livePos,
            existingUiPositionMs = existing,
            playbackState = active.playbackState,
            hasPlayerError = active.playerError != null,
            recoveryInFlight = recoveryActive,
            hasPendingResumeSeek = hasPendingSeek,
        )
    ) {
        livePos
    } else {
        existing
    }
}

internal fun PlayerController.syncUiPositionIfSafe(active: Player) {
    if (active.mediaItemCount <= 0) return
    _positionMs.value = effectiveSavedPositionMs(active)
}

internal fun PlayerController.recordPausedTimestamp() {
    lastPausedAtElapsedMs = SystemClock.elapsedRealtime()
    resetStallWatchdog()
}

internal fun PlayerController.resetStallWatchdog() {
    stallWatchStartMs = 0L
    stallWatchLastBufferedMs = -1L
    stallWatchLastPositionMs = -1L
    stallWatchPositionFrozenSinceMs = 0L
}

internal fun PlayerController.enforcePendingResumeSeekOnReady(p: ExoPlayer): Boolean {
    val targetEntry = pendingResumeSeekTarget ?: return false
    val mediaId = p.currentMediaItem?.mediaId ?: return false
    if (mediaId != targetEntry.first) {
        pendingResumeSeekTarget = null
        pendingResumeSeekIssued = false
        return false
    }
    val targetMs = targetEntry.second
    val duration = p.duration
    val livePos = p.currentPosition.coerceAtLeast(0L)
    if (targetMs <= 1_500L || livePos >= targetMs - 2_000L) {
        pendingResumeSeekTarget = null
        pendingResumeSeekIssued = false
        return false
    }
    if (!pendingResumeSeekIssued && p.isCurrentMediaItemSeekable && duration > 0L) {
        val clampedTarget = targetMs.coerceAtMost((duration - 250L).coerceAtLeast(0L))
        if (clampedTarget > livePos + 1_500L) {
            pendingResumeSeekIssued = true
            _positionMs.value = clampedTarget
            p.seekTo(clampedTarget)
            return true
        }
    }
    if (!p.isCurrentMediaItemSeekable) {
        pendingResumeSeekTarget = null
        pendingResumeSeekIssued = false
    }
    return false
}

internal fun PlayerController.releasePlayerImpl() {
    fusionFailedPairKey = null
    cancelFusion()
    fusionPreparation.forget()
    fusionPreparation.releaseWarmWorker()
    endListening(ListeningEndReason.PLAYER_RELEASED)
    recordPausedTimestamp()
    sharedAudioFocus.abandonFocus()
    interruptionHandler?.release()
    interruptionHandler = null
    _onlineTransitionPending.value = false
    pendingManualSeekHold = null
    crossfadeAdvancingTrack = false
    syncCrossfadeForegroundHold()
    advanceLazyOnlineQueueRequest()
    emptyTimelineResumeJob?.cancel()
    emptyTimelineResumeJob = null
    pausedByAudioFocusLoss = false
    suppressPendingAutoplay = true
    recordPauseDiagnostic("release_player", playerInstance)
    sleepTimerGeneration++
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    playerInstance?.setPauseAtEndOfMediaItems(false)
    _sleepTimerState.value = _sleepTimerState.value.asInactive()
    playerInstance?.let { player ->
        audioFadeController.cancelAll(player, restoreVolume = false)
        if (player.mediaItemCount > 0) {
            syncUiPositionIfSafe(player)
            val mediaKey = player.currentMediaItem?.mediaId.orEmpty()
            val mediaDurationMs = player.duration
            if (mediaKey.isNotBlank() && mediaDurationMs > 0L) {
                releasedPlayerDuration = PlaybackRecoveryDuration(mediaKey, mediaDurationMs)
            } else if (releasedPlayerDuration?.songKey != mediaKey) {
                releasedPlayerDuration = null
            }
            if (mediaDurationMs > 0L) _durationMs.value = mediaDurationMs
        }
        // The recorder has already ended this event; persist the actual session position.
        flushPendingStats(_currentSong.value?.stableKey, player)
        player.release()
    }
    cancelPrewarmOnlineUrl()
    playerInstance = null
    cachedActiveMediaId = null
    activeAudioRenderer = null
    _activeAudioDecoder.value = null
    _realAudioStreamInfo.value = null
    _isPlaying.value = false
    prefetchNavigationRevision.value++
    publishMiniPlayPause()
}

internal fun PlayerController.onAppReturnedToForegroundImpl() {
    interruptionHandler?.nudgeOnAppForeground()
    val now = SystemClock.elapsedRealtime()
    val pausedMs = if (lastPausedAtElapsedMs > 0L) (now - lastPausedAtElapsedMs).coerceAtLeast(0L) else 0L
    if (playerInstance == null || pausedMs >= LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS) {
        scope.launch(Dispatchers.IO) { httpClients.evictIdleConnections() }
    }
    val active = playerInstance
    if (active != null && active.playWhenReady && !active.isPlaying) {
        wakePositionTicker()
    }
    // Proactively pre-warm a fresh signed URL off-main as soon as the user returns to the app
    // while paused (or after service reclamation), so pressing Play or seeking responds instantly!
    if (active == null || !active.playWhenReady) {
        maybePrewarmCurrentOnlineUrl(evictSockets = pausedMs >= LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS)
    }
}

internal fun PlayerController.pausePlaybackInternal(immediate: Boolean) {
    playbackFailureNotices.dismiss()
    startupActions.cancelPendingPlayback()
    interruptionHandler?.cancelResume()
    sharedAudioFocus.clearTransientPause()
    pausedByAudioFocusLoss = false
    explicitPauseRevision++
    suppressPendingAutoplay = true
    recordPauseDiagnostic(if (immediate) "stop_playback" else "user_pause", playerInstance)
    _onlineTransitionPending.value = false
    // Cancel pending autoplay and URL recovery while the existing same-queue cache can finish.
    advanceLazyOnlineQueueRequest(invalidateNeighborAudio = false)
    emptyTimelineResumeJob?.cancel()
    emptyTimelineResumeJob = null
    recordPausedTimestamp()
    _isPlaying.value = false
    val active = playerInstance
    if (!immediate && active != null && (active.isPlaying || audioFadeController.isOverlapCrossfadeActive) && audioFadeController.enabled) {
        if (active.mediaItemCount > 0 && audioFadeController.pauseActiveCrossfade(active) {
                if (playerInstance === active && active.mediaItemCount > 0) {
                    syncUiPositionIfSafe(active)
                }
                if (suppressPendingAutoplay) sharedAudioFocus.abandonFocus()
            }
        ) {
            syncUiPositionIfSafe(active)
        } else if (active.mediaItemCount == 0 && audioFadeController.isOverlapCrossfadeActive) {
            audioFadeController.cancelAll(active, restoreVolume = true)
            active.pause()
            sharedAudioFocus.abandonFocus()
        } else {
            audioFadeController.fadeOutAndThen(active, AUDIO_FADE_PAUSE_MS, forPause = true) {
                if (playerInstance === active) {
                    active.pause()
                    if (active.mediaItemCount > 0) syncUiPositionIfSafe(active)
                }
                if (suppressPendingAutoplay) sharedAudioFocus.abandonFocus()
            }
        }
    } else {
        audioFadeController.cancelAll(active, restoreVolume = true)
        active?.let {
            it.pause()
            if (it.mediaItemCount > 0) syncUiPositionIfSafe(it)
        }
        sharedAudioFocus.abandonFocus()
    }
    publishMiniPlayPause()
}

internal fun PlayerController.resumePlaybackImpl() {
    if (deferStartupAction(action = this::resumePlayback)) return
    if (_currentSong.value?.let { !it.isUsingAlternateAudioSource && rejectQishuiPlayback(it, currentQueueIndex()) } == true) return
    playbackFailureNotices.clear()
    // Explicit user Play always unlocks expired-URL recovery even if an earlier automatic attempt ran.
    onlineRefreshAttemptKey = null
    onlineRefreshAttemptCount = 0
    stallWatchRecoveryAttempts = 0
    mediaFailureChain = null
    healthyPlaybackSince = 0L
    prematureEndRecoveryKey = null
    prematureEndRecoveryCount = 0
    val pausedDurationMs = if (lastPausedAtElapsedMs > 0L) {
        (SystemClock.elapsedRealtime() - lastPausedAtElapsedMs).coerceAtLeast(0L)
    } else 0L
    lastManualResumeAtElapsedMs = SystemClock.elapsedRealtime()
    neighborAudioBufferCheck?.invoke()
    if (pausedDurationMs >= LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS) {
        scope.launch(Dispatchers.IO) { httpClients.evictIdleConnections() }
    }
    val activePlayer = player
    prepareForExplicitPlayback()
    val currentSongSnapshot = _currentSong.value
    val mediaIdentityMismatch = currentSongSnapshot != null && activePlayer.mediaItemCount > 0 &&
        activePlayer.currentMediaItem?.mediaId != currentSongSnapshot.stableKey
    if (activePlayer.mediaItemCount == 0 || mediaIdentityMismatch) {
        if (mediaIdentityMismatch) detachCurrentMedia()
        if (listeningEnded) listeningIntent(ListeningEndReason.EXPLICIT_REPLAY)
        resumeEmptyTimeline(activePlayer)
        return
    }
    val curUid = currentQueueIndex().takeIf { it in queueItemUids.indices }?.let { queueItemUids[it] }
    val expiredGrant = currentSongSnapshot?.let { song ->
        song.qishuiPlayback?.matches(song.stableKey, song.remoteStreamUrl) == false
    } == true
    val savedPosition = maxOf(activePlayer.currentPosition.coerceAtLeast(0L), _positionMs.value).coerceAtLeast(0L)
    val knownDuration = activePlayer.duration.takeIf { it > 0L } ?: _durationMs.value.takeIf { it > 0L }
        ?: currentSongSnapshot?.durationMs ?: 0L
    val urlFresh = currentSongSnapshot != null && hasFreshPrefetchedStreamUrl(currentSongSnapshot, curUid)
    val staleOnlineResume = currentSongSnapshot != null && shouldRefreshOnlineStreamOnResume(
        isLocal = currentSongSnapshot.isLocalOrOfflineCachedPlayback(),
        hasPlayerError = activePlayer.playerError != null,
        expiredGrant = expiredGrant,
        playbackState = activePlayer.playbackState,
        currentPositionMs = activePlayer.currentPosition.coerceAtLeast(0L),
        savedPositionMs = savedPosition,
        bufferedPositionMs = activePlayer.bufferedPosition.coerceAtLeast(0L),
        durationMs = knownDuration,
        urlFresh = urlFresh,
        pausedDurationMs = pausedDurationMs,
    )
    // A fully buffered preview may now have a full grant, even for the same login.
    val recheckTrial = currentSongSnapshot?.needsQishuiTrialRefresh(qishuiLoginActive) == true
    val failedRecoverableOnline = currentSongSnapshot != null &&
        !currentSongSnapshot.isLocal &&
        activePlayer.playerError != null
    if (failedRecoverableOnline || ((staleOnlineResume || recheckTrial) &&
        currentSongSnapshot != null &&
        !currentSongSnapshot.isLocalOrOfflineCachedPlayback())
    ) {
        val notice = playbackFailureNotices.beginRecovery("正在重新获取播放地址...")
        val resumeAt = if (recheckTrial && activePlayer.playbackState == Player.STATE_ENDED) 0L else savedPosition
        if (refreshExpiredOnlineUrl(activePlayer, notice, forceResume = true, overridePositionMs = resumeAt)) {
            return
        }
        playbackFailureNotices.finishRecovery(notice)
    } else if (currentSongSnapshot != null && !currentSongSnapshot.isLocalOrOfflineCachedPlayback() && !urlFresh) {
        // Playing immediately from warm RAM buffer (0 ms wait!); quietly pre-warm a fresh URL
        // in the background so future buffer extension or seeking never hits a network wait.
        maybePrewarmCurrentOnlineUrl(evictSockets = pausedDurationMs >= LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS)
    }
    if (activePlayer.playbackState == Player.STATE_IDLE) activePlayer.prepare()
    if (activePlayer.playbackState == Player.STATE_ENDED || listeningEnded) listeningIntent(ListeningEndReason.EXPLICIT_REPLAY)
    if (activePlayer.playbackState == Player.STATE_ENDED) {
        pendingResumeSeekTarget = null
        pendingResumeSeekIssued = false
        activePlayer.seekTo(0, 0L)
    }
    if (audioFadeController.isCrossfadePaused ||
        (audioFadeController.isFadingOutToPause && audioFadeController.isOverlapCrossfadeActive)
    ) {
        if (sharedAudioFocus.acquireFocus(forceRequest = true) && audioFadeController.resumeActiveCrossfade(activePlayer)) {
            _isPlaying.value = true
            publishMiniPlayPause(activePlayer)
            startPlaybackService()
            return
        }
    }
    if (audioFadeController.isFadingOutToPause) {
        // Reversing a pause fade-out mid-flight ramps right back up from the current loudness.
        if (!sharedAudioFocus.acquireFocus(forceRequest = true)) return
        audioFadeController.cancelAll(activePlayer, restoreVolume = false)
        if (activePlayer.isPlaying) {
            audioFadeController.onPlaybackStarted(activePlayer)
            _isPlaying.value = true
            publishMiniPlayPause(activePlayer)
            startPlaybackService()
        } else {
            audioFadeController.armResumeFadeIn(activePlayer, AUDIO_FADE_RESUME_MS)
            if (startOrResumePlayer(activePlayer, prepareIfIdle = true, forceFocusRequest = true)) {
                startPendingFadeIfCurrent(activePlayer)
                _isPlaying.value = true
                publishMiniPlayPause(activePlayer)
                startPlaybackService()
            }
        }
        return
    }
    audioFadeController.armResumeFadeIn(activePlayer, AUDIO_FADE_RESUME_MS)
    if (startOrResumePlayer(activePlayer, prepareIfIdle = true, forceFocusRequest = true)) {
        startPendingFadeIfCurrent(activePlayer)
        startPlaybackService()
    }
}

/** Hardened interruption recovery: handles transient focus re-request and stale idle/expired streams. */
internal fun PlayerController.resumePlaybackFromInterruption(p: ExoPlayer) {
    pausedByAudioFocusLoss = false
    suppressPendingAutoplay = false
    onlineRefreshAttemptKey = null
    onlineRefreshAttemptCount = 0
    stallWatchRecoveryAttempts = 0
    prematureEndRecoveryKey = null
    prematureEndRecoveryCount = 0
    val song = _currentSong.value
    val mediaIdentityMismatch = song != null && p.currentMediaItem != null &&
        p.currentMediaItem?.mediaId != song.stableKey
    if (p.currentMediaItem == null || mediaIdentityMismatch) {
        if (mediaIdentityMismatch) detachCurrentMedia()
        if (queueSongs.isNotEmpty()) {
            resumeEmptyTimeline(p)
        }
        return
    }
    val curIdx = lazyOnlineQueueIndex
    val curUid = curIdx?.let { queueItemUids.getOrNull(it) }
    val expiredGrant = song?.qishuiPlayback?.matches(song.stableKey, song.remoteStreamUrl) == false
    val pausedDurationMs = if (lastPausedAtElapsedMs > 0L) {
        (SystemClock.elapsedRealtime() - lastPausedAtElapsedMs).coerceAtLeast(0L)
    } else 0L
    val savedPos = maxOf(p.currentPosition.coerceAtLeast(0L), _positionMs.value).coerceAtLeast(0L)
    val knownDuration = p.duration.takeIf { it > 0L } ?: _durationMs.value.takeIf { it > 0L }
        ?: song?.durationMs ?: 0L
    val urlFresh = song != null && hasFreshPrefetchedStreamUrl(song, curUid)
    val staleOnlineBuffer = song != null && shouldRefreshOnlineStreamOnResume(
        isLocal = song.isLocalOrOfflineCachedPlayback(),
        hasPlayerError = p.playerError != null,
        expiredGrant = expiredGrant,
        playbackState = p.playbackState,
        currentPositionMs = p.currentPosition.coerceAtLeast(0L),
        savedPositionMs = savedPos,
        bufferedPositionMs = p.bufferedPosition.coerceAtLeast(0L),
        durationMs = knownDuration,
        urlFresh = urlFresh,
        pausedDurationMs = pausedDurationMs,
    )
    val failedRecoverableOnline = song != null && !song.isLocal && p.playerError != null
    if (failedRecoverableOnline || (staleOnlineBuffer && song != null && !song.isLocalOrOfflineCachedPlayback())) {
        val notice = playbackFailureNotices.beginRecovery("正在恢复播放...")
        if (refreshExpiredOnlineUrl(p, notice, forceResume = true, overridePositionMs = savedPos)) {
            return
        }
        playbackFailureNotices.finishRecovery(notice)
    } else if (song != null && !song.isLocalOrOfflineCachedPlayback() && !urlFresh) {
        maybePrewarmCurrentOnlineUrl(evictSockets = pausedDurationMs >= LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS)
    }
    audioFadeController.armResumeFadeIn(p, AUDIO_FADE_RESUME_MS)
    // A returned AUDIOFOCUS_GAIN is already a grant. A quiet-watch fallback
    // still needs an actual grant before startOrResumePlayer can call play().
    if (startOrResumePlayer(p, prepareIfIdle = true)) {
        startPendingFadeIfCurrent(p)
        startPlaybackService()
        wakePositionTicker()
    }
}

/** Finish only this player's explicit rebuild; READY always supplies the actual stream duration. */
internal fun PlayerController.publishRecoveryReadyProgress(activePlayer: ExoPlayer): Boolean {
    if (playerInstance !== activePlayer || activePlayer.mediaItemCount == 0 ||
        activePlayer.playbackState != Player.STATE_READY) return false
    val owner = emptyTimelineRecoveryProgress ?: return false
    val progress = owner.ready(
        activePlayer, lazyOnlineQueueRequest, _currentSong.value?.stableKey,
        activePlayer.currentMediaItem?.mediaId, activePlayer.currentPosition, activePlayer.duration,
    ) ?: return false
    _durationMs.value = progress.durationMs
    // If ExoPlayer clamped initial prepare position to 0 while the stream IS seekable, keep
    // owner.positionMs and issue a seek instead of flashing 0:00 on the progress bar.
    if (progress.positionMs < 1_000L && owner.positionMs > 1_500L &&
        activePlayer.isCurrentMediaItemSeekable && progress.durationMs > owner.positionMs
    ) {
        val clamped = owner.positionMs.coerceAtMost((progress.durationMs - 250L).coerceAtLeast(0L))
        _positionMs.value = clamped
        activePlayer.seekTo(clamped)
        return true
    }
    _positionMs.value = progress.positionMs
    if (progress.complete && emptyTimelineRecoveryProgress === owner) emptyTimelineRecoveryProgress = null
    return true
}

/** The controller can outlive its service. Rebuild media, not just the empty player object. */
internal fun PlayerController.resumeEmptyTimeline(activePlayer: ExoPlayer) {
    audioFadeController.cancelAll(activePlayer, restoreVolume = true)
    val recovery = planPlaybackTimelineRecovery(queueSongs, _currentSong.value?.stableKey, _positionMs.value, currentQueueIndex())
    if (recovery == null) {
        playbackFailureNotices.report("没有可恢复的歌曲，请重新选择歌曲")
        return
    }
    if (!recovery.song.isUsingAlternateAudioSource && rejectQishuiPlayback(recovery.song, recovery.index)) return
    val knownDurationMs = playbackRecoveryKnownDuration(
        recovery.song.stableKey, releasedPlayerDuration, recovery.song.durationMs,
    )
    val advanceChain = if (!recovery.song.isLocal) UnavailableQueueAdvance() else null
    val holdOnlineRecovery = advanceChain != null && !suppressPendingAutoplay
    val request = advanceLazyOnlineQueueRequest(advanceChain = advanceChain, pendingAutoplay = holdOnlineRecovery)
    val targetKey = recovery.song.stableKey
    val targetUid = queueItemUids[recovery.index]
    val progressOwner = PlaybackRecoveryProgress(
        targetKey, activePlayer, request, recovery.positionMs, knownDurationMs,
    )
    emptyTimelineRecoveryProgress = progressOwner
    if (advanceChain != null) lazyOnlineQueueIndex = recovery.index
    _isPlaying.value = advanceChain == null
    emptyTimelineResumeJob = scope.launch(start = CoroutineStart.LAZY) {
        publishMiniPlayPause(activePlayer)
        suspend fun resolve(qqAccount: Long) {
            fun stillCurrent(): Boolean = (recovery.song.source != MusicSource.QQ || qqAccount == qqPlaybackAccountRevision) &&
                emptyTimelineRecoveryProgress === progressOwner && canApplyPlaybackTimelineRecovery(
                request, lazyOnlineQueueRequest, targetKey, _currentSong.value?.stableKey,
                currentQueueItemIndex(queueItemUids, currentQueueIndex(), targetUid) != null, playerInstance === activePlayer,
                activePlayer.mediaItemCount == 0,
            )
            val resolved = if (recovery.song.isLocal) recovery.song else {
                val explicitOfflineKey = recovery.song.platformData[PLAYBACK_OFFLINE_CACHE_KEY]?.takeIf(::isAudioDiskCacheKey)
                val hasPinnedLocal = explicitOfflineKey == null &&
                    !networkQualityAdvisor.isConnected() &&
                    settingsRepository.preferredAudioSource(recovery.song.stableKey)?.musicSource == MusicSource.LOCAL
                val directOffline = when {
                    explicitOfflineKey != null -> offlineAudioCacheIndex.findCompleteByCacheKey(explicitOfflineKey)?.toOfflinePlayableSong(recovery.song)
                    !hasPinnedLocal && !networkQualityAdvisor.isConnected() -> offlineAudioCacheIndex.findCompleteEntry(recovery.song.stableKey)?.toOfflinePlayableSong(recovery.song)
                    else -> null
                }
                // Consume offline cache hit or fresh URL already pre-warmed on foreground return (0 ms API wait!).
                directOffline ?: takeFreshPrewarmedOnlineUrl(targetUid, recovery.song) ?: run {
                    // Paused services may be reclaimed long after signed URLs expire & Doze drops sockets.
                    withContext(Dispatchers.IO) { httpClients.evictIdleConnections() }
                    remoteMusicRepository.invalidatePlaybackCache(recovery.song)
                    suspend fun resolveOnce(): RemoteMusicRepository.PlaybackResolution =
                        try { remoteMusicRepository.resolvePlayback(recovery.song.copy(remoteStreamUrl = null)) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { RemoteMusicRepository.PlaybackResolution(null, "播放地址获取失败，请点击播放重试") }
                    var resolution = resolveOnce()
                    if (resolution.song == null && shouldRetryOnlinePlaybackResolution(resolution, recovery.song.source)) {
                        for (delayMs in ONLINE_RESOLUTION_RETRY_DELAYS_MS) {
                            delay(delayMs)
                            if (!stillCurrent()) return
                            remoteMusicRepository.invalidatePlaybackCache(recovery.song)
                            resolution = resolveOnce()
                            if (resolution.song != null ||
                                !shouldRetryOnlinePlaybackResolution(resolution, recovery.song.source)
                            ) break
                        }
                    }
                    if (!stillCurrent()) return
                    resolution.song
                        ?: offlineAudioCacheIndex.findCompleteEntry(recovery.song.stableKey)?.toOfflinePlayableSong(recovery.song)
                        ?: run {
                        if (handleOnlineUnplayableAdvance(resolution, targetUid, advanceChain,
                                { currentQueueIndex().takeIf { stillCurrent() } }, autoplay = true, fromAutoAdvance = false)) return
                        playbackResolutionFailureNotice(
                            resolution.message, resolution.externalStarted,
                            "播放地址获取失败，请点击播放重试",
                        )?.let(playbackFailureNotices::report)
                        return
                    }
                }
            }
            if (!stillCurrent()) return
            val index = currentQueueItemIndex(queueItemUids, currentQueueIndex(), targetUid) ?: return
            val playable = if (recovery.song.source == MusicSource.QQ) authorizedQqQueueSong(queueSongs[index], resolved, queueSongs) ?: run {
                playbackFailureNotices.report("QQ 音乐返回的播放资料与所选歌曲不符，请重试")
                return
            } else resolved
            currentCoroutineContext().ensureActive()
            if (queueAdvance === advanceChain) queueAdvance = null
            queueSongs[index] = playable
            markQueueUrlResolved(targetUid, playable)
            _queue.value = queueSongs.toList()
            _currentSong.value = playable
            val lazyQueue = recovery.lazyQueue || conflictingQishuiItemUids.isNotEmpty()
            lazyOnlineQueueIndex = if (lazyQueue) index else null
            val listeningBefore = captureListeningState()
            val listeningTime = listeningClock.now()
            listeningSemanticPending = true
            preservedTransitionPositionMs = playable.stableKey to progressOwner.positionMs
            pendingResumeSeekTarget = (playable.stableKey to progressOwner.positionMs).takeIf { progressOwner.positionMs > 1_500L }
            pendingResumeSeekIssued = false
            val resumedCacheKey = resolveStreamCacheKey(playable)
            registerPlayableForOfflineCache(playable, resumedCacheKey)
            if (lazyQueue) {
                activePlayer.setMediaItem(playable.toMediaItem(resumedCacheKey), progressOwner.positionMs)
            } else {
                activePlayer.setMediaItems(queueSongs.map { it.toMediaItem() }, index, progressOwner.positionMs)
            }
            applyPlayMode(_playMode.value, persist = false)
            activePlayer.prepare()
            resourceListeningBoundary(listeningBefore, listeningTime)
            if (!suppressPendingAutoplay) {
                audioFadeController.armTimelineFadeIn(activePlayer, AUDIO_FADE_RESUME_MS, resume = true)
                if (startOrResumePlayer(activePlayer, prepareIfIdle = false, forceFocusRequest = true)) {
                    startPlaybackService()
                }
                if (advanceChain != null) persistCurrentQueue(progressOwner.positionMs)
            }
            prefetchOnlineQueueAround(index)
        }
        try {
            readSelectedPlayback(recovery.song, request, targetUid, ::resolve)
        } catch (cancelled: CancellationException) {
            if (emptyTimelineRecoveryProgress === progressOwner) emptyTimelineRecoveryProgress = null
            throw cancelled
        } catch (error: Exception) {
            if (emptyTimelineRecoveryProgress === progressOwner) emptyTimelineRecoveryProgress = null
            if (request == lazyOnlineQueueRequest && playerInstance === activePlayer) {
                playbackFailureNotices.report("恢复播放失败，请点击播放重试")
            }
        } finally {
            if (emptyTimelineRecoveryProgress === progressOwner && activePlayer.mediaItemCount == 0) {
                emptyTimelineRecoveryProgress = null
            }
            if (request == lazyOnlineQueueRequest && playerInstance === activePlayer) {
                if (queueAdvance === advanceChain) queueAdvance = null
                if (holdOnlineRecovery) {
                    _onlineTransitionPending.value = false
                    miniReplacementRequest = null
                }
                _isPlaying.value = activePlayer.playWhenReady && activePlayer.mediaItemCount > 0
                emptyTimelineResumeJob = null
                startPendingFadeIfCurrent(activePlayer)
                publishMiniPlayPause(activePlayer)
            }
        }
    }
    advanceChain?.attach(emptyTimelineResumeJob)
    emptyTimelineResumeJob?.start()
}

internal fun PlayerController.seekToImpl(ms: Long) {
    if (deferStartupAction(startsPlayback = false) { seekTo(ms) }) return
    queueAdvance?.cancel()
    historyPlaybackIntentEpoch++
    val before = captureListeningState()
    val time = listeningClock.now()
    listeningSemanticPending = true
    val curSong = _currentSong.value
    val activePlayer = playerInstance?.takeIf {
        it.mediaItemCount > 0 && (curSong == null || it.currentMediaItem?.mediaId == curSong.stableKey)
    }
    val duration = activePlayer?.duration?.takeIf { it > 0L } ?: _durationMs.value
    val target = ms.coerceIn(0L, duration.coerceAtLeast(0L))
    val pendingPlayer = playerInstance?.takeIf { it.mediaItemCount == 0 }
    val pendingSeek = pendingPlayer != null && emptyTimelineResumeJob?.isActive == true &&
        emptyTimelineRecoveryProgress?.seekPending(
            pendingPlayer, lazyOnlineQueueRequest, curSong?.stableKey, target,
        ) == true
    if (!pendingSeek) emptyTimelineRecoveryProgress = null
    pendingResumeSeekTarget = null
    pendingResumeSeekIssued = false
    if (activePlayer == null && (_onlineTransitionPending.value || pendingQueueResolution?.isActive == true)) {
        pendingSeekPositionMs = target
    }
    lastManualSeekAtElapsedMs = SystemClock.elapsedRealtime()
    lyricClockSeekRevision++
    val curPosBeforeSeek = activePlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
    val bufPosBeforeSeek = activePlayer?.bufferedPosition?.coerceAtLeast(0L) ?: 0L
    val insideRamBuffer = activePlayer != null && isTargetInsideWarmBuffer(
        targetMs = target,
        currentPositionMs = curPosBeforeSeek,
        bufferedPositionMs = bufPosBeforeSeek,
        durationMs = duration.coerceAtLeast(0L),
    )
    if (activePlayer?.playWhenReady == true && curSong != null &&
        !curSong.isLocalOrOfflineCachedPlayback() && !insideRamBuffer
    ) {
        livePlaybackStarvedOrBuffering = true
        val activeFusion = fusionPair
        if (activeFusion != null && shouldYieldOnlineFusionOnSeek(
                onlineFusion = activeFusion.online,
                fusionState = activeFusion.port.state,
                insideWarmBuffer = false,
            )
        ) {
            cancelFusion()
        }
    }
    // Immediately yield any competing background neighbor prefetch so the seek owns 100% bandwidth.
    neighborAudioBufferCheck?.invoke()
    audioFadeController.onManualSeek(activePlayer)
    pendingManualSeekHold = curSong?.stableKey?.let {
        PlayerController.ManualSeekHold(
            songKey = it,
            targetMs = target,
            deadlineMs = lastManualSeekAtElapsedMs + 2_500L,
        )
    }
    // If the track's signed URL expired during background pause and the user scrubs outside the
    // warm RAM buffer, swap in our already pre-warmed fresh URL immediately instead of waiting
    // for ExoPlayer to hit a 403/timeout on the stale CDN URL.
    val curIdx = currentQueueIndex()
    val curUid = curIdx.takeIf { it in queueItemUids.indices }?.let { queueItemUids[it] }
    if (activePlayer != null && curSong != null && !curSong.isLocalOrOfflineCachedPlayback() &&
        !hasFreshPrefetchedStreamUrl(curSong, curUid)
    ) {
        if (!insideRamBuffer && prewarmedOnlineUrls[curUid]?.first?.stableKey == curSong.stableKey) {
            val notice = playbackFailureNotices.beginRecovery("正在定位播放进度...")
            if (refreshExpiredOnlineUrl(activePlayer, notice, forceResume = activePlayer.playWhenReady, overridePositionMs = target)) {
                _positionMs.value = target
                submitListening(captureListeningState(), time, ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.SEEK, before))
                return
            }
            playbackFailureNotices.finishRecovery(notice)
        }
    }
    activePlayer?.seekTo(target)
    _positionMs.value = target
    submitListening(captureListeningState(), time, ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.SEEK, before))
    if (activePlayer != null && !_onlineTransitionPending.value) {
        flushPendingStats(_currentSong.value?.stableKey, activePlayer)
    }
}

internal fun PlayerController.updateCurrentSong() {
    val index = currentQueueIndex()
    _currentSong.value = if (index >= 0) queueSongs.getOrNull(index) else null
}

internal fun PlayerController.startPositionTicker() {
    scope.launch {
        var hadSubscribers = _positionMs.subscriptionCount.value > 0
        _positionMs.subscriptionCount
            .map { it > 0 }
            .distinctUntilChanged()
            .collect { hasSubscribers ->
                if (hasSubscribers) {
                    playerInstance?.takeIf { it.mediaItemCount > 0 }?.let { active ->
                        syncUiPositionIfSafe(active)
                    }
                    wakePositionTicker()
                } else if (hadSubscribers) {
                    playerInstance?.takeIf { it.isPlaying }?.let { active ->
                        flushPendingStats(_currentSong.value?.stableKey, active)
                    }
                }
                hadSubscribers = hasSubscribers
            }
    }
    scope.launch {
        while (true) {
            val p = playerInstance
            val actuallyPlaying = p?.isPlaying == true
            val unsuppressedPlayIntent = p?.playWhenReady == true &&
                p.mediaItemCount > 0 &&
                p.playerError == null &&
                p.playbackState != Player.STATE_ENDED &&
                p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
            val workPending = unsuppressedPlayIntent ||
                (p?.playWhenReady == true && p.playbackState == Player.STATE_BUFFERING) ||
                _isPlaying.value || _onlineTransitionPending.value || _qualitySwitching.value ||
                pendingQueueResolution?.isActive == true || emptyTimelineResumeJob?.isActive == true ||
                startupRestoreJob?.isActive == true
            val baseIntervalMs = PlaybackClockCadence.intervalMs(actuallyPlaying, workPending)
            val backgroundPlaying = actuallyPlaying &&
                _positionMs.subscriptionCount.value == 0 &&
                !_onlineTransitionPending.value &&
                !_qualitySwitching.value &&
                pendingQueueResolution?.isActive != true &&
                emptyTimelineResumeJob?.isActive != true &&
                startupRestoreJob?.isActive != true
            positionTickerIntervalMs = if (backgroundPlaying) {
                maxOf(baseIntervalMs, BACKGROUND_PLAYING_INTERVAL_MS)
            } else {
                baseIntervalMs
            }
            positionTickerChecks++
            updateLivePlaybackBufferPressure(p)
            neighborAudioBufferCheck?.invoke()
            if (p != null) yieldOnlineFusionIfStarved(p)
            // Events still publish even identical samples/boundaries. Steady-state unchanged
            // playback samples the ledger every 2s (well inside 10s confirmation / 30s checkpoint
            // windows) instead of 4Hz, cutting IO channel wakeups & snapshot allocs by 87.5%.
            val state = captureListeningState()
            val sampledAt = listeningClock.now()
            val prevTime = lastListeningTime
            val steadyUnchangedPlaying = state.isActuallyPlaying &&
                state == lastListeningState &&
                prevTime != null &&
                sampledAt.zoneId == prevTime.zoneId &&
                (sampledAt.monotonicMs - prevTime.monotonicMs) in 0L until 2_000L
            if (!steadyUnchangedPlaying &&
                PlaybackClockCadence.shouldSample(state, lastListeningState, sampledAt, prevTime)
            ) {
                submitListening(state, sampledAt, fromPositionTicker = true)
            } else {
                positionTickerIdleSamplesSkipped++
            }
            if (actuallyPlaying && p != null) {
                startPendingFadeIfCurrent(p)
                audioFadeController.ensureAudibleWhenPlaying(p)
                publishPlayingProgress(p, background = backgroundPlaying)
                evaluatePlaybackStallWatchdog(p)
                val crossfadeTickMs = evaluateCrossfadeWindow(p)
                if (crossfadeTickMs != null) {
                    positionTickerIntervalMs = minOf(positionTickerIntervalMs, crossfadeTickMs)
                }
            } else {
                if (fusionLookaheadJob?.isActive == true) cancelFusionLookahead()
                if (p != null && workPending) {
                    evaluatePlaybackStallWatchdog(p)
                } else {
                    resetStallWatchdog()
                }
            }
            publishMixStatus()
            if (!actuallyPlaying && !workPending) {
                // Event-driven park: zero idle wakeups while paused; resumes immediately on any playback event.
                positionTickerWakeups.receive()
            } else if (positionTickerIntervalMs > PlaybackClockCadence.PLAYING_INTERVAL_MS) {
                withTimeoutOrNull(positionTickerIntervalMs) { positionTickerWakeups.receive() }
            } else {
                delay(positionTickerIntervalMs)
            }
        }
    }
}

internal fun PlayerController.evaluatePlaybackStallWatchdog(p: ExoPlayer) {
    if (playerInstance !== p) return
    val song = _currentSong.value ?: run {
        resetStallWatchdog()
        return
    }
    val key = "${song.stableKey}:${p.playbackState}"
    val now = SystemClock.elapsedRealtime()
    val liveBuffered = p.bufferedPosition.coerceAtLeast(0L)
    val livePos = p.currentPosition.coerceAtLeast(0L)
    val liveDuration = p.duration.takeIf { it > 0L } ?: song.durationMs
    if (stallWatchKey != key || stallWatchStartMs <= 0L) {
        stallWatchKey = key
        stallWatchStartMs = now
        stallWatchLastBufferedMs = liveBuffered
        stallWatchLastPositionMs = livePos
        stallWatchPositionFrozenSinceMs = 0L
        return
    }
    if (p.playbackState == Player.STATE_READY && p.isPlaying) {
        // Detect a wedged AudioTrack / decoder where ExoPlayer still reports STATE_READY + isPlaying
        // while currentPosition stays completely frozen (no audio output, progress stuck).
        val nearEnd = liveDuration > 0L && livePos >= (liveDuration - 600L).coerceAtLeast(0L)
        if (nearEnd || stallWatchLastPositionMs < 0L || kotlin.math.abs(livePos - stallWatchLastPositionMs) >= 60L) {
            stallWatchLastPositionMs = livePos
            stallWatchPositionFrozenSinceMs = 0L
            stallWatchStartMs = now
            stallWatchLastBufferedMs = liveBuffered
            return
        }
        if (stallWatchPositionFrozenSinceMs <= 0L) {
            stallWatchPositionFrozenSinceMs = now
            return
        }
    } else {
        stallWatchLastPositionMs = livePos
        stallWatchPositionFrozenSinceMs = 0L
        if (p.playbackState == Player.STATE_BUFFERING && liveBuffered >= stallWatchLastBufferedMs + 500L) {
            // Buffer is genuinely downloading; reset stall timer cleanly.
            stallWatchStartMs = now
            stallWatchLastBufferedMs = liveBuffered
            return
        }
    }
    val positionFrozenMs = if (stallWatchPositionFrozenSinceMs > 0L) {
        (now - stallWatchPositionFrozenSinceMs).coerceAtLeast(0L)
    } else {
        0L
    }
    val recoveryInFlight = _onlineTransitionPending.value || _qualitySwitching.value ||
        pendingQueueResolution?.isActive == true || emptyTimelineResumeJob?.isActive == true ||
        startupRestoreJob?.isActive == true
    val action = detectPlaybackStallAction(
        isLocal = song.isLocalOrOfflineCachedPlayback(),
        playWhenReady = p.playWhenReady,
        isPlaying = p.isPlaying,
        playbackState = p.playbackState,
        suppressed = p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
        fadingOutToPause = audioFadeController.isFadingOutToPause,
        recoveryInFlight = recoveryInFlight,
        stalledElapsedMs = (now - stallWatchStartMs).coerceAtLeast(0L),
        hasPlayerError = p.playerError != null,
        hasMediaItem = p.mediaItemCount > 0,
        positionFrozenMs = positionFrozenMs,
    )
    if (action == PlaybackStallAction.NONE) return
    if (stallWatchRecoveryAttempts >= 2) return
    stallWatchRecoveryAttempts++
    resetStallWatchdog()
    val savedPos = maxOf(p.currentPosition.coerceAtLeast(0L), _positionMs.value).coerceAtLeast(0L)
    when (action) {
        PlaybackStallAction.REFRESH_ONLINE_URL -> {
            Log.w(TAG, "Playback stalled in STATE_BUFFERING at ${savedPos}ms; refreshing online stream")
            scope.launch(Dispatchers.IO) { httpClients.evictIdleConnections() }
            val notice = playbackFailureNotices.beginRecovery("缓冲超时，正在重新连接...")
            if (song.source == MusicSource.QQ) remoteMusicRepository.reportFailedPlaybackNode(song)
            remoteMusicRepository.invalidatePlaybackCache(song)
            if (!refreshExpiredOnlineUrl(p, notice, forceResume = true, overridePositionMs = savedPos)) {
                playbackFailureNotices.finishRecovery(notice)
            }
        }
        PlaybackStallAction.RECOVER_STALLED_READY -> {
            Log.w(TAG, "Playback frozen in STATE_READY (isPlaying=${p.isPlaying}, frozen=${positionFrozenMs}ms) at ${savedPos}ms; recovering deck")
            cancelFusion()
            audioFadeController.cancelAll(p, restoreVolume = true)
            if (!song.isLocalOrOfflineCachedPlayback()) {
                scope.launch(Dispatchers.IO) { httpClients.evictIdleConnections() }
                val notice = playbackFailureNotices.beginRecovery("正在恢复播放...")
                if (song.source == MusicSource.QQ) remoteMusicRepository.reportFailedPlaybackNode(song)
                remoteMusicRepository.invalidatePlaybackCache(song)
                if (refreshExpiredOnlineUrl(p, notice, forceResume = true, overridePositionMs = savedPos, bypassDiskCache = positionFrozenMs >= READY_FROZEN_RECOVERY_MS)) {
                    return
                }
                playbackFailureNotices.finishRecovery(notice)
            }
            pendingResumeSeekTarget = (song.stableKey to savedPos).takeIf { savedPos > 1_500L }
            pendingResumeSeekIssued = false
            val hadHold = _onlineTransitionPending.value
            _onlineTransitionPending.value = true
            internalFocusToggleDepth++
            try {
                p.pause()
                p.prepare()
                if (savedPos > 0L && p.isCurrentMediaItemSeekable) p.seekTo(savedPos)
                audioFadeController.armResumeFadeIn(p, AUDIO_FADE_RESUME_MS)
                startOrResumePlayer(p, prepareIfIdle = true)
                startPendingFadeIfCurrent(p)
            } finally {
                internalFocusToggleDepth--
                if (!hadHold) _onlineTransitionPending.value = false
            }
        }
        PlaybackStallAction.NONE -> Unit
    }
}

internal fun PlayerController.publishPlayingProgress(p: ExoPlayer, background: Boolean = false) {
    if (!background || _positionMs.subscriptionCount.value > 0) {
        syncUiPositionIfSafe(p)
    }
    val now = SystemClock.elapsedRealtime()
    if (p.isPlaying && !suppressPendingAutoplay && p.currentMediaItem?.mediaId == _currentSong.value?.stableKey) {
        if (healthyPlaybackSince == 0L) healthyPlaybackSince = now
        if (now - healthyPlaybackSince >= 2_000L) {
            onlineRefreshAttemptKey = null
            onlineRefreshAttemptCount = 0
            mediaFailureChain = null
        }
    } else healthyPlaybackSince = 0L
    val persistInterval = if (background) BACKGROUND_PROGRESS_PERSIST_INTERVAL_MS else PROGRESS_PERSIST_INTERVAL_MS
    if (now - lastProgressSaveMonotonicMs >= persistInterval) {
        flushPendingStats(songStableKey = _currentSong.value?.stableKey, player = p)
    }
}

internal fun PlayerController.handleLocalPlaybackError(
    p: ExoPlayer,
    song: Song,
    error: PlaybackException,
) {
    val isPermissionDenied = error.cause is SecurityException || error.cause?.cause is SecurityException
    if (isPermissionDenied) {
        _isPlaying.value = false
        playbackFailureNotices.report("缺少本地音频访问权限，请重新授予音频权限后重试")
        endListening(ListeningEndReason.PLAYBACK_ERROR)
        if (p.playWhenReady) {
            internalFocusPauseDepth++
            try {
                p.pause()
            } finally {
                internalFocusPauseDepth--
            }
        }
        sharedAudioFocus.abandonFocus()
        return
    }
    val shouldContinue = p.playWhenReady && !suppressPendingAutoplay
    val index = currentQueueIndex()
    val itemUid = queueItemUids.getOrNull(index)
    val request = lazyOnlineQueueRequest
    val holdForeground = shouldContinue && !suppressPendingAutoplay
    if (holdForeground) _onlineTransitionPending.value = true
    _isPlaying.value = false
    scope.launch {
        try {
            val rebound = try {
                val fresh = musicRepository.loadSongsForPlayback(forceRefresh = true)
                fresh.firstOrNull { it.id == song.id }
                    ?: song.path?.takeIf(String::isNotBlank)?.let { oldPath ->
                        fresh.firstOrNull { it.path == oldPath }
                    }
                    ?: fresh.firstOrNull {
                        it.title == song.title && it.artist == song.artist &&
                            kotlin.math.abs(it.durationMs - song.durationMs) <= 2_000L
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (playerInstance !== p || request != lazyOnlineQueueRequest) return@launch
            val liveIndex = itemUid?.let { currentQueueItemIndex(queueItemUids, currentQueueIndex(), it) } ?: return@launch
            if (rebound != null && rebound.id != song.id) {
                queueSongs[liveIndex] = rebound
                _queue.value = queueSongs.toList()
                _currentSong.value = rebound
                val mediaIndex = if (lazyOnlineQueueIndex != null) 0 else liveIndex
                if (lazyOnlineQueueIndex != null || mediaIndex >= p.mediaItemCount) {
                    p.setMediaItem(rebound.toMediaItem(), 0L)
                } else {
                    p.replaceMediaItem(mediaIndex, rebound.toMediaItem())
                    p.seekTo(mediaIndex, 0L)
                }
                p.prepare()
                if (shouldContinue && !suppressPendingAutoplay &&
                    startOrResumePlayer(p, prepareIfIdle = false)
                ) {
                    startPlaybackService()
                }
                return@launch
            }
            val message = when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                    "找不到本地音频文件「${song.title}」，可能已被移动或删除"
                else ->
                    "本地音频「${song.title}」无法解码或已损坏"
            }
            if (skippableMediaFailure(error.errorCode) &&
                advanceAfterMediaFailure(p, liveIndex, shouldContinue)) return@launch
            recordPauseDiagnostic("local_playback_error", p)
            playbackFailureNotices.report(message)
            endListening(ListeningEndReason.PLAYBACK_ERROR)
            if (p.playWhenReady) {
                internalFocusPauseDepth++
                try {
                    p.pause()
                } finally {
                    internalFocusPauseDepth--
                }
            }
            sharedAudioFocus.abandonFocus()
        } finally {
            if (holdForeground && request == lazyOnlineQueueRequest) {
                _onlineTransitionPending.value = false
            }
        }
    }
}

internal fun PlayerController.prepareForExplicitPlayback() {
    mediaFailureChain = null
    ownQueueAdvance(null)
    emptyTimelineRecoveryProgress = null
    historyPlaybackIntentEpoch++
    interruptionHandler?.cancelResume()
    pausedByAudioFocusLoss = false
    suppressPendingAutoplay = false
    emptyTimelineResumeJob?.cancel()
    emptyTimelineResumeJob = null
    if (_sleepTimerState.value.waitingForTrackEnd) {
        sleepTimerGeneration++
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        playerInstance?.setPauseAtEndOfMediaItems(false)
        _sleepTimerState.value = _sleepTimerState.value.asInactive()
    }
}

internal const val PLAYBACK_BUFFER_FOR_PLAYBACK_MS = 1_000
internal const val PLAYBACK_BUFFER_AFTER_REBUFFER_MS = 2_500
internal const val ONLINE_SEEK_BACKGROUND_COOLDOWN_MS = 5_000L
internal const val ONLINE_BACKGROUND_MIN_BUFFER_MS = 10_000L
internal const val ONLINE_NEAR_END_FUSION_MIN_BUFFER_MS = 5_000L
internal const val ONLINE_FUSION_URGENT_REMAINING_MS = 35_000L

internal fun isTargetInsideWarmBuffer(
    targetMs: Long,
    currentPositionMs: Long,
    bufferedPositionMs: Long,
    backBufferMarginMs: Long = 85_000L,
    durationMs: Long = 0L,
): Boolean {
    val bufferedToEnd = durationMs > 0L && bufferedPositionMs >= durationMs - 1_000L
    val forwardWarm = bufferedToEnd || targetMs <= bufferedPositionMs - 1_000L
    return targetMs >= (currentPositionMs - backBufferMarginMs).coerceAtLeast(0L) && forwardWarm
}

internal fun isLiveOnlinePlaybackStarved(
    isLocal: Boolean,
    playWhenReady: Boolean,
    playbackState: Int,
    totalBufferedDurationMs: Long,
    bufferedPositionMs: Long,
    durationMs: Long,
    minHealthyBufferMs: Long = 8_000L,
): Boolean {
    if (isLocal || !playWhenReady) return false
    if (playbackState == Player.STATE_BUFFERING) return true
    if (durationMs > 0L && bufferedPositionMs >= durationMs - 1_000L) return false
    return totalBufferedDurationMs < minHealthyBufferMs
}

internal fun hasBackgroundPlaybackHeadroom(
    isLocalCurrentSong: Boolean,
    starvedOrBuffering: Boolean,
    lastManualSeekAtElapsedMs: Long,
    nowElapsedMs: Long,
    seekCooldownMs: Long = ONLINE_SEEK_BACKGROUND_COOLDOWN_MS,
): Boolean {
    if (isLocalCurrentSong) return true
    if (starvedOrBuffering) return false
    if (lastManualSeekAtElapsedMs > 0L && (nowElapsedMs - lastManualSeekAtElapsedMs) in 0L until seekCooldownMs) {
        return false
    }
    return true
}

internal fun shouldYieldOnlineFusionOnSeek(
    onlineFusion: Boolean,
    fusionState: String,
    insideWarmBuffer: Boolean,
): Boolean = onlineFusion && fusionState == "planning" && !insideWarmBuffer

internal fun canStartOnlineFusionPlanning(
    online: Boolean,
    needsStream: Boolean,
    isPlaying: Boolean,
    playbackState: Int,
    currentPositionMs: Long,
    totalBufferedDurationMs: Long,
    bufferedPositionMs: Long,
    durationMs: Long,
    remainingMs: Long,
    lastManualSeekAtElapsedMs: Long,
    nowElapsedMs: Long,
): Boolean {
    if (currentPositionMs < 1_000L) return false
    if (!online || !needsStream) return true
    val bufferedToEnd = durationMs > 0L && bufferedPositionMs >= durationMs - 1_000L
    if (bufferedToEnd) return true
    if (playbackState != Player.STATE_READY || !isPlaying) return false
    if (remainingMs > ONLINE_FUSION_URGENT_REMAINING_MS &&
        lastManualSeekAtElapsedMs > 0L &&
        (nowElapsedMs - lastManualSeekAtElapsedMs) in 0L until ONLINE_SEEK_BACKGROUND_COOLDOWN_MS
    ) {
        return false
    }
    val requiredBufferMs = if (remainingMs > ONLINE_FUSION_URGENT_REMAINING_MS) {
        ONLINE_BACKGROUND_MIN_BUFFER_MS
    } else {
        ONLINE_NEAR_END_FUSION_MIN_BUFFER_MS
    }
    return totalBufferedDurationMs >= requiredBufferMs
}

internal fun PlayerController.updateLivePlaybackBufferPressure(p: ExoPlayer?) {
    if (p == null) {
        livePlaybackStarvedOrBuffering = false
        return
    }
    val isLocal = _currentSong.value?.isLocalOrOfflineCachedPlayback() == true
    livePlaybackStarvedOrBuffering = isLiveOnlinePlaybackStarved(
        isLocal = isLocal,
        playWhenReady = p.playWhenReady,
        playbackState = p.playbackState,
        totalBufferedDurationMs = p.totalBufferedDuration.coerceAtLeast(0L),
        bufferedPositionMs = p.bufferedPosition.coerceAtLeast(0L),
        durationMs = p.duration.coerceAtLeast(0L),
    )
}

internal fun PlayerController.yieldOnlineFusionIfStarved(p: ExoPlayer) {
    val pair = fusionPair ?: return
    if (!pair.online || pair.port.state != "planning" || pair.work?.isActive != true) return
    val duration = p.duration
    val remainingMs = if (duration > 0L) (duration - p.currentPosition).coerceAtLeast(0L) else Long.MAX_VALUE
    if (remainingMs <= ONLINE_FUSION_URGENT_REMAINING_MS) return
    val bufferedToEnd = duration > 0L && p.bufferedPosition >= duration - 1_000L
    if (bufferedToEnd) return
    if (p.playWhenReady && (p.playbackState == Player.STATE_BUFFERING || p.totalBufferedDuration < 2_500L)) {
        cancelFusion()
    }
}
