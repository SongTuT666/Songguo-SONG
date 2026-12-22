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

private fun parseWindowDate(value: String): LocalDate? = runCatching { LocalDate.parse(value) }.getOrNull()

/**
 * QQ、酷狗与汽水的账号边界。三个平台都通过各自的官方二维码协议登录；
 * 落盘 Cookie 使用 Android Keystore AES/GCM 加密。接口形状来自固定版本的参照实现。
 */
@Singleton
class PlatformAccountRepository @Inject internal constructor(
    @ApplicationContext internal val context: Context,
    internal val clientProvider: dagger.Lazy<OkHttpClient>,
    internal val json: Json,
    internal val spotify: SpotifyRepository,
    internal val qqCatalog: QqCatalogProvider,
    internal val qishuiPassport: QishuiPassportWebRuntime,
    internal val bodianApi: BodianApiClient,
    internal val playlistDiskCache: PlaylistSongDiskCache,
    internal val playlistCatalogDiskCache: PlaylistCatalogDiskCache,
    internal val favoriteSnapshotStore: FavoriteSnapshotStore,
    internal val dailyHearts: com.songguomusic.app.data.prefs.DailyHeartRepository,
    internal val musicPlugins: MusicPluginRepository,
    internal val pluginApp: PluginAppRepository,
) {
    internal val client: OkHttpClient get() = clientProvider.get()
    internal data class CachedKugouEnrichment(val data: Map<String, String>, val cachedAtMs: Long)
    internal val kugouEnrichmentCache = object : LinkedHashMap<String, CachedKugouEnrichment>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedKugouEnrichment>?): Boolean =
            size > 192
    }
    internal val albumCollectionWriteClient by lazy {
        client.newBuilder()
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
            .authenticator(okhttp3.Authenticator.NONE).proxyAuthenticator(okhttp3.Authenticator.NONE).build()
    }
    // Keep write dispatch single-shot, including any transport-level followup.
    internal val qqWriteClient by lazy {
        albumCollectionWriteClient.newBuilder().cache(null).addNetworkInterceptor { chain ->
            val sent = checkNotNull(chain.request().tag(java.util.concurrent.atomic.AtomicBoolean::class.java))
            if (!sent.compareAndSet(false, true)) throw java.net.ProtocolException("QQ 写入回执未确认")
            chain.proceed(chain.request())
        }.build()
    }
    internal object Keys {
        val QQ = stringPreferencesKey("qq_cookie_encrypted")
        val QQ_SESSION_GENERATION = stringPreferencesKey("qq_session_generation")
        val KUGOU = stringPreferencesKey("kugou_cookie_encrypted")
        val KUGOU_SESSION_GENERATION = stringPreferencesKey("kugou_session_generation")
        val KUGOU_STANDARD = stringPreferencesKey("kugou_standard_cookie_encrypted")
        val KUGOU_CONCEPT = stringPreferencesKey("kugou_concept_cookie_encrypted")
        val KUGOU_BENEFIT_ATTEMPTS = stringSetPreferencesKey("kugou_concept_checkin_confirmed_v2")
        val KUGOU_CONCEPT_VIP_UPGRADE_DAYS = stringSetPreferencesKey("kugou_concept_vip_upgrade_confirmed_v1")
        val QISHUI = stringPreferencesKey("qishui_cookie_encrypted")
        val QISHUI_PROFILE = stringPreferencesKey("qishui_profile_encrypted_v1")
        val BODIAN = stringPreferencesKey("bodian_cookie_encrypted")
        val BODIAN_CHECKIN_DAYS = stringSetPreferencesKey("bodian_daily_checkin_days")
        val QQ_DAILY_SONGS = stringPreferencesKey("qq_daily_songs_json")
        val KUGOU_DAILY_SONGS = stringPreferencesKey("kugou_daily_songs_json")
        val QISHUI_DAILY_SONGS = stringPreferencesKey("qishui_daily_songs_json")
        val BODIAN_DAILY_SONGS = stringPreferencesKey("bodian_daily_songs_v2_json")
    }

    private val crypto = PlatformSecretCrypto()
    internal val verificationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val kugouBenefitLock = Mutex()
    internal val bodianBenefitLock = Mutex()
    internal val kugouBenefitRetryAfterMs = ConcurrentHashMap<String, Long>()
    internal val kugouUpgradeRetryAfterMs = ConcurrentHashMap<String, Long>()
    internal val bodianBenefitRetryAfterMs = ConcurrentHashMap<String, Long>()
    internal val refreshedSessions = MutableStateFlow<Map<MusicSource, PlatformSession>>(emptyMap())
    internal val playlistCache = MutableStateFlow<Map<MusicSource, List<PlatformPlaylist>>>(emptyMap())
    val playlistCatalog = playlistCache.asStateFlow()
    internal val playlistCacheLoadedAt = MutableStateFlow<Map<MusicSource, Long>>(emptyMap())
    internal val playlistLoadLocks = ConcurrentHashMap<MusicSource, Mutex>()
    internal val playlistLoadRevisions = ConcurrentHashMap<MusicSource, AtomicLong>()
    internal data class MetadataOwner(val source: MusicSource, val accountId: String, val epoch: Long, val credentialHash: String)
    internal data class PlaylistReadKey(val owner: MetadataOwner, val playlistId: String)
    internal data class ScopedRefresh(val owner: MetadataOwner, val state: MetadataRefreshState)
    internal val metadataGuard = Any()
    internal val metadataOwners = mutableMapOf<MusicSource, MetadataOwner>()
    internal val metadataCredentialChanges = mutableMapOf<MusicSource, Int>()
    internal val metadataEpochs = MutableStateFlow<Map<MusicSource, Long>>(emptyMap())
    internal val catalogRefresh = MutableStateFlow<Map<MusicSource, ScopedRefresh>>(emptyMap())
    internal val songRefresh = MutableStateFlow<Map<String, ScopedRefresh>>(emptyMap())
    internal val pluginSnapshotRevision = MutableStateFlow(0L)
    internal val catalogReads = MetadataReadCoordinator<MetadataOwner, List<PlatformPlaylist>>(verificationScope)
    internal val songReads = MetadataReadCoordinator<PlaylistReadKey, Pair<PlatformPlaylist, List<Song>>>(verificationScope)
    internal val songNetworkRevision = AtomicLong()
    internal val playlistSongsCache = PlaylistSongMemoryCache<String, CachedPlatformSongs> { it.value.second.size }
    internal val pluginAccountEpochs = MutableStateFlow<Map<String, Long>>(emptyMap())
    internal val pluginPlaylistOwners = ConcurrentHashMap<String, String>()
    internal val pluginCatalogStamps = LinkedHashMap<String, Pair<String, Long>>()
    internal val pluginContentRevisions = ConcurrentHashMap<String, AtomicLong>()
    internal val pluginPlaylistObservers = ConcurrentHashMap<String, AtomicLong>()

    /** Cache observation is read-only and scoped to source, playlist and the current account. */
    fun observePlaylistSongs(source: MusicSource, playlistId: String): Flow<PlaylistSongsSnapshot<PlatformPlaylist>> {
        if (source == MusicSource.QISHUI) return combine(session(source), playlistCache, catalogRefresh, qishuiCollectionState, playlistSongsCache) { account, _, _, _, _ ->
            synchronized(metadataGuard) {
                val scoped = catalogRefresh.value[source]?.takeIf {
                    account != null && it.owner.accountId == account.userId && it.owner.credentialHash == account.credentialGeneration
                }
                qishuiDetailSnapshot(playlistId, account, playlistCache.value[source].orEmpty(), scoped?.state,
                    qishuiCollectionState.value, playlistSongsCache.get("${source.name}:$playlistId"))
            }
        }.distinctUntilChanged()
        val snapshots = combine(playlistAccountOwner(source, playlistId), playlistSongsCache) { accountId, cached ->
            PlaylistSongsSnapshot(accountId, cached["${source.name}:$playlistId"]?.takeIf { it.accountId == accountId }?.value)
        }.distinctUntilChanged()
        if (source != MusicSource.PLUGIN) return snapshots
        return snapshots.onStart {
            pluginPlaylistObservers.compute(playlistId) { _, count ->
                (count ?: AtomicLong()).apply { incrementAndGet() }
            }
        }.onCompletion {
            pluginPlaylistObservers.computeIfPresent(playlistId) { _, count ->
                count.takeIf { it.decrementAndGet() > 0L }
            }
        }
    }
    fun catalogRefreshState(source: MusicSource): Flow<MetadataRefreshState> {
        if (source == MusicSource.PLUGIN) return combine(pluginApp.activeSource, pluginSnapshotRevision) { active, _ ->
            active?.let { pluginApp.snapshotRefreshState(it, "playlists") } ?: MetadataRefreshState()
        }.distinctUntilChanged()
        return combine(session(source), catalogRefresh, metadataEpochs) { active, states, epochs ->
            states[source]?.takeIf { it.owner.accountId == active?.userId.orEmpty() &&
                (source != MusicSource.QISHUI || it.owner.credentialHash == active?.credentialGeneration) &&
                it.owner.epoch == epochs[source] }?.state ?: MetadataRefreshState()
        }.distinctUntilChanged()
    }

    fun playlistRefreshState(source: MusicSource, playlistId: String): Flow<MetadataRefreshState> {
        if (source == MusicSource.PLUGIN) return combine(playlistAccountOwner(source, playlistId), pluginSnapshotRevision) { owner, _ ->
            if (owner == null) MetadataRefreshState() else pluginApp.playlistSnapshotRefreshState(playlistId)
        }.distinctUntilChanged()
        return combine(session(source), songRefresh, metadataEpochs) { active, states, epochs ->
            states["${source.name}:$playlistId"]?.takeIf { it.owner.accountId == active?.userId.orEmpty() &&
                (source != MusicSource.QISHUI || active?.credentialGeneration == it.owner.credentialHash) &&
                it.owner.epoch == epochs[source] }?.state ?: MetadataRefreshState()
        }.distinctUntilChanged()
    }
    internal val playlistSongLanes = KeyedRequestLanes<String>()
    internal data class CachedDailySongs(
        val date: LocalDate,
        val loadedAt: Long,
        val songs: List<Song>,
        val accountId: String,
    )
    internal val dailySongsCache = MutableStateFlow<Map<MusicSource, CachedDailySongs>>(emptyMap())
    internal val dailySongLoadLocks = ConcurrentHashMap<MusicSource, Mutex>()
    internal val dailyPreviewStates = ConcurrentHashMap<MusicSource, AccountScopedRecommendationPreview<Song>>()
    internal fun dailyPreviewState(source: MusicSource) =
        dailyPreviewStates.computeIfAbsent(source) { AccountScopedRecommendationPreview() }
    fun dailySongsPreview(source: MusicSource) = dailyPreviewState(source).snapshots
    val likedKeys = MutableStateFlow<Set<String>>(emptySet())
    internal val favoriteStateLock = Mutex()
    internal val pluginFavoriteOwners = ConcurrentHashMap<String, String>()
    internal data class PluginFavoriteChange(
        val owner: String,
        val song: Song,
        val liked: Boolean,
        val updatedAt: Long = System.nanoTime(),
    )
    internal val pluginFavoriteChanges = ConcurrentHashMap<String, PluginFavoriteChange>()
    internal val _pluginFavoriteRevision = MutableStateFlow(0L)
    internal val pluginFavoriteRevision = _pluginFavoriteRevision.asStateFlow()
    internal val favoriteStates = mutableMapOf<MusicSource, FavoriteStateLedger>()
    internal val favoriteRestored = mutableSetOf<MusicSource>()
    internal val favoriteReadLanes = KeyedRequestLanes<String>()
    internal val favoriteWriteLanes = KeyedRequestLanes<String>()
    internal val sessionRefreshLanes = KeyedRequestLanes<MusicSource>()
    @Volatile internal var qqDailyMemoryCache: Triple<String, String, CachedPlatformDailyPayload>? = null
    internal val favoriteCheckedAt = RecentAccessIndex<String>(maxEntries = 512, maxAgeMs = 30_000L)
    internal val favoriteKnowledge = MutableStateFlow<Map<MusicSource, AccountFavoriteSnapshot>>(emptyMap())
    internal val favoriteSnapshots = favoriteKnowledge.asStateFlow()
    internal val restoredCatalogAccounts = ConcurrentHashMap<MusicSource, String>()
    internal class ParsedAccount(
        val encrypted: String?,
        val session: PlatformSession?,
        val encryptedProfile: String? = null,
        val sessionGeneration: String? = null,
    )
    internal class QishuiLogin(val encrypted: String, val cookie: String, val session: PlatformSession)
    internal val qishuiLoginLock = Mutex()
    internal val qishuiProfileLanes = KeyedRequestLanes<String>()
    internal val qishuiExpiredGenerations = MutableStateFlow<Set<String>>(emptySet())
    internal val qishuiCollectionState = MutableStateFlow(QishuiLibraryCollectionState())
    // The startup collector and qishuiLibraryCollection can touch session(QISHUI) during
    // construction; both caches and qishuiExpiredGenerations must exist before them.
    private val decryptedCookieCache = ConcurrentHashMap<MusicSource, Pair<String, String>>()
    private val parsedAccounts = ConcurrentHashMap<MusicSource, ParsedAccount>()
    internal val qishuiLibraryCollection: Flow<QishuiLibraryCollectionState> = combine(session(MusicSource.QISHUI), qishuiCollectionState) { session, state ->
        if (session?.loggedIn == true && state.generation == session.credentialGeneration && state.accountId == session.userId) state
        else QishuiLibraryCollectionState(accountId = session?.userId.orEmpty(), generation = session?.credentialGeneration.orEmpty())
    }.distinctUntilChanged()
    internal val qishuiCollectionReads = MetadataReadCoordinator<MetadataOwner, List<PlatformPlaylist>>(verificationScope)
    internal val qishuiCollectionFiles = MetadataSnapshotFiles(java.io.File(context.filesDir, "qishui_library_collection_v1"), json,
        maximumFiles = 6, maximumTotalBytes = 16L * 1024 * 1024)
    internal val qqKeyRefreshMutex = Mutex()
    internal val qqKeyRefreshCooldownUntilMs = ConcurrentHashMap<String, Long>()
    internal val qqKeyLastRefreshedAtMs = ConcurrentHashMap<String, Long>()
    internal val qqKeyKnownExpiredDigests = ConcurrentHashMap.newKeySet<String>()
    internal val kugouTokenRefreshMutex = Mutex()
    internal val kugouTokenRefreshCooldownUntilMs = ConcurrentHashMap<String, Long>()
    internal val kugouTokenLastRefreshedAtMs = ConcurrentHashMap<String, Long>()
    internal val kugouTokenKnownExpiredDigests = ConcurrentHashMap.newKeySet<String>()
    internal val _playlistMutations = MutableSharedFlow<PlatformPlaylistMutation>(extraBufferCapacity = 16)
    val playlistMutations = _playlistMutations.asSharedFlow()

    init {
        verificationScope.launch {
            session(MusicSource.QISHUI).map { it?.credentialGeneration to it?.userId }
                .distinctUntilChanged().collect { (_, id) ->
                    if (!id.isNullOrBlank()) try {
                        restoreLiked(MusicSource.QISHUI)
                    } catch (cancelled: CancellationException) {
                        currentCoroutineContext().ensureActive()
                    } catch (_: java.io.IOException) {
                        // A later visible read can retry the local restore.
                    }
                }
        }
        verificationScope.launch {
            musicPlugins.accountChanges.collect { pluginId ->
                pluginAccountEpochs.update { it + (pluginId to ((it[pluginId] ?: 0L) + 1L)) }
                favoriteStateLock.withLock {
                    pluginFavoriteOwners.remove(pluginId)
                    pluginFavoriteChanges.entries.removeAll { it.value.song.pluginId == pluginId }
                    likedKeys.update { keys -> keys.filterNot { it.startsWith("PLUGIN:$pluginId:") }.toSet() }
                    _pluginFavoriteRevision.update { it + 1 }
                }
                invalidatePluginPlaylists(pluginId, notify = true)
            }
        }
        verificationScope.launch {
            musicPlugins.contentChanges.collect { pluginId -> invalidatePluginPlaylists(pluginId, notify = true) }
        }
        verificationScope.launch {
            pluginApp.snapshotChanges.collect { change ->
                if (!pluginApp.isCurrent(change)) return@collect
                pluginSnapshotRevision.update { it + 1L }
                if (!change.contentUpdated) return@collect
                if (change.method == "playlists") {
                    try {
                        loadPlaylists(MusicSource.PLUGIN, forceRefresh = false, pluginId = change.pluginId)
                    } catch (cancelled: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw cancelled
                    } catch (_: Exception) {
                        // The plugin's refresh state carries the current error.
                    }
                }
                if (!pluginApp.isCurrent(change)) return@collect
                val visible = pluginPlaylistObservers.keys.filter { pluginApp.snapshotMatchesPlaylist(change, it) }
                val cached = playlistSongsCache.value.values.map { it.value.first }
                    .filter { it.source == MusicSource.PLUGIN && pluginApp.snapshotMatchesPlaylist(change, it.id) }
                cached.forEach { playlist ->
                    if (!pluginApp.isCurrent(change)) return@collect
                    val key = "PLUGIN:${playlist.id}"
                    playlistSongsCache.update { values -> values[key]?.let { values + (key to it.copy(loadedAt = 0L)) } ?: values }
                }
                visible.forEach { id ->
                    if (pluginApp.isCurrent(change)) {
                        try {
                            val playlist = cached.firstOrNull { it.id == id } ?: cachedPlaylist(MusicSource.PLUGIN, id)
                                ?: pluginApp.playlistMetadata(id)
                            loadPlaylistSongs(playlist, forceRefresh = false)
                        } catch (cancelled: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw cancelled
                        } catch (_: Exception) {
                            // Preserve the existing detail and its plugin refresh status.
                        }
                    }
                }
            }
        }
    }

    internal suspend fun metadataCredentialHash(source: MusicSource): String {
        if (source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) {
            val prefs = context.platformAccountStore.data.first()
            return sessionGeneration(prefs, source).ifBlank { credentialDigest("") }
        }
        val credential = when (source) {
            MusicSource.SPOTIFY -> {
                val preferences = context.spotifyDataStore.data.first()
                preferences[stringPreferencesKey("refresh_token")]?.takeIf(String::isNotBlank)
                    ?: preferences[stringPreferencesKey("access_token")].orEmpty()
            }
            else -> session(source).first()?.loggedIn.toString()
        }
        return credentialDigest(credential)
    }

    internal fun sessionGenerationKeyFor(source: MusicSource) = when (source) {
        MusicSource.QQ -> Keys.QQ_SESSION_GENERATION
        MusicSource.KUGOU -> Keys.KUGOU_SESSION_GENERATION
        else -> null
    }

    internal fun sessionGeneration(prefs: Preferences, source: MusicSource): String =
        resolveStableSessionGeneration(
            encryptedCredential = prefs[keyFor(source)],
            persistedGeneration = sessionGenerationKeyFor(source)?.let { prefs[it] },
            digest = ::credentialDigest,
        )

    internal fun credentialDigest(credential: String): String = MessageDigest.getInstance("SHA-256")
        .digest(credential.toByteArray()).joinToString("") { "%02x".format(it) }

    internal fun retireMetadataSource(source: MusicSource) = synchronized(metadataGuard) {
        metadataEpochs.update { it + (source to ((it[source] ?: 0L) + 1L)) }
        metadataOwners.remove(source)
        if (source == MusicSource.QISHUI) {
            qishuiCollectionState.value = QishuiLibraryCollectionState()
            qishuiCollectionReads.invalidate { it.source == source }
        }
        playlistCache.update { it - source }
        playlistCacheLoadedAt.update { it - source }
        restoredCatalogAccounts.remove(source)
        playlistSongsCache.update { cached -> cached.filterKeys { !it.startsWith("${source.name}:") } }
        catalogRefresh.update { it - source }
        songRefresh.update { states -> states.filterKeys { !it.startsWith("${source.name}:") } }
        catalogReads.invalidate { it.source == source }
        songReads.invalidate { it.owner.source == source }
    }

    internal suspend fun metadataOwner(source: MusicSource): MetadataOwner = if (source == MusicSource.QISHUI) {
        qishuiLoginLock.withLock { readMetadataOwner(source) }
    } else readMetadataOwner(source)

    internal suspend fun readMetadataOwner(source: MusicSource): MetadataOwner {
        val accountId = session(source).first()?.userId.orEmpty()
        val hash = metadataCredentialHash(source)
        val owner = synchronized(metadataGuard) {
            if ((metadataCredentialChanges[source] ?: 0) > 0) throw CancellationException("Account changing")
            val previous = metadataOwners[source]
            if (previous == null || previous.accountId != accountId || previous.credentialHash != hash) {
                retireMetadataSource(source)
                MetadataOwner(source, accountId, metadataEpochs.value[source] ?: 0L, hash)
                    .also { metadataOwners[source] = it }
            } else previous
        }
        requireMetadataOwner(owner)
        return owner
    }

    internal suspend fun metadataOwnerIsCurrent(owner: MetadataOwner): Boolean =
        synchronized(metadataGuard) { (metadataCredentialChanges[owner.source] ?: 0) == 0 } &&
            metadataEpochs.value[owner.source] == owner.epoch &&
            session(owner.source).first()?.userId.orEmpty() == owner.accountId &&
            metadataCredentialHash(owner.source) == owner.credentialHash

    internal suspend fun requireMetadataOwner(owner: MetadataOwner) {
        currentCoroutineContext().ensureActive()
        if (!metadataOwnerIsCurrent(owner)) throw CancellationException("Account changed")
    }

    internal fun publishCatalogRefresh(owner: MetadataOwner, state: MetadataRefreshState) = synchronized(metadataGuard) {
        if (metadataOwners[owner.source] == owner) catalogRefresh.update { it + (owner.source to ScopedRefresh(owner, state)) }
    }

    internal fun commitMetadata(owner: MetadataOwner, replace: () -> Unit, currentRevision: () -> Boolean = { true }): Boolean =
        synchronized(metadataGuard) {
            if ((metadataCredentialChanges[owner.source] ?: 0) > 0 ||
                metadataOwners[owner.source] != owner || !currentRevision()) false
            else {
                replace()
                true
            }
        }

    internal suspend fun <T> withMetadataCredentialChange(source: MusicSource, change: suspend () -> T): T {
        if (source != MusicSource.QISHUI) return changeMetadataCredential(source, change)
        return qishuiLoginLock.withLock {
            favoriteStateLock.withLock {
                favoriteStates[source]?.bind("")
                favoriteRestored.remove(source)
                favoriteKnowledge.update { it - source }
                likedKeys.update { replaceSourceLikedKeys(it, source, emptySet()) }
                favoriteCheckedAt.removeAll { it.startsWith("${source.name}:") }
            }
            changeMetadataCredential(source, change)
        }
    }

    internal suspend fun <T> changeMetadataCredential(source: MusicSource, change: suspend () -> T): T {
        synchronized(metadataGuard) {
            metadataCredentialChanges[source] = (metadataCredentialChanges[source] ?: 0) + 1
            retireMetadataSource(source)
        }
        try {
            if (source == MusicSource.QQ || source == MusicSource.KUGOU || source == MusicSource.BODIAN) favoriteStateLock.withLock {
                favoriteStates[source]?.bind("")
                favoriteRestored.remove(source)
                favoriteCheckedAt.removeAll { it.startsWith("${source.name}:") }
                favoriteKnowledge.update { it - source }
                likedKeys.update { replaceSourceLikedKeys(it, source, emptySet()) }
            }
            return change()
        } finally {
            synchronized(metadataGuard) {
                retireMetadataSource(source)
                val remaining = (metadataCredentialChanges[source] ?: 1) - 1
                if (remaining == 0) metadataCredentialChanges.remove(source) else metadataCredentialChanges[source] = remaining
            }
        }
    }

    internal fun publishSongRefresh(owner: MetadataOwner, playlistId: String, state: MetadataRefreshState) {
        val key = "${owner.source.name}:$playlistId"
        songRefresh.update { current ->
            if (metadataEpochs.value[owner.source] != owner.epoch) return@update current
            val next = LinkedHashMap(current)
            next.remove(key)
            next[key] = ScopedRefresh(owner, state)
            while (next.size > 24) next.remove(next.keys.first())
            next
        }
    }

    internal fun retainedCatalog(owner: MetadataOwner): MetadataSnapshot<List<PlatformPlaylist>>? = synchronized(metadataGuard) {
        MetadataSnapshot(playlistCache.value[owner.source].orEmpty(), playlistCacheLoadedAt.value[owner.source] ?: 0L)
            .takeIf { metadataEpochs.value[owner.source] == owner.epoch && it.isRetained() }
    }

    internal fun retainedSongs(owner: MetadataOwner, playlistId: String): CachedPlatformSongs? =
        playlistSongsCache.get("${owner.source.name}:$playlistId")?.takeIf {
            it.accountId == owner.accountId && metadataEpochs.value[owner.source] == owner.epoch &&
                MetadataSnapshot(it.value, it.loadedAt).isRetained()
        }

    internal fun currentDailyWindowDate(now: LocalDateTime = LocalDateTime.now()): LocalDate =
        DailyRecommendationRefresh.currentWindowDate(now)

    internal fun dailyCacheKey(source: MusicSource): Preferences.Key<String>? = when (source) {
        MusicSource.QQ -> Keys.QQ_DAILY_SONGS
        MusicSource.KUGOU -> Keys.KUGOU_DAILY_SONGS
        MusicSource.QISHUI -> Keys.QISHUI_DAILY_SONGS
        MusicSource.BODIAN -> Keys.BODIAN_DAILY_SONGS
        else -> null
    }

    internal suspend fun readDailySongsFromDisk(source: MusicSource, accountId: String, window: LocalDate): CachedPlatformDailyPayload? = withContext(Dispatchers.IO) { runCatching {
        val key = dailyCacheKey(source) ?: return@runCatching null
        context.platformAccountStore.data
            .first()[key]
            ?.let { json.decodeFromString<CachedPlatformDailyPayload>(it) }
            ?.takeIf { it.canRestore(source, accountId, window) }
    }.getOrElse { if (it is CancellationException) throw it else null } }

    internal suspend fun writeDailySongsToDisk(source: MusicSource, payload: CachedPlatformDailyPayload) {
        val key = dailyCacheKey(source) ?: return
        if (session(source).first()?.userId != payload.accountId) return
        context.platformAccountStore.edit { prefs ->
            val latest = dailySongsCache.value[source]
            if (latest?.accountId == payload.accountId && latest.loadedAt == payload.loadedAt && latest.songs == payload.songs) {
                prefs[key] = json.encodeToString(payload)
            }
        }
    }

    fun session(source: MusicSource): Flow<PlatformSession?> = when (source) {
        MusicSource.PLUGIN -> pluginApp.activeSource.map { it?.toPlatformSession() }
        MusicSource.SPOTIFY -> spotify.status.map {
            PlatformSession(source, it.loggedIn, it.loggedIn, message = if (it.configured) "" else "缺少 Spotify Client ID")
        }
        MusicSource.QISHUI -> combine(context.platformAccountStore.data, qishuiExpiredGenerations) { prefs, expired ->
            qishuiSession(prefs)?.let { session ->
                if (session.loggedIn && session.credentialGeneration.isNotBlank() && session.credentialGeneration in expired) {
                    session.copy(writeReady = false, sessionExpired = true, message = "汽水音乐登录已过期，请重新扫码登录")
                } else session
            }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN ->
            kotlinx.coroutines.flow.combine(context.platformAccountStore.data, refreshedSessions) { prefs, refreshed ->
                // Daily-cache edits in this DataStore must not decrypt/reparse each account again.
                val encrypted = prefs[keyFor(source)]
                val stableGen = sessionGeneration(prefs, source)
                val base = parsedAccounts.compute(source) { _, previous ->
                    if (previous != null && previous.encrypted == encrypted && previous.sessionGeneration == stableGen) previous
                    else ParsedAccount(encrypted, decryptCookie(prefs, source).takeIf(String::isNotBlank)?.let { cookie ->
                        val session = inspectSession(source, cookie)
                        if (stableGen.isNotBlank() && source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) {
                            session.copy(credentialGeneration = stableGen)
                        } else session
                    }, sessionGeneration = stableGen)
                }?.session
                val merged = refreshed[source]?.takeIf { cached ->
                    base != null && cached.userId == base.userId &&
                        cached.kugouEdition == base.kugouEdition && cached.credentialGeneration == base.credentialGeneration
                } ?: base
                merged?.let { active ->
                    val today = LocalDate.now(SHANGHAI_ZONE).toString()
                    val checkedIn = when {
                        source == MusicSource.KUGOU && active.kugouEdition == KugouClientEdition.CONCEPT && active.userId.isNotBlank() ->
                            "${utilMd5Hex(active.userId)}:$today" in prefs[Keys.KUGOU_BENEFIT_ATTEMPTS].orEmpty()
                        source == MusicSource.BODIAN && active.userId.isNotBlank() ->
                            "${utilMd5Hex(active.userId)}:$today" in prefs[Keys.BODIAN_CHECKIN_DAYS].orEmpty()
                        else -> false
                    }
                    val conceptUpgraded = source == MusicSource.KUGOU &&
                        active.kugouEdition == KugouClientEdition.CONCEPT &&
                        active.userId.isNotBlank() &&
                        "${utilMd5Hex(active.userId)}:$today" in prefs[Keys.KUGOU_CONCEPT_VIP_UPGRADE_DAYS].orEmpty()
                    val upgradedLabel = if (conceptUpgraded && active.vipTier < 2 && active.vipLabel.let { it.isBlank() || it == "畅听VIP" }) {
                        "概念VIP"
                    } else {
                        active.vipLabel
                    }
                    val upgradedTier = if (conceptUpgraded && active.vipTier < 2) 2 else active.vipTier
                    if (active.checkedInToday == checkedIn &&
                        active.conceptUpgradedToday == conceptUpgraded &&
                        active.vipLabel == upgradedLabel &&
                        active.vipTier == upgradedTier
                    ) {
                        active
                    } else {
                        active.copy(
                            checkedInToday = checkedIn,
                            conceptUpgradedToday = conceptUpgraded,
                            vipLabel = upgradedLabel,
                            vipTier = upgradedTier,
                            vipType = if (conceptUpgraded && active.vipType == 0) 1 else active.vipType,
                            vipKnown = active.vipKnown || conceptUpgraded,
                        )
                    }
                }
            }.distinctUntilChanged().flowOn(Dispatchers.IO)
        else -> kotlinx.coroutines.flow.flowOf(null)
    }

    internal fun qishuiSession(prefs: Preferences): PlatformSession? {
        val source = MusicSource.QISHUI
        val encrypted = prefs[Keys.QISHUI]
        val profile = prefs[Keys.QISHUI_PROFILE]
        return parsedAccounts.compute(source) { _, previous ->
            if (previous != null && previous.encrypted == encrypted && previous.encryptedProfile == profile) previous
            else {
                val base = encrypted?.let { credential ->
                    decryptCookie(prefs, source).takeIf(String::isNotBlank)?.let { cookie ->
                        inspectSession(source, cookie).copy(credentialGeneration = credentialDigest(credential))
                    }
                }
                val restored = profile?.takeIf { base?.loggedIn == true }?.let {
                    runCatching { json.decodeFromString<QishuiProfile>(crypto.decrypt(it)).applyTo(base) }.getOrNull()
                }
                ParsedAccount(encrypted, restored ?: base, profile)
            }
        }?.session
    }

    internal fun encryptPlatformSecret(value: String): String = crypto.encrypt(value)
    internal fun decryptPlatformSecretOrEmpty(encrypted: String): String = runCatching { crypto.decrypt(encrypted) }.getOrDefault("")
    internal fun cacheDecryptedCookie(source: MusicSource, encrypted: String, cookie: String) { decryptedCookieCache[source] = encrypted to cookie }

    internal class QishuiAuthenticatedSession(
        val cookie: String,
        val userId: String,
        val credentialGeneration: String,
        val nickname: String,
        val avatarUrl: String,
        val vipType: Int,
        val vipKnown: Boolean,
    ) {
        override fun toString(): String = "QishuiAuthenticatedSession(redacted)"
    }

    internal suspend fun qishuiAuthenticatedSession(
        expectedOwner: String? = null,
        expectedCredentialGeneration: String? = null,
        requireIdentity: Boolean = true,
    ): QishuiAuthenticatedSession? = withContext(Dispatchers.IO) {
        val captured = captureQishuiLogin() ?: return@withContext null
        if (!expectedCredentialGeneration.isNullOrBlank() &&
            captured.session.credentialGeneration != expectedCredentialGeneration
        ) {
            throw CancellationException("汽水账号已切换")
        }
        val verified = if (requireIdentity) identifyQishuiLogin(captured) else captured
        if (!expectedOwner.isNullOrBlank() && verified.session.userId != expectedOwner) {
            throw CancellationException("汽水账号已切换")
        }
        val session = verified.session
        QishuiAuthenticatedSession(
            cookie = verified.cookie,
            userId = session.userId,
            credentialGeneration = session.credentialGeneration,
            nickname = session.nickname,
            avatarUrl = session.avatarUrl,
            vipType = session.vipType,
            vipKnown = session.vipKnown,
        )
    }
    /** A playlist keeps its own plugin account even when another source is selected globally. */
    fun playlistAccountOwner(source: MusicSource, playlistId: String): Flow<String?> {
        if (source != MusicSource.PLUGIN) return session(source).map { it?.userId }.distinctUntilChanged()
        val pluginId = pluginApp.pluginIdForPlaylist(playlistId)
            ?: return kotlinx.coroutines.flow.flowOf(null)
        return combine(musicPlugins.store.plugins, pluginAccountEpochs) { _, _ -> pluginAccountOwner(pluginId) }
            .onStart { musicPlugins.initialize() }
            .distinctUntilChanged()
    }

    fun playlistSession(source: MusicSource, playlistId: String): Flow<PlatformSession?> {
        if (source != MusicSource.PLUGIN) return session(source)
        val pluginId = pluginApp.pluginIdForPlaylist(playlistId)
            ?: return kotlinx.coroutines.flow.flowOf(null)
        return playlistAccountOwner(source, playlistId).map { owner ->
            if (owner == null) null else try {
                pluginApp.source(pluginId).toPlatformSession()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }.distinctUntilChanged()
    }

    internal fun PluginAppSource.toPlatformSession(): PlatformSession = PlatformSession(
        source = MusicSource.PLUGIN,
        loggedIn = !accountId.isNullOrBlank(),
        writeReady = !accountId.isNullOrBlank() && capabilities.any {
            it in setOf("like", "addToPlaylist", "removeFromPlaylist", "createPlaylist", "deletePlaylist", "renamePlaylist")
        },
        userId = accountId.orEmpty(),
        nickname = nickname,
        avatarUrl = avatarUrl,
    )

    internal fun pluginAccountOwner(pluginId: String): String? {
        val plugin = musicPlugins.store.plugins.value.firstOrNull { it.manifest.id == pluginId && it.enabled }
            ?: return null
        return "plugin:$pluginId:${plugin.contentHash}:${musicPlugins.accountScope(pluginId)}:${pluginAccountEpochs.value[pluginId] ?: 0L}"
    }

    fun pluginSongAccountOwner(song: Song): String? = song.pluginId
        ?.takeIf { song.source == MusicSource.PLUGIN }?.let(::pluginAccountOwner)

    suspend fun pluginPlaylistHistoryScope(playlistId: String): String? {
        musicPlugins.initialize()
        val pluginId = pluginApp.pluginIdForPlaylist(playlistId) ?: return null
        if (pluginAccountOwner(pluginId) == null) return null
        val recipeScope = pluginApp.scopeForPlaylist(playlistId) ?: return null
        if (musicPlugins.accountScope(pluginId) != recipeScope) return null
        return "plugin:$pluginId:$recipeScope"
    }

    internal suspend fun invalidatePluginPlaylists(pluginId: String, notify: Boolean) {
        synchronized(metadataGuard) {
            pluginCatalogStamps.remove(pluginId)
            pluginContentRevisions.computeIfAbsent(pluginId) { AtomicLong() }.incrementAndGet()
        }
        val known = (playlistCache.value[MusicSource.PLUGIN].orEmpty() +
            playlistSongsCache.value.values.map { it.value.first })
            .filter { it.source == MusicSource.PLUGIN && it.platformData["pluginId"] == pluginId }
            .distinctBy(PlatformPlaylist::id)
        known.forEach { invalidatePlaylistSongs(MusicSource.PLUGIN, it.id) }
        pluginPlaylistOwners.entries.removeAll { (id, _) -> pluginApp.pluginIdForPlaylist(id) == pluginId }
        playlistCache.update { all -> all + (MusicSource.PLUGIN to all[MusicSource.PLUGIN].orEmpty()
            .filterNot { it.platformData["pluginId"] == pluginId }) }
        if (notify) pluginPlaylistObservers.keys.filter { pluginApp.pluginIdForPlaylist(it) == pluginId }.forEach {
            _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.PLUGIN, it))
        }
    }

    suspend fun playlistMetadata(
        source: MusicSource,
        playlistId: String,
        forceRefresh: Boolean = false,
    ): PlatformPlaylist {
        if (source == MusicSource.QISHUI) return qishuiPlaylistMetadata(playlistId, forceRefresh)
        if (source != MusicSource.PLUGIN) {
            val owner = metadataOwner(source)
            val metadata = (if (forceRefresh) null else cachedPlaylist(source, playlistId))
                ?: loadPlaylists(source, forceRefresh).findPlatformPlaylist(source, playlistId)
                ?: error("未找到该${source.displayName}歌单")
            requireMetadataOwner(owner)
            return metadata
        }
        musicPlugins.initialize()
        if (!forceRefresh) cachedPlaylist(source, playlistId)?.let { return it }
        val pluginId = pluginApp.pluginIdForPlaylist(playlistId) ?: error("插件歌单来源无效")
        val owner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
        val metadata = pluginApp.playlistMetadata(playlistId, force = forceRefresh)
        check(pluginAccountOwner(pluginId) == owner) { "插件账号已切换，请刷新后重试" }
        pluginPlaylistOwners[playlistId] = owner
        playlistCache.update { all -> all + (source to (all[source].orEmpty().filterNot { it.id == playlistId } + metadata)) }
        return metadata
    }
    /** 重新读取账号公开资料与会员状态；失败时保留可用的本地登录资料。 */
    suspend fun refreshSession(source: MusicSource): PlatformSession? = withContext(Dispatchers.IO) {
        sessionRefreshLanes.withLock(source) {
            if (source == MusicSource.QISHUI) {
                val login = captureQishuiLogin() ?: return@withLock null
                return@withLock try {
                    val identified = identifyQishuiLogin(login, force = true).session
                    if (login.session.credentialGeneration.isNotBlank()) {
                        qishuiExpiredGenerations.update { it - login.session.credentialGeneration }
                    }
                    identified.copy(sessionExpired = false)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val current = requireQishuiLogin(login)
                    reportQishuiProfileFailure(login, error)
                    if (isQishuiAuthExpiredError(error) && login.session.credentialGeneration.isNotBlank()) {
                        qishuiExpiredGenerations.update { it + login.session.credentialGeneration }
                        current.copy(writeReady = false, sessionExpired = true, message = "汽水音乐登录已过期，请重新扫码登录")
                    } else {
                        current
                    }
                }
            }
            if (source !in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) return@withLock null
            val prefs = context.platformAccountStore.data.first()
            val encrypted = prefs[keyFor(source)]
            val cookie = decryptCookie(prefs, source)
            if (cookie.isBlank()) {
                refreshedSessions.update { it - source }
                return@withLock null
            }
            val parsed = inspectSession(source, cookie)
            val initialGen = sessionGeneration(prefs, source)
            val base = if (initialGen.isNotBlank() && source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) {
                parsed.copy(credentialGeneration = initialGen)
            } else parsed
            val refreshed = try {
                when (source) {
                    MusicSource.QQ -> refreshQqSession(base, cookie)
                    MusicSource.KUGOU -> refreshKugouSession(base, cookie)
                    MusicSource.BODIAN -> refreshBodianSession(base, cookie)
                    else -> base
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: BodianApiException) {
                if (error.signedOut) {
                    base.copy(
                        loggedIn = true,
                        writeReady = false,
                        sessionExpired = true,
                        message = "波点音乐登录已过期，请重新扫码登录",
                    )
                } else base
            } catch (_: Exception) { base }
            val latestPrefs = context.platformAccountStore.data.first()
            val latestEncrypted = latestPrefs[keyFor(source)]
            if (latestEncrypted == null) return@withLock null
            val latestGen = sessionGeneration(latestPrefs, source)
            val stillCurrentAccount = latestEncrypted == encrypted ||
                (refreshed.credentialGeneration.isNotBlank() && refreshed.credentialGeneration == latestGen)
            if (!stillCurrentAccount) return@withLock session(source).first()
            refreshedSessions.update { it + (source to refreshed) }
            if (source == MusicSource.KUGOU && !refreshed.sessionExpired && refreshed.kugouEdition == KugouClientEdition.CONCEPT) {
                verificationScope.launch { maintainKugouConceptBenefit() }
            } else if (source == MusicSource.BODIAN && refreshed.loggedIn && !refreshed.sessionExpired) {
                verificationScope.launch { maintainBodianDailyCheckIn() }
            }
            refreshed
        }
    }

    suspend fun saveWebCookies(source: MusicSource, cookieFragments: List<String>): PlatformSession {
        require(source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI)) { "该音源不使用网页 Cookie 登录" }
        val cookie = normalizeCookies(cookieFragments)
        return persistPlatformCookie(source, cookie)
    }

    internal suspend fun saveVerifiedQishuiQrCookies(raw: String, stillCurrent: () -> Boolean): PlatformSession {
        val cookie = normalizeCookies(listOf(raw))
        val result = qishuiGet("/luna/pc/me", mapOf("aid" to "386088"), cookie)
        parseQishuiProfile(result, "pending")
        currentCoroutineContext().ensureActive()
        check(stillCurrent()) { "汽水二维码已失效，请刷新" }
        return persistPlatformCookie(MusicSource.QISHUI, cookie)
    }

    internal suspend fun saveKugouQrCookies(edition: KugouClientEdition, credentials: String): PlatformSession {
        val cookie = normalizeCookies(listOf(credentials, "${KugouClientEdition.CookieKey}=${edition.storedValue}"))
        return persistPlatformCookie(MusicSource.KUGOU, cookie).also {
            if (edition == KugouClientEdition.CONCEPT) verificationScope.launch {
                maintainKugouConceptBenefit()
            }
        }
    }

    internal suspend fun saveBodianQrSession(auth: BodianAuth): PlatformSession {
        require(auth.isValid) { "波点音乐登录票据不完整" }
        val cookie = bodianSessionCookie(auth)
        return persistPlatformCookie(MusicSource.BODIAN, cookie).also {
            verificationScope.launch {
                refreshSession(MusicSource.BODIAN)
                maintainBodianDailyCheckIn()
            }
        }
    }

    fun savedKugouEditions(): Flow<Set<KugouClientEdition>> = context.platformAccountStore.data.map { prefs ->
        KugouClientEdition.entries.filterTo(linkedSetOf()) { !prefs[kugouEditionKey(it)].isNullOrBlank() }.toSet()
    }.distinctUntilChanged()

    internal suspend fun useSavedKugouEdition(edition: KugouClientEdition): PlatformSession {
        val key = kugouEditionKey(edition)
        val encrypted = context.platformAccountStore.data.first()[key]
        check(!encrypted.isNullOrBlank()) { "请先扫码登录${edition.displayName}" }
        val decrypted = try {
            crypto.decrypt(encrypted)
        } catch (_: Exception) {
            context.platformAccountStore.edit { it.remove(key) }
            throw IllegalStateException("本地保存的${edition.displayName}登录信息已失效，请重新扫码登录")
        }
        return saveKugouQrCookies(edition, decrypted)
    }

    internal suspend fun persistPlatformCookie(source: MusicSource, cookie: String): PlatformSession {
        val session = inspectSession(source, cookie)
        check(session.loggedIn) { session.message.ifBlank { "${source.displayName}登录票据不完整" } }
        return withMetadataCredentialChange(source) {
            if (source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) refreshedSessions.update { it - source }
            if (source == MusicSource.QQ) {
                qqKeyKnownExpiredDigests.clear()
                qqKeyRefreshCooldownUntilMs.clear()
            } else if (source == MusicSource.KUGOU) {
                kugouTokenKnownExpiredDigests.clear()
                kugouTokenRefreshCooldownUntilMs.clear()
            } else if (source == MusicSource.QISHUI) {
                qishuiExpiredGenerations.value = emptySet()
            }
            val encrypted = crypto.encrypt(cookie)
            val loginGeneration = credentialDigest(encrypted)
            context.platformAccountStore.edit { prefs ->
                if (source == MusicSource.KUGOU) {
                    val previous = decryptCookie(prefs, source)
                    val previousEdition = KugouClientEdition.fromCookie(previous)
                    if (previous.isNotBlank() && prefs[kugouEditionKey(previousEdition)] == null) {
                        prefs[Keys.KUGOU]?.let { prefs[kugouEditionKey(previousEdition)] = it }
                    }
                    session.kugouEdition?.let { prefs[kugouEditionKey(it)] = encrypted }
                }
                if (source == MusicSource.QISHUI) {
                    prefs.remove(Keys.QISHUI_PROFILE)
                    prefs.remove(Keys.QISHUI_DAILY_SONGS)
                }
                prefs[keyFor(source)] = encrypted
                sessionGenerationKeyFor(source)?.let { prefs[it] = loginGeneration }
            }
            dailyPreviewState(source).bind(session.userId)
            dailySongsCache.update { caches -> caches.filter { (provider, value) -> provider != source || value.accountId == session.userId } }
            if (source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) restoreLiked(source)
            if (source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) {
                session.copy(credentialGeneration = loginGeneration)
            } else session
        }
    }

    internal suspend fun maintainKugouConceptBenefit() {
        try {
            claimKugouConceptBenefitIfDue()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("KugouAccount", "Daily benefit check failed (${failure.javaClass.simpleName})")
        }
    }

    internal suspend fun maintainBodianDailyCheckIn() {
        try {
            claimBodianDailyCheckInIfDue()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("BodianAccount", "Daily check-in failed (${failure.javaClass.simpleName})")
        }
    }
    /** 仅供同进程的平台搜索/播放适配器使用；返回值不得写入日志。 */
    suspend fun cookieOrNull(source: MusicSource): String? {
        if (source !in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) return null
        val cookie = decryptCookie(context.platformAccountStore.data.first(), source).takeIf(String::isNotBlank)
            ?: return null
        return if (source == MusicSource.KUGOU) kugouSessionCookie(cookie) else cookie
    }

    suspend fun logout(source: MusicSource): Unit = withMetadataCredentialChange(source) {
        val accountId = session(source).first()?.userId.orEmpty()
        dailyPreviewState(source).clear()
        if (source == MusicSource.SPOTIFY) spotify.logout()
        else {
            context.platformAccountStore.edit { prefs ->
                prefs.remove(keyFor(source))
                sessionGenerationKeyFor(source)?.let(prefs::remove)
                if (source == MusicSource.QISHUI) prefs.remove(Keys.QISHUI_PROFILE)
                if (source == MusicSource.KUGOU) {
                    prefs.remove(Keys.KUGOU_STANDARD)
                    prefs.remove(Keys.KUGOU_CONCEPT)
                }
            }
            if (source == MusicSource.QISHUI) qishuiPassport.clearSessionCookies()
        }
        dailyCacheKey(source)?.let { key ->
            context.platformAccountStore.edit { it.remove(key) }
        }
        decryptedCookieCache.remove(source)
        refreshedSessions.value = refreshedSessions.value - source
        playlistCache.update { it - source }
        playlistCacheLoadedAt.update { it - source }
        playlistSongsCache.update { cached ->
            cached.filterKeys { !it.startsWith("${source.name}:") }
        }
        dailySongsCache.update { it - source }
        dailyPreviewState(source).clear()
        favoriteStateLock.withLock {
            favoriteStates[source]?.bind("")
            favoriteRestored.remove(source)
            favoriteKnowledge.update { it - source }
            likedKeys.update { current -> replaceSourceLikedKeys(current, source, emptySet()) }
            favoriteCheckedAt.removeAll { it.startsWith("${source.name}:") }
            favoriteSnapshotStore.remove(source, accountId)
        }
        restoredCatalogAccounts.remove(source)
        playlistCatalogDiskCache.remove(source, accountId)
        if (source == MusicSource.QISHUI) qishuiCollectionFiles.remove(source.name, accountId, "mixed")
    }

    /** Local restore only. No per-song API or cloud catalogue request belongs on this path. */
    suspend fun restoreLiked(source: MusicSource) = withContext(Dispatchers.IO) {
        if (source == MusicSource.QISHUI) {
            val login = captureQishuiLogin() ?: return@withContext
            if (login.session.userId.isNotBlank()) withQishuiFavorites(login) { }
            return@withContext
        }
        if (source !in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) return@withContext
        favoriteStateLock.withLock {
            val accountId = session(source).first()?.takeIf { it.loggedIn }?.userId.orEmpty()
            val state = favoriteStates.getOrPut(source) { FavoriteStateLedger() }
            if (state.bind(accountId)) {
                favoriteRestored.remove(source)
                favoriteCheckedAt.removeAll { it.startsWith("${source.name}:") }
                publishFavoriteState(source, state)
            }
            if (source !in favoriteRestored && accountId.isNotBlank()) {
                state.restore(favoriteSnapshotStore.read(source, accountId))
                favoriteRestored.add(source)
            }
            val latestAccount = session(source).first()?.takeIf { it.loggedIn }?.userId.orEmpty()
            if (latestAccount != accountId) {
                state.bind(latestAccount)
                favoriteRestored.remove(source)
                favoriteCheckedAt.removeAll { it.startsWith("${source.name}:") }
            }
            publishFavoriteState(source, state)
        }
    }

    fun cachedLiked(song: Song): Boolean? {
        if (song.source != MusicSource.PLUGIN) return favoriteKnowledge.value[song.source]?.snapshot?.lookup(song.favoriteIdentityKey())
        val pluginId = song.pluginId ?: return null
        val account = pluginAccountOwner(pluginId) ?: return null
        if (pluginFavoriteOwners[pluginId] != account) return null
        return pluginFavoriteChanges[song.stableKey]?.takeIf { it.owner == account }?.liked
            ?: true.takeIf { song.stableKey in likedKeys.value }
    }

    internal fun publishFavoriteState(source: MusicSource, state: FavoriteStateLedger) {
        likedKeys.update { current -> replaceSourceLikedKeys(current, source, state.likedKeys()) }
        val owner = state.token().accountId
        favoriteKnowledge.update { current ->
            val existing = current[source]?.takeIf { it.accountId == owner }
            current + (source to (existing?.copy(snapshot = state.confirmed) ?: AccountFavoriteSnapshot(owner, state.confirmed)))
        }
    }

    internal suspend fun persistFavoriteState(source: MusicSource, state: FavoriteStateLedger) {
        val account = state.token().accountId
        state.confirmed?.let { favoriteSnapshotStore.write(source, account, it) }
    }

    internal suspend fun <T> withFavoriteRead(
        source: MusicSource,
        read: suspend (FavoriteStateLedger.ReadLease?) -> T,
    ): T {
        val lease = favoriteStateLock.withLock { favoriteStates[source]?.beginRead() }
        try {
            return read(lease)
        } finally {
            if (lease != null) withContext(NonCancellable) {
                favoriteStateLock.withLock { favoriteStates[source]?.endRead(lease) }
            }
        }
    }

    /** Restores the adjacent page's metadata without starting hidden-page network work. */
    suspend fun restoreCachedPlaylists(source: MusicSource) = withContext(Dispatchers.IO) {
        if (source !in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) return@withContext
        val owner = metadataOwner(source)
        if (owner.accountId.isBlank()) return@withContext
        playlistLoadLocks.computeIfAbsent(source) { Mutex() }.withLock {
            requireMetadataOwner(owner)
            if (restoredCatalogAccounts[source] == owner.accountId) return@withLock
            val disk = playlistCatalogDiskCache.readPlatformSnapshot(source, owner.accountId)?.takeIf { snapshot ->
                source != MusicSource.QISHUI || snapshot.value.all {
                    it.source == source && validQishuiId(it.id) && it.name.isNotBlank() && it.trackCount >= -1 &&
                        it.platformData[QISHUI_DIRECTORY_OWNER]?.let { id -> id == owner.accountId } != false
                }
            }
            requireMetadataOwner(owner)
            synchronized(metadataGuard) {
                if (metadataOwners[source] != owner) throw CancellationException("Account changed")
                restoredCatalogAccounts[source] = owner.accountId
                if (disk == null) return@withLock
                val rows = if (source == MusicSource.QISHUI) disk.value.map {
                    it.bindQishuiDirectory(owner.credentialHash, owner.accountId).unconfirmedDirectoryHeart()
                } else disk.value
                playlistCache.update { it + (source to rows) }
                playlistCacheLoadedAt.update { it + (source to disk.updatedAtMs) }
                publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = disk.updatedAtMs, isCached = true))
            }
        }
    }

    /** Returns the signed-in account's QQ 每日30首, Kugou 每日推荐, or Qishui 每日推荐 in service order. */
    suspend fun loadDailySongs(
        source: MusicSource,
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = true,
    ): List<Song> = withContext(Dispatchers.IO) {
        if (source == MusicSource.QQ) return@withContext loadAccountQqDaily(forceRefresh, allowStaleOnFailure)
        require(source == MusicSource.KUGOU || source == MusicSource.QISHUI || source == MusicSource.BODIAN) { "${source.displayName}不支持账号日推" }
        val qishuiLogin = if (source == MusicSource.QISHUI) {
            captureQishuiLogin()?.let { identifyQishuiLogin(it) }
        } else null
        val accountId = if (source == MusicSource.QISHUI) {
            qishuiLogin?.session?.userId.orEmpty()
        } else {
            session(source).first()?.takeIf { it.loggedIn }?.userId.orEmpty()
        }
        val preview = dailyPreviewState(source)
        if (accountId.isBlank()) {
            preview.clear()
            dailySongsCache.update { it - source }
            return@withContext emptyList()
        }
        val token = preview.bind(accountId)
        val targetWindow = currentDailyWindowDate()
        val requestedAt = System.currentTimeMillis()
        val targetWindowKey = targetWindow.toString()
        fun freshCache(): CachedDailySongs? = dailySongsCache.value[source]?.takeIf {
            it.accountId == accountId && it.date == targetWindow && !forceRefresh
        }

        fun publish(cache: CachedDailySongs) = preview.publish(token, cache.date, cache.songs, qualityReady = true)
        freshCache()?.let { publish(it); return@withContext it.songs }
        dailySongLoadLocks.getOrPut(source) { Mutex() }.withLock {
            if (!preview.isCurrent(token) || session(source).first()?.userId != accountId) return@withLock emptyList()
            dailySongsCache.update { all -> all.filter { (provider, value) -> provider != source || value.accountId == accountId } }
            freshCache()?.let { publish(it); return@withLock it.songs }
            var staleFallback: List<Song>? = null
            if (!forceRefresh) {
                if (dailySongsCache.value[source] == null) {
                    readDailySongsFromDisk(source, accountId, targetWindow)?.let { disk ->
                        val windowDate = parseWindowDate(disk.windowDate) ?: return@let
                        staleFallback = disk.songs
                        dailySongsCache.update {
                            it + (source to CachedDailySongs(
                                windowDate,
                                disk.loadedAt,
                                disk.songs,
                                accountId,
                            ))
                        }
                    }
                }
                dailySongsCache.value[source]?.let(::publish)
                dailySongsCache.value[source]?.takeIf { it.date == targetWindow }?.songs?.let { return@withLock it }
                staleFallback = staleFallback ?: dailySongsCache.value[source]?.songs?.takeIf { it.isNotEmpty() }
            }
            if (forceRefresh) {
                dailySongsCache.value[source]?.takeIf { it.date == targetWindow && it.loadedAt >= requestedAt }
                    ?.songs?.let { return@withLock it }
            }

            val songs = runCatching {
                when (source) {
                    MusicSource.QISHUI -> loadQishuiDailySongs(requireNotNull(qishuiLogin))
                    MusicSource.BODIAN -> loadBodianDailySongs()
                    else -> loadKugouDailySongs()
                }
            }.getOrElse { throwable ->
                if (throwable is CancellationException) throw throwable
                if (!preview.isCurrent(token) || session(source).first()?.userId != accountId) return@withLock emptyList()
                if (!allowStaleOnFailure) throw throwable
                readDailySongsFromDisk(source, accountId, targetWindow)?.takeIf { it.windowDate == targetWindowKey }?.let { payload ->
                    dailySongsCache.update {
                        it + (source to CachedDailySongs(targetWindow, payload.loadedAt, payload.songs, accountId))
                    }
                    preview.publish(token, targetWindow, payload.songs, qualityReady = true)
                    return@withLock payload.songs
                }
                staleFallback?.takeIf { it.isNotEmpty() }?.let { return@withLock it }
                throw throwable
            }

            currentCoroutineContext().ensureActive()
            if (!preview.isCurrent(token) || session(source).first()?.userId != accountId) return@withLock emptyList()
            val cache = CachedDailySongs(
                date = targetWindow,
                loadedAt = System.currentTimeMillis(),
                songs = songs.map(::sanitizePlatformDailySong),
                accountId = accountId,
            )
            dailySongsCache.update { it + (source to cache) }
            publish(cache)
            writeDailySongsToDisk(source, CachedPlatformDailyPayload(targetWindowKey, cache.loadedAt, cache.songs, accountId))
            songs
        }
    }

    suspend fun toggleFavoriteFromUi(
        song: Song,
        expectedOwner: String? = null,
        expectedCredentialGeneration: String? = null,
        displayedLiked: Boolean? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (song.source == MusicSource.QISHUI) {
            return@withContext qishuiFavorite(song, QishuiFavoriteAction.TOGGLE, expectedOwner, expectedCredentialGeneration,
                displayedLiked.takeIf { !expectedCredentialGeneration.isNullOrBlank() && !expectedOwner.isNullOrBlank() })
        }
        if (song.source == MusicSource.QQ) return@withContext mutateQqTrack(null, song, desired = null,
            expectedOwner = expectedOwner, expectedCredentialGeneration = expectedCredentialGeneration)
        if (!expectedCredentialGeneration.isNullOrBlank()) check(metadataCredentialHash(song.source) == expectedCredentialGeneration) {
            "音乐账号已切换，请重试"
        }
        restoreLiked(song.source)
        val liked = cachedLiked(song) ?: refreshLiked(song)
        toggleLiked(song, liked, expectedOwner, expectedCredentialGeneration)
    }

    suspend fun toggleLiked(
        song: Song, currentlyLiked: Boolean, expectedOwner: String? = null, expectedCredentialGeneration: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (song.source == MusicSource.QISHUI) {
            val action = if (currentlyLiked) QishuiFavoriteAction.UNLIKE else QishuiFavoriteAction.LIKE
            return@withContext qishuiFavorite(song, action, expectedOwner, expectedCredentialGeneration)
        }
        if (song.source == MusicSource.PLUGIN) return@withContext togglePluginLiked(song, currentlyLiked, expectedOwner)
        if (song.source == MusicSource.QQ) return@withContext mutateQqTrack(null, song, !currentlyLiked, expectedOwner, expectedCredentialGeneration)
        val target = !currentlyLiked
        val key = song.platformKey()
        restoreLiked(song.source)
        val requestedMetadataOwner = metadataOwner(song.source)
        check(expectedCredentialGeneration.isNullOrBlank() || requestedMetadataOwner.credentialHash == expectedCredentialGeneration) {
            "音乐账号已切换，请重试"
        }
        val requestedAccount = session(song.source).first()?.userId
        check(expectedOwner == null || (expectedOwner.isNotBlank() && requestedAccount == expectedOwner)) {
            "音乐账号已切换，请重试"
        }
        check(expectedOwner == null || song.source == MusicSource.QQ || song.source == MusicSource.KUGOU || song.source == MusicSource.BODIAN) {
            "该来源暂不支持账号隔离的批量写入"
        }
        val requestedState = favoriteStateLock.withLock { favoriteStates[song.source]?.token() }
        favoriteWriteLanes.withLock<Unit>(key) {
            var mutation: FavoriteStateLedger.Mutation? = null
            var legacyMutationStarted = false
            try {
                check(session(song.source).first()?.userId == requestedAccount) { "音乐账号已切换，请重试" }
                val wasKnownLiked = cachedLiked(song)
                val boundCookie = if (song.source == MusicSource.QQ || song.source == MusicSource.KUGOU || song.source == MusicSource.BODIAN) {
                    requireCookie(song.source, expectedOwner).also {
                        check(inspectSession(song.source, it).userId == requestedAccount) { "音乐账号已切换，请重试" }
                    }
                } else null
                // Start the optimistic change in the same ordered lane as its official write.
                val change = favoriteStateLock.withLock {
                    check(requestedState == null || favoriteStates[song.source]?.isCurrent(requestedState) == true) {
                        "音乐账号已切换，请重试"
                    }
                    favoriteStates[song.source]?.takeIf { it.token().accountId.isNotBlank() }?.let { state ->
                        state.beginMutation(key, target).also { publishFavoriteState(song.source, state) }
                    }
                }
                mutation = change
                if (change == null) {
                    legacyMutationStarted = true
                    likedKeys.update { if (target) it + key else it - key }
                }
                when (song.source) {
                    MusicSource.SPOTIFY -> spotify.setLiked(song, target)
                    MusicSource.KUGOU -> kugouSetLiked(song, target, checkNotNull(boundCookie))
                    MusicSource.BODIAN -> bodianSetLiked(song, target, checkNotNull(boundCookie))
                    else -> error("${song.source.displayName}不属于平台账号写入")
                }
                var confirmedForAccount = change == null
                if (change != null) withContext(NonCancellable) {
                    favoriteStateLock.withLock {
                        val state = favoriteStates.getValue(song.source)
                        if (session(song.source).first()?.userId == change.read.accountId &&
                            state.finishMutation(change, true, System.currentTimeMillis())) {
                            confirmedForAccount = true
                            favoriteCheckedAt.mark(key)
                            publishFavoriteState(song.source, state)
                            persistFavoriteState(song.source, state)
                        }
                    }
                }
                if (confirmedForAccount && session(song.source).first()?.userId == requestedAccount &&
                    (!target || wasKnownLiked != true)) {
                    dailyHearts.recordConfirmed(song.source.name, requestedAccount.orEmpty(), key, target)
                }
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    val change = mutation
                    if (change != null) favoriteStateLock.withLock {
                        val state = favoriteStates.getValue(song.source)
                        if (session(song.source).first()?.userId == change.read.accountId &&
                            state.finishMutation(change, false, System.currentTimeMillis())) {
                            publishFavoriteState(song.source, state)
                        }
                    } else if (legacyMutationStarted && session(song.source).first()?.userId == requestedAccount) {
                        likedKeys.update { if (currentlyLiked) it + key else it - key }
                    }
                }
                throw error
            }
        }

        if (!metadataOwnerIsCurrent(requestedMetadataOwner) || session(song.source).first()?.userId != requestedAccount) return@withContext target

        val favorite = when (song.source) {
            MusicSource.KUGOU -> cachedPlaylists(MusicSource.KUGOU).firstOrNull(PlatformPlaylist::favorite)
                ?: loadPlaylists(MusicSource.KUGOU).firstOrNull(PlatformPlaylist::favorite)
            MusicSource.BODIAN -> cachedPlaylists(MusicSource.BODIAN).firstOrNull(PlatformPlaylist::favorite)
                ?: loadPlaylists(MusicSource.BODIAN).firstOrNull(PlatformPlaylist::favorite)
            else -> null
        }
        favorite?.let { playlist ->
            updateCachedPlaylistSongs(playlist, requestedAccount.orEmpty(), requestedMetadataOwner) { current ->
                if (target) {
                    if (current.any { it.matchesPlatformTrack(song) }) current else listOf(song) + current
                } else current.filterNot { it.matchesPlatformTrack(song) }
            }
            _playlistMutations.emit(PlatformPlaylistMutation(song.source, playlist.id))
        }

        // Confirmation remains asynchronous: it can diagnose eventual-consistency failures without
        // keeping the heart button blocked for several full Kugou cloud-list scans.
        if (song.source == MusicSource.KUGOU) {
            verificationScope.launch {
                delay(900)
                val confirmed = runCatching { isLikedOnCloud(song) }.getOrNull()
                if (confirmed != null && confirmed != target) {
                    Log.w("PlatformCloudWrite", "${song.source.name} liked verification pending for ${song.stableKey}")
                }
            }
        }
        target
    }

    suspend fun refreshLiked(song: Song): Boolean = withContext(Dispatchers.IO) {
        if (song.source == MusicSource.QISHUI) return@withContext qishuiFavorite(song, QishuiFavoriteAction.READ)
        if (song.source == MusicSource.PLUGIN) return@withContext refreshPluginLiked(song)
        if (song.source == MusicSource.QQ) return@withContext refreshQqLiked(song)
        restoreLiked(song.source)
        val key = song.favoriteIdentityKey()
        favoriteReadLanes.withLock(key) {
            val cached = favoriteStateLock.withLock { cachedLiked(song)?.takeIf { favoriteCheckedAt.isRecent(key) } }
            if (cached != null) return@withLock cached
            val requestedAccount = session(song.source).first()?.userId
            withFavoriteRead(song.source) { read ->
                val liked = isLikedOnCloud(song)
                currentCoroutineContext().ensureActive()
                favoriteStateLock.withLock {
                    if (session(song.source).first()?.userId != requestedAccount) throw CancellationException("Account changed")
                    val state = favoriteStates[song.source]
                    if (state != null && read != null) {
                        if (requestedAccount.orEmpty() != read.accountId || !state.isCurrent(read)) {
                            throw CancellationException("Account changed")
                        }
                        val prevConfirmed = state.confirmed
                        if (requestedAccount == read.accountId &&
                            state.acceptRead(read, key, liked, System.currentTimeMillis())) {
                            favoriteCheckedAt.mark(key)
                            val updatedConfirmed = state.confirmed
                            val stateChanged = prevConfirmed == null ||
                                updatedConfirmed?.complete != prevConfirmed.complete ||
                                updatedConfirmed?.known != prevConfirmed.known
                            publishFavoriteState(song.source, state)
                            if (stateChanged) {
                                persistFavoriteState(song.source, state)
                            }
                        }
                        state.lookup(key) ?: liked
                    } else {
                        likedKeys.update { if (liked) it + key else it - key }
                        liked
                    }
                }
            }
        }
    }
    /** One account-wide read can populate every unknown row without blocking list composition. */
    internal suspend fun prepareQishuiDailyHearts(rows: List<Song>, owner: String, generation: String) {
        val snapshot = favoriteSnapshots.value[MusicSource.QISHUI]
        val firstUnknown = rows.firstOrNull {
            it.source == MusicSource.QISHUI && it.remoteId?.let(::validQishuiId) == true && snapshot?.lookup(it, owner) == null
        } ?: return
        qishuiFavorite(firstUnknown, QishuiFavoriteAction.READ, owner, generation)
    }
    internal suspend fun togglePluginLiked(song: Song, currentlyLiked: Boolean, expectedOwner: String?): Boolean {
        val pluginId = requireNotNull(song.pluginId) { "歌曲缺少插件来源" }
        val trackId = song.remoteId ?: error("歌曲缺少原始编号")
        musicPlugins.initialize()
        val requestedOwner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
        check(expectedOwner == null || expectedOwner == requestedOwner) { "插件账号已切换，请刷新后重试" }
        return favoriteWriteLanes.withLock(song.stableKey) {
            check(pluginAccountOwner(pluginId) == requestedOwner) { "插件账号已切换，请刷新后重试" }
            val owner = musicPlugins.accountScope(pluginId)
            val target = !currentlyLiked
            favoriteStateLock.withLock {
                check(pluginAccountOwner(pluginId) == requestedOwner) { "插件账号已切换，请刷新后重试" }
                bindPluginFavoritesLocked(pluginId, requestedOwner)
            }
            val method = if (song.platformData["pluginKind"] == "episode") "likeEpisode" else "like"
            try {
                musicPlugins.call(pluginId, method, buildJsonObject { put("id", trackId); put("on", target) }, expectedAccountScope = owner)
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    favoriteStateLock.withLock {
                        if (pluginFavoriteOwners[pluginId] == requestedOwner) {
                            pluginFavoriteChanges.remove(song.stableKey)
                            likedKeys.update { it - song.stableKey }
                            _pluginFavoriteRevision.update { it + 1 }
                        }
                    }
                }
                throw error
            }
            favoriteStateLock.withLock {
                check(pluginAccountOwner(pluginId) == requestedOwner) { "插件账号已切换，请刷新后重试" }
                recordPluginLikedLocked(requestedOwner, song, target)
            }
            dailyHearts.recordConfirmed(song.source.name, requestedOwner, song.stableKey, target)
            target
        }
    }

    internal suspend fun refreshPluginLiked(song: Song): Boolean {
        val pluginId = requireNotNull(song.pluginId) { "歌曲缺少插件来源" }
        val trackId = song.remoteId ?: error("歌曲缺少原始编号")
        musicPlugins.initialize()
        return favoriteWriteLanes.withLock(song.stableKey) {
            val requestedOwner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
            val owner = musicPlugins.accountScope(pluginId)
            favoriteStateLock.withLock {
                check(pluginAccountOwner(pluginId) == requestedOwner) { "插件账号已切换，请刷新后重试" }
                bindPluginFavoritesLocked(pluginId, requestedOwner)
            }
            val result = musicPlugins.call(pluginId, "isLiked", buildJsonObject {
                put("ids", buildJsonArray { add(JsonPrimitive(trackId)) })
            }, expectedAccountScope = owner) as? JsonObject ?: error("插件未返回收藏状态")
            val liked = (result[trackId] as? JsonPrimitive)?.booleanOrNull ?: error("插件未返回这首歌的收藏状态")
            favoriteStateLock.withLock {
                check(pluginAccountOwner(pluginId) == requestedOwner) { "插件账号已切换，请刷新后重试" }
                recordPluginLikedLocked(requestedOwner, song, liked)
            }
            liked
        }
    }

    internal fun recordPluginLikedLocked(owner: String, song: Song, liked: Boolean) {
        pluginFavoriteChanges[song.stableKey] = PluginFavoriteChange(owner, song, liked)
        likedKeys.update { if (liked) it + song.stableKey else it - song.stableKey }
        _pluginFavoriteRevision.update { it + 1 }
    }

    internal fun bindPluginFavoritesLocked(pluginId: String, owner: String) {
        if (pluginFavoriteOwners[pluginId] == owner) return
        pluginFavoriteChanges.entries.removeAll { it.value.song.pluginId == pluginId }
        likedKeys.update { keys -> keys.filterNot { it.startsWith("PLUGIN:$pluginId:") }.toSet() }
        pluginFavoriteOwners[pluginId] = owner
        _pluginFavoriteRevision.update { it + 1 }
    }

    internal suspend fun isLikedOnCloud(song: Song): Boolean = when (song.source) {
            MusicSource.SPOTIFY -> spotify.isLiked(song)
            MusicSource.KUGOU -> {
                val cookie = requireCookie(MusicSource.KUGOU)
                val favorite = cachedPlaylists(MusicSource.KUGOU).firstOrNull { it.favorite }
                    ?: loadPlaylists(MusicSource.KUGOU).firstOrNull { it.favorite }
                    ?: error("酷狗喜欢歌单尚未加载，保留已有收藏状态")
                kugouFindFileId(favorite.id, kugouSongLookupHashes(song), cookie) != null
            }
            MusicSource.BODIAN -> bodianIsSongLiked(song)
            else -> false
        }

    fun cachedPlaylist(source: MusicSource, playlistId: String): PlatformPlaylist? =
        cachedPlaylists(source).findPlatformPlaylist(source, playlistId)

    internal fun List<PlatformPlaylist>.findPlatformPlaylist(source: MusicSource, id: String): PlatformPlaylist? {
        firstOrNull { it.id == id }?.let { return it }
        if (source != MusicSource.QQ || !id.startsWith(QQ_DIR_PREFIX)) return null
        val directory = id.removePrefix(QQ_DIR_PREFIX)
        return singleOrNull { qqDirectoryId(it) == directory && !it.favorite }?.let {
            it.copy(id = id, platformData = it.platformData + ("qq_tid" to it.id))
        }
    }

    fun cachedPlaylists(source: MusicSource): List<PlatformPlaylist> = playlistCache.value[source].orEmpty().filter { playlist ->
        source != MusicSource.PLUGIN || playlist.platformData["pluginId"]?.let { pluginId ->
            pluginPlaylistOwners[playlist.id] == pluginAccountOwner(pluginId)
        } == true
    }
    internal suspend fun executeAlbumCollectionWrite(request: Request): JsonObject = withContext(Dispatchers.IO) {
        val body = request.body ?: error("专辑收藏请求不完整")
        val once = request.newBuilder().post(albumCollectionOneShotBody(body)).build()
        albumCollectionWriteClient.newCall(once).execute().use { response ->
            check(response.isSuccessful) { "平台未确认专辑收藏操作，请先重新读取状态" }
            val text = response.body?.string() ?: error("平台未返回专辑收藏确认")
            (runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject)
                ?: error("平台未返回明确的专辑收藏确认")
        }
    }

    internal fun albumCollectionOneShotBody(body: okhttp3.RequestBody) = object : okhttp3.RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: okio.BufferedSink) = body.writeTo(sink)
    }
    suspend fun loadPlaylists(
        source: MusicSource,
        forceRefresh: Boolean = false,
        pluginId: String? = null,
        allowStaleOnFailure: Boolean = !forceRefresh,
    ): List<PlatformPlaylist> = withContext(Dispatchers.IO) {
        if (source == MusicSource.PLUGIN) {
            musicPlugins.initialize()
            val selectedId = pluginId ?: pluginApp.activeSource.value?.id ?: error("请先选择插件音源")
            val pluginSource = pluginApp.source(selectedId)
            val owner = pluginAccountOwner(selectedId) ?: error("请先启用该音源")
            val snapshot = pluginApp.playlistDirectorySnapshot(pluginSource, forceRefresh)
            val loaded = snapshot.value
            currentCoroutineContext().ensureActive()
            check(pluginAccountOwner(selectedId) == owner) { "插件账号已切换，请刷新后重试" }
            return@withContext synchronized(metadataGuard) {
                if (pluginAccountOwner(selectedId) != owner) throw CancellationException("Plugin account changed")
                val newer = pluginCatalogStamps[selectedId]?.takeIf { it.first == owner && it.second > snapshot.updatedAtMs }
                if (newer != null) playlistCache.value[source].orEmpty().filter { it.platformData["pluginId"] == selectedId }
                else {
                    pluginCatalogStamps.remove(selectedId)
                    pluginCatalogStamps[selectedId] = owner to snapshot.updatedAtMs
                    while (pluginCatalogStamps.size > 24) pluginCatalogStamps.remove(pluginCatalogStamps.keys.first())
                    loaded.forEach { pluginPlaylistOwners[it.id] = owner }
                    playlistCache.update { all -> all + (source to (all[source].orEmpty()
                        .filterNot { it.platformData["pluginId"] == selectedId } + loaded)) }
                    loaded
                }
            }
        }
        val loadRevision = playlistLoadRevisions.computeIfAbsent(source) { AtomicLong() }
        val requestedRevision = loadRevision.get()
        val qishui = if (source == MusicSource.QISHUI) identifiedQishuiLibraryLogin() else null
        val owner = metadataOwner(source)
        if (qishui != null && (owner.credentialHash != qishui.session.credentialGeneration || owner.accountId != qishui.session.userId)) {
            throw CancellationException("汽水账号已切换")
        }
        restoreCachedPlaylists(source)
        requireMetadataOwner(owner)
        val retained = retainedCatalog(owner)
        if (!forceRefresh && retained != null) {
            val state = catalogRefresh.value[source]?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
            publishCatalogRefresh(owner, state.copy(updatedAtMs = retained.updatedAtMs, isCached = true))
            val bodianLegacyZeroCounts = source == MusicSource.BODIAN &&
                retained.value.any { it.trackCount == 0 && it.platformData["bodian_count_v"] != "2" }
            if (!retained.isFresh() || bodianLegacyZeroCounts) refreshPlaylistsInBackground(source)
            return@withContext retained.value
        }
        try {
            catalogReads.read(owner) {
                playlistLoadLocks.computeIfAbsent(source) { Mutex() }.withLock {
                    requireMetadataOwner(owner)
                    val previous = retainedCatalog(owner)
                    if (previous != null && (!forceRefresh && previous.isFresh() ||
                            forceRefresh && loadRevision.get() != requestedRevision)) return@withLock previous.value
                    publishCatalogRefresh(owner, MetadataRefreshState(isRefreshing = true,
                        updatedAtMs = previous?.updatedAtMs, isCached = previous != null))
                    try {
                        val qishuiDirectory = qishui?.let { qishuiPlaylistReader(it).directory() }
                        val qqDirectory = if (source == MusicSource.QQ) loadQqPlaylists(owner, previous?.value.orEmpty()) else null
                        val directoryWarning = qqDirectory?.warning ?: qishuiDirectory?.warning
                        val loaded = when (source) {
                            MusicSource.SPOTIFY -> spotify.loadPlaylists().map {
                                PlatformPlaylist(source, it.id, it.name, it.trackCount, it.artworkUrl, it.writable)
                            }
                            MusicSource.QQ -> checkNotNull(qqDirectory).rows
                            MusicSource.KUGOU -> loadKugouPlaylists()
                            MusicSource.QISHUI -> checkNotNull(qishuiDirectory).retainingDirectoryRows(previous?.value.orEmpty())
                            MusicSource.BODIAN -> loadBodianPlaylists()
                            else -> emptyList()
                        }
                        check(loaded.all { it.source == source && it.id.isNotBlank() &&
                            (it.trackCount >= 0 || source == MusicSource.QISHUI && it.trackCount == -1) }) {
                            "平台歌单目录响应不完整"
                        }
                        requireMetadataOwner(owner)
                        val keepPreviousTimestamp = qqDirectory?.usedCachedRows == true ||
                            qishuiDirectory?.warning != null && qishuiDirectory.rows.isEmpty()
                        val updatedAt = if (previous != null && keepPreviousTimestamp) previous.updatedAtMs else System.currentTimeMillis()
                        synchronized(metadataGuard) {
                            if (metadataOwners[source] != owner) throw CancellationException("Account changed")
                            playlistCache.update { it + (source to loaded) }
                            playlistCacheLoadedAt.update { it + (source to updatedAt) }
                            loadRevision.incrementAndGet()
                            publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = updatedAt,
                                isCached = qqDirectory?.usedCachedRows == true || qishuiDirectory?.usedPreviousRows(loaded) == true,
                                errorMessage = directoryWarning))
                            if (owner.accountId.isNotBlank()) restoredCatalogAccounts[source] = owner.accountId
                        }
                        if (directoryWarning == null) {
                            playlistCatalogDiskCache.writePlatform(source, owner.accountId, loaded, updatedAt,
                                commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
                        }
                        requireMetadataOwner(owner)
                        loaded
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        requireMetadataOwner(owner)
                        val fallback = retainedCatalog(owner)
                        publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = fallback?.updatedAtMs,
                            isCached = fallback != null, errorMessage = error.message ?: "歌单刷新失败"))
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

    /** Creates a cloud playlist for providers whose account write protocol is verified. */
    suspend fun createPlaylist(
        source: MusicSource,
        name: String,
        expectedOwner: String? = null,
        onCreated: (PlatformPlaylist) -> Unit = {},
    ): List<PlatformPlaylist> = withContext(Dispatchers.IO) {
            val normalizedName = name.trim()
            require(normalizedName.isNotEmpty()) { "歌单名称不能为空" }
            if (source == MusicSource.PLUGIN) {
                musicPlugins.initialize()
                val selected = pluginApp.activeSource.value ?: error("请先选择插件音源")
                val owner = pluginAccountOwner(selected.id) ?: error("请先启用该音源")
                check(expectedOwner == null || expectedOwner == owner) { "插件账号已切换，请重新选择" }
                val created = pluginApp.createPlaylist(selected.id, normalizedName, expectedScope = selected.scope)
                check(pluginAccountOwner(selected.id) == owner) { "插件账号已切换，请刷新后重试" }
                pluginPlaylistOwners[created.id] = owner
                onCreated(created)
                val loaded = loadPlaylists(source, forceRefresh = true, pluginId = selected.id)
                if (loaded.any { it.id == created.id }) return@withContext loaded
                val merged = listOf(created) + loaded
                playlistCache.update { all -> all + (source to (all[source].orEmpty()
                    .filterNot { it.platformData["pluginId"] == selected.id } + merged)) }
                return@withContext merged
            }
            if (source == MusicSource.QQ) return@withContext createQqAccountPlaylist(normalizedName, expectedOwner, onCreated)
            if (source == MusicSource.QISHUI) return@withContext createQishuiAccountPlaylist(normalizedName, expectedOwner, onCreated)
            require(source == MusicSource.KUGOU || source == MusicSource.BODIAN) { "${source.displayName}暂不支持在应用内创建歌单" }
            val owner = metadataOwner(source)
            val accountId = owner.accountId
            check(accountId.isNotBlank() && (expectedOwner == null || expectedOwner == accountId)) {
                "音乐账号已变化，请重新选择"
            }
            // Compare fresh server ids so an existing same-named playlist cannot confirm a new request.
            val before = loadPlaylists(source, forceRefresh = true)
            val beforeIds = before.mapTo(mutableSetOf(), PlatformPlaylist::id)
            requireMetadataOwner(owner)
            val cookie = requireCookie(source, accountId)
            val created = when (source) {
                MusicSource.KUGOU -> kugouCreatePlaylist(normalizedName, cookie)
                MusicSource.BODIAN -> bodianCreatePlaylist(normalizedName, cookie)
                else -> null
            }
            requireMetadataOwner(owner)
            created?.let(onCreated)

            var refreshed = try {
                loadPlaylists(source, forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            requireMetadataOwner(owner)
            fun confirmedFromCatalog(): PlatformPlaylist? = refreshed?.filter { playlist ->
                playlist.owned && playlist.id !in beforeIds && playlist.name.trim() == normalizedName
            }?.singleOrNull()
            var confirmedCreated = created ?: confirmedFromCatalog()
            if (source == MusicSource.KUGOU && confirmedCreated == null) {
                // Some Kugou responses acknowledge the write without returning listid. Give its
                // eventually-consistent catalogue one brief second chance, then require proof of
                // the new row instead of showing a false success message.
                delay(650)
                refreshed = try {
                    loadPlaylists(source, forceRefresh = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    refreshed
                }
                requireMetadataOwner(owner)
                confirmedCreated = confirmedFromCatalog()
            }
            check(confirmedCreated != null) {
                "${source.displayName}已响应创建请求，但新歌单尚未同步，请稍后刷新确认"
            }
            val confirmed = checkNotNull(confirmedCreated)
            if (created == null) onCreated(confirmed)
            requireMetadataOwner(owner)

            playlistLoadLocks.computeIfAbsent(source) { Mutex() }.withLock {
                requireMetadataOwner(owner)
                val previous = retainedCatalog(owner)
                val base = if (refreshed != null) playlistCache.value[source].orEmpty() else previous?.value.orEmpty()
                val merged = if (base.any { it.id == confirmed.id }) {
                    base
                } else {
                    val favoriteIndex = base.indexOfFirst(PlatformPlaylist::favorite)
                    if (favoriteIndex >= 0) {
                        buildList(base.size + 1) {
                            addAll(base.subList(0, favoriteIndex + 1))
                            add(confirmed)
                            addAll(base.subList(favoriteIndex + 1, base.size))
                        }
                    } else {
                        listOf(confirmed) + base
                    }
                }
                val updatedAt = if (refreshed != null) playlistCacheLoadedAt.value[source] ?: System.currentTimeMillis()
                    else previous?.updatedAtMs ?: (System.currentTimeMillis() - PLAYLIST_CACHE_MS)
                synchronized(metadataGuard) {
                    if (metadataOwners[source] != owner) throw CancellationException("Account changed")
                    playlistCache.update { it + (source to merged) }
                    playlistCacheLoadedAt.update { it + (source to updatedAt) }
                    val state = catalogRefresh.value[source]?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
                    publishCatalogRefresh(owner, state.copy(updatedAtMs = updatedAt, isCached = refreshed == null))
                }
                playlistCatalogDiskCache.writePlatform(source, accountId, merged, updatedAt,
                    commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
                requireMetadataOwner(owner)
                merged
            }
        }

    /** Deletes a verified cloud playlist without reusing song-level mutation notifications. */
    suspend fun deletePlaylist(
        source: MusicSource,
        playlistId: String,
        expectedOwner: String? = null,
    ): List<PlatformPlaylist> = withContext(Dispatchers.IO) {
        if (source == MusicSource.PLUGIN) {
            val target = playlistMetadata(source, playlistId, forceRefresh = true)
            val pluginId = target.platformData["pluginId"] ?: error("插件歌单来源无效")
            val owner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
            check(expectedOwner == null || expectedOwner == owner) { "插件账号已切换，请刷新后重试" }
            pluginApp.deletePlaylist(target)
            check(pluginAccountOwner(pluginId) == owner) { "插件账号已切换，请刷新后重试" }
            invalidatePlaylistSongs(source, playlistId)
            pluginPlaylistOwners.remove(playlistId)
            playlistCache.update { all -> all + (source to all[source].orEmpty().filterNot { it.id == playlistId }) }
            _playlistMutations.emit(PlatformPlaylistMutation(source, playlistId))
            return@withContext loadPlaylists(source, forceRefresh = true, pluginId = pluginId)
        }
        require(playlistId.isNotBlank()) { "歌单 ID 无效" }
        if (source == MusicSource.QQ) return@withContext deleteQqAccountPlaylist(playlistId, expectedOwner)
        if (source == MusicSource.QISHUI) return@withContext deleteQishuiAccountPlaylist(playlistId, expectedOwner)
        require(source == MusicSource.KUGOU || source == MusicSource.BODIAN) { "${source.displayName}暂不支持在应用内删除歌单" }
        val requestedOwner = expectedOwner ?: session(source).first()?.userId.orEmpty()
        check(requestedOwner.isNotBlank() && session(source).first()?.userId == requestedOwner) { "音乐账号已切换，请重试" }
        val owner = metadataOwner(source)
        check(owner.accountId == requestedOwner) { "音乐账号已切换，请重试" }

        // Re-read the provider catalogue before a destructive write. This prevents a stale detail
        // model (or Qishui's permissive legacy defaults) from bypassing ownership checks.
        loadPlaylists(source, forceRefresh = true)
        requireMetadataOwner(owner)
        val lock = playlistLoadLocks.computeIfAbsent(source) { Mutex() }
        lock.withLock {
            requireMetadataOwner(owner)
            val target = playlistCache.value[source].orEmpty().firstOrNull { it.id == playlistId }
                ?: error("未找到该${source.displayName}歌单，请刷新后重试")
            check(target.owned && target.writable) { "只能删除自己创建的${source.displayName}歌单" }
            check(!target.favorite) { "系统喜欢歌单不能删除" }
            check(session(source).first()?.userId == requestedOwner) { "音乐账号已切换，请重试" }
            val boundCookie = requireCookie(source, requestedOwner)

            when (source) {
                MusicSource.KUGOU -> kugouDeletePlaylist(target, boundCookie)
                MusicSource.BODIAN -> bodianDeletePlaylist(target, boundCookie)
                else -> error("${source.displayName}暂不支持在应用内删除歌单")
            }
            requireMetadataOwner(owner)

            // The provider has acknowledged the destructive write. Only now mutate memory/disk;
            // failures above leave every cache untouched.
            val updatedAt = System.currentTimeMillis()
            val remaining = synchronized(metadataGuard) {
                if (metadataOwners[source] != owner) throw CancellationException("Account changed")
                playlistCache.value[source].orEmpty().filterNot { it.id == playlistId }.also { value ->
                    playlistCache.update { it + (source to value) }
                    playlistCacheLoadedAt.update { it + (source to updatedAt) }
                    publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = updatedAt))
                }
            }
            invalidatePlaylistSongs(source, playlistId)
            catalogReads.invalidate { it.source == source }
            playlistDiskCache.remove(source, requestedOwner, playlistId)
            playlistCatalogDiskCache.writePlatform(source, requestedOwner, remaining, updatedAt,
                commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
            requireMetadataOwner(owner)
            remaining
        }
    }

    internal fun refreshPlaylistsInBackground(source: MusicSource) {
        verificationScope.launch {
            try {
                loadPlaylists(source, forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Existing metadata and the refresh error remain available independently.
            }
        }
    }

    internal suspend fun <T> withPlaylistSongLock(key: String, block: suspend (AtomicLong) -> T): T =
        playlistSongLanes.withLane(key) { lane ->
            lane.mutex.withLock { block(lane.revision) }
        }

    /** 加载平台账号歌单的完整歌曲列表；歌单来源与返回歌曲来源始终一致。 */
    suspend fun loadPlaylistSongs(
        playlist: PlatformPlaylist,
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = !forceRefresh,
    ): Pair<PlatformPlaylist, List<Song>> = withContext(Dispatchers.IO) {
        if (playlist.source == MusicSource.QISHUI) return@withContext loadQishuiPlaylistSongs(playlist, forceRefresh)
        if (playlist.source == MusicSource.PLUGIN) return@withContext loadPluginPlaylistSongs(playlist, forceRefresh)
        val requestedNetworkRevision = songNetworkRevision.get()
        val owner = metadataOwner(playlist.source)
        if (playlist.source == MusicSource.QQ) check(playlist.platformData["qq_owner"]?.let { it == owner.accountId } != false) {
            "QQ 歌单所属账号已更改，请刷新"
        }
        val cacheKey = "${playlist.source.name}:${playlist.id}"
        val collectionNeedsMetadata = playlist.source == MusicSource.KUGOU &&
            playlist.platformData["global_collection_id"].orEmpty().startsWith("collection_")
        var cached = retainedSongs(owner, playlist.id)
        if (cached == null) {
            cached = withPlaylistSongLock(cacheKey) { loadRevision ->
                requireMetadataOwner(owner)
                val requestedRevision = loadRevision.get()
                retainedSongs(owner, playlist.id) ?: playlistDiskCache.readSnapshot(
                    playlist.source, owner.accountId, playlist.id)?.takeIf {
                    !collectionNeedsMetadata || it.value.platformMeta != null
                }?.let { disk ->
                    requireMetadataOwner(owner)
                    val metadata = disk.value.platformMeta ?: playlist.copy(trackCount = disk.value.songs.size)
                    val restored = CachedPlatformSongs(disk.updatedAtMs, metadata to disk.value.songs, owner.accountId)
                    synchronized(metadataGuard) {
                        if (metadataOwners[owner.source] != owner) throw CancellationException("Account changed")
                        if (loadRevision.get() != requestedRevision) throw CancellationException("Playlist changed")
                        playlistSongsCache.update { it + (cacheKey to restored) }
                        publishSongRefresh(owner, playlist.id, MetadataRefreshState(updatedAtMs = disk.updatedAtMs, isCached = true))
                    }
                    restored
                }
            }
        }
        requireMetadataOwner(owner)
        if (!forceRefresh && cached != null) {
            val state = songRefresh.value[cacheKey]?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
            publishSongRefresh(owner, playlist.id, state.copy(updatedAtMs = cached.loadedAt, isCached = true))
            if (!MetadataSnapshot(cached.value, cached.loadedAt).isFresh()) {
                verificationScope.launch {
                    try {
                        loadPlaylistSongs(playlist, forceRefresh = true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // The retained rows and refresh error remain observable.
                    }
                }
            }
            return@withContext cached.value
        }
        try {
            songReads.read(PlaylistReadKey(owner, playlist.id)) {
                // The producer outlives individual callers of songReads.read.
                withPlaylistSongLock(cacheKey) { loadRevision ->
                    requireMetadataOwner(owner)
                    val requestedRevision = loadRevision.get()
                    val previous = retainedSongs(owner, playlist.id)
                    if (previous != null && (!forceRefresh && MetadataSnapshot(previous.value, previous.loadedAt).isFresh() ||
                            forceRefresh && previous.networkReadRevision > requestedNetworkRevision)) return@withPlaylistSongLock previous.value
                    publishSongRefresh(owner, playlist.id, MetadataRefreshState(isRefreshing = true,
                        updatedAtMs = previous?.loadedAt, isCached = previous != null))
                    try {
                        if (playlist.favorite) restoreLiked(playlist.source)
                        val result = withFavoriteRead(playlist.source) { favoriteRead ->
                            val loaded = when (playlist.source) {
                                MusicSource.QQ -> loadQqPlaylistSongs(playlist, requireCookie(MusicSource.QQ, owner.accountId), owner)
                                MusicSource.KUGOU -> loadKugouPlaylistSongs(playlist)
                                MusicSource.BODIAN -> loadBodianPlaylistSongs(playlist, requireCookie(MusicSource.BODIAN, owner.accountId))
                                else -> error("${playlist.source.displayName}暂不支持在应用内查看歌单")
                            }
                            requireMetadataOwner(owner)
                            if (loadRevision.get() != requestedRevision) throw CancellationException("Playlist changed")
                            check(loaded.second.all { it.source == playlist.source }) { "平台返回了其他来源的歌曲" }
                            // Playable rows supply positive evidence; confirmed negatives and newer
                            // mutations remain authoritative.
                            if (loaded.first.favorite && favoriteRead != null) {
                                val favoriteKeys = loaded.second.mapTo(mutableSetOf()) { it.favoriteIdentityKey() }
                                favoriteStateLock.withLock {
                                    val state = favoriteStates.getValue(playlist.source)
                                    if (metadataOwnerIsCurrent(owner) && owner.accountId == favoriteRead.accountId &&
                                        state.acceptList(favoriteRead, favoriteKeys, complete = playlist.source in setOf(MusicSource.QQ, MusicSource.BODIAN), now = System.currentTimeMillis())) {
                                        publishFavoriteState(playlist.source, state)
                                        persistFavoriteState(playlist.source, state)
                                    }
                                }
                            }
                            loaded
                        }
                        requireMetadataOwner(owner)
                        val updatedAt = System.currentTimeMillis()
                        val committedRevision = synchronized(metadataGuard) {
                            if (metadataOwners[owner.source] != owner || loadRevision.get() != requestedRevision) {
                                throw CancellationException("Playlist changed")
                            }
                            playlistSongsCache.update { it + (cacheKey to CachedPlatformSongs(updatedAt, result,
                                owner.accountId, songNetworkRevision.incrementAndGet())) }
                            playlistCache.update { all ->
                                val rows = all[playlist.source].orEmpty()
                                if (rows.none { it.id == playlist.id }) all
                                else all + (playlist.source to rows.map { row ->
                                    if (row.id == playlist.id) {
                                        row.copy(
                                            trackCount = result.first.trackCount.takeIf { it >= 0 } ?: result.second.size,
                                            artworkUrl = row.artworkUrl.ifBlank { result.first.artworkUrl },
                                        )
                                    } else row
                                })
                            }
                            publishSongRefresh(owner, playlist.id, MetadataRefreshState(updatedAtMs = updatedAt))
                            loadRevision.incrementAndGet()
                        }
                        playlistDiskCache.write(playlist.source, owner.accountId, playlist.id, result.second, updatedAt, platformMeta = result.first,
                            commit = { replace -> commitMetadata(owner, replace) { loadRevision.get() == committedRevision } }) {
                            metadataOwnerIsCurrent(owner) && loadRevision.get() == committedRevision
                        }
                        requireMetadataOwner(owner)
                        result
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        requireMetadataOwner(owner)
                        val fallback = retainedSongs(owner, playlist.id)
                        publishSongRefresh(owner, playlist.id, MetadataRefreshState(updatedAtMs = fallback?.loadedAt,
                            isCached = fallback != null, errorMessage = error.message ?: "歌单歌曲刷新失败"))
                        throw error
                    }
                }
            }.also { requireMetadataOwner(owner) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireMetadataOwner(owner)
            if (allowStaleOnFailure && isTransientMetadataFailure(error)) {
                retainedSongs(owner, playlist.id)?.let { return@withContext it.value }
            }
            throw error
        }
    }

    internal suspend fun loadPluginPlaylistSongs(
        playlist: PlatformPlaylist,
        forceRefresh: Boolean,
    ): Pair<PlatformPlaylist, List<Song>> {
        musicPlugins.initialize()
        val pluginId = playlist.platformData["pluginId"] ?: error("插件歌单来源无效")
        val owner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
        val key = "${playlist.source.name}:${playlist.id}"
        val existing = playlistSongsCache.get(key)?.takeIf { it.accountId == owner }
        if (!forceRefresh && existing != null) {
            if (!MetadataSnapshot(existing.value, existing.loadedAt).isFresh()) {
                // Return cached playlist immediately for zero-flicker re-entry and refresh in background.
                verificationScope.launch {
                    runCatching { loadPluginPlaylistSongs(playlist, forceRefresh = true) }
                }
            }
            return existing.value
        }
        return playlistSongLanes.withLane(key) { lane ->
            val contentRevision = pluginContentRevisions.computeIfAbsent(pluginId) { AtomicLong() }
            val requestedRevision = lane.revision.get()
            val requestedContentRevision = contentRevision.get()
            // Keep the revision alive over the coalesced plugin read without holding the projection lock.
            val snapshot = pluginApp.playlistSongsSnapshot(playlist, forceRefresh)
            val loadedTracks = snapshot.value
            fun requireCurrentProjection() {
                check(pluginAccountOwner(pluginId) == owner) { "插件账号已切换，请刷新后重试" }
                check(lane.revision.get() == requestedRevision && contentRevision.get() == requestedContentRevision) {
                    "插件歌单已更新，请刷新后重试"
                }
            }
            lane.mutex.withLock {
                currentCoroutineContext().ensureActive()
                requireCurrentProjection()
                check(loadedTracks.all { it.source == MusicSource.PLUGIN && it.pluginId == pluginId }) { "插件返回了其他来源的歌曲" }
                val newer = playlistSongsCache.get(key)?.takeIf { it.accountId == owner && it.loadedAt > snapshot.updatedAtMs }
                if (newer != null) return@withLock newer.value
                favoriteStateLock.withLock {
                    requireCurrentProjection()
                    val tracks = if (playlist.favorite) {
                        bindPluginFavoritesLocked(pluginId, owner)
                        val changes = pluginFavoriteChanges.values.filter { it.owner == owner && it.song.pluginId == pluginId }
                        val removed = changes.filterNot(PluginFavoriteChange::liked).mapTo(mutableSetOf()) { it.song.stableKey }
                        val loadedKeys = loadedTracks.mapTo(mutableSetOf(), Song::stableKey)
                        val additions = changes.filter { it.liked && it.song.stableKey !in loadedKeys }
                            .sortedByDescending(PluginFavoriteChange::updatedAt).map(PluginFavoriteChange::song)
                        (additions + loadedTracks).filterNot { it.stableKey in removed }.distinctBy(Song::stableKey)
                    } else loadedTracks
                    val result = playlist.copy(trackCount = tracks.size) to tracks
                    synchronized(metadataGuard) {
                        requireCurrentProjection()
                        pluginPlaylistOwners[playlist.id] = owner
                        playlistSongsCache.update { it + (key to CachedPlatformSongs(snapshot.updatedAtMs, result, owner)) }
                        if (playlist.favorite) {
                            val prefix = "PLUGIN:$pluginId:"
                            likedKeys.update { keys ->
                                keys.filterNot { it.startsWith(prefix) }.toSet() + tracks.map(Song::stableKey)
                            }
                            _pluginFavoriteRevision.update { it + 1 }
                        }
                    }
                    result
                }
            }
        }
    }

    internal fun invalidatePlaylistSongs(source: MusicSource, playlistId: String) = synchronized(metadataGuard) {
        val key = "${source.name}:$playlistId"
        playlistSongLanes.invalidate(key)
        songReads.invalidate { it.owner.source == source && it.playlistId == playlistId }
        playlistSongsCache.update { it - key }
        songRefresh.update { it - key }
    }

    internal suspend fun updateCachedPlaylistSongs(
        playlist: PlatformPlaylist,
        accountId: String,
        expectedMetadataOwner: MetadataOwner? = null,
        confirmedDetail: Pair<PlatformPlaylist, List<Song>>? = null,
        qqReadRevision: Long? = null,
        transform: (List<Song>) -> List<Song> = { it },
    ) {
        val owner = expectedMetadataOwner ?: metadataOwner(playlist.source)
        if (owner.accountId != accountId || !metadataOwnerIsCurrent(owner)) return
        val key = "${playlist.source.name}:${playlist.id}"
        songReads.invalidate { it.owner.source == playlist.source && it.playlistId == playlist.id }
        playlistSongLanes.withPlaylistSongUpdate(key, qqReadRevision, { retainedSongs(owner, playlist.id) }) { loadRevision, cached, mayReplaceDetail ->
            if (!metadataOwnerIsCurrent(owner)) return@withPlaylistSongUpdate
            val revision = synchronized(metadataGuard) {
                loadRevision.incrementAndGet()
            }
            val detail = confirmedDetail?.takeIf { mayReplaceDetail }
            val disk = if (detail == null && cached == null) playlistDiskCache.readSnapshot(playlist.source, accountId, playlist.id) else null
            val updatedSongs = detail?.second ?: transform(cached?.value?.second ?: disk?.value?.songs ?: return@withPlaylistSongUpdate)
            val baseMeta = detail?.first ?: cached?.value?.first ?: disk?.value?.platformMeta ?: playlist
            val updatedMeta = baseMeta.withConfirmedSongs(updatedSongs)
            if (!metadataOwnerIsCurrent(owner)) return@withPlaylistSongUpdate
            val retainedReadTime = if (playlist.source == MusicSource.QQ && playlist.favorite && detail == null)
                cached?.loadedAt ?: disk?.updatedAtMs else null
            val updatedAt = retainedReadTime ?: System.currentTimeMillis()
            synchronized(metadataGuard) {
                if (metadataOwners[owner.source] != owner || loadRevision.get() != revision) return@withPlaylistSongUpdate
                val networkRevision = when {
                    detail != null -> songNetworkRevision.incrementAndGet()
                    qqReadRevision != null -> cached?.networkReadRevision ?: 0L
                    else -> 0L
                }
                playlistSongsCache.update { it + (key to CachedPlatformSongs(updatedAt, updatedMeta to updatedSongs, accountId, networkRevision)) }
                playlistCache.update { all -> all + (playlist.source to all[playlist.source].orEmpty().map { row ->
                    if (row.id == playlist.id) updatedMeta else row
                }) }
                publishSongRefresh(owner, playlist.id, MetadataRefreshState(updatedAtMs = updatedAt, isCached = retainedReadTime != null))
            }
            playlistDiskCache.write(playlist.source, accountId, playlist.id, updatedSongs, updatedAt, platformMeta = updatedMeta,
                commit = { replace -> commitMetadata(owner, replace) { loadRevision.get() == revision } }) {
                metadataOwnerIsCurrent(owner) && loadRevision.get() == revision
            }
        }
    }

    suspend fun removeFromPlaylist(playlist: PlatformPlaylist, song: Song, expectedOwner: String? = null) = withContext(Dispatchers.IO) {
        if (playlist.source == MusicSource.QQ) {
            mutateQqTrack(playlist, song, desired = false, expectedOwner = expectedOwner)
            return@withContext
        }
        if (playlist.source == MusicSource.QISHUI) {
            mutateQishuiPlaylist(playlist, song, desired = false, expectedOwner = expectedOwner)
            return@withContext
        }
        if (playlist.source == MusicSource.PLUGIN) {
            mutatePluginPlaylist(playlist, song, expectedOwner, removing = true)
            return@withContext
        }
        val owner = metadataOwner(playlist.source)
        val accountId = owner.accountId
        check(expectedOwner == null || (expectedOwner.isNotBlank() && accountId == expectedOwner)) {
            "音乐账号已切换，请重试"
        }
        check(playlist.source == song.source) { "歌曲来源与目标歌单不一致" }
        check(playlist.writable) { "该歌单不可编辑" }
        if (playlist.favorite && playlist.source in setOf(MusicSource.KUGOU, MusicSource.BODIAN)) {
            toggleLiked(song, currentlyLiked = true, expectedOwner = expectedOwner)
            return@withContext
        }
        val boundCookie = if (playlist.source in setOf(MusicSource.KUGOU, MusicSource.BODIAN)) {
            requireCookie(playlist.source, expectedOwner ?: accountId)
        } else null
        when (playlist.source) {
            MusicSource.KUGOU -> kugouRemove(playlist, song, boundCookie)
            MusicSource.BODIAN -> bodianRemoveSong(playlist, song, requireNotNull(boundCookie))
            else -> error("该来源不支持从云端歌单移除")
        }
        requireMetadataOwner(owner)
        updateCachedPlaylistSongs(playlist, accountId, owner) { current ->
            current.filterNot { it.matchesPlatformTrack(song) }
        }
        _playlistMutations.emit(PlatformPlaylistMutation(playlist.source, playlist.id))
    }

    suspend fun addToPlaylist(
        playlist: PlatformPlaylist, song: Song, expectedOwner: String? = null, expectedCredentialGeneration: String? = null,
    ) = withContext(Dispatchers.IO) {
        if (playlist.source == MusicSource.QQ) {
            mutateQqTrack(playlist, song, desired = true, expectedOwner = expectedOwner,
                expectedCredentialGeneration = expectedCredentialGeneration)
            return@withContext
        }
        if (playlist.source == MusicSource.QISHUI) {
            mutateQishuiPlaylist(
                playlist = playlist,
                song = song,
                desired = true,
                expectedOwner = expectedOwner,
                expectedCredentialGeneration = expectedCredentialGeneration,
            )
            return@withContext
        }
        if (playlist.source == MusicSource.PLUGIN) {
            mutatePluginPlaylist(playlist, song, expectedOwner, removing = false)
            return@withContext
        }
        val owner = metadataOwner(playlist.source)
        val accountId = owner.accountId
        check(expectedOwner == null || (expectedOwner.isNotBlank() && accountId == expectedOwner)) {
            "音乐账号已切换，请重试"
        }
        check(playlist.source == song.source) { "歌曲来源与目标歌单不一致" }
        check(playlist.writable) { "该歌单不可编辑" }
        if (playlist.favorite && playlist.source in setOf(MusicSource.KUGOU, MusicSource.BODIAN)) {
            toggleLiked(song, currentlyLiked = false, expectedOwner = expectedOwner)
            return@withContext
        }
        check(expectedOwner == null || playlist.source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) {
            "该来源暂不支持账号隔离的批量写入"
        }
        val boundCookie = if (playlist.source in setOf(MusicSource.KUGOU, MusicSource.BODIAN)) {
            requireCookie(playlist.source, expectedOwner ?: accountId)
        } else null
        when (song.source) {
            MusicSource.SPOTIFY -> spotify.addToPlaylist(playlist.id, song)
            MusicSource.KUGOU -> kugouAdd(playlist, song, boundCookie)
            MusicSource.BODIAN -> bodianAddSong(playlist, song, requireNotNull(boundCookie))
            MusicSource.QISHUI -> error("汽水音乐仅同步歌单目录")
            else -> error("该来源不支持云端歌单写入")
        }
        requireMetadataOwner(owner)
        updateCachedPlaylistSongs(playlist, accountId, owner) { current ->
            if (current.any { it.matchesPlatformTrack(song) }) current else listOf(song) + current
        }
        _playlistMutations.emit(PlatformPlaylistMutation(playlist.source, playlist.id))
    }

    internal suspend fun mutatePluginPlaylist(
        playlist: PlatformPlaylist,
        song: Song,
        expectedOwner: String?,
        removing: Boolean,
    ) {
        musicPlugins.initialize()
        val pluginId = playlist.platformData["pluginId"] ?: error("插件歌单来源无效")
        val owner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
        check(expectedOwner == null || expectedOwner == owner) { "插件账号已切换，请刷新后重试" }
        check(song.source == MusicSource.PLUGIN && song.pluginId == pluginId) { "歌曲来源与目标歌单不一致" }
        check(if (removing) playlist.platformData["pluginCanRemove"] == "true" else playlist.writable) { "该歌单不可编辑" }
        if (playlist.favorite) {
            togglePluginLiked(song, currentlyLiked = removing, expectedOwner = owner)
        } else if (removing) {
            pluginApp.removeFromPlaylist(playlist, song)
        } else {
            pluginApp.addToPlaylist(playlist, song)
        }
        check(pluginAccountOwner(pluginId) == owner) { "插件账号已切换，请刷新后重试" }
        invalidatePlaylistSongs(playlist.source, playlist.id)
        _playlistMutations.emit(PlatformPlaylistMutation(playlist.source, playlist.id))
    }

    internal val qqDailyReadClient by lazy { client.newBuilder().followRedirects(false).followSslRedirects(false).build() }
    internal fun kugouVipTier(root: JsonObject, edition: KugouClientEdition): PlatformVipTier =
        parseKugouVipTier(root, edition)
    // These entry points are used only by explicitly classified account reads. Mutation
    // transports below deliberately retain their existing execute/acknowledgement behavior.
    internal suspend fun getReadJson(url: String, cookie: String, referer: String): JsonObject =
        executeReadJson(Request.Builder().url(url).get().header("Cookie", cookie).header("Referer", referer).build())

    internal suspend fun executeReadJson(request: Request): JsonObject =
        client.readPlatformAccountJson(request, json)
    internal suspend fun executeJson(request: Request): JsonObject = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty().trim()
            val text = if (raw.startsWith("{") || raw.startsWith("[")) raw else {
                val start = raw.indexOf('{'); val end = raw.lastIndexOf('}')
                if (start >= 0 && end > start) raw.substring(start, end + 1) else raw
            }
            if (!response.isSuccessful) throw MetadataResponseException(response.code, "HTTP ${response.code}: $text")
            json.parseToJsonElement(text) as? JsonObject ?: error("平台返回格式无效")
        }
    }
    /** Fast in-memory check for whether the active QQ session is known to hold active VIP. */
    internal fun isQqKnownVip(): Boolean {
        val refreshed = refreshedSessions.value[MusicSource.QQ]
        if (refreshed != null && refreshed.loggedIn && refreshed.vipKnown) return refreshed.vipType > 0
        val parsed = parsedAccounts[MusicSource.QQ]?.session
        return parsed != null && parsed.loggedIn && parsed.vipKnown && parsed.vipType > 0
    }

    /** True once the current QQ session's live VIP status has been verified from QQ servers. */
    internal fun isQqVipVerified(): Boolean {
        val refreshed = refreshedSessions.value[MusicSource.QQ]
        return refreshed != null && refreshed.loggedIn && refreshed.vipKnown && !refreshed.sessionExpired
    }

    /** Records confirmed auth expiry discovered during playback without clearing local account data. */
    internal suspend fun markSessionExpired(
        source: MusicSource,
        expectedCookie: String?,
        message: String,
    ) = withContext(Dispatchers.IO) {
        val prefs = context.platformAccountStore.data.first()
        if (source == MusicSource.QISHUI) {
            val encrypted = prefs[Keys.QISHUI] ?: return@withContext
            val currentCookie = decryptCookie(prefs, MusicSource.QISHUI)
            if (expectedCookie != null && currentCookie != expectedCookie) return@withContext
            qishuiExpiredGenerations.update { it + credentialDigest(encrypted) }
            return@withContext
        }
        if (source !in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) return@withContext
        val gen = sessionGeneration(prefs, source)
        if (gen.isBlank()) return@withContext
        val currentCookie = decryptCookie(prefs, source)
        if (expectedCookie != null && currentCookie != expectedCookie) return@withContext
        val base = refreshedSessions.value[source]?.takeIf { it.credentialGeneration == gen }
            ?: inspectSession(source, currentCookie).copy(credentialGeneration = gen)
        if (!base.loggedIn) return@withContext
        refreshedSessions.update {
            it + (source to base.copy(writeReady = false, sessionExpired = true, message = message))
        }
    }
    internal fun inspectSession(source: MusicSource, cookie: String): PlatformSession {
        val map = cookieMap(cookie)
        return when (source) {
            MusicSource.QQ -> {
                val uin = qqUin(cookie)
                val key = map["qm_keyst"] ?: map["qqmusic_key"] ?: map["music_key"] ?: map["musickey"]
                    ?: map["p_skey"] ?: map["skey"]
                val nickname = qqCookieNickname(map, uin)
                val avatar = listOf("qqmusic_avatar", "avatar", "avatarUrl", "headpic")
                    .firstNotNullOfOrNull { map[it]?.takeIf(String::isNotBlank) }
                    ?.let(Uri::decode)?.let(::normalizeArtwork)
                    ?: uin.takeIf(String::isNotBlank)?.let { "https://q1.qlogo.cn/g?b=qq&nk=$it&s=100" }.orEmpty()
                val vipRaw = listOf("vipType", "vip_type", "viptype")
                    .firstNotNullOfOrNull { keyName -> map[keyName]?.toIntOrNull() }
                PlatformSession(source, uin.isNotBlank() && !key.isNullOrBlank(), !map["qm_keyst"].isNullOrBlank(), uin,
                    if (uin.isBlank() || key.isNullOrBlank()) "QQ 扫码登录票据不完整" else if (map["qm_keyst"].isNullOrBlank()) "已登录，但缺少 QQ 音乐播放票据 qm_keyst" else "",
                    nickname = nickname,
                    avatarUrl = avatar,
                    vipType = vipRaw ?: 0,
                    vipKnown = vipRaw != null,
                )
            }
            MusicSource.KUGOU -> runCatching { kugouAuth(cookie) }.fold(
                {
                    val nickname = listOf("nickname", "username", "nick", "user_name")
                        .firstNotNullOfOrNull { key -> map[key]?.takeIf(String::isNotBlank) }
                        ?.let(::decodeKugouCookieValue).orEmpty()
                    val avatar = listOf("pic", "avatar", "avatarUrl", "headpic", "user_pic")
                        .firstNotNullOfOrNull { key -> map[key]?.takeIf(String::isNotBlank) }
                        ?.let(::decodeKugouCookieValue)?.let(::normalizeArtwork).orEmpty()
                    val vipRaw = listOf("vip_type", "vipType", "viptype", "role")
                        .firstNotNullOfOrNull { key -> map[key]?.toIntOrNull() }
                    PlatformSession(
                        source, true, true, it.userId,
                        nickname = nickname,
                        avatarUrl = avatar,
                        vipType = vipRaw ?: 0,
                        vipKnown = vipRaw != null,
                        kugouEdition = KugouClientEdition.fromStoredValue(map[KugouClientEdition.CookieKey]),
                    )
                },
                { PlatformSession(source, false, false, message = it.message.orEmpty()) },
            )
            MusicSource.QISHUI -> {
                val logged = listOf("sessionid", "sessionid_ss", "sid_guard", "sid_tt", "uid_tt", "uid_tt_ss").any { !map[it].isNullOrBlank() }
                PlatformSession(source, logged, logged, message = if (logged) "" else "请使用汽水音乐扫码登录")
            }
            MusicSource.BODIAN -> {
                val auth = parseBodianAuth(cookie)
                if (auth != null) {
                    PlatformSession(
                        source = source,
                        loggedIn = true,
                        writeReady = true,
                        userId = auth.uid,
                        nickname = auth.nickname,
                        avatarUrl = auth.avatarUrl,
                        vipType = auth.vipType,
                        vipKnown = auth.vipKnown,
                    )
                } else {
                    PlatformSession(source, false, false, message = "请使用波点音乐扫码登录")
                }
            }
            else -> PlatformSession(source, false, false)
        }
    }

    internal suspend fun requireCookie(source: MusicSource, expectedOwner: String? = null): String {
        val cookie = decryptCookie(context.platformAccountStore.data.first(), source)
        check(cookie.isNotBlank()) { "请先登录${source.displayName}" }
        // Validate the same immutable cookie that will be sent, after the DataStore suspension.
        check(expectedOwner == null || (expectedOwner.isNotBlank() && inspectSession(source, cookie).userId == expectedOwner)) {
            "音乐账号已切换，请重试"
        }
        return cookie
    }

    internal fun decryptCookie(prefs: Preferences, source: MusicSource): String {
        val encrypted = prefs[keyFor(source)] ?: run {
            decryptedCookieCache.remove(source)
            return ""
        }
        decryptedCookieCache[source]?.takeIf { it.first == encrypted }?.let { return it.second }
        val decrypted = runCatching { crypto.decrypt(encrypted) }.getOrDefault("")
        if (decrypted.isNotEmpty()) {
            decryptedCookieCache[source] = encrypted to decrypted
        }
        return decrypted
    }

    internal fun keyFor(source: MusicSource) = when (source) {
        MusicSource.QQ -> Keys.QQ
        MusicSource.KUGOU -> Keys.KUGOU
        MusicSource.QISHUI -> Keys.QISHUI
        MusicSource.BODIAN -> Keys.BODIAN
        else -> error("Unsupported cookie source")
    }

    internal fun kugouEditionKey(edition: KugouClientEdition) = when (edition) {
        KugouClientEdition.STANDARD -> Keys.KUGOU_STANDARD
        KugouClientEdition.CONCEPT -> Keys.KUGOU_CONCEPT
    }

    internal fun normalizeCookies(parts: List<String>): String {
        val merged = linkedMapOf<String, String>()
        parts.flatMap { it.split(';') }.forEach { raw ->
            val i = raw.indexOf('='); if (i <= 0) return@forEach
            val name = raw.substring(0, i).trim(); val value = raw.substring(i + 1).trim()
            if (name.isNotBlank() && value.isNotBlank()) merged[name] = value
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    internal fun qqUin(cookie: String): String {
        val map = cookieMap(cookie)
        return listOf("musicid", "str_musicid", "uin", "qqmusic_uin", "wxuin", "userid", "p_uin", "luin")
            .firstNotNullOfOrNull { normalizeQqNumericUin(map[it]) }.orEmpty()
    }

    internal fun qqCookieNickname(values: Map<String, String>, uin: String): String =
        resolveQqCookieNickname(values, uin)
    internal fun Song.platformKey() = stableKey
    internal fun JsonObject.obj(key: String) = this[key] as? JsonObject
    internal fun JsonObject.array(key: String) = this[key] as? JsonArray
    internal fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    internal fun JsonObject.numberOf(vararg keys: String) = keys.firstNotNullOfOrNull {
        (this[it] as? JsonPrimitive)?.intOrNull
    } ?: 0
    internal fun JsonObject.firstText(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
        text(key)?.trim()?.takeIf(String::isNotBlank)
    }
    internal fun JsonObject.firstLong(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
        (this[key] as? JsonPrimitive)?.longOrNull ?: text(key)?.toLongOrNull()
    }
    internal fun findFirstArray(element: JsonElement, keys: Set<String>): JsonArray {
        if (element is JsonObject) {
            keys.forEach { key -> (element[key] as? JsonArray)?.let { if (it.isNotEmpty()) return it } }
            element.values.forEach { child -> findFirstArray(child, keys).let { if (it.isNotEmpty()) return it } }
        }
        if (element is JsonArray) element.forEach { child -> findFirstArray(child, keys).let { if (it.isNotEmpty()) return it } }
        return JsonArray(emptyList())
    }

    internal fun findText(element: JsonElement, keys: Set<String>): String? {
        if (element is JsonObject) {
            keys.forEach { key -> (element[key] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)?.let { return it } }
            element.values.forEach { child -> findText(child, keys)?.let { return it } }
        }
        return null
    }

    internal fun findLong(element: JsonElement, keys: Set<String>): Long? {
        if (element is JsonObject) {
            keys.forEach { key ->
                val value = element[key] as? JsonPrimitive
                (value?.longOrNull ?: value?.contentOrNull?.toLongOrNull())?.let { return it }
            }
            element.values.forEach { child -> findLong(child, keys)?.let { return it } }
        }
        if (element is JsonArray) {
            element.forEach { child -> findLong(child, keys)?.let { return it } }
        }
        return null
    }

    internal fun findMaxLong(element: JsonElement, keys: Set<String>): Long? {
        val values = mutableListOf<Long>()
        fun visit(value: JsonElement) {
            when (value) {
                is JsonObject -> {
                    keys.forEach { key ->
                        val primitive = value[key] as? JsonPrimitive
                        (primitive?.longOrNull ?: primitive?.contentOrNull?.toLongOrNull())?.let(values::add)
                    }
                    value.values.forEach(::visit)
                }
                is JsonArray -> value.forEach(::visit)
                else -> Unit
            }
        }
        visit(element)
        return values.maxOrNull()
    }

    // --- 各平台与收藏/关注同包实现门面（保持 100% 对外签名不变） ---

    internal suspend fun searchKugouCatalogAlbums(query: String, offset: Int, limit: Int): JsonObject =
        searchKugouCatalogAlbumsImpl(query, offset, limit)

    suspend fun loadCollectionPage(
        source: MusicSource,
        artists: Boolean,
        offset: Int,
        expectedOwner: String? = null,
    ): com.songguomusic.app.data.model.AccountCollectionPage =
        loadCollectionPageImpl(source, artists, offset, expectedOwner)

    internal suspend fun isAlbumCollectedDirectly(album: CatalogAlbum, expectedOwner: String): Boolean? =
        isAlbumCollectedDirectlyImpl(album, expectedOwner)

    internal suspend fun setAlbumCollected(album: CatalogAlbum, desired: Boolean, expectedOwner: String) =
        setAlbumCollectedImpl(album, desired, expectedOwner)

    internal suspend fun isArtistCollectedDirectly(artist: CatalogArtist, expectedOwner: String): Boolean? =
        isArtistCollectedDirectlyImpl(artist, expectedOwner)

    internal suspend fun setArtistCollected(artist: CatalogArtist, desired: Boolean, expectedOwner: String) =
        setArtistCollectedImpl(artist, desired, expectedOwner)

    suspend fun updatePlaylist(
        source: MusicSource,
        playlistId: String,
        name: String,
        description: String? = null,
        expectedOwner: String? = null,
    ): PlatformPlaylist = updatePlaylistImpl(source, playlistId, name, description, expectedOwner)

    suspend fun setPlaylistCollected(
        source: MusicSource,
        playlistId: String,
        collect: Boolean,
        expectedOwner: String? = null,
    ) = setPlaylistCollectedImpl(source, playlistId, collect, expectedOwner)

    suspend fun enrichKugouPlaybackSong(
        song: Song,
        playbackCookie: String? = null,
        requestedQuality: com.songguomusic.app.data.model.PlaybackQuality? = null,
    ): Song = enrichKugouPlaybackSongImpl(song, playbackCookie, requestedQuality)

    internal suspend fun restoreQishuiLibraryCollection() = restoreQishuiLibraryCollectionImpl()

    internal suspend fun loadQishuiLibraryCollection(forceRefresh: Boolean = false): List<PlatformPlaylist> =
        loadQishuiLibraryCollectionImpl(forceRefresh)

    internal suspend fun reportQishuiPlayed(song: Song) = reportQishuiPlayedImpl(song)

    internal suspend fun refreshKugouTokenIfPossible(
        staleCookie: String,
        force: Boolean = false,
    ): KugouTokenRefreshOutcome = refreshKugouTokenIfPossibleImpl(staleCookie, force)

    internal suspend fun refreshQqMusicKeyIfPossible(
        staleCookie: String,
        force: Boolean = false,
    ): QqKeyRefreshOutcome = refreshQqMusicKeyIfPossibleImpl(staleCookie, force)
    internal companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val FORM_TEXT = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
        val KUGOU_DELETE_RANDOM = SecureRandom()
        const val KUGOU_CLOUD_PREFIX = "cloudlist:"
        const val PLAYLIST_CACHE_MS = 10 * 60_000L
        const val PLAYLIST_SONG_CACHE_MS = 10 * 60_000L
        const val KUGOU_ANDROID_UA = "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi"
        const val KUGOU_PC_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
        const val QQ_PC_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
        val QQ_REFRESH_ENDPOINTS = listOf(
            "https://u.y.qq.com/cgi-bin/musicu.fcg",
            "https://szu.y.qq.com/cgi-bin/musicu.fcg",
            "https://shu.y.qq.com/cgi-bin/musicu.fcg",
        )
        val QQ_AUTH_EXPIRED_CODES = setOf(1000, 104009, 104400, 104401)
        const val QISHUI_PC_USER_AGENT = "LunaPC/3.7.0(452316191)"
        private val SHANGHAI_ZONE = java.time.ZoneId.of("Asia/Shanghai")
    }
}
