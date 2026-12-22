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


/** Neighbor audio prefetch, offline listen-and-cache registration, account stream invalidation, and expired URL refresh. */
internal class NeighborAudioResolution(
    val targetIdentity: String,
    val song: Song,
    val authority: String,
    val cacheKey: String,
    val completedAtMs: Long,
    val hostAuthority: String = authority,
)

internal fun PlayerController.observeCacheSettings() {
    scope.launch {
        settingsRepository.autoAdaptQualityByNetwork.distinctUntilChanged().collect { enabled ->
            val changed = autoAdaptQualityEnabled != enabled
            autoAdaptQualityEnabled = enabled
            if (changed) {
                cachedAudioAuthorityBySource.clear()
                neighborAudioResolutions.clear()
                prewarmedOnlineUrls.clear()
                queueUrlResolvedAtMs.clear()
                neighborAudioRevision.value++
            }
        }
    }
    AudioCacheRuntimePolicy.isUnmeteredNetwork = { networkQualityAdvisor.isUnmeteredNetwork() }
    scope.launch {
        settingsRepository.listenAndCacheEnabled.collect { enabled ->
            AudioCacheRuntimePolicy.listenAndCacheEnabled = enabled
            if (!AudioCacheRuntimePolicy.shouldWriteToDisk()) {
                cancelAllNeighborAudioPrefetches()
            }
        }
    }
    scope.launch {
        settingsRepository.audioCacheWifiOnly.collect { wifiOnly ->
            AudioCacheRuntimePolicy.wifiOnlyCaching = wifiOnly
            if (!AudioCacheRuntimePolicy.shouldWriteToDisk()) {
                cancelAllNeighborAudioPrefetches()
            }
        }
    }
    scope.launch {
        settingsRepository.audioCacheLimitMb.collect { limitMb ->
            applyAudioCacheLimitMb(context, limitMb)
        }
    }
    // Pre-warm audio cache authority for online sources so the very first track played per source
    // gets a synchronous disk cache key on its initial MediaItem without missing listen-and-cache.
    scope.launch {
        for (src in listOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) {
            if (cachedAudioAuthorityBySource[src] == null) {
                readAudioAuthorityForSource(src, pluginId = null)
            }
        }
    }
}

internal fun PlayerController.hasFreshPrefetchedStreamUrl(song: Song, itemUid: String?): Boolean {
    if (song.isLocalOrOfflineCachedPlayback() || song.remoteStreamUrl.isNullOrBlank()) return false
    val actualSource = song.effectiveAudioSource
    if (actualSource == MusicSource.QQ || actualSource == MusicSource.PLUGIN) return false
    if (song.needsQishuiTrialRefresh(qishuiLoginActive)) return false
    if (actualSource == MusicSource.QISHUI &&
        song.qishuiPlayback?.matches(song.stableKey, song.remoteStreamUrl) == false
    ) {
        return false
    }
    return isPrefetchedOnlineUrlFresh(
        itemUid?.let(queueUrlResolvedAtMs::get),
        SystemClock.elapsedRealtime(),
        maxAgeMs = sourceOnlineUrlMaxAgeMs(actualSource),
    )
}

internal fun PlayerController.markQueueUrlResolved(itemUid: String?, song: Song, issuedMs: Long? = null) {
    if (itemUid == null) return
    if (!song.isLocal && !song.remoteStreamUrl.isNullOrBlank()) {
        queueUrlResolvedAtMs[itemUid] = issuedMs ?: SystemClock.elapsedRealtime()
    } else {
        queueUrlResolvedAtMs.remove(itemUid)
    }
}

internal fun PlayerController.invalidateSourcePlaybackStreams(source: MusicSource, reResolveIfTrialOrFailed: Boolean) {
    fusionPreparation.forget()
    cachedAudioAuthorityBySource.remove(source)
    remoteMusicRepository.invalidatePlaybackCacheForSource(source)
    fun matchesSource(song: Song?): Boolean = song != null && (song.source == source || song.actualAudioSource == source)
    prewarmedOnlineUrls.entries.removeAll { matchesSource(it.value.first) }
    if (matchesSource(_currentSong.value)) {
        cancelPrewarmOnlineUrl()
        queueItemUids.getOrNull(currentQueueIndex())?.let { queueUrlResolvedAtMs.remove(it) }
    }
    if (matchesSource(_currentSong.value) || matchesSource(fusionPair?.let { queueSongs.getOrNull(it.next) })) {
        cancelFusion(realign = true)
        audioFadeController.releasePreArmedIncoming()
    }
    neighborAudioRevision.value++
    val index = currentQueueIndex()
    val current = queueSongs.getOrNull(index)
    var strippedAny = false
    queueSongs.indices.forEach { i ->
        if (matchesSource(queueSongs[i]) && i != index) {
            val stripped = queueSongs[i].withoutAccountPlaybackResolution()
            if (stripped != queueSongs[i]) {
                queueSongs[i] = stripped
                strippedAny = true
            }
            queueItemUids.getOrNull(i)?.let { uid ->
                queueUrlResolvedAtMs.remove(uid)
                neighborAudioResolutions.remove(uid)
            }
        }
    }
    if (strippedAny) _queue.value = queueSongs.toList()
    if (reResolveIfTrialOrFailed && matchesSource(current) && current != null &&
        (current.isTrial || playbackFailureNotices.failure != null || playerInstance?.playerError != null)
    ) {
        val active = playerInstance
        val pos = (active?.takeIf { it.mediaItemCount > 0 }?.currentPosition ?: _positionMs.value).coerceAtLeast(0L)
        val resume = !suppressPendingAutoplay && (_onlineTransitionPending.value ||
            (active?.playWhenReady == true && active.playbackState != Player.STATE_ENDED))
        audioFadeController.cancelAll(active, restoreVolume = true)
        queueSongs[index] = current.withoutAccountPlaybackResolution()
        queueItemUids.getOrNull(index)?.let { uid ->
            queueUrlResolvedAtMs.remove(uid)
            neighborAudioResolutions.remove(uid)
        }
        _queue.value = queueSongs.toList()
        lazyOnlineQueueIndex = index
        onlineRefreshAttemptKey = null
        onlineRefreshAttemptCount = 0
        remoteMusicRepository.invalidatePlaybackCache(current)
        playLazyOnlineQueueAt(index, pos, autoplay = resume)
    }
}

