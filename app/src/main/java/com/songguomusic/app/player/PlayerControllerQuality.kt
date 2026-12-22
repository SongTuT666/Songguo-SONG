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


/** Playback quality switching, availability probing, and cross-source smart audio fallback switching. */
internal suspend fun PlayerController.refreshCurrentPlaybackAvailabilityImpl() = qualitySwitchMutex.withLock {
    val index = currentQueueIndex()
    val snapshot = queueSongs.getOrNull(index) ?: return@withLock
    if (snapshot.source != MusicSource.NETEASE) return@withLock
    val observed = remoteMusicRepository.refreshPlaybackAvailability(snapshot)
    val latest = queueSongs.getOrNull(index) ?: return@withLock
    if (currentQueueIndex() != index || latest.stableKey != snapshot.stableKey ||
        _currentSong.value?.stableKey != snapshot.stableKey) return@withLock
    val annotated = latest.withNeteaseAvailabilityFrom(observed)
    if (annotated != latest) {
        queueSongs[index] = annotated
        _queue.value = queueSongs.toList()
        _currentSong.value = annotated
        val queueSnapshot = queueSongs.toList()
        checkpointWriter.enqueue { playbackSessionRepository.saveQueueMetadata(queueSnapshot) }
    }
}

/** Exact quality switch preserves queue, progress and paused/playing state. */
internal suspend fun PlayerController.changePlaybackQualityImpl(
    source: MusicSource,
    requested: PlaybackQuality,
): String? = qualitySwitchMutex.withLock {
    if (!source.supportsPlaybackQuality()) return@withLock "当前音源暂不支持切换音质"

    if (source == MusicSource.NETEASE) fusionPreparation.forget()
    val normalized = normalizePlaybackQuality(source, requested)
    val currentIndex = currentQueueIndex()
    val current = queueSongs.getOrNull(currentIndex) ?: _currentSong.value
    val switchingCurrent = current?.source == source &&
        !current.isUsingAlternateAudioSource &&
        currentIndex in queueSongs.indices
    if (switchingCurrent) unavailableQueueRow(requireNotNull(current), currentIndex)?.let { return@withLock it }

    // 没有正在播放该平台歌曲时，只更新下一次播放使用的默认档位。先持久化，成功后
    // 才清理旧 URL；持久化失败时队列和内存偏好都保持原状。
    if (!switchingCurrent) {
        try {
            settingsRepository.setPlaybackQuality(source, normalized)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            return@withLock "${source.displayName}音质设置保存失败，请稍后重试"
        }
        cachedAudioAuthorityBySource.remove(source)
        _playbackQualityPreferences.value = _playbackQualityPreferences.value + (source to normalized)
        advanceLazyOnlineQueueRequest()
        onlineRefreshAttemptKey = null
        queueSongs.indices.forEach { index ->
            if (queueSongs[index].source == source) {
                queueSongs[index] = queueSongs[index].withoutResolvedPlaybackQuality()
            }
        }
        _queue.value = queueSongs.toList()
        persistCurrentQueue()
        publishMiniPlayPause()
        return@withLock null
    }
    val currentSongToSwitch = requireNotNull(current)
    val previousPreferences = _playbackQualityPreferences.value
    val previousQuality = previousPreferences[source] ?: defaultPlaybackQuality(source)
    // Capture logical playback intent BEFORE advanceLazyOnlineQueueRequest cancels any in-flight start.
    val intendedPlayingBeforeSwitch = !suppressPendingAutoplay && !audioFadeController.isFadingOutToPause &&
        (playerInstance?.playWhenReady == true || _onlineTransitionPending.value || emptyTimelineResumeJob?.isActive == true)

    // Cancel stale prefetch work, but do not mutate any queue entry until an exact URL is
    // resolved and the preference has been persisted successfully.
    val qualityRequest = advanceLazyOnlineQueueRequest()
    prewarmedOnlineUrls.clear()
    publishMiniPlayPause()
    val originalStableKey = currentSongToSwitch.stableKey
    val targetUid = queueItemUids[currentIndex]
    val qqAccount = qqPlaybackAccountRevision
    fun targetIsStillCurrent(): Boolean =
        qualityRequest == lazyOnlineQueueRequest &&
            (source != MusicSource.QQ || qqAccount == qqPlaybackAccountRevision) &&
            currentQueueItemIndex(queueItemUids, currentQueueIndex(), targetUid) == currentIndex &&
            queueSongs.getOrNull(currentIndex)?.stableKey == originalStableKey &&
            _currentSong.value?.stableKey == originalStableKey

    suspend fun restorePreviousPreference() {
        try {
            settingsRepository.setPlaybackQuality(source, previousQuality)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            Log.e(TAG, "Failed to roll back playback quality preference", error)
        }
        _playbackQualityPreferences.value = previousPreferences
    }

    _qualitySwitching.value = true
    try {
        val resolution = remoteMusicRepository.resolvePlayback(
            currentSongToSwitch.withoutResolvedPlaybackQuality(),
            normalized,
        )
        val playable = resolution.song?.let {
            if (source == MusicSource.QQ) authorizedQqQueueSong(currentSongToSwitch, it, queueSongs) else it
        } ?: run {
            val transientFailure = resolution.failureKind in setOf(
                PlaybackFailureKind.TRANSIENT,
                PlaybackFailureKind.RATE_LIMIT,
                PlaybackFailureKind.SESSION,
            )
            if (targetIsStillCurrent()) {
                var annotated = currentSongToSwitch
                resolution.observedSong?.takeIf {
                    source != MusicSource.QQ || resolvedQueueSong(currentSongToSwitch, it, queueSongs) != null
                }?.let { observed ->
                    annotated = if (source == MusicSource.NETEASE) {
                        annotated.withNeteaseAvailabilityFrom(observed)
                    } else annotated.mergePlaybackQualityAvailability(
                        available = observed.availablePlaybackQualities.orEmpty(),
                        unavailable = observed.unavailablePlaybackQualities.orEmpty(),
                    )
                    if (observed.entitlementDeniedPlaybackQualities.isNotEmpty()) {
                        annotated = annotated.mergeEntitlementDeniedQualities(
                            denied = observed.entitlementDeniedPlaybackQualities,
                        )
                    }
                }
                if (!transientFailure) {
                    annotated = annotated.mergeEntitlementDeniedQualities(denied = setOf(normalized))
                }
                if (annotated != currentSongToSwitch) {
                    queueSongs[currentIndex] = annotated
                    _queue.value = queueSongs.toList()
                    _currentSong.value = annotated
                    persistCurrentQueue()
                }
            }
            return@withLock resolution.message
                ?: "${source.displayName}暂时无法提供所选音质"
        }
        val resolved = playable.resolvedPlaybackQuality
        if (resolved != normalized || playable.isTrial) {
            if (targetIsStillCurrent()) {
                val annotated = currentSongToSwitch.mergeEntitlementDeniedQualities(denied = setOf(normalized))
                if (annotated != currentSongToSwitch) {
                    queueSongs[currentIndex] = annotated
                    _queue.value = queueSongs.toList()
                    _currentSong.value = annotated
                    persistCurrentQueue()
                }
            }
            return@withLock "${source.displayName}未返回所选" +
                playbackQualityLongLabel(source, normalized) + "，未更改音质"
        }
        if (!targetIsStillCurrent()) {
            return@withLock "歌曲已切换，本次未更改音质"
        }

        try {
            settingsRepository.setPlaybackQuality(source, normalized)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            return@withLock "${source.displayName}音质设置保存失败，请稍后重试"
        }
        // DataStore is a suspension point. If the user changed tracks while it was writing,
        // roll the preference back and leave the new current item untouched.
        if (!targetIsStillCurrent()) {
            restorePreviousPreference()
            return@withLock "歌曲已切换，本次未更改音质"
        }

        val shownPosition = _positionMs.value
        val activePlayer = player
        val resumeAt = if (activePlayer.currentMediaItem?.mediaId == originalStableKey &&
            activePlayer.playbackState != Player.STATE_IDLE) {
            activePlayer.currentPosition
        } else shownPosition
        val resumePosition = resumeAt.coerceAtLeast(0L)
        val shouldResume = (activePlayer.playWhenReady || intendedPlayingBeforeSwitch) &&
            !suppressPendingAutoplay && !audioFadeController.isFadingOutToPause
        val mediaIndex = if (lazyOnlineQueueIndex != null) 0 else currentIndex
        val listeningBefore = captureListeningState()
        val listeningTime = listeningClock.now()
        listeningSemanticPending = true
        audioFadeController.cancelAll(activePlayer, restoreVolume = true)
        cachedAudioAuthorityBySource.remove(source)
        val switchedCacheKey = resolveStreamCacheKey(playable)
        registerPlayableForOfflineCache(playable, switchedCacheKey)
        activeAudioRenderer?.outputDiagnostics?.reset()
        dspSinks[activePlayer]?.resetForNewTrack()
        _realAudioStreamInfo.value = null
        try {
            mutateQualityMediaItem {
                if (activePlayer.mediaItemCount == 0 || lazyOnlineQueueIndex != null || mediaIndex >= activePlayer.mediaItemCount) {
                    if (lazyOnlineQueueIndex != null) {
                        activePlayer.setMediaItem(playable.toMediaItem(switchedCacheKey), resumePosition)
                    } else {
                        activePlayer.setMediaItems(queueSongs.mapIndexed { index, song ->
                            (if (index == currentIndex) playable else song).toMediaItem(
                                if (index == currentIndex) switchedCacheKey else null,
                            )
                        }, mediaIndex, resumePosition)
                    }
                } else {
                    activePlayer.replaceMediaItem(mediaIndex, playable.toMediaItem(switchedCacheKey))
                    activePlayer.seekTo(mediaIndex, resumePosition)
                }
                _positionMs.value = resumePosition
                activePlayer.repeatMode = when {
                    _playMode.value == PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
                    lazyOnlineQueueIndex != null -> Player.REPEAT_MODE_OFF
                    else -> Player.REPEAT_MODE_ALL
                }
                activePlayer.prepare()
                if (shouldResume) {
                    if (startOrResumePlayer(activePlayer, prepareIfIdle = false)) {
                        startPlaybackService()
                    }
                } else {
                    activePlayer.pause()
                }
            }
            _isPlaying.value = activePlayer.isPlaying || (shouldResume && activePlayer.playWhenReady)
            publishMiniPlayPause(activePlayer)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            // The queue has not been committed yet. Best-effort restore the original MediaItem
            // as well as its exact position/play state, then restore the old preference.
            runCatching {
                mutateQualityMediaItem {
                    if (source == MusicSource.QQ && currentSongToSwitch.remoteStreamUrl.isNullOrBlank()) {
                        detachCurrentMedia()
                    } else {
                        activePlayer.replaceMediaItem(mediaIndex, currentSongToSwitch.toMediaItem())
                        activePlayer.seekTo(mediaIndex, resumePosition)
                        activePlayer.prepare()
                        if (shouldResume && !suppressPendingAutoplay) {
                            startOrResumePlayer(activePlayer, prepareIfIdle = false)
                        } else {
                            activePlayer.pause()
                        }
                    }
                    _positionMs.value = resumePosition
                }
            }.onFailure { restoreError ->
                Log.e(TAG, "Failed to restore MediaItem after quality switch error", restoreError)
            }
            restorePreviousPreference()
            return@withLock "音质切换失败，已保留原播放状态"
        }

        // Commit observable state only after every fallible step above has succeeded.
        cachedAudioAuthorityBySource.remove(source)
        queueSongs.indices.forEach { index ->
            if (queueSongs[index].source == source && index != currentIndex) {
                queueSongs[index] = queueSongs[index].withoutResolvedPlaybackQuality()
                queueItemUids.getOrNull(index)?.let { uid ->
                    queueUrlResolvedAtMs.remove(uid)
                    neighborAudioResolutions.remove(uid)
                }
            }
        }
        prewarmedOnlineUrls.entries.removeAll { (_, pair) -> pair.first.source == source }
        cancelFusion(realign = false)
        neighborAudioRevision.value++
        val committedPlayable = preserveKnownQualityState(currentSongToSwitch, playable)
        queueSongs[currentIndex] = committedPlayable
        markQueueUrlResolved(queueItemUids.getOrNull(currentIndex), committedPlayable)
        _queue.value = queueSongs.toList()
        _currentSong.value = committedPlayable
        resourceListeningBoundary(listeningBefore, listeningTime)
        _durationMs.value = committedPlayable.durationMs.coerceAtLeast(0L)
        _playbackQualityPreferences.value = previousPreferences + (source to normalized)
        onlineRefreshAttemptKey = null
        persistCurrentQueue()
        if (lazyOnlineQueueIndex != null) prefetchOnlineQueueAround(currentIndex)
        null
    } finally {
        _qualitySwitching.value = false
    }
}

