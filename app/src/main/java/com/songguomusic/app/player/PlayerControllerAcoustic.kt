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


/** Acoustic DSP, PEQ, per-device auto-switching profiles, USB Bit-Perfect, Bluetooth codec telemetry, and decoder policy. */
internal suspend fun PlayerController.applyDeviceAcousticProfileImpl(profile: DeviceAcousticProfile) {
    programmaticProfileApplyMutex.withLock {
        val tuple = Triple(
            profile.eqConfig,
            profile.loudnessMode,
            profile.pureSpatialBypass,
        )
        pendingProgrammaticProfileTuples.addLast(tuple)
        applyingDeviceProfile = true
        try {
            val wrote = settingsRepository.applyDeviceAcousticProfile(profile)
            if (!wrote) {
                val idx = pendingProgrammaticProfileTuples.lastIndexOf(tuple)
                if (idx >= 0) pendingProgrammaticProfileTuples.removeAt(idx)
            }
        } catch (t: Throwable) {
            val idx = pendingProgrammaticProfileTuples.lastIndexOf(tuple)
            if (idx >= 0) pendingProgrammaticProfileTuples.removeAt(idx)
            throw t
        } finally {
            applyingDeviceProfile = false
        }
    }
}

private fun PlayerController.consumeProgrammaticProfileTuple(
    tuple: Triple<ParametricEqConfig, LoudnessNormalizationMode, Boolean>,
): Boolean {
    val idx = pendingProgrammaticProfileTuples.indexOf(tuple)
    if (idx < 0) return false
    repeat(idx + 1) {
        if (pendingProgrammaticProfileTuples.isNotEmpty()) pendingProgrammaticProfileTuples.removeFirst()
    }
    return true
}

