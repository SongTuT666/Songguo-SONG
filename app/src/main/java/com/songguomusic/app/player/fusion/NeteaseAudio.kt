package com.songguomusic.app.player.fusion

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.remote.QishuiSongProvider
import com.songguomusic.app.data.remote.usesPrivatePlaybackAccount
import com.songguomusic.app.network.SongHttpClients
import com.songguomusic.app.player.isAudioDiskCacheKey
import com.songguomusic.app.player.openCachedFullAudioDataSource
import com.songguomusic.app.player.readCachedAudioRange
import com.songguomusic.app.player.scopedPlaybackRequestClient
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

// Long, high-rate masters can exceed 256 MiB. File length is not a download budget:
// the source still reads at most MAX_PAGES bounded ranges for one edge.
private const val MAX_FILE = 1024L * 1024 * 1024
private const val MAX_PAGES = 32
private val contentRange = Regex("""bytes[ \t]+([0-9]+)-([0-9]+)/([0-9]+)""", RegexOption.IGNORE_CASE)

private val playlists = setOf(
    "m3u", "m3u8", "mpd", "ism", "isml", "hls", "dash", "smoothstreaming",
    "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl",
    "audio/x-mpegurl", "application/dash+xml", "application/vnd.ms-sstr+xml",
)

// Never copy arbitrary plugin credentials, cookies or Range overrides to the analysis client.
private fun canReadRanges(headers: Map<String, String>): Boolean {
    val seen = mutableSetOf<String>()
    for ((name, value) in headers) {
        val normalized = name.lowercase()
        if (!seen.add(normalized) || value.any { it !in ' '..'~' && it != '\t' }) return false
        when (normalized) {
            "user-agent", "accept", "accept-language" -> Unit
            "referer", "origin" -> {
                val site = value.toHttpUrlOrNull() ?: return false
                if (!site.isHttps || site.username.isNotEmpty() || site.password.isNotEmpty() ||
                    site.query != null || site.fragment != null) return false
            }
            else -> return false
        }
    }
    return true
}

