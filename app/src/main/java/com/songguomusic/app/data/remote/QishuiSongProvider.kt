package com.songguomusic.app.data.remote

import android.util.Log
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.defaultPlaybackQuality
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.model.playbackQualityLongLabel
import com.songguomusic.app.data.model.playbackQualityOptions
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.model.withPlaybackQualityAvailability
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

internal object QishuiSongProvider {
    const val AUDIO_UNAVAILABLE = "汽水音乐暂未提供这首歌曲的播放地址"
    const val ENCRYPTED_ONLY_UNAVAILABLE = "汽水音乐此曲仅提供加密流，暂不支持站内直接播放"
    internal const val QISHUI_STREAM_TYPE_KEY = "qishui_stream_type"
    private const val QUALITY_LOG_TAG = "SongguoMusicQuality"
    private const val MAX_AUDIO_BYTES = 128L * 1024L * 1024L
    private const val WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"

    private val searchEndpoint = "https://api-vehicle.volcengine.com/v2/search/type".toHttpUrl()
    private val trackV2PlaybackEndpoint = "https://api.qishui.com/luna/h5/track_v2".toHttpUrl()
    private val primaryPlaybackEndpoint = "https://api.qishui.com/luna/h5/seo_track".toHttpUrl()
    private val fallbackPlaybackEndpoint = "https://beta-luna.douyin.com/luna/h5/seo_track".toHttpUrl()
    private val allowedMediaDomains = listOf(
        "qishui.com", "douyinvod.com", "byteimg.com", "bytegecko.com",
        "zjcdn.com", "pstatp.com", "snssdk.com",
    )

