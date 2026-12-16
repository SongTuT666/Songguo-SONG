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
import com.songguomusic.app.data.model.Song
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
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.io.RandomAccessFile
import java.lang.ref.WeakReference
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

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
class SongVocalCurveService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val player: PlayerController,
    private val access: SongAnalysisAccess,
    private val settings: SettingsRepository,
    private val clients: SongHttpClients,
) {
    private val analysis = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "SONG-VocalCurve").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val worker = CoroutineScope(SupervisorJob() + analysis)

    private val recentPlaybackCurves = RecentPlaybackCurves()
    private val cache by lazy { StageCurveCache(File(context.cacheDir, "emily-stage-v1")) }
    private val mediaStore by lazy {
        // The gateway receives no retention key. Playback remains the sole
        // encoded cache for native lyrics, even with a strong validator.
        VerifiedAnalysisMediaStore(File(context.cacheDir, "lyric-analysis"), maxEntryBytes = 0)
    }

    private data class Source(
        val song: Song, val item: MediaItem, val authority: EmilyAnalysisAuthority?, val revision: Long,
        val allowStageSource: Boolean = false,
    )
    private data class Analysis(val kind: String, val lighting: PlayerVocalLight, val digest: String,
                                val audio: LyricPcm? = null)
    private class Flight(
        val task: Deferred<Analysis?>, val call: AtomicReference<Call?>, val pendingAudio: AtomicReference<LyricPcm?>,
    ) {
        var readers = 0
    }
    // Main-thread ownership only. Retain no signed URL after a media item is
    // released. A different player item must prove its entire digest again.
    private val flights = mutableMapOf<Source, Flight>()
    private class Current(source: Source, value: Analysis) {
        val lighting = value.lighting
        val curve = lighting.curve
        val digest = value.digest
        val recording = AtomicReference(value.audio)
        private val item = WeakReference(source.item)
        private val song = WeakReference(source.song)
        private val grant = source.authority
        private val revision = source.revision
        fun matches(source: Source) = item.get() === source.item && song.get() === source.song &&
            grant == source.authority && revision == source.revision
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

    private fun source(song: Song, item: MediaItem?, grant: EmilyAnalysisAuthority?, revision: Long): Source? {
        val config = item?.localConfiguration ?: return null
        if (song.durationMs !in 1..900_000L || song.isTrial || song.externalPlaybackUri != null ||
            item.mediaId != song.stableKey || player.currentSong.value != song || config.uri != song.contentUri ||
            !emilyAllowsFileAnalysis(item.mediaId, config.drmConfiguration != null, config.tag, song)) return null
        if (song.isLocal) {
            if (config.uri.scheme !in setOf("file", "content")) return null
        } else if (grant == null || grant.epoch <= 0 || song.source.name !in grant.knownSources ||
            System.currentTimeMillis() >= grant.rightsDeadlineMs) return null
        return Source(song, item, grant, revision)
    }

    private fun valid(s: Source) = player.currentSong.value == s.song && !player.qualitySwitching.value &&
        player.recentAccountRevision.value == s.revision && (s.authority == null ||
        (access.emilyAnalysisAuthority.value == s.authority && System.currentTimeMillis() < s.authority.rightsDeadlineMs))

    internal suspend fun observe(song: Song, capture: Boolean, publish: (PlayerVocalLight?) -> Unit) {
        settings.emilyVisualSettings.map { lyricAnalysisPolicy(it, capture) }.distinctUntilChanged().flatMapLatest { policy ->
            if (policy == LyricAnalysisPolicy.OFF) {
                Log.i(TAG, "source=off")
                flowOf(null)
            } else {
                val grants = if (song.isLocal) flowOf(null) else access.emilyAnalysisAuthority
                combine(mediaItems(), grants, player.recentAccountRevision) { item, grant, revision ->
                    source(song, item, grant, revision)?.let { source ->
                        if (policy == LyricAnalysisPolicy.ALLOW_STAGE_SOURCE) source.copy(allowStageSource = true)
                        else source
                    }
                }
            }
        }.distinctUntilChanged().collectLatest { source ->
            if (source == null || !valid(source)) {
                latest = null
                publish(null)
                return@collectLatest
            }
            Log.i(TAG, "grant=active")
            val deadline = source.authority?.rightsDeadlineMs ?: Long.MAX_VALUE
            var owned: Current? = null
            try {
                withTimeoutOrNull((deadline - System.currentTimeMillis()).coerceAtLeast(1L)) {
                    val old = latest?.takeIf { it.matches(source) }
                    publish(old?.lighting)
                    if (old != null) Log.i(TAG, "source=memory")
                    if (old == null) {
                        latest = null
                        // Only an explicitly enabled, entirely on-device alignment gets
                        // the shorter dwell. A fling cannot advance a network request.
                        delay(if (capture && (song.isLocal || !source.allowStageSource)) 180L else 500L)
                        if (!valid(source)) return@withTimeoutOrNull
                        val result = acquire(source, capture)
                        if (result != null && valid(source) && player.activePlayerOrNull()?.currentMediaItem == source.item) {
                            val entry = Current(source, result)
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
                    awaitCancellation()
                }
            } finally {
                // Only the small curve can outlive a visible, authorized page.
                owned?.recording?.getAndSet(null)?.let { audio -> worker.launch { audio.close() } }
            }
            if (deadline != Long.MAX_VALUE) {
                latest = null
                publish(null)
            }
        }
    }

    private suspend fun acquire(source: Source, capture: Boolean): Analysis? {
        val flight = flights.getOrPut(source) {
            val call = AtomicReference<Call?>()
            val pendingAudio = AtomicReference<LyricPcm?>()
            val task = worker.async {
                val owner = currentCoroutineContext()
                try {
                    // A first visit often precedes the last playback cache span. Wait
                    // passively in the same cancellable flight on a device-only policy.
                    val cacheOnly = !source.song.isLocal &&
                        (!source.allowStageSource || powerConstrained() || !unmetered())
                    if (cacheOnly && !awaitCompleteAnalysisAudio(context, source.item)) return@async null
                    if (!valid(source)) return@async null
                    val input = if (cacheOnly) source.copy(allowStageSource = false) else source
                    val begin = SystemClock.elapsedRealtime()
                    val cpu = android.os.Debug.threadCpuTimeNanos()
                    val analyzed = try {
                        runInterruptible {
                            analyze(input, call, capture, pendingAudio) { owner.isActive && valid(source) }
                        }
                    } catch (e: java.io.IOException) {
                        if (cacheOnly || source.song.isLocal || !owner.isActive || !valid(source) ||
                            openCompleteAnalysisAudio(context, source.item) != null
                        ) {
                            throw e
                        }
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
                    analyzed?.also { (kind, lighting) ->
                        val elapsed = SystemClock.elapsedRealtime() - begin
                        val threadCpu = (android.os.Debug.threadCpuTimeNanos() - cpu) / 1_000_000
                        Log.i(TAG, "source=$kind frames=${lighting.curve.durationMs/20} elapsedMs=$elapsed threadCpuMs=$threadCpu")
                    }.also { if (it == null && owner.isActive) Log.i(TAG, "source=unavailable") }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (owner.isActive) Log.i(TAG, "fallback=${e.javaClass.simpleName}:${e.message?.take(48)}")
                    null
                } catch (_: LinkageError) { null }
            }
            Flight(task, call, pendingAudio)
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
                // Same serial worker as decode. An aborted or unclaimed capture must
                // be cleared even if cancellation won the race with await().
                worker.launch { flight.pendingAudio.getAndSet(null)?.close() }
            }
        }
    }

    private fun analyze(
        s: Source, call: AtomicReference<Call?>, capture: Boolean,
        pendingAudio: AtomicReference<LyricPcm?>, current: () -> Boolean,
    ): Analysis? {
        if (!current()) return null
        val song = s.song
        val uri = song.contentUri
        val representation = stageRepresentation(song)
        val scope = if (song.isLocal) "local" else {
            if (fusionStreamUrl(song) == null) return null
            stageOnlineScope(requireNotNull(s.authority), song.stableKey, uri.toString(), representation)
        }
        fun key(token: String) = stageCurveKey(scope, song.stableKey, representation, token)
        fun proof(digest: String, fromDevice: Boolean) = recentPlaybackCurves.proof(
            s.authority, s.revision, song.stableKey, representation, digest,
            completePlaybackCache = fromDevice && !song.isLocal, nowMs = System.currentTimeMillis(),
        )
        fun read(digest: String, proof: RecentPlaybackCurves.Proof?): Analysis? {
            var matched = ""
            cache.readCompatible("48000-$digest") { token -> key(token).also { matched = it } }?.let { bytes ->
                PlayerVocalLight.fromStage(bytes, song.durationMs)?.let {
                    if (!current()) return null
                    recentPlaybackCurves.remember(proof, matched)
                    return Analysis("cache", it, digest)
                }
            }
            if (!current()) return null
            recentPlaybackCurves.read(proof, cache)?.let { bytes ->
                PlayerVocalLight.fromStage(bytes, song.durationMs)?.let {
                    if (!current()) return null
                    return Analysis("revalidated", it, digest)
                }
            }
            return null
        }
        fun process(fd: FileDescriptor, start: Long, size: Long, digest: String, fromDevice: Boolean): Analysis? {
            check(current())
            val proof = proof(digest, fromDevice)
            val ticket = key("48000-$digest")
            fun calculate(): Analysis? {
                if (powerConstrained()) return null
                var nextThermalCheck = SystemClock.elapsedRealtime() + 2_000L
                val samples = if (fromDevice && capture) LyricPcm.allocate(song.durationMs) else null
                pendingAudio.set(samples)
                val (rate, bytes) = VocalKernel.decode(context, fd, start, size, song.durationMs, samples) {
                    val now = SystemClock.elapsedRealtime()
                    if (!current()) false else if (now < nextThermalCheck) true else {
                        nextThermalCheck = now + 2_000L
                        !powerConstrained()
                    }
                }
                check(current())
                val lighting = PlayerVocalLight.fromStage(bytes, song.durationMs) ?: return null
                val fileKey = key("$rate-$digest")
                cache.write(fileKey, bytes, current)
                if (current()) recentPlaybackCurves.remember(proof, fileKey)
                return Analysis("native", lighting, digest, samples?.takeIf { it.received > 0 })
            }
            return VocalCurveExchange.shared.native(ticket, current, { read(digest, proof) }, ::calculate)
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
        val likely = recentPlaybackCurves.mayReuse(
            s.authority, s.revision, song.stableKey, representation, System.currentTimeMillis(),
        )
        val cached = openCompleteAnalysisAudio(context, s.item)
        val input = cached ?: if (s.allowStageSource && !powerConstrained() && unmetered()) {
            remote(s, call, current)
        } else return null
        Log.i(TAG, if (cached != null) "medium=playback-cache" else "medium=unmetered")
        var nextNetworkCheck = SystemClock.elapsedRealtime() + 500L
        return readVocalStream(
            context.cacheDir, input,
            current = {
                if (cached == null && SystemClock.elapsedRealtime() >= nextNetworkCheck) {
                    check(unmetered() && !powerConstrained())
                    nextNetworkCheck = SystemClock.elapsedRealtime() + 500L
                }
                current()
            },
            reopenCache = if (cached != null && likely) {
                { openCompleteAnalysisAudio(context, s.item) }
            } else null,
            lookup = { digest ->
                read(digest, proof(digest, true))?.also { Log.i(TAG, "playback-cache scratch=skipped") }
            },
            fromFile = { fd, length, digest -> process(fd, 0L, length, digest, cached != null) },
        )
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
                    VocalKernel.Decoder(context, fd, start, size, song.durationMs, samples, true, ::active).use {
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

    private fun remote(source: Source, call: AtomicReference<Call?>, current: () -> Boolean): InputStream {
        val song = source.song
        val headers = allowedAnalysisHeaders(song.remoteHeaders)
        val client = scopedPlaybackRequestClient(clients, headers.keys).newBuilder()
            .cookieJar(CookieJar.NO_COOKIES).cache(null)
            .readTimeout(12, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).build()
        val gateway = VerifiedAnalysisMediaGateway(client, mediaStore, { call.set(it) }, { call.compareAndSet(it, null) })
        val media = gateway.read(requireNotNull(song.remoteStreamUrl), null, 0, true, current, headers)
            as VerifiedAnalysisMediaGateway.Result.Binary
        if (media.status != 200) { media.input.close(); error("Incomplete analysis") }
        return media.input
    }

    private companion object { const val TAG = "SongVocalCurve" }
}

