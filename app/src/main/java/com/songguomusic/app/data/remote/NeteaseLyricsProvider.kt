package com.songguomusic.app.data.remote

import android.annotation.SuppressLint
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 同曲旧版公开 LRC 提供行时间，EAPI 及公开新版补充缺失字段与原生逐字。
 */
@Singleton
class NeteaseLyricsProvider @Inject constructor(
    private val api: MusicSourceApi,
    private val accountRepository: NeteaseAccountRepository,
    private val eapi: NeteaseLyricsEapiClient,
) : PlatformLyricsProvider {
    override val source = MusicSource.NETEASE

    override suspend fun fetch(song: Song): PlatformLyricsPayload? {
        if (song.source != source) return null
        val songId = song.remoteId?.toLongOrNull() ?: song.id
        if (songId <= 0L) return null
        val cookie = readAttemptOrNull { accountRepository.cookieOrNull() }

        return readNeteaseLyricSources(
            newest = { readAttemptOrNull { eapi.fetchNew(songId, cookie) } },
            publicNewest = { readAttemptOrNull { api.lyricV1(songId).toLyricFields() } },
            legacy = { readAttemptOrNull { eapi.fetchLegacy(songId, cookie) } },
            compatibility = { readAttemptOrNull { api.lyric(songId).toLyricFields() } },
        )
    }
}

internal data class NeteaseLyricFields(
    val lrc: String? = null,
    val tlyric: String? = null,
    val yrc: String? = null,
    val ytlrc: String? = null,
    val romalrc: String? = null,
    val yromalrc: String? = null,
) {
    fun lineLyrics(): String? = normalizeNeteaseLrc(lrc)?.takeIf(::isUsableTimedLyrics)
    fun hasPrimaryLyrics(): Boolean = sequenceOf(normalizeNeteaseLrc(lrc), yrc)
        .filterNotNull()
        .any(::isUsableTimedLyrics)
    fun hasTranslatedLyrics(): Boolean = sequenceOf(tlyric, ytlrc).filterNotNull().any(::isUsableTimedLyrics)
    fun wordLyrics(): String? = yrc?.takeIf(::isNeteaseWordLyrics)
}

internal suspend fun readNeteaseLyricSources(
    newest: suspend () -> NeteaseLyricFields?,
    publicNewest: suspend () -> NeteaseLyricFields?,
    legacy: suspend () -> NeteaseLyricFields?,
    compatibility: suspend () -> NeteaseLyricFields?,
): PlatformLyricsPayload? = coroutineScope {
    val compatibilityRead = async { compatibility() }
    val newestRead = async { newest() }
    val compatible = compatibilityRead.await()?.let { it.copy(lrc = referenceNeteaseLrc(it.lrc)) }
    val newestReply = newestRead.await()
    val referenceLrc = compatible?.lrc?.takeIf(::isUsableTimedLyrics)
    val newestLrc = newestReply?.lineLyrics()
    val publicReply = if (newestReply?.hasPrimaryLyrics() != true || (referenceLrc == null && newestLrc == null)) {
        publicNewest()
    } else null
    val replies = listOfNotNull(compatible, newestReply, publicReply)
    val lrc = referenceLrc ?: newestLrc ?: publicReply?.lineLyrics()
    val older = when {
        lrc == null || replies.none(NeteaseLyricFields::hasTranslatedLyrics) -> legacy()
        // If text and translation are ready, give legacy YRC lookup a reasonable 2s window.
        replies.none { it.wordLyrics() != null } -> withTimeoutOrNull(2_000L) { legacy() }
        else -> null
    }
    val merged = mergeNeteaseLyrics(*replies.toTypedArray(), older)
    val originalLrc = lrc ?: older?.lineLyrics()
    // A genuine provider LRC timeline takes precedence over an earlier YRC-derived timeline.
    if (originalLrc == null) merged else merged?.copy(originalLrc = originalLrc)
}

private fun referenceNeteaseLrc(value: String?): String? {
    if (value == null || value.none { it == '{' }) return value
    return value.lineSequence().filter { decodeNeteaseCreditLine(it) == null }.joinToString("\n")
}

private fun isNeteaseWordLyrics(raw: String): Boolean = isUsableTimedLyrics(raw) &&
    WordTimedLyricsParser.containsWordTimings(raw, LyricWordTimingFormat.YRC)