internal fun PlayerController.observeAcousticSettings() {
    scope.launch {
        settingsRepository.deviceAutoProfileEnabled.collect { enabled ->
            val wasInitialized = deviceAutoProfileInitialized
            val prevEnabled = deviceAutoProfileEnabled
            deviceAutoProfileEnabled = enabled
            deviceAutoProfileInitialized = true
            val currentDevice = outputDeviceMonitor.activeDevice.value
            if (!wasInitialized || (!prevEnabled && enabled)) {
                lastAppliedDeviceProfileKey = currentDevice.profileKey
                if (enabled) {
                    val profiles = runCatching { settingsRepository.deviceAcousticProfiles.first() }.getOrDefault(emptyMap())
                    val savedForActive = profiles[currentDevice.profileKey]
                    if (savedForActive != null) {
                        val currentSettings = runCatching { settingsRepository.audiophileAudioSettings.first() }.getOrNull()
                        val savedTuple = Triple(
                            savedForActive.eqConfig,
                            savedForActive.loudnessMode,
                            savedForActive.pureSpatialBypass,
                        )
                        val curTuple = currentSettings?.let {
                            Triple(it.eqConfig, it.loudnessNormalization, it.pureSpatialBypassEnabled)
                        }
                        if (curTuple != savedTuple) {
                            applyDeviceAcousticProfileImpl(savedForActive)
                        }
                    }
                }
            }
        }
    }
    scope.launch {
        var initialized = false
        settingsRepository.audiophileAudioSettings.collect { updated ->
            val previous = audiophileSettings
            audiophileSettings = updated
            usbBitPerfect.setEnabled(updated.usbBitPerfectEnabled, updated.pureSpatialBypassEnabled)
            val currentTuple = Triple(updated.eqConfig, updated.loudnessNormalization, updated.pureSpatialBypassEnabled)
            if (!initialized) {
                initialized = true
                consumeProgrammaticProfileTuple(currentTuple)
                if (lastAppliedDeviceProfileKey == null) {
                    lastAppliedDeviceProfileKey = outputDeviceMonitor.activeDevice.value.profileKey
                }
                return@collect
            }
            val active = playerInstance
            if (active != null && previous.pureSpatialBypassEnabled != updated.pureSpatialBypassEnabled) {
                active.setAudioAttributes(buildMusicAudioAttributes(updated.pureSpatialBypassEnabled), false)
                refreshRealStreamInfoSummary()
            }
            val dspChanged = previous.eqConfig != updated.eqConfig ||
                previous.loudnessNormalization != updated.loudnessNormalization ||
                previous.usbBitPerfectEnabled != updated.usbBitPerfectEnabled
            if (dspChanged) {
                applyAudioDecoderPolicy(forceReapply = previous.usbBitPerfectEnabled != updated.usbBitPerfectEnabled)
                refreshRealStreamInfoSummary()
            }
            val fromProgrammaticApply = consumeProgrammaticProfileTuple(currentTuple)
            val profileTuned = previous.eqConfig != updated.eqConfig ||
                previous.loudnessNormalization != updated.loudnessNormalization ||
                previous.pureSpatialBypassEnabled != updated.pureSpatialBypassEnabled
            if (profileTuned && deviceAutoProfileInitialized && deviceAutoProfileEnabled &&
                !applyingDeviceProfile && !fromProgrammaticApply
            ) {
                val device = outputDeviceMonitor.activeDevice.value
                lastAppliedDeviceProfileKey = device.profileKey
                runCatching {
                    settingsRepository.saveDeviceAcousticProfile(
                        DeviceAcousticProfile.capture(device, updated),
                    )
                }
            }
            if (active != null && previous.highPrecisionFloatOutput != updated.highPrecisionFloatOutput) {
                recreatePrimaryDeckForPrecisionChange(active)
            }
        }
    }
    scope.launch {
        outputDeviceMonitor.activeDevice.collect { device ->
            refreshRealStreamInfoSummary()
            val prevKey = lastAppliedDeviceProfileKey
            if (prevKey == null) {
                lastAppliedDeviceProfileKey = device.profileKey
                return@collect
            }
            if (device.profileKey == prevKey) return@collect
            lastAppliedDeviceProfileKey = device.profileKey
            if (!deviceAutoProfileInitialized || !deviceAutoProfileEnabled) return@collect
            val profiles = runCatching { settingsRepository.deviceAcousticProfiles.first() }.getOrDefault(emptyMap())
            val savedForNew = profiles[device.profileKey]
            val hadSavedPrev = prevKey in profiles
            if (savedForNew != null) {
                applyDeviceAcousticProfileImpl(savedForNew)
            } else if (hadSavedPrev) {
                // Leave the previous device's custom EQ/AutoEQ cleanly behind when plugging a fresh unconfigured device.
                val neutral = DeviceAcousticProfile(
                    profileKey = device.profileKey,
                    displayName = device.displayName,
                    categoryCode = device.category.code,
                    eqSerialized = ParametricEqConfig().serialize(),
                    loudnessStored = LoudnessNormalizationMode.OFF.storedValue,
                    pureSpatialBypass = false,
                )
                applyDeviceAcousticProfileImpl(neutral)
            }
        }
    }
    scope.launch {
        usbBitPerfect.status.collect {
            refreshRealStreamInfoSummary()
        }
    }
    scope.launch {
        _currentSong
            .map { it?.stableKey }
            .distinctUntilChanged()
            .collect {
                syncRealStreamInfoFromDeck()
            }
    }
    scope.launch {
        settingsRepository.audioDecoderPreference.distinctUntilChanged().collect { pref ->
            val previous = cachedAudioDecoderPreference
            cachedAudioDecoderPreference = pref
            // Reapply on explicit user changes, and also when PlaybackService cold-started
            // the primary player with the temporary SYSTEM fallback before DataStore loaded.
            if (previous != null || pref != AudioDecoderPreference.SYSTEM) {
                applyAudioDecoderPolicy(forceReapply = true)
            }
        }
    }
    scope.launch {
        spectrumProcessor.observerActive.drop(1).collect {
            applyAudioDecoderPolicy(forceReapply = false)
        }
    }
}