internal suspend fun PlayerController.switchCurrentAudioSourceImpl(
    candidate: Song?,
    rememberForTrack: Boolean,
    expectedHostStableKey: String? = null,
): String? = qualitySwitchMutex.withLock {
    val currentIndex = currentQueueIndex()
    val currentSongToSwitch = queueSongs.getOrNull(currentIndex) ?: _currentSong.value
        ?: return@withLock "当前没有正在播放的歌曲"
    if (currentIndex !in queueSongs.indices) return@withLock "当前队列状态已变化，请重试"
    val originalStableKey = currentSongToSwitch.stableKey
    if (expectedHostStableKey != null && originalStableKey != expectedHostStableKey) {
        return@withLock "歌曲已切换，本次未换源"
    }
    val targetUid = queueItemUids[currentIndex]
    val intendedPlayingBeforeSwitch = !suppressPendingAutoplay && !audioFadeController.isFadingOutToPause &&
        (playerInstance?.playWhenReady == true || _onlineTransitionPending.value || emptyTimelineResumeJob?.isActive == true)

    val initialRequest = lazyOnlineQueueRequest
    fun targetIsStillCurrent(): Boolean =
        initialRequest == lazyOnlineQueueRequest &&
            currentQueueItemIndex(queueItemUids, currentQueueIndex(), targetUid) == currentIndex &&
            queueSongs.getOrNull(currentIndex)?.stableKey == originalStableKey &&
            _currentSong.value?.stableKey == originalStableKey

    _audioSourceSwitching.value = true
    try {
        val resolution = if (candidate == null) {
            // Always clear any persisted pin first when user requests restoring the original source,
            // so a broken pinned mapping can never trap the track even if the original source fails.
            settingsRepository.setPreferredAudioSource(originalStableKey, null)
            remoteMusicRepository.invalidatePlaybackCache(currentSongToSwitch)
            remoteMusicRepository.resolveOriginalSourceWithoutFallback(
                currentSongToSwitch.withoutAlternateAudioSource(),
            )
        } else {
            remoteMusicRepository.resolveCrossSourceCandidateStream(
                hostSong = currentSongToSwitch.withoutAlternateAudioSource(),
                candidate = candidate,
            )
        }
        if (resolution.externalStarted) {
            if (!targetIsStillCurrent()) return@withLock null
            advanceLazyOnlineQueueRequest()
            prewarmedOnlineUrls.clear()
            val cleanedOriginal = currentSongToSwitch.withoutAlternateAudioSource()
            playerInstance?.let { active ->
                audioFadeController.cancelAll(active, restoreVolume = true)
                active.pause()
            }
            detachCurrentMedia()
            cancelFusion(realign = false)
            neighborAudioRevision.value++
            queueSongs[currentIndex] = cleanedOriginal
            _queue.value = queueSongs.toList()
            _currentSong.value = cleanedOriginal
            _isPlaying.value = false
            publishMiniPlayPause()
            return@withLock null
        }
        val playable = resolution.song ?: return@withLock (
            resolution.message ?: if (candidate == null) "原音源暂时无法播放" else "所选音源暂时无法播放"
            )
        if (!targetIsStillCurrent()) return@withLock "歌曲已切换，本次未换源"
        advanceLazyOnlineQueueRequest()
        prewarmedOnlineUrls.clear()
        publishMiniPlayPause()

        val shownPosition = _positionMs.value
        val activePlayer = player
        val rawResume = if (activePlayer.currentMediaItem?.mediaId == originalStableKey &&
            activePlayer.playbackState != Player.STATE_IDLE
        ) {
            activePlayer.currentPosition
        } else shownPosition
        val resumePosition = rawResume.coerceAtLeast(0L).let { pos ->
            val targetDur = playable.durationMs
            if (targetDur > 1_000L && pos >= targetDur - 800L) 0L else pos
        }
        val shouldResume = (activePlayer.playWhenReady || intendedPlayingBeforeSwitch || currentSongToSwitch.isTrial) &&
            !suppressPendingAutoplay && !audioFadeController.isFadingOutToPause
        val mediaIndex = if (lazyOnlineQueueIndex != null) 0 else currentIndex
        val listeningBefore = captureListeningState()
        val listeningTime = listeningClock.now()
        listeningSemanticPending = true
        audioFadeController.cancelAll(activePlayer, restoreVolume = true)
        val switchedCacheKey = resolveStreamCacheKey(playable)
        registerPlayableForOfflineCache(playable, switchedCacheKey)
        activeAudioRenderer?.outputDiagnostics?.reset()
        dspSinks[activePlayer]?.resetForNewTrack()
        _realAudioStreamInfo.value = null
        try {
            mutateQualityMediaItem {
                if (activePlayer.mediaItemCount == 0 || lazyOnlineQueueIndex != null || mediaIndex >= activePlayer.mediaItemCount) {
                    if (lazyOnlineQueueIndex != null) {
                        activePlayer.setMediaItem(playable.toMediaItem(switchedCacheKey), resumePosition)
                    } else {
                        activePlayer.setMediaItems(queueSongs.mapIndexed { idx, song ->
                            (if (idx == currentIndex) playable else song).toMediaItem(
                                if (idx == currentIndex) switchedCacheKey else null,
                            )
                        }, mediaIndex, resumePosition)
                    }
                } else {
                    activePlayer.replaceMediaItem(mediaIndex, playable.toMediaItem(switchedCacheKey))
                    activePlayer.seekTo(mediaIndex, resumePosition)
                }
                _positionMs.value = resumePosition
                activePlayer.repeatMode = when {
                    _playMode.value == PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
                    lazyOnlineQueueIndex != null -> Player.REPEAT_MODE_OFF
                    else -> Player.REPEAT_MODE_ALL
                }
                activePlayer.prepare()
                if (shouldResume) {
                    if (startOrResumePlayer(activePlayer, prepareIfIdle = false)) {
                        startPlaybackService()
                    }
                } else {
                    activePlayer.pause()
                }
            }
            _isPlaying.value = activePlayer.isPlaying || (shouldResume && activePlayer.playWhenReady)
            publishMiniPlayPause(activePlayer)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            runCatching {
                if (currentSongToSwitch.remoteStreamUrl.isNullOrBlank() && !currentSongToSwitch.isLocal) {
                    detachCurrentMedia()
                    _isPlaying.value = false
                    publishMiniPlayPause()
                } else {
                    val rollbackCacheKey = resolveCachedStreamKeySync(currentSongToSwitch)
                    mutateQualityMediaItem {
                        if (lazyOnlineQueueIndex != null) {
                            activePlayer.setMediaItem(currentSongToSwitch.toMediaItem(rollbackCacheKey), resumePosition)
                        } else if (mediaIndex in 0 until activePlayer.mediaItemCount) {
                            activePlayer.replaceMediaItem(mediaIndex, currentSongToSwitch.toMediaItem(rollbackCacheKey))
                            activePlayer.seekTo(mediaIndex, resumePosition)
                        }
                        activePlayer.prepare()
                        if (shouldResume && !suppressPendingAutoplay) {
                            startOrResumePlayer(activePlayer, prepareIfIdle = false)
                        } else {
                            activePlayer.pause()
                        }
                        _positionMs.value = resumePosition
                    }
                }
            }
            return@withLock "换源加载失败，已保留原播放状态"
        }

        if (candidate != null && rememberForTrack) {
            settingsRepository.setPreferredAudioSource(
                originalStableKey,
                PreferredAudioSourceRecord.fromCandidate(candidate),
            )
        }
        remoteMusicRepository.invalidatePlaybackCache(currentSongToSwitch)
        cancelFusion(realign = false)
        neighborAudioRevision.value++
        queueSongs[currentIndex] = playable
        markQueueUrlResolved(targetUid, playable)
        _queue.value = queueSongs.toList()
        _currentSong.value = playable
        _durationMs.value = playable.durationMs.coerceAtLeast(0L)
        playbackFailureNotices.clear()
        resourceListeningBoundary(listeningBefore, listeningTime)
        onlineRefreshAttemptKey = null
        persistCurrentQueue()
        if (lazyOnlineQueueIndex != null) prefetchOnlineQueueAround(currentIndex)
        null
    } finally {
        _audioSourceSwitching.value = false
    }
}

