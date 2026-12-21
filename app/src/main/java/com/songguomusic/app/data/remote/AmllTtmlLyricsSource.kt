package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.repository.displayLyrics
import com.songguomusic.app.lyrics.CrossSourceWordTimingAligner
import com.songguomusic.app.lyrics.LrcParser
import com.songguomusic.app.lyrics.TtmlLyricsParser
import com.songguomusic.app.util.ZhConv
import java.io.BufferedReader
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs

/** Parsed metadata entry from `amll-dev/amll-ttml-db/metadata/raw-lyrics-index.jsonl`. */
internal data class AmllIndexEntry(
    val rawLyricFile: String,
    val musicNames: List<String>,
    val artists: List<String>,
    val ncmIds: List<String> = emptyList(),
    val qqIds: List<String> = emptyList(),
    val spotifyIds: List<String> = emptyList(),
    val durationMs: Long? = null,
) {
    val relativePath: String get() = "raw-lyrics/$rawLyricFile"
}

internal data class AmllIndexMatch(
    val entry: AmllIndexEntry,
    val score: Float,
)

/**
 * Anonymous, zero-credential access to curated syllable-level TTML lyrics in the open-source
 * `amll-dev/amll-ttml-db` catalog (`ncm-lyrics/`, `qq-lyrics/`, `spotify-lyrics/`, plus
 * `metadata/raw-lyrics-index.jsonl` -> `raw-lyrics/` fuzzy cross-platform matching).
 *
 * Uses direct platform track IDs for 1-request exact lookups, falls back to the cached
 * metadata index for Kugou/Qishui/Bodian/Local/re-ID'd tracks and manual searches, with fast
 * CDN mirrors and safe XML parsing via [TtmlLyricsParser]. Never sends user credentials.
 */
internal object AmllTtmlLyricsSource {
    const val SOURCE_TAG_AMLL_TTML = "cross_source_amll_ttml"
    const val INDEX_RELATIVE_PATH = "metadata/raw-lyrics-index.jsonl"

    private val SAFE_ID = Regex("""^[A-Za-z0-9_-]{1,64}$""")
    private val SAFE_RAW_FILE = Regex("""^[A-Za-z0-9._-]{1,128}\.ttml$""")
    private val NUMERIC_ID = Regex("""^\d{1,20}$""")
    private val STRIP_NON_INK = Regex("""[\p{P}\p{S}\p{Z}\s\u200B-\u200D\uFEFF]+""")
    private val TITLE_NOISE_BRACKETS = Regex(
        """\s*[\(\[（【](?:feat\.?|ft\.?|remaster(?:ed)?|deluxe|bonus|explicit|clean|album\s*version|single\s*version|original|radio\s*edit|mono|stereo|hd|hq|mv|ost|tv\s*size|ver\.?|version|版|纯享|高音质|\d{4}\s*remaster)[^\)\]）】]*[\)\]）】]""",
        RegexOption.IGNORE_CASE,
    )
    private val TITLE_NOISE_DASH = Regex(
        """\s*[-–—]\s*(?:\d{4}\s*)?(?:remaster(?:ed)?|radio\s*edit|album\s*version|single\s*version|mono|stereo|deluxe|bonus\s*track).*$""",
        RegexOption.IGNORE_CASE,
    )
    private val TITLE_FEAT_TRAILING = Regex("""\s+(?:feat\.?|ft\.?)\s+.*$""", RegexOption.IGNORE_CASE)
    private val VERSION_LIVE_REGEX = Regex("""(?:\blive\b|现场|演唱会|concert|unplugged|mtv\s*unplugged)""", RegexOption.IGNORE_CASE)
    private val VERSION_REMIX_REGEX = Regex("""(?:\bremix\b|\bdj\b|电音|舞曲|mashup|bootleg|club\s*mix)""", RegexOption.IGNORE_CASE)
    private val VERSION_INST_REGEX = Regex("""(?:\binstrumental\b|\bkaraoke\b|伴奏|纯音乐|off\s*vocal)""", RegexOption.IGNORE_CASE)
    private val ARTIST_SPLIT_REGEX = Regex("""\s*(?:/|、|,|，|&|×|x\s+|\bfeat\.?\b|\bft\.?\b)\s*""", RegexOption.IGNORE_CASE)
    private val MM_SS_DURATION = Regex("""^(\d{1,3}):(\d{1,2})(?:\.(\d{1,3}))?$""")
    private val INDEX_JSON = Json { ignoreUnknownKeys = true; isLenient = true }