internal fun PlayerController.syncRealStreamInfoFromDeck(
    player: ExoPlayer? = playerInstance,
    renderer: PreferredAudioRenderer? = activeAudioRenderer,
    song: Song? = _currentSong.value,
) {
    val songKey = song?.stableKey.orEmpty()
    val diag = renderer?.outputDiagnostics
    val inputFmt = diag?.lastInputFormat
    val sink = player?.let(dspSinks::get)
    val sinkFmt = sink?.lastConfiguredInputFormat
    val trackCfg = diag?.lastTrackConfig
    val prev = _realAudioStreamInfo.value?.takeIf { it.songKey == songKey && songKey.isNotEmpty() }

    val nonRawInputMime = inputFmt?.sampleMimeType?.takeUnless { it == androidx.media3.common.MimeTypes.AUDIO_RAW }
    val codecLabel = audioDecoderFormatLabel(nonRawInputMime)
        ?: renderer?.currentActiveDecoder?.formatLabel?.takeUnless { it == "PCM" && prev?.codecLabel != null }
        ?: prev?.codecLabel
        ?: audioDecoderFormatLabel(inputFmt?.sampleMimeType ?: sinkFmt?.sampleMimeType)

    val inputDepth = listOfNotNull(
        inputFmt?.pcmEncoding?.takeIf { it != C.ENCODING_INVALID && it != C.ENCODING_PCM_FLOAT }?.let(::pcmEncodingBitDepth),
        sinkFmt?.pcmEncoding?.takeIf { it != C.ENCODING_INVALID && it != C.ENCODING_PCM_FLOAT }?.let(::pcmEncodingBitDepth),
    ).firstOrNull { it > 0 } ?: prev?.inputBitDepth ?: 0

    val sampleRate = inputFmt?.sampleRate?.takeIf { it > 0 }
        ?: sinkFmt?.sampleRate?.takeIf { it > 0 }
        ?: trackCfg?.sampleRate?.takeIf { it > 0 }
        ?: prev?.inputSampleRateHz
        ?: 0

    val bitrate = when {
        (inputFmt?.bitrate ?: 0) > 0 -> inputFmt!!.bitrate
        (inputFmt?.averageBitrate ?: 0) > 0 -> inputFmt!!.averageBitrate
        (inputFmt?.peakBitrate ?: 0) > 0 -> inputFmt!!.peakBitrate
        else -> song?.platformData?.get(PLAYBACK_QUALITY_BITRATE_KEY)?.toIntOrNull()
            ?: song?.platformData?.get("local_bitrate_bps")?.toIntOrNull()
            ?: prev?.inputBitrateBps
            ?: 0
    }

    val channels = inputFmt?.channelCount?.takeIf { it > 0 }
        ?: sinkFmt?.channelCount?.takeIf { it > 0 }
        ?: prev?.channelCount
        ?: 0

    val outputEncoding = trackCfg?.encoding?.takeIf { it != C.ENCODING_INVALID }
        ?: sinkFmt?.pcmEncoding?.takeIf { it != C.ENCODING_INVALID }
        ?: prev?.outputEncoding
        ?: C.ENCODING_INVALID
    val outputRate = trackCfg?.sampleRate?.takeIf { it > 0 }
        ?: sinkFmt?.sampleRate?.takeIf { it > 0 }
        ?: prev?.outputSampleRateHz
        ?: 0
    val outputOffload = trackCfg?.offload ?: prev?.outputOffload ?: false

    val usb = usbBitPerfect.status.value
    val outputDevice = outputDeviceMonitor.activeDevice.value
    val settings = audiophileSettings
    val next = RealAudioStreamInfo(
        songKey = songKey,
        codecLabel = codecLabel,
        mimeType = nonRawInputMime ?: inputFmt?.sampleMimeType ?: prev?.mimeType,
        inputSampleRateHz = sampleRate,
        inputBitDepth = inputDepth,
        inputBitrateBps = bitrate,
        channelCount = channels,
        outputEncoding = outputEncoding,
        outputSampleRateHz = outputRate,
        outputOffload = outputOffload,
        usbBitPerfectActive = settings.usbBitPerfectEnabled && usb.bitPerfectActive,
        usbDeviceName = usb.deviceName,
        pureSpatialBypass = settings.pureSpatialBypassEnabled,
        dspSummary = sink?.activeDspSummary(),
        replayGainAppliedDb = sink?.currentReplayGainDb(),
        outputDeviceName = outputDevice.displayName,
        outputDeviceCategory = outputDevice.category,
        bluetoothCodec = outputDevice.bluetoothCodec,
        actualAudioSourceLabel = song?.actualAudioSourceLabel?.takeIf { song.isUsingAlternateAudioSource },
    )
    if (next.hasVerifiedStream) {
        _realAudioStreamInfo.value = next
    }
}

