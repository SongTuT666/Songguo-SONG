package com.songguomusic.app.player

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.songguomusic.app.network.SongHttpClients
import java.io.File
import java.io.IOException
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Headers
import okhttp3.Request

internal const val NEIGHBOR_AUDIO_CACHE_KEY_PREFIX = "song-neighbor-audio:v1:"
internal const val STREAM_AUDIO_CACHE_KEY_PREFIX = "song-stream-audio:v2:"
internal const val OFFLINE_CACHE_URI_SCHEME = "songcache"
internal const val DEFAULT_AUDIO_CACHE_LIMIT_MB = 512
internal const val AUDIO_CACHE_UNLIMITED_MB = -1
internal val AUDIO_CACHE_LIMITS_MB = listOf(256, 512, 1024, 2048, 4096, AUDIO_CACHE_UNLIMITED_MB)
private const val AUDIO_CACHE_UNLIMITED_SAFETY_BYTES = 16L * 1024L * 1024L * 1024L
private const val MAX_TRACK_BYTES = 256L * 1024 * 1024
// Pre-buffer 2.5 MB head (~65s MP3 / ~18-24s FLAC) for instant skip & fast seeking.
private const val PREFETCH_HEAD_BYTES = 2560L * 1024L

internal object AudioCacheRuntimePolicy {
    @Volatile var listenAndCacheEnabled: Boolean = true
    @Volatile var wifiOnlyCaching: Boolean = false
    @Volatile var maxCacheBytes: Long = DEFAULT_AUDIO_CACHE_LIMIT_MB.toLong() * 1024L * 1024L
    @Volatile var limitConfigured: Boolean = false
    @Volatile var isUnmeteredNetwork: () -> Boolean = { true }
    @Volatile var onSpanMutated: ((cacheKey: String) -> Unit)? = null

    fun limitMbToBytes(limitMb: Int): Long = when {
        limitMb == AUDIO_CACHE_UNLIMITED_MB -> AUDIO_CACHE_UNLIMITED_SAFETY_BYTES
        limitMb <= 0 -> 0L
        else -> limitMb.toLong() * 1024L * 1024L
    }

    fun shouldWriteToDisk(): Boolean {
        if (!listenAndCacheEnabled || maxCacheBytes <= 0L) return false
        if (wifiOnlyCaching && !isUnmeteredNetwork()) return false
        return true
    }
}

@UnstableApi
private class DynamicLruAudioCacheEvictor(initialMaxBytes: Long) : CacheEvictor {
    private val lock = Any()
    private val leastRecentlyUsed = TreeSet<CacheSpan> { lhs, rhs ->
        val diff = lhs.lastTouchTimestamp - rhs.lastTouchTimestamp
        when {
            diff < 0L -> -1
            diff > 0L -> 1
            else -> lhs.compareTo(rhs)
        }
    }
    @Volatile private var maxBytes: Long = initialMaxBytes.coerceAtLeast(0L)
    private var currentBytes: Long = 0L

    fun updateMaxBytes(newMaxBytes: Long) {
        maxBytes = newMaxBytes.coerceAtLeast(0L)
    }

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) {
            evictCache(cache, length)
        }
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        synchronized(lock) {
            if (leastRecentlyUsed.add(span)) {
                currentBytes += span.length
            }
        }
        evictCache(cache, 0L)
        AudioCacheRuntimePolicy.onSpanMutated?.invoke(span.key)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        synchronized(lock) {
            if (leastRecentlyUsed.remove(span)) {
                currentBytes = (currentBytes - span.length).coerceAtLeast(0L)
            }
        }
        AudioCacheRuntimePolicy.onSpanMutated?.invoke(span.key)
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        synchronized(lock) {
            if (leastRecentlyUsed.remove(oldSpan)) {
                currentBytes = (currentBytes - oldSpan.length).coerceAtLeast(0L)
            }
            if (leastRecentlyUsed.add(newSpan)) {
                currentBytes += newSpan.length
            }
        }
    }

    fun evictToCurrentLimit(cache: Cache) {
        evictCache(cache, 0L)
    }

    private fun evictCache(cache: Cache, requiredSpace: Long) {
        // Never evict pre-existing spans during SimpleCache.loadDirectory() before DataStore
        // delivers the user's configured cache limit (prevents wiping >512 MB caches on cold start).
        if (!AudioCacheRuntimePolicy.limitConfigured) return
        val limit = maxBytes
        while (true) {
            val victim = synchronized(lock) {
                if (currentBytes + requiredSpace <= limit || leastRecentlyUsed.isEmpty()) null
                else leastRecentlyUsed.firstOrNull { !NeighborAudioDiskCache.hasActiveReader(it.key) }
            } ?: break
            runCatching { cache.removeSpan(victim) }.onFailure { break }
        }
    }
}

internal fun isAudioDiskCacheKey(key: String?): Boolean =
    key != null && (key.startsWith(STREAM_AUDIO_CACHE_KEY_PREFIX) || key.startsWith(NEIGHBOR_AUDIO_CACHE_KEY_PREFIX))