/** Login, logout or replacement must retire old trials and account-bound MediaDrm sessions. */
internal fun PlayerController.refreshQishuiPlaybackAccount() {
    invalidateSourcePlaybackStreams(MusicSource.QISHUI, reResolveIfTrialOrFailed = false)
    val index = currentQueueIndex()
    val selected = queueSongs.getOrNull(index)
    if (selected == null || (selected.source != MusicSource.QISHUI && selected.actualAudioSource != MusicSource.QISHUI)) return
    queueSongs[index] = selected.withoutAccountPlaybackResolution()
    _queue.value = queueSongs.toList()
    val active = playerInstance?.takeIf { it.currentMediaItem?.mediaId == selected.stableKey }
    val position = (active?.currentPosition ?: _positionMs.value).coerceAtLeast(0L)
    val resume = !suppressPendingAutoplay && (_onlineTransitionPending.value ||
        (active?.playWhenReady == true && active.playbackState != Player.STATE_ENDED))
    audioFadeController.cancelAll(playerInstance, restoreVolume = true)
    detachCurrentMedia()
    lazyOnlineQueueIndex = index
    onlineRefreshAttemptKey = null
    playLazyOnlineQueueAt(index, position, autoplay = resume)
}

internal fun PlayerController.refreshQqPlaybackAccount() {
    invalidateSourcePlaybackStreams(MusicSource.QQ, reResolveIfTrialOrFailed = false)
    if (qqPlaybackReads.accountChanged()) return
    queueAdvance?.cancel(wholeSelection = true)
    val index = currentQueueIndex()
    val current = queueSongs.getOrNull(index)?.takeIf {
        it.source == MusicSource.QQ || it.actualAudioSource == MusicSource.QQ
    } ?: return
    val active = playerInstance?.takeIf { it.currentMediaItem?.mediaId == current.stableKey } ?: return
    val position = active.currentPosition.coerceAtLeast(0L)
    val resume = active.playWhenReady && active.playbackState != Player.STATE_ENDED && !suppressPendingAutoplay
    lazyOnlineQueueIndex = index
    // An installed stream belongs to the old login. Retain its clock and play intent across a fresh decision.
    playLazyOnlineQueueAt(index, position, autoplay = resume, allowQueueAdvance = false)
}

internal suspend fun PlayerController.readSelectedPlayback(
    song: Song, request: Long, itemUid: String, read: suspend (Long) -> Unit,
) {
    if (song.source != MusicSource.QQ) return read(qqPlaybackAccountRevision)
    if (request == lazyOnlineQueueRequest) qqAwaitingInstallRequest = request
    try {
        qqPlaybackReads.read(selected = {
            request == lazyOnlineQueueRequest && qqAwaitingInstallRequest == request &&
                currentQueueItemIndex(queueItemUids, currentQueueIndex(), itemUid) != null
        }, resolve = read)
    } finally {
        if (qqAwaitingInstallRequest == request) qqAwaitingInstallRequest = -1L
    }
}

internal fun PlayerController.refreshPrivatePlaybackPolicy(enabled: Boolean) {
    fusionPreparation.forget()
    if (_currentSong.value?.source == MusicSource.NETEASE) cancelFusion(realign = true)
    val index = currentQueueIndex()
    val current = queueSongs.getOrNull(index)
    val active = playerInstance
    val position = if (active != null && active.mediaItemCount > 0) active.currentPosition else _positionMs.value
    val autoplay = active?.playWhenReady == true || _onlineTransitionPending.value
    val pending = _onlineTransitionPending.value || emptyTimelineResumeJob?.isActive == true || _qualitySwitching.value
    advanceLazyOnlineQueueRequest() // Also invalidates adjacent-track and quality requests.
    prewarmedOnlineUrls.clear()
    emptyTimelineResumeJob?.cancel()
    emptyTimelineResumeJob = null
    _onlineTransitionPending.value = false
    onlineRefreshAttemptKey = null
    queueSongs.indices.forEach { i ->
        val row = queueSongs[i]
        if (row.usesPrivatePlaybackAccount ||
            row.effectiveAudioSource in setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.BODIAN) ||
            row.source in setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.BODIAN)
        ) {
            queueSongs[i] = row.withoutAccountPlaybackResolution()
        }
    }
    val mustResolve = current != null && (
        (!enabled && current.usesPrivatePlaybackAccount) ||
            (current.effectiveAudioSource in setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.BODIAN) &&
                (pending || (enabled && (current.isTrial || playbackFailureNotices.failure != null)))) ||
            (current.source in setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.BODIAN) &&
                (pending || (enabled && (current.isTrial || playbackFailureNotices.failure != null))))
        )
    // Keep the current item's ownership marker while its stream continues unchanged.
    if (!mustResolve && current != null && index in queueSongs.indices) queueSongs[index] = current
    _queue.value = queueSongs.toList()
    if (mustResolve) {
        val listeningBefore = captureListeningState()
        val listeningTime = listeningClock.now()
        listeningSemanticPending = true
        audioFadeController.cancelAll(active, restoreVolume = true)
        active?.pause()
        active?.clearMediaItems() // Revoked URLs must not remain resumable after a failed lookup.
        lazyOnlineQueueIndex = index
        _currentSong.value = queueSongs[index]
        _positionMs.value = position
        resourceListeningBoundary(listeningBefore, listeningTime)
        playLazyOnlineQueueAt(index, position, autoplay)
    } else {
        persistCurrentQueue(position)
        if (index >= 0) prefetchOnlineQueueAround(index)
    }
    publishMiniPlayPause()
}