/** Filter safe public media headers allowed for read-only audio range/stage analysis (never cookies or auth). */
internal fun allowedAnalysisHeaders(headers: Map<String, String>): Map<String, String> {
    if (headers.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, String>(headers.size)
    val seen = mutableSetOf<String>()
    for ((name, value) in headers) {
        val normalized = name.lowercase()
        if (!seen.add(normalized) || value.any { it !in ' '..'~' && it != '\t' }) continue
        val allowed = when (normalized) {
            "user-agent", "accept", "accept-language" -> true
            "referer", "origin" -> {
                val site = value.toHttpUrlOrNull()
                site != null && site.isHttps && site.username.isEmpty() && site.password.isEmpty() &&
                    site.query == null && site.fragment == null
            }
            else -> false
        }
        if (allowed) result[name] = value
    }
    return result
}

/** Only the current resolved full stream. A signed URL is used verbatim for this exact rendition. */
internal fun fusionStreamUrl(song: Song, allowPrivatePlayback: Boolean = false): HttpUrl? {
    if (song.durationMs <= 0L || song.isTrial ||
        (!allowPrivatePlayback && song.usesPrivatePlaybackAccount) ||
        song.qishuiPlayback != null || !song.externalPlaybackUri.isNullOrBlank()) return null
    // Plugins have their own quality identifiers and do not populate resolvedPlaybackQuality.
    if (song.source != MusicSource.PLUGIN && song.resolvedPlaybackQuality == null) return null
    val validIdentity = when (song.source) {
        MusicSource.LOCAL, MusicSource.SPOTIFY -> false
        MusicSource.NETEASE -> song.neteaseServiceId() != null
        MusicSource.QQ -> song.qqSongIdentifiers().mid != null
        MusicSource.KUGOU, MusicSource.BODIAN -> !song.remoteId.isNullOrBlank()
        MusicSource.QISHUI -> isQishuiCatalogId(song.remoteId.orEmpty()) &&
            QishuiSongProvider.QISHUI_FULL_DURATION_MS_KEY !in song.platformData
        MusicSource.PLUGIN -> !song.pluginId.isNullOrBlank() && !song.remoteId.isNullOrBlank()
    }
    if (!validIdentity || !canReadRanges(song.remoteHeaders)) return null
    val url = song.remoteStreamUrl?.toHttpUrlOrNull() ?: return null
    // Kugou legacy and Bodian media CDNs legitimately issue signed http:// URLs that cannot be
    // upgraded to https:// without TLS hostname mismatch; Media3 already streams them over HTTP.
    val allowsHttp = song.source == MusicSource.KUGOU || song.source == MusicSource.BODIAN
    if ((!url.isHttps && !(allowsHttp && url.scheme == "http")) ||
        url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    val streamType = song.platformData["pluginStreamType"] ?: song.platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY]
    if (streamType.orEmpty().substringBefore(';').trim().lowercase() in playlists ||
        url.pathSegments.any { it.substringAfterLast('.', "").lowercase() in playlists }) return null
    return url
}

internal fun fusionDurationMatches(durationSec: Double, expectedMs: Long): Boolean =
    expectedMs > 0L && durationSec > 0.0 && abs(durationSec * 1000 - expectedMs) < 1500.0

/** Fail closed on partial, ignored or inconsistent ranges. */
internal fun fusionRangeTotal(header: String?, start: Long, requestedEnd: Long, known: Long): Long? {
    val m = contentRange.matchEntire(header?.trim() ?: return null) ?: return null
    val first = m.groupValues[1].toLongOrNull() ?: return null
    val last = m.groupValues[2].toLongOrNull() ?: return null
    val total = m.groupValues[3].toLongOrNull() ?: return null
    return total.takeIf {
        it in 1..MAX_FILE && (known < 0 || known == it) && first == start &&
            first <= last && last == minOf(requestedEnd, it-1)
    }
}

/** One decoder's short-lived range pages. Both the LRU and the request budget are per edge. */
internal class FusionPageWindow(compact: Boolean) {
    val pageBytes = (if (compact) 512 else 768) * 1024
    private val capacity = if (compact) 2 else 3
    private val pages = LinkedHashMap<Long, ByteArray>(4, .75f, true)
    private var requests = 0

    // Called under the MediaDataSource read lock. Once evicted, a page cannot still be
    // in use: the extractor receives a copy, never a reference to this buffer.
    fun page(start: Long, fetch: (Long, ByteArray?) -> ByteArray): ByteArray {
        pages[start]?.let { return it }
        if (++requests > MAX_PAGES) throw IOException("超出分析窗口")
        val recycled = if (pages.size >= capacity) pages.remove(pages.keys.first()) else null
        return fetch(start, recycled).also { pages[start] = it }
    }
}

/**
 * Choose an inclusive Range end byte that collapses sequential page reads into
 * a single streaming HTTP connection while avoiding over-fetching at the header probe
 * before seeking to a tail window.
 */
internal fun fusionRangeBurstEnd(
    start: Long,
    pageBytes: Int,
    total: Long,
    tail: Boolean,
    compact: Boolean,
): Long {
    val pages = when {
        total <= 0L -> 1
        tail && start == 0L -> 1
        compact -> 3
        else -> 6
    }
    val burstEnd = start + pages.toLong() * pageBytes - 1L
    return if (total > 0L) minOf(burstEnd, total - 1L) else burstEnd
}

/** Never persist or write to the playback cache; may read already-cached pages read-only. */
internal class FusionRangeSource(
    private val client: OkHttpClient,
    private val request: Request,
    private val tail: Boolean,
    private val compact: Boolean,
    private val cachedPage: ((start: Long, pageBytes: Int, expectedTotal: Long, recycled: ByteArray?) -> Pair<ByteArray, Long>?)? = null,
) : MediaDataSource() {
    private val closed = AtomicBoolean()
    private val inFlight = AtomicReference<Call?>()
    private val activeResponse = AtomicReference<Response?>()
    private val pages = FusionPageWindow(compact)
    private val fetchPage = ::fetch
    private var streamInput: InputStream? = null
    private var streamPos = -1L
    private var streamEnd = -1L
    @Volatile var failure: String? = null
        private set
    @Volatile var readFailed = false
        private set
    @Volatile var usedCache = false
        private set
    private var hasHttpVersion = false
    private var version: String? = null
    @Volatile private var total = -1L

    private fun checkOpen() {
        if (closed.get() || Thread.currentThread().isInterrupted) throw IOException("音频分析已取消")
    }

    private fun closeStream() {
        streamInput = null
        streamPos = -1L
        streamEnd = -1L
        activeResponse.getAndSet(null)?.let { runCatching { it.close() } }
    }

    private fun readFully(input: InputStream, dst: ByteArray) {
        var filled = 0
        while (filled < dst.size) {
            checkOpen()
            val count = input.read(dst, filled, dst.size - filled)
            if (count <= 0) throw IOException("音频片段不完整")
            filled += count
        }
    }

    @Synchronized
    fun prime() {
        pages.page(0L, fetchPage)
    }

    override fun getSize(): Long = total

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= total) return -1
        checkOpen()
        try {
            var copied = 0
            while (copied < size && position + copied < total) {
                val at = position + copied
                val start = (at / pages.pageBytes) * pages.pageBytes
                val page = pages.page(start, fetchPage)
                val from = (at - start).toInt()
                val n = minOf(size-copied, page.size-from)
                page.copyInto(buffer, offset+copied, from, from+n)
                copied += n
            }
            return copied
        } catch (_: Exception) {
            readFailed = true
            close()
            throw IOException("在线音频片段读取失败")
        }
    }

    private fun fetch(start: Long, recycled: ByteArray?): ByteArray {
        checkOpen()
        // Zero-network fast path: serve page directly from SimpleCache if already downloaded
        // by live playback or neighbor head prefetch (read-only, never triggers upstream or writes).
        val cacheLookup = cachedPage
        if (cacheLookup != null) {
            val hit = cacheLookup(start, pages.pageBytes, total, recycled)
            if (hit != null) {
                closeStream()
                total = hit.second
                usedCache = true
                return hit.first
            }
        }
        // Fast path: continue reading sequentially off the already-open Range stream (0 HTTP RTT).
        val existing = streamInput
        if (existing != null && total > 0L && streamPos == start) {
            val required = (minOf(start + pages.pageBytes, total) - start).toInt()
            if (start + required <= streamEnd) {
                val bytes = recycled?.takeIf { it.size == required } ?: ByteArray(required)
                try {
                    readFully(existing, bytes)
                    streamPos += required
                    if (streamPos >= streamEnd) closeStream()
                    return bytes
                } catch (_: IOException) {
                    closeStream()
                    checkOpen()
                    // Fall through once to reopen a clean Range request at `start`.
                }
            }
        }
        closeStream()
        val end = fusionRangeBurstEnd(start, pages.pageBytes, total, tail, compact)
        val call = client.newCall(request.newBuilder().header("Range", "bytes=$start-$end").build())
        inFlight.set(call)
        var keepOpen = false
        var opened: Response? = null
        try {
            checkOpen()
            val reply = call.execute()
            opened = reply
            val length = fusionRangeTotal(reply.header("Content-Range"), start, end, total)
            val mime = reply.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
            if (reply.code != 206 || length == null ||
                !reply.header("Content-Encoding").orEmpty().ifBlank { "identity" }.equals("identity", true) ||
                mime?.startsWith("text/") == true || mime == "application/json" ||
                mime in playlists) {
                failure = "无法分段读取（HTTP ${reply.code}）"
                throw IOException("无可用的音频范围")
            }
            val identity = reply.header("ETag") ?: reply.header("Last-Modified")
            if (hasHttpVersion && version != identity) throw IOException("音频已更新")
            version = identity
            hasHttpVersion = true
            total = length
            val actualEndExclusive = minOf(end + 1L, total)
            val totalSpan = actualEndExclusive - start
            val pageRequired = (minOf(start + pages.pageBytes, total) - start).toInt()
            // Never expose stale bytes on a short final page.
            val bytes = recycled?.takeIf { it.size == pageRequired } ?: ByteArray(pageRequired)
            val body = checkNotNull(reply.body)
            if (body.contentLength() >= 0L && body.contentLength() != totalSpan) {
                throw IOException("音频片段长度不一致")
            }
            val input = body.byteStream()
            readFully(input, bytes)
            if (start + pageRequired < actualEndExclusive && !closed.get()) {
                activeResponse.set(reply)
                if (closed.get()) {
                    activeResponse.getAndSet(null)?.let { runCatching { it.close() } }
                    throw IOException("音频分析已取消")
                }
                streamInput = input
                streamPos = start + pageRequired
                streamEnd = actualEndExclusive
                keepOpen = true
            }
            return bytes
        } finally {
            inFlight.compareAndSet(call, null)
            if (!keepOpen && opened != null) runCatching { opened.close() }
        }
    }

    // Do not take the read lock here. Cancellation must be able to unblock a network read.
    override fun close() {
        closed.set(true)
        inFlight.getAndSet(null)?.cancel()
        activeResponse.getAndSet(null)?.let { runCatching { it.close() } }
    }
}

