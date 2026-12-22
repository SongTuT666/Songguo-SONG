package com.songguomusic.app.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.util.UnstableApi
import coil3.SingletonImageLoader
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_BITRATE_KEY
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_LABEL_KEY
import com.songguomusic.app.data.model.PLAYBACK_RESOLVED_QUALITY_KEY
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.actualAudioSourceLabel
import com.songguomusic.app.data.model.effectiveAudioSource
import com.songguomusic.app.data.model.isUsingAlternateAudioSource
import com.songguomusic.app.data.model.playbackQualityShortLabel
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val PLAYBACK_OFFLINE_CACHE_KEY = "playback_offline_cache_key"
internal const val PLAYBACK_OFFLINE_CACHE_BYTES_KEY = "playback_offline_cache_bytes"

@Serializable
@Immutable
internal data class CachedAudioEntry(
    val cacheKey: String,
    val stableKey: String,
    val song: Song,
    val qualityLabel: String = "",
    val ext: String = "",
    val mimeType: String? = null,
    val cachedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val complete: Boolean = false,
    val cachedAtMs: Long = 0L,
    val lastPlayedAtMs: Long = 0L,
) {
    /** Reconstructs a clean playback [Song] backed directly by the verified local SimpleCache entry. */
    fun toOfflinePlayableSong(hostSong: Song = song): Song {
        val safeExt = ext.takeIf { it.length in 2..5 } ?: "audio"
        val offlineUri = "$OFFLINE_CACHE_URI_SCHEME://offline/${cacheKey.hashCode().toUInt()}.$safeExt"
        val mergedData = buildMap {
            for ((k, v) in hostSong.platformData) {
                if (!k.startsWith("playback_actual_")) put(k, v)
            }
            put(PLAYBACK_OFFLINE_CACHE_KEY, cacheKey)
            if (totalBytes > 0L) put(PLAYBACK_OFFLINE_CACHE_BYTES_KEY, totalBytes.toString())
            if (qualityLabel.isNotBlank()) put(PLAYBACK_QUALITY_LABEL_KEY, qualityLabel)
            song.platformData[PLAYBACK_RESOLVED_QUALITY_KEY]?.let { put(PLAYBACK_RESOLVED_QUALITY_KEY, it) }
            song.platformData[PLAYBACK_QUALITY_BITRATE_KEY]?.let { put(PLAYBACK_QUALITY_BITRATE_KEY, it) }
            song.platformData["qishui_stream_type"]?.takeIf(String::isNotBlank)?.let { put("qishui_stream_type", it) }
            for ((k, v) in song.platformData) {
                if (k.startsWith("playback_actual_") && v.isNotBlank()) {
                    put(k, v)
                }
            }
            val hasStreamType = containsKey(com.songguomusic.app.data.model.PLAYBACK_ACTUAL_STREAM_TYPE_KEY) ||
                containsKey("pluginStreamType") || containsKey("qishui_stream_type")
            if (!hasStreamType && !mimeType.isNullOrBlank()) {
                put(com.songguomusic.app.data.model.PLAYBACK_ACTUAL_STREAM_TYPE_KEY, mimeType)
            }
        }
        val effectiveDurationMs = hostSong.durationMs.takeIf { it > 0L } ?: song.durationMs
        return hostSong.copy(
            durationMs = effectiveDurationMs,
            remoteStreamUrl = offlineUri,
            remoteHeaders = emptyMap(),
            qishuiPlayback = null,
            isTrial = false,
            platformData = mergedData,
        )
    }
}

@Immutable
internal data class StorageUsageBreakdown(
    val audioCacheBytes: Long = 0L,
    val completeTrackCount: Int = 0,
    val fusionCacheBytes: Long = 0L,
    val artworkCacheBytes: Long = 0L,
    val lyricsAndMetadataBytes: Long = 0L,
) {
    val totalBytes: Long
        get() = audioCacheBytes + fusionCacheBytes + artworkCacheBytes + lyricsAndMetadataBytes
}

/**
 * Maintains an atomic disk metadata index synchronized with Media3's `neighbor-audio-v1` [SimpleCache],
 * enabling instant offline playback of already-listened tracks, cache inspection, and granular cleanup.
 */
