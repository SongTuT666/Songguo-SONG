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

private const val PRIVATE_RADAR_PLAYLIST_ID = 3_136_952_023L
private const val EXCLUSIVE_PLAYLIST_BATCH_SIZE = 6
private const val RECOMMENDED_PLAYLISTS_TTL_MS = 30 * 60_000L

private fun parseWindowDate(value: String): LocalDate? = runCatching { LocalDate.parse(value) }.getOrNull()

private fun sanitizeDailySong(song: Song): Song = song.copy(remoteStreamUrl = null)

internal suspend fun NeteaseAccountRepository.readDailySongsFromDisk(accountId: String): CachedNeteaseDailySongs? = withContext(Dispatchers.IO) {
    val payload = runCatching {
        context.neteaseDailyCacheStore.data
            .first()[dailySongsCacheKey]
            ?.let { json.decodeFromString<CachedDailySongsPayload>(it) }
    }.getOrElse { if (it is CancellationException) throw it else null }
    payload?.takeIf { isRecommendationCacheForAccount(it.accountId, accountId) }
        ?.windowDate?.let { parseWindowDate(it) }?.let { date ->
        CachedNeteaseDailySongs(date, payload.loadedAt, payload.songs, accountId, payload.detailsReady)
    }
}

internal suspend fun NeteaseAccountRepository.writeDailySongsToDisk(cache: CachedNeteaseDailySongs) {
    val payload = CachedDailySongsPayload(
        windowDate = cache.date.toString(),
        loadedAt = cache.loadedAt,
        songs = cache.songs.map(::sanitizeDailySong),
        accountId = cache.accountId,
        detailsReady = cache.detailsReady,
    )
    try {
        if (session.first()?.profile?.userId?.toString() != cache.accountId) return
        context.neteaseDailyCacheStore.edit { prefs ->
            if (dailySongsCache.value == cache && dailyPreviewState.snapshots.value?.accountId == cache.accountId) {
                prefs[dailySongsCacheKey] = json.encodeToString(payload)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Display caching must not skip the real song-detail/quality validation below.
    }
}

internal suspend fun NeteaseAccountRepository.readRadarFromDisk(accountId: String): CachedPrivateRadarPayload? = withContext(Dispatchers.IO) {
    runCatching {
        context.neteaseDailyCacheStore.data
            .first()[privateRadarCacheKey]
            ?.let { json.decodeFromString<CachedPrivateRadarPayload>(it) }
            ?.takeIf { payload ->
                isRecommendationCacheForAccount(payload.accountId, accountId) && payload.songs.isNotEmpty()
            }
    }.getOrElse { if (it is CancellationException) throw it else null }
}

internal suspend fun NeteaseAccountRepository.writeRadarToDisk(payload: CachedPrivateRadarPayload) {
    try {
        if (session.first()?.profile?.userId?.toString() != payload.accountId) return
        context.neteaseDailyCacheStore.edit { prefs ->
            if (privateRadarCache.value == payload) prefs[privateRadarCacheKey] = json.encodeToString(payload)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Best-effort cache write; never crash background scope.
    }
}

/** 只请求日推歌曲，首页和日推页不再附带加载推荐歌单。 */
internal suspend fun NeteaseAccountRepository.loadDailySongsImpl(
    forceRefresh: Boolean,
    allowStaleOnFailure: Boolean,
): List<Song> = withContext(Dispatchers.IO) {
    val current = session.first() ?: run {
        dailyPreviewState.clear()
        dailySongsCache.value = null
        return@withContext emptyList()
    }
    val accountId = current.profile.userId.toString()
    val token = dailyPreviewState.bind(accountId)
    val today = NeteaseRecommendationRefresh.dailyWindowDate()
    val requestedAt = System.currentTimeMillis()
    fun freshCache(): List<Song>? = dailySongsCache.value?.takeIf { cached ->
        !forceRefresh && cached.accountId == accountId && cached.date == today &&
            cached.detailsReady && cached.songs.all { it.hasPlaybackQualityAvailability }
    }?.songs
    fun publish(cache: CachedNeteaseDailySongs) {
        dailyPreviewState.publish(token, cache.date, cache.songs,
            cache.detailsReady && cache.songs.all { it.hasPlaybackQualityAvailability })
    }
    freshCache()?.let { songs ->
        dailyPreviewState.publish(token, today, songs, qualityReady = true)
        return@withContext songs
    }
    dailySongLoadLock.withLock {
        if (!dailyPreviewState.isCurrent(token) || session.first()?.profile?.userId != current.profile.userId) {
            return@withLock emptyList()
        }
        if (dailySongsCache.value?.accountId != accountId) dailySongsCache.value = null
        if (dailySongsCache.value == null) dailySongsCache.value = readDailySongsFromDisk(accountId)
        dailySongsCache.value?.let(::publish)
        freshCache()?.let { return@withLock it }
        if (forceRefresh) dailySongsCache.value?.takeIf { it.date == today && it.loadedAt >= requestedAt && it.detailsReady }
            ?.songs?.let { return@withLock it }
        try {
            // The daily request establishes the recommendation set once per 06:00 window.
            // Incomplete quality metadata is retried separately, never by changing that set.
            val reusable = dailySongsCache.value?.takeIf { !forceRefresh && it.date == today }
            val basic = reusable ?: run {
                val response = api.dailyRecommendedSongs(cookie = current.cookie)
                if (response.code != 200) throw MetadataResponseException(response.code,
                    response.message.ifBlank { "网易云每日推荐歌曲加载失败（${response.code}）" })
                val songs = response.data?.dailySongs.orEmpty().map { it.toSong(it.privilege).copy(remoteStreamUrl = null) }
                CachedNeteaseDailySongs(today, System.currentTimeMillis(), songs, accountId, detailsReady = false)
            }
            currentCoroutineContext().ensureActive()
            if (!dailyPreviewState.isCurrent(token) || session.first()?.profile?.userId != current.profile.userId) return@withLock emptyList()
            dailySongsCache.value = basic
            publish(basic)
            // This small projection is available to Home before songDetails starts.
            writeDailySongsToDisk(basic)
            val detailResponse = basic.songs.takeIf { it.isNotEmpty() }?.let { tracks ->
                val idsJson = tracks.joinToString(prefix = "[", postfix = "]") { "{\"id\":${it.id}}" }
                runCatching { api.songDetails(idsJson, current.cookie) }
                    .getOrElse { if (!isTransientMetadataFailure(it)) throw it else null }
                    ?.also { details ->
                        if (details.code != 200) throw MetadataResponseException(details.code,
                            "网易云歌曲资料加载失败（${details.code}）")
                    }
            }
            val detailsById = detailResponse?.songs.orEmpty().associateBy(NeteaseTrack::id)
            val privilegesById = detailResponse?.privileges.orEmpty().associateBy(NeteasePrivilege::id)
            val enriched = basic.songs.map { daily ->
                detailsById[daily.id]?.let { track ->
                    track.toSong(privilegesById[track.id]).copy(remoteStreamUrl = null)
                } ?: daily
            }
            currentCoroutineContext().ensureActive()
            if (!dailyPreviewState.isCurrent(token) || session.first()?.profile?.userId != current.profile.userId) return@withLock emptyList()
            val cache = basic.copy(songs = enriched, detailsReady = basic.songs.isEmpty() || detailResponse != null)
            dailySongsCache.value = cache
            publish(cache)
            writeDailySongsToDisk(cache)
            enriched
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!dailyPreviewState.isCurrent(token) || session.first()?.profile?.userId != current.profile.userId) return@withLock emptyList()
            if (!allowStaleOnFailure || !isTransientMetadataFailure(error)) throw error
            dailySongsCache.value?.takeIf { it.accountId == accountId && it.songs.isNotEmpty() }?.songs
                ?: throw error
        }
    }
}

/** 使用当前登录 Cookie 读取网易云客户端的“私人雷达”共享歌单。 */
internal suspend fun NeteaseAccountRepository.loadPrivateRadarImpl(
    forceRefresh: Boolean,
    allowStaleOnFailure: Boolean,
): Pair<RemotePlaylist?, List<Song>> {
    val current = session.first() ?: return (null to emptyList<Song>()).also { privateRadarCache.value = null }
    val accountId = current.profile.userId.toString()
    val token = dailyPreviewState.bind(accountId)
    val requestedAt = System.currentTimeMillis()
    val cacheAtRequest = privateRadarCache.value

    fun reusableCache(): CachedPrivateRadarPayload? = privateRadarCache.value?.takeIf {
        it.accountId == accountId && NeteaseRecommendationRefresh.isRadarCacheFresh(it.windowDate, it.loadedAt) &&
            it.songs.all { song -> song.hasPlaybackQualityAvailability } &&
            (!forceRefresh || it !== cacheAtRequest && it.loadedAt >= requestedAt)
    }
    reusableCache()?.let { return it.playlist to it.songs }
    return privateRadarLoadLock.withLock {
        if (!dailyPreviewState.isCurrent(token)) return@withLock null to emptyList()
        if (privateRadarCache.value?.accountId != accountId) privateRadarCache.value = null
        reusableCache()?.let { return@withLock (it.playlist to it.songs) }
        if (privateRadarCache.value == null) {
            val disk = readRadarFromDisk(accountId)
            if (!dailyPreviewState.isCurrent(token)) return@withLock null to emptyList()
            privateRadarCache.value = disk
            if (!forceRefresh) reusableCache()?.let { return@withLock (it.playlist to it.songs) }
        }
        if (session.first()?.profile?.userId != current.profile.userId) return@withLock null to emptyList()
        // A request started before the boundary still belongs to the prior window.
        val windowDate = NeteaseRecommendationRefresh.dailyWindowDate(Instant.ofEpochMilli(System.currentTimeMillis()))
        val (playlist, songs) = try {
            loadPlaylistSongs(playlistId = PRIVATE_RADAR_PLAYLIST_ID, forceRefresh = true)
        } catch (error: Exception) {
            if (forceRefresh || !allowStaleOnFailure || !isTransientMetadataFailure(error)) throw error
            currentCoroutineContext().ensureActive()
            if (!dailyPreviewState.isCurrent(token)) return@withLock null to emptyList()
            return@withLock privateRadarCache.value?.takeIf { it.accountId == accountId }
                ?.let { it.playlist to it.songs } ?: (null to emptyList())
        }
        currentCoroutineContext().ensureActive()
        if (!dailyPreviewState.isCurrent(token) || session.first()?.profile?.userId != current.profile.userId) return@withLock null to emptyList()
        val payload = CachedPrivateRadarPayload(
            windowDate = windowDate.toString(),
            loadedAt = System.currentTimeMillis(),
            playlist = playlist,
            songs = songs.map(::sanitizeDailySong),
            accountId = accountId,
        )
        privateRadarCache.value = payload
        cacheRefreshScope.launch { writeRadarToDisk(payload) }
        return@withLock (playlist to payload.songs)
    }
}

/** Fast local-only restore of cached Netease radar playlists (雷达歌单) for Home cold-start. */
internal suspend fun NeteaseAccountRepository.restoreRadarPlaylistsDiskCacheImpl(): List<NeteaseRecommendedPlaylist> = withContext(Dispatchers.IO) {
    val accountId = session.first()?.profile?.userId?.toString().orEmpty()
    if (accountId.isBlank()) {
        radarPlaylistsCache.value = null
        return@withContext emptyList()
    }
    radarPlaylistsCache.value?.takeIf { it.accountId == accountId && it.playlists.isNotEmpty() }?.let {
        return@withContext it.playlists
    }
    val disk = readRadarPlaylistsFromDisk(accountId) ?: return@withContext emptyList()
    if (radarPlaylistsCache.value?.accountId != accountId || radarPlaylistsCache.value?.playlists.isNullOrEmpty()) {
        radarPlaylistsCache.value = disk
    }
    disk.playlists
}

/** Loads personalized Netease radar playlists (雷达歌单: 私人雷达/会员雷达/怀旧雷达/时光雷达等) via homepage block API. */
internal suspend fun NeteaseAccountRepository.loadRadarPlaylistsImpl(
    forceRefresh: Boolean,
    allowStaleOnFailure: Boolean,
): List<NeteaseRecommendedPlaylist> = withContext(Dispatchers.IO) {
    val current = session.first() ?: run {
        radarPlaylistsCache.value = null
        return@withContext emptyList()
    }
    val accountId = current.profile.userId.toString()
    val now = System.currentTimeMillis()
    radarPlaylistsCache.value?.takeIf { cached ->
        !forceRefresh && cached.accountId == accountId && cached.playlists.isNotEmpty() &&
            now - cached.loadedAt < RECOMMENDED_PLAYLISTS_TTL_MS
    }?.let { return@withContext it.playlists }

    radarPlaylistsLoadLock.withLock {
        val active = session.first() ?: run {
            radarPlaylistsCache.value = null
            return@withLock emptyList()
        }
        if (active.profile.userId.toString() != accountId) return@withLock emptyList()
        if (radarPlaylistsCache.value?.accountId != accountId) {
            radarPlaylistsCache.value = readRadarPlaylistsFromDisk(accountId)
        }
        val currentCache = radarPlaylistsCache.value
        if (!forceRefresh && currentCache != null && currentCache.playlists.isNotEmpty() &&
            System.currentTimeMillis() - currentCache.loadedAt < RECOMMENDED_PLAYLISTS_TTL_MS
        ) {
            return@withLock currentCache.playlists
        }
        try {
            val merged = LinkedHashMap<Long, NeteaseRecommendedPlaylist>()
            var privateRadarFromOtherBlock: NeteaseRecommendedPlaylist? = null
            var cursor: String? = null
            val seenBlockCodes = mutableListOf<String>()
            for (page in 0 until 3) {
                val root = cryptoClient.homepageBlockPage(
                    cookie = active.cookie,
                    refresh = forceRefresh && page == 0,
                    cursor = cursor,
                )
                val blocks = ((root["data"] as? JsonObject)?.get("blocks") as? JsonArray)
                blocks?.forEach { el ->
                    val code = ((el as? JsonObject)?.get("blockCode") as? JsonPrimitive)?.contentOrNull
                    if (!code.isNullOrBlank()) seenBlockCodes += code
                }
                val pageRadars = parseNeteaseRadarPlaylists(root)
                pageRadars.forEach { merged.putIfAbsent(it.id, it) }
                if (privateRadarFromOtherBlock == null && PRIVATE_RADAR_PLAYLIST_ID !in merged) {
                    privateRadarFromOtherBlock = parseNeteasePrivateRadarFromHomepage(root)
                }
                if (merged.isNotEmpty()) break
                val nextCursor = parseNeteaseHomepageNextCursor(root)
                if (nextCursor.isNullOrBlank() || nextCursor == cursor) break
                cursor = nextCursor
            }
            val ordered = buildList {
                if (PRIVATE_RADAR_PLAYLIST_ID !in merged) {
                    privateRadarFromOtherBlock?.let(::add)
                }
                addAll(merged.values)
            }.distinctBy(NeteaseRecommendedPlaylist::id)
            val list = if (ordered.isNotEmpty()) {
                ordered
            } else {
                // Fallback to the official single Private Radar playlist if homepage blocks temporarily omit MGC.
                val (playlist, songs) = try {
                    loadPrivateRadar(forceRefresh = forceRefresh, allowStaleOnFailure = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null to emptyList()
                }
                val cover = playlist?.coverUrl?.takeIf(String::isNotBlank)
                    ?: songs.firstOrNull()?.remoteArtworkUrl.orEmpty()
                if (playlist != null || songs.isNotEmpty()) {
                    listOf(
                        NeteaseRecommendedPlaylist(
                            id = PRIVATE_RADAR_PLAYLIST_ID,
                            name = "私人雷达",
                            coverUrl = httpsUrl(cover),
                            trackCount = songs.size.takeIf { it > 0 } ?: (playlist?.trackCount ?: 0),
                            copywriter = "根据你的听歌口味每日更新",
                            creatorName = "网易云音乐",
                        ),
                    )
                } else emptyList()
            }
            android.util.Log.i(
                "NeteaseRadar",
                "loadRadarPlaylists count=${list.size} blocks=${seenBlockCodes.take(12)} titles=${list.take(6).map { "${it.id}:${it.name}" }}",
            )
            if (list.isEmpty()) error("网易云暂未返回雷达歌单，请稍后重试")
            val payload = CachedRecommendedPlaylistsPayload(
                loadedAt = System.currentTimeMillis(),
                playlists = list,
                accountId = accountId,
            )
            if (session.first()?.profile?.userId?.toString().orEmpty() == accountId) {
                radarPlaylistsCache.value = payload
                writeRadarPlaylistsToDisk(payload)
            }
            list
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (allowStaleOnFailure) {
                radarPlaylistsCache.value?.takeIf { it.accountId == accountId && it.playlists.isNotEmpty() }
                    ?.playlists?.let { return@withLock it }
            }
            throw error
        }
    }
}

/** Fast local-only restore of cached exclusive recommended playlists (专属歌单) for Home cold-start. */
internal suspend fun NeteaseAccountRepository.restoreRecommendedPlaylistsDiskCacheImpl(): List<NeteaseRecommendedPlaylist> = withContext(Dispatchers.IO) {
    val accountId = session.first()?.profile?.userId?.toString().orEmpty()
    recommendedPlaylistsCache.value?.takeIf { it.accountId == accountId && it.playlists.isNotEmpty() }?.let {
        return@withContext it.playlists
    }
    val disk = readRecommendedPlaylistsFromDisk(accountId) ?: return@withContext emptyList()
    if (recommendedPlaylistsCache.value?.let { it.accountId == accountId && it.playlists.isNotEmpty() } != true &&
        session.first()?.profile?.userId?.toString().orEmpty() == accountId
    ) {
        recommendedPlaylistsCache.value = disk
    }
    disk.playlists
}

/**
 * Loads a refreshable batch of 6 exclusive playlists (歌单广场 -> 推荐 -> 专属歌单)
 * via Netease's official `/api/personalized/playlist/recommend` EAPI endpoint.
 */
internal suspend fun NeteaseAccountRepository.loadRecommendedPlaylistsImpl(
    forceRefresh: Boolean,
    allowStaleOnFailure: Boolean,
): List<NeteaseRecommendedPlaylist> = withContext(Dispatchers.IO) {
    val current = session.first()
    val accountId = current?.profile?.userId?.toString().orEmpty()
    val now = System.currentTimeMillis()
    recommendedPlaylistsCache.value?.takeIf { cached ->
        !forceRefresh && cached.accountId == accountId && cached.playlists.isNotEmpty() &&
            now - cached.loadedAt < RECOMMENDED_PLAYLISTS_TTL_MS
    }?.let { return@withContext it.playlists }

    recommendedPlaylistsLoadLock.withLock {
        val active = session.first()
        val activeAccountId = active?.profile?.userId?.toString().orEmpty()
        if (activeAccountId != accountId) return@withLock emptyList()
        if (recommendedPlaylistsCache.value?.accountId != accountId) {
            recommendedPlaylistsCache.value = readRecommendedPlaylistsFromDisk(accountId)
        }
        val currentCache = recommendedPlaylistsCache.value
        if (!forceRefresh && currentCache != null && currentCache.playlists.isNotEmpty() &&
            System.currentTimeMillis() - currentCache.loadedAt < RECOMMENDED_PLAYLISTS_TTL_MS
        ) {
            return@withLock currentCache.playlists
        }
        val previousIds = currentCache?.playlists?.map(NeteaseRecommendedPlaylist::id)?.toSet().orEmpty()
        try {
            var batch = fetchExclusivePlaylistBatch(active?.cookie, refresh = true)
            // If an explicit refresh accidentally returned the exact same 6 IDs, retry once for a fresh set.
            if (forceRefresh && batch.isNotEmpty() && previousIds.isNotEmpty() &&
                batch.map(NeteaseRecommendedPlaylist::id).toSet() == previousIds
            ) {
                val second = fetchExclusivePlaylistBatch(active?.cookie, refresh = true)
                if (second.isNotEmpty()) batch = second
            }
            val list = if (batch.isNotEmpty()) {
                batch.take(EXCLUSIVE_PLAYLIST_BATCH_SIZE)
            } else {
                // Fallback pool rotated 6 at a time if the primary exclusive endpoint is temporarily unreachable.
                val pool = LinkedHashMap<Long, NeteaseRecommendedPlaylist>()
                if (active != null) {
                    readAttemptOrNull { cryptoClient.recommendResource(active.cookie) }
                        ?.let(::parseNeteaseRecommendedPlaylists)
                        ?.forEach { pool.putIfAbsent(it.id, it) }
                }
                val personalized = readAttemptOrNull {
                    cryptoClient.personalizedPlaylists(active?.cookie.orEmpty(), limit = 24)
                } ?: readAttemptOrNull {
                    cryptoClient.personalizedPlaylistsPublic(limit = 24)
                }
                personalized?.let(::parseNeteaseRecommendedPlaylists)?.forEach {
                    pool.putIfAbsent(it.id, it)
                }
                val all = pool.values.filterNot { it.id == PRIVATE_RADAR_PLAYLIST_ID }.toList()
                if (all.size <= EXCLUSIVE_PLAYLIST_BATCH_SIZE) {
                    all
                } else {
                    val step = if (forceRefresh) exclusiveFallbackCursor.incrementAndGet() else exclusiveFallbackCursor.get()
                    val start = ((step * EXCLUSIVE_PLAYLIST_BATCH_SIZE) % all.size).toInt().coerceAtLeast(0)
                    List(EXCLUSIVE_PLAYLIST_BATCH_SIZE) { i -> all[(start + i) % all.size] }
                        .distinctBy(NeteaseRecommendedPlaylist::id)
                }
            }
            android.util.Log.i(
                "NeteaseExclusive",
                "loadExclusivePlaylists force=$forceRefresh count=${list.size} titles=${list.map { "${it.id}:${it.name}" }}",
            )
            if (list.isEmpty()) error("网易云暂未返回专属歌单，请稍后重试")
            val payload = CachedRecommendedPlaylistsPayload(
                loadedAt = System.currentTimeMillis(),
                playlists = list,
                accountId = accountId,
            )
            if (session.first()?.profile?.userId?.toString().orEmpty() == accountId) {
                recommendedPlaylistsCache.value = payload
                writeRecommendedPlaylistsToDisk(payload)
            }
            list
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (allowStaleOnFailure) {
                recommendedPlaylistsCache.value?.takeIf { it.accountId == accountId && it.playlists.isNotEmpty() }
                    ?.playlists?.let { return@withLock it }
            }
            throw error
        }
    }
}

internal suspend fun NeteaseAccountRepository.fetchExclusivePlaylistBatch(
    cookie: String?,
    refresh: Boolean,
): List<NeteaseRecommendedPlaylist> {
    val raw = try {
        cryptoClient.exclusiveRecommendedPlaylists(
            cookie = cookie,
            limit = EXCLUSIVE_PLAYLIST_BATCH_SIZE,
            refresh = refresh,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } ?: return emptyList()
    return parseNeteaseExclusiveRecommendedPlaylists(raw)
        .filterNot { it.id == PRIVATE_RADAR_PLAYLIST_ID }
        .take(EXCLUSIVE_PLAYLIST_BATCH_SIZE)
}

/** Fast local-only restore of cached Personal FM preview for Home card artwork. */
internal suspend fun NeteaseAccountRepository.restorePersonalFmPreviewDiskCacheImpl(): List<Song> = withContext(Dispatchers.IO) {
    val accountId = session.first()?.profile?.userId?.toString().orEmpty()
    if (accountId.isBlank()) return@withContext emptyList()
    personalFmPreviewCache.value?.takeIf { it.accountId == accountId && it.songs.isNotEmpty() }?.let {
        return@withContext it.songs
    }
    val disk = readPersonalFmPreviewFromDisk(accountId) ?: return@withContext emptyList()
    if (personalFmPreviewCache.value?.let { it.accountId == accountId && it.songs.isNotEmpty() } != true) {
        personalFmPreviewCache.value = disk
    }
    disk.songs
}

/** Lightweight 1-batch fetch to populate Home's 私人漫游 card with official Netease FM artwork. */
internal suspend fun NeteaseAccountRepository.loadPersonalFmPreviewImpl(forceRefresh: Boolean): List<Song> = withContext(Dispatchers.IO) {
    val current = session.first() ?: run {
        personalFmPreviewCache.value = null
        return@withContext emptyList()
    }
    val accountId = current.profile.userId.toString()
    val now = System.currentTimeMillis()
    personalFmPreviewCache.value?.takeIf { cached ->
        !forceRefresh && cached.accountId == accountId && cached.songs.isNotEmpty() &&
            now - cached.loadedAt < RECOMMENDED_PLAYLISTS_TTL_MS
    }?.let { return@withContext it.songs }

    personalFmPreviewLoadLock.withLock {
        val active = session.first() ?: return@withLock emptyList()
        if (active.profile.userId.toString() != accountId) return@withLock emptyList()
        if (personalFmPreviewCache.value?.accountId != accountId) {
            personalFmPreviewCache.value = readPersonalFmPreviewFromDisk(accountId)
        }
        val currentCache = personalFmPreviewCache.value
        if (!forceRefresh && currentCache != null && currentCache.songs.isNotEmpty() &&
            System.currentTimeMillis() - currentCache.loadedAt < RECOMMENDED_PLAYLISTS_TTL_MS
        ) {
            return@withLock currentCache.songs
        }
        val root = cryptoClient.personalFm(active.cookie)
        val parsed = parseNeteasePersonalFmSongs(root, json)
        if (parsed.isEmpty()) return@withLock currentCache?.songs.orEmpty()
        val sanitized = parsed.map(::sanitizeDailySong)
        val payload = CachedPersonalFmPreviewPayload(
            loadedAt = System.currentTimeMillis(),
            songs = sanitized,
            accountId = accountId,
        )
        if (session.first()?.profile?.userId?.toString() == accountId) {
            personalFmPreviewCache.value = payload
            writePersonalFmPreviewToDisk(payload)
        }
        sanitized
    }
}

/** Loads a fresh queue of Netease Personal FM (私人漫游) tracks enriched with quality/privilege metadata. */
internal suspend fun NeteaseAccountRepository.loadPersonalFmImpl(
    batches: Int,
    excludeSongIds: Set<Long>,
    updatePreviewCache: Boolean,
): List<Song> = withContext(Dispatchers.IO) {
    val current = session.first() ?: error("请先登录网易云音乐后开启私人漫游")
    val targetRounds = batches.coerceIn(1, 5)
    val targetCount = targetRounds * 3
    val maxRounds = if (excludeSongIds.isEmpty()) targetRounds else (targetRounds + 2).coerceAtMost(6)
    val freshIds = LinkedHashSet<Long>()
    val fallbackIds = LinkedHashSet<Long>()
    val fallbackById = LinkedHashMap<Long, Song>()
    for (round in 0 until maxRounds) {
        currentCoroutineContext().ensureActive()
        val root = try {
            cryptoClient.personalFm(current.cookie)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (round == 0) throw error else break
        }
        val parsed = parseNeteasePersonalFmSongs(root, json)
        parsed.forEach { song ->
            val serviceId = song.neteaseServiceId() ?: song.id
            if (fallbackIds.add(song.id)) fallbackById[song.id] = song
            if (serviceId !in excludeSongIds && song.id !in excludeSongIds) {
                freshIds.add(song.id)
            }
        }
        if (freshIds.size >= targetCount && round + 1 >= targetRounds) break
        if (excludeSongIds.isNotEmpty() && freshIds.size >= targetCount) break
    }
    val selectedIds = if (freshIds.isNotEmpty()) freshIds else fallbackIds
    if (selectedIds.isEmpty()) error("网易云私人漫游暂未返回歌曲，请稍后重试")
    val enriched = enrichNeteaseSongsByIds(selectedIds.toList(), fallbackById, current.cookie)
    if (updatePreviewCache && enriched.isNotEmpty()) {
        val accountId = current.profile.userId.toString()
        val payload = CachedPersonalFmPreviewPayload(
            loadedAt = System.currentTimeMillis(),
            songs = enriched.take(6).map(::sanitizeDailySong),
            accountId = accountId,
        )
        if (session.first()?.profile?.userId?.toString() == accountId) {
            personalFmPreviewCache.value = payload
            writePersonalFmPreviewToDisk(payload)
        }
    }
    enriched
}

/** Loads Netease Heartbeat / Intelligence Mode (心动模式) tracks based on user's liked playlist. */
internal suspend fun NeteaseAccountRepository.loadHeartbeatSongsImpl(preferredSeedSongId: Long?): List<Song> = withContext(Dispatchers.IO) {
    val current = session.first() ?: error("请先登录网易云音乐后开启心动模式")
    val playlists = loadPlaylists(forceRefresh = false).ifEmpty { loadPlaylists(forceRefresh = true) }
    val likedPlaylist = playlists.firstOrNull { it.favorite }
        ?: playlists.firstOrNull { it.owned }
        ?: error("未找到网易云“我喜欢的音乐”歌单，无法开启心动模式")
    val likedIds = readAttemptOrNull { refreshLikedSongs(forceRefresh = false) }.orEmpty()
    val seedId = when {
        preferredSeedSongId != null && preferredSeedSongId > 0L &&
            (likedIds.isEmpty() || preferredSeedSongId in likedIds) -> preferredSeedSongId
        likedIds.isNotEmpty() -> likedIds.random()
        else -> {
            val (_, tracks) = loadPlaylistSongs(likedPlaylist.id, forceRefresh = false)
            tracks.randomOrNull()?.neteaseServiceId()
        }
    } ?: error("请先在网易云红心收藏几首喜欢的歌曲后再开启心动模式")
    val root = cryptoClient.heartbeatList(
        cookie = current.cookie,
        songId = seedId,
        playlistId = likedPlaylist.id,
    )
    val parsed = parseNeteaseHeartbeatSongs(root, json)
    if (parsed.isEmpty()) error("网易云心动模式暂未返回推荐歌曲，请稍后重试")
    val orderedIds = LinkedHashSet<Long>()
    val fallbackById = LinkedHashMap<Long, Song>()
    parsed.forEach { song ->
        if (orderedIds.add(song.id)) fallbackById[song.id] = song
    }
    val enriched = enrichNeteaseSongsByIds(orderedIds.toList(), fallbackById, current.cookie)
    if (enriched.isNotEmpty()) {
        val accountId = current.profile.userId.toString()
        val payload = CachedPersonalFmPreviewPayload(
            loadedAt = System.currentTimeMillis(),
            songs = enriched.take(8).map(::sanitizeDailySong),
            accountId = accountId,
        )
        if (session.first()?.profile?.userId?.toString() == accountId) {
            heartbeatPreviewCache.value = payload
            writeHeartbeatPreviewToDisk(payload)
        }
    }
    enriched
}

/** Restores cached Heartbeat mode preview songs from disk for instant Home 心动模式 card artwork. */
internal suspend fun NeteaseAccountRepository.restoreHeartbeatPreviewDiskCacheImpl(): List<Song> = withContext(Dispatchers.IO) {
    val current = session.first() ?: return@withContext emptyList()
    val accountId = current.profile.userId.toString()
    heartbeatPreviewCache.value?.takeIf { it.accountId == accountId && it.songs.isNotEmpty() }?.let {
        return@withContext it.songs
    }
    val disk = readHeartbeatPreviewFromDisk(accountId) ?: return@withContext emptyList()
    if (heartbeatPreviewCache.value?.let { it.accountId == accountId && it.songs.isNotEmpty() } != true) {
        heartbeatPreviewCache.value = disk
    }
    disk.songs
}

/** Lightweight fetch to populate Home's 心动模式 card with a clean real Heartbeat song cover (not the heart-marked liked cover). */
internal suspend fun NeteaseAccountRepository.loadHeartbeatPreviewImpl(forceRefresh: Boolean): List<Song> = withContext(Dispatchers.IO) {
    val current = session.first() ?: run {
        heartbeatPreviewCache.value = null
        return@withContext emptyList()
    }
    val accountId = current.profile.userId.toString()
    val now = System.currentTimeMillis()
    heartbeatPreviewCache.value?.takeIf { cached ->
        !forceRefresh && cached.accountId == accountId && cached.songs.isNotEmpty() &&
            now - cached.loadedAt < RECOMMENDED_PLAYLISTS_TTL_MS
    }?.let { return@withContext it.songs }

    heartbeatPreviewLoadLock.withLock {
        val active = session.first() ?: return@withLock emptyList()
        if (active.profile.userId.toString() != accountId) return@withLock emptyList()
        if (heartbeatPreviewCache.value?.accountId != accountId) {
            heartbeatPreviewCache.value = readHeartbeatPreviewFromDisk(accountId)
        }
        val currentCache = heartbeatPreviewCache.value
        if (!forceRefresh && currentCache != null && currentCache.songs.isNotEmpty() &&
            System.currentTimeMillis() - currentCache.loadedAt < RECOMMENDED_PLAYLISTS_TTL_MS
        ) {
            return@withLock currentCache.songs
        }
        val playlists = playlistCatalog.value.ifEmpty {
            readAttemptOrNull { loadPlaylists(forceRefresh = false) }.orEmpty()
        }
        val likedPlaylist = playlists.firstOrNull { it.favorite } ?: playlists.firstOrNull { it.owned }
            ?: return@withLock currentCache?.songs.orEmpty()
        val likedIds = readAttemptOrNull { refreshLikedSongs(forceRefresh = false) }.orEmpty()
        val seedId = likedIds.randomOrNull() ?: run {
            readAttemptOrNull { loadPlaylistSongs(likedPlaylist.id, forceRefresh = false).second.randomOrNull()?.neteaseServiceId() }
        } ?: return@withLock currentCache?.songs.orEmpty()
        val root = cryptoClient.heartbeatList(
            cookie = active.cookie,
            songId = seedId,
            playlistId = likedPlaylist.id,
        )
        val parsed = parseNeteaseHeartbeatSongs(root, json)
            .filter { !it.remoteArtworkUrl.isNullOrBlank() }
        if (parsed.isEmpty()) return@withLock currentCache?.songs.orEmpty()
        val sanitized = parsed.take(8).map(::sanitizeDailySong)
        val payload = CachedPersonalFmPreviewPayload(
            loadedAt = System.currentTimeMillis(),
            songs = sanitized,
            accountId = accountId,
        )
        if (session.first()?.profile?.userId?.toString() == accountId) {
            heartbeatPreviewCache.value = payload
            writeHeartbeatPreviewToDisk(payload)
        }
        sanitized
    }
}

internal suspend fun NeteaseAccountRepository.enrichNeteaseSongsByIds(
    ids: List<Long>,
    fallbackById: Map<Long, Song>,
    cookie: String,
): List<Song> {
    if (ids.isEmpty()) return emptyList()
    val detailsById = LinkedHashMap<Long, NeteaseTrack>()
    val privilegesById = LinkedHashMap<Long, NeteasePrivilege>()
    val detailGate = Semaphore(3)
    val batches = coroutineScope {
        ids.distinct().chunked(200).map { batch ->
            async {
                detailGate.withPermit {
                    val c = batch.joinToString(prefix = "[", postfix = "]") { "{\"id\":$it}" }
                    readAttemptOrNull { api.songDetails(c, cookie) }
                }
            }
        }.awaitAll()
    }
    batches.forEach { response ->
        if (response != null && response.code == 200) {
            response.songs.forEach { detailsById[it.id] = it }
            response.privileges.forEach { privilegesById[it.id] = it }
        }
    }
    return ids.mapNotNull { id ->
        detailsById[id]?.toSong(privilegesById[id])?.copy(remoteStreamUrl = null)
            ?: fallbackById[id]?.copy(remoteStreamUrl = null)
    }.distinctBy(Song::stableKey)
}

internal suspend fun NeteaseAccountRepository.readRadarPlaylistsFromDisk(accountId: String): CachedRecommendedPlaylistsPayload? =
    withContext(Dispatchers.IO) {
        runCatching {
            context.neteaseDailyCacheStore.data
                .first()[radarPlaylistsCacheKey]
                ?.let { json.decodeFromString<CachedRecommendedPlaylistsPayload>(it) }
                ?.takeIf { it.accountId == accountId && it.playlists.isNotEmpty() }
        }.getOrElse { if (it is CancellationException) throw it else null }
    }

internal suspend fun NeteaseAccountRepository.writeRadarPlaylistsToDisk(payload: CachedRecommendedPlaylistsPayload) {
    try {
        val activeAccountId = session.first()?.profile?.userId?.toString().orEmpty()
        if (activeAccountId != payload.accountId) return
        context.neteaseDailyCacheStore.edit { prefs ->
            if (radarPlaylistsCache.value == payload) {
                prefs[radarPlaylistsCacheKey] = json.encodeToString(payload)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
    }
}

internal suspend fun NeteaseAccountRepository.readRecommendedPlaylistsFromDisk(accountId: String): CachedRecommendedPlaylistsPayload? =
    withContext(Dispatchers.IO) {
        runCatching {
            context.neteaseDailyCacheStore.data
                .first()[recommendedPlaylistsCacheKey]
                ?.let { json.decodeFromString<CachedRecommendedPlaylistsPayload>(it) }
                ?.let { payload ->
                    val filtered = payload.playlists
                        .filterNot { it.id == PRIVATE_RADAR_PLAYLIST_ID }
                        .take(EXCLUSIVE_PLAYLIST_BATCH_SIZE)
                    payload.copy(playlists = filtered)
                }
                ?.takeIf { it.accountId == accountId && it.playlists.isNotEmpty() }
        }.getOrElse { if (it is CancellationException) throw it else null }
    }

internal suspend fun NeteaseAccountRepository.readPersonalFmPreviewFromDisk(accountId: String): CachedPersonalFmPreviewPayload? =
    withContext(Dispatchers.IO) {
        runCatching {
            context.neteaseDailyCacheStore.data
                .first()[personalFmPreviewCacheKey]
                ?.let { json.decodeFromString<CachedPersonalFmPreviewPayload>(it) }
                ?.takeIf { it.accountId == accountId && it.songs.isNotEmpty() }
        }.getOrElse { if (it is CancellationException) throw it else null }
    }

internal suspend fun NeteaseAccountRepository.writePersonalFmPreviewToDisk(payload: CachedPersonalFmPreviewPayload) {
    try {
        val activeAccountId = session.first()?.profile?.userId?.toString().orEmpty()
        if (activeAccountId != payload.accountId) return
        context.neteaseDailyCacheStore.edit { prefs ->
            if (personalFmPreviewCache.value == payload) {
                prefs[personalFmPreviewCacheKey] = json.encodeToString(payload)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
    }
}

internal suspend fun NeteaseAccountRepository.readHeartbeatPreviewFromDisk(accountId: String): CachedPersonalFmPreviewPayload? =
    withContext(Dispatchers.IO) {
        runCatching {
            context.neteaseDailyCacheStore.data
                .first()[heartbeatPreviewCacheKey]
                ?.let { json.decodeFromString<CachedPersonalFmPreviewPayload>(it) }
                ?.takeIf { it.accountId == accountId && it.songs.isNotEmpty() }
        }.getOrElse { if (it is CancellationException) throw it else null }
    }

internal suspend fun NeteaseAccountRepository.writeHeartbeatPreviewToDisk(payload: CachedPersonalFmPreviewPayload) {
    try {
        val activeAccountId = session.first()?.profile?.userId?.toString().orEmpty()
        if (activeAccountId != payload.accountId) return
        context.neteaseDailyCacheStore.edit { prefs ->
            if (heartbeatPreviewCache.value == payload) {
                prefs[heartbeatPreviewCacheKey] = json.encodeToString(payload)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
    }
}

internal suspend fun NeteaseAccountRepository.writeRecommendedPlaylistsToDisk(payload: CachedRecommendedPlaylistsPayload) {
    try {
        val activeAccountId = session.first()?.profile?.userId?.toString().orEmpty()
        if (activeAccountId != payload.accountId) return
        context.neteaseDailyCacheStore.edit { prefs ->
            if (recommendedPlaylistsCache.value == payload) {
                prefs[recommendedPlaylistsCacheKey] = json.encodeToString(payload)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
    }
}