internal fun PlayerController.preserveKnownQualityState(previous: Song, updated: Song): Song {
    var result = updated
    if (previous.source == MusicSource.NETEASE && previous.hasFreshNeteaseQualityCatalog() &&
        !result.hasFreshNeteaseQualityCatalog()
    ) {
        result = result.withNeteaseAvailabilityFrom(previous)
    } else if (previous.hasPlaybackQualityAvailability && !result.hasPlaybackQualityAvailability) {
        result = result.mergePlaybackQualityAvailability(
            available = previous.availablePlaybackQualities.orEmpty(),
            unavailable = previous.unavailablePlaybackQualities.orEmpty(),
        )
    }
    val resolved = result.resolvedPlaybackQuality
    if (previous.entitlementDeniedPlaybackQualities.isNotEmpty() || result.entitlementDeniedPlaybackQualities.isNotEmpty()) {
        val cleared = if (resolved != null && !result.isTrial) setOf(resolved) else emptySet()
        result = result.mergeEntitlementDeniedQualities(
            denied = previous.entitlementDeniedPlaybackQualities,
            cleared = cleared,
        )
    }
    val prevCap = previous.playbackQualityCap
    if (prevCap != null && result.playbackQualityCap == null && resolved != null &&
        playbackQualityRank(result.source, resolved) <= playbackQualityRank(result.source, prevCap)
    ) {
        result = result.copy(platformData = result.platformData + (PLAYBACK_QUALITY_CAP_KEY to prevCap.name))
    }
    return result
}

internal inline fun <T> PlayerController.mutateQualityMediaItem(block: () -> T): T {
    qualityMediaItemMutationDepth++
    return try { block() } finally { qualityMediaItemMutationDepth-- }
}