/** Field-level merge mirrors the reference implementation and preserves useful partial responses. */
internal fun mergeNeteaseLyrics(vararg sources: NeteaseLyricFields?): PlatformLyricsPayload? {
    val available = sources.filterNotNull()
    val primary = available.firstNotNullOfOrNull { fields ->
        val original = normalizeNeteaseLrc(fields.lrc)?.takeIf(::isUsableTimedLyrics)
            ?: fields.yrc?.let(::convertWordTimedLyricsToLrc)?.takeIf(::isUsableTimedLyrics)
        original?.let { fields to it }
    } ?: return null
    val translation = available.firstNotNullOfOrNull { fields ->
        fields.tlyric?.trim()?.takeIf(::isUsableTimedLyrics)
            ?: fields.ytlrc?.let(::convertWordTimedLyricsToLrc)?.takeIf(::isUsableTimedLyrics)
    }
    // An already fetched response for the same song may supply timings missing from the primary lyrics.
    val wordTimedLyrics = primary.first.wordLyrics()
        ?: available.firstNotNullOfOrNull(NeteaseLyricFields::wordLyrics)
    // Prefer the original line timeline. Newer replies sometimes contain only the
    // YRC companion, with [start,duration] instead of [minutes:seconds].
    val pronunciation = available.firstNotNullOfOrNull { it.romalrc?.trim()?.takeIf(::isUsableTimedLyrics) }
        ?: available.firstNotNullOfOrNull { it.yromalrc?.trim()?.takeIf(::isUsableTimedLyrics) }
    return PlatformLyricsPayload(
        primary.second,
        translation,
        wordTimedLyrics = wordTimedLyrics,
        wordTimingFormat = LyricWordTimingFormat.YRC.takeIf { wordTimedLyrics != null },
        romanizationLrc = pronunciation?.let(::convertWordTimedLyricsToLrc),
    )
}

/**
 * The current NetEase lyric/v1 response prepends credits as one JSON object per line instead of
 * ordinary LRC, for example `{\"t\":0,\"c\":[{\"tx\":\"作词: \"},{\"tx\":\"黄家驹\"}]}`.
 * Convert only that documented shape and leave every normal/malformed line untouched so the
 * shared LRC parser can retain composer, arranger and producer rows without knowing provider JSON.
 */
internal fun normalizeNeteaseLrc(value: String?): String? {
    if (value.isNullOrBlank()) return null
    return value.lineSequence()
        .map { raw -> decodeNeteaseCreditLine(raw) ?: raw.trimEnd() }
        .joinToString("\n")
        .trim()
        .takeIf(String::isNotBlank)
}

private fun decodeNeteaseCreditLine(raw: String): String? {
    val line = raw.trim()
    if (!line.startsWith('{') || !line.endsWith('}')) return null
    val root = runCatching { NeteaseCreditJson.parseToJsonElement(line) as? JsonObject }
        .getOrNull()
        ?: return null
    val timeMs = (root["t"] as? JsonPrimitive)?.longOrNull ?: return null
    val fragments = root["c"] as? JsonArray ?: return null
    val text = fragments.joinToString(separator = "") { fragment ->
        ((fragment as? JsonObject)?.get("tx") as? JsonPrimitive)
            ?.contentOrNull
            .orEmpty()
    }.trim().takeIf(String::isNotBlank) ?: return null
    return "${lrcTime(timeMs)}$text"
}

