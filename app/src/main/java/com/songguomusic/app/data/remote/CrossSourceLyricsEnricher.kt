package com.songguomusic.app.data.remote

import android.content.Context
import android.util.Log
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.lyrics.CrossSourceWordTimingAligner
import com.songguomusic.app.lyrics.LyricTimingQualityScorer
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.math.abs

/** Represents a user-selectable lyric version in the Lyrics Settings match switcher. */
data class LyricMatchCandidate(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val sourceLabel: String,
    val platformSource: MusicSource? = null,
    val hasWords: Boolean,
    val hasTranslation: Boolean,
    val hasRomanization: Boolean,
    val hasBackingVocals: Boolean = false,
    val hasDuetAgents: Boolean = false,
    val matchedLines: Int = 0,
    val eligibleLines: Int = 0,
    internal val format: LyricWordTimingFormat? = null,
    internal val sourceTag: String? = null,
    internal val rawWordLyrics: String? = null,
    internal val translationLrc: String? = null,
    internal val romanizationLrc: String? = null,
) {
    companion object {
        const val ID_AUTO = "auto"
        const val ID_ORIGINAL = "original"
    }
}

/**
 * Enriches line-only [LyricDocument]s with verified native word-by-word timings from
 * anonymous public KRC/QRC catalogs (Kugou public KRC first, then QQ public QRC) whenever
 * the track's own source does not provide native word timings (e.g. Netease tracks without YRC,
 * Spotify, Local, or unindexed tracks).
 *
 * Uses zero private cookies, never replaces primary-source text/translations, and enforces
 * strict duration + lyric-text + median-offset verification via [CrossSourceWordTimingAligner].
 */