@UnstableApi
private object NeighborAudioDiskCache {
    val prefetchSlots = kotlinx.coroutines.sync.Semaphore(1)
    private val keyLocks = ConcurrentHashMap<String, Mutex>()
    private val stateLock = Any()
    private val activeReaders = HashMap<String, Int>()
    private val activePrefetches = ConcurrentHashMap<String, () -> Unit>()
    private val pendingEvictions = HashSet<String>()
    private val evictionsInFlight = HashSet<String>()
    private val evictionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val evictor = DynamicLruAudioCacheEvictor(AudioCacheRuntimePolicy.maxCacheBytes)
    private var cache: SimpleCache? = null

    fun keyLock(key: String): Mutex {
        if (keyLocks.size > 256) {
            keyLocks.entries.removeIf { !it.value.isLocked }
        }
        return keyLocks.computeIfAbsent(key) { Mutex() }
    }

    fun tryAcquireReaderIfNotEvicting(key: String): Boolean = synchronized(stateLock) {
        if (key in pendingEvictions) return false
        activeReaders[key] = (activeReaders[key] ?: 0) + 1
        true
    }

    fun releaseReader(context: Context, key: String) {
        val launchEviction = synchronized(stateLock) {
            val next = (activeReaders[key] ?: 0) - 1
            if (next <= 0) activeReaders.remove(key) else activeReaders[key] = next
            next <= 0 && key in pendingEvictions && evictionsInFlight.add(key)
        }
        if (launchEviction) {
            val app = context.applicationContext
            evictionScope.launch {
                try {
                    while (true) {
                        var evicted = false
                        keyLock(key).withLock {
                            val shouldRemove = synchronized(stateLock) {
                                key in pendingEvictions && (activeReaders[key] ?: 0) <= 0
                            }
                            if (shouldRemove) {
                                runCatching { get(app)?.removeResource(key) }
                                evicted = true
                            }
                        }
                        val done = synchronized(stateLock) {
                            if (evicted && (activeReaders[key] ?: 0) <= 0) {
                                pendingEvictions.remove(key)
                            }
                            val keepGoing = key in pendingEvictions && (activeReaders[key] ?: 0) <= 0
                            if (!keepGoing) {
                                evictionsInFlight.remove(key)
                            }
                            !keepGoing
                        }
                        if (done) break
                    }
                } catch (t: Throwable) {
                    synchronized(stateLock) {
                        evictionsInFlight.remove(key)
                    }
                    throw t
                }
            }
        }
    }

    fun hasActiveReader(key: String): Boolean = synchronized(stateLock) { (activeReaders[key] ?: 0) > 0 }

    fun isPendingEviction(key: String): Boolean = synchronized(stateLock) { key in pendingEvictions }

    fun markPendingEviction(key: String) {
        synchronized(stateLock) {
            pendingEvictions.add(key)
        }
    }

    fun clearPendingEvictionIfIdle(key: String) {
        synchronized(stateLock) {
            if ((activeReaders[key] ?: 0) <= 0) {
                pendingEvictions.remove(key)
            }
        }
    }

    fun registerPrefetch(key: String, cancel: () -> Unit) {
        activePrefetches[key] = cancel
    }

    fun unregisterPrefetch(key: String, cancel: () -> Unit) {
        activePrefetches.remove(key, cancel)
    }

    fun cancelPrefetchFor(key: String) {
        activePrefetches.remove(key)?.invoke()
    }

    fun cancelAllPrefetches() {
        activePrefetches.keys.toList().forEach(::cancelPrefetchFor)
    }

    @Synchronized
    fun get(context: Context): SimpleCache? = runCatching {
        evictor.updateMaxBytes(AudioCacheRuntimePolicy.maxCacheBytes)
        val instance = cache ?: SimpleCache(
            File(context.cacheDir, "neighbor-audio-v1"),
            evictor,
            StandaloneDatabaseProvider(context),
        ).also { cache = it }
        instance.checkInitialization()
        instance
    }.getOrNull()

    fun applyMaxBytes(context: Context, limitBytes: Long) {
        AudioCacheRuntimePolicy.maxCacheBytes = limitBytes
        AudioCacheRuntimePolicy.limitConfigured = true
        evictor.updateMaxBytes(limitBytes)
        val app = context.applicationContext
        evictionScope.launch {
            runCatching { get(app)?.let(evictor::evictToCurrentLimit) }
        }
    }

    suspend fun clearAll(context: Context) {
        cancelAllPrefetches()
        val instance = get(context.applicationContext) ?: return
        val keys = runCatching { instance.keys.toList() }.getOrDefault(emptyList())
        for (k in keys) {
            // Mark pending eviction BEFORE checking readers so no reader can slip in between
            // the idle check and removeResource(), and no exiting reader can miss pendingEvictions.
            markPendingEviction(k)
            keyLock(k).withLock {
                if (!hasActiveReader(k)) {
                    runCatching { instance.removeResource(k) }
                    clearPendingEvictionIfIdle(k)
                }
            }
        }
    }
}

@UnstableApi
internal fun applyAudioCacheLimitMb(context: Context, limitMb: Int) {
    NeighborAudioDiskCache.applyMaxBytes(context, AudioCacheRuntimePolicy.limitMbToBytes(limitMb))
}

@UnstableApi
internal fun cancelAllNeighborAudioPrefetches() {
    NeighborAudioDiskCache.cancelAllPrefetches()
}