internal fun PlayerController.warmTrackForPlaybackImpl(song: Song) {
    scope.launch {
        val decodeSidePx = context.resources.displayMetrics.widthPixels.coerceIn(300, 1440)
        launch {
            if (song.isLocal || !song.remoteArtworkUrl.isNullOrBlank()) {
                runCatching { warmPlayerAndSharedArtwork(context, song.albumArtUri, decodeSidePx) }
            }
        }
        launch {
            runCatching {
                lyricsRepository.get().loadLyrics(
                    song,
                    includeWordTimings = true,
                    preferNativeWordLines = true,
                    recordReadFailure = false,
                )
            }
        }
    }
}

internal fun PlayerController.prefetchOnlineQueueAround(centerIndex: Int) {
    if (lazyOnlineQueueIndex == null || queueSongs.size <= 1) return
    if (firstOnlineQueuePrefetchUid != null && queueItemUids.getOrNull(centerIndex) == firstOnlineQueuePrefetchUid) return
    val centerUid = queueItemUids.getOrNull(centerIndex) ?: return
    val revision = neighborAudioRevision.value
    fun stillCurrent() = revision == neighborAudioRevision.value &&
        lazyOnlineQueueIndex?.let { queueItemUids.getOrNull(it) } == centerUid
    val indexes = if (_playMode.value == PlayMode.SHUFFLE) {
        val neighbors = onlineShuffleNavigator.knownNeighbors(queueSongs.size, centerIndex, 4)
        (neighbors.next + neighbors.previous).distinct()
    } else {
        onlineQueuePrefetchIndexes(queueSongs.size, centerIndex)
    }

    val nextCandidateIndex = indexes.firstOrNull()
    scope.launch {
        val prefetchJob = coroutineContext[Job] ?: return@launch
        coroutineScope {
            indexes.forEach { originalIndex ->
                launch {
                    if (!stillCurrent()) return@launch
                    val target = queueSongs.getOrNull(originalIndex) ?: return@launch
                    val itemUid = queueItemUids.getOrNull(originalIndex) ?: return@launch
                    if (itemUid == centerUid || itemUid in conflictingQishuiItemUids ||
                        target.isLocalOrOfflineCachedPlayback() ||
                        !supportsCancelableQueueResolution(target.source) ||
                        target.source == MusicSource.PLUGIN || hasFreshPrefetchedStreamUrl(target, itemUid) ||
                        queuePlaybackUnavailableReason(target) != null) return@launch
                    // QQ Music URLs are short-lived and stripped from queue metadata; limit prefetch to the
                    // immediate next track to prevent background vkey rate-limiting and socket exhaustion.
                    if (target.source == MusicSource.QQ && originalIndex != nextCandidateIndex) return@launch
                    // Account-bound Qishui licenses are acquired only for a selected item.
                    if (target.source == MusicSource.QISHUI && qishuiLoginActive) return@launch

                    val myJob = coroutineContext[Job] ?: prefetchJob
                    pendingQueuePrefetch[myJob] = target.stableKey to true
                    val playable = try { remoteMusicRepository.resolvePlayback(target.copy(remoteStreamUrl = null)).song }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { null }
                        finally { pendingQueuePrefetch.remove(myJob) } ?: return@launch
                    if (!stillCurrent()) return@launch
                    // The row can move during a read, and another QQ row may have the same stored key.
                    val liveIndex = queueItemUids.indexOf(itemUid)
                    val row = queueSongs.getOrNull(liveIndex) ?: return@launch
                    if (row.remoteStreamUrl == null || !hasFreshPrefetchedStreamUrl(row, itemUid)) {
                        val updated = if (row.source == MusicSource.QQ) {
                            authorizedQqQueueSong(row, playable, queueSongs)?.restoredQueueMetadata() ?: return@launch
                        } else resolvedQueueSong(row, playable, queueSongs) ?: return@launch
                        queueSongs[liveIndex] = updated
                        markQueueUrlResolved(itemUid, updated)
                    }
                }
            }
        }
        if (stillCurrent()) _queue.value = queueSongs.toList()
    }
}

internal fun PlayerController.cancelPrewarmOnlineUrl() {
    prewarmOnlineUrlJob?.cancel()
    prewarmOnlineUrlJob = null
    prewarmOnlineUrlKey = null
}

internal fun PlayerController.takeFreshPrewarmedOnlineUrl(itemUid: String?, song: Song): Song? {
    val uid = itemUid ?: return null
    val entry = prewarmedOnlineUrls[uid] ?: return null
    val (cachedSong, resolvedAtMs) = entry
    val maxAge = sourceOnlineUrlMaxAgeMs(cachedSong.effectiveAudioSource)
    val fresh = cachedSong.stableKey == song.stableKey &&
        cachedSong.effectiveAudioSource == song.effectiveAudioSource &&
        !cachedSong.needsQishuiTrialRefresh(qishuiLoginActive) &&
        !cachedSong.remoteStreamUrl.isNullOrBlank() &&
        isPrefetchedOnlineUrlFresh(resolvedAtMs, SystemClock.elapsedRealtime(), maxAge)
    if (!fresh) {
        prewarmedOnlineUrls.remove(uid)
        return null
    }
    prewarmedOnlineUrls.remove(uid)
    return cachedSong
}

/**
 * Silently pre-resolves a fresh signed URL for the current online song without stopping or
 * touching ExoPlayer, so warm-buffer resume starts in 0 ms AND any later seek / buffer extend /
 * cold timeline recovery consumes the fresh URL with zero API round-trip!
 */
