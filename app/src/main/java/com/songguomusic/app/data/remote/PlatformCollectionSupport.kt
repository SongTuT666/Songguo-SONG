package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.remote.catalog.QqCatalogProvider
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.catalog.qqPayPlayFlag
import com.songguomusic.app.data.remote.catalog.qqWrapperMatchesTrack
import com.songguomusic.app.data.model.readQqSongIdentifiers
import com.songguomusic.app.data.cache.favoriteIdentityKey
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.remote.catalog.parseKugouCatalogReferences
import com.songguomusic.app.data.remote.catalog.validCatalogId
import com.songguomusic.app.data.remote.catalog.CatalogLoadException

import android.content.Context
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.cache.PlaylistCatalogDiskCache
import com.songguomusic.app.data.cache.MetadataReadCoordinator
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.cache.MetadataResponseException
import com.songguomusic.app.data.cache.MetadataSnapshot
import com.songguomusic.app.data.cache.MetadataSnapshotFiles
import com.songguomusic.app.data.cache.isTransientMetadataFailure
import com.songguomusic.app.data.cache.PlaylistSongMemoryCache
import com.songguomusic.app.data.cache.PlaylistSongDiskCache
import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.cache.FavoriteSnapshotStore
import com.songguomusic.app.data.cache.FavoriteStateLedger
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.plugins.PluginAppSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.util.KeyedRequestLanes
import com.songguomusic.app.util.md5Hex as utilMd5Hex
import com.songguomusic.app.util.stableMd5LongId
import kotlinx.coroutines.flow.flowOn
import com.songguomusic.app.util.RecentAccessIndex
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.songguomusic.app.data.remote.PlatformAccountRepository.CachedKugouEnrichment
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.FORM_TEXT
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.JSON
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.KUGOU_ANDROID_UA
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.KUGOU_CLOUD_PREFIX
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.KUGOU_DELETE_RANDOM
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.KUGOU_PC_UA
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.PLAYLIST_CACHE_MS
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.PLAYLIST_SONG_CACHE_MS
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.QISHUI_PC_USER_AGENT
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.QQ_AUTH_EXPIRED_CODES
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.QQ_PC_UA
import com.songguomusic.app.data.remote.PlatformAccountRepository.Companion.QQ_REFRESH_ENDPOINTS
import com.songguomusic.app.data.remote.PlatformAccountRepository.Keys
import com.songguomusic.app.data.remote.PlatformAccountRepository.MetadataOwner
import com.songguomusic.app.data.remote.PlatformAccountRepository.PlaylistReadKey
import com.songguomusic.app.data.remote.PlatformAccountRepository.QishuiLogin

