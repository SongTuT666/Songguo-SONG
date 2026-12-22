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


/** AI AutoMix / Fusion analysis, lookahead, crossfade deck promotion, and vocal bridge coordination. */
internal class FusionPair(
    val player: ExoPlayer, val port: FusionPort,
    val from: String, val to: String, val index: Int, val next: Int, val online: Boolean,
    val mode: PlayMode, val accountRevision: Long, val attempt: Int,
) {
    var work: Job? = null
    var appended: Song? = null
    var resolvedNext: Song? = null
    var visual: VisualHandoff? = null
    val joinsBefore = port.joins
    val beganAtMs = SystemClock.elapsedRealtime()
    var retryAtMs = 0L
    var adaptiveWindowMs = 0L
    var pickup: DeckPickup? = null
    val pickupClock = PickupClock()
    var pickupSong: Song? = null
    var adaptiveReady = false
    var enhanced = false
    var kind = MixKind.SMART
    var preparingAi = false
    var report = MixReport(player.duration)
    var liveResolution: Job? = null
    var liveSong: Song? = null
    var expiresAt = Long.MAX_VALUE
}

internal class MixTail(val port: FusionPort, val title: String, val enhanced: Boolean, val kind: MixKind, val visual: VisualHandoff?)

internal fun PlayerController.observeFusionSettings() {
    fusionPreparation.observeAI(
        onChange = {
            // Never pull a bridge from under the audio thread after it has taken ownership.
            val pair = fusionPair
            if (pair != null && !pair.port.mixing &&
                (pair.port.state == "planning" || (pair.port.state == "armed" &&
                    pair.player.currentPosition + 3_000L < pair.port.startMs))) {
                cancelFusion()
                wakePositionTicker()
            }
        },
        onRemoval = { scope.launch { fusionPreparation.clearAI() } },
    )
    scope.launch {
        settingsRepository.fusionCacheLimitMb.distinctUntilChanged().collect {
            fusionPreparation.setLimit(it)
        }
    }
}

internal fun PlayerController.syncCrossfadeForegroundHold() {
    val hold = crossfadeAdvancingTrack || audioFadeController.isActiveOverlapForForeground
    if (_crossfadeForegroundHold.value != hold) {
        _crossfadeForegroundHold.value = hold
    }
}

internal fun PlayerController.promoteCrossfadeIncomingDeck(
    outgoing: ExoPlayer,
    incoming: ExoPlayer,
    incomingRenderer: PreferredAudioRenderer,
    startImmediately: Boolean = false,
): Boolean {
    // Verify OS AudioFocus BEFORE tearing down or replacing the outgoing deck so a delayed or
    // denied focus request can never destroy the playing track and leave the incoming deck paused.
    if (startImmediately && !sharedAudioFocus.acquireFocus()) {
        Log.w(TAG, "Crossfade promotion aborted: AudioFocus unavailable")
        return false
    }
    // OS AudioFocus is continuously owned by sharedAudioFocus across deck swaps, so neither
    // deck ever abandons or re-requests OS focus during crossfade/skip (preventing outgoing
    // cutoffs and background AUDIOFOCUS_REQUEST_FAILED stops while screen is off).
    // Keep ACTION_AUDIO_BECOMING_NOISY armed on the still-playing outgoing deck when the incoming
    // deck hasn't started yet (e.g. online URL resolution during manual crossfade) so unplugging
    // headphones mid-resolution immediately silences both decks instead of blasting the speaker.
    if (startImmediately) {
        outgoing.setHandleAudioBecomingNoisy(false)
    }

    playerInstance = incoming
    cachedActiveMediaId = incoming.currentMediaItem?.mediaId
    activeAudioRenderer = incomingRenderer
    _activeAudioDecoder.value = incomingRenderer.currentActiveDecoder
    syncRealStreamInfoFromDeck(incoming, incomingRenderer)

    incoming.setHandleAudioBecomingNoisy(true)
    incoming.setWakeMode(playbackWakeMode)
    attachInterruptionHandler(incoming)
    // For pre-armed A/B crossfades, start playback BEFORE swapping MediaSession.player so
    // MediaSessionService never observes playWhenReady=false and demotes FGS in background.
    if (startImmediately) {
        incoming.play()
    }
    onPrimaryPlayerSwapped?.invoke(incoming)
    return true
}

/**
 * Hands off the currently playing primary deck into a smooth manual overlapping fade-out while
 * immediately promoting a fresh incoming deck as [playerInstance]. Returns `true` when dual-deck
 * manual crossfade is active.
 */
internal fun PlayerController.handoffCurrentPlayerForManualCrossfade(incomingSong: Song? = null): Boolean {
    if (!audioFadeController.enabled) return false
    val outgoing = playerInstance ?: return false
    if (outgoing.mediaItemCount == 0 || !outgoing.isPlaying || outgoing.volume <= 0.04f) return false
    // Never overlap with a wedged/silent outgoing deck (frozen audio clock or active fusion bridge):
    // tearing down cleanly ensures the incoming track starts audible immediately instead of inheriting 0:00 stall.
    val frozenNow = stallWatchPositionFrozenSinceMs > 0L &&
        SystemClock.elapsedRealtime() - stallWatchPositionFrozenSinceMs >= 1_200L
    if (outgoing.playbackState != Player.STATE_READY || frozenNow || fusionPorts[outgoing]?.mixing == true) {
        return false
    }
    val bundle = try {
        buildDeckPlayer(attachAsPrimary = false)
    } catch (e: Exception) {
        Log.w(TAG, "Unable to create manual crossfade deck: ${e.message}")
        return false
    }
    val fadeOutMs = manualCrossfadeWindowMs(audioFadeController.crossfadeDurationSeconds)
    val fadeInMs = (fadeOutMs * 0.85f).toLong().coerceAtLeast(900L)
    crossfadeAdvancingTrack = true
    syncCrossfadeForegroundHold()
    try {
        promoteCrossfadeIncomingDeck(
            outgoing = outgoing,
            incoming = bundle.player,
            incomingRenderer = bundle.renderer,
            startImmediately = false,
        )
        audioFadeController.beginManualOverlapCrossfade(
            outgoing = outgoing,
            incoming = bundle.player,
            fadeOutMs = fadeOutMs,
            fadeInMs = fadeInMs,
            onOverlapFinished = { applyAudioDecoderPolicy(forceReapply = false) },
        )
    } finally {
        crossfadeAdvancingTrack = false
        syncCrossfadeForegroundHold()
    }
    return true
}

internal fun PlayerController.startPendingFadeIfCurrent(p: ExoPlayer) {
    if (p !== playerInstance || suppressPendingAutoplay || _onlineTransitionPending.value ||
        _qualitySwitching.value || pendingQueueResolution?.isActive == true ||
        emptyTimelineResumeJob?.isActive == true || startupRestoreJob?.isActive == true
    ) return
    audioFadeController.startPendingFadeIfPlaying(p)
}

internal fun PlayerController.shouldSampleLyricBridgeImpl(
    bridge: com.songguomusic.app.lyrics.PlayerLyricBridge,
    queue: List<Song>,
): Boolean {
    if (audioFadeController.isOverlapCrossfadeActive || mixTail != null) return true
    val pair = fusionPair?.takeIf({ ownsFusion(it) })
    if (pair == null) return bridge.hasActivePair
    val port = pair.port
    if (port.mixing) return true
    if (port.offered.get() != null) {
        return bridge.needsOfferSample(pair.from, pair.to, recentAccountRevision.value, queue)
    }
    return bridge.hasActivePair
}

internal fun PlayerController.visualHandoffImpl(): VisualHandoff? {
    audioFadeController.visualOverlap()?.let { overlap ->
        val artwork = overlap.artwork
            ?: queueSongs.firstOrNull { it.stableKey == overlap.to }?.albumArtUri?.toString()
        return if (artwork != overlap.artwork) overlap.copy(artwork = artwork) else overlap
    }
    val tail = mixTail?.takeIf { it.port === playerInstance?.let(fusionPorts::get) && it.port.mixing }
    if (tail != null) return tail.visual?.atAudibleTime(tail.port.audibleMs)
    val pair = fusionPair?.takeIf({ ownsFusion(it) }) ?: return null
    // An armed offer can prefetch B, but decoder pre-read must never move the image.
    val port = pair.port
    return when {
        port.mixing -> pair.visual?.atAudibleTime(port.audibleMs)
        port.offered.get() != null -> pair.visual
        else -> null
    }
}