internal fun PlayerController.maybePrewarmCurrentOnlineUrl(evictSockets: Boolean = false) {
    val index = currentQueueIndex()
    val song = queueSongs.getOrNull(index) ?: return
    val itemUid = queueItemUids.getOrNull(index) ?: return
    if (song.isLocalOrOfflineCachedPlayback() ||
        (!song.isUsingAlternateAudioSource && unavailableQueueRow(song, index) != null)
    ) return
    if (song.effectiveAudioSource == MusicSource.QQ) return // QQ uses account-bound readSelectedPlayback on demand.
    val active = playerInstance
    val expiredGrant = song.qishuiPlayback?.matches(song.stableKey, song.remoteStreamUrl) == false
    val bufferedPos = active?.takeIf { it.mediaItemCount > 0 }?.bufferedPosition?.coerceAtLeast(0L) ?: 0L
    val duration = active?.takeIf { it.mediaItemCount > 0 }?.duration?.takeIf { it > 0L }
        ?: _durationMs.value.takeIf { it > 0L }
        ?: song.durationMs
    val urlFresh = hasFreshPrefetchedStreamUrl(song, itemUid)
    if (!shouldPrewarmOnlineUrlInBackground(song.isLocal, expiredGrant, bufferedPos, duration, urlFresh)) {
        return
    }
    val existing = prewarmedOnlineUrls[itemUid]
    if (existing != null && existing.first.stableKey == song.stableKey &&
        existing.first.effectiveAudioSource == song.effectiveAudioSource &&
        isPrefetchedOnlineUrlFresh(
            existing.second,
            SystemClock.elapsedRealtime(),
            sourceOnlineUrlMaxAgeMs(existing.first.effectiveAudioSource),
        )
    ) {
        return
    }
    val key = "$itemUid:${song.stableKey}"
    if (prewarmOnlineUrlKey == key && prewarmOnlineUrlJob?.isActive == true) return
    cancelPrewarmOnlineUrl()
    prewarmOnlineUrlKey = key
    val target = song.restoredQueueMetadata().copy(remoteStreamUrl = null)
    prewarmOnlineUrlJob = scope.launch {
        try {
            if (evictSockets) {
                withContext(Dispatchers.IO) { httpClients.evictIdleConnections() }
            }
            remoteMusicRepository.invalidatePlaybackCache(song)
            val resolved = try {
                remoteMusicRepository.resolvePlayback(target).song
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (resolved != null && !resolved.needsQishuiTrialRefresh(qishuiLoginActive) && prewarmOnlineUrlKey == key &&
                currentQueueItemIndex(queueItemUids, currentQueueIndex(), itemUid) != null
            ) {
                prewarmedOnlineUrls[itemUid] = resolved to SystemClock.elapsedRealtime()
            }
        } finally {
            if (prewarmOnlineUrlKey == key) {
                prewarmOnlineUrlJob = null
            }
        }
    }
}

internal fun PlayerController.registerPlayableForOfflineCache(song: Song, cacheKey: String?) {
    if (cacheKey == null || song.isLocal || song.isTrial || song.qishuiPlayback != null) return
    if (song.remoteStreamUrl?.startsWith("$OFFLINE_CACHE_URI_SCHEME://") == true) return
    val streamExt = song.remoteStreamUrl?.toHttpUrlOrNull()?.encodedPath
        ?.lowercase()?.substringAfterLast('.', "")
        ?.takeIf { it.length in 2..5 }.orEmpty()
    val streamMime = pluginStreamMimeType(
        if (song.isUsingAlternateAudioSource) {
            song.platformData[PLAYBACK_ACTUAL_STREAM_TYPE_KEY]
        } else {
            song.platformData[PLAYBACK_ACTUAL_STREAM_TYPE_KEY]
                ?: song.platformData["pluginStreamType"]
                ?: song.platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY]
        },
    )
    offlineAudioCacheIndex.registerPlayingStream(song, cacheKey, streamExt, streamMime)
}

