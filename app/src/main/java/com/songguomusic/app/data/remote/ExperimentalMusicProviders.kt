package com.songguomusic.app.data.remote

import com.songguomusic.app.data.remote.catalog.QQ_PREVIEW_MID_KEY
import com.songguomusic.app.data.remote.catalog.QqCatalogProvider
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.remote.catalog.qqFileMid
import com.songguomusic.app.data.remote.catalog.qqPlaybackPayFlag
import com.songguomusic.app.data.remote.catalog.qqTrackMid

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_AVAILABLE_QUALITIES_KEY
import com.songguomusic.app.data.model.PLAYBACK_UNAVAILABLE_QUALITIES_KEY
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.model.mergeEntitlementDeniedQualities
import com.songguomusic.app.data.model.nominalBitrate
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.model.playbackQualityFallbackChain
import com.songguomusic.app.data.model.playbackQualityLongLabel
import com.songguomusic.app.data.model.playbackQualityRank
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal data class QqPlaybackCandidate(
    val quality: PlaybackQuality,
    val prefix: String,
    val extension: String,
) {
    fun filename(mediaMid: String): String = "$prefix$mediaMid.$extension"
}

internal fun qqPlaybackCandidates(requested: PlaybackQuality): List<QqPlaybackCandidate> {
    val allowed = playbackQualityFallbackChain(MusicSource.QQ, requested).toSet()
    return listOf(
        QqPlaybackCandidate(PlaybackQuality.JYMASTER, "AI00", "flac"),
        QqPlaybackCandidate(PlaybackQuality.JYMASTER, "RS01", "flac"),
        QqPlaybackCandidate(PlaybackQuality.LOSSLESS, "F000", "flac"),
        QqPlaybackCandidate(PlaybackQuality.HIGH, "M800", "mp3"),
        QqPlaybackCandidate(PlaybackQuality.HIGH, "O800", "ogg"),
        QqPlaybackCandidate(PlaybackQuality.HIGH, "O600", "ogg"),
        QqPlaybackCandidate(PlaybackQuality.STANDARD, "M500", "mp3"),
        // AAC remains a proven decoder-compatible fallback for the standard tier. It is not
        // represented as QQ's NAC/TL01 option, which stays disabled until a decoder exists.
        QqPlaybackCandidate(PlaybackQuality.STANDARD, "C400", "m4a"),
    ).filter { it.quality in allowed }
}

internal enum class QqVkeyProfile {
    WEB_URL_GET_VKEY,
    DESKTOP_CGI_GET_VKEY,
    APP_URL_GET_VKEY,
}

internal fun buildQqVkeyPayload(
    profile: QqVkeyProfile,
    songMid: String,
    mediaMid: String,
    effectiveSongType: Int,
    candidates: List<QqPlaybackCandidate>,
    uin: String,
    musicKey: String?,
    tmeLoginType: String,
    guid: String,
): JsonObject {
    val hasMusicLogin = !musicKey.isNullOrBlank() && uin.isNotBlank() && uin != "0"
    val gTk = if (hasMusicLogin) qqGtkHash(musicKey.orEmpty()) else 5381L
    val batchFilenames = candidates.map { it.filename(mediaMid) }
    val moduleName = when (profile) {
        QqVkeyProfile.WEB_URL_GET_VKEY, QqVkeyProfile.APP_URL_GET_VKEY -> "music.vkey.GetVkey"
        QqVkeyProfile.DESKTOP_CGI_GET_VKEY -> "vkey.GetVkeyServer"
    }
    val methodName = when (profile) {
        QqVkeyProfile.WEB_URL_GET_VKEY, QqVkeyProfile.APP_URL_GET_VKEY -> "UrlGetVkey"
        QqVkeyProfile.DESKTOP_CGI_GET_VKEY -> "CgiGetVkey"
    }
    return buildJsonObject {
        put("comm", buildJsonObject {
            when (profile) {
                QqVkeyProfile.WEB_URL_GET_VKEY -> {
                    // Exact QQ Web vkey contract (ct=24, cv=4747474, g_tk=hash33(qm_keyst), auth via Cookie + uin + g_tk).
                    put("cv", 4747474)
                    put("ct", 24)
                    put("format", "json")
                    put("inCharset", "utf-8")
                    put("outCharset", "utf-8")
                    put("notice", 0)
                    put("platform", "yqq.json")
                    put("needNewCode", 1)
                    put("chid", "0")
                    put("uin", uin)
                    put("g_tk", gTk)
                    put("g_tk_new_20200303", gTk)
                }
                QqVkeyProfile.DESKTOP_CGI_GET_VKEY -> {
                    // Proven desktop CgiGetVkey channel (ct=19 when logged in, authst + string tmeLoginType).
                    put("cv", 0)
                    put("ct", if (hasMusicLogin) 19 else 24)
                    put("format", "json")
                    put("inCharset", "utf-8")
                    put("outCharset", "utf-8")
                    put("notice", 0)
                    put("platform", "yqq.json")
                    put("needNewCode", 1)
                    put("uin", uin)
                    if (hasMusicLogin) {
                        put("authst", musicKey)
                        put("tmeLoginType", tmeLoginType)
                    }
                }
                QqVkeyProfile.APP_URL_GET_VKEY -> {
                    // QQ Music App UrlGetVkey contract (all-string comm: ct=11, cv=20090008, qq, authst, tmeAppID, tmeLoginType).
                    put("ct", "11")
                    put("cv", "20090008")
                    put("v", "20090008")
                    put("chid", "10003505")
                    put("tmeAppID", "qqmusic")
                    put("OpenUDID", guid)
                    put("udid", guid)
                    if (hasMusicLogin) {
                        put("qq", uin)
                        put("authst", musicKey)
                        put("tmeLoginType", tmeLoginType)
                    }
                }
            }
        })
        put("req_0", buildJsonObject {
            put("module", moduleName)
            put("method", methodName)
            put("param", buildJsonObject {
                put("guid", guid)
                // filename 使用 file.media_mid，官方 vkey 的 songmid 仍必须是歌曲 MID。
                put("songmid", buildJsonArray { batchFilenames.forEach { add(JsonPrimitive(songMid)) } })
                put("songtype", buildJsonArray { batchFilenames.forEach { add(JsonPrimitive(effectiveSongType)) } })
                put("filename", buildJsonArray { batchFilenames.forEach { add(JsonPrimitive(it)) } })
                put("uin", uin)
                // QQ Music requires ctx=1, loginflag=1, platform="20" across all vkey profiles so non-VIP
                // free tracks (e.g. pay_play=0, pay_month=1 like 《小情歌》) return full 320k/128k/96k streams
                // and non-empty CDN sip hosts instead of 104003 / empty sip.
                put("ctx", 1)
                put("loginflag", 1)
                put("platform", "20")
            })
        })
    }
}

private const val QQ_VKEY_FAILURE = "QQ 音乐播放地址获取失败，请稍后重试"
private const val QQ_SESSION_REQUIRED = "QQ 音乐未确认当前登录状态，请重新登录后重试"
private const val QQ_RATE_LIMIT = "QQ 音乐请求较频繁，请稍后重试"

private fun qqPlaybackFailure(kind: PlaybackFailureKind, message: String = when (kind) {
    PlaybackFailureKind.SESSION -> QQ_SESSION_REQUIRED
    PlaybackFailureKind.RATE_LIMIT -> QQ_RATE_LIMIT
    else -> QQ_VKEY_FAILURE
}) = RemoteMusicRepository.PlaybackResolution(null, message, failureKind = kind)

private val QQ_SESSION_ERROR_CODES = setOf(1000L, 104009L, 104400L, 104401L)

private fun qqRequestFailure(code: Long?, hasMusicLogin: Boolean = false): RemoteMusicRepository.PlaybackResolution = when {
    code == 401L || code == 403L -> qqPlaybackFailure(PlaybackFailureKind.SESSION)
    hasMusicLogin && code in QQ_SESSION_ERROR_CODES -> qqPlaybackFailure(PlaybackFailureKind.SESSION)
    code == 429L -> qqPlaybackFailure(PlaybackFailureKind.RATE_LIMIT)
    else -> qqPlaybackFailure(PlaybackFailureKind.TRANSIENT)
}

private class ProviderHttpException(val status: Int) : IllegalStateException("HTTP $status")

private const val QQ_VIP_TERM = "(?:QQ音乐)?(?:绿钻(?:豪华版)?(?:会员)?|(?:超级)?VIP(?:会员)?|会员)(?:用户)?"
private const val QQ_SONG_TERM = "(?:本|此|该|这首)(?:歌曲|曲目)"

// Match an explicit listening restriction on the requested song. An upsell, a quality label,
// a download restriction or an unexplained numeric result does not establish that restriction.
private val qqSubscriptionOnlyTip = Regex(
    "(?:$QQ_SONG_TERM)?(?:仅限|仅支持)$QQ_VIP_TERM(?:完整)?(?:播放|收听)(?:全曲)?" +
        "|(?:$QQ_SONG_TERM)?需(?:要)?(?:开通|成为)?$QQ_VIP_TERM(?:后)?(?:才能|才可|方可)(?:完整)?(?:播放|收听)" +
        "|(?:完整)?(?:播放|收听)(?:$QQ_SONG_TERM|全曲)需(?:要)?(?:开通)?$QQ_VIP_TERM" +
        "|(?:当前账号|您)(?:暂无|没有|无)(?:$QQ_SONG_TERM)?的?${QQ_VIP_TERM}(?:播放|收听)权限",
    RegexOption.IGNORE_CASE,
)

