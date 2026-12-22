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

internal enum class KugouPlaylistCategory { CREATED, COLLECTED, UNKNOWN }

internal data class KugouPlaylistRow(
    val item: JsonObject,
    val category: KugouPlaylistCategory,
)

/** Mirrors Kugou's v7 catalog shape while retaining the order returned by the service. */
internal fun extractKugouPlaylistRows(root: JsonObject): List<KugouPlaylistRow> {
    val data = root["data"] as? JsonObject ?: root
    val direct = data["info"]
    val rows = mutableListOf<KugouPlaylistRow>()
    var foundList = false
    fun append(container: JsonObject, key: String, category: KugouPlaylistCategory) {
        val value = container[key] ?: return
        val items = value as? JsonArray ?: error("酷狗歌单目录格式异常，请刷新后重试")
        foundList = true
        items.forEach { raw ->
            val item = raw as? JsonObject ?: error("酷狗歌单目录含有无法识别的条目")
            rows.add(KugouPlaylistRow(item, category))
        }
    }
    if (direct is JsonArray) {
        append(data, "info", KugouPlaylistCategory.CREATED)
    } else {
        val info = if (direct == null) data else direct as? JsonObject ?: error("酷狗歌单目录格式异常")
        append(info, "collect", KugouPlaylistCategory.COLLECTED)
        append(info, "love", KugouPlaylistCategory.CREATED)
        append(info, "self", KugouPlaylistCategory.CREATED)
        append(info, "list", KugouPlaylistCategory.UNKNOWN)
        if (info !== data) append(data, "list", KugouPlaylistCategory.UNKNOWN)
        val legacy = (root["plist"] as? JsonObject)?.get("list") as? JsonObject
        legacy?.let { append(it, "info", KugouPlaylistCategory.COLLECTED) }
    }
    check(foundList) { "酷狗歌单目录响应缺少列表，请刷新后重试" }
    return rows
}

/** Kugou cloud lists are returned oldest-first; the reference client presents newest-first. */
internal fun <T> kugouDisplayOrder(rows: List<T>): List<T> = rows.asReversed()

/** User-facing order: 我喜欢, 默认收藏, then every other catalog row in reverse service order. */
internal fun orderKugouPlaylists(rows: List<PlatformPlaylist>): List<PlatformPlaylist> {
    fun PlatformPlaylist.defaultType() = platformData["is_def"]?.toIntOrNull()
    val liked = rows.filter { it.defaultType() == 2 }
    val defaultCollection = rows.filter { it.defaultType() == 1 }
    val others = rows.filter { it.defaultType() !in setOf(1, 2) }.asReversed()
    return liked + defaultCollection + others
}

private val KUGOU_COLLECTION_LIST_ID_REGEX = Regex("collection_\\d+_\\d+_(\\d+)_\\d+")
private val KUGOU_HTML_OUTPUT_REGEX = Regex("window\\.\\\$output\\s*=\\s*(\\{.*?\\})\\s*;\\s*</script>", setOf(RegexOption.DOT_MATCHES_ALL))
private val KUGOU_SENSITIVE_PARAM_REGEX = Regex("(?i)(token|signature|cookie)=[^&;\\s]+")
internal fun parseKugouCloudListId(value: String): String {
    val id = value.trim()
    if (id.isEmpty()) return ""
    if (id.all(Char::isDigit)) return id
    return KUGOU_COLLECTION_LIST_ID_REGEX
        .find(id)?.groupValues?.getOrNull(1).orEmpty()
}

/**
 * Returns the per-user cloud-list id accepted by Kugou's mutation endpoints.
 * `list_create_listid` is the creator-side id for a collected playlist and must
 * never override the current account's `listid`.
 */