internal suspend fun PlayerController.prefetchNeighborAudioImpl(song: Song): Boolean = withContext(Dispatchers.Main.immediate) {
    if (!song.canPrefetchNeighborAudio() || (song.source == MusicSource.QISHUI && qishuiLoginActive)) {
        return@withContext false
    }
    val neighbors = readPlaybackPrefetchNeighbors()
    if (!neighbors.ready || song !in neighbors.previous && song !in neighbors.next) return@withContext false
    val originPlayer = playerInstance ?: return@withContext false
    val origin = currentQueueIndex()
    val audioScope = neighbors.audioScope ?: return@withContext false
    val targetIdentity = song.neighborAudioIdentity()
    val targetUids = queueSongs.indices.asSequence().filter { it != origin && queueSongs[it] == song }
        .mapNotNull(queueItemUids::getOrNull).filterNot(conflictingQishuiItemUids::contains).toSet()
    if (targetUids.isEmpty()) return@withContext false

    fun samePlaybackScope(): Boolean = playerInstance === originPlayer &&
        neighborAudioRevision.value == audioScope.revision &&
        mutableRecentAccountRevision.value == audioScope.accountRevision &&
        queueItemUids.getOrNull(currentQueueIndex()) == audioScope.currentItemUid

    fun stillANeighbor(): Boolean {
        if (!samePlaybackScope()) return false
        val current = readPlaybackPrefetchNeighbors()
        return current.ready && (current.previous + current.next).any { it.neighborAudioIdentity() == targetIdentity }
    }

    // Let the active remote track build a small buffer before spending bandwidth on another song.
    val start = SystemClock.elapsedRealtime()
    while (stillANeighbor() && !neighborAudioHasBufferHeadroom()) {
        if (SystemClock.elapsedRealtime() - start >= 5_000L) return@withContext false
        delay(250L)
    }
    if (!stillANeighbor()) return@withContext false
    // Plugin streams return short-lived single-use signed URLs and are always re-resolved on
    // arrival; skip disk prefetching them so we don't waste bandwidth or trigger rate limits.
    if (song.source == MusicSource.PLUGIN) return@withContext false
    val hostAuthority = readAudioAuthorityForSource(song.source, song.pluginId) ?: return@withContext false
    if (targetUids.any { uid ->
            neighborAudioResolutions[uid]?.let { res ->
                res.isUsableFor(song) &&
                    res.hostAuthority == hostAuthority &&
                    cachedAudioAuthorityBySource[res.song.effectiveAudioSource]?.let { it == res.authority } != false
            } == true
        }) return@withContext true

    // Queue streaming URLs carry no credential provenance. Resolve the exact same source under
    // today's account before we store its bytes; the resulting scoped URL is reused on arrival.
    val playable = try {
        remoteMusicRepository.resolvePlayback(song).song
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }?.let { resolvedQueueSong(song, it, queueSongs) } ?: return@withContext false
    // Skip disk prefetch for plugin actual streams or local alternate streams (short-lived/already local).
    if (playable.effectiveAudioSource == MusicSource.PLUGIN || playable.isLocalOrOfflineCachedPlayback()) {
        return@withContext false
    }
    val playableAuthority = readNeighborAudioAuthority(playable) ?: return@withContext false
    val cacheKey = neighborAudioKey(playable, playableAuthority) ?: return@withContext false
    val uri = playable.contentUri
    val headers = playable.remoteHeaders.takeIf {
        playable.effectiveAudioSource == MusicSource.PLUGIN ||
            playable.effectiveAudioSource == MusicSource.QISHUI ||
            playable.effectiveAudioSource == MusicSource.BODIAN
    }.orEmpty()
    val download: suspend () -> Boolean = { cacheNeighborAudio(context, httpClients, uri, headers, cacheKey) }
    val cached = neighborAudioTransfer.withLock {
        if (readNeighborAudioAuthority(playable) != playableAuthority || !stillANeighbor() || !neighborAudioHasBufferHeadroom()) {
            return@withLock false
        }
        var result = cacheNeighborAudioAttempt(download)
        // Keep this queue slot while the current track refills. The next attempt uses
        // the same scoped resource after the cancelled writer has finished cleaning up.
        while (result == null && awaitNeighborAudioHeadroom(::samePlaybackScope)) {
            if (readNeighborAudioAuthority(playable) != playableAuthority || !stillANeighbor()) return@withLock false
            if (neighborAudioHasBufferHeadroom()) result = cacheNeighborAudioAttempt(download)
        }
        result == true
    }
    if (!cached) return@withContext false
    if (readNeighborAudioAuthority(playable) != playableAuthority || !stillANeighbor()) return@withContext false

    val result = NeighborAudioResolution(
        targetIdentity = targetIdentity,
        song = if (playable.effectiveAudioSource == MusicSource.PLUGIN) song else playable,
        authority = playableAuthority,
        cacheKey = cacheKey,
        completedAtMs = SystemClock.elapsedRealtime(),
        hostAuthority = hostAuthority,
    )
    val liveOrigin = currentQueueIndex()
    queueSongs.indices.forEach { index ->
        val uid = queueItemUids[index]
        if (index != liveOrigin && uid in targetUids && queueSongs[index].neighborAudioIdentity() == targetIdentity) {
            neighborAudioResolutions.remove(uid)
            neighborAudioResolutions[uid] = result
        }
    }
    while (neighborAudioResolutions.size > NEIGHBOR_AUDIO_MAX_RESOLUTIONS) {
        neighborAudioResolutions.remove(neighborAudioResolutions.keys.first())
    }
    neighborAudioByStableKey = neighborAudioResolutions.values.associate {
        it.song.stableKey to (it.song to it.cacheKey)
    }
    true
}

/** A null result means the existing playback clock yielded this attempt to the current song. */
internal suspend fun PlayerController.cacheNeighborAudioAttempt(download: suspend () -> Boolean): Boolean? = coroutineScope {
    val transfer = async(start = CoroutineStart.LAZY) { download() }
    var yielded = false
    neighborAudioBufferCheck = {
        if (transfer.isActive && playerInstance?.playWhenReady == true &&
            !neighborAudioHasBufferHeadroom(NEIGHBOR_AUDIO_YIELD_BUFFER_MS)) {
            yielded = true
            transfer.cancel()
        }
    }
    try {
        transfer.await()
    } catch (cancelled: CancellationException) {
        currentCoroutineContext().ensureActive()
        if (!yielded) throw cancelled
        transfer.join()
        null
    } finally {
        neighborAudioBufferCheck = null
    }
}

internal suspend fun PlayerController.awaitNeighborAudioHeadroom(samePlaybackScope: () -> Boolean): Boolean {
    val ready = CompletableDeferred<Boolean>()
    val checkHeadroom: () -> Unit = {
        if (playerInstance == null || !samePlaybackScope()) {
            ready.complete(false)
        } else if (neighborAudioHasBufferHeadroom()) {
            ready.complete(true)
        }
    }
    neighborAudioBufferCheck = checkHeadroom
    return try {
        checkHeadroom()
        ready.await()
    } finally {
        neighborAudioBufferCheck = null
    }
}

internal fun PlayerController.neighborAudioHasBufferHeadroom(minimum: Long = NEIGHBOR_AUDIO_START_BUFFER_MS): Boolean {
    val now = SystemClock.elapsedRealtime()
    if (lastManualSeekAtElapsedMs > 0L && (now - lastManualSeekAtElapsedMs) < ONLINE_SEEK_BACKGROUND_COOLDOWN_MS) {
        return false
    }
    if (lastManualResumeAtElapsedMs > 0L && (now - lastManualResumeAtElapsedMs) < 3_500L) {
        return false
    }
    val active = playerInstance ?: return false
    if (!active.playWhenReady || _currentSong.value?.isLocalOrOfflineCachedPlayback() == true) return true
    if (active.duration > 0L && active.bufferedPosition >= active.duration - 1_000L) return true
    return active.playbackState == Player.STATE_READY && active.totalBufferedDuration >= minimum
}

internal fun NeighborAudioResolution.isUsableFor(song: Song): Boolean =
    targetIdentity == song.neighborAudioIdentity() &&
        isPrefetchedOnlineUrlFresh(completedAtMs, SystemClock.elapsedRealtime(),
            minOf(NEIGHBOR_AUDIO_MAX_AGE_MS, sourceOnlineUrlMaxAgeMs(this.song.effectiveAudioSource)))