internal fun PlayerController.cancelFusionLookahead() {
    fusionLookaheadJob?.cancel()
    fusionLookaheadJob = null
    fusionLookaheadKey = null
}

internal fun PlayerController.isLookaheadSystemHealthy(): Boolean {
    val pm = context.getSystemService(PowerManager::class.java) ?: return true
    if (pm.isPowerSaveMode) return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) return false
    return true
}

internal fun PlayerController.peekLookaheadNextPair(p: ExoPlayer, secondIndex: Int): Pair<Int, Song>? {
    if (queueSongs.size <= 2) return null
    if (_playMode.value == PlayMode.REPEAT_ONE) return null
    val lazyIndex = lazyOnlineQueueIndex
    val thirdIndex = if (lazyIndex != null) {
        if (shouldAwaitPersonalFmTail(secondIndex)) return null
        if (_playMode.value == PlayMode.SHUFFLE) {
            val known = onlineShuffleNavigator.knownNeighbors(queueSongs.size, lazyIndex, 2).next
            if (known.size < 2 || known[0] != secondIndex) return null
            known[1]
        } else {
            nextOnlineQueueIndex(queueSongs.size, secondIndex)
        }
    } else {
        val timeline = p.currentTimeline
        if (timeline.isEmpty || secondIndex !in 0 until timeline.windowCount) return null
        timeline.getNextWindowIndex(secondIndex, p.repeatMode, p.shuffleModeEnabled)
            .takeUnless { it == C.INDEX_UNSET } ?: return null
    }
    if (thirdIndex == secondIndex) return null
    return queueSongs.getOrNull(thirdIndex)?.let { thirdIndex to it }
}

