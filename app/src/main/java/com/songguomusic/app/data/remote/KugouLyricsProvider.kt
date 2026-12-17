package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.Locale
import java.util.zip.InflaterInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** 酷狗官方 KRC：hash 搜索歌词候选，再由 id/accesskey 下载并解析原词和内嵌翻译。 */
@Singleton
class KugouLyricsProvider @Inject constructor(
    private val client: OkHttpClient,
    private val json: Json,
) : PlatformLyricsProvider {
    override val source = MusicSource.KUGOU

    override suspend fun fetch(song: Song): PlatformLyricsPayload? = withContext(Dispatchers.IO) {
        if (song.source != source) return@withContext null
        val hashes = kugouLyricsHashes(song)
        if (hashes.isEmpty()) return@withContext null
        // Old queue/session rows may predate platformData persistence. Try the explicit
        // MixSongID first, then the numeric Song id, and finally hash-only lookup. The
        // last fallback is important because a generated stable id is not a Kugou id.
        val albumAudioIds = listOf(
            song.platformData["album_audio_id"]?.trim()?.takeIf(String::isNotBlank),
            song.id.takeIf { it > 0L }?.toString(),
            null,
        ).distinct()
        hashes.firstNotNullOfOrNull { hash ->
            lookup(MOBILE_LYRIC_HOST, song, hash, albumAudioIds.first(), mobile = true)
                ?: LYRIC_HOSTS.firstNotNullOfOrNull { host ->
                    albumAudioIds.firstNotNullOfOrNull { albumAudioId ->
                        lookup(host, song, hash, albumAudioId, mobile = false)
                    }
                }
        }
    }

    private suspend fun lookup(host: String, song: Song, hash: String, albumAudioId: String?, mobile: Boolean): PlatformLyricsPayload? {
        val candidates = executeJson(kugouLyricsSearchUrl(host, song, hash, albumAudioId, mobile).toString())
            ?.array("candidates").orEmpty().mapNotNull { it as? JsonObject }
            .sortedWith(kugouCandidateComparator(song.durationMs)).take(MAX_DOWNLOAD_CANDIDATES)
        var plainFallback: PlatformLyricsPayload? = null
        for (candidate in candidates) {
            val content = downloadContent(host, candidate, "krc", mobile) ?: continue
            val payload = decodeKugouKrcPayload(content, json) ?: decodeKugouLrcPayload(content) ?: continue
            if (!isUsableTimedLyrics(payload.originalLrc)) continue
            if (payload.wordTimedLyrics != null) return payload
            if (plainFallback == null) plainFallback = payload
        }
        return plainFallback ?: candidates.firstNotNullOfOrNull { candidate ->
            downloadContent(host, candidate, "lrc", mobile)?.let(::decodeKugouLrcPayload)
                ?.takeIf { isUsableTimedLyrics(it.originalLrc) }
        }
    }

    private suspend fun downloadContent(host: String, candidate: JsonObject, format: String, mobile: Boolean): String? {
        val id = candidate.string("id") ?: candidate.string("download_id") ?: return null
        val accessKey = candidate.string("accesskey") ?: return null
        val downloadUrl = "$host/download".toHttpUrl().newBuilder()
            .addQueryParameter("ver", "1")
            .addQueryParameter("client", if (mobile) "android" else "pc")
            .addQueryParameter("id", id)
            .addQueryParameter("accesskey", accessKey)
            .addQueryParameter("fmt", format)
            .addQueryParameter("charset", "utf8")
            .build()
        return executeJson(downloadUrl.toString())?.string("content")
    }

    private suspend fun executeJson(url: String): JsonObject? = readAttemptOrNull {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Referer", "https://www.kugou.com/")
            .get()
            .build()
        client.newCall(request).readCancellable { response ->
            if (!response.isSuccessful) return@readCancellable null
            response.body?.string()?.let(json::parseToJsonElement) as? JsonObject
        }
    }

    private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray
    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull ?: (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

    private companion object {
        const val MOBILE_LYRIC_HOST = "https://lyrics.kugou.com"
        val LYRIC_HOSTS = listOf("https://krcs.kugou.com", "https://lyrics.kugou.com")
        const val MAX_DOWNLOAD_CANDIDATES = 6
        const val WEB_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    }
}

internal fun kugouLyricsHashes(song: Song): List<String> = sequenceOf(
    song.remoteId,
    song.platformData["hash"],
    song.platformData["file_hash"],
    song.platformData["hq_hash"],
    song.platformData["sq_hash"],
    song.platformData["res_hash"],
    song.platformData["ogg_320_hash"],
    song.platformData["ogg_128_hash"],
).mapNotNull { it?.trim()?.takeIf(String::isNotBlank) }
    .filter { it.length == 32 && it.all(Char::isLetterOrDigit) }
    .distinctBy(String::uppercase)
    .toList()

internal fun kugouCandidateComparator(songDurationMs: Long): Comparator<JsonObject> =
    compareBy<JsonObject> { candidate ->
        if (songDurationMs <= 0L) return@compareBy 0L
        val durPrim = candidate["duration"] as? JsonPrimitive
        val raw = durPrim?.longOrNull ?: durPrim?.contentOrNull?.toLongOrNull() ?: return@compareBy Long.MAX_VALUE
        val durationMs = if (raw in 1..9_999) raw * 1_000L else raw
        kotlin.math.abs(durationMs - songDurationMs)
    }.thenByDescending { !(it["language"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank() }
        .thenByDescending { (it["product_from"] as? JsonPrimitive)?.contentOrNull?.contains("官方") == true }
        .thenByDescending {
            val scorePrim = it["score"] as? JsonPrimitive
            scorePrim?.longOrNull ?: scorePrim?.contentOrNull?.toLongOrNull() ?: 0L
        }

internal fun kugouLyricsSearchUrl(
    host: String,
    song: Song,
    hash: String,
    albumAudioId: String?,
    mobile: Boolean = false,
) = "$host/search".toHttpUrl().newBuilder()
    .addQueryParameter("ver", "1")
    .addQueryParameter("man", "yes")
    .addQueryParameter("client", if (mobile) "mobi" else "pc")
    .addQueryParameter("keyword", "")
    .addQueryParameter("duration", if (mobile) "" else (song.durationMs / 1_000L).coerceAtLeast(0L).toString())
    .addQueryParameter("hash", hash)
    .apply { if (mobile || albumAudioId != null) addQueryParameter("album_audio_id", albumAudioId.orEmpty()) }
    .build()

internal fun decodeKugouLrcPayload(encodedContent: String): PlatformLyricsPayload? = runCatching {
    val raw = encodedContent.trim()
    if (raw.isBlank()) return@runCatching null
    val decoded = runCatching { String(Base64.getDecoder().decode(raw), Charsets.UTF_8) }.getOrNull()
    val lyric = sequenceOf(decoded, raw)
        .filterNotNull()
        .map { it.removePrefix("\uFEFF").trim() }
        .firstOrNull { KUGOU_STANDARD_LRC.containsMatchIn(it) }
        ?: return@runCatching null
    PlatformLyricsPayload(lyric)
}.getOrNull()

private data class KugouTimedLine(val timeMs: Long, val text: String)

/** 纯函数便于用固定 fixture 验证 KRC 解密、Unicode 和翻译结构。 */
internal fun decodeKugouKrcPayload(encodedContent: String, json: Json): PlatformLyricsPayload? = runCatching {
    val raw = encodedContent.removePrefix("\uFEFF").trim()
    if (raw.startsWith('[')) return@runCatching parseKugouKrcText(raw, json)
    val encrypted = Base64.getDecoder().decode(raw.filterNot(Char::isWhitespace))
    if (encrypted.size <= KRC_HEADER.size || !encrypted.copyOfRange(0, KRC_HEADER.size).contentEquals(KRC_HEADER)) {
        return@runCatching parseKugouKrcText(String(encrypted, Charsets.UTF_8).removePrefix("\uFEFF"), json)
    }
    val decoded = encrypted.copyOf()
    for (index in KRC_HEADER.size until decoded.size) {
        decoded[index] = (decoded[index].toInt() xor KRC_XOR_KEY[(index - KRC_HEADER.size) % KRC_XOR_KEY.size].toInt()).toByte()
    }
    val krcBytes = InflaterInputStream(
        ByteArrayInputStream(decoded, KRC_HEADER.size, decoded.size - KRC_HEADER.size),
    ).use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8_192)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            if (total > 1_048_576) return@runCatching null
            out.write(buf, 0, read)
        }
        out.toByteArray()
    }
    val krcText = String(krcBytes, Charsets.UTF_8).removePrefix("\uFEFF")
    parseKugouKrcText(krcText, json)
}.getOrNull()