@UnstableApi
internal fun hasCompleteCachedAudio(context: Context, cacheKey: String): Boolean {
    if (!isAudioDiskCacheKey(cacheKey)) return false
    if (NeighborAudioDiskCache.isPendingEviction(cacheKey)) return false
    val cache = NeighborAudioDiskCache.get(context.applicationContext) ?: return false
    return runCatching { cache.hasWholeTrack(cacheKey) }.getOrDefault(false)
}

@UnstableApi
internal fun inspectCachedAudioStats(context: Context, cacheKey: String): Pair<Long, Long> {
    if (!isAudioDiskCacheKey(cacheKey)) return 0L to 0L
    val cache = NeighborAudioDiskCache.get(context.applicationContext) ?: return 0L to 0L
    return runCatching {
        val total = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
            .takeIf { it in 1..MAX_TRACK_BYTES } ?: 0L
        val cached = if (total > 0L) {
            cache.getCachedBytes(cacheKey, 0L, total)
        } else {
            cache.getCachedSpans(cacheKey).sumOf { it.length }
        }
        cached to total
    }.getOrDefault(0L to 0L)
}

@UnstableApi
internal fun allAudioDiskCacheKeys(context: Context): Set<String> {
    val cache = NeighborAudioDiskCache.get(context.applicationContext) ?: return emptySet()
    return runCatching { cache.keys.toSet() }.getOrDefault(emptySet())
}

@UnstableApi
internal suspend fun clearAllAudioDiskCache(context: Context) {
    NeighborAudioDiskCache.clearAll(context)
}

@UnstableApi
private fun Cache.hasWholeTrack(key: String): Boolean {
    val bytes = ContentMetadata.getContentLength(getContentMetadata(key))
    return bytes in 1..MAX_TRACK_BYTES && isCached(key, 0, bytes)
}

/** No polling or upstream. A cache callback can run on the writer thread under its lock:
 * only enqueue a hint. The existing analysis worker checks the authoritative length and
 * continuous range, including any span that arrived while the listener was installed. */
@UnstableApi
internal suspend fun awaitAnalysisCoverage(cache: Cache, key: String) {
    if (cache.hasWholeTrack(key)) return
    val updates = Channel<Unit>(Channel.CONFLATED)
    val listener = object : Cache.Listener {
        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
            if (span.key == key) updates.trySend(Unit)
        }
        override fun onSpanRemoved(cache: Cache, span: CacheSpan) = Unit
        override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = Unit
    }
    cache.addListener(key, listener)
    try {
        while (!cache.hasWholeTrack(key)) {
            updates.receive()
            // An adjacent-track fill can commit its metadata just after the final span.
            delay(120)
        }
    } finally {
        cache.removeListener(key, listener)
        updates.close()
    }
}

@UnstableApi
private fun androidx.media3.common.MediaItem.analysisCacheKey(): String? {
    val source = localConfiguration ?: return null
    if (source.drmConfiguration != null || source.uri.scheme !in setOf("https", "http")) return null
    return source.customCacheKey?.takeIf(::isAudioDiskCacheKey)
}

@UnstableApi
internal suspend fun awaitCompleteAnalysisAudio(context: Context, item: androidx.media3.common.MediaItem): Boolean {
    val key = item.analysisCacheKey() ?: return false
    val cache = NeighborAudioDiskCache.get(context.applicationContext) ?: return false
    awaitAnalysisCoverage(cache, key)
    return true
}

/** An optional offline observer of an already-authorized MediaItem. No upstream,
 * writes, eviction, prefetch cancellation or access to a different rendition. */
@UnstableApi
internal fun openCompleteAnalysisAudio(context: Context, item: androidx.media3.common.MediaItem): java.io.InputStream? {
    val source = item.localConfiguration ?: return null
    val key = item.analysisCacheKey() ?: return null
    val app = context.applicationContext
    val cache = NeighborAudioDiskCache.get(app) ?: return null
    if (!NeighborAudioDiskCache.tryAcquireReaderIfNotEvicting(key)) return null
    val length = runCatching {
        if (!cache.hasWholeTrack(key)) -1L
        else ContentMetadata.getContentLength(cache.getContentMetadata(key))
    }.getOrDefault(-1L)
    if (length !in 1..MAX_TRACK_BYTES) {
        NeighborAudioDiskCache.releaseReader(app, key)
        return null
    }
    return SynchronizedCacheInputStream(app, cache, source.uri, key, length)
}

/**
 * Thread-safe sequential [java.io.InputStream] over an already-complete [SimpleCache] track.
 * Holds a reader ref for its lifetime and serializes read/skip/close so asynchronous cancellation
 * (e.g. WebView track switches) can never race Media3's unsynchronized CacheDataSource/DataSourceInputStream.
 */