internal fun PlayerController.scheduleFusionLookahead(pair: FusionPair, secondSong: Song) {
    if (!ownsFusion(pair) || pair.preparingAi) return
    val p = pair.player
    val remainingMs = (p.duration - p.currentPosition).coerceAtLeast(0L)
    val thirdPair = peekLookaheadNextPair(p, pair.next) ?: return
    val (thirdIndex, thirdSong) = thirdPair
    val thirdUid = queueItemUids.getOrNull(thirdIndex) ?: return
    if (unavailableQueueRow(thirdSong, thirdIndex) != null) return
    if (secondSong.source == MusicSource.SPOTIFY || thirdSong.source == MusicSource.SPOTIFY) return
    val pm = context.getSystemService(PowerManager::class.java)
    val powerSave = pm?.isPowerSaveMode == true
    val thermal = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        (pm?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_MODERATE
    if (!shouldRunFusionLookahead(
            aiEnabled = fusionPreparation.aiEnabled,
            isPlaying = p.isPlaying,
            isMixing = pair.port.mixing,
            preparingPrimaryAi = pair.preparingAi,
            remainingMs = remainingMs,
            nextDurationMs = secondSong.durationMs,
            playMode = _playMode.value,
            powerSaveMode = powerSave,
            thermalThrottled = thermal,
            sameTrack = secondSong.stableKey == thirdSong.stableKey,
            eitherTrial = secondSong.isTrial || thirdSong.isTrial,
            sleepWaitingForTrackEnd = _sleepTimerState.value.waitingForTrackEnd,
        )
    ) return
    val keyTag = "${pair.to}:$thirdUid:${pair.accountRevision}"
    if (fusionLookaheadKey == keyTag) return
    cancelFusionLookahead()
    fusionLookaheadKey = keyTag
    fusionLookaheadJob = scope.launch {
        val began = SystemClock.elapsedRealtime()
        fun canKeepRunning(): Boolean {
            if (!ownsFusion(pair) || pair.preparingAi || pair.port.mixing || !p.isPlaying) return false
            if (queueItemUids.getOrNull(thirdIndex) != thirdUid) return false
            val rem = p.duration - p.currentPosition
            return rem > 22_000L && isLookaheadSystemHealthy()
        }
        try {
            // Brief breather so primary A -> B publication & disk write settle cleanly first.
            delay(1_500L)
            if (!canKeepRunning()) return@launch
            if (!secondSong.isLocal && fusionStreamUrl(secondSong, allowPrivatePlayback = true) == null) return@launch
            val neighborC = if (thirdSong.isLocal) null else liveNeighborAudioResolution(thirdIndex, thirdSong)
            val resolvedC = if (thirdSong.isLocal) thirdSong else neighborC?.song
                ?: thirdSong.takeIf { hasFreshPrefetchedStreamUrl(it, thirdUid) }
                ?: remoteMusicRepository.resolvePlayback(thirdSong.copy(remoteStreamUrl = null)).song
                ?: return@launch
            val readyC = if (thirdSong.source == MusicSource.QQ)
                authorizedQqQueueSong(thirdSong, resolvedC, queueSongs) ?: return@launch else resolvedC
            if (!canKeepRunning() || readyC.stableKey != thirdSong.stableKey || readyC.isTrial ||
                readyC.source != thirdSong.source || !readyC.externalPlaybackUri.isNullOrBlank()) return@launch
            if (!readyC.isLocal && fusionStreamUrl(readyC, allowPrivatePlayback = true) == null) return@launch
            val bDurationUs = secondSong.durationMs * 1000L
            val cacheKey = if (!secondSong.isLocal || !readyC.isLocal)
                fusionCacheKey(secondSong, readyC, bDurationUs) else null
            val diskCacheKeyB = if (secondSong.isLocal) null else
                liveNeighborAudioResolution(pair.next, secondSong)?.cacheKey?.takeIf(::isAudioDiskCacheKey)
                    ?: resolveCachedStreamKeySync(secondSong)
            val diskCacheKeyC = if (readyC.isLocal) null else
                neighborC?.cacheKey?.takeIf(::isAudioDiskCacheKey) ?: resolveCachedStreamKeySync(readyC)
            if (!canKeepRunning()) return@launch
            val status = withTimeoutOrNull(90_000L) {
                fusionPreparation.prewarm(
                    a = secondSong,
                    b = readyC,
                    durationUs = bDurationUs,
                    onlineKey = cacheKey,
                    active = ::canKeepRunning,
                    resolveOnlineKey = { decodedUs ->
                        if (!secondSong.isLocal || !readyC.isLocal) fusionCacheKey(secondSong, readyC, decodedUs) else null
                    },
                    cacheKeyA = diskCacheKeyB,
                    cacheKeyB = diskCacheKeyC,
                    bufferedMs = p.totalBufferedDuration.coerceAtLeast(30_000L),
                )
            } ?: "timeout"
            val headNote = if (status in setOf("unplanned", "standard_only", "ineligible") && canKeepRunning()) {
                val headStatus = withTimeoutOrNull(25_000L) {
                    fusionPreparation.prewarmHeadStem(readyC, diskCacheKeyC, ::canKeepRunning)
                } ?: "timeout"
                " headC=$headStatus"
            } else ""
            Log.i(TAG, "Fusion lookahead B->C mode=${_playMode.value} status=$status$headNote ms=${SystemClock.elapsedRealtime() - began}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "Fusion lookahead skipped type=${e.javaClass.simpleName}")
        } catch (_: OutOfMemoryError) {
            // Idle prewarm must never pressure live playback.
        }
    }
}

internal fun PlayerController.publishMixStatus() {
    val tail = mixTail?.takeIf { it.port.mixing && it.port === playerInstance?.let(fusionPorts::get) }
    if (tail == null && mixTail != null) {
        mixTail = null
        lastMixEndedAtMs = SystemClock.elapsedRealtime()
    }
    val adaptive = audioFadeController.adaptiveProgress
    val pair = fusionPair
    val port = tail?.port ?: pair?.port
    if (tail == null && pair != null && pair.preparingAi && pair.port.mixing) {
        // Ownership has already moved to the sink. A later print can only benefit replay.
        pair.preparingAi = false
        pair.port.choice = pair.port.choice.removeSuffix("/ai_pending") + "/ai_late"
        pair.report.status = "已进入过渡"
        pair.report.enhancement = "标准成品已被播放器接收，增强未赶上"
        pair.report.publish()
    }
    if (tail == null && pair != null && pair.report.receipt.isEmpty()) {
        if (pair.port.mixing && pair.port.acceptedFrames > 0 && pair.port.audibleMs >= 0) {
            pair.report.receipt = "实际播放 · ${pair.kind.displayName()}"
            pair.report.publish()
        } else if (adaptive != null && pair.adaptiveReady) {
            pair.report.receipt = "实际播放 · 自适应混音"
            pair.report.publish()
        }
    }
    _mixStatus.value = when {
        adaptive != null -> _currentSong.value?.let { MixStatus(MixStage.MIXING, it.title, adaptive, kind = MixKind.ADAPTIVE) }
        port == null -> null
        tail == null && (pair == null || !ownsFusion(pair)) -> null
        // A disk read may finish before the preparing animation even opens.
        tail == null && port.state == "planning" && pair != null && pair.attempt == 0 &&
            SystemClock.elapsedRealtime() - pair.beganAtMs < 220L -> null
        else -> bridgeMixStatus(
            tail?.title ?: pair?.let { queueSongs.getOrNull(it.next)?.title }.orEmpty(),
            port.state, port.offered.get() != null || pair?.adaptiveReady == true,
            port.audibleMs, port.lengthMs,
            tail?.enhanced ?: (pair?.enhanced == true),
            kind = tail?.kind ?: pair?.kind ?: MixKind.SMART,
            preparingAi = tail == null && pair?.preparingAi == true,
            retrying = tail == null && (pair?.retryAtMs ?: 0L) > 0L,
        )
    }
}

internal fun PlayerController.cancelFusion(realign: Boolean = false, retrying: Boolean = false) {
    cancelFusionLookahead()
    val pair = fusionPair
    if (!retrying && (pair != null || mixTail != null)) _mixStatus.value = null
    mixTail = null
    fusionPair = null
    if (pair != null && !retrying && pair.report.receipt.isEmpty() && pair.work?.isActive == true) {
        pair.report.receipt = "播放请求改变，本轮已取消"
        pair.report.publish()
    }
    pair?.work?.cancel()
    pair?.liveResolution?.cancel()
    pair?.port?.let { port ->
        port.disarm()
        if (port.state == "planning" || port.state == "armed") port.state = "idle"
    }
    val p = playerInstance ?: return
    if (pair != null && p !== pair.player) return
    if (pair?.appended != null && p.mediaItemCount == 2 && p.currentMediaItemIndex == 0 &&
        p.getMediaItemAt(1).mediaId == pair.appended?.stableKey) {
        p.removeMediaItem(1)
    }
    // The last eight beats still belong to the sink after the UI has moved to B.
    if (realign && fusionPorts[p]?.mixing == true && p.mediaItemCount > 0 && p.isCurrentMediaItemSeekable) {
        // A same-millisecond seek can be optimized away by Media3.
        p.seekTo((p.currentPosition - 2L).coerceAtLeast(0L))
    }
}

internal fun PlayerController.ownsFusion(pair: FusionPair): Boolean =
    fusionPair === pair && pair.player === playerInstance &&
        queueItemUids.getOrNull(pair.index) == pair.from && queueItemUids.getOrNull(pair.next) == pair.to &&
        audioFadeController.transitionMode == AudioTransitionMode.SMART &&
        _playMode.value == pair.mode && pair.mode != PlayMode.REPEAT_ONE &&
        (!pair.online || mutableRecentAccountRevision.value == pair.accountRevision) &&
        !_sleepTimerState.value.waitingForTrackEnd

// A cache hit is usable only after both sources authorize their current rendition.
internal suspend fun PlayerController.fusionCacheKey(a: Song,b: Song,durationUs: Long): String? {
    if (a.isLocal != b.isLocal) {
        val remote = if (a.isLocal) b else a
        val owner = readNeighborAudioAuthority(remote) ?: return null
        val audio = neighborAudioKey(remote, owner) ?: return null
        val rendition = fusionStreamKey(remote, accountBound = true) ?: return null
        return accountFingerprint("fusion-local-remote-v1", a.isLocal.toString(), owner, audio, rendition)
    }
    val ownerA = readNeighborAudioAuthority(a) ?: return null
    val ownerB = readNeighborAudioAuthority(b) ?: return null
    val first = neighborAudioKey(a,ownerA) ?: return null
    val second = neighborAudioKey(b,ownerB) ?: return null
    val rendition = fusionReuseKey(a,b,durationUs,accountBound=true) ?: return null
    return accountFingerprint("fusion-judge5",ownerA,first,ownerB,second,rendition)
}

// For transports that cannot be decoded outside their authorized Media3
// session, measure the outgoing sound and schedule the real second deck.
internal fun PlayerController.updateLiveHandover(pair: FusionPair, next: Song, remainingMs: Long) {
    if (pair.appended != null || remainingMs > 35_000L || pair.work?.isActive == true ||
        pair.port.reuse == "ineligible" || pair.retryAtMs > 0L || pair.port.mixing) return
    val port = pair.port
    if (pair.adaptiveWindowMs == 0L && port.readable) {
        val pulse = port.pulse
        if (pulse == null) {
            port.pulseEndMs = -1
            port.pulse = LivePulse()
            port.state = "listening"
        } else if (remainingMs <= 16_000L && port.pulseEndMs > 0L) {
            val beat = pulse.windowMs(pair.player.duration-port.pulseEndMs)
            val measured = if (beat > 0L) beat else pulse.energyMs
            if (measured > 0L) {
                pair.adaptiveWindowMs = minOf(measured,pair.player.duration/3,remainingMs-600L).coerceAtLeast(500L)
                port.windowMs = pair.adaptiveWindowMs
                port.startMs = pair.player.duration-port.windowMs
                port.strategy = if (beat > 0L) "live_beat" else "live_energy"
                port.state = "adaptive_window"
                port.pulse = null
            }
        }
    }
    if (!pair.online || next.isLocal || next.source == MusicSource.SPOTIFY ||
        pair.liveResolution != null || remainingMs > 24_000L ||
        hasFreshPrefetchedStreamUrl(next,pair.to)) return
    pair.liveResolution = scope.launch {
        try {
            val neighbor = liveNeighborAudioResolution(pair.next,next)
            val resolved = neighbor?.song
                ?: remoteMusicRepository.resolvePlayback(next.copy(remoteStreamUrl=null)).song ?: return@launch
            if (!ownsFusion(pair) || resolved.isTrial || !resolved.externalPlaybackUri.isNullOrBlank() ||
                resolved.remoteStreamUrl.isNullOrBlank() || unavailableQueueRow(next,pair.next) != null ||
                resolved.qishuiPlayback?.matches(resolved.stableKey,resolved.remoteStreamUrl) == false) return@launch
            pair.liveSong = resolvedQueueSong(next,resolved,queueSongs)?.takeIf { it.stableKey == next.stableKey }
            pair.expiresAt = (neighbor?.completedAtMs ?: SystemClock.elapsedRealtime()) + sourceOnlineUrlMaxAgeMs(next.source)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The existing arrival resolver can still try again at the end.
        }
    }
}

// The current track can resume from the RAM buffer after the signed URL has expired.
// Renew only the analysis input. Never replace, restart or seek the audible stream here.
internal suspend fun PlayerController.fusionAnalysisTrack(uid: String, song: Song): Song? {
    if (song.isLocal) return song
    val validity = sourceOnlineUrlMaxAgeMs(song.source)
    val now = SystemClock.elapsedRealtime()
    if (isPrefetchedOnlineUrlFresh(queueUrlResolvedAtMs[uid], now, validity)) return song
    val key = fusionStreamKey(song, accountBound = true)
    if (key == null && !song.usesPrivatePlaybackAccount) return null
    val warmed = prewarmedOnlineUrls[uid]?.takeIf { isPrefetchedOnlineUrlFresh(it.second, now, validity) }?.first
    val fresh = warmed ?: remoteMusicRepository.resolvePlayback(
        song.restoredQueueMetadata().copy(remoteStreamUrl = null),
    ).song ?: return null
    val verified = if (song.source == MusicSource.QQ) authorizedQqQueueSong(song, fresh, queueSongs)
        else resolvedQueueSong(song, fresh, queueSongs)
    return verified?.takeIf {
        it.stableKey == song.stableKey &&
            if (key != null) fusionStreamKey(it, accountBound = true) == key
            else it.usesPrivatePlaybackAccount && fusionStreamUrl(it, allowPrivatePlayback = true) != null &&
                it.resolvedPlaybackQuality == song.resolvedPlaybackQuality
    }
}

internal fun PlayerController.prepareFusion(
    p: ExoPlayer, current: Song, next: Song, index: Int, nextIndex: Int, remainingMs: Long,
): Boolean {
    if (audioFadeController.transitionMode != AudioTransitionMode.SMART ||
        _playMode.value == PlayMode.REPEAT_ONE || p.playbackParameters.speed != 1f ||
        current.stableKey == next.stableKey || current.isTrial || next.isTrial) return false
    val online = lazyOnlineQueueIndex != null
    val needsStream = !current.isLocal || !next.isLocal
    if (needsStream) {
        if (!online || current.source == MusicSource.SPOTIFY || next.source == MusicSource.SPOTIFY ||
            (!current.isLocal && current.remoteStreamUrl.isNullOrBlank()) ||
            unavailableQueueRow(next,nextIndex) != null) return false
    }
    val port = fusionPorts[p] ?: return false
    val from = queueItemUids.getOrNull(index) ?: return false
    val to = queueItemUids.getOrNull(nextIndex) ?: return false
    if (fusionFailedPairKey == "$from->$to") return false
    val cutoff = maxOf(7_000L, effectiveCrossfadeWindowMs(p.duration,
        audioFadeController.crossfadeDurationSeconds) + 1_000L)
    val existing = fusionPair
    if (existing != null && !port.mixing && (SystemClock.elapsedRealtime() >= existing.expiresAt ||
            existing.liveSong?.let { it.qishuiPlayback?.matches(it.stableKey,it.remoteStreamUrl) == false } == true)) {
        audioFadeController.releasePreArmedIncoming()
        cancelFusion()
    }
    val prior = fusionPair
    var attempt = 0
    var compact = false
    if (prior != null && ownsFusion(prior) && prior.index == index && prior.next == nextIndex &&
        prior.from == from && prior.to == to) {
        if (port.mixing || port.offered.get() != null) {
            if (p.isPlaying) {
                fusionPreparation.touchWarmWorker()
                if (!port.mixing && !prior.preparingAi && fusionLookaheadJob == null) {
                    prior.resolvedNext?.let { scheduleFusionLookahead(prior, it) }
                }
            }
            return true
        }
        if (prior.work?.isActive == true) {
            if (remainingMs > cutoff) return true
            cancelFusion()
            return false
        }
        if (port.state == "flushed" || (prior.appended != null && p.currentMediaItemIndex == 0)) {
            cancelFusion()
            return false
        }
        if (prior.retryAtMs <= 0L || SystemClock.elapsedRealtime() < prior.retryAtMs) return false
        attempt = prior.attempt + 1
        compact = compactFusionRetry(port.reuse, attempt, remainingMs)
    }
    if (prior != null) cancelFusion(realign = true, retrying = attempt > 0)
    if (remainingMs <= cutoff || port.mixing ||
        !p.isCurrentMediaItemSeekable || p.duration < 15_000L || (online && p.mediaItemCount != 1)) return false
    // Give the immersive stage & beatmap a brief settle window after a mix finishes
    // before launching the next track's download + 6-thread :stems ONNX burst.
    if (remainingMs > 35_000L && lastMixEndedAtMs > 0L &&
        SystemClock.elapsedRealtime() - lastMixEndedAtMs < 2_500L) return false
    // Let the live online audio stream settle and build a healthy buffer cushion (especially
    // after a cold mid-track seek) before launching parallel FusionRangeSource bursts.
    if (!canStartOnlineFusionPlanning(
            online = online,
            needsStream = needsStream,
            isPlaying = p.isPlaying,
            playbackState = p.playbackState,
            currentPositionMs = p.currentPosition.coerceAtLeast(0L),
            totalBufferedDurationMs = p.totalBufferedDuration.coerceAtLeast(0L),
            bufferedPositionMs = p.bufferedPosition.coerceAtLeast(0L),
            durationMs = p.duration.coerceAtLeast(0L),
            remainingMs = remainingMs,
            lastManualSeekAtElapsedMs = lastManualSeekAtElapsedMs,
            nowElapsedMs = SystemClock.elapsedRealtime(),
        )
    ) return false
    val pair = FusionPair(p, port, from, to, index, nextIndex, online, _playMode.value,
        mutableRecentAccountRevision.value, attempt)
    if (attempt > 0 && prior != null) pair.report = prior.report
    pair.report.status = if (attempt == 0) "正在分析音频" else
        "第 ${attempt} 次重试 · ${preparationReason(port.lastFailure)}"
    pair.report.publish()
    fusionPair = pair
    port.renderedMs = 0L
    port.state = "planning"
    port.enteredMs = 0
    port.reuse = "none"
    port.prepareMs = 0
    port.readMs = 0L
    port.parallelWindows = false
    port.capacity = "na"
    port.strategy = "none"
    port.retries = attempt
    if (attempt == 0) port.lastFailure = "none"
    port.windowMs = 0L
    port.grid = "none"
    port.choice = "none"
    port.startMs = 0L
    port.lengthMs = 0L
    port.layerMs = -1
    port.dualMs = -1
    port.cueMs = -1L
    port.exitMs = -1L
    port.handoffMs = -1L
    port.pulse = null
    val began = SystemClock.elapsedRealtime()
    val durationUs = p.duration*1000L
    pair.work = scope.launch {
        var reason = "resolution"
        try {
            // Allow all range-capable in-app sources (including plugins, unencrypted logged-in
            // Qishui tracks, Kugou/Bodian, and private-fallback playback) into Smart AutoMix.
            // ClearKey DRM Qishui (qishuiPlayback != null) and non-range streams fall back to live PCM.
            reason = "live"
            if (!current.isLocal && (queueUrlResolvedAtMs[from] == null ||
                    fusionStreamUrl(current, allowPrivatePlayback = true) == null)) return@launch
            reason = "resolution"
            val analysisTrack = fusionAnalysisTrack(from, current) ?: return@launch
            if (!ownsFusion(pair)) return@launch
            val neighbor = if (next.isLocal) null else liveNeighborAudioResolution(nextIndex,next)
            val resolved = if (next.isLocal) next else neighbor?.song
                ?: next.takeIf { hasFreshPrefetchedStreamUrl(it,to) }
                ?: remoteMusicRepository.resolvePlayback(next.copy(remoteStreamUrl=null)).song
                ?: return@launch
            reason = "ineligible"
            val ready = if (next.source == MusicSource.QQ)
                authorizedQqQueueSong(next,resolved,queueSongs) ?: return@launch else resolved
            if (!ownsFusion(pair) || ready.stableKey != next.stableKey || ready.isTrial ||
                ready.source != next.source || !ready.externalPlaybackUri.isNullOrBlank()) return@launch
            reason = "live"
            if (!ready.isLocal && fusionStreamUrl(ready, allowPrivatePlayback = true) == null) return@launch
            pair.resolvedNext = ready
            reason = "timeout"
            val diskCacheKeyA = if (analysisTrack.isLocal) null else
                p.currentMediaItem?.localConfiguration?.customCacheKey?.takeIf(::isAudioDiskCacheKey)
                    ?: resolveCachedStreamKeySync(analysisTrack)
            val diskCacheKeyB = if (ready.isLocal) null else
                neighbor?.cacheKey?.takeIf(::isAudioDiskCacheKey)
                    ?: resolveCachedStreamKeySync(ready)
            val result = withTimeoutOrNull(if (needsStream) 26_000L else 15_000L) {
                val key = if (!current.isLocal || !ready.isLocal)
                    fusionCacheKey(analysisTrack,ready,durationUs) else null
                fusionPreparation.prepare(
                    analysisTrack, ready, durationUs, key, attempt, remainingMs,
                    port.playable, compact, p.totalBufferedDuration,
                    cacheKeyA = diskCacheKeyA, cacheKeyB = diskCacheKeyB,
                )
            } ?: return@launch
            if (!ownsFusion(pair)) return@launch
            reason = result.origin
            port.reuse = result.origin
            port.readMs = result.readMs
            port.parallelWindows = result.parallelWindows
            port.capacity = result.capacity
            port.grid = result.grid
            port.choice = result.choice + (result.offer?.layers?.reducedHits?.takeIf { it >= 0 }?.let { "/$it" } ?: "")
            port.prepareMs = SystemClock.elapsedRealtime() - began
            val offer = result.offer
            val origin = when (result.origin) {
                "ai_memory", "ai_disk" -> "复用 AI 成品"
                "memory", "disk" -> "复用标准成品"
                "compact" -> "简化分析"
                else -> "本次分析"
            }
            pair.report.analysis = "$origin · ${port.prepareMs} ms" +
                if (attempt > 0) " · ${preparationReason(port.lastFailure)}后重试 $attempt 次" else ""
            pair.report.enhancement = if (!port.playable && port.formatNote.isNotEmpty())
                port.formatNote else result.aiNote
            if (offer == null && result.windowMs <= 0L) return@launch
            reason = "stale"
            if (currentQueueIndex() != index || p.currentMediaItem?.mediaId != current.stableKey ||
                p.duration - p.currentPosition <= cutoff || p.playbackParameters.speed != 1f ||
                audioFadeController.isOverlapCrossfadeActive || _qualitySwitching.value ||
                p.playbackState !in listOf(Player.STATE_READY, Player.STATE_BUFFERING) ||
                peekNextTrackForCrossfade(p)?.first != nextIndex ||
                (online && (p.mediaItemCount != 1 || p.currentMediaItemIndex != 0 ||
                    queueSongs.getOrNull(index)?.remoteStreamUrl != current.remoteStreamUrl))) return@launch
            if (offer == null) {
                pair.adaptiveWindowMs = minOf(result.windowMs, p.duration / 3)
                port.windowMs = pair.adaptiveWindowMs
                pair.pickup = result.pickup?.takeIf { it.windowMs==pair.adaptiveWindowMs }
                if (pair.pickup!=null) pair.pickupSong = ready
                port.strategy = pair.pickup?.description ?: "window"
                port.state = "adaptive_window"
                pair.report.status = "自适应过渡"
                pair.report.publish()
                scheduleFusionLookahead(pair, ready)
                return@launch
            }
            reason = "late"
            if (!port.playable || !offer.time.canEnter(p.currentPosition * 1000L)) return@launch
            if (online) {
                val readyCacheKey = resolveCachedStreamKeySync(ready)
                registerPlayableForOfflineCache(ready, readyCacheKey)
                val item = ready.toMediaItem(readyCacheKey)
                pair.appended = ready
                if (!ready.isLocal) {
                    val issued = neighbor?.completedAtMs ?: queueUrlResolvedAtMs[to]?.takeIf { resolved === next } ?: began
                    pair.expiresAt = issued+sourceOnlineUrlMaxAgeMs(ready.source)
                }
                p.addMediaItem(item)
                // Shuffle belongs to the logical queue. Media3 must consume these two
                // physical periods in order, while its exposed shuffle setting stays on.
                if (pair.mode == PlayMode.SHUFFLE) {
                    p.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(
                        intArrayOf(0, 1), 0L))
                }
                if (!ownsFusion(pair) || p.currentMediaItemIndex != 0 || p.nextMediaItemIndex != 1 ||
                    p.getMediaItemAt(1).mediaId != ready.stableKey) {
                    if (fusionPair === pair) cancelFusion()
                    return@launch
                }
            }
            audioFadeController.releasePreArmedIncoming()
            port.exitMs = (durationUs-offer.time.exitUs)/1000
            port.startMs = offer.time.startUs / 1000
            port.lengthMs = offer.time.lengthUs / 1000
            pair.visual = VisualHandoff(current.stableKey, ready.stableKey, port.lengthMs,
                offer.time.splitUs / 1000, ready.albumArtUri?.toString()).withBridge(offer)
            port.handoffMs = (offer.time.mediaUs(offer.time.startUs+offer.time.splitUs)-durationUs)/1000
            port.cueMs = offer.layers?.let {
                (offer.time.incomingUs(it.firstMs*1000L)/1000).coerceAtLeast(0L)
            } ?: -1L
            port.strategy = when {
                offer.layers != null -> {
                    port.dualMs = offer.layers.dualMs
                    port.layerMs = offer.layers.lastMs - offer.layers.firstMs
                    if (result.grid == "none") port.grid = "${offer.time.bpmA.toInt()}-${offer.time.bpmB.toInt()}"
                    if (offer.layers.lastMs*1000L >= offer.time.lengthUs) "phrase" else "groove"
                }
                offer.time.native -> "adaptive"
                else -> "phrase"
            }
            port.windowMs = offer.time.savedUs / 1000L
            pair.enhanced = result.enhanced
            pair.kind = playbackMixKind(result.enhanced, offer.aiArrangement, port.strategy == "adaptive")
            val job = result.refinement
            result.refinement = null
            pair.preparingAi = job != null && canStartEnhancement(port.startMs, p.currentPosition, true)
            port.state = "armed"
            port.offered.set(offer)
            if (job != null && !pair.preparingAi) {
                port.choice += "/ai_late"
                pair.report.enhancement = "已临近过渡起点，未启动新分轨"
            }
            pair.report.status = if (pair.preparingAi) "正在准备 AI 混音" else "${pair.kind.displayName()}就绪"
            pair.report.publish()
            publishMixStatus()
            Log.i(TAG, "Fusion ready online=$online origin=${result.origin} readMs=${result.readMs} prepMs=${port.prepareMs} startMs=${offer.time.startUs/1000} durationMs=${offer.time.lengthUs/1000} resumeMs=${offer.time.resumeUs/1000}")
            if (job != null && pair.preparingAi) {
                enhanceFusion(pair, job, offer, analysisTrack, ready, diskCacheKeyA, diskCacheKeyB)
            } else if (!pair.preparingAi) {
                scheduleFusionLookahead(pair, ready)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reason = if (e is java.io.IOException && needsStream) "network" else "analysis"
            if (e is FusionEdgeFailure) pair.report.analysis = e.detail
            Log.i(TAG,"Fusion unavailable online=$online reason=${e.javaClass.simpleName}")
        } finally {
            if (ownsFusion(pair) && port.state == "planning") {
                port.reuse = reason
                port.lastFailure = reason
                port.prepareMs = SystemClock.elapsedRealtime() - began
                val retry = fusionRetryDelayMs(reason, attempt, p.duration - p.currentPosition, cutoff)
                if (retry != null) pair.retryAtMs = SystemClock.elapsedRealtime() + retry
                port.state = if (retry == null) "fallback" else "waiting"
                pair.report.status = preparationReason(reason) + if (retry == null) "，使用备用过渡" else "，等待重试"
                pair.report.publish()
            }
            if (fusionPair === pair) publishMixStatus()
        }
    }
    return true
}

// Keep the standard bridge armed while preparing AI. The sink owns the actual
// deadline: pause/buffering/backward seek do not spend the remaining music.
internal suspend fun PlayerController.enhanceFusion(
    pair: FusionPair,
    first: StemJob,
    base: FusionOffer,
    current: Song,
    next: Song,
    cacheKeyA: String? = null,
    cacheKeyB: String? = null,
) {
    val port = pair.port
    val p = pair.player
    val original = port.choice
    val began = SystemClock.elapsedRealtime()
    port.choice = "$original/ai_pending"
    var job = first
    fun active() = ownsFusion(pair) && fusionPreparation.current(job) &&
        currentQueueIndex() == pair.index && SystemClock.elapsedRealtime() < pair.expiresAt
    fun canContinue() = active() && !port.mixing && port.offered.get() === base &&
        canStartEnhancement(port.startMs, p.currentPosition, port.playable)
    fun finished(label: String, note: String) {
        pair.preparingAi = false
        port.choice = "$original/ai_$label"
        pair.report.status = if (port.mixing) "已进入过渡" else "${pair.kind.displayName()}就绪"
        pair.report.enhancement = "$note · ${SystemClock.elapsedRealtime() - began} ms"
        pair.report.publish()
        publishMixStatus()
    }
    try {
        // Wall-clock guard bounds native/IPC work, independently of the live
        // playback cursor. A print finishing after entry may still be cached.
        val selected = withTimeoutOrNull(95_000L) {
            var attempt = 0
            var review: StemResult?
            do {
                review = try {
                    fusionPreparation.refine(job, base, ::canContinue)
                } catch (e: java.io.IOException) {
                    currentCoroutineContext().ensureActive()
                    StemResult(null, "read", note = (e as? FusionEdgeFailure)?.detail.orEmpty())
                }
                if (!canContinue() ||
                    !retryEnhancement(review?.label, attempt, port.startMs - p.currentPosition)) break
                port.lastFailure = review?.label ?: "none"
                pair.report.enhancement = (review?.note?.takeIf { it.isNotBlank() }
                    ?: preparationReason(port.lastFailure)) + "，等待重试"
                pair.report.publish()
                delay(if (port.lastFailure == "resource") 4_000L else 1_000L)
                if (!canContinue()) break
                attempt++
                job = fusionPreparation.retryJob(first, current, next, cacheKeyA, cacheKeyB)
            } while (true)
            review
        }
        currentCoroutineContext().ensureActive()
        if (!ownsFusion(pair)) return
        if (selected == null || !active()) {
            if (active()) finished("timeout", "AI 准备超时")
            else finished("stale", "播放授权或设置发生变化")
            return
        }
        val upgrade = selected.offer
        val safeStartMs = if (upgrade != null) minOf(port.startMs, upgrade.time.startUs / 1000L) else port.startMs
        val applied = upgrade != null && !port.mixing && port.playable &&
            p.currentPosition + 800L < safeStartMs && port.offered.compareAndSet(base, upgrade)
        val late = upgrade != null && !applied
        if (applied) {
            pair.enhanced = true
            if (upgrade.time !== base.time) {
                val durationUs = upgrade.time.durationUs
                port.exitMs = (durationUs - upgrade.time.exitUs) / 1000L
                port.startMs = upgrade.time.startUs / 1000L
                port.lengthMs = upgrade.time.lengthUs / 1000L
                port.handoffMs = (upgrade.time.mediaUs(upgrade.time.startUs + upgrade.time.splitUs) - durationUs) / 1000L
                port.cueMs = upgrade.layers?.let {
                    (upgrade.time.incomingUs(it.firstMs * 1000L) / 1000L).coerceAtLeast(0L)
                } ?: -1L
                port.windowMs = upgrade.time.savedUs / 1000L
                port.strategy = when {
                    upgrade.layers != null ->
                        if (upgrade.layers.lastMs * 1000L >= upgrade.time.lengthUs) "phrase" else "groove"
                    upgrade.time.native -> "adaptive"
                    else -> "phrase"
                }
            }
            pair.kind = playbackMixKind(true, upgrade.aiArrangement, port.strategy == "adaptive")
            pair.visual = pair.visual?.withBridge(upgrade)
            upgrade.layers?.let {
                port.dualMs = it.dualMs
                port.layerMs = it.lastMs - it.firstMs
            }
        }
        val label = if (late) "late" else selected.label
        val note = when {
            late -> "AI 成品已完成，超过本轮安全替换点"
            else -> selected.note.ifBlank { preparationReason(label) }
        }
        finished(label, note)
        Log.i(TAG, "Fusion AI applied=$applied detail=$label ms=${SystemClock.elapsedRealtime()-began}")
        fusionPreparation.saveReview(job, base, selected)
        scheduleFusionLookahead(pair, next)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        if (ownsFusion(pair) && pair.preparingAi) finished("error", "AI 处理异常（${e.javaClass.simpleName}）")
        Log.i(TAG, "Fusion AI skipped type=${e.javaClass.simpleName}")
    } catch (_: OutOfMemoryError) {
        if (ownsFusion(pair) && pair.preparingAi) finished("memory_limit", "AI 分配内存失败")
    }
}

/** Consume the original next item exactly once. No artificial queue entries or listener events. */
internal fun PlayerController.commitFusion(p: ExoPlayer, item: MediaItem?, reason: Int): Boolean {
    val pair = fusionPair ?: return false
    cancelFusionLookahead()
    if (p !== pair.player || reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
        p.currentMediaItemIndex != (if (pair.online) 1 else pair.next) ||
        queueItemUids.getOrNull(pair.next) != pair.to || queueSongs.getOrNull(pair.next)?.stableKey != item?.mediaId) {
        cancelFusion()
        return false
    }
    fusionPair = null
    pair.work?.cancel()
    pair.liveResolution?.cancel()
    pair.port.disarm()
    val resolved = pair.appended
    val mixed = pair.port.mixing || pair.port.joins > pair.joinsBefore
    if (!mixed && resolved == null) {
        _mixStatus.value = null
        return false
    }
    if (resolved != null && p.currentMediaItemIndex == 1) {
        if (pair.mode == PlayMode.SHUFFLE && _playMode.value == PlayMode.SHUFFLE &&
            !onlineShuffleNavigator.commitReserved(queueSongs.size, pair.index, pair.next)) {
            // Preserve the actual physical selection even after an external history edit.
            onlineShuffleNavigator.select(queueSongs.size, pair.index, pair.next)
        }
        advanceLazyOnlineQueueRequest(preserveNeteaseKey=resolved.stableKey)
        lazyOnlineQueueIndex = pair.next
        maybeExtendPersonalFmQueue(pair.next)
        queueSongs[pair.next] = resolved
        markQueueUrlResolved(pair.to, resolved,
            pair.expiresAt.takeIf { it != Long.MAX_VALUE }?.minus(sourceOnlineUrlMaxAgeMs(resolved.source)))
        _queue.value = queueSongs.toList()
        resetPerTrackRecoveryStateOnPromotion()
        scope.launch {
            kotlinx.coroutines.yield()
            if (playerInstance === p && lazyOnlineQueueIndex == pair.next && p.mediaItemCount == 2 &&
                p.currentMediaItemIndex == 1 && p.currentMediaItem?.mediaId == resolved.stableKey) {
                p.removeMediaItem(0)
                prefetchOnlineQueueAround(pair.next)
            }
        }
    }
    val promotedKey = queueSongs.getOrNull(pair.next)?.stableKey
    val promotedPos = p.currentPosition.coerceAtLeast(0L)
    preservedTransitionPositionMs = promotedKey?.let { it to promotedPos }
    if (mixed && pair.port.acceptedFrames > 0 && pair.report.receipt.isEmpty()) {
        pair.report.receipt = "播放器已接收 · ${pair.kind.displayName()}"
        pair.report.publish()
    }
    if (pair.port.mixing) mixTail = MixTail(pair.port, queueSongs[pair.next].title, pair.enhanced, pair.kind, pair.visual)
    publishMixStatus()
    if (mixed) Log.i(TAG, "Fusion transition online=${pair.online} positionMs=$promotedPos")
    return true
}

internal fun PlayerController.peekNextTrackForCrossfade(p: ExoPlayer): Pair<Int, Song>? {
    if (queueSongs.size <= 1) return null
    val lazyIndex = lazyOnlineQueueIndex
    if (lazyIndex != null) {
        if (lazyIndex !in queueSongs.indices) return null
        if (shouldAwaitPersonalFmTail(lazyIndex)) {
            maybeExtendPersonalFmQueue(lazyIndex)
            return null
        }
        val nextIndex = if (_playMode.value == PlayMode.SHUFFLE) {
            onlineShuffleNavigator.reserveNext(queueSongs.size, lazyIndex) ?: return null
        } else {
            nextOnlineQueueIndex(queueSongs.size, lazyIndex)
        }
        return queueSongs.getOrNull(nextIndex)?.let { nextIndex to it }
    }
    val currentIndex = p.currentMediaItemIndex
    val timeline = p.currentTimeline
    if (timeline.isEmpty || currentIndex !in 0 until timeline.windowCount) return null
    val nextIndex = timeline.getNextWindowIndex(currentIndex, p.repeatMode, p.shuffleModeEnabled)
        .takeUnless { it == C.INDEX_UNSET } ?: return null
    return queueSongs.getOrNull(nextIndex)?.let { nextIndex to it }
}

/**
 * Zero-splice dual-deck A/B equal-power crossfade scheduler:
 * - Pre-arms the **incoming** track on a second Media3 deck (~3.5 s before overlap).
 * - At trigger time, promotes the pre-armed incoming deck to primary while the outgoing track
 *   continues playing untouched on its original AudioTrack (`1 -> 0`).
 */
internal fun PlayerController.evaluateCrossfadeWindow(p: ExoPlayer): Long? {
    if (!audioFadeController.enabled || audioFadeController.isOverlapCrossfadeActive ||
        audioFadeController.isFadingOutToPause || _onlineTransitionPending.value || _qualitySwitching.value
    ) {
        return null
    }
    val durationMs = p.duration.coerceAtLeast(0L)
    val positionMs = p.currentPosition.coerceAtLeast(0L)
    if (durationMs <= 0L) return null
    val currentIndex = currentQueueIndex()
    val currentSong = queueSongs.getOrNull(currentIndex)
    val nextPair = peekNextTrackForCrossfade(p)
    val eligible = shouldCrossfadeTracks(
        mode = audioFadeController.transitionMode,
        current = currentSong,
        next = nextPair?.second,
        playMode = _playMode.value,
        currentIndex = currentIndex,
        nextIndex = nextPair?.first ?: currentIndex,
        durationMs = durationMs,
        requestedSeconds = audioFadeController.crossfadeDurationSeconds,
        playlistKey = _queuePlaylistKey.value,
        sleepWaitingForTrackEnd = _sleepTimerState.value.waitingForTrackEnd,
    )
    if (!eligible || nextPair == null || currentSong == null) {
        if (fusionPair != null) cancelFusion(realign = true)
        audioFadeController.releasePreArmedIncoming()
        audioFadeController.updateFallbackOutroEnvelope(p, positionMs, durationMs, eligibleForCrossfade = false)
        return null
    }
    val (nextIndex, nextSong) = nextPair
    val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
    if (fusionLookaheadJob?.isActive == true &&
        (remainingMs < 22_000L || fusionPorts[p]?.mixing == true || !isLookaheadSystemHealthy())) {
        cancelFusionLookahead()
    }
    if (prepareFusion(p,currentSong,nextSong,currentIndex,nextIndex,remainingMs)) return null
    val waitingInitialSmartStart = audioFadeController.transitionMode == AudioTransitionMode.SMART &&
        fusionPair == null && remainingMs > 15_000L &&
        (positionMs < 1_000L || (lazyOnlineQueueIndex != null && p.totalBufferedDuration < 3_500L &&
            p.bufferedPosition < durationMs - 1_000L))
    fusionPair?.takeIf { it.index == currentIndex && it.next == nextIndex && ownsFusion(it) }
        ?.let { updateLiveHandover(it,nextSong,remainingMs) }
    val adaptivePair = fusionPair?.takeIf {
        it.adaptiveWindowMs > 0 && it.index == currentIndex && it.next == nextIndex && ownsFusion(it)
    }
    adaptivePair?.adaptiveReady = false
    val overlapMs = adaptivePair?.adaptiveWindowMs ?: effectiveCrossfadeWindowMs(durationMs, audioFadeController.crossfadeDurationSeconds)
    if (overlapMs <= 0L) return if (waitingInitialSmartStart) 500L else null
    val wakeHorizonMs = overlapMs + CROSSFADE_ONLINE_PREFETCH_LEAD_MS
    val msUntilLead = remainingMs - wakeHorizonMs
    if (msUntilLead > 0L) {
        return if (waitingInitialSmartStart && msUntilLead > 500L) {
            500L
        } else if (msUntilLead <= BACKGROUND_PLAYING_INTERVAL_MS) {
            msUntilLead.coerceAtLeast(PlaybackClockCadence.PLAYING_INTERVAL_MS)
        } else {
            null
        }
    }

    val lazyIndex = lazyOnlineQueueIndex
    if (lazyIndex != null && !nextSong.isLocalOrOfflineCachedPlayback() &&
        nextSong.source != MusicSource.SPOTIFY && unavailableQueueRow(nextSong, nextIndex) == null
    ) {
        val nextUid = queueItemUids.getOrNull(nextIndex)
        val hasFreshUrl = hasFreshPrefetchedStreamUrl(nextSong, nextUid)
        val expectedHostAuthority = cachedAudioAuthorityBySource[nextSong.source]
        val alreadyCached = nextUid != null && neighborAudioResolutions[nextUid]?.let { res ->
            val expectedActualAuthority = cachedAudioAuthorityBySource[res.song.effectiveAudioSource]
            res.isUsableFor(nextSong) &&
                (expectedHostAuthority == null || res.hostAuthority == expectedHostAuthority) &&
                (expectedActualAuthority == null || res.authority == expectedActualAuthority)
        } == true
        if (!hasFreshUrl && !alreadyCached && pendingQueuePrefetch.isEmpty() &&
            firstOnlineQueuePrefetchUid != queueItemUids.getOrNull(lazyIndex) &&
            crossfadePrefetch.claim(lazyOnlineQueueRequest, neighborAudioRevision.value, nextUid)
        ) {
            if (nextSong.remoteStreamUrl != null && nextUid != null) {
                queueSongs[nextIndex] = nextSong.restoredQueueMetadata().copy(remoteStreamUrl = null)
                queueUrlResolvedAtMs.remove(nextUid)
            }
            prefetchOnlineQueueAround(lazyIndex)
        }
    }

    val triggerPositionMs = (durationMs - overlapMs).coerceAtLeast(0L)
    val msUntilLeadTarget = (triggerPositionMs - positionMs).coerceAtLeast(0L)
    if (msUntilLeadTarget > CROSSFADE_PREWARM_LEAD_MS) {
        return (msUntilLeadTarget - CROSSFADE_PREWARM_LEAD_MS).coerceIn(
            PlaybackClockCadence.PLAYING_INTERVAL_MS,
            BACKGROUND_PLAYING_INTERVAL_MS,
        )
    }

    val currentUid = queueItemUids.getOrNull(currentIndex) ?: p.currentMediaItem?.mediaId.orEmpty()
    val nextUid = queueItemUids.getOrNull(nextIndex) ?: nextSong.stableKey
    val analyzed = adaptivePair?.pickupSong
    val pickupLead = if (adaptivePair?.pickup != null && analyzed != null &&
        analyzed.stableKey == nextSong.stableKey && msUntilLeadTarget <= 1_900L
    ) adaptivePair.pickupClock.lead(positionMs, SystemClock.elapsedRealtime(),
        p.isPlaying && p.playbackParameters.speed == 1f && p.totalBufferedDuration >= 500L) else 0L
    val effectiveOverlapMs = remainingMs.coerceAtMost(overlapMs).coerceAtLeast(500L)

    if (lazyIndex == null) {
        val incomingKey = "local:$currentUid->$nextUid:$nextIndex:$overlapMs:${p.shuffleModeEnabled}:${p.repeatMode}"
        if (!audioFadeController.isIncomingPreparedFor(incomingKey) &&
            !audioFadeController.hasFailedPrepareFor(incomingKey)
        ) {
            val mediaItems = List(p.mediaItemCount) { idx -> p.getMediaItemAt(idx) }
            val shuffleCopy = p.shuffleModeEnabled
            val repeatCopy = p.repeatMode
            val shuffleOrder = captureShuffleOrder(p)
            audioFadeController.prepareIncomingDeck(
                key = incomingKey,
                prepareDeck = { deck ->
                    if (adaptivePair?.pickupSong?.stableKey==nextSong.stableKey)
                        fusionPorts[deck]?.pickup?.set(adaptivePair.pickup)
                    deck.setMediaItems(mediaItems, nextIndex, 0L)
                    if (shuffleOrder != null) deck.setShuffleOrder(shuffleOrder)
                    deck.shuffleModeEnabled = shuffleCopy
                    deck.repeatMode = repeatCopy
                },
                buildIncomingDeck = { buildDeckPlayer(attachAsPrimary = false) },
            )
        }
        adaptivePair?.adaptiveReady = audioFadeController.isIncomingReadyFor(incomingKey)
        if (positionMs >= triggerPositionMs ||
            (adaptivePair?.adaptiveReady == true && pickupLead >= msUntilLeadTarget)) {
            val started = audioFadeController.beginOverlapCrossfade(
                key = incomingKey,
                outgoing = p,
                overlapMs = effectiveOverlapMs,
                adaptive = adaptivePair != null,
                headroom = adaptivePair?.pickup?.overlapGain?.takeIf {
                    analyzed?.stableKey == nextSong.stableKey && p.playbackParameters.speed == 1f
                },
                promoteIncoming = promoteLocal@{ incoming, incomingRenderer ->
                    if (!sharedAudioFocus.acquireFocus()) {
                        Log.w(TAG, "Local crossfade promotion aborted: AudioFocus unavailable")
                        return@promoteLocal false
                    }
                    listeningIntent(ListeningEndReason.FINISHED)
                    resetPerTrackRecoveryStateOnPromotion()
                    crossfadeAdvancingTrack = true
                    syncCrossfadeForegroundHold()
                    val promotedOk = try {
                        promoteCrossfadeIncomingDeck(p, incoming, incomingRenderer, startImmediately = true)
                    } finally {
                        crossfadeAdvancingTrack = false
                        syncCrossfadeForegroundHold()
                    }
                    if (!promotedOk) return@promoteLocal false
                    fusionPorts[incoming]?.pickupSync = triggerPositionMs - positionMs
                    val nextItem = incoming.currentMediaItem
                    spectrumProcessor.setMediaIdentity(
                        nextItem?.mediaId.orEmpty(),
                        nextItem?.localConfiguration?.uri?.toString().orEmpty(),
                    )
                    updateCurrentSong()
                    _positionMs.value = 0L
                    _durationMs.value = incoming.duration.coerceAtLeast(nextSong.durationMs).coerceAtLeast(0L)
                    _isPlaying.value = incoming.isPlaying || incoming.playWhenReady
                    publishMiniPlayPause(incoming)
                    persistCurrentQueue(0L)
                    true
                },
                onOverlapFinished = { applyAudioDecoderPolicy(forceReapply = false) },
            )
            if (started) return null
            audioFadeController.updateFallbackOutroEnvelope(p, positionMs, durationMs, eligibleForCrossfade = true)
            return AUDIO_FADE_OUTRO_TICK_MS
        }
    } else if (unavailableQueueRow(nextSong, nextIndex) == null && nextSong.source != MusicSource.SPOTIFY) {
        val expectedHostAuth = cachedAudioAuthorityBySource[nextSong.source]
        val onlineCached = nextUid.let {
            neighborAudioResolutions[it]?.takeIf { res ->
                val expectedActualAuth = cachedAudioAuthorityBySource[res.song.effectiveAudioSource]
                res.isUsableFor(nextSong) &&
                    (expectedHostAuth == null || res.hostAuthority == expectedHostAuth) &&
                    (expectedActualAuth == null || res.authority == expectedActualAuth)
            }
        }
        val live = fusionPair?.takeIf { it.index == currentIndex && it.next == nextIndex && ownsFusion(it) }?.liveSong
        val smart = audioFadeController.transitionMode == AudioTransitionMode.SMART
        val readySong = when {
            smart && (currentSong.isTrial || nextSong.isTrial) -> null
            nextSong.isLocal -> nextSong
            live != null -> live
            nextSong.source == MusicSource.PLUGIN -> null
            nextSong.source == MusicSource.QQ -> {
                val candidate = onlineCached?.song ?: nextSong.takeIf { !smart && !it.remoteStreamUrl.isNullOrBlank() }
                candidate?.let { authorizedQqQueueSong(nextSong, it, queueSongs) }
            }
            onlineCached != null -> onlineCached.song
            hasFreshPrefetchedStreamUrl(nextSong, queueItemUids.getOrNull(nextIndex)) -> nextSong
            else -> null
        }?.takeUnless { smart && it.isTrial }
        val readyCacheKey = onlineCached?.takeIf { it.song === readySong }?.cacheKey
        val incomingKey = readySong?.let {
            "online:$currentUid->$nextUid:${it.remoteStreamUrl ?: it.path.orEmpty()}:$overlapMs"
        }
        if (readySong != null && incomingKey != null &&
            !audioFadeController.isIncomingPreparedFor(incomingKey) &&
            !audioFadeController.hasFailedPrepareFor(incomingKey)
        ) {
            val crossfadeKey = readyCacheKey ?: resolveCachedStreamKeySync(readySong)
            registerPlayableForOfflineCache(readySong, crossfadeKey)
            val mediaItem = readySong.toMediaItem(crossfadeKey)
            val repeatCopy = if (_playMode.value == PlayMode.REPEAT_ONE) {
                Player.REPEAT_MODE_ONE
            } else {
                Player.REPEAT_MODE_OFF
            }
            audioFadeController.prepareIncomingDeck(
                key = incomingKey,
                prepareDeck = { deck ->
                    if (analyzed!=null && analyzed.stableKey==readySong.stableKey &&
                        analyzed.source==readySong.source &&
                        analyzed.remoteStreamUrl==readySong.remoteStreamUrl)
                        fusionPorts[deck]?.pickup?.set(adaptivePair.pickup)
                    deck.setMediaItem(mediaItem, 0L)
                    deck.repeatMode = repeatCopy
                },
                buildIncomingDeck = { buildDeckPlayer(attachAsPrimary = false) },
            )
        }
        if (readySong != null && incomingKey != null && audioFadeController.hasFailedPrepareFor(incomingKey)) {
            queueItemUids.getOrNull(nextIndex)?.let { uid ->
                queueUrlResolvedAtMs.remove(uid)
                neighborAudioResolutions.remove(uid)
            }
        }
        adaptivePair?.adaptiveReady = incomingKey != null && audioFadeController.isIncomingReadyFor(incomingKey)
        if (positionMs >= triggerPositionMs || (adaptivePair?.adaptiveReady == true &&
            pickupLead >= msUntilLeadTarget && readySong != null && analyzed != null &&
            analyzed.source == readySong.source && analyzed.stableKey == readySong.stableKey &&
            analyzed.remoteStreamUrl == readySong.remoteStreamUrl)) {
            if (readySong != null && incomingKey != null) {
                val started = audioFadeController.beginOverlapCrossfade(
                    key = incomingKey,
                    outgoing = p,
                    overlapMs = effectiveOverlapMs,
                    adaptive = adaptivePair != null,
                    headroom = adaptivePair?.pickup?.overlapGain?.takeIf {
                        analyzed != null && analyzed.stableKey == readySong.stableKey &&
                            analyzed.source == readySong.source && analyzed.remoteStreamUrl == readySong.remoteStreamUrl &&
                            p.playbackParameters.speed == 1f
                    },
                    promoteIncoming = promote@{ incoming, incomingRenderer ->
                        // Confirm OS AudioFocus BEFORE advancing shuffle cursor or mutating queue state.
                        if (!sharedAudioFocus.acquireFocus()) {
                            Log.w(TAG, "Online crossfade promotion aborted: AudioFocus unavailable")
                            return@promote false
                        }
                        val committedNext = if (_playMode.value == PlayMode.SHUFFLE) {
                            onlineShuffleNavigator.next(queueSongs.size, lazyIndex)
                        } else {
                            nextIndex
                        }
                        if (committedNext !in queueSongs.indices || committedNext != nextIndex) {
                            return@promote false
                        }
                        listeningIntent(ListeningEndReason.FINISHED)
                        val committedUid = queueItemUids.getOrNull(committedNext)
                        advanceLazyOnlineQueueRequest(preserveNeteaseKey = readySong.stableKey, pendingAutoplay = true)
                        lazyOnlineQueueIndex = committedNext
                        maybeExtendPersonalFmQueue(committedNext)
                        queueSongs[committedNext] = readySong
                        markQueueUrlResolved(committedUid, readySong)
                        _queue.value = queueSongs.toList()
                        _currentSong.value = readySong
                        prefetchNavigationRevision.value++
                        _positionMs.value = 0L
                        _durationMs.value = incoming.duration.coerceAtLeast(readySong.durationMs).coerceAtLeast(0L)
                        resetPerTrackRecoveryStateOnPromotion()
                        crossfadeAdvancingTrack = true
                        syncCrossfadeForegroundHold()
                        val promotedOk = try {
                            promoteCrossfadeIncomingDeck(p, incoming, incomingRenderer, startImmediately = true)
                        } finally {
                            crossfadeAdvancingTrack = false
                            _onlineTransitionPending.value = false
                            miniReplacementRequest = null
                            syncCrossfadeForegroundHold()
                        }
                        if (!promotedOk) return@promote false
                        fusionPorts[incoming]?.pickupSync = triggerPositionMs - positionMs
                        _isPlaying.value = incoming.isPlaying || incoming.playWhenReady
                        publishMiniPlayPause(incoming)
                        val nextItem = incoming.currentMediaItem
                        spectrumProcessor.setMediaIdentity(
                            nextItem?.mediaId.orEmpty(),
                            nextItem?.localConfiguration?.uri?.toString().orEmpty(),
                        )
                        startPlaybackService()
                        persistCurrentQueue(0L)
                        prefetchOnlineQueueAround(committedNext)
                        true
                    },
                    onOverlapFinished = { applyAudioDecoderPolicy(forceReapply = false) },
                )
                if (started) return null
            }
            audioFadeController.updateFallbackOutroEnvelope(p, positionMs, durationMs, eligibleForCrossfade = true)
            return AUDIO_FADE_OUTRO_TICK_MS
        }
    } else if (positionMs >= triggerPositionMs) {
        audioFadeController.updateFallbackOutroEnvelope(p, positionMs, durationMs, eligibleForCrossfade = true)
        return AUDIO_FADE_OUTRO_TICK_MS
    }

    val msUntilEffectiveTrigger = (triggerPositionMs - positionMs).coerceAtLeast(0L)
    return when {
        adaptivePair?.pickup != null && msUntilEffectiveTrigger <= 1_450L -> 10L
        msUntilEffectiveTrigger <= 500L -> 16L
        msUntilEffectiveTrigger <= 1_600L -> AUDIO_FADE_OUTRO_TICK_MS
        else -> 100L
    }
}

internal fun PlayerController.resetPerTrackRecoveryStateOnPromotion() {
    playbackFailureNotices.clear()
    fusionFailedPairKey = null
    onlineRefreshAttemptKey = null
    onlineRefreshAttemptCount = 0
    offloadFallbackSongKey = null
    softwareFallbackSongKey = null
    pendingResumeSeekTarget = null
    pendingResumeSeekIssued = false
    pendingManualSeekHold = null
    stallWatchRecoveryAttempts = 0
    mediaFailureChain = null
    healthyPlaybackSince = 0L
    prematureEndRecoveryKey = null
    prematureEndRecoveryCount = 0
    resetStallWatchdog()
}
