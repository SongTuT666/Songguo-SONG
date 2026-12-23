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
import com.songguomusic.app.data.prefs.PlaylistResumePoint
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


/**
 * 全局播放控制器：持有唯一的 ExoPlayer 实例，
 * 向 UI 暴露播放状态（当前歌曲 / 播放进度 / 队列 / 频谱）。
 */
@UnstableApi
internal class MutableLyricPlaybackClockSample(
    var positionMs: Long = 0L,
    var isActuallyPlaying: Boolean = false,
    var playbackSpeed: Float = 1f,
    var isBuffering: Boolean = false,
    var seekRevision: Long = 0L,
)

@Singleton
class PlayerController @Inject constructor(
    @ApplicationContext internal val context: Context,
    val spectrumProcessor: SpectrumProcessor,
    internal val recentDao: RecentDao,
    internal val playbackSessionRepository: PlaybackSessionRepository,
    internal val settingsRepository: SettingsRepository,
    private val listeningRecords: ListeningRecordRepository,
    internal val neteaseAccounts: NeteaseAccountRepository,
    internal val platformAccounts: PlatformAccountRepository,
    internal val musicRepository: MusicRepository,
    internal val remoteMusicRepository: RemoteMusicRepository,
    internal val startupFavoriteRestorer: StartupFavoriteRestorer,
    internal val httpClients: SongHttpClients,
    internal val musicPlugins: MusicPluginRepository,
    internal val offlineAudioCacheIndex: OfflineAudioCacheIndex,
    internal val networkQualityAdvisor: NetworkQualityAdvisor,
    internal val lyricsRepository: dagger.Lazy<LyricsRepository>,
    internal val platformDiscovery: dagger.Lazy<com.songguomusic.app.data.remote.PlatformDiscoveryRepository>,
    internal val fluidLiveUpdates: dagger.Lazy<FluidLiveUpdateCoordinator>,
) {


    /** 服务销毁时会 release 并置空；下次访问时按需重建 */
    @Volatile
    internal var playerInstance: ExoPlayer? = null
    @Volatile
    internal var activeAudioRenderer: PreferredAudioRenderer? = null
    @Volatile
    internal var offloadFallbackSongKey: String? = null
    @Volatile
    internal var softwareFallbackSongKey: String? = null
    internal var playbackWakeMode = C.WAKE_MODE_NETWORK
    internal var internalFocusToggleDepth = 0
    internal var internalFocusPauseDepth = 0
    internal var onlineRefreshGeneration = 0L
    internal var onlineRefreshHoldingForeground = false
    internal var onlineRefreshAttemptCount = 0
    internal var preservedTransitionPositionMs: Pair<String, Long>? = null
    internal var pendingSeekPositionMs: Long? = null
    internal var pendingResumeSeekTarget: Pair<String, Long>? = null
    internal var pendingResumeSeekIssued = false
    internal data class ManualSeekHold(
        val songKey: String,
        val targetMs: Long,
        val deadlineMs: Long,
    )

    internal var pendingManualSeekHold: ManualSeekHold? = null
    internal var lastPausedAtElapsedMs: Long = 0L
    @Volatile internal var lastManualSeekAtElapsedMs: Long = 0L
    internal var lastManualResumeAtElapsedMs: Long = 0L
    @Volatile internal var lyricClockSeekRevision: Long = 0L
    @Volatile internal var livePlaybackStarvedOrBuffering: Boolean = false
    internal val prewarmedOnlineUrls = HashMap<String, Pair<Song, Long>>()
    internal var prewarmOnlineUrlKey: String? = null
    internal var prewarmOnlineUrlJob: Job? = null
    internal val cachedAudioAuthorityBySource = java.util.concurrent.ConcurrentHashMap<MusicSource, String>()
    internal var stallWatchStartMs: Long = 0L
    internal var stallWatchKey: String = ""
    internal var stallWatchLastBufferedMs: Long = -1L
    internal var stallWatchLastPositionMs: Long = -1L
    internal var stallWatchPositionFrozenSinceMs: Long = 0L
    internal var stallWatchRecoveryAttempts: Int = 0
    internal var skipUnavailable = false
    // An audio item can resolve successfully and then fail before its first playable samples.
    // Retain the same visited occurrences through that hand-off, including mixed local/online queues.
    internal var mediaFailureChain: UnavailableQueueAdvance? = null
    internal var healthyPlaybackSince = 0L
    internal var pausedByAudioFocusLoss = false
    internal var prematureEndRecoveryKey: String? = null
    internal var prematureEndRecoveryCount: Int = 0
    @Volatile internal var lastPauseReason: String = "none"
    @Volatile internal var lastPauseEventElapsedMs: Long = 0L
    internal var onPrimaryPlayerSwapped: ((ExoPlayer) -> Unit)? = null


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

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val _crossfadeForegroundHold = MutableStateFlow(false)
    internal val crossfadeForegroundHold = _crossfadeForegroundHold.asStateFlow()
    internal val audioFadeController = PlaybackAudioFadeController(
        scope,
        onOverlapStateChanged = { syncCrossfadeForegroundHold() },
    )
    internal val sharedAudioFocus = SharedAudioFocusManager(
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
    internal val usbBitPerfect = UsbBitPerfectController(context)
    internal val usbBitPerfectStatus: StateFlow<UsbBitPerfectStatus> = usbBitPerfect.status
    internal val outputDeviceMonitor = AudioOutputDeviceMonitor(context)
    internal val activeAudioOutputDevice: StateFlow<AudioOutputDeviceInfo> = outputDeviceMonitor.activeDevice
    internal fun refreshAudioOutputDevice() = outputDeviceMonitor.refreshNow()
    internal val offlineCachedEntries: StateFlow<List<CachedAudioEntry>> = offlineAudioCacheIndex.completeEntries
    internal val storageUsageBreakdown: StateFlow<StorageUsageBreakdown> = offlineAudioCacheIndex.storageUsage
    internal val _audioSourceSwitching = MutableStateFlow(false)
    val audioSourceSwitching: StateFlow<Boolean> = _audioSourceSwitching.asStateFlow()
    internal val dspSinks = java.util.Collections.synchronizedMap(
        java.util.WeakHashMap<ExoPlayer, AudiophileDspAudioSink>(),
    )
    @Volatile internal var audiophileSettings = AudiophileAudioSettings()
    @Volatile internal var autoAdaptQualityEnabled = false
    @Volatile internal var deviceAutoProfileEnabled = false
    @Volatile internal var deviceAutoProfileInitialized = false
    @Volatile internal var lastAppliedDeviceProfileKey: String? = null
    internal val programmaticProfileApplyMutex = Mutex()
    @Volatile internal var applyingDeviceProfile = false
    internal val pendingProgrammaticProfileTuples =
        ArrayDeque<Triple<ParametricEqConfig, LoudnessNormalizationMode, Boolean>>()
    internal val _realAudioStreamInfo = MutableStateFlow<RealAudioStreamInfo?>(null)
    internal val realAudioStreamInfo: StateFlow<RealAudioStreamInfo?> = _realAudioStreamInfo.asStateFlow()

    @Volatile internal var cachedAudioDecoderPreference: AudioDecoderPreference? = null
    internal val audioDecoderPreference = settingsRepository.audioDecoderPreference
        .onEach { cachedAudioDecoderPreference = it }
        .stateIn(scope, SharingStarted.Eagerly, null)
    internal val _activeAudioDecoder = MutableStateFlow<ActiveAudioDecoder?>(null)
    internal val activeAudioDecoder = _activeAudioDecoder.asStateFlow()


    internal val checkpointWriter = OrderedPlaybackCheckpointWriter(scope)
    internal val positionTickerWakeups = Channel<Unit>(Channel.CONFLATED)
    internal val wordTimedLyricsClockObservers = java.util.concurrent.atomic.AtomicInteger(0)
    internal val neighborAudioTransfer = Mutex()
    internal var neighborAudioBufferCheck: (() -> Unit)? = null
    @Volatile internal var positionTickerIntervalMs = PlaybackClockCadence.PLAYING_INTERVAL_MS
    @Volatile internal var positionTickerChecks = 0L
    @Volatile internal var positionTickerIdleSamplesSkipped = 0L
    internal var startupRestoreJob: Job? = null
    internal var startupPreviewKey: String? = null
    internal val startupActions = StartupPlaybackActions()
    internal var interruptionSettings = PlaybackInterruptionSettings()
    internal var interruptionHandler: PlaybackInterruptionHandler? = null
    internal val _interruptionResumePending = MutableStateFlow(false)
    internal val interruptionResumePending = _interruptionResumePending.asStateFlow()
    internal val queueSongs = mutableListOf<Song>()
    /** Distinct playback items, including repeated copies of the same source/song. */
    internal val queueItemUids = mutableListOf<String>()
    internal val queueUrlResolvedAtMs = HashMap<String, Long>()
    internal val conflictingQishuiItemUids = mutableSetOf<String>()
    internal val listeningProcessId = UUID.randomUUID().toString()
    internal var queueItemUidSequence = 0L
    internal val listeningClock = ListeningClock {
        ListeningTime(SystemClock.elapsedRealtime(), System.currentTimeMillis(), ZoneId.systemDefault().id)
    }
    @Volatile
    internal var listeningDeviceScope: String? = null
    internal var listeningInputSequence = 0L
    internal var listeningGeneration = 0L
    internal var lastListeningState: ListeningPlaybackState? = null
    internal var lastListeningTime: ListeningTime? = null
    internal var lastPluginPlayedItem: String? = null
    internal var lastQishuiPlayedItem: String? = null
    // Application-scoped, like this singleton. Explicit system changes must be
    // recorded while paused even when ordinary health samples are unchanged.
    private val listeningClockChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { submitListening() }
    }
    internal var listeningSemanticPending = false
    internal var listeningEnded = false
    internal val listeningManagementMutex = Mutex()
    internal val listeningAccountScopes = MusicSource.entries.filter { it != MusicSource.LOCAL }
        .associateWith<MusicSource, ListeningAccountScope> { ListeningAccountScope.Unresolved(it.name) }.toMutableMap()
    internal val listeningRecorder = PlaybackListeningRecorder(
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

    internal var lastProgressSaveMonotonicMs = 0L
    internal var onlineRefreshAttemptKey: String? = null
    internal var emptyTimelineResumeJob: Job? = null
    internal var emptyTimelineRecoveryProgress: PlaybackRecoveryProgress? = null
    internal var releasedPlayerDuration: PlaybackRecoveryDuration? = null
    /** Non-null when Media3 holds only the current item while [queueSongs] holds the full online queue. */
    internal var lazyOnlineQueueIndex: Int? = null
        set(value) {
            val enteringLazyQueue = field == null && value != null
            field = value
            // The single native item can still be local while the next song needs a URL.
            if (enteringLazyQueue) updatePlaybackWakeMode(C.WAKE_MODE_NETWORK)
        }
    internal val onlineShuffleNavigator = ShuffleQueueNavigator()
    internal var lazyOnlineQueueRequest = 0L
    internal var personalFmQueueEpoch = 0L
    internal var personalFmExtendJob: Deferred<Int>? = null
    internal var personalFmTailAdvanceJob: Job? = null
    internal var personalFmLastFailedAtElapsedMs = 0L
    internal var queueAdvance: UnavailableQueueAdvance? = null
    internal var qqPlaybackAccount: PlatformSession? = null
    internal var qishuiLoginActive = false
    internal var qqPlaybackAccountObserved = false
    internal val qqPlaybackReads = QqPlaybackAccountReads()
    internal var qqAwaitingInstallRequest: Long = -1L
    internal val qqPlaybackAccountRevision get() = qqPlaybackReads.revision
    // NETEASE can share a matching in-flight URL read; QQ and KUGOU reads are independent.
    // Spotify is deliberately excluded because its resolver starts external playback.
    internal var pendingQueueResolution: Job? = null
    internal var pendingQueueResolutionKey: String? = null
    internal var pendingQueueResolutionSharesFlight = false
    internal val pendingQueuePrefetch = mutableMapOf<Job, Pair<String, Boolean>>()
    internal val crossfadePrefetch = CrossfadePrefetchGate()
    internal var firstOnlineQueuePrefetchUid: String? = null
    internal var firstStreamReconnect: Job? = null
    internal var suppressPlayNextCheckpoint = false
    internal var historyPlaybackIntentEpoch = 0L
    internal var sleepTimerJob: Job? = null
    internal var sleepTimerGeneration = 0L
    internal var suppressPendingAutoplay = false
    internal var explicitPauseRevision = 0L
    internal var playModeRestoreJob: Job? = null
    internal var explicitPlayModeVersion = 0L
    internal var historyDayOriginalPlayMode: PlayMode? = null
    internal val qualitySwitchMutex = Mutex()
    // Media3 can synchronously report ENDED/position=0 while replacing the current
    // resource. Those callbacks are not a track boundary. Never hold this across
    // URL resolution or DataStore suspension, where a real track end still counts.
    internal var qualityMediaItemMutationDepth = 0
    internal var decoderReconfigMutationDepth = 0
    internal var crossfadeAdvancingTrack = false
    internal var playbackServiceAttached = false

    internal val _onlineTransitionPending = MutableStateFlow(false)
    internal val onlineTransitionPending = _onlineTransitionPending.asStateFlow()
    internal var miniReplacementRequest: Long? = null

    internal val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    internal val _sessionMetadataReady = MutableStateFlow(false)
    /** Local queue and confirmed favourite snapshot restored; does not wait for streaming URLs. */
    val sessionMetadataReady: StateFlow<Boolean> = _sessionMetadataReady.asStateFlow()

    internal val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()
    internal val _miniPlayPauseShowsPause = MutableStateFlow(false)
    internal val miniPlayPauseShowsPause: StateFlow<Boolean> = _miniPlayPauseShowsPause.asStateFlow()


    internal val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()
    internal val _mixStatus = MutableStateFlow<MixStatus?>(null)
    val mixStatus: StateFlow<MixStatus?> = _mixStatus.asStateFlow()

    internal val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    internal val _queue = MutableStateFlow<List<Song>>(emptyList())
    val queue: StateFlow<List<Song>> = _queue.asStateFlow()

    /** 当前队列来源（如「我喜欢的音乐」「全部歌曲」），用于播放页顶部展示 */
    internal val _queueSource = MutableStateFlow("")
    val queueSource: StateFlow<String> = _queueSource.asStateFlow()
    internal val _queuePlaylistKey = MutableStateFlow<String?>(null)
    val queuePlaylistKey: StateFlow<String?> = _queuePlaylistKey.asStateFlow()
    internal val playlistResumePoints: StateFlow<Map<String, PlaylistResumePoint>> =
        playbackSessionRepository.playlistResumePoints
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())
    internal val _historyReplayDay = MutableStateFlow<LocalDate?>(null)
    internal val historyReplayDay: StateFlow<LocalDate?> = _historyReplayDay.asStateFlow()
    internal var queuePlaylistArtworkUrl: String? = null
    internal var queueRecentAccountOwner: String? = null
    internal val mutableRecentAccountRevision = MutableStateFlow(0L)
    internal val recentAccountRevision = mutableRecentAccountRevision.asStateFlow()

    internal val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_ALL)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    internal val _playMode = MutableStateFlow(PlayMode.LIST_LOOP)
    val playMode: StateFlow<PlayMode> = _playMode.asStateFlow()

    internal val prefetchNavigationRevision = MutableStateFlow(0L)
    internal val currentQueuePosition: StateFlow<Int> = combine(
        _queue, _currentSong, _onlineTransitionPending, prefetchNavigationRevision,
    ) { _, _, _, _ -> currentQueueIndex() }.stateIn(scope, SharingStarted.WhileSubscribed(5_000L), -1)
    internal val neighborAudioRevision = MutableStateFlow(0L)
    internal val neighborAudioResolutions = LinkedHashMap<String, NeighborAudioResolution>()
    @Volatile internal var neighborAudioByStableKey: Map<String, Pair<Song, String>> = emptyMap()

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

    internal val _sleepTimerState = MutableStateFlow(SleepTimerState())
    val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState.asStateFlow()

    internal val _playbackQualityPreferences = MutableStateFlow(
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

    internal val _qualitySwitching = MutableStateFlow(false)
    val qualitySwitching: StateFlow<Boolean> = _qualitySwitching.asStateFlow()

    /** Only unresolved failures reach the UI; automatic recovery keeps its own failure evidence. */
    internal val playbackFailureNotices = PlaybackFailureNotices()
    val playbackError: StateFlow<String?> = playbackFailureNotices.notice

    internal suspend fun clearFusionCache(): Long? = fusionPreparation.clearCache()

    internal val fusionPreparation = FusionPreparation(context, httpClients, persistScope = scope) { song ->
        lyricsRepository.get().fusionPhrases(song)
    }

    init {
        observeListeningAccounts()
        observeFusionSettings()
        observePlaybackSettings()
        observeCacheSettings()
        observeAcousticSettings()
        restoreSavedPlayMode()
        ContextCompat.registerReceiver(context, listeningClockChanges, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        startPositionTicker()
    }

    @Volatile
    internal var cachedActiveMediaId: String? = null
    internal val fusionPorts = java.util.WeakHashMap<ExoPlayer, FusionPort>()
    internal var fusionPair: FusionPair? = null
    internal var fusionFailedPairKey: String? = null
    internal var mixTail: MixTail? = null
    internal var lastMixEndedAtMs = 0L
    internal var fusionLookaheadJob: Job? = null
    internal var fusionLookaheadKey: String? = null


    internal fun matchesHistoryReplayTrack(recorded: TrackIdentity, song: Song?): Boolean =
        historyReplayTrackMatches(recorded, song?.let({ listeningTrackIdentity(it) }))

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

    internal val hasPendingStartupPlayback: Boolean
        get() = startupActions.hasPendingPlayback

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

    internal fun isExpectingInterruptionResume(player: Player): Boolean {
        if (interruptionHandler?.isWatching == true) return true
        return interruptionSettings.resumeAfterInterruption &&
            !interruptionSettings.allowConcurrentPlayback &&
            (sharedAudioFocus.isTransientlyPaused ||
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
    }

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

    fun playNext(song: Song) {
        if (rejectQishuiPlayback(song)) return
        if (deferStartupAction(startsPlayback = false) { playNext(song) }) return
        placeNext(song, PlayNextQueueIdentities(queueSongs, listOf(song)))
    }

    fun captureHistoryPlaybackGuard(): HistoryPlaybackGuard = HistoryPlaybackGuard(
        historyPlaybackIntentEpoch, lazyOnlineQueueRequest, listeningGeneration,
        hasCurrentQueue = queueSongs.isNotEmpty() && currentQueueIndex() in queueSongs.indices,
        currentStableKey = _currentSong.value?.stableKey,
    )

    fun isHistoryPlaybackGuardCurrent(guard: HistoryPlaybackGuard): Boolean =
        guard.intentEpoch == historyPlaybackIntentEpoch && guard.queueRequest == lazyOnlineQueueRequest &&
            guard.listeningGeneration == listeningGeneration

    fun removeCurrentSong() {
        removeAt(currentQueueIndex())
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

    internal suspend fun searchCurrentTrackCrossSourceCandidates(
        customQuery: String? = null,
        expectedHostSong: Song? = null,
    ): List<CrossSourceMatchCandidate> {
        val song = expectedHostSong ?: _currentSong.value ?: return emptyList()
        return remoteMusicRepository.searchCrossSourceCandidates(song, customQuery)
    }

    internal suspend fun applyDeviceAcousticProfile(profile: DeviceAcousticProfile) =
        applyDeviceAcousticProfileImpl(profile)

    internal fun playOfflineCachedQueue(entries: List<CachedAudioEntry>, startIndex: Int) {
        if (entries.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, entries.lastIndex)
        val songs = entries.map { it.toOfflinePlayableSong() }
        playOnlineQueue(
            songs = songs,
            startIndex = safeIndex,
            playableCurrent = songs[safeIndex],
            source = "已缓存歌曲",
        )
    }

    internal suspend fun removeOfflineCachedEntry(cacheKey: String) {
        offlineAudioCacheIndex.removeEntry(cacheKey)
    }

    internal suspend fun clearOfflineAudioCache(): Long = offlineAudioCacheIndex.clearAllAudioCache()

    internal suspend fun clearArtworkDiskCache(): Long = offlineAudioCacheIndex.clearArtworkCache()

    internal suspend fun clearLyricsAndMetadataDiskCache(): Long = offlineAudioCacheIndex.clearLyricsAndMetadataCache()

    internal suspend fun refreshStorageUsageBreakdown(): StorageUsageBreakdown = offlineAudioCacheIndex.refreshStorageUsage()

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

    fun stopPlayback() {
        cancelFusion()
        endListening(ListeningEndReason.STOP)
        neighborAudioRevision.value++
        pausePlaybackInternal(immediate = true)
        playerInstance?.stop()
        sharedAudioFocus.abandonFocus()
    }

    fun next() = skipTrack(forward = true)

    fun previous() = skipTrack(forward = false)

    internal fun acquireWordTimedLyricsClock() {
        wordTimedLyricsClockObservers.incrementAndGet()
    }

    internal fun releaseWordTimedLyricsClock() {
        wordTimedLyricsClockObservers.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
    }

    @androidx.annotation.MainThread
    internal fun readLyricPlaybackClockSample(
        songKey: String,
        out: MutableLyricPlaybackClockSample,
    ): Boolean {
        if (_currentSong.value?.stableKey != songKey) return false
        val active = playerInstance
        if (active != null && cachedActiveMediaId == songKey && !_onlineTransitionPending.value) {
            val livePos = active.currentPosition.coerceAtLeast(0L)
            val hold = pendingManualSeekHold
            val heldTarget = if (hold != null) {
                val now = SystemClock.elapsedRealtime()
                when {
                    hold.songKey != songKey || now > hold.deadlineMs -> {
                        pendingManualSeekHold = null
                        null
                    }
                    active.isPlaying -> {
                        pendingManualSeekHold = null
                        null
                    }
                    kotlin.math.abs(livePos - hold.targetMs) > 2_500L -> hold.targetMs
                    else -> null
                }
            } else {
                null
            }
            if (heldTarget != null) {
                out.positionMs = heldTarget
                out.isActuallyPlaying = false
                out.isBuffering = active.playWhenReady && active.playerError == null
                out.playbackSpeed = active.playbackParameters.speed
                out.seekRevision = lyricClockSeekRevision
                return true
            }
            out.positionMs = livePos
            out.isActuallyPlaying = active.isPlaying
            out.isBuffering = active.playWhenReady &&
                active.playbackState == Player.STATE_BUFFERING &&
                active.playerError == null
            out.playbackSpeed = active.playbackParameters.speed
            out.seekRevision = lyricClockSeekRevision
        } else {
            out.positionMs = _positionMs.value
            out.isActuallyPlaying = false
            out.isBuffering = _onlineTransitionPending.value && _isPlaying.value
            out.playbackSpeed = 1f
            out.seekRevision = lyricClockSeekRevision
        }
        return true
    }

    internal fun hasBackgroundAnalysisHeadroom(
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        seekCooldownMs: Long = 5_000L,
    ): Boolean = hasBackgroundPlaybackHeadroom(
        isLocalCurrentSong = _currentSong.value?.isLocalOrOfflineCachedPlayback() == true,
        starvedOrBuffering = livePlaybackStarvedOrBuffering,
        lastManualSeekAtElapsedMs = lastManualSeekAtElapsedMs,
        nowElapsedMs = nowElapsedMs,
        seekCooldownMs = seekCooldownMs,
    )

    fun seekBy(deltaMs: Long) {
        if (deferStartupAction(startsPlayback = false) { seekBy(deltaMs) }) return
        val position = playerInstance?.takeIf { it.mediaItemCount > 0 }?.currentPosition ?: _positionMs.value
        seekTo(position + deltaMs)
    }

    internal fun currentQueueIndex(): Int = lazyOnlineQueueIndex
        ?: playerInstance?.takeIf { it.mediaItemCount > 0 }?.currentMediaItemIndex
        ?: _currentSong.value?.let { current ->
            if (current.source == MusicSource.QQ) qqQueueTrackIndex(queueSongs, current)
            else queueSongs.indexOfFirst { it.stableKey == current.stableKey }
        } ?: -1

    internal fun audibleStageBridge() = playerInstance?.let { fusionPorts[it]?.audibleStage() }

    /** True only while an audible AutoMix / dual-deck transition bridge is actively rendering right now. */
    internal fun isActivelyMixingBridge(): Boolean =
        audioFadeController.isOverlapCrossfadeActive || mixTail != null || fusionPair?.port?.mixing == true

    internal fun sessionQueueIndex(physicalIndex: Int): Int =
        fusionPair?.takeIf { physicalIndex == 1 && it.appended != null }?.next ?: physicalIndex


    // --- Cohesive同包实现门面（保持 100% 既有对外签名不变） ---

    internal fun recentAccountOwner(song: Song): String? = recentAccountOwnerImpl(song)

    fun releasePlayer() = releasePlayerImpl()

    fun restoreSession() = restoreSessionImpl()

    fun triggerAutoPlayOnAppLaunch(isForegroundActivity: () -> Boolean) =
        triggerAutoPlayOnAppLaunchImpl(isForegroundActivity)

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
    ): Boolean = playOnlineQueueImpl(
        songs, startIndex, playableCurrent, source, startPositionMs, playlistKey,
        orderedHistoryDay, playlistArtworkUrl, shuffle, replayDay, restoringSavedQueue,
    )

    internal fun warmTrackForPlayback(song: Song) = warmTrackForPlaybackImpl(song)

    internal fun onAppReturnedToForeground() = onAppReturnedToForegroundImpl()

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
    ): Boolean = playQueueImpl(
        songs, startIndex, shuffle, source, startPositionMs, playlistKey,
        orderedHistoryDay, playlistArtworkUrl, replayDay, restoringSavedQueue, initialFailure,
    )

    fun playNextBatch(songs: List<Song>) = playNextBatchImpl(songs)

    fun playHistorySongIfCurrent(guard: HistoryPlaybackGuard, song: Song): Boolean =
        playHistorySongIfCurrentImpl(guard, song)

    fun enqueueHistoryNextIfCurrent(guard: HistoryPlaybackGuard, song: Song): Boolean =
        enqueueHistoryNextIfCurrentImpl(guard, song)

    fun playHistoryDayIfCurrent(guard: HistoryPlaybackGuard, songs: List<Song>, date: LocalDate): Boolean =
        playHistoryDayIfCurrentImpl(guard, songs, date)

    fun removeAt(index: Int) = removeAtImpl(index)

    fun moveItem(fromIndex: Int, toIndex: Int) = moveItemImpl(fromIndex, toIndex)

    fun playAt(index: Int) = playAtImpl(index)

    suspend fun refreshCurrentPlaybackAvailability() = refreshCurrentPlaybackAvailabilityImpl()

    suspend fun changePlaybackQuality(
        source: MusicSource,
        requested: PlaybackQuality,
    ): String? = changePlaybackQualityImpl(source, requested)

    internal suspend fun switchCurrentAudioSource(
        candidate: Song?,
        rememberForTrack: Boolean = true,
        expectedHostStableKey: String? = null,
    ): String? = switchCurrentAudioSourceImpl(candidate, rememberForTrack, expectedHostStableKey)

    fun resumePlayback() = resumePlaybackImpl()

    fun setSleepTimer(minutes: Int?, finishCurrentTrack: Boolean = false) =
        setSleepTimerImpl(minutes, finishCurrentTrack)

    fun setSleepTimerFinishCurrentTrack(enabled: Boolean) =
        setSleepTimerFinishCurrentTrackImpl(enabled)

    fun extendSleepTimer(extraMinutes: Int) = extendSleepTimerImpl(extraMinutes)

    fun seekTo(ms: Long) = seekToImpl(ms)

    internal suspend fun prefetchNeighborAudio(song: Song): Boolean = prefetchNeighborAudioImpl(song)

    internal fun shouldSampleLyricBridge(
        bridge: com.songguomusic.app.lyrics.PlayerLyricBridge,
        queue: List<Song>,
    ): Boolean = shouldSampleLyricBridgeImpl(bridge, queue)

    internal fun visualHandoff(): VisualHandoff? = visualHandoffImpl()

    internal fun describePlaybackRuntime(): String = describePlaybackRuntimeImpl()

    suspend fun flushForLocalBackup() = flushForLocalBackupImpl()

    internal fun onPlaybackServiceStartRejected() = onPlaybackServiceStartRejectedImpl()
}