@UnstableApi
private class SynchronizedCacheInputStream(
    private val appContext: Context,
    private val cache: SimpleCache,
    private val uri: Uri,
    private val cacheKey: String,
    private val totalLength: Long,
) : java.io.InputStream() {
    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private var dataSource: DataSource? = null
    private var opened = false
    private var position = 0L

    private fun ensureOpenLocked(): DataSource? {
        if (closed.get()) return null
        dataSource?.let { return it }
        if (opened) return null
        opened = true
        val ds = CacheDataSource.Factory()
            .setCache(cache)
            .setCacheWriteDataSinkFactory(null)
            .createDataSource()
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setKey(cacheKey)
            .setPosition(position)
            .setLength(totalLength - position)
            .build()
        try {
            ds.open(spec)
            dataSource = ds
            return ds
        } catch (error: RuntimeException) {
            runCatching { ds.close() }
            if (closed.get()) return null
            throw IOException("本地音频缓存读取中断", error)
        }
    }

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n <= 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        synchronized(lock) {
            if (closed.get() || position >= totalLength) return -1
            val ds = ensureOpenLocked() ?: return -1
            val toRead = minOf(len.toLong(), totalLength - position).toInt()
            return try {
                val n = ds.read(b, off, toRead)
                if (n > 0) position += n
                n
            } catch (error: RuntimeException) {
                if (closed.get()) -1 else throw IOException("本地音频缓存读取异常", error)
            }
        }
    }

    override fun skip(n: Long): Long {
        if (n <= 0L) return 0L
        synchronized(lock) {
            if (closed.get() || position >= totalLength) return 0L
            val toSkip = minOf(n, totalLength - position)
            if (dataSource == null && !opened) {
                position += toSkip
                return toSkip
            }
            val buf = ByteArray(minOf(toSkip, 8192L).toInt())
            var remaining = toSkip
            var skipped = 0L
            while (remaining > 0L && !closed.get()) {
                val r = read(buf, 0, minOf(remaining, buf.size.toLong()).toInt())
                if (r <= 0) break
                skipped += r
                remaining -= r
            }
            return skipped
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            synchronized(lock) {
                runCatching { dataSource?.close() }
                dataSource = null
            }
            NeighborAudioDiskCache.releaseReader(appContext, cacheKey)
        }
    }
}

/**
 * Read-only random-access [MediaDataSource] over an already-complete [SimpleCache] track.
 * Holds a reader ref for its lifetime so concurrent eviction cannot touch spans mid-decode,
 * keeps a sequential cursor to avoid reopening span files on every extractor read, and never
 * touches upstream network or writes to disk.
 */
@OptIn(UnstableApi::class)
internal fun openCachedFullAudioDataSource(
    context: Context,
    uri: Uri,
    cacheKey: String,
): MediaDataSource? {
    if (!isAudioDiskCacheKey(cacheKey)) return null
    val app = context.applicationContext
    val cache = NeighborAudioDiskCache.get(app) ?: return null
    if (!NeighborAudioDiskCache.tryAcquireReaderIfNotEvicting(cacheKey)) return null
    val totalLength = runCatching {
        if (!cache.hasWholeTrack(cacheKey)) -1L
        else ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
    }.getOrDefault(-1L)
    if (totalLength !in 1..MAX_TRACK_BYTES) {
        NeighborAudioDiskCache.releaseReader(app, cacheKey)
        return null
    }
    return CachedFullAudioMediaDataSource(app, cache, uri, cacheKey, totalLength)
}

@UnstableApi
private class CachedFullAudioMediaDataSource(
    private val appContext: Context,
    private val cache: SimpleCache,
    private val uri: Uri,
    private val cacheKey: String,
    private val totalLength: Long,
) : MediaDataSource() {
    private val closed = AtomicBoolean(false)
    private var cursor: DataSource? = null
    private var cursorPos = -1L

    private fun closeCursor() {
        runCatching { cursor?.close() }
        cursor = null
        cursorPos = -1L
    }

    override fun getSize(): Long = totalLength

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (closed.get() || Thread.currentThread().isInterrupted) throw IOException("本地音频缓存读取已取消")
        if (position < 0L || position >= totalLength) return -1
        val toRead = minOf(size.toLong(), totalLength - position).toInt()
        if (cursor == null || cursorPos != position) {
            closeCursor()
            val ds = CacheDataSource.Factory()
                .setCache(cache)
                .setCacheWriteDataSinkFactory(null)
                .createDataSource()
            val spec = DataSpec.Builder()
                .setUri(uri)
                .setKey(cacheKey)
                .setPosition(position)
                .setLength(totalLength - position)
                .build()
            try {
                ds.open(spec)
            } catch (t: Throwable) {
                runCatching { ds.close() }
                throw t
            }
            cursor = ds
            cursorPos = position
        }
        val active = checkNotNull(cursor)
        var copied = 0
        while (copied < toRead) {
            if (closed.get() || Thread.currentThread().isInterrupted) throw IOException("本地音频缓存读取已取消")
            val n = active.read(buffer, offset + copied, toRead - copied)
            if (n <= 0) {
                closeCursor()
                return if (copied > 0) copied else -1
            }
            copied += n
            cursorPos += n
        }
        return copied
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            synchronized(this) { closeCursor() }
            NeighborAudioDiskCache.releaseReader(appContext, cacheKey)
        }
    }
}

/**
 * Read-only single-page hit from [SimpleCache] (e.g. prefetched 2.5 MiB head of next track).
 * Returns `(pageBytes, totalTrackBytes)` if the exact page is already cached on disk; `null` on miss.
 */
