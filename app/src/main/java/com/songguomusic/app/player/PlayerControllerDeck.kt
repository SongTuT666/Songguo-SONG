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


/** ExoPlayer deck construction, Media3 Player.Listener callbacks, wake-mode, interruption handler, and shuffle capture. */
internal fun PlayerController.recordPauseDiagnostic(reason: String, target: Player? = playerInstance) {
    lastPauseReason = reason
    lastPauseEventElapsedMs = SystemClock.elapsedRealtime()
    Log.i(
        TAG,
        "pauseEvent reason=$reason state=${target?.playbackState} pwr=${target?.playWhenReady} " +
            "playing=${target?.isPlaying} focus=[${sharedAudioFocus.describeState()}]",
    )
}

internal fun PlayerController.startOrResumePlayer(
    p: ExoPlayer,
    prepareIfIdle: Boolean = true,
    forceFocusRequest: Boolean = false,
): Boolean {
    if (!sharedAudioFocus.acquireFocus(forceRequest = forceFocusRequest)) {
        Log.w(TAG, "AudioFocus request denied or delayed; leaving player paused")
        if (p.playWhenReady) {
            internalFocusPauseDepth++
            try {
                p.pause()
            } finally {
                internalFocusPauseDepth--
            }
        }
        if (playerInstance === p) {
            _isPlaying.value = false
            publishMiniPlayPause(p)
        }
        return false
    }
    if (prepareIfIdle && p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) {
        p.prepare()
    }
    if (p.playWhenReady &&
        p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
    ) {
        internalFocusToggleDepth++
        try {
            p.pause()
        } finally {
            internalFocusToggleDepth--
        }
    }
    p.play()
    return true
}

internal fun PlayerController.updatePlaybackWakeMode(mode: Int) {
    val active = playerInstance ?: return
    if (playbackWakeMode == mode) return
    active.setWakeMode(mode)
    playbackWakeMode = mode
}

internal fun PlayerController.attachInterruptionHandler(p: ExoPlayer) {
    interruptionHandler?.release()
    interruptionHandler = PlaybackInterruptionHandler(
        context = context,
        player = p,
        scope = scope,
        initialSettings = interruptionSettings,
        onPendingChanged = { _interruptionResumePending.value = it },
        onFocusInterrupted = {
            if (playerInstance === p && audioFadeController.isOverlapCrossfadeActive) {
                audioFadeController.cancelAll(p, restoreVolume = true)
            }
        },
        shouldIgnoreFocusLoss = {
            shouldIgnoreAudioFocusLoss(
                audioFadeController.isFadingOutToPause,
                suppressPendingAutoplay,
                pausedByAudioFocusLoss,
            )
        },
        isRecoveryInFlight = { _onlineTransitionPending.value || emptyTimelineResumeJob?.isActive == true },
        isDelayedFocusPending = { sharedAudioFocus.isTransientlyPaused },
        currentTrackKey = { _currentSong.value?.stableKey },
        onAutoResumeDisarmed = {
            if (playerInstance === p) {
                pausedByAudioFocusLoss = false
                suppressPendingAutoplay = true
                sharedAudioFocus.abandonFocus()
            }
        },
    ) {
        if (playerInstance === p) {
            resumePlaybackFromInterruption(p)
        }
    }
}

