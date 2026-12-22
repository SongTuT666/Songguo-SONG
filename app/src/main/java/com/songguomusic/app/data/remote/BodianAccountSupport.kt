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

internal suspend fun PlatformAccountRepository.claimBodianDailyCheckInIfDue() = bodianBenefitLock.withLock {
    val prefs = context.platformAccountStore.data.first()
    val cookie = decryptCookie(prefs, MusicSource.BODIAN)
    val auth = parseBodianAuth(cookie) ?: return@withLock
    val day = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()
    val marker = "${utilMd5Hex(auth.uid)}:$day"
    if (marker in prefs[Keys.BODIAN_CHECKIN_DAYS].orEmpty()) {
        android.util.Log.i("BodianAccount", "Daily check-in already confirmed for $day")
        return@withLock
    }
    val nowMs = System.currentTimeMillis()
    if ((bodianBenefitRetryAfterMs[marker] ?: 0L) > nowMs) {
        android.util.Log.i("BodianAccount", "Daily check-in in retry backoff")
        return@withLock
    }
    val network = context.getSystemService(ConnectivityManager::class.java)
    if (network?.getNetworkCapabilities(network.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) {
        android.util.Log.w("BodianAccount", "Daily check-in skipped: no active internet capability")
        return@withLock
    }
    val confirmed = try {
        val (httpOk, root) = bodianApi.getRawRoot(
            path = "ucenter/vip/give/popup",
            params = mapOf("action" to "play"),
            auth = auth,
        )
        val code = root?.bodianLong("code")
        val ok = classifyBodianDailyCheckInResponse(httpOk, root)
        android.util.Log.i("BodianAccount", "Daily check-in httpOk=$httpOk code=$code confirmed=$ok")
        ok
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        android.util.Log.w("BodianAccount", "Daily check-in request failed (${failure.javaClass.simpleName})")
        false
    }
    if (confirmed) {
        bodianBenefitRetryAfterMs.remove(marker)
        context.platformAccountStore.edit { current ->
            val kept = current[Keys.BODIAN_CHECKIN_DAYS].orEmpty().filterTo(mutableSetOf()) { it.endsWith(":$day") }
            kept.add(marker)
            current[Keys.BODIAN_CHECKIN_DAYS] = kept
        }
        if (context.platformAccountStore.data.first()[Keys.BODIAN] == prefs[Keys.BODIAN]) {
            refreshSession(MusicSource.BODIAN)
        }
    } else {
        bodianBenefitRetryAfterMs[marker] = System.currentTimeMillis() + 3 * 60_000L
    }
}

internal suspend fun PlatformAccountRepository.refreshBodianSession(base: PlatformSession, cookie: String): PlatformSession {
    if (!base.loggedIn) return base
    val auth = parseBodianAuth(cookie) ?: return base
    val data = bodianApi.get(
        path = "ucenter/users/pub/${auth.uid}",
        params = mapOf("fromUid" to auth.uid, "platform" to "ios"),
        auth = auth,
    )
    val userInfo = data.bodianObj("userInfo") ?: data
    val nickname = userInfo.bodianText("nickname", "name").ifBlank { base.nickname }
    val avatar = bodianArtworkUrl(userInfo.bodianText("headImg", "pic", "avatar")).ifBlank { base.avatarUrl }
    val vipRaw = userInfo.bodianLong("vip", "isVip", "vipType", "vip_type", "svip")
        ?: data.bodianLong("vip", "isVip", "vipType", "vip_type")
    val vipExpire = userInfo.bodianLong("vipEndTime", "vipExpireTime", "vip_expire_time")
    val vipExpireSec = vipExpire?.let { if (it > 9_999_999_999L) it / 1_000L else it }
    val vipActive = when {
        vipRaw != null -> vipRaw > 0L
        vipExpireSec != null -> vipExpireSec > System.currentTimeMillis() / 1000L
        else -> null
    }
    val svipRaw = userInfo.bodianLong("svip") ?: data.bodianLong("svip")
    val bodianSvip = (svipRaw ?: 0L) > 0L
    return base.copy(
        writeReady = true,
        sessionExpired = false,
        message = "",
        nickname = nickname,
        avatarUrl = avatar,
        vipType = when {
            bodianSvip -> 2
            vipActive == true -> 1
            else -> 0
        },
        vipKnown = vipActive != null || bodianSvip,
        vipLabel = when {
            bodianSvip -> "SVIP"
            vipActive == true -> "VIP"
            else -> ""
        },
        vipTier = when {
            bodianSvip -> 3
            vipActive == true -> 2
            else -> 0
        },
    )
}

internal suspend fun PlatformAccountRepository.loadBodianDailySongs(): List<Song> {
    val cookie = requireCookie(MusicSource.BODIAN)
    val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
    val dailyDetail = readAttemptOrNull {
        bodianApi.get("service/home/aiPlaylistDetail", mapOf("index" to "0", "fromUid" to auth.uid), auth)
    }
    val dailySongs = dailyDetail?.let(::parseBodianDailySongsPayload).orEmpty()
    if (dailySongs.isNotEmpty()) return dailySongs

    val discoverModule = readAttemptOrNull {
        bodianApi.get("service/home/module", mapOf("moduleId" to "1", "fromUid" to auth.uid), auth)
    }
    val moduleDaily = discoverModule?.let(::parseBodianDailySongsPayload).orEmpty()
    if (moduleDaily.isNotEmpty()) return moduleDaily

    val fallback = bodianApi.get("service/home/module", mapOf("moduleId" to "3", "fromUid" to auth.uid), auth)
    return parseBodianDailySongsPayload(fallback)
}

internal suspend fun PlatformAccountRepository.bodianFondPlaylistId(auth: BodianAuth): String {
    val data = bodianApi.get("service/playlist/fond", mapOf("userId" to auth.uid, "fromUid" to auth.uid), auth)
    return data.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString().orEmpty()
}

internal suspend fun PlatformAccountRepository.loadBodianPlaylists(): List<PlatformPlaylist> {
    val cookie = requireCookie(MusicSource.BODIAN)
    val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
    val userParams = mapOf("userId" to auth.uid, "fromUid" to auth.uid)
    val result = mutableListOf<PlatformPlaylist>()
    val seenRawIds = mutableSetOf<String>()

    val (fondData, firstCreatedData, firstCollectedData) = coroutineScope {
        val fondJob = async {
            readAttemptOrNull { bodianApi.get("service/playlist/fond", userParams, auth) }
        }
        val createdPage1Job = async {
            bodianApi.get(
                path = "service/playlist/userCreate",
                params = userParams + mapOf("pn" to "1", "rn" to BODIAN_PLAYLIST_PAGE_SIZE.toString()),
                auth = auth,
            )
        }
        val collectedPage1Job = async {
            readAttemptOrNull {
                bodianApi.get(
                    path = "service/collect/$BODIAN_SOURCE_OTHERS/list",
                    params = userParams + mapOf("pn" to "1", "rn" to BODIAN_PLAYLIST_PAGE_SIZE.toString()),
                    auth = auth,
                )
            }
        }
        Triple(fondJob.await(), createdPage1Job.await(), collectedPage1Job.await())
    }
    val fondRawId = fondData?.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString()
    if (fondData != null && fondRawId != null) {
        parseBodianPlaylist(fondData, forcedSource = BODIAN_SOURCE_OWN, owned = true, favorite = true)?.let { fond ->
            result += fond
            seenRawIds += fondRawId
        }
    }

    var prevCreatedIds = emptyList<Long>()
    for (pn in 1..10) {
        val createdData = if (pn == 1) firstCreatedData else try {
            bodianApi.get(
                path = "service/playlist/userCreate",
                params = userParams + mapOf("pn" to pn.toString(), "rn" to BODIAN_PLAYLIST_PAGE_SIZE.toString()),
                auth = auth,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            break
        }
        val createdRows = createdData.bodianArray("playLists", "list")
        val createdIds = bodianRowIds(createdRows)
        if (createdRows.isEmpty() || (prevCreatedIds.isNotEmpty() && createdIds == prevCreatedIds)) break
        createdRows.forEach { wire ->
            val rawId = wire.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString() ?: return@forEach
            val isFond = rawId == fondRawId
            if (isFond) {
                val idx = result.indexOfFirst { it.favorite }
                if (idx >= 0) {
                    parseBodianPlaylist(wire, forcedSource = BODIAN_SOURCE_OWN, owned = true, favorite = true)?.let { enriched ->
                        result[idx] = enriched.copy(
                            name = result[idx].name.ifBlank { enriched.name },
                            artworkUrl = result[idx].artworkUrl.ifBlank { enriched.artworkUrl },
                            trackCount = maxOf(result[idx].trackCount, enriched.trackCount),
                        )
                    }
                }
                return@forEach
            }
            if (seenRawIds.add(rawId)) {
                parseBodianPlaylist(wire, forcedSource = BODIAN_SOURCE_OWN, owned = true, favorite = false)?.let { result += it }
            }
        }
        val continueCreated = shouldContinueBodianPlaylistPagination(
            pageNum = pn,
            pageSize = BODIAN_PLAYLIST_PAGE_SIZE,
            rawBatchSize = createdRows.size,
            totalCount = createdData.bodianInt("total"),
            previousPageIds = prevCreatedIds,
            currentPageIds = createdIds,
            maxPages = 10,
        )
        prevCreatedIds = createdIds
        if (!continueCreated) break
    }

    if (firstCollectedData != null) {
        readAttemptOrNull {
            var prevCollectedIds = emptyList<Long>()
            for (pn in 1..20) {
                val collected = if (pn == 1) firstCollectedData else bodianApi.get(
                    path = "service/collect/$BODIAN_SOURCE_OTHERS/list",
                    params = userParams + mapOf("pn" to pn.toString(), "rn" to BODIAN_PLAYLIST_PAGE_SIZE.toString()),
                    auth = auth,
                )
                val rows = collected.bodianArray("playLists", "list")
                val rowIds = bodianRowIds(rows)
                if (rows.isEmpty() || (prevCollectedIds.isNotEmpty() && rowIds == prevCollectedIds)) break
                rows.forEach { wire ->
                    val rawId = wire.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString() ?: return@forEach
                    val st = wire.bodianInt("sourceType", "source") ?: BODIAN_SOURCE_OTHERS
                    if (st != BODIAN_SOURCE_ALBUM && st != BODIAN_SOURCE_ARTIST && seenRawIds.add("c:$rawId")) {
                        val effectiveSource = st.takeIf { it > 0 } ?: BODIAN_SOURCE_OTHERS
                        parseBodianPlaylist(wire, forcedSource = effectiveSource, owned = false, favorite = false)?.let {
                            result += it
                        }
                    }
                }
                val continueCollected = shouldContinueBodianPlaylistPagination(
                    pageNum = pn,
                    pageSize = BODIAN_PLAYLIST_PAGE_SIZE,
                    rawBatchSize = rows.size,
                    totalCount = collected.bodianInt("total"),
                    previousPageIds = prevCollectedIds,
                    currentPageIds = rowIds,
                    maxPages = 20,
                )
                prevCollectedIds = rowIds
                if (!continueCollected) break
            }
        }
    }
    return result
}

internal suspend fun PlatformAccountRepository.loadBodianPlaylistSongs(
    playlist: PlatformPlaylist,
    cookie: String,
): Pair<PlatformPlaylist, List<Song>> {
    val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
    val parsed = parseBodianPlaylistId(playlist.id) ?: error("波点歌单编号无效")
    val sourceOrder = listOf(parsed.sourceType, BODIAN_SOURCE_OWN, BODIAN_SOURCE_OTHERS, BODIAN_SOURCE_LIKED)
        .filter { it > 0 }
        .distinct()
    var infoObj: JsonObject? = null
    var matchedSource = if (playlist.owned || playlist.favorite) BODIAN_SOURCE_OWN else BODIAN_SOURCE_OTHERS
    for (st in sourceOrder) {
        try {
            val candidate = bodianApi.get("service/playlist/info/${parsed.rawId}", mapOf("source" to st.toString()), auth)
            val candidateName = candidate.bodianText("name", "title")
            if (candidateName.isBlank()) continue
            val candidateCount = candidate.bodianInt("musicCount", "musicCnt", "musicnum", "musicNum", "songCount", "total") ?: 0
            if (infoObj == null || candidateCount > 0) {
                infoObj = candidate
                matchedSource = st
            }
            if (candidateCount > 0) break
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: BodianApiException) {
            continue
        }
    }
    val loaded = fetchAllBodianPlaylistSongs(
        api = bodianApi,
        rawId = parsed.rawId,
        sourceOrder = sourceOrder,
        preferredSource = matchedSource,
        auth = auth,
    )
    val songs = loaded.songs
    val resolvedSource = loaded.effectiveSource
    val updatedMeta = infoObj?.let { info ->
        val creatorId = info.bodianLong("creatorId", "creator_id")?.toString()
        val isOwned = playlist.owned || playlist.favorite || creatorId == auth.uid
        parseBodianPlaylist(
            wire = info,
            forcedSource = if (isOwned) BODIAN_SOURCE_OWN else resolvedSource,
            owned = isOwned,
            favorite = playlist.favorite,
        )?.copy(
            id = playlist.id,
            trackCount = songs.size,
            artworkUrl = bodianArtworkUrl(info.bodianText("pic")).ifBlank { playlist.artworkUrl },
        )
    } ?: playlist.copy(trackCount = songs.size)
    return updatedMeta to songs
}

internal suspend fun PlatformAccountRepository.bodianCreatePlaylist(name: String, cookie: String): PlatformPlaylist {
    val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
    val data = bodianApi.post(
        path = "service/playlist",
        body = buildJsonObject {
            put("name", name)
            put("private", false)
        },
        auth = auth,
    )
    val rawId = data.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString()
        ?: error("波点音乐未返回新建歌单编号")
    return PlatformPlaylist(
        source = MusicSource.BODIAN,
        id = bodianPlaylistId(BODIAN_SOURCE_OWN, rawId),
        name = name,
        trackCount = 0,
        writable = true,
        owned = true,
        platformData = mapOf(
            BODIAN_PLAYLIST_RAW_ID_KEY to rawId,
            BODIAN_PLAYLIST_SOURCE_KEY to BODIAN_SOURCE_OWN.toString(),
        ),
    )
}

internal suspend fun PlatformAccountRepository.bodianDeletePlaylist(playlist: PlatformPlaylist, cookie: String) {
    val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
    val parsed = parseBodianPlaylistId(playlist.id) ?: error("波点歌单编号无效")
    bodianApi.delete(
        path = "service/playlist",
        body = buildJsonObject {
            put("playlistIds", buildJsonArray { add(JsonPrimitive(parsed.rawId.toLong())) })
        },
        auth = auth,
    )
}

internal suspend fun PlatformAccountRepository.bodianAddSong(playlist: PlatformPlaylist, song: Song, cookie: String) {
    val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
    val parsed = parseBodianPlaylistId(playlist.id) ?: error("波点歌单编号无效")
    val trackId = bodianTrackId(song)?.toLongOrNull() ?: error("缺少有效的波点歌曲编号")
    bodianApi.post(
        path = "service/playlist/music",
        body = buildJsonObject {
            put("playListId", parsed.rawId.toLong())
            put("musicIdList", buildJsonArray { add(JsonPrimitive(trackId)) })
        },
        auth = auth,
    )
}

internal suspend fun PlatformAccountRepository.bodianRemoveSong(playlist: PlatformPlaylist, song: Song, cookie: String) {
    val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
    val parsed = parseBodianPlaylistId(playlist.id) ?: error("波点歌单编号无效")
    val trackId = bodianTrackId(song)?.toLongOrNull() ?: error("缺少有效的波点歌曲编号")
    bodianApi.post(
        path = "service/playlist/music/delete",
        body = buildJsonObject {
            put("playListId", parsed.rawId.toLong())
            put("musicIdList", buildJsonArray { add(JsonPrimitive(trackId)) })
        },
        auth = auth,
    )
}

internal suspend fun PlatformAccountRepository.bodianSetLiked(song: Song, target: Boolean, cookie: String) {
    val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
    val trackId = bodianTrackId(song)?.toLongOrNull() ?: error("缺少有效的波点歌曲编号")
    val fondId = bodianFondPlaylistId(auth).toLongOrNull() ?: error("当前波点账号尚未初始化红心歌单")
    bodianApi.post(
        path = if (target) "service/playlist/music" else "service/playlist/music/delete",
        body = buildJsonObject {
            put("playListId", fondId)
            put("musicIdList", buildJsonArray { add(JsonPrimitive(trackId)) })
        },
        auth = auth,
    )
}

internal suspend fun PlatformAccountRepository.bodianIsSongLiked(song: Song): Boolean {
    val trackId = bodianTrackId(song) ?: return false
    val cookie = requireCookie(MusicSource.BODIAN)
    val auth = parseBodianAuth(cookie) ?: return false
    val fondId = bodianFondPlaylistId(auth)
    if (fondId.isBlank()) return false
    var prevIds = emptyList<Long>()
    for (pn in 1..BODIAN_PLAYLIST_MAX_PAGES) {
        val page = bodianApi.get(
            path = "service/playlist/$fondId/musicList",
            params = mapOf("pn" to pn.toString(), "rn" to BODIAN_PLAYLIST_PAGE_SIZE.toString(), "source" to BODIAN_SOURCE_OWN.toString()),
            auth = auth,
        )
        val batch = page.bodianArray("list", "musicList")
        if (batch.any { it.bodianLong("id", "musicId")?.toString() == trackId }) return true
        val pageIds = bodianRowIds(batch)
        val continueMore = shouldContinueBodianPlaylistPagination(
            pageNum = pn,
            pageSize = BODIAN_PLAYLIST_PAGE_SIZE,
            rawBatchSize = batch.size,
            totalCount = page.bodianInt("total"),
            previousPageIds = prevIds,
            currentPageIds = pageIds,
        )
        prevIds = pageIds
        if (!continueMore) break
    }
    return false
}

internal suspend fun PlatformAccountRepository.bodianCollectState(sourceType: Int, rawId: String, auth: BodianAuth): Boolean {
    val data = bodianApi.get(
        path = "service/collect/multipleState",
        params = mapOf("source" to sourceType.toString(), "sourceIds" to rawId),
        auth = auth,
    )
    return data.bodianArray("result", "list").any { row ->
        row.bodianLong("id", "sourceId")?.toString() == rawId && row.bodianBool("collect", "isCollect", "collected") == true
    }
}

internal suspend fun PlatformAccountRepository.bodianCollectWrite(sourceType: Int, rawId: String, collect: Boolean, auth: BodianAuth) {
    val rawLong = rawId.toLongOrNull() ?: error("波点收藏目标编号无效")
    val uidLong = auth.uid.toLongOrNull() ?: error("波点音乐账号信息无效")
    bodianApi.post(
        path = "service/collect",
        body = buildJsonObject {
            put("source", sourceType)
            put("sourceId", buildJsonArray { add(JsonPrimitive(rawLong)) })
            put("op", if (collect) 1 else 2)
            put("uid", uidLong)
            put("token", auth.token)
        },
        auth = auth,
    )
}