internal fun PlayerController.refreshRealStreamInfoSummary() {
    syncRealStreamInfoFromDeck()
}

internal fun PlayerController.requiresPcmForAudiophileDsp(): Boolean {
    val s = audiophileSettings
    return s.eqConfig.hasNonZeroGain ||
        s.loudnessNormalization != LoudnessNormalizationMode.OFF ||
        s.usbBitPerfectEnabled
}

// Lock-free volatile read on Media3's playback thread and main thread; never block the
// main Looper waiting on DataStore initialization during cold-start PlaybackService creation.
internal fun PlayerController.decoderPreferenceForPlayback(): AudioDecoderPreference {
    val currentKey = _currentSong.value?.stableKey
    if (currentKey != null && softwareFallbackSongKey == currentKey) {
        return AudioDecoderPreference.SOFTWARE
    }
    return cachedAudioDecoderPreference
        ?: audioDecoderPreference.value?.also { cachedAudioDecoderPreference = it }
        ?: AudioDecoderPreference.SYSTEM
}

internal fun PlayerController.applyAudioDecoderPolicy(forceReapply: Boolean, itemBoundary: Boolean = false) {
    val activePlayer = playerInstance ?: return
    val pref = decoderPreferenceForPlayback()
    val currentKey = _currentSong.value?.stableKey
    val wantOffload = shouldUseAudioOffload(
        pref,
        Build.VERSION.SDK_INT,
        spectrumProcessor.hasActiveObserver,
        overlapActive = audioFadeController.isOverlapCrossfadeActive || crossfadeAdvancingTrack,
        offloadBlockedForItem = (currentKey != null && offloadFallbackSongKey == currentKey) ||
            audioFadeController.transitionMode == AudioTransitionMode.SMART ||
            requiresPcmForAudiophileDsp(),
    )
    val wantOffloadMode = if (wantOffload) {
        androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
    } else {
        androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
    }
    val currentOffloadMode = activePlayer.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode
    val offloadChanged = currentOffloadMode != wantOffloadMode
    // A passive change is allowed to require PCM immediately, but not to move a live
    // stream back onto another AudioTrack. Recheck on pause / next item of this deck.
    val defer = !itemBoundary && deferAudioOffloadEnable(
        enabling = offloadChanged && wantOffload, explicitChoice = forceReapply,
        playWhenReady = activePlayer.playWhenReady, state = activePlayer.playbackState,
    )
    activeAudioRenderer?.offloadDeferred = defer
    if (defer) return
    if (offloadChanged) {
        activePlayer.trackSelectionParameters = activePlayer.trackSelectionParameters
            .buildUpon()
            .setAudioOffloadPreferences(buildAudioOffloadPreferences(wantOffload))
            .build()
    }
    if (forceReapply) {
        activeAudioRenderer?.let { renderer ->
            activePlayer.createMessage(renderer)
                .setType(PreferredAudioRenderer.MSG_REAPPLY_DECODER)
                .send()
        }
    }
    if (forceReapply && (!offloadChanged || !activePlayer.isPlaying) &&
        activePlayer.currentMediaItem != null &&
        activePlayer.playbackState in setOf(Player.STATE_READY, Player.STATE_BUFFERING)
    ) {
        val pos = activePlayer.currentPosition.coerceAtLeast(0L)
        decoderReconfigMutationDepth++
        try {
            activePlayer.seekTo(pos)
        } finally {
            decoderReconfigMutationDepth--
        }
    }
}