@Singleton
class CrossSourceLyricsEnricher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: OkHttpClient,
    private val json: Json,
    private val settingsRepository: SettingsRepository,
) {
    private data class CachedEnrichment(
        val format: LyricWordTimingFormat,
        val sourceTag: String,
        val rawWordLyrics: String,
        val translationLrc: String? = null,
        val romanizationLrc: String? = null,
    )

    private sealed interface ManualOverride {
        data object OriginalOnly : ManualOverride
        data class Pinned(val label: String, val cached: CachedEnrichment) : ManualOverride
    }

    private val memoryHits = LinkedHashMap<String, CachedEnrichment>(64, 0.75f, true)
    private val manualLock = Any()
    private val manualMemory = LinkedHashMap<String, ManualOverride>(64, 0.75f, true)
    private val manualLoaded = LinkedHashSet<String>(128)
    private val manualPreloadInFlight = ConcurrentHashMap.newKeySet<String>()
    private val sessionMisses = ConcurrentHashMap<String, Long>()
    private val preloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val locks = Array(16) { Mutex() }
    private val amllIndexMutex = Mutex()
    private val amllPrewarmStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var amllIndexRef: java.lang.ref.SoftReference<List<AmllIndexEntry>>? = null
    @Volatile private var amllIndexLoadedAtMs: Long = 0L
    @Volatile private var amllIndexFailedAtMs: Long = 0L

    /** Silently prewarms the 24h-cached AMLL metadata index in the background so searches hit in 0ms. */
    internal fun prewarmAmllIndex() {
        val now = System.currentTimeMillis()
        if (amllIndexRef?.get()?.isNotEmpty() == true && now - amllIndexLoadedAtMs < AMLL_INDEX_TTL_MS) return
        if (!amllPrewarmStarted.compareAndSet(false, true)) return
        preloadScope.launch {
            try {
                loadAmllIndex()
            } catch (_: Exception) {
                // Non-critical background warm-up; manual search retries on demand.
            } finally {
                amllPrewarmStarted.set(false)
            }
        }
    }
    private val cacheDir by lazy { File(context.cacheDir, CACHE_DIR_NAME) }
    private val manualDir by lazy { File(cacheDir, MANUAL_DIR_NAME) }
    private val amllIndexFile by lazy { File(cacheDir, AMLL_INDEX_FILE_NAME) }
    private val _overrideRevision = MutableStateFlow(0L)
    val overrideRevision: StateFlow<Long> = _overrideRevision.asStateFlow()

    internal fun isOriginalOnlyOverride(song: Song): Boolean = peekManualOverrideNonBlocking(song) is ManualOverride.OriginalOnly

    internal fun manualModeLabel(song: Song): String? = when (val o = peekManualOverrideNonBlocking(song)) {
        null -> null
        ManualOverride.OriginalOnly -> "原源"
        is ManualOverride.Pinned -> o.label
    }

    internal fun manualModeSource(song: Song): MusicSource? = when (val o = peekManualOverrideNonBlocking(song)) {
        is ManualOverride.Pinned -> when (o.cached.format) {
            LyricWordTimingFormat.KRC -> MusicSource.KUGOU
            LyricWordTimingFormat.QRC -> MusicSource.QQ
            else -> null
        }
        else -> null
    }

    /** Memory-only lookup safe on Main thread; schedules background IO load and bumps overrideRevision if present. */
    private fun peekManualOverrideNonBlocking(song: Song): ManualOverride? {
        val key = songOverrideKey(song)
        synchronized(manualLock) {
            if (key in manualLoaded) return manualMemory[key]
        }
        if (manualPreloadInFlight.add(key)) {
            preloadScope.launch {
                try {
                    val loaded = readManualOverride(song)
                    if (loaded != null) _overrideRevision.update { it + 1L }
                } finally {
                    manualPreloadInFlight.remove(key)
                }
            }
        }
        return null
    }

    internal fun needsEnrichmentFor(song: Song, document: LyricDocument): Boolean =
        CrossSourceWordTimingAligner.needsCrossSourceEnrichment(document) ||
            ((AmllTtmlLyricsSource.candidateRelativePaths(song).isNotEmpty() || song.title.isNotBlank()) &&
                LyricTimingQualityScorer.canBenefitFromAmllTtml(document))

    /** Zero-network check against manual pin, in-memory, or disk cache for instant word-by-word display. */
    internal suspend fun peekCached(song: Song, document: LyricDocument?): LyricDocument? {
        when (val manual = withContext(Dispatchers.IO) { readManualOverride(song) }) {
            ManualOverride.OriginalOnly -> return null
            is ManualOverride.Pinned -> {
                return withContext(Dispatchers.Default) { applyPinned(document, manual.cached) }
            }
            null -> Unit
        }
        if (document == null || !needsEnrichmentFor(song, document)) return null
        val key = enrichmentKey(song, document)
        val cached = synchronized(memoryHits) { memoryHits[key] }
            ?: withContext(Dispatchers.IO) { readDiskCache(key) }?.also { rememberHit(key, it) }
            ?: return null
        return withContext(Dispatchers.Default) {
            applyCached(document, cached)
        }
    }

    /**
     * Fetches and strictly aligns public AMLL syllable TTML / Kugou KRC / QQ QRC native word timings
     * (plus missing translation/romanization) for [song]. Returns the highest-quality verified
     * [LyricDocument], or null when no reliable upgrade exists.
     */
    internal suspend fun enrich(song: Song, document: LyricDocument): LyricDocument? {
        when (val manual = withContext(Dispatchers.IO) { readManualOverride(song) }) {
            ManualOverride.OriginalOnly -> return null
            is ManualOverride.Pinned -> {
                return withContext(Dispatchers.Default) { applyPinned(document, manual.cached) }
            }
            null -> Unit
        }
        val needsCrossSource = CrossSourceWordTimingAligner.needsCrossSourceEnrichment(document)
        val hasDirectAmll = AmllTtmlLyricsSource.candidateRelativePaths(song).isNotEmpty()
        val canTryAmll = (hasDirectAmll || song.title.isNotBlank()) &&
            (needsCrossSource || LyricTimingQualityScorer.canBenefitFromAmllTtml(document))
        if (!needsCrossSource && !canTryAmll) return null
        val onlineEnabled = try {
            settingsRepository.onlineLyricsEnabled.first()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        if (!onlineEnabled) return null

        val cleanTitle = cleanQuerySegment(song.title)
        if (cleanTitle.isBlank() && !canTryAmll) return null
        val cleanArtist = cleanQuerySegment(song.displayArtist)
        val key = enrichmentKey(song, document)

        // Fast in-memory hit or recent session miss.
        synchronized(memoryHits) { memoryHits[key] }?.let { cached ->
            return withContext(Dispatchers.Default) { applyCached(document, cached) }
        }
        val missedAt = sessionMisses[key]
        if (missedAt != null && System.currentTimeMillis() - missedAt < MISS_COOLDOWN_MS) {
            return null
        }

        val lock = locks[(key.hashCode() and Int.MAX_VALUE) % locks.size]
        return lock.withLock {
            synchronized(memoryHits) { memoryHits[key] }?.let { cached ->
                return@withLock withContext(Dispatchers.Default) { applyCached(document, cached) }
            }
            val lockedMissAt = sessionMisses[key]
            if (lockedMissAt != null && System.currentTimeMillis() - lockedMissAt < MISS_COOLDOWN_MS) {
                return@withLock null
            }
            val fromDisk = withContext(Dispatchers.IO) { readDiskCache(key) }
            if (fromDisk != null) {
                rememberHit(key, fromDisk)
                val applied = withContext(Dispatchers.Default) { applyCached(document, fromDisk) }
                if (applied != null) return@withLock applied
            }

            val baseQuality = LyricTimingQualityScorer.evaluate(document)
            val found = withContext(Dispatchers.IO) {
                // Race direct-ID AMLL syllable TTML alongside Kugou KRC and QQ QRC concurrently,
                // then pick the highest musical quality verified candidate.
                coroutineScope {
                    val amllJob = if (canTryAmll) {
                        async {
                            withTimeoutOrNull(AMLL_LOOKUP_TIMEOUT_MS) {
                                fetchAmllTtml(song, document)
                            }
                        }
                    } else null
                    val kugouJob = if (needsCrossSource && cleanTitle.isNotBlank() && song.source != MusicSource.KUGOU) {
                        async {
                            withTimeoutOrNull(KUGOU_LOOKUP_TIMEOUT_MS) {
                                fetchBestKugouKrc(cleanTitle, cleanArtist, song.durationMs, document)
                            }
                        }
                    } else null
                    val qqJob = if (needsCrossSource && cleanTitle.isNotBlank() && song.source != MusicSource.QQ) {
                        async {
                            withTimeoutOrNull(QQ_LOOKUP_TIMEOUT_MS) {
                                fetchBestQqQrc(cleanTitle, cleanArtist, song.durationMs, document)
                            }
                        }
                    } else null

                    val amll = amllJob?.await()
                    if (amll != null) {
                        val amllQuality = LyricTimingQualityScorer.evaluate(amll.second)
                        val improvesOverBase = needsCrossSource ||
                            amllQuality.overallScore > baseQuality.overallScore + 0.06f
                        if (improvesOverBase && amllQuality.coverage >= 0.72f) {
                            kugouJob?.cancel()
                            qqJob?.cancel()
                            return@coroutineScope amll
                        }
                    }
                    val kugou = kugouJob?.await()
                    val qq = if (kugou != null) {
                        val kq = LyricTimingQualityScorer.evaluate(kugou.second)
                        if (kq.coverage >= EARLY_ACCEPT_COVERAGE && kq.virtualTailRate < 0.15f) {
                            qqJob?.cancel()
                            null
                        } else {
                            qqJob?.await()
                        }
                    } else {
                        qqJob?.await()
                    }

                    val candidates = listOfNotNull(
                        amll?.takeIf { needsCrossSource || LyricTimingQualityScorer.evaluate(it.second).overallScore > baseQuality.overallScore + 0.06f },
                        kugou,
                        qq,
                    )
                    candidates.maxByOrNull { (_, doc) ->
                        val q = LyricTimingQualityScorer.evaluate(doc)
                        q.overallScore +
                            (if (q.hasTranslation && !baseQuality.hasTranslation) 0.10f else 0f) +
                            (if (q.hasRomanization && !baseQuality.hasRomanization) 0.06f else 0f)
                    }
                }
            }

            if (found != null) {
                val (cached, enrichedDoc) = found
                sessionMisses.remove(key)
                rememberHit(key, cached)
                withContext(Dispatchers.IO) { writeDiskCache(key, cached) }
                enrichedDoc
            } else {
                recordSessionMiss(key)
                null
            }
        }
    }

    private suspend fun fetchAmllTtml(
        song: Song,
        document: LyricDocument?,
    ): Pair<CachedEnrichment, LyricDocument>? {
        // 1) Instant 1-request direct platform-ID lookup (NetEase / QQ / Spotify).
        val directPaths = AmllTtmlLyricsSource.candidateRelativePaths(song)
        for (path in directPaths) {
            fetchAndVerifyAmllPath(song, path, document)?.let { return it }
        }
        // 2) Cross-platform metadata index lookup (covers Kugou, Qishui, Bodian, Local, and re-ID'd tracks).
        val cleanTitle = cleanQuerySegment(song.title)
        if (cleanTitle.isBlank()) return null
        val index = loadAmllIndex()
        if (index.isEmpty()) return null
        val matches = AmllTtmlLyricsSource.findAmllIndexMatches(
            entries = index,
            title = cleanTitle,
            artist = cleanQuerySegment(song.displayArtist),
            durationMs = song.durationMs,
            song = song,
            limit = 2,
        )
        for (match in matches) {
            val path = match.entry.relativePath
            if (path in directPaths) continue
            fetchAndVerifyAmllPath(song, path, document)?.let { return it }
        }
        return null
    }

    private suspend fun fetchAndVerifyAmllPath(
        song: Song,
        relativePath: String,
        document: LyricDocument?,
    ): Pair<CachedEnrichment, LyricDocument>? {
        val raw = downloadAmllTtml(relativePath) ?: return null
        val merged = AmllTtmlLyricsSource.verifyAndMerge(
            rawTtml = raw,
            primary = document,
            sourceTag = AmllTtmlLyricsSource.SOURCE_TAG_AMLL_TTML,
        ) ?: return null
        val (doc, shiftMs) = merged
        val q = LyricTimingQualityScorer.evaluate(doc)
        Log.i(
            TAG,
            "Enriched '${song.title}' via AMLL TTML ($relativePath): cov=${"%.2f".format(q.coverage)} " +
                "gran=${"%.2f".format(q.granularity)} shift=${shiftMs}ms bg=${q.hasBackingVocals} duet=${q.hasDuetAgents}",
        )
        return CachedEnrichment(
            format = LyricWordTimingFormat.TTML,
            sourceTag = AmllTtmlLyricsSource.SOURCE_TAG_AMLL_TTML,
            rawWordLyrics = raw,
        ) to doc
    }

    /** Lazily loads & 24h-caches `metadata/raw-lyrics-index.jsonl` for cross-platform AMLL TTML lookup. */
    private suspend fun loadAmllIndex(): List<AmllIndexEntry> {
        val now = System.currentTimeMillis()
        amllIndexRef?.get()?.takeIf { it.isNotEmpty() && now - amllIndexLoadedAtMs < AMLL_INDEX_TTL_MS }?.let {
            return it
        }
        return amllIndexMutex.withLock {
            val lockedNow = System.currentTimeMillis()
            amllIndexRef?.get()?.takeIf { it.isNotEmpty() && lockedNow - amllIndexLoadedAtMs < AMLL_INDEX_TTL_MS }?.let {
                return@withLock it
            }
            val diskFresh = amllIndexFile.isFile && amllIndexFile.length() in 128L..AMLL_INDEX_MAX_BYTES &&
                lockedNow - amllIndexFile.lastModified() < AMLL_INDEX_TTL_MS
            if (!diskFresh && lockedNow - amllIndexFailedAtMs >= AMLL_INDEX_FAIL_COOLDOWN_MS) {
                val downloaded = downloadAmllIndexToDisk()
                if (!downloaded) {
                    amllIndexFailedAtMs = System.currentTimeMillis()
                }
            }
            if (!amllIndexFile.isFile || amllIndexFile.length() !in 128L..AMLL_INDEX_MAX_BYTES) {
                return@withLock emptyList()
            }
            val parsed = runCatching {
                amllIndexFile.bufferedReader(Charsets.UTF_8).use { AmllTtmlLyricsSource.parseAmllRawIndex(it) }
            }.getOrDefault(emptyList())
            if (parsed.isNotEmpty()) {
                amllIndexRef = java.lang.ref.SoftReference(parsed)
                amllIndexLoadedAtMs = System.currentTimeMillis()
            }
            parsed
        }
    }

    private suspend fun downloadAmllIndexToDisk(): Boolean {
        for (url in AmllTtmlLyricsSource.mirrorUrlsFor(AmllTtmlLyricsSource.INDEX_RELATIVE_PATH)) {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_USER_AGENT)
                .header("Accept", "application/x-ndjson,text/plain,*/*")
                .get()
                .build()
            val ok = try {
                withTimeoutOrNull(AMLL_INDEX_TIMEOUT_MS) {
                    client.newCall(request).readCancellable { response ->
                        if (!response.isSuccessful) return@readCancellable false
                        if (!cacheDir.exists()) cacheDir.mkdirs()
                        val temp = File(cacheDir, "$AMLL_INDEX_FILE_NAME.tmp")
                        var total = 0L
                        val buf = ByteArray(16 * 1024)
                        val exceeded = response.body.byteStream().use { input ->
                            temp.outputStream().use { output ->
                                var read = input.read(buf)
                                while (read >= 0) {
                                    total += read
                                    if (total > AMLL_INDEX_MAX_BYTES) return@use true
                                    output.write(buf, 0, read)
                                    read = input.read(buf)
                                }
                                false
                            }
                        }
                        if (exceeded || total < 128L) {
                            temp.delete()
                            false
                        } else {
                            if (!temp.renameTo(amllIndexFile)) {
                                temp.copyTo(amllIndexFile, overwrite = true)
                                temp.delete()
                            }
                            true
                        }
                    }
                } == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (ok) return true
        }
        return false
    }

    private suspend fun downloadAmllTtml(relativePath: String): String? {
        for (url in AmllTtmlLyricsSource.mirrorUrlsFor(relativePath)) {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_USER_AGENT)
                .header("Accept", "application/xml,text/xml,text/plain,*/*")
                .get()
                .build()
            val result = try {
                client.newCall(request).readCancellable { response ->
                    when {
                        response.code == 404 -> AMLL_NOT_FOUND_SENTINEL
                        !response.isSuccessful -> null
                        else -> response.body.string().takeIf { it.length in 64..MAX_CACHE_FILE_BYTES.toInt() }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (result === AMLL_NOT_FOUND_SENTINEL) return null
            if (result != null && result.trimStart { it == '\uFEFF' || it.isWhitespace() }.startsWith('<')) {
                return result
            }
        }
        return null
    }

    private suspend fun fetchBestKugouKrc(
        title: String,
        artist: String,
        durationMs: Long,
        document: LyricDocument,
    ): Pair<CachedEnrichment, LyricDocument>? {
        val queries = buildList {
            if (artist.isNotBlank()) add("$artist - $title")
            add(title)
            val noiseFree = AmllTtmlLyricsSource.stripTitleNoise(title)
            if (noiseFree.isNotBlank() && noiseFree != title) {
                if (artist.isNotBlank()) add("$artist - $noiseFree")
                add(noiseFree)
            }
            val strippedTitle = stripBracketedSuffix(title)
            if (strippedTitle.isNotBlank() && strippedTitle != title && strippedTitle != noiseFree) {
                if (artist.isNotBlank()) add("$artist - $strippedTitle")
                add(strippedTitle)
            }
        }.distinct()

        var bestResult: Pair<CachedEnrichment, LyricDocument>? = null
        var bestScore = -1f
        val wantsAux = CrossSourceWordTimingAligner.needsAuxiliaryEnrichment(document)

        for (query in queries) {
            val candidates = searchKugouCandidates(query, durationMs)
            if (candidates.isEmpty()) continue
            val filtered = candidates
                .filter { candidate ->
                    if (durationMs <= 0L) true else {
                        val raw = (candidate["duration"] as? JsonPrimitive)?.longOrNull
                            ?: (candidate["duration"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                            ?: return@filter true
                        val candMs = if (raw in 1..9_999) raw * 1_000L else raw
                        abs(candMs - durationMs) <= MAX_DURATION_DIFF_MS
                    }
                }
                .sortedWith(kugouCandidateComparator(durationMs))
                .take(MAX_KUGOU_CANDIDATES)

            for (candidate in filtered) {
                val content = downloadKugouKrc(candidate) ?: continue
                val payload = decodeKugouKrcPayload(content, json) ?: continue
                val rawKrc = payload.wordTimedLyrics ?: continue
                val evaluated = evaluateAlignedCandidate(
                    title = title,
                    providerLabel = "Kugou KRC",
                    format = LyricWordTimingFormat.KRC,
                    sourceTag = SOURCE_TAG_KRC,
                    rawLyrics = rawKrc,
                    translationLrc = payload.translationLrc,
                    romanizationLrc = payload.romanizationLrc,
                    document = document,
                    bestScore = bestScore,
                    wantsAux = wantsAux,
                ) ?: continue
                bestScore = evaluated.first
                bestResult = evaluated.second
                if (evaluated.third) return bestResult
            }
            if (bestResult != null) return bestResult
        }
        return bestResult
    }

    private suspend fun searchKugouCandidates(keyword: String, durationMs: Long): List<JsonObject> {
        val urlBuilder = "$KUGOU_LYRIC_HOST/search".toHttpUrl().newBuilder()
            .addQueryParameter("ver", "1")
            .addQueryParameter("man", "yes")
            .addQueryParameter("client", "pc")
            .addQueryParameter("keyword", keyword)
        if (durationMs > 0L) {
            urlBuilder.addQueryParameter("duration", durationMs.toString())
        }
        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", WEB_USER_AGENT)
            .header("Referer", "https://www.kugou.com/")
            .get()
            .build()
        val root = executeJson(request) ?: return emptyList()
        return (root["candidates"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    }

    private suspend fun downloadKugouKrc(candidate: JsonObject): String? {
        val id = (candidate["id"] as? JsonPrimitive)?.contentOrNull
            ?: (candidate["download_id"] as? JsonPrimitive)?.contentOrNull
            ?: return null
        val accessKey = (candidate["accesskey"] as? JsonPrimitive)?.contentOrNull ?: return null
        val url = "$KUGOU_LYRIC_HOST/download".toHttpUrl().newBuilder()
            .addQueryParameter("ver", "1")
            .addQueryParameter("client", "pc")
            .addQueryParameter("id", id)
            .addQueryParameter("accesskey", accessKey)
            .addQueryParameter("fmt", "krc")
            .addQueryParameter("charset", "utf8")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Referer", "https://www.kugou.com/")
            .get()
            .build()
        val root = executeJson(request) ?: return null
        return (root["content"] as? JsonPrimitive)?.contentOrNull
    }

    private fun evaluateAlignedCandidate(
        title: String,
        providerLabel: String,
        format: LyricWordTimingFormat,
        sourceTag: String,
        rawLyrics: String,
        translationLrc: String?,
        romanizationLrc: String?,
        document: LyricDocument,
        bestScore: Float,
        wantsAux: Boolean,
    ): Triple<Float, Pair<CachedEnrichment, LyricDocument>, Boolean>? {
        val parsedLines = CrossSourceWordTimingAligner.attachAuxiliaryLrc(
            WordTimedLyricsParser.parse(rawLyrics, format),
            translationLrc,
            romanizationLrc,
        )
        val aligned = CrossSourceWordTimingAligner.align(document, parsedLines, sourceTag) ?: return null
        val auxBonus = (if (aligned.translationsAdded > 0) 0.15f else 0f) +
            (if (aligned.romanizationsAdded > 0) 0.10f else 0f)
        val score = aligned.coverage + auxBonus
        if (score <= bestScore) return null
        val result = CachedEnrichment(
            format = format,
            sourceTag = sourceTag,
            rawWordLyrics = rawLyrics,
            translationLrc = translationLrc,
            romanizationLrc = romanizationLrc,
        ) to aligned.document
        Log.i(
            TAG,
            "Enriched '$title' via $providerLabel: ${aligned.matchedLines}/${aligned.eligibleLines} lines " +
                "(shift=${aligned.globalShiftMs}ms, trans=${aligned.translationsAdded}, roma=${aligned.romanizationsAdded})",
        )
        val auxSatisfied = !wantsAux || aligned.translationsAdded > 0 || aligned.romanizationsAdded > 0
        return Triple(score, result, aligned.coverage >= EARLY_ACCEPT_COVERAGE && auxSatisfied)
    }

    private suspend fun searchQqSongs(query: String): List<JsonObject> {
        val searchBody = buildJsonObject {
            put("comm", buildJsonObject {
                put("ct", "19")
                put("cv", "1859")
                put("uin", "0")
            })
            put("req", buildJsonObject {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicDesktop")
                put("param", buildJsonObject {
                    put("query", query)
                    put("num_per_page", 5)
                    put("page_num", 1)
                    put("search_type", 0)
                })
            })
        }
        val searchReq = Request.Builder()
            .url(QQ_MUSICU_URL)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/")
            .post(searchBody.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val searchRoot = executeJson(searchReq) ?: return emptyList()
        val list = (((searchRoot["req"] as? JsonObject)
            ?.get("data") as? JsonObject)
            ?.get("body") as? JsonObject)
            ?.get("song")?.let { it as? JsonObject }
            ?.get("list") as? JsonArray
            ?: return emptyList()
        return list.mapNotNull { it as? JsonObject }
    }

    private suspend fun fetchQqLyricPayload(mid: String, songId: Long?): PlatformLyricsPayload? {
        val lyricBody = buildJsonObject {
            put("comm", buildJsonObject {
                put("ct", 24)
                put("cv", 4747474)
                put("platform", "yqq.json")
            })
            put("lyric", buildJsonObject {
                put("module", "music.musichallSong.PlayLyricInfo")
                put("method", "GetPlayLyricInfo")
                put("param", buildJsonObject {
                    put("songMid", mid)
                    songId?.let { put("songId", it) }
                    put("type", 1)
                    put("crypt", 1)
                    put("qrc", 1)
                    put("trans", 1)
                    put("roma", 1)
                })
            })
        }
        val lyricReq = Request.Builder()
            .url(QQ_MUSICU_URL)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/")
            .post(lyricBody.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val lyricRoot = executeJson(lyricReq) ?: return null
        val data = (lyricRoot["lyric"] as? JsonObject)?.get("data") as? JsonObject ?: return null
        return qqLyricPayload(
            (data["lyric"] as? JsonPrimitive)?.contentOrNull,
            (data["trans"] as? JsonPrimitive)?.contentOrNull,
            (data["qrc"] as? JsonPrimitive)?.contentOrNull,
            (data["roma"] as? JsonPrimitive)?.contentOrNull,
        )
    }

    private suspend fun fetchBestQqQrc(
        title: String,
        artist: String,
        durationMs: Long,
        document: LyricDocument,
    ): Pair<CachedEnrichment, LyricDocument>? {
        val primaryQuery = if (artist.isNotBlank()) "$title $artist" else title
        val noiseFree = AmllTtmlLyricsSource.stripTitleNoise(title)
        val queries = buildList {
            add(primaryQuery)
            if (noiseFree.isNotBlank() && noiseFree != title) {
                add(if (artist.isNotBlank()) "$noiseFree $artist" else noiseFree)
            }
        }.distinct()
        var candidates: List<JsonObject> = emptyList()
        for (query in queries) {
            val found = searchQqSongs(query)
                .filter { item ->
                    if (durationMs <= 0L) true else {
                        val intervalSec = (item["interval"] as? JsonPrimitive)?.longOrNull ?: return@filter true
                        intervalSec <= 0L || abs(intervalSec * 1_000L - durationMs) <= MAX_DURATION_DIFF_MS
                    }
                }
                .take(MAX_QQ_CANDIDATES)
            if (found.isNotEmpty()) {
                candidates = found
                break
            }
        }
        if (candidates.isEmpty()) return null

        var bestResult: Pair<CachedEnrichment, LyricDocument>? = null
        var bestScore = -1f
        val wantsAux = CrossSourceWordTimingAligner.needsAuxiliaryEnrichment(document)

        for (item in candidates) {
            val mid = (item["mid"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: continue
            val songId = (item["id"] as? JsonPrimitive)?.longOrNull
            val payload = fetchQqLyricPayload(mid, songId) ?: continue
            val rawQrc = payload.wordTimedLyrics ?: continue
            val evaluated = evaluateAlignedCandidate(
                title = title,
                providerLabel = "QQ QRC",
                format = LyricWordTimingFormat.QRC,
                sourceTag = SOURCE_TAG_QRC,
                rawLyrics = rawQrc,
                translationLrc = payload.translationLrc,
                romanizationLrc = payload.romanizationLrc,
                document = document,
                bestScore = bestScore,
                wantsAux = wantsAux,
            ) ?: continue
            bestScore = evaluated.first
            bestResult = evaluated.second
            if (evaluated.third) return bestResult
        }
        return bestResult
    }

    private fun parseCachedNonTtml(cached: CachedEnrichment): Triple<List<com.songguomusic.app.data.model.LyricLine>, String?, String?> {
        var transLrc = cached.translationLrc
        var romaLrc = cached.romanizationLrc
        // KRC files embed [language:...] directly; recover translation/romanization even from v1 cache files.
        if (cached.format == LyricWordTimingFormat.KRC && (transLrc == null || romaLrc == null)) {
            val krcMeta = parseKugouKrcText(cached.rawWordLyrics, json)
            if (transLrc == null) transLrc = krcMeta?.translationLrc
            if (romaLrc == null) romaLrc = krcMeta?.romanizationLrc
        }
        val parsed = CrossSourceWordTimingAligner.attachAuxiliaryLrc(
            WordTimedLyricsParser.parse(cached.rawWordLyrics, cached.format),
            transLrc,
            romaLrc,
        )
        return Triple(parsed, transLrc, romaLrc)
    }

    private fun applyCached(document: LyricDocument, cached: CachedEnrichment): LyricDocument? {
        if (cached.format == LyricWordTimingFormat.TTML) {
            return AmllTtmlLyricsSource.verifyAndMerge(
                rawTtml = cached.rawWordLyrics,
                primary = document,
                sourceTag = cached.sourceTag,
            )?.first
        }
        val (parsed, _, _) = parseCachedNonTtml(cached)
        return CrossSourceWordTimingAligner.align(document, parsed, cached.sourceTag)?.document
    }

    /**
     * Applies an explicitly user-pinned AMLL TTML / KRC / QRC candidate: prefers lossless projection
     * onto the primary document when text aligns, and falls back to building a complete native
     * word-timed document directly from the chosen candidate.
     */
    private fun applyPinned(document: LyricDocument?, cached: CachedEnrichment): LyricDocument? {
        if (cached.sourceTag == SOURCE_TAG_IMPORTED) {
            return com.songguomusic.app.lyrics.LyricFileCodec
                .parseImportedLyrics(cached.rawWordLyrics)
                ?.document
        }
        if (cached.format == LyricWordTimingFormat.TTML) {
            return AmllTtmlLyricsSource.verifyAndMerge(
                rawTtml = cached.rawWordLyrics,
                primary = document,
                sourceTag = "${cached.sourceTag}_manual",
                allowUnverifiedDirect = true,
            )?.first
        }
        val (parsed, transLrc, romaLrc) = parseCachedNonTtml(cached)
        if (parsed.isEmpty()) return null
        if (document != null) {
            // Try clean alignment onto primary lyrics first when the track has line-level lyrics.
            val strippedDoc = document.copy(
                lines = document.lines.map { l ->
                    l.copy(
                        words = emptyList(),
                        wordTimingsEstimated = false,
                        wordTimingsAligned = false,
                        wordTimingsVocalGuided = false,
                    )
                },
            )
            CrossSourceWordTimingAligner.align(strippedDoc, parsed, "${cached.sourceTag}_manual")?.let {
                return it.document
            }
        }
        val meta = buildMap {
            put("source", cached.sourceTag)
            put("word_timing_source", "${cached.sourceTag}_manual")
            if (!transLrc.isNullOrBlank()) put("translation_source", cached.sourceTag)
            if (!romaLrc.isNullOrBlank()) put("romanization_source", cached.sourceTag)
        }
        return LyricDocument(lines = parsed, metadata = meta)
    }

    /** Searches public AMLL TTML, Kugou KRC and anonymous QQ QRC candidates for manual version switching. */
    internal suspend fun searchMatchCandidates(
        song: Song,
        document: LyricDocument?,
        customQuery: String? = null,
    ): List<LyricMatchCandidate> = withContext(Dispatchers.IO) {
        val rawQuery = customQuery?.trim()?.takeIf(String::isNotBlank)
        val cleanTitle = cleanQuerySegment(rawQuery ?: song.title)
        if (cleanTitle.isBlank()) return@withContext emptyList()
        val cleanArtist = if (rawQuery != null) "" else cleanQuerySegment(song.displayArtist)
        val strippedTitle = AmllTtmlLyricsSource.stripTitleNoise(cleanTitle)
        val spacedTitle = strippedTitle.replace(SEARCH_PUNCT_TO_SPACE, " ").replace(WHITESPACE_REGEX, " ").trim()
        val kugouKeywords = buildList {
            if (cleanArtist.isNotBlank()) add("$cleanArtist - $cleanTitle")
            add(cleanTitle)
            if (strippedTitle.isNotBlank() && strippedTitle != cleanTitle) {
                if (cleanArtist.isNotBlank()) add("$cleanArtist - $strippedTitle")
                add(strippedTitle)
            }
            if (spacedTitle.isNotBlank() && spacedTitle != strippedTitle && spacedTitle != cleanTitle) {
                if (cleanArtist.isNotBlank()) add("$cleanArtist - $spacedTitle")
                add(spacedTitle)
            }
        }.distinct()
        val qqKeywords = buildList {
            if (cleanArtist.isNotBlank()) add("$cleanTitle $cleanArtist")
            add(cleanTitle)
            if (strippedTitle.isNotBlank() && strippedTitle != cleanTitle) {
                if (cleanArtist.isNotBlank()) add("$strippedTitle $cleanArtist")
                add(strippedTitle)
            }
            if (spacedTitle.isNotBlank() && spacedTitle != strippedTitle && spacedTitle != cleanTitle) {
                if (cleanArtist.isNotBlank()) add("$spacedTitle $cleanArtist")
                add(spacedTitle)
            }
        }.distinct()
        // Trigger background AMLL index download if not yet cached so subsequent searches hit instantaneously.
        prewarmAmllIndex()

        // Include any already-verified cached cross-source hit so expanding the match sheet never looks empty
        // when the song already matched a verified KRC/QRC/AMLL track.
        val cachedHitCandidate = if (rawQuery == null && document != null) {
            val key = enrichmentKey(song, document)
            val cached = synchronized(memoryHits) { memoryHits[key] } ?: readDiskCache(key)
            cached?.let { buildCandidateFromCached(song, document, it) }
        } else null

        coroutineScope {
            val amllDeferred = async {
                withTimeoutOrNull(AMLL_SEARCH_TIMEOUT_MS) {
                    val out = ArrayList<LyricMatchCandidate>(3)
                    val seenPaths = HashSet<String>()
                    // 1) Direct platform-ID hit when not using a custom keyword.
                    if (rawQuery == null) {
                        for (path in AmllTtmlLyricsSource.candidateRelativePaths(song)) {
                            val hit = fetchAndVerifyAmllPath(song, path, document) ?: continue
                            seenPaths.add(path)
                            val (cached, doc) = hit
                            val q = LyricTimingQualityScorer.evaluate(doc)
                            out += LyricMatchCandidate(
                                id = "amll:$path",
                                title = song.title,
                                artist = song.displayArtist,
                                durationMs = song.durationMs,
                                sourceLabel = "AMLL 音节",
                                platformSource = null,
                                hasWords = true,
                                hasTranslation = q.hasTranslation,
                                hasRomanization = q.hasRomanization,
                                hasBackingVocals = q.hasBackingVocals,
                                hasDuetAgents = q.hasDuetAgents,
                                matchedLines = doc.lines.count { !it.isBackground && it.words.isNotEmpty() },
                                eligibleLines = doc.lines.count { !it.isBackground && it.text.isNotBlank() }.coerceAtLeast(1),
                                format = LyricWordTimingFormat.TTML,
                                sourceTag = AmllTtmlLyricsSource.SOURCE_TAG_AMLL_TTML,
                                rawWordLyrics = cached.rawWordLyrics,
                            )
                            break
                        }
                    }
                    // 2) Metadata-index search across full AMLL TTML catalog (works for all platforms & custom queries).
                    val index = loadAmllIndex()
                    if (index.isNotEmpty()) {
                        val matches = AmllTtmlLyricsSource.findAmllIndexMatches(
                            entries = index,
                            title = cleanTitle,
                            artist = cleanArtist,
                            durationMs = if (rawQuery == null) song.durationMs else 0L,
                            customQuery = rawQuery,
                            song = if (rawQuery == null) song else null,
                            limit = 3,
                        ).filter { it.entry.relativePath !in seenPaths }.take(2)
                        val sem = Semaphore(2)
                        val indexedCandidates = coroutineScope {
                            matches.map { match ->
                                async {
                                    sem.withPermit {
                                        val path = match.entry.relativePath
                                        val raw = downloadAmllTtml(path) ?: return@withPermit null
                                        val merged = AmllTtmlLyricsSource.verifyAndMerge(
                                            rawTtml = raw,
                                            primary = document,
                                            sourceTag = AmllTtmlLyricsSource.SOURCE_TAG_AMLL_TTML,
                                            allowUnverifiedDirect = rawQuery != null,
                                        ) ?: return@withPermit null
                                        val doc = merged.first
                                        val q = LyricTimingQualityScorer.evaluate(doc)
                                        LyricMatchCandidate(
                                            id = "amll:$path",
                                            title = match.entry.musicNames.firstOrNull().orEmpty().ifBlank { cleanTitle },
                                            artist = match.entry.artists.joinToString(" / "),
                                            durationMs = match.entry.durationMs ?: 0L,
                                            sourceLabel = "AMLL 音节",
                                            platformSource = null,
                                            hasWords = true,
                                            hasTranslation = q.hasTranslation,
                                            hasRomanization = q.hasRomanization,
                                            hasBackingVocals = q.hasBackingVocals,
                                            hasDuetAgents = q.hasDuetAgents,
                                            matchedLines = doc.lines.count { !it.isBackground && it.words.isNotEmpty() },
                                            eligibleLines = doc.lines.count { !it.isBackground && it.text.isNotBlank() }.coerceAtLeast(1),
                                            format = LyricWordTimingFormat.TTML,
                                            sourceTag = AmllTtmlLyricsSource.SOURCE_TAG_AMLL_TTML,
                                            rawWordLyrics = raw,
                                        )
                                    }
                                }
                            }.awaitAll().filterNotNull()
                        }
                        out.addAll(indexedCandidates)
                    }
                    out
                }.orEmpty()
            }
            val kugouDeferred = async {
                withTimeoutOrNull(KUGOU_LOOKUP_TIMEOUT_MS) {
                    var rawItems: List<JsonObject> = emptyList()
                    for (kw in kugouKeywords) {
                        val found = searchKugouCandidates(kw, if (rawQuery == null) song.durationMs else 0L)
                        if (found.isNotEmpty()) {
                            rawItems = found
                            break
                        }
                    }
                    val items = rawItems
                        .sortedWith(kugouCandidateComparator(if (rawQuery == null) song.durationMs else 0L))
                        .take(5)
                    val sem = Semaphore(3)
                    coroutineScope {
                        items.map { cand ->
                            async {
                                sem.withPermit {
                                    val id = (cand["id"] as? JsonPrimitive)?.contentOrNull
                                        ?: (cand["download_id"] as? JsonPrimitive)?.contentOrNull
                                        ?: return@withPermit null
                                    val content = downloadKugouKrc(cand) ?: return@withPermit null
                                    val payload = decodeKugouKrcPayload(content, json) ?: return@withPermit null
                                    val rawKrc = payload.wordTimedLyrics ?: return@withPermit null
                                    val parsed = CrossSourceWordTimingAligner.attachAuxiliaryLrc(
                                        WordTimedLyricsParser.parse(rawKrc, LyricWordTimingFormat.KRC),
                                        payload.translationLrc,
                                        payload.romanizationLrc,
                                    )
                                    if (parsed.isEmpty()) return@withPermit null
                                    val alignCheck = document?.let { CrossSourceWordTimingAligner.align(it, parsed, SOURCE_TAG_KRC) }
                                    val rawDur = (cand["duration"] as? JsonPrimitive)?.longOrNull
                                        ?: (cand["duration"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                                        ?: 0L
                                    val durMs = if (rawDur in 1..9_999) rawDur * 1_000L else rawDur
                                    LyricMatchCandidate(
                                        id = "krc:$id",
                                        title = (cand["song"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: cleanTitle,
                                        artist = (cand["singer"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                                        durationMs = durMs,
                                        sourceLabel = "酷狗 KRC",
                                        platformSource = MusicSource.KUGOU,
                                        hasWords = parsed.any { it.words.isNotEmpty() },
                                        hasTranslation = !payload.translationLrc.isNullOrBlank(),
                                        hasRomanization = !payload.romanizationLrc.isNullOrBlank(),
                                        matchedLines = alignCheck?.matchedLines ?: parsed.size,
                                        eligibleLines = alignCheck?.eligibleLines ?: parsed.size,
                                        format = LyricWordTimingFormat.KRC,
                                        sourceTag = SOURCE_TAG_KRC,
                                        rawWordLyrics = rawKrc,
                                        translationLrc = payload.translationLrc,
                                        romanizationLrc = payload.romanizationLrc,
                                    )
                                }
                            }
                        }.awaitAll().filterNotNull()
                    }
                }.orEmpty()
            }
            val qqDeferred = async {
                withTimeoutOrNull(QQ_LOOKUP_TIMEOUT_MS) {
                    var items: List<JsonObject> = emptyList()
                    for (kw in qqKeywords) {
                        val found = searchQqSongs(kw).take(4)
                        if (found.isNotEmpty()) {
                            items = found
                            break
                        }
                    }
                    if (items.isEmpty()) return@withTimeoutOrNull emptyList()
                    val sem = Semaphore(3)
                    coroutineScope {
                        items.map { item ->
                            async {
                                sem.withPermit {
                                    val mid = (item["mid"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
                                        ?: return@withPermit null
                                    val songId = (item["id"] as? JsonPrimitive)?.longOrNull
                                    val payload = fetchQqLyricPayload(mid, songId) ?: return@withPermit null
                                    val rawQrc = payload.wordTimedLyrics ?: return@withPermit null
                                    val parsed = CrossSourceWordTimingAligner.attachAuxiliaryLrc(
                                        WordTimedLyricsParser.parse(rawQrc, LyricWordTimingFormat.QRC),
                                        payload.translationLrc,
                                        payload.romanizationLrc,
                                    )
                                    if (parsed.isEmpty()) return@withPermit null
                                    val alignCheck = document?.let { CrossSourceWordTimingAligner.align(it, parsed, SOURCE_TAG_QRC) }
                                    val singerNames = (item["singer"] as? JsonArray)
                                        ?.mapNotNull { (it as? JsonObject)?.get("name")?.let { n -> (n as? JsonPrimitive)?.contentOrNull } }
                                        ?.joinToString(" / ").orEmpty()
                                    val intervalSec = (item["interval"] as? JsonPrimitive)?.longOrNull ?: 0L
                                    LyricMatchCandidate(
                                        id = "qrc:$mid",
                                        title = (item["title"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
                                            ?: (item["name"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
                                            ?: cleanTitle,
                                        artist = singerNames,
                                        durationMs = intervalSec * 1_000L,
                                        sourceLabel = "QQ QRC",
                                        platformSource = MusicSource.QQ,
                                        hasWords = parsed.any { it.words.isNotEmpty() },
                                        hasTranslation = !payload.translationLrc.isNullOrBlank(),
                                        hasRomanization = !payload.romanizationLrc.isNullOrBlank(),
                                        matchedLines = alignCheck?.matchedLines ?: parsed.size,
                                        eligibleLines = alignCheck?.eligibleLines ?: parsed.size,
                                        format = LyricWordTimingFormat.QRC,
                                        sourceTag = SOURCE_TAG_QRC,
                                        rawWordLyrics = rawQrc,
                                        translationLrc = payload.translationLrc,
                                        romanizationLrc = payload.romanizationLrc,
                                    )
                                }
                            }
                        }.awaitAll().filterNotNull()
                    }
                }.orEmpty()
            }
            val amllList = amllDeferred.await()
            val candidateOrder = compareByDescending<LyricMatchCandidate> {
                if (it.eligibleLines > 0) it.matchedLines.toFloat() / it.eligibleLines else 0f
            }.thenBy {
                if (song.durationMs > 0L && it.durationMs > 0L) abs(it.durationMs - song.durationMs) else Long.MAX_VALUE
            }
            val kugouList = kugouDeferred.await().sortedWith(candidateOrder)
            val qqList = qqDeferred.await().sortedWith(candidateOrder)
            deduplicateAndInterleaveMatchCandidates(
                cachedHit = cachedHitCandidate,
                amllCandidates = amllList,
                kugouCandidates = kugouList,
                qqCandidates = qqList,
            )
        }
    }

    private fun buildCandidateFromCached(
        song: Song,
        document: LyricDocument,
        cached: CachedEnrichment,
    ): LyricMatchCandidate? {
        val applied = applyCached(document, cached) ?: return null
        val q = LyricTimingQualityScorer.evaluate(applied)
        val (label, platform) = when (cached.format) {
            LyricWordTimingFormat.TTML -> "AMLL 音节" to null
            LyricWordTimingFormat.KRC -> "酷狗 KRC" to MusicSource.KUGOU
            LyricWordTimingFormat.QRC -> "QQ QRC" to MusicSource.QQ
            LyricWordTimingFormat.YRC -> "网易云 YRC" to MusicSource.NETEASE
        }
        return LyricMatchCandidate(
            id = "cached:${cached.format.name.lowercase()}:${song.stableKey}",
            title = song.title,
            artist = song.displayArtist,
            durationMs = song.durationMs,
            sourceLabel = label,
            platformSource = platform,
            hasWords = applied.lines.any { it.words.isNotEmpty() },
            hasTranslation = q.hasTranslation,
            hasRomanization = q.hasRomanization,
            hasBackingVocals = q.hasBackingVocals,
            hasDuetAgents = q.hasDuetAgents,
            matchedLines = applied.lines.count { !it.isBackground && it.words.isNotEmpty() },
            eligibleLines = applied.lines.count { !it.isBackground && it.text.isNotBlank() }.coerceAtLeast(1),
            format = cached.format,
            sourceTag = cached.sourceTag,
            rawWordLyrics = cached.rawWordLyrics,
            translationLrc = cached.translationLrc,
            romanizationLrc = cached.romanizationLrc,
        )
    }

    /** Persists a user-imported external TTML / LRC / KRC / QRC / YRC lyric file for [song]. */
    internal suspend fun importManualLyrics(
        song: Song,
        rawText: String,
        fileName: String? = null,
    ): String? {
        val parsed = withContext(Dispatchers.Default) {
            com.songguomusic.app.lyrics.LyricFileCodec.parseImportedLyrics(rawText, fileName)
        } ?: return null
        val format = parsed.format ?: LyricWordTimingFormat.TTML
        val label = "导入 ${parsed.formatBadge}"
        val candidate = LyricMatchCandidate(
            id = "imported:${song.stableKey}",
            title = song.title,
            artist = song.displayArtist,
            durationMs = song.durationMs,
            sourceLabel = label,
            platformSource = null,
            hasWords = parsed.document.lines.any { it.words.isNotEmpty() },
            hasTranslation = parsed.document.lines.any { !it.translation.isNullOrBlank() },
            hasRomanization = parsed.document.hasRomanization,
            format = format,
            sourceTag = SOURCE_TAG_IMPORTED,
            rawWordLyrics = parsed.rawText,
        )
        applyManualSelection(song, candidate.id, candidate)
        return label
    }

    /** Persists a per-song manual lyric selection (Auto, Original-Only, or a chosen KRC/QRC candidate). */
    private val manualDiskLock = Any()
    private val manualWriteMutexes = Array(16) { Mutex() }

    internal suspend fun applyManualSelection(song: Song, candidateId: String, candidate: LyricMatchCandidate? = null) {
        val songHash = songOverrideKey(song)
        val writeMutex = manualWriteMutexes[(songHash.hashCode() and Int.MAX_VALUE) % manualWriteMutexes.size]
        writeMutex.withLock {
            withContext(Dispatchers.IO) {
                val file = File(manualDir, "$songHash.txt")
                when (candidateId) {
                    LyricMatchCandidate.ID_AUTO -> {
                        synchronized(manualDiskLock) {
                            runCatching { file.delete() }
                            synchronized(manualLock) { recordManualOverrideLocked(songHash, null) }
                        }
                    }
                    LyricMatchCandidate.ID_ORIGINAL -> {
                        synchronized(manualDiskLock) {
                            runCatching {
                                if (!manualDir.exists()) manualDir.mkdirs()
                                file.writeText("ORIGINAL_ONLY", Charsets.UTF_8)
                            }
                            synchronized(manualLock) { recordManualOverrideLocked(songHash, ManualOverride.OriginalOnly) }
                        }
                    }
                    else -> {
                        val format = candidate?.format ?: return@withContext
                        val sourceTag = candidate.sourceTag ?: return@withContext
                        val raw = candidate.rawWordLyrics ?: return@withContext
                        val cached = CachedEnrichment(
                            format = format,
                            sourceTag = sourceTag,
                            rawWordLyrics = raw,
                            translationLrc = candidate.translationLrc,
                            romanizationLrc = candidate.romanizationLrc,
                        )
                        val pinned = ManualOverride.Pinned(candidate.sourceLabel, cached)
                        val content = buildString {
                            append(format.name).append('|').append(sourceTag).append('|').append(candidate.sourceLabel).append('\n')
                            append(raw)
                            if (!candidate.translationLrc.isNullOrBlank() || !candidate.romanizationLrc.isNullOrBlank()) {
                                append(CACHE_SECTION_SEPARATOR).append(candidate.translationLrc.orEmpty())
                                append(CACHE_SECTION_SEPARATOR).append(candidate.romanizationLrc.orEmpty())
                            }
                        }
                        synchronized(manualDiskLock) {
                            runCatching {
                                if (!manualDir.exists()) manualDir.mkdirs()
                                val temp = File(manualDir, "$songHash.tmp")
                                temp.writeText(content, Charsets.UTF_8)
                                if (!temp.renameTo(file)) {
                                    temp.copyTo(file, overwrite = true)
                                    temp.delete()
                                }
                            }
                            synchronized(manualLock) { recordManualOverrideLocked(songHash, pinned) }
                        }
                    }
                }
            }
        }
        _overrideRevision.update { it + 1L }
    }

    private fun readManualOverride(song: Song): ManualOverride? {
        val key = songOverrideKey(song)
        synchronized(manualLock) {
            if (key in manualLoaded) return manualMemory[key]
        }
        synchronized(manualDiskLock) {
            val parsed = runCatching {
                val file = File(manualDir, "$key.txt")
                if (!file.isFile || file.length() !in 4L..MAX_CACHE_FILE_BYTES) return@runCatching null
                val text = file.readText(Charsets.UTF_8)
                if (text.trim() == "ORIGINAL_ONLY") return@runCatching ManualOverride.OriginalOnly
                val nl = text.indexOf('\n')
                if (nl <= 0) return@runCatching null
                val header = text.substring(0, nl).split('|')
                if (header.size < 3) return@runCatching null
                val format = LyricWordTimingFormat.entries.firstOrNull { it.name == header[0] } ?: return@runCatching null
                val sections = text.substring(nl + 1).split(CACHE_SECTION_SEPARATOR)
                val raw = sections.getOrNull(0)?.takeIf(String::isNotBlank) ?: return@runCatching null
                val trans = sections.getOrNull(1)?.takeIf(String::isNotBlank)
                val roma = sections.getOrNull(2)?.takeIf(String::isNotBlank)
                ManualOverride.Pinned(header[2], CachedEnrichment(format, header[1], raw, trans, roma))
            }.getOrNull()
            synchronized(manualLock) {
                if (key in manualLoaded) return manualMemory[key]
                recordManualOverrideLocked(key, parsed)
                return parsed
            }
        }
    }

    private fun recordManualOverrideLocked(key: String, override: ManualOverride?) {
        if (override != null) {
            manualMemory[key] = override
            while (manualMemory.size > MAX_MANUAL_MEMORY_ENTRIES) {
                val oldest = manualMemory.entries.iterator().next().key
                manualMemory.remove(oldest)
                manualLoaded.remove(oldest)
            }
        } else {
            manualMemory.remove(key)
        }
        manualLoaded.remove(key)
        manualLoaded.add(key)
        while (manualLoaded.size > MAX_MANUAL_LOADED_ENTRIES) {
            val oldest = manualLoaded.iterator().next()
            manualLoaded.remove(oldest)
            manualMemory.remove(oldest)
        }
    }

    private fun recordSessionMiss(key: String) {
        val now = System.currentTimeMillis()
        sessionMisses[key] = now
        if (sessionMisses.size > MAX_SESSION_MISSES) {
            val cutoff = now - MISS_COOLDOWN_MS
            sessionMisses.entries.removeIf { it.value < cutoff }
            if (sessionMisses.size > MAX_SESSION_MISSES) {
                val overflow = (sessionMisses.size - MAX_SESSION_MISSES / 2).coerceAtLeast(0)
                if (overflow > 0) {
                    sessionMisses.entries.sortedBy { it.value }
                        .take(overflow)
                        .forEach { sessionMisses.remove(it.key) }
                }
            }
        }
    }

    private fun songOverrideKey(song: Song): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(song.stableKey.toByteArray(Charsets.UTF_8))
        return digest.digest().joinToString("") { "%02x".format(it) }.take(28)
    }

    private suspend fun executeJson(request: Request): JsonObject? = try {
        client.newCall(request).readCancellable { response ->
            if (!response.isSuccessful) return@readCancellable null
            val body = response.body.string().takeIf(String::isNotBlank) ?: return@readCancellable null
            runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun rememberHit(key: String, entry: CachedEnrichment) = synchronized(memoryHits) {
        memoryHits[key] = entry
        while (memoryHits.size > MAX_MEMORY_ENTRIES) {
            val oldest = memoryHits.entries.iterator().next().key
            memoryHits.remove(oldest)
        }
    }

    private fun readDiskCache(key: String): CachedEnrichment? = runCatching {
        val file = File(cacheDir, "$key.txt")
        if (!file.isFile || file.length() !in 8L..MAX_CACHE_FILE_BYTES) return@runCatching null
        if (System.currentTimeMillis() - file.lastModified() > DISK_TTL_MS) {
            file.delete()
            return@runCatching null
        }
        val text = file.readText(Charsets.UTF_8)
        val firstNewline = text.indexOf('\n')
        if (firstNewline <= 0) return@runCatching null
        val header = text.substring(0, firstNewline).split('|')
        if (header.size < 2) return@runCatching null
        val format = LyricWordTimingFormat.entries.firstOrNull { it.name == header[0] } ?: return@runCatching null
        val body = text.substring(firstNewline + 1)
        if (body.isBlank()) return@runCatching null
        val sections = body.split(CACHE_SECTION_SEPARATOR)
        val raw = sections.getOrNull(0)?.takeIf(String::isNotBlank) ?: return@runCatching null
        val trans = sections.getOrNull(1)?.takeIf(String::isNotBlank)
        val roma = sections.getOrNull(2)?.takeIf(String::isNotBlank)
        CachedEnrichment(format, header[1], raw, trans, roma)
    }.getOrNull()

    private fun writeDiskCache(key: String, entry: CachedEnrichment) {
        runCatching {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val target = File(cacheDir, "$key.txt")
            val temp = File(cacheDir, "$key.tmp")
            val content = buildString {
                append(entry.format.name).append('|').append(entry.sourceTag).append('\n')
                append(entry.rawWordLyrics)
                if (!entry.translationLrc.isNullOrBlank() || !entry.romanizationLrc.isNullOrBlank()) {
                    append(CACHE_SECTION_SEPARATOR).append(entry.translationLrc.orEmpty())
                    append(CACHE_SECTION_SEPARATOR).append(entry.romanizationLrc.orEmpty())
                }
            }
            temp.writeText(content, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            pruneDiskCacheIfNeeded()
        }
    }

    private fun pruneDiskCacheIfNeeded() {
        val files = cacheDir.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") } ?: return
        if (files.size <= MAX_DISK_ENTRIES) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_DISK_ENTRIES).forEach { it.delete() }
    }

    private fun enrichmentKey(song: Song, document: LyricDocument): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("v2-amll:".toByteArray(Charsets.UTF_8))
        digest.update(song.stableKey.toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update(song.durationMs.toString().toByteArray(Charsets.UTF_8))
        digest.update(0)
        // Tie cache to the document's line count + first/mid/last line signatures so edits invalidate cleanly.
        val lines = document.lines
        digest.update(lines.size.toString().toByteArray(Charsets.UTF_8))
        if (lines.isNotEmpty()) {
            for (idx in listOf(0, lines.size / 2, lines.lastIndex).distinct()) {
                val l = lines[idx]
                digest.update("${l.timeMs}:${l.text}".toByteArray(Charsets.UTF_8))
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun cleanQuerySegment(raw: String): String = raw
        .replace(LINE_BREAKS_REGEX, " ")
        .replace(WHITESPACE_REGEX, " ")
        .trim()

    private fun stripBracketedSuffix(title: String): String = title
        .replace(BRACKETED_SUFFIX_REGEX, "")
        .trim()

    private companion object {
        const val TAG = "SongCrossLyrics"
        val LINE_BREAKS_REGEX = Regex("""[\r\n\t]+""")
        val WHITESPACE_REGEX = Regex("""\s+""")
        val SEARCH_PUNCT_TO_SPACE = Regex("""[、，,。·・/／\-–—:：]+""")
        val BRACKETED_SUFFIX_REGEX = Regex("""\s*[\(（\[【][^\)）\]】]*[\)）\]】]\s*$""")
        const val MAX_MANUAL_MEMORY_ENTRIES = 64
        const val MAX_MANUAL_LOADED_ENTRIES = 256
        const val MAX_SESSION_MISSES = 256
        const val CACHE_DIR_NAME = "cross-source-word-lyrics-v1"
        const val MANUAL_DIR_NAME = "manual"
        const val CACHE_SECTION_SEPARATOR = "\n\u001E---SONG-AUX-V2---\u001E\n"
        const val KUGOU_LYRIC_HOST = "https://lyrics.kugou.com"
        const val QQ_MUSICU_URL = "https://u.y.qq.com/cgi-bin/musicu.fcg"
        const val SOURCE_TAG_KRC = "cross_source_krc"
        const val SOURCE_TAG_QRC = "cross_source_qrc"
        const val SOURCE_TAG_IMPORTED = "imported_manual"
        const val MAX_DURATION_DIFF_MS = 15_000L
        const val MAX_KUGOU_CANDIDATES = 4
        const val MAX_QQ_CANDIDATES = 3
        const val EARLY_ACCEPT_COVERAGE = 0.85f
        const val KUGOU_LOOKUP_TIMEOUT_MS = 4_500L
        const val QQ_LOOKUP_TIMEOUT_MS = 4_000L
        const val AMLL_LOOKUP_TIMEOUT_MS = 4_500L
        const val AMLL_SEARCH_TIMEOUT_MS = 5_500L
        const val AMLL_INDEX_TIMEOUT_MS = 15_000L
        const val AMLL_INDEX_TTL_MS = 24L * 3600_000L
        const val AMLL_INDEX_FAIL_COOLDOWN_MS = 10L * 60_000L
        const val AMLL_INDEX_MAX_BYTES = 16L * 1024L * 1024L
        const val AMLL_INDEX_FILE_NAME = "amll-raw-index-v1.jsonl"
        val AMLL_NOT_FOUND_SENTINEL = String(charArrayOf('\u0000'))
        const val MISS_COOLDOWN_MS = 5 * 60_000L
        const val DISK_TTL_MS = 30L * 24 * 3600_000L
        const val MAX_MEMORY_ENTRIES = 64
        const val MAX_DISK_ENTRIES = 240
        const val MAX_CACHE_FILE_BYTES = 512L * 1024L
        const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

/**
 * Eliminates duplicate lyric payloads, interleaves Kugou/QQ so users immediately see
 * diverse platforms on screen 1, and caps near-identical display cards per platform.
 */
internal fun deduplicateAndInterleaveMatchCandidates(
    cachedHit: LyricMatchCandidate?,
    amllCandidates: List<LyricMatchCandidate>,
    kugouCandidates: List<LyricMatchCandidate>,
    qqCandidates: List<LyricMatchCandidate>,
): List<LyricMatchCandidate> {
    val seenPayload = HashSet<String>()
    val displayCounts = HashMap<String, Int>()
    val out = ArrayList<LyricMatchCandidate>(amllCandidates.size + kugouCandidates.size + qqCandidates.size + 1)

    fun tryAdd(cand: LyricMatchCandidate): Boolean {
        val raw = cand.rawWordLyrics?.trim().orEmpty()
        val fmt = cand.format?.name ?: cand.sourceTag.orEmpty()
        val payloadKey = "$fmt:${raw.hashCode()}:${raw.length}"
        if (!seenPayload.add(payloadKey)) return false
        val displayKey = buildString {
            append(fmt).append('|')
            append(cand.title.trim().lowercase()).append('|')
            append(cand.artist.trim().lowercase()).append('|')
            append(cand.durationMs / 2_000L).append('|')
            append(cand.hasWords).append(cand.hasTranslation).append(cand.hasRomanization)
        }
        val count = displayCounts[displayKey] ?: 0
        if (count >= 2) return false
        displayCounts[displayKey] = count + 1
        out.add(cand)
        return true
    }

    if (cachedHit != null) tryAdd(cachedHit)
    for (c in amllCandidates) tryAdd(c)
    val maxCross = maxOf(kugouCandidates.size, qqCandidates.size)
    for (i in 0 until maxCross) {
        kugouCandidates.getOrNull(i)?.let(::tryAdd)
        qqCandidates.getOrNull(i)?.let(::tryAdd)
    }
    return out
}