@OptIn(UnstableApi::class)
internal fun readCachedAudioRange(
    context: Context,
    uri: Uri,
    cacheKey: String,
    start: Long,
    pageBytes: Int,
    expectedTotal: Long = -1L,
    recycled: ByteArray? = null,
): Pair<ByteArray, Long>? {
    if (!isAudioDiskCacheKey(cacheKey) || start < 0L || pageBytes <= 0) return null
    val app = context.applicationContext
    val cache = NeighborAudioDiskCache.get(app) ?: return null
    if (!NeighborAudioDiskCache.tryAcquireReaderIfNotEvicting(cacheKey)) return null
    try {
        val knownTotal = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
        if (knownTotal !in 1..MAX_TRACK_BYTES) return null
        if (expectedTotal > 0L && expectedTotal != knownTotal) return null
        if (start >= knownTotal) return null
        val required = minOf(pageBytes.toLong(), knownTotal - start).toInt()
        if (required <= 0 || !cache.isCached(cacheKey, start, required.toLong())) return null
        val bytes = recycled?.takeIf { it.size == required } ?: ByteArray(required)
        val ds = CacheDataSource.Factory()
            .setCache(cache)
            .setCacheWriteDataSinkFactory(null)
            .createDataSource()
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setKey(cacheKey)
            .setPosition(start)
            .setLength(required.toLong())
            .build()
        try {
            ds.open(spec)
            var filled = 0
            while (filled < required) {
                val n = ds.read(bytes, filled, required - filled)
                if (n <= 0) return null
                filled += n
            }
            return bytes to knownTotal
        } finally {
            runCatching { ds.close() }
        }
    } catch (_: Exception) {
        return null
    } finally {
        NeighborAudioDiskCache.releaseReader(app, cacheKey)
    }
}

@UnstableApi
private fun SimpleCache.hasVerifiedHead(key: String): Boolean {
    if (hasWholeTrack(key)) return true
    val knownTotal = ContentMetadata.getContentLength(getContentMetadata(key))
    if (knownTotal !in 1..MAX_TRACK_BYTES) return false
    val required = minOf(PREFETCH_HEAD_BYTES, knownTotal)
    return getCachedBytes(key, 0, required) >= required
}

/** The caller provides an already resolved playable resource and an opaque, scoped cache key. */
@UnstableApi
internal suspend fun cacheNeighborAudio(
    context: Context,
    clients: SongHttpClients,
    uri: Uri,
    headers: Map<String, String>,
    cacheKey: String,
): Boolean {
    if (uri.scheme !in setOf("http", "https") || !isAudioDiskCacheKey(cacheKey)) return false
    if (!AudioCacheRuntimePolicy.shouldWriteToDisk()) return false
    return NeighborAudioDiskCache.prefetchSlots.withPermit {
        NeighborAudioDiskCache.keyLock(cacheKey).withLock {
            withContext(Dispatchers.IO) {
            if (!AudioCacheRuntimePolicy.shouldWriteToDisk()) return@withContext false
            val cache = NeighborAudioDiskCache.get(context.applicationContext) ?: return@withContext false
            if (NeighborAudioDiskCache.isPendingEviction(cacheKey) ||
                NeighborAudioDiskCache.hasActiveReader(cacheKey)
            ) return@withContext false
            val alreadyCached = runCatching { cache.hasVerifiedHead(cacheKey) }.getOrElse {
                if (!NeighborAudioDiskCache.hasActiveReader(cacheKey)) {
                    runCatching { cache.removeResource(cacheKey) }
                }
                return@withContext false
            }
            if (alreadyCached) return@withContext true
            if (NeighborAudioDiskCache.isPendingEviction(cacheKey) ||
                NeighborAudioDiskCache.hasActiveReader(cacheKey)
            ) return@withContext false

            suspendCancellableCoroutine { continuation ->
                val calls = NeighborDownloadCalls(scopedPlaybackRequestClient(clients, headers.keys))
                val http = OkHttpDataSource.Factory(calls).setDefaultRequestProperties(headers)
                val observedTotalBytes = AtomicReference<Long>(C.LENGTH_UNSET.toLong())
                val preExistingTotal = runCatching {
                    ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                }.getOrDefault(C.LENGTH_UNSET.toLong())
                val source = CacheDataSource.Factory().setCache(NoMetadataMutationCache(cache))
                    .setUpstreamDataSourceFactory {
                        NeighborDownloadSource(
                            upstream = http.createDataSource(),
                            expectedTotalBytes = preExistingTotal,
                        ) { total ->
                            if (total in 1..MAX_TRACK_BYTES) observedTotalBytes.set(total)
                        }
                    }
                    .setCacheWriteDataSinkFactory(CacheDataSink.Factory().setCache(cache)
                        .setFragmentSize(2L * 1024 * 1024))
                    .createDataSourceForDownloading()
                val request = DataSpec.Builder().setUri(uri).setKey(cacheKey)
                    .setPosition(0L)
                    .setLength(PREFETCH_HEAD_BYTES)
                    .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build()
                val writer = CacheWriter(source, request, ByteArray(64 * 1024), null)
                val cancelAction: () -> Unit = {
                    writer.cancel()
                    calls.cancel()
                }
                NeighborAudioDiskCache.registerPrefetch(cacheKey, cancelAction)
                continuation.invokeOnCancellation { cancelAction() }
                val usable = try {
                    runCatching {
                        if (NeighborAudioDiskCache.hasActiveReader(cacheKey)) return@runCatching false
                        // Preserve valid existing spans (e.g. body spans written during live playback);
                        // only clear entries lacking an authoritative total content length.
                        val existingTotal = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                        if (existingTotal !in 1..MAX_TRACK_BYTES) {
                            cache.removeResource(cacheKey)
                        }
                        writer.cache()
                        val authoritativeTotal = observedTotalBytes.get().takeIf { it in 1..MAX_TRACK_BYTES }
                            ?: existingTotal.takeIf { it in 1..MAX_TRACK_BYTES }
                            ?: C.LENGTH_UNSET.toLong()
                        if (authoritativeTotal in 1..MAX_TRACK_BYTES) {
                            val expectedHead = minOf(PREFETCH_HEAD_BYTES, authoritativeTotal)
                            val cachedHead = cache.getCachedBytes(cacheKey, 0L, expectedHead)
                            if (cachedHead < expectedHead) {
                                false
                            } else {
                                val mutations = ContentMetadataMutations()
                                ContentMetadataMutations.setContentLength(mutations, authoritativeTotal)
                                cache.applyContentMetadataMutations(cacheKey, mutations)
                                cache.hasVerifiedHead(cacheKey)
                            }
                        } else {
                            false
                        }
                    }.getOrDefault(false)
                } finally {
                    NeighborAudioDiskCache.unregisterPrefetch(cacheKey, cancelAction)
                }
                if (!usable && !NeighborAudioDiskCache.hasActiveReader(cacheKey)) {
                    val existingTotal = runCatching {
                        ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                    }.getOrDefault(C.LENGTH_UNSET.toLong())
                    if (existingTotal !in 1..MAX_TRACK_BYTES) {
                        runCatching { cache.removeResource(cacheKey) }
                    }
                }
                continuation.resume(usable)
            }
        }
        }
    }
}