internal fun kugouAccountListId(item: JsonObject, category: KugouPlaylistCategory): String {
    fun primitive(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    fun nonZero(key: String) = primitive(key).takeIf { it.isNotBlank() && it != "0" }

    nonZero("listid")?.let { return it }
    nonZero("list_id")?.let { return it }

    val wireType = primitive("type").toIntOrNull() ?: primitive("list_type").toIntOrNull()
    val created = wireType == 0 || (wireType == null && category == KugouPlaylistCategory.CREATED)
    return if (created) nonZero("list_create_listid").orEmpty() else ""
}

/** Stable identity key for deduplicating Kugou cloud-list entries across paginated reads. */
internal fun kugouCatalogRowIdentity(item: JsonObject, category: KugouPlaylistCategory): String {
    fun primitive(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val listId = kugouAccountListId(item, category)
    if (listId.isNotBlank()) return "list:$listId"
    val globalId = primitive("global_collection_id").ifBlank { primitive("global_specialid") }
    if (globalId.isNotBlank()) return "global:$globalId"
    val source = primitive("source")
    if (source == "2") {
        kugouCollectedAlbumId(item)?.let { return "album:$it" }
    }
    val specialId = primitive("specialid").takeUnless { it == "0" }.orEmpty()
    if (specialId.isNotBlank()) return "special:$specialId"
    return "raw:${source}:${primitive("name")}:${primitive("list_create_listid")}"
}

/**
 * Pure Kugou cloud-list row parser for playlists (excludes album rows and soft-deleted rows).
 * Treats `list_create_userid == "0"` as self/unspecified so self-created playlists are never
 * misclassified out of "我的歌单" into collected playlists.
 */
internal fun parseKugouPlaylistRow(
    row: KugouPlaylistRow,
    ownerUserId: String,
    cloudPrefix: String = "cloudlist:",
    normalizeCover: (String?) -> String = { it.orEmpty() },
): PlatformPlaylist? {
    val item = row.item
    if (isKugouDeletedCatalogItem(item) || isKugouAlbumCollection(item)) return null
    fun textField(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        (item[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
    }
    fun longField(vararg keys: String): Long? = keys.firstNotNullOfOrNull { key ->
        (item[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toLongOrNull()
    }
    val globalCollectionId = textField("global_collection_id")
    val accountListId = kugouAccountListId(item, row.category)
    val creatorListId = textField("list_create_listid")?.takeUnless { it == "0" }
    val specialId = textField("specialid")?.takeUnless { it == "0" }
        ?: textField("global_specialid")
        ?: globalCollectionId
    val name = textField("name", "specialname", "listname") ?: return null
    val favorite = isKugouMyFavoritePlaylist(item)
    val wireType = longField("type", "list_type")?.toInt()
    val creatorId = textField(
        "list_create_userid", "create_userid", "creator_userid", "user_id", "userid", "uid",
    )?.filter(Char::isDigit)?.takeIf { it.isNotBlank() && it.any { c -> c != '0' } }.orEmpty()
    val owned = when {
        favorite -> true
        creatorId.isNotBlank() -> creatorId == ownerUserId
        wireType != null -> wireType == 0
        row.category == KugouPlaylistCategory.CREATED -> true
        row.category == KugouPlaylistCategory.COLLECTED -> false
        else -> accountListId.isNotBlank() && globalCollectionId.isNullOrBlank()
    }
    val writableListId = accountListId.takeIf { owned && it.isNotBlank() }
    val id = writableListId?.let { "$cloudPrefix$it" }
        ?: specialId
        ?: accountListId.takeIf(String::isNotBlank)?.let { "$cloudPrefix$it" }
        ?: return null
    val creator = textField("list_create_username", "username", "nickname", "creator_name").orEmpty()
    val count = longField("count", "songcount", "song_count")?.toInt()?.coerceAtLeast(0) ?: 0
    return PlatformPlaylist(
        MusicSource.KUGOU,
        id,
        name,
        count,
        normalizeCover(textField("pic", "imgurl")),
        writable = writableListId != null,
        platformData = buildMap {
            writableListId?.let { put("listid", it) }
            if (accountListId.isNotBlank()) put("account_listid", accountListId)
            creatorListId?.let { put("list_create_listid", it) }
            specialId?.let { put("specialid", it) }
            globalCollectionId?.let { put("global_collection_id", it) }
            textField("is_def")?.let { put("is_def", it) }
            put("category", if (owned) "created" else "collected")
        },
        owned = owned,
        creatorName = creator,
        favorite = owned && favorite,
    )
}

/**
 * Paginates Kugou's unified cloud-list catalogue across all pages (`page = 1, 2, ...`), advancing
 * by reported `total` when present so a server-filtered intermediate page (`rows.size < pageSize`)
 * never truncates later playlists, while stopping cleanly on empty pages, repeated pages
 * (`addedInPage == 0`), or [maxPages].
 */
internal suspend fun loadAllKugouCatalogPages(
    pageSize: Int = 50,
    maxPages: Int = 60,
    fetchPage: suspend (page: Int) -> JsonObject,
): List<KugouPlaylistRow> {
    val collected = mutableListOf<KugouPlaylistRow>()
    val seenKeys = mutableSetOf<String>()
    var page = 1
    while (page <= maxPages) {
        val root = fetchPage(page)
        val rows = extractKugouPlaylistRows(root)
        var addedInPage = 0
        for (row in rows) {
            val identity = kugouCatalogRowIdentity(row.item, row.category)
            if (seenKeys.add(identity)) {
                collected.add(row)
                addedInPage++
            }
        }
        if (rows.isEmpty() || addedInPage == 0) break
        val data = root["data"] as? JsonObject
        val total = listOf("total", "num", "list_count").firstNotNullOfOrNull { key ->
            (data?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        }
        val hasMore = if (total != null) page * pageSize < total else rows.size >= pageSize
        if (!hasMore) break
        page++
    }
    return collected
}

internal const val KUGOU_SONG_PAGE_SIZE = 300
internal const val KUGOU_SONG_MAX_PAGES = 40
internal const val KUGOU_SONG_MAX_ITEMS = KUGOU_SONG_PAGE_SIZE * KUGOU_SONG_MAX_PAGES

/**
 * Pure pagination policy for Kugou playlist track endpoints (`v4/get_list_all_file`,
 * `pubsongs/v2/get_other_list_file_nofilt`, `api/v3/special/song`).
 *
 * When a positive server [total] is reported, continue while the cursor/page has not reached
 * [total] even if an intermediate page returns fewer than [pageSize] rows due to filtered tracks.
 */
internal fun shouldContinueKugouSongPagination(
    cursorEnd: Int,
    pageNum: Int,
    pageSize: Int,
    pageRowsSize: Int,
    total: Int,
    previousPageKeys: List<String>,
    currentPageKeys: List<String>,
    maxPages: Int = KUGOU_SONG_MAX_PAGES,
    maxItems: Int = KUGOU_SONG_MAX_ITEMS,
): Boolean {
    if (pageNum <= 0 || pageSize <= 0 || pageNum >= maxPages || cursorEnd >= maxItems || pageRowsSize <= 0) return false
    if (previousPageKeys.isNotEmpty() && currentPageKeys == previousPageKeys) return false
    return if (total > 0) cursorEnd < total else pageRowsSize >= pageSize
}

private fun kugouRawPageKeys(rows: List<JsonElement>): List<String> = rows.mapNotNull { el ->
    val obj = el as? JsonObject ?: return@mapNotNull null
    listOf("fileid", "file_id", "hash", "Hash", "mixsongid", "MixSongID", "audio_id", "filename", "name")
        .firstNotNullOfOrNull { key -> (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
}

/** Only `is_def=2` identifies Kugou's account-level "我喜欢" cloudlist. */
internal fun isKugouMyFavoritePlaylist(item: JsonObject): Boolean {
    val isDef = (item["is_def"] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()
    return isDef == 2
}

internal sealed interface KugouTokenRefreshOutcome {
    data class Refreshed(val cookie: String) : KugouTokenRefreshOutcome
    data object Expired : KugouTokenRefreshOutcome
    data object Unavailable : KugouTokenRefreshOutcome
}
private const val KUGOU_DEFAULT_TOKEN_REFRESH_SEC = 24 * 3600L
internal val KUGOU_AUTH_EXPIRED_CODES = setOf(20017L, 20018L, 34175L)
private val KUGOU_TOKEN_REFRESH_EXPIRED_CODES = setOf(20011L, 20012L, 20017L, 20018L, 34175L)
/** Detects Kugou API responses explicitly reporting an invalid or expired login token. */
internal fun isKugouAuthExpired(root: JsonObject?): Boolean {
    if (root == null) return false
    val data = root["data"] as? JsonObject
    val codes = listOfNotNull(
        (root["error_code"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
        (root["errcode"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
        (root["errno"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
        (data?.get("error_code") as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
        (data?.get("errcode") as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
    )
    return codes.any { it in KUGOU_AUTH_EXPIRED_CODES }
}

/** Returns true when a stored Kugou session has a refresh timestamp older than 24 hours. */
internal fun isKugouTokenNearExpiry(
    cookie: String?,
    nowSec: Long = System.currentTimeMillis() / 1_000L,
): Boolean {
    if (cookie.isNullOrBlank()) return false
    if (runCatching { kugouAuth(cookie) }.getOrNull() == null) return false
    val values = cookieMap(cookie)
    val refreshedRaw = listOf("kg_token_refreshed_at", "token_create_time")
        .firstNotNullOfOrNull { values[it]?.trim()?.toLongOrNull() }
        ?: return false
    val refreshedSec = if (refreshedRaw > 10_000_000_000L) refreshedRaw / 1_000L else refreshedRaw
    return refreshedSec > 0L && nowSec >= refreshedSec + KUGOU_DEFAULT_TOKEN_REFRESH_SEC
}

internal data class KugouTokenRefreshPayload(
    val body: JsonObject,
    val tempKey: String,
    val edition: KugouClientEdition,
    val auth: KugouAuth,
    val nowSec: Long,
)

private const val KUGOU_STD_P3_KEY = "90b8382a1bb4ccdcf063102053fd75b8"
private const val KUGOU_STD_P3_IV = "f063102053fd75b8"
private const val KUGOU_LITE_P3_KEY = "c24f74ca2820225badc01946dba4fdf7"
private const val KUGOU_LITE_P3_IV = "adc01946dba4fdf7"
private const val KUGOU_LITE_T1_KEY = "5e4ef500e9597fe004bd09a46d8add98"
private const val KUGOU_LITE_T1_IV = "04bd09a46d8add98"
private const val KUGOU_LITE_T2_KEY = "fd14b35e3f81af3817a20ae7adae7020"
private const val KUGOU_LITE_T2_IV = "17a20ae7adae7020"
private const val KUGOU_TEMP_KEY_CHARS = "0123456789abcdefghijklmnopqrstuvwxyz"

private fun kugouAesCbcEncryptHex(plainText: String, keyUtf8: String, ivUtf8: String): String {
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(
        Cipher.ENCRYPT_MODE,
        SecretKeySpec(keyUtf8.toByteArray(Charsets.UTF_8), "AES"),
        IvParameterSpec(ivUtf8.toByteArray(Charsets.UTF_8)),
    )
    return cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal fun decryptKugouSecuParams(secuParamsHex: String, tempKey: String): String? {
    val cleanHex = secuParamsHex.trim()
    if (cleanHex.isEmpty() || cleanHex.length % 2 != 0) return null
    return runCatching {
        val bytes = ByteArray(cleanHex.length / 2) { idx ->
            cleanHex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
        val keyMd5 = utilMd5Hex(tempKey)
        val aesKey = keyMd5.substring(0, 32).toByteArray(Charsets.UTF_8)
        val aesIv = keyMd5.substring(16, 32).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(aesIv))
        String(cipher.doFinal(bytes), Charsets.UTF_8).trim()
    }.getOrNull()?.takeIf(String::isNotEmpty)
}

internal fun buildKugouTokenRefreshPayload(
    cookie: String,
    nowMs: Long = System.currentTimeMillis(),
    tempKeyOverride: String? = null,
): KugouTokenRefreshPayload? {
    val auth = runCatching { kugouAuth(cookie) }.getOrNull() ?: return null
    val values = cookieMap(cookie)
    val nowSec = nowMs / 1_000L
    val isLite = auth.edition == KugouClientEdition.CONCEPT
    val tempKey = tempKeyOverride ?: run {
        val random = SecureRandom()
        CharArray(16) { KUGOU_TEMP_KEY_CHARS[random.nextInt(KUGOU_TEMP_KEY_CHARS.length)] }.concatToString()
    }
    val paramsAesKey = utilMd5Hex(tempKey)
    val paramsHex = kugouAesCbcEncryptHex("{}", paramsAesKey.substring(0, 32), paramsAesKey.substring(16, 32))
    val p3Plain = buildJsonObject {
        put("clienttime", nowSec)
        put("token", auth.token)
    }.toString()
    val p3Hex = kugouAesCbcEncryptHex(
        p3Plain,
        if (isLite) KUGOU_LITE_P3_KEY else KUGOU_STD_P3_KEY,
        if (isLite) KUGOU_LITE_P3_IV else KUGOU_STD_P3_IV,
    )
    val pkPlain = buildJsonObject {
        put("clienttime_ms", nowMs)
        put("key", tempKey)
    }.toString().toByteArray(Charsets.UTF_8)
    if (pkPlain.size > 128) return null
    val pkHex = Cipher.getInstance("RSA/ECB/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, auth.edition.devicePublicKey())
        doFinal(pkPlain.copyOf(128))
    }.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    val guid = values["KUGOU_API_GUID"].orEmpty()
    val mac = values["KUGOU_API_MAC"].orEmpty()
    val dev = values["KUGOU_API_DEV"].orEmpty()
    val existingT1 = values["t1"].orEmpty()
    val body = buildJsonObject {
        put("dfid", auth.dfid)
        put("p3", p3Hex)
        put("plat", 1)
        if (isLite) {
            val t1Plain = if (existingT1.isNotBlank()) "$existingT1|$nowMs" else "|$nowMs"
            val t2Plain = "$guid|0f607264fc6318a92b9e13c65db7cd3c|$mac|$dev|$nowMs"
            put("t1", kugouAesCbcEncryptHex(t1Plain, KUGOU_LITE_T1_KEY, KUGOU_LITE_T1_IV))
            put("t2", kugouAesCbcEncryptHex(t2Plain, KUGOU_LITE_T2_KEY, KUGOU_LITE_T2_IV))
        } else {
            put("t1", 0)
            put("t2", 0)
        }
        put("t3", "MCwwLDAsMCwwLDAsMCwwLDA=")
        put("pk", pkHex)
        put("params", paramsHex)
        put("userid", auth.userId)
        put("clienttime_ms", nowMs)
        if (isLite && dev.isNotBlank()) put("dev", dev)
    }
    return KugouTokenRefreshPayload(body, tempKey, auth.edition, auth, nowSec)
}

internal fun mergeRefreshedKugouCookies(
    existingCookie: String,
    refreshedData: JsonObject,
    decryptedSecuParams: String?,
    jsonParser: Json = Json { ignoreUnknownKeys = true },
    nowSec: Long = System.currentTimeMillis() / 1_000L,
): String? {
    val merged = cookieMap(existingCookie).toMutableMap()
    val secuObj = decryptedSecuParams?.let { text ->
        runCatching { jsonParser.parseToJsonElement(text) as? JsonObject }.getOrNull()
    }
    val newToken = secuObj?.get("token")?.let { (it as? JsonPrimitive)?.contentOrNull?.trim() }
        ?.takeIf(String::isNotBlank)
        ?: decryptedSecuParams?.takeIf { !it.startsWith("{") && !it.startsWith("[") }
        ?: (refreshedData["token"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
        ?: return null
    secuObj?.forEach { (k, v) ->
        (v as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)?.let { merged[k] = it }
    }
    merged["token"] = newToken
    merged["t"] = newToken
    (refreshedData["t1"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)?.let { merged["t1"] = it }
    (refreshedData["vip_type"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)?.let { merged["vip_type"] = it }
    (refreshedData["vip_token"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)?.let { merged["vip_token"] = it }
    merged["kg_token_refreshed_at"] = nowSec.toString()
    return merged.entries
        .filter { (k, v) -> k.isNotBlank() && v.isNotBlank() }
        .joinToString("; ") { (k, v) -> "$k=$v" }
}

/** Kugou Android requests sign sorted query pairs followed by the exact JSON body. */
internal fun kugouAndroidSignature(params: Map<String, String>, body: String, salt: String): String {
    val signText = params.entries.sortedBy { it.key }.joinToString("") { "${it.key}=${it.value}" }
    return MessageDigest.getInstance("MD5")
        .digest("$salt$signText$body$salt".toByteArray())
        .joinToString("") { "%02x".format(it) }
}

internal fun kugouApiResponseSucceeded(root: JsonObject): Boolean {
    val data = root["data"] as? JsonObject
    val statusPrim = root["status"] as? JsonPrimitive
    val status = statusPrim?.longOrNull ?: statusPrim?.contentOrNull?.toLongOrNull()
    val dataStatusPrim = data?.get("status") as? JsonPrimitive
    val dataStatus = dataStatusPrim?.longOrNull ?: dataStatusPrim?.contentOrNull?.toLongOrNull()
    val errorCode = listOf("error_code", "errcode", "errorCode").firstNotNullOfOrNull { key ->
        val p1 = root[key] as? JsonPrimitive
        val p2 = data?.get(key) as? JsonPrimitive
        p1?.longOrNull ?: p1?.contentOrNull?.toLongOrNull()
            ?: p2?.longOrNull ?: p2?.contentOrNull?.toLongOrNull()
    }
    val explicitSuccess = status == 1L || status == 200L ||
        dataStatus == 1L || dataStatus == 200L
    return explicitSuccess && (errorCode == null || errorCode == 0L)
}

/** Confirms Kugou Concept daily check-in on explicit success or already-claimed (131001). */
internal fun classifyKugouDailyCheckInResponse(httpOk: Boolean, root: JsonObject?): Boolean {
    if (!httpOk || root == null) return false
    val statusPrim = root["status"] as? JsonPrimitive
    val status = statusPrim?.longOrNull ?: statusPrim?.contentOrNull?.toLongOrNull()
    val code = listOf("error_code", "errcode", "err_code", "errorCode").firstNotNullOfOrNull { key ->
        val p = root[key] as? JsonPrimitive
        p?.longOrNull ?: p?.contentOrNull?.toLongOrNull()
    } ?: 0L
    return code == 131001L || (status in setOf(1L, 200L) && code in setOf(0L, 200L))
}

/**
 * Confirms Kugou Concept daily VIP upgrade (`/youth/v1/listen_song/upgrade_vip_reward`).
 * Treats explicit success as well as already-upgraded codes (20030 / 131001 / 297002, even on
 * gateway 502 envelopes) and Chinese already-claimed messages as confirmed, while rejecting 20028
 * secondary-verification challenges.
 */
internal fun classifyKugouConceptUpgradeResponse(httpOk: Boolean, root: JsonObject?): Boolean {
    if (root == null) return false
    val statusPrim = root["status"] as? JsonPrimitive
    val status = statusPrim?.longOrNull ?: statusPrim?.contentOrNull?.toLongOrNull()
    val code = listOf("error_code", "errcode", "err_code", "errorCode").firstNotNullOfOrNull { key ->
        val p = root[key] as? JsonPrimitive
        p?.longOrNull ?: p?.contentOrNull?.toLongOrNull()
    }
    if (code == 20028L) return false
    if (code in setOf(20030L, 131001L, 297002L)) return true
    val msg = listOf("error_msg", "errmsg", "msg", "message").firstNotNullOfOrNull { key ->
        (root[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
    }.orEmpty()
    if (msg.isNotEmpty() && listOf("已升级", "已领取", "已签到", "升级过", "已是", "already").any {
            msg.contains(it, ignoreCase = true)
        }
    ) {
        return true
    }
    return httpOk && status in setOf(1L, 200L) && (code == null || code in setOf(0L, 200L))
}

/**
 * Parses Kugou's union_vip / roleinfo payload into an authentic Kugou membership tier:
 * `超级VIP` (`qvip` / Standard `svip`) > `豪华VIP` (`dvip`) > `概念VIP` (Concept `svip`) > `畅听VIP` (`tvip`) > `音乐包` (`mvip`).
 */
internal fun parseKugouVipTier(root: JsonObject, edition: KugouClientEdition): PlatformVipTier {
    fun JsonObject.num(vararg keys: String): Long? = keys.firstNotNullOfOrNull { key ->
        val p = this[key] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
        p.longOrNull ?: p.contentOrNull?.toLongOrNull()
    }
    fun JsonObject.str(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
    }
    val errorCode = root.num("error_code", "errcode")
    val legacyKnown = root.num("errno") == 0L && (errorCode == null || errorCode == 0L)
    val mobileKnown = root.num("status") in setOf(1L, 200L) && (errorCode == null || errorCode == 0L)
    if (!legacyKnown && !mobileKnown) return PlatformVipTier(known = false, active = false)

    val legacyVip = legacyKnown &&
        (root.num("vipRemains") ?: 0L) > 0L &&
        (root.num("isExpiredMember") ?: 1L) == 0L &&
        (root.num("role") ?: 0L) != 0L
    val data = root["data"] as? JsonObject

    if (edition == KugouClientEdition.STANDARD && mobileKnown) {
        val busiVip = data?.get("busi_vip") as? JsonArray
        val flag = data?.str("is_vip") ?: root.str("is_vip")
        val standardActiveFromFlag = flag in setOf("1", "true")
        val busiRank = resolveKugouBusiVipBest(busiVip, edition)
        if (busiRank != null) {
            return PlatformVipTier(known = true, active = true, vipType = busiRank.third, label = busiRank.first, tier = busiRank.second)
        }
        if (flag == null) return PlatformVipTier(known = false, active = false)
        if (!standardActiveFromFlag) return PlatformVipTier(known = true, active = false)
        val rawVipType = (data?.num("vip_type", "vipType", "svip_level") ?: root.num("vip_type", "vipType") ?: 0L).toInt()
        val (label, tier) = if (rawVipType >= 6) "超级VIP" to 3 else "豪华VIP" to 2
        return PlatformVipTier(known = true, active = true, vipType = rawVipType.coerceAtLeast(1), label = label, tier = tier)
    }

    val busiVip = data?.get("busi_vip") as? JsonArray
    if (busiVip != null) {
        val best = resolveKugouBusiVipBest(busiVip, edition)
        if (best != null) {
            return PlatformVipTier(known = true, active = true, vipType = best.third, label = best.first, tier = best.second)
        }
        val topIsVip = data.num("is_vip") == 1L || root.num("is_vip") == 1L
        if (legacyVip || topIsVip) {
            val rawVipType = (data.num("vip_type", "vipType") ?: root.num("vip_type", "vipType") ?: 0L).toInt()
            val (label, tier) = when {
                edition == KugouClientEdition.CONCEPT && rawVipType >= 6 -> "概念VIP" to 2
                edition == KugouClientEdition.CONCEPT -> "畅听VIP" to 1
                rawVipType >= 6 -> "超级VIP" to 3
                else -> "豪华VIP" to 2
            }
            return PlatformVipTier(known = true, active = true, vipType = rawVipType.coerceAtLeast(1), label = label, tier = tier)
        }
        return PlatformVipTier(known = true, active = false)
    }

    if (legacyVip) {
        val role = (root.num("role") ?: 0L).toInt()
        val (label, tier) = when {
            role >= 6 -> "超级VIP" to 3
            edition == KugouClientEdition.CONCEPT -> "概念VIP" to 2
            else -> "豪华VIP" to 2
        }
        return PlatformVipTier(known = true, active = true, vipType = role.coerceAtLeast(1), label = label, tier = tier)
    }

    val topVipType = (data?.num("vip_type", "vipType", "viptype", "is_vip", "svip", "vip", "vip_level", "music_vip_level", "union_vip_type")
        ?: root.num("vip_type", "vipType", "viptype", "is_vip", "svip", "vip", "vip_level", "music_vip_level", "union_vip_type")
        ?: 0L).toInt()
    val topFlag = (data?.str("isVip", "is_vip", "vipFlag", "vipflag") ?: root.str("isVip", "is_vip", "vipFlag", "vipflag"))?.lowercase()
    val active = topVipType > 0 || topFlag in setOf("true", "yes", "1")
    if (!active) return PlatformVipTier(known = true, active = false)
    val (label, tier) = when {
        edition == KugouClientEdition.CONCEPT && topVipType >= 6 -> "概念VIP" to 2
        edition == KugouClientEdition.CONCEPT -> "畅听VIP" to 1
        topVipType >= 6 -> "超级VIP" to 3
        else -> "豪华VIP" to 2
    }
    return PlatformVipTier(known = true, active = true, vipType = topVipType.coerceAtLeast(1), label = label, tier = tier)
}

/** Returns Triple(label, badgeTier, vipType) for the highest active Kugou `busi_vip` entry. */
private fun resolveKugouBusiVipBest(
    busiVip: JsonArray?,
    edition: KugouClientEdition,
): Triple<String, Int, Int>? {
    if (busiVip == null) return null
    var bestPriority = -1
    var best: Triple<String, Int, Int>? = null
    for (entry in busiVip) {
        val obj = entry as? JsonObject ?: continue
        val isVipPrim = obj["is_vip"] as? JsonPrimitive
        val active = isVipPrim?.longOrNull == 1L ||
            isVipPrim?.contentOrNull?.equals("1", ignoreCase = true) == true ||
            isVipPrim?.contentOrNull?.equals("true", ignoreCase = true) == true
        if (!active) continue
        val productType = (obj["product_type"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase().orEmpty()
        val entryVipType = (obj["vip_type"] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }?.toInt() ?: 1
        val (priority, candidate) = when (productType) {
            "qvip", "super_vip" -> 50 to Triple("超级VIP", 3, entryVipType.coerceAtLeast(6))
            "dvip", "vip" -> 40 to Triple("豪华VIP", 2, entryVipType.coerceAtLeast(4))
            "svip" -> if (edition == KugouClientEdition.CONCEPT) {
                35 to Triple("概念VIP", 2, entryVipType.coerceAtLeast(6))
            } else {
                50 to Triple("超级VIP", 3, entryVipType.coerceAtLeast(6))
            }
            "tvip" -> 20 to Triple("畅听VIP", 1, entryVipType.coerceAtLeast(1))
            "mvip", "music_pack" -> 10 to Triple("音乐包", 1, entryVipType.coerceAtLeast(1))
            else -> if (edition == KugouClientEdition.CONCEPT) {
                15 to Triple("畅听VIP", 1, entryVipType.coerceAtLeast(1))
            } else {
                25 to Triple("豪华VIP", 2, entryVipType.coerceAtLeast(1))
            }
        }
        if (priority > bestPriority) {
            bestPriority = priority
            best = candidate
        }
    }
    return best
}

/**
 * Normalizes Kugou's inconsistent `relate_goods` quality metadata.
 *
 * Different endpoints return bitrate in either kbps (320/835/1920) or bps
 * (320000/835000/1920000). When a discrete level is present it is more reliable than bitrate.
 */
internal fun classifyKugouRelatedQuality(
    bitrate: Long?,
    level: String?,
): PlaybackQuality? {
    val normalizedLevel = level?.trim()?.lowercase().orEmpty()
    when {
        normalizedLevel.contains("hires") || normalizedLevel.contains("hi-res") ||
            normalizedLevel.contains("res") || normalizedLevel.contains("master") ->
            return PlaybackQuality.HI_RES
        normalizedLevel.contains("flac") || normalizedLevel.contains("lossless") ||
            normalizedLevel == "sq" -> return PlaybackQuality.LOSSLESS
        normalizedLevel.contains("320") || normalizedLevel == "hq" -> return PlaybackQuality.HIGH
        normalizedLevel.contains("128") || normalizedLevel.contains("standard") ||
            normalizedLevel == "std" -> return PlaybackQuality.STANDARD
    }
    normalizedLevel.toLongOrNull()?.takeIf { it > 0L }?.let { numericLevel ->
        return when (numericLevel) {
            1L, 2L -> PlaybackQuality.STANDARD
            3L, 4L -> PlaybackQuality.HIGH
            5L -> PlaybackQuality.LOSSLESS
            else -> PlaybackQuality.HI_RES
        }
    }
    val raw = bitrate?.takeIf { it > 0L } ?: return null
    val kbps = if (raw >= 10_000L) raw / 1_000L else raw
    return when {
        kbps <= 160L -> PlaybackQuality.STANDARD
        kbps <= 400L -> PlaybackQuality.HIGH
        // Standard 16-bit/44.1 kHz stereo FLAC commonly spans 800-1411 kbps;
        // reserve Hi-Res classification for >1550 kbps (24-bit / high sample rate).
        kbps < 1_550L -> PlaybackQuality.LOSSLESS
        else -> PlaybackQuality.HI_RES
    }
}

/** Confirmed complexsearch album metadata only; no playlist/account mutation or cache write. */
internal suspend fun PlatformAccountRepository.searchKugouCatalogAlbumsImpl(query: String, offset: Int, limit: Int): JsonObject {
    val owner = session(MusicSource.KUGOU).first()?.takeIf { it.loggedIn && it.userId.isNotBlank() }
        ?: throw CatalogLoadException("请先登录酷狗音乐后搜索专辑")
    val cookie = try {
        requireCookie(MusicSource.KUGOU, expectedOwner = owner.userId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw CatalogLoadException("酷狗音乐登录状态已变化，请重新搜索")
    }
    val auth = kugouAuth(cookie)
    if (auth.userId != owner.userId) throw CatalogLoadException("酷狗音乐账号已变化，请重新搜索")
    val now = System.currentTimeMillis().div(1000).toString()
    val size = limit.coerceIn(1, 100)
    val params = linkedMapOf(
        "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to auth.edition.appId,
        "clientver" to auth.edition.clientVersion, "clienttime" to now, "token" to auth.token, "userid" to auth.userId,
        "keyword" to query.trim(), "page" to (offset.coerceAtLeast(0).toLong() / size + 1L).toString(),
        "pagesize" to size.toString(), "platform" to "AndroidFilter", "iscorrection" to "1",
        "category" to "1", "sorttype" to "0", "searchsong" to "0",
    )
    params["signature"] = kugouAndroidSignature(params, "", auth.edition.androidSalt)
    val url = Uri.parse("https://gateway.kugou.com/v1/search/album").buildUpon().apply {
        params.forEach { (key, value) -> appendQueryParameter(key, value) }
    }.build().toString()
    val message = "酷狗专辑搜索暂不可用，请确认登录状态后重试"
    val root = executeKugouJson(Request.Builder().url(url).get()
        .header("Cookie", kugouRequestCookie(cookie)).header("User-Agent", KUGOU_ANDROID_UA)
        .header("x-router", "complexsearch.kugou.com").header("dfid", auth.dfid)
        .header("mid", auth.mid).header("clienttime", now).header("kg-rc", "1")
        .build(), message).also { checkKugouApiSuccess(it, message) }
    if (session(MusicSource.KUGOU).first()?.takeIf { it.loggedIn }?.userId != owner.userId) {
        throw CatalogLoadException("酷狗音乐账号已变化，请重新搜索")
    }
    return root
}

internal suspend fun PlatformAccountRepository.claimKugouConceptBenefitIfDue() = kugouBenefitLock.withLock {
    val prefs = context.platformAccountStore.data.first()
    val edition = KugouClientEdition.CONCEPT
    val activeCookie = decryptCookie(prefs, MusicSource.KUGOU)
    val activeEdition = activeCookie.takeIf(String::isNotBlank)?.let(KugouClientEdition::fromCookie)
    val usingActive = activeEdition == edition
    val cookie = when {
        usingActive -> activeCookie
        else -> prefs[Keys.KUGOU_CONCEPT]?.let { decryptPlatformSecretOrEmpty(it) }.orEmpty()
    }
    if (cookie.isBlank()) {
        android.util.Log.i("KugouAccount", "Daily check-in skipped: no Concept session (activeEdition=$activeEdition)")
        return@withLock
    }
    val auth = runCatching { kugouAuth(cookie) }.getOrNull() ?: run {
        android.util.Log.w("KugouAccount", "Daily check-in skipped: Concept cookie incomplete")
        return@withLock
    }
    val day = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()
    val marker = "${utilMd5Hex(auth.userId)}:$day"
    var baseClaimed = marker in prefs[Keys.KUGOU_BENEFIT_ATTEMPTS].orEmpty()
    var upgradedToday = marker in prefs[Keys.KUGOU_CONCEPT_VIP_UPGRADE_DAYS].orEmpty()
    if (baseClaimed && upgradedToday) {
        android.util.Log.i("KugouAccount", "Daily check-in and Concept VIP upgrade already confirmed for $day")
        return@withLock
    }
    val network = context.getSystemService(ConnectivityManager::class.java)
    if (network?.getNetworkCapabilities(network.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) {
        android.util.Log.w("KugouAccount", "Daily check-in skipped: no active internet capability")
        return@withLock
    }
    var anyConfirmed = false
    val nowMs = System.currentTimeMillis()
    if (!baseClaimed && (kugouBenefitRetryAfterMs[marker] ?: 0L) <= nowMs) {
        val now = (nowMs / 1000).toString()
        val params = linkedMapOf(
            "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to edition.appId,
            "clientver" to edition.clientVersion, "clienttime" to now, "token" to auth.token,
            "userid" to auth.userId, "source_id" to "90139", "receive_day" to day,
        )
        params["signature"] = kugouAndroidSignature(params, "", edition.androidSalt)
        val url = "https://gateway.kugou.com/youth/v1/recharge/receive_vip_listen_song".toHttpUrl().newBuilder().apply {
            params.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val request = Request.Builder().url(url).post("".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .header("Cookie", kugouRequestCookie(cookie))
            .header("User-Agent", KUGOU_ANDROID_UA).header("dfid", auth.dfid).header("mid", auth.mid)
            .header("clienttime", now).header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F").build()
        val confirmed = try {
            withContext(Dispatchers.IO) {
                albumCollectionWriteClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    val status = root?.firstLong("status")
                    val code = root?.firstLong("error_code", "errcode", "err_code", "errorCode")
                    val ok = classifyKugouDailyCheckInResponse(response.isSuccessful, root)
                    android.util.Log.i("KugouAccount", "Daily check-in http=${response.code} status=$status errorCode=$code confirmed=$ok")
                    ok
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("KugouAccount", "Daily check-in request failed (${failure.javaClass.simpleName})")
            false
        }
        if (confirmed) {
            baseClaimed = true
            anyConfirmed = true
            kugouBenefitRetryAfterMs.remove(marker)
            context.platformAccountStore.edit { current ->
                val kept = current[Keys.KUGOU_BENEFIT_ATTEMPTS].orEmpty().filterTo(mutableSetOf()) { it.endsWith(":$day") }
                kept.add(marker)
                current[Keys.KUGOU_BENEFIT_ATTEMPTS] = kept
            }
        } else {
            kugouBenefitRetryAfterMs[marker] = System.currentTimeMillis() + 3 * 60_000L
        }
    }
    // Step 2 (Concept double check-in, aligned with md3Music): upgrade today's 畅听VIP into 概念VIP.
    val upgradeNowMs = System.currentTimeMillis()
    if (baseClaimed && !upgradedToday && (kugouUpgradeRetryAfterMs[marker] ?: 0L) <= upgradeNowMs) {
        val now = (upgradeNowMs / 1000).toString()
        val upgradeParams = linkedMapOf(
            "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to edition.appId,
            "clientver" to edition.clientVersion, "clienttime" to now, "token" to auth.token,
            "userid" to auth.userId, "kugouid" to auth.userId, "ad_type" to "1",
        )
        upgradeParams["signature"] = kugouAndroidSignature(upgradeParams, "", edition.androidSalt)
        val upgradeUrl = "https://gateway.kugou.com/youth/v1/listen_song/upgrade_vip_reward".toHttpUrl().newBuilder().apply {
            upgradeParams.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val upgradeRequest = Request.Builder().url(upgradeUrl)
            .post("".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .header("Cookie", kugouRequestCookie(cookie))
            .header("User-Agent", KUGOU_ANDROID_UA).header("dfid", auth.dfid).header("mid", auth.mid)
            .header("clienttime", now).header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F").build()
        val upgraded = try {
            withContext(Dispatchers.IO) {
                albumCollectionWriteClient.newCall(upgradeRequest).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    val status = root?.firstLong("status")
                    val code = root?.firstLong("error_code", "errcode", "err_code", "errorCode")
                    val ok = classifyKugouConceptUpgradeResponse(response.isSuccessful, root)
                    android.util.Log.i("KugouAccount", "Concept VIP upgrade http=${response.code} status=$status errorCode=$code confirmed=$ok")
                    ok
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("KugouAccount", "Concept VIP upgrade request failed (${failure.javaClass.simpleName})")
            false
        }
        if (upgraded) {
            upgradedToday = true
            anyConfirmed = true
            kugouUpgradeRetryAfterMs.remove(marker)
            context.platformAccountStore.edit { current ->
                val kept = current[Keys.KUGOU_CONCEPT_VIP_UPGRADE_DAYS].orEmpty().filterTo(mutableSetOf()) { it.endsWith(":$day") }
                kept.add(marker)
                current[Keys.KUGOU_CONCEPT_VIP_UPGRADE_DAYS] = kept
            }
        } else {
            kugouUpgradeRetryAfterMs[marker] = System.currentTimeMillis() + 3 * 60_000L
        }
    }
    if (anyConfirmed && usingActive && sessionGeneration(context.platformAccountStore.data.first(), MusicSource.KUGOU) ==
        sessionGeneration(prefs, MusicSource.KUGOU)
    ) {
        refreshSession(MusicSource.KUGOU)
    }
}

/** Only a complete, structurally recognised cloud list can prove absence of an album. */
internal fun PlatformAccountRepository.requireKugouAlbumCatalogShape(root: JsonObject) {
    val data = root.obj("data") ?: root
    val info = data.obj("info") ?: data
    val containers = listOf(info, data).distinct()
    check(containers.any { value -> listOf("info", "collect", "love", "self", "list")
        .any { value[it] is JsonArray } }) { "酷狗专辑目录响应不完整，暂时无法确认收藏状态" }
    check(containers.flatMap { value -> listOf("info", "collect", "love", "self", "list")
        .mapNotNull { value[it] as? JsonArray } }.all { array -> array.all { it is JsonObject } }) {
        "酷狗专辑目录存在无法识别的条目，暂时无法确认收藏状态"
    }
    // Validate full row extraction without rejecting accounts that also collect charts,
    // podcasts, radios, or special lists (source >= 3) or legacy delisted album entries.
    extractKugouPlaylistRows(root)
}

internal fun PlatformAccountRepository.requireKugouAlbumMutationAck(root: JsonObject) {
    val containers = listOfNotNull(root, root.obj("data"))
    val statuses = containers.filter { it.containsKey("status") }.map { value -> value.firstLong("status") ?: Long.MIN_VALUE }
    val errors = containers.flatMap { value -> listOf("error_code", "errcode", "errorCode")
        .filter { value[it] != null }.map { key -> value.firstLong(key) ?: Long.MIN_VALUE } }
    check(statuses.isNotEmpty() && statuses.all { it == 1L || it == 200L } && errors.all { it == 0L }) {
        "酷狗未明确确认专辑收藏操作，请先重新读取状态"
    }
}

internal suspend fun PlatformAccountRepository.loadKugouDailySongs(): List<Song> {
    val cookie = requireCookie(MusicSource.KUGOU)
    val auth = kugouAuth(cookie)
    val body = buildJsonObject {
        put("platform", "android")
        put("userid", auth.userId)
    }
    val root = kugouAndroidPost(
        endpoint = "https://gateway.kugou.com/everyday_song_recommend",
        router = "everydayrec.service.kugou.com",
        body = body,
        cookie = cookie,
        failureMessage = "酷狗每日推荐加载失败",
    )
    val rows = findFirstArray(
        root,
        setOf("song_list", "songlist", "songs", "tracks", "info", "list"),
    )
    val songs = rows.mapNotNull { raw ->
        val item = raw as? JsonObject ?: return@mapNotNull null
        val embedded = item.obj("audio_info") ?: item.obj("song_info") ?: item.obj("track_info")
        // Daily rows frequently keep album_audio_id on the wrapper and quality hashes in
        // audio_info. Flatten both views so resolve-time KMR enrichment is never starved of
        // its entity id while the exact resource hashes remain available.
        val songItem = embedded?.let { JsonObject(item + it) } ?: item
        kugouSong(songItem)
    }.filter { it.title.isNotBlank() }.distinctBy(Song::stableKey)
    Log.i(
        "PlatformDaily",
        "KUGOU daily rows=${rows.size} songs=${songs.size} root=${root.keys.sorted()} data=${root.obj("data")?.keys?.sorted().orEmpty()}",
    )
    return songs
}

/**
 * Completes the exact 128/320/FLAC/Hi-Res media hashes for old cached and daily rows.
 * Kugou's KMR detail endpoint is keyed by album-audio ID and returns these resources together.
 */
internal suspend fun PlatformAccountRepository.enrichKugouPlaybackSongImpl(
    song: Song,
    playbackCookie: String?,
    requestedQuality: com.songguomusic.app.data.model.PlaybackQuality?,
): Song {
    if (song.source != MusicSource.KUGOU) return song
    val existing = song.platformData
    if (listOf("file_hash", "hq_hash", "sq_hash", "res_hash").all {
            existing[it]?.length == 32
        }) return song
    val requestedHashAlreadyPresent = when (requestedQuality) {
        com.songguomusic.app.data.model.PlaybackQuality.STANDARD -> existing["file_hash"]?.length == 32
        com.songguomusic.app.data.model.PlaybackQuality.HIGH -> existing["hq_hash"]?.length == 32
        com.songguomusic.app.data.model.PlaybackQuality.LOSSLESS -> existing["sq_hash"]?.length == 32
        else -> false
    }
    if (requestedHashAlreadyPresent) return song
    val cookie = playbackCookie ?: cookieOrNull(MusicSource.KUGOU)
    var working = song
    var albumAudioId = working.platformData["album_audio_id"]?.toLongOrNull()?.takeIf { it > 0L }
    val enrichCacheKey = (albumAudioId?.let { "aaid:$it" }
        ?: working.remoteId?.trim()?.lowercase()?.takeIf { it.length == 32 }?.let { "hash:$it" })
        ?.let { "$it:${cookie != null}" }
    if (enrichCacheKey != null) {
        val nowMs = System.currentTimeMillis()
        val cached = synchronized(kugouEnrichmentCache) {
            kugouEnrichmentCache[enrichCacheKey]?.takeIf { nowMs - it.cachedAtMs < 15 * 60_000L }
        }
        if (cached != null) {
            return if (cached.data.isEmpty()) working
            else working.copy(
                remoteId = working.remoteId?.takeIf(String::isNotBlank) ?: cached.data["hash"],
                platformData = working.platformData + cached.data,
            )
        }
    }
    var hydratedFields: Map<String, String> = emptyMap()
    // Listening History replays reconstruct Kugou tracks with only remoteId (hash) and empty
    // platformData. Hydrate album_audio_id, album_id, and quality hashes from /api/v3/song/info.
    if (albumAudioId == null) {
        val hash = working.remoteId?.trim()?.takeIf { it.length == 32 }
        if (hash != null) {
            val infoRoot = try {
                val req = Request.Builder()
                    .url("https://m.kugou.com/api/v3/song/info?hash=${Uri.encode(hash)}")
                    .get()
                    .header("Referer", "https://www.kugou.com/")
                    .header("User-Agent", KUGOU_PC_UA)
                    .apply { cookie?.let { header("Cookie", kugouRequestCookie(it)) } }
                    .build()
                executeReadJson(req)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val infoData = infoRoot?.obj("data")
            if (infoData != null) {
                val extra = infoData.obj("extra")
                val hydrated = buildMap<String, String> {
                    infoData.firstText("album_audio_id", "audio_id", "mixsongid", "MixSongID")?.let {
                        if (it.toLongOrNull() != null) put("album_audio_id", it)
                    }
                    infoData.firstText("album_id", "AlbumID")?.let { put("album_id", it) }
                    extra?.firstText("128hash", "hash")?.takeIf { it.length == 32 }?.let { put("file_hash", it) }
                    extra?.firstText("320hash")?.takeIf { it.length == 32 }?.let { put("hq_hash", it) }
                    extra?.firstText("sqhash")?.takeIf { it.length == 32 }?.let { put("sq_hash", it) }
                    extra?.firstText("highhash", "hash_high")?.takeIf { it.length == 32 }?.let { put("res_hash", it) }
                }
                if (hydrated.isNotEmpty()) {
                    hydratedFields = hydrated
                    working = working.copy(platformData = working.platformData + hydrated)
                    albumAudioId = working.platformData["album_audio_id"]?.toLongOrNull()?.takeIf { it > 0L }
                }
            }
        }
    }
    if (albumAudioId == null || cookie == null) {
        if (enrichCacheKey != null && hydratedFields.isNotEmpty()) {
            synchronized(kugouEnrichmentCache) {
                kugouEnrichmentCache[enrichCacheKey] = CachedKugouEnrichment(hydratedFields, System.currentTimeMillis())
            }
        }
        return working
    }
    val body = buildJsonObject {
        put("data", buildJsonArray {
            add(buildJsonObject { put("entity_id", albumAudioId) })
        })
        put("fields", "base,audio_info,album_info")
    }
    var kmrSucceeded = false
    val root = try {
        kugouAndroidPost(
            endpoint = "https://gateway.kugou.com/kmr/v2/audio",
            router = "openapi.kugou.com",
            body = body,
            cookie = cookie,
            failureMessage = "酷狗音质信息加载失败",
            extraHeaders = mapOf("KG-TID" to "238"),
            readOnly = true,
        ).also { kmrSucceeded = true }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(
            "SongguoMusicQuality",
            "event=metadata source=KUGOU endpoint=kmr_v2 result=error " +
                "errorClass=${error.javaClass.simpleName}",
        )
        null
    } ?: return working
    val item = findFirstArray(root, setOf("data", "info", "list"))
        .firstOrNull() as? JsonObject
    val resources = item?.let({ kugouResourceData(it) }).orEmpty()
    val combined = hydratedFields + resources
    if (kmrSucceeded && enrichCacheKey != null) {
        synchronized(kugouEnrichmentCache) {
            kugouEnrichmentCache[enrichCacheKey] = CachedKugouEnrichment(combined, System.currentTimeMillis())
        }
    }
    if (resources.isEmpty()) return working
    Log.i(
        "SongguoMusicQuality",
        "event=metadata source=KUGOU endpoint=kmr_v2 result=available " +
            "std=${resources["file_hash"] != null} hq=${resources["hq_hash"] != null} " +
            "sq=${resources["sq_hash"] != null} hires=${resources["res_hash"] != null}",
    )
    // NEVER overwrite a non-blank song.remoteId: Artist/Album/Catalog rows store uppercase
    // remoteId and changing it breaks Song.stableKey / matchesPlatformTrack validation!
    return working.copy(
        remoteId = working.remoteId?.takeIf(String::isNotBlank) ?: resources["hash"],
        platformData = working.platformData + resources,
    )
}

internal suspend fun PlatformAccountRepository.loadKugouCatalogRoot(cookie: String, page: Int = 1, readOnly: Boolean = false): JsonObject {
    val auth = kugouAuth(cookie)
    val body = buildJsonObject {
        put("userid", auth.userId); put("token", auth.token); put("total_ver", 979)
        put("type", 2); put("page", page); put("pagesize", 50)
    }
    val now = System.currentTimeMillis().div(1000).toString()
    val params = linkedMapOf(
        "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to auth.edition.appId,
        "clientver" to auth.edition.clientVersion, "clienttime" to now, "token" to auth.token,
        "userid" to auth.userId, "plat" to "1",
        "page" to page.toString(), "pagesize" to "50",
    )
    params["signature"] = kugouAndroidSignature(params, body.toString(), auth.edition.androidSalt)
    val url = Uri.parse("https://gateway.kugou.com/v7/get_all_list").buildUpon().also { builder ->
        params.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
    }.build().toString()
    val request = Request.Builder().url(url).post(body.toString().toRequestBody(JSON)).header("Cookie", kugouRequestCookie(cookie))
        .header("Content-Type", "application/json").header("x-router", "cloudlist.service.kugou.com")
        .header("User-Agent", "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi")
        .header("dfid", auth.dfid).header("clienttime", now).header("mid", auth.mid)
        .header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
        .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F").build()
    return (if (readOnly) executeReadJson(request) else executeJson(request)).also { checkKugouApiSuccess(it, "酷狗收藏目录加载失败") }
}

internal suspend fun PlatformAccountRepository.loadKugouPlaylists(): List<PlatformPlaylist> {
    val cookie = requireCookie(MusicSource.KUGOU)
    val auth = kugouAuth(cookie)
    val allRows = loadAllKugouCatalogPages { page ->
        loadKugouCatalogRoot(cookie, page = page, readOnly = true)
    }
    val playlists = allRows.mapNotNull { row ->
        parseKugouPlaylistRow(
            row = row,
            ownerUserId = auth.userId,
            cloudPrefix = KUGOU_CLOUD_PREFIX,
            normalizeCover = ::normalizeArtwork,
        )
    }.distinctBy { it.id }
    val accountAvatar = refreshedSessions.value[MusicSource.KUGOU]?.avatarUrl.orEmpty()
        .ifBlank { inspectSession(MusicSource.KUGOU, cookie).avatarUrl }
    val playlistsWithSystemCovers = coroutineScope {
        playlists.map { playlist ->
            async {
                if (playlist.platformData["is_def"]?.toIntOrNull() in setOf(1, 2)) {
                    playlist.copy(
                        artworkUrl = readAttemptOrNull {
                            kugouSystemPlaylistArtwork(playlist, cookie, accountAvatar)
                        } ?: accountAvatar.ifBlank { playlist.artworkUrl },
                    )
                } else playlist
            }
        }.awaitAll()
    }
    val orderedPlaylists = orderKugouPlaylists(playlistsWithSystemCovers)
    val creator = orderedPlaylists.firstOrNull { it.owned && it.creatorName.isNotBlank() }?.creatorName
    if (!creator.isNullOrBlank()) {
        refreshedSessions.update { current ->
            val cached = current[MusicSource.KUGOU]
            if (cached != null && cached.nickname.isBlank() && cached.userId == auth.userId) {
                current + (MusicSource.KUGOU to cached.copy(nickname = creator))
            } else current
        }
    }
    return orderedPlaylists
}

/** Latest cloud-list row is the final row of the final page; empty lists use the account avatar. */
internal suspend fun PlatformAccountRepository.kugouSystemPlaylistArtwork(
    playlist: PlatformPlaylist,
    cookie: String,
    accountAvatar: String,
): String {
    val fallback = accountAvatar.ifBlank { playlist.artworkUrl }
    if (playlist.trackCount <= 0) return fallback
    val listId = playlist.platformData["listid"]
        ?: playlist.platformData["account_listid"]
        ?: playlist.id.removePrefix(KUGOU_CLOUD_PREFIX).takeIf { playlist.id.startsWith(KUGOU_CLOUD_PREFIX) }
        ?: return fallback
    val auth = kugouAuth(cookie)
    val pageSize = 50

    suspend fun page(pageNumber: Int): Pair<List<JsonElement>, Int> {
        val body = buildJsonObject {
            put("listid", listId); put("userid", auth.userId); put("area_code", 1)
            put("show_relate_goods", 0); put("pagesize", pageSize); put("allplatform", 1)
            put("show_cover", 1); put("type", 0); put("token", auth.token); put("page", pageNumber)
        }
        val root = kugouAndroidPost(
            "https://gateway.kugou.com/v4/get_list_all_file",
            "cloudlist.service.kugou.com",
            body,
            cookie,
            failureMessage = "酷狗系统歌单封面加载失败",
            readOnly = true,
        )
        val data = root.obj("data")
        return data?.array("info").orEmpty() to (data?.numberOf("count", "total") ?: playlist.trackCount)
    }

    val hintedLastPage = ((playlist.trackCount + pageSize - 1) / pageSize).coerceAtLeast(1)
    val (hintedRows, total) = page(hintedLastPage)
    val actualLastPage = ((total + pageSize - 1) / pageSize).coerceAtLeast(1)
    val latestRows = if (actualLastPage == hintedLastPage) hintedRows else page(actualLastPage).first
    val latest = latestRows.lastOrNull() as? JsonObject ?: return fallback
    return kugouTrackArtwork(latest).ifBlank { fallback }
}

internal suspend fun PlatformAccountRepository.loadKugouPlaylistSongs(playlist: PlatformPlaylist): Pair<PlatformPlaylist, List<Song>> {
    var collectionRowCount: Int? = null
    val cookie = requireCookie(MusicSource.KUGOU)
    val songs = if (playlist.id.startsWith(KUGOU_CLOUD_PREFIX)) {
        val listId = playlist.platformData["listid"] ?: playlist.id.removePrefix(KUGOU_CLOUD_PREFIX)
        val pageSize = KUGOU_SONG_PAGE_SIZE
        val auth = kugouAuth(cookie)
        suspend fun page(pageNumber: Int): Pair<List<JsonElement>, Int> {
            val body = buildJsonObject {
                put("listid", listId); put("userid", auth.userId); put("area_code", 1)
                put("show_relate_goods", 1); put("pagesize", pageSize); put("allplatform", 1)
                put("show_cover", 1); put("type", 0); put("token", auth.token); put("page", pageNumber)
            }
            val root = kugouAndroidPost(
                "https://gateway.kugou.com/v4/get_list_all_file",
                "cloudlist.service.kugou.com",
                body,
                cookie,
                readOnly = true,
            )
            val data = root.obj("data")
            return data?.array("info").orEmpty() to (data?.numberOf("count", "total") ?: 0)
        }

        val (firstPage, total) = page(1)
        val allRows = mutableListOf<JsonElement>().apply { addAll(firstPage) }
        val firstKeys = kugouRawPageKeys(firstPage)
        if (shouldContinueKugouSongPagination(
                cursorEnd = pageSize,
                pageNum = 1,
                pageSize = pageSize,
                pageRowsSize = firstPage.size,
                total = total,
                previousPageKeys = emptyList(),
                currentPageKeys = firstKeys,
            )
        ) {
            val knownLastPage = if (total > 0) {
                ((total + pageSize - 1) / pageSize).coerceIn(1, KUGOU_SONG_MAX_PAGES)
            } else 0
            if (knownLastPage > 1) {
                // Start the next page whenever a slot is free; a slow page must not hold up
                // both slots. Keep the same two-request limit and original page order.
                allRows.addAll(loadPlaylistPages(2..knownLastPage, parallelism = 2) { pageNumber ->
                    page(pageNumber).first
                })
            } else if (knownLastPage == 0) {
                // Older responses omit total. Walk sequentially with repeated-page protection.
                var pageNumber = 2
                var prevKeys = firstKeys
                while (pageNumber <= KUGOU_SONG_MAX_PAGES) {
                    val rows = page(pageNumber).first
                    val pageKeys = kugouRawPageKeys(rows)
                    if (rows.isEmpty() || (prevKeys.isNotEmpty() && pageKeys == prevKeys)) break
                    allRows.addAll(rows)
                    val more = shouldContinueKugouSongPagination(
                        cursorEnd = pageNumber * pageSize,
                        pageNum = pageNumber,
                        pageSize = pageSize,
                        pageRowsSize = rows.size,
                        total = 0,
                        previousPageKeys = prevKeys,
                        currentPageKeys = pageKeys,
                    )
                    prevKeys = pageKeys
                    if (!more) break
                    pageNumber++
                }
            }
        }
        val rawListIdForRows = playlist.platformData["listid"]?.takeIf(String::isNotBlank)
            ?: kugouListId(playlist.id)
        kugouDisplayOrder(
            allRows.mapNotNull { (it as? JsonObject)?.let { row -> kugouSong(row, fileIdListId = rawListIdForRows) } },
        )
    } else {
        val specialId = playlist.platformData["global_collection_id"]
            ?: playlist.platformData["specialid"] ?: playlist.id
        if (specialId.startsWith("collection_")) {
            // A collection identity is not a numeric legacy specialid. Keep the full ID.
            val auth = kugouAuth(cookie)
            val rows = mutableListOf<JsonElement>()
            val pageSize = KUGOU_SONG_PAGE_SIZE
            var begin = 0
            var pageNum = 0
            var prevKeys = emptyList<String>()
            while (true) {
                pageNum++
                val now = (System.currentTimeMillis() / 1000).toString()
                val params = linkedMapOf(
                    "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to auth.edition.appId,
                    "clientver" to auth.edition.clientVersion, "clienttime" to now, "token" to auth.token, "userid" to auth.userId,
                    "area_code" to "1", "begin_idx" to begin.toString(), "plat" to "1", "type" to "1",
                    "mode" to "1", "personal_switch" to "1", "extend_fields" to "abtags,hot_cmt,popularization",
                    "pagesize" to pageSize.toString(), "global_collection_id" to specialId,
                )
                params["signature"] = kugouAndroidSignature(params, "", auth.edition.androidSalt)
                val url = Uri.parse("https://gateway.kugou.com/pubsongs/v2/get_other_list_file_nofilt")
                    .buildUpon().apply { params.forEach { (key, value) -> appendQueryParameter(key, value) } }
                    .build().toString()
                val root = executeKugouReadJson(Request.Builder().url(url).get()
                    .header("Cookie", kugouRequestCookie(cookie)).header("User-Agent", KUGOU_ANDROID_UA)
                    .header("mid", auth.mid).header("dfid", auth.dfid).header("clienttime", now)
                    .build(), "酷狗收藏歌单加载失败")
                    .also { checkKugouApiSuccess(it, "酷狗收藏歌单加载失败") }
                val data = root.obj("data") ?: error("酷狗收藏歌单返回格式无效")
                val page = data.array("songs") ?: error("酷狗收藏歌单返回格式无效")
                val pageKeys = kugouRawPageKeys(page)
                if (page.isEmpty() || (prevKeys.isNotEmpty() && pageKeys == prevKeys)) break
                rows.addAll(page)
                begin += page.size
                val total = data.numberOf("count", "total")
                val more = shouldContinueKugouSongPagination(
                    cursorEnd = begin,
                    pageNum = pageNum,
                    pageSize = pageSize,
                    pageRowsSize = page.size,
                    total = total,
                    previousPageKeys = prevKeys,
                    currentPageKeys = pageKeys,
                )
                prevKeys = pageKeys
                if (!more) break
            }
            collectionRowCount = rows.size
            rows.mapNotNull { (it as? JsonObject)?.let({ kugouSong(it) }) }
        } else if (specialId.startsWith("gcid_")) {
            val request = Request.Builder().url("https://www.kugou.com/songlist/$specialId/").get()
                .header("Cookie", kugouRequestCookie(cookie)).header("Referer", "https://www.kugou.com/").build()
            val html = client.newCall(request).readCancellable { response ->
                check(response.isSuccessful) { "酷狗收藏歌单 HTTP ${response.code}" }
                response.body?.string().orEmpty()
            }
            val payload = KUGOU_HTML_OUTPUT_REGEX.find(html)?.groupValues?.getOrNull(1) ?: error("酷狗收藏歌单内容不可用")
            (json.parseToJsonElement(payload) as? JsonObject)?.obj("info")?.array("songs")
                .orEmpty().mapNotNull { (it as? JsonObject)?.let({ kugouSong(it) }) }
        } else {
            val pageSize = KUGOU_SONG_PAGE_SIZE
            val allRows = mutableListOf<JsonElement>()
            var prevKeys = emptyList<String>()
            var effectivePageSize = pageSize
            for (pageNumber in 1..KUGOU_SONG_MAX_PAGES) {
                val url = Uri.parse("https://gateway.kugou.com/api/v3/special/song").buildUpon()
                    .appendQueryParameter("specialid", specialId)
                    .appendQueryParameter("page", pageNumber.toString())
                    .appendQueryParameter("pagesize", pageSize.toString())
                    .appendQueryParameter("version", "9108")
                    .appendQueryParameter("area_code", "1").build().toString()
                val root = executeKugouReadJson(Request.Builder().url(url).get()
                    .header("Cookie", kugouRequestCookie(cookie)).header("Referer", "https://www.kugou.com/")
                    .header("x-router", "mobilecdn.kugou.com").build(), "酷狗收藏歌单加载失败")
                    .also { check(it.numberOf("status") == 1) { "酷狗收藏歌单暂时不可用，请重试" } }
                val data = root.obj("data")
                val pageRows = data?.array("info").orEmpty()
                val pageKeys = kugouRawPageKeys(pageRows)
                if (pageRows.isEmpty() || (prevKeys.isNotEmpty() && pageKeys == prevKeys)) break
                allRows.addAll(pageRows)
                val total = data?.numberOf("total", "count") ?: 0
                // Kugou's legacy endpoint may cap pagesize server-side (e.g. 100 even when 300 is requested).
                if (pageNumber == 1 && total > pageRows.size && pageRows.size < effectivePageSize) {
                    effectivePageSize = pageRows.size
                }
                val more = shouldContinueKugouSongPagination(
                    cursorEnd = allRows.size,
                    pageNum = pageNumber,
                    pageSize = effectivePageSize,
                    pageRowsSize = pageRows.size,
                    total = total,
                    previousPageKeys = prevKeys,
                    currentPageKeys = pageKeys,
                )
                prevKeys = pageKeys
                if (!more) break
            }
            allRows.mapNotNull { (it as? JsonObject)?.let({ kugouSong(it) }) }
        }
    }
    // 云端歌单允许相同歌曲出现多次。这里必须保留服务端条目与顺序，
    // 否则模块数量会与详情不一致（实测“我喜欢”曾从 662 被去重成 661）。
    val unavailable = ((collectionRowCount ?: songs.size) - songs.size).coerceAtLeast(0)
    return playlist.copy(trackCount = collectionRowCount ?: songs.size,
        platformData = playlist.platformData + ("unavailable_track_count" to unavailable.toString())) to songs
}

internal fun PlatformAccountRepository.kugouSong(item: JsonObject, fileIdListId: String? = null): Song? {
    val catalog = parseKugouCatalogReferences(item)
    val albumInfo = item.obj("albuminfo")
    val hashes = kugouResourceData(item)
    val hash = hashes.values.firstOrNull() ?: return null
    val filename = item.firstText("name", "filename", "file_name", "songname", "song_name").orEmpty()
    val singerNames = item.array("singerinfo")?.mapNotNull { (it as? JsonObject)?.text("name") }.orEmpty()
    var artist = singerNames.joinToString("/").ifBlank { item.firstText("singername", "author_name").orEmpty() }
    var title = item.firstText("songname", "song_name").orEmpty()
    if (title.isBlank()) {
        val split = filename.split(" - ", limit = 2)
        if (split.size == 2) {
            if (artist.isBlank()) artist = split[0].trim()
            title = split[1].trim()
        } else title = filename
    }
    title = stripAudioFileExtension(title)
    val albumId = item.firstText("album_id", "AlbumID") ?: albumInfo?.firstText("id").orEmpty()
    val albumAudioId = item.firstText(
        "mixsongid", "MixSongID", "AlbumAudioID", "album_audio_id", "audio_id", "Audioid", "EMixSongID",
    ).orEmpty()
    val rawDuration = item.firstLong("timelen", "duration", "timeLength", "time_length", "time_len") ?: 0L
    val durationMs = if (rawDuration > 10_000L) rawDuration else rawDuration * 1_000L
    val artwork = kugouTrackArtwork(item)
    // Kugou's account-playlist endpoints are inconsistent: some expose
    // media_privilege while others use privilege/fee or an explicit VIP flag.
    // Normalize them once so the UI does not depend on the endpoint shape.
    val mediaPrivilege = item.firstLong("media_privilege", "MediaPrivilege", "privilege", "Privilege")
    val fee = item.firstLong("fee", "Fee") ?: 0L
    val explicitVip = item.firstText(
        "vip_required", "vipRequired", "need_vip", "needVip", "only_vip_playable", "onlyVipPlayable",
    )?.lowercase() in setOf("1", "true", "yes", "vip", "svip")
    val requiresVip = (mediaPrivilege ?: 0L) >= 8L || fee > 0L || explicitVip
    return Song(
        id = item.firstLong("mixsongid", "MixSongID", "EMixSongID", "album_audio_id", "audio_id", "Audioid")
            ?: stablePlatformId("KUGOU:$hash"),
        title = title, artist = artist,
        album = item.firstText("album_name", "AlbumName", "remark") ?: albumInfo?.text("name").orEmpty(),
        albumId = albumId.toLongOrNull() ?: stablePlatformId("KUGOU_ALBUM:$albumId"),
        durationMs = durationMs, path = null, dateAddedSec = 0, track = 0,
        source = MusicSource.KUGOU, remoteId = hash, remoteArtworkUrl = artwork,
        catalogArtists = catalog.artists,
        catalogAlbum = catalog.album,
        platformData = buildMap {
            putAll(hashes); put("album_id", albumId); put("album_audio_id", albumAudioId)
            if (catalog.artistsComplete) put("catalog_artists_complete", "true")
            item.firstText("fileid", "file_id")?.let { fid ->
                put("fileid", fid)
                if (!fileIdListId.isNullOrBlank()) put("fileid_listid", fileIdListId)
            }
            mediaPrivilege?.let {
                put("media_privilege", it.toString())
                put("privilege", it.toString())
            }
            if (requiresVip) put("requires_vip", "1")
        },
    )
}

internal fun PlatformAccountRepository.kugouTrackArtwork(item: JsonObject): String {
    val trans = item.obj("trans_param")
    val albumInfo = item.obj("albuminfo")
    return normalizeArtwork(
        item.firstText("cover", "imgurl", "image", "album_img", "album_imgurl")
            ?: trans?.text("union_cover")
            ?: albumInfo?.firstText("pic", "cover", "imgurl"),
    )
}

internal suspend fun PlatformAccountRepository.kugouVipInfo(cookie: String): JsonObject {
    readAttemptOrNull {
        val auth = kugouAuth(cookie)
        val now = System.currentTimeMillis().div(1000).toString()
        val params = linkedMapOf(
            "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to auth.edition.appId,
            "clientver" to auth.edition.clientVersion, "clienttime" to now, "token" to auth.token,
            "userid" to auth.userId, "busi_type" to "concept",
            "opt_product_types" to "dvip,qvip", "product_type" to "svip",
        )
        params["signature"] = kugouAndroidSignature(params, "", auth.edition.androidSalt)
        val url = Uri.parse("https://kugouvip.kugou.com/v1/get_union_vip").buildUpon().also { builder ->
            params.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
        }.build().toString()
        executeJson(
            Request.Builder().url(url).get().header("Cookie", kugouRequestCookie(cookie))
                .header("User-Agent", KUGOU_ANDROID_UA).header("dfid", auth.dfid)
                .header("clienttime", params["clienttime"] ?: now).header("mid", auth.mid).header("kg-rc", "1")
                .header("kg-thash", "5d816a0").header("kg-rec", "1")
                .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F").build(),
        )
    }?.let { root ->
        if (isKugouAuthExpired(root) || kugouVipState(root, KugouClientEdition.fromCookie(cookie)).first) return root
    }
    return executeJson(
        Request.Builder().url("https://vip.kugou.com/recharge/roleinfo").get()
            .header("Cookie", kugouRequestCookie(cookie)).header("Accept", "*/*")
            .header("Referer", "https://www.kugou.com/").header("User-Agent", KUGOU_PC_UA)
            .build(),
    )
}

/** first=状态可验证，second=当前为 VIP。 */
internal fun PlatformAccountRepository.kugouVipState(root: JsonObject, edition: KugouClientEdition): Pair<Boolean, Boolean> {
    val resolved = kugouVipTier(root, edition)
    return resolved.known to resolved.active
}

internal suspend fun PlatformAccountRepository.kugouAndroidPost(
    endpoint: String,
    router: String?,
    body: JsonObject,
    cookie: String,
    extraParams: Map<String, String> = emptyMap(),
    failureMessage: String = "酷狗请求失败",
    extraHeaders: Map<String, String> = emptyMap(),
    requestClient: OkHttpClient = client,
    readOnly: Boolean = false,
): JsonObject {
    val auth = kugouAuth(cookie)
    val now = System.currentTimeMillis().div(1000).toString()
    val params = linkedMapOf(
        "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to auth.edition.appId,
        "clientver" to auth.edition.clientVersion, "clienttime" to now, "token" to auth.token, "userid" to auth.userId,
    )
    params.putAll(extraParams)
    params["signature"] = kugouAndroidSignature(params, body.toString(), auth.edition.androidSalt)
    val url = Uri.parse(endpoint).buildUpon().also { builder ->
        params.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
    }.build().toString()
    val rawBody = body.toString().toRequestBody(JSON)
    val request = Request.Builder().url(url).post(if (requestClient === albumCollectionWriteClient)
        albumCollectionOneShotBody(rawBody) else rawBody)
        .header("Cookie", kugouRequestCookie(cookie)).header("Content-Type", "application/json")
        .header("User-Agent", KUGOU_ANDROID_UA).header("dfid", auth.dfid)
        .header("clienttime", params["clienttime"] ?: now).header("mid", auth.mid).header("kg-rc", "1")
        .header("kg-thash", "5d816a0").header("kg-rec", "1")
        .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
        .apply {
            router?.let { header("x-router", it) }
            extraHeaders.forEach { (key, value) -> header(key, value) }
        }.build()
    val result = if (readOnly) executeKugouReadJson(request, failureMessage, requestClient)
        else executeKugouJson(request, failureMessage, requestClient)
    return result.also { checkKugouApiSuccess(it, failureMessage) }
}

internal suspend fun PlatformAccountRepository.kugouCreatePlaylist(name: String, cookie: String): PlatformPlaylist? {
    val auth = kugouAuth(cookie)
    val body = buildJsonObject {
        put("userid", auth.userId)
        put("token", auth.token)
        put("total_ver", 0)
        put("name", name)
        put("type", 0)
        put("source", 1)
        put("is_pri", 0)
        put("list_create_gid", "")
        put("from_shupinmv", 0)
    }
    val response = kugouAndroidPost(
        endpoint = "https://gateway.kugou.com/cloudlist.service/v5/add_list",
        router = null,
        body = body,
        cookie = cookie,
        extraParams = mapOf(
            "last_time" to System.currentTimeMillis().div(1000).toString(),
            "last_area" to "gztx",
        ),
        failureMessage = "酷狗歌单创建失败",
    )
    val listId = findLong(response, setOf("listid", "list_id", "listId"))
        ?.takeIf { it > 0L }
        ?: return null
    return PlatformPlaylist(
        source = MusicSource.KUGOU,
        id = "$KUGOU_CLOUD_PREFIX$listId",
        name = findText(response, setOf("name", "listname"))?.ifBlank { name } ?: name,
        writable = true,
        platformData = mapOf("listid" to listId.toString()),
        owned = true,
    )
}

internal data class KugouPlaylistCiphertext(
    val seed: String,
    val encodedBody: String,
)

internal suspend fun PlatformAccountRepository.kugouDeletePlaylist(playlist: PlatformPlaylist, cookie: String) {
    check(
        playlist.source == MusicSource.KUGOU && playlist.owned &&
            playlist.writable && !playlist.favorite,
    ) { "该酷狗音乐歌单不能删除" }
    val listId = (playlist.platformData["listid"]
        ?: playlist.id.removePrefix(KUGOU_CLOUD_PREFIX)
            .takeIf { playlist.id.startsWith(KUGOU_CLOUD_PREFIX) })
        ?.toLongOrNull()?.takeIf { it > 0L }
        ?: error("酷狗音乐歌单缺少可写 listid，请刷新后重试")
    deleteKugouCloudList(listId, cookie)
}

/** The listid is from this account's actual catalogue; it is never an album id. */
internal suspend fun PlatformAccountRepository.deleteKugouCloudList(listId: Long, cookie: String, albumCollection: Boolean = false) {
    val auth = kugouAuth(cookie)
    val plainBody = buildJsonObject {
        put("listid", listId)
        put("total_ver", 0)
        put("type", 1)
    }.toString()
    val encrypted = kugouPlaylistEncrypt(plainBody)
    val rsaPayload = buildJsonObject {
        put("aes", encrypted.seed)
        put("uid", auth.userId)
        put("token", auth.token)
    }.toString()
    val rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
        init(Cipher.ENCRYPT_MODE, auth.edition.devicePublicKey())
    }.doFinal(rsaPayload.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02X".format(it.toInt() and 0xff) }

    val now = System.currentTimeMillis().div(1000).toString()
    val params = linkedMapOf(
        "dfid" to auth.dfid,
        "mid" to auth.mid,
        "uuid" to "-",
        "appid" to auth.edition.appId,
        "clientver" to auth.edition.clientVersion,
        "clienttime" to now,
        "token" to auth.token,
        "userid" to auth.userId,
        "key" to utilMd5Hex(auth.edition.appId + auth.edition.androidSalt + auth.edition.clientVersion + now),
        "last_area" to "gztx",
        "last_time" to now,
        "p" to rsa,
    )
    params["signature"] = kugouAndroidSignature(
        params = params,
        body = encrypted.encodedBody,
        salt = auth.edition.androidSalt,
    )
    val url = Uri.parse("https://gateway.kugou.com/v2/delete_list").buildUpon().also { builder ->
        params.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
    }.build().toString()
    val request = Request.Builder().url(url)
        .post(if (albumCollection) albumCollectionOneShotBody(encrypted.encodedBody.toRequestBody(FORM_TEXT))
            else encrypted.encodedBody.toRequestBody(FORM_TEXT))
        .header("Cookie", kugouRequestCookie(cookie))
        .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
        .header("x-router", "cloudlist.service.kugou.com")
        .header("User-Agent", KUGOU_ANDROID_UA)
        .header("dfid", auth.dfid)
        .header("clienttime", now)
        .header("mid", auth.mid)
        .header("kg-rc", "1")
        .header("kg-thash", "5d816a0")
        .header("kg-rec", "1")
        .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
        .build()
    val response = executeKugouPlaylistDelete(request, encrypted.seed,
        if (albumCollection) albumCollectionWriteClient else client)
    if (albumCollection) requireKugouAlbumMutationAck(response)
    else checkKugouApiSuccess(response, "酷狗歌单删除失败")
}

internal fun PlatformAccountRepository.kugouPlaylistEncrypt(plainText: String): KugouPlaylistCiphertext {
    val seed = buildString(6) {
        repeat(6) { append(('a'.code + KUGOU_DELETE_RANDOM.nextInt(26)).toChar()) }
    }
    val digest = utilMd5Hex(seed)
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
        init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(digest.substring(0, 16).toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(digest.substring(16, 32).toByteArray(Charsets.UTF_8)),
        )
    }
    return KugouPlaylistCiphertext(
        seed = seed,
        encodedBody = Base64.getEncoder().encodeToString(cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))),
    )
}

internal suspend fun PlatformAccountRepository.executeKugouPlaylistDelete(
    request: Request,
    seed: String,
    requestClient: OkHttpClient = client,
): JsonObject = withContext(Dispatchers.IO) {
    requestClient.newCall(request).execute().use { response ->
        val encrypted = response.body?.bytes() ?: byteArrayOf()
        check(response.isSuccessful) { "酷狗歌单删除失败（HTTP ${response.code}）" }
        val ssaCode = response.header("ssa-code")
        check(ssaCode.isNullOrBlank()) {
            "酷狗歌单删除失败：酷狗要求安全验证，请重新登录酷狗后重试"
        }
        check(encrypted.isNotEmpty()) { "酷狗歌单删除失败：酷狗未返回结果" }
        val digest = utilMd5Hex(seed)
        val decoded = runCatching {
            Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(digest.substring(0, 16).toByteArray(Charsets.UTF_8), "AES"),
                    IvParameterSpec(digest.substring(16, 32).toByteArray(Charsets.UTF_8)),
                )
                String(doFinal(encrypted), Charsets.UTF_8)
            }
        }.getOrElse { error("酷狗歌单删除失败：酷狗返回格式无效") }
        runCatching { json.parseToJsonElement(decoded) as? JsonObject }
            .getOrNull()
            ?: error("酷狗歌单删除失败：酷狗返回格式无效")
    }
}

internal suspend fun PlatformAccountRepository.kugouSetLiked(song: Song, liked: Boolean, cookie: String): String {
    val favorite = cachedPlaylists(MusicSource.KUGOU).firstOrNull { it.favorite }
        ?: loadPlaylists(MusicSource.KUGOU).firstOrNull { it.favorite }
        ?: error("未找到酷狗“我喜欢”歌单（is_def=2）")
    check(session(MusicSource.KUGOU).first()?.userId == inspectSession(MusicSource.KUGOU, cookie).userId) {
        "音乐账号已切换，请重试"
    }
    return if (liked) kugouAdd(favorite, song, cookie)
    else {
        val auth = kugouAuth(cookie)
        val rawListId = favorite.platformData["listid"].orEmpty()
        check(rawListId.isNotBlank()) { "酷狗我喜欢缺少当前账号的可写 listid，未执行删除" }
        check(rawListId.all(Char::isDigit)) { "酷狗“我喜欢”歌单 ID 无效：$rawListId" }
        val scopedFileId = song.platformData["fileid"]?.takeIf {
            song.platformData["fileid_listid"] == rawListId
        }
        val fileId = scopedFileId
            ?: kugouFindFileId(favorite.id, kugouSongLookupHashes(song), cookie)
            ?: error("酷狗收藏歌单中未找到该歌曲，未执行删除")
        val numericFileId = fileId.toLongOrNull() ?: error("酷狗歌曲文件 ID 无效：$fileId")
        val body = buildJsonObject {
            put("listid", rawListId); put("userid", auth.userId)
            put("token", auth.token); put("type", 0); put("list_ver", 0)
            put("data", buildJsonArray { add(buildJsonObject { put("fileid", numericFileId) }) })
        }
        val response = kugouAndroidPost(
                "https://gateway.kugou.com/v4/delete_songs",
                "cloudlist.service.kugou.com",
                body,
                cookie,
                failureMessage = "酷狗取消喜欢失败",
            )
        kugouResponseSummary(response).also {
            Log.i("KugouCloudWrite", "unlike list=…${rawListId.takeLast(6)} android-lite $it")
        }
    }
}

internal fun PlatformAccountRepository.kugouSongLookupHashes(song: Song): Set<String> = buildSet {
    listOf(
        song.remoteId,
        song.platformData["hash"],
        song.platformData["file_hash"],
        song.platformData["hq_hash"],
        song.platformData["sq_hash"],
        song.platformData["res_hash"],
        song.platformData["hash_320"],
        song.platformData["hash_flac"],
        song.platformData["hash_high"],
    ).forEach { candidate ->
        candidate?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()?.let(::add)
    }
}

internal suspend fun PlatformAccountRepository.kugouFindFileId(listId: String, targetHashes: Set<String>, cookie: String): String? {
    if (targetHashes.isEmpty()) return null
    val auth = kugouAuth(cookie)
    val rawListId = kugouListId(listId)
    check(rawListId.all(Char::isDigit)) { "酷狗歌单 ID 无效：$rawListId" }
    val pageSize = KUGOU_SONG_PAGE_SIZE
    suspend fun page(page: Int): Pair<JsonArray, Int> {
        val body = buildJsonObject {
            put("listid", rawListId); put("userid", auth.userId)
            put("area_code", 1); put("pagesize", pageSize); put("page", page); put("type", 0)
            put("token", auth.token); put("allplatform", 1); put("show_cover", 1)
            put("show_relate_goods", 1)
        }
        val root = kugouAndroidPost(
            "https://gateway.kugou.com/v4/get_list_all_file",
            "cloudlist.service.kugou.com",
            body,
            cookie,
            failureMessage = "酷狗歌单回读失败",
        )
        val rows = root.obj("data")?.let { findFirstArray(it, setOf("info", "songs", "file")) }
            ?: findFirstArray(root, setOf("info", "songs", "file"))
        val total = root.obj("data")?.numberOf("count", "total") ?: 0
        return rows to total
    }
    fun findInRows(rows: JsonArray): String? {
        rows.forEach { raw ->
            val item = raw as? JsonObject ?: return@forEach
            val trans = item.obj("trans_param")
            val resourceHashes = kugouResourceData(item).values
            val hashes = buildList {
                listOfNotNull(
                    item.text("hash"), item.text("filehash"), item.text("FileHash"),
                    item.text("SQFileHash"), item.text("HQFileHash"), item.text("ResFileHash"),
                    trans?.text("ogg_320_hash"), trans?.text("ogg_128_hash"),
                ).forEach(::add)
                addAll(resourceHashes)
            }
            if (hashes.any { it.lowercase() in targetHashes }) {
                return item.text("fileid") ?: item.text("file_id") ?: item.text("id")
            }
        }
        return null
    }
    val (firstRows, total) = page(1)
    if (total <= 0) {
        findInRows(firstRows)?.let { return it }
        if (firstRows.size < pageSize) return null
        var prevKeys = kugouRawPageKeys(firstRows)
        var pageNumber = 2
        while (pageNumber <= KUGOU_SONG_MAX_PAGES) {
            val rows = page(pageNumber).first
            val pageKeys = kugouRawPageKeys(rows)
            if (rows.isEmpty() || (prevKeys.isNotEmpty() && pageKeys == prevKeys)) break
            findInRows(rows)?.let { return it }
            if (rows.size < pageSize) break
            prevKeys = pageKeys
            pageNumber++
        }
        return null
    }
    val lastPage = (((total.coerceAtLeast(firstRows.size) + pageSize - 1) / pageSize)
        .coerceIn(1, KUGOU_SONG_MAX_PAGES))
    for (pageNumber in lastPage downTo 1) {
        val rows = if (pageNumber == 1) firstRows else page(pageNumber).first
        findInRows(rows)?.let { return it }
    }
    return null
}

internal suspend fun PlatformAccountRepository.kugouAdd(playlist: PlatformPlaylist, song: Song, cookieOverride: String? = null): String {
    val cookie = cookieOverride ?: requireCookie(MusicSource.KUGOU)
    val auth = kugouAuth(cookie)
    val rawListId = playlist.platformData["listid"].orEmpty()
    check(rawListId.isNotBlank()) { "酷狗歌单缺少当前账号的可写 listid，未执行添加" }
    check(rawListId.all(Char::isDigit)) { "酷狗歌单 ID 无效：$rawListId" }
    val writeHash = song.platformData["hash"] ?: song.platformData["file_hash"] ?: song.remoteId.orEmpty()
    check(writeHash.length == 32) { "酷狗歌曲缺少有效 Hash，未执行添加" }
    val albumId = song.platformData["album_id"]?.toLongOrNull() ?: 0L
    val mixSongId = song.platformData["album_audio_id"]?.toLongOrNull() ?: 0L
    val resource = buildJsonObject {
        put("number", 1); put("name", song.title); put("hash", writeHash.lowercase())
        put("size", 0); put("sort", 0); put("timelen", song.durationMs)
        put("bitrate", 0); put("album_id", albumId); put("mixsongid", mixSongId)
    }
    val body = buildJsonObject {
        put("userid", auth.userId); put("token", auth.token); put("listid", rawListId)
        put("list_ver", 0); put("type", 0); put("slow_upload", 1); put("scene", "false;null")
        put("data", buildJsonArray { add(resource) })
    }
    val response = kugouAndroidPost(
        "https://gateway.kugou.com/cloudlist.service/v6/add_song",
        null,
        body,
        cookie,
        extraParams = mapOf(
            "last_time" to System.currentTimeMillis().div(1000).toString(),
            "last_area" to "gztx",
        ),
        failureMessage = "酷狗歌单添加失败",
    )
    return kugouResponseSummary(response).also {
        Log.i("KugouCloudWrite", "add list=…${rawListId.takeLast(6)} android-lite $it")
    }
}

internal data class KugouRemoval(val fileId: String, val responseSummary: String)

internal suspend fun PlatformAccountRepository.kugouRemove(playlist: PlatformPlaylist, song: Song, cookieOverride: String? = null): KugouRemoval {
    val cookie = cookieOverride ?: requireCookie(MusicSource.KUGOU)
    val auth = kugouAuth(cookie)
    val rawListId = playlist.platformData["listid"].orEmpty()
    check(rawListId.isNotBlank()) { "酷狗歌单缺少当前账号的可写 listid，未执行删除" }
    check(rawListId.all(Char::isDigit)) { "酷狗歌单 ID 无效：$rawListId" }
    val scopedFileId = song.platformData["fileid"]?.takeIf {
        song.platformData["fileid_listid"] == rawListId
    }
    val fileId = scopedFileId
        ?: kugouFindFileId(playlist.id, kugouSongLookupHashes(song), cookie)
        ?: error("酷狗歌单中未找到该歌曲，未执行删除")
    val numericFileId = fileId.toLongOrNull() ?: error("酷狗歌曲文件 ID 无效：$fileId")
    val body = buildJsonObject {
        put("listid", rawListId); put("userid", auth.userId)
        put("token", auth.token); put("type", 0); put("list_ver", 0)
        put("data", buildJsonArray { add(buildJsonObject { put("fileid", numericFileId) }) })
    }
    val response = kugouAndroidPost(
        "https://gateway.kugou.com/v4/delete_songs",
        "cloudlist.service.kugou.com",
        body,
        cookie,
        failureMessage = "酷狗歌单删除失败",
    )
    val summary = kugouResponseSummary(response)
    Log.i("KugouCloudWrite", "remove list=…${rawListId.takeLast(6)} android-lite $summary")
    return KugouRemoval(fileId, summary)
}

internal fun PlatformAccountRepository.kugouListId(value: String): String {
    val raw = value.removePrefix(KUGOU_CLOUD_PREFIX)
    return parseKugouCloudListId(raw).ifBlank { raw }
}

/** Normalizes both flat search fields and KMR's nested `audio_info` aliases. */
internal fun PlatformAccountRepository.kugouResourceData(item: JsonObject): Map<String, String> {
    val containers = listOfNotNull(
        item,
        item.obj("audio_info"),
        item.obj("base"),
        item.obj("song_info"),
        item.obj("track_info"),
    )
    fun pick(vararg keys: String): String? = containers.firstNotNullOfOrNull { container ->
        container.firstText(*keys)?.takeIf { it.length == 32 }
    }
    val goods = containers.flatMap { container ->
        container.array("relate_goods")?.mapNotNull { it as? JsonObject }.orEmpty()
    }
    fun relatedHash(quality: PlaybackQuality) = goods.firstNotNullOfOrNull { good ->
        val detected = classifyKugouRelatedQuality(
            bitrate = good.firstLong("bitrate", "bit_rate", "Bitrate", "BitRate"),
            level = good.firstText("level", "quality", "quality_level", "qualityLevel", "format"),
        )
        good.firstText("hash", "Hash", "file_hash", "FileHash")
            ?.takeIf { detected == quality && it.length == 32 }
    }
    val standard = pick(
        "FileHash", "filehash", "file_hash", "hash_128", "Hash_128", "hash", "Hash",
    ) ?: relatedHash(PlaybackQuality.STANDARD)
    val hq = pick(
        "HQFileHash", "hqfilehash", "hq_hash", "hash_320", "320hash", "HQHash", "Hash_320",
    ) ?: relatedHash(PlaybackQuality.HIGH)
    val sq = pick(
        "SQFileHash", "sqfilehash", "sq_hash", "hash_flac", "sqhash", "SQHash", "Hash_flac",
    ) ?: relatedHash(PlaybackQuality.LOSSLESS)
    val res = pick(
        "ResFileHash", "resfilehash", "res_hash", "hash_high", "hash_hires", "Hash_high",
    ) ?: relatedHash(PlaybackQuality.HI_RES)
    val trans = containers.firstNotNullOfOrNull { it.obj("trans_param") }
    return buildMap {
        standard?.let {
            put("hash", it)
            put("file_hash", it)
        }
        hq?.let { put("hq_hash", it) }
        sq?.let { put("sq_hash", it) }
        res?.let { put("res_hash", it) }
        trans?.text("ogg_320_hash")?.takeIf { it.length == 32 }?.let { put("ogg_320_hash", it) }
        trans?.text("ogg_128_hash")?.takeIf { it.length == 32 }?.let { put("ogg_128_hash", it) }
    }
}

internal suspend fun PlatformAccountRepository.executeKugouReadJson(request: Request, failureMessage: String,
    requestClient: OkHttpClient = client): JsonObject =
    requestClient.readKugouAccountJson(request, json, failureMessage)

/**
 * Executes a Kugou account request without ever surfacing the signed URL or response body.
 * Android account endpoints can return HTTP 200 together with an `ssa-code` header when
 * the account needs a security challenge; treating that response as success would make a
 * local refresh look like a completed cloud mutation.
 */
internal suspend fun PlatformAccountRepository.executeKugouJson(request: Request, failureMessage: String,
    requestClient: OkHttpClient = client): JsonObject =
    withContext(Dispatchers.IO) {
        requestClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty().trim()
            val text = if (raw.startsWith("{") || raw.startsWith("[")) raw else {
                val start = raw.indexOf('{')
                val end = raw.lastIndexOf('}')
                if (start >= 0 && end > start) raw.substring(start, end + 1) else raw
            }
            if (!response.isSuccessful) throw MetadataResponseException(response.code, "$failureMessage（HTTP ${response.code}）")
            val ssaCode = response.header("ssa-code")
            check(ssaCode.isNullOrBlank()) {
                "$failureMessage：酷狗要求安全验证（ssa-code=${ssaCode.orEmpty().take(32)}），请重新登录酷狗后重试"
            }
            runCatching { json.parseToJsonElement(text) as? JsonObject }
                .getOrNull()
                ?: error("$failureMessage：酷狗返回格式无效")
        }
    }

/**
 * Refreshes an expiring or rejected Kugou Music login token via `login.user.kugou.com/v5/login_by_token`
 * and atomically updates both the active Kugou slot and the edition-scoped backup slot.
 */
internal suspend fun PlatformAccountRepository.refreshKugouTokenIfPossibleImpl(
    staleCookie: String,
    force: Boolean,
): KugouTokenRefreshOutcome = withContext(Dispatchers.IO) {
    if (staleCookie.isBlank()) return@withContext KugouTokenRefreshOutcome.Unavailable
    if (runCatching { kugouAuth(staleCookie) }.getOrNull() == null) return@withContext KugouTokenRefreshOutcome.Unavailable
    if (!force && !isKugouTokenNearExpiry(staleCookie)) return@withContext KugouTokenRefreshOutcome.Unavailable
    kugouTokenRefreshMutex.withLock {
        val currentPrefs = context.platformAccountStore.data.first()
        val liveCookie = decryptCookie(currentPrefs, MusicSource.KUGOU)
        if (liveCookie.isBlank()) return@withLock KugouTokenRefreshOutcome.Unavailable
        if (liveCookie != staleCookie) {
            val liveToken = runCatching { kugouAuth(liveCookie).token }.getOrNull()
            val staleToken = runCatching { kugouAuth(staleCookie).token }.getOrNull()
            if (!liveToken.isNullOrBlank() && liveToken != staleToken) {
                return@withLock KugouTokenRefreshOutcome.Refreshed(liveCookie)
            }
        }
        val digest = credentialDigest(staleCookie)
        if (digest in kugouTokenKnownExpiredDigests) return@withLock KugouTokenRefreshOutcome.Expired
        val nowMs = System.currentTimeMillis()
        val cooldownUntil = kugouTokenRefreshCooldownUntilMs[digest] ?: 0L
        if (nowMs < cooldownUntil) return@withLock KugouTokenRefreshOutcome.Unavailable
        val authForKey = runCatching { kugouAuth(staleCookie) }.getOrNull()
            ?: return@withLock KugouTokenRefreshOutcome.Unavailable
        val userKey = "${authForKey.edition.storedValue}:${authForKey.userId}"
        val lastSuccessMs = kugouTokenLastRefreshedAtMs[userKey] ?: 0L
        if (!isKugouTokenNearExpiry(staleCookie) && nowMs - lastSuccessMs < 5 * 60_000L) {
            return@withLock KugouTokenRefreshOutcome.Unavailable
        }
        val envelope = buildKugouTokenRefreshPayload(staleCookie, nowMs)
            ?: return@withLock KugouTokenRefreshOutcome.Unavailable
        val bodyString = envelope.body.toString()
        val params = linkedMapOf(
            "dfid" to envelope.auth.dfid,
            "mid" to envelope.auth.mid,
            "uuid" to "-",
            "appid" to envelope.edition.appId,
            "clientver" to envelope.edition.clientVersion,
            "clienttime" to envelope.nowSec.toString(),
            "token" to envelope.auth.token,
            "userid" to envelope.auth.userId,
        )
        params["signature"] = kugouAndroidSignature(params, bodyString, envelope.edition.androidSalt)
        val url = Uri.parse("https://login.user.kugou.com/v5/login_by_token").buildUpon().also { builder ->
            params.forEach { (k, v) -> builder.appendQueryParameter(k, v) }
        }.build().toString()
        val request = Request.Builder()
            .url(url)
            .post(bodyString.toRequestBody(JSON))
            .header("Cookie", kugouRequestCookie(staleCookie))
            .header("User-Agent", KUGOU_ANDROID_UA)
            .header("dfid", envelope.auth.dfid)
            .header("clienttime", envelope.nowSec.toString())
            .header("mid", envelope.auth.mid)
            .header("kg-rc", "1")
            .header("kg-thash", "5d816a0")
            .header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
            .build()
        val outcome: KugouTokenRefreshOutcome = try {
            client.newCall(request).readCancellable { response ->
                if (!response.isSuccessful) return@readCancellable KugouTokenRefreshOutcome.Unavailable
                val raw = response.body.string()
                val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                    ?: return@readCancellable KugouTokenRefreshOutcome.Unavailable
                val status = root.firstLong("status") ?: 0L
                val errorCode = root.firstLong("error_code", "errcode", "errno") ?: 0L
                if (errorCode in KUGOU_TOKEN_REFRESH_EXPIRED_CODES) {
                    return@readCancellable KugouTokenRefreshOutcome.Expired
                }
                if (status != 1L || errorCode != 0L) {
                    return@readCancellable KugouTokenRefreshOutcome.Unavailable
                }
                val data = root.obj("data") ?: return@readCancellable KugouTokenRefreshOutcome.Unavailable
                val secuParams = data.firstText("secu_params")
                val decrypted = secuParams?.let { decryptKugouSecuParams(it, envelope.tempKey) }
                val merged = mergeRefreshedKugouCookies(staleCookie, data, decrypted, json, envelope.nowSec)
                    ?: return@readCancellable KugouTokenRefreshOutcome.Unavailable
                KugouTokenRefreshOutcome.Refreshed(merged)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            KugouTokenRefreshOutcome.Unavailable
        }
        when (outcome) {
            is KugouTokenRefreshOutcome.Refreshed -> {
                val encrypted = encryptPlatformSecret(outcome.cookie)
                var persistedGen = ""
                var persisted = false
                context.platformAccountStore.edit { prefs ->
                    if (decryptCookie(prefs, MusicSource.KUGOU) == staleCookie) {
                        val stableGen = nextGenerationForSilentTokenRotation(
                            previousEncryptedCredential = prefs[Keys.KUGOU],
                            persistedGeneration = prefs[Keys.KUGOU_SESSION_GENERATION],
                            rotatedEncryptedCredential = encrypted,
                            digest = { credentialDigest(it) },
                        )
                        prefs[Keys.KUGOU] = encrypted
                        prefs[kugouEditionKey(envelope.edition)] = encrypted
                        prefs[Keys.KUGOU_SESSION_GENERATION] = stableGen
                        persistedGen = stableGen
                        persisted = true
                    }
                }
                if (!persisted) {
                    val latest = decryptCookie(context.platformAccountStore.data.first(), MusicSource.KUGOU)
                    return@withLock if (latest.isNotBlank() && latest != staleCookie) {
                        KugouTokenRefreshOutcome.Refreshed(latest)
                    } else {
                        KugouTokenRefreshOutcome.Unavailable
                    }
                }
                cacheDecryptedCookie(MusicSource.KUGOU, encrypted, outcome.cookie)
                refreshedSessions.update { current ->
                    val prev = current[MusicSource.KUGOU]
                    if (prev != null && prev.userId == envelope.auth.userId && prev.kugouEdition == envelope.edition) {
                        current + (MusicSource.KUGOU to prev.copy(
                            credentialGeneration = persistedGen,
                            writeReady = true,
                            sessionExpired = false,
                            message = "",
                        ))
                    } else current
                }
                kugouTokenRefreshCooldownUntilMs.remove(digest)
                kugouTokenKnownExpiredDigests.remove(digest)
                kugouTokenLastRefreshedAtMs[userKey] = System.currentTimeMillis()
                Log.i("KugouAccount", "Refreshed Kugou token successfully (${envelope.edition.storedValue})")
                outcome
            }
            KugouTokenRefreshOutcome.Expired -> {
                kugouTokenKnownExpiredDigests.add(digest)
                Log.w("KugouAccount", "Kugou token refresh rejected as expired")
                KugouTokenRefreshOutcome.Expired
            }
            KugouTokenRefreshOutcome.Unavailable -> {
                kugouTokenRefreshCooldownUntilMs[digest] = nowMs + 60_000L
                KugouTokenRefreshOutcome.Unavailable
            }
        }
    }
}

internal suspend fun PlatformAccountRepository.refreshKugouSession(base: PlatformSession, cookie: String): PlatformSession {
    if (!base.loggedIn) return base
    var effectiveCookie = cookie
    var refreshedInCall = false
    if (isKugouTokenNearExpiry(cookie)) {
        when (val outcome = refreshKugouTokenIfPossible(cookie, force = false)) {
            is KugouTokenRefreshOutcome.Refreshed -> {
                effectiveCookie = outcome.cookie
                refreshedInCall = true
            }
            KugouTokenRefreshOutcome.Expired -> {
                return base.copy(
                    writeReady = false,
                    sessionExpired = true,
                    message = "酷狗音乐登录已过期，请重新扫码登录",
                )
            }
            KugouTokenRefreshOutcome.Unavailable -> Unit
        }
    }
    var root = kugouVipInfo(effectiveCookie)
    if (isKugouAuthExpired(root)) {
        if (!refreshedInCall) {
            when (val outcome = refreshKugouTokenIfPossible(effectiveCookie, force = true)) {
                is KugouTokenRefreshOutcome.Refreshed -> {
                    effectiveCookie = outcome.cookie
                    root = kugouVipInfo(effectiveCookie)
                }
                KugouTokenRefreshOutcome.Expired, KugouTokenRefreshOutcome.Unavailable -> {
                    val gen = sessionGeneration(context.platformAccountStore.data.first(), MusicSource.KUGOU)
                        .ifBlank { base.credentialGeneration }
                    return base.copy(
                        writeReady = false,
                        sessionExpired = true,
                        message = "酷狗音乐登录已过期，请重新扫码登录",
                        credentialGeneration = gen,
                    )
                }
            }
        }
        if (isKugouAuthExpired(root)) {
            val gen = sessionGeneration(context.platformAccountStore.data.first(), MusicSource.KUGOU)
                .ifBlank { base.credentialGeneration }
            return base.copy(
                writeReady = false,
                sessionExpired = true,
                message = "酷狗音乐登录已过期，请重新扫码登录",
                credentialGeneration = gen,
            )
        }
    }
    val kugouTier = kugouVipTier(root, KugouClientEdition.fromCookie(effectiveCookie))
    val currentGen = sessionGeneration(context.platformAccountStore.data.first(), MusicSource.KUGOU)
        .ifBlank { base.credentialGeneration }
    return base.copy(
        writeReady = true,
        sessionExpired = false,
        message = "",
        vipType = kugouTier.vipType,
        vipKnown = kugouTier.known,
        vipLabel = kugouTier.label,
        vipTier = kugouTier.tier,
        credentialGeneration = currentGen,
    )
}

internal fun PlatformAccountRepository.checkKugouApiSuccess(root: JsonObject, message: String) {
    val data = root.obj("data")
    val status = root.firstLong("status") ?: data?.firstLong("status")
    val errorCode = root.firstLong("error_code", "errcode", "errorCode")
        ?: data?.firstLong("error_code", "errcode", "errorCode")
    val detail = root.firstText("error", "msg", "message")
        ?: data?.firstText("error", "msg", "message")
        ?: ""
    check(kugouApiResponseSucceeded(root)) {
        buildString {
            append(message)
            if (detail.isNotBlank()) append("：").append(detail)
            else append("（status=").append(status).append(", code=").append(errorCode).append(')')
        }
    }
}

/** Safe response receipt for UI diagnostics: never includes URL, token, cookie, or response body. */
internal fun PlatformAccountRepository.kugouResponseSummary(root: JsonObject): String {
    val data = root.obj("data")
    val status = root.firstLong("status") ?: data?.firstLong("status")
    val errorCode = root.firstLong("error_code", "errcode", "errorCode")
        ?: data?.firstLong("error_code", "errcode", "errorCode")
    val message = (root.firstText("error", "msg", "message")
        ?: data?.firstText("error", "msg", "message"))
        ?.replace(KUGOU_SENSITIVE_PARAM_REGEX, "$1=***")
        ?.take(120)
        .orEmpty()
    return buildList {
        status?.let { add("status=$it") }
        errorCode?.let { add("code=$it") }
        if (message.isNotBlank()) add(message)
    }.ifEmpty { listOf("酷狗未返回业务状态码") }.joinToString(", ")
}
