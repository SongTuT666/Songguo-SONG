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

/** 网易云账号边界：二维码登录、Keystore 加密会话、账号歌单与歌单曲目。 */
@Singleton
class NeteaseAccountRepository @Inject constructor(
    @ApplicationContext internal val context: Context,
    internal val api: MusicSourceApi,
    internal val json: Json,
    private val clientProvider: dagger.Lazy<OkHttpClient>,
    private val playlistDiskCache: PlaylistSongDiskCache,
    private val playlistCatalogDiskCache: PlaylistCatalogDiskCache,
    private val favoriteSnapshotStore: FavoriteSnapshotStore,
    private val dailyHearts: com.songguomusic.app.data.prefs.DailyHeartRepository,
) {
    private val encryptedCookieKey = stringPreferencesKey("cookie_ciphertext")
    private val profileKey = stringPreferencesKey("profile_json")
    private val crypto = NeteaseSessionCrypto()
    internal val cryptoClient by lazy { NeteaseCryptoClient(clientProvider.get(), json) }
    // An unconfirmed album mutation is never automatically replayed by HTTP transport.
    private val albumCollectionClient by lazy {
        NeteaseCryptoClient(clientProvider.get().newBuilder()
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
            .authenticator(okhttp3.Authenticator.NONE).proxyAuthenticator(okhttp3.Authenticator.NONE).build(), json,
            oneShotWrites = true)
    }
    private val xeapiClient by lazy { NeteaseXeapiClient(clientProvider.get(), json, context) }
    internal val cacheRefreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playlistCache = MutableStateFlow<List<RemotePlaylist>>(emptyList())
    val playlistCatalog = playlistCache.asStateFlow()
    private val playlistCacheLoadedAt = MutableStateFlow(0L)
    private val playlistAccountGuard = Any()
    private val playlistDiskRestoreLock = Mutex()
    @Volatile private var playlistCacheAccountId: Long? = null
    @Volatile private var playlistDiskRestoredAccountId: Long? = null
    private val playlistLoadLock = Mutex()
    private val playlistLoadRevision = AtomicLong()
    private val playlistAccountEpoch = AtomicLong()
    private var metadataSessionChanges = 0
    private val metadataSessionWriteLock = Mutex()
    private val playlistSongNetworkRevision = AtomicLong()
    private data class MetadataOwner(val accountId: Long, val epoch: Long)
    private data class PlaylistReadKey(val owner: MetadataOwner, val playlistId: Long)
    private data class ScopedRefresh(val owner: MetadataOwner, val state: MetadataRefreshState)
    private val catalogReads = MetadataReadCoordinator<MetadataOwner, List<RemotePlaylist>>(cacheRefreshScope)
    private val songReads = MetadataReadCoordinator<PlaylistReadKey, Pair<RemotePlaylist?, List<Song>>>(cacheRefreshScope)
    private val catalogRefresh = MutableStateFlow<ScopedRefresh?>(null)
    private val songRefresh = MutableStateFlow<Map<Long, ScopedRefresh>>(emptyMap())
    private data class CachedNeteaseSongs(
        val loadedAt: Long,
        val value: Pair<RemotePlaylist?, List<Song>>,
        val accountId: Long,
        val networkReadRevision: Long = 0L,
    )
    private val playlistSongsCache = PlaylistSongMemoryCache<Long, CachedNeteaseSongs> { it.value.second.size }

    /** Publishes existing cache writes; observing never starts HTTP or disk work. */
    fun observePlaylistSongs(playlistId: Long): Flow<PlaylistSongsSnapshot<RemotePlaylist?>> = combine(
        session.map { it?.profile?.userId }.distinctUntilChanged(),
        playlistSongsCache,
    ) { accountId, cached ->
        PlaylistSongsSnapshot(accountId?.toString(), cached[playlistId]?.takeIf { it.accountId == accountId }?.value)
    }.distinctUntilChanged()
    private val playlistSongRequests = KeyedRequestLanes<Long>()
    private data class CachedCommentVoiceUrl(
        val url: String,
        val expiresAtMs: Long,
    )
    private val commentVoiceUrlCache = ConcurrentHashMap<String, CachedCommentVoiceUrl>()
    private val commentVoiceUrlResolveGate = Semaphore(COMMENT_VOICE_URL_PARALLELISM)
    private val svipRefreshLock = Mutex()
    internal val dailyPreviewState = AccountScopedRecommendationPreview<Song>()
    val dailySongsPreview = dailyPreviewState.snapshots
    internal val dailySongsCache = MutableStateFlow<CachedNeteaseDailySongs?>(null)
    internal val dailySongLoadLock = Mutex()
    internal val privateRadarCache = MutableStateFlow<CachedPrivateRadarPayload?>(null)
    internal val privateRadarLoadLock = Mutex()
    internal val radarPlaylistsCache = MutableStateFlow<CachedRecommendedPlaylistsPayload?>(null)
    internal val radarPlaylistsLoadLock = Mutex()
    internal val recommendedPlaylistsCache = MutableStateFlow<CachedRecommendedPlaylistsPayload?>(null)
    internal val recommendedPlaylistsLoadLock = Mutex()
    internal val exclusiveFallbackCursor = AtomicLong(0L)
    internal val personalFmPreviewCache = MutableStateFlow<CachedPersonalFmPreviewPayload?>(null)
    internal val personalFmPreviewLoadLock = Mutex()
    internal val heartbeatPreviewCache = MutableStateFlow<CachedPersonalFmPreviewPayload?>(null)
    internal val heartbeatPreviewLoadLock = Mutex()
    val likedPlaylistCoverUrl: Flow<String?> = playlistCatalog
        .map { rows -> rows.firstOrNull { it.favorite }?.coverUrl?.takeIf(String::isNotBlank) }
        .distinctUntilChanged()
    private val favoriteIndex = NeteaseFavoriteIndex()
    val likedSongIds = favoriteIndex.likedIds
    internal val favoriteRevision = favoriteIndex.favoriteRevision
    private val likedSongsRestoreLock = Mutex()
    private val likedSongsPersistenceLock = Mutex()
    private val likedSongsLoadLock = Mutex()
    private val likedSongMutations = KeyedRequestLanes<Long>()
    private val likedSongsLoadRevision = AtomicLong()
    @Volatile
    private var likedSongsLoadedAt = 0L
    @Volatile
    private var likedSongsAccountId: Long? = null
    private data class DecodedSession(
        val encrypted: String,
        val profileJson: String,
        val value: NeteaseSession?,
    )
    private val sessionDecodeGuard = Any()
    @Volatile private var decodedSession: DecodedSession? = null
    /** 云端喜欢或歌单内容发生变化时递增，供各页面实时刷新歌单数量。 */
    val libraryRevision = MutableStateFlow(0L)

    val session: Flow<NeteaseSession?> = context.neteaseAuthStore.data.map { prefs ->
        val encrypted = prefs[encryptedCookieKey] ?: return@map null
        val profileJson = prefs[profileKey] ?: return@map null
        decodedSession?.takeIf { it.encrypted == encrypted && it.profileJson == profileJson }
            ?.let { return@map it.value }
        // Every observer still reads current DataStore state; only expensive parsing/decryption
        // is shared. Unlike replaying an initial null/session, first() remains authoritative.
        withContext(Dispatchers.IO) {
            synchronized(sessionDecodeGuard) {
                decodedSession?.takeIf { it.encrypted == encrypted && it.profileJson == profileJson }
                    ?: DecodedSession(encrypted, profileJson, runCatching {
                        NeteaseSession(
                            profile = json.decodeFromString<NeteaseSessionProfile>(profileJson),
                            cookie = crypto.decrypt(encrypted),
                        )
                    }.getOrNull()).also { decodedSession = it }
            }.value
        }
    }

    val catalogRefreshState: StateFlow<MetadataRefreshState> = combine(session, catalogRefresh) { active, refresh ->
        refresh?.takeIf {
            it.owner.accountId == active?.profile?.userId && it.owner.epoch == playlistAccountEpoch.get()
        }?.state ?: MetadataRefreshState()
    }.stateIn(cacheRefreshScope, SharingStarted.Eagerly, MetadataRefreshState())

    val radarPlaylists: StateFlow<List<NeteaseRecommendedPlaylist>> = combine(session, radarPlaylistsCache) { active, cached ->
        val expectedId = active?.profile?.userId?.toString().orEmpty()
        cached?.takeIf { it.accountId == expectedId }?.playlists.orEmpty()
    }.stateIn(cacheRefreshScope, SharingStarted.Eagerly, emptyList())

    val recommendedPlaylists: StateFlow<List<NeteaseRecommendedPlaylist>> = combine(session, recommendedPlaylistsCache) { active, cached ->
        val expectedId = active?.profile?.userId?.toString().orEmpty()
        cached?.takeIf { it.accountId == expectedId }?.playlists.orEmpty()
    }.stateIn(cacheRefreshScope, SharingStarted.Eagerly, emptyList())

    val personalFmPreviewSongs: StateFlow<List<Song>> = combine(session, personalFmPreviewCache) { active, cached ->
        val expectedId = active?.profile?.userId?.toString()
        if (expectedId.isNullOrBlank()) emptyList() else cached?.takeIf { it.accountId == expectedId }?.songs.orEmpty()
    }.stateIn(cacheRefreshScope, SharingStarted.Eagerly, emptyList())

    val heartbeatPreviewSongs: StateFlow<List<Song>> = combine(session, heartbeatPreviewCache) { active, cached ->
        val expectedId = active?.profile?.userId?.toString()
        if (expectedId.isNullOrBlank()) emptyList() else cached?.takeIf { it.accountId == expectedId }?.songs.orEmpty()
    }.stateIn(cacheRefreshScope, SharingStarted.Eagerly, emptyList())

    /** Synchronous memory-only peek for Frame 0 seeding (never touches disk or network). */
    fun peekActiveAccountId(): String? =
        decodedSession?.value?.profile?.userId?.takeIf { it > 0 }?.toString()

    fun peekCachedDailySongs(accountId: String? = peekActiveAccountId()): List<Song> {
        val activeId = accountId?.takeIf(String::isNotBlank) ?: return emptyList()
        dailySongsCache.value?.takeIf { isRecommendationCacheForAccount(it.accountId, activeId) }
            ?.songs?.takeIf { it.isNotEmpty() }?.let { return it }
        return dailyPreviewState.snapshots.value
            ?.takeIf { isRecommendationCacheForAccount(it.accountId, activeId) }
            ?.songs.orEmpty()
    }

    fun peekCachedPrivateRadarSongs(accountId: String? = peekActiveAccountId()): List<Song> {
        val activeId = accountId?.takeIf(String::isNotBlank) ?: return emptyList()
        return privateRadarCache.value
            ?.takeIf { isRecommendationCacheForAccount(it.accountId, activeId) }
            ?.songs.orEmpty()
    }

    /** `true`/`false` only after the VIP endpoint answered authoritatively; otherwise `null`. */
    val svipActive: StateFlow<Boolean?> = session
        .map { active ->
            active?.profile?.takeIf(NeteaseSessionProfile::svipKnown)?.svipActive
        }
        .stateIn(cacheRefreshScope, SharingStarted.Eagerly, null)

    suspend fun createQrTicket(): QrLoginTicket {
        val key = cryptoClient.createKey().unikey.takeIf { it.isNotBlank() }
            ?: error("网易云没有返回登录二维码")
        return QrLoginTicket(key, "https://music.163.com/login?codekey=$key")
    }

    suspend fun checkQrLogin(ticket: QrLoginTicket): QrLoginResult {
        val response = cryptoClient.check(ticket.key)
        val body = response.body
        return when (body.code) {
            800 -> QrLoginResult.Expired
            801 -> QrLoginResult.Waiting
            802 -> QrLoginResult.Scanned
            803 -> {
                val cookie = extractCookie(body.cookie, response.setCookies)
                if (cookie.isBlank()) return QrLoginResult.Failed("登录成功，但没有收到账号凭证")
                val fallback = body.profile?.toSessionProfile(body.account)
                    ?: NeteaseSessionProfile(
                        userId = body.account?.id ?: 0,
                        nickname = body.nickname.ifBlank { "网易云用户" },
                        avatarUrl = body.avatarUrl,
                        vipType = body.account?.vipType ?: 0,
                    )
                val baseProfile = fetchProfile(cookie) ?: fallback
                val profile = refreshProfileSvip(cookie, baseProfile)
                if (profile.userId <= 0) return QrLoginResult.Failed("登录成功，账号资料仍在同步，请重新打开登录页")
                saveSession(cookie, profile)
                QrLoginResult.Success(profile)
            }
            else -> QrLoginResult.Failed(body.message.ifBlank { "登录失败（${body.code}）" })
        }
    }

    suspend fun validateStoredSession(): Boolean {
        val current = session.first() ?: return false
        val (profile, prefetchedSvip) = try {
            coroutineScope {
                val profileJob = async { fetchProfile(current.cookie, current.profile) }
                val svipJob = if (current.profile.userId > 0L) {
                    async {
                        try {
                            refreshProfileSvip(current.cookie, current.profile)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                } else null
                val fetchedProfile = profileJob.await()
                if (fetchedProfile == null) {
                    svipJob?.cancel()
                    null to null
                } else {
                    fetchedProfile to svipJob?.await()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 离线或服务短暂异常时保留本机会话，只有服务明确返回无效账号时才清除。
            return true
        }
        if (profile == null) {
            clearSession()
            return false
        }
        val refreshed = if (prefetchedSvip != null && profile.userId == current.profile.userId) {
            if (prefetchedSvip.svipKnown) {
                profile.copy(
                    svipKnown = true,
                    svipActive = prefetchedSvip.svipActive,
                    svipExpireTime = prefetchedSvip.svipExpireTime,
                    vipLabel = prefetchedSvip.vipLabel,
                    vipTier = prefetchedSvip.vipTier,
                )
            } else profile
        } else {
            refreshProfileSvip(current.cookie, profile)
        }
        if (refreshed != current.profile) {
            saveSession(current.cookie, refreshed)
        }
        return true
    }

    /**
     * Refreshes SVIP independently from the generic account profile.
     *
     * A network/protocol failure deliberately preserves the stored three-state value. This keeps
     * `null` unknown and never turns a valid SVIP account into a known non-SVIP account merely
     * because the membership endpoint was temporarily unavailable.
     */
    suspend fun refreshSvipStatus(): Boolean? = svipRefreshLock.withLock {
        val current = session.first() ?: return@withLock null
        val refreshed = refreshProfileSvip(current.cookie, current.profile)
        if (refreshed != current.profile) saveSession(current.cookie, refreshed)
        refreshed.takeIf(NeteaseSessionProfile::svipKnown)?.svipActive
    }

    fun cachedPlaylist(playlistId: Long): RemotePlaylist? =
        playlistCache.value.firstOrNull { it.id == playlistId }

    fun peekCachedPlaylistSongs(playlistId: Long): Pair<RemotePlaylist?, List<Song>>? {
        val accountId = synchronized(playlistAccountGuard) { playlistCacheAccountId } ?: return null
        return playlistSongsCache.get(playlistId)?.takeIf { it.accountId == accountId }?.value
    }

    private fun selectPlaylistAccount(accountId: Long?) = synchronized(playlistAccountGuard) {
        if (playlistCacheAccountId != accountId) {
            playlistAccountEpoch.incrementAndGet()
            playlistCacheAccountId = accountId
            playlistDiskRestoredAccountId = null
            playlistCache.value = emptyList()
            playlistCacheLoadedAt.value = 0L
            playlistSongsCache.value = emptyMap()
            catalogRefresh.value = null
            songRefresh.value = emptyMap()
            catalogReads.invalidate { true }
            songReads.invalidate { true }
        }
    }

    private suspend fun requireMetadataOwner(owner: MetadataOwner) {
        currentCoroutineContext().ensureActive()
        if (synchronized(playlistAccountGuard) { metadataSessionChanges > 0 } ||
            playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId ||
            session.first()?.profile?.userId != owner.accountId) throw CancellationException("Account changed")
    }

    private suspend fun metadataOwnerIsCurrent(owner: MetadataOwner): Boolean =
        synchronized(playlistAccountGuard) { metadataSessionChanges == 0 } &&
            playlistAccountEpoch.get() == owner.epoch && playlistCacheAccountId == owner.accountId &&
            session.first()?.profile?.userId == owner.accountId

    private fun publishSongRefresh(owner: MetadataOwner, playlistId: Long, state: MetadataRefreshState) {
        songRefresh.update { current ->
            if (playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId) return@update current
            val next = LinkedHashMap(current)
            next.remove(playlistId)
            next[playlistId] = ScopedRefresh(owner, state)
            while (next.size > 24) next.remove(next.keys.first())
            next
        }
    }

    private fun publishCatalogRefresh(owner: MetadataOwner, state: MetadataRefreshState) {
        synchronized(playlistAccountGuard) {
            if (playlistAccountEpoch.get() == owner.epoch && playlistCacheAccountId == owner.accountId) {
                catalogRefresh.value = ScopedRefresh(owner, state)
            }
        }
    }

    private fun commitMetadata(owner: MetadataOwner, replace: () -> Unit, currentRevision: () -> Boolean = { true }): Boolean =
        synchronized(playlistAccountGuard) {
            if (metadataSessionChanges > 0 || playlistAccountEpoch.get() != owner.epoch ||
                playlistCacheAccountId != owner.accountId || !currentRevision()) false
            else {
                replace()
                true
            }
        }

    private suspend fun <T> withMetadataSessionChange(changing: Boolean = true, change: suspend () -> T): T {
        if (!changing) return change()
        synchronized(playlistAccountGuard) {
            metadataSessionChanges++
            playlistAccountEpoch.incrementAndGet()
            selectPlaylistAccount(null)
        }
        try {
            return change()
        } finally {
            synchronized(playlistAccountGuard) {
                playlistAccountEpoch.incrementAndGet()
                selectPlaylistAccount(null)
                metadataSessionChanges--
            }
        }
    }

    private fun invalidatePlaylistRead(
        owner: MetadataOwner,
        playlistId: Long,
        advanceRevision: Boolean = true,
    ): Boolean = synchronized(playlistAccountGuard) {
        if (metadataSessionChanges > 0 || playlistAccountEpoch.get() != owner.epoch ||
            playlistCacheAccountId != owner.accountId) return@synchronized false
        if (advanceRevision) playlistSongRequests.invalidate(playlistId)
        songRefresh.update { it - playlistId }
        songReads.invalidate { it.owner == owner && it.playlistId == playlistId }
        true
    }

    private fun retainedCatalog(owner: MetadataOwner): MetadataSnapshot<List<RemotePlaylist>>? = synchronized(playlistAccountGuard) {
        MetadataSnapshot(playlistCache.value, playlistCacheLoadedAt.value)
            .takeIf { playlistCacheAccountId == owner.accountId && playlistAccountEpoch.get() == owner.epoch && it.isRetained() }
    }

    private fun retainedSongs(owner: MetadataOwner, playlistId: Long): CachedNeteaseSongs? =
        playlistSongsCache.get(playlistId)?.takeIf {
            it.accountId == owner.accountId && playlistAccountEpoch.get() == owner.epoch &&
                MetadataSnapshot(it.value, it.loadedAt).isRetained()
        }

    /** Hidden/preloaded library pages can paint saved catalogues without refreshing accounts. */
    suspend fun restoreCachedPlaylists() = withContext(Dispatchers.IO) {
        playlistDiskRestoreLock.withLock {
            val accountId = session.first()?.profile?.userId
            selectPlaylistAccount(accountId)
            if (accountId == null || playlistDiskRestoredAccountId == accountId ||
                playlistCacheLoadedAt.value > 0L) return@withLock
            val owner = MetadataOwner(accountId, playlistAccountEpoch.get())
            val disk = playlistCatalogDiskCache.readNeteaseSnapshot(accountId.toString())
            val cleanedCatalog = disk?.value?.map { playlist ->
                if (!playlist.favorite) playlist else {
                    val songSnapshot = playlistDiskCache.readSnapshot(
                        MusicSource.NETEASE, accountId.toString(), playlist.id.toString(),
                    )
                    val firstTrackCover = songSnapshot?.value?.songs
                        ?.firstOrNull { !it.remoteArtworkUrl.isNullOrBlank() }?.remoteArtworkUrl
                    val cleanCover = com.songguomusic.app.util.cleanNeteaseFavoriteCoverUrl(
                        favorite = true,
                        fallbackCoverUrl = playlist.coverUrl,
                        firstTrackArtworkUrl = firstTrackCover,
                    )
                    if (cleanCover != playlist.coverUrl) playlist.copy(coverUrl = cleanCover) else playlist
                }
            }
            requireMetadataOwner(owner)
            synchronized(playlistAccountGuard) {
                if (playlistCacheAccountId == accountId && playlistAccountEpoch.get() == owner.epoch &&
                    playlistCacheLoadedAt.value == 0L) {
                    playlistDiskRestoredAccountId = accountId
                    if (disk != null && cleanedCatalog != null) {
                        playlistCache.value = cleanedCatalog
                        playlistCacheLoadedAt.value = disk.updatedAtMs
                        catalogRefresh.value = ScopedRefresh(owner, MetadataRefreshState(
                            updatedAtMs = disk.updatedAtMs, isCached = true))
                    }
                }
            }
        }
    }

    suspend fun loadCollectionPage(artists: Boolean, offset: Int,
        expectedOwner: String? = null): com.songguomusic.app.data.model.AccountCollectionPage {
        val current = session.first() ?: error("请先登录网易云")
        check(expectedOwner == null || (expectedOwner.isNotBlank() && current.profile.userId.toString() == expectedOwner)) {
            "网易云音乐账号已变化，请重新读取"
        }
        val raw = cryptoClient.collectionPage(current.cookie, artists, offset)
        var result = parseNeteaseCollection(raw, artists, offset)
        if (expectedOwner != null) {
            val label = if (artists) "歌手" else "专辑"
            val rows = raw["data"] as? JsonArray ?: error("网易云${label}目录响应不完整")
            check(rows.all { row ->
                ((row as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.let { it > 0 } == true
            }) { "网易云${label}目录包含未识别的条目，暂时无法确认收藏状态" }
            val flags = listOf("hasMore", "more").filter(raw::containsKey)
            check(flags.all { (raw[it] as? JsonPrimitive)?.contentOrNull in setOf("true", "false", "1", "0") }) {
                "网易云${label}目录分页无法确认"
            }
            check(flags.map { (raw[it] as? JsonPrimitive)?.contentOrNull in setOf("true", "1") }.distinct().size <= 1) {
                "网易云${label}目录分页标记不一致"
            }
            val more = flags.firstOrNull()?.let { (raw[it] as? JsonPrimitive)?.contentOrNull }
            check(rows.isNotEmpty() || more !in setOf("true", "1")) { "网易云${label}目录分页不完整" }
            if (more == null) {
                val total = ((raw["count"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull())?.takeIf { it >= 0L }
                    ?: error("网易云未返回完整${label}分页依据，暂时无法确认收藏状态")
                val end = offset.toLong() + rows.size
                check(rows.isNotEmpty() || end >= total) { "网易云${label}目录分页不完整" }
                check(end <= Int.MAX_VALUE) { "网易云${label}目录分页超出支持范围" }
                result = result.copy(nextOffset = end.toInt().takeIf { end < total })
            }
        }
        check(session.first()?.profile?.userId == current.profile.userId) { "账号已变化，请刷新" }
        return result
    }

    /** The caller supplies the desired state and immutable real owner; no automatic toggle/retry. */
    internal suspend fun setAlbumCollected(albumId: Long, desired: Boolean, expectedOwner: String) {
        require(albumId > 0L && expectedOwner.isNotBlank()) { "缺少有效的专辑或账号标识" }
        val current = session.first() ?: error("请先登录网易云音乐")
        check(current.profile.userId.toString() == expectedOwner) { "网易云音乐账号已变化，请重新读取" }
        val response = albumCollectionClient.setAlbumCollected(current.cookie, albumId, desired)
        check(response.code == 200) { "网易云音乐未确认专辑收藏操作，请先重新读取收藏状态" }
        check(session.first()?.profile?.userId == current.profile.userId) { "网易云音乐账号已变化，请重新读取" }
    }

    internal suspend fun setArtistCollected(artistId: Long, desired: Boolean, expectedOwner: String) {
        require(artistId > 0L && expectedOwner.isNotBlank()) { "缺少有效的歌手或账号标识" }
        val current = session.first() ?: error("请先登录网易云音乐")
        check(current.profile.userId.toString() == expectedOwner) { "网易云音乐账号已变化，请重新读取" }
        val response = albumCollectionClient.setArtistCollected(current.cookie, artistId, desired)
        check(response.code == 200) { "网易云音乐未确认歌手收藏操作，请先重新读取收藏状态" }
        check(session.first()?.profile?.userId == current.profile.userId) { "网易云音乐账号已变化，请重新读取" }
    }

    suspend fun loadPlaylists(
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = !forceRefresh,
    ): List<RemotePlaylist> = withContext(Dispatchers.IO) {
        val requestedRevision = playlistLoadRevision.get()
        val current = session.first() ?: return@withContext emptyList()
        selectPlaylistAccount(current.profile.userId)
        val owner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        restoreCachedPlaylists()
        requireMetadataOwner(owner)
        val retained = retainedCatalog(owner)
        if (!forceRefresh && retained != null) {
            val state = catalogRefresh.value?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
            publishCatalogRefresh(owner, state.copy(updatedAtMs = retained.updatedAtMs, isCached = true))
            if (!retained.isFresh()) refreshPlaylistsInBackground()
            return@withContext retained.value
        }
        try {
            catalogReads.read(owner) {
                playlistLoadLock.withLock {
                    requireMetadataOwner(owner)
                    val previous = retainedCatalog(owner)
                    if (previous != null && (!forceRefresh && previous.isFresh() ||
                            forceRefresh && playlistLoadRevision.get() != requestedRevision)) return@withLock previous.value
                    publishCatalogRefresh(owner, MetadataRefreshState(
                        isRefreshing = true, updatedAtMs = previous?.updatedAtMs, isCached = previous != null))
                    try {
                        val rawPlaylists = mutableListOf<NeteasePlaylist>()
                        val seenIds = mutableSetOf<Long>()
                        var offset = 0
                        val pageLimit = 100
                        while (offset < 2_000) {
                            val response = api.userPlaylists(
                                uid = current.profile.userId,
                                limit = pageLimit,
                                offset = offset,
                                cookie = current.cookie,
                            )
                            if (response.code != 200) throw MetadataResponseException(response.code,
                                "网易云歌单加载失败（${response.code}）")
                            check(response.playlist.all { it.id > 0 && it.trackCount >= 0 }) { "网易云歌单目录响应不完整" }
                            var addedInPage = 0
                            response.playlist.forEach { pl ->
                                if (seenIds.add(pl.id)) {
                                    rawPlaylists += pl
                                    addedInPage++
                                }
                            }
                            if (!response.more || response.playlist.isEmpty() || addedInPage == 0) break
                            offset += response.playlist.size
                        }
                        val loaded = rawPlaylists.mapIndexed { index, playlist ->
                            val owned = playlist.creator?.userId == current.profile.userId
                            val isFavorite = index == 0 && owned
                            val rawCover = httpsUrl(playlist.coverImgUrl)
                            val firstTrackCover = if (isFavorite) {
                                playlistSongsCache.value[playlist.id]?.value?.second
                                    ?.firstOrNull { !it.remoteArtworkUrl.isNullOrBlank() }?.remoteArtworkUrl
                                    ?: playlistDiskCache.readSnapshot(
                                        MusicSource.NETEASE, owner.accountId.toString(), playlist.id.toString(),
                                    )?.value?.songs?.firstOrNull { !it.remoteArtworkUrl.isNullOrBlank() }?.remoteArtworkUrl
                                    ?: previous?.value?.firstOrNull { it.id == playlist.id && it.favorite }?.coverUrl
                                        ?.takeIf { it.isNotBlank() && it != rawCover }
                            } else null
                            val resolvedCover = com.songguomusic.app.util.cleanNeteaseFavoriteCoverUrl(
                                favorite = isFavorite,
                                fallbackCoverUrl = rawCover,
                                firstTrackArtworkUrl = firstTrackCover,
                            )
                            RemotePlaylist(id = playlist.id, name = playlist.name,
                                coverUrl = resolvedCover, trackCount = playlist.trackCount,
                                playCount = playlist.playCount, creatorName = playlist.creator?.nickname.orEmpty(),
                                owned = owned, favorite = isFavorite)
                        }
                        requireMetadataOwner(owner)
                        val updatedAt = System.currentTimeMillis()
                        synchronized(playlistAccountGuard) {
                            if (playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId) {
                                throw CancellationException("Account changed")
                            }
                            playlistCache.value = loaded
                            playlistCacheLoadedAt.value = updatedAt
                            playlistLoadRevision.incrementAndGet()
                            catalogRefresh.value = ScopedRefresh(owner, MetadataRefreshState(updatedAtMs = updatedAt))
                        }
                        playlistCatalogDiskCache.writeNetease(owner.accountId.toString(), loaded, updatedAt,
                            commit = { replace -> commitMetadata(owner, replace) }) {
                            metadataOwnerIsCurrent(owner)
                        }
                        requireMetadataOwner(owner)
                        loaded
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        requireMetadataOwner(owner)
                        val fallback = retainedCatalog(owner)
                        publishCatalogRefresh(owner, MetadataRefreshState(
                            updatedAtMs = fallback?.updatedAtMs, isCached = fallback != null,
                            errorMessage = error.message ?: "歌单刷新失败"))
                        throw error
                    }
                }
            }.also { requireMetadataOwner(owner) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireMetadataOwner(owner)
            if (allowStaleOnFailure && isTransientMetadataFailure(error)) {
                retainedCatalog(owner)?.let { return@withContext it.value }
            }
            throw error
        }
    }

    /** Creates a real cloud playlist, then reconciles the in-memory and disk catalogues. */
    suspend fun createPlaylist(
        name: String,
        expectedOwner: String? = null,
        onCreated: (RemotePlaylist) -> Unit = {},
    ): List<RemotePlaylist> {
        val normalizedName = name.trim()
        require(normalizedName.isNotEmpty()) { "歌单名称不能为空" }
        val current = session.first() ?: error("请先登录网易云音乐")
        check(expectedOwner == null || current.profile.userId.toString() == expectedOwner) { "网易云账号已变化，请重新选择" }
        selectPlaylistAccount(current.profile.userId)
        val owner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(owner)
        val response = cryptoClient.createPlaylist(current.cookie, normalizedName)
        if (response.code != 200) {
            error(
                response.message.ifBlank {
                    response.msg.ifBlank { "网易云歌单创建失败（${response.code}）" }
                },
            )
        }
        requireMetadataOwner(owner)
        val cloud = response.playlist?.takeIf { it.id > 0L }
            ?: error("网易云已响应创建请求，但未返回有效歌单")
        val created = RemotePlaylist(
            id = cloud.id,
            name = cloud.name.ifBlank { normalizedName },
            coverUrl = httpsUrl(cloud.coverImgUrl),
            trackCount = cloud.trackCount,
            playCount = cloud.playCount,
            creatorName = cloud.creator?.nickname.orEmpty().ifBlank { current.profile.nickname },
            owned = true,
        )

        // Preserve the server identity before refresh/disk work so adding can be retried without
        // posting another playlist creation if that later work fails.
        onCreated(created)
        requireMetadataOwner(owner)
        // The account catalogue may be eventually consistent. Keep the confirmed response in the
        // optimistic catalogue when the immediate authoritative refresh has not exposed it yet.
        val refreshed = try {
            loadPlaylists(forceRefresh = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        requireMetadataOwner(owner)
        return playlistLoadLock.withLock {
            requireMetadataOwner(owner)
            val previous = retainedCatalog(owner)
            val base = if (refreshed != null) playlistCache.value else previous?.value.orEmpty()
            val merged = if (base.any { it.id == created.id }) {
                base
            } else {
                val favoriteIndex = base.indexOfFirst(RemotePlaylist::favorite)
                if (favoriteIndex >= 0) {
                    buildList(base.size + 1) {
                        addAll(base.subList(0, favoriteIndex + 1))
                        add(created)
                        addAll(base.subList(favoriteIndex + 1, base.size))
                    }
                } else {
                    listOf(created) + base
                }
            }
            val updatedAt = if (refreshed != null) playlistCacheLoadedAt.value
                else previous?.updatedAtMs ?: (System.currentTimeMillis() - PLAYLIST_CACHE_MS)
            synchronized(playlistAccountGuard) {
                if (playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId) {
                    throw CancellationException("Account changed")
                }
                playlistCache.value = merged
                playlistCacheLoadedAt.value = updatedAt
                val state = catalogRefresh.value?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
                publishCatalogRefresh(owner, state.copy(updatedAtMs = updatedAt, isCached = refreshed == null))
            }
            playlistCatalogDiskCache.writeNetease(owner.accountId.toString(), merged, updatedAt,
                commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
            requireMetadataOwner(owner)
            merged
        }
    }

    /** Backward-compatible owned-playlist delete; subscribed playlists require the unified action. */
    suspend fun deletePlaylist(playlistId: Long): List<RemotePlaylist> =
        removePlaylistFromLibraryInternal(playlistId, ownedOnly = true)

    /** Deletes an owned playlist or unsubscribes a collected playlist after repository validation. */
    suspend fun removePlaylistFromLibrary(playlistId: Long): List<RemotePlaylist> =
        removePlaylistFromLibraryInternal(playlistId, ownedOnly = false)

    /** Subscribes or unsubscribes a public Netease playlist into the user's library. */
    suspend fun setPlaylistCollected(playlistId: Long, collect: Boolean): Boolean = withContext(Dispatchers.IO) {
        require(playlistId > 0L) { "网易云歌单 ID 无效" }
        val current = session.first() ?: error("请先登录网易云音乐")
        selectPlaylistAccount(current.profile.userId)
        val owner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(owner)
        val response = if (collect) {
            cryptoClient.subscribePlaylist(current.cookie, playlistId)
        } else {
            cryptoClient.unsubscribePlaylist(current.cookie, playlistId)
        }
        if (response.code != 200) {
            val action = if (collect) "收藏" else "取消收藏"
            error(
                response.message.ifBlank {
                    response.msg.ifBlank { "网易云歌单${action}失败（${response.code}）" }
                },
            )
        }
        requireMetadataOwner(owner)
        libraryRevision.update { it + 1L }
        refreshPlaylistsInBackground()
        collect
    }

    private suspend fun removePlaylistFromLibraryInternal(
        playlistId: Long,
        ownedOnly: Boolean,
    ): List<RemotePlaylist> {
        require(playlistId > 0L) { "网易云歌单 ID 无效" }
        val current = session.first() ?: error("请先登录网易云音乐")
        selectPlaylistAccount(current.profile.userId)
        val owner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(owner)

        // A library write must be authorised from an authoritative account catalogue. In
        // particular, playlist detail metadata alone cannot reliably identify the fixed liked list.
        loadPlaylists(forceRefresh = true)
        requireMetadataOwner(owner)
        return playlistLoadLock.withLock {
            requireMetadataOwner(owner)
            val target = playlistCache.value.firstOrNull { it.id == playlistId }
                ?: error("未找到该网易云歌单，请刷新后重试")
            check(!target.favorite) { "“我喜欢的音乐”是系统歌单，不能删除" }
            if (ownedOnly) check(target.owned) { "只能删除自己创建的网易云歌单" }

            val response = if (target.owned) {
                cryptoClient.deletePlaylist(current.cookie, playlistId)
            } else {
                cryptoClient.unsubscribePlaylist(current.cookie, playlistId)
            }
            if (response.code != 200) {
                val action = if (target.owned) "删除" else "取消收藏"
                error(
                    response.message.ifBlank {
                        response.msg.ifBlank { "网易云歌单${action}失败（${response.code}）" }
                    },
                )
            }

            requireMetadataOwner(owner)
            val updatedAt = System.currentTimeMillis()
            val remaining = synchronized(playlistAccountGuard) {
                if (playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId) {
                    throw CancellationException("Account changed")
                }
                playlistCache.value.filterNot { it.id == playlistId }.also {
                    playlistCache.value = it
                    playlistCacheLoadedAt.value = updatedAt
                    publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = updatedAt))
                }
            }
            catalogReads.invalidate { it.accountId == current.profile.userId }
            discardCachedPlaylistSongs(owner, playlistId)
            playlistCatalogDiskCache.writeNetease(owner.accountId.toString(), remaining, updatedAt,
                commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
            requireMetadataOwner(owner)
            remaining
        }
    }

    private fun refreshPlaylistsInBackground() {
        cacheRefreshScope.launch {
            try {
                loadPlaylists(forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The existing catalogue and its refresh error remain observable.
            }
        }
    }

    /** Restores the last confirmed account snapshot without making any network request. */
    suspend fun restoreLikedSongs() = withContext(Dispatchers.IO) {
        likedSongsRestoreLock.withLock {
            val accountId = session.first()?.profile?.userId
            val account = favoriteIndex.selectAccount(accountId)
            if (likedSongsAccountId != accountId) {
                likedSongsAccountId = accountId
                likedSongsLoadedAt = 0L
            }
            if (accountId == null || !favoriteIndex.needsRestore(account)) return@withLock
            val snapshot = favoriteSnapshotStore.read(MusicSource.NETEASE, accountId.toString())
            if (session.first()?.profile?.userId == accountId) favoriteIndex.restore(account, snapshot)
            // Disk data is immediately usable, but does not start the network freshness TTL.
        }
    }

    /** null means there has not yet been an authoritative answer for this song. */
    fun cachedLiked(songId: Long): Boolean? = favoriteIndex.lookup(songId)

    internal fun cachedLiked(songId: Long, expectedOwner: String): Boolean? =
        expectedOwner.toLongOrNull()?.let { favoriteIndex.confirmedLiked(songId, it) }

    private suspend fun persistLikedSongs(account: NeteaseFavoriteIndex.Account) {
        val accountId = account.userId ?: return
        likedSongsPersistenceLock.withLock {
            if (session.first()?.profile?.userId != accountId) return@withLock
            favoriteIndex.snapshot(account)?.let {
                favoriteSnapshotStore.write(MusicSource.NETEASE, accountId.toString(), it)
            }
        }
    }

    suspend fun refreshLikedSongs(forceRefresh: Boolean = false): Set<Long> {
        val requestedRevision = likedSongsLoadRevision.get()
        restoreLikedSongs()
        val current = session.first() ?: return emptySet()
        val account = favoriteIndex.selectAccount(current.profile.userId)
        fun freshCache(): Set<Long>? = likedSongIds.value.takeIf {
            !forceRefresh && likedSongsAccountId == current.profile.userId &&
                favoriteIndex.isCurrent(account) &&
                likedSongsLoadedAt > 0L &&
                System.currentTimeMillis() - likedSongsLoadedAt < LIKED_SONG_CACHE_MS
        }
        freshCache()?.let { return it }
        return likedSongsLoadLock.withLock {
            freshCache()?.let { return@withLock it }
            if (forceRefresh && likedSongsAccountId == current.profile.userId &&
                favoriteIndex.isCurrent(account) && likedSongsLoadRevision.get() != requestedRevision
            ) return@withLock likedSongIds.value
            val read = favoriteIndex.beginRead(account) ?: return@withLock likedSongIds.value
            try {
                val response = api.likedSongs(current.profile.userId, current.cookie)
                if (response.code != 200) error("网易云喜欢列表加载失败（${response.code}）")
                if (session.first()?.profile?.userId == current.profile.userId &&
                    favoriteIndex.acceptRead(read, response.ids.toSet(), System.currentTimeMillis())
                ) {
                    likedSongsAccountId = current.profile.userId
                    likedSongsLoadedAt = System.currentTimeMillis()
                    likedSongsLoadRevision.incrementAndGet()
                    persistLikedSongs(account)
                }
                likedSongIds.value
            } finally {
                favoriteIndex.endRead(read)
            }
        }
    }

    suspend fun setSongLiked(
        songId: Long,
        liked: Boolean,
        song: Song? = null,
        expectedOwner: String? = null,
    ) {
        setSongLikedConfirmed(songId, liked, song, expectedOwner)
    }

    internal suspend fun setSongLikedConfirmed(
        songId: Long,
        liked: Boolean,
        song: Song? = null,
        expectedOwner: String? = null,
    ): Boolean {
        require(songId > 0 && (song == null || song.neteaseServiceId() == songId)) { "网易云歌曲标识无效" }
        restoreLikedSongs()
        val current = session.first() ?: error("请先登录网易云音乐")
        check(expectedOwner == null || current.profile.userId.toString() == expectedOwner) {
            "网易云账号已变化，批量操作已停止"
        }
        selectPlaylistAccount(current.profile.userId)
        val metadataOwner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(metadataOwner)
        val account = favoriteIndex.selectAccount(current.profile.userId)
        return likedSongMutations.withLock(songId) {
            if (session.first()?.profile?.userId != current.profile.userId) return@withLock false
            val wasKnownLiked = favoriteIndex.lookup(songId)
            val mutation = favoriteIndex.beginMutation(account, songId, liked) ?: return@withLock false
            try {
                val response = cryptoClient.setSongLiked(current.cookie, songId, liked)
                if (response.code != 200) {
                    error(response.message.ifBlank { response.msg.ifBlank { "网易云收藏操作失败（${response.code}）" } })
                }
            } catch (error: Throwable) {
                favoriteIndex.finishMutation(mutation, success = false, System.currentTimeMillis())
                throw error
            }
            if (session.first()?.profile?.userId != current.profile.userId ||
                !favoriteIndex.finishMutation(mutation, success = true, System.currentTimeMillis())
            ) return@withLock false
            if (!liked || wasKnownLiked != true) {
                dailyHearts.recordConfirmed("NETEASE", current.profile.userId.toString(), songId.toString(), liked)
            }
            persistLikedSongs(account)
            if (!favoriteIndex.isCurrent(account)) return@withLock false
            playlistCache.value.firstOrNull(RemotePlaylist::favorite)?.let { playlist ->
                val cached = playlistSongsCache.get(playlist.id)
                if (cached != null && (!liked || song != null)) {
                    updateCachedPlaylistSongs(metadataOwner, playlist.id) { rows ->
                        rows.withNeteasePlaylistTrack(songId, song.takeIf { liked })
                    }
                } else {
                    discardCachedPlaylistSongs(metadataOwner, playlist.id)
                }
            }
            libraryRevision.update { it + 1L }
            favoriteIndex.isCurrent(account)
        }
    }

    suspend fun addSongToPlaylist(
        playlistId: Long,
        songId: Long,
        song: Song? = null,
        expectedOwner: String? = null,
    ) {
        addSongToPlaylistConfirmed(playlistId, songId, song, expectedOwner)
    }

    internal suspend fun addSongToPlaylistConfirmed(
        playlistId: Long,
        songId: Long,
        song: Song? = null,
        expectedOwner: String? = null,
    ): Boolean = manipulatePlaylist(playlistId, songId, "add", song, expectedOwner)

    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long, expectedOwner: String? = null) {
        manipulatePlaylist(playlistId, songId, "del", null, expectedOwner)
    }

    private suspend fun manipulatePlaylist(
        playlistId: Long,
        songId: Long,
        operation: String,
        song: Song?,
        expectedOwner: String?,
    ): Boolean {
        require(songId > 0 && (song == null || song.neteaseServiceId() == songId)) { "网易云歌曲标识无效" }
        if (cachedPlaylist(playlistId)?.favorite == true ||
            playlistSongsCache.get(playlistId)?.value?.first?.favorite == true
        ) {
            // The same confirmed index backs both the heart button and the system favorite list.
            return setSongLikedConfirmed(songId, liked = operation != "del", song = song, expectedOwner = expectedOwner)
        }
        val current = session.first() ?: error("请先登录网易云音乐")
        selectPlaylistAccount(current.profile.userId)
        val metadataOwner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(metadataOwner)
        check(expectedOwner == null || current.profile.userId.toString() == expectedOwner) {
            "网易云账号已变化，批量操作已停止"
        }
        val response = cryptoClient.manipulatePlaylistTracks(current.cookie, operation, playlistId, songId)
        if (response.code != 200) {
            error(response.message.ifBlank { response.msg.ifBlank { "网易云歌单操作失败（${response.code}）" } })
        }
        requireMetadataOwner(metadataOwner)
        val cached = playlistSongsCache.get(playlistId)
        if (cached != null && (operation == "del" || song != null)) {
            updateCachedPlaylistSongs(metadataOwner, playlistId) { rows ->
                rows.withNeteasePlaylistTrack(songId, song.takeUnless { operation == "del" })
            }
        } else {
            discardCachedPlaylistSongs(metadataOwner, playlistId)
        }
        libraryRevision.update { it + 1L }
        return true
    }

    private suspend fun discardCachedPlaylistSongs(owner: MetadataOwner, playlistId: Long) {
        if (!invalidatePlaylistRead(owner, playlistId)) return
        playlistSongRequests.withLock(playlistId) {
            if (!metadataOwnerIsCurrent(owner)) return@withLock
            val discarded = commitMetadata(owner, { playlistSongsCache.update { it - playlistId } })
            if (!discarded) return@withLock
            playlistDiskCache.remove(MusicSource.NETEASE, owner.accountId.toString(), playlistId.toString())
        }
    }

    private suspend fun updateCachedPlaylistSongs(
        owner: MetadataOwner,
        playlistId: Long,
        transform: (List<Song>) -> List<Song>,
    ) {
        if (!invalidatePlaylistRead(owner, playlistId, advanceRevision = false)) return
        val accountId = owner.accountId
        playlistSongRequests.withLane(playlistId) { lane ->
            lane.mutex.withLock {
                if (!metadataOwnerIsCurrent(owner)) return@withLock
                val revision = lane.revision.incrementAndGet()
                val cached = retainedSongs(owner, playlistId)
                val disk = if (cached == null) playlistDiskCache.readSnapshot(MusicSource.NETEASE, accountId.toString(), playlistId.toString()) else null
                val currentSongs = cached?.value?.second ?: disk?.value?.songs ?: return@withLock
                val baseMeta = cached?.value?.first ?: disk?.value?.neteaseMeta ?: cachedPlaylist(playlistId)
                val updatedSongs = transform(currentSongs)
                val updatedMeta = baseMeta?.copy(trackCount = updatedSongs.size,
                    coverUrl = updatedSongs.firstOrNull()?.remoteArtworkUrl?.takeIf(String::isNotBlank) ?: baseMeta.coverUrl)
                if (!metadataOwnerIsCurrent(owner)) return@withLock
                val updatedAt = System.currentTimeMillis()
                val committed = commitMetadata(owner, {
                    playlistSongsCache.update { it + (playlistId to CachedNeteaseSongs(updatedAt, updatedMeta to updatedSongs, accountId)) }
                    updatedMeta?.let { meta -> playlistCache.update { all -> all.map { if (it.id == playlistId) meta else it } } }
                    publishSongRefresh(owner, playlistId, MetadataRefreshState(updatedAtMs = updatedAt))
                }) { lane.revision.get() == revision }
                if (!committed) return@withLock
                playlistDiskCache.write(MusicSource.NETEASE, accountId.toString(), playlistId.toString(), updatedSongs, updatedAt, neteaseMeta = updatedMeta,
                    commit = { replace -> commitMetadata(owner, replace) { lane.revision.get() == revision } }) {
                    metadataOwnerIsCurrent(owner) && lane.revision.get() == revision
                }
            }
        }
    }

    suspend fun loadPlaylistSongs(
        playlistId: Long,
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = !forceRefresh,
        expectedOwner: String? = null,
    ): Pair<RemotePlaylist?, List<Song>> = withContext(Dispatchers.IO) {
        val requestedNetworkRevision = playlistSongNetworkRevision.get()
        require(playlistId > 0L) { "网易云歌单 ID 无效" }
        val current = session.first() ?: error("请先登录网易云音乐")
        check(expectedOwner == null || current.profile.userId.toString() == expectedOwner) { "网易云账号已变化，请重新读取" }
        selectPlaylistAccount(current.profile.userId)
        val owner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(owner)
        restoreLikedSongs()
        requireMetadataOwner(owner)
        val favoriteAccount = favoriteIndex.selectAccount(current.profile.userId)
        var cached = retainedSongs(owner, playlistId)
        if (cached == null) {
            cached = playlistSongRequests.withLane(playlistId) { lane ->
                lane.mutex.withLock {
                    requireMetadataOwner(owner)
                    retainedSongs(owner, playlistId)?.let { return@withLock it }
                    val revision = lane.revision.get()
                    val favoriteRead = favoriteIndex.beginRead(favoriteAccount)
                    try {
                        val disk = playlistDiskCache.readSnapshot(
                            MusicSource.NETEASE, owner.accountId.toString(), playlistId.toString(),
                        ) ?: return@withLock null
                        requireMetadataOwner(owner)
                        val rawMeta = disk.value.neteaseMeta ?: cachedPlaylist(playlistId)
                        val cachedMeta = if (rawMeta?.favorite == true) {
                            val cleanCover = com.songguomusic.app.util.cleanNeteaseFavoriteCoverUrl(
                                favorite = true,
                                fallbackCoverUrl = rawMeta.coverUrl,
                                firstTrackArtworkUrl = disk.value.songs
                                    .firstOrNull { !it.remoteArtworkUrl.isNullOrBlank() }?.remoteArtworkUrl,
                            )
                            if (cleanCover != rawMeta.coverUrl) rawMeta.copy(coverUrl = cleanCover) else rawMeta
                        } else rawMeta
                        val restored = CachedNeteaseSongs(disk.updatedAtMs, cachedMeta to disk.value.songs, owner.accountId)
                        val committed = commitMetadata(owner, {
                            playlistSongsCache.update { it + (playlistId to restored) }
                            if (cachedMeta?.favorite == true && cachedMeta.coverUrl.isNotBlank()) {
                                playlistCache.update { all ->
                                    all.map { if (it.id == playlistId && it.coverUrl != cachedMeta.coverUrl) it.copy(coverUrl = cachedMeta.coverUrl) else it }
                                }
                            }
                            publishSongRefresh(owner, playlistId, MetadataRefreshState(updatedAtMs = disk.updatedAtMs, isCached = true))
                        }) { lane.revision.get() == revision }
                        if (!committed) throw CancellationException("Playlist changed")
                        if (cachedMeta?.favorite == true && favoriteRead != null && favoriteIndex.isCurrent(favoriteAccount)) {
                            // A cached playable list contributes positive evidence only.
                            favoriteIndex.mergeKnownLikes(favoriteRead, disk.value.songs.mapNotNullTo(mutableSetOf(), Song::neteaseServiceId),
                                fromDisk = true, nowMs = System.currentTimeMillis())
                        }
                        restored
                    } finally {
                        favoriteRead?.let(favoriteIndex::endRead)
                    }
                }
            }
        }
        requireMetadataOwner(owner)
        if (!forceRefresh && cached != null) {
            val state = songRefresh.value[playlistId]?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
            publishSongRefresh(owner, playlistId, state.copy(updatedAtMs = cached.loadedAt, isCached = true))
            if (!MetadataSnapshot(cached.value, cached.loadedAt).isFresh()) {
                cacheRefreshScope.launch {
                    try {
                        loadPlaylistSongs(playlistId, forceRefresh = true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Keep the retained value and publish the refresh error separately.
                    }
                }
            }
            return@withContext cached.value
        }
        try {
            songReads.read(PlaylistReadKey(owner, playlistId)) {
                // The coordinator's worker can outlive the caller awaiting it.
                playlistSongRequests.withLane(playlistId) { lane ->
                    lane.mutex.withLock {
                        requireMetadataOwner(owner)
                        val loadRevision = lane.revision
                        val requestedRevision = loadRevision.get()
                        val previous = retainedSongs(owner, playlistId)
                        if (previous != null && (!forceRefresh && MetadataSnapshot(previous.value, previous.loadedAt).isFresh() ||
                                forceRefresh && previous.networkReadRevision > requestedNetworkRevision)) return@withLock previous.value
                        publishSongRefresh(owner, playlistId, MetadataRefreshState(isRefreshing = true,
                            updatedAtMs = previous?.loadedAt, isCached = previous != null))
                        val favoriteRead = favoriteIndex.beginRead(favoriteAccount)
                        try {
                            val detail = api.playlistDetail(playlistId, cookie = current.cookie)
                            if (detail.code != 200) throw MetadataResponseException(detail.code,
                                "网易云歌单歌曲加载失败（${detail.code}）")
                            val playlist = detail.playlist ?: error("网易云未返回完整歌单资料")
                            check(playlist.id == playlistId) { "网易云返回了其他歌单" }
                            val ids = playlist.trackIds.map { it.id }.filter { it > 0 }
                            val tracksById = LinkedHashMap<Long, NeteaseTrack>()
                            val privilegesById = LinkedHashMap<Long, NeteasePrivilege>()
                            playlist.tracks.forEach { tracksById[it.id] = it }
                            detail.privileges.forEach { privilegesById[it.id] = it }
                            playlist.tracks.mapNotNull(NeteaseTrack::privilege).forEach { privilegesById[it.id] = it }
                            val detailGate = Semaphore(3)
                            val detailResponses = coroutineScope {
                                ids.filterNot(tracksById::containsKey).distinct().chunked(200).map { batch ->
                                    async {
                                        detailGate.withPermit {
                                            val c = batch.joinToString(prefix = "[", postfix = "]") { "{\"id\":$it}" }
                                            api.songDetails(c, current.cookie)
                                        }
                                    }
                                }.awaitAll()
                            }
                            detailResponses.forEach { response ->
                                if (response.code != 200) throw MetadataResponseException(response.code,
                                    "网易云歌曲资料加载失败（${response.code}）")
                                response.songs.forEach { tracksById[it.id] = it }
                                response.privileges.forEach { privilegesById[it.id] = it }
                            }
                            val orderedTracks = if (ids.isEmpty()) playlist.tracks else ids.mapNotNull(tracksById::get)
                            requireMetadataOwner(owner)
                            if (!favoriteIndex.isCurrent(favoriteAccount) || loadRevision.get() != requestedRevision) {
                                throw CancellationException("Playlist changed")
                            }
                            val isFavoritePlaylist = cachedPlaylist(playlistId)?.favorite == true
                            val firstCleanCover = if (isFavoritePlaylist) {
                                orderedTracks.firstOrNull { !it.al?.picUrl.isNullOrBlank() }?.al?.picUrl
                                    ?.let(::httpsUrl)
                            } else null
                            val meta = RemotePlaylist(
                                id = playlist.id,
                                name = playlist.name,
                                coverUrl = com.songguomusic.app.util.cleanNeteaseFavoriteCoverUrl(
                                    favorite = isFavoritePlaylist,
                                    fallbackCoverUrl = httpsUrl(playlist.coverImgUrl),
                                    firstTrackArtworkUrl = firstCleanCover,
                                ),
                                trackCount = orderedTracks.size,
                                playCount = playlist.playCount,
                                creatorName = playlist.creator?.nickname.orEmpty(),
                                owned = playlist.creator?.userId == current.profile.userId,
                                favorite = isFavoritePlaylist,
                            )
                            val result = meta to orderedTracks.map { it.toSong(privilegesById[it.id]) }
                            if (meta.favorite && favoriteRead != null &&
                                favoriteIndex.mergeKnownLikes(favoriteRead, result.second.mapNotNullTo(mutableSetOf(), Song::neteaseServiceId),
                                    fromDisk = false, nowMs = System.currentTimeMillis())) persistLikedSongs(favoriteAccount)
                            requireMetadataOwner(owner)
                            val updatedAt = System.currentTimeMillis()
                            val committedRevision = synchronized(playlistAccountGuard) {
                                if (playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId ||
                                    loadRevision.get() != requestedRevision) throw CancellationException("Playlist changed")
                                playlistCache.update { all ->
                                    if (all.none { it.id == playlistId }) all
                                    else all.map { if (it.id == playlistId) meta else it }
                                }
                                playlistSongsCache.update { it + (playlistId to CachedNeteaseSongs(updatedAt, result,
                                    owner.accountId, playlistSongNetworkRevision.incrementAndGet())) }
                                publishSongRefresh(owner, playlistId, MetadataRefreshState(updatedAtMs = updatedAt))
                                loadRevision.incrementAndGet()
                            }
                            playlistDiskCache.write(MusicSource.NETEASE, owner.accountId.toString(), playlistId.toString(),
                                result.second, updatedAt, neteaseMeta = result.first,
                                commit = { replace -> commitMetadata(owner, replace) { loadRevision.get() == committedRevision } }) {
                                metadataOwnerIsCurrent(owner) && loadRevision.get() == committedRevision
                            }
                            requireMetadataOwner(owner)
                            result
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            requireMetadataOwner(owner)
                            val fallback = retainedSongs(owner, playlistId)
                            publishSongRefresh(owner, playlistId, MetadataRefreshState(updatedAtMs = fallback?.loadedAt,
                                isCached = fallback != null, errorMessage = error.message ?: "歌单歌曲刷新失败"))
                            throw error
                        } finally {
                            favoriteRead?.let(favoriteIndex::endRead)
                        }
                    }
                }
            }.also { requireMetadataOwner(owner) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireMetadataOwner(owner)
            if (allowStaleOnFailure && isTransientMetadataFailure(error)) {
                retainedSongs(owner, playlistId)?.let { return@withContext it.value }
            }
            throw error
        }
    }

    suspend fun cookieOrNull(): String? = session.first()?.cookie

    // --- 推荐 / 日推 / 雷达 / 漫游 / 心动模式同包实现门面（保持 100% 对外签名不变） ---

    suspend fun loadDailySongs(
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = true,
    ): List<Song> = loadDailySongsImpl(forceRefresh, allowStaleOnFailure)

    suspend fun loadPrivateRadar(
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = !forceRefresh,
    ): Pair<RemotePlaylist?, List<Song>> = loadPrivateRadarImpl(forceRefresh, allowStaleOnFailure)

    suspend fun restoreRadarPlaylistsDiskCache(): List<NeteaseRecommendedPlaylist> =
        restoreRadarPlaylistsDiskCacheImpl()

    suspend fun loadRadarPlaylists(
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = !forceRefresh,
    ): List<NeteaseRecommendedPlaylist> = loadRadarPlaylistsImpl(forceRefresh, allowStaleOnFailure)

    suspend fun restoreRecommendedPlaylistsDiskCache(): List<NeteaseRecommendedPlaylist> =
        restoreRecommendedPlaylistsDiskCacheImpl()

    suspend fun loadRecommendedPlaylists(
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = !forceRefresh,
    ): List<NeteaseRecommendedPlaylist> = loadRecommendedPlaylistsImpl(forceRefresh, allowStaleOnFailure)

    suspend fun restorePersonalFmPreviewDiskCache(): List<Song> =
        restorePersonalFmPreviewDiskCacheImpl()

    suspend fun loadPersonalFmPreview(forceRefresh: Boolean = false): List<Song> =
        loadPersonalFmPreviewImpl(forceRefresh)

    suspend fun loadPersonalFm(
        batches: Int = 3,
        excludeSongIds: Set<Long> = emptySet(),
        updatePreviewCache: Boolean = true,
    ): List<Song> = loadPersonalFmImpl(batches, excludeSongIds, updatePreviewCache)

    suspend fun loadHeartbeatSongs(preferredSeedSongId: Long? = null): List<Song> =
        loadHeartbeatSongsImpl(preferredSeedSongId)

    suspend fun restoreHeartbeatPreviewDiskCache(): List<Song> =
        restoreHeartbeatPreviewDiskCacheImpl()

    suspend fun loadHeartbeatPreview(forceRefresh: Boolean = false): List<Song> =
        loadHeartbeatPreviewImpl(forceRefresh)
    /** Read-only membership lookup for a playback-only account, without saving a login session. */
    internal suspend fun playbackAccountSvip(cookie: String, userId: Long): Boolean? = try {
        cryptoClient.vipInfo(cookie, userId).svipActiveOrNull()
    } catch (error: Exception) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        null
    }

    /** Reads one page from NetEase's current resource-comment endpoint. Public comments can be
     * browsed anonymously; the account cookie is still included when available so `liked` state is
     * accurate for the signed-in user. */
    suspend fun loadSongComments(
        songId: Long,
        sort: NeteaseCommentSort,
        pageNumber: Int,
        pageSize: Int = 20,
        cursor: String? = null,
    ): NeteaseCommentPage {
        require(songId > 0L) { "无效的网易云歌曲 ID" }
        val safePage = pageNumber.coerceAtLeast(1)
        val safeSize = pageSize.coerceIn(10, 50)
        val sessionCookie = session.first()?.cookie
        val raw = cryptoClient.loadSongComments(
            sessionCookie = sessionCookie,
            songId = songId,
            sort = sort,
            pageNumber = safePage,
            pageSize = safeSize,
            cursor = neteaseCommentCursor(sort, safePage, safeSize, cursor),
        )
        // Return text immediately. Voice NOS keys are resolved separately so a slow attachment
        // service can never hold the visible comment page hostage.
        return parseNeteaseCommentPage(raw, json).requireServerSort(sort)
    }

    /**
     * Reads one page of replies beneath a song comment. NetEase calls this a floor-comment page
     * and paginates it with the response `time` value rather than an offset.
     */
    suspend fun loadSongCommentReplies(
        songId: Long,
        parentCommentId: Long,
        pageSize: Int = 20,
        cursor: String? = null,
        time: Long? = null,
    ): NeteaseCommentReplyPage {
        require(songId > 0L) { "无效的网易云歌曲 ID" }
        require(parentCommentId > 0L) { "无效的网易云评论 ID" }
        val safeSize = pageSize.coerceIn(10, 50)
        val raw = cryptoClient.loadSongCommentReplies(
            sessionCookie = session.first()?.cookie,
            songId = songId,
            parentCommentId = parentCommentId,
            pageSize = safeSize,
            cursor = cursor,
            time = time,
        )
        return parseNeteaseCommentReplyPage(
            raw = raw,
            parentCommentId = parentCommentId,
            json = json,
        )
    }

    suspend fun resolveSongCommentVoiceUrls(page: NeteaseCommentPage): NeteaseCommentPage =
        resolveCommentVoiceUrls(page, session.first()?.cookie)

    /**
     * NetEase comment payloads expose only a short-lived internal NOS key for most voice comments.
     * Resolve those keys independently so one unavailable voice attachment never fails the comment
     * page itself. The official client keeps the resulting URL for roughly two hours.
     */
    private suspend fun resolveCommentVoiceUrls(
        page: NeteaseCommentPage,
        sessionCookie: String?,
    ): NeteaseCommentPage {
        val nosKeys = page.comments.mapNotNull { comment ->
            comment.voice?.takeIf { it.url.isNullOrBlank() }?.nosKey?.takeIf(String::isNotBlank)
        }.distinct()
        if (nosKeys.isEmpty()) return page

        val resolved = coroutineScope {
            nosKeys.map { nosKey ->
                async {
                    cachedCommentVoiceUrl(nosKey)?.let { return@async nosKey to it }
                    commentVoiceUrlResolveGate.withPermit {
                        // Re-check after waiting for the gate in case a concurrent page populated it.
                        cachedCommentVoiceUrl(nosKey) ?: try {
                            cryptoClient.resolveCommentVoiceUrl(sessionCookie, nosKey)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }?.takeIf(String::isNotBlank)?.also { url ->
                            cacheCommentVoiceUrl(nosKey, url)
                        }
                    }?.let { nosKey to it }
                }
            }.awaitAll().filterNotNull().toMap()
        }
        return page.withResolvedVoiceUrls(resolved)
    }

    private fun cachedCommentVoiceUrl(nosKey: String): String? {
        val cached = commentVoiceUrlCache[nosKey] ?: return null
        if (cached.expiresAtMs > System.currentTimeMillis()) return cached.url
        commentVoiceUrlCache.remove(nosKey, cached)
        return null
    }

    private fun cacheCommentVoiceUrl(nosKey: String, url: String) {
        val now = System.currentTimeMillis()
        commentVoiceUrlCache.entries.removeIf { it.value.expiresAtMs <= now }
        commentVoiceUrlCache[nosKey] = CachedCommentVoiceUrl(
            url = url,
            expiresAtMs = now + COMMENT_VOICE_URL_CACHE_MS,
        )
        // Voice URLs are disposable two-hour attachments. Keep the cache bounded even during a
        // very long browsing session; removing arbitrary oldest-expiry entries is sufficient here.
        val overflow = commentVoiceUrlCache.size - COMMENT_VOICE_URL_CACHE_MAX_ENTRIES
        if (overflow > 0) {
            commentVoiceUrlCache.entries
                .sortedBy { it.value.expiresAtMs }
                .take(overflow)
                .forEach { entry -> commentVoiceUrlCache.remove(entry.key, entry.value) }
        }
    }

    suspend fun sendSongComment(
        songId: Long,
        content: String,
        replyToCommentId: Long? = null,
    ) {
        val current = session.first() ?: error("请先登录网易云音乐")
        val normalized = content.trim()
        require(normalized.isNotEmpty()) { "评论内容不能为空" }
        require(normalized.length <= 280) { "评论最多 280 个字" }
        replyToCommentId?.let { require(it > 0L) { "无效的网易云评论 ID" } }
        val response = cryptoClient.sendSongComment(
            cookie = current.cookie,
            songId = songId,
            content = normalized,
            replyToCommentId = replyToCommentId,
        )
        if (response.code != 200) {
            error(response.message.ifBlank {
                response.msg.ifBlank { "网易云评论发送失败（${response.code}）" }
            })
        }
    }

    suspend fun setSongCommentLiked(songId: Long, commentId: Long, liked: Boolean) {
        val current = session.first() ?: error("请先登录网易云音乐")
        val response = cryptoClient.setSongCommentLiked(
            cookie = current.cookie,
            songId = songId,
            commentId = commentId,
            liked = liked,
        )
        if (response.code != 200) {
            error(response.message.ifBlank {
                response.msg.ifBlank { "网易云评论点赞失败（${response.code}）" }
            })
        }
    }

    /** Reuses the same short-lived device registration as playback without accessing a song or account. */
    internal suspend fun warmPlaybackTransport() = xeapiClient.warmPlaybackTransport()

    /**
     * Uses Android XEAPI on API 33+ and falls back cleanly to encrypted Android EAPI (AES/ECB)
     * on Android 8–12 (API 26–32) or whenever XEAPI hits a transient error.
     */
    suspend fun playbackUrlV1(
        ids: String,
        level: String,
        immerseType: String? = null,
        cookie: String? = null,
    ): NeteasePlaybackResponse? {
        val resolvedCookie = cookie ?: cookieOrNull()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            try {
                return xeapiClient.playbackUrl(ids, level, immerseType, resolvedCookie)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Fall through to encrypted Android EAPI below before dropping to bare HTTP.
            }
        }
        return runCatching {
            cryptoClient.playbackUrlV1Eapi(ids, level, immerseType, resolvedCookie)
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    suspend fun clearSession(): Unit = metadataSessionWriteLock.withLock {
        withMetadataSessionChange<Unit> {
            val accountId = session.first()?.profile?.userId?.toString().orEmpty()
            // Invalidate request/mutation tickets before suspending so late responses cannot return.
            favoriteIndex.selectAccount(null)
            dailyPreviewState.clear()
            selectPlaylistAccount(null)
            context.neteaseAuthStore.edit {
                it.remove(encryptedCookieKey)
                it.remove(profileKey)
            }
            favoriteIndex.selectAccount(null)
            dailyPreviewState.clear()
            selectPlaylistAccount(null)
            decodedSession = null
            likedSongsLoadedAt = 0L
            likedSongsAccountId = null
            likedSongsPersistenceLock.withLock {
                favoriteSnapshotStore.remove(MusicSource.NETEASE, accountId)
            }
            playlistCache.value = emptyList()
            playlistCacheLoadedAt.value = 0L
            playlistSongsCache.value = emptyMap()
            commentVoiceUrlCache.clear()
            dailySongsCache.value = null
            privateRadarCache.value = null
            radarPlaylistsCache.value = null
            recommendedPlaylistsCache.value = null
            personalFmPreviewCache.value = null
            heartbeatPreviewCache.value = null
            playlistCatalogDiskCache.remove(MusicSource.NETEASE, accountId)
            context.neteaseDailyCacheStore.edit {
                it.remove(dailySongsCacheKey)
                it.remove(privateRadarCacheKey)
                it.remove(radarPlaylistsCacheKey)
                it.remove(recommendedPlaylistsCacheKey)
                it.remove(legacyRecommendedPlaylistsCacheKey)
                it.remove(personalFmPreviewCacheKey)
                it.remove(heartbeatPreviewCacheKey)
            }
        }
    }



    private suspend fun fetchProfile(
        cookie: String,
        previous: NeteaseSessionProfile? = null,
    ): NeteaseSessionProfile? {
        val response = api.account(cookie)
        if (response.code == 301) return null
        if (response.code != 200) error("网易云账号校验暂时不可用（${response.code}）")
        return response.profile?.toSessionProfile(response.account, previous)
    }

    private suspend fun refreshProfileSvip(
        cookie: String,
        profile: NeteaseSessionProfile,
    ): NeteaseSessionProfile {
        val response = try {
            cryptoClient.vipInfo(cookie, profile.userId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return profile
        val active = response.svipActiveOrNull() ?: return profile
        val resolvedTier = response.resolveNeteaseVipTier()
        return profile.copy(
            svipKnown = true,
            svipActive = active,
            svipExpireTime = response.data?.redplus?.expireTime ?: 0L,
            vipLabel = resolvedTier?.first ?: profile.vipLabel,
            vipTier = resolvedTier?.second ?: profile.vipTier,
        )
    }

    private suspend fun saveSession(cookie: String, profile: NeteaseSessionProfile) {
        metadataSessionWriteLock.withLock {
            val previous = session.first()
            if (previous != null && previous.cookie == cookie && previous.profile == profile) {
                return@withLock
            }
            withMetadataSessionChange<Unit>(previous?.profile?.userId != profile.userId || previous.cookie != cookie) {
                val existingEncrypted = if (previous?.cookie == cookie) {
                    context.neteaseAuthStore.data.first()[encryptedCookieKey]
                } else null
                val encrypted = existingEncrypted ?: crypto.encrypt(cookie)
                val profileJson = json.encodeToString(profile)
                context.neteaseAuthStore.edit {
                    if (it[encryptedCookieKey] != encrypted) it[encryptedCookieKey] = encrypted
                    it[profileKey] = profileJson
                }
                dailyPreviewState.bind(profile.userId.toString())
                if (dailySongsCache.value?.accountId != profile.userId.toString()) dailySongsCache.value = null
                if (privateRadarCache.value?.accountId != profile.userId.toString()) privateRadarCache.value = null
                if (radarPlaylistsCache.value?.accountId != profile.userId.toString()) radarPlaylistsCache.value = null
                if (recommendedPlaylistsCache.value?.accountId != profile.userId.toString()) recommendedPlaylistsCache.value = null
                if (personalFmPreviewCache.value?.accountId != profile.userId.toString()) personalFmPreviewCache.value = null
                if (heartbeatPreviewCache.value?.accountId != profile.userId.toString()) heartbeatPreviewCache.value = null
                if (likedSongsAccountId != profile.userId) {
                    favoriteIndex.selectAccount(profile.userId)
                    likedSongsAccountId = profile.userId
                    likedSongsLoadedAt = 0L
                }
                selectPlaylistAccount(profile.userId)
            }
        }
    }

    private fun NeteaseProfile.toSessionProfile(
        account: NeteaseAccount?,
        previous: NeteaseSessionProfile? = null,
    ) = NeteaseSessionProfile(
        userId = userId,
        nickname = nickname.ifBlank { "网易云用户" },
        avatarUrl = httpsUrl(avatarUrl),
        signature = signature,
        vipType = account?.vipType ?: 0,
        svipKnown = previous?.svipKnown ?: false,
        svipActive = previous?.svipActive ?: false,
        svipExpireTime = previous?.svipExpireTime ?: 0L,
        vipLabel = previous?.vipLabel.orEmpty(),
        vipTier = previous?.vipTier ?: 0,
    )

    internal fun NeteaseTrack.toSong(privilege: NeteasePrivilege? = null): Song = Song(
        id = id,
        title = name,
        artist = ar.joinToString("/") { it.name },
        album = al.name,
        albumId = al.id,
        durationMs = dt,
        path = null,
        dateAddedSec = 0,
        track = 0,
        source = MusicSource.NETEASE,
        remoteId = id.toString(),
        remoteArtworkUrl = al.picUrl.takeIf(String::isNotBlank)?.let(::httpsUrl),
        platformData = mapOf("fee" to (privilege?.fee ?: fee).toString()),
        catalogArtists = ar.mapNotNull { it.toCatalogArtist() }.distinctBy { it.stableKey },
        catalogAlbum = al.toCatalogAlbum(ar.mapNotNull { it.toCatalogArtist() }.distinctBy { it.stableKey }),
    ).withNeteasePlaybackAvailability(this, privilege)

    private fun extractCookie(bodyCookie: String, setCookieHeaders: List<String>): String {
        val entries = linkedMapOf<String, String>()
        fun accept(segment: String) {
            val pair = segment.trim().substringBefore(';')
            val name = pair.substringBefore('=', "").trim()
            if (name.isNotBlank() && '=' in pair) entries[name] = pair.substringAfter('=')
        }
        setCookieHeaders.forEach(::accept)
        bodyCookie.split(';').forEach { segment ->
            val name = segment.substringBefore('=', "").trim().lowercase()
            if (name !in COOKIE_ATTRIBUTES) accept(segment)
        }
        return entries.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    internal fun httpsUrl(url: String): String =
        if (url.startsWith("http://")) "https://${url.removePrefix("http://")}" else url

    private companion object {
        const val PLAYLIST_CACHE_MS = 10 * 60_000L
        const val PLAYLIST_SONG_CACHE_MS = 10 * 60_000L
        const val LIKED_SONG_CACHE_MS = 10 * 60_000L
        const val COMMENT_VOICE_URL_CACHE_MS = 2 * 60 * 60_000L
        const val COMMENT_VOICE_URL_PARALLELISM = 4
        const val COMMENT_VOICE_URL_CACHE_MAX_ENTRIES = 192
        val COOKIE_ATTRIBUTES = setOf("path", "domain", "expires", "max-age", "secure", "httponly", "samesite")
    }
}