/** Converts Netease/Qishui `[lineStart,duration](wordStart,duration,0)text` into ordinary LRC. */
internal fun convertWordTimedLyricsToLrc(value: String): String {
    val converted = value.lineSequence().mapNotNull { raw ->
        val line = raw.trim()
        decodeNeteaseCreditLine(line)?.let { return@mapNotNull it }
        val timed = WORD_TIMED_LINE.matchEntire(line) ?: return@mapNotNull null
        val lineStart = timed.groupValues[1].toLongOrNull() ?: return@mapNotNull null
        val text = timed.groupValues[3]
            .replace(WORD_TIMING, "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .takeIf(String::isNotBlank)
            ?: return@mapNotNull null
        "${lrcTime(lineStart)}$text"
    }.toList()
    return if (converted.isNotEmpty()) converted.joinToString("\n") else value.trim()
}

private fun lrcTime(timeMs: Long): String {
    val safe = timeMs.coerceAtLeast(0L)
    val minutes = safe / 60_000L
    val seconds = (safe % 60_000L) / 1_000L
    val centiseconds = (safe % 1_000L) / 10L
    return "[%02d:%02d.%02d]".format(minutes, seconds, centiseconds)
}

private fun NeteaseLyricResponse.toLyricFields() = NeteaseLyricFields(
    lrc = lrc?.lyric,
    tlyric = tlyric?.lyric,
    yrc = yrc?.lyric,
    ytlrc = ytlrc?.lyric,
    romalrc = romalrc?.lyric,
    yromalrc = yromalrc?.lyric,
)

@Singleton
class NeteaseLyricsEapiClient @Inject constructor(
    private val client: OkHttpClient,
    private val json: Json,
) {
    private val deviceId = "songguo_lyrics_${UUID.randomUUID().toString().replace("-", "")}"

    internal suspend fun fetchNew(songId: Long, sessionCookie: String?): NeteaseLyricFields =
        request(
            path = "/api/song/lyric/v1",
            sessionCookie = sessionCookie,
            payload = buildJsonObject {
                put("id", songId)
                put("cp", false)
                put("tv", 0)
                put("lv", 0)
                put("rv", 0)
                put("kv", 0)
                put("yv", 0)
                put("ytv", 0)
                put("yrv", 0)
            },
        )

    internal suspend fun fetchLegacy(songId: Long, sessionCookie: String?): NeteaseLyricFields =
        request(
            path = "/api/song/lyric",
            sessionCookie = sessionCookie,
            payload = buildJsonObject {
                put("id", songId)
                put("tv", -1)
                put("lv", -1)
                put("rv", -1)
                put("kv", -1)
                put("yv", 0)
                put("ytv", 0)
                put("_nmclfl", 1)
            },
        )

    private suspend fun request(
        path: String,
        payload: JsonObject,
        sessionCookie: String?,
    ): NeteaseLyricFields = withContext(Dispatchers.IO) {
        val body = eapiPost(path, payload, sessionCookie)
        val root = json.parseToJsonElement(body) as? JsonObject
            ?: error("网易云歌词响应格式异常")
        val code = (root["code"] as? JsonPrimitive)?.longOrNull
        check(code == null || code == 200L) { "网易云歌词接口异常（$code）" }
        root.toLyricFields()
    }

    @SuppressLint("GetInstance") // Netease EAPI protocol requires its fixed AES/ECB envelope.
    private suspend fun eapiPost(path: String, payload: JsonObject, sessionCookie: String?): String {
        val now = System.currentTimeMillis()
        val session = parseCookie(sessionCookie.orEmpty())
        val header = linkedMapOf(
            "osver" to "Microsoft-Windows-10-Professional-build-19045-64bit",
            "deviceId" to deviceId,
            "os" to "pc",
            "appver" to "3.1.17.204416",
            "versioncode" to "140",
            "mobilename" to "",
            "buildver" to (now / 1_000L).toString(),
            "resolution" to "1920x1080",
            "__csrf" to session["__csrf"].orEmpty(),
            "channel" to "netease",
            "requestId" to "${now}_${(0..999).random().toString().padStart(4, '0')}",
        )
        session["MUSIC_U"]?.let { header["MUSIC_U"] = it }
        session["MUSIC_A"]?.let { header["MUSIC_A"] = it }
        val data = buildJsonObject {
            payload.forEach { (key, value) -> put(key, value) }
            put("e_r", false)
            put("header", JsonObject(header.mapValues { JsonPrimitive(it.value) }))
        }
        val text = json.encodeToString(JsonObject.serializer(), data)
        val message = "nobody${path}use${text}md5forencrypt"
        val digest = MessageDigest.getInstance("MD5")
            .digest(message.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val plain = "$path-36cd479b6b5-$text-36cd479b6b5-$digest"
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(EAPI_KEY.toByteArray(), "AES"))
        val params = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it.toInt() and 0xff) }
        val cookie = header.entries.joinToString("; ") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        val request = Request.Builder()
            .url("https://interface.music.163.com/eapi/${path.removePrefix("/api/")}")
            .header("User-Agent", "NeteaseMusic 9.0.90/5038 (iPhone; iOS 16.2; zh_CN)")
            .header("Cookie", cookie)
            .post(FormBody.Builder().add("params", params).build())
            .build()
        return client.newCall(request).readCancellable { response ->
            val responseBody = response.body?.string().orEmpty()
            if (!response.isSuccessful || responseBody.isBlank()) {
                error("网易云歌词接口异常（${response.code}）")
            }
            responseBody
        }
    }

    private fun JsonObject.toLyricFields() = NeteaseLyricFields(
        lrc = lyric("lrc"),
        tlyric = lyric("tlyric"),
        yrc = lyric("yrc"),
        ytlrc = lyric("ytlrc"),
        romalrc = lyric("romalrc"),
        yromalrc = lyric("yromalrc"),
    )

    private fun JsonObject.lyric(key: String): String? =
        ((this[key] as? JsonObject)?.get("lyric") as? JsonPrimitive)?.contentOrNull

    private fun parseCookie(cookie: String): Map<String, String> = buildMap {
        cookie.split(';').forEach { segment ->
            val index = segment.indexOf('=')
            if (index > 0) put(segment.substring(0, index).trim(), segment.substring(index + 1).trim())
        }
    }

    private companion object {
        const val EAPI_KEY = "e82ckenh8dichen8"
    }
}

private val WORD_TIMED_LINE = Regex("""^\[(\d+),(\d+)](.*)$""")
private val WORD_TIMING = Regex("""[<(]\d+,\d+,\d+[>)]""")
private val NeteaseCreditJson = Json { ignoreUnknownKeys = true }