internal fun PlayerController.buildDeckPlayer(attachAsPrimary: Boolean): PlaybackDeckBundle {
    val fusionPort = FusionPort()
    val deckPlayerRef = java.util.concurrent.atomic.AtomicReference<ExoPlayer?>(null)
    var deckRendererRef: PreferredAudioRenderer? = null
    var pendingBuiltDspSink: AudiophileDspAudioSink? = null
    val isPrimaryDeck = {
        val deck = deckPlayerRef.get()
        deck != null && playerInstance === deck
    }

    // Audio-only RenderersFactory: avoids pulling Media3's Video, Text/Subtitle, CameraMotion
    // and Image renderers into DEX while keeping full PCM/Offload/Fusion audio + ID3/ICY metadata.
    val renderersFactory = RenderersFactory {
            eventHandler,
            _,
            audioRendererEventListener,
            _,
            metadataRendererOutput,
        ->
        // Balanced PCM AudioTrack sizing (4x min, 250–500 ms) keeps Android 12+ seek/resume
        // start latency low while preventing screen-off CPU throttling underruns & write errors.
        val audioOutput = AudioTrackAudioOutputProvider.Builder(context)
            .setAudioTrackBufferSizeProvider(
                DefaultAudioTrackBufferSizeProvider.Builder()
                    .setPcmBufferMultiplicationFactor(4)
                    .setMinPcmBufferDurationUs(250_000)
                    .setMaxPcmBufferDurationUs(500_000)
                    .build(),
            )
            .build()
        val defaultSink = DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(audioOutput)
            .setAudioProcessorChain(DefaultAudioSink.DefaultAudioProcessorChain())
            .setEnableFloatOutput(audiophileSettings.highPrecisionFloatOutput)
            .build()
        val visual = VisualClockAudioSink(
            defaultSink,
            spectrumProcessor,
            isActiveDeck = isPrimaryDeck,
        )
        var dspSinkRef: AudiophileDspAudioSink? = null
        val dspSink = AudiophileDspAudioSink(
            delegate = visual,
            spectrum = spectrumProcessor,
            usbBitPerfect = usbBitPerfect,
            settingsProvider = { audiophileSettings },
            isActiveDeck = isPrimaryDeck,
            onInputConfigured = { _, _ ->
                if (isPrimaryDeck()) {
                    syncRealStreamInfoFromDeck(deckPlayerRef.get(), deckRendererRef)
                }
            },
        )
        dspSinkRef = dspSink
        val audioSink = FusionAudioSink(dspSink, fusionPort)
        val audioRenderer = PreferredAudioRenderer(
            context = context,
            adapterFactory = DefaultMediaCodecAdapterFactory(context),
            platformSelector = MediaCodecSelector.DEFAULT,
            eventHandler = eventHandler,
            events = audioRendererEventListener,
            sink = audioSink,
            preference = { decoderPreferenceForPlayback() },
            highPrecisionClockActive = { fusionPort.mixing || (isPrimaryDeck() && spectrumProcessor.hasActiveObserver) },
            lyricsPrecisionClockActive = { isPrimaryDeck() && wordTimedLyricsClockObservers.get() > 0 },
            onAudioInputFormat = { _ ->
                if (isPrimaryDeck()) {
                    syncRealStreamInfoFromDeck(deckPlayerRef.get(), deckRendererRef)
                }
            },
            onAudioTrackConfigured = { _ ->
                if (isPrimaryDeck()) {
                    syncRealStreamInfoFromDeck(deckPlayerRef.get(), deckRendererRef)
                }
            },
        ) { active ->
            if (activeAudioRenderer === deckRendererRef) {
                _activeAudioDecoder.value = active
                syncRealStreamInfoFromDeck(deckPlayerRef.get(), deckRendererRef)
            }
        }
        deckRendererRef = audioRenderer
        if (attachAsPrimary) activeAudioRenderer = audioRenderer
        arrayOf<Renderer>(
            audioRenderer,
            MetadataRenderer(metadataRendererOutput, eventHandler.looper),
        ).also {
            deckPlayerRef.get()?.let { p -> dspSinks[p] = dspSink }
            pendingBuiltDspSink = dspSink
        }
    }

    // Fast-seek LoadControl:
    // - 90 s RAM back-buffer makes backward drags instant (0 ms, zero HTTP Range request).
    // - 90 s forward buffer + 48 MB target cap fits full 90 s of 96 kHz Hi-Res FLAC in RAM
    //   and writes through to SimpleCache on disk for instant forward/revisit seeking.
    // - 1000 ms initial (>= 2x AudioTrack's 480 ms Hi-Res ring buffer) / 2500 ms after rebuffer
    //   prevents instant AudioTrack underruns & rebuffer-stutter loops after cold mid-track seeks,
    //   while adding <5 ms on local or disk-cached files.
    val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            /* minBufferMs = */ 15_000,
            /* maxBufferMs = */ 90_000,
            /* bufferForPlaybackMs = */ PLAYBACK_BUFFER_FOR_PLAYBACK_MS,
            /* bufferForPlaybackAfterRebufferMs = */ PLAYBACK_BUFFER_AFTER_REBUFFER_MS,
        )
        .setBackBuffer(
            /* backBufferDurationMs = */ 90_000,
            /* retainBackBufferFromKeyframe = */ true,
        )
        .setTargetBufferBytes(48 * 1024 * 1024)
        .build()

    val created = ExoPlayer.Builder(context, renderersFactory)
        .setMediaSourceFactory(playbackMediaSourceFactory(context, httpClients))
        .setLoadControl(FusionLoadControl(loadControl,fusionPort))
        .setSeekParameters(SeekParameters.CLOSEST_SYNC)
        // Keep Media3's standard stable playback loop instead of experimental dynamic
        // scheduling (which can trigger background offload/drain stalls on OEM kernels).
        // Until the actual timeline is known, retain the Wi-Fi policy for online playback.
        .setWakeMode(C.WAKE_MODE_NETWORK)
        // SharedAudioFocusManager owns one continuous OS AudioFocus grant across primary and
        // outgoing A/B decks, so per-deck ExoPlayer focus management stays disabled.
        .setAudioAttributes(
            buildMusicAudioAttributes(audiophileSettings.pureSpatialBypassEnabled),
            /* handleAudioFocus = */ false,
        )
        .setHandleAudioBecomingNoisy(attachAsPrimary)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        .build()
        .also { p ->
            deckPlayerRef.set(p)
            fusionPorts[p] = fusionPort
            pendingBuiltDspSink?.let { dspSinks[p] = it; pendingBuiltDspSink = null }
            deckRendererRef?.let { p.addAnalyticsListener(it.outputDiagnostics) }
            val initialOffload = attachAsPrimary &&
                audioFadeController.transitionMode != AudioTransitionMode.SMART &&
                !requiresPcmForAudiophileDsp() &&
                shouldUseAudioOffload(
                    decoderPreferenceForPlayback(),
                    Build.VERSION.SDK_INT,
                    spectrumProcessor.hasActiveObserver,
                )
            p.trackSelectionParameters = p.trackSelectionParameters
                .buildUpon()
                .setAudioOffloadPreferences(buildAudioOffloadPreferences(initialOffload))
                .build()
            // Controller may outlive a released service/player instance. Rebuilt Media3 state
            // must therefore inherit the remembered logical mode instead of reverting to loop.
            p.shuffleModeEnabled = _playMode.value == PlayMode.SHUFFLE
            p.repeatMode = when {
                _playMode.value == PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
                lazyOnlineQueueIndex != null -> Player.REPEAT_MODE_OFF
                else -> Player.REPEAT_MODE_ALL
            }
            p.addListener(createDeckPlayerListener(p))
            if (attachAsPrimary) {
                attachInterruptionHandler(p)
            }
        }
    return PlaybackDeckBundle(
        player = created,
        renderer = checkNotNull(deckRendererRef) { "PreferredAudioRenderer was not created" },
    )
}