internal suspend fun PlayerController.liveNeighborAudioResolution(index: Int, target: Song): NeighborAudioResolution? {
    val uid = queueItemUids.getOrNull(index) ?: return null
    val candidate = neighborAudioResolutions[uid]?.takeIf { it.isUsableFor(target) } ?: return null
    if (!target.canPrefetchNeighborAudio()) return null
    val currentHostAuthority = readAudioAuthorityForSource(target.source, target.pluginId) ?: return null
    if (currentHostAuthority != candidate.hostAuthority) return null
    if (candidate.authority != candidate.hostAuthority &&
        readNeighborAudioAuthority(candidate.song) != candidate.authority
    ) return null
    return candidate.takeIf { queueItemUids.getOrNull(index) == uid && it.isUsableFor(target) }
}

internal suspend fun PlayerController.resolveStreamCacheKey(song: Song): String? {
    song.platformData[PLAYBACK_OFFLINE_CACHE_KEY]
        ?.takeIf { isAudioDiskCacheKey(it) && song.remoteStreamUrl?.startsWith("$OFFLINE_CACHE_URI_SCHEME://") == true }
        ?.let { return it }
    if (!song.canPrefetchNeighborAudio() || song.effectiveAudioSource == MusicSource.PLUGIN ||
        (song.isUsingAlternateAudioSource && song.actualAudioSource == MusicSource.LOCAL)
    ) return null
    val authority = readNeighborAudioAuthority(song) ?: return null
    return neighborAudioKey(song, authority)
}

internal fun PlayerController.resolveCachedStreamKeySync(song: Song): String? {
    song.platformData[PLAYBACK_OFFLINE_CACHE_KEY]
        ?.takeIf { isAudioDiskCacheKey(it) && song.remoteStreamUrl?.startsWith("$OFFLINE_CACHE_URI_SCHEME://") == true }
        ?.let { return it }
    if (!song.canPrefetchNeighborAudio() || song.effectiveAudioSource == MusicSource.PLUGIN ||
        (song.isUsingAlternateAudioSource && song.actualAudioSource == MusicSource.LOCAL)
    ) return null
    val authority = cachedAudioAuthorityBySource[song.effectiveAudioSource] ?: return null
    return neighborAudioKey(song, authority)
}

/** Only the digest crosses the player/cache boundary. Never log the authority inputs. */
internal suspend fun PlayerController.readNeighborAudioAuthority(song: Song): String? {
    if (!song.canPrefetchNeighborAudio()) return null
    val effectiveSource = song.effectiveAudioSource
    val effectivePluginId = if (song.isUsingAlternateAudioSource) {
        song.platformData["playback_actual_plugin_id"] ?: song.pluginId
    } else song.pluginId
    return readAudioAuthorityForSource(effectiveSource, effectivePluginId)
}