    private val MIRROR_PREFIXES = listOf(
        "https://fastly.jsdelivr.net/gh/amll-dev/amll-ttml-db@main/",
        "https://cdn.jsdelivr.net/gh/amll-dev/amll-ttml-db@main/",
        "https://raw.githubusercontent.com/amll-dev/amll-ttml-db/main/",
    )

    /** Strips remaster/feat/edition noise for cleaner cross-platform & LRCLIB queries. */
    fun stripTitleNoise(rawTitle: String): String {
        val cleaned = rawTitle
            .replace(TITLE_NOISE_BRACKETS, "")
            .replace(TITLE_NOISE_DASH, "")
            .replace(TITLE_FEAT_TRAILING, "")
            .trim()
        return cleaned.ifBlank { rawTitle.trim() }
    }

    internal fun normalizeForMatch(raw: String): String =
        ZhConv.toSimple(raw).lowercase(Locale.ROOT).replace(STRIP_NON_INK, "")

    internal fun versionFlags(raw: String): Int {
        var flags = 0
        if (VERSION_LIVE_REGEX.containsMatchIn(raw)) flags = flags or 1
        if (VERSION_REMIX_REGEX.containsMatchIn(raw)) flags = flags or 2
        if (VERSION_INST_REGEX.containsMatchIn(raw)) flags = flags or 4
        return flags
    }

    /** Parses `metadata/raw-lyrics-index.jsonl` line-by-line safely without throwing on malformed rows. */
    fun parseAmllRawIndex(reader: BufferedReader, maxEntries: Int = 60_000): List<AmllIndexEntry> {
        val out = ArrayList<AmllIndexEntry>(1024)
        var line = reader.readLine()
        while (line != null && out.size < maxEntries) {
            if (line.isNotBlank() && line.firstOrNull { !it.isWhitespace() } == '{') {
                parseIndexLine(line)?.let(out::add)
            }
            line = reader.readLine()
        }
        return out
    }