internal fun PlayerController.createDeckPlayerListener(p: ExoPlayer): Player.Listener = object : Player.Listener {
    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (playerInstance !== p) return
        cachedActiveMediaId = p.currentMediaItem?.mediaId
        val localOnly = usesOnlyLocalPlaybackWakeSources(
            p.mediaItemCount, lazyOnlineQueue = lazyOnlineQueueIndex != null,
        ) { index ->
            val item = p.getMediaItemAt(index)
            val uri = item.localConfiguration?.uri
            isLocalMediaStoreWakeItem(item.mediaId, uri?.scheme, uri?.authority, uri?.path)
        }
        // Both modes keep Media3's CPU wake lock. Only proven local queues can release Wi-Fi.
        updatePlaybackWakeMode(if (localOnly) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (playerInstance !== p) return
        if (qualityMediaItemMutationDepth > 0) return
        publishMiniPlayPause(p)
        if (events.containsAny(
                Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_PLAYER_ERROR,
            )) prefetchNavigationRevision.value++
        publishRecoveryReadyProgress(p)
        // UI may retain a playing intent through buffering. Only native evidence
        // from this completed callback batch can extend the listening ledger.
        submitListening()
        listeningSemanticPending = false
        startDeferredOnlineQueuePrefetch(p)
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (playerInstance !== p) return
        if (decoderReconfigMutationDepth > 0 || qualityMediaItemMutationDepth > 0 || crossfadeAdvancingTrack) return
        if (reason in setOf(
                Player.DISCONTINUITY_REASON_SEEK,
                Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT,
                Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            )
        ) {
            lyricClockSeekRevision++
        }
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            val pair = fusionPair
            val same = pair != null && pair.player === p && ownsFusion(pair) &&
                oldPosition.mediaItemIndex == newPosition.mediaItemIndex &&
                oldPosition.mediaItem?.mediaId == newPosition.mediaItem?.mediaId
            // A local or warm-buffered seek within A can keep its initial planning pass or an
            // unconsumed enterable bridge. For cold online seeks, yield in-flight Fusion HTTP
            // bursts immediately so ExoPlayer gets 100% CDN bandwidth and re-arms once buffered.
            val yieldOnlinePlanning = pair != null && shouldYieldOnlineFusionOnSeek(
                onlineFusion = pair.online,
                fusionState = pair.port.state,
                insideWarmBuffer = isTargetInsideWarmBuffer(
                    targetMs = newPosition.positionMs.coerceAtLeast(0L),
                    currentPositionMs = oldPosition.positionMs.coerceAtLeast(0L),
                    bufferedPositionMs = p.bufferedPosition.coerceAtLeast(0L),
                    durationMs = p.duration.coerceAtLeast(0L),
                ),
            )
            val keepPlanning = pair != null && pair.work?.isActive == true &&
                pair.port.state == "planning" && !yieldOnlinePlanning
            val keepArmed = pair?.port?.offered?.get()?.time?.canEnter(newPosition.positionMs * 1000L) == true
            if (!same || (!keepPlanning && !keepArmed)) {
                cancelFusion()
            }
        }
        // System MediaController seek commands can bypass the app seek button.
        if (listeningSemanticPending || reason !in setOf(Player.DISCONTINUITY_REASON_SEEK, Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)) return
        emptyTimelineRecoveryProgress = null
        historyPlaybackIntentEpoch++
        val before = (lastListeningState ?: captureListeningState()).copy(positionMs = oldPosition.positionMs.coerceAtLeast(0L))
        if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex) {
            listeningIntent(ListeningEndReason.REPLACED_INTENT, before)
        } else {
            listeningSemanticPending = true
            submitListening(captureListeningState(), listeningClock.now(), ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.SEEK, before))
        }
    }

    override fun onIsPlayingChanged(playing: Boolean) {
        if (playerInstance !== p) return
        if (qualityMediaItemMutationDepth > 0) return
        if (playing) {
            lastPausedAtElapsedMs = 0L
            resetStallWatchdog()
            stallWatchRecoveryAttempts = 0
            if (p.currentMediaItem?.mediaId == _currentSong.value?.stableKey) {
                playbackFailureNotices.clear()
            }
            // 也覆盖锁屏/蓝牙等直接经 MediaSession 发起的显式恢复播放。
            suppressPendingAutoplay = false
            pausedByAudioFocusLoss = false
            _currentSong.value?.takeIf { it.source == MusicSource.PLUGIN }?.let { song ->
                val item = "${queueItemUids.getOrNull(currentQueueIndex())}:${musicPlugins.accountScope(song.pluginId.orEmpty())}"
                if (lastPluginPlayedItem != item) {
                    lastPluginPlayedItem = item
                    scope.launch {
                        try { musicPlugins.played(song) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Playback remains owned by Media3. */ }
                    }
                }
            }
            _currentSong.value?.takeIf { it.source == MusicSource.QISHUI }?.let { song ->
                val item = "${queueItemUids.getOrNull(currentQueueIndex())}:${song.stableKey}"
                if (lastQishuiPlayedItem != item) {
                    lastQishuiPlayedItem = item
                    scope.launch {
                        try { platformAccounts.reportQishuiPlayed(song) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Playback remains owned by Media3. */ }
                    }
                }
            }
            audioFadeController.onPlaybackStarted(p)
            if (!audioFadeController.isFadingOutToPause) {
                _isPlaying.value = true
            }
            updateLivePlaybackBufferPressure(p)
            return
        }
        updateLivePlaybackBufferPressure(p)
        // 切歌/缓冲瞬间 isPlaying 会短暂跳为 false（状态离开 READY），
        // 若播放器仍处于"想播放"状态且未结束，忽略这次闪烁，
        // 避免播放按钮图标闪跳。
        val stillActive =
            p.playWhenReady && p.playbackState != Player.STATE_ENDED &&
                p.playbackState != Player.STATE_IDLE && p.mediaItemCount > 0 &&
                p.playerError == null &&
                p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        if (!stillActive) {
            _isPlaying.value = false
            if (!p.playWhenReady) recordPausedTimestamp()
            // Recording is sampled once in onEvents; save the paused session position.
            flushPendingStats(
                songStableKey = _currentSong.value?.stableKey,
                player = p,
            )
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY &&
            playerInstance !== p
        ) {
            // Headphone unplug on a fading outgoing deck while incoming URL is still resolving.
            pausePlaybackInternal(immediate = true)
            return
        }
        if (playerInstance !== p) return
        if (qualityMediaItemMutationDepth > 0 &&
            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) return
        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
            if (internalFocusToggleDepth == 0 && internalFocusPauseDepth == 0) {
                if (!playWhenReady && activeAudioRenderer?.offloadDeferred == true &&
                    !audioFadeController.isOverlapCrossfadeActive
                ) applyAudioDecoderPolicy(forceReapply = false)
                historyPlaybackIntentEpoch++
            }
        }
        if (!playWhenReady && reason in setOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) {
            audioFadeController.cancelAll(p, restoreVolume = true)
            queueAdvance?.cancel(wholeSelection = true)
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                pausedByAudioFocusLoss = false
                sharedAudioFocus.abandonFocus()
                recordPauseDiagnostic("audio_becoming_noisy", p)
            } else {
                recordPauseDiagnostic("player_audio_focus_loss", p)
            }
            // Old URL/quality work must not restart audio after an interruption.
            historyPlaybackIntentEpoch++
            suppressPendingAutoplay = true
        }
        // Seeking/buffering can already have made isPlaying false. A later pause
        // then has no isPlaying callback, but must still save its final position.
        if (!playWhenReady && internalFocusToggleDepth == 0) flushPendingStats(_currentSong.value?.stableKey, p)
        if (
            !playWhenReady &&
            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
            _sleepTimerState.value.waitingForTrackEnd
        ) {
            completeSleepTimerStop(p)
        }
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        if (playerInstance !== p) return
        // A transient loss can suppress audio while playWhenReady stays true.
        // Preserve the interruption handler's resume policy and silence any outgoing deck.
        if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
            audioFadeController.cancelAll(p, restoreVolume = true)
            queueAdvance?.cancel(wholeSelection = true)
        }
    }

    override fun onMetadata(metadata: androidx.media3.common.Metadata) {
        if (playerInstance !== p) return
        parseReplayGainFromMetadata(metadata)?.let { rg ->
            dspSinks[p]?.updateReplayGain(rg)
            refreshRealStreamInfoSummary()
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (playerInstance !== p) return
        lyricClockSeekRevision++
        pendingManualSeekHold = null
        dspSinks[p]?.resetForNewTrack()
        if (qualityMediaItemMutationDepth == 0) {
            activeAudioRenderer?.outputDiagnostics?.reset()
            _realAudioStreamInfo.value = null
        }
        cachedActiveMediaId = mediaItem?.mediaId
        if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
            fusionFailedPairKey = null
        }
        if (mediaItem != null && activeAudioRenderer?.offloadDeferred == true &&
            !audioFadeController.isOverlapCrossfadeActive && qualityMediaItemMutationDepth == 0
        ) applyAudioDecoderPolicy(forceReapply = false, itemBoundary = true)
        if (!crossfadeAdvancingTrack &&
            reason in setOf(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
        ) {
            if (!listeningSemanticPending) {
                listeningIntent(ListeningEndReason.FINISHED, lastListeningState ?: captureListeningState())
            }
            if (p.playWhenReady && !_sleepTimerState.value.waitingForTrackEnd &&
                audioFadeController.shouldArmAutoTransitionFallbackFadeIn(p)
            ) {
                audioFadeController.armFadeIn(p, AUDIO_FADE_FALLBACK_INTRO_MS)
                if (p.isPlaying) audioFadeController.onPlaybackStarted(p)
            }
        }
        spectrumProcessor.setMediaIdentity(mediaItem?.mediaId.orEmpty(), mediaItem?.localConfiguration?.uri?.toString().orEmpty())
        if (qualityMediaItemMutationDepth > 0 &&
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
            mediaItem?.mediaId == _currentSong.value?.stableKey) return
        if (
            _sleepTimerState.value.waitingForTrackEnd &&
            reason in setOf(
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
            )
        ) {
            // 原生曲末暂停应在切歌前生效；这里覆盖同一帧到点/切歌的极窄竞态。
            p.pause()
            p.seekTo(0L)
            completeSleepTimerStop(p)
        }
        // Keep session persistence separate from cumulative event storage.
        flushPendingStats(
            songStableKey = _currentSong.value?.stableKey,
            player = p,
        )
        val fusionAdvanced = commitFusion(p, mediaItem, reason)
        updateCurrentSong()
        if (audioFadeController.transitionMode == AudioTransitionMode.SMART && !fusionAdvanced) {
            applyAudioDecoderPolicy(forceReapply = false, itemBoundary = true)
        }
        playbackFailureNotices.clear()
        if (onlineRefreshAttemptKey?.startsWith("${mediaItem?.mediaId}:") != true) {
            onlineRefreshAttemptKey = null
            onlineRefreshAttemptCount = 0
        }
        if (prematureEndRecoveryKey != mediaItem?.mediaId) {
            prematureEndRecoveryKey = null
            prematureEndRecoveryCount = 0
        }
        if (offloadFallbackSongKey != null && offloadFallbackSongKey != mediaItem?.mediaId) {
            offloadFallbackSongKey = null
        }
        if (softwareFallbackSongKey != null && softwareFallbackSongKey != mediaItem?.mediaId) {
            softwareFallbackSongKey = null
        }
        if (pendingResumeSeekTarget != null && pendingResumeSeekTarget?.first != mediaItem?.mediaId) {
            pendingResumeSeekTarget = null
            pendingResumeSeekIssued = false
        }
        val recoveredProgress = emptyTimelineRecoveryProgress?.transition(
            p, lazyOnlineQueueRequest, _currentSong.value?.stableKey, mediaItem?.mediaId,
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, p.duration,
        )
        if (recoveredProgress == null) emptyTimelineRecoveryProgress = null
        val preservedEntry = preservedTransitionPositionMs
        preservedTransitionPositionMs = null
        val preservedPos = preservedEntry?.takeIf { it.first == mediaItem?.mediaId }?.second
        val sameSongRecoveryPos = if (recoveredProgress == null && preservedPos == null &&
            mediaItem?.mediaId != null && mediaItem.mediaId == _currentSong.value?.stableKey &&
            (_onlineTransitionPending.value || emptyTimelineRecoveryProgress != null ||
                pendingResumeSeekTarget?.first == mediaItem.mediaId)
        ) {
            pendingResumeSeekTarget?.second ?: _positionMs.value
        } else null
        _positionMs.value = recoveredProgress?.positionMs ?: preservedPos ?: sameSongRecoveryPos ?: 0L
        val fallbackDuration = if (sameSongRecoveryPos != null || preservedPos != null) {
            _durationMs.value.takeIf { it > 0L }
                ?: _currentSong.value?.durationMs?.takeIf { it > 0L } ?: 0L
        } else {
            _currentSong.value?.durationMs?.takeIf { it > 0L } ?: 0L
        }
        _durationMs.value = recoveredProgress?.durationMs
            ?: p.duration.takeIf { it > 0L }
            ?: fallbackDuration
        if (lazyOnlineQueueIndex == null || fusionAdvanced) persistCurrentQueue(_positionMs.value)
        // 记录最近播放
        queueSongs.getOrNull(currentQueueIndex())?.let { song ->
            if (song.isLocal && song.stableKey == mediaItem?.mediaId) scope.launch {
                recentDao.upsert(
                    RecentPlayEntity(song.id, System.currentTimeMillis())
                )
            }
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playerInstance !== p) return
        if (qualityMediaItemMutationDepth > 0) return
        Log.d(TAG, "playbackState=$playbackState error=${p.playerError?.errorCodeName}")
        when (playbackState) {
            Player.STATE_BUFFERING -> {
                updateLivePlaybackBufferPressure(p)
                neighborAudioBufferCheck?.invoke()
                yieldOnlineFusionIfStarved(p)
            }
            Player.STATE_READY -> {
                updateLivePlaybackBufferPressure(p)
                if (p.currentMediaItem?.mediaId == _currentSong.value?.stableKey) {
                    playbackFailureNotices.clear()
                    // READY alone does not mean a retried CDN actually delivered playable audio.
                    healthyPlaybackSince = 0L
                }
                updateCurrentSong()
                val reseeked = enforcePendingResumeSeekOnReady(p)
                val readyDuration = p.duration.takeIf { it > 0L }
                    ?: _durationMs.value.takeIf { it > 0L }
                    ?: _currentSong.value?.durationMs?.takeIf { it > 0L }
                    ?: 0L
                if (reseeked) {
                    _durationMs.value = readyDuration
                } else if (!publishRecoveryReadyProgress(p)) {
                    _durationMs.value = readyDuration
                }
                _isPlaying.value = p.isPlaying && !audioFadeController.isFadingOutToPause
            }
            Player.STATE_ENDED -> {
                val currentSongSnapshot = _currentSong.value
                val endedPosMs = maxOf(p.currentPosition.coerceAtLeast(0L), _positionMs.value)
                val endedMediaDurationMs = p.duration.coerceAtLeast(0L)
                val priorPrematureCount = if (prematureEndRecoveryKey == currentSongSnapshot?.stableKey) {
                    prematureEndRecoveryCount
                } else {
                    0
                }
                if (currentSongSnapshot != null && isPrematureOnlineTrackEnd(
                        isLocal = currentSongSnapshot.isLocalOrOfflineCachedPlayback(),
                        isTrial = currentSongSnapshot.isTrial,
                        playWhenReady = p.playWhenReady,
                        suppressPendingAutoplay = suppressPendingAutoplay,
                        fadingOutToPause = audioFadeController.isFadingOutToPause,
                        sleepWaitingForTrackEnd = _sleepTimerState.value.waitingForTrackEnd,
                        mediaDurationMs = endedMediaDurationMs,
                        positionMs = endedPosMs,
                        recoveryAttempts = priorPrematureCount,
                    )
                ) {
                    prematureEndRecoveryKey = currentSongSnapshot.stableKey
                    prematureEndRecoveryCount = priorPrematureCount + 1
                    Log.w(
                        TAG,
                        "Premature online STATE_ENDED at ${endedPosMs}ms / ${endedMediaDurationMs}ms; refreshing stream (attempt=$prematureEndRecoveryCount)",
                    )
                    if (currentSongSnapshot.source == MusicSource.QQ) remoteMusicRepository.reportFailedPlaybackNode(currentSongSnapshot)
                    val notice = playbackFailureNotices.beginRecovery("音频流意外中断，正在续播...")
                    if (refreshExpiredOnlineUrl(p, notice, forceResume = true, overridePositionMs = endedPosMs)) {
                        return
                    }
                    playbackFailureNotices.finishRecovery(notice)
                }
                endListening(ListeningEndReason.FINISHED)
                if (_sleepTimerState.value.waitingForTrackEnd) {
                    // 在线懒队列只有一个 MediaItem，结束时先在这里截断自动续播。
                    completeSleepTimerStop(p)
                    sharedAudioFocus.abandonFocus()
                    return
                }
                val lazyIndex = lazyOnlineQueueIndex
                if (p.playWhenReady && !suppressPendingAutoplay &&
                    !audioFadeController.isFadingOutToPause && lazyIndex != null &&
                    _playMode.value != PlayMode.REPEAT_ONE &&
                    queueSongs.isNotEmpty()
                ) {
                    val fallbackFadeIn = if (audioFadeController.enabled && p.volume < 0.95f) {
                        AUDIO_FADE_FALLBACK_INTRO_MS
                    } else {
                        AUDIO_FADE_MANUAL_SWITCH_IN_MS
                    }
                    listeningIntent(ListeningEndReason.FINISHED)
                    if (shouldAwaitPersonalFmTail(lazyIndex)) {
                        advancePersonalFmAtTail(
                            currentIndex = lazyIndex,
                            fromAutoAdvance = true,
                            fadeInDurationMs = fallbackFadeIn,
                        )
                    } else {
                        val nextIndex = nextLazyQueueIndex(lazyIndex)
                        playLazyOnlineQueueAt(
                            nextIndex,
                            fadeInDurationMs = fallbackFadeIn,
                            fromAutoAdvance = true,
                        )
                    }
                } else if (p.playWhenReady && !suppressPendingAutoplay &&
                    !audioFadeController.isFadingOutToPause &&
                    _playMode.value == PlayMode.REPEAT_ONE &&
                    p.mediaItemCount > 0
                ) {
                    // Safety net if REPEAT_MODE_ONE ever reached STATE_ENDED.
                    listeningIntent(ListeningEndReason.FINISHED)
                    p.seekTo(0L)
                    startOrResumePlayer(p, prepareIfIdle = true)
                } else {
                    recordPauseDiagnostic("state_ended_stop", p)
                    suppressPendingAutoplay = true
                    pausedByAudioFocusLoss = false
                    if (p.playWhenReady) {
                        internalFocusPauseDepth++
                        try {
                            p.pause()
                        } finally {
                            internalFocusPauseDepth--
                        }
                    }
                    _isPlaying.value = false
                    sharedAudioFocus.abandonFocus()
                }
            }
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        if (playerInstance !== p) return
        val mediaId = p.currentMediaItem?.mediaId
        if (mediaId != null && mediaId != _currentSong.value?.stableKey) {
            updateCurrentSong()
        }
        if (mediaId != null && mediaId != _currentSong.value?.stableKey) return
        val failedFusionPair = fusionPair?.takeIf {
            it.player === p && it.appended != null && p.mediaItemCount == 2 && p.currentMediaItemIndex == 0
        }
        val hadAppendedFusion = failedFusionPair != null
        val failedTrackBCacheKey = if (hadAppendedFusion) {
            p.getMediaItemAt(1).localConfiguration?.customCacheKey
        } else null
        val resumePosBeforeCancel = maxOf(p.currentPosition, _positionMs.value).coerceAtLeast(0L)
        val bufferedAheadBeforeCancel = p.bufferedPosition - p.currentPosition
        val shouldResumeTrackA = p.playWhenReady && !suppressPendingAutoplay
        if (failedFusionPair != null) {
            fusionFailedPairKey = "${failedFusionPair.from}->${failedFusionPair.to}"
            queueUrlResolvedAtMs.remove(failedFusionPair.to)
            neighborAudioResolutions.remove(failedFusionPair.to)
            prewarmedOnlineUrls.remove(failedFusionPair.to)
            if (isAudioDiskCacheKey(failedTrackBCacheKey) && shouldEvictAudioCacheOnPlayerError(error)) {
                scope.launch { evictNeighborAudioCache(context, failedTrackBCacheKey!!) }
            }
        }
        cancelFusion()
        if (hadAppendedFusion &&
            error.errorCode in 2000..3999 &&
            resumePosBeforeCancel > 0L &&
            bufferedAheadBeforeCancel > 1_000L
        ) {
            Log.w(TAG, "Isolated pre-appended Fusion Track B preload error (${error.errorCodeName}); recovering Track A at ${resumePosBeforeCancel}ms")
            _positionMs.value = resumePosBeforeCancel
            p.seekTo(0, resumePosBeforeCancel)
            p.prepare()
            if (shouldResumeTrackA && startOrResumePlayer(p, prepareIfIdle = false)) {
                startPlaybackService()
            }
            return
        }
        emptyTimelineRecoveryProgress = null
        audioFadeController.cancelAll(p, restoreVolume = true)
        p.currentMediaItem?.localConfiguration?.customCacheKey?.let { key ->
            if (isAudioDiskCacheKey(key) && shouldEvictAudioCacheOnPlayerError(error)) {
                scope.launch { evictNeighborAudioCache(context, key) }
            }
        }
        // All providers can put a signed location in the exception.
        Log.e(TAG, "PlaybackException: ${error.errorCodeName}")
        val currentSongSnapshot = _currentSong.value
        // Recover once from hardware offload / AudioTrack / HW codec failures by
        // disabling offload (and forcing software decoder for codec errors) at the
        // exact current position instead of aborting playback.
        if (tryRecoverDecoderOrAudioSinkError(p, currentSongSnapshot, error)) {
            return
        }
        if (currentSongSnapshot?.isLocal == true) {
            handleLocalPlaybackError(p, currentSongSnapshot, error)
            return
        }
        val failure = when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                "播放地址暂时不可用，请重试或切换歌曲"
            else -> "播放暂时中断，请重试或切换歌曲"
        }
        val notice = playbackFailureNotices.beginRecovery(failure)
        _isPlaying.value = false
        if (currentSongSnapshot?.source == MusicSource.QQ && error.errorCode in 2000..2999) {
            remoteMusicRepository.reportFailedPlaybackNode(currentSongSnapshot)
        }
        if (!refreshExpiredOnlineUrl(p, notice)) {
            val status = generateSequence(error.cause) { it.cause }
                .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()?.responseCode
            if (skippableMediaFailure(error.errorCode, status) &&
                advanceAfterMediaFailure(p, currentQueueIndex(), p.playWhenReady)) return
            playbackFailureNotices.finishRecovery(notice)
            endListening(ListeningEndReason.PLAYBACK_ERROR)
            suppressPendingAutoplay = true
            pausedByAudioFocusLoss = false
            if (p.playWhenReady) {
                internalFocusPauseDepth++
                try {
                    p.pause()
                } finally {
                    internalFocusPauseDepth--
                }
            }
            sharedAudioFocus.abandonFocus()
        }
    }
}

internal fun PlayerController.captureShuffleOrder(source: ExoPlayer): androidx.media3.exoplayer.source.ShuffleOrder? {
    if (!source.shuffleModeEnabled) return null
    val timeline = source.currentTimeline
    val count = timeline.windowCount
    if (count <= 1) return null
    val order = IntArray(count)
    var filled = 0
    var idx = timeline.getFirstWindowIndex(true)
    while (idx != C.INDEX_UNSET && filled < count) {
        order[filled++] = idx
        idx = timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, true)
    }
    return if (filled == count) androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(order, 0L) else null
}
