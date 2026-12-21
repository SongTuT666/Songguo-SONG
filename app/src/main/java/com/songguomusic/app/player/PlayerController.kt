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
import com.songguomusic.app.network.SongHttpClients
import com.songguomusic.app.data.db.RecentDao
import com.songguomusic.app.data.db.RecentPlayEntity
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_BITRATE_KEY
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_CAP_KEY
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.defaultPlaybackQuality
import com.songguomusic.app.data.model.entitlementDeniedPlaybackQualities
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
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

/** 播放模式（网易云式三态）：列表循环 → 随机播放 → 单曲循环 */
enum class PlayMode { LIST_LOOP, SHUFFLE, REPEAT_ONE }

internal fun decodePlayMode(raw: String?): PlayMode =
    PlayMode.entries.firstOrNull { it.name == raw } ?: PlayMode.LIST_LOOP

internal fun nextPlayMode(current: PlayMode): PlayMode = when (current) {
    PlayMode.LIST_LOOP -> PlayMode.SHUFFLE
    PlayMode.SHUFFLE -> PlayMode.REPEAT_ONE
    PlayMode.REPEAT_ONE -> PlayMode.LIST_LOOP
}

data class SleepTimerState(
    val endEpochMs: Long? = null,
    val durationMinutes: Int? = null,
    val finishCurrentTrack: Boolean = false,
    val waitingForTrackEnd: Boolean = false,
) {
    val isActive: Boolean get() = endEpochMs != null || waitingForTrackEnd
}

internal data class PlaybackPrefetchNeighbors(
    val current: Song? = null,
    val previous: List<Song> = emptyList(),
    val next: List<Song> = emptyList(),
    val ready: Boolean = false,
    val audioScope: PlaybackNeighborAudioScope? = null,
)

internal data class PlaybackNeighborAudioScope(
    val currentItemUid: String,
    val revision: Long,
    val accountRevision: Long,
)

private class NeighborAudioResolution(
    val targetIdentity: String,
    val song: Song,
    val authority: String,
    val cacheKey: String,
    val completedAtMs: Long,
)

/**
 * 全局播放控制器：持有唯一的 ExoPlayer 实例，
 * 向 UI 暴露播放状态（当前歌曲 / 播放进度 / 队列 / 频谱）。
 */
@UnstableApi
internal class MutableLyricPlaybackClockSample(
    var positionMs: Long = 0L,
    var isActuallyPlaying: Boolean = false,
    var playbackSpeed: Float = 1f,
)