internal fun parseKugouKrcText(krcText: String, json: Json): PlatformLyricsPayload? {
    val timedLines = mutableListOf<KugouTimedLine>()
    val metadata = mutableListOf<String>()
    var languagePayload: String? = null

    krcText.lineSequence().forEach { raw ->
        val line = raw.trim()
        if (line.isEmpty()) return@forEach
        val timed = KRC_TIMED_LINE.matchEntire(line)
        if (timed != null) {
            val timeMs = timed.groupValues[1].toLongOrNull() ?: return@forEach
            val text = timed.groupValues[3].replace(KRC_WORD_TIMING, "").trim()
            timedLines += KugouTimedLine(timeMs, text)
            return@forEach
        }
        val language = KRC_LANGUAGE.matchEntire(line)
        if (language != null) {
            languagePayload = language.groupValues[1]
        } else if (KRC_METADATA.matches(line)) {
            metadata += line
        }
    }
    if (timedLines.none { it.text.isNotEmpty() }) return null

    val originalLrc = buildString {
        metadata.forEach { appendLine(it) }
        timedLines.forEach { line -> appendLine("${lrcTimestamp(line.timeMs)}${line.text}") }
    }.trimEnd()

    val languages = languagePayload?.let { parseKugouLanguages(it, json) }
    fun auxiliary(type: Int): String? {
        val track = languages?.firstOrNull { (it["type"] as? JsonPrimitive)?.intOrNull == type } ?: return null
        val rows = track["lyricContent"] as? JsonArray ?: return null
        // The pronunciation track may omit silent rows. Never zip misaligned rows by truncating.
        val selected = if (type == 0 && rows.size != timedLines.size) timedLines.filter { it.text.isNotBlank() } else timedLines
        if (rows.size != selected.size) return null
        return buildString {
            selected.forEachIndexed { index, line ->
                val parts = rows[index] as? JsonArray ?: return@forEachIndexed
                val value = parts.joinToString("") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }.trim()
                value.takeIf { it.isNotBlank() && it != "//" && line.text.isNotBlank() }?.let {
                    appendLine("${lrcTimestamp(line.timeMs)}$it")
                }
            }
        }.trim().takeIf(String::isNotBlank)
    }
    val format = LyricWordTimingFormat.KRC
    val words = krcText.takeIf { WordTimedLyricsParser.containsWordTimings(it, format) }
    return PlatformLyricsPayload(originalLrc, auxiliary(1), words, format.takeIf { words != null }, auxiliary(0))
}

