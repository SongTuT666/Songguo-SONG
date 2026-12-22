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

internal fun parseNeteaseExclusiveRecommendedPlaylists(root: JsonObject): List<NeteaseRecommendedPlaylist> =
    parseNeteaseRecommendedPlaylistRows(root, includeDataArray = true, fallbackReasonToCopywriter = true)

private fun parseNeteaseRecommendedPlaylistRows(
    root: JsonObject,
    includeDataArray: Boolean,
    fallbackReasonToCopywriter: Boolean,
): List<NeteaseRecommendedPlaylist> {
    val code = (root["code"] as? JsonPrimitive)?.intOrNull
    if (code != null && code != 200) return emptyList()
    val rows = (if (includeDataArray) root["data"] as? JsonArray else null)
        ?: (root["recommend"] as? JsonArray)
        ?: (root["result"] as? JsonArray)
        ?: return emptyList()
    return rows.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val id = (obj["id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L } ?: return@mapNotNull null
        val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
            ?: return@mapNotNull null
        val rawCover = (obj["picUrl"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["coverImgUrl"] as? JsonPrimitive)?.contentOrNull
            ?: ""
        val cover = if (rawCover.startsWith("http://")) "https://${rawCover.removePrefix("http://")}" else rawCover
        val trackCount = (obj["trackCount"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0) ?: 0
        val playCount = (obj["playcount"] as? JsonPrimitive)?.longOrNull
            ?: (obj["playCount"] as? JsonPrimitive)?.longOrNull
            ?: (obj["playCount"] as? JsonPrimitive)?.doubleOrNull?.toLong()
            ?: (obj["playcount"] as? JsonPrimitive)?.doubleOrNull?.toLong()
            ?: 0L
        val rawCopywriter = (obj["copywriter"] as? JsonPrimitive)?.contentOrNull?.trim()
        val copywriter = if (fallbackReasonToCopywriter) {
            rawCopywriter?.takeIf(String::isNotEmpty)
                ?: (obj["reason"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        } else {
            rawCopywriter.orEmpty()
        }
        val creatorName = ((obj["creator"] as? JsonObject)?.get("nickname") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        NeteaseRecommendedPlaylist(
            id = id,
            name = name,
            coverUrl = cover,
            trackCount = trackCount,
            playCount = playCount.coerceAtLeast(0L),
            copywriter = copywriter,
            creatorName = creatorName,
        )
    }.distinctBy(NeteaseRecommendedPlaylist::id)
}

internal fun parseNeteaseHomepageNextCursor(root: JsonObject): String? {
    val data = root["data"] as? JsonObject ?: return null
    val hasMore = (data["hasMore"] as? JsonPrimitive)?.contentOrNull?.equals("true", ignoreCase = true) == true
    if (!hasMore) return null
    return (data["cursor"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
}

private fun parseHomepageCreativeResources(
    block: JsonObject,
    predicate: (Long, String) -> Boolean = { _, _ -> true },
): List<NeteaseRecommendedPlaylist> {
    val creatives = block["creatives"] as? JsonArray ?: return emptyList()
    val results = LinkedHashMap<Long, NeteaseRecommendedPlaylist>()
    for (creativeEl in creatives) {
        val creative = creativeEl as? JsonObject ?: continue
        val creativeUi = creative["uiElement"] as? JsonObject
        val resources = creative["resources"] as? JsonArray
        val candidates = if (!resources.isNullOrEmpty()) {
            resources.mapNotNull { it as? JsonObject }
        } else {
            listOf(creative)
        }
        for (res in candidates) {
            val id = (res["resourceId"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                ?: (res["resourceId"] as? JsonPrimitive)?.longOrNull
                ?: (creative["creativeId"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                ?: (creative["creativeId"] as? JsonPrimitive)?.longOrNull
                ?: continue
            if (id <= 0L) continue
            val ui = (res["uiElement"] as? JsonObject) ?: creativeUi
            val rawTitle = ((ui?.get("mainTitle") as? JsonObject)?.get("title") as? JsonPrimitive)
                ?.contentOrNull?.trim()
                ?: ((creativeUi?.get("mainTitle") as? JsonObject)?.get("title") as? JsonPrimitive)
                    ?.contentOrNull?.trim()
                ?: continue
            if (rawTitle.isBlank() || !predicate(id, rawTitle)) continue
            val rawSubTitle = ((ui?.get("subTitle") as? JsonObject)?.get("title") as? JsonPrimitive)
                ?.contentOrNull?.trim().orEmpty()
            val (displayName, copywriter) = splitNeteaseRadarTitle(rawTitle, rawSubTitle)
            val rawCover = ((ui?.get("image") as? JsonObject)?.get("imageUrl") as? JsonPrimitive)?.contentOrNull
                ?: ((creativeUi?.get("image") as? JsonObject)?.get("imageUrl") as? JsonPrimitive)?.contentOrNull
                ?: ""
            val cover = if (rawCover.startsWith("http://")) "https://${rawCover.removePrefix("http://")}" else rawCover
            val ext = res["resourceExtInfo"] as? JsonObject
            val playCount = (ext?.get("playCount") as? JsonPrimitive)?.longOrNull
                ?: (ext?.get("playCount") as? JsonPrimitive)?.doubleOrNull?.toLong()
                ?: 0L
            val trackCount = (ext?.get("songCount") as? JsonPrimitive)?.intOrNull
                ?: (ext?.get("trackCount") as? JsonPrimitive)?.intOrNull
                ?: 0
            results.putIfAbsent(
                id,
                NeteaseRecommendedPlaylist(
                    id = id,
                    name = displayName,
                    coverUrl = cover,
                    trackCount = trackCount.coerceAtLeast(0),
                    playCount = playCount.coerceAtLeast(0L),
                    copywriter = copywriter,
                    creatorName = "",
                ),
            )
        }
    }
    return results.values.toList()
}

private fun splitNeteaseRadarTitle(rawTitle: String, fallbackSubTitle: String): Pair<String, String> {
    val barIdx = rawTitle.lastIndexOf('|')
    if (barIdx in 1 until rawTitle.lastIndex) {
        val left = rawTitle.substring(0, barIdx).trim()
        val right = rawTitle.substring(barIdx + 1).trim()
        if (right.contains("雷达") && left.isNotBlank()) {
            return right to left
        }
    }
    return rawTitle to fallbackSubTitle
}

internal fun parseNeteaseRadarPlaylists(root: JsonObject): List<NeteaseRecommendedPlaylist> {
    val code = (root["code"] as? JsonPrimitive)?.intOrNull
    if (code != null && code != 200) return emptyList()
    val blocks = ((root["data"] as? JsonObject)?.get("blocks") as? JsonArray) ?: return emptyList()
    val merged = LinkedHashMap<Long, NeteaseRecommendedPlaylist>()
    for (blockEl in blocks) {
        val block = blockEl as? JsonObject ?: continue
        val blockCode = (block["blockCode"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val blockTitle = (((block["uiElement"] as? JsonObject)?.get("subTitle") as? JsonObject)?.get("title") as? JsonPrimitive)
            ?.contentOrNull.orEmpty()
        val isRadarBlock = blockCode == "HOMEPAGE_BLOCK_MGC_PLAYLIST" ||
            blockCode.contains("RADAR", ignoreCase = true) ||
            blockTitle.contains("雷达歌单")
        if (!isRadarBlock) continue
        parseHomepageCreativeResources(block).forEach { merged.putIfAbsent(it.id, it) }
    }
    return merged.values.toList()
}

internal fun parseNeteasePrivateRadarFromHomepage(root: JsonObject): NeteaseRecommendedPlaylist? {
    val code = (root["code"] as? JsonPrimitive)?.intOrNull
    if (code != null && code != 200) return null
    val blocks = ((root["data"] as? JsonObject)?.get("blocks") as? JsonArray) ?: return null
    for (blockEl in blocks) {
        val block = blockEl as? JsonObject ?: continue
        val hit = parseHomepageCreativeResources(block) { id, title ->
            id == 3_136_952_023L || title.endsWith("私人雷达")
        }.firstOrNull()
        if (hit != null) return hit
    }
    return null
}

internal fun parseNeteaseRecommendedPlaylists(root: JsonObject): List<NeteaseRecommendedPlaylist> =
    parseNeteaseRecommendedPlaylistRows(root, includeDataArray = false, fallbackReasonToCopywriter = false)

internal fun parseNeteasePersonalFmSongs(root: JsonObject, json: Json): List<Song> {
    val code = (root["code"] as? JsonPrimitive)?.intOrNull
    if (code != 200) return emptyList()
    val rows = root["data"] as? JsonArray ?: return emptyList()
    return rows.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        runCatching {
            com.songguomusic.app.data.remote.catalog.parseNeteaseCatalogSong(obj, json)
        }.getOrNull()
    }.distinctBy(Song::stableKey)
}

internal fun parseNeteaseHeartbeatSongs(root: JsonObject, json: Json): List<Song> {
    val code = (root["code"] as? JsonPrimitive)?.intOrNull
    if (code != 200) return emptyList()
    val rows = root["data"] as? JsonArray ?: return emptyList()
    return rows.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val songObj = (obj["songInfo"] as? JsonObject) ?: obj
        runCatching {
            com.songguomusic.app.data.remote.catalog.parseNeteaseCatalogSong(songObj, json)
        }.getOrNull()
    }.distinctBy(Song::stableKey)
}
