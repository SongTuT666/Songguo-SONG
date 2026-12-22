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

internal val Context.platformAccountStore: DataStore<Preferences> by preferencesDataStore(
    name = "platform_accounts",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
        androidx.datastore.preferences.core.emptyPreferences()
    },
)

@Serializable
internal data class CachedPlatformDailyPayload(
    val windowDate: String,
    val loadedAt: Long,
    val songs: List<Song>,
    val accountId: String = "",
    val qqDailyPlaylistId: Long? = null,
) {
    fun canRestore(source: MusicSource, owner: String, window: LocalDate): Boolean =
        isRecommendationCacheForAccount(accountId, owner) && (source != MusicSource.QQ ||
            (qqDailyPlaylistId != null && qqDailyPlaylistId > 0 && windowDate == window.toString() &&
                songs.all { it.source == MusicSource.QQ }))
}

/** Pending hearts are presentation only. Persistence, system ratings and write decisions use snapshot. */
internal data class AccountFavoriteSnapshot(
    val accountId: String,
    val snapshot: FavoriteSnapshot?,
    private val pending: Map<String, QishuiHeartTap> = emptyMap(),
) {
    fun lookup(song: Song, owner: String?, includePending: Boolean = true): Boolean? {
        if (owner.isNullOrBlank() || owner != accountId) return null
        val key = song.favoriteIdentityKey()
        if (includePending && song.source == MusicSource.QISHUI) pending[key]?.target?.let { return it }
        return snapshot?.lookup(key)
    }

    fun beginTap(key: String, tap: QishuiHeartTap): AccountFavoriteSnapshot {
        if (key in pending) throw CancellationException("正在处理这首歌的红心")
        return copy(pending = pending + (key to tap))
    }

    fun updateTap(key: String, tap: QishuiHeartTap, target: Boolean?): AccountFavoriteSnapshot {
        val active = pending[key]?.takeIf { it.request === tap.request } ?: return this
        if (target == null) return copy(pending = pending - key)
        if (target == active.target) return this
        return copy(pending = pending + (key to active.copy(target = target)))
    }
}

data class PlatformSession(
    val source: MusicSource,
    val loggedIn: Boolean,
    val writeReady: Boolean,
    val userId: String = "",
    val message: String = "",
    val nickname: String = "",
    val avatarUrl: String = "",
    val vipType: Int = 0,
    val vipKnown: Boolean = false,
    val vipLabel: String = "",
    val vipTier: Int = 0,
    val kugouEdition: KugouClientEdition? = null,
    val credentialGeneration: String = "",
    val qishuiDirectoryIdVerified: Boolean = false,
    val checkedInToday: Boolean = false,
    val conceptUpgradedToday: Boolean = false,
    val sessionExpired: Boolean = false,
)

internal val PlatformSession.credentialGenerationOrNull: String?
    get() = credentialGeneration.takeIf(String::isNotBlank)

/**
 * Resolves the stable login-session generation for an account slot.
 * Explicit login/logout/edition switches mint a fresh generation; silent same-session ticket
 * rotations (QQ `musickey` / Kugou `token`) preserve the existing generation so open playlists
 * and caches are never falsely treated as an account switch.
 */
internal fun resolveStableSessionGeneration(
    encryptedCredential: String?,
    persistedGeneration: String?,
    digest: (String) -> String,
): String {
    if (encryptedCredential.isNullOrBlank()) return ""
    return persistedGeneration?.takeIf(String::isNotBlank) ?: digest(encryptedCredential)
}

internal fun nextGenerationForSilentTokenRotation(
    previousEncryptedCredential: String?,
    persistedGeneration: String?,
    rotatedEncryptedCredential: String,
    digest: (String) -> String,
): String = persistedGeneration?.takeIf(String::isNotBlank)
    ?: previousEncryptedCredential?.takeIf(String::isNotBlank)?.let(digest)
    ?: digest(rotatedEncryptedCredential)

