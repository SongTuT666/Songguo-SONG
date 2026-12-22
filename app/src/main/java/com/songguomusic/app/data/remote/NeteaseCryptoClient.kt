package com.songguomusic.app.data.remote

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.cache.FavoriteSnapshotStore
import com.songguomusic.app.data.cache.MetadataReadCoordinator
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.cache.MetadataResponseException
import com.songguomusic.app.data.cache.MetadataSnapshot
import com.songguomusic.app.data.cache.isTransientMetadataFailure
import com.songguomusic.app.data.cache.PlaylistCatalogDiskCache
import com.songguomusic.app.data.cache.PlaylistSongMemoryCache
import com.songguomusic.app.data.cache.PlaylistSongDiskCache
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.remote.catalog.toCatalogAlbum
import com.songguomusic.app.data.remote.catalog.toCatalogArtist
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.util.KeyedRequestLanes
import com.songguomusic.app.util.md5Hex
import com.songguomusic.app.util.toHexLower
import com.songguomusic.app.util.toHexUpper
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import java.security.MessageDigest
import java.net.URLEncoder
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.time.Instant
import java.time.LocalDate
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class QrCheckEnvelope(
    val body: NeteaseQrCheckResponse,
    val setCookies: List<String>,
)

/**
 * 二维码登录必须走网易云 EAPI。仅把 type 改成 1/3 后直连 /api 虽会返回 801，
 * 但扫码端会拒绝该 key。这里与 Mineradio 使用的 NeteaseCloudMusicApi 4.32.0
 * 保持一致：type=3、EAPI AES/ECB 参数、桌面设备头与同一 deviceId。
 */