// Only a controlled local reason leaves the decoder. Never include network messages.
internal class FusionEdgeFailure(val detail: String) : IOException("在线音频窗口不可用")

private suspend fun decodeFusionEdge(
    context: Context?,
    clients: SongHttpClients,
    song: Song,
    url: HttpUrl,
    tail: Boolean,
    compact: Boolean,
    cacheKey: String?,
): TrackClip = coroutineScope {
    val validCacheKey = cacheKey?.takeIf(::isAudioDiskCacheKey)
    val uri = if (context != null && validCacheKey != null) Uri.parse(url.toString()) else null
    // Fast path 1: entire track already cached in Media3 SimpleCache (0 HTTP calls, ~15-40 ms).
    if (context != null && validCacheKey != null && uri != null) {
        val fullSource = openCachedFullAudioDataSource(context, uri, validCacheKey)
        if (fullSource != null) {
            val cancelFull = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { runCatching { fullSource.close() } }
            }
            val cachedClip = try {
                runInterruptible {
                    LocalAudio.decode(fullSource, tail, compact).takeIf {
                        fusionDurationMatches(it.durationSec, song.durationMs)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                null
            } finally {
                runCatching { fullSource.close() }
                cancelFull.cancel()
            }
            if (cachedClip != null) return@coroutineScope cachedClip
        }
    }
    val client = scopedPlaybackRequestClient(clients, song.remoteHeaders.keys).newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(18, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
    val request = Request.Builder().url(url).apply {
        song.remoteHeaders.forEach { (name, value) -> header(name, value) }
        header("Accept-Encoding", "identity")
    }.build()
    // Fast path 2: hybrid SimpleCache page hits (e.g. prefetched 2.5 MiB head of next track)
    // falling back transparently to HTTP Range for any uncached spans.
    val cachedReader: ((Long, Int, Long, ByteArray?) -> Pair<ByteArray, Long>?)? =
        if (context != null && validCacheKey != null && uri != null) {
            { start, pageBytes, expectedTotal, recycled ->
                readCachedAudioRange(context, uri, validCacheKey, start, pageBytes, expectedTotal, recycled)
            }
        } else null

    suspend fun runSource(reader: ((Long, Int, Long, ByteArray?) -> Pair<ByteArray, Long>?)?): Pair<TrackClip?, Pair<Boolean, Exception?>> {
        val source = FusionRangeSource(client, request, tail, compact, reader)
        // Native extractor reads may run on a different thread from the decoder.
        // Interrupting the worker alone would leave an in-flight call alive.
        val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { source.close() }
        }
        var primed = false
        return try {
            val clip = runInterruptible {
                source.prime()
                primed = true
                LocalAudio.decode(source, tail, compact).also {
                    // Some extractors report an underlying read error as end of stream.
                    check(!source.readFailed)
                    if (!fusionDurationMatches(it.durationSec, song.durationMs))
                        throw FusionEdgeFailure("录音时长与歌曲信息不符")
                }
            }
            clip to (source.usedCache to null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            val reason = source.failure ?: when {
                e is FusionEdgeFailure -> e.detail
                !primed || source.readFailed -> "音频分段读取失败"
                e is IllegalArgumentException && e.message == "无法处理该声道数" -> "解码声道超过双声道"
                else -> "音频窗口解码失败"
            }
            null to (source.usedCache to FusionEdgeFailure((if (tail) "前曲" else "后曲") + reason))
        } finally {
            source.close()
            cancellation.cancel()
        }
    }

    val (firstClip, firstOutcome) = runSource(cachedReader)
    if (firstClip != null) return@coroutineScope firstClip
    // If a partially cached page disagreed with a refreshed CDN mirror, retry once on pure HTTP.
    if (cachedReader != null && firstOutcome.first) {
        val (retryClip, retryOutcome) = runSource(null)
        if (retryClip != null) return@coroutineScope retryClip
        throw retryOutcome.second ?: FusionEdgeFailure((if (tail) "前曲" else "后曲") + "音频窗口解码失败")
    }
    throw firstOutcome.second ?: FusionEdgeFailure((if (tail) "前曲" else "后曲") + "音频窗口解码失败")
}

internal suspend fun decodeFusionClip(
    httpClients: SongHttpClients,
    song: Song,
    tail: Boolean,
    compact: Boolean = false,
    context: Context? = null,
    cacheKey: String? = null,
): TrackClip = withContext(Dispatchers.IO) {
    val url = requireNotNull(fusionStreamUrl(song, allowPrivatePlayback = true))
    try {
        decodeFusionEdge(context, httpClients, song, url, tail, compact, cacheKey)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: FusionEdgeFailure) {
        throw e
    } catch (_: Exception) {
        ensureActive()
        // OkHttp exceptions can contain URLs. Keep failures opaque to observers.
        throw IOException("在线音频窗口不可用")
    }
}