private fun JsonObject.qqVkeyText(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()

// An omitted echo is valid in a one-song request. A value of the wrong type is malformed.
private fun JsonObject.qqVkeyEcho(key: String): String? =
    if (this[key] == null || this[key] == JsonNull) "" else qqVkeyText(key)

private fun JsonObject.qqVkeyCode(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

internal fun qqStreamUrl(value: String?, base: HttpUrl? = null): HttpUrl? {
    if (value.isNullOrBlank() || value in setOf("0", "null", "false") || value.startsWith('?') || value.startsWith('#') ||
        value.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
    val url = if (value.startsWith("//")) "https:$value".toHttpUrlOrNull()
        else value.toHttpUrlOrNull() ?: base?.resolve(value)
    if (url == null) return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return if (url.isHttps) url else url.toString().replaceFirst("http://", "https://").toHttpUrlOrNull()
}

private data class QqVkeyEntry(val row: JsonObject, val candidate: QqPlaybackCandidate, val standardConfirmed: Boolean) {
    fun failureTip(): String? {
        if (!standardConfirmed) return null
        val result = row.qqVkeyCode("result") ?: return null
        if (result == 0L) return null
        return row.qqVkeyText("tips")?.takeIf { tip ->
            tip.isNotBlank() && tip.length <= 160 && tip.none { it.isISOControl() || it == '<' || it == '>' } && "://" !in tip
        }
    }
}

private val qqSessionTip = Regex("登录|登陆|安全验证|验证码|账号异常|帐号异常")
private val qqRateLimitTip = Regex("频繁|限流|频率受限|次数过多|请求过多")
private val qqTemporaryTip = Regex("网络|连接|超时|异常|繁忙|稍后|服务不可用|系统错误")
private val qqTrackRestrictionTip = Regex("版权|下架|地区|区域|购买|付费|不可播放|无播放权限|无权播放|未授权播放|暂不支持播放")

/** Only a matched, completed standard-tier decision can skip a row. A malformed reply
 * or a problem affecting all requests must not drain the user's queue. */
private fun qqNoStream(
    track: Song,
    entries: List<QqVkeyEntry>,
    candidates: List<QqPlaybackCandidate>,
    anonymous: Boolean,
): RemoteMusicRepository.PlaybackResolution {
    val standard = entries.filter { it.standardConfirmed }
    val results = standard.mapNotNull { it.row.qqVkeyCode("result") }
    val (subscriptionTips, tips) = standard.mapNotNull { it.failureTip() }.distinct().partition { tip ->
        qqSubscriptionOnlyTip.matches(tip.filterNot(Char::isWhitespace).trimEnd('。', '！', '!'))
    }
    // An error on another standard format may affect the entire queue, even when
    // one format independently carries a subscription tip.
    tips.firstOrNull(qqRateLimitTip::containsMatchIn)?.let { return qqPlaybackFailure(PlaybackFailureKind.RATE_LIMIT, it) }
    if (429L in results) return qqRequestFailure(429L)
    tips.firstOrNull(qqSessionTip::containsMatchIn)?.let { return qqPlaybackFailure(PlaybackFailureKind.SESSION, it) }
    if (401L in results || 403L in results) return qqPlaybackFailure(PlaybackFailureKind.SESSION)
    tips.firstOrNull(qqTemporaryTip::containsMatchIn)?.let { return qqPlaybackFailure(PlaybackFailureKind.TRANSIENT, it) }
    if (results.any { it in 500L..599L }) return qqPlaybackFailure(PlaybackFailureKind.TRANSIENT)
    if (subscriptionTips.isNotEmpty() && tips.isEmpty()) {
        return RemoteMusicRepository.PlaybackResolution(
            null, "当前没有这首 QQ 音乐歌曲的 VIP 播放权限", observedSong = track.qqObservedPayFlag(true), vipRequired = true,
            failureKind = PlaybackFailureKind.TRACK_UNAVAILABLE,
        )
    }
    tips.firstOrNull(qqTrackRestrictionTip::containsMatchIn)?.let { return qqPlaybackFailure(PlaybackFailureKind.TRACK_UNAVAILABLE, it) }
    val allFormatsReported = candidates.filter { it.quality == PlaybackQuality.STANDARD }
        .all { file -> standard.any { it.candidate == file } }
    val confirmedNoAddress = standard.isNotEmpty() && results.size == standard.size &&
        (results.all { it != 0L } || allFormatsReported) && standard.all {
            it.row.qqVkeyCode("result") != 0L ||
                !it.row.qqVkeyText("ekey").isNullOrEmpty() || it.row.qqVkeyText("purl") == ""
        }
    if (!confirmedNoAddress) return qqPlaybackFailure(PlaybackFailureKind.TRANSIENT, tips.firstOrNull() ?: QQ_VKEY_FAILURE)
    val message = tips.firstOrNull() ?: if (anonymous) "QQ 音乐暂未提供匿名播放地址，请登录后重试"
        else "QQ 音乐暂未向当前账号提供这首歌的播放地址"
    return qqPlaybackFailure(PlaybackFailureKind.TRACK_UNAVAILABLE, message)
}

private fun Song.qqObservedPayFlag(paid: Boolean): Song {
    val metadata = withoutResolvedPlaybackQuality()
    return metadata.copy(
        externalPlaybackUri = null, isTrial = false,
        platformData = metadata.platformData - PLAYBACK_AVAILABLE_QUALITIES_KEY - PLAYBACK_UNAVAILABLE_QUALITIES_KEY +
            ("pay_play" to if (paid) "1" else "0"),
    )
}

internal fun finishQqPlaybackResolution(
    selected: Song,
    detail: Song,
    resolution: RemoteMusicRepository.PlaybackResolution,
    sameCredentials: Boolean,
): RemoteMusicRepository.PlaybackResolution {
    if (!sameCredentials) return qqPlaybackFailure(PlaybackFailureKind.SESSION, "QQ 音乐账号已变化，请重试")
    if (resolution.song != null || resolution.observedSong != null || resolution.externalStarted) return resolution
    val paid = detail.qqPlaybackPayFlag() ?: return resolution
    if (paid == selected.qqPlaybackPayFlag() || !selected.matchesPlatformTrack(detail)) return resolution
    return resolution.copy(observedSong = detail.qqObservedPayFlag(paid))
}

internal fun parseQqPlaybackResponse(
    track: Song,
    requested: PlaybackQuality,
    candidates: List<QqPlaybackCandidate>,
    response: JsonObject,
    expectedUin: String?,
    alternateExpectedUins: Set<String> = emptySet(),
    failedHosts: List<String> = emptyList(),
): RemoteMusicRepository.PlaybackResolution {
    val failure = qqPlaybackFailure(PlaybackFailureKind.TRANSIENT)
    val songMid = track.qqTrackMid ?: return qqPlaybackFailure(PlaybackFailureKind.TRACK_UNAVAILABLE, "QQ 音乐缺少歌曲标识")
    val mediaMid = track.qqFileMid ?: return qqPlaybackFailure(PlaybackFailureKind.TRACK_UNAVAILABLE, "QQ 音乐未提供这首歌的音频文件信息")
    val hasMusicLogin = expectedUin != null && expectedUin != "0"
    val envelopeCode = response.qqVkeyCode("code")
    if (envelopeCode != 0L) return qqRequestFailure(envelopeCode, hasMusicLogin)
    val result = response["req_0"] as? JsonObject ?: return failure
    val requestCode = result.qqVkeyCode("code")
    if (requestCode != 0L) return qqRequestFailure(requestCode, hasMusicLogin)
    val data = result["data"] as? JsonObject ?: return failure
    if ("verify_type" in data && (data.qqVkeyCode("verify_type") ?: return failure) != 0L) {
        return qqPlaybackFailure(PlaybackFailureKind.SESSION, "QQ 音乐需要额外验证，请先在官方 App 中确认登录")
    }
    if ("retcode" in data && data.qqVkeyCode("retcode") != 0L) return qqRequestFailure(data.qqVkeyCode("retcode"), hasMusicLogin)
    val infos = data["midurlinfo"] as? JsonArray ?: return failure

    val uinEcho = data["uin"]
    if (uinEcho != null && uinEcho != JsonNull && uinEcho !is JsonPrimitive) return failure
    val rawReturnedUin = (uinEcho as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    val returnedUin = rawReturnedUin?.let { raw ->
        val normalized = raw.trimStart { it == 'o' || it == 'O' }.trimStart('0')
        if (raw == "0" || normalized.isEmpty()) "0" else normalized
    }
    val acceptedUins = buildSet {
        expectedUin?.let(::add)
        addAll(alternateExpectedUins)
    }
    if (returnedUin != null && returnedUin != "0" && returnedUin !in acceptedUins) {
        return qqPlaybackFailure(PlaybackFailureKind.SESSION)
    }
    val sipUrls = (data["sip"] as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.takeIf { text -> text.isString }?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    }
    val base = preferredQqPlaybackNode(sipUrls, failedHosts)
    val allStandard = candidates.all { it.quality == PlaybackQuality.STANDARD }
    val ordered = infos.size == candidates.size && infos.withIndex().all { (index, raw) ->
        val name = (raw as? JsonObject)?.qqVkeyEcho("filename")
        name == "" || name == candidates[index].filename(mediaMid)
    }
    val entries = infos.mapIndexedNotNull { index, raw ->
        val row = raw as? JsonObject ?: return@mapIndexedNotNull null
        val mid = row.qqVkeyEcho("songmid") ?: return@mapIndexedNotNull null
        if (mid.isNotEmpty() && mid != songMid) return@mapIndexedNotNull null
        val name = row.qqVkeyEcho("filename") ?: return@mapIndexedNotNull null
        val candidate = when {
            name.isNotEmpty() -> candidates.firstOrNull { it.filename(mediaMid) == name }
            ordered -> candidates[index]
            else -> candidates.lastOrNull { it.quality == PlaybackQuality.STANDARD }
        } ?: return@mapIndexedNotNull null
        val standard = candidate.quality == PlaybackQuality.STANDARD && (name.isNotEmpty() || ordered || allStandard)
        QqVkeyEntry(row, candidate, standard)
    }.sortedBy { candidates.indexOf(it.candidate) }

    fun url(row: JsonObject, field: String) = qqStreamUrl(row.qqVkeyText(field), base)?.takeIf { it.encodedPath != "/" }
    val previews = entries.mapNotNull { url(it.row, "opi30surl") }
    for ((row, candidate) in entries) {
        if ("result" in row && row.qqVkeyCode("result") != 0L) continue
        // Skip QMC-encrypted streams (non-blank ekey): Media3 cannot decode encrypted QMC bytes,
        // so fall through to the next standard unencrypted candidate (e.g. M800 / M500 / C400).
        if (!row.qqVkeyText("ekey").isNullOrBlank()) continue
        val full = url(row, "purl") ?: continue
        if (isQqTrialEchoOfPreview(full, previews)) continue
        val skippedHigher = entries.asSequence()
            .map { it.candidate.quality }
            .filter { playbackQualityRank(MusicSource.QQ, it) > playbackQualityRank(MusicSource.QQ, candidate.quality) }
            .toSet()
        return RemoteMusicRepository.PlaybackResolution(
            track.copy(remoteStreamUrl = full.toString(), remoteHeaders = emptyMap(), isTrial = false)
                .withPlaybackQuality(requested, candidate.quality)
                .mergeEntitlementDeniedQualities(denied = skippedHigher, cleared = setOf(candidate.quality)),
        )
    }

    val accountMatches = expectedUin != null && (returnedUin == null || returnedUin in acceptedUins)
    if (!accountMatches) return qqPlaybackFailure(PlaybackFailureKind.SESSION)

    previews.firstOrNull()?.let { preview ->
        return RemoteMusicRepository.PlaybackResolution(
            track.copy(remoteStreamUrl = preview.toString(), remoteHeaders = emptyMap(), isTrial = true)
                .withPlaybackQuality(requested, PlaybackQuality.STANDARD, bitrate = 0L),
            "QQ 音乐当前提供试听片段",
        )
    }

    return qqNoStream(track, entries, candidates, anonymous = expectedUin == "0")
}

private val QQ_RS02_PREVIEW_CANDIDATES = listOf(
    QqPlaybackCandidate(PlaybackQuality.STANDARD, "RS02", "mp3"),
)

internal fun buildQqRs02PreviewPayload(
    songMid: String,
    previewMid: String,
    songType: Int,
    uin: String,
    musicKey: String?,
    tmeLoginType: String,
    guid: String,
): JsonObject = buildQqVkeyPayload(
    profile = QqVkeyProfile.DESKTOP_CGI_GET_VKEY,
    songMid = songMid,
    mediaMid = previewMid,
    effectiveSongType = songType,
    candidates = QQ_RS02_PREVIEW_CANDIDATES,
    uin = uin,
    musicKey = musicKey,
    tmeLoginType = tmeLoginType,
    guid = guid,
)

/**
 * Parse an explicit RS02 official 30s preview stream returned by QQ's CgiGetVkey when
 * full-track channels return 104003 with an empty opi30surl. Always returns isTrial = true.
 */
internal fun parseQqRs02PreviewResponse(
    track: Song,
    requested: PlaybackQuality,
    previewMid: String,
    response: JsonObject,
    failedHosts: List<String> = emptyList(),
): RemoteMusicRepository.PlaybackResolution? {
    val songMid = track.qqTrackMid ?: return null
    if (response.qqVkeyCode("code") != 0L) return null
    val result = response["req_0"] as? JsonObject ?: return null
    if (result.qqVkeyCode("code") != 0L) return null
    val data = result["data"] as? JsonObject ?: return null
    if ("verify_type" in data && (data.qqVkeyCode("verify_type") ?: return null) != 0L) return null
    if ("retcode" in data && data.qqVkeyCode("retcode") != 0L) return null
    val infos = data["midurlinfo"] as? JsonArray ?: return null
    val sipUrls = (data["sip"] as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.takeIf { text -> text.isString }?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    }
    val base = preferredQqPlaybackNode(sipUrls, failedHosts) ?: return null
    val expectedFilename = "RS02$previewMid.mp3"
    for (raw in infos) {
        val row = raw as? JsonObject ?: continue
        val mid = row.qqVkeyEcho("songmid") ?: continue
        if (mid.isNotEmpty() && mid != songMid) continue
        val name = row.qqVkeyEcho("filename") ?: continue
        if (name.isNotEmpty() && name != expectedFilename) continue
        if ("result" in row && row.qqVkeyCode("result") != 0L) continue
        if (!row.qqVkeyText("ekey").isNullOrBlank()) continue
        val previewUrl = qqStreamUrl(row.qqVkeyText("purl"), base)?.takeIf { it.encodedPath != "/" } ?: continue
        return RemoteMusicRepository.PlaybackResolution(
            track.copy(remoteStreamUrl = previewUrl.toString(), remoteHeaders = emptyMap(), isTrial = true)
                .withPlaybackQuality(requested, PlaybackQuality.STANDARD, bitrate = 0L),
            "QQ 音乐当前提供试听片段",
        )
    }
    return null
}

internal data class KugouHashCandidate(
    val hash: String,
    val quality: PlaybackQuality,
    val apiQuality: String,
    val privilegedQuality: String,
)

private val KUGOU_VIPER_QUALITIES = setOf(
    PlaybackQuality.JYMASTER,
    PlaybackQuality.VIVID,
    PlaybackQuality.SKY,
)

internal fun kugouPlaybackCandidates(
    song: Song,
    fallback: String,
    requested: PlaybackQuality,
): List<KugouHashCandidate> {
    fun exactHash(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        song.platformData[key]?.trim()?.lowercase()?.takeIf { it.length == 32 }
    }
    val higherHashes = listOf(
        exactHash("res_hash", "ResFileHash", "hash_high", "hash_hires"),
        exactHash("sq_hash", "SQFileHash", "hash_flac", "sqhash"),
        exactHash("hq_hash", "HQFileHash", "hash_320", "320hash"),
    ).mapNotNull { it?.trim()?.lowercase()?.takeIf { value -> value.length == 32 } }.toSet()
    val legacyFallback = fallback.trim().lowercase().takeIf {
        it.length == 32 && it !in higherHashes
    }
    val viperHash = exactHash("res_hash", "ResFileHash", "hash_high", "hash_hires")
        ?: exactHash("sq_hash", "SQFileHash", "hash_flac", "sqhash")
        ?: exactHash("hq_hash", "HQFileHash", "hash_320", "320hash")
        ?: exactHash("file_hash", "FileHash", "hash_128", "hash")
        ?: legacyFallback
    val fields = mapOf(
        // The v5/v6 endpoints derive Viper renditions from the strongest available source hash;
        // the `quality` parameter selects the actual effect tier.
        PlaybackQuality.JYMASTER to listOf(
            Triple(viperHash, "viper_tape", "viper_tape"),
        ),
        PlaybackQuality.VIVID to listOf(
            Triple(viperHash, "viper_clear", "viper_clear"),
        ),
        PlaybackQuality.SKY to listOf(
            Triple(viperHash, "viper_atmos", "viper_atmos"),
        ),
        PlaybackQuality.HI_RES to listOf(
            // Current tracker profiles use `high`; older H5 profiles accept `hires`. Probe both
            // with the same exact ResFileHash before moving down to the SQ resource.
            Triple(exactHash("res_hash", "ResFileHash", "hash_high", "hash_hires"), "high", "high"),
            Triple(exactHash("res_hash", "ResFileHash", "hash_high", "hash_hires"), "hires", "hires"),
        ),
        PlaybackQuality.LOSSLESS to listOf(
            Triple(exactHash("sq_hash", "SQFileHash", "hash_flac", "sqhash"), "flac", "flac"),
        ),
        PlaybackQuality.HIGH to listOf(
            Triple(exactHash("hq_hash", "HQFileHash", "hash_320", "320hash"), "320", "320"),
            Triple(exactHash("ogg_320_hash"), "320", "320"),
        ),
        PlaybackQuality.STANDARD to listOf(
            Triple(
                exactHash("file_hash", "FileHash", "hash_128", "hash") ?: legacyFallback,
                "128",
                "128",
            ),
            Triple(exactHash("ogg_128_hash"), "128", "128"),
        ),
    )
    // The same media hash can legitimately be requested with a lower compatibility quality. Only
    // de-duplicate identical requests; de-duplicating by hash alone used to remove the 128 fallback
    // whenever a playlist exposed the same hash for HQ and standard, leaving no playable candidate.
    val seen = mutableSetOf<Triple<String, String, String>>()
    val planned = playbackQualityFallbackChain(MusicSource.KUGOU, requested).flatMap { quality ->
        fields[quality].orEmpty().mapNotNull { (rawHash, apiQuality, privilegedQuality) ->
            val normalizedHash = rawHash?.trim()?.lowercase().orEmpty()
            val requestKey = Triple(normalizedHash, apiQuality, privilegedQuality)
            normalizedHash.takeIf { it.length == 32 && seen.add(requestKey) }?.let {
                KugouHashCandidate(it, quality, apiQuality, privilegedQuality)
            }
        }
    }
    if (planned.isNotEmpty()) return planned
    // If a track had no separate 128k file_hash and its remoteId matched hq_hash/sq_hash,
    // requesting STANDARD must still probe that hash at 128 rather than failing with 0 candidates.
    val safeFallback = fallback.trim().lowercase().takeIf { it.length == 32 } ?: viperHash
    return listOfNotNull(safeFallback?.let { KugouHashCandidate(it, PlaybackQuality.STANDARD, "128", "128") })
}

/**
 * QQ / 酷狗的实验性网页端适配器。
 *
 * 只使用平台匿名网页端实际返回的搜索数据和可播放 URL。空 URL、付费、会员、
 * 地域或版权受限内容一律作为不可播放处理，不尝试绕过。
 */
@Singleton
class ExperimentalMusicProviders @Inject internal constructor(
    private val client: OkHttpClient,
    private val json: Json,
    private val accounts: PlatformAccountRepository,
    private val qqCatalog: QqCatalogProvider,
    private val bodianSongs: BodianSongProvider,
) {
    private val qqPlaybackNodes = QqPlaybackNodes()

    internal fun reportFailedQqNode(song: Song) = qqPlaybackNodes.failed(song)

    internal suspend fun search(source: MusicSource, query: String, limit: Int, offset: Int = 0): CatalogPage<Song> =
        when (source) {
            MusicSource.QQ -> searchQq(query, limit, offset)
            MusicSource.KUGOU -> searchKugou(query, limit, offset)
            MusicSource.QISHUI -> searchQishui(query, limit, offset)
            MusicSource.BODIAN -> bodianSongs.searchSongs(query, limit, offset, accounts.cookieOrNull(MusicSource.BODIAN))
            else -> error("该来源不支持在线搜索")
        }

    suspend fun resolve(
        song: Song,
        requestedQuality: PlaybackQuality,
        playbackCookie: String? = null,
        strictQuality: Boolean = false,
        pinPlaybackCookie: Boolean = false,
        playbackVipType: Int? = null,
        allowTokenRefresh: Boolean = true,
    ): RemoteMusicRepository.PlaybackResolution = when (song.source) {
        MusicSource.QQ -> resolveQq(song, requestedQuality, strictQuality = strictQuality)
        MusicSource.KUGOU -> resolveKugou(
            song.copy(title = stripAudioFileExtension(song.title)),
            requestedQuality,
            playbackCookie,
            strictQuality = strictQuality,
            pinPlaybackCookie = pinPlaybackCookie,
            playbackVipType = playbackVipType,
            allowTokenRefresh = allowTokenRefresh,
        )
        MusicSource.QISHUI -> {
            val qishuiCookie = accounts.cookieOrNull(MusicSource.QISHUI)
            QishuiSongProvider.resolve(
                calls = client,
                json = json,
                song = song,
                requestedQuality = requestedQuality,
                cookie = qishuiCookie,
                strictQuality = strictQuality,
            ).also { res ->
                if (res.failureKind == PlaybackFailureKind.SESSION && qishuiCookie != null) {
                    accounts.markSessionExpired(
                        MusicSource.QISHUI,
                        qishuiCookie,
                        res.message ?: "汽水音乐登录已过期，请重新扫码登录",
                    )
                }
            }
        }
        MusicSource.BODIAN -> {
            val bodianCookie = if (pinPlaybackCookie) playbackCookie else (playbackCookie ?: accounts.cookieOrNull(MusicSource.BODIAN))
            bodianSongs.resolvePlayback(
                song = song,
                requested = requestedQuality,
                cookie = bodianCookie,
                exactQualityOnly = strictQuality,
            ).also { res ->
                if (res.failureKind == PlaybackFailureKind.SESSION && allowTokenRefresh && bodianCookie != null) {
                    accounts.markSessionExpired(
                        MusicSource.BODIAN,
                        bodianCookie,
                        res.message ?: "波点音乐登录已过期，请重新扫码登录",
                    )
                }
            }
        }
        else -> RemoteMusicRepository.PlaybackResolution(song)
    }

    private suspend fun searchQq(query: String, limit: Int, offset: Int): CatalogPage<Song> = withContext(Dispatchers.IO) {
        val cookie = accounts.cookieOrNull(MusicSource.QQ)
        val uin = qqUin(cookie)
        val payload = buildJsonObject {
            put("comm", buildJsonObject {
                put("ct", "19")
                put("cv", "1859")
                put("uin", uin)
            })
            put("req", buildJsonObject {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicDesktop")
                put("param", buildJsonObject {
                    put("query", query)
                    put("num_per_page", limit)
                    put("page_num", offset.toLong() / limit.coerceAtLeast(1) + 1L)
                    put("search_type", 0)
                })
            })
        }
        val root = postJson(QQ_API, payload, cookie?.let(::qqRequestCookie), coroutineContext[Job])
        parseQqSongSearchPage(root, offset, limit)
    }

    private suspend fun resolveQq(
        song: Song,
        requestedQuality: PlaybackQuality,
        strictQuality: Boolean = false,
    ): RemoteMusicRepository.PlaybackResolution =
        withContext(Dispatchers.IO) {
            kotlinx.coroutines.withTimeoutOrNull(18_000L) {
                resolveQqBounded(song, requestedQuality, strictQuality = strictQuality)
            } ?: qqPlaybackFailure(PlaybackFailureKind.TRANSIENT, "QQ 音乐解析超时，请重试")
        }

    private suspend fun resolveQqBounded(
        song: Song,
        requestedQuality: PlaybackQuality,
        strictQuality: Boolean = false,
    ): RemoteMusicRepository.PlaybackResolution {
            val ids = song.qqSongIdentifiers()
            if (ids.mid == null && ids.id == null) {
                return qqPlaybackFailure(PlaybackFailureKind.TRACK_UNAVAILABLE, "QQ 音乐缺少歌曲标识")
            }
            val track = try {
                qqCatalog.playbackMetadata(song)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // A metadata outage must not prevent an already identified file from playing.
                if (song.qqFileMid == null || song.qqTrackMid == null) {
                    if (qqRateLimitTip.containsMatchIn(error.message.orEmpty())) return qqPlaybackFailure(PlaybackFailureKind.RATE_LIMIT)
                    return qqPlaybackFailure(PlaybackFailureKind.TRANSIENT, "QQ 音乐歌曲资料暂时无法读取，请重试")
                }
                song
            }
            val songMid = track.qqTrackMid
                ?: return qqPlaybackFailure(PlaybackFailureKind.TRACK_UNAVAILABLE, "QQ 音乐缺少歌曲标识")
            val mediaMid = track.qqFileMid
                ?: return qqPlaybackFailure(PlaybackFailureKind.TRACK_UNAVAILABLE, "QQ 音乐未提供这首歌的音频文件信息")
            val songType = track.platformData["songtype"]?.toIntOrNull() ?: 0
            var cookie = accounts.cookieOrNull(MusicSource.QQ)
            if (cookie != null && isQqMusicKeyNearExpiry(cookie)) {
                when (val proactive = accounts.refreshQqMusicKeyIfPossible(cookie, force = false)) {
                    is QqKeyRefreshOutcome.Refreshed -> cookie = proactive.cookie
                    else -> Unit
                }
            }
            val guid = (SecureRandom().nextLong().ushr(1) % 9_000_000_000L + 1_000_000_000L).toString()
            val normalizedRequestedQq = normalizePlaybackQuality(MusicSource.QQ, requestedQuality)
            val allQqCandidates = qqPlaybackCandidates(normalizedRequestedQq)
            val candidates = if (strictQuality) {
                allQqCandidates.filter { it.quality == normalizedRequestedQq }.ifEmpty { allQqCandidates }
            } else {
                allQqCandidates
            }
            val failedHosts = qqPlaybackNodes.failedHosts(track)

            data class QqAttemptResult(
                val profile: QqVkeyProfile,
                val response: JsonObject,
                val resolution: RemoteMusicRepository.PlaybackResolution,
                val hasMusicLogin: Boolean,
            )

            suspend fun resolveWithCookie(activeCookie: String?): QqAttemptResult {
                val safeCookie = activeCookie?.let(::qqRequestCookie)?.takeIf(String::isNotBlank)
                val uin = qqUin(activeCookie)
                val allAccountUins = qqAllUins(activeCookie)
                val cookieValues = cookieMap(activeCookie.orEmpty())
                val musicKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "strMusicKey", "str_music_key")
                    .firstNotNullOfOrNull { key -> cookieValues[key]?.takeIf(String::isNotBlank) }
                val tmeLoginType = resolveQqTmeLoginType(cookieValues, musicKey)
                val expectedUin = when {
                    activeCookie == null -> "0"
                    musicKey != null && uin != "0" -> uin
                    else -> null
                }
                val hasMusicLogin = expectedUin != null && expectedUin != "0"

                fun parse(
                    packet: JsonObject,
                    effectiveCandidates: List<QqPlaybackCandidate> = candidates,
                ) = parseQqPlaybackResponse(
                    track, requestedQuality, effectiveCandidates, packet, expectedUin, allAccountUins, failedHosts,
                )

                fun isFull(res: RemoteMusicRepository.PlaybackResolution): Boolean =
                    res.song != null && !res.song.isTrial

                fun shouldPrefer(
                    next: RemoteMusicRepository.PlaybackResolution,
                    current: RemoteMusicRepository.PlaybackResolution,
                ): Boolean {
                    val nextFull = isFull(next)
                    val curFull = isFull(current)
                    if (nextFull && !curFull) return true
                    if (nextFull && curFull) {
                        val nextRank = next.song?.resolvedPlaybackQuality?.rank ?: -1
                        val curRank = current.song?.resolvedPlaybackQuality?.rank ?: -1
                        if (nextRank > curRank) return true
                    }
                    if (!curFull && current.song == null && next.song != null) return true
                    if (current.song == null && next.song == null &&
                        current.failureKind != PlaybackFailureKind.SESSION &&
                        next.failureKind == PlaybackFailureKind.SESSION
                    ) return true
                    return false
                }

                fun logAttempt(profile: QqVkeyProfile, packet: JsonObject, res: RemoteMusicRepository.PlaybackResolution) {
                    if (!Log.isLoggable("SongQqPlayback", Log.DEBUG)) return
                    val reply = packet["req_0"] as? JsonObject
                    val data = reply?.get("data") as? JsonObject
                    val rows = data?.get("midurlinfo") as? JsonArray
                    val uinState = when (val uinEl = data?.get("uin")) {
                        null, JsonNull -> "omitted"
                        is JsonPrimitive -> if (uinEl.contentOrNull.isNullOrBlank()) "empty" else "present"
                        else -> "invalid"
                    }
                    val results = rows.orEmpty().take(candidates.size).map { item ->
                        val row = item as? JsonObject
                        val full = !row?.qqVkeyText("purl").isNullOrEmpty()
                        val preview = !row?.qqVkeyText("opi30surl").isNullOrEmpty()
                        val ekey = !row?.qqVkeyText("ekey").isNullOrEmpty()
                        "${row?.qqVkeyCode("result")}/$full/$preview/$ekey"
                    }
                    Log.d("SongQqPlayback", "try=$profile song=$songMid login=$hasMusicLogin uinEcho=$uinState " +
                        "actual=${res.song?.resolvedPlaybackQuality} trial=${res.song?.isTrial} fail=${res.failureKind} " +
                        "code=${packet.qqVkeyCode("code")}/${reply?.qqVkeyCode("code")}/${data?.qqVkeyCode("retcode")} " +
                        "rows=$results")
                }

                val primaryProfile = QqVkeyProfile.DESKTOP_CGI_GET_VKEY
                val job = kotlinx.coroutines.currentCoroutineContext()[Job]
                var bestProfile = primaryProfile
                var bestResponse = postJson(
                    QQ_API,
                    buildQqVkeyPayload(primaryProfile, songMid, mediaMid, songType, candidates, uin, musicKey, tmeLoginType, guid),
                    safeCookie,
                    job,
                )
                var bestResolution = parse(bestResponse, candidates)
                logAttempt(primaryProfile, bestResponse, bestResolution)

                // If track detail failed and songType came from unverified playlist directory metadata,
                // retry once with songtype=0 before falling through to alternate profiles.
                if (bestResolution.song == null && !bestResolution.vipRequired && songType != 0 && track === song &&
                    bestResolution.failureKind != PlaybackFailureKind.SESSION && bestResolution.failureKind != PlaybackFailureKind.RATE_LIMIT
                ) {
                    val retryResponse = postJson(
                        QQ_API,
                        buildQqVkeyPayload(primaryProfile, songMid, mediaMid, 0, candidates, uin, musicKey, tmeLoginType, guid),
                        safeCookie,
                        job,
                    )
                    val retryResolution = parse(retryResponse, candidates)
                    logAttempt(primaryProfile, retryResponse, retryResolution)
                    if (shouldPrefer(retryResolution, bestResolution) || retryResolution.vipRequired) {
                        bestResponse = retryResponse
                        bestResolution = retryResolution
                    }
                }

                val effectiveType = if (songType != 0 && track === song) 0 else songType
                val nonMasterCandidates = candidates.filterNot { it.prefix == "AI00" }
                    .ifEmpty { candidates }
                val fallbackSteps: List<Pair<QqVkeyProfile, List<QqPlaybackCandidate>>> = if (hasMusicLogin) {
                    listOf(
                        QqVkeyProfile.WEB_URL_GET_VKEY to candidates,
                        QqVkeyProfile.APP_URL_GET_VKEY to nonMasterCandidates,
                    )
                } else {
                    listOf(QqVkeyProfile.WEB_URL_GET_VKEY to candidates)
                }
                val knownVip = hasMusicLogin && (accounts.isQqKnownVip() || !accounts.isQqVipVerified())

                for ((profile, stepCandidates) in fallbackSteps) {
                    val metFull = isFull(bestResolution) &&
                        (!knownVip || (bestResolution.song?.resolvedPlaybackQuality?.let {
                            playbackQualityRank(MusicSource.QQ, it)
                        } ?: -1) >= playbackQualityRank(MusicSource.QQ, normalizedRequestedQq))
                    if (metFull || bestResolution.failureKind == PlaybackFailureKind.RATE_LIMIT) break
                    val fallbackResponse = try {
                        postJson(
                            QQ_API,
                            buildQqVkeyPayload(profile, songMid, mediaMid, effectiveType, stepCandidates, uin, musicKey, tmeLoginType, guid),
                            safeCookie,
                            job,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (fallbackResponse != null) {
                        val fallbackResolution = parse(fallbackResponse, stepCandidates)
                        logAttempt(profile, fallbackResponse, fallbackResolution)
                        if (shouldPrefer(fallbackResolution, bestResolution)) {
                            bestProfile = profile
                            bestResponse = fallbackResponse
                            bestResolution = fallbackResolution
                        }
                    }
                }

                return QqAttemptResult(bestProfile, bestResponse, bestResolution, hasMusicLogin)
            }

            return try {
                var attempt = resolveWithCookie(cookie)
                val staleCookie = cookie
                val trialNeedsRefresh = attempt.resolution.song?.isTrial == true &&
                    hasQqRefreshCredentials(staleCookie) &&
                    (accounts.isQqKnownVip() || !accounts.isQqVipVerified())
                if (attempt.hasMusicLogin && staleCookie != null &&
                    (attempt.resolution.song == null || attempt.resolution.song.isTrial) &&
                    attempt.resolution.failureKind != PlaybackFailureKind.RATE_LIMIT &&
                    (attempt.resolution.failureKind == PlaybackFailureKind.SESSION ||
                        (attempt.resolution.song == null && hasQqRefreshCredentials(staleCookie)) ||
                        trialNeedsRefresh)
                ) {
                    when (val refreshed = accounts.refreshQqMusicKeyIfPossible(staleCookie, force = true)) {
                        is QqKeyRefreshOutcome.Refreshed -> {
                            cookie = refreshed.cookie
                            val retried = resolveWithCookie(refreshed.cookie)
                            val retriedSong = retried.resolution.song
                            if (attempt.resolution.song == null ||
                                (retriedSong != null && !retriedSong.isTrial)
                            ) {
                                attempt = retried
                            }
                        }
                        QqKeyRefreshOutcome.Expired -> {
                            val expiredMsg = "QQ 音乐登录已过期，请重新登录"
                            accounts.markSessionExpired(MusicSource.QQ, staleCookie, expiredMsg)
                            attempt = attempt.copy(
                                resolution = qqPlaybackFailure(PlaybackFailureKind.SESSION, expiredMsg),
                            )
                        }
                        QqKeyRefreshOutcome.Unavailable -> Unit
                    }
                }
                var rs02PreviewUsed = false
                if (!strictQuality && attempt.resolution.song == null &&
                    attempt.resolution.failureKind != PlaybackFailureKind.SESSION &&
                    attempt.resolution.failureKind != PlaybackFailureKind.RATE_LIMIT
                ) {
                    val previewMid = try {
                        track.platformData[QQ_PREVIEW_MID_KEY]?.takeIf(String::isNotBlank)
                            ?: qqCatalog.previewMid(track)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (!previewMid.isNullOrBlank()) {
                        val activeCookie = cookie
                        val safeCookie = activeCookie?.let(::qqRequestCookie)?.takeIf(String::isNotBlank)
                        val uin = qqUin(activeCookie)
                        val cookieValues = cookieMap(activeCookie.orEmpty())
                        val musicKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "strMusicKey", "str_music_key")
                            .firstNotNullOfOrNull { key -> cookieValues[key]?.takeIf(String::isNotBlank) }
                        val tmeLoginType = resolveQqTmeLoginType(cookieValues, musicKey)
                        val previewResponse = try {
                            postJson(
                                QQ_API,
                                buildQqRs02PreviewPayload(
                                    songMid = songMid,
                                    previewMid = previewMid,
                                    songType = if (songType != 0 && track === song) 0 else songType,
                                    uin = uin,
                                    musicKey = musicKey,
                                    tmeLoginType = tmeLoginType,
                                    guid = guid,
                                ),
                                safeCookie,
                                kotlinx.coroutines.currentCoroutineContext()[Job],
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        val previewResolution = previewResponse?.let {
                            parseQqRs02PreviewResponse(track, requestedQuality, previewMid, it, failedHosts)
                        }
                        if (previewResolution != null) {
                            attempt = attempt.copy(resolution = previewResolution)
                            rs02PreviewUsed = true
                        }
                    }
                }
                val response = attempt.response
                val rawResolution = attempt.resolution
                val resolution = if (strictQuality && rawResolution.song != null &&
                    (rawResolution.song.isTrial ||
                        normalizePlaybackQuality(MusicSource.QQ, rawResolution.song.resolvedPlaybackQuality ?: PlaybackQuality.STANDARD) != normalizedRequestedQq)
                ) {
                    RemoteMusicRepository.PlaybackResolution(
                        song = null,
                        message = "当前歌曲暂不提供 QQ 音乐${playbackQualityLongLabel(MusicSource.QQ, normalizedRequestedQq)}",
                    )
                } else {
                    rawResolution
                }
                val current = finishQqPlaybackResolution(
                    song, track, resolution, sameCredentials = accounts.cookieOrNull(MusicSource.QQ) == cookie,
                )
                if (current.failureKind == PlaybackFailureKind.SESSION && cookie != null &&
                    accounts.cookieOrNull(MusicSource.QQ) == cookie
                ) {
                    accounts.markSessionExpired(
                        MusicSource.QQ,
                        cookie,
                        current.message ?: "QQ 音乐登录已过期，请重新登录",
                    )
                }
                if (Log.isLoggable("SongQqPlayback", Log.DEBUG)) {
                    val reply = response["req_0"] as? JsonObject
                    val data = reply?.get("data") as? JsonObject
                    val rows = data?.get("midurlinfo") as? JsonArray
                    val uinState = when (val uinEl = data?.get("uin")) {
                        null, JsonNull -> "omitted"
                        is JsonPrimitive -> if (uinEl.contentOrNull.isNullOrBlank()) "empty" else "present"
                        else -> "invalid"
                    }
                    val results = rows.orEmpty().take(candidates.size).map { item ->
                        val row = item as? JsonObject
                        val full = !row?.qqVkeyText("purl").isNullOrEmpty()
                        val preview = !row?.qqVkeyText("opi30surl").isNullOrEmpty()
                        val ekey = !row?.qqVkeyText("ekey").isNullOrEmpty()
                        "${row?.qqVkeyCode("result")}/$full/$preview/$ekey"
                    }
                    Log.i("SongQqPlayback", "profile=${attempt.profile} song=$songMid file=$mediaMid type=$songType " +
                        "login=${attempt.hasMusicLogin} uinEcho=$uinState pay=${track.qqPlaybackPayFlag()} " +
                        "requested=$requestedQuality actual=${current.song?.resolvedPlaybackQuality} trial=${current.song?.isTrial} " +
                        "rs02Preview=$rs02PreviewUsed fail=${current.failureKind} " +
                        "code=${response.qqVkeyCode("code")}/${reply?.qqVkeyCode("code")}/${data?.qqVkeyCode("retcode")} " +
                        "verify=${data?.qqVkeyCode("verify_type")} result/full/preview/ekey=$results")
                }
                current
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                Log.w("SongguoMusicPlayback", "QQ vkey request failed: ${error.javaClass.simpleName}")
                qqRequestFailure((error as? ProviderHttpException)?.status?.toLong(), hasMusicLogin = cookie != null)
            }
    }

    private suspend fun searchKugou(query: String, limit: Int, offset: Int): CatalogPage<Song> = withContext(Dispatchers.IO) {
        val page = offset.toLong() / limit.coerceAtLeast(1) + 1L
        val cookie = accounts.cookieOrNull(MusicSource.KUGOU)
        val auth = cookieMap(cookie.orEmpty())
        val userId = auth["userid"] ?: auth["UserId"] ?: "-1"
        val token = auth["token"] ?: auth["Token"].orEmpty()
        val mid = auth["kg_mid"] ?: auth["KUGOU_API_MID"] ?: auth["mid"].orEmpty()
        val url = "https://songsearch.kugou.com/song_search_v2".toHttpUrl().newBuilder().apply {
            addQueryParameter("keyword", query)
            addQueryParameter("page", page.toString())
            addQueryParameter("pagesize", limit.toString())
            addQueryParameter("userid", userId)
            addQueryParameter("clientver", "2000")
            addQueryParameter("platform", "WebFilter")
            addQueryParameter("tag", "em")
            addQueryParameter("filter", "2")
            addQueryParameter("iscorrection", "1")
            addQueryParameter("privilege_filter", "0")
            addQueryParameter("filter_ver", "2")
            addQueryParameter("appid", KUGOU_WEB_APPID)
            addQueryParameter("token", token)
            addQueryParameter("mid", mid)
        }.build().toString()
        val root = getJson(
            url,
            referer = "https://www.kugou.com/",
            cookie = cookie?.let(::kugouRequestCookie),
            cancellationJob = coroutineContext[Job],
        )
        parseKugouSongSearchPage(root, offset, limit)
    }

    private suspend fun searchQishui(query: String, limit: Int, offset: Int): CatalogPage<Song> =
        QishuiSongProvider.search(client, json, query, limit, offset)

    private suspend fun resolveKugou(
        song: Song,
        requestedQuality: PlaybackQuality,
        playbackCookie: String? = null,
        strictQuality: Boolean = false,
        pinPlaybackCookie: Boolean = false,
        playbackVipType: Int? = null,
        allowTokenRefresh: Boolean = true,
    ): RemoteMusicRepository.PlaybackResolution =
        withContext(Dispatchers.IO) {
            // Account playlist metadata may be cached for days. Treat its old VIP snapshot only as
            // a final explanation: the current cookie and official URL endpoints remain authoritative.
            val cachedUnplayableReason = song.platformData["unplayable_reason"]
            var effectiveCookie = if (pinPlaybackCookie) playbackCookie else (playbackCookie ?: accounts.cookieOrNull(MusicSource.KUGOU))
            if (allowTokenRefresh && effectiveCookie != null && isKugouTokenNearExpiry(effectiveCookie)) {
                when (val proactive = accounts.refreshKugouTokenIfPossible(effectiveCookie, force = false)) {
                    is KugouTokenRefreshOutcome.Refreshed -> effectiveCookie = proactive.cookie
                    else -> Unit
                }
            }
            val resolvedSong = if (pinPlaybackCookie && effectiveCookie == null) {
                song
            } else {
                try {
                    kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                        accounts.enrichKugouPlaybackSong(song, effectiveCookie, requestedQuality)
                    } ?: song
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    song
                }
            }
            coroutineContext.ensureActive()
            val hash = resolvedSong.remoteId
                ?: return@withContext RemoteMusicRepository.PlaybackResolution(null, "酷狗音乐缺少歌曲标识")
            kotlinx.coroutines.withTimeoutOrNull(18_000L) {
            runCatching resolveAttempt@ {
                var cookie = effectiveCookie
                val liveVipType = when {
                    playbackVipType != null -> playbackVipType
                    !pinPlaybackCookie && playbackCookie == null ->
                        try {
                            accounts.session(MusicSource.KUGOU).first()?.vipType
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    else -> null
                }
                val allCandidates = kugouPlaybackCandidates(resolvedSong, hash, requestedQuality)
                val normalizedRequested = normalizePlaybackQuality(MusicSource.KUGOU, requestedQuality)
                val candidates = if (strictQuality) {
                    allCandidates.filter { it.quality == normalizedRequested }
                } else {
                    allCandidates
                }
                var trialFallback: RemoteMusicRepository.PlaybackResolution? = null
                var downgradedFallback: RemoteMusicRepository.PlaybackResolution? = null
                fun acceptOrDeferTrial(
                    res: RemoteMusicRepository.PlaybackResolution?,
                    targetQuality: PlaybackQuality,
                ): RemoteMusicRepository.PlaybackResolution? {
                    val s = res?.song ?: return null
                    if (s.isTrial) {
                        if (trialFallback == null) trialFallback = res
                        return null
                    }
                    val actualQuality = s.resolvedPlaybackQuality
                    if (actualQuality != null &&
                        playbackQualityRank(MusicSource.KUGOU, actualQuality) < playbackQualityRank(MusicSource.KUGOU, targetQuality)
                    ) {
                        val bestRank = downgradedFallback?.song?.resolvedPlaybackQuality?.let {
                            playbackQualityRank(MusicSource.KUGOU, it)
                        } ?: -1
                        if (playbackQualityRank(MusicSource.KUGOU, actualQuality) > bestRank) downgradedFallback = res
                        return null
                    }
                    return res
                }
                suspend fun probeAuthenticated(activeCookie: String): Pair<RemoteMusicRepository.PlaybackResolution?, Boolean> {
                    var authExpired = false
                    candidates.forEachIndexed { fallbackIndex, candidate ->
                        val bestDowngraded = downgradedFallback
                        if (bestDowngraded != null && !strictQuality &&
                            (bestDowngraded.song?.resolvedPlaybackQuality?.let {
                                playbackQualityRank(MusicSource.KUGOU, it)
                            } ?: -1) >= playbackQualityRank(MusicSource.KUGOU, candidate.quality)
                        ) {
                            return bestDowngraded to authExpired
                        }
                        runCatching {
                            resolveKugouAuthenticated(
                                resolvedSong,
                                candidate,
                                activeCookie,
                                requestedQuality,
                                fallbackIndex,
                                cancellationJob = coroutineContext[Job],
                                onAuthExpired = { authExpired = true },
                            )
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                            coroutineContext.ensureActive()
                            Log.w(
                                "SongguoMusicPlayback",
                                "Kugou v5 probe failed quality=${candidate.apiQuality} error=${error.javaClass.simpleName}",
                            )
                        }.getOrNull()?.let { acceptOrDeferTrial(it, candidate.quality) }?.let {
                            return it to false
                        }
                        runCatching {
                            resolveKugouH5(
                                resolvedSong,
                                candidate,
                                activeCookie,
                                requestedQuality,
                                fallbackIndex,
                                cancellationJob = coroutineContext[Job],
                            )
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                            coroutineContext.ensureActive()
                            Log.w(
                                "SongguoMusicPlayback",
                                "Kugou H5 v5 probe failed quality=${candidate.apiQuality} error=${error.javaClass.simpleName}",
                            )
                        }.getOrNull()?.let { acceptOrDeferTrial(it, candidate.quality) }?.let {
                            return it to false
                        }
                        runCatching {
                            resolveKugouPrivileged(
                                resolvedSong,
                                candidate,
                                activeCookie,
                                requestedQuality,
                                fallbackIndex,
                                liveVipType = liveVipType,
                                cancellationJob = coroutineContext[Job],
                                onAuthExpired = { authExpired = true },
                            )
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                            coroutineContext.ensureActive()
                            Log.w(
                                "SongguoMusicPlayback",
                                "Kugou v6 probe failed quality=${candidate.privilegedQuality} error=${error.javaClass.simpleName}",
                            )
                        }.getOrNull()?.let { acceptOrDeferTrial(it, candidate.quality) }?.let {
                            return it to false
                        }
                    }
                    return null to authExpired
                }
                val activeCookie = cookie
                if (activeCookie != null) {
                    val (firstHit, firstAuthExpired) = probeAuthenticated(activeCookie)
                    if (firstHit != null) return@resolveAttempt firstHit
                    if (firstAuthExpired && downgradedFallback == null && allowTokenRefresh) {
                        when (val refreshed = accounts.refreshKugouTokenIfPossible(activeCookie, force = true)) {
                            is KugouTokenRefreshOutcome.Refreshed -> {
                                cookie = refreshed.cookie
                                trialFallback = null
                                val (retryHit, retryAuthExpired) = probeAuthenticated(refreshed.cookie)
                                if (retryHit != null) return@resolveAttempt retryHit
                                if (retryAuthExpired && downgradedFallback == null) {
                                    val expiredMsg = "酷狗音乐登录已过期，请重新扫码登录"
                                    accounts.markSessionExpired(MusicSource.KUGOU, refreshed.cookie, expiredMsg)
                                    return@resolveAttempt RemoteMusicRepository.PlaybackResolution(
                                        song = null,
                                        message = expiredMsg,
                                        failureKind = PlaybackFailureKind.SESSION,
                                    )
                                }
                            }
                            KugouTokenRefreshOutcome.Expired, KugouTokenRefreshOutcome.Unavailable -> {
                                val expiredMsg = "酷狗音乐登录已过期，请重新扫码登录"
                                accounts.markSessionExpired(MusicSource.KUGOU, activeCookie, expiredMsg)
                                return@resolveAttempt RemoteMusicRepository.PlaybackResolution(
                                    song = null,
                                    message = expiredMsg,
                                    failureKind = PlaybackFailureKind.SESSION,
                                )
                            }
                        }
                    }
                }
                var reason: String? = null
                for ((fallbackIndex, candidate) in candidates.withIndex()) {
                    val bestDowngraded = downgradedFallback
                    if (bestDowngraded != null && !strictQuality &&
                        (bestDowngraded.song?.resolvedPlaybackQuality?.let {
                            playbackQualityRank(MusicSource.KUGOU, it)
                        } ?: -1) >= playbackQualityRank(MusicSource.KUGOU, candidate.quality)
                    ) {
                        return@resolveAttempt bestDowngraded
                    }
                    // The legacy endpoint ignores Viper's quality parameter. Calling it here can
                    // return a regular file and falsely label it as a Super-VIP rendition.
                    if (candidate.quality in KUGOU_VIPER_QUALITIES) continue
                    val root = runCatching {
                        getJson(
                            "https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=${encode(candidate.hash)}",
                            referer = "https://www.kugou.com/",
                            cookie = cookie?.let(::kugouRequestCookie),
                            cancellationJob = coroutineContext[Job],
                        )
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        coroutineContext.ensureActive()
                        Log.w(
                            "SongguoMusicPlayback",
                            "Kugou legacy probe failed quality=${candidate.apiQuality} error=${error.javaClass.simpleName}",
                        )
                    }.getOrNull() ?: continue
                    val url = root.string("url").orEmpty()
                    logKugouQuality(
                        root = root,
                        requestedQuality = requestedQuality,
                        candidate = candidate,
                        fallbackIndex = fallbackIndex,
                        endpoint = "legacy",
                        url = url.takeIf(String::isNotBlank),
                    )
                    if (url.isNotBlank()) {
                        val artwork = root.string("album_img")?.replace("{size}", "500")?.let(::https)
                        val isTrial = isKugouTrialResponse(root, resolvedSong.durationMs)
                        val bitrate = kugouReportedBitrate(root)
                        val resolvedQuality = inferKugouReportedQuality(root, bitrate, candidate)
                        val legacyRes = RemoteMusicRepository.PlaybackResolution(
                            resolvedSong.copy(
                                // Some Kugou legacy media CDNs still return signed HTTP URLs.
                                // Upgrading them to HTTPS breaks hostname verification.
                                remoteStreamUrl = url,
                                remoteArtworkUrl = artwork ?: resolvedSong.remoteArtworkUrl,
                                durationMs = if (isTrial && resolvedSong.durationMs > 0L) resolvedSong.durationMs
                                else root.long("timeLength")?.times(1_000L)?.takeIf { it > 0 } ?: resolvedSong.durationMs,
                                isTrial = isTrial,
                            ).withPlaybackQuality(
                                requested = requestedQuality,
                                resolved = resolvedQuality,
                                bitrate = bitrate.takeIf { it > 0L } ?: resolvedQuality.nominalBitrate(),
                            ),
                            message = if (isTrial) "酷狗音乐当前提供试听片段" else null,
                        )
                        acceptOrDeferTrial(legacyRes, candidate.quality)?.let { return@resolveAttempt it }
                    }
                    reason = root.string("error")?.takeIf(String::isNotBlank) ?: reason
                }
                if (downgradedFallback != null && !strictQuality) {
                    return@resolveAttempt downgradedFallback!!
                }
                if (trialFallback != null && !strictQuality) {
                    return@resolveAttempt trialFallback!!
                }
                RemoteMusicRepository.PlaybackResolution(
                    null,
                    reason?.let { "酷狗音乐：$it" }
                        ?: cachedUnplayableReason
                        ?: if (cookie == null) "请先登录酷狗音乐后播放" else "当前酷狗账号没有这首歌的播放权益",
                    vipRequired = cookie != null && reason == null,
                )
            }.getOrElse {
                if (it is CancellationException) throw it
                coroutineContext.ensureActive()
                Log.w("SongguoMusicPlayback", "Kugou playback request failed: ${it.javaClass.simpleName}: ${it.message}")
                RemoteMusicRepository.PlaybackResolution(null, "酷狗音乐播放地址获取失败，请稍后重试")
            }
            } ?: RemoteMusicRepository.PlaybackResolution(null, "酷狗音乐响应超时，请稍后重试")
        }

    private fun postJson(url: String, payload: JsonObject): JsonObject {
        return postJson(url, payload, null)
    }

    private fun postJson(url: String, payload: JsonObject, cookie: String?, cancellationJob: Job? = null): JsonObject {
        val isQqApi = url == QQ_API
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", if (isQqApi) QQ_WEB_USER_AGENT else WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/")
            .apply {
                if (isQqApi) header("Origin", "https://y.qq.com")
                cookie?.let { header("Cookie", it) }
            }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return executeJson(request, cancellationJob)
    }

    private fun getJson(url: String, referer: String, cookie: String? = null, cancellationJob: Job? = null): JsonObject {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Referer", referer)
            .apply { cookie?.let { header("Cookie", it) } }
            .get()
            .build()
        return executeJson(request, cancellationJob)
    }

    private fun executeJson(request: Request, cancellationJob: Job? = null): JsonObject {
        val call = client.newCall(request)
        // A child job observes parent cancellation even while synchronous OkHttp execute() is
        // blocked. Completing it in finally also keeps successful callers from waiting on it.
        val relay = cancellationJob?.let { parent ->
            Job(parent).also { child ->
                child.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
            }
        }
        try {
            cancellationJob?.ensureActive()
            return call.execute().use { response ->
                if (!response.isSuccessful) throw ProviderHttpException(response.code)
                val body = response.body?.string().orEmpty()
                (json.parseToJsonElement(body) as? JsonObject) ?: JsonObject(emptyMap())
            }
        } finally {
            relay?.complete()
        }
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull ?: (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

    private fun Request.Builder.kugouMobileHeaders(
        cookie: String,
        dfid: String,
        now: String,
        mid: String,
    ): Request.Builder = header("Cookie", kugouRequestCookie(cookie))
        .header("User-Agent", KUGOU_UA)
        .header("dfid", dfid)
        .header("clienttime", now)
        .header("mid", mid)
        .header("kg-rc", "1")
        .header("kg-thash", "5d816a0")
        .header("kg-rec", "1")
        .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")

    private fun buildKugouResolution(
        song: Song,
        root: JsonObject,
        playbackUrl: String,
        requestedQuality: PlaybackQuality,
        candidate: KugouHashCandidate,
        scopedNode: JsonObject = root,
    ): RemoteMusicRepository.PlaybackResolution {
        val artwork = findString(scopedNode, setOf("img", "image", "album_img", "cover"))
            ?: findString(root, setOf("img", "image", "album_img", "cover"))
        val normalizedArtwork = artwork?.replace("{size}", "500")?.let(::https)
        val isTrial = isKugouTrialResponse(scopedNode, song.durationMs)
        val bitrate = kugouReportedBitrate(scopedNode).takeIf { it > 0L } ?: kugouReportedBitrate(root)
        val resolvedQuality = inferKugouReportedQuality(scopedNode, bitrate, candidate)
        return RemoteMusicRepository.PlaybackResolution(
            song.copy(
                remoteStreamUrl = playbackUrl,
                remoteArtworkUrl = normalizedArtwork ?: song.remoteArtworkUrl,
                isTrial = isTrial,
            ).withPlaybackQuality(
                requested = requestedQuality,
                resolved = resolvedQuality,
                bitrate = bitrate.takeIf { it > 0L } ?: resolvedQuality.nominalBitrate(),
            ),
            message = if (isTrial) "酷狗音乐当前提供试听片段" else null,
        )
    }

    private fun resolveKugouAuthenticated(
        song: Song,
        candidate: KugouHashCandidate,
        cookie: String,
        requestedQuality: PlaybackQuality,
        fallbackIndex: Int,
        cancellationJob: Job?,
        onAuthExpired: () -> Unit = {},
    ): RemoteMusicRepository.PlaybackResolution? {
        val auth = runCatching { kugouAuth(cookie) }.getOrNull() ?: return null
        val edition = auth.edition
        val token = auth.token
        val userId = auth.userId
        val mid = auth.mid
        if (token.isBlank() || userId.isBlank() || mid.isBlank()) return null
        val now = System.currentTimeMillis().div(1000).toString()
        val playbackVersion = if (edition == KugouClientEdition.CONCEPT) "11440" else "11430"
        val protocolVersion = if (edition == KugouClientEdition.CONCEPT) "11436" else playbackVersion
        val params = linkedMapOf(
            "dfid" to auth.dfid, "mid" to mid, "uuid" to "-", "appid" to edition.appId,
            "clientver" to playbackVersion, "clienttime" to now, "token" to token, "userid" to userId,
            "album_id" to song.platformData["album_id"].orEmpty().ifBlank { "0" }, "area_code" to "1",
            "hash" to candidate.hash, "ssa_flag" to "is_fromtrack", "version" to protocolVersion,
            "page_id" to edition.playbackPage, "quality" to candidate.apiQuality,
            "album_audio_id" to song.platformData["album_audio_id"].orEmpty().ifBlank { "0" },
            "behavior" to "play", "pid" to edition.playbackPid, "cmd" to "26", "pidversion" to "3001",
            "IsFreePart" to "0", "ppage_id" to edition.playbackParentPages, "cdnBackup" to "1",
            "kcard" to "0", "module" to "",
        )
        params["key"] = md5(candidate.hash + edition.playbackKeySalt + edition.appId + mid + userId)
        params["signature"] = kugouAndroidSignature(params, "", edition.androidSalt)
        val endpoint = "https://gateway.kugou.com/v5/url".toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder().url(endpoint).get()
            .header("x-router", "trackercdn.kugou.com")
            .kugouMobileHeaders(cookie, params["dfid"].orEmpty(), now, mid)
            .build()
        val root = executeJson(request, cancellationJob)
        val playbackUrl = findUrl(root)
        logKugouQuality(
            root = root,
            requestedQuality = requestedQuality,
            candidate = candidate,
            fallbackIndex = fallbackIndex,
            endpoint = "lite_v5",
            url = playbackUrl,
        )
        if (playbackUrl == null) {
            if (isKugouAuthExpired(root)) onAuthExpired()
            Log.i(
                "SongguoMusicPlayback",
                "Kugou v5 unavailable quality=${candidate.apiQuality} status=${root.string("status")} code=${root.string("error_code") ?: root.string("errcode")} error=${root.string("error")}",
            )
            return null
        }
        return buildKugouResolution(song, root, playbackUrl, requestedQuality, candidate)
    }

    /** Web/H5 tracker profile used by current Kugou clients when the Lite profile rejects a tier. */
    private fun resolveKugouH5(
        song: Song,
        candidate: KugouHashCandidate,
        cookie: String,
        requestedQuality: PlaybackQuality,
        fallbackIndex: Int,
        cancellationJob: Job?,
    ): RemoteMusicRepository.PlaybackResolution? {
        val auth = runCatching { kugouAuth(cookie) }.getOrNull() ?: return null
        val token = auth.token
        val userId = auth.userId
        val mid = auth.mid
        if (token.isBlank() || userId.isBlank() || mid.isBlank()) return null
        val now = System.currentTimeMillis().toString()
        val params = linkedMapOf(
            "srcappid" to KUGOU_H5_SRC_APPID,
            "clientver" to KUGOU_H5_CLIENTVER,
            "clienttime" to now,
            "mid" to mid,
            "uuid" to now,
            "dfid" to auth.dfid,
            "appid" to KUGOU_WEB_APPID,
            "token" to token,
            "userid" to userId,
            "album_id" to song.platformData["album_id"].orEmpty().ifBlank { "0" },
            "area_code" to "1",
            "hash" to candidate.hash,
            "ssa_flag" to "is_fromtrack",
            "version" to "11430",
            "quality" to candidate.apiQuality,
            "album_audio_id" to song.platformData["album_audio_id"].orEmpty().ifBlank { "0" },
            "behavior" to "play",
            "pid" to "2",
            "cmd" to "26",
            "pidversion" to "3001",
            "IsFreePart" to "0",
            "cdnBackup" to "1",
            "module" to "",
        )
        params["key"] = md5(candidate.hash + KUGOU_SIGN_KEY_SALT + KUGOU_WEB_APPID + mid + userId)
        val signText = params.entries.sortedBy { it.key }.joinToString("") { "${it.key}=${it.value}" }
        params["signature"] = md5(KUGOU_H5_SIGN + signText + KUGOU_H5_SIGN)
        val endpoint = "https://gateway.kugou.com/v5/url".toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder()
            .url(endpoint)
            .get()
            .header("Referer", "https://www.kugou.com/")
            .header("User-Agent", KUGOU_H5_UA)
            .header("x-router", "trackercdn.kugou.com")
            .header("Cookie", kugouRequestCookie(cookie))
            .build()
        val root = executeJson(request, cancellationJob)
        val playbackUrl = findUrl(root)
        logKugouQuality(
            root = root,
            requestedQuality = requestedQuality,
            candidate = candidate,
            fallbackIndex = fallbackIndex,
            endpoint = "h5_v5",
            url = playbackUrl,
        )
        if (playbackUrl == null) return null
        return buildKugouResolution(song, root, playbackUrl, requestedQuality, candidate)
    }

    private fun resolveKugouPrivileged(
        song: Song,
        candidate: KugouHashCandidate,
        cookie: String,
        requestedQuality: PlaybackQuality,
        fallbackIndex: Int,
        liveVipType: Int? = null,
        cancellationJob: Job?,
        onAuthExpired: () -> Unit = {},
    ): RemoteMusicRepository.PlaybackResolution? {
        val values = cookieMap(cookie)
        val auth = runCatching { kugouAuth(cookie) }.getOrNull() ?: return null
        val edition = auth.edition
        val token = auth.token
        val userId = auth.userId
        val mid = auth.mid
        if (token.isBlank() || userId.isBlank() || mid.isBlank()) return null
        val nowMs = System.currentTimeMillis()
        val now = nowMs.div(1_000).toString()
        val dfid = auth.dfid
        val albumAudioId = song.platformData["album_audio_id"]
            ?: song.platformData["audio_id"] ?: "0"
        val cookieVip = values["vip_type"] ?: values["vipType"]
        val vipType = when {
            liveVipType != null && liveVipType > 0 -> liveVipType.toString()
            !cookieVip.isNullOrBlank() -> cookieVip
            else -> "0"
        }
        val body = buildJsonObject {
            put("area_code", "1"); put("behavior", "play")
            put("qualities", buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive(candidate.privilegedQuality))
            })
            put("resource", buildJsonObject {
                put("album_audio_id", albumAudioId); put("collect_list_id", "3")
                put("collect_time", nowMs); put("hash", candidate.hash); put("id", 0)
                put("page_id", 1); put("type", "audio")
            })
            put("token", token)
            put("tracker_param", buildJsonObject {
                put("all_m", 1); put("auth", ""); put("is_free_part", 0)
                put("key", md5(candidate.hash + edition.playbackKeySalt + edition.appId + mid + userId))
                put("module_id", 0); put("need_climax", 1); put("need_xcdn", 1); put("open_time", "")
                put("pid", edition.playbackPid); put("pidversion", "3001"); put("priv_vip_type", vipType)
                put("viptoken", values["vip_token"] ?: values["viptoken"].orEmpty())
            })
            put("userid", userId)
            put("vip", vipType)
        }
        val params = linkedMapOf(
            "dfid" to dfid, "mid" to mid, "uuid" to "-", "appid" to edition.appId,
            "clientver" to edition.clientVersion, "clienttime" to now, "token" to token, "userid" to userId,
        )
        params["signature"] = kugouAndroidSignature(params, body.toString(), edition.androidSalt)
        val endpoint = "https://tracker.kugou.com/v6/priv_url".toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder().url(endpoint).post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .kugouMobileHeaders(cookie, dfid, now, mid)
            .build()
        val root = executeJson(request, cancellationJob)
        val statusOk = (root.long("status") ?: 1L) == 1L && (root.long("error_code") ?: root.long("errcode") ?: 0L) == 0L
        val playbackMatch = if (statusOk) extractKugouPlaybackMatch(root) else null
        val playbackUrl = playbackMatch?.first
        val scopedNode = playbackMatch?.second ?: root
        logKugouQuality(
            root = scopedNode,
            requestedQuality = requestedQuality,
            candidate = candidate,
            fallbackIndex = fallbackIndex,
            endpoint = "priv_v6",
            url = playbackUrl,
        )
        if (playbackUrl == null) {
            if (isKugouAuthExpired(root)) onAuthExpired()
            Log.i(
                "SongguoMusicPlayback",
                "Kugou v6 unavailable status=${root.string("status")} code=${root.string("error_code") ?: root.string("errcode")} error=${root.string("error")}",
            )
            return null
        }
        return buildKugouResolution(song, root, playbackUrl, requestedQuality, candidate, scopedNode = scopedNode)
    }

    /** Extracts playback URL from both v5/url (`data` object/root) and v6/priv_url (`data` array). */
    internal fun findUrl(element: kotlinx.serialization.json.JsonElement): String? =
        extractKugouPlaybackUrl(element)

    private fun findString(element: kotlinx.serialization.json.JsonElement, keys: Set<String>): String? = when (element) {
        is JsonObject -> keys.firstNotNullOfOrNull { key ->
            (element[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        } ?: element.values.firstNotNullOfOrNull { findString(it, keys) }
        is JsonArray -> element.firstNotNullOfOrNull { findString(it, keys) }
        else -> null
    }

    private fun findLong(element: kotlinx.serialization.json.JsonElement, keys: Set<String>): Long? = when (element) {
        is JsonObject -> keys.firstNotNullOfOrNull { key ->
            val prim = element[key] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
            prim.longOrNull ?: prim.contentOrNull?.toLongOrNull()
        } ?: element.values.firstNotNullOfOrNull { findLong(it, keys) }
        is JsonArray -> element.firstNotNullOfOrNull { findLong(it, keys) }
        else -> null
    }

    private fun isKugouTrialResponse(root: JsonObject, fullDurationMs: Long): Boolean =
        detectKugouTrialResponse(root, fullDurationMs)

    private fun kugouReportedBitrate(root: JsonObject): Long {
        val raw = findLong(root, setOf("bitrate", "bitRate", "bit_rate", "Bitrate", "BitRate", "br")) ?: 0L
        return if (raw in 1L..9_999L) raw * 1_000L else raw
    }

    private fun inferKugouReportedQuality(
        root: JsonObject,
        bitrate: Long,
        candidate: KugouHashCandidate,
    ): PlaybackQuality {
        val reported = findString(
            root,
            setOf("quality", "quality_level", "qualityLevel", "level"),
        )?.trim()?.lowercase()
        val ext = findString(root, setOf("extName", "ext_name", "format", "file_type", "ext"))?.trim()?.lowercase()
        val mapped = when (reported) {
            "viper_tape", "jymaster", "master" -> PlaybackQuality.JYMASTER
            "viper_clear", "viper_super", "clear" -> PlaybackQuality.VIVID
            "viper_atmos", "atmos", "panorama" -> PlaybackQuality.SKY
            "high", "hires", "hi_res", "hi-res", "res" -> PlaybackQuality.HI_RES
            "flac", "lossless", "sq" -> PlaybackQuality.LOSSLESS
            "320", "exhigh", "hq" -> PlaybackQuality.HIGH
            "128", "standard", "normal", "std" -> PlaybackQuality.STANDARD
            else -> null
        }
        if (mapped != null) return mapped
        // Guard against silent tracker downgrade across all lossy containers (mp3/m4a/aac/ogg).
        val lossyExt = ext in setOf("mp3", "m4a", "aac", "ogg")
        if (lossyExt && bitrate in 1L..192_000L &&
            playbackQualityRank(MusicSource.KUGOU, candidate.quality) > playbackQualityRank(MusicSource.KUGOU, PlaybackQuality.STANDARD)
        ) {
            return PlaybackQuality.STANDARD
        }
        if (lossyExt && bitrate in 193_000L..400_000L &&
            playbackQualityRank(MusicSource.KUGOU, candidate.quality) > playbackQualityRank(MusicSource.KUGOU, PlaybackQuality.HIGH)
        ) {
            return PlaybackQuality.HIGH
        }
        return candidate.quality
    }

    private fun logKugouQuality(
        root: JsonObject,
        requestedQuality: PlaybackQuality,
        candidate: KugouHashCandidate,
        fallbackIndex: Int,
        endpoint: String,
        url: String?,
    ) {
        val reported = findString(root, setOf("quality", "quality_level", "qualityLevel", "level"))
        val codec = findString(root, setOf("format", "file_type", "ext", "codec"))
        val bitrate = kugouReportedBitrate(root)
        val host = url?.toHttpUrlOrNull()?.host.orEmpty().ifBlank { "none" }
        Log.i(
            "SongguoMusicQuality",
            "event=resolve source=KUGOU requested=${requestedQuality.name} " +
                "candidate=${candidate.quality.name} apiQuality=${candidate.apiQuality} " +
                "fallbackIndex=$fallbackIndex endpoint=$endpoint reportedLevel=${reported ?: "none"} " +
                "reportedBr=$bitrate codec=${codec ?: "none"} " +
                "status=${root.string("status") ?: "none"} " +
                "errorCode=${root.string("error_code") ?: root.string("errcode") ?: "none"} " +
                "urlPresent=${url != null} urlHost=$host authPresent=true " +
                "result=${if (url == null) "unavailable" else "available"}",
        )
    }

    private fun qqUin(cookie: String?): String {
        val values = cookieMap(cookie.orEmpty())
        return listOf(
            "musicid", "str_musicid", "uin", "qqmusic_uin", "wxuin", "userid",
            "p_uin", "luin", "ptui_loginuin",
        ).firstNotNullOfOrNull { key -> normalizeQqNumericUin(values[key]) } ?: "0"
    }

    private fun qqAllUins(cookie: String?): Set<String> = extractQqAllUins(cookie)

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name())
    private fun md5(value: String) = MessageDigest.getInstance("MD5").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private fun https(value: String): String =
        if (value.startsWith("http://")) "https://${value.removePrefix("http://")}" else value

    private companion object {
        const val QQ_API = "https://u.y.qq.com/cgi-bin/musicu.fcg"
        const val QQ_WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
        const val WEB_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val KUGOU_UA = "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi"
        const val KUGOU_WEB_APPID = "1014"
        const val KUGOU_H5_SRC_APPID = "2919"
        const val KUGOU_H5_CLIENTVER = "20000"
        const val KUGOU_SIGN_KEY_SALT = "57ae12eb6890223e355ccfcb74edf70d"
        const val KUGOU_H5_SIGN = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
        const val KUGOU_H5_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }
}

/**
 * Pure parser for Kugou v5/url (`data` object/root) and v6/priv_url (`data` array with
 * `info.url` / `relate_goods[*].info.url`). Returns both the playback URL and the exact
 * JSON object node that owns that URL so metadata/trial detection never bleeds from sibling items.
 */
internal fun extractKugouPlaybackMatch(element: kotlinx.serialization.json.JsonElement): Pair<String, JsonObject>? {
    val root = element as? JsonObject ?: return null
    fun pick(container: JsonObject?): String? {
        if (container == null) return null
        return listOf("url", "play_url", "backupUrl", "play_backup_url", "backup_url")
            .firstNotNullOfOrNull { key ->
                when (val value = container[key]) {
                    is JsonArray -> value.firstNotNullOfOrNull {
                        (it as? JsonPrimitive)?.contentOrNull
                    }
                    is JsonPrimitive -> value.contentOrNull
                    else -> null
                }?.replace("\\/", "/")?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            }
    }
    pick(root)?.let { return it to root }
    when (val data = root["data"]) {
        is JsonObject -> pick(data)?.let { return it to data }
        is JsonArray -> {
            for (entry in data) {
                val obj = entry as? JsonObject ?: continue
                pick(obj)?.let { return it to obj }
                val info = obj["info"] as? JsonObject
                pick(info)?.let { return it to obj }
                (obj["relate_goods"] as? JsonArray)?.forEach { related ->
                    val relObj = related as? JsonObject ?: return@forEach
                    pick(relObj)?.let { return it to relObj }
                    val relInfo = relObj["info"] as? JsonObject
                    pick(relInfo)?.let { return it to relObj }
                }
            }
        }
        else -> Unit
    }
    return null
}

internal fun extractKugouPlaybackUrl(element: kotlinx.serialization.json.JsonElement): String? =
    extractKugouPlaybackMatch(element)?.first

/**
 * Detects Kugou 60-second trial clips across `v5/url`, `h5_v5`, `v6/priv_url`, and legacy
 * `getSongInfo.php` responses (`is_free_part`, `free_part`, `fail_process == 4`, or clipped duration).
 */
internal fun detectKugouTrialResponse(root: JsonObject, fullDurationMs: Long): Boolean {
    fun scanLong(el: kotlinx.serialization.json.JsonElement, keys: Set<String>): Long? = when (el) {
        is JsonObject -> keys.firstNotNullOfOrNull { key ->
            val prim = el[key] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
            prim.longOrNull ?: prim.contentOrNull?.toLongOrNull()
        } ?: el.values.firstNotNullOfOrNull { scanLong(it, keys) }
        is JsonArray -> el.firstNotNullOfOrNull { scanLong(it, keys) }
        else -> null
    }
    if ((scanLong(root, setOf("is_free_part", "free_part", "isFreePart")) ?: 0L) == 1L) return true
    if ((scanLong(root, setOf("fail_process")) ?: 0L) == 4L) return true
    val reportedSec = scanLong(root, setOf("timeLength", "time_length", "timelength")) ?: 0L
    if (reportedSec in 15L..90L && fullDurationMs >= 100_000L && reportedSec * 1_000L < fullDurationMs - 30_000L) {
        return true
    }
    return false
}

/**
 * Distinguishes a genuine trial echo on a different SIP / ephemeral query string from a full VIP
 * stream that shares the same base filename path (e.g. `C400<mid>.m4a`) with a different `fromtag`.
 */
internal fun isQqTrialEchoOfPreview(full: HttpUrl, previews: List<HttpUrl>): Boolean =
    previews.any { preview ->
        if (preview == full) return@any true
        if (preview.encodedPath != full.encodedPath) return@any false
        val fullTag = full.queryParameter("fromtag")?.trim()?.takeIf(String::isNotEmpty)
        val previewTag = preview.queryParameter("fromtag")?.trim()?.takeIf(String::isNotEmpty)
        fullTag == null || previewTag == null || fullTag == previewTag
    }

/**
 * Resolves `comm.tmeLoginType` (`1` = WeChat, `2` = QQ) without inverting cookie `login_type`
 * (`1` = QQ, `2` = WeChat). Key prefix (`W_X` / `Q_H_L_`) is authoritative when present.
 */
internal fun resolveQqTmeLoginType(cookieValues: Map<String, String>, musicKey: String?): String = when {
    musicKey?.startsWith("W_X", ignoreCase = true) == true -> "1"
    musicKey?.startsWith("Q_H_L_", ignoreCase = true) == true -> "2"
    !cookieValues["wxuin"].isNullOrBlank() -> "1"
    cookieValues["tmeLoginType"] in setOf("1", "2") -> cookieValues.getValue("tmeLoginType")
    cookieValues["login_type"] == "2" -> "1"
    cookieValues["login_type"] == "1" -> "2"
    else -> "2"
}

internal fun normalizeQqNumericUin(raw: String?): String? {
    val trimmed = raw?.trim()?.trimStart { it == 'o' || it == 'O' } ?: return null
    if (trimmed.isEmpty() || !trimmed.all { it in '0'..'9' }) return null
    return trimmed.trimStart('0').takeIf(String::isNotEmpty)
}

internal fun extractQqAllUins(cookie: String?): Set<String> {
    val values = cookieMap(cookie.orEmpty())
    return listOf(
        "musicid", "str_musicid", "uin", "qqmusic_uin", "wxuin", "userid",
        "p_uin", "luin", "ptui_loginuin", "pt2gguin", "superuin",
    ).mapNotNull { key -> normalizeQqNumericUin(values[key]) }.toSet()
}