    internal fun parseIndexLine(line: String): AmllIndexEntry? {
        val root = runCatching { INDEX_JSON.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return null
        val rawFile = (root["rawLyricFile"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { SAFE_RAW_FILE.matches(it) && ".." !in it }
            ?: return null
        val metaArray = root["metadata"] as? JsonArray ?: return null
        val names = ArrayList<String>(2)
        val artists = ArrayList<String>(2)
        val ncmIds = ArrayList<String>(1)
        val qqIds = ArrayList<String>(1)
        val spotifyIds = ArrayList<String>(1)
        var durationMs: Long? = null
        for (pairEl in metaArray) {
            val pair = pairEl as? JsonArray ?: continue
            if (pair.size < 2) continue
            val key = (pair[0] as? JsonPrimitive)?.contentOrNull ?: continue
            val values = (pair[1] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank) }
                ?: continue
            when (key) {
                "musicName" -> names.addAll(values)
                "artists" -> artists.addAll(values)
                "ncmMusicId" -> ncmIds.addAll(values.filter { NUMERIC_ID.matches(it) })
                "qqMusicId" -> qqIds.addAll(values.filter { SAFE_ID.matches(it) })
                "spotifyId" -> spotifyIds.addAll(values.filter { SAFE_ID.matches(it) })
                "duration" -> if (durationMs == null) durationMs = values.firstNotNullOfOrNull(::parseDurationMs)
            }
        }
        if (names.isEmpty() && ncmIds.isEmpty() && qqIds.isEmpty() && spotifyIds.isEmpty()) return null
        return AmllIndexEntry(
            rawLyricFile = rawFile,
            musicNames = names,
            artists = artists,
            ncmIds = ncmIds,
            qqIds = qqIds,
            spotifyIds = spotifyIds,
            durationMs = durationMs,
        )
    }

    private fun parseDurationMs(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        MM_SS_DURATION.matchEntire(trimmed)?.let { m ->
            val min = m.groupValues[1].toLongOrNull() ?: return null
            val sec = m.groupValues[2].toLongOrNull() ?: return null
            val frac = m.groupValues[3]
            val ms = when (frac.length) {
                0 -> 0L
                1 -> (frac.toLongOrNull() ?: 0L) * 100L
                2 -> (frac.toLongOrNull() ?: 0L) * 10L
                else -> frac.take(3).toLongOrNull() ?: 0L
            }
            return (min * 60_000L + sec * 1_000L + ms).takeIf { it in 1_000L..3_600_000L }
        }
        val num = trimmed.toDoubleOrNull() ?: return null
        if (!num.isFinite() || num <= 0.0) return null
        val ms = if (num < 10_000.0) (num * 1_000.0).toLong() else num.toLong()
        return ms.takeIf { it in 1_000L..3_600_000L }
    }

    /**
     * Fuzzy-searches [entries] by normalized title, artist overlap, version tags (live/remix/inst),
     * and track duration. Works uniformly across Kugou, Qishui, Bodian, Local, Spotify, NetEase, and QQ.
     */
    fun findAmllIndexMatches(
        entries: List<AmllIndexEntry>,
        title: String,
        artist: String,
        durationMs: Long,
        customQuery: String? = null,
        song: Song? = null,
        limit: Int = 5,
    ): List<AmllIndexMatch> {
        if (entries.isEmpty() || limit <= 0) return emptyList()
        val isCustom = !customQuery.isNullOrBlank()
        val queryRaw = customQuery?.trim()?.takeIf(String::isNotBlank) ?: title.trim()
        if (queryRaw.isBlank()) return emptyList()

        val normExact = normalizeForMatch(queryRaw)
        val normBase = normalizeForMatch(stripTitleNoise(queryRaw))
        if (normExact.isEmpty() && normBase.isEmpty()) return emptyList()
        val queryFlags = versionFlags(queryRaw)
        val queryArtists = if (isCustom) emptySet() else splitNormalizedArtists(artist)
        val queryBigrams = if (normBase.length >= 2) buildBigrams(normBase) else emptySet()

        val directNcm = song?.takeIf { it.source == MusicSource.NETEASE }?.remoteId?.trim()
            ?: song?.platformData?.get("ncmId")?.trim()
        val directQq = song?.takeIf { it.source == MusicSource.QQ }
            ?.let { it.platformData["songid"] ?: it.remoteId }?.trim()
        val directSpotify = song?.takeIf { it.source == MusicSource.SPOTIFY }?.remoteId?.trim()
            ?: song?.platformData?.get("spotifyId")?.trim()

        val minScore = if (isCustom) 0.45f else 0.72f
        val scored = ArrayList<AmllIndexMatch>(limit * 2)

        for (entry in entries) {
            // Instant exact ID hit inside index (e.g. cross-referenced IDs or raw-lyrics-only commits).
            val idHit = (!isCustom && (
                (directNcm != null && directNcm in entry.ncmIds) ||
                    (directQq != null && directQq in entry.qqIds) ||
                    (directSpotify != null && directSpotify in entry.spotifyIds)
                ))
            if (!idHit && !isCustom && durationMs > 0L && entry.durationMs != null &&
                abs(entry.durationMs - durationMs) > 15_000L
            ) {
                continue
            }

            var bestTitleScore = 0f
            var bestEntryNameRaw = ""
            for (name in entry.musicNames) {
                val enExact = normalizeForMatch(name)
                if (enExact.isEmpty()) continue
                val enBase = normalizeForMatch(stripTitleNoise(name))
                val s = when {
                    enExact == normExact -> 1.00f
                    enBase == normBase && normBase.isNotEmpty() -> 0.94f
                    normBase.length >= 3 && (enBase.contains(normBase) || normBase.contains(enBase)) -> {
                        val ratio = minOf(enBase.length, normBase.length).toFloat() /
                            maxOf(enBase.length, normBase.length).coerceAtLeast(1)
                        0.66f + 0.24f * ratio
                    }
                    isCustom && enExact.contains(normExact) -> 0.74f
                    queryBigrams.isNotEmpty() && enBase.length >= 2 -> {
                        val sim = bigramDice(queryBigrams, buildBigrams(enBase))
                        if (sim >= 0.55f) sim * 0.88f else 0f
                    }
                    else -> 0f
                }
                if (s > bestTitleScore) {
                    bestTitleScore = s
                    bestEntryNameRaw = name
                }
            }

            // Custom query can also match "artist title" or artist-only queries.
            if (isCustom && bestTitleScore < 0.70f && entry.artists.isNotEmpty()) {
                val combined = normalizeForMatch(entry.artists.joinToString(" ") + " " + entry.musicNames.joinToString(" "))
                val artistJoined = normalizeForMatch(entry.artists.joinToString(" "))
                val tokens = queryRaw.split(Regex("""\s+""")).map(::normalizeForMatch).filter { it.length >= 2 }
                if (tokens.size >= 2 && tokens.all { it in combined }) {
                    bestTitleScore = maxOf(bestTitleScore, 0.84f)
                } else if (normExact.length >= 2 && artistJoined.contains(normExact)) {
                    bestTitleScore = maxOf(bestTitleScore, 0.58f)
                }
            }

            var total = if (idHit) maxOf(bestTitleScore, 1.15f) else bestTitleScore
            if (total < minScore - 0.25f) continue

            if (!isCustom && queryArtists.isNotEmpty() && entry.artists.isNotEmpty()) {
                val entryArtists = entry.artists.flatMap(::splitNormalizedArtists).toSet()
                val matchedArtist = entryArtists.any { ea ->
                    queryArtists.any { qa -> ea == qa || (ea.length >= 2 && qa.length >= 2 && (ea in qa || qa in ea)) }
                }
                total += if (matchedArtist) 0.32f else -0.32f
            }

            if (!isCustom && bestEntryNameRaw.isNotEmpty()) {
                val entryFlags = versionFlags(bestEntryNameRaw)
                if (entryFlags != queryFlags) {
                    total -= 0.36f
                }
            }

            if (!isCustom && durationMs > 0L && entry.durationMs != null) {
                val diff = abs(entry.durationMs - durationMs)
                total += when {
                    diff <= 3_000L -> 0.16f
                    diff <= 8_000L -> 0.08f
                    else -> -0.06f
                }
            }

            if (total >= minScore) {
                scored.add(AmllIndexMatch(entry, total))
            }
        }
        return scored.sortedByDescending { it.score }.take(limit)
    }

    private fun splitNormalizedArtists(raw: String): Set<String> =
        raw.split(ARTIST_SPLIT_REGEX)
            .map(::normalizeForMatch)
            .filter(String::isNotEmpty)
            .toSet()

    private fun bigramDice(a: Set<Long>, b: Set<Long>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        var hit = 0
        for (k in a) if (k in b) hit++
        return (2f * hit) / (a.size + b.size)
    }

    /** Returns deterministic AMLL relative paths for direct platform-ID lookup (most specific first). */
    fun candidateRelativePaths(song: Song): List<String> = buildList {
        when (song.source) {
            MusicSource.NETEASE -> {
                val id = song.remoteId?.trim()?.takeIf { NUMERIC_ID.matches(it) }
                    ?: song.platformData["songid"]?.trim()?.takeIf { NUMERIC_ID.matches(it) }
                if (id != null) add("ncm-lyrics/$id.ttml")
            }
            MusicSource.QQ -> {
                val numeric = song.platformData["songid"]?.trim()?.takeIf { NUMERIC_ID.matches(it) }
                    ?: song.remoteId?.trim()?.takeIf { NUMERIC_ID.matches(it) }
                if (numeric != null) add("qq-lyrics/$numeric.ttml")
                val mid = (song.platformData["songmid"] ?: song.remoteId)?.trim()
                    ?.takeIf { SAFE_ID.matches(it) && it != numeric }
                if (mid != null) add("qq-lyrics/$mid.ttml")
            }
            MusicSource.SPOTIFY -> {
                val id = song.remoteId?.trim()?.takeIf { SAFE_ID.matches(it) }
                if (id != null) add("spotify-lyrics/$id.ttml")
            }
            else -> Unit
        }
        // Optional cross-referenced IDs present in platformData (e.g. MyGotify Spotify-backed tracks).
        song.platformData["spotifyId"]?.trim()?.takeIf { SAFE_ID.matches(it) }?.let { id ->
            val path = "spotify-lyrics/$id.ttml"
            if (path !in this) add(path)
        }
        song.platformData["ncmId"]?.trim()?.takeIf { NUMERIC_ID.matches(it) }?.let { id ->
            val path = "ncm-lyrics/$id.ttml"
            if (path !in this) add(path)
        }
    }

    fun mirrorUrlsFor(relativePath: String): List<String> = MIRROR_PREFIXES.map { it + relativePath }

    /**
     * Parses raw AMLL TTML and merges it cleanly with [primary]:
     * - First attempts strict line-by-line verification via [CrossSourceWordTimingAligner] to obtain
     *   exact median master shift (`globalShiftMs`).
     * - If line-by-line alignment fails solely due to community TTML line re-wrapping/splitting
     *   differences, falls back to whole-song normalized character bigram Jaccard verification
     *   (>= 0.50) so exact platform-ID AMLL files are never wrongly discarded.
     * - Preserves full TTML syllable precision, `x-bg` backing vocals, and `ttm:agent` duets while
     *   inheriting any primary translation/romanization missing from the TTML file.
     */
    fun verifyAndMerge(
        rawTtml: String,
        primary: LyricDocument?,
        sourceTag: String = SOURCE_TAG_AMLL_TTML,
        simplify: Boolean = true,
        allowUnverifiedDirect: Boolean = false,
    ): Pair<LyricDocument, Long>? {
        if (!TtmlLyricsParser.looksLikeXml(rawTtml)) return null
        val parsed = TtmlLyricsParser.parse(rawTtml)
            ?.displayLyrics(simplify = simplify, preserveEmptyCues = false, includeWords = true, durationMs = null)
            ?: return null
        val mainLines = parsed.lines.filter { !it.isBackground && it.text.isNotBlank() }
        if (mainLines.count { it.words.isNotEmpty() } < 3) return null

        val primarySung = primary?.lines.orEmpty()
            .filter { !it.isBackground && it.text.isNotBlank() && !LrcParser.isLyricCreditLine(it.text) }

        val shiftMs: Long
        if (primary != null && primarySung.isNotEmpty()) {
            val strippedPrimary = primary.copy(
                lines = primary.lines.map { l ->
                    l.copy(
                        words = emptyList(),
                        wordTimingsEstimated = false,
                        wordTimingsAligned = false,
                        wordTimingsVocalGuided = false,
                    )
                },
            )
            val verification = CrossSourceWordTimingAligner.align(strippedPrimary, mainLines, sourceTag)
            if (verification != null) {
                shiftMs = verification.globalShiftMs
            } else if (allowUnverifiedDirect || wholeSongTextSimilarity(primarySung, mainLines) >= 0.50f) {
                shiftMs = 0L
            } else {
                return null
            }
        } else {
            shiftMs = 0L
        }

        val primaryTransRows = primary?.lines.orEmpty()
            .filter { !it.isBackground && !it.translation.isNullOrBlank() }
        val primaryRomaRows = primary?.lines.orEmpty()
            .filter { !it.isBackground && !it.romanization.isNullOrBlank() }
        val usedTrans = BooleanArray(primaryTransRows.size)
        val usedRoma = BooleanArray(primaryRomaRows.size)

        fun matchAux(rows: List<LyricLine>, used: BooleanArray, targetMs: Long, extractor: (LyricLine) -> String?): String? {
            if (rows.isEmpty()) return null
            var bestIdx = -1
            var bestDiff = 1_200L
            for (i in rows.indices) {
                if (used[i]) continue
                val diff = abs(rows[i].timeMs - targetMs)
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestIdx = i
                }
            }
            if (bestIdx < 0) return null
            used[bestIdx] = true
            return extractor(rows[bestIdx])
        }

        val shiftedLines = parsed.lines.map { line ->
            val shiftedTime = (line.timeMs + shiftMs).coerceAtLeast(0L)
            val shiftedWords = if (shiftMs == 0L) line.words else {
                line.words.map { w -> w.copy(timeMs = (w.timeMs + shiftMs).coerceAtLeast(0L)) }
            }
            val trans = line.translation ?: if (!line.isBackground) {
                matchAux(primaryTransRows, usedTrans, shiftedTime) { it.translation }
            } else null
            val roma = line.romanization ?: if (!line.isBackground) {
                matchAux(primaryRomaRows, usedRoma, shiftedTime) { it.romanization }
            } else null
            line.copy(
                timeMs = shiftedTime,
                words = shiftedWords,
                translation = trans,
                romanization = roma,
            )
        }

        val mergedMeta = LinkedHashMap(parsed.metadata).apply {
            put("format", "ttml")
            put("word_timing_source", sourceTag)
            if (shiftedLines.any { !it.translation.isNullOrBlank() }) {
                putIfAbsent("translation_source", if (parsed.lines.any { !it.translation.isNullOrBlank() }) sourceTag else "primary")
            }
            if (shiftedLines.any { !it.romanization.isNullOrBlank() }) {
                putIfAbsent("romanization_source", if (parsed.lines.any { !it.romanization.isNullOrBlank() }) sourceTag else "primary")
            }
        }
        return LyricDocument(lines = shiftedLines, metadata = mergedMeta) to shiftMs
    }

    internal fun wholeSongTextSimilarity(primaryLines: List<LyricLine>, candidateLines: List<LyricLine>): Float {
        val a = normalizeCorpus(primaryLines)
        val b = normalizeCorpus(candidateLines)
        if (a.length < 6 || b.length < 6) return 0f
        val bgA = buildBigrams(a)
        val bgB = buildBigrams(b)
        if (bgA.isEmpty() || bgB.isEmpty()) return 0f
        var intersect = 0
        for (k in bgA) if (k in bgB) intersect++
        val union = bgA.size + bgB.size - intersect
        return if (union > 0) intersect.toFloat() / union.toFloat() else 0f
    }

    private fun normalizeCorpus(lines: List<LyricLine>): String {
        val sb = StringBuilder(lines.size * 16)
        for (line in lines) {
            val cleaned = ZhConv.toSimple(line.text)
                .lowercase(Locale.ROOT)
                .replace(STRIP_NON_INK, "")
            sb.append(cleaned)
        }
        return sb.toString()
    }

    private fun buildBigrams(s: String): HashSet<Long> {
        val set = HashSet<Long>(s.length)
        for (i in 0 until s.length - 1) {
            val key = (s[i].code.toLong() shl 16) or s[i + 1].code.toLong()
            set.add(key)
        }
        return set
    }
}