/** Removes a corrupted disk-cache entry so recovery fetches fresh bytes upstream. */
@UnstableApi
internal suspend fun evictNeighborAudioCache(context: Context, cacheKey: String) {
    if (!isAudioDiskCacheKey(cacheKey)) return
    NeighborAudioDiskCache.cancelPrefetchFor(cacheKey)
    NeighborAudioDiskCache.markPendingEviction(cacheKey)
    NeighborAudioDiskCache.keyLock(cacheKey).withLock {
        withContext(Dispatchers.IO) {
            if (!NeighborAudioDiskCache.hasActiveReader(cacheKey)) {
                runCatching { NeighborAudioDiskCache.get(context.applicationContext)?.removeResource(cacheKey) }
                NeighborAudioDiskCache.clearPendingEvictionIfIdle(cacheKey)
            }
        }
    }
}

private class NeighborDownloadCalls(private val delegate: Call.Factory) : Call.Factory {
    private val cancelled = AtomicBoolean()
    private val current = AtomicReference<Call?>()

    override fun newCall(request: Request): Call = delegate.newCall(request).also { call ->
        current.set(call)
        if (cancelled.get()) call.cancel()
    }

    fun cancel() {
        cancelled.set(true)
        current.get()?.cancel()
    }
}

internal data class ParsedAudioCacheHeaders(
    val totalBytes: Long,
    val responseCacheable: Boolean,
    val fullyCacheable: Boolean,
)

internal fun parseAuthoritativeAudioTotalBytes(
    headers: Map<String, List<String>>,
    position: Long,
    openedLength: Long,
    requestLength: Long = C.LENGTH_UNSET.toLong(),
    responseCode: Int? = null,
): ParsedAudioCacheHeaders {
    val cacheHeaders = Headers.Builder().apply {
        for ((name, values) in headers) {
            if (name.equals("Cache-Control", ignoreCase = true) || name.equals("Pragma", ignoreCase = true)) {
                values.forEach { addUnsafeNonAscii(name, it) }
            }
        }
    }.build()
    val contentType = headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
        ?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase()
    val contentRange = headers.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
        ?.value?.firstOrNull()
    val contentLengthHeader = headers.entries.firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
        ?.value?.firstOrNull()
    val totalBytes = when {
        !contentRange.isNullOrBlank() -> parseContentRangeDocumentSize(contentRange)
        position == 0L && (responseCode == null || responseCode == 200) ->
            contentLengthHeader?.toLongOrNull()?.takeIf { it > 0L }
                ?: openedLength.takeIf {
                    it != C.LENGTH_UNSET.toLong() && requestLength == C.LENGTH_UNSET.toLong() && responseCode == null
                }
                ?: C.LENGTH_UNSET.toLong()
        else -> C.LENGTH_UNSET.toLong()
    }
    val responseCacheable = !CacheControl.parse(cacheHeaders).noStore &&
        contentType !in nonAudioResponseTypes &&
        (position == 0L || !contentRange.isNullOrBlank()) &&
        position in 0..MAX_TRACK_BYTES &&
        (openedLength == C.LENGTH_UNSET.toLong() || openedLength <= MAX_TRACK_BYTES - position)
    val fullyCacheable = responseCacheable && totalBytes in 1..MAX_TRACK_BYTES
    return ParsedAudioCacheHeaders(totalBytes, responseCacheable, fullyCacheable)
}

private val CONTENT_RANGE_TOTAL_REGEX = Regex("""bytes\s+(?:\d+-\d+|\*)/(\d+)""", RegexOption.IGNORE_CASE)

private fun parseContentRangeDocumentSize(contentRange: String): Long {
    val match = CONTENT_RANGE_TOTAL_REGEX.matchEntire(contentRange.trim()) ?: return C.LENGTH_UNSET.toLong()
    return match.groupValues[1].toLongOrNull()?.takeIf { it > 0L } ?: C.LENGTH_UNSET.toLong()
}

