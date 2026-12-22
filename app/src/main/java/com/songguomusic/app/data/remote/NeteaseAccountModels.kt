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

internal fun List<Song>.withNeteasePlaylistTrack(songId: Long, added: Song?): List<Song> {
    if (added == null) return filterNot { it.neteaseServiceId() == songId }
    require(added.neteaseServiceId() == songId)
    return if (any { it.neteaseServiceId() == songId }) this else listOf(added) + this
}

/** Stable playlist key shared between Home and PlayerController for endless Netease Personal FM. */
internal const val NETEASE_PERSONAL_FM_PLAYLIST_KEY = "NETEASE:FM"

internal val Context.neteaseAuthStore: DataStore<Preferences> by preferencesDataStore(
    name = "netease_auth",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
        androidx.datastore.preferences.core.emptyPreferences()
    },
)
internal val Context.neteaseDailyCacheStore: DataStore<Preferences> by preferencesDataStore(
    name = "netease_daily_cache",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
        androidx.datastore.preferences.core.emptyPreferences()
    },
)

internal val dailySongsCacheKey = stringPreferencesKey("daily_songs_json")
internal val privateRadarCacheKey = stringPreferencesKey("private_radar_json")
internal val radarPlaylistsCacheKey = stringPreferencesKey("radar_playlists_v1_json")
internal val recommendedPlaylistsCacheKey = stringPreferencesKey("exclusive_playlists_v2_json")
internal val legacyRecommendedPlaylistsCacheKey = stringPreferencesKey("recommended_playlists_json")
internal val personalFmPreviewCacheKey = stringPreferencesKey("personal_fm_preview_json")
internal val heartbeatPreviewCacheKey = stringPreferencesKey("heartbeat_preview_json")

@Serializable
internal data class CachedPersonalFmPreviewPayload(
    val loadedAt: Long,
    val songs: List<Song>,
    val accountId: String = "",
)

@Serializable
data class NeteaseRecommendedPlaylist(
    val id: Long,
    val name: String,
    val coverUrl: String,
    val trackCount: Int = 0,
    val playCount: Long = 0L,
    val copywriter: String = "",
    val creatorName: String = "",
)

@Serializable
internal data class CachedRecommendedPlaylistsPayload(
    val loadedAt: Long,
    val playlists: List<NeteaseRecommendedPlaylist>,
    val accountId: String = "",
)

@Serializable
internal data class CachedDailySongsPayload(
    val windowDate: String,
    val loadedAt: Long,
    val songs: List<Song>,
    val accountId: String = "",
    val detailsReady: Boolean = true,
)

@Serializable
internal data class CachedPrivateRadarPayload(
    val windowDate: String,
    val loadedAt: Long,
    val playlist: RemotePlaylist? = null,
    val songs: List<Song>,
    val accountId: String = "",
)

@Serializable
data class NeteaseSessionProfile(
    val userId: Long,
    val nickname: String,
    val avatarUrl: String = "",
    val signature: String = "",
    val vipType: Int = 0,
    /** False for sessions saved before SVIP entitlement support or after an inconclusive refresh. */
    val svipKnown: Boolean = false,
    val svipActive: Boolean = false,
    val svipExpireTime: Long = 0,
    val vipLabel: String = "",
    val vipTier: Int = 0,
)

data class NeteaseSession(
    val profile: NeteaseSessionProfile,
    internal val cookie: String,
)

@Serializable
data class RemotePlaylist(
    val id: Long,
    val name: String,
    val coverUrl: String,
    val trackCount: Int,
    val playCount: Long,
    val creatorName: String,
    val owned: Boolean,
    val favorite: Boolean = false,
)

@Serializable
internal data class NeteaseCreatePlaylistResponse(
    val code: Int = 0,
    val message: String = "",
    val msg: String = "",
    val playlist: NeteasePlaylist? = null,
)

data class QrLoginTicket(val key: String, val url: String)

sealed interface QrLoginResult {
    data object Waiting : QrLoginResult
    data object Scanned : QrLoginResult
    data object Expired : QrLoginResult
    data class Success(val profile: NeteaseSessionProfile) : QrLoginResult
    data class Failed(val message: String) : QrLoginResult
}

internal data class CachedNeteaseDailySongs(
    val date: LocalDate,
    val loadedAt: Long,
    val songs: List<Song>,
    val accountId: String,
    val detailsReady: Boolean = true,
)