internal suspend fun PlayerController.readAudioAuthorityForSource(
    effectiveSource: MusicSource,
    pluginId: String?,
): String? {
    return try {
        val account = when (effectiveSource) {
            MusicSource.NETEASE -> {
                val session = neteaseAccounts.session.first()
                accountFingerprint(session?.profile?.userId?.toString().orEmpty(), session?.cookie.orEmpty(),
                    session?.profile?.vipType?.toString().orEmpty(), session?.profile?.svipActive.toString())
            }
            MusicSource.QQ -> {
                val session = platformAccounts.session(effectiveSource).first() ?: return null
                accountFingerprint(session.userId, session.credentialGeneration, session.loggedIn.toString(),
                    session.vipKnown.toString(), session.vipType.toString(), session.writeReady.toString())
            }
            MusicSource.KUGOU, MusicSource.BODIAN -> {
                val session = platformAccounts.session(effectiveSource).first()
                accountFingerprint(session?.userId.orEmpty(), platformAccounts.cookieOrNull(effectiveSource).orEmpty(),
                    session?.vipType?.toString().orEmpty(), session?.loggedIn.toString())
            }
            MusicSource.QISHUI -> {
                val session = platformAccounts.session(effectiveSource).first()
                accountFingerprint(
                    session?.userId.orEmpty(),
                    session?.credentialGeneration.orEmpty(),
                    session?.loggedIn.toString(),
                    session?.vipKnown.toString(),
                    session?.vipType?.toString().orEmpty(),
                )
            }
            MusicSource.PLUGIN -> {
                val id = pluginId ?: return null
                val plugin = musicPlugins.store.plugins.value.firstOrNull { it.manifest.id == id && it.enabled }
                    ?: return null
                val scope = musicPlugins.liveMetadataCacheScope(id) ?: return null
                accountFingerprint(scope, plugin.contentHash, musicPlugins.store.setting(id, "songPlaybackQuality"))
            }
            else -> return null
        }
        val quality = if (effectiveSource.supportsPlaybackQuality()) {
            settingsRepository.playbackQuality(effectiveSource).first().name
        } else "default"
        val sourceIdentity = if (effectiveSource == MusicSource.PLUGIN) {
            "${effectiveSource.name}:${pluginId.orEmpty()}"
        } else effectiveSource.name
        val result = accountFingerprint(sourceIdentity, account, quality, autoAdaptQualityEnabled.toString())
        if (effectiveSource != MusicSource.PLUGIN) {
            cachedAudioAuthorityBySource[effectiveSource] = result
        }
        result
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

internal fun PlayerController.readPlaybackPrefetchNeighbors(): PlaybackPrefetchNeighbors {
    val active = playerInstance
    val onlineIndex = lazyOnlineQueueIndex
    val index = onlineIndex ?: active?.currentMediaItemIndex ?: return PlaybackPrefetchNeighbors()
    val current = queueSongs.getOrNull(index) ?: return PlaybackPrefetchNeighbors()
    val count = MAX_NEIGHBOR_PREFETCH_COUNT
    val indexes = if (onlineIndex != null) {
        if (_playMode.value == PlayMode.SHUFFLE) {
            onlineShuffleNavigator.knownNeighbors(queueSongs.size, index, count)
        } else {
            queueNeighborIndexes(queueSongs.size, index, count) { candidate, forward ->
                (candidate + if (forward) 1 else -1).mod(queueSongs.size)
            }
        }
    } else {
        val native = active ?: return PlaybackPrefetchNeighbors()
        val timeline = native.currentTimeline
        if (timeline.windowCount != queueSongs.size || native.currentMediaItem?.mediaId != current.stableKey) {
            return PlaybackPrefetchNeighbors()
        }
        val shuffle = native.shuffleModeEnabled
        // Media3's explicit previous/next bypass Repeat One. Our controls wrap a missing target.
        val repeat = if (native.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else native.repeatMode
        queueNeighborIndexes(queueSongs.size, index, count) { candidate, forward ->
            if (forward) {
                timeline.getNextWindowIndex(candidate, repeat, shuffle).takeUnless { it == C.INDEX_UNSET } ?: 0
            } else {
                timeline.getPreviousWindowIndex(candidate, repeat, shuffle).takeUnless { it == C.INDEX_UNSET }
                    ?: queueSongs.lastIndex
            }
        }
    }
    return PlaybackPrefetchNeighbors(
        current = current,
        previous = indexes.previous.map(queueSongs::get),
        next = indexes.next.map(queueSongs::get),
        audioScope = queueItemUids.getOrNull(index)?.let { uid ->
            PlaybackNeighborAudioScope(uid, neighborAudioRevision.value, mutableRecentAccountRevision.value)
        },
        ready = active != null && active.playbackState == Player.STATE_READY &&
            active.currentMediaItem?.mediaId == current.stableKey &&
            active.playerError == null && !_onlineTransitionPending.value,
    )
}

internal fun PlayerController.refreshExpiredOnlineUrl(
    p: ExoPlayer,
    notice: PlaybackFailureNotices.Ticket,
    forceResume: Boolean = false,
    overridePositionMs: Long? = null,
    bypassDiskCache: Boolean = false,
): Boolean {
    val index = currentQueueIndex()
    val song = queueSongs.getOrNull(index) ?: return false
    val itemUid = queueItemUids[index]
    val attemptKey = buildString {
        append(song.stableKey)
        append(':')
        append(
            song.resolvedPlaybackQuality
                ?: _playbackQualityPreferences.value[song.source]
                ?: defaultPlaybackQuality(song.source)
        )
    }
    if (song.isLocal ||
        (!song.isUsingAlternateAudioSource && !song.isOfflineCachedPlaybackStream() && unavailableQueueRow(song, index) != null)
    ) return false
    val forceBypassCache = bypassDiskCache || song.isOfflineCachedPlaybackStream()
    if (song.isOfflineCachedPlaybackStream()) {
        song.platformData[PLAYBACK_OFFLINE_CACHE_KEY]?.takeIf(::isAudioDiskCacheKey)?.let { brokenKey ->
            scope.launch { evictNeighborAudioCache(context, brokenKey) }
        }
    }
    if (onlineRefreshAttemptKey == attemptKey && onlineRefreshAttemptCount >= MAX_ONLINE_REFRESH_ATTEMPTS) {
        return false
    }
    if (onlineRefreshAttemptKey != attemptKey) {
        onlineRefreshAttemptKey = attemptKey
        onlineRefreshAttemptCount = 1
    } else {
        onlineRefreshAttemptCount++
    }
    remoteMusicRepository.invalidatePlaybackCache(song)
    queueUrlResolvedAtMs.remove(itemUid)
    // Only invalidate the URL resolution metadata (NOT already-verified audio bytes on disk) so
    // seeking and revisiting played portions remain instant after signed CDN URL expiry!
    neighborAudioResolutions.remove(itemUid)
    val rawResumeAt = (overridePositionMs ?: maxOf(p.currentPosition, _positionMs.value)).coerceAtLeast(0L)
    val resumeAt = p.duration.takeIf { it > 0L }?.let { d -> rawResumeAt.coerceAtMost(d) } ?: rawResumeAt
    val request = lazyOnlineQueueRequest
    val refreshGen = ++onlineRefreshGeneration
    val shouldResume = (forceResume || p.playWhenReady) && !suppressPendingAutoplay
    if (song.source == MusicSource.QQ) {
        // Retire the failed native stream. Retry and any explicit VIP denial now share the selection's UID and intent.
        scope.launch(Dispatchers.IO) { httpClients.evictIdleConnections() }
        lazyOnlineQueueIndex = index
        val priorAttempts = onlineRefreshAttemptCount
        val priorPrematureKey = prematureEndRecoveryKey
        val priorPrematureCount = prematureEndRecoveryCount
        val priorOffloadKey = offloadFallbackSongKey
        val priorSoftwareKey = softwareFallbackSongKey
        playLazyOnlineQueueAt(
            index = index,
            positionMs = resumeAt,
            autoplay = shouldResume,
            continueAdvance = mediaFailureChain,
            bypassDiskCache = forceBypassCache || priorAttempts >= 2,
            resumeSeekTarget = resumeAt > 1_500L,
        )
        // Detaching QQ clears its old MediaItem and triggers a null transition; restore
        // per-song recovery counters and decoder fallbacks so retries stay bounded.
        onlineRefreshAttemptCount = priorAttempts
        onlineRefreshAttemptKey = attemptKey
        prematureEndRecoveryKey = priorPrematureKey
        prematureEndRecoveryCount = priorPrematureCount
        offloadFallbackSongKey = priorOffloadKey
        softwareFallbackSongKey = priorSoftwareKey
        return true
    }
    val holdForeground = shouldResume && !suppressPendingAutoplay
    if (holdForeground) {
        onlineRefreshHoldingForeground = true
        _onlineTransitionPending.value = true
        publishMiniPlayPause(p)
    }
    val freshTarget = if (song.isOfflineCachedPlaybackStream() ||
        (song.isUsingAlternateAudioSource && song.actualAudioSource == MusicSource.LOCAL)
    ) {
        song.withoutAlternateAudioSource()
    } else {
        song.restoredQueueMetadata().copy(remoteStreamUrl = null)
    }
    val prewarmedSong = if (forceBypassCache) null else takeFreshPrewarmedOnlineUrl(itemUid, song)
    scope.launch {
        try {
            var resolution: RemoteMusicRepository.PlaybackResolution? = prewarmedSong?.let {
                RemoteMusicRepository.PlaybackResolution(it)
            }
            if (resolution == null) {
                // Purge stale idle/half-open pooled sockets before re-resolving so recovery never
                // hangs 15-18s after Android Doze or a Wi-Fi/cellular switch.
                withContext(Dispatchers.IO) { httpClients.evictIdleConnections() }
                suspend fun resolveOnce(): RemoteMusicRepository.PlaybackResolution? =
                    try {
                        remoteMusicRepository.resolvePlayback(
                            song = freshTarget,
                            allowOfflineCacheFallback = !forceBypassCache,
                        )
                    }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { null }

                resolution = resolveOnce()
                if (resolution?.song == null && shouldResume && !suppressPendingAutoplay &&
                    (resolution == null || shouldRetryOnlinePlaybackResolution(resolution, song.source))
                ) {
                    for (delayMs in ONLINE_RESOLUTION_RETRY_DELAYS_MS) {
                        delay(delayMs)
                        if (playerInstance !== p || request != lazyOnlineQueueRequest ||
                            refreshGen != onlineRefreshGeneration || suppressPendingAutoplay
                        ) return@launch
                        if (currentQueueItemIndex(queueItemUids, currentQueueIndex(), itemUid) == null) return@launch
                        remoteMusicRepository.invalidatePlaybackCache(song)
                        resolution = resolveOnce()
                        if (resolution?.song != null) break
                        if (resolution != null && !shouldRetryOnlinePlaybackResolution(resolution, song.source)) break
                    }
                }
            }
            if (playerInstance !== p || request != lazyOnlineQueueRequest || refreshGen != onlineRefreshGeneration) {
                return@launch
            }
            val refreshed = resolution?.song ?: if (!forceBypassCache) {
                offlineAudioCacheIndex.findCompleteEntry(song.stableKey)?.toOfflinePlayableSong(song)
            } else null
            val rawCacheKey = refreshed?.let { resolveStreamCacheKey(it) }
            if (playerInstance !== p || request != lazyOnlineQueueRequest || refreshGen != onlineRefreshGeneration) return@launch
            val liveIndex = currentQueueItemIndex(queueItemUids, currentQueueIndex(), itemUid) ?: return@launch
            if (refreshed == null) {
                if (resolution?.externalStarted == true) {
                    playbackFailureNotices.clear()
                    return@launch
                }
                if (resolution?.queueFailure(song.source) == QueueFailure.SKIP_TRACK &&
                    advanceAfterMediaFailure(p, liveIndex, shouldResume)) return@launch
                recordPauseDiagnostic("online_refresh_failed", p)
                suppressPendingAutoplay = true
                pausedByAudioFocusLoss = false
                p.pause()
                _isPlaying.value = false
                playbackFailureNotices.finishRecovery(notice, playbackResolutionFailureNotice(
                    resolution?.message, externalStarted = false, fallback = notice.failure,
                ))
                endListening(ListeningEndReason.PLAYBACK_ERROR)
                sharedAudioFocus.abandonFocus()
                return@launch
            }
            val listeningBefore = captureListeningState()
            val listeningTime = listeningClock.now()
            listeningSemanticPending = true
            queueSongs[liveIndex] = refreshed
            markQueueUrlResolved(itemUid, refreshed)
            _queue.value = queueSongs.toList()
            _currentSong.value = refreshed
            val mediaIndex = if (lazyOnlineQueueIndex != null) 0 else liveIndex
            if (shouldResume && !suppressPendingAutoplay) {
                if (audioFadeController.isOverlapCrossfadeActive) {
                    audioFadeController.armTimelineFadeIn(p, AUDIO_FADE_RESUME_MS, resume = true)
                } else {
                    audioFadeController.armResumeFadeIn(p, AUDIO_FADE_RESUME_MS)
                }
            }
            preservedTransitionPositionMs = refreshed.stableKey to resumeAt
            pendingResumeSeekTarget = (refreshed.stableKey to resumeAt).takeIf { resumeAt > 1_500L }
            pendingResumeSeekIssued = false
            if (p.playbackState != Player.STATE_IDLE) {
                // Tear down any frozen AudioTrack / MediaCodec / stalled HTTP loader before re-preparing
                // so replaceMediaItem() never reuses a dead socket or stuck decoder after long background pause.
                p.stop()
            }
            // On a 2nd+ recovery attempt for the same song, evict & bypass disk cache so a
            // mismatched or partially poisoned disk span can never trap playback retries,
            // while preserving verified complete offline tracks.
            val refreshedCacheKey = if (forceBypassCache || (onlineRefreshAttemptCount >= 2 &&
                    (rawCacheKey == null || !hasCompleteCachedAudio(context, rawCacheKey)))
            ) {
                if (rawCacheKey != null) {
                    scope.launch { evictNeighborAudioCache(context, rawCacheKey) }
                }
                null
            } else {
                rawCacheKey
            }
            registerPlayableForOfflineCache(refreshed, refreshedCacheKey)
            if (lazyOnlineQueueIndex != null || mediaIndex !in 0 until p.mediaItemCount) {
                p.setMediaItem(refreshed.toMediaItem(refreshedCacheKey), resumeAt)
            } else {
                p.replaceMediaItem(mediaIndex, refreshed.toMediaItem(refreshedCacheKey))
                p.seekTo(mediaIndex, resumeAt)
            }
            p.prepare()
            resourceListeningBoundary(listeningBefore, listeningTime)
            if (shouldResume && !suppressPendingAutoplay) {
                if (startOrResumePlayer(p, prepareIfIdle = false)) {
                    startPlaybackService()
                }
            }
        } finally {
            if ((holdForeground || onlineRefreshHoldingForeground) &&
                request == lazyOnlineQueueRequest && refreshGen == onlineRefreshGeneration
            ) {
                onlineRefreshHoldingForeground = false
                _onlineTransitionPending.value = false
                playerInstance?.let({ startPendingFadeIfCurrent(it) })
                wakePositionTicker()
                publishMiniPlayPause()
            }
        }
    }
    return true
}