@UnstableApi
private class NoMetadataMutationCache(
    private val delegate: Cache,
) : Cache by delegate {
    override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
}

@UnstableApi
private class NeighborDownloadSource(
    private val upstream: DataSource,
    private val expectedTotalBytes: Long = C.LENGTH_UNSET.toLong(),
    private val onAuthoritativeTotalBytes: (Long) -> Unit = {},
) : DataSource by upstream {
    private var requestUri: Uri? = null
    private var position = 0L

    override fun open(dataSpec: DataSpec): Long {
        requestUri = dataSpec.uri
        position = dataSpec.position
        val length = upstream.open(dataSpec)
        val parsed = parseAuthoritativeAudioTotalBytes(
            headers = upstream.responseHeaders,
            position = position,
            openedLength = length,
            requestLength = dataSpec.length,
            responseCode = (upstream as? HttpDataSource)?.responseCode?.takeIf { it > 0 },
        )
        if (parsed.totalBytes > MAX_TRACK_BYTES) {
            throw IOException("音频超过预缓存上限")
        }
        if (!parsed.fullyCacheable) {
            // TeeDataSource has not opened its sink yet, so this response cannot touch disk.
            throw IOException("音频不适合预缓存")
        }
        if (expectedTotalBytes in 1..MAX_TRACK_BYTES && parsed.totalBytes != expectedTotalBytes) {
            throw IOException("音频总长度与已有缓存不一致")
        }
        onAuthoritativeTotalBytes(parsed.totalBytes)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = upstream.read(buffer, offset, length)
        if (read > 0) {
            position += read
            if (position > MAX_TRACK_BYTES) throw IOException("音频超过预缓存上限")
        }
        return read
    }

    // CacheDataSource compares this with the request before recording a redirected URI.
    override fun getUri(): Uri? = requestUri
}

/**
 * Wraps live playback's upstream [DataSource] so write-through caching ONLY writes spans when the
 * server supplies an authoritative total document length (`Content-Range` or `Content-Length`) and
 * cacheable audio headers—making truncated `exo_len` cache poisoning structurally impossible while
 * letting every played/buffered second persist automatically for instant seeking & track revisits!
 */
@UnstableApi
private class WriteThroughValidatedUpstream(
    private val upstream: DataSource,
    private val cache: SimpleCache,
    private val cacheKey: String,
    private val allowDiskWrite: AtomicBoolean,
) : DataSource by upstream {
    private var requestUri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        requestUri = dataSpec.uri
        allowDiskWrite.set(false)
        val length = upstream.open(dataSpec)
        val parsed = parseAuthoritativeAudioTotalBytes(
            headers = upstream.responseHeaders,
            position = dataSpec.position,
            openedLength = length,
            requestLength = dataSpec.length,
            responseCode = (upstream as? HttpDataSource)?.responseCode?.takeIf { it > 0 },
        )
        val parsedTotal = parsed.totalBytes
        val recordedTotal = runCatching { ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey)) }
            .getOrDefault(C.LENGTH_UNSET.toLong())
        // If two CDN mirrors serve different file lengths for the same track key, never overwrite
        // `exo_len` or splice spans across mismatched encodings (which corrupts mid-track playback).
        val lengthMismatch = recordedTotal in 1..MAX_TRACK_BYTES &&
            parsedTotal in 1..MAX_TRACK_BYTES &&
            recordedTotal != parsedTotal
        val knownTotal = when {
            lengthMismatch -> C.LENGTH_UNSET.toLong()
            parsedTotal in 1..MAX_TRACK_BYTES -> parsedTotal
            else -> recordedTotal
        }
        // Strictly require cacheable audio headers (and Content-Range for position > 0) so HTML/JSON
        // error pages, no-store responses, or 200-OK payloads can never poison SimpleCache.
        val canPersist = AudioCacheRuntimePolicy.shouldWriteToDisk() &&
            parsed.responseCacheable &&
            !lengthMismatch &&
            knownTotal in 1..MAX_TRACK_BYTES &&
            dataSpec.position < knownTotal &&
            (length == C.LENGTH_UNSET.toLong() || (length > 0L && dataSpec.position + length <= knownTotal))
        if (canPersist) {
            allowDiskWrite.set(true)
            runCatching {
                if (recordedTotal != knownTotal) {
                    val mutations = ContentMetadataMutations()
                    ContentMetadataMutations.setContentLength(mutations, knownTotal)
                    cache.applyContentMetadataMutations(cacheKey, mutations)
                }
            }
            if (length == C.LENGTH_UNSET.toLong()) {
                return (knownTotal - dataSpec.position).coerceAtLeast(0L)
            }
        }
        return length
    }

    override fun getUri(): Uri? = requestUri
}

/** No-ops disk writes whenever [allowDiskWrite] is `false` (e.g. non-cacheable or unknown-length streams). */
@UnstableApi
private class GuardedAudioCacheDataSink(
    private val delegate: DataSink,
    private val allowDiskWrite: AtomicBoolean,
) : DataSink {
    private var active = false

    override fun open(dataSpec: DataSpec) {
        if (!allowDiskWrite.get()) {
            active = false
            return
        }
        delegate.open(dataSpec)
        active = true
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (!active) return
        if (!AudioCacheRuntimePolicy.shouldWriteToDisk()) {
            close()
            return
        }
        delegate.write(buffer, offset, length)
    }

    override fun close() {
        if (active) {
            active = false
            delegate.close()
        }
    }
}