internal suspend fun PlatformAccountRepository.loadCollectionPageImpl(
    source: MusicSource,
    artists: Boolean,
    offset: Int,
    expectedOwner: String?,
): com.songguomusic.app.data.model.AccountCollectionPage {
    if (source == MusicSource.BODIAN) {
        return withContext(Dispatchers.IO) {
            val cookie = requireCookie(MusicSource.BODIAN, expectedOwner)
            val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
            val size = 100
            val start = offset.coerceAtLeast(0)
            if (artists) {
                val pn = (start / size) + 1
                val data = bodianApi.get(
                    path = "service/collect/$BODIAN_SOURCE_ARTIST/list",
                    params = mapOf(
                        "userId" to auth.uid,
                        "fromUid" to auth.uid,
                        "pn" to pn.toString(),
                        "rn" to size.toString(),
                    ),
                    auth = auth,
                )
                val total = data.bodianInt("total")
                var items = data.bodianArray("artists", "artistList", "resultList", "list").mapNotNull(::parseBodianArtist)
                val next = if (items.isNotEmpty() && ((total != null && start + items.size < total) || (total == null && items.size >= size))) {
                    start + size
                } else null
                if (items.isEmpty() && start == 0) {
                    // Fallback in case the account stores collected artists inside the mixed collect/4 list.
                    val fallback = try {
                        bodianApi.get(
                            path = "service/collect/$BODIAN_SOURCE_OTHERS/list",
                            params = mapOf("userId" to auth.uid, "fromUid" to auth.uid, "pn" to "1", "rn" to size.toString()),
                            auth = auth,
                        ).bodianArray("playLists", "list")
                            .filter { it.bodianInt("sourceType", "source") == BODIAN_SOURCE_ARTIST }
                            .mapNotNull(::parseBodianArtist)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (fallback.isNotEmpty()) items = fallback
                }
                com.songguomusic.app.data.model.AccountCollectionPage(artists = items, nextOffset = next)
            } else {
                if (start > 0) {
                    return@withContext com.songguomusic.app.data.model.AccountCollectionPage(albums = emptyList(), nextOffset = null)
                }
                // Bodian stores collected albums (sourceType == 6) inside service/collect/4/list alongside playlists (sourceType == 4).
                // Walk raw unfiltered pages so a page full of playlists never truncates collected albums on later pages.
                val collected = linkedMapOf<String, CatalogAlbum>()
                for (pn in 1..10) {
                    val data = bodianApi.get(
                        path = "service/collect/$BODIAN_SOURCE_OTHERS/list",
                        params = mapOf(
                            "userId" to auth.uid,
                            "fromUid" to auth.uid,
                            "pn" to pn.toString(),
                            "rn" to size.toString(),
                        ),
                        auth = auth,
                    )
                    val rows = data.bodianArray("playLists", "albumList", "albums", "resultList", "list")
                    extractBodianCollectedAlbums(rows).forEach { album ->
                        collected.putIfAbsent(album.id, album)
                    }
                    val rawTotal = data.bodianInt("total")
                    val pageEnd = pn * size
                    val hasMore = rows.isNotEmpty() && (if (rawTotal != null && rawTotal >= 0) pageEnd < rawTotal else rows.size >= size)
                    if (!hasMore) break
                }
                com.songguomusic.app.data.model.AccountCollectionPage(albums = collected.values.toList(), nextOffset = null)
            }
        }
    }
    if (source == MusicSource.QISHUI) {
        return withContext(Dispatchers.IO) {
            val captured = captureQishuiLogin() ?: error("请先登录汽水音乐")
            val login = identifyQishuiLogin(captured)
            check(expectedOwner == null || (expectedOwner.isNotBlank() && login.session.userId == expectedOwner)) {
                "音乐账号已变化，请重新读取"
            }
            if (offset > 0) {
                return@withContext com.songguomusic.app.data.model.AccountCollectionPage()
            }
            if (artists) {
                val collectedArtists = linkedMapOf<String, CatalogArtist>()
                readQishuiPages(
                    listOf("artists"),
                    load = { cursor ->
                        qishuiLibraryPage(
                            login,
                            "/luna/me/collection/artist",
                            mapOf(
                                "aid" to "386088",
                                "app_name" to "luna_pc",
                                "version_name" to "3.7.0",
                                "version_code" to "30070000",
                                "cursor" to cursor,
                                "count" to "50",
                            ),
                        )
                    },
                    pcList = true,
                    allowEmptyCollection = true,
                ) { raw ->
                    val artistObj = raw as? JsonObject ?: error("汽水收藏歌手目录包含未识别条目")
                    val artist = qishuiCollectedArtistFromJson(artistObj) ?: error("汽水收藏歌手目录包含未识别条目")
                    collectedArtists.putIfAbsent(artist.id, artist)
                }
                requireQishuiLogin(login)
                return@withContext com.songguomusic.app.data.model.AccountCollectionPage(
                    artists = collectedArtists.values.toList(),
                    nextOffset = null,
                )
            }
            val collection = readQishuiLibraryCollection(login.session.userId, entitiesOnly = true) { cursor ->
                qishuiMixedCollectionPage(login, cursor, listOf("album", "playlist"))
            }
            check(collection.warning == null) { collection.warning ?: "汽水收藏专辑尚未确认" }
            val albumRows = collection.rows.filter { it.qishuiLibraryKind == QishuiLibraryKind.ALBUM && it.qishuiInCollection }
            val albums = albumRows.map { row ->
                qishuiCollectedAlbumFromRow(row) ?: error("汽水收藏专辑目录包含未识别条目")
            }
            requireQishuiLogin(login)
            com.songguomusic.app.data.model.AccountCollectionPage(albums = albums, nextOffset = null)
        }
    }
    val before = session(source).first()?.takeIf { it.loggedIn } ?: error("请先登录${source.displayName}")
    check(expectedOwner == null || (expectedOwner.isNotBlank() && before.userId == expectedOwner)) {
        "音乐账号已变化，请重新读取"
    }
    val cookie = requireCookie(source, expectedOwner ?: before.userId)
    val result = when {
        source == MusicSource.QQ -> {
            val values = cookieMap(cookie)
            val euin = listOf("encryptUin", "euin", "wxuin").firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
                ?: run {
                    val url = "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg?cid=205360838&userid=${qqUin(cookie)}&reqfrom=1&format=json"
                    val profile = getReadJson(url, qqRequestCookie(cookie), "https://y.qq.com/")
                    findText(profile, setOf("encrypt_uin", "encryptUin", "EncryptedUin", "encryptuin"))
                } ?: error("QQ 账号缺少收藏目录标识，请重新登录")
            val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
                .firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }.orEmpty()
            val payload = buildJsonObject {
                put("comm", buildJsonObject { put("ct", 24); put("cv", 0); put("uin", qqUin(cookie)); put("authst", authKey) })
                put("req", buildJsonObject {
                    put("module", if (artists) "music.concern.RelationList" else "music.musicasset.AlbumFavRead")
                    put("method", if (artists) "GetFollowSingerList" else "CgiGetAlbumFavInfo")
                    put("param", buildJsonObject {
                        put(if (artists) "HostUin" else "euin", euin)
                        put(if (artists) "From" else "offset", offset)
                        put(if (artists) "Size" else "size", 100)
                    })
                })
            }
            val raw = executeReadJson(Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
                .header("Referer", "https://y.qq.com/").header("User-Agent", QQ_PC_UA).build())
            var page = parseQqCollection(raw, artists, offset)
            if (expectedOwner != null) {
                val label = if (artists) "歌手" else "专辑"
                check(raw.firstLong("code") == 0L) { "QQ 音乐${label}目录读取未确认" }
                val data = raw.obj("req")?.obj("data") ?: error("QQ 音乐${label}目录响应不完整")
                val rows = data.array(if (artists) "List" else "v_list") ?: error("QQ 音乐${label}目录响应不完整")
                check(rows.all { row ->
                    val id = if (artists) (row as? JsonObject)?.firstText("MID")
                    else (row as? JsonObject)?.firstText("mid", "albumMid")
                    id?.let { validCatalogId(MusicSource.QQ, it) } == true
                }) {
                    "QQ 音乐${label}目录包含未识别条目，暂时无法确认收藏状态"
                }
                val flags = listOf("HasMore", "hasmore").filter(data::containsKey)
                check(flags.all { (data[it] as? JsonPrimitive)?.contentOrNull in setOf("true", "false", "1", "0") }) {
                    "QQ 音乐${label}目录分页无法确认"
                }
                check(flags.map { (data[it] as? JsonPrimitive)?.contentOrNull in setOf("true", "1") }.distinct().size <= 1) {
                    "QQ 音乐${label}目录分页标记不一致"
                }
                val more = data.firstText("HasMore", "hasmore")
                check(rows.isNotEmpty() || more !in setOf("true", "1")) { "QQ 音乐${label}目录分页不完整" }
                if (more == null) {
                    val total = data.firstLong("total", "Total")?.takeIf { it >= 0L }
                        ?: error("QQ 音乐未返回完整${label}分页依据，暂时无法确认收藏状态")
                    val end = offset.toLong() + rows.size
                    check(rows.isNotEmpty() || end >= total) { "QQ 音乐${label}目录分页不完整" }
                    check(end <= Int.MAX_VALUE) { "QQ 音乐${label}目录分页超出支持范围" }
                    page = page.copy(nextOffset = end.toInt().takeIf { end < total })
                }
            }
            page
        }
        source == MusicSource.KUGOU && !artists -> {
            if (offset > 0) {
                com.songguomusic.app.data.model.AccountCollectionPage(albums = emptyList(), nextOffset = null)
            } else {
                val allRows = loadAllKugouCatalogPages { page ->
                    val raw = loadKugouCatalogRoot(cookie, page, readOnly = true)
                    if (expectedOwner != null) requireKugouAlbumCatalogShape(raw)
                    raw
                }
                // Present collected albums newest-first, matching playlists and the official client.
                com.songguomusic.app.data.model.AccountCollectionPage(
                    albums = kugouDisplayOrder(parseKugouCollectedAlbumsFromRows(allRows)),
                    nextOffset = null,
                )
            }
        }
        source == MusicSource.KUGOU && artists -> {
            val auth = kugouAuth(cookie)
            val plain = buildJsonObject { put("clienttime", System.currentTimeMillis() / 1000); put("token", auth.token) }.toString().toByteArray()
            check(plain.size <= 128) { "酷狗登录信息格式暂不支持" }
            // Use the edition's matching RSA public key so both Concept and Standard accounts work.
            val encrypted = Cipher.getInstance("RSA/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, auth.edition.devicePublicKey()) }
                .doFinal(plain.copyOf(128)).joinToString("") { "%02X".format(it.toInt() and 255) }
            val body = buildJsonObject {
                put("merge", 2); put("need_iden_type", 1); put("ext_params", "k_pic,jumptype,singerid,score")
                put("userid", auth.userId); put("type", 0); put("id_type", 0); put("p", encrypted)
            }
            parseKugouFollowedArtists(kugouAndroidPost("https://gateway.kugou.com/v4/follow_list",
                "relationuser.kugou.com", body, cookie, extraParams = mapOf("plat" to "1"), failureMessage = "酷狗关注歌手读取失败", readOnly = true))
        }
        else -> error("${source.displayName}暂未接入${if (artists) "关注歌手" else "收藏专辑"}同步")
    }
    currentCoroutineContext().ensureActive()
    check(session(source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "账号已变化，请刷新" }
    return result
}

/** Direct single-album collection check for providers that expose one (Bodian). */
internal suspend fun PlatformAccountRepository.isAlbumCollectedDirectlyImpl(album: CatalogAlbum, expectedOwner: String): Boolean? = when (album.source) {
    MusicSource.BODIAN -> withContext(Dispatchers.IO) {
        require(album.id.isPositiveDigits() && expectedOwner.isNotBlank()) { "波点专辑标识无效" }
        val cookie = requireCookie(MusicSource.BODIAN, expectedOwner)
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        bodianCollectState(BODIAN_SOURCE_ALBUM, album.id, auth)
    }
    else -> null
}

/** Desired album state only. The facade supplies a verified native identity and real owner. */
internal suspend fun PlatformAccountRepository.setAlbumCollectedImpl(album: CatalogAlbum, desired: Boolean, expectedOwner: String) {
    require(album.source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN) && expectedOwner.isNotBlank()) {
        "该音源暂不支持专辑收藏"
    }
    if (album.source == MusicSource.BODIAN) {
        withContext(Dispatchers.IO) {
            require(album.id.isPositiveDigits()) { "波点专辑标识无效" }
            val cookie = requireCookie(MusicSource.BODIAN, expectedOwner)
            val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
            bodianCollectWrite(BODIAN_SOURCE_ALBUM, album.id, desired, auth)
        }
        return
    }
    if (album.source == MusicSource.QISHUI) {
        withContext(Dispatchers.IO) {
            require(isQishuiCatalogId(album.id)) { "汽水专辑标识无效" }
            val captured = captureQishuiLogin() ?: error("请先登录汽水音乐")
            val login = identifyQishuiLogin(captured)
            check(login.session.userId == expectedOwner) { "音乐账号已变化，请重新读取收藏状态" }
            val path = if (desired) "/luna/pc/me/collection/album" else "/luna/pc/me/collection/album/delete"
            val body = buildJsonObject {
                put("album_ids", buildJsonArray { add(JsonPrimitive(album.id)) })
            }.toString()
            val raw = qishuiPost(login, path, body)
            requireQishuiPcWriteSuccess(raw, "汽水音乐未确认专辑收藏结果，请先重新读取状态")
            requireQishuiLogin(login)
            invalidateQishuiCollectionAfterWrite(login)
        }
        return
    }
    val before = session(album.source).first()?.takeIf { it.loggedIn && it.userId == expectedOwner }
        ?: error("音乐账号已变化，请重新读取收藏状态")
    val cookie = requireCookie(album.source, expectedOwner)
    if (album.source == MusicSource.QQ) {
        val numericId = (album.secondaryId ?: album.id.takeIf { it.all(Char::isDigit) })
            ?.toLongOrNull()?.takeIf { it > 0L } ?: error("这张 QQ 专辑缺少真实平台数字标识")
        check(qqUin(cookie) == expectedOwner) { "QQ 音乐账号已变化，请重新读取" }
        val values = cookieMap(cookie)
        val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
            .firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
            ?: error("QQ 音乐登录已失效，请重新登录")
        val payload = buildJsonObject {
            put("comm", buildJsonObject { put("ct", 24); put("cv", 0); put("uin", qqUin(cookie)); put("authst", authKey) })
            put("req", buildJsonObject {
                put("module", "music.musicasset.AlbumFavWrite")
                put("method", if (desired) "FavAlbum" else "CancelFavAlbum")
                put("param", buildJsonObject { put("v_albumId", buildJsonArray { add(JsonPrimitive(numericId)) }) })
            })
        }
        check(session(album.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
        val raw = executeAlbumCollectionWrite(Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
            .header("Referer", "https://y.qq.com/").header("User-Agent", QQ_PC_UA).build())
        val response = raw.obj("req")
        val data = response?.obj("data")
        check(raw.firstLong("code") == 0L && response?.firstLong("code") == 0L && data != null &&
            data.firstLong("result") == 0L && (!data.containsKey("code") || data.firstLong("code") == 0L) &&
            (data["v_failedAlbumId"] as? JsonArray)?.isEmpty() == true) {
            "QQ 音乐未明确确认专辑收藏操作，请先重新读取状态"
        }
    } else {
        require(validCatalogId(MusicSource.KUGOU, album.id)) { "酷狗专辑标识无效" }
        val auth = kugouAuth(cookie)
        check(auth.userId == expectedOwner) { "酷狗音乐账号已变化" }
        if (desired) {
            val metadata = kugouAndroidPost("https://gateway.kugou.com/kmr/v2/albums", "openapi.kugou.com",
                buildJsonObject {
                    put("data", buildJsonArray { add(buildJsonObject { put("album_id", album.id) }) })
                    put("is_buy", 0)
                    put("fields", "album_id,album_name,authors,author_name")
                }, cookie, extraHeaders = mapOf("kg-tid" to "255"), failureMessage = "酷狗专辑资料读取失败")
            val rawData = metadata["data"]
            val candidates = (rawData as? JsonArray)?.mapNotNull { it as? JsonObject }
                ?: (rawData as? JsonObject)?.let { data ->
                    (data.array("albums") ?: data.array("list") ?: data.array("info"))
                        ?.mapNotNull { it as? JsonObject } ?: listOfNotNull(data.obj("album") ?: data)
                }.orEmpty()
            val target = candidates.singleOrNull { it.firstText("album_id", "AlbumID", "albumId") == album.id }
                ?: error("酷狗未返回匹配的专辑资料，未提交收藏")
            val firstAuthor = target.array("authors")?.firstOrNull()?.let { it as? JsonObject }
                ?.let { it.obj("base") ?: it }
            val creator = (target.firstText("list_create_userid", "create_userid", "author_id", "authorId", "userid")
                ?: firstAuthor?.firstText("author_id", "authorId", "id"))
                ?.toLongOrNull()?.takeIf { it > 0L } ?: error("酷狗专辑缺少平台收藏所需的作者标识，未提交收藏")
            val name = target.firstText("name", "album_name", "AlbumName")?.takeIf(String::isNotBlank)
                ?: error("酷狗专辑资料不完整，未提交收藏")
            requireCookie(MusicSource.KUGOU, expectedOwner)
            check(session(album.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
            val response = kugouAndroidPost("https://gateway.kugou.com/cloudlist.service/v5/add_list", null,
                buildJsonObject {
                    put("userid", auth.userId); put("token", auth.token); put("total_ver", 0)
                    put("name", name); put("type", 1); put("source", 2); put("is_pri", 0)
                    put("list_create_userid", creator.toString()); put("list_create_listid", album.id)
                    put("list_create_gid", ""); put("from_shupinmv", 0)
                }, cookie, failureMessage = "酷狗专辑收藏未确认", requestClient = albumCollectionWriteClient)
            requireKugouAlbumMutationAck(response)
            check(findLong(response, setOf("listid", "list_id", "listId"))
                ?.let { it > 0L } == true) { "酷狗未返回明确的专辑收藏确认，请先重新读取状态" }
        } else {
            val allRows = loadAllKugouCatalogPages { page ->
                check(session(album.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
                val root = loadKugouCatalogRoot(cookie, page)
                requireKugouAlbumCatalogShape(root)
                root
            }
            val found = allRows.filter { isKugouAlbumCollection(it.item) && kugouCollectedAlbumId(it.item) == album.id }
            check(found.size <= 1) { "酷狗目录返回重复专辑，请先重新读取状态" }
            val matched = found.singleOrNull()?.item
            // An authoritative complete absence is already the requested false state.
            if (matched != null) {
                val listId = matched.firstLong("listid", "list_id")?.takeIf { it > 0L }
                    ?: error("酷狗专辑收藏缺少云端目录标识，未提交取消")
                requireCookie(MusicSource.KUGOU, expectedOwner)
                check(session(album.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
                deleteKugouCloudList(listId, cookie, albumCollection = true)
            }
        }
    }
    check(session(album.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) {
        "音乐账号已变化，请重新读取收藏状态"
    }
}

/** Direct single-artist follow check for providers that expose one (QQ & Qishui user-artists). */
internal suspend fun PlatformAccountRepository.isArtistCollectedDirectlyImpl(artist: CatalogArtist, expectedOwner: String): Boolean? = when (artist.source) {
    MusicSource.QQ -> {
        require(validCatalogId(MusicSource.QQ, artist.id) && expectedOwner.isNotBlank()) { "缺少有效的 QQ 歌手标识" }
        val before = session(MusicSource.QQ).first()?.takeIf { it.loggedIn && it.userId == expectedOwner }
            ?: error("音乐账号已变化，请重新读取收藏状态")
        val cookie = requireCookie(MusicSource.QQ, expectedOwner)
        check(qqUin(cookie) == expectedOwner) { "QQ 音乐账号已变化，请重新读取" }
        val values = cookieMap(cookie)
        val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
            .firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
            ?: error("QQ 音乐登录已失效，请重新登录")
        val payload = buildJsonObject {
            put("comm", buildJsonObject { put("ct", 24); put("cv", 0); put("uin", qqUin(cookie)); put("authst", authKey) })
            put("req", buildJsonObject {
                put("module", "Concern.ConcernSystemServer")
                put("method", "cgi_qry_concern_status")
                put("param", buildJsonObject {
                    put("vec_userinfo", buildJsonArray {
                        add(buildJsonObject {
                            put("usertype", 1)
                            put("userid", artist.id)
                        })
                    })
                    put("opertype", 5)
                    put("encrypt_singerid", 1)
                })
            })
        }
        val raw = executeReadJson(Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
            .header("Referer", "https://y.qq.com/").header("User-Agent", QQ_PC_UA).build())
        check(session(MusicSource.QQ).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化，请重新读取" }
        val response = raw.obj("req") ?: error("QQ 音乐关注状态响应不完整")
        check(raw.firstLong("code") == 0L && response.firstLong("code") == 0L) { "QQ 音乐关注状态读取未确认" }
        val data = response.obj("data") ?: error("QQ 音乐关注状态响应不完整")
        val statuses = data.obj("map_singer_status") ?: error("QQ 音乐关注状态响应不完整")
        (statuses[artist.id] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.let { it != 0L } ?: false
    }
    MusicSource.QISHUI -> withContext(Dispatchers.IO) {
        require(isQishuiCatalogId(artist.id) && expectedOwner.isNotBlank()) { "汽水歌手标识无效" }
        val captured = captureQishuiLogin() ?: error("请先登录汽水音乐")
        val login = identifyQishuiLogin(captured)
        check(login.session.userId == expectedOwner) { "音乐账号已变化，请重新读取收藏状态" }
        val detail = qishuiLibraryPage(
            login,
            "/luna/pc/artists/${artist.id}",
            mapOf(
                "aid" to "386088",
                "app_name" to "luna_pc",
                "version_name" to "3.7.0",
                "version_code" to "30070000",
                "locate_item_id" to "",
            ),
        )
        when (val target = parseQishuiArtistFollowTarget(detail, artist.id)) {
            is QishuiArtistFollowTarget.User -> {
                val userResult = qishuiLibraryPage(
                    login,
                    "/luna/user/info",
                    mapOf(
                        "aid" to "386088",
                        "app_name" to "luna_pc",
                        "version_name" to "3.7.0",
                        "version_code" to "30070000",
                        "user_id" to target.userId,
                        "sec_uid" to "",
                    ),
                )
                requireQishuiLogin(login)
                parseQishuiUserFollowStatus(userResult, target.userId)
            }
            is QishuiArtistFollowTarget.Artist -> null
        }
    }
    MusicSource.BODIAN -> withContext(Dispatchers.IO) {
        require(artist.id.isPositiveDigits() && expectedOwner.isNotBlank()) { "波点歌手标识无效" }
        val cookie = requireCookie(MusicSource.BODIAN, expectedOwner)
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        bodianCollectState(BODIAN_SOURCE_ARTIST, artist.id, auth)
    }
    else -> null
}

/** Desired artist follow state only. The facade supplies a verified native identity and real owner. */
internal suspend fun PlatformAccountRepository.setArtistCollectedImpl(artist: CatalogArtist, desired: Boolean, expectedOwner: String) {
    require(artist.source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN) && expectedOwner.isNotBlank()) {
        "该音源暂不支持关注歌手"
    }
    if (artist.source == MusicSource.BODIAN) {
        withContext(Dispatchers.IO) {
            require(artist.id.isPositiveDigits()) { "波点歌手标识无效" }
            val cookie = requireCookie(MusicSource.BODIAN, expectedOwner)
            val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
            bodianCollectWrite(BODIAN_SOURCE_ARTIST, artist.id, desired, auth)
        }
        return
    }
    if (artist.source == MusicSource.QISHUI) {
        withContext(Dispatchers.IO) {
            require(isQishuiCatalogId(artist.id)) { "汽水歌手标识无效" }
            val captured = captureQishuiLogin() ?: error("请先登录汽水音乐")
            val login = identifyQishuiLogin(captured)
            check(login.session.userId == expectedOwner) { "音乐账号已变化，请重新读取收藏状态" }
            val detail = qishuiLibraryPage(
                login,
                "/luna/pc/artists/${artist.id}",
                mapOf(
                    "aid" to "386088",
                    "app_name" to "luna_pc",
                    "version_name" to "3.7.0",
                    "version_code" to "30070000",
                    "locate_item_id" to "",
                ),
            )
            val target = parseQishuiArtistFollowTarget(detail, artist.id)
            val (path, body) = when (target) {
                is QishuiArtistFollowTarget.User -> {
                    val endpoint = if (desired) "/luna/pc/me/follow" else "/luna/pc/me/unfollow"
                    endpoint to buildJsonObject { put("user_id", target.userId) }.toString()
                }
                is QishuiArtistFollowTarget.Artist -> {
                    val endpoint = if (desired) "/luna/pc/me/collection/artist" else "/luna/pc/me/collection/artist/delete"
                    endpoint to buildJsonObject {
                        put("artist_ids", buildJsonArray { add(JsonPrimitive(target.artistId)) })
                    }.toString()
                }
            }
            val raw = qishuiPost(login, path, body)
            requireQishuiArtistFollowAck(raw, target, desired)
            requireQishuiLogin(login)
            invalidateQishuiCollectionAfterWrite(login)
        }
        return
    }
    val before = session(artist.source).first()?.takeIf { it.loggedIn && it.userId == expectedOwner }
        ?: error("音乐账号已变化，请重新读取收藏状态")
    val cookie = requireCookie(artist.source, expectedOwner)
    if (artist.source == MusicSource.QQ) {
        require(validCatalogId(MusicSource.QQ, artist.id)) { "QQ 歌手标识无效" }
        check(qqUin(cookie) == expectedOwner) { "QQ 音乐账号已变化，请重新读取" }
        val values = cookieMap(cookie)
        val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
            .firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
            ?: error("QQ 音乐登录已失效，请重新登录")
        val payload = buildJsonObject {
            put("comm", buildJsonObject { put("ct", 24); put("cv", 0); put("uin", qqUin(cookie)); put("authst", authKey) })
            put("req", buildJsonObject {
                put("module", "Concern.ConcernSystemServer")
                put("method", "cgi_concern_user_v2")
                put("param", buildJsonObject {
                    put("opertype", if (desired) 0 else 1)
                    put("source", 0)
                    put("userinfo", buildJsonObject {
                        put("usertype", 1)
                        put("userid", artist.id)
                    })
                    put("encrypt_singerid", 1)
                })
            })
        }
        check(session(artist.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
        val raw = executeAlbumCollectionWrite(Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
            .header("Referer", "https://y.qq.com/").header("User-Agent", QQ_PC_UA).build())
        val response = raw.obj("req")
        val data = response?.obj("data")
        check(raw.firstLong("code") == 0L && response?.firstLong("code") == 0L &&
            (data == null || !data.containsKey("code") || data.firstLong("code") == 0L)) {
            "QQ 音乐未明确确认歌手关注操作，请先重新读取状态"
        }
    } else {
        val singerId = artist.id.toLongOrNull()?.takeIf { it > 0L && validCatalogId(MusicSource.KUGOU, artist.id) }
            ?: error("酷狗歌手标识无效")
        val auth = kugouAuth(cookie)
        check(auth.userId == expectedOwner) { "酷狗音乐账号已变化" }
        val userIdLong = auth.userId.toLongOrNull()?.takeIf { it > 0L } ?: error("酷狗账号标识无效")
        val nowSec = System.currentTimeMillis() / 1000L
        val tempKey = buildString(16) {
            val alphabet = "0123456789abcdef"
            repeat(16) { append(alphabet[KUGOU_DELETE_RANDOM.nextInt(alphabet.length)]) }
        }
        val aesKeyStr = utilMd5Hex(tempKey)
        val ivStr = aesKeyStr.takeLast(16)
        val encryptedPlain = buildJsonObject {
            put("singerid", singerId)
            put("token", auth.token)
        }.toString().toByteArray(Charsets.UTF_8)
        val aesCipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(
                Cipher.ENCRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(aesKeyStr.toByteArray(Charsets.UTF_8), "AES"),
                javax.crypto.spec.IvParameterSpec(ivStr.toByteArray(Charsets.UTF_8)),
            )
        }
        val paramsHex = aesCipher.doFinal(encryptedPlain).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val rsaPlain = buildJsonObject {
            put("clienttime", nowSec)
            put("key", tempKey)
        }.toString().toByteArray(Charsets.UTF_8)
        val pHex = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            init(Cipher.ENCRYPT_MODE, auth.edition.devicePublicKey())
        }.doFinal(rsaPlain).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val body = buildJsonObject {
            put("plat", 0)
            put("userid", userIdLong)
            put("singerid", singerId)
            put("source", 7)
            put("p", pHex)
            put("params", paramsHex)
        }
        val url = if (desired) "https://gateway.kugou.com/followservice/v3/follow_singer"
        else "https://gateway.kugou.com/followservice/v3/unfollow_singer"
        val extraParams = if (desired) mapOf("clienttime" to nowSec.toString()) else emptyMap()
        requireCookie(MusicSource.KUGOU, expectedOwner)
        check(session(artist.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
        val response = kugouAndroidPost(
            endpoint = url,
            router = null,
            body = body,
            cookie = cookie,
            extraParams = extraParams,
            failureMessage = "酷狗歌手关注操作未确认",
            requestClient = albumCollectionWriteClient,
        )
        requireKugouAlbumMutationAck(response)
    }
    check(session(artist.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) {
        "音乐账号已变化，请重新读取收藏状态"
    }
}

/** Edits an owned cloud playlist's title and description (supported by Bodian and Qishui). */
internal suspend fun PlatformAccountRepository.updatePlaylistImpl(
    source: MusicSource,
    playlistId: String,
    name: String,
    description: String?,
    expectedOwner: String?,
): PlatformPlaylist = withContext(Dispatchers.IO) {
    val cleanName = name.trim()
    require(cleanName.isNotEmpty()) { "歌单名称不能为空" }
    if (source == MusicSource.QISHUI) {
        return@withContext updateQishuiAccountPlaylist(playlistId, cleanName, description, expectedOwner)
    }
    require(source == MusicSource.BODIAN) { "${source.displayName}暂不支持在应用内编辑歌单" }
    val owner = metadataOwner(source)
    val accountId = owner.accountId
    check(accountId.isNotBlank() && (expectedOwner == null || expectedOwner == accountId)) {
        "音乐账号已切换，请重试"
    }
    val cookie = requireCookie(source, accountId)
    val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
    val parsed = parseBodianPlaylistId(playlistId) ?: error("波点歌单编号无效")
    val currentInfo = bodianApi.get("service/playlist/info/${parsed.rawId}", mapOf("source" to BODIAN_SOURCE_OWN.toString()), auth)
    val descToWrite = description?.trim() ?: currentInfo.bodianText("description", "desc")
    val picToKeep = currentInfo.bodianText("pic")
    bodianApi.put(
        path = "service/playlist",
        body = buildJsonObject {
            put("id", parsed.rawId.toLong())
            put("name", cleanName)
            put("description", descToWrite)
            put("pic", picToKeep)
            put("categoryList", buildJsonArray {})
        },
        auth = auth,
    )
    requireMetadataOwner(owner)
    val updatedAt = System.currentTimeMillis()
    val updatedPlaylist = synchronized(metadataGuard) {
        if (metadataOwners[source] != owner) throw CancellationException("Account changed")
        val currentList = playlistCache.value[source].orEmpty()
        val updatedList = currentList.map { item ->
            if (item.id != playlistId) item
            else item.copy(
                name = cleanName,
                platformData = item.platformData + mapOf(BODIAN_PLAYLIST_DESC_KEY to descToWrite),
            )
        }
        playlistCache.update { it + (source to updatedList) }
        playlistCacheLoadedAt.update { it + (source to updatedAt) }
        val cacheKey = "${source.name}:$playlistId"
        playlistSongsCache.get(cacheKey)?.let { cached ->
            val updatedMeta = cached.value.first.copy(
                name = cleanName,
                platformData = cached.value.first.platformData + mapOf(BODIAN_PLAYLIST_DESC_KEY to descToWrite),
            )
            playlistSongsCache.update { it + (cacheKey to cached.copy(value = updatedMeta to cached.value.second)) }
        }
        updatedList.firstOrNull { it.id == playlistId }
            ?: PlatformPlaylist(
                source = source,
                id = playlistId,
                name = cleanName,
                writable = true,
                owned = true,
                platformData = mapOf(
                    BODIAN_PLAYLIST_RAW_ID_KEY to parsed.rawId,
                    BODIAN_PLAYLIST_SOURCE_KEY to BODIAN_SOURCE_OWN.toString(),
                    BODIAN_PLAYLIST_DESC_KEY to descToWrite,
                ),
            )
    }
    playlistCatalogDiskCache.writePlatform(source, accountId, playlistCache.value[source].orEmpty(), updatedAt,
        commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
    _playlistMutations.emit(PlatformPlaylistMutation(source, playlistId))
    updatedPlaylist
}

/** Collects or uncollects another user's public/shared playlist (supported by Bodian and Qishui). */
internal suspend fun PlatformAccountRepository.setPlaylistCollectedImpl(
    source: MusicSource,
    playlistId: String,
    collect: Boolean,
    expectedOwner: String?,
) = withContext(Dispatchers.IO) {
    if (source == MusicSource.QISHUI) {
        setQishuiPlaylistCollected(playlistId, collect, expectedOwner)
        return@withContext
    }
    require(source == MusicSource.BODIAN) { "${source.displayName}暂不支持在应用内收藏歌单" }
    val owner = metadataOwner(source)
    val accountId = owner.accountId
    check(accountId.isNotBlank() && (expectedOwner == null || expectedOwner == accountId)) {
        "音乐账号已切换，请重试"
    }
    val cookie = requireCookie(source, accountId)
    val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
    val parsed = parseBodianPlaylistId(playlistId) ?: error("波点歌单编号无效")
    bodianCollectWrite(BODIAN_SOURCE_OTHERS, parsed.rawId, collect, auth)
    requireMetadataOwner(owner)
    catalogReads.invalidate { it.source == source }
    try {
        loadPlaylists(source, forceRefresh = true)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
    }
    _playlistMutations.emit(PlatformPlaylistMutation(source, playlistId))
}