    suspend fun search(calls: Call.Factory, json: Json, query: String, limit: Int, offset: Int): CatalogPage<Song> {
        val size = limit.coerceIn(1, 30)
        val start = offset.coerceAtLeast(0)
        val url = searchEndpoint.newBuilder()
            .addQueryParameter("keyword", query)
            .addQueryParameter("search_type", "music")
            .addQueryParameter("limit", size.toString())
            .addQueryParameter("real_offset", start.toString())
            .addQueryParameter("search_source", "qishui")
            .build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "SongguoMusic")
            .build()
        return calls.newCall(request).readCancellable { response ->
            if (!response.isSuccessful) throw CatalogLoadException("汽水音乐搜索失败（HTTP ${response.code}）")
            val root = try {
                json.parseToJsonElement(response.body.string()) as? JsonObject
            } catch (_: SerializationException) {
                null
            } ?: throw CatalogLoadException("汽水音乐返回的歌曲搜索结果不完整，请重试")
            parseQishuiSongSearchPage(root, start, size)
        }
    }

    fun playbackUnavailableReason(song: Song): String? = when {
        song.source != MusicSource.QISHUI -> null
        song.remoteId?.let(::isQishuiCatalogId) != true -> "缺少有效的汽水曲目标识，无法定位这首歌"
        else -> null
    }

    /**
     * Resolves Qishui playback exclusively from official unencrypted server grants.
     * Uses lightweight `/luna/h5/track_v2` first (~11x smaller than `/luna/h5/seo_track`),
     * falling back to `seo_track` only on transport/HTTP/payload failure.
     * Never decrypts DRM/CENC streams, never bypasses VIP/copyright limits, and never
     * forwards account cookies to CDN media hosts or anonymous fallback hosts.
     */
    suspend fun resolve(
        calls: Call.Factory,
        json: Json,
        song: Song,
        requestedQuality: PlaybackQuality = defaultPlaybackQuality(MusicSource.QISHUI),
        cookie: String? = null,
    ): RemoteMusicRepository.PlaybackResolution {
        playbackUnavailableReason(song)?.let { reason ->
            return RemoteMusicRepository.PlaybackResolution(song = null, message = reason)
        }
        val trackId = requireNotNull(song.remoteId)
        val normalizedQuality = normalizePlaybackQuality(MusicSource.QISHUI, requestedQuality)
        val authCookie = cookie?.trim()?.takeIf(String::isNotBlank)
        val attempts = listOf(
            trackV2PlaybackEndpoint to authCookie,
            primaryPlaybackEndpoint to authCookie,
            fallbackPlaybackEndpoint to null,
        )
        var lastResolution: RemoteMusicRepository.PlaybackResolution? = null
        for ((endpoint, endpointCookie) in attempts) {
            val url = endpoint.newBuilder()
                .addQueryParameter("device_platform", "web")
                .addQueryParameter("track_id", trackId)
                .addQueryParameter("id", trackId)
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json,text/plain,*/*")
                .header("User-Agent", WEB_USER_AGENT)
                .apply {
                    // Only attach Qishui cookies to first-party api.qishui.com.
                    if (endpointCookie != null && endpoint.host == "api.qishui.com") {
                        header("Cookie", endpointCookie)
                    }
                }
                .get()
                .build()
            val parsed = try {
                calls.newCall(request).readCancellable { response ->
                    val code = response.code
                    if (!response.isSuccessful) {
                        logResolution(
                            trackId = trackId, host = endpoint.host, path = endpoint.encodedPath,
                            httpCode = code, requested = normalizedQuality,
                            resolved = null, bitrate = null, codec = null, preview = false,
                            authPresent = endpointCookie != null, result = "http_error",
                        )
                        val message = when (code) {
                            429 -> "汽水音乐请求频率受限，请稍后重试"
                            else -> "汽水音乐播放地址获取失败（HTTP $code）"
                        }
                        return@readCancellable RemoteMusicRepository.PlaybackResolution(null, message)
                    }
                    val body = response.body.string()
                    val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    if (root == null) {
                        logResolution(
                            trackId = trackId, host = endpoint.host, path = endpoint.encodedPath,
                            httpCode = code, requested = normalizedQuality,
                            resolved = null, bitrate = null, codec = null, preview = false,
                            authPresent = endpointCookie != null, result = "invalid_json",
                        )
                        return@readCancellable RemoteMusicRepository.PlaybackResolution(null, "汽水音乐返回的播放资料不完整，请重试")
                    }
                    val stats = inspectTrackPlayerStats(root, json)
                    parsePlaybackResponse(song, normalizedQuality, root, json).also { resolution ->
                        val resolvedSong = resolution.song
                        logResolution(
                            trackId = trackId,
                            host = endpoint.host,
                            path = endpoint.encodedPath,
                            httpCode = code,
                            requested = normalizedQuality,
                            resolved = resolvedSong?.platformData?.get("playback_resolved_quality"),
                            bitrate = resolvedSong?.platformData?.get("playback_quality_bitrate")?.toLongOrNull(),
                            codec = resolvedSong?.platformData?.get(QISHUI_STREAM_TYPE_KEY),
                            preview = resolvedSong?.isTrial == true,
                            authPresent = endpointCookie != null,
                            result = if (resolvedSong != null) "available" else "unavailable",
                            modelType = stats.modelType,
                            videoDurMs = stats.videoDurationMs,
                            trackDurMs = stats.trackDurationMs,
                            plainCount = stats.plainCount,
                            encryptedCount = stats.encryptedCount,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                logResolution(
                    trackId = trackId, host = endpoint.host, path = endpoint.encodedPath,
                    httpCode = 0, requested = normalizedQuality,
                    resolved = null, bitrate = null, codec = null, preview = false,
                    authPresent = endpointCookie != null, result = "transport_error",
                )
                RemoteMusicRepository.PlaybackResolution(null, "汽水音乐连接失败，请稍后重试")
            }
            if (parsed.song != null) return parsed
            lastResolution = parsed
            // Do not query the anonymous fallback host if first-party explicitly returned an unavailable/encrypted track.
            if (endpoint == primaryPlaybackEndpoint && parsed.observedSong != null) return parsed
        }
        return lastResolution ?: RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE)
    }

    internal fun isAllowedMediaUrl(raw: String?): Boolean {
        if (raw.isNullOrBlank() || raw.length > 65536 || raw.any { it.code < 0x21 || it.code > 0x7e }) return false
        val url = raw.toHttpUrlOrNull() ?: return false
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.port != 443 || url.fragment != null) {
            return false
        }
        val host = url.host.lowercase()
        if (host == "api.qishui.com") return false
        return allowedMediaDomains.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    private data class Candidate(
        val url: String,
        val codec: String,
        val streamType: String,
        val quality: PlaybackQuality,
        val bitrate: Long,
        val lowFallback: Boolean,
    )

    internal fun parsePlaybackResponse(
        song: Song,
        requestedQuality: PlaybackQuality,
        root: JsonObject,
        json: Json,
    ): RemoteMusicRepository.PlaybackResolution {
        val trackId = song.remoteId?.takeIf(::isQishuiCatalogId)
            ?: return RemoteMusicRepository.PlaybackResolution(null, "缺少有效的汽水曲目标识，无法定位这首歌")
        try {
            qishuiBusinessSuccess(root)
        } catch (rejected: QishuiBusinessRejection) {
            return RemoteMusicRepository.PlaybackResolution(null, rejected.message ?: AUDIO_UNAVAILABLE)
        } catch (_: IllegalStateException) {
            return RemoteMusicRepository.PlaybackResolution(null, "汽水音乐返回的播放状态无效，请重试")
        }

        val seoTrack = root["seo_track"] as? JsonObject
        val track = (seoTrack?.get("track") as? JsonObject) ?: (root["track"] as? JsonObject)
        val returnedId = track?.primitiveText("id")
        if (returnedId != null && returnedId != trackId) {
            return RemoteMusicRepository.PlaybackResolution(null, "汽水音乐返回的曲目信息与所选歌曲不符，请重试")
        }
        val viewOnly = (track?.get("display_hint") as? JsonObject)?.primitiveText("view_only_msg")
            ?.takeIf { it.length <= 120 && it.none { c -> c.isISOControl() || c == '<' || c == '>' } && "://" !in it }
        val status = track?.primitiveLong("status")
        if (viewOnly != null) {
            return RemoteMusicRepository.PlaybackResolution(null, viewOnly, observedSong = song)
        }
        if (status != null && status != 0L) {
            return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)
        }

        val trackPlayer = (root["track_player"] as? JsonObject) ?: (seoTrack?.get("track_player") as? JsonObject)
            ?: return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)
        val rawModel = trackPlayer["video_model"]
        val model = when (rawModel) {
            is JsonObject -> rawModel
            is JsonPrimitive -> rawModel.contentOrNull?.takeIf(String::isNotBlank)?.let {
                runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull()
            }
            else -> null
        } ?: return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)

        val videoDurationSec = model.primitiveDouble("video_duration")?.takeIf { it.isFinite() && it > 0.0 && it <= 86_400.0 }
            ?: return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)
        val videoList = model["video_list"] as? JsonArray
            ?: return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)

        val trackDurationMs = track?.primitiveLong("duration")?.takeIf { it > 0L } ?: song.durationMs
        val videoDurationMs = (videoDurationSec * 1_000.0).roundToLong()
        val modelType = trackPlayer.primitiveLong("video_model_type")
        val isPreview = (trackDurationMs > 0L && videoDurationMs + 2_000L < trackDurationMs) ||
            trackPlayer.primitiveFlag("is_preview") == true ||
            model.primitiveFlag("is_preview") == true ||
            modelType == 2L

        var sawEncrypted = false
        val candidates = mutableListOf<Candidate>()
        for (item in videoList) {
            val row = item as? JsonObject ?: continue
            val meta = row["video_meta"] as? JsonObject ?: continue
            val encrypt = row["encrypt_info"] as? JsonObject
            val spadeA = encrypt?.primitiveText("spade_a")
            if (!spadeA.isNullOrBlank()) {
                sawEncrypted = true
                continue
            }
            val url = listOf(row.primitiveText("main_url"), row.primitiveText("backup_url"))
                .firstOrNull(::isAllowedMediaUrl) ?: continue
            val codec = meta.primitiveText("codec_type")?.lowercase() ?: continue
            if (codec !in setOf("aac", "flac", "mp3")) continue
            val size = meta.primitiveLong("size")
            if (size != null && (size < 0L || size > MAX_AUDIO_BYTES)) continue
            val bitrate = meta.primitiveLong("bitrate")?.takeIf { it >= 0L } ?: 0L
            val rawQuality = meta.primitiveText("quality")?.lowercase().orEmpty()
            val mapped = mapCandidateQuality(codec, rawQuality, bitrate) ?: continue
            val streamType = when (codec) {
                "aac" -> "m4a"
                "flac" -> "flac"
                else -> "mp3"
            }
            candidates += Candidate(
                url = url,
                codec = codec,
                streamType = streamType,
                quality = mapped.first,
                bitrate = bitrate,
                lowFallback = mapped.second,
            )
        }
        if (candidates.isEmpty()) {
            val message = when {
                sawEncrypted -> ENCRYPTED_ONLY_UNAVAILABLE
                isPreview -> "汽水音乐当前仅提供试听，且未返回可播片段"
                else -> AUDIO_UNAVAILABLE
            }
            return RemoteMusicRepository.PlaybackResolution(null, message, observedSong = song)
        }

        val normalizedRequested = normalizePlaybackQuality(MusicSource.QISHUI, requestedQuality)
        val nonLowCandidates = candidates.filterNot(Candidate::lowFallback)
        val pool = nonLowCandidates.ifEmpty { candidates }
        val sorted = pool.sortedWith(
            compareBy<Candidate>({ it.quality.rank }, { !it.lowFallback }, { it.bitrate }),
        )
        val selected = sorted.lastOrNull { it.quality.rank <= normalizedRequested.rank } ?: sorted.first()

        val allOptions = playbackQualityOptions(MusicSource.QISHUI).map { it.quality }
        val availableQualities = nonLowCandidates.mapTo(linkedSetOf(), Candidate::quality)
            .ifEmpty { linkedSetOf(selected.quality) }
        val unavailableQualities = allOptions.filterNot(availableQualities::contains)

        val effectiveDurationMs = when {
            isPreview && videoDurationMs > 0L -> videoDurationMs
            trackDurationMs > 0L -> trackDurationMs
            videoDurationMs > 0L -> videoDurationMs
            else -> song.durationMs
        }
        val artwork = song.remoteArtworkUrl ?: (track?.get("album") as? JsonObject)?.let { album ->
            qishuiArtwork(album["url_cover"] ?: album["cover_url"])
        }
        val playable = song.copy(
            remoteStreamUrl = selected.url,
            remoteHeaders = mapOf("User-Agent" to WEB_USER_AGENT),
            remoteArtworkUrl = artwork,
            durationMs = effectiveDurationMs,
            externalPlaybackUri = null,
            isTrial = isPreview,
            platformData = song.platformData + (QISHUI_STREAM_TYPE_KEY to selected.streamType),
        ).withPlaybackQuality(
            requested = normalizedRequested,
            resolved = selected.quality,
            bitrate = selected.bitrate.coerceAtLeast(0L),
        ).withPlaybackQualityAvailability(
            available = availableQualities,
            unavailable = unavailableQualities,
        )

        val notices = buildList {
            if (isPreview) {
                val seconds = (videoDurationMs / 1_000L).coerceAtLeast(1L)
                add("汽水音乐网页接口当前仅提供 ${seconds} 秒试听片段")
            } else if (selected.quality.rank < normalizedRequested.rank) {
                add("当前歌曲已使用${playbackQualityLongLabel(MusicSource.QISHUI, selected.quality)}")
            }
        }
        return RemoteMusicRepository.PlaybackResolution(
            song = playable,
            message = notices.takeIf { it.isNotEmpty() }?.joinToString("；"),
            observedSong = playable,
        )
    }

    private fun mapCandidateQuality(codec: String, rawQuality: String, bitrate: Long): Pair<PlaybackQuality, Boolean>? {
        if (codec == "flac" || rawQuality == "lossless") {
            return if (codec == "flac") PlaybackQuality.LOSSLESS to false else null
        }
        return when (rawQuality) {
            "highest", "exhigh", "high", "hi_res", "hires", "spatial" -> PlaybackQuality.HIGH to false
            "higher", "standard" -> PlaybackQuality.STANDARD to false
            "medium", "low" -> PlaybackQuality.STANDARD to true
            "" -> when {
                bitrate > 192_000L -> PlaybackQuality.HIGH to false
                bitrate > 96_000L -> PlaybackQuality.STANDARD to false
                else -> PlaybackQuality.STANDARD to true
            }
            else -> null
        }
    }

    private data class TrackPlayerStats(
        val modelType: Long? = null,
        val videoDurationMs: Long? = null,
        val trackDurationMs: Long? = null,
        val plainCount: Int = 0,
        val encryptedCount: Int = 0,
    )

    private fun inspectTrackPlayerStats(root: JsonObject, json: Json): TrackPlayerStats {
        val seoTrack = root["seo_track"] as? JsonObject
        val track = (seoTrack?.get("track") as? JsonObject) ?: (root["track"] as? JsonObject)
        val trackPlayer = (root["track_player"] as? JsonObject) ?: (seoTrack?.get("track_player") as? JsonObject)
            ?: return TrackPlayerStats(trackDurationMs = track?.primitiveLong("duration"))
        val rawModel = trackPlayer["video_model"]
        val model = when (rawModel) {
            is JsonObject -> rawModel
            is JsonPrimitive -> rawModel.contentOrNull?.takeIf(String::isNotBlank)?.let {
                runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull()
            }
            else -> null
        }
        val list = model?.get("video_list") as? JsonArray
        var plain = 0
        var enc = 0
        list?.forEach { elem ->
            val row = elem as? JsonObject ?: return@forEach
            val spade = (row["encrypt_info"] as? JsonObject)?.primitiveText("spade_a")
            if (spade.isNullOrBlank()) plain++ else enc++
        }
        return TrackPlayerStats(
            modelType = trackPlayer.primitiveLong("video_model_type"),
            videoDurationMs = model?.primitiveDouble("video_duration")?.takeIf { it.isFinite() && it > 0.0 }?.times(1000.0)?.roundToLong(),
            trackDurationMs = track?.primitiveLong("duration"),
            plainCount = plain,
            encryptedCount = enc,
        )
    }

    private fun logResolution(
        trackId: String,
        host: String,
        path: String,
        httpCode: Int,
        requested: PlaybackQuality,
        resolved: String?,
        bitrate: Long?,
        codec: String?,
        preview: Boolean,
        authPresent: Boolean,
        result: String,
        modelType: Long? = null,
        videoDurMs: Long? = null,
        trackDurMs: Long? = null,
        plainCount: Int = 0,
        encryptedCount: Int = 0,
    ) {
        runCatching {
            Log.i(
                QUALITY_LOG_TAG,
                "event=resolve source=QISHUI trackId=$trackId host=$host path=$path httpCode=$httpCode " +
                    "requested=${requested.name} resolved=${resolved ?: "none"} bitrate=${bitrate ?: 0L} " +
                    "codec=${codec ?: "none"} trial=$preview modelType=${modelType ?: -1} " +
                    "videoDurMs=${videoDurMs ?: -1} trackDurMs=${trackDurMs ?: -1} " +
                    "plain=$plainCount enc=$encryptedCount authPresent=$authPresent result=$result",
            )
        }
    }
}

private fun JsonObject.primitiveText(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)

private fun JsonObject.primitiveLong(key: String): Long? =
    (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.trim()?.toLongOrNull() }

private fun JsonObject.primitiveDouble(key: String): Double? =
    (this[key] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.trim()?.toDoubleOrNull() }

private fun JsonObject.primitiveFlag(key: String): Boolean? = when ((this[key] as? JsonPrimitive)?.contentOrNull) {
    "true", "1" -> true
    "false", "0" -> false
    else -> null
}