@Singleton
class PlayerController @Inject constructor(
    @ApplicationContext private val context: Context,
    val spectrumProcessor: SpectrumProcessor,
    private val recentDao: RecentDao,
    private val playbackSessionRepository: PlaybackSessionRepository,
    private val settingsRepository: SettingsRepository,
    private val listeningRecords: ListeningRecordRepository,
    private val neteaseAccounts: NeteaseAccountRepository,
    private val platformAccounts: PlatformAccountRepository,
    private val musicRepository: MusicRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val startupFavoriteRestorer: StartupFavoriteRestorer,
    private val httpClients: SongHttpClients,
    private val musicPlugins: MusicPluginRepository,
    private val lyricsRepository: dagger.Lazy<LyricsRepository>,
    private val platformDiscovery: dagger.Lazy<com.songguomusic.app.data.remote.PlatformDiscoveryRepository>,
    private val fluidLiveUpdates: dagger.Lazy<FluidLiveUpdateCoordinator>,
) {

    companion object {
        private const val TAG = "SongguoMusic"
        private const val NEIGHBOR_AUDIO_MAX_AGE_MS = 5 * 60_000L
        private const val NEIGHBOR_AUDIO_MAX_RESOLUTIONS = 12
        private const val NEIGHBOR_AUDIO_START_BUFFER_MS = 5_000L
        private const val NEIGHBOR_AUDIO_YIELD_BUFFER_MS = 2_500L
        private const val BACKGROUND_PLAYING_INTERVAL_MS = 4_500L
        private const val PROGRESS_PERSIST_INTERVAL_MS = 15_000L
        private const val BACKGROUND_PROGRESS_PERSIST_INTERVAL_MS = 60_000L
        private const val MAX_ONLINE_REFRESH_ATTEMPTS = 3
        private fun buildMusicAudioAttributes(pureSpatialBypass: Boolean): AudioAttributes =
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setSpatializationBehavior(
                    if (pureSpatialBypass) C.SPATIALIZATION_BEHAVIOR_NEVER
                    else C.SPATIALIZATION_BEHAVIOR_AUTO,
                )
                .build()
    }

    /** 服务销毁时会 release 并置空；下次访问时按需重建 */
    @Volatile
    private var playerInstance: ExoPlayer? = null
    @Volatile
    private var activeAudioRenderer: PreferredAudioRenderer? = null
    @Volatile
    private var offloadFallbackSongKey: String? = null
    @Volatile
    private var softwareFallbackSongKey: String? = null
    private var playbackWakeMode = C.WAKE_MODE_NETWORK
    private var internalFocusToggleDepth = 0
    private var internalFocusPauseDepth = 0
    private var onlineRefreshGeneration = 0L
    private var onlineRefreshHoldingForeground = false
    private var onlineRefreshAttemptCount = 0
    private var preservedTransitionPositionMs: Long? = null
    private var pendingSeekPositionMs: Long? = null
    private var pendingResumeSeekTarget: Pair<String, Long>? = null
    private var pendingResumeSeekIssued = false
    private var pendingManualSeekHold: Pair<Long, Long>? = null
    private var lastPausedAtElapsedMs: Long = 0L
    private var lastManualSeekAtElapsedMs: Long = 0L
    private var lastManualResumeAtElapsedMs: Long = 0L
    private val prewarmedOnlineUrls = HashMap<String, Pair<Song, Long>>()
    private var prewarmOnlineUrlKey: String? = null
    private var prewarmOnlineUrlJob: Job? = null
    private val cachedAudioAuthorityBySource = java.util.concurrent.ConcurrentHashMap<MusicSource, String>()
    private var stallWatchStartMs: Long = 0L
    private var stallWatchKey: String = ""
    private var stallWatchLastBufferedMs: Long = -1L
    private var stallWatchLastPositionMs: Long = -1L
    private var stallWatchPositionFrozenSinceMs: Long = 0L
    private var stallWatchRecoveryAttempts: Int = 0
    private var skipUnavailable = false
    // An audio item can resolve successfully and then fail before its first playable samples.
    // Retain the same visited occurrences through that hand-off, including mixed local/online queues.
    private var mediaFailureChain: UnavailableQueueAdvance? = null
    private var healthyPlaybackSince = 0L
    private var pausedByAudioFocusLoss = false
    private var prematureEndRecoveryKey: String? = null
    private var prematureEndRecoveryCount: Int = 0
    @Volatile private var lastPauseReason: String = "none"
    @Volatile private var lastPauseEventElapsedMs: Long = 0L
    internal var onPrimaryPlayerSwapped: ((ExoPlayer) -> Unit)? = null

    private fun recordPauseDiagnostic(reason: String, target: Player? = playerInstance) {
        lastPauseReason = reason
        lastPauseEventElapsedMs = SystemClock.elapsedRealtime()
        Log.i(
            TAG,
            "pauseEvent reason=$reason state=${target?.playbackState} pwr=${target?.playWhenReady} " +
                "playing=${target?.isPlaying} focus=[${sharedAudioFocus.describeState()}]",
        )
    }

    internal fun activePlayerOrNull(): ExoPlayer? = playerInstance

    val player: ExoPlayer
        get() = playerInstance ?: buildDeckPlayer(attachAsPrimary = true).let { bundle ->
            playerInstance = bundle.player
            cachedActiveMediaId = bundle.player.currentMediaItem?.mediaId
            activeAudioRenderer = bundle.renderer
            playbackWakeMode = C.WAKE_MODE_NETWORK
            wakePositionTicker()
            bundle.player
        }

    /**
     * Unified playback starter: guarantees OS AudioFocus continuity across track switches &
     * crossfades, calls `prepare()` if the deck is `STATE_IDLE`, and safely toggles out of
     * `TRANSIENT_AUDIO_FOCUS_LOSS` without triggering false pause/offload events.
     */
    private fun startOrResumePlayer(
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

    private fun updatePlaybackWakeMode(mode: Int) {
        val active = playerInstance ?: return
        if (playbackWakeMode == mode) return
        active.setWakeMode(mode)
        playbackWakeMode = mode
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _crossfadeForegroundHold = MutableStateFlow(false)
    internal val crossfadeForegroundHold = _crossfadeForegroundHold.asStateFlow()
    private val audioFadeController = PlaybackAudioFadeController(
        scope,
        onOverlapStateChanged = ::syncCrossfadeForegroundHold,
    )
    private val sharedAudioFocus = SharedAudioFocusManager(
        context = context,
        initialAllowConcurrent = false,
        onDuckScaleChanged = { scale ->
            audioFadeController.setExternalVolumeScale(scale, playerInstance)
        },
        onFocusLost = { transient ->
            val p = playerInstance ?: return@SharedAudioFocusManager
            // If user just initiated a 450ms pause fade-out when another app claims focus, cut our
            // fade-out tail immediately so we never bleed over the interrupting app (without arming
            // auto-resume since the user explicitly paused).
            if (audioFadeController.isFadingOutToPause) {
                audioFadeController.cancelAll(p, restoreVolume = true)
                internalFocusPauseDepth++
                try {
                    p.pause()
                } finally {
                    internalFocusPauseDepth--
                }
                _isPlaying.value = false
                publishMiniPlayPause(p)
                return@SharedAudioFocusManager
            }
            if (shouldIgnoreAudioFocusLoss(
                    audioFadeController.isFadingOutToPause,
                    suppressPendingAutoplay,
                    pausedByAudioFocusLoss,
                )
            ) return@SharedAudioFocusManager
            val activeIntent = p.playWhenReady || _onlineTransitionPending.value ||
                emptyTimelineResumeJob?.isActive == true ||
                audioFadeController.isOverlapCrossfadeActive ||
                pausedByAudioFocusLoss
            if (!activeIntent) return@SharedAudioFocusManager
            audioFadeController.cancelAll(p, restoreVolume = true)
            queueAdvance?.cancel(wholeSelection = true)
            pausedByAudioFocusLoss = true
            recordPauseDiagnostic(if (transient) "focus_loss_transient" else "focus_loss_permanent", p)
            // Arm interruption auto-resume BEFORE pausing ExoPlayer and BEFORE setting
            // suppressPendingAutoplay, so:
            // 1) shouldIgnoreFocusLoss() is false when onExternalFocusLoss() runs (fixing permanent
            //    AUDIOFOCUS_LOSS silently killing auto-resume), and
            // 2) PlaybackService sees interruptionResumePending == true BEFORE MediaSession observes
            //    playWhenReady=false (preventing immediate background FGS demotion).
            interruptionHandler?.onExternalFocusLoss(transient)
            suppressPendingAutoplay = true
            internalFocusPauseDepth++
            try {
                p.pause()
            } finally {
                internalFocusPauseDepth--
            }
            _isPlaying.value = false
            recordPausedTimestamp()
            flushPendingStats(_currentSong.value?.stableKey, p)
            publishMiniPlayPause(p)
        },
        onTransientFocusRegained = {
            if (!canResumeAfterFocusRegain(
                    resumeAfterInterruption = interruptionSettings.resumeAfterInterruption,
                    allowConcurrentPlayback = interruptionSettings.allowConcurrentPlayback,
                    isFadingOutToPause = audioFadeController.isFadingOutToPause,
                    suppressPendingAutoplay = suppressPendingAutoplay,
                    pausedByAudioFocusLoss = pausedByAudioFocusLoss,
                )
            ) {
                return@SharedAudioFocusManager
            }
            val p = playerInstance ?: return@SharedAudioFocusManager
            if ((p.currentMediaItem != null || _currentSong.value != null) && !p.isPlaying) {
                interruptionHandler?.cancelResume()
                resumePlaybackFromInterruption(p)
            }
        },
    )
    private val usbBitPerfect = UsbBitPerfectController(context)
    internal val usbBitPerfectStatus: StateFlow<UsbBitPerfectStatus> = usbBitPerfect.status
    private val dspSinks = java.util.Collections.synchronizedMap(
        java.util.WeakHashMap<ExoPlayer, AudiophileDspAudioSink>(),
    )
    @Volatile private var audiophileSettings = AudiophileAudioSettings()
    @Volatile private var autoAdaptQualityEnabled = false
    private val _realAudioStreamInfo = MutableStateFlow<RealAudioStreamInfo?>(null)
    internal val realAudioStreamInfo: StateFlow<RealAudioStreamInfo?> = _realAudioStreamInfo.asStateFlow()

    @Volatile private var cachedAudioDecoderPreference: AudioDecoderPreference? = null
    internal val audioDecoderPreference = settingsRepository.audioDecoderPreference
        .onEach { cachedAudioDecoderPreference = it }
        .stateIn(scope, SharingStarted.Eagerly, null)
    private val _activeAudioDecoder = MutableStateFlow<ActiveAudioDecoder?>(null)
    internal val activeAudioDecoder = _activeAudioDecoder.asStateFlow()

    private fun syncRealStreamInfoFromDeck(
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
        )
        if (next.hasVerifiedStream) {
            _realAudioStreamInfo.value = next
        }
    }

    private fun refreshRealStreamInfoSummary() {
        syncRealStreamInfoFromDeck()
    }

    private fun requiresPcmForAudiophileDsp(): Boolean {
        val s = audiophileSettings
        return s.eqConfig.hasNonZeroGain ||
            s.loudnessNormalization != LoudnessNormalizationMode.OFF ||
            s.usbBitPerfectEnabled
    }

    // Lock-free volatile read on Media3's playback thread and main thread; never block the
    // main Looper waiting on DataStore initialization during cold-start PlaybackService creation.
    private fun decoderPreferenceForPlayback(): AudioDecoderPreference {
        val currentKey = _currentSong.value?.stableKey
        if (currentKey != null && softwareFallbackSongKey == currentKey) {
            return AudioDecoderPreference.SOFTWARE
        }
        return cachedAudioDecoderPreference
            ?: audioDecoderPreference.value?.also { cachedAudioDecoderPreference = it }
            ?: AudioDecoderPreference.SYSTEM
    }

    private fun applyAudioDecoderPolicy(forceReapply: Boolean, itemBoundary: Boolean = false) {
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

    private val checkpointWriter = OrderedPlaybackCheckpointWriter(scope)
    private val positionTickerWakeups = Channel<Unit>(Channel.CONFLATED)
    private val wordTimedLyricsClockObservers = java.util.concurrent.atomic.AtomicInteger(0)
    private val neighborAudioTransfer = Mutex()
    private var neighborAudioBufferCheck: (() -> Unit)? = null
    @Volatile private var positionTickerIntervalMs = PlaybackClockCadence.PLAYING_INTERVAL_MS
    @Volatile private var positionTickerChecks = 0L
    @Volatile private var positionTickerIdleSamplesSkipped = 0L
    private var startupRestoreJob: Job? = null
    private var startupPreviewKey: String? = null
    private val startupActions = StartupPlaybackActions()
    private var interruptionSettings = PlaybackInterruptionSettings()
    private var interruptionHandler: PlaybackInterruptionHandler? = null
    private val _interruptionResumePending = MutableStateFlow(false)
    internal val interruptionResumePending = _interruptionResumePending.asStateFlow()
    private val queueSongs = mutableListOf<Song>()
    /** Distinct playback items, including repeated copies of the same source/song. */
    private val queueItemUids = mutableListOf<String>()
    private val queueUrlResolvedAtMs = HashMap<String, Long>()
    private val conflictingQishuiItemUids = mutableSetOf<String>()
    private val listeningProcessId = UUID.randomUUID().toString()
    private var queueItemUidSequence = 0L
    private val listeningClock = ListeningClock {
        ListeningTime(SystemClock.elapsedRealtime(), System.currentTimeMillis(), ZoneId.systemDefault().id)
    }
    @Volatile
    private var listeningDeviceScope: String? = null
    private var listeningInputSequence = 0L
    private var listeningGeneration = 0L
    private var lastListeningState: ListeningPlaybackState? = null
    private var lastListeningTime: ListeningTime? = null
    private var lastPluginPlayedItem: String? = null
    private var lastQishuiPlayedItem: String? = null
    // Application-scoped, like this singleton. Explicit system changes must be
    // recorded while paused even when ordinary health samples are unchanged.
    private val listeningClockChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { submitListening() }
    }
    private var listeningSemanticPending = false
    private var listeningEnded = false
    private val listeningManagementMutex = Mutex()
    private val listeningAccountScopes = MusicSource.entries.filter { it != MusicSource.LOCAL }
        .associateWith<MusicSource, ListeningAccountScope> { ListeningAccountScope.Unresolved(it.name) }.toMutableMap()
    private val listeningRecorder = PlaybackListeningRecorder(
        listeningProcessId, listeningClock, ListeningIdFactory { UUID.randomUUID().toString() },
        object : PlaybackListeningStore {
            override suspend fun initialize(): ListeningRecorderBootstrap {
                val state = listeningRecords.initializeAndImportLegacy()
                listeningDeviceScope = listeningRecords.deviceScopeId()
                return ListeningRecorderBootstrap(
                    listeningRecords.loadRecoverySnapshots(), state.recordingEnabled, state.mutationEpoch,
                )
            }
            override suspend fun commit(write: ListeningWrite, mutationEpoch: Long) = commit(write, mutationEpoch, null)
            override suspend fun commit(write: ListeningWrite, mutationEpoch: Long, metadata: ListeningTrackMetadata?) {
                check(listeningRecords.commit(write, metadata, mutationEpoch) != ListeningSnapshotDecision.INTEGRITY_CONFLICT) {
                    "Listening snapshot integrity conflict"
                }
            }
        }, scope,
    )
    val listeningRecordFailure: StateFlow<String?> = listeningRecorder.failure

    private var lastProgressSaveMonotonicMs = 0L
    private var onlineRefreshAttemptKey: String? = null
    private var emptyTimelineResumeJob: Job? = null
    private var emptyTimelineRecoveryProgress: PlaybackRecoveryProgress? = null
    private var releasedPlayerDuration: PlaybackRecoveryDuration? = null
    /** Non-null when Media3 holds only the current item while [queueSongs] holds the full online queue. */
    private var lazyOnlineQueueIndex: Int? = null
        set(value) {
            val enteringLazyQueue = field == null && value != null
            field = value
            // The single native item can still be local while the next song needs a URL.
            if (enteringLazyQueue) updatePlaybackWakeMode(C.WAKE_MODE_NETWORK)
        }
    private val onlineShuffleNavigator = ShuffleQueueNavigator()
    private var lazyOnlineQueueRequest = 0L
    private var personalFmQueueEpoch = 0L
    private var personalFmExtendJob: Deferred<Int>? = null
    private var personalFmTailAdvanceJob: Job? = null
    private var personalFmLastFailedAtElapsedMs = 0L
    private var queueAdvance: UnavailableQueueAdvance? = null
    private var qqPlaybackAccount: PlatformSession? = null
    private var qishuiLoginActive = false
    private var qqPlaybackAccountObserved = false
    private val qqPlaybackReads = QqPlaybackAccountReads()
    private var qqAwaitingInstallRequest: Long = -1L
    private val qqPlaybackAccountRevision get() = qqPlaybackReads.revision
    // NETEASE can share a matching in-flight URL read; QQ and KUGOU reads are independent.
    // Spotify is deliberately excluded because its resolver starts external playback.
    private var pendingQueueResolution: Job? = null
    private var pendingQueueResolutionKey: String? = null
    private var pendingQueueResolutionSharesFlight = false
    private val pendingQueuePrefetch = mutableMapOf<Job, Pair<String, Boolean>>()
    private val crossfadePrefetch = CrossfadePrefetchGate()
    private var firstOnlineQueuePrefetchUid: String? = null
    private var firstStreamReconnect: Job? = null
    private var suppressPlayNextCheckpoint = false
    private var historyPlaybackIntentEpoch = 0L
    private var sleepTimerJob: Job? = null
    private var sleepTimerGeneration = 0L
    private var suppressPendingAutoplay = false
    private var explicitPauseRevision = 0L
    private var playModeRestoreJob: Job? = null
    private var explicitPlayModeVersion = 0L
    private var historyDayOriginalPlayMode: PlayMode? = null
    private val qualitySwitchMutex = Mutex()
    // Media3 can synchronously report ENDED/position=0 while replacing the current
    // resource. Those callbacks are not a track boundary. Never hold this across
    // URL resolution or DataStore suspension, where a real track end still counts.
    private var qualityMediaItemMutationDepth = 0
    private var decoderReconfigMutationDepth = 0
    private var crossfadeAdvancingTrack = false
    internal var playbackServiceAttached = false

    private fun syncCrossfadeForegroundHold() {
        val hold = crossfadeAdvancingTrack || audioFadeController.isActiveOverlapForForeground
        if (_crossfadeForegroundHold.value != hold) {
            _crossfadeForegroundHold.value = hold
        }
    }

    private fun hasFreshPrefetchedStreamUrl(song: Song, itemUid: String?): Boolean {
        if (song.isLocal || song.remoteStreamUrl.isNullOrBlank()) return false
        if (song.source == MusicSource.QQ || song.source == MusicSource.PLUGIN) return false
        if (song.needsQishuiTrialRefresh(qishuiLoginActive)) return false
        if (song.source == MusicSource.QISHUI &&
            song.qishuiPlayback?.matches(song.stableKey, song.remoteStreamUrl) == false
        ) {
            return false
        }
        return isPrefetchedOnlineUrlFresh(
            itemUid?.let(queueUrlResolvedAtMs::get),
            SystemClock.elapsedRealtime(),
            maxAgeMs = sourceOnlineUrlMaxAgeMs(song.source),
        )
    }

    private fun markQueueUrlResolved(itemUid: String?, song: Song, issuedMs: Long? = null) {
        if (itemUid == null) return
        if (!song.isLocal && !song.remoteStreamUrl.isNullOrBlank()) {
            queueUrlResolvedAtMs[itemUid] = issuedMs ?: SystemClock.elapsedRealtime()
        } else {
            queueUrlResolvedAtMs.remove(itemUid)
        }
    }
    private val _onlineTransitionPending = MutableStateFlow(false)
    internal val onlineTransitionPending = _onlineTransitionPending.asStateFlow()
    private var miniReplacementRequest: Long? = null

    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    private val _sessionMetadataReady = MutableStateFlow(false)
    /** Local queue and confirmed favourite snapshot restored; does not wait for streaming URLs. */
    val sessionMetadataReady: StateFlow<Boolean> = _sessionMetadataReady.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()
    private val _miniPlayPauseShowsPause = MutableStateFlow(false)
    internal val miniPlayPauseShowsPause: StateFlow<Boolean> = _miniPlayPauseShowsPause.asStateFlow()

    private fun publishMiniPlayPause(active: Player? = playerInstance) {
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

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()
    private val _mixStatus = MutableStateFlow<MixStatus?>(null)
    val mixStatus: StateFlow<MixStatus?> = _mixStatus.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _queue = MutableStateFlow<List<Song>>(emptyList())
    val queue: StateFlow<List<Song>> = _queue.asStateFlow()

    /** 当前队列来源（如「我喜欢的音乐」「全部歌曲」），用于播放页顶部展示 */
    private val _queueSource = MutableStateFlow("")
    val queueSource: StateFlow<String> = _queueSource.asStateFlow()
    private val _queuePlaylistKey = MutableStateFlow<String?>(null)
    val queuePlaylistKey: StateFlow<String?> = _queuePlaylistKey.asStateFlow()
    private val _historyReplayDay = MutableStateFlow<LocalDate?>(null)
    internal val historyReplayDay: StateFlow<LocalDate?> = _historyReplayDay.asStateFlow()
    private var queuePlaylistArtworkUrl: String? = null
    private var queueRecentAccountOwner: String? = null
    private val mutableRecentAccountRevision = MutableStateFlow(0L)
    internal val recentAccountRevision = mutableRecentAccountRevision.asStateFlow()

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_ALL)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private val _playMode = MutableStateFlow(PlayMode.LIST_LOOP)
    val playMode: StateFlow<PlayMode> = _playMode.asStateFlow()

    private val prefetchNavigationRevision = MutableStateFlow(0L)
    internal val currentQueuePosition: StateFlow<Int> = combine(
        _queue, _currentSong, _onlineTransitionPending, prefetchNavigationRevision,
    ) { _, _, _, _ -> currentQueueIndex() }.stateIn(scope, SharingStarted.WhileSubscribed(5_000L), -1)
    private val neighborAudioRevision = MutableStateFlow(0L)
    private val neighborAudioResolutions = LinkedHashMap<String, NeighborAudioResolution>()
    @Volatile private var neighborAudioByStableKey: Map<String, Pair<Song, String>> = emptyMap()

    /** Lock-free read-only snapshot of an already-resolved neighbor track for background AI Stage pre-analysis. */
    internal fun prefetchedNeighborAudio(song: Song): Pair<Song, String>? =
        neighborAudioByStableKey[song.stableKey]?.takeIf { (resolved, _) ->
            resolved.source == song.source && resolved.stableKey == song.stableKey
        }
    internal val playbackPrefetchNeighbors: StateFlow<PlaybackPrefetchNeighbors> =
        combine(_queue, _currentSong, _playMode, _onlineTransitionPending, prefetchNavigationRevision,
            mutableRecentAccountRevision, neighborAudioRevision) {
            readPlaybackPrefetchNeighbors()
        }.stateIn(scope, SharingStarted.WhileSubscribed(5_000L), PlaybackPrefetchNeighbors())

    private val _sleepTimerState = MutableStateFlow(SleepTimerState())
    val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState.asStateFlow()

    private val _playbackQualityPreferences = MutableStateFlow(
        mapOf(
            MusicSource.NETEASE to defaultPlaybackQuality(MusicSource.NETEASE),
            MusicSource.QQ to defaultPlaybackQuality(MusicSource.QQ),
            MusicSource.KUGOU to defaultPlaybackQuality(MusicSource.KUGOU),
            MusicSource.QISHUI to defaultPlaybackQuality(MusicSource.QISHUI),
            MusicSource.BODIAN to defaultPlaybackQuality(MusicSource.BODIAN),
        )
    )
    val playbackQualityPreferences: StateFlow<Map<MusicSource, PlaybackQuality>> =
        _playbackQualityPreferences.asStateFlow()

    private val _qualitySwitching = MutableStateFlow(false)
    val qualitySwitching: StateFlow<Boolean> = _qualitySwitching.asStateFlow()

    /** Only unresolved failures reach the UI; automatic recovery keeps its own failure evidence. */
    private val playbackFailureNotices = PlaybackFailureNotices()
    val playbackError: StateFlow<String?> = playbackFailureNotices.notice

    internal suspend fun clearFusionCache(): Long? = fusionPreparation.clearCache()

    private val fusionPreparation = FusionPreparation(context, httpClients, persistScope = scope) { song ->
        lyricsRepository.get().fusionPhrases(song)
    }

    init {
        observeListeningAccounts()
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
        scope.launch {
            var initialized = false
            settingsRepository.audiophileAudioSettings.collect { updated ->
                val previous = audiophileSettings
                audiophileSettings = updated
                usbBitPerfect.setEnabled(updated.usbBitPerfectEnabled, updated.pureSpatialBypassEnabled)
                if (!initialized) {
                    initialized = true
                    return@collect
                }
                val active = playerInstance
                if (active != null && previous.pureSpatialBypassEnabled != updated.pureSpatialBypassEnabled) {
                    active.setAudioAttributes(buildMusicAudioAttributes(updated.pureSpatialBypassEnabled), false)
                }
                val dspChanged = previous.eqConfig != updated.eqConfig ||
                    previous.loudnessNormalization != updated.loudnessNormalization ||
                    previous.usbBitPerfectEnabled != updated.usbBitPerfectEnabled
                if (dspChanged) {
                    applyAudioDecoderPolicy(forceReapply = previous.usbBitPerfectEnabled != updated.usbBitPerfectEnabled)
                    refreshRealStreamInfoSummary()
                }
                if (active != null && previous.highPrecisionFloatOutput != updated.highPrecisionFloatOutput) {
                    recreatePrimaryDeckForPrecisionChange(active)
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
        ContextCompat.registerReceiver(context, listeningClockChanges, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        startPositionTicker()
    }

    private fun observeListeningAccounts() {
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

    /** Clears cached URLs for [source] after login, VIP change, or daily check-in benefit unlock. */
    private fun invalidateSourcePlaybackStreams(source: MusicSource, reResolveIfTrialOrFailed: Boolean) {
        fusionPreparation.forget()
        cachedAudioAuthorityBySource.remove(source)
        prewarmedOnlineUrls.entries.removeAll { it.value.first.source == source }
        if (_currentSong.value?.source == source) {
            cancelPrewarmOnlineUrl()
            queueItemUids.getOrNull(currentQueueIndex())?.let { queueUrlResolvedAtMs.remove(it) }
        }
        if (_currentSong.value?.source == source || fusionPair?.let { queueSongs.getOrNull(it.next)?.source } == source) {
            cancelFusion(realign = true)
            audioFadeController.releasePreArmedIncoming()
        }
        neighborAudioRevision.value++
        val index = currentQueueIndex()
        val current = queueSongs.getOrNull(index)
        var strippedAny = false
        queueSongs.indices.forEach { i ->
            if (queueSongs[i].source == source && i != index) {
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
        if (reResolveIfTrialOrFailed && current?.source == source &&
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
    private fun refreshQishuiPlaybackAccount() {
        invalidateSourcePlaybackStreams(MusicSource.QISHUI, reResolveIfTrialOrFailed = false)
        val index = currentQueueIndex()
        val selected = queueSongs.getOrNull(index)
        if (selected?.source != MusicSource.QISHUI) return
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

    private fun refreshQqPlaybackAccount() {
        invalidateSourcePlaybackStreams(MusicSource.QQ, reResolveIfTrialOrFailed = false)
        if (qqPlaybackReads.accountChanged()) return
        queueAdvance?.cancel(wholeSelection = true)
        val index = currentQueueIndex()
        val current = queueSongs.getOrNull(index)?.takeIf { it.source == MusicSource.QQ } ?: return
        val active = playerInstance?.takeIf { it.currentMediaItem?.mediaId == current.stableKey } ?: return
        val position = active.currentPosition.coerceAtLeast(0L)
        val resume = active.playWhenReady && active.playbackState != Player.STATE_ENDED && !suppressPendingAutoplay
        lazyOnlineQueueIndex = index
        // An installed stream belongs to the old login. Retain its clock and play intent across a fresh decision.
        playLazyOnlineQueueAt(index, position, autoplay = resume, allowQueueAdvance = false)
    }

    private suspend fun readSelectedPlayback(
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

    private fun updateListeningAccount(source: MusicSource, account: ListeningAccountScope) {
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

    internal fun recentAccountOwner(song: Song): String? {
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

    private fun verifiedQueueRecentOwner(songs: List<Song>, ids: List<Long>): String? {
        val source = recentQueueSourceKey(ids, songs) ?: return null
        return queueRecentAccountOwner?.takeIf { it.startsWith("$source|") }
    }

    private fun listeningTrackIdentity(song: Song): TrackIdentity? = if (song.isLocal) {
        listeningDeviceScope?.let { device -> TrackIdentity.Local(device, song.id) }
    } else {
        TrackIdentity.Online(song.sourceIdentity, song.remoteId?.takeIf(String::isNotBlank) ?: song.id.toString(),
            song.remoteId.isNullOrBlank())
    }

    internal fun matchesHistoryReplayTrack(recorded: TrackIdentity, song: Song?): Boolean =
        historyReplayTrackMatches(recorded, song?.let(::listeningTrackIdentity))

    private fun captureListeningState(): ListeningPlaybackState {
        val song = _currentSong.value
        val active = playerInstance?.takeIf { player ->
            val item = player.currentMediaItem
            song != null && item != null && item.mediaId == song.stableKey &&
                (song.source != MusicSource.QQ || item.mediaMetadata.extras?.getString(SYSTEM_FAVORITE_ROW_KEY) == song.platformRowKey())
        }
        val uid = queueItemUids.getOrNull(currentQueueIndex())
        val scope = listeningDeviceScope
        val identity = song?.let(::listeningTrackIdentity)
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

    private fun listeningMetadata(): ListeningTrackMetadata? = _currentSong.value?.let { song ->
        val coverUri = if (song.isLocal) {
            song.albumId.takeIf { it > 0L }?.let { ContentUris.withAppendedId(Song.ARTWORK_BASE_URI, it).toString() }
        } else {
            song.remoteArtworkUrl?.takeIf(String::isNotBlank)
        }
        ListeningTrackMetadata(song.title, song.artist, song.album, coverUri)
    }

    private fun listeningInput(
        state: ListeningPlaybackState,
        sampledAt: ListeningTime = listeningClock.now(),
        boundary: ListeningBoundary? = null,
    ): ListeningInput {
        lastListeningState = state
        lastListeningTime = sampledAt
        return ListeningInput(listeningProcessId, ++listeningInputSequence, state, boundary, sampledAt)
    }

    private fun submitListening(
        state: ListeningPlaybackState = captureListeningState(),
        sampledAt: ListeningTime = listeningClock.now(),
        boundary: ListeningBoundary? = null,
        fromPositionTicker: Boolean = false,
    ) {
        listeningRecorder.submit(listeningInput(state, sampledAt, boundary), listeningMetadata())
        if (!fromPositionTicker) wakePositionTicker()
    }

    private fun wakePositionTicker() {
        // Player and intent events already record their actual event-time evidence.
        // Wake only a slow wait (background playback or idle health), without creating a second 250ms sampler.
        if (positionTickerIntervalMs > PlaybackClockCadence.PLAYING_INTERVAL_MS) {
            positionTickerWakeups.trySend(Unit)
        }
    }

    /** End the old intent before queue/index mutation; new audio starts only on native evidence. */
    private fun listeningIntent(reason: ListeningEndReason, before: ListeningPlaybackState = captureListeningState()) {
        val time = listeningClock.now()
        listeningGeneration++
        listeningSemanticPending = true
        listeningEnded = false
        val after = before.copy(isActuallyPlaying = false, context = before.context?.copy(playbackGeneration = listeningGeneration))
        submitListening(after, time, ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.INTENT_CHANGED, before, reason))
    }

    private fun endListening(reason: ListeningEndReason) {
        val before = captureListeningState()
        listeningSemanticPending = true
        listeningEnded = true
        submitListening(
            before.copy(isActuallyPlaying = false), listeningClock.now(),
            ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.END, before, reason),
        )
    }

    private fun resourceListeningBoundary(before: ListeningPlaybackState, time: ListeningTime) {
        listeningSemanticPending = true
        submitListening(captureListeningState(), time, ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.RESOURCE_REPLACED, before))
    }

    suspend fun retryListeningRecords() = listeningManagementMutex.withLock {
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            listeningRecorder.retry(listeningInput(captureListeningState()), listeningMetadata())
        }
    }

    suspend fun setListeningRecordingEnabled(enabled: Boolean) = withListeningRecordManagement {
        listeningRecords.setRecordingEnabled(enabled)
    }

    /** Audio keeps its state; management gaps never become historical listening. */
    suspend fun <T> withListeningRecordManagement(block: suspend () -> T): T = listeningManagementMutex.withLock {
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            historyPlaybackIntentEpoch++
            val before = captureListeningState()
            val time = listeningClock.now()
            val pause = listeningInput(
                before.copy(isActuallyPlaying = false), time,
                ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.RECORDING_DISABLED, before),
            )
            var originalFailure: Throwable? = null
            try {
                listeningRecorder.pauseForManagement(pause)
                block()
            } catch (failure: Throwable) {
                originalFailure = failure
                throw failure
            } finally {
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        listeningRecorder.resumeAfterManagement(listeningInput(captureListeningState()), listeningMetadata())
                    }
                } catch (resumeFailure: Throwable) {
                    val original = originalFailure
                    if (original == null) throw resumeFailure
                    if (resumeFailure !== original) original.addSuppressed(resumeFailure)
                }
            }
        }
    }

    // The process prefix keeps persisted listening items distinct across sessions.
    private fun nextQueueItemUid(): String = "$listeningProcessId:${++queueItemUidSequence}"

    private fun resetPersonalFmExtension() {
        personalFmQueueEpoch++
        personalFmExtendJob?.cancel()
        personalFmExtendJob = null
        personalFmTailAdvanceJob?.cancel()
        personalFmTailAdvanceJob = null
        personalFmLastFailedAtElapsedMs = 0L
    }

    private fun isEndlessQueueKey(key: String?): Boolean =
        key == NETEASE_PERSONAL_FM_PLAYLIST_KEY || platformDiscovery.get().isEndlessDiscoveryKey(key)

    /** Proactively or reactively loads fresh FM / discovery radio batches and appends them to the tail of the queue. */
    private fun maybeExtendPersonalFmQueue(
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

    private fun shouldAwaitPersonalFmTail(currentIndex: Int): Boolean {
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
    private fun advancePersonalFmAtTail(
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

    private fun resetListeningQueue(restoringPlaylist: String? = null) {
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

    private fun refreshPrivatePlaybackPolicy(enabled: Boolean) {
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
            if (queueSongs[i].source in setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.BODIAN)) {
                queueSongs[i] = queueSongs[i].withoutAccountPlaybackResolution()
            }
        }
        val mustResolve = current != null && current.source in setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.BODIAN) &&
            ((!enabled && current.usesPrivatePlaybackAccount) || pending ||
                 (enabled && (current.isTrial || playbackFailureNotices.failure != null)))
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

    private fun effectiveSavedPositionMs(active: Player?): Long {
        val existing = _positionMs.value.coerceAtLeast(0L)
        if (active == null || active.mediaItemCount <= 0) return existing
        val livePos = active.currentPosition.coerceAtLeast(0L)
        pendingManualSeekHold?.let { (targetMs, deadlineMs) ->
            val now = SystemClock.elapsedRealtime()
            if (now <= deadlineMs && kotlin.math.abs(livePos - targetMs) > 2_500L) {
                return targetMs
            }
            pendingManualSeekHold = null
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

    private fun syncUiPositionIfSafe(active: Player) {
        if (active.mediaItemCount <= 0) return
        _positionMs.value = effectiveSavedPositionMs(active)
    }

    private fun recordPausedTimestamp() {
        lastPausedAtElapsedMs = SystemClock.elapsedRealtime()
        resetStallWatchdog()
    }

    private fun resetStallWatchdog() {
        stallWatchStartMs = 0L
        stallWatchLastBufferedMs = -1L
        stallWatchLastPositionMs = -1L
        stallWatchPositionFrozenSinceMs = 0L
    }

    private fun enforcePendingResumeSeekOnReady(p: ExoPlayer): Boolean {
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

    fun releasePlayer() {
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

    /**
     * App 启动时恢复上次播放会话：
     * 还原队列、当前歌曲与播放进度，保持暂停状态，用户点播放即从原位置继续。
     */
    fun restoreSession() {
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
                if (unavailableQueueRow(restoring, selectedIndex) != null) return@launch
                readSelectedPlayback(restoring, request, itemUid) { account ->
                    val selection = PendingQueueSelection(request, itemUid, account.takeIf { restoring.source == MusicSource.QQ })
                    val resolution = remoteMusicRepository.resolvePlayback(restoring).song ?: return@readSelectedPlayback
                    val liveIndex = selection.index(lazyOnlineQueueRequest, qqPlaybackAccountRevision, queueItemUids, lazyOnlineQueueIndex) ?: return@readSelectedPlayback
                    val row = queueSongs[liveIndex]
                    val playable = if (row.source == MusicSource.QQ) authorizedQqQueueSong(row, resolution, queueSongs) ?: return@readSelectedPlayback else resolution
                    queueSongs[liveIndex] = playable
                    markQueueUrlResolved(itemUid, playable)
                    _queue.value = queueSongs.toList()
                    _currentSong.value = playable
                    val installPosition = if (row.source == MusicSource.QQ) _positionMs.value else position
                    val streamCacheKey = resolveStreamCacheKey(playable)
                    preservedTransitionPositionMs = installPosition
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

    internal val hasPendingStartupPlayback: Boolean
        get() = startupActions.hasPendingPlayback

    fun triggerAutoPlayOnAppLaunch(isForegroundActivity: () -> Boolean) {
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

    private fun deferStartupAction(startsPlayback: Boolean = true, action: () -> Unit): Boolean {
        if (!_sessionMetadataReady.value && queueSongs.isEmpty() && startupRestoreJob == null) {
            restoreSession()
        }
        return startupActions.defer(startsPlayback, action)
    }

    private fun dispatchStartupActions(): Boolean = startupActions.finish()

    private fun replaceStartupRestoration() {
        startupActions.abandon()
        startupRestoreJob?.cancel()
        startupPreviewKey = null
        _sessionMetadataReady.value = true
    }

    private fun supportsCancelableQueueResolution(source: MusicSource): Boolean =
        source == MusicSource.NETEASE || source == MusicSource.QQ || source == MusicSource.KUGOU ||
            source == MusicSource.QISHUI || source == MusicSource.BODIAN || source == MusicSource.PLUGIN

    private fun ownQueueAdvance(advance: UnavailableQueueAdvance?) {
        if (queueAdvance === advance) return
        val previous = queueAdvance
        queueAdvance = advance
        previous?.cancel(wholeSelection = true)
    }

    /** Invalidate the old generation before cancelling its obsolete URL reads. */
    private fun advanceLazyOnlineQueueRequest(
        preserveNeteaseKey: String? = null,
        invalidateNeighborAudio: Boolean = true,
        advanceChain: UnavailableQueueAdvance? = null,
        pendingAutoplay: Boolean = false,
    ): Long {
        if (invalidateNeighborAudio) cancelFusion()
        firstStreamReconnect?.cancel()
        firstStreamReconnect = null
        emptyTimelineRecoveryProgress = null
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
    private fun cancelQueuePrefetch(preserveNeteaseKey: String? = null) {
        val stalePrefetch = pendingQueuePrefetch
            .filterValues { (key, sharesFlight) ->
                !sharesFlight || preserveNeteaseKey == null || key != preserveNeteaseKey
            }
            .keys.toList()
        stalePrefetch.forEach { job -> pendingQueuePrefetch.remove(job); job.cancel() }
    }

    private fun reportUnavailableSong(message: String) {
        AppNoticeCenter.post(message, failure = true)
    }

    private fun unavailableQueueRow(song: Song, index: Int?): String? = queuePlaybackUnavailableReason(song,
        index != null && queueItemUids.getOrNull(index)?.let(conflictingQishuiItemUids::contains) == true)

    private fun rejectQishuiPlayback(song: Song, index: Int? = null): Boolean {
        val reason = unavailableQueueRow(song, index) ?: return false
        reportUnavailableSong(reason)
        return true
    }

    private fun detachCurrentMedia() {
        val active = playerInstance ?: return
        active.pause()
        if (active.mediaItemCount > 0) {
            active.stop()
            active.clearMediaItems()
        }
        _isPlaying.value = false
    }

    private suspend fun handleOnlineUnplayableAdvance(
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
    private fun playLazyOnlineQueueAt(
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
            val rejected = initialFailure ?: unavailable?.let {
                RemoteMusicRepository.PlaybackResolution(null, it,
                    failureKind = com.songguomusic.app.data.remote.PlaybackFailureKind.TRACK_UNAVAILABLE)
            }
            if (rejected != null) {
                if (!handleOnlineUnplayableAdvance(rejected, itemUid, advanceChain, ::selectedIndex, autoplay, fromAutoAdvance)
                    && autoplay) reportUnavailableSong(rejected.message ?: "这首歌无法播放")
                return
            }
            val cached = liveNeighborAudioResolution(selectedIndex() ?: return, target)
            if (selectedIndex() == null) return
            val resolved = if (cached != null && !isQq && target.source != MusicSource.PLUGIN) {
                cached.song
            } else if (target.isLocal || hasFreshPrefetchedStreamUrl(target, itemUid)) {
                target
            } else {
                suspend fun resolveOnce(forceFresh: Boolean): RemoteMusicRepository.PlaybackResolution {
                    if (forceFresh) remoteMusicRepository.invalidatePlaybackCache(target)
                    return try { remoteMusicRepository.resolvePlayback(target.copy(remoteStreamUrl = null)) }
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
                    if (handleOnlineUnplayableAdvance(resolution, itemUid, advanceChain, ::selectedIndex, autoplay, fromAutoAdvance)) return
                    detachCurrentMedia()
                    playbackResolutionFailureNotice(
                        resolution.message, resolution.externalStarted,
                        "这首歌暂时无法播放，请选择其他歌曲或重试",
                    )?.let(playbackFailureNotices::report)
                    return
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
            preservedTransitionPositionMs = installPosition
            if (qqAwaitingInstallRequest == request) qqAwaitingInstallRequest = -1L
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
                    livePlayer?.let(::startPendingFadeIfCurrent)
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

    /** Accept the exact QQ row immediately. Its rights and transport belong to the ensuing queue request. */
    fun playQqQueueSelection(
        songs: List<Song>,
        startIndex: Int,
        source: String,
        playlistKey: String? = null,
        playlistArtworkUrl: String? = null,
        shuffle: Boolean? = null,
    ): Boolean {
        val selected = songs.getOrNull(startIndex)?.takeIf { it.source == MusicSource.QQ } ?: return false
        if (!playQueue(songs, startIndex, shuffle, source, playlistKey = playlistKey, playlistArtworkUrl = playlistArtworkUrl)) return false
        warmTrackForPlayback(selected)
        return true
    }

    /**
     * Starts an online playlist with its complete metadata queue visible immediately. Media3 only
     * receives the resolved current item; nearby items are warmed in the background and every
     * other item is resolved when the user reaches it. This avoids hundreds of up-front URL calls.
     */
    fun playOnlineQueue(
        songs: List<Song>,
        startIndex: Int,
        playableCurrent: Song,
        source: String,
        startPositionMs: Long = 0L,
        playlistKey: String? = null,
        orderedHistoryDay: Boolean = false,
        playlistArtworkUrl: String? = null,
        shuffle: Boolean? = null,
        replayDay: LocalDate? = null,
        restoringSavedQueue: Boolean = false,
    ): Boolean {
        val (rows, index) = lazyQueueSelection(songs, startIndex, playlistKey, restoringSavedQueue,
            skipUnavailable = false, onUnavailable = ::reportUnavailableSong) ?: return false
        val selected = rows[index]
        val current = resolvedQueueSong(selected, playableCurrent, rows) ?: return false
        if (selected.source == MusicSource.QQ) {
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
        val firstItem = current.toMediaItem(resolveCachedStreamKeySync(current))
        // Warm authority cache in background for subsequent sync lookups if not yet populated.
        if (cachedAudioAuthorityBySource[current.source] == null && current.canPrefetchNeighborAudio()) {
            scope.launch { readNeighborAudioAuthority(current) }
        }
        audioFadeController.armTimelineFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
        preservedTransitionPositionMs = startPositionMs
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

    private fun reconnectEmptyFirstStream(activePlayer: ExoPlayer, firstItem: MediaItem, startPositionMs: Long) {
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

    private fun startDeferredOnlineQueuePrefetch(activePlayer: Player) {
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

    /**
     * Immediately warms cover pixels, mirrored extended reflection, Home ambient diffusion,
     * dynamic stage tint, and parsed lyrics in parallel while a tapped song resolves its URL.
     */
    internal fun warmTrackForPlayback(song: Song) {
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

    private fun prefetchOnlineQueueAround(centerIndex: Int) {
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
                        if (itemUid == centerUid || itemUid in conflictingQishuiItemUids || !supportsCancelableQueueResolution(target.source) ||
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

    internal fun isExpectingInterruptionResume(player: Player): Boolean {
        if (interruptionHandler?.isWatching == true) return true
        return interruptionSettings.resumeAfterInterruption &&
            !interruptionSettings.allowConcurrentPlayback &&
            (sharedAudioFocus.isTransientlyPaused ||
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
    }

    internal fun onAppReturnedToForeground() {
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

    private fun cancelPrewarmOnlineUrl() {
        prewarmOnlineUrlJob?.cancel()
        prewarmOnlineUrlJob = null
        prewarmOnlineUrlKey = null
    }

    private fun takeFreshPrewarmedOnlineUrl(itemUid: String?, song: Song): Song? {
        val uid = itemUid ?: return null
        val entry = prewarmedOnlineUrls[uid] ?: return null
        val (cachedSong, resolvedAtMs) = entry
        val maxAge = sourceOnlineUrlMaxAgeMs(song.source)
        val fresh = cachedSong.stableKey == song.stableKey &&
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
    private fun maybePrewarmCurrentOnlineUrl(evictSockets: Boolean = false) {
        val index = currentQueueIndex()
        val song = queueSongs.getOrNull(index) ?: return
        val itemUid = queueItemUids.getOrNull(index) ?: return
        if (song.isLocal || unavailableQueueRow(song, index) != null) return
        if (song.source == MusicSource.QQ) return // QQ uses account-bound readSelectedPlayback on demand.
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
            isPrefetchedOnlineUrlFresh(existing.second, SystemClock.elapsedRealtime(), sourceOnlineUrlMaxAgeMs(song.source))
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

    private fun attachInterruptionHandler(p: ExoPlayer) {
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

    private fun promoteCrossfadeIncomingDeck(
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
    private fun handoffCurrentPlayerForManualCrossfade(incomingSong: Song? = null): Boolean {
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

    /**
     * Rebuilds the active ExoPlayer deck when `setEnableFloatOutput` toggles so the new Float32 / 16-bit
     * AudioSink configuration takes effect immediately while preserving exact playback position and state.
     */
    private fun recreatePrimaryDeckForPrecisionChange(oldPlayer: ExoPlayer) {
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
            promoteCrossfadeIncomingDeck(
                outgoing = oldPlayer,
                incoming = bundle.player,
                incomingRenderer = bundle.renderer,
                startImmediately = wasPlaying,
            )
            if (!wasPlaying) bundle.player.pause()
            runCatching {
                oldPlayer.stop()
                oldPlayer.release()
            }
        } finally {
            decoderReconfigMutationDepth--
        }
    }

    private fun buildDeckPlayer(attachAsPrimary: Boolean): PlaybackDeckBundle {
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
                preference = ::decoderPreferenceForPlayback,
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
        // - 250 ms initial / 1000 ms rebuffer threshold keeps start & seek snappy without
        //   rebuffer thrashing on mobile networks.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 90_000,
                /* bufferForPlaybackMs = */ 250,
                /* bufferForPlaybackAfterRebufferMs = */ 1_000,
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
                p.addListener(object : Player.Listener {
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
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                            val pair = fusionPair
                            val same = pair != null && pair.player === p && ownsFusion(pair) &&
                                oldPosition.mediaItemIndex == newPosition.mediaItemIndex &&
                                oldPosition.mediaItem?.mediaId == newPosition.mediaItem?.mediaId
                            // A seek within A can keep its initial planning pass or an unconsumed
                            // bridge that is still enterable. Once the sink has consumed the bridge
                            // (rendering/flushed), cancel even if AI enhancement is still running
                            // so local and online queues re-arm cleanly from cache on the next tick.
                            val keepPlanning = pair != null && pair.work?.isActive == true && pair.port.state == "planning"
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
                            return
                        }
                        // 切歌/缓冲瞬间 isPlaying 会短暂跳为 false（状态离开 READY），
                        // 若播放器仍处于"想播放"状态且未结束，忽略这次闪烁，
                        // 避免播放按钮图标闪跳。
                        val stillActive =
                            p.playWhenReady && p.playbackState != Player.STATE_ENDED &&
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
                        dspSinks[p]?.resetForNewTrack()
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
                        val preservedPos = preservedTransitionPositionMs
                        preservedTransitionPositionMs = null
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
                            Player.STATE_READY -> {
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
                                        isLocal = currentSongSnapshot.isLocal,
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
                            preservedTransitionPositionMs = resumePosBeforeCancel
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
                })
                if (attachAsPrimary) {
                    attachInterruptionHandler(p)
                }
            }
        return PlaybackDeckBundle(
            player = created,
            renderer = checkNotNull(deckRendererRef) { "PreferredAudioRenderer was not created" },
        )
    }

    /** 播放一个队列，从 startIndex 开始；shuffle 非空时先设置随机模式 */
    /** A playlist page may have already resolved and rejected its first row. Reuse that
     * decision under the page's account/selection guard, without making a second URL request. */
    internal fun canPlayAfterUnavailable(song: Song, failure: RemoteMusicRepository.PlaybackResolution): Boolean =
        skipUnavailable && failure.queueFailure(song.source) == QueueFailure.SKIP_TRACK

    internal fun playAfterUnavailable(
        songs: List<Song>, index: Int, failure: RemoteMusicRepository.PlaybackResolution,
        source: String, playlistKey: String? = null, playlistArtworkUrl: String? = null, shuffle: Boolean? = null,
    ): Boolean {
        val song = songs.getOrNull(index) ?: return false
        if (songs.size < 2 || !canPlayAfterUnavailable(song, failure)) return false
        return playQueue(songs, index, shuffle = shuffle, source = source, playlistKey = playlistKey,
            playlistArtworkUrl = playlistArtworkUrl, initialFailure = failure)
    }

    fun playQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        shuffle: Boolean? = null,
        source: String = "",
        startPositionMs: Long = 0L,
        playlistKey: String? = null,
        orderedHistoryDay: Boolean = false,
        playlistArtworkUrl: String? = null,
        replayDay: LocalDate? = null,
        restoringSavedQueue: Boolean = false,
        initialFailure: RemoteMusicRepository.PlaybackResolution? = null,
    ): Boolean {
        val (rows, index) = lazyQueueSelection(songs, startIndex, playlistKey, restoringSavedQueue,
            skipUnavailable, ::reportUnavailableSong) ?: return false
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
        preservedTransitionPositionMs = startPositionMs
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

    /**
     * 把已解析歌曲设为下一首。队列内同一首歌只保留一份：已有条目会移动到当前歌后，
     * 目标若正是当前歌曲则保留当前条目并清除其余副本。
     */
    fun playNext(song: Song) {
        if (rejectQishuiPlayback(song)) return
        if (deferStartupAction(startsPlayback = false) { playNext(song) }) return
        placeNext(song, PlayNextQueueIdentities(queueSongs, listOf(song)))
    }

    private fun placeNext(song: Song, identities: PlayNextQueueIdentities) {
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
            plan.applyTo(queueSongs, queueItemUids, song.restoredQueueMetadata(), ::nextQueueItemUid)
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
        plan.applyTo(queueSongs, queueItemUids, song, ::nextQueueItemUid,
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
    fun playNextBatch(songs: List<Song>) {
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

    /** A history URL may publish only while the captured player intent remains current. */
    fun captureHistoryPlaybackGuard(): HistoryPlaybackGuard = HistoryPlaybackGuard(
        historyPlaybackIntentEpoch, lazyOnlineQueueRequest, listeningGeneration,
        hasCurrentQueue = queueSongs.isNotEmpty() && currentQueueIndex() in queueSongs.indices,
        currentStableKey = _currentSong.value?.stableKey,
    )

    fun isHistoryPlaybackGuardCurrent(guard: HistoryPlaybackGuard): Boolean =
        guard.intentEpoch == historyPlaybackIntentEpoch && guard.queueRequest == lazyOnlineQueueRequest &&
            guard.listeningGeneration == listeningGeneration

    /** Reuse the exact queue item; a previously absent song is inserted after the current item. */
    fun playHistorySongIfCurrent(guard: HistoryPlaybackGuard, song: Song): Boolean {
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
    fun enqueueHistoryNextIfCurrent(guard: HistoryPlaybackGuard, song: Song): Boolean {
        if (!isHistoryPlaybackGuardCurrent(guard)) return false
        if (queueSongs.isEmpty() || currentQueueIndex() !in queueSongs.indices || rejectQishuiPlayback(song)) return false
        playNext(song)
        return true
    }

    /** Caller must obtain the user's explicit day-queue replacement confirmation first. */
    fun playHistoryDayIfCurrent(guard: HistoryPlaybackGuard, songs: List<Song>, date: LocalDate): Boolean {
        if (!isHistoryPlaybackGuardCurrent(guard) || songs.isEmpty() || songs.size > HistoryReplayEngine.MAX_DAY_QUEUE_ITEMS) return false
        val source = historyReplayDayQueueSource(date)
        if (songs.any { !it.isLocal }) return playOnlineQueue(songs, 0, songs.first(), source, orderedHistoryDay = true, replayDay = date)
        return playQueue(songs, source = source, orderedHistoryDay = true, replayDay = date)
    }

    private fun persistCurrentQueue(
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

    /** 把当前播放的歌曲从队列移除（随后自动接着播下一首） */
    fun removeCurrentSong() {
        removeAt(currentQueueIndex())
    }

    /** 移除队列中指定位置的歌曲 */
    fun removeAt(index: Int) {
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
                playerInstance?.clearMediaItems()
                _currentSong.value = null
                _positionMs.value = 0L
                _durationMs.value = 0L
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
        playerInstance?.takeIf { it.mediaItemCount == previousSize }?.removeMediaItem(index)
        _queue.value = queueSongs.toList()
        updateCurrentSong()
        if (queueSongs.isNotEmpty()) persistCurrentQueue()
    }

    /** 把队列中 fromIndex 的歌曲移动到 toIndex（拖动排序用） */
    fun moveItem(fromIndex: Int, toIndex: Int) {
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

    internal fun togglePlayAt(index: Int) {
        if (index !in queueSongs.indices) return
        if (index == currentQueueIndex()) {
            val current = playerInstance
            if (miniPlayPauseShowsPause.value) return pausePlayback()
            if (current != null && current.playbackState != Player.STATE_ENDED && current.playerError == null &&
                current.currentMediaItem?.mediaId == queueSongs[index].stableKey) return resumePlayback()
        }
        playAt(index)
    }

    /** 跳转到队列中的指定位置并播放 */
    fun playAt(index: Int) {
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

    /** Refresh restored metadata without changing a stream or recording a new recent play. */
    suspend fun refreshCurrentPlaybackAvailability() = qualitySwitchMutex.withLock {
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
    suspend fun changePlaybackQuality(
        source: MusicSource,
        requested: PlaybackQuality,
    ): String? = qualitySwitchMutex.withLock {
        if (!source.supportsPlaybackQuality()) return@withLock "当前音源暂不支持切换音质"

        if (source == MusicSource.NETEASE) fusionPreparation.forget()
        val normalized = normalizePlaybackQuality(source, requested)
        val currentIndex = currentQueueIndex()
        val current = queueSongs.getOrNull(currentIndex) ?: _currentSong.value
        val switchingCurrent = current?.source == source && currentIndex in queueSongs.indices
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

    /**
     * Retains previously established catalog availability, entitlement denials, and upper quality
     * cap when switching qualities on the same song so unentitled tiers never flash back to bright.
     */
    private fun preserveKnownQualityState(previous: Song, updated: Song): Song {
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

    private inline fun <T> mutateQualityMediaItem(block: () -> T): T {
        qualityMediaItemMutationDepth++
        return try { block() } finally { qualityMediaItemMutationDepth-- }
    }

    /** 播放模式轮换：列表循环 → 随机播放 → 单曲循环 */
    fun cyclePlayMode() {
        historyPlaybackIntentEpoch++
        explicitPlayModeVersion++
        historyDayOriginalPlayMode = null
        applyPlayMode(nextPlayMode(_playMode.value), persist = true)
        persistCurrentQueue()
    }

    internal fun setPlayMode(mode: PlayMode) {
        if (_playMode.value == mode) return
        historyPlaybackIntentEpoch++
        explicitPlayModeVersion++
        historyDayOriginalPlayMode = null
        applyPlayMode(mode, persist = true)
        persistCurrentQueue()
    }

    private fun configureHistoryDayOrder(enabled: Boolean) {
        if (enabled) {
            if (historyDayOriginalPlayMode == null) historyDayOriginalPlayMode = _playMode.value
            applyPlayMode(PlayMode.LIST_LOOP, persist = false)
        } else restoreHistoryDayPlayMode()
    }

    private fun restoreHistoryDayPlayMode() {
        val original = historyDayOriginalPlayMode ?: return
        historyDayOriginalPlayMode = null
        applyPlayMode(original, persist = false)
    }

    private fun applyPlayMode(mode: PlayMode, persist: Boolean) {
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

    fun togglePlay() {
        if (deferStartupAction(action = ::togglePlay)) return
        playbackFailureNotices.clear()
        val activePlayer = player
        if (audioFadeController.isFadingOutToPause) {
            resumePlayback()
            return
        }
        if (miniPlayPauseShowsPause.value || activePlayer.isPlaying || _isPlaying.value || emptyTimelineResumeJob?.isActive == true) {
            pausePlayback()
        } else {
            resumePlayback()
        }
    }

    internal fun toggleMiniPlayback() {
        if (deferStartupAction(action = ::toggleMiniPlayback)) return
        if (miniPlayPauseShowsPause.value) pausePlayback() else resumePlayback()
    }

    /** Explicit pauses must cancel recovery even when focus has already paused ExoPlayer. */
    fun pausePlayback() = pausePlaybackInternal(immediate = false)

    private fun pausePlaybackInternal(immediate: Boolean) {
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

    fun stopPlayback() {
        cancelFusion()
        endListening(ListeningEndReason.STOP)
        neighborAudioRevision.value++
        pausePlaybackInternal(immediate = true)
        playerInstance?.stop()
        sharedAudioFocus.abandonFocus()
    }

    fun resumePlayback() {
        if (deferStartupAction(action = ::resumePlayback)) return
        if (_currentSong.value?.let { rejectQishuiPlayback(it, currentQueueIndex()) } == true) return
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
            isLocal = currentSongSnapshot.isLocal,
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
        if ((staleOnlineResume || recheckTrial) && currentSongSnapshot != null) {
            val notice = playbackFailureNotices.beginRecovery("正在重新获取播放地址...")
            val resumeAt = if (recheckTrial && activePlayer.playbackState == Player.STATE_ENDED) 0L else savedPosition
            if (refreshExpiredOnlineUrl(activePlayer, notice, forceResume = true, overridePositionMs = resumeAt)) {
                return
            }
            playbackFailureNotices.finishRecovery(notice)
        } else if (currentSongSnapshot != null && !urlFresh) {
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
    private fun resumePlaybackFromInterruption(p: ExoPlayer) {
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
            isLocal = song.isLocal,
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
        if (staleOnlineBuffer && song != null) {
            val notice = playbackFailureNotices.beginRecovery("正在恢复播放...")
            if (refreshExpiredOnlineUrl(p, notice, forceResume = true, overridePositionMs = savedPos)) {
                return
            }
            playbackFailureNotices.finishRecovery(notice)
        } else if (song != null && !urlFresh) {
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
    private fun publishRecoveryReadyProgress(activePlayer: ExoPlayer): Boolean {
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
    private fun resumeEmptyTimeline(activePlayer: ExoPlayer) {
        audioFadeController.cancelAll(activePlayer, restoreVolume = true)
        val recovery = planPlaybackTimelineRecovery(queueSongs, _currentSong.value?.stableKey, _positionMs.value, currentQueueIndex())
        if (recovery == null) {
            playbackFailureNotices.report("没有可恢复的歌曲，请重新选择歌曲")
            return
        }
        if (rejectQishuiPlayback(recovery.song, recovery.index)) return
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
                    // Consume any fresh URL already pre-warmed on foreground return (0 ms API wait!).
                    takeFreshPrewarmedOnlineUrl(targetUid, recovery.song) ?: run {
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
                        resolution.song ?: run {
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
                preservedTransitionPositionMs = progressOwner.positionMs
                pendingResumeSeekTarget = (playable.stableKey to progressOwner.positionMs).takeIf { progressOwner.positionMs > 1_500L }
                pendingResumeSeekIssued = false
                val resumedCacheKey = resolveStreamCacheKey(playable)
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

    /**
     * 设置定时停止播放；传入 null 取消。定时器属于全局播放器，离开播放页后仍然有效。
     * [finishCurrentTrack] 为 true 时，到点后等待当前曲完整结束再截断自动续播。
     */
    fun setSleepTimer(minutes: Int?, finishCurrentTrack: Boolean = false) {
        if (minutes == null || minutes <= 0) {
            ++sleepTimerGeneration
            sleepTimerJob?.cancel()
            sleepTimerJob = null
            playerInstance?.setPauseAtEndOfMediaItems(false)
            _sleepTimerState.value = _sleepTimerState.value.asInactive()
            return
        }
        val targetEpochMs = System.currentTimeMillis() + minutes * 60_000L
        scheduleSleepTimerCountdown(targetEpochMs, minutes, finishCurrentTrack)
    }

    /** 修改“播完本曲再停止”；若计时已到，关闭该选项会立即停止。 */
    fun setSleepTimerFinishCurrentTrack(enabled: Boolean) {
        val current = _sleepTimerState.value
        if (current.waitingForTrackEnd && !enabled) {
            completeSleepTimerStop(playerInstance)
            return
        }
        _sleepTimerState.value = current.copy(finishCurrentTrack = enabled)
    }

    /** Extends an active sleep timer from the Fluid Cloud / Live Update action without clearing finish-track preference. */
    fun extendSleepTimer(extraMinutes: Int) {
        if (extraMinutes <= 0) return
        val current = _sleepTimerState.value
        val now = System.currentTimeMillis()
        val remainingMs = if (current.waitingForTrackEnd) 0L else ((current.endEpochMs ?: now) - now).coerceAtLeast(0L)
        val extraMs = extraMinutes * 60_000L
        val targetEpochMs = now + remainingMs + extraMs
        val totalMinutes = ((remainingMs + extraMs + 59_999L) / 60_000L).toInt().coerceAtLeast(extraMinutes)
        scheduleSleepTimerCountdown(targetEpochMs, totalMinutes, current.finishCurrentTrack)
    }

    private fun scheduleSleepTimerCountdown(targetEpochMs: Long, durationMinutes: Int, finishCurrentTrack: Boolean) {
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

    fun next() = skipTrack(forward = true)

    fun previous() = skipTrack(forward = false)

    private fun skipTrack(forward: Boolean) {
        cancelFusion()
        val deferred = if (forward) ::next else ::previous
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

    private fun navigateLazyQueue(forward: Boolean): Boolean {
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

    internal fun acquireWordTimedLyricsClock() {
        wordTimedLyricsClockObservers.incrementAndGet()
    }

    internal fun releaseWordTimedLyricsClock() {
        wordTimedLyricsClockObservers.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
    }

    @Volatile
    private var cachedActiveMediaId: String? = null

    @androidx.annotation.MainThread
    internal fun readLyricPlaybackClockSample(
        songKey: String,
        out: MutableLyricPlaybackClockSample,
    ): Boolean {
        if (_currentSong.value?.stableKey != songKey) return false
        val active = playerInstance
        if (active != null && cachedActiveMediaId == songKey && !_onlineTransitionPending.value) {
            out.positionMs = active.currentPosition.coerceAtLeast(0L)
            out.isActuallyPlaying = active.isPlaying
            out.playbackSpeed = active.playbackParameters.speed
        } else {
            out.positionMs = _positionMs.value
            out.isActuallyPlaying = false
            out.playbackSpeed = 1f
        }
        return true
    }

    fun seekTo(ms: Long) {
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
        // Immediately yield any competing background neighbor prefetch so the seek owns 100% bandwidth.
        neighborAudioBufferCheck?.invoke()
        audioFadeController.onManualSeek(activePlayer)
        pendingManualSeekHold = target to (lastManualSeekAtElapsedMs + 1_200L)
        // If the track's signed URL expired during background pause and the user scrubs outside the
        // warm RAM buffer, swap in our already pre-warmed fresh URL immediately instead of waiting
        // for ExoPlayer to hit a 403/timeout on the stale CDN URL.
        val curIdx = currentQueueIndex()
        val curUid = curIdx.takeIf { it in queueItemUids.indices }?.let { queueItemUids[it] }
        if (activePlayer != null && curSong != null && !curSong.isLocal &&
            !hasFreshPrefetchedStreamUrl(curSong, curUid)
        ) {
            val curPos = activePlayer.currentPosition.coerceAtLeast(0L)
            val bufPos = activePlayer.bufferedPosition.coerceAtLeast(0L)
            val insideRamBuffer = target >= (curPos - 85_000L).coerceAtLeast(0L) && target <= bufPos - 1_000L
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

    fun seekBy(deltaMs: Long) {
        if (deferStartupAction(startsPlayback = false) { seekBy(deltaMs) }) return
        val position = playerInstance?.takeIf { it.mediaItemCount > 0 }?.currentPosition ?: _positionMs.value
        seekTo(position + deltaMs)
    }

    private fun updateCurrentSong() {
        val index = currentQueueIndex()
        _currentSong.value = if (index >= 0) queueSongs.getOrNull(index) else null
    }

    internal fun currentQueueIndex(): Int = lazyOnlineQueueIndex
        ?: playerInstance?.takeIf { it.mediaItemCount > 0 }?.currentMediaItemIndex
        ?: _currentSong.value?.let { current ->
            if (current.source == MusicSource.QQ) qqQueueTrackIndex(queueSongs, current)
            else queueSongs.indexOfFirst { it.stableKey == current.stableKey }
        } ?: -1

    internal suspend fun prefetchNeighborAudio(song: Song): Boolean = withContext(Dispatchers.Main.immediate) {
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
        val authority = readNeighborAudioAuthority(song) ?: return@withContext false
        if (targetUids.any { uid ->
                neighborAudioResolutions[uid]?.let { it.isUsableFor(song) && it.authority == authority } == true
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
        val cacheKey = neighborAudioKey(playable, authority) ?: return@withContext false
        val uri = playable.contentUri
        val headers = playable.remoteHeaders.takeIf {
            playable.source == MusicSource.PLUGIN || playable.source == MusicSource.QISHUI || playable.source == MusicSource.BODIAN
        }.orEmpty()
        val download: suspend () -> Boolean = { cacheNeighborAudio(context, httpClients, uri, headers, cacheKey) }
        val cached = neighborAudioTransfer.withLock {
            if (readNeighborAudioAuthority(playable) != authority || !stillANeighbor() || !neighborAudioHasBufferHeadroom()) {
                return@withLock false
            }
            var result = cacheNeighborAudioAttempt(download)
            // Keep this queue slot while the current track refills. The next attempt uses
            // the same scoped resource after the cancelled writer has finished cleaning up.
            while (result == null && awaitNeighborAudioHeadroom(::samePlaybackScope)) {
                if (readNeighborAudioAuthority(playable) != authority || !stillANeighbor()) return@withLock false
                if (neighborAudioHasBufferHeadroom()) result = cacheNeighborAudioAttempt(download)
            }
            result == true
        }
        if (!cached) return@withContext false
        if (readNeighborAudioAuthority(playable) != authority || !stillANeighbor()) return@withContext false

        val result = NeighborAudioResolution(
            targetIdentity = targetIdentity,
            song = if (playable.source == MusicSource.PLUGIN) song else playable,
            authority = authority,
            cacheKey = cacheKey,
            completedAtMs = SystemClock.elapsedRealtime(),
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
    private suspend fun cacheNeighborAudioAttempt(download: suspend () -> Boolean): Boolean? = coroutineScope {
        val transfer = async(start = CoroutineStart.LAZY) { download() }
        var yielded = false
        neighborAudioBufferCheck = {
            if (transfer.isActive && playerInstance?.isPlaying == true &&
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

    private suspend fun awaitNeighborAudioHeadroom(samePlaybackScope: () -> Boolean): Boolean {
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

    private fun neighborAudioHasBufferHeadroom(minimum: Long = NEIGHBOR_AUDIO_START_BUFFER_MS): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastManualSeekAtElapsedMs > 0L && (now - lastManualSeekAtElapsedMs) < 3_500L) {
            return false
        }
        if (lastManualResumeAtElapsedMs > 0L && (now - lastManualResumeAtElapsedMs) < 3_500L) {
            return false
        }
        val active = playerInstance ?: return false
        return !active.playWhenReady || _currentSong.value?.isLocal == true ||
            active.totalBufferedDuration >= minimum ||
            active.duration > 0L && active.bufferedPosition >= active.duration - 1_000L
    }

    private fun NeighborAudioResolution.isUsableFor(song: Song): Boolean =
        targetIdentity == song.neighborAudioIdentity() &&
            isPrefetchedOnlineUrlFresh(completedAtMs, SystemClock.elapsedRealtime(),
                minOf(NEIGHBOR_AUDIO_MAX_AGE_MS, sourceOnlineUrlMaxAgeMs(song.source)))

    private suspend fun liveNeighborAudioResolution(index: Int, target: Song): NeighborAudioResolution? {
        val uid = queueItemUids.getOrNull(index) ?: return null
        val candidate = neighborAudioResolutions[uid]?.takeIf { it.isUsableFor(target) } ?: return null
        if (readNeighborAudioAuthority(target) != candidate.authority) return null
        return candidate.takeIf { queueItemUids.getOrNull(index) == uid && it.isUsableFor(target) }
    }

    private suspend fun resolveStreamCacheKey(song: Song): String? {
        if (!song.canPrefetchNeighborAudio() || song.source == MusicSource.PLUGIN) return null
        val authority = readNeighborAudioAuthority(song) ?: return null
        return neighborAudioKey(song, authority)
    }

    private fun resolveCachedStreamKeySync(song: Song): String? {
        if (!song.canPrefetchNeighborAudio() || song.source == MusicSource.PLUGIN) return null
        val authority = cachedAudioAuthorityBySource[song.source] ?: return null
        return neighborAudioKey(song, authority)
    }

    /** Only the digest crosses the player/cache boundary. Never log the authority inputs. */
    private suspend fun readNeighborAudioAuthority(song: Song): String? {
        if (!song.canPrefetchNeighborAudio()) return null
        return try {
            val account = when (song.source) {
                MusicSource.NETEASE -> {
                    val session = neteaseAccounts.session.first()
                    accountFingerprint(session?.profile?.userId?.toString().orEmpty(), session?.cookie.orEmpty(),
                        session?.profile?.vipType?.toString().orEmpty(), session?.profile?.svipActive.toString())
                }
                MusicSource.QQ -> {
                    val session = platformAccounts.session(song.source).first() ?: return null
                    accountFingerprint(session.userId, session.credentialGeneration, session.loggedIn.toString(),
                        session.vipKnown.toString(), session.vipType.toString(), session.writeReady.toString())
                }
                MusicSource.KUGOU, MusicSource.BODIAN -> {
                    val session = platformAccounts.session(song.source).first()
                    accountFingerprint(session?.userId.orEmpty(), platformAccounts.cookieOrNull(song.source).orEmpty(),
                        session?.vipType?.toString().orEmpty(), session?.loggedIn.toString())
                }
                MusicSource.QISHUI -> {
                    val session = platformAccounts.session(song.source).first()
                    accountFingerprint(
                        session?.userId.orEmpty(),
                        session?.credentialGeneration.orEmpty(),
                        session?.loggedIn.toString(),
                        session?.vipKnown.toString(),
                        session?.vipType?.toString().orEmpty(),
                    )
                }
                MusicSource.PLUGIN -> {
                    val id = song.pluginId ?: return null
                    val plugin = musicPlugins.store.plugins.value.firstOrNull { it.manifest.id == id && it.enabled }
                        ?: return null
                    val scope = musicPlugins.liveMetadataCacheScope(id) ?: return null
                    accountFingerprint(scope, plugin.contentHash, musicPlugins.store.setting(id, "songPlaybackQuality"))
                }
                else -> return null
            }
            val quality = if (song.source.supportsPlaybackQuality()) {
                settingsRepository.playbackQuality(song.source).first().name
            } else "default"
            val result = accountFingerprint(song.sourceIdentity, account, quality, autoAdaptQualityEnabled.toString())
            cachedAudioAuthorityBySource[song.source] = result
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun readPlaybackPrefetchNeighbors(): PlaybackPrefetchNeighbors {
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

    private fun nextLazyQueueIndex(currentIndex: Int): Int =
        if (_playMode.value == PlayMode.SHUFFLE) {
            onlineShuffleNavigator.next(queueSongs.size, currentIndex)
        } else {
            nextOnlineQueueIndex(queueSongs.size, currentIndex)
        }

    private fun previousLazyQueueIndex(currentIndex: Int): Int =
        if (_playMode.value == PlayMode.SHUFFLE) {
            onlineShuffleNavigator.previous(queueSongs.size, currentIndex)
        } else {
            (currentIndex - 1 + queueSongs.size) % queueSongs.size
        }

    private fun resetOnlineShuffleNavigation() {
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

    private fun startPositionTicker() {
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
                neighborAudioBufferCheck?.invoke()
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

    private fun startPendingFadeIfCurrent(p: ExoPlayer) {
        if (p !== playerInstance || suppressPendingAutoplay || _onlineTransitionPending.value ||
            _qualitySwitching.value || pendingQueueResolution?.isActive == true ||
            emptyTimelineResumeJob?.isActive == true || startupRestoreJob?.isActive == true
        ) return
        audioFadeController.startPendingFadeIfPlaying(p)
    }

    // Only the player thread mutates these fields. Each rendering deck owns its own port.
    private val fusionPorts = java.util.WeakHashMap<ExoPlayer, FusionPort>()
    internal fun audibleStageBridge() = playerInstance?.let { fusionPorts[it]?.audibleStage() }

    /** True only while an audible AutoMix / dual-deck transition bridge is actively rendering right now. */
    internal fun isActivelyMixingBridge(): Boolean =
        audioFadeController.isOverlapCrossfadeActive || mixTail != null || fusionPair?.port?.mixing == true

    /** True only when the visual bridge actually needs sampling on this frame:
     * active overlap/mixing, a newly-armed/updated offer awaiting prefetch, or stale bridge cleanup. */
    internal fun shouldSampleLyricBridge(
        bridge: com.songguomusic.app.lyrics.PlayerLyricBridge,
        queue: List<Song>,
    ): Boolean {
        if (audioFadeController.isOverlapCrossfadeActive || mixTail != null) return true
        val pair = fusionPair?.takeIf(::ownsFusion)
        if (pair == null) return bridge.hasActivePair
        val port = pair.port
        if (port.mixing) return true
        if (port.offered.get() != null) {
            return bridge.needsOfferSample(pair.from, pair.to, recentAccountRevision.value, queue)
        }
        return bridge.hasActivePair
    }

    internal fun visualHandoff(): VisualHandoff? {
        audioFadeController.visualOverlap()?.let { overlap ->
            val artwork = overlap.artwork
                ?: queueSongs.firstOrNull { it.stableKey == overlap.to }?.albumArtUri?.toString()
            return if (artwork != overlap.artwork) overlap.copy(artwork = artwork) else overlap
        }
        val tail = mixTail?.takeIf { it.port === playerInstance?.let(fusionPorts::get) && it.port.mixing }
        if (tail != null) return tail.visual?.atAudibleTime(tail.port.audibleMs)
        val pair = fusionPair?.takeIf(::ownsFusion) ?: return null
        // An armed offer can prefetch B, but decoder pre-read must never move the image.
        val port = pair.port
        return when {
            port.mixing -> pair.visual?.atAudibleTime(port.audibleMs)
            port.offered.get() != null -> pair.visual
            else -> null
        }
    }

    private class FusionPair(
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
    private var fusionPair: FusionPair? = null
    private var fusionFailedPairKey: String? = null

    // The title can switch to B several seconds before the bridge ends. Retain
    // only the presentation metadata and the existing port, never the PCM offer.
    private class MixTail(val port: FusionPort, val title: String, val enhanced: Boolean, val kind: MixKind, val visual: VisualHandoff?)
    private var mixTail: MixTail? = null
    private var lastMixEndedAtMs = 0L
    private var fusionLookaheadJob: Job? = null
    private var fusionLookaheadKey: String? = null

    private fun cancelFusionLookahead() {
        fusionLookaheadJob?.cancel()
        fusionLookaheadJob = null
        fusionLookaheadKey = null
    }

    private fun isLookaheadSystemHealthy(): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return true
        if (pm.isPowerSaveMode) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) return false
        return true
    }

    private fun peekLookaheadNextPair(p: ExoPlayer, secondIndex: Int): Pair<Int, Song>? {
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

    private fun scheduleFusionLookahead(pair: FusionPair, secondSong: Song) {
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

    private fun publishMixStatus() {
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

    private fun cancelFusion(realign: Boolean = false, retrying: Boolean = false) {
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

    private fun ownsFusion(pair: FusionPair): Boolean =
        fusionPair === pair && pair.player === playerInstance &&
            queueItemUids.getOrNull(pair.index) == pair.from && queueItemUids.getOrNull(pair.next) == pair.to &&
            audioFadeController.transitionMode == AudioTransitionMode.SMART &&
            _playMode.value == pair.mode && pair.mode != PlayMode.REPEAT_ONE &&
            (!pair.online || mutableRecentAccountRevision.value == pair.accountRevision) &&
            !_sleepTimerState.value.waitingForTrackEnd

    // A cache hit is usable only after both sources authorize their current rendition.
    private suspend fun fusionCacheKey(a: Song,b: Song,durationUs: Long): String? {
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
    private fun updateLiveHandover(pair: FusionPair, next: Song, remainingMs: Long) {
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
    private suspend fun fusionAnalysisTrack(uid: String, song: Song): Song? {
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

    private fun prepareFusion(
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
        // First let the audible stream fill briefly so we never starve startup or
        // analyze items the listener rapidly skips through, without wasting 8 s waiting.
        if (p.currentPosition < 1_000L || (online && p.totalBufferedDuration < 3_500L &&
                p.bufferedPosition < p.duration - 1_000L)) return false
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
                    val item = ready.toMediaItem(resolveCachedStreamKeySync(ready))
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
    private suspend fun enhanceFusion(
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
    private fun commitFusion(p: ExoPlayer, item: MediaItem?, reason: Int): Boolean {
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
        preservedTransitionPositionMs = p.currentPosition.coerceAtLeast(0L)
        if (mixed && pair.port.acceptedFrames > 0 && pair.report.receipt.isEmpty()) {
            pair.report.receipt = "播放器已接收 · ${pair.kind.displayName()}"
            pair.report.publish()
        }
        if (pair.port.mixing) mixTail = MixTail(pair.port, queueSongs[pair.next].title, pair.enhanced, pair.kind, pair.visual)
        publishMixStatus()
        if (mixed) Log.i(TAG, "Fusion transition online=${pair.online} positionMs=$preservedTransitionPositionMs")
        return true
    }

    internal fun sessionQueueIndex(physicalIndex: Int): Int =
        fusionPair?.takeIf { physicalIndex == 1 && it.appended != null }?.next ?: physicalIndex

    private fun peekNextTrackForCrossfade(p: ExoPlayer): Pair<Int, Song>? {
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
    private fun evaluateCrossfadeWindow(p: ExoPlayer): Long? {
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
        if (lazyIndex != null && !nextSong.isLocal &&
            nextSong.source != MusicSource.SPOTIFY && unavailableQueueRow(nextSong, nextIndex) == null
        ) {
            val nextUid = queueItemUids.getOrNull(nextIndex)
            val hasFreshUrl = hasFreshPrefetchedStreamUrl(nextSong, nextUid)
            val expectedAuthority = cachedAudioAuthorityBySource[nextSong.source]
            val alreadyCached = nextUid != null && neighborAudioResolutions[nextUid]?.let { res ->
                res.isUsableFor(nextSong) && (expectedAuthority == null || res.authority == expectedAuthority)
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
            val expectedOnlineAuth = cachedAudioAuthorityBySource[nextSong.source]
            val onlineCached = nextUid.let {
                neighborAudioResolutions[it]?.takeIf { res ->
                    res.isUsableFor(nextSong) && (expectedOnlineAuth == null || res.authority == expectedOnlineAuth)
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
                val mediaItem = readySong.toMediaItem(readyCacheKey ?: resolveCachedStreamKeySync(readySong))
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

    /**
     * Resets per-track error/retry state that `onMediaItemTransition` and `STATE_READY` skipped
     * because the pre-armed incoming crossfade deck prepared before becoming `playerInstance`.
     */
    private fun resetPerTrackRecoveryStateOnPromotion() {
        playbackFailureNotices.clear()
        fusionFailedPairKey = null
        onlineRefreshAttemptKey = null
        onlineRefreshAttemptCount = 0
        offloadFallbackSongKey = null
        softwareFallbackSongKey = null
        pendingResumeSeekTarget = null
        pendingResumeSeekIssued = false
        stallWatchRecoveryAttempts = 0
        mediaFailureChain = null
        healthyPlaybackSince = 0L
        prematureEndRecoveryKey = null
        prematureEndRecoveryCount = 0
        resetStallWatchdog()
    }

    private fun evaluatePlaybackStallWatchdog(p: ExoPlayer) {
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
            isLocal = song.isLocal,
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
                if (!song.isLocal) {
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

    private fun publishPlayingProgress(p: ExoPlayer, background: Boolean = false) {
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

    /** Read on the player thread by `dumpsys activity service`; never creates a player. */
    internal fun describePlaybackRuntime(): String {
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
    suspend fun flushForLocalBackup() = listeningManagementMutex.withLock {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val before = captureListeningState()
            submitListening(before, listeningClock.now(), ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.CHECKPOINT, before))
            listeningRecorder.flush()
            playerInstance?.let { flushPendingStats(_currentSong.value?.stableKey, it)?.await() }
            persistCurrentQueue()?.await()
        }
    }

    private fun flushPendingStats(songStableKey: String?, player: ExoPlayer): Deferred<Unit>? {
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

    private fun startPlaybackService() {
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

    private fun captureShuffleOrder(source: ExoPlayer): androidx.media3.exoplayer.source.ShuffleOrder? {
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

    internal fun onPlaybackServiceStartRejected() {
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

    /**
     * Recovers once from hardware DSP offload / dead AudioTrack / vendor HW codec failures at the
     * exact current position by disabling offload (and falling back to software decoder on codec
     * errors) before surfacing a failure.
     */
    private fun tryRecoverDecoderOrAudioSinkError(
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
            preservedTransitionPositionMs = resumeAt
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

    /** Reuse the same occurrence walk after URL refresh / MediaStore recovery has failed.
     * No suspend before the ownership check and dispatch. Native local queues keep their shuffle order. */
    private fun advanceAfterMediaFailure(p: ExoPlayer, index: Int, playIntent: Boolean): Boolean {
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

    /**
     * Handles missing, moved, corrupt, or permission-denied local files: tries one MediaStore
     * re-lookup, prompts clearly on storage permission denial, and skips to the next valid track
     * during continuous playback only if the user enabled skipping.
     */
    private fun handleLocalPlaybackError(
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

    /** 网易云及各在线源直链过期或切网瞬断时自动刷新并从原进度续播（单曲最多重试 3 轮）。 */
    private fun refreshExpiredOnlineUrl(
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
        if (song.isLocal || unavailableQueueRow(song, index) != null) return false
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
                bypassDiskCache = bypassDiskCache || priorAttempts >= 2,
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
        val freshTarget = song.restoredQueueMetadata().copy(remoteStreamUrl = null)
        val prewarmedSong = takeFreshPrewarmedOnlineUrl(itemUid, song)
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
                        try { remoteMusicRepository.resolvePlayback(freshTarget) }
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
                val refreshed = resolution?.song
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
                preservedTransitionPositionMs = resumeAt
                pendingResumeSeekTarget = (refreshed.stableKey to resumeAt).takeIf { resumeAt > 1_500L }
                pendingResumeSeekIssued = false
                if (p.playbackState != Player.STATE_IDLE) {
                    // Tear down any frozen AudioTrack / MediaCodec / stalled HTTP loader before re-preparing
                    // so replaceMediaItem() never reuses a dead socket or stuck decoder after long background pause.
                    p.stop()
                }
                // On a 2nd+ recovery attempt for the same song, evict & bypass disk cache so a
                // mismatched or partially poisoned disk span can never trap playback retries.
                val refreshedCacheKey = if (bypassDiskCache || onlineRefreshAttemptCount >= 2) {
                    if (rawCacheKey != null) {
                        scope.launch { evictNeighborAudioCache(context, rawCacheKey) }
                    }
                    null
                } else {
                    rawCacheKey
                }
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
                    playerInstance?.let(::startPendingFadeIfCurrent)
                    wakePositionTicker()
                    publishMiniPlayPause()
                }
            }
        }
        return true
    }

    /** 用户主动恢复/切歌时解除定时器对旧异步请求的播放拦截。 */
    private fun prepareForExplicitPlayback() {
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

    /** 所有立即停止和曲末停止共用同一收口，避免旧解析协程把播放重新拉起。 */
    private fun completeSleepTimerStop(targetPlayer: ExoPlayer?) {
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

    private fun SleepTimerState.asInactive(): SleepTimerState = copy(
        endEpochMs = null,
        waitingForTrackEnd = false,
    )
}

private fun Song.canPrefetchNeighborAudio(): Boolean =
    !isLocal && source != MusicSource.SPOTIFY && !isTrial && qishuiPlayback == null && !usesPrivatePlaybackAccount &&
        externalPlaybackUri.isNullOrBlank() && durationMs > 0L

private fun Song.neighborAudioIdentity(): String = "$stableKey\u0000${platformData["album_audio_id"].orEmpty()}"

private fun neighborAudioKey(song: Song, authority: String): String? {
    if (!song.canPrefetchNeighborAudio()) return null
    val raw = song.remoteStreamUrl ?: return null
    val parsed = raw.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() } ?: return null
    val streamType = (song.platformData["pluginStreamType"] ?: song.platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY])
        .orEmpty().lowercase()
    val ext = parsed.encodedPath.lowercase().substringAfterLast('.', "")
    if (ext in setOf("m3u", "m3u8", "mpd", "ism", "isml") ||
        streamType in setOf("hls", "dash", "smoothstreaming", "m3u8", "mpd", "application/vnd.apple.mpegurl", "application/dash+xml")) return null
    // Key by stable track identity + account authority + quality + container extension (omitting
    // rotating CDN mirrors & ephemeral query tokens!) so streamed bytes written to SimpleCache
    // stay reusable across Next -> Prev revisits, replays, and signed URL refreshes.
    val safeExt = ext.takeIf { it.length in 2..5 }.orEmpty()
    val fingerprint = accountFingerprint(
        song.neighborAudioIdentity(),
        authority,
        song.requestedPlaybackQuality?.name.orEmpty(),
        song.resolvedPlaybackQuality?.name.orEmpty(),
        song.platformData[PLAYBACK_QUALITY_BITRATE_KEY].orEmpty(),
        streamType,
        safeExt,
    )
    return STREAM_AUDIO_CACHE_KEY_PREFIX + fingerprint
}

private fun accountFingerprint(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (field in fields) {
        val bytes = field.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
        digest.update(0.toByte())
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

@UnstableApi
private fun Song.toMediaItem(neighborCacheKey: String? = null): MediaItem =
    MediaItem.Builder()
        .setMediaId(stableKey)
        .setUri(contentUri)
        .setCustomCacheKey(neighborCacheKey)
        .setTag(
            remoteHeaders
                .takeIf { source == MusicSource.PLUGIN || (source == MusicSource.QISHUI && qishuiPlayback != null) ||
                    ((source == MusicSource.QISHUI || source == MusicSource.BODIAN) && it.isNotEmpty()) }
                // Even an expired grant must stay on the DRM path. The callback rechecks scope and expiry.
                ?.let { headers -> PlaybackHttpRequest(headers, qishuiPlayback?.takeIf { source == MusicSource.QISHUI }) },
        )
        .setMimeType(
            pluginStreamMimeType(
                platformData["pluginStreamType"] ?: platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY],
            ),
        )
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(albumArtUri)
                .setExtras(android.os.Bundle().apply { putString(SYSTEM_FAVORITE_ROW_KEY, platformRowKey()) })
                .build()
        )
        .build()