@Singleton
@OptIn(UnstableApi::class)
class OfflineAudioCacheIndex @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val indexFile = File(appContext.filesDir, INDEX_FILE_NAME)

    private val entriesByKey = LinkedHashMap<String, CachedAudioEntry>()
    private val _completeEntries = MutableStateFlow<List<CachedAudioEntry>>(emptyList())
    internal val completeEntries: StateFlow<List<CachedAudioEntry>> = _completeEntries.asStateFlow()

    private val _storageUsage = MutableStateFlow(StorageUsageBreakdown())
    internal val storageUsage: StateFlow<StorageUsageBreakdown> = _storageUsage.asStateFlow()

    @Volatile private var loaded = false
    @Volatile private var pendingReconcile = false

    init {
        AudioCacheRuntimePolicy.onSpanMutated = { mutatedKey ->
            scheduleKeyRefresh(mutatedKey)
        }
        scope.launch {
            reconcileWithDiskCache()
            refreshStorageUsage()
        }
    }

    /** Records an online song + its deterministic [cacheKey] when playback/buffering starts. */
    fun registerPlayingStream(song: Song, cacheKey: String, ext: String = "", mimeType: String? = null) {
        if (song.isLocal || song.isTrial || !isAudioDiskCacheKey(cacheKey)) return
        val stripped = stripForIndex(song)
        val qualityLabel = buildQualitySummary(song)
        scope.launch {
            mutex.withLock {
                ensureLoadedLocked()
                val now = System.currentTimeMillis()
                val (cached, total) = inspectCachedAudioStats(appContext, cacheKey)
                val complete = total > 0L && cached >= total && hasCompleteCachedAudio(appContext, cacheKey)
                val existing = entriesByKey[cacheKey]
                entriesByKey[cacheKey] = CachedAudioEntry(
                    cacheKey = cacheKey,
                    stableKey = song.stableKey,
                    song = stripped,
                    qualityLabel = qualityLabel.ifBlank { existing?.qualityLabel.orEmpty() },
                    ext = ext.ifBlank { existing?.ext.orEmpty() },
                    mimeType = mimeType ?: existing?.mimeType,
                    cachedBytes = cached,
                    totalBytes = total,
                    complete = complete,
                    cachedAtMs = existing?.cachedAtMs?.takeIf { it > 0L } ?: now,
                    lastPlayedAtMs = now,
                )
                publishAndPersistLocked()
            }
        }
    }

    /** Finds the newest verified complete offline-cached entry for [stableKey], if any. */
    internal suspend fun findCompleteEntry(stableKey: String): CachedAudioEntry? = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val candidates = entriesByKey.values
                .filter { it.stableKey == stableKey }
                .sortedByDescending { it.lastPlayedAtMs }
            for (entry in candidates) {
                if (hasCompleteCachedAudio(appContext, entry.cacheKey)) {
                    val (cached, total) = inspectCachedAudioStats(appContext, entry.cacheKey)
                    val refreshed = entry.copy(
                        cachedBytes = cached,
                        totalBytes = total.takeIf { it > 0L } ?: entry.totalBytes,
                        complete = true,
                    )
                    if (refreshed != entry) {
                        entriesByKey[entry.cacheKey] = refreshed
                        publishAndPersistLocked()
                    }
                    return@withLock refreshed
                }
            }
            null
        }
    }

    /** Finds a specific complete cached entry by [cacheKey]. */
    internal suspend fun findCompleteByCacheKey(cacheKey: String): CachedAudioEntry? = withContext(Dispatchers.IO) {
        if (!hasCompleteCachedAudio(appContext, cacheKey)) return@withContext null
        mutex.withLock {
            ensureLoadedLocked()
            entriesByKey[cacheKey]?.let { entry ->
                val (cached, total) = inspectCachedAudioStats(appContext, cacheKey)
                entry.copy(cachedBytes = cached, totalBytes = total.takeIf { it > 0L } ?: entry.totalBytes, complete = true)
            }
        }
    }

    /** Returns true if [stableKey] currently has a complete track ready for offline playback. */
    fun isTrackCachedComplete(stableKey: String): Boolean =
        _completeEntries.value.any { it.stableKey == stableKey }

    suspend fun removeEntry(cacheKey: String) {
        withContext(Dispatchers.IO + NonCancellable) {
            evictNeighborAudioCache(appContext, cacheKey)
            mutex.withLock {
                ensureLoadedLocked()
                if (entriesByKey.remove(cacheKey) != null) {
                    publishAndPersistLocked()
                }
            }
            refreshStorageUsage()
        }
    }

    suspend fun clearAllAudioCache(): Long = withContext(Dispatchers.IO + NonCancellable) {
        val before = directorySizeBytes(File(appContext.cacheDir, "neighbor-audio-v1"))
        clearAllAudioDiskCache(appContext)
        mutex.withLock {
            ensureLoadedLocked()
            entriesByKey.clear()
            publishAndPersistLocked()
        }
        refreshStorageUsage()
        before
    }

    suspend fun clearArtworkCache(): Long = withContext(Dispatchers.IO + NonCancellable) {
        val coilDir = File(appContext.cacheDir, "coil3_disk_cache")
        val nonCoilDirs = listOf(
            File(appContext.cacheDir, "image_cache"),
            File(appContext.cacheDir, "daily-cd-textures-v1"),
            File(appContext.cacheDir, "player-background-preview-v1"),
            File(appContext.cacheDir, "lyric-shares"),
        )
        val freed = directorySizeBytes(coilDir) + nonCoilDirs.sumOf(::directorySizeBytes)
        // Always clear Coil 3 via its live DiskCache API so DiskLruCache journal/lruEntries stay consistent.
        runCatching { SingletonImageLoader.get(appContext).diskCache?.clear() }
        nonCoilDirs.forEach { deleteDirectoryContents(it) }
        refreshStorageUsage()
        freed
    }

    suspend fun clearLyricsAndMetadataCache(): Long = withContext(Dispatchers.IO + NonCancellable) {
        val dirs = listOf(
            File(appContext.cacheDir, "lyrics_payloads_v1"),
            File(appContext.cacheDir, "lyric-alignment-cache-v1"),
            File(appContext.cacheDir, "catalog_metadata_v1"),
            File(appContext.cacheDir, "emily-stage-v1"),
            File(appContext.cacheDir, "emily-beat-v1"),
            File(appContext.cacheDir, "emily-analysis-verified"),
            File(appContext.cacheDir, "lyric-analysis"),
        )
        val freed = dirs.sumOf(::directorySizeBytes)
        dirs.forEach { deleteDirectoryContents(it) }
        refreshStorageUsage()
        freed
    }

    internal suspend fun refreshStorageUsage(): StorageUsageBreakdown = withContext(Dispatchers.IO) {
        reconcileWithDiskCache()
        val cacheRoot = appContext.cacheDir
        val audioBytes = directorySizeBytes(File(cacheRoot, "neighbor-audio-v1"))
        val fusionBytes = directorySizeBytes(File(cacheRoot, "song-fusion-v3"))
        val artworkBytes = listOf(
            "coil3_disk_cache", "image_cache", "daily-cd-textures-v1",
            "player-background-preview-v1", "lyric-shares",
        ).sumOf { directorySizeBytes(File(cacheRoot, it)) }
        val lyricsMetaBytes = listOf(
            "lyrics_payloads_v1", "lyric-alignment-cache-v1", "catalog_metadata_v1",
            "emily-stage-v1", "emily-beat-v1", "emily-analysis-verified", "lyric-analysis",
        ).sumOf { directorySizeBytes(File(cacheRoot, it)) }
        val breakdown = StorageUsageBreakdown(
            audioCacheBytes = audioBytes,
            completeTrackCount = _completeEntries.value.size,
            fusionCacheBytes = fusionBytes,
            artworkCacheBytes = artworkBytes,
            lyricsAndMetadataBytes = lyricsMetaBytes,
        )
        _storageUsage.value = breakdown
        breakdown
    }

    private fun scheduleKeyRefresh(cacheKey: String) {
        if (!isAudioDiskCacheKey(cacheKey)) return
        if (pendingReconcile) return
        pendingReconcile = true
        scope.launch {
            delay(450L)
            pendingReconcile = false
            reconcileWithDiskCache()
            val audioBytes = directorySizeBytes(File(appContext.cacheDir, "neighbor-audio-v1"))
            val prev = _storageUsage.value
            val count = _completeEntries.value.size
            if (prev.audioCacheBytes != audioBytes || prev.completeTrackCount != count) {
                _storageUsage.value = prev.copy(
                    audioCacheBytes = audioBytes,
                    completeTrackCount = count,
                )
            }
        }
    }

    private suspend fun reconcileWithDiskCache() {
        mutex.withLock {
            ensureLoadedLocked()
            val liveKeys = allAudioDiskCacheKeys(appContext)
            var mutated = false
            val nowMs = System.currentTimeMillis()
            val iter = entriesByKey.entries.iterator()
            while (iter.hasNext()) {
                val (key, entry) = iter.next()
                if (key !in liveKeys) {
                    // Grace window: a newly registered playing track may still be completing
                    // DNS/TLS/HTTP before ExoPlayer writes its first span into SimpleCache.
                    if (!entry.complete && (nowMs - entry.lastPlayedAtMs) in 0L..IN_FLIGHT_REGISTER_GRACE_MS) {
                        continue
                    }
                    iter.remove()
                    mutated = true
                    continue
                }
                val (cached, total) = inspectCachedAudioStats(appContext, key)
                val complete = total > 0L && cached >= total && hasCompleteCachedAudio(appContext, key)
                if (cached != entry.cachedBytes || total != entry.totalBytes || complete != entry.complete) {
                    entriesByKey[key] = entry.copy(
                        cachedBytes = cached,
                        totalBytes = total.takeIf { it > 0L } ?: entry.totalBytes,
                        complete = complete,
                    )
                    mutated = true
                }
            }
            if (mutated || _completeEntries.value.isEmpty()) {
                publishAndPersistLocked(writeDisk = mutated)
            }
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        try {
            if (!indexFile.isFile) return
            runCatching {
                val raw = indexFile.readText(Charsets.UTF_8)
                val decoded = json.decodeFromString<List<CachedAudioEntry>>(raw)
                entriesByKey.clear()
                for (entry in decoded) {
                    if (entry.cacheKey.isNotBlank() && entry.stableKey.isNotBlank()) {
                        entriesByKey[entry.cacheKey] = entry
                    }
                }
            }
        } finally {
            loaded = true
        }
    }

    private fun publishAndPersistLocked(writeDisk: Boolean = true) {
        val complete = entriesByKey.values
            .filter { it.complete }
            .sortedByDescending { it.lastPlayedAtMs }
        _completeEntries.value = complete
        if (!writeDisk) return
        runCatching {
            val trimmed = entriesByKey.values
                .sortedByDescending { it.lastPlayedAtMs }
                .take(MAX_INDEX_ENTRIES)
            val encoded = json.encodeToString(trimmed)
            val tmp = File(indexFile.parentFile, "$INDEX_FILE_NAME.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(indexFile)) {
                indexFile.writeText(encoded, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    companion object {
        private const val INDEX_FILE_NAME = "offline-audio-cache-index-v1.json"
        private const val MAX_INDEX_ENTRIES = 600
        private const val IN_FLIGHT_REGISTER_GRACE_MS = 60_000L

        internal fun stripForIndex(song: Song): Song = song.copy(
            remoteStreamUrl = null,
            remoteHeaders = emptyMap(),
            qishuiPlayback = null,
            isTrial = false,
            platformData = song.platformData.filterKeys { key ->
                key in setOf(
                    PLAYBACK_RESOLVED_QUALITY_KEY,
                    PLAYBACK_QUALITY_LABEL_KEY,
                    PLAYBACK_QUALITY_BITRATE_KEY,
                    "qishui_stream_type",
                    "pluginName",
                    "pluginId",
                    // Preserve non-credential track identifiers so offline lyrics cache,
                    // favorites identity, comments, and higher-quality switches keep working.
                    "songid",
                    "songmid",
                    "media_mid",
                    "strMediaMid",
                    "item_id",
                    "album_audio_id",
                    "hash",
                    "file_hash",
                    "hq_hash",
                    "sq_hash",
                    "res_hash",
                    "sqhash",
                    "highhash",
                    "hash_flac",
                    "hash_high",
                    "hash_320",
                    "hash_128",
                    "ogg_320_hash",
                    "ogg_128_hash",
                    "emixsongid",
                    "mixsongid",
                    "rid",
                    "musicrid",
                    "bvid",
                    "cid",
                    "aid",
                ) || key.startsWith("playback_actual_")
            },
        )

        internal fun buildQualitySummary(song: Song): String {
            val quality = song.platformData[PLAYBACK_QUALITY_LABEL_KEY]?.takeIf(String::isNotBlank)
                ?: song.resolvedPlaybackQuality?.let { playbackQualityShortLabel(song.effectiveAudioSource, it) }
                ?: ""
            val actual = song.actualAudioSourceLabel?.takeIf { song.isUsingAlternateAudioSource }
            return when {
                quality.isNotBlank() && actual != null -> "$quality · $actual"
                quality.isNotBlank() -> quality
                actual != null -> actual
                else -> song.source.displayName
            }
        }

        internal fun formatByteSize(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe < 1024L -> "${safe} B"
                safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
                safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
                else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
            }
        }

        internal fun formatAudioCacheLimitLabel(limitMb: Int): String = when {
            limitMb == AUDIO_CACHE_UNLIMITED_MB -> "不限"
            limitMb >= 1024 -> "${limitMb / 1024} GB"
            else -> "$limitMb MB"
        }

        internal fun directorySizeBytes(dir: File): Long {
            if (!dir.exists()) return 0L
            if (dir.isFile) return dir.length()
            var total = 0L
            val stack = ArrayDeque<File>()
            stack.add(dir)
            while (stack.isNotEmpty()) {
                val cur = stack.removeLast()
                val children = cur.listFiles() ?: continue
                for (child in children) {
                    if (child.isDirectory) stack.add(child) else total += child.length()
                }
            }
            return total
        }

        private fun deleteDirectoryContents(dir: File) {
            if (!dir.isDirectory) return
            dir.listFiles()?.forEach { child ->
                runCatching { child.deleteRecursively() }
            }
        }
    }
}