internal class NeteaseCryptoClient(
    private val client: OkHttpClient,
    private val json: Json,
    private val oneShotWrites: Boolean = false,
) {
    private val deviceId = "songguo_${UUID.randomUUID().toString().replace("-", "")}" 

    suspend fun createKey(): NeteaseQrKeyResponse = withContext(Dispatchers.IO) {
        val response = eapiPost("/api/login/qrcode/unikey", buildJsonObject { put("type", JsonPrimitive(3)) })
        json.decodeFromString(response.first)
    }

    suspend fun check(key: String): QrCheckEnvelope = withContext(Dispatchers.IO) {
        val response = eapiPost(
            "/api/login/qrcode/client/login",
            buildJsonObject {
                put("key", JsonPrimitive(key))
                put("type", JsonPrimitive(3))
            },
        )
        QrCheckEnvelope(json.decodeFromString(response.first), response.second)
    }

    suspend fun setSongLiked(cookie: String, songId: Long, liked: Boolean): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            val body = weapiPost(
                path = "/api/radio/like",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("alg", JsonPrimitive("itembased"))
                    put("trackId", JsonPrimitive(songId))
                    put("like", JsonPrimitive(liked))
                    put("time", JsonPrimitive("3"))
                },
            )
            json.decodeFromString(body)
        }

    suspend fun setAlbumCollected(cookie: String, albumId: Long, desired: Boolean): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            json.decodeFromString(weapiPost(
                path = if (desired) "/api/album/sub" else "/api/album/unsub",
                sessionCookie = cookie,
                payload = buildJsonObject { put("id", JsonPrimitive(albumId)) },
            ))
        }

    suspend fun setArtistCollected(cookie: String, artistId: Long, desired: Boolean): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            json.decodeFromString(weapiPost(
                path = if (desired) "/api/artist/sub" else "/api/artist/unsub",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("artistId", JsonPrimitive(artistId))
                    put("artistIds", JsonPrimitive("[$artistId]"))
                },
            ))
        }

    suspend fun createPlaylist(cookie: String, name: String): NeteaseCreatePlaylistResponse =
        withContext(Dispatchers.IO) {
            val body = weapiPost(
                path = "/api/playlist/create",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("name", JsonPrimitive(name))
                    put("privacy", JsonPrimitive(0))
                    put("type", JsonPrimitive("NORMAL"))
                },
            )
            json.decodeFromString(body)
        }

    suspend fun deletePlaylist(cookie: String, playlistId: Long): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            val body = weapiPost(
                path = "/api/playlist/remove",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("ids", JsonPrimitive("[$playlistId]"))
                },
            )
            json.decodeFromString(body)
        }

    suspend fun collectionPage(cookie: String, artists: Boolean, offset: Int): JsonObject = withContext(Dispatchers.IO) {
        json.parseToJsonElement(weapiPost(
            if (artists) "/api/artist/sublist" else "/api/album/sublist", cookie,
            buildJsonObject { put("offset", JsonPrimitive(offset)); put("limit", JsonPrimitive(100)); put("total", JsonPrimitive(true)) },
        )) as? JsonObject ?: error("网易云返回格式无效")
    }

    suspend fun subscribePlaylist(cookie: String, playlistId: Long): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            val body = eapiPost(
                path = "/api/playlist/subscribe",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("id", JsonPrimitive(playlistId))
                },
            ).first
            json.decodeFromString(body)
        }

    suspend fun unsubscribePlaylist(cookie: String, playlistId: Long): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            val body = eapiPost(
                path = "/api/playlist/unsubscribe",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("id", JsonPrimitive(playlistId))
                },
            ).first
            json.decodeFromString(body)
        }

    suspend fun homepageBlockPage(
        cookie: String?,
        refresh: Boolean = false,
        cursor: String? = null,
    ): JsonObject = withContext(Dispatchers.IO) {
        val (body, _) = eapiPost(
            path = "/api/homepage/block/page",
            payload = buildJsonObject {
                put("refresh", JsonPrimitive(refresh))
                if (!cursor.isNullOrBlank()) put("cursor", JsonPrimitive(cursor))
            },
            sessionCookie = cookie?.takeIf(String::isNotBlank),
            androidClient = true,
        )
        json.parseToJsonElement(body) as? JsonObject ?: error("网易云返回格式无效")
    }

    suspend fun exclusiveRecommendedPlaylists(
        cookie: String?,
        limit: Int = 6,
        refresh: Boolean = true,
    ): JsonObject = withContext(Dispatchers.IO) {
        val (body, _) = eapiPost(
            path = "/api/personalized/playlist/recommend",
            payload = buildJsonObject {
                put("limit", JsonPrimitive(limit.coerceIn(1, 6)))
                put("refresh", JsonPrimitive(refresh))
            },
            sessionCookie = cookie?.takeIf(String::isNotBlank),
            androidClient = true,
        )
        json.parseToJsonElement(body) as? JsonObject ?: error("网易云返回格式无效")
    }

    suspend fun recommendResource(cookie: String): JsonObject = withContext(Dispatchers.IO) {
        val body = weapiPost(
            path = "/api/v1/discovery/recommend/resource",
            sessionCookie = cookie,
            payload = buildJsonObject {},
        )
        json.parseToJsonElement(body) as? JsonObject ?: error("网易云返回格式无效")
    }

    suspend fun personalizedPlaylists(cookie: String, limit: Int = 16): JsonObject = withContext(Dispatchers.IO) {
        val body = weapiPost(
            path = "/api/personalized/playlist",
            sessionCookie = cookie,
            payload = buildJsonObject {
                put("limit", JsonPrimitive(limit.coerceIn(1, 30)))
                put("total", JsonPrimitive(true))
                put("n", JsonPrimitive(1000))
            },
        )
        json.parseToJsonElement(body) as? JsonObject ?: error("网易云返回格式无效")
    }

    suspend fun personalizedPlaylistsPublic(limit: Int = 16): JsonObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://music.163.com/api/personalized/playlist?limit=${limit.coerceIn(1, 30)}")
            .header("Referer", "https://music.163.com/")
            .header("User-Agent", WEAPI_USER_AGENT)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful || body.isBlank()) error("网易云推荐歌单接口异常（${response.code}）")
            json.parseToJsonElement(body) as? JsonObject ?: error("网易云返回格式无效")
        }
    }

    suspend fun personalFm(cookie: String): JsonObject = withContext(Dispatchers.IO) {
        val body = weapiPost(
            path = "/api/v1/radio/get",
            sessionCookie = cookie,
            payload = buildJsonObject {},
        )
        json.parseToJsonElement(body) as? JsonObject ?: error("网易云返回格式无效")
    }

    suspend fun heartbeatList(cookie: String, songId: Long, playlistId: Long): JsonObject = withContext(Dispatchers.IO) {
        val body = weapiPost(
            path = "/api/playmode/intelligence/list",
            sessionCookie = cookie,
            payload = buildJsonObject {
                put("songId", JsonPrimitive(songId))
                put("type", JsonPrimitive("fromPlayOne"))
                put("playlistId", JsonPrimitive(playlistId))
                put("startMusicId", JsonPrimitive(songId))
                put("count", JsonPrimitive(1))
            },
        )
        json.parseToJsonElement(body) as? JsonObject ?: error("网易云返回格式无效")
    }

    suspend fun manipulatePlaylistTracks(
        cookie: String,
        operation: String,
        playlistId: Long,
        songId: Long,
    ): NeteaseMutationResponse = withContext(Dispatchers.IO) {
        val response = eapiPost(
            path = "/api/playlist/manipulate/tracks",
            payload = buildJsonObject {
                put("op", JsonPrimitive(operation))
                put("pid", JsonPrimitive(playlistId))
                put("trackIds", JsonPrimitive("[\"$songId\"]"))
                put("imme", JsonPrimitive("true"))
            },
            sessionCookie = cookie,
        )
        json.decodeFromString(response.first)
        }

    suspend fun vipInfo(cookie: String, userId: Long): NeteaseVipInfoResponse =
        withContext(Dispatchers.IO) {
            val body = weapiPost(
                path = "/api/music-vip-membership/client/vip/info",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("userId", JsonPrimitive(userId))
                },
            )
            json.decodeFromString(body)
        }

    suspend fun loadSongComments(
        sessionCookie: String?,
        songId: Long,
        sort: NeteaseCommentSort,
        pageNumber: Int,
        pageSize: Int,
        cursor: String,
    ): String = withContext(Dispatchers.IO) {
        eapiPost(
            path = "/api/v2/resource/comments",
            sessionCookie = sessionCookie,
            androidClient = true,
            payload = buildJsonObject {
                put("threadId", JsonPrimitive("R_SO_4_$songId"))
                put("pageNo", JsonPrimitive(pageNumber))
                put("showInner", JsonPrimitive("true"))
                put("pageSize", JsonPrimitive(pageSize))
                put("cursor", JsonPrimitive(cursor))
                put("sortType", JsonPrimitive(sort.apiValue))
                // Keep the request context aligned with NetEase's Android song-comment scene.
                // Recommendation ranking is scene-sensitive even though hot/latest are not.
                put("parentCommentId", JsonPrimitive(0L))
                put("scene", JsonPrimitive("SONG_COMMENT"))
            },
        ).first
    }

    suspend fun loadSongCommentReplies(
        sessionCookie: String?,
        songId: Long,
        parentCommentId: Long,
        pageSize: Int,
        cursor: String?,
        time: Long?,
    ): String = withContext(Dispatchers.IO) {
        val request = neteaseSongCommentFloorRequest(
            songId = songId,
            parentCommentId = parentCommentId,
            pageSize = pageSize,
            cursor = cursor,
            time = time,
        )
        eapiPost(
            path = request.path,
            sessionCookie = sessionCookie,
            androidClient = true,
            payload = request.payload,
        ).first
    }

    suspend fun resolveCommentVoiceUrl(
        sessionCookie: String?,
        nosKey: String,
    ): String? = withContext(Dispatchers.IO) {
        val raw = eapiPost(
            path = "/api/communication/voice/url/get",
            sessionCookie = sessionCookie,
            payload = buildJsonObject {
                put("nosKey", JsonPrimitive(nosKey))
            },
        ).first
        parseNeteaseVoiceUrlResponse(raw, json)
    }

    suspend fun sendSongComment(
        cookie: String,
        songId: Long,
        content: String,
        replyToCommentId: Long? = null,
    ): NeteaseMutationResponse = withContext(Dispatchers.IO) {
        val submission = neteaseSongCommentSubmission(
            songId = songId,
            content = content,
            replyToCommentId = replyToCommentId,
        )
        val body = weapiPost(
            path = submission.path,
            sessionCookie = cookie,
            payload = submission.payload,
        )
        json.decodeFromString(body)
    }

    suspend fun setSongCommentLiked(
        cookie: String,
        songId: Long,
        commentId: Long,
        liked: Boolean,
    ): NeteaseMutationResponse = withContext(Dispatchers.IO) {
        val body = weapiPost(
            path = if (liked) "/api/v1/comment/like" else "/api/v1/comment/unlike",
            sessionCookie = cookie,
            payload = buildJsonObject {
                put("threadId", JsonPrimitive("R_SO_4_$songId"))
                put("commentId", JsonPrimitive(commentId))
            },
        )
        json.decodeFromString(body)
    }

    suspend fun playbackUrlV1Eapi(
        ids: String,
        level: String,
        immerseType: String? = null,
        cookie: String? = null,
    ): NeteasePlaybackResponse = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("ids", JsonPrimitive(ids))
            put("level", JsonPrimitive(level))
            put("encodeType", JsonPrimitive(com.songguomusic.app.data.model.neteaseEncodeTypeForLevel(level)))
            immerseType?.takeIf(String::isNotBlank)?.let { put("immerseType", JsonPrimitive(it)) }
        }
        val (body, _) = eapiPost(
            path = "/api/song/enhance/player/url/v1",
            payload = payload,
            sessionCookie = cookie?.takeIf(String::isNotBlank),
            androidClient = true,
        )
        json.decodeFromString(body)
    }

    private fun eapiPost(
        path: String,
        payload: JsonObject,
        sessionCookie: String? = null,
        androidClient: Boolean = false,
    ): Pair<String, List<String>> {
        val now = System.currentTimeMillis()
        val session = sessionCookie?.let(::parseCookie).orEmpty()
        val androidRelease = Build.VERSION.RELEASE?.takeIf(String::isNotBlank) ?: "14"
        val header = linkedMapOf(
            "osver" to if (androidClient) androidRelease else "Microsoft-Windows-10-Professional-build-19045-64bit",
            "deviceId" to deviceId,
            "os" to if (androidClient) "android" else "pc",
            "appver" to if (androidClient) "9.5.70" else "3.1.17.204416",
            "versioncode" to if (androidClient) "9005070" else "140",
            "mobilename" to "",
            "buildver" to (now / 1000).toString(),
            "resolution" to "1920x1080",
            "__csrf" to session["__csrf"].orEmpty(),
            "channel" to "netease",
            "requestId" to "${now}_${(0..999).random().toString().padStart(4, '0')}",
        )
        if (androidClient) header["sDeviceId"] = deviceId
        session["MUSIC_U"]?.let { header["MUSIC_U"] = it }
        session["MUSIC_A"]?.let { header["MUSIC_A"] = it }
        val data = buildJsonObject {
            payload.forEach { (key, value) -> put(key, value) }
            put("e_r", JsonPrimitive(false))
            put("header", JsonObject(header.mapValues { JsonPrimitive(it.value) }))
        }
        val text = json.encodeToString(JsonObject.serializer(), data)
        val message = "nobody${path}use${text}md5forencrypt"
        val digest = md5Hex(message)
        val plain = "$path-36cd479b6b5-$text-36cd479b6b5-$digest"
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(EAPI_KEY.toByteArray(), "AES"))
        val params = cipher.doFinal(plain.toByteArray(Charsets.UTF_8)).toHexUpper()
        val cookie = header.entries.joinToString("; ") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        val request = Request.Builder()
            .url("https://interface.music.163.com/eapi/${path.removePrefix("/api/")}")
            .header(
                "User-Agent",
                if (androidClient) {
                    "NeteaseMusic/9.5.70.260826211913(9005070);Dalvik/2.1.0 (Linux; U; Android $androidRelease)"
                } else {
                    "NeteaseMusic 9.0.90/5038 (iPhone; iOS 16.2; zh_CN)"
                },
            )
            .header("Cookie", cookie)
            .post(FormBody.Builder().add("params", params).build())
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful || body.isBlank()) error("网易云账号接口异常（${response.code}）")
            return body to response.headers.values("Set-Cookie")
        }
    }

    private fun weapiPost(path: String, sessionCookie: String, payload: JsonObject): String {
        val cookies = parseCookie(sessionCookie)
        val csrf = cookies["__csrf"].orEmpty()
        val data = buildJsonObject {
            payload.forEach { (key, value) -> put(key, value) }
            put("csrf_token", JsonPrimitive(csrf))
        }
        val secretKey = buildString(16) {
            repeat(16) { append(BASE62[secureRandom.nextInt(BASE62.length)]) }
        }
        val first = aesCbcBase64(json.encodeToString(JsonObject.serializer(), data), PRESET_KEY)
        val params = aesCbcBase64(first, secretKey)
        val rsa = Cipher.getInstance("RSA/ECB/NoPadding")
        rsa.init(Cipher.ENCRYPT_MODE, publicKey)
        val encSecKey = rsa.doFinal(secretKey.reversed().toByteArray(Charsets.UTF_8)).toHexLower()
        val cookieHeader = buildString {
            append(sessionCookie.trim().trimEnd(';'))
            if (isNotEmpty()) append("; ")
            append("__remember_me=true; os=pc; appver=3.1.17.204416")
        }
        val form = FormBody.Builder().add("params", params).add("encSecKey", encSecKey).build()
        val requestBody = if (!oneShotWrites) form else object : okhttp3.RequestBody() {
            override fun contentType() = form.contentType()
            override fun contentLength() = form.contentLength()
            override fun isOneShot() = true
            override fun writeTo(sink: okio.BufferedSink) = form.writeTo(sink)
        }
        val request = Request.Builder()
            .url("https://music.163.com/weapi/${path.removePrefix("/api/")}")
            .header("Referer", "https://music.163.com/")
            .header("User-Agent", WEAPI_USER_AGENT)
            .header("Cookie", cookieHeader)
            .post(requestBody)
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful || body.isBlank()) error("网易云账号写入接口异常（${response.code}）")
            return body
        }
    }

    private fun aesCbcBase64(text: String, key: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(WEAPI_IV.toByteArray(Charsets.UTF_8)),
        )
        return Base64.encodeToString(cipher.doFinal(text.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun parseCookie(cookie: String): Map<String, String> = buildMap {
        cookie.split(';').forEach { segment ->
            val name = segment.substringBefore('=', "").trim()
            if (name.isNotBlank() && '=' in segment) {
                val raw = segment.substringAfter('=').trim()
                val decoded = if ('%' in raw) {
                    runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
                } else {
                    raw
                }
                put(name, decoded)
            }
        }
    }

    private companion object {
        const val EAPI_KEY = "e82ckenh8dichen8"
        const val PRESET_KEY = "0CoJUm6Qyw8W8jud"
        const val WEAPI_IV = "0102030405060708"
        const val BASE62 = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        const val WEAPI_USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.0.0"
        val secureRandom by lazy { SecureRandom() }
        val publicKey by lazy {
            val pem = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDgtQn2JZ34ZC28NWYpAUd98iZ37BUrX/aKzmFbt7clFSs6sXqHauqKWqdtLkF2KexO40H1YTX8z2lSgBBOAxLsvaklV8k4cBFK9snQXE9/DDaFt6Rr7iVZMldczhC0JNgTz+SHXT6CBHuX3e9SdB1Ua44oncaTWz7OBGLbCiK45wIDAQAB"
            KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(Base64.decode(pem, Base64.DEFAULT))
            )
        }
    }
}