@Serializable
data class PlatformPlaylist(
    val source: MusicSource,
    val id: String,
    val name: String,
    val trackCount: Int = 0,
    val artworkUrl: String = "",
    val writable: Boolean = true,
    val platformData: Map<String, String> = emptyMap(),
    val owned: Boolean = writable,
    val creatorName: String = "",
    val favorite: Boolean = false,
    /** Tracks explicitly returned with a Qishui library row. Null means no track list was obtained. */
    val qishuiTracks: List<Song>? = null,
)

data class PlatformPlaylistMutation(
    val source: MusicSource,
    val playlistId: String,
)

internal data class CachedPlatformSongs(
    val loadedAt: Long,
    val value: Pair<PlatformPlaylist, List<Song>>,
    val accountId: String,
    val networkReadRevision: Long = 0L,
    val qishuiDirectoryRow: PlatformPlaylist? = null,
)

/** A detail refresh can finish while a write's readback is waiting for this same playlist lock. */
internal suspend fun KeyedRequestLanes<String>.withPlaylistSongUpdate(
    key: String,
    readRevision: Long?,
    retained: () -> CachedPlatformSongs?,
    update: suspend (AtomicLong, CachedPlatformSongs?, Boolean) -> Unit,
) = withLane(key) { lane ->
    lane.mutex.withLock {
        val cached = retained()
        val mayReplaceDetail = readRevision == null || (cached?.networkReadRevision ?: 0L) <= readRevision
        update(lane.revision, cached, mayReplaceDetail)
    }
}

internal fun sanitizePlatformDailySong(song: Song): Song = song.copy(remoteStreamUrl = null)

internal fun stablePlatformId(value: String) = stableMd5LongId(value)

internal fun normalizeArtwork(value: String?): String = value.orEmpty().trim().replace("{size}", "500").let {
    when {
        it.startsWith("//") -> "https:$it"
        it.startsWith("http://") -> "https://${it.removePrefix("http://")}"
        else -> it
    }
}

/** Replaces one platform's authoritative liked-song snapshot without touching other sources. */
internal fun replaceSourceLikedKeys(
    current: Set<String>,
    source: MusicSource,
    replacement: Set<String>,
): Set<String> {
    val prefix = "${source.name}:"
    return current.filterNotTo(mutableSetOf()) { it.startsWith(prefix) } + replacement
}

internal data class PlatformVipTier(
    val known: Boolean,
    val active: Boolean,
    val vipType: Int = if (active) 1 else 0,
    val label: String = "",
    val tier: Int = 0,
)

internal class PlatformSecretCrypto {
    private val alias = "songguo_platform_accounts_v1"
    @Volatile
    private var cachedKey: SecretKey? = null

    private fun generateNewKey(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }

    private fun recreateKey(): SecretKey = synchronized(this) {
        cachedKey = null
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) } }
        generateNewKey().also { cachedKey = it }
    }

    private fun key(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(this) {
            cachedKey?.let { return@synchronized it }
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = runCatching { store.getKey(alias, null) as? SecretKey }.getOrNull()
            val resolved = existing ?: run {
                runCatching { store.deleteEntry(alias) }
                generateNewKey()
            }
            cachedKey = resolved
            resolved
        }
    }

    private fun encryptWithKey(bytes: ByteArray, secretKey: SecretKey): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey) }
        val payload = cipher.iv + cipher.doFinal(bytes)
        return Base64.getEncoder().encodeToString(payload)
    }

    fun encrypt(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        return try {
            encryptWithKey(bytes, key())
        } catch (_: java.security.GeneralSecurityException) {
            encryptWithKey(bytes, recreateKey())
        }
    }

    fun decrypt(value: String): String {
        val payload = Base64.getDecoder().decode(value)
        require(payload.size > 12) { "Invalid encrypted platform session" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, payload.copyOfRange(0, 12)))
        }
        return String(cipher.doFinal(payload.copyOfRange(12, payload.size)), Charsets.UTF_8)
    }
}