private val nonAudioResponseTypes = setOf(
    "text/html", "application/json", "text/plain", "application/dash+xml", "application/vnd.apple.mpegurl",
    "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl",
)

@UnstableApi
internal fun neighborCachedPlaybackSource(context: Context, key: String, upstream: DataSource.Factory): DataSource.Factory =
    DataSource.Factory { NeighborPlaybackDataSource(context.applicationContext, key, upstream) }

/**
 * Read + write-through streaming disk cache [DataSource]:
 * - Serves already-cached spans (from current play, earlier seeks, Next->Prev revisits, or neighbor
 *   prefetch) directly from local disk in <1 ms.
 * - Transparently writes newly downloaded spans to [SimpleCache] while streaming (zero extra network
 *   traffic), cancelling any competing background prefetch for the same key so seeks never stall.
 */
@UnstableApi
private class NeighborPlaybackDataSource(
    private val context: Context,
    private val key: String,
    private val upstream: DataSource.Factory,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active: DataSource? = null
    private var request: DataSpec? = null
    private var bytesRead = 0L
    private var fromCache = false
    private var offlineCacheOnly = false
    private var cacheFailed = false
    private var holdingReaderLock = false

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        active?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        request = dataSpec
        bytesRead = 0L
        offlineCacheOnly = dataSpec.uri.scheme == OFFLINE_CACHE_URI_SCHEME
        val cache = if (cacheFailed || dataSpec.key != key || !isAudioDiskCacheKey(key)) null else {
            NeighborAudioDiskCache.get(context)
        }
        if (cache == null) {
            if (offlineCacheOnly) throw IOException("离线音频缓存不可用")
            return openUpstream(dataSpec)
        }
        if (!NeighborAudioDiskCache.tryAcquireReaderIfNotEvicting(key)) {
            if (offlineCacheOnly) throw IOException("离线音频缓存已被清理")
            return openUpstream(dataSpec)
        }
        holdingReaderLock = true
        // Cancel any competing background prefetch for this exact track so live playback/seeking
        // immediately gets lock-free cache access and full network bandwidth.
        NeighborAudioDiskCache.cancelPrefetchFor(key)
        val source = if (offlineCacheOnly) {
            CacheDataSource.Factory()
                .setCache(NoMetadataMutationCache(cache))
                .setUpstreamDataSourceFactory(null)
                .setCacheWriteDataSinkFactory(null)
                .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
                .createDataSource()
        } else {
            val allowDiskWrite = AtomicBoolean(false)
            val rawSinkFactory = CacheDataSink.Factory()
                .setCache(cache)
                .setFragmentSize(2L * 1024 * 1024)
            CacheDataSource.Factory()
                .setCache(NoMetadataMutationCache(cache))
                .setUpstreamDataSourceFactory {
                    WriteThroughValidatedUpstream(upstream.createDataSource(), cache, key, allowDiskWrite)
                }
                .setCacheWriteDataSinkFactory {
                    GuardedAudioCacheDataSink(rawSinkFactory.createDataSink(), allowDiskWrite)
                }
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()
        }
        fromCache = true
        return try {
            openSource(source, dataSpec)
        } catch (error: IOException) {
            if (offlineCacheOnly) {
                close()
                throw error
            }
            // Upstream HTTP failures (4xx expired URLs, timeouts, DNS/5xx) are NOT local disk-cache
            // faults: never poison cacheFailed or synchronously double-retry upstream inside open().
            val isUpstreamHttpError = generateSequence<Throwable>(error) { it.cause }
                .any { it is HttpDataSource.HttpDataSourceException }
            if (isUpstreamHttpError) {
                close()
                throw error
            }
            fallbackToUpstream(dataSpec)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = try {
            checkNotNull(active).read(buffer, offset, length)
        } catch (error: IOException) {
            if (!fromCache || offlineCacheOnly) throw error
            val isUpstreamHttpError = generateSequence<Throwable>(error) { it.cause }
                .any { it is HttpDataSource.HttpDataSourceException }
            if (isUpstreamHttpError) throw error
            val data = checkNotNull(request)
            if (data.length != C.LENGTH_UNSET.toLong() && bytesRead >= data.length) return C.RESULT_END_OF_INPUT
            fallbackToUpstream(data.subrange(bytesRead))
            checkNotNull(active).read(buffer, offset, length)
        }
        if (read > 0) bytesRead += read
        return read
    }

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
            fromCache = false
            request = null
            if (holdingReaderLock) {
                holdingReaderLock = false
                NeighborAudioDiskCache.releaseReader(context, key)
            }
        }
    }

    private fun openSource(source: DataSource, data: DataSpec): Long {
        active = source
        listeners.forEach(source::addTransferListener)
        return source.open(data)
    }

    private fun openUpstream(data: DataSpec): Long = openSource(upstream.createDataSource(), data)

    private fun fallbackToUpstream(data: DataSpec): Long {
        cacheFailed = true
        fromCache = false
        runCatching { active?.close() }
        if (holdingReaderLock) {
            holdingReaderLock = false
            NeighborAudioDiskCache.releaseReader(context, key)
        }
        return openUpstream(data)
    }
}
