package com.songguomusic.app.visual.emily

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.requestedPlaybackQuality
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.remote.QishuiSongProvider
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.usesPrivatePlaybackAccount
import com.songguomusic.app.lyrics.alignment.AlignmentResources
import androidx.compose.runtime.collectAsState
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.network.SongHttpClients
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.fusion.allowedAnalysisHeaders
import com.songguomusic.app.player.fusion.fusionStreamUrl
import com.songguomusic.app.player.awaitCompleteAnalysisAudio
import com.songguomusic.app.player.openCompleteAnalysisAudio
import com.songguomusic.app.player.scopedPlaybackRequestClient
import com.songguomusic.app.ui.screens.immersive.SongAnalysisAccess
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface VocalCurveEntryPoint {
    fun songVocalCurveService(): SongVocalCurveService
}

/** The caller owns foreground/visibility. Inactive pages do not even subscribe
 * to authority flows. Changing recordings discards the old object immediately. */
@Composable
internal fun rememberSongVocalCurve(song: Song?, enabled: Boolean, eligible: Boolean, illumination: Boolean): PlayerVocalLight? {
    if (!enabled || song == null) return null
    val context = LocalContext.current.applicationContext
    val service = remember(context) {
        EntryPointAccessors.fromApplication(context, VocalCurveEntryPoint::class.java).songVocalCurveService()
    }
    var curve by remember(song) { mutableStateOf<PlayerVocalLight?>(null) }
    val capture = if (!eligible) false else {
        val model by remember(context) { AlignmentResources.get(context) }.state.collectAsState()
        model == AlignmentResources.State.ACTIVE
    }
    if (!illumination && !capture) return null
    LaunchedEffect(song, service, capture) {
        try {
            service.observe(song, capture) { curve = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failed settings/account subscription must never lose lyrics.
            curve = null
        }
    }
    return curve
}

/**
 * Keeps the native C++/NEON 50 Hz vocal+stage curve engine warm for Immersive AI Stage:
 * - On ImmersiveScreen (`immediate = true`), starts at T=0 ms (bypassing slow WebView JS analysis).
 * - On NowPlayingScreen (`immediate = false`), silently prewarms after 1.2 s when AI Stage is enabled.
 */
@Composable
internal fun RememberStageCurvePrewarm(song: Song?, active: Boolean, immediate: Boolean) {
    if (!active || song == null) return
    val context = LocalContext.current.applicationContext
    val service = remember(context) {
        EntryPointAccessors.fromApplication(context, VocalCurveEntryPoint::class.java).songVocalCurveService()
    }
    // Key strictly on audio-defining identity, never on the whole Song data class:
    // benign metadata refreshes (artwork, favorite state, lyrics) must not cancel an in-flight download/decode.
    val stageKey = song.stableKey
    val stageUri = song.contentUri
    val stageRepr = remember(song.durationMs, song.isTrial, song.platformData) { stageRepresentation(song) }
    LaunchedEffect(stageKey, stageUri, stageRepr, service, immediate) {
        try {
            service.observeForStage(song, immediate = immediate)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional acceleration; WebView stage retains its own fallback.
        }
    }
}

/**
 * Proactively pre-analyzes the upcoming next queue track in the background (using lightweight
 * low-bitrate audio when lossless and unmetered, or local cache) so sequential next-track
 * switches hit AI Stage in 0 ms.
 */
@Composable
internal fun RememberNextStagePrewarm(active: Boolean) {
    if (!active) return
    val context = LocalContext.current.applicationContext
    val service = remember(context) {
        EntryPointAccessors.fromApplication(context, VocalCurveEntryPoint::class.java).songVocalCurveService()
    }
    LaunchedEffect(service) {
        try {
            service.observeNextTrackForStage()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional background prewarm; active-track analysis remains intact.
        }
    }
}

/** Pure policy: prefer a ~3-4 MB standard stream for AI Stage analysis when playing any lossless/Hi-Res/master/spatial track. */
internal fun shouldPreferLowBitrateAnalysis(song: Song): Boolean {
    if (song.isLocal || song.isTrial || song.externalPlaybackUri != null || song.qishuiPlayback != null) return false
    if (song.source !in setOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) return false
    val resolved = song.resolvedPlaybackQuality
    val requested = song.requestedPlaybackQuality
    val losslessRank = PlaybackQuality.LOSSLESS.rank
    return (resolved != null && resolved.rank >= losslessRank) ||
        (resolved == null && requested != null && requested.rank >= losslessRank)
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
class SongVocalCurveService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val player: PlayerController,
    private val access: SongAnalysisAccess,
    private val settings: SettingsRepository,
    private val clients: SongHttpClients,
    private val remoteMusic: RemoteMusicRepository,
) {
    private val analysis by lazy {
        Executors.newSingleThreadExecutor { task ->
            Thread({
                // Yield CPU quanta to foreground UI/AudioTrack without entering SP_BACKGROUND (>=10),
                // so native NEON vocal/stage analysis stays on big cores (2-3x faster than nice 10).
                Process.setThreadPriority(5)
                task.run()
            }, "SONG-VocalCurve").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }
    private val worker by lazy { CoroutineScope(SupervisorJob() + analysis) }
    private val previewExecutor by lazy {
        Executors.newSingleThreadExecutor { task ->
            Thread({
                Process.setThreadPriority(5)
                task.run()
            }, "SONG-StagePreview").apply { isDaemon = true }
        }
    }
    private val nextPrewarmDispatcher by lazy {
        Executors.newSingleThreadExecutor { task ->
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                task.run()
            }, "SONG-NextStage").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }

    private val recentPlaybackCurves = RecentPlaybackCurves()
    private val cache by lazy { StageCurveCache(File(context.cacheDir, "emily-stage-v1")) }
    private val beatBandCache by lazy { StageBeatBandCache(File(context.cacheDir, "emily-beat-v1")) }
    private val mediaStore by lazy {
        // The gateway receives no retention key. Playback remains the sole
        // encoded cache for native lyrics, even with a strong validator.
        VerifiedAnalysisMediaStore(File(context.cacheDir, "lyric-analysis"), maxEntryBytes = 0)
    }

    private data class StageIdentity(
        val mediaId: String,
        val uri: String,
        val representation: String,
        val grant: EmilyAnalysisAuthority?,
        val revision: Long,
    )

    private data class Source(
        val song: Song,
        val item: MediaItem,
        val authority: EmilyAnalysisAuthority?,
        val revision: Long,
        val effectiveDurationMs: Long = song.durationMs,
        val representation: String = stageRepresentation(song),
        val allowStageSource: Boolean = false,
        val allowMeteredStage: Boolean = false,
        val wantBeatBands: Boolean = false,
        val requireBeatBands: Boolean = false,
        val interactiveStage: Boolean = false,
    ) {
        val stageId: StageIdentity = StageIdentity(
            mediaId = song.stableKey,
            uri = item.localConfiguration?.uri?.toString().orEmpty(),
            representation = representation,
            grant = authority,
            revision = revision,
        )
    }
    private data class Analysis(
        val kind: String,
        val lighting: PlayerVocalLight,
        val rawCurve: ByteArray,
        val digest: String,
        val audio: LyricPcm? = null,
        val beatBands: ByteArray? = null,
        val sampleRate: Int = 48000,
    )
    private data class PreanalyzedKey(
        val stableKey: String,
        val source: MusicSource,
        val grantEpoch: Long,
        val accountRevision: Long,
    )
    private class PreanalyzedEntry(
        val key: PreanalyzedKey,
        val lighting: PlayerVocalLight,
        val rawCurve: ByteArray,
        val beatBands: ByteArray,
        val digest: String,
        val sampleRate: Int,
        val durationMs: Long,
        val allowDiskCache: Boolean,
    )
    private val preanalyzedLock = Any()
    private val preanalyzedPool = object : LinkedHashMap<PreanalyzedKey, PreanalyzedEntry>(6, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PreanalyzedKey, PreanalyzedEntry>?): Boolean = size > 4
    }
    private class Flight(
        val task: Deferred<Analysis?>,
        val call: AtomicReference<Call?>,
        val pendingAudio: AtomicReference<LyricPcm?>,
        val stageFlight: StageFlight?,
    ) {
        var readers = 0
    }
    private class StageFlight(source: Source) {
        val id = source.stageId
        val interactive = source.interactiveStage
        val latch = CountDownLatch(1)
        val previewLatch = CountDownLatch(1)
        val wirePayload = AtomicReference<ByteArray?>()
        val previewCurve = AtomicReference<ByteArray?>()
        val call = AtomicReference<Call?>()
        @Volatile var job: Job? = null
        @Volatile var canceled = false
        fun matches(source: Source) = !canceled && id == source.stageId
        fun publishPreview(bytes: ByteArray) {
            if (!canceled && latch.count != 0L && previewCurve.compareAndSet(null, bytes)) {
                previewLatch.countDown()
            }
        }
        fun finishPreview() {
            previewLatch.countDown()
        }
        fun cancel() {
            canceled = true
            call.getAndSet(null)?.cancel()
            job?.cancel()
            previewLatch.countDown()
            latch.countDown()
        }
    }
    private val stageFlightLock = Any()
    @Volatile private var activeStageFlight: StageFlight? = null
    @Volatile private var interactiveStageFlight: StageFlight? = null
    @Volatile private var lastStageEnabled: Boolean = false
    // Main-thread ownership only. Retain no signed URL after a media item is
    // released. A different player item must prove its entire digest again.
    private val flights = mutableMapOf<Source, Flight>()
    private class Current(source: Source, value: Analysis) {
        val lighting = value.lighting
        val curve = lighting.curve
        val rawCurve = value.rawCurve
        val digest = value.digest
        val originKind = when (value.kind) {
            "native", "native-ram", "native-lowbr" -> "fresh"
            "prewarm" -> "prewarm"
            else -> "disk"
        }
        val originConsumed = java.util.concurrent.atomic.AtomicBoolean(false)
        val wireBeatBands: ByteArray? = value.beatBands?.let { StageBeatBandCache.wrapWithDigest(value.digest, it) }
        val recording = AtomicReference(value.audio)
        private val id = source.stageId
        fun matches(source: Source) = id == source.stageId
    }
    @Volatile private var latest: Current? = null

    /** Read Media3 only on Main. Never construct a player just for lyrics. */
    private fun mediaItems() = combine(player.currentSong, player.isPlaying, player.qualitySwitching) { _, _, switching ->
        if (switching) null else player.activePlayerOrNull()
    }.distinctUntilChanged().flatMapLatest { active ->
        if (active == null) flowOf(null) else callbackFlow<MediaItem?> {
            val listener = object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { trySend(mediaItem) }
                override fun onTimelineChanged(timeline: Timeline, reason: Int) { trySend(active.currentMediaItem) }
            }
            active.addListener(listener)
            trySend(active.currentMediaItem)
            awaitClose { active.removeListener(listener) }
        }
    }

    private fun resolveDurationMs(song: Song): Long {
        val live = player.currentSong.value
        val playerDur = if (live?.stableKey == song.stableKey) {
            player.durationMs.value.takeIf { it in 1..900_000L }
        } else null
        return playerDur ?: song.durationMs.takeIf { it in 1..900_000L } ?: 0L
    }

    private fun source(song: Song, item: MediaItem?, grant: EmilyAnalysisAuthority?, revision: Long): Source? {
        val config = item?.localConfiguration ?: return null
        val durationMs = resolveDurationMs(song)
        val liveSong = player.currentSong.value ?: return null
        if (durationMs !in 1..900_000L || song.isTrial || song.externalPlaybackUri != null ||
            item.mediaId != song.stableKey || liveSong.stableKey != song.stableKey ||
            liveSong.contentUri != song.contentUri || config.uri != song.contentUri ||
            !emilyAllowsFileAnalysis(item.mediaId, config.drmConfiguration != null, config.tag, song)) return null
        if (song.isLocal) {
            if (config.uri.scheme !in setOf("file", "content")) return null
        } else if (grant == null || grant.epoch <= 0 || song.source.name !in grant.knownSources ||
            System.currentTimeMillis() >= grant.rightsDeadlineMs) return null
        return Source(
            song = song,
            item = item,
            authority = grant,
            revision = revision,
            effectiveDurationMs = durationMs,
            representation = stageRepresentation(song),
        )
    }

    private fun valid(s: Source): Boolean {
        val live = player.currentSong.value ?: return false
        return live.stableKey == s.song.stableKey &&
            live.contentUri == s.song.contentUri &&
            live.isTrial == s.song.isTrial &&
            live.externalPlaybackUri == s.song.externalPlaybackUri &&
            stageRepresentation(live) == s.representation &&
            !player.qualitySwitching.value &&
            player.recentAccountRevision.value == s.revision &&
            (s.authority == null ||
                (access.emilyAnalysisAuthority.value == s.authority && System.currentTimeMillis() < s.authority.rightsDeadlineMs))
    }

    internal suspend fun observe(song: Song, capture: Boolean, publish: (PlayerVocalLight?) -> Unit) {
        observeInternal(song, capture = capture, stageOnly = false, immediate = false, publish = publish)
    }

    /** Native C++ NEON prewarm / active-stage driver; no-ops completely when AI Stage is off. */
    internal suspend fun observeForStage(song: Song, immediate: Boolean) {
        observeInternal(song, capture = false, stageOnly = true, immediate = immediate, publish = {})
    }

    private suspend fun observeInternal(
        song: Song,
        capture: Boolean,
        stageOnly: Boolean,
        immediate: Boolean,
        publish: (PlayerVocalLight?) -> Unit,
    ) {
        settings.emilyVisualSettings.map {
            lastStageEnabled = it.stageEnabled
            if (!it.stageEnabled) {
                synchronized(stageFlightLock) {
                    interactiveStageFlight?.cancel()
                    interactiveStageFlight = null
                }
            }
            if (stageOnly) {
                if (it.stageEnabled) LyricAnalysisPolicy.ALLOW_STAGE_SOURCE else LyricAnalysisPolicy.OFF
            } else {
                lyricAnalysisPolicy(it, capture)
            }
        }.distinctUntilChanged().flatMapLatest { policy ->
            if (policy == LyricAnalysisPolicy.OFF) {
                if (!stageOnly) Log.i(TAG, "source=off")
                flowOf(null)
            } else {
                val grants = if (song.isLocal) flowOf(null) else access.emilyAnalysisAuthority
                combine(mediaItems(), grants, player.recentAccountRevision) { item, grant, revision ->
                    source(song, item, grant, revision)?.let { source ->
                        val wantBands = stageOnly || policy == LyricAnalysisPolicy.ALLOW_STAGE_SOURCE
                        if (policy == LyricAnalysisPolicy.ALLOW_STAGE_SOURCE) {
                            source.copy(
                                allowStageSource = true,
                                allowMeteredStage = stageOnly && immediate,
                                wantBeatBands = wantBands,
                                requireBeatBands = stageOnly,
                                interactiveStage = stageOnly && immediate,
                            )
                        } else source.copy(wantBeatBands = wantBands)
                    }
                }
            }
        }.distinctUntilChanged { old, new ->
            if (old == null || new == null) old == new
            else old.stageId == new.stageId &&
                old.allowStageSource == new.allowStageSource &&
                old.allowMeteredStage == new.allowMeteredStage &&
                old.wantBeatBands == new.wantBeatBands &&
                old.requireBeatBands == new.requireBeatBands &&
                old.interactiveStage == new.interactiveStage
        }.collectLatest { source ->
            if (source == null || !valid(source)) {
                if (!stageOnly) {
                    latest = null
                    publish(null)
                }
                return@collectLatest
            }
            Log.i(TAG, if (stageOnly) "grant=stage(immediate=$immediate)" else "grant=active")
            val deadline = source.authority?.rightsDeadlineMs ?: Long.MAX_VALUE
            var owned: Current? = null
            try {
                withTimeoutOrNull((deadline - System.currentTimeMillis()).coerceAtLeast(1L)) {
                    val old = latest?.takeIf { it.matches(source) } ?: if (stageOnly) promotePreanalyzedIfMatched(source) else null
                    val hitMemory = old != null && (!stageOnly || old.wireBeatBands != null)
                    if (old != null) publish(old.lighting)
                    if (hitMemory) Log.i(TAG, "source=memory")
                    if (!hitMemory) {
                        if (!stageOnly) latest = null
                        val dwellMs = when {
                            stageOnly && immediate -> 0L
                            stageOnly -> 1_200L
                            capture && (song.isLocal || !source.allowStageSource) -> 180L
                            else -> 500L
                        }
                        if (dwellMs > 0L) delay(dwellMs)
                        if (!valid(source)) return@withTimeoutOrNull
                        // While an AutoMix bridge is actively rendering on screen (SongStage is already
                        // driven by the bridge's stageMix trace), defer cold priority-5 MediaCodec/NEON
                        // download+decode so the sweeping particle cover never contends for big cores.
                        if (stageOnly && player.isActivelyMixingBridge()) {
                            val mixWaitDeadline = SystemClock.elapsedRealtime() + 6_000L
                            while (player.isActivelyMixingBridge() &&
                                SystemClock.elapsedRealtime() < mixWaitDeadline &&
                                valid(source)
                            ) {
                                delay(150L)
                            }
                            if (!valid(source)) return@withTimeoutOrNull
                        }
                        // Non-interactive online prewarm must never starve a live seek or rebuffer.
                        if (!source.interactiveStage && !song.isLocal &&
                            !player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 5_000L)
                        ) {
                            val bufferWaitDeadline = SystemClock.elapsedRealtime() + 12_000L
                            while (!player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 5_000L) &&
                                SystemClock.elapsedRealtime() < bufferWaitDeadline &&
                                valid(source)
                            ) {
                                delay(250L)
                            }
                            if (!valid(source)) return@withTimeoutOrNull
                        }
                        // If /emily/native-stage/ already kicked off an interactive native flight for
                        // this exact song, let that single flight finish instead of duplicating work.
                        val alreadyRunningInteractive = stageOnly &&
                            synchronized(stageFlightLock) {
                                activeStageFlight?.let { it.interactive && it.matches(source) } == true
                            }
                        if (!alreadyRunningInteractive) {
                            val result = acquire(source, capture)
                            val liveItem = player.activePlayerOrNull()?.currentMediaItem
                            val sameItem = liveItem == source.item ||
                                (liveItem?.mediaId == source.song.stableKey &&
                                    liveItem.localConfiguration?.uri == source.item.localConfiguration?.uri)
                            if (result != null && valid(source) && sameItem) {
                                val entry = latest?.takeIf { it.matches(source) && it.digest == result.digest }
                                    ?: Current(source, result)
                                owned = entry
                                latest = entry
                                publish(entry.lighting)
                                // The queue may have no future rows (outro, late entry or mixed
                                // native lyrics). Never retain an unclaimed recording indefinitely.
                                if (entry.recording.get() != null) {
                                    delay(30_000L)
                                    entry.recording.getAndSet(null)?.let { unused -> worker.launch { unused.close() } }
                                }
                            } else result?.audio?.let { unused -> worker.launch { unused.close() } }
                        }
                    }
                    awaitCancellation()
                }
            } finally {
                // Only the small curve can outlive a visible, authorized page.
                owned?.recording?.getAndSet(null)?.let { audio -> worker.launch { audio.close() } }
            }
            if (deadline != Long.MAX_VALUE && !stageOnly) {
                latest = null
                publish(null)
            }
        }
    }

    private suspend fun acquire(source: Source, capture: Boolean): Analysis? {
        val flight = flights.getOrPut(source) {
            val call = AtomicReference<Call?>()
            val pendingAudio = AtomicReference<LyricPcm?>()
            val networkAllowed = source.allowStageSource &&
                (source.interactiveStage || !powerConstrained()) &&
                (source.allowMeteredStage || unmetered())
            val cacheOnly = !source.song.isLocal && !networkAllowed
            val stageFlight = if (source.wantBeatBands && !cacheOnly) {
                synchronized(stageFlightLock) {
                    if (source.interactiveStage) interactiveStageFlight?.takeIf { !it.matches(source) }?.cancel()
                    StageFlight(source).also { activeStageFlight = it }
                }
            } else null
            val task = worker.async {
                val owner = currentCoroutineContext()
                var resolvedWire: ByteArray? = null
                try {
                    // A first visit often precedes the last playback cache span. Wait
                    // passively in the same cancellable flight on a device-only policy.
                    if (cacheOnly && !awaitCompleteAnalysisAudio(context, source.item)) return@async null
                    if (!valid(source)) return@async null
                    val input = if (cacheOnly) source.copy(allowStageSource = false) else source
                    val begin = SystemClock.elapsedRealtime()
                    val cpu = android.os.Debug.threadCpuTimeNanos()
                    val usedPlaybackCache = java.util.concurrent.atomic.AtomicBoolean(false)
                    fun releaseStageFlightNow() {
                        if (stageFlight != null) {
                            stageFlight.wirePayload.set(null)
                            stageFlight.finishPreview()
                            stageFlight.latch.countDown()
                            synchronized(stageFlightLock) {
                                if (activeStageFlight === stageFlight) activeStageFlight = null
                            }
                        }
                    }
                    val analyzed = try {
                        runInterruptible {
                            analyze(input, call, capture, pendingAudio, usedPlaybackCache, stageFlight) {
                                owner.isActive && valid(source)
                            }
                        }
                    } catch (_: PlaybackYieldException) {
                        // Release any waiting StageFlight BEFORE sleeping so interactive Stage entry
                        // never stalls behind a yielded background prewarm.
                        releaseStageFlightNow()
                        if (cacheOnly || source.song.isLocal || !owner.isActive || !valid(source)) {
                            null
                        } else {
                            // Cold mid-track seek yielded background analysis; wait until seek cools
                            // down and buffer recovers, then retry once cleanly before giving up.
                            Log.i(TAG, "remote-yield=deferred-retry")
                            val waitDeadline = SystemClock.elapsedRealtime() + 20_000L
                            while (!player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 5_000L) &&
                                SystemClock.elapsedRealtime() < waitDeadline &&
                                owner.isActive && valid(source)
                            ) {
                                delay(300L)
                            }
                            if (!owner.isActive || !valid(source) || !player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 5_000L)) {
                                null
                            } else {
                                try {
                                    runInterruptible {
                                        analyze(input, call, capture, pendingAudio, usedPlaybackCache, stageFlight = null) {
                                            owner.isActive && valid(source)
                                        }
                                    }
                                } catch (_: PlaybackYieldException) {
                                    // Yielded a second time during another seek — bail cleanly instead of
                                    // hanging indefinitely on awaitCompleteAnalysisAudio().
                                    null
                                } catch (e: java.io.IOException) {
                                    if (!owner.isActive || !valid(source) || usedPlaybackCache.get()) null
                                    else if (!awaitCompleteAnalysisAudio(context, source.item) || !owner.isActive || !valid(source)) null
                                    else runInterruptible {
                                        analyze(source.copy(allowStageSource = false), call, capture, pendingAudio) {
                                            owner.isActive && valid(source)
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: java.io.IOException) {
                        if (cacheOnly || source.song.isLocal || !owner.isActive || !valid(source) ||
                            usedPlaybackCache.get()
                        ) {
                            throw e
                        }
                        // Fail fast on ANY waiting StageFlight (interactive or prewarm) so WebView
                        // never blocks 30s waiting for a multi-minute passive playback-cache fill.
                        releaseStageFlightNow()
                        // Remote stream failed (e.g. expired signed URL after long pause or CDN hiccup):
                        // wait passively for Media3's own playback cache instead of giving up permanently.
                        Log.i(TAG, "remote-fallback=${e.javaClass.simpleName}:${e.message?.take(48)}")
                        if (!awaitCompleteAnalysisAudio(context, source.item) || !owner.isActive || !valid(source)) {
                            null
                        } else {
                            runInterruptible {
                                analyze(source.copy(allowStageSource = false), call, capture, pendingAudio) {
                                    owner.isActive && valid(source)
                                }
                            }
                        }
                    }
                    analyzed?.also { result ->
                        resolvedWire = result.beatBands?.let { StageBeatBandCache.wrapWithDigest(result.digest, it) }
                        if (valid(source)) {
                            val entry = Current(source, result)
                            latest = entry
                        }
                        val elapsed = SystemClock.elapsedRealtime() - begin
                        val threadCpu = (android.os.Debug.threadCpuTimeNanos() - cpu) / 1_000_000
                        Log.i(
                            TAG,
                            "source=${result.kind} frames=${result.lighting.curve.durationMs/20} bands=${result.beatBands != null} elapsedMs=$elapsed threadCpuMs=$threadCpu",
                        )
                    }.also { if (it == null && owner.isActive) Log.i(TAG, "source=unavailable") }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (owner.isActive) Log.i(TAG, "fallback=${e.javaClass.simpleName}:${e.message?.take(48)}")
                    null
                } catch (_: LinkageError) { null } finally {
                    if (stageFlight != null) {
                        stageFlight.wirePayload.set(resolvedWire)
                        stageFlight.finishPreview()
                        stageFlight.latch.countDown()
                        synchronized(stageFlightLock) {
                            if (resolvedWire == null && activeStageFlight === stageFlight) activeStageFlight = null
                        }
                    }
                }
            }
            Flight(task, call, pendingAudio, stageFlight)
        }
        flight.readers++
        try {
            val result = flight.task.await() ?: return null
            val audio = result.audio ?: return result
            // A decoder may serve several views. Transfer the writable buffer just once.
            return if (flight.pendingAudio.compareAndSet(audio, null)) result else result.copy(audio = null)
        } finally {
            if (--flight.readers == 0) {
                flights.remove(source)
                flight.task.cancel()
                flight.call.getAndSet(null)?.cancel()
                flight.stageFlight?.let { sf ->
                    synchronized(stageFlightLock) {
                        if (activeStageFlight === sf) activeStageFlight = null
                    }
                    sf.cancel()
                }
                // Same serial worker as decode. An aborted or unclaimed capture must
                // be cleared even if cancellation won the race with await().
                worker.launch { flight.pendingAudio.getAndSet(null)?.close() }
            }
        }
    }

    private fun stageStreamUrl(song: Song, uri: android.net.Uri): HttpUrl? {
        val url = song.remoteStreamUrl?.toHttpUrlOrNull() ?: uri.toString().toHttpUrlOrNull() ?: return null
        if (url.scheme !in setOf("http", "https") || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        val streamType = song.platformData["pluginStreamType"] ?: song.platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY]
        val normalizedType = streamType.orEmpty().substringBefore(';').trim().lowercase()
        if (normalizedType in PLAYLIST_FORMATS || url.pathSegments.any { it.substringAfterLast('.', "").lowercase() in PLAYLIST_FORMATS }) {
            return null
        }
        return url
    }

    private fun promotePreanalyzedIfMatched(src: Source): Current? {
        if (src.song.isTrial || src.song.externalPlaybackUri != null) return null
        val key = PreanalyzedKey(
            stableKey = src.song.stableKey,
            source = src.song.source,
            grantEpoch = src.authority?.epoch ?: 0L,
            accountRevision = src.revision,
        )
        val entry = synchronized(preanalyzedLock) { preanalyzedPool[key] } ?: return null
        if (src.effectiveDurationMs <= 0L || kotlin.math.abs(entry.durationMs - src.effectiveDurationMs) >= 1_500L) {
            return null
        }
        val promoted = Current(
            src,
            Analysis(
                kind = "prewarm",
                lighting = entry.lighting,
                rawCurve = entry.rawCurve,
                digest = entry.digest,
                beatBands = entry.beatBands,
                sampleRate = entry.sampleRate,
            ),
        )
        latest = promoted
        // Asynchronously mirror into StageCurveCache/StageBeatBandCache under the live playback scope
        // so future replays after process restart also hit local disk cache.
        if (entry.allowDiskCache && (src.song.isLocal || src.authority != null)) {
            val uri = src.song.contentUri
            val repr = src.representation
            val scope = if (src.song.isLocal) "local" else {
                stageOnlineScope(requireNotNull(src.authority), src.song.stableKey, uri.toString(), repr)
            }
            val fileKey = stageCurveKey(scope, src.song.stableKey, repr, "${entry.sampleRate}-${entry.digest}")
            worker.launch {
                if (valid(src)) {
                    cache.write(fileKey, entry.rawCurve) { valid(src) }
                    beatBandCache.write(fileKey, entry.beatBands) { valid(src) }
                }
            }
        }
        Log.i(TAG, "prewarm-promote=hit frames=${entry.rawCurve.size / 8} bytes=${promoted.wireBeatBands?.size ?: 0}")
        return promoted
    }

    private fun resolveLowBitrateStream(song: Song, expectedDurationMs: Long, current: () -> Boolean): Pair<String, Map<String, String>>? {
        if (!shouldPreferLowBitrateAnalysis(song) || !current()) return null
        val resolved = runCatching {
            runBlocking {
                withTimeoutOrNull(LOW_BITRATE_RESOLVE_TIMEOUT_MS) {
                    remoteMusic.resolvePlayback(song, qualityOverride = PlaybackQuality.STANDARD).song
                }
            }
        }.getOrNull() ?: return null
        if (!current()) return null
        val altUrl = resolved.remoteStreamUrl?.takeIf(String::isNotBlank) ?: return null
        if (resolved.isTrial || resolved.qishuiPlayback != null || resolved.externalPlaybackUri != null ||
            altUrl == song.remoteStreamUrl || resolved.usesPrivatePlaybackAccount != song.usesPrivatePlaybackAccount
        ) return null
        if (resolved.durationMs > 0L && kotlin.math.abs(resolved.durationMs - expectedDurationMs) >= 1_500L) return null
        if (stageStreamUrl(resolved, resolved.contentUri) == null) return null
        return altUrl to resolved.remoteHeaders
    }

    private fun analyze(
        s: Source, call: AtomicReference<Call?>, capture: Boolean,
        pendingAudio: AtomicReference<LyricPcm?>,
        usedPlaybackCache: java.util.concurrent.atomic.AtomicBoolean? = null,
        stageFlight: StageFlight? = null,
        current: () -> Boolean,
    ): Analysis? {
        if (!current()) return null
        val song = s.song
        val uri = song.contentUri
        val representation = s.representation
        val expectedDurationMs = s.effectiveDurationMs
        // Zero-latency reuse when proactive next-track pre-analysis already completed for this song.
        if (!capture && s.wantBeatBands) {
            promotePreanalyzedIfMatched(s)?.let { promoted ->
                return Analysis(
                    kind = "prewarm",
                    lighting = promoted.lighting,
                    rawCurve = promoted.rawCurve,
                    digest = promoted.digest,
                    beatBands = synchronized(preanalyzedLock) {
                        preanalyzedPool[PreanalyzedKey(song.stableKey, song.source, s.authority?.epoch ?: 0L, s.revision)]?.beatBands
                    },
                )
            }
        }
        val allowDiskCache = song.isLocal ||
            (!song.usesPrivatePlaybackAccount &&
                (song.source == MusicSource.PLUGIN || song.resolvedPlaybackQuality != null) &&
                fusionStreamUrl(song) != null)
        val scope = if (song.isLocal) "local" else {
            if (!allowDiskCache) {
                if (!s.interactiveStage || stageStreamUrl(song, uri) == null) return null
            }
            stageOnlineScope(requireNotNull(s.authority), song.stableKey, uri.toString(), representation)
        }
        fun key(token: String) = stageCurveKey(scope, song.stableKey, representation, token)
        fun proof(digest: String, fromDevice: Boolean) = if (!allowDiskCache) null else recentPlaybackCurves.proof(
            s.authority, s.revision, song.stableKey, representation, digest,
            completePlaybackCache = fromDevice && !song.isLocal, nowMs = System.currentTimeMillis(),
        )
        fun parseLighting(bytes: ByteArray, strict: Boolean = false): PlayerVocalLight? {
            PlayerVocalLight.fromStage(bytes, expectedDurationMs)?.let { return it }
            if (!strict && s.wantBeatBands) {
                val decodedMs = (bytes.size / 8) * 20L
                if (decodedMs in 1..900_000L && kotlin.math.abs(decodedMs - expectedDurationMs) < 5_000L) {
                    return PlayerVocalLight.fromStage(bytes, decodedMs)
                }
            }
            return null
        }
        fun read(digest: String, proof: RecentPlaybackCurves.Proof?): Analysis? {
            if (!allowDiskCache) return null
            var matched = ""
            cache.readCompatible("48000-$digest") { token -> key(token).also { matched = it } }?.let { bytes ->
                parseLighting(bytes)?.let {
                    if (!current()) return null
                    val cachedBands = if (s.wantBeatBands) {
                        beatBandCache.readCompatible("48000-$digest", ::key)
                    } else null
                    if (s.requireBeatBands && cachedBands == null) return null
                    recentPlaybackCurves.remember(proof, matched)
                    return Analysis("cache", it, bytes, digest, beatBands = cachedBands)
                }
            }
            if (!current()) return null
            recentPlaybackCurves.read(proof, cache)?.let { bytes ->
                parseLighting(bytes)?.let {
                    if (!current()) return null
                    val cachedBands = if (s.wantBeatBands) {
                        beatBandCache.readCompatible("48000-$digest", ::key)
                    } else null
                    if (s.requireBeatBands && cachedBands == null) return null
                    return Analysis("revalidated", it, bytes, digest, beatBands = cachedBands)
                }
            }
            return null
        }
        fun process(
            fd: FileDescriptor, start: Long, size: Long, digest: String,
            fromDevice: Boolean, lowBitrate: Boolean = false,
        ): Analysis? {
            check(current())
            val proof = proof(digest, fromDevice)
            val ticket = key("48000-$digest")
            fun calculate(): Analysis? {
                if (!s.interactiveStage && powerConstrained()) return null
                var nextThermalCheck = SystemClock.elapsedRealtime() + 2_000L
                val samples = if (fromDevice && capture) LyricPcm.allocate(expectedDurationMs) else null
                pendingAudio.set(samples)
                val decoded = VocalKernel.decodeWithBands(
                    context, fd, start, size, expectedDurationMs, samples,
                    captureBands = s.wantBeatBands,
                    strictDuration = lowBitrate,
                ) {
                    val now = SystemClock.elapsedRealtime()
                    if (!current()) false else if (s.interactiveStage || now < nextThermalCheck) true else {
                        nextThermalCheck = now + 2_000L
                        !powerConstrained()
                    }
                }
                check(current())
                val lighting = parseLighting(decoded.curve, strict = lowBitrate) ?: return null
                if (allowDiskCache) {
                    val fileKey = key("${decoded.rate}-$digest")
                    cache.write(fileKey, decoded.curve, current)
                    decoded.beatBands?.let { beatBandCache.write(fileKey, it, current) }
                    if (current()) recentPlaybackCurves.remember(proof, fileKey)
                }
                return Analysis(
                    kind = when {
                        !allowDiskCache -> "native-ram"
                        lowBitrate -> "native-lowbr"
                        else -> "native"
                    },
                    lighting = lighting,
                    rawCurve = decoded.curve,
                    digest = digest,
                    audio = samples?.takeIf { it.received > 0 },
                    beatBands = decoded.beatBands,
                    sampleRate = decoded.rate,
                )
            }
            return if (allowDiskCache) {
                VocalCurveExchange.shared.native(ticket, current, { read(digest, proof) }, ::calculate)
            } else {
                if (current()) calculate()?.takeIf { current() } else null
            }
        }
        if (song.isLocal) {
            Log.i(TAG, "medium=local")
            // Hash and decode the very same descriptor, including any bounded
            // asset offset. An input grant cannot be replaced between opens.
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
                asset.createInputStream().use { stream ->
                    val (digest, length) = vocalFingerprint(stream, null, current)
                    check(asset.length < 0 || asset.length == length)
                    return process(asset.fileDescriptor, asset.startOffset, length, digest, true)
                }
            }
            return null
        }
        val likely = allowDiskCache && recentPlaybackCurves.mayReuse(
            s.authority, s.revision, song.stableKey, representation, System.currentTimeMillis(),
        )
        val cached = openCompleteAnalysisAudio(context, s.item)
        if (cached != null) usedPlaybackCache?.set(true)
        val canUseNetwork = s.allowStageSource &&
            (s.interactiveStage || !powerConstrained()) &&
            (s.allowMeteredStage || unmetered())
        val prefixHandler: ((RandomAccessFile, Long) -> Unit)? = if (cached == null && s.interactiveStage && stageFlight != null) {
            { previewRaf, previewLen ->
                if (stageFlight.canceled || stageFlight.latch.count == 0L || stageFlight.previewCurve.get() != null) {
                    runCatching { previewRaf.close() }
                } else {
                    runCatching {
                        previewExecutor.execute {
                            previewRaf.use { raf ->
                                if (stageFlight.canceled || stageFlight.latch.count == 0L ||
                                    stageFlight.previewCurve.get() != null || !current()
                                ) return@use
                                val t0 = SystemClock.elapsedRealtime()
                                val previewBytes = VocalKernel.decodePreview(context, raf.fd, 0L, previewLen, 42_000L) {
                                    !stageFlight.canceled && stageFlight.latch.count != 0L && current()
                                }
                                if (previewBytes != null && !stageFlight.canceled && stageFlight.latch.count != 0L && current()) {
                                    Log.i(TAG, "stage-preview=ready frames=${previewBytes.size / 8} bytes=$previewLen decodeMs=${SystemClock.elapsedRealtime() - t0}")
                                    stageFlight.publishPreview(previewBytes)
                                }
                            }
                        }
                    }.onFailure { runCatching { previewRaf.close() } }
                }
            }
        } else null
        fun runRemoteStream(overrideUrl: String?, overrideHeaders: Map<String, String>?, lowBitrate: Boolean): Analysis? {
            val (stream, contentLength) = remote(s, call, current, overrideUrl, overrideHeaders)
            var nextNetworkCheck = SystemClock.elapsedRealtime() + 500L
            return readVocalStreamWithPreview(
                context.cacheDir, stream,
                current = {
                    if (!s.interactiveStage && SystemClock.elapsedRealtime() >= nextNetworkCheck) {
                        check((s.allowMeteredStage || unmetered()) && !powerConstrained())
                        if (!player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 3_000L)) {
                            throw PlaybackYieldException()
                        }
                        nextNetworkCheck = SystemClock.elapsedRealtime() + 500L
                    }
                    current()
                },
                reopenCache = null,
                lookup = { null },
                contentLength = contentLength,
                expectedDurationMs = expectedDurationMs,
                onPrefixReady = if (stageFlight?.previewCurve?.get() == null) prefixHandler else null,
                fromFile = { fd, length, digest -> process(fd, 0L, length, digest, fromDevice = false, lowBitrate = lowBitrate) },
            )
        }
        if (cached != null) {
            Log.i(TAG, "medium=playback-cache")
            return readVocalStream(
                context.cacheDir, cached,
                current = current,
                reopenCache = if (likely) {
                    { openCompleteAnalysisAudio(context, s.item) }
                } else null,
                lookup = { digest ->
                    read(digest, proof(digest, true))?.also { Log.i(TAG, "playback-cache scratch=skipped") }
                },
                fromFile = { fd, length, digest -> process(fd, 0L, length, digest, fromDevice = true) },
            )
        }
        if (!canUseNetwork) return null
        if (!s.interactiveStage && !player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 4_000L)) {
            throw PlaybackYieldException()
        }
        // Pillar 1: For uncached Lossless/Hi-Res tracks (30-80 MB FLAC), prefer a ~3-4 MB Standard stream
        // for 10x faster analysis (playback remains lossless). Automatically falls back on any mismatch/error.
        if (!capture && s.wantBeatBands) {
            val alt = resolveLowBitrateStream(song, expectedDurationMs, current)
            if (alt != null && current()) {
                Log.i(TAG, if (s.allowMeteredStage) "medium=stage-lowbr" else "medium=unmetered-lowbr")
                val lowBrResult = try {
                    runRemoteStream(alt.first, alt.second, lowBitrate = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!current()) throw e
                    // If we yielded because live playback seeked or is starved, never escalate
                    // to downloading the full lossless/Hi-Res stream!
                    if (e is PlaybackYieldException) throw e
                    if (!s.interactiveStage && !player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 4_000L)) {
                        throw PlaybackYieldException()
                    }
                    Log.i(TAG, "lowbr-fallback=${e.javaClass.simpleName}:${e.message?.take(48)}")
                    null
                }
                if (lowBrResult != null) return lowBrResult
                if (!current()) return null
            }
        }
        Log.i(TAG, if (s.allowMeteredStage) "medium=stage-active" else "medium=unmetered")
        return runRemoteStream(overrideUrl = null, overrideHeaders = null, lowBitrate = false)
    }

    /**
     * Proactively analyzes the immediate next queue song in the background (3.5s dwell after the
     * current song settles, WiFi or local/cached only, low-bitrate preferred for lossless) so normal
     * sequential playback and single-Next skips enter AI Stage in 0 ms.
     */
    internal suspend fun observeNextTrackForStage() {
        settings.emilyVisualSettings.map { it.stageEnabled }.distinctUntilChanged().flatMapLatest { enabled ->
            if (!enabled) flowOf(null) else combine(
                player.playbackPrefetchNeighbors.map { Triple(it.ready, it.current?.stableKey, it.next.firstOrNull()) }.distinctUntilChanged(),
                access.emilyAnalysisAuthority,
                player.recentAccountRevision,
            ) { (ready, currentKey, nextSong), grant, revision ->
                if (!ready || currentKey == null || nextSong == null || nextSong.stableKey == currentKey) null
                else Triple(nextSong, grant, revision)
            }
        }.distinctUntilChangedBy { it?.let { (s, g, r) -> Triple(s.stableKey, g.epoch, r) } }.collectLatest { target ->
            val (nextSong, grant, revision) = target ?: return@collectLatest
            if (nextSong.isTrial || nextSong.externalPlaybackUri != null || nextSong.qishuiPlayback != null) return@collectLatest
            val effectiveGrant = if (nextSong.isLocal) null else grant.takeIf {
                it.epoch > 0 && nextSong.source.name in it.knownSources && System.currentTimeMillis() < it.rightsDeadlineMs
            } ?: return@collectLatest
            val poolKey = PreanalyzedKey(nextSong.stableKey, nextSong.source, effectiveGrant?.epoch ?: 0L, revision)
            if (synchronized(preanalyzedLock) { preanalyzedPool.containsKey(poolKey) }) return@collectLatest
            // Wait for the current song to settle and finish its own stage analysis before prewarming the next song.
            delay(3_500L)
            if (powerConstrained() || player.qualitySwitching.value) return@collectLatest
            if (player.currentSong.value?.stableKey == nextSong.stableKey) return@collectLatest
            if (!nextSong.isLocal && !unmetered()) return@collectLatest
            val waitUntil = SystemClock.elapsedRealtime() + 8_000L
            while (SystemClock.elapsedRealtime() < waitUntil &&
                synchronized(stageFlightLock) { activeStageFlight?.let { !it.canceled && it.latch.count != 0L } == true }
            ) {
                delay(300L)
            }
            if (powerConstrained() || player.currentSong.value?.stableKey == nextSong.stableKey) return@collectLatest
            if (!nextSong.isLocal && !player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 6_000L)) {
                val headroomDeadline = SystemClock.elapsedRealtime() + 15_000L
                while (!player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 6_000L) &&
                    SystemClock.elapsedRealtime() < headroomDeadline &&
                    player.currentSong.value?.stableKey != nextSong.stableKey
                ) {
                    delay(300L)
                }
                if (!player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 6_000L) ||
                    player.currentSong.value?.stableKey == nextSong.stableKey
                ) {
                    return@collectLatest
                }
            }
            val call = AtomicReference<Call?>()
            try {
                withContext(nextPrewarmDispatcher) {
                    val owner = currentCoroutineContext()
                    val cancelHook = owner[Job]?.invokeOnCompletion { call.getAndSet(null)?.cancel() }
                    try {
                        var cachedPowerOk = !powerConstrained()
                        var nextPowerCheckMs = SystemClock.elapsedRealtime() + 2_000L
                        var cachedUnmetered = if (nextSong.isLocal) true else unmetered()
                        var nextNetworkCheckMs = SystemClock.elapsedRealtime() + 500L
                        var cachedHeadroomOk = nextSong.isLocal || player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 4_000L)
                        var nextHeadroomCheckMs = SystemClock.elapsedRealtime() + 400L
                        fun powerOkThrottled(): Boolean {
                            val now = SystemClock.elapsedRealtime()
                            if (now >= nextPowerCheckMs) {
                                cachedPowerOk = !powerConstrained()
                                nextPowerCheckMs = now + 2_000L
                            }
                            return cachedPowerOk
                        }
                        fun unmeteredThrottled(): Boolean {
                            if (nextSong.isLocal) return true
                            val now = SystemClock.elapsedRealtime()
                            if (now >= nextNetworkCheckMs) {
                                cachedUnmetered = unmetered()
                                nextNetworkCheckMs = now + 500L
                            }
                            return cachedUnmetered
                        }
                        fun headroomOkThrottled(): Boolean {
                            if (nextSong.isLocal) return true
                            val now = SystemClock.elapsedRealtime()
                            if (now >= nextHeadroomCheckMs) {
                                cachedHeadroomOk = player.hasBackgroundAnalysisHeadroom(seekCooldownMs = 4_000L)
                                nextHeadroomCheckMs = now + 400L
                            }
                            return cachedHeadroomOk
                        }
                        fun stillValid(): Boolean = owner.isActive &&
                            powerOkThrottled() &&
                            headroomOkThrottled() &&
                            !player.qualitySwitching.value &&
                            player.recentAccountRevision.value == revision &&
                            player.currentSong.value?.stableKey != nextSong.stableKey &&
                            (effectiveGrant == null ||
                                (access.emilyAnalysisAuthority.value == effectiveGrant &&
                                    System.currentTimeMillis() < effectiveGrant.rightsDeadlineMs))
                        if (!stillValid()) return@withContext
                        val started = SystemClock.elapsedRealtime()
                        val resolvedPair = if (nextSong.isLocal) {
                            nextSong to false
                        } else {
                            // Prefer lightweight Standard stream (~3.5 MB) for lossless/Hi-Res next tracks;
                            // fall back to PlayerController's already-resolved neighbor URL.
                            val neighborResolved = player.prefetchedNeighborAudio(nextSong)?.first
                            val baseSong = neighborResolved ?: nextSong
                            val preferLowBr = baseSong.source in setOf(
                                MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN,
                            )
                            val lowBrSong = if (preferLowBr) {
                                runCatching {
                                    withTimeoutOrNull(2_000L) {
                                        remoteMusic.resolvePlayback(baseSong, qualityOverride = PlaybackQuality.STANDARD).song
                                    }
                                }.getOrNull()?.takeIf {
                                    !it.isTrial && it.qishuiPlayback == null && it.externalPlaybackUri == null &&
                                        !it.remoteStreamUrl.isNullOrBlank()
                                }
                            } else null
                            when {
                                lowBrSong != null -> lowBrSong to true
                                neighborResolved != null && !neighborResolved.remoteStreamUrl.isNullOrBlank() -> neighborResolved to false
                                else -> null
                            }
                        } ?: return@withContext
                        val (playable, usedLowBr) = resolvedPair
                        if (!stillValid() || playable.isTrial || playable.externalPlaybackUri != null) return@withContext
                        val expectedMs = playable.durationMs.takeIf { it in 1..900_000L }
                            ?: nextSong.durationMs.takeIf { it in 1..900_000L } ?: return@withContext
                        if (!playable.isLocal && !unmetered()) return@withContext
                        val streamUrl = if (playable.isLocal) null else stageStreamUrl(playable, playable.contentUri) ?: return@withContext
                        val allowDisk = playable.isLocal || (!playable.usesPrivatePlaybackAccount &&
                            (playable.source == MusicSource.PLUGIN || playable.resolvedPlaybackQuality != null))
                        val decodedEntry = runInterruptible {
                            fun decodeFromFd(fd: FileDescriptor, offset: Long, len: Long, digest: String): PreanalyzedEntry? {
                                if (!stillValid()) return null
                                val out = VocalKernel.decodeWithBands(
                                    context, fd, offset, len, expectedMs, recording = null,
                                    captureBands = true, strictDuration = usedLowBr, current = ::stillValid,
                                )
                                val bands = out.beatBands ?: return null
                                val actualMs = (out.curve.size / 8) * 20L
                                val lighting = PlayerVocalLight.fromStage(out.curve, expectedMs)
                                    ?: if (!usedLowBr && actualMs in 1..900_000L && kotlin.math.abs(actualMs - expectedMs) < 5_000L) {
                                        PlayerVocalLight.fromStage(out.curve, actualMs)
                                    } else null
                                if (lighting == null || !stillValid()) return null
                                return PreanalyzedEntry(
                                    key = poolKey,
                                    lighting = lighting,
                                    rawCurve = out.curve,
                                    beatBands = bands,
                                    digest = digest,
                                    sampleRate = out.rate,
                                    durationMs = actualMs,
                                    allowDiskCache = allowDisk,
                                )
                            }
                            if (playable.isLocal) {
                                context.contentResolver.openAssetFileDescriptor(playable.contentUri, "r")?.use { asset ->
                                    asset.createInputStream().use { stream ->
                                        val (digest, len) = vocalFingerprint(stream, null, ::stillValid)
                                        if (asset.length >= 0 && asset.length != len) return@runInterruptible null
                                        decodeFromFd(asset.fileDescriptor, asset.startOffset, len, digest)
                                    }
                                }
                            } else {
                                val (input, _) = remoteUrl(streamUrl.toString(), playable.remoteHeaders, call, ::stillValid)
                                readVocalStream(
                                    context.cacheDir, input,
                                    current = { stillValid() && unmeteredThrottled() },
                                    reopenCache = null,
                                    lookup = { null },
                                    fromFile = { fd, len, digest -> decodeFromFd(fd, 0L, len, digest) },
                                )
                            }
                        } ?: return@withContext
                        synchronized(preanalyzedLock) {
                            preanalyzedPool[poolKey] = decodedEntry
                        }
                        Log.i(
                            TAG,
                            "next-prewarm=ready frames=${decodedEntry.rawCurve.size / 8} lowbr=$usedLowBr elapsedMs=${SystemClock.elapsedRealtime() - started}",
                        )
                    } finally {
                        cancelHook?.dispose()
                    }
                }
            } catch (e: CancellationException) {
                call.getAndSet(null)?.cancel()
                throw e
            } catch (e: Exception) {
                call.getAndSet(null)?.cancel()
                Log.i(TAG, "next-prewarm=skip(${e.javaClass.simpleName})")
            }
        }
    }

    private fun ensureInteractiveStageFlight(src: Source): StageFlight {
        val interactiveSrc = src.copy(
            allowStageSource = true,
            allowMeteredStage = true,
            wantBeatBands = true,
            requireBeatBands = true,
            interactiveStage = true,
        )
        synchronized(stageFlightLock) {
            activeStageFlight?.takeIf { it.interactive && it.matches(interactiveSrc) }?.let { return it }
            interactiveStageFlight?.cancel()
            val flight = StageFlight(interactiveSrc)
            interactiveStageFlight = flight
            activeStageFlight = flight
            flight.job = worker.launch {
                val owner = currentCoroutineContext()
                var resolvedWire: ByteArray? = null
                val begin = SystemClock.elapsedRealtime()
                val cpu = android.os.Debug.threadCpuTimeNanos()
                try {
                    Log.i(TAG, "grant=stage(on-demand=true)")
                    val analyzed = runInterruptible {
                        analyze(
                            interactiveSrc, flight.call, capture = false,
                            pendingAudio = AtomicReference(null),
                            stageFlight = flight,
                        ) {
                            !flight.canceled && owner.isActive && valid(interactiveSrc)
                        }
                    }
                    analyzed?.also { result ->
                        val entry = latest?.takeIf { it.matches(interactiveSrc) && it.digest == result.digest }
                            ?: Current(interactiveSrc, result)
                        resolvedWire = entry.wireBeatBands
                        if (!flight.canceled && valid(interactiveSrc)) {
                            latest = entry
                        }
                        val elapsed = SystemClock.elapsedRealtime() - begin
                        val threadCpu = (android.os.Debug.threadCpuTimeNanos() - cpu) / 1_000_000
                        Log.i(
                            TAG,
                            "source=${result.kind} frames=${result.lighting.curve.durationMs/20} bands=${result.beatBands != null} elapsedMs=$elapsed threadCpuMs=$threadCpu",
                        )
                    }.also { if (it == null && !flight.canceled && owner.isActive) Log.i(TAG, "source=unavailable(on-demand)") }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!flight.canceled && owner.isActive) {
                        Log.i(TAG, "fallback(on-demand)=${e.javaClass.simpleName}:${e.message?.take(48)}")
                    }
                } catch (_: LinkageError) {
                    // Fall back cleanly to WebView decode.
                } finally {
                    flight.wirePayload.set(resolvedWire)
                    flight.finishPreview()
                    flight.latch.countDown()
                    synchronized(stageFlightLock) {
                        if (resolvedWire == null && activeStageFlight === flight) activeStageFlight = null
                        if (interactiveStageFlight === flight) interactiveStageFlight = null
                    }
                }
            }
            return flight
        }
    }

    /**
     * Streams verified native 4-band Biquad RMS + 2048-pt spectral flux to Emily WebView,
     * allowing beatmap.js to skip redundant 30-40 MB fetch + AudioContext.decodeAudioData().
     * Returns immediately from shouldInterceptRequest; any in-flight wait runs on WebView IO thread.
     */
    internal fun openNativeBeatBands(
        song: Song,
        item: MediaItem?,
        grant: EmilyAnalysisAuthority?,
        stageRequested: Boolean,
        current: () -> Boolean,
    ): VocalCurveExchange.Reply? {
        val src = source(song, item, grant, player.recentAccountRevision.value) ?: return null
        if (!valid(src)) return null
        latest?.takeIf { it.matches(src) }?.wireBeatBands?.let { wire ->
            Log.i(TAG, "native-bands=memory bytes=${wire.size}")
            return VocalCurveExchange.Reply(ByteArrayInputStream(wire), wire.size.toLong())
        }
        promotePreanalyzedIfMatched(src)?.wireBeatBands?.let { wire ->
            Log.i(TAG, "native-bands=prewarm bytes=${wire.size}")
            return VocalCurveExchange.Reply(ByteArrayInputStream(wire), wire.size.toLong())
        }
        val interactiveNeeded = stageRequested || lastStageEnabled
        val activeFlight = synchronized(stageFlightLock) {
            activeStageFlight?.takeIf { it.matches(src) && (!interactiveNeeded || it.interactive) }
        }
        val initialFlight = activeFlight ?: if (interactiveNeeded) {
            ensureInteractiveStageFlight(src)
        } else {
            return null
        }
        return VocalCurveExchange.Reply(PendingBeatInput { open ->
            val waitStart = SystemClock.elapsedRealtime()
            val waitDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(INTERACTIVE_STAGE_WAIT_MS)
            var live = initialFlight
            var attempts = 0
            while (open() && current() && valid(src)) {
                while (live.latch.count != 0L && open() && current() && valid(src)) {
                    latest?.takeIf { it.matches(src) }?.wireBeatBands?.let { readyWire ->
                        val waited = SystemClock.elapsedRealtime() - waitStart
                        Log.i(TAG, "native-bands=hit-latest waitMs=$waited bytes=${readyWire.size}")
                        return@PendingBeatInput readyWire
                    }
                    val rem = waitDeadline - System.nanoTime()
                    if (rem <= 0L) break
                    live.latch.await(minOf(rem, 20_000_000L), TimeUnit.NANOSECONDS)
                }
                if (!open() || !current() || !valid(src)) return@PendingBeatInput null
                val payload = live.wirePayload.get() ?: latest?.takeIf { it.matches(src) }?.wireBeatBands
                if (payload != null) {
                    val waited = SystemClock.elapsedRealtime() - waitStart
                    Log.i(TAG, "native-bands=hit waitMs=$waited bytes=${payload.size}")
                    return@PendingBeatInput payload
                }
                // If an earlier flight was canceled by a benign lifecycle refresh while the song
                // is still active and valid, re-attach or kick off once before falling back to JS.
                if (live.canceled && attempts++ < 1 && System.nanoTime() < waitDeadline && (stageRequested || lastStageEnabled)) {
                    live = synchronized(stageFlightLock) { activeStageFlight?.takeIf { it.matches(src) } }
                        ?: ensureInteractiveStageFlight(src)
                    continue
                }
                val waited = SystemClock.elapsedRealtime() - waitStart
                Log.i(TAG, "native-bands=miss waitMs=$waited canceled=${live.canceled} bytes=0")
                return@PendingBeatInput null
            }
            null
        }, null)
    }

    /**
     * Streams the progressive ~40 s prefix 50 Hz stage curve while a slower/larger track is still
     * downloading, waking immediately with EOF if the full-song curve completes first.
     */
    internal fun openNativeStagePreview(
        song: Song,
        item: MediaItem?,
        grant: EmilyAnalysisAuthority?,
        stageRequested: Boolean,
        current: () -> Boolean,
    ): VocalCurveExchange.Reply? {
        if (!stageRequested && !lastStageEnabled) return null
        val src = source(song, item, grant, player.recentAccountRevision.value) ?: return null
        if (!valid(src)) return null
        // Already ready in memory or prewarm pool -> skip preview completely.
        if (latest?.takeIf { it.matches(src) }?.wireBeatBands != null) return null
        if (promotePreanalyzedIfMatched(src)?.wireBeatBands != null) return null
        val initialFlight = synchronized(stageFlightLock) {
            activeStageFlight?.takeIf { it.interactive && it.matches(src) }
        } ?: ensureInteractiveStageFlight(src)
        if (initialFlight.latch.count == 0L) return null
        return VocalCurveExchange.Reply(PendingBeatInput { open ->
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(10_000L)
            var live = initialFlight
            var attempts = 0
            while (open() && current() && valid(src)) {
                while (live.previewLatch.count != 0L && live.latch.count != 0L && open() && current() && valid(src)) {
                    val rem = deadline - System.nanoTime()
                    if (rem <= 0L) break
                    live.previewLatch.await(minOf(rem, 20_000_000L), TimeUnit.NANOSECONDS)
                }
                if (!open() || !current() || !valid(src)) return@PendingBeatInput null
                val preview = live.previewCurve.get()
                if (preview != null && live.latch.count != 0L) return@PendingBeatInput preview
                if (live.canceled && attempts++ < 1 && System.nanoTime() < deadline && (stageRequested || lastStageEnabled)) {
                    live = synchronized(stageFlightLock) {
                        activeStageFlight?.takeIf { it.interactive && it.matches(src) }
                    } ?: ensureInteractiveStageFlight(src)
                    continue
                }
                return@PendingBeatInput null
            }
            null
        }, null)
    }

    /**
     * Returns the exact origin tag ("fresh", "prewarm", "memory", or "disk") for the current song's
     * 50 Hz curve so the UI truthfully distinguishes fresh computation, proactive next-track prewarm,
     * local disk cache reuse, and in-memory reuse.
     */
    internal fun consumeStageOrigin(
        song: Song,
        item: MediaItem?,
        grant: EmilyAnalysisAuthority?,
        token: String,
    ): String {
        if (!StageCurveCache.validToken(token)) return "disk"
        val src = source(song, item, grant, player.recentAccountRevision.value) ?: return "disk"
        if (!valid(src)) return "disk"
        val digest = token.substringAfter('-')
        val owner = latest?.takeIf { it.matches(src) && it.digest == digest } ?: return "disk"
        return if (owner.originKind in setOf("fresh", "prewarm") && owner.originConsumed.compareAndSet(false, true)) {
            owner.originKind
        } else if (owner.originKind == "disk") {
            "disk"
        } else {
            "memory"
        }
    }

    /**
     * Serves the verified in-memory 50 Hz stage curve for private-playback-account tracks
     * (which are never persisted to StageCurveCache on disk) so they still skip slow JS analysis.
     */
    internal fun openMemoryStageCurve(
        song: Song,
        item: MediaItem?,
        grant: EmilyAnalysisAuthority?,
        token: String,
        current: () -> Boolean,
    ): ByteArray? {
        if (!StageCurveCache.validToken(token) || !current()) return null
        val src = source(song, item, grant, player.recentAccountRevision.value) ?: return null
        if (!valid(src)) return null
        val digest = token.substringAfter('-')
        val owner = latest?.takeIf { it.matches(src) && it.digest == digest } ?: return null
        return owner.rawCurve.takeIf { it.isNotEmpty() && current() }
    }

    private class PendingBeatInput(
        private var load: ((() -> Boolean) -> ByteArray?)?,
    ) : InputStream() {
        @Volatile private var closed = false
        private var bytes: ByteArrayInputStream? = null

        @Synchronized private fun input(): ByteArrayInputStream? {
            if (closed) return null
            val task = load ?: return bytes
            load = null
            try {
                val raw = task { !closed } ?: return null
                if (!closed && raw.isNotEmpty()) bytes = ByteArrayInputStream(raw)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                // Fall back seamlessly to WebView AudioContext decode.
            }
            return if (closed) null else bytes
        }

        override fun read(): Int = input()?.read() ?: -1
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            if (len == 0) 0 else input()?.read(b, off, len) ?: -1
        override fun close() {
            closed = true
            load = null
            bytes = null
        }
    }

    /** Non-blocking reuse of an already-computed 50 Hz vocal curve for the currently active song. */
    fun currentCurveFor(song: Song): SongVocalCurve? {
        val owner = latest ?: return null
        val item = player.activePlayerOrNull()?.currentMediaItem ?: return null
        val grant = if (song.isLocal) null else access.emilyAnalysisAuthority.value
        val input = source(song, item, grant, player.recentAccountRevision.value) ?: return null
        return if (owner.matches(input) && valid(input)) owner.curve else null
    }

    /** Main-only guard for publishing a prepared result after the background worker yielded. */
    fun ownsCurve(song: Song, curve: SongVocalCurve): Boolean {
        val owner = latest?.takeIf { it.curve === curve } ?: return false
        val item = player.activePlayerOrNull()?.currentMediaItem ?: return false
        val grant = if (song.isLocal) null else access.emilyAnalysisAuthority.value
        val input = source(song, item, grant, player.recentAccountRevision.value) ?: return false
        return owner.matches(input) && valid(input)
    }

    /** Bind an optional Mandarin session to the exact recording that produced the curve.
     * This path may read local media or the player's complete cache. It cannot open a URL.
     * A content change, expired grant or a switch of the active source revokes the session. */
    internal suspend fun withAlignmentAudio(
        song: Song, curve: SongVocalCurve,
        process: suspend (LyricPcm, () -> Boolean, VocalKernel.Decoder?) -> Unit,
    ) {
        val owner = latest?.takeIf { it.curve === curve } ?: return
        val item = player.activePlayerOrNull()?.currentMediaItem ?: return
        val grant = if (song.isLocal) null else access.emilyAnalysisAuthority.value
        val source = source(song, item, grant, player.recentAccountRevision.value) ?: return
        if (!owner.matches(source) || !valid(source)) return
        withContext(analysis) {
            val session = currentCoroutineContext()
            var checkAfter = 0L
            var budget = true
            fun active(): Boolean {
                if (!session.isActive || latest !== owner || !valid(source)) return false
                val now = SystemClock.elapsedRealtime()
                if (now >= checkAfter) {
                    budget = !powerConstrained()
                    checkAfter = now + 1500L
                }
                return budget
            }
            if (!active()) return@withContext
            owner.recording.getAndSet(null)?.use { shared ->
                Log.i(TAG, "alignment audio=shared")
                process(shared, ::active, null)
                return@withContext
            }
            // A warm curve has no retained audio. Decode sequentially with the same
            // FIR only, never run the vocal model twice or seek in an MP3 index.
            suspend fun warm(fd: FileDescriptor, start: Long, size: Long) {
                LyricPcm.allocate(song.durationMs)?.use { samples ->
                    VocalKernel.Decoder(
                        context, fd, start, size, song.durationMs, samples,
                        onlyPcm = true, captureBands = false, current = ::active,
                    ).use {
                        if (!active()) return
                        Log.i(TAG, "alignment audio=incremental")
                        process(samples, ::active, it)
                    }
                }
            }
            if (song.isLocal) {
                context.contentResolver.openAssetFileDescriptor(song.contentUri, "r")?.use { asset ->
                    asset.createInputStream().use { stream ->
                        val (digest, size) = runInterruptible { vocalFingerprint(stream, null, ::active) }
                        if (digest == owner.digest && (asset.length < 0 || size == asset.length) && active()) {
                            warm(asset.fileDescriptor, asset.startOffset, size)
                        }
                    }
                }
            } else {
                if (!awaitCompleteAnalysisAudio(context, item) || !active()) return@withContext
                openCompleteAnalysisAudio(context, item)?.use { stream ->
                    val tmp = File.createTempFile("lyric-clip-", ".tmp", context.cacheDir)
                    try {
                        RandomAccessFile(tmp, "rw").use { audio ->
                            check(tmp.delete())
                            val (digest, size) = runInterruptible { vocalFingerprint(stream, audio, ::active) }
                            if (digest == owner.digest && active()) warm(audio.fd, 0L, size)
                        }
                    } finally { if (tmp.exists()) tmp.delete() }
                }
            }
        }
    }

    private fun powerConstrained(): Boolean {
        val power = context.getSystemService(PowerManager::class.java)
        val memory = context.getSystemService(ActivityManager::class.java)
        return power?.isPowerSaveMode == true || memory?.isLowRamDevice == true ||
            (android.os.Build.VERSION.SDK_INT >= 29 && power != null &&
                power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE)
    }

    private fun unmetered(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return !manager.isActiveNetworkMetered &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            (caps.linkDownstreamBandwidthKbps == 0 || caps.linkDownstreamBandwidthKbps >= 4000)
    }

    private fun remote(
        source: Source,
        call: AtomicReference<Call?>,
        current: () -> Boolean,
        overrideUrl: String? = null,
        overrideHeaders: Map<String, String>? = null,
    ): Pair<InputStream, Long?> {
        val song = source.song
        val url = overrideUrl ?: song.remoteStreamUrl ?: song.contentUri.toString()
        val rawHeaders = overrideHeaders ?: song.remoteHeaders
        return remoteUrl(url, rawHeaders, call, current)
    }

    private fun remoteUrl(
        url: String,
        rawHeaders: Map<String, String>,
        call: AtomicReference<Call?>,
        current: () -> Boolean,
    ): Pair<InputStream, Long?> {
        val headers = allowedAnalysisHeaders(rawHeaders)
        val client = scopedPlaybackRequestClient(clients, headers.keys).newBuilder()
            .cookieJar(CookieJar.NO_COOKIES).cache(null)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true).build()
        val gateway = VerifiedAnalysisMediaGateway(client, mediaStore, { call.set(it) }, { call.compareAndSet(it, null) })
        val media = gateway.read(url, null, 0, true, current, headers)
            as VerifiedAnalysisMediaGateway.Result.Binary
        if (media.status != 200) { media.input.close(); error("Incomplete analysis") }
        return media.input to media.bytes
    }

    private class PlaybackYieldException : java.io.IOException("Yielded to live playback seek")

    private companion object {
        const val TAG = "SongVocalCurve"
        const val INTERACTIVE_STAGE_WAIT_MS = 30_000L
        const val LOW_BITRATE_RESOLVE_TIMEOUT_MS = 1_400L
        val PLAYLIST_FORMATS = setOf("m3u8", "mpd", "application/vnd.apple.mpegurl", "application/x-mpegurl", "application/dash+xml")
    }
}