internal fun PlayerController.recreatePrimaryDeckForPrecisionChange(oldPlayer: ExoPlayer) {
    if (playerInstance !== oldPlayer) return
    val itemCount = oldPlayer.mediaItemCount
    if (itemCount <= 0) return
    val wasPlaying = oldPlayer.playWhenReady && oldPlayer.playbackState != Player.STATE_ENDED
    val posMs = oldPlayer.currentPosition.coerceAtLeast(0L)
    val index = oldPlayer.currentMediaItemIndex.coerceIn(0, itemCount - 1)
    val items = List(itemCount) { oldPlayer.getMediaItemAt(it) }
    val shuffleEnabled = oldPlayer.shuffleModeEnabled
    val repeatMode = oldPlayer.repeatMode
    val shuffleOrder = captureShuffleOrder(oldPlayer)
    audioFadeController.cancelAll(oldPlayer, restoreVolume = true)
    cancelFusion(realign = false)
    val bundle = runCatching { buildDeckPlayer(attachAsPrimary = false) }.getOrNull() ?: return
    decoderReconfigMutationDepth++
    try {
        bundle.player.setMediaItems(items, index, posMs)
        if (shuffleOrder != null) bundle.player.setShuffleOrder(shuffleOrder)
        bundle.player.shuffleModeEnabled = shuffleEnabled
        bundle.player.repeatMode = repeatMode
        bundle.player.prepare()
        var promoted = promoteCrossfadeIncomingDeck(
            outgoing = oldPlayer,
            incoming = bundle.player,
            incomingRenderer = bundle.renderer,
            startImmediately = wasPlaying,
        )
        if (!promoted && wasPlaying) {
            bundle.player.pause()
            promoted = promoteCrossfadeIncomingDeck(
                outgoing = oldPlayer,
                incoming = bundle.player,
                incomingRenderer = bundle.renderer,
                startImmediately = false,
            )
            if (promoted) {
                _isPlaying.value = false
            }
        }
        if (!promoted) {
            runCatching {
                bundle.player.stop()
                bundle.player.release()
            }
            return
        }
        if (!wasPlaying) bundle.player.pause()
        runCatching {
            oldPlayer.stop()
            oldPlayer.release()
        }
    } finally {
        decoderReconfigMutationDepth--
    }
}

internal fun PlayerController.tryRecoverDecoderOrAudioSinkError(
    p: ExoPlayer,
    song: Song?,
    error: PlaybackException,
): Boolean {
    val songKey = song?.stableKey ?: return false
    val isAudioSinkError = error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
    val isCodecError = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
    if (!isAudioSinkError && !isCodecError) return false
    val canTryOffloadFallback = offloadFallbackSongKey != songKey
    val canTrySwFallback = isCodecError && softwareFallbackSongKey != songKey
    if (!canTryOffloadFallback && !canTrySwFallback) return false

    offloadFallbackSongKey = songKey
    if (isCodecError) softwareFallbackSongKey = songKey
    val resumeAt = maxOf(p.currentPosition, _positionMs.value).coerceAtLeast(0L)
    val shouldResume = p.playWhenReady && !suppressPendingAutoplay
    Log.w(TAG, "Recovering from ${error.errorCodeName} via offloadDisabled=true swFallback=$isCodecError at ${resumeAt}ms")
    val hadHold = _onlineTransitionPending.value
    if (shouldResume) _onlineTransitionPending.value = true
    try {
        applyAudioDecoderPolicy(forceReapply = isCodecError)
        preservedTransitionPositionMs = songKey to resumeAt
        p.seekTo(p.currentMediaItemIndex.coerceAtLeast(0), resumeAt)
        p.prepare()
        if (shouldResume && startOrResumePlayer(p, prepareIfIdle = false)) {
            startPlaybackService()
        }
    } finally {
        if (shouldResume && !hadHold) _onlineTransitionPending.value = false
    }
    return true
}
