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
import java.util.Locale
import kotlin.math.abs

/**
 * Anonymous, zero-credential access to curated syllable-level TTML lyrics in the open-source
 * `amll-dev/amll-ttml-db` catalog (`ncm-lyrics/`, `qq-lyrics/`, `spotify-lyrics/`).
 *
 * Uses direct platform track IDs for 1-request exact lookups with fast CDN mirrors and safe XML
 * parsing via [TtmlLyricsParser]. Never sends user credentials or private cookies.
 */
internal object AmllTtmlLyricsSource {
    const val SOURCE_TAG_AMLL_TTML = "cross_source_amll_ttml"

    private val SAFE_ID = Regex("""^[A-Za-z0-9_-]{1,64}$""")
    private val NUMERIC_ID = Regex("""^\d{1,20}$""")
    private val STRIP_NON_INK = Regex("""[\p{P}\p{S}\p{Z}\s\u200B-\u200D\uFEFF]+""")

    private val MIRROR_PREFIXES = listOf(
        "https://fastly.jsdelivr.net/gh/amll-dev/amll-ttml-db@main/",
        "https://cdn.jsdelivr.net/gh/amll-dev/amll-ttml-db@main/",
        "https://raw.githubusercontent.com/amll-dev/amll-ttml-db/main/",
    )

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