private fun parseKugouLanguages(encoded: String, json: Json): List<JsonObject>? = runCatching {
    val decoded = String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
    val root = json.parseToJsonElement(decoded) as? JsonObject ?: return@runCatching null
    val content = root["content"] as? JsonArray ?: return@runCatching null
    content.mapNotNull { it as? JsonObject }
}.getOrNull()

private fun lrcTimestamp(timeMs: Long): String {
    val minutes = timeMs / 60_000L
    val seconds = (timeMs % 60_000L) / 1_000L
    val milliseconds = timeMs % 1_000L
    return String.format(Locale.ROOT, "[%02d:%02d.%03d]", minutes, seconds, milliseconds)
}

private val KRC_HEADER = byteArrayOf('k'.code.toByte(), 'r'.code.toByte(), 'c'.code.toByte(), '1'.code.toByte())
private val KRC_XOR_KEY = byteArrayOf(
    0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47,
    0x51, 0x36, 0x31, 0x2d, 0xce.toByte(), 0xd2.toByte(), 0x6e, 0x69,
)
private val KRC_TIMED_LINE = Regex("""^\[(\d+),(\d+)](.*)$""")
private val KRC_WORD_TIMING = Regex("""<\d+,\d+,\d+>""")
private val KRC_LANGUAGE = Regex("""^\[language:(.+)]$""")
private val KRC_METADATA = Regex("""^\[(ti|ar|al|by|offset):.*]$""", RegexOption.IGNORE_CASE)
private val KUGOU_STANDARD_LRC = Regex("""(?m)^\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?]""")