/** Cookie 只以 AES/GCM 密文落盘；密钥由 Android Keystore 持有且不可导出。 */
internal class NeteaseSessionCrypto {
    private val alias = "songguo_netease_session_v1"
    private val keyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }
    @Volatile
    private var cachedKey: SecretKey? = null

    fun encrypt(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        return try {
            encryptWithKey(bytes, getOrCreateKey())
        } catch (error: java.security.GeneralSecurityException) {
            // Recover automatically if the OEM/OS invalidated or corrupted the KeyStore key.
            encryptWithKey(bytes, recreateKey())
        }
    }

    private fun encryptWithKey(bytes: ByteArray, key: SecretKey): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal(bytes)
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    fun decrypt(value: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        require(bytes.size > 12) { "Invalid encrypted session" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }

    private fun recreateKey(): SecretKey = synchronized(this) {
        cachedKey = null
        runCatching { keyStore.deleteEntry(alias) }
        generateNewKey().also { cachedKey = it }
    }

    private fun generateNewKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(this) {
            cachedKey?.let { return@synchronized it }
            val existing = runCatching { keyStore.getKey(alias, null) as? SecretKey }.getOrNull()
            val resolved = existing ?: run {
                runCatching { keyStore.deleteEntry(alias) }
                generateNewKey()
            }
            cachedKey = resolved
            resolved
        }
    }
}
