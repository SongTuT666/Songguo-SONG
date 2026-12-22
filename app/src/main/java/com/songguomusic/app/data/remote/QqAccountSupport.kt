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

private val QQ_JSONP_CALLBACK_REGEX = Regex("[a-zA-Z_$][a-zA-Z0-9_$.]*")

internal enum class QqPlaylistSection { CREATED, COLLECTED, FAVORITES, DIRECTORY, STANDARD, MUSICU_DETAIL }

internal enum class QqWriteReceipt { ACCEPTED, REJECTED, UNKNOWN }

private fun JsonObject.qqField(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull?.trim()

/** Legacy CGI success is zero. HTTP status, generic status flags and missing codes cannot acknowledge a write. */
internal fun qqCgiReceipt(root: JsonObject, legacyDirectory: Boolean = false): QqWriteReceipt {
    val primary = if (legacyDirectory) listOf("code", "retcode", "ret") else listOf("code", "retcode")
    val containers = listOfNotNull(root, root["data"] as? JsonObject)
    val codes = containers.flatMap { value ->
        (primary + listOf("subcode", "retCode")).filter(value::containsKey).map { value.qqField(it)?.toLongOrNull() }
    }
    return when {
        codes.any { it != null && it != 0L } -> QqWriteReceipt.REJECTED
        primary.none(root::containsKey) || codes.any { it == null } -> QqWriteReceipt.UNKNOWN
        else -> QqWriteReceipt.ACCEPTED
    }
}

internal data class QqPlaylistPage(val rows: JsonArray, val total: Int?, val hasMore: Boolean?)

internal fun JsonObject.qqTotal(vararg names: String): Int? {
    val totals = names.filter(::containsKey).map { name ->
        qqField(name)?.toIntOrNull()?.takeIf { it >= 0 } ?: error("QQ 歌单总数无效")
    }.distinct()
    check(totals.size <= 1) { "QQ 歌单总数不一致，请重新刷新" }
    return totals.firstOrNull()
}

internal fun parseQqPlaylistPage(root: JsonObject, section: QqPlaylistSection, expectedId: String? = null): QqPlaylistPage {
    if (section != QqPlaylistSection.MUSICU_DETAIL) {
        check(qqCgiReceipt(root, section == QqPlaylistSection.DIRECTORY) == QqWriteReceipt.ACCEPTED) { "QQ 未确认歌单读取，请刷新核对" }
    }
    val container = when (section) {
        QqPlaylistSection.MUSICU_DETAIL -> qqMusicuData(root)
        QqPlaylistSection.DIRECTORY -> root
        QqPlaylistSection.STANDARD -> ((root["cdlist"] as? JsonArray)?.singleOrNull() as? JsonObject)?.also { cd ->
            val returned = cd.qqField("disstid") ?: cd.qqField("dissid")
            check(expectedId == null || returned == null || returned == expectedId) { "QQ 返回了其他歌单" }
        }
        else -> root["data"] as? JsonObject
    } ?: error("QQ 歌单响应缺少目录资料")
    val rowsKey = when (section) {
        QqPlaylistSection.CREATED -> "disslist"
        QqPlaylistSection.COLLECTED -> "cdlist"
        QqPlaylistSection.DIRECTORY -> "SongList"
        else -> "songlist"
    }
    val rows = container[rowsKey] as? JsonArray ?: error("QQ 歌单响应缺少列表，保留已有内容")
    check(rows.all { it is JsonObject }) { "QQ 歌单含有无法识别的条目，保留已有内容" }
    val total = when (section) {
        QqPlaylistSection.CREATED -> container.qqTotal("totaldiss", "total")
        QqPlaylistSection.COLLECTED -> container.qqTotal("totalcd", "totaldiss", "total")
        QqPlaylistSection.FAVORITES -> container.qqTotal("totalsong")
        QqPlaylistSection.DIRECTORY -> {
            val dir = container["DirInfo"] as? JsonObject
            val returned = dir?.qqField("DirId") ?: dir?.qqField("dirid")
            check(expectedId == null || returned == null || returned == expectedId) { "QQ 返回了其他目录" }
            dir?.qqTotal("SongNum", "SongCount", "songnum") ?: container.qqTotal("SongNum", "SongCount", "total")
        }
        QqPlaylistSection.STANDARD, QqPlaylistSection.MUSICU_DETAIL -> container.qqTotal("total_song_num") ?: container.qqTotal("songnum")
    }
    if (section == QqPlaylistSection.MUSICU_DETAIL) {
        check(container.qqTotal("songlist_size")?.let { it == rows.size } != false) { "QQ 歌单曲目数与当前页不一致" }
        check(total != null || "hasmore" in container) { "QQ 未确认歌单曲目完整度" }
    }
    val more = listOf("hasMore", "hasmore", "has_more").filter(container::containsKey).map {
        when (container.qqField(it)) {
            "1", "true" -> true
            "0", "false" -> false
            else -> error("QQ 歌单分页标记无效")
        }
    }.distinct()
    check(more.size <= 1) { "QQ 歌单分页标记不一致" }
    return QqPlaylistPage(rows, total, more.firstOrNull())
}

/** Each offset counts all wire rows, including system rows omitted from presentation. */
private suspend fun <T : Any> readQqPlaylistPages(
    section: QqPlaylistSection,
    pageSize: Int,
    expectedId: String? = null,
    catalogCount: Int? = null,
    decode: (JsonObject) -> Pair<T?, List<String>>,
    load: suspend (offset: Int, size: Int) -> JsonObject,
): List<T> {
    require(pageSize > 0)
    val collected = mutableListOf<T>()
    val previousKeys = mutableSetOf<String>()
    var offset = 0
    var total: Int? = null
    while (true) {
        check(offset <= Int.MAX_VALUE - pageSize) { "QQ 歌单条目数超出支持范围" }
        val page = parseQqPlaylistPage(load(offset, pageSize), section, expectedId)
        if (page.total != null) {
            check(total == null || total == page.total) { "QQ 歌单在翻页期间发生变化，请刷新" }
            total = page.total
        }
        for (row in page.rows) {
            val (item, keys) = decode(row as JsonObject)
            check(keys.isNotEmpty() && keys.none(previousKeys::contains)) { "QQ 歌单包含重复或冲突的条目，保留已有内容" }
            previousKeys.addAll(keys)
            if (item != null) collected.add(item)
        }
        check(page.rows.size <= Int.MAX_VALUE - offset) { "QQ 歌单条目数超出支持范围" }
        val end = offset + page.rows.size
        if (section == QqPlaylistSection.STANDARD) {
            // The CD response is a single document. Its request has no verified offset control.
            val expected = total ?: catalogCount
            if (end > 0 && page.hasMore != false && (total == null || total > end) &&
                (page.hasMore == true || total != null)) throw QqIncompleteStandardPlaylist(page.rows, total)
            check(page.hasMore != true && (expected?.let { end == it } ?: (page.hasMore == false))) {
                "QQ 未返回可核对的完整歌单，保留已有内容"
            }
            return collected
        }
        val knownTotal = total
        check(knownTotal == null || end <= knownTotal) { "QQ 歌单的条目数与总数不一致" }
        val more = page.hasMore ?: knownTotal?.let { end < it } ?: page.rows.isNotEmpty()
        check(knownTotal == null || more == (end < knownTotal)) { "QQ 歌单分页与总数不一致" }
        if (!more) {
            check(knownTotal != null || catalogCount == null || end >= catalogCount) { "QQ 歌单未达到目录所列数量，请刷新核对" }
            return collected
        }
        check(end > offset) { "QQ 歌单未读完，保留已有内容" }
        offset = end
    }
}

internal suspend fun readQqCatalogPages(
    section: QqPlaylistSection, pageSize: Int, owner: String, load: suspend (Int, Int) -> JsonObject,
): List<PlatformPlaylist> = readQqPlaylistPages(section, pageSize, decode = { row ->
    val playlist = parseQqCatalogPlaylist(row, section, owner)
    val dir = if (playlist == null) row.qqField("dirid") else playlist.platformData["dirid"]
    val keys = listOfNotNull(playlist?.id?.let { "playlist:$it" }, dir?.let { "dir:$it" })
    playlist to keys
}, load = load)

internal suspend fun readQqSongPages(
    section: QqPlaylistSection, pageSize: Int, expectedId: String? = null, catalogCount: Int? = null,
    load: suspend (Int, Int) -> JsonObject,
): List<Song> = readQqPlaylistPages(section, pageSize, expectedId, catalogCount, decode = { row ->
    val song = parseQqPlaylistSong(row, section)
    val ids = song.qqSongIdentifiers()
    song to listOfNotNull(ids.id, ids.mid)
}, load = load)

/** Only comparable QQ track identities can establish absence. A conflicting pair cannot prove a change. */
internal fun qqPlaylistMembership(songs: List<Song>, target: Song): Boolean? {
    val wanted = target.qqSongIdentifiers()
    if (wanted.id == null && wanted.mid == null) return null
    val matches = mutableSetOf<QqSongIdentifiers>()
    var incomparable = false
    for (row in songs) {
        if (row.source != MusicSource.QQ) return null
        val ids = row.qqSongIdentifiers()
        if (wanted.matches(ids)) {
            matches += ids
        } else if ((wanted.id != null && wanted.id == ids.id) || (wanted.mid != null && wanted.mid == ids.mid)) {
            return null
        } else if ((wanted.id == null || ids.id == null) && (wanted.mid == null || ids.mid == null)) {
            incomparable = true
        }
    }
    if (matches.mapNotNull { it.id }.distinct().size > 1 || matches.mapNotNull { it.mid }.distinct().size > 1) return null
    return when {
        matches.isNotEmpty() -> true
        incomparable -> null
        else -> false
    }
}

internal class QqReadbackConflict(val observed: Boolean) : IllegalStateException("QQ 歌单回读与请求不一致，请以刷新后的状态为准")

internal fun qqTrackWriteTarget(previous: Boolean, requested: Boolean?): Boolean? = (requested ?: !previous).takeIf { it != previous }

private class QqPlaylistWriteUnknown : IllegalStateException("QQ 未明确确认歌单操作，请刷新目录核对")
internal class QqMusicuRejected(val code: Long, favorite: Boolean = false) : IllegalStateException(
    if (favorite) "QQ 音乐未接受收藏操作（$code）"
    else "QQ 拒绝了歌单操作（$code），请核对登录与歌单权限",
)

/** The musicu envelope, the named request, and a write result each have their own status. */
internal fun qqPlaylistWriteData(root: JsonObject?): JsonObject = qqMusicuData(root, write = true)

internal fun qqMusicuData(root: JsonObject?, write: Boolean = false): JsonObject {
    val req = root?.get("req") as? JsonObject
    val data = req?.get("data") as? JsonObject
    val expected = listOf(root?.qqField("code"), req?.qqField("code")) +
        if (write) listOf(data?.qqField("retCode")) else emptyList()
    val additional = listOfNotNull(root, req, data).flatMap { layer ->
        listOf("code", "retCode", "retcode", "subcode").filter(layer::containsKey).map(layer::qqField)
    }
    val codes = (expected + additional).map { it?.toLongOrNull() }
    codes.firstOrNull { it != null && it != 0L }?.let { throw QqMusicuRejected(it) }
    if (codes.any { it != 0L } || data == null) throw QqPlaylistWriteUnknown()
    return data
}

private const val QQ_FAVORITES_ID = "profile:favorites"
internal const val QQ_DIR_PREFIX = "profile:dir:"
private const val QQ_TRACK_COVER = "qq_track_cover"

internal fun PlatformPlaylist.withConfirmedSongs(songs: List<Song>): PlatformPlaylist {
    val trackCover = songs.firstOrNull()?.remoteArtworkUrl?.takeIf(String::isNotBlank)
    if (source != MusicSource.QQ || favorite || !owned || !writable) {
        return copy(trackCount = songs.size, artworkUrl = trackCover ?: artworkUrl)
    }
    // Directory artwork belongs to the playlist. A fallback cover follows its current first track.
    if (artworkUrl.isNotBlank() && platformData[QQ_TRACK_COVER] != "true") return copy(trackCount = songs.size)
    return copy(trackCount = songs.size, artworkUrl = trackCover.orEmpty(), platformData =
        if (trackCover == null) platformData - QQ_TRACK_COVER else platformData + (QQ_TRACK_COVER to "true"))
}

internal fun qqFavoritePlaylist(owner: String, cached: PlatformPlaylist? = null): PlatformPlaylist =
    cached?.takeIf { it.source == MusicSource.QQ && it.id == QQ_FAVORITES_ID && it.owned && it.writable && it.favorite &&
        it.platformData["qq_owner"] == owner }
        ?: PlatformPlaylist(MusicSource.QQ, QQ_FAVORITES_ID, "我喜欢的歌曲", writable = true, favorite = true,
            platformData = mapOf("virtual" to "favorite_songs", "qq_owner" to owner))

private fun JsonObject.qqId(name: String): String? = qqField(name)?.toLongOrNull()?.takeIf { it > 0L }?.toString()

internal fun validateQqOwnedPlaylistPage(root: JsonObject, owner: String, dirId: String, tid: Long, encryptedOwner: String?, first: Boolean) {
    val data = qqMusicuData(root)
    val info = data["dirinfo"] as? JsonObject
    if (info == null && !first) return
    check(info != null) { "QQ 未返回可核对的歌单目录信息" }
    val directories = listOfNotNull(info.qqId("dirid"), info.qqId("dirId"))
    val playlistIds = listOfNotNull(info.qqId("id"), info.qqId("tid"), info.qqId("dissid"), info.qqId("disstid"))
    check(directories.all { it == dirId } && (tid == 0L || playlistIds.all { it == tid.toString() })) { "QQ 返回了其他歌单" }
    check(directories.isNotEmpty() || (tid > 0L && playlistIds.isNotEmpty())) { "QQ 未确认返回的歌单编号" }
    val creator = info["creator"] as? JsonObject
    val musicId = creator?.qqId("musicid")
    val encUin = creator?.qqField("encrypt_uin")?.takeIf(String::isNotBlank)
    check((musicId == null || musicId == owner) && (encryptedOwner == null || encUin == null || encUin == encryptedOwner)) {
        "QQ 返回了其他账号的歌单"
    }
}

internal fun parseQqCatalogPlaylist(row: JsonObject, section: QqPlaylistSection, owner: String): PlatformPlaylist? {
    val created = section == QqPlaylistSection.CREATED
    require(created || section == QqPlaylistSection.COLLECTED)
    val dirId = if (created) row.qqId("dirid") else null
    val dissId = row.qqId("dissid") ?: if (created) row.qqId("tid") else null
    // The account's system row may have no published diss ID. The dedicated favorites entry represents it.
    if (created && (dirId == "201" || (row.qqField("dirid") == "0" && dissId == null))) return null
    val name = (if (created) row.qqField("diss_name") ?: row.qqField("title") else row.qqField("dissname"))
        ?.takeIf(String::isNotBlank) ?: error("QQ 歌单条目缺少名称，保留已有目录")
    val id = dissId ?: dirId?.let { "$QQ_DIR_PREFIX$it" } ?: error("QQ 歌单条目缺少编号，保留已有目录")
    val count = if (created) row.qqTotal("song_count", "song_num", "song_cnt") else row.qqTotal("songnum", "song_count")
    val cover = if (created) row.qqField("diss_cover") ?: row.qqField("cover") else row.qqField("logo")
    return PlatformPlaylist(MusicSource.QQ, id, name, count ?: 0, normalizeArtwork(cover),
        writable = created && dirId != null, owned = created,
        creatorName = if (created) "" else (row.qqField("nickname") ?: row.qqField("creator") ?: row.qqField("uin").orEmpty())
            .let { decodeQqNickname(it) },
        platformData = buildMap {
            put("qq_owner", owner)
            dirId?.let { put("dirid", it) }
            if (!created) put("collected", "true")
            if (count != null) put("qq_count_known", "true")
        })
}

/** The signed-in directory is authoritative only when the service returned all rows. */
internal fun parseQqOwnedCatalog(root: JsonObject, owner: String): List<PlatformPlaylist>? {
    val data = qqMusicuData(root)
    if (data.qqField("bFinish") !in setOf("1", "true")) return null
    val raw = data["v_playlist"] as? JsonArray ?: return null
    val total = data.qqTotal("total") ?: return null
    if (raw.size != total) return null
    val rows = raw.mapNotNull { value ->
        val row = value as? JsonObject ?: error("QQ 自建歌单响应有无法核对的条目")
        // uin may be encrypted. Check a numeric owner when the provider includes one.
        check(row.qqId("uin")?.let { it == owner } != false) { "QQ 返回了其他账号的歌单目录" }
        val aliases = mapOf(
            "dirid" to (row["dirid"] ?: row["dirId"]), "tid" to (row["tid"] ?: row["id"]),
            "diss_name" to (row["dirName"] ?: row["title"] ?: row["name"] ?: row["dissname"]),
            "song_count" to (row["songnum"] ?: row["songNum"] ?: row["song_cnt"]),
            "diss_cover" to (row["picUrl"] ?: row["picurl"] ?: row["cover"] ?: row["logo"] ?: row["bigpicUrl"]),
        ).mapNotNull { (name, item) -> item?.let { name to it } }.toMap()
        parseQqCatalogPlaylist(JsonObject(row + aliases), QqPlaylistSection.CREATED, owner)
    }
    check(rows.distinctBy(PlatformPlaylist::id).size == rows.size &&
        rows.mapNotNull(::qqDirectoryId).let { it.distinct().size == it.size }) { "QQ 自建歌单目录编号存在冲突" }
    return rows
}

internal fun parseQqPlaylistSong(item: JsonObject, section: QqPlaylistSection): Song {
    val song = when (section) {
        QqPlaylistSection.DIRECTORY -> qqDirectorySong(item)
        QqPlaylistSection.FAVORITES, QqPlaylistSection.STANDARD, QqPlaylistSection.MUSICU_DETAIL -> qqSong(item)
        else -> error("QQ 歌单类型不支持曲目解析")
    } ?: error("QQ 曲目信息不完整，保留已有歌单")
    val ids = song.qqSongIdentifiers()
    check(ids.id != null || ids.mid != null) { "QQ 曲目标识无效，保留已有歌单" }
    return song
}

private fun Song.withQqIdentifiers(verified: QqSongIdentifiers): Song {
    val known = qqSongIdentifiers()
    check(known.matches(verified)) { "QQ 返回的歌曲标识不一致，已停止操作" }
    if (known == verified) return this
    return copy(platformData = platformData + buildMap {
        verified.id?.let { put("songid", it) }
        verified.mid?.let { put("songmid", it) }
    })
}

internal suspend fun resolveQqWriteSong(song: Song, lookup: suspend (Song) -> Song): Song {
    val ids = song.qqSongIdentifiers()
    check(ids.id != null || ids.mid != null) { "缺少有效的 QQ 曲目标识，无法操作歌单" }
    // Recommendation and playlist rows can carry the directory's type (e.g. 13) in the track field.
    // QQ's write API needs the type from the exact track detail before mapping it to the write protocol.
    val detail = try {
        lookup(song)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        error("QQ 曲目详情暂时无法核对歌曲标识，已停止操作")
    }
    val observed = detail.qqSongIdentifiers()
    check(observed.id != null) { "QQ 未提供可核对的数字歌曲 ID" }
    val verified = song.withQqIdentifiers(observed)
    val type = detail.platformData["songtype"]?.toIntOrNull()?.takeIf { it >= 0 }
        ?: error("QQ 未提供可核对的歌曲类型")
    return verified.copy(platformData = verified.platformData + ("songtype" to type.toString()))
}

internal data class QqDirectoryObservation(val rows: List<Song>, val track: Song, val present: Boolean) {
    /** Keep the newer detail's order and metadata while applying this write's verified membership. */
    fun reconcile(current: List<Song>): List<Song> = when (qqPlaylistMembership(current, track)) {
        true -> if (present) current else current.filterNot { it.matchesPlatformTrack(track) }
        false -> if (present) {
            val index = rows.indexOfFirst { it.matchesPlatformTrack(track) }
            if (index < 0) current else current.toMutableList().apply { add(index.coerceAtMost(size), rows[index]) }
        } else current
        null -> current
    }
}

/** A matching directory row can supply the missing alias. Ask QQ for it only when comparison requires it. */
internal suspend fun readQqTrackMembership(
    rows: List<Song>, song: Song, lookup: suspend (Song) -> QqSongIdentifiers,
): Pair<Song, Boolean> {
    var track = song
    var present = qqPlaylistMembership(rows, track)
    val ids = song.qqSongIdentifiers()
    if (present == null && (ids.id == null) != (ids.mid == null)) {
        val verified = try {
            lookup(song)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error("QQ 曲目详情暂时无法核对歌曲标识，已停止操作")
        }
        track = song.withQqIdentifiers(verified)
        present = qqPlaylistMembership(rows, track)
    }
    val confirmed = checkNotNull(present) { "QQ 歌单无法核对这首歌曲，保留已有状态" }
    if (confirmed) {
        val known = track.qqSongIdentifiers()
        val match = rows.firstOrNull { known.matches(it.qqSongIdentifiers()) }
        if (match != null) {
            val found = match.qqSongIdentifiers()
            track = track.withQqIdentifiers(QqSongIdentifiers(known.id ?: found.id, known.mid ?: found.mid))
            val type = match.platformData["songtype"]
            if (type != null && "songtype" !in track.platformData) track = track.copy(platformData = track.platformData + ("songtype" to type))
        }
    }
    return track to confirmed
}

internal fun qqDirectoryId(playlist: PlatformPlaylist): String? {
    if (playlist.source != MusicSource.QQ || !playlist.owned) return null
    if (playlist.id == QQ_FAVORITES_ID) return "201"
    val embedded = playlist.id.takeIf { it.startsWith(QQ_DIR_PREFIX) }?.removePrefix(QQ_DIR_PREFIX)
    val declared = playlist.platformData["dirid"]
    if (embedded != null && declared != null && declared != embedded) return null
    return (declared ?: embedded)?.toLongOrNull()?.takeIf { it > 0L && it != 201L }?.toString()
}

private fun qqDirectorySong(item: JsonObject): Song? {
    val type = item.qqField("type")?.toIntOrNull() ?: 0
    val packed = (item["data"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    if (packed.isNotBlank() && type % 10 in 2..4) {
        val values = packed.split('|')
        fun value(index: Int) = values.getOrNull(index).orEmpty().trim()
        val mid = value(0).takeIf(String::isNotBlank) ?: return null
        if (value(1).isBlank()) return null
        val albumMid = value(4)
        return Song(
            id = stablePlatformId("QQ:$mid"), title = value(1), artist = value(3), album = value(5),
            albumId = stablePlatformId("QQ_ALBUM:$albumMid"), durationMs = value(7).toLongOrNull()?.times(1_000L) ?: 0,
            path = null, dateAddedSec = 0, track = 0, source = MusicSource.QQ, remoteId = mid,
            remoteArtworkUrl = albumMid.takeIf(String::isNotBlank)?.let { qqArtwork(it) },
            platformData = buildMap {
                if (mid.toLongOrNull() != null) put("songid", mid) else put("songmid", mid)
                if (validCatalogId(MusicSource.QQ, albumMid)) put("album_mid", albumMid)
                if (item.qqWrapperMatchesTrack(readQqSongIdentifiers(mid) { null })) {
                    item.qqPayPlayFlag()?.let { put("pay_play", if (it) "1" else "0") }
                }
            },
            catalogAlbum = albumMid.takeIf { validCatalogId(MusicSource.QQ, it) }?.let {
                CatalogAlbum(MusicSource.QQ, it, value(5), value(3), qqArtwork(it))
            },
        )
    }
    return qqSong(item)
}

private fun qqSong(item: JsonObject): Song? {
    val song = parseQqCatalogSong(item) ?: return null
    // Preserve the numeric keys used in locally saved QQ playlists and sessions.
    return song.copy(
        id = song.platformData["songid"]?.toLongOrNull() ?: stablePlatformId("QQ:${song.remoteId}"),
        albumId = stablePlatformId("QQ_ALBUM:${song.platformData["album_mid"].orEmpty()}"),
    )
}

private fun qqArtwork(albumMid: String) = "https://y.gtimg.cn/music/photo_new/T002R500x500M000$albumMid.jpg"

internal fun qqGtkHash(skey: String): Long {
    var hash = 5381L
    skey.forEach { char -> hash += (hash shl 5) + char.code }
    return hash and 0x7fffffffL
}

internal sealed interface QqKeyRefreshOutcome {
    data class Refreshed(val cookie: String) : QqKeyRefreshOutcome
    data object Expired : QqKeyRefreshOutcome
    data object Unavailable : QqKeyRefreshOutcome
}

private const val QQ_DEFAULT_KEY_TTL_SEC = 24 * 3600L
private val QQ_SESSION_EXPIRED_LONG_CODES = setOf(1000L, 104009L, 104400L, 104401L)
internal fun hasQqRefreshCredentials(cookie: String?): Boolean {
    if (cookie.isNullOrBlank()) return false
    val values = cookieMap(cookie)
    val musicKey = listOf("qm_keyst", "qqmusic_key", "musickey", "music_key", "strMusicKey", "str_music_key")
        .firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
    val refreshKey = values["refresh_key"] ?: values["refreshKey"]
    val refreshToken = values["refresh_token"] ?: values["refreshToken"] ?: values["psrf_qqrefresh_token"]
    return !musicKey.isNullOrBlank() && (!refreshKey.isNullOrBlank() || !refreshToken.isNullOrBlank())
}

internal fun hasQqMusicKeyTimestamp(cookie: String?): Boolean {
    if (cookie.isNullOrBlank()) return false
    val values = cookieMap(cookie)
    return listOf("musickeyCreateTime", "psrf_musickey_createtime", "musicKeyCreateTime")
        .any { values[it]?.trim()?.toLongOrNull()?.let { v -> v > 0L } == true }
}

/**
 * Returns true when stored QQ Music `musickeyCreateTime` + `keyExpiresIn` (or conservative 24h
 * fallback when the server omitted `keyExpiresIn`), or `expired_at`, indicates the playback ticket
 * is expired or within 5 minutes of expiry.
 */
internal fun isQqMusicKeyNearExpiry(
    cookie: String?,
    nowSec: Long = System.currentTimeMillis() / 1_000L,
): Boolean {
    if (!hasQqRefreshCredentials(cookie)) return false
    val values = cookieMap(cookie.orEmpty())
    val createdRaw = listOf("musickeyCreateTime", "psrf_musickey_createtime", "musicKeyCreateTime")
        .firstNotNullOfOrNull { values[it]?.trim()?.toLongOrNull() }
    if (createdRaw != null) {
        val createdSec = if (createdRaw > 10_000_000_000L) createdRaw / 1_000L else createdRaw
        if (createdSec > 0L) {
            val ttlSec = listOf("keyExpiresIn", "needRefreshKeyIn")
                .firstNotNullOfOrNull { values[it]?.trim()?.toLongOrNull()?.takeIf { v -> v > 0L } }
                ?: QQ_DEFAULT_KEY_TTL_SEC
            return nowSec >= createdSec + ttlSec - 300L
        }
    }
    val expiredRaw = listOf("expired_at", "expiredAt", "psrf_access_token_expiresAt")
        .firstNotNullOfOrNull { values[it]?.trim()?.toLongOrNull() }
        ?: return false
    val expiredSec = if (expiredRaw > 10_000_000_000L) expiredRaw / 1_000L else expiredRaw
    return expiredSec > 0L && nowSec >= expiredSec - 300L
}

/** Detects confirmed QQ Music musicu auth-expired responses without misclassifying transient errors. */
internal fun isQqMusicuAuthExpired(root: JsonObject?): Boolean {
    if (root == null) return false
    val rootCode = (root["code"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    if (rootCode != null && rootCode in QQ_SESSION_EXPIRED_LONG_CODES) return true
    val req = (root["req"] as? JsonObject) ?: (root["req_0"] as? JsonObject)
    val reqCode = (req?.get("code") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    if (reqCode != null && reqCode in QQ_SESSION_EXPIRED_LONG_CODES) return true
    val data = req?.get("data") as? JsonObject
    val retCode = (data?.get("retcode") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    return retCode != null && retCode in QQ_SESSION_EXPIRED_LONG_CODES
}

/**
 * Builds QQ Music's official `music.login.LoginServer.Login` (`loginMode = 2`) credential refresh
 * payload for both WeChat (`tmeLoginType = 1`) and QQ (`tmeLoginType = 2`) sessions.
 */
internal fun buildQqRefreshPayload(cookie: String): JsonObject? {
    val values = cookieMap(cookie)
    val musicKey = listOf("qm_keyst", "qqmusic_key", "musickey", "music_key", "strMusicKey", "str_music_key")
        .firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
        ?: return null
    val refreshKey = (values["refresh_key"] ?: values["refreshKey"]).orEmpty().trim()
    val refreshToken = (values["refresh_token"] ?: values["refreshToken"] ?: values["psrf_qqrefresh_token"]).orEmpty().trim()
    if (refreshKey.isEmpty() && refreshToken.isEmpty()) return null
    val uin = listOf("musicid", "str_musicid", "uin", "qqmusic_uin", "wxuin", "userid", "p_uin", "luin")
        .firstNotNullOfOrNull { normalizeQqNumericUin(values[it]) }
        ?: return null
    val tmeLoginType = resolveQqTmeLoginType(values, musicKey).toIntOrNull() ?: 2
    val openId = (values["openid"] ?: values["openId"] ?: values["psrf_qqopenid"] ?: values["wxopenid"]).orEmpty().trim()
    val unionId = (values["unionid"] ?: values["unionId"] ?: values["psrf_qqunionid"] ?: values["wxunionid"]).orEmpty().trim()
    val accessToken = (values["access_token"] ?: values["accessToken"] ?: values["psrf_qqaccess_token"] ?: values["wxaccess_token"]).orEmpty().trim()
    val expiredAt = (values["expired_at"] ?: values["expiredAt"] ?: values["psrf_access_token_expiresAt"])?.trim()?.toLongOrNull() ?: 0L
    val gTk = qqGtkHash(musicKey)
    val param = buildJsonObject {
        put("openid", openId)
        put("refresh_token", refreshToken)
        put("musickey", musicKey)
        put("refresh_key", refreshKey)
        put("loginMode", 2)
        if (tmeLoginType == 1) {
            put("str_musicid", uin)
            put("unionid", unionId)
        } else {
            put("access_token", accessToken)
            put("expired_in", expiredAt)
            put("musicid", uin.toLongOrNull() ?: 0L)
        }
    }
    return buildJsonObject {
        put("comm", buildJsonObject {
            put("tmeAppID", "qqmusic")
            put("tmeLoginType", tmeLoginType)
            put("g_tk", gTk)
            put("g_tk_new_20200303", gTk)
            put("platform", "yqq")
            put("ct", 24)
            put("cv", 0)
            put("uin", uin)
            put("authst", musicKey)
        })
        put("req", buildJsonObject {
            put("module", "music.login.LoginServer")
            put("method", "Login")
            put("param", param)
        })
    }
}

/** Merges refreshed `LoginServer.Login` fields into the existing QQ cookie without losing profile fields. */
internal fun mergeRefreshedQqCookies(
    existingCookie: String,
    refreshedData: JsonObject,
    responseCookies: Map<String, String> = emptyMap(),
    nowSec: Long = System.currentTimeMillis() / 1_000L,
): String? {
    val existing = cookieMap(existingCookie)
    val loginType = existing["login_type"]?.takeIf { it in setOf("1", "2") }
        ?: if (resolveQqTmeLoginType(existing, existing["qm_keyst"] ?: existing["musickey"]) == "1") "2" else "1"
    val merged = existing.toMutableMap()
    responseCookies.forEach { (key, value) ->
        if (key.isNotBlank() && value.isNotBlank()) merged[key] = value
    }
    val fresh = qqLoginDataCookies(refreshedData, loginType = loginType)
    fresh.forEach { (key, value) ->
        if (value.isNotBlank()) merged[key] = value
    }
    val freshHasCreateTime = listOf("musickeyCreateTime", "psrf_musickey_createtime", "musicKeyCreateTime")
        .any { fresh[it]?.trim()?.toLongOrNull()?.let { v -> v > 0L } == true }
    if (!freshHasCreateTime && nowSec > 0L) {
        merged["musickeyCreateTime"] = nowSec.toString()
        merged["psrf_musickey_createtime"] = nowSec.toString()
    }
    val normalized = normalizeQqQrCookies(merged)
    val newKey = listOf("qm_keyst", "qqmusic_key", "musickey", "music_key")
        .firstNotNullOfOrNull { normalized[it]?.takeIf(String::isNotBlank) }
        ?: return null
    val newUin = listOf("musicid", "str_musicid", "uin", "qqmusic_uin", "wxuin")
        .firstNotNullOfOrNull { normalizeQqNumericUin(normalized[it]) }
        ?: return null
    if (newKey.isBlank() || newUin.isBlank()) return null
    return normalized.entries
        .filter { (k, v) -> k.isNotBlank() && v.isNotBlank() }
        .joinToString("; ") { (k, v) -> "$k=$v" }
}

/** QQ's vip_login_base is authoritative only through data.identity. */
internal fun qqMusicVipTier(root: JsonObject): PlatformVipTier {
    val request = root["req"] as? JsonObject ?: return PlatformVipTier(known = false, active = false)
    if (root.qqField("code")?.toLongOrNull() != 0L || request.qqField("code")?.toLongOrNull() != 0L) {
        return PlatformVipTier(known = false, active = false)
    }
    val data = request["data"] as? JsonObject ?: return PlatformVipTier(known = false, active = false)
    val identity = data["identity"] as? JsonObject ?: return PlatformVipTier(known = false, active = false)
    fun enabled(key: String): Boolean? {
        val flag = identity.qqField(key)?.lowercase() ?: return null
        return when (flag) {
            "1", "true", "yes" -> true
            "0", "false", "no" -> false
            else -> null
        }
    }
    val hugeVip = enabled("HugeVip")
    val lmFlag = enabled("LMFlag")
    val greenVip = enabled("GreenVip") ?: enabled("Vip") ?: enabled("YearFlag")
    val musicPkg = enabled("MusicPackage") ?: enabled("PayFlag")
    return when {
        hugeVip == true -> PlatformVipTier(known = true, active = true, vipType = 3, label = "超级会员", tier = 3)
        lmFlag == true -> PlatformVipTier(known = true, active = true, vipType = 2, label = "豪华绿钻", tier = 2)
        greenVip == true -> PlatformVipTier(known = true, active = true, vipType = 1, label = "绿钻", tier = 1)
        musicPkg == true -> PlatformVipTier(known = true, active = true, vipType = 1, label = "音乐包", tier = 1)
        hugeVip == false && lmFlag == false -> PlatformVipTier(known = true, active = false, vipType = 0, label = "", tier = 0)
        else -> PlatformVipTier(known = false, active = false)
    }
}

/** QQ's vip_login_base is authoritative only through data.identity. */
internal fun qqMusicVipState(root: JsonObject): Pair<Boolean, Boolean> {
    val tier = qqMusicVipTier(root)
    return tier.known to tier.active
}

private val QQ_PERCENT_ESCAPE_REGEX = Regex("%[0-9A-Fa-f]{2}")
private val QQ_HTML_NUMERIC_ENTITY_REGEX = Regex("&#(?:x([0-9A-Fa-f]{1,6})|([0-9]{1,7}));")

private fun decodeQqPercentUtf8(value: String): String {
    if (!QQ_PERCENT_ESCAPE_REGEX.containsMatchIn(value)) return value
    return runCatching {
        val out = java.io.ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length) {
                val hi = value[i + 1].digitToIntOrNull(16)
                val lo = value[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val bytes = ch.toString().toByteArray(Charsets.UTF_8)
            out.write(bytes)
            i++
        }
        String(out.toByteArray(), Charsets.UTF_8)
    }.getOrDefault(value)
}

internal fun decodeQqHexUtf8OrNull(value: String, allowAsciiOnly: Boolean = false): String? {
    if (value.length < 4 || value.length % 2 != 0) return null
    val allLowerHex = value.all { it in '0'..'9' || it in 'a'..'f' }
    val allUpperHex = !allLowerHex && value.all { it in '0'..'9' || it in 'A'..'F' }
    if (!allLowerHex && !allUpperHex) return null
    val bytes = ByteArray(value.length / 2)
    for (i in bytes.indices) {
        val hi = value[i * 2].digitToIntOrNull(16) ?: return null
        val lo = value[i * 2 + 1].digitToIntOrNull(16) ?: return null
        bytes[i] = ((hi shl 4) or lo).toByte()
    }
    val decoded = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: Exception) {
        return null
    }
    if (decoded.isBlank() || decoded.any { it == '\uFFFD' || it.isISOControl() }) return null
    val hasNonAscii = decoded.any { it.code > 0x7F && !Character.isWhitespace(it.code) }
    if (hasNonAscii) return decoded
    if (allowAsciiOnly && decoded.all { it.code in 0x20..0x7E }) return decoded
    return null
}

private fun decodeQqHtmlEntities(value: String): String {
    if ('&' !in value) return value
    val numericDecoded = QQ_HTML_NUMERIC_ENTITY_REGEX.replace(value) { match ->
        val codePoint = match.groupValues[1].takeIf(String::isNotEmpty)?.toIntOrNull(16)
            ?: match.groupValues[2].toIntOrNull()
        if (codePoint != null && Character.isValidCodePoint(codePoint) && !Character.isISOControl(codePoint)) {
            String(Character.toChars(codePoint))
        } else {
            match.value
        }
    }
    return numericDecoded
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
}

/**
 * Decodes QQ Music nicknames across API responses (`fcg_get_profile_homepage`, `GetPlaylistByUin`)
 * and login cookies (`ptnick_<uin>`). Handles URL percent-encoding, QQ's raw hex-encoded UTF-8
 * strings (e.g. `f09f8cb2f09f8cb2f09f8cb2` -> `🌲🌲🌲`, `e69dbee69e9c` -> `松果`), and HTML entities
 * while preserving plain ASCII/hex-like nicknames (e.g. `cafe`, `deadbeef`, `123456`).
 */
internal fun decodeQqNickname(
    raw: String,
    hexEncodedField: Boolean = false,
    knownReadableNickname: String = "",
): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val unescaped = decodeQqPercentUtf8(trimmed).trim()
    val hexDecoded = decodeQqHexUtf8OrNull(unescaped, allowAsciiOnly = hexEncodedField)
        ?: knownReadableNickname.trim().takeIf(String::isNotEmpty)?.let { readable ->
            decodeQqHexUtf8OrNull(unescaped, allowAsciiOnly = true)?.takeIf { it == readable }
        }
    return decodeQqHtmlEntities(hexDecoded ?: unescaped).trim()
}

/**
 * Resolves the QQ Music display nickname from `fcg_get_profile_homepage.fcg` and/or
 * `GetPlaylistByUin` without accidentally picking server `hostname` or unrelated fields.
 */
internal fun extractQqSessionNickname(
    profileRoot: JsonObject?,
    playlistRoot: JsonObject?,
    fallbackNickname: String = "",
): String {
    fun firstNonBlank(obj: JsonObject?, vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        (obj?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
    }
    fun deepFind(element: JsonElement?, keys: Set<String>): String? = when (element) {
        is JsonObject -> keys.firstNotNullOfOrNull { key ->
            (element[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
        } ?: element.values.firstNotNullOfOrNull { deepFind(it, keys) }
        else -> null
    }
    val profileOk = profileRoot != null &&
        ((profileRoot["code"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L) == 0L
    val profileData = if (profileOk) profileRoot["data"] as? JsonObject else null
    val profileCreator = profileData?.get("creator") as? JsonObject
    val fromProfile = firstNonBlank(profileCreator, "nick", "nickname")
        ?: deepFind(profileData, setOf("nick", "nickname"))

    val reqObj = playlistRoot?.get("req") as? JsonObject
    val playlistOk = playlistRoot != null &&
        ((playlistRoot["code"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L) == 0L &&
        ((reqObj?.get("code") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L) == 0L
    val playlistData = if (playlistOk) reqObj?.get("data") as? JsonObject else null
    val playlistCreator = playlistData?.get("creator") as? JsonObject
    val fromPlaylist = firstNonBlank(playlistCreator, "nick", "nickname", "Name")
        ?: firstNonBlank(playlistData, "nick", "nickname", "Name")
        ?: deepFind(playlistData, setOf("nick", "nickname"))

    val raw = fromProfile ?: fromPlaylist ?: return ""
    return decodeQqNickname(raw, hexEncodedField = false, knownReadableNickname = fallbackNickname)
}

internal fun resolveQqCookieNickname(values: Map<String, String>, uin: String): String {
    val plain = listOf("nickname", "nick", "qq_nickname")
        .firstNotNullOfOrNull { key -> values[key]?.trim()?.takeIf(String::isNotBlank) }
    if (plain != null) return decodeQqNickname(plain, hexEncodedField = false)
    val padded = uin.takeIf(String::isNotBlank)?.let { "0$it" }.orEmpty()
    val ptKeys = listOf("ptnick_$uin", "ptnick_$padded", "ptnick")
    val ptRaw = ptKeys.firstNotNullOfOrNull { key -> values[key]?.trim()?.takeIf(String::isNotBlank) }
        ?: values.entries.firstOrNull { (key, value) -> key.startsWith("ptnick_", true) && value.isNotBlank() }?.value
    return ptRaw?.let { decodeQqNickname(it, hexEncodedField = true) }.orEmpty()
}

internal suspend fun PlatformAccountRepository.loadAccountQqDaily(forceRefresh: Boolean, allowStaleOnFailure: Boolean): List<Song> {
    val source = MusicSource.QQ
    val store = context.platformAccountStore
    val preview = dailyPreviewState(source)
    val requestedAt = System.currentTimeMillis()
    return dailySongLoadLocks.computeIfAbsent(source) { Mutex() }.withLock {
        val prefs = store.data.first()
        val sessionGen = sessionGeneration(prefs, source)
        val cookie = decryptCookie(prefs, source)
        val owner = qqUin(cookie)
        if (sessionGen.isBlank() || owner.isBlank()) {
            preview.clear()
            return@withLock emptyList()
        }
        val window = currentDailyWindowDate()
        val token = preview.bind(owner)
        fun isCurrent(latest: Preferences): Boolean = sessionGeneration(latest, source) == sessionGen &&
            preview.isCurrent(token) && currentDailyWindowDate() == window
        suspend fun checkSession() {
            currentCoroutineContext().ensureActive()
            check(isCurrent(store.data.first())) { "QQ 音乐账号或推荐日期已变化，请重新加载每日推荐" }
        }
        val cached = qqDailyMemoryCache
            ?.takeIf { (gen, own, payload) -> gen == sessionGen && own == owner && payload.canRestore(source, owner, window) }
            ?.third
            ?: prefs[Keys.QQ_DAILY_SONGS]?.let { encoded ->
                runCatching { json.decodeFromString<CachedPlatformDailyPayload>(encoded) }.getOrNull()
            }?.takeIf { it.canRestore(source, owner, window) }?.also {
                qqDailyMemoryCache = Triple(sessionGen, owner, it)
            }
        val result = try {
            val values = normalizeQqQrCookies(cookieMap(cookie))
            val comm = qqDailyAccountComm(values, owner)
            if (cached != null && (!forceRefresh || cached.loadedAt >= requestedAt)) {
                cached
            } else {
                val daily = loadQqDailySongs(cookie, comm, values["euin"] ?: values["encryptUin"].orEmpty(), ::checkSession)
                CachedPlatformDailyPayload(window.toString(), System.currentTimeMillis(), daily.songs.map(::sanitizePlatformDailySong), owner, daily.id)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            checkSession()
            if (!isTransientMetadataFailure(failure)) {
                qqDailyMemoryCache = null
                preview.discard(token)
                store.edit { latest -> if (isCurrent(latest)) latest.remove(Keys.QQ_DAILY_SONGS) }
                throw failure
            }
            if (!allowStaleOnFailure || cached == null) throw failure
            cached
        }
        if (result !== cached) {
            store.edit { latest ->
                check(isCurrent(latest)) { "QQ 音乐账号或推荐日期已变化，请重新加载每日推荐" }
                latest[Keys.QQ_DAILY_SONGS] = json.encodeToString(result)
            }
            qqDailyMemoryCache = Triple(sessionGen, owner, result)
        }
        checkSession()
        check(preview.publish(token, window, result.songs, qualityReady = true)) { "每日推荐已更新，请重新加载" }
        result.songs
    }
}

internal suspend fun PlatformAccountRepository.loadQqDailySongs(cookie: String, comm: JsonObject, encryptedHostUin: String,
    checkSession: suspend () -> Unit): QqDailyPlaylist =
    readQqDailyPlaylist(encryptedHostUin) { module, method, param ->
        checkSession()
        val payload = buildJsonObject {
            put("comm", comm)
            put("req", buildJsonObject {
                put("module", module)
                put("method", method)
                put("param", param)
            })
        }
        val request = Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .post(payload.toString().toRequestBody(JSON))
            .header("Cookie", qqRequestCookie(cookie)).header("Referer", "https://y.qq.com/").build()
        try {
            qqDailyReadClient.newCall(request).readCancellable { response ->
                if (!response.isSuccessful) throw MetadataResponseException(response.code,
                    "QQ 音乐未提供每日推荐（HTTP ${response.code}），请检查登录状态后重试")
                response.body?.string()?.let({ qqResponseJson(it) }) ?: error("QQ 音乐未返回每日推荐数据，请检查登录状态后重试")
            }
        } catch (failure: java.io.IOException) {
            if (failure is javax.net.ssl.SSLException) error("暂时无法验证 QQ 音乐连接，请稍后重试")
            throw java.io.IOException("无法连接 QQ 音乐，请检查网络后重新加载每日推荐")
        }
    }

internal suspend fun PlatformAccountRepository.loadQqPlaylists(owner: MetadataOwner, previous: List<PlatformPlaylist>): QqLibraryDirectory {
    val cookie = requireCookie(MusicSource.QQ, owner.accountId)
    val uin = qqUin(cookie)
    check(uin.isNotBlank() && uin == owner.accountId) { "QQ 登录账号不一致，请重新读取音乐库" }
    val values = normalizeQqQrCookies(cookieMap(cookie))
    val encryptedOwner = qqPlaylistEncryptedOwner(values)
    val hasMusicTicket = !values["qm_keyst"].isNullOrBlank()
    return readQqLibraryDirectory(uin, previous) { group ->
        when (group) {
            QqLibraryGroup.FAVORITES -> {
                val section = if (hasMusicTicket && encryptedOwner != null) QqPlaylistSection.MUSICU_DETAIL
                    else QqPlaylistSection.FAVORITES
                val response = if (section == QqPlaylistSection.MUSICU_DETAIL) {
                    qqMusicuPlaylistPage(cookie, uin, "201", 0L, encryptedOwner, offset = 0, size = 1)
                } else qqRead(qqProfileOrderUrl(uin, "1", 0, 1), cookie)
                val page = parseQqPlaylistPage(response, section)
                val cover = page.rows.firstOrNull()?.let { parseQqPlaylistSong(it as JsonObject, section).remoteArtworkUrl }.orEmpty()
                val total = page.total
                check(total == null || page.rows.size <= total && (page.hasMore != true || page.rows.size < total)) {
                    "QQ 喜欢歌单数量与封面条目不一致"
                }
                val count = total ?: when {
                    page.hasMore == false -> page.rows.size
                    page.rows.isEmpty() -> error("QQ 暂未确认喜欢歌单的曲目总数")
                    else -> qqProfileSongs(cookie, uin).size.also { check(it >= page.rows.size) { "QQ 喜欢歌单在读取期间发生变化" } }
                }
                listOf(qqFavoritePlaylist(uin).copy(trackCount = count, artworkUrl = cover))
            }
            QqLibraryGroup.CREATED -> loadQqCreatedPlaylists(cookie, uin, confirmEmptySummary = true)
            QqLibraryGroup.COLLECTED -> if (hasMusicTicket) {
                val encrypted = qqCollectedAccountId(values, cookie, uin)
                readQqCollectedPlaylistPages(uin) { offset, size ->
                    requireMetadataOwner(owner)
                    executeQqMusicuRead(qqCollectedRequest(cookie, uin, encrypted, offset, size))
                }
            } else {
                readQqCatalogPages(QqPlaylistSection.COLLECTED, 100, uin) { offset, size ->
                    requireMetadataOwner(owner)
                    executeQqMusicuRead(qqCollectedCgiRequest(qqProfileOrderUrl(uin, "3", offset, offset + size - 1), cookie)).also {
                        if (offset == 0) validateQqCatalogStart(it, QqPlaylistSection.COLLECTED)
                    }
                }
            }
        }
    }
}

internal suspend fun PlatformAccountRepository.loadQqCreatedPlaylists(cookie: String, owner: String, confirmEmptySummary: Boolean = false): List<PlatformPlaylist> {
    if (!normalizeQqQrCookies(cookieMap(cookie))["qm_keyst"].isNullOrBlank()) {
        val request = qqMusicLibraryRequest(cookie, owner, "music.musicasset.PlaylistBaseRead", "GetPlaylistByUin",
            buildJsonObject { put("uin", owner) })
        try {
            parseQqOwnedCatalog(executeQqMusicuRead(request), owner)?.let { return it }
        } catch (_: QqPlaylistWriteUnknown) {
            // Some sessions receive only an incomplete directory envelope. Read the paged web directory instead.
        }
    }
    return readQqCatalogPages(QqPlaylistSection.CREATED, 100, owner) { offset, size ->
        val url = Uri.parse("https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss").buildUpon()
            .appendQueryParameter("hostuin", owner).appendQueryParameter("sin", offset.toString()).appendQueryParameter("size", size.toString())
            .appendQueryParameter("format", "json").appendQueryParameter("inCharset", "utf8")
            .appendQueryParameter("outCharset", "utf-8").build().toString()
        qqRead(url, cookie, "https://y.qq.com/portal/profile.html").also {
            if (confirmEmptySummary && offset == 0) validateQqCatalogStart(it, QqPlaylistSection.CREATED)
        }
    }
}

internal fun PlatformAccountRepository.qqProfileOrderUrl(uin: String, reqType: String, start: Int, end: Int): String =
    Uri.parse("https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg").buildUpon().apply {
        linkedMapOf(
            "format" to "json", "inCharset" to "utf8", "outCharset" to "utf-8",
            "platform" to "yqq.json", "needNewCode" to "0", "loginUin" to uin,
            "hostUin" to "0", "notice" to "0", "g_tk" to "5381", "ct" to "20",
            "cid" to "205360956", "userid" to uin, "reqtype" to reqType,
            "sin" to start.toString(), "ein" to end.toString(),
        ).forEach { (key, value) -> appendQueryParameter(key, value) }
    }.build().toString()

internal suspend fun PlatformAccountRepository.qqProfileSongs(cookie: String, uin: String, catalogCount: Int? = null): List<Song> =
    qqOwnedPlaylistSongs(qqFavoritePlaylist(uin), cookie, uin, catalogCount)

internal suspend fun PlatformAccountRepository.qqOwnedPlaylistSongs(playlist: PlatformPlaylist, cookie: String, uin: String, catalogCount: Int? = null): List<Song> {
    val dirId = qqDirectoryId(playlist) ?: error("QQ 歌单目录编号无效")
    val tid = qqPublishedPlaylistId(playlist)
    val values = normalizeQqQrCookies(cookieMap(cookie))
    val encryptedUin = qqPlaylistEncryptedOwner(values)
    if (!values["qm_keyst"].isNullOrBlank() && (tid > 0L || encryptedUin != null)) {
        return readQqSongPages(QqPlaylistSection.MUSICU_DETAIL, 100, catalogCount = catalogCount) { offset, size ->
            qqMusicuPlaylistPage(cookie, uin, dirId, tid, encryptedUin, offset, size)
        }
    }
    // Older sessions may have no encrypted account ID or a separately published playlist ID.
    return if (dirId == "201") readQqSongPages(QqPlaylistSection.FAVORITES, 500, catalogCount = catalogCount) { offset, size ->
        qqRead(qqProfileOrderUrl(uin, "1", offset, offset + size - 1), cookie)
    } else qqDirectorySongs(cookie, uin, dirId, catalogCount)
}

internal fun PlatformAccountRepository.qqPlaylistEncryptedOwner(values: Map<String, String>): String? =
    listOf("encryptUin", "euin", "encrypt_uin", "encryptuin").firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }

internal suspend fun PlatformAccountRepository.qqCollectedAccountId(values: Map<String, String>, cookie: String, uin: String): String {
    qqCollectedEncryptedOwner(values::get)?.let { return it }
    val url = "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg".toHttpUrl().newBuilder()
        .addQueryParameter("cid", "205360838").addQueryParameter("userid", uin)
        .addQueryParameter("reqfrom", "1").addQueryParameter("format", "json").build()
    return qqCollectedProfileOwner(executeQqMusicuRead(qqCollectedCgiRequest(url.toString(), cookie)), uin)
}

internal suspend fun PlatformAccountRepository.qqMusicuPlaylistPage(
    cookie: String, uin: String, dirId: String, tid: Long, encryptedUin: String?, offset: Int, size: Int,
): JsonObject {
    val request = qqMusicLibraryRequest(cookie, uin, "music.srfDissInfo.DissInfo", "CgiGetDiss",
        qqPlaylistPageParams(dirId.toLong(), tid, encryptedUin, offset, size))
    return executeQqMusicuRead(request).also { validateQqOwnedPlaylistPage(it, uin, dirId, tid, encryptedUin, offset == 0) }
}

internal suspend fun PlatformAccountRepository.executeQqMusicuRead(request: Request): JsonObject =
    qqDailyReadClient.newCall(request.newBuilder().cacheControl(okhttp3.CacheControl.FORCE_NETWORK).build()).readCancellable { response ->
        if (!response.isSuccessful) throw MetadataResponseException(response.code, "QQ 歌单读取失败（HTTP ${response.code}）")
        qqResponseJson(response.body.string()) ?: error("QQ 歌单响应格式无效")
    }

internal suspend fun PlatformAccountRepository.qqDirectorySongs(cookie: String, uin: String, dirId: String, catalogCount: Int? = null): List<Song> =
    readQqSongPages(QqPlaylistSection.DIRECTORY, 500, dirId, catalogCount) { offset, size ->
        val url = Uri.parse("https://s.plcloud.music.qq.com/fcgi-bin/fcg_musiclist_getinfo.fcg").buildUpon().apply {
            linkedMapOf(
                "uin" to uin, "dirid" to dirId, "new" to "0", "dirinfo" to "1", "miniportal" to "1",
                "fromDir2Diss" to "1", "mobile" to "1", "from" to offset.toString(), "to" to (offset + size - 1).toString(),
                "format" to "json", "g_tk" to "5381",
            ).forEach { (key, value) -> appendQueryParameter(key, value) }
        }.build().toString()
        qqRead(url, cookie, "https://y.qq.com/w/myalbum.html")
    }

internal suspend fun PlatformAccountRepository.loadQqPlaylistSongs(playlist: PlatformPlaylist, cookie: String, owner: MetadataOwner): Pair<PlatformPlaylist, List<Song>> {
    val uin = qqUin(cookie).takeIf(String::isNotBlank) ?: error("QQ 登录缺少账号标识")
    val dirId = qqDirectoryId(playlist)
    val catalogCount = playlist.trackCount.takeIf { it > 0 || playlist.platformData["qq_count_known"] == "true" }
    val collected = !playlist.owned && !playlist.writable && !playlist.favorite
    val values = normalizeQqQrCookies(cookieMap(cookie))
    val songs = when {
        dirId != null -> qqOwnedPlaylistSongs(playlist, cookie, uin, catalogCount)
        playlist.id.startsWith(QQ_DIR_PREFIX) -> error("QQ 歌单目录编号无效")
        collected && !values["qm_keyst"].isNullOrBlank() -> {
            val encrypted = qqCollectedAccountId(values, cookie, uin)
            readQqCollectedSongPages(playlist) { offset, size ->
                requireMetadataOwner(owner)
                executeQqMusicuRead(qqCollectedRequest(cookie, uin, encrypted, offset, size, playlist.id.toLong()))
            }
        }
        else -> {
            val url = Uri.parse("https://i.y.qq.com/qzone-music/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg").buildUpon().apply {
                linkedMapOf(
                    "type" to "1", "json" to "1", "utf8" to "1", "onlysong" to "0",
                    "disstid" to playlist.id, "format" to "json", "g_tk" to "5381",
                    "loginUin" to "0", "hostUin" to "0", "inCharset" to "utf8",
                    "outCharset" to "utf-8", "notice" to "0", "platform" to "yqq", "needNewCode" to "0",
                ).forEach { (key, value) -> appendQueryParameter(key, value) }
            }.build().toString()
            suspend fun readAccountSongs() = readQqSongPages(QqPlaylistSection.STANDARD, 500, playlist.id, catalogCount) { _, _ ->
                if (collected) executeQqMusicuRead(qqCollectedCgiRequest(url, cookie)).also { validateQqCollectedDocument(it, playlist.id) }
                else qqRead(url, cookie)
            }
            if (collected) {
                readQqCollectedPlaylistSongs(playlist, ::readAccountSongs) { id ->
                    requireMetadataOwner(owner)
                    qqCatalog.publicPlaylist(id)
                }
            } else readAccountSongs()
        }
    }
    return playlist.copy(trackCount = songs.size) to songs
}

internal suspend fun PlatformAccountRepository.createQqAccountPlaylist(name: String, expectedOwner: String?, onCreated: (PlatformPlaylist) -> Unit): List<PlatformPlaylist> =
    withQqCatalogWrite(expectedOwner) { owner, cookie ->
        val before = loadQqCreatedPlaylists(cookie, owner.accountId)
        requireMetadataOwner(owner)
        val receipt = try { qqCreatePlaylist(name, cookie, owner.accountId) } catch (_: QqPlaylistWriteUnknown) { null }
        val confirmed = readQqMutationResult(read = {
            val rows = readQqCreatedAfterWrite(owner, cookie) ?: return@readQqMutationResult null
            confirmedQqCreatedPlaylist(before, rows, name, receipt)?.let { it to rows }
        }) ?: error("QQ 目录未能确认新建的歌单，请稍后刷新核对")
        val rows = publishQqOwnedCatalog(owner, confirmed.second)
        onCreated(confirmed.first)
        rows
    }

internal suspend fun PlatformAccountRepository.deleteQqAccountPlaylist(playlistId: String, expectedOwner: String?): List<PlatformPlaylist> =
    withQqCatalogWrite(expectedOwner) { owner, cookie ->
        val before = loadQqCreatedPlaylists(cookie, owner.accountId)
        val selected = cachedPlaylist(MusicSource.QQ, playlistId)
        val selectedDir = selected?.takeIf { it.platformData["qq_owner"] == owner.accountId }?.let(::qqDirectoryId)
        val target = before.singleOrNull { it.id == playlistId || (selectedDir != null && qqDirectoryId(it) == selectedDir) }
            ?: error("未找到当前 QQ 账号的自建歌单，请刷新后重试")
        requireMetadataOwner(owner)
        try { qqDeletePlaylist(target, cookie, owner.accountId) } catch (_: QqPlaylistWriteUnknown) { /* Confirm from the directory. */ }
        val directory = qqDirectoryId(target)
        val rows = readQqMutationResult(read = {
            readQqCreatedAfterWrite(owner, cookie)?.takeIf { current ->
                current.none { it.id == target.id || qqDirectoryId(it) == directory }
            }
        }) ?: error("QQ 目录未能确认删除，请稍后刷新核对")
        val remaining = publishQqOwnedCatalog(owner, rows)
        for (id in setOf(playlistId, target.id)) {
            invalidatePlaylistSongs(MusicSource.QQ, id)
            playlistDiskCache.remove(MusicSource.QQ, owner.accountId, id)
        }
        requireMetadataOwner(owner)
        remaining
    }

internal suspend fun PlatformAccountRepository.readQqCreatedAfterWrite(owner: MetadataOwner, cookie: String): List<PlatformPlaylist>? {
    requireMetadataOwner(owner)
    val rows = try {
        loadQqCreatedPlaylists(cookie, owner.accountId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    requireMetadataOwner(owner)
    return rows
}

internal suspend fun <T> PlatformAccountRepository.withQqCatalogWrite(expectedOwner: String?, write: suspend (MetadataOwner, String) -> T): T {
    val source = MusicSource.QQ
    val owner = metadataOwner(source)
    check(owner.accountId.isNotBlank() && (expectedOwner == null || owner.accountId == expectedOwner)) { "QQ 音乐账号已切换，请重试" }
    return favoriteWriteLanes.withLock("QQ:account:${owner.accountId}") {
        restoreCachedPlaylists(source)
        playlistLoadLocks.computeIfAbsent(source) { Mutex() }.withLock {
            requireMetadataOwner(owner)
            val cookie = requireCookie(source, owner.accountId)
            requireMetadataOwner(owner)
            write(owner, cookie)
        }
    }
}

/** Caller holds the account's catalog lock. Only the owned section was checked by this read. */
internal suspend fun PlatformAccountRepository.publishQqOwnedCatalog(owner: MetadataOwner, owned: List<PlatformPlaylist>): List<PlatformPlaylist> {
    requireMetadataOwner(owner)
    val source = owner.source
    val previous = retainedCatalog(owner)
    val remaining = synchronized(metadataGuard) {
        if (metadataOwners[source] != owner) throw CancellationException("Account changed")
        val existing = playlistCache.value[source].orEmpty()
        val combined = (existing.filter { it.favorite } + owned + existing.filterNot { it.owned }).distinctBy(PlatformPlaylist::id)
        playlistCache.update { it + (source to combined) }
        playlistLoadRevisions.computeIfAbsent(source) { AtomicLong() }.incrementAndGet()
        combined
    }
    val completeCatalog = catalogRefresh.value[source]?.takeIf { it.owner == owner }?.state?.errorMessage == null
    if (previous != null && completeCatalog) playlistCatalogDiskCache.writePlatform(source, owner.accountId, remaining, previous.updatedAtMs,
        commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
    requireMetadataOwner(owner)
    return remaining
}

internal suspend fun PlatformAccountRepository.qqCreatePlaylist(name: String, cookie: String, owner: String): PlatformPlaylist {
    val request = qqMusicLibraryRequest(cookie, owner, QQ_PLAYLIST_BASE_WRITE, "AddPlaylist", buildJsonObject { put("dirName", name) })
    val data = qqPlaylistWriteData(sendQqWrite(request))
    // New responses put the IDs in result; older responses put them directly in data.
    val result = data["result"] as? JsonObject ?: data
    val dirId = (result.qqId("dirId") ?: result.qqId("dirid"))?.takeUnless { it == "201" }
    val tid = result.qqId("tid")
    if (dirId == null && tid == null) throw QqPlaylistWriteUnknown()
    return PlatformPlaylist(
        source = MusicSource.QQ, id = tid ?: "$QQ_DIR_PREFIX$dirId",
        name = result.qqField("dirName")?.takeIf(String::isNotBlank) ?: name,
        writable = dirId != null,
        platformData = buildMap { put("qq_owner", owner); dirId?.let { put("dirid", it) } }, owned = true,
    )
}

internal suspend fun PlatformAccountRepository.qqDeletePlaylist(playlist: PlatformPlaylist, cookie: String, owner: String) {
    check(playlist.source == MusicSource.QQ && playlist.owned && playlist.writable && !playlist.favorite &&
        playlist.platformData["qq_owner"] == owner) { "该 QQ 音乐歌单不能删除" }
    val dirId = qqDirectoryId(playlist)?.toLongOrNull() ?: error("QQ 音乐歌单缺少可写目录 ID，请刷新后重试")
    val request = qqMusicLibraryRequest(cookie, owner, QQ_PLAYLIST_BASE_WRITE, "DelPlaylist", buildJsonObject { put("dirId", dirId) })
    qqPlaylistWriteData(sendQqWrite(request))
}

internal suspend fun PlatformAccountRepository.readQqDirectoryMembership(owner: MetadataOwner, cookie: String, playlist: PlatformPlaylist, song: Song): QqDirectoryObservation {
    requireMetadataOwner(owner)
    val rows = qqOwnedPlaylistSongs(playlist, cookie, owner.accountId)
    requireMetadataOwner(owner)
    val (track, present) = readQqTrackMembership(rows, song, qqCatalog::resolveSongIdentifiers)
    requireMetadataOwner(owner)
    return QqDirectoryObservation(rows, track, present)
}

internal suspend fun PlatformAccountRepository.resolveQqWritablePlaylist(owner: MetadataOwner, cookie: String, selected: PlatformPlaylist): PlatformPlaylist {
    val playlist = playlistMetadata(MusicSource.QQ, selected.id)
    if (playlist.platformData["qq_owner"] == owner.accountId) return playlist
    check(playlist.platformData["qq_owner"] == null) { "QQ 歌单所属账号已更改，请刷新" }
    val directory = qqDirectoryId(playlist) ?: error("QQ 歌单缺少可核对的目录编号")
    val alternate = loadQqCreatedPlaylists(cookie, owner.accountId).findPlatformPlaylist(MusicSource.QQ, playlist.id)
    requireMetadataOwner(owner)
    return alternate?.takeIf { it.owned && it.writable && qqDirectoryId(it) == directory }
        ?: error("当前 QQ 账号尚未确认这个自建歌单，请刷新")
}

internal fun PlatformAccountRepository.qqSongHeart(owner: MetadataOwner, cookie: String, song: Song) = QqSongHeart(song, cookie, owner.accountId) { request ->
    requireMetadataOwner(owner)
    executeQqMusicuRead(request).also { requireMetadataOwner(owner) }
}

/** A response for one MID cannot replace the account's full favorites list. */
internal suspend fun PlatformAccountRepository.publishQqFavoriteRead(
    owner: MetadataOwner, state: FavoriteStateLedger, read: FavoriteStateLedger.ReadLease, observed: QqSongHeartStatus, requestedKey: String,
): Boolean {
    requireMetadataOwner(owner)
    if (owner.accountId != read.accountId || !state.isCurrent(read)) throw CancellationException("Account changed")
    if (!state.acceptRead(read, observed.key, observed.liked, System.currentTimeMillis())) QqHeartIssue.STATE_CHANGED.fail()
    publishFavoriteState(MusicSource.QQ, state)
    persistFavoriteState(MusicSource.QQ, state)
    val liked = observed.confirmedFor(requestedKey, state)
    favoriteCheckedAt.mark(observed.key)
    if (requestedKey != observed.key) favoriteCheckedAt.mark(requestedKey)
    return liked
}

internal suspend fun PlatformAccountRepository.refreshQqLiked(song: Song): Boolean {
    val owner = metadataOwner(MusicSource.QQ)
    check(owner.accountId.isNotBlank()) { "请先登录 QQ 音乐" }
    val key = song.favoriteIdentityKey()
    restoreLiked(MusicSource.QQ)
    return favoriteReadLanes.withLock(key) {
        requireMetadataOwner(owner)
        val recent = favoriteStateLock.withLock {
            favoriteStates[MusicSource.QQ]?.takeIf { it.token().accountId == owner.accountId && favoriteCheckedAt.isRecent(key) }?.lookup(key)
        }
        if (recent != null) return@withLock recent
        withFavoriteRead(MusicSource.QQ) { lease ->
            val cookie = requireCookie(MusicSource.QQ, owner.accountId)
            val result = qqSongHeart(owner, cookie, song).status()
            favoriteStateLock.withLock {
                publishQqFavoriteRead(owner, favoriteStates.getValue(MusicSource.QQ), checkNotNull(lease), result, key)
            }
        }
    }
}

internal suspend fun PlatformAccountRepository.mutateQqTrack(
    selected: PlatformPlaylist?, song: Song, desired: Boolean?, expectedOwner: String?, expectedCredentialGeneration: String? = null,
): Boolean {
    require(song.source == MusicSource.QQ && (selected == null || selected.source == MusicSource.QQ)) { "歌曲来源与目标歌单不一致" }
    val favorite = selected == null || selected.id == QQ_FAVORITES_ID
    val ids = song.qqSongIdentifiers()
    if (ids.id == null && ids.mid == null) {
        if (favorite) QqHeartIssue.TRACK_UNKNOWN.fail()
        error("缺少有效的 QQ 曲目标识，无法操作歌单")
    }
    val owner = metadataOwner(MusicSource.QQ)
    val account = owner.accountId
    check(account.isNotBlank()) { "请先登录 QQ 音乐" }
    check((expectedOwner == null || expectedOwner == account) &&
        (expectedCredentialGeneration.isNullOrBlank() || expectedCredentialGeneration == owner.credentialHash)) { "音乐账号已切换，请重试" }
    check(selected?.platformData?.get("qq_owner")?.let { it == account } != false) { "QQ 歌单所属账号已更改，请刷新" }
    // A number-only identity and a MID-only identity can refer to the same song.
    return favoriteWriteLanes.withLock("QQ:account:$account") {
        requireMetadataOwner(owner)
        val cookie = requireCookie(MusicSource.QQ, account)
        if (selected != null) {
            check(selected.writable && selected.owned) { "该 QQ 歌单不可编辑" }
            check(expectedOwner != null || selected.platformData["qq_owner"] == account) { "请刷新并重新选择当前 QQ 账号的歌单" }
        }
        val playlist = if (favorite) qqFavoritePlaylist(account, cachedPlaylist(MusicSource.QQ, QQ_FAVORITES_ID))
            else resolveQqWritablePlaylist(owner, cookie, checkNotNull(selected))
        val dirId = qqDirectoryId(playlist) ?: error("QQ 歌单缺少可编辑目录编号，请刷新后重试")
        check(playlist.writable && (selected == null || qqDirectoryId(selected)?.let { it == dirId } != false)) { "QQ 歌单归属已更改，请刷新" }

        if (favorite) return@withLock mutateQqSongHeart(owner, cookie, playlist, song, desired)
        suspend fun cacheObservation(observed: QqDirectoryObservation, readRevision: Long) {
            updateCachedPlaylistSongs(playlist, account, owner, confirmedDetail = playlist to observed.rows,
                qqReadRevision = readRevision, transform = observed::reconcile)
        }

        val preflightRevision = songNetworkRevision.get()
        val before = readQqDirectoryMembership(owner, cookie, playlist, song)
        val target = qqTrackWriteTarget(before.present, desired) ?: run {
            cacheObservation(before, preflightRevision)
            requireMetadataOwner(owner)
            return@withLock before.present
        }
        val track = resolveQqWriteSong(before.track, qqCatalog::playlistWriteMetadata)
        check(qqPlaylistMembership(before.rows, track) == before.present) { "QQ 曲目标识与歌单不一致，已停止操作" }
        val request = qqTrackWriteRequest(cookie, account, playlist, track, target)
        requireMetadataOwner(owner)
        var readback: QqDirectoryObservation? = null
        var readbackRevision = preflightRevision
        try {
            confirmQqTrackWrite(target, write = {
                submitQqTrackChange(owner, request, favorite = false)
            }, readBack = {
                try {
                    val revision = songNetworkRevision.get()
                    readQqDirectoryMembership(owner, cookie, playlist, track).also {
                        readback = it
                        readbackRevision = revision
                    }.present
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            })
        } finally {
            withContext(NonCancellable) {
                val actual = readback
                if (actual != null && metadataOwnerIsCurrent(owner)) {
                    cacheObservation(actual, readbackRevision)
                    _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.QQ, playlist.id))
                }
            }
        }
        requireMetadataOwner(owner)
        target
    }
}

internal suspend fun PlatformAccountRepository.mutateQqSongHeart(
    owner: MetadataOwner, cookie: String, playlist: PlatformPlaylist, song: Song, desired: Boolean?,
): Boolean {
    val source = MusicSource.QQ
    val account = owner.accountId
    restoreLiked(source)
    val heart = qqSongHeart(owner, cookie, song)
    val before = withFavoriteRead(source) { read ->
        val status = heart.status()
        favoriteStateLock.withLock {
            publishQqFavoriteRead(owner, favoriteStates.getValue(source), checkNotNull(read), status, song.favoriteIdentityKey())
        }
    }
    val target = qqTrackWriteTarget(before, desired) ?: return before
    val track = heart.trackForWrite()
    val request = qqTrackWriteRequest(cookie, account, playlist, track, target)
    requireMetadataOwner(owner)
    val change = favoriteStateLock.withLock {
        val state = favoriteStates.getValue(source)
        check(state.token().accountId == account) { "音乐账号已切换，请重试" }
        state.beginMutation(track.favoriteIdentityKey(), target, showPending = false)
            .also { publishFavoriteState(source, state) }
    }
    var readback: QqSongHeartStatus? = null
    var readRevision = songNetworkRevision.get()
    try {
        confirmQqTrackWrite(target, unconfirmed = ::unconfirmedQqSongHeart, write = { submitQqTrackChange(owner, request, favorite = true) }, readBack = {
            try {
                val revision = songNetworkRevision.get()
                heart.status().also { readback = it; readRevision = revision }.liked
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refused: QqMusicuRejected) {
                throw refused
            } catch (http: MetadataResponseException) {
                if (http.statusCode in 400..499) throw http
                null
            } catch (_: Exception) {
                null
            }
        })
    } finally {
        withContext(NonCancellable) {
            val actual = readback
            val current = favoriteStateLock.withLock {
                val state = favoriteStates.getValue(source)
                val sameOwner = metadataOwnerIsCurrent(owner)
                val now = System.currentTimeMillis()
                if (!state.finishMutation(change, sameOwner && actual?.liked == target, now) || !sameOwner) return@withLock false
                favoriteCheckedAt.removeAll { it.startsWith("QQ:") }
                if (actual != null) {
                    val read = state.beginRead()
                    try { state.acceptRead(read, actual.key, actual.liked, now) } finally { state.endRead(read) }
                    favoriteCheckedAt.mark(actual.key)
                }
                publishFavoriteState(source, state)
                if (actual != null) persistFavoriteState(source, state)
                true
            }
            if (current && actual != null && metadataOwnerIsCurrent(owner)) {
                updateCachedPlaylistSongs(playlist, account, owner, qqReadRevision = readRevision) { rows ->
                    reconcileQqSongHeart(rows, track, actual.liked)
                }
                _playlistMutations.emit(PlatformPlaylistMutation(source, playlist.id))
            }
        }
    }
    requireMetadataOwner(owner)
    val verified = track.qqSongIdentifiers()
    if (target) dailyHearts.recordConfirmed("QQ", account, "QQ:${verified.mid}", true)
    else listOfNotNull(verified.mid, verified.id).forEach { dailyHearts.recordConfirmed("QQ", account, "QQ:$it", false) }
    return target
}

internal suspend fun PlatformAccountRepository.submitQqTrackChange(owner: MetadataOwner, request: Request, favorite: Boolean): QqWriteReceipt {
    requireMetadataOwner(owner)
    return try {
        val reply = sendQqWrite(request)
        if (favorite) qqSongHeartWriteReceipt(reply) else {
            qqPlaylistWriteData(reply)
            QqWriteReceipt.ACCEPTED
        }
    } catch (_: QqPlaylistWriteUnknown) {
        QqWriteReceipt.UNKNOWN
    } catch (refused: QqMusicuRejected) {
        if (favorite) throw QqMusicuRejected(refused.code, favorite = true)
        throw refused
    }
}

internal suspend fun PlatformAccountRepository.sendQqWrite(request: Request): JsonObject? {
    val once = request.newBuilder().tag(java.util.concurrent.atomic.AtomicBoolean::class.java, java.util.concurrent.atomic.AtomicBoolean())
    request.body?.let { once.method(request.method, albumCollectionOneShotBody(it)) }
    return try {
        qqWriteClient.newCall(once.build()).readCancellable { response ->
            when {
                response.isSuccessful -> qqResponseJson(response.body.string())
                response.code == 401 || response.code == 403 -> throw QqMusicuRejected(response.code.toLong())
                else -> null
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (refused: QqMusicuRejected) {
        throw refused
    } catch (_: Exception) {
        null
    }
}

internal fun PlatformAccountRepository.qqResponseJson(body: String): JsonObject? {
    val text = body.trim()
    val jsonText = if (text.startsWith('{')) text else {
        val open = text.indexOf('(')
        if (open <= 0 || !QQ_JSONP_CALLBACK_REGEX.matches(text.substring(0, open).trim())) return null
        val call = text.removeSuffix(";").trimEnd()
        if (!call.endsWith(')')) return null
        call.substring(open + 1, call.length - 1)
    }
    return runCatching { json.parseToJsonElement(jsonText) as? JsonObject }.getOrNull()
}

internal suspend fun PlatformAccountRepository.qqRead(url: String, cookie: String, referer: String = "https://y.qq.com/"): JsonObject {
    val request = Request.Builder().url(url).get().cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
        .header("Cookie", qqRequestCookie(cookie)).header("Referer", referer).build()
    return try {
        client.newCall(request).readCancellable { response ->
            if (!response.isSuccessful) throw MetadataResponseException(response.code, "QQ 歌单读取失败（HTTP ${response.code}）")
            response.body?.string()?.let({ qqResponseJson(it) }) ?: error("QQ 歌单响应格式无效，保留已有内容")
        }
    } catch (error: java.io.IOException) {
        throw java.io.IOException("QQ 歌单读取失败，请检查网络后刷新")
    }
}

/**
 * Refreshes an expiring or rejected QQ Music `musickey`/`qm_keyst` via `music.login.LoginServer.Login`
 * (`loginMode = 2`) and atomically persists the rotated ticket without clearing playlists or favorites.
 */
internal suspend fun PlatformAccountRepository.refreshQqMusicKeyIfPossibleImpl(
    staleCookie: String,
    force: Boolean,
): QqKeyRefreshOutcome = withContext(Dispatchers.IO) {
    if (!hasQqRefreshCredentials(staleCookie)) return@withContext QqKeyRefreshOutcome.Unavailable
    if (!force && !isQqMusicKeyNearExpiry(staleCookie)) return@withContext QqKeyRefreshOutcome.Unavailable
    qqKeyRefreshMutex.withLock {
        val currentPrefs = context.platformAccountStore.data.first()
        val liveCookie = decryptCookie(currentPrefs, MusicSource.QQ)
        if (liveCookie.isBlank()) return@withLock QqKeyRefreshOutcome.Unavailable
        if (liveCookie != staleCookie) {
            val liveKey = cookieMap(liveCookie)["qm_keyst"]
            val staleKey = cookieMap(staleCookie)["qm_keyst"]
            if (!liveKey.isNullOrBlank() && liveKey != staleKey) {
                return@withLock QqKeyRefreshOutcome.Refreshed(liveCookie)
            }
        }
        val digest = credentialDigest(staleCookie)
        if (digest in qqKeyKnownExpiredDigests) return@withLock QqKeyRefreshOutcome.Expired
        val nowMs = System.currentTimeMillis()
        val cooldownUntil = qqKeyRefreshCooldownUntilMs[digest] ?: 0L
        if (nowMs < cooldownUntil) return@withLock QqKeyRefreshOutcome.Unavailable
        val uinKey = qqUin(staleCookie)
        val lastSuccessMs = qqKeyLastRefreshedAtMs[uinKey] ?: 0L
        if (uinKey.isNotBlank() && !isQqMusicKeyNearExpiry(staleCookie) && nowMs - lastSuccessMs < 5 * 60_000L) {
            return@withLock QqKeyRefreshOutcome.Unavailable
        }

        val payload = buildQqRefreshPayload(staleCookie) ?: return@withLock QqKeyRefreshOutcome.Unavailable
        val safeCookie = qqRequestCookie(staleCookie)
        var sawAuthExpired = false
        for (endpoint in QQ_REFRESH_ENDPOINTS) {
            try {
                val request = Request.Builder()
                    .url(endpoint)
                    .post(payload.toString().toRequestBody(JSON))
                    .header("User-Agent", QQ_PC_UA)
                    .header("Referer", "https://y.qq.com/")
                    .header("Origin", "https://y.qq.com")
                    .apply { if (safeCookie.isNotBlank()) header("Cookie", safeCookie) }
                    .build()
                val outcome: QqKeyRefreshOutcome? = client.newCall(request).readCancellable { response ->
                    if (!response.isSuccessful) return@readCancellable null
                    val responseCookies = parseResponseCookies(
                        response.request.url,
                        response.headers.values("Set-Cookie"),
                    )
                    val body = response.body.string()
                    val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                        ?: return@readCancellable null
                    val rootCode = root.numberOf("code") ?: 0
                    val req = root["req"] as? JsonObject
                    val reqCode = req?.numberOf("code") ?: -1
                    if (rootCode in QQ_AUTH_EXPIRED_CODES || reqCode in QQ_AUTH_EXPIRED_CODES) {
                        sawAuthExpired = true
                        return@readCancellable QqKeyRefreshOutcome.Expired
                    }
                    if (rootCode != 0 || reqCode != 0) return@readCancellable null
                    val data = req?.get("data") as? JsonObject ?: return@readCancellable null
                    val merged = mergeRefreshedQqCookies(staleCookie, data, responseCookies)
                        ?: return@readCancellable null
                    QqKeyRefreshOutcome.Refreshed(merged)
                }
                if (outcome is QqKeyRefreshOutcome.Refreshed) {
                    val encrypted = encryptPlatformSecret(outcome.cookie)
                    var persistedGen = ""
                    var persisted = false
                    context.platformAccountStore.edit { prefs ->
                        if (decryptCookie(prefs, MusicSource.QQ) == staleCookie) {
                            val stableGen = nextGenerationForSilentTokenRotation(
                                previousEncryptedCredential = prefs[Keys.QQ],
                                persistedGeneration = prefs[Keys.QQ_SESSION_GENERATION],
                                rotatedEncryptedCredential = encrypted,
                                digest = { credentialDigest(it) },
                            )
                            prefs[Keys.QQ] = encrypted
                            prefs[Keys.QQ_SESSION_GENERATION] = stableGen
                            persistedGen = stableGen
                            persisted = true
                        }
                    }
                    if (!persisted) {
                        val latest = decryptCookie(context.platformAccountStore.data.first(), MusicSource.QQ)
                        return@withLock if (latest.isNotBlank() && latest != staleCookie) {
                            QqKeyRefreshOutcome.Refreshed(latest)
                        } else {
                            QqKeyRefreshOutcome.Unavailable
                        }
                    }
                    cacheDecryptedCookie(MusicSource.QQ, encrypted, outcome.cookie)
                    val updatedUserId = qqUin(outcome.cookie)
                    refreshedSessions.update { current ->
                        val prev = current[MusicSource.QQ]
                        if (prev != null && prev.userId == updatedUserId) {
                            current + (MusicSource.QQ to prev.copy(
                                credentialGeneration = persistedGen,
                                writeReady = true,
                                sessionExpired = false,
                                message = "",
                            ))
                        } else current
                    }
                    qqKeyRefreshCooldownUntilMs.remove(digest)
                    qqKeyKnownExpiredDigests.remove(digest)
                    if (updatedUserId.isNotBlank()) qqKeyLastRefreshedAtMs[updatedUserId] = System.currentTimeMillis()
                    Log.i("SongQqAuth", "Refreshed QQ musickey successfully")
                    return@withLock outcome
                }
                if (outcome is QqKeyRefreshOutcome.Expired) break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Try next QQ endpoint.
            }
        }
        if (sawAuthExpired) {
            qqKeyKnownExpiredDigests.add(digest)
            Log.w("SongQqAuth", "QQ musickey refresh rejected as expired")
            return@withLock QqKeyRefreshOutcome.Expired
        }
        qqKeyRefreshCooldownUntilMs[digest] = nowMs + 60_000L
        QqKeyRefreshOutcome.Unavailable
    }
}

internal suspend fun PlatformAccountRepository.refreshQqSession(base: PlatformSession, cookie: String): PlatformSession {
    if (!base.loggedIn) return base
    var effectiveCookie = cookie
    var refreshedInCall = false
    val shouldProactivelyRefresh = isQqMusicKeyNearExpiry(cookie) ||
        (hasQqRefreshCredentials(cookie) && !hasQqMusicKeyTimestamp(cookie))
    if (shouldProactivelyRefresh) {
        when (val outcome = refreshQqMusicKeyIfPossible(cookie, force = !hasQqMusicKeyTimestamp(cookie))) {
            is QqKeyRefreshOutcome.Refreshed -> {
                effectiveCookie = outcome.cookie
                refreshedInCall = true
            }
            QqKeyRefreshOutcome.Expired -> {
                return base.copy(
                    writeReady = false,
                    sessionExpired = true,
                    message = "QQ 音乐登录已过期，请重新登录",
                )
            }
            QqKeyRefreshOutcome.Unavailable -> Unit
        }
    }
    val cookieValues = cookieMap(effectiveCookie)
    val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
        .firstNotNullOfOrNull { key -> cookieValues[key]?.takeIf(String::isNotBlank) }.orEmpty()
    val gTk = if (authKey.isNotBlank()) qqGtkHash(authKey).toString() else "5381"
    val url = Uri.parse("https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg").buildUpon().apply {
        linkedMapOf(
            "cid" to "205360838", "userid" to base.userId, "reqfrom" to "1",
            "g_tk" to gTk, "loginUin" to base.userId, "hostUin" to "0",
            "format" to "json", "inCharset" to "utf8", "outCharset" to "utf-8",
            "notice" to "0", "platform" to "yqq.json", "needNewCode" to "0",
        ).forEach { (key, value) -> appendQueryParameter(key, value) }
    }.build().toString()
    val safeCookie = qqRequestCookie(effectiveCookie)
    var (root, playlistProfile, vipRoot) = coroutineScope {
        val profileJob = async {
            executeJson(
                Request.Builder().url(url).get().header("Cookie", safeCookie)
                    .header("Referer", "https://y.qq.com/n/ryqq/profile")
                    .header("User-Agent", QQ_PC_UA).build(),
            )
        }
        val playlistProfileJob = async {
            try {
                qqCreatedPlaylistProfile(effectiveCookie)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        val vipJob = async {
            try {
                qqVipInfo(effectiveCookie)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        Triple(profileJob.await(), playlistProfileJob.await(), vipJob.await())
    }
    val authRejected = isQqMusicuAuthExpired(vipRoot) || isQqMusicuAuthExpired(playlistProfile)
    if (authRejected) {
        if (!refreshedInCall && hasQqRefreshCredentials(effectiveCookie)) {
            when (val outcome = refreshQqMusicKeyIfPossible(effectiveCookie, force = true)) {
                is QqKeyRefreshOutcome.Refreshed -> {
                    effectiveCookie = outcome.cookie
                    vipRoot = runCatching { qqVipInfo(effectiveCookie) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                    playlistProfile = runCatching { qqCreatedPlaylistProfile(effectiveCookie) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                    if (isQqMusicuAuthExpired(vipRoot) || isQqMusicuAuthExpired(playlistProfile)) {
                        val gen = sessionGeneration(context.platformAccountStore.data.first(), MusicSource.QQ)
                            .ifBlank { base.credentialGeneration }
                        return base.copy(
                            writeReady = false,
                            sessionExpired = true,
                            message = "QQ 音乐登录已过期，请重新登录",
                            credentialGeneration = gen,
                        )
                    }
                }
                QqKeyRefreshOutcome.Expired -> {
                    return base.copy(
                        writeReady = false,
                        sessionExpired = true,
                        message = "QQ 音乐登录已过期，请重新登录",
                    )
                }
                QqKeyRefreshOutcome.Unavailable -> {
                    return base.copy(
                        writeReady = false,
                        sessionExpired = true,
                        message = "QQ 音乐登录已过期，请重新登录",
                    )
                }
            }
        } else {
            val gen = sessionGeneration(context.platformAccountStore.data.first(), MusicSource.QQ)
                .ifBlank { base.credentialGeneration }
            return base.copy(
                writeReady = false,
                sessionExpired = true,
                message = "QQ 音乐登录已过期，请重新登录",
                credentialGeneration = gen,
            )
        }
    }
    val nickname = extractQqSessionNickname(root, playlistProfile, fallbackNickname = base.nickname)
    val avatar = (findText(root, setOf("headpic", "avatar", "avatarUrl", "Avatar"))
        ?: playlistProfile?.let { findText(it, setOf("headpic", "avatar", "avatarUrl", "Avatar")) })
        ?.let(::normalizeArtwork).orEmpty()
    val profileVipValue = findMaxLong(root, setOf(
        "vipType", "vip_type", "viptype", "music_vip_level", "green_vip_level", "luxury_vip_level",
    ))
    val profileVipFlag = findText(root, setOf("isVip", "is_vip", "vipFlag", "vipflag"))
        ?.lowercase()
    val apiVip = vipRoot?.let(::qqMusicVipTier) ?: PlatformVipTier(known = false, active = false)
    val vipKnown = apiVip.known || profileVipValue != null || profileVipFlag != null || base.vipKnown
    val vipType = when {
        apiVip.known -> apiVip.vipType
        profileVipValue != null -> profileVipValue.toInt()
        profileVipFlag in setOf("1", "true", "yes") -> 1
        else -> base.vipType
    }
    val vipLabel = when {
        apiVip.known -> apiVip.label
        vipType > 0 && base.vipLabel.isNotBlank() -> base.vipLabel
        vipType > 0 -> "绿钻"
        else -> ""
    }
    val vipTier = when {
        apiVip.known -> apiVip.tier
        vipType > 0 -> base.vipTier.coerceAtLeast(1)
        else -> 0
    }
    val currentGen = sessionGeneration(context.platformAccountStore.data.first(), MusicSource.QQ)
        .ifBlank { base.credentialGeneration }
    val hasKey = !cookieMap(effectiveCookie)["qm_keyst"].isNullOrBlank()
    return base.copy(
        writeReady = hasKey,
        sessionExpired = false,
        message = if (hasKey) "" else base.message,
        nickname = nickname.ifBlank { base.nickname },
        avatarUrl = avatar.ifBlank { base.avatarUrl },
        vipType = vipType,
        vipKnown = vipKnown,
        vipLabel = vipLabel,
        vipTier = vipTier,
        credentialGeneration = currentGen,
    )
}

internal suspend fun PlatformAccountRepository.qqCreatedPlaylistProfile(cookie: String): JsonObject {
    val map = cookieMap(cookie)
    val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
        .firstNotNullOfOrNull { key -> map[key]?.takeIf(String::isNotBlank) }.orEmpty()
    val gTk = if (authKey.isNotBlank()) qqGtkHash(authKey) else 5381L
    val uin = qqUin(cookie)
    val payload = buildJsonObject {
        put("comm", buildJsonObject {
            put("ct", 24); put("cv", 4747474); put("format", "json")
            put("uin", uin); put("g_tk", gTk); put("g_tk_new_20200303", gTk)
            if (authKey.isNotBlank()) put("authst", authKey)
        })
        put("req", buildJsonObject {
            put("module", "music.musicasset.PlaylistBaseRead")
            put("method", "GetPlaylistByUin")
            put("param", buildJsonObject { put("uin", uin) })
        })
    }
    val request = Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
        .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
        .header("Referer", "https://y.qq.com/").header("Origin", "https://y.qq.com")
        .header("User-Agent", QQ_PC_UA).build()
    return executeJson(request)
}

internal suspend fun PlatformAccountRepository.qqVipInfo(cookie: String): JsonObject {
    val map = cookieMap(cookie)
    val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
        .firstNotNullOfOrNull { key -> map[key]?.takeIf(String::isNotBlank) }.orEmpty()
    val gTk = if (authKey.isNotBlank()) qqGtkHash(authKey) else 5381L
    val uin = qqUin(cookie)
    val payload = buildJsonObject {
        put("comm", buildJsonObject {
            put("ct", 24); put("cv", 4747474); put("format", "json")
            put("uin", uin); put("g_tk", gTk); put("g_tk_new_20200303", gTk)
            if (authKey.isNotBlank()) put("authst", authKey)
        })
        put("req", buildJsonObject {
            put("module", "VipLogin.VipLoginInter")
            put("method", "vip_login_base")
            put("param", buildJsonObject {})
        })
    }
    val request = Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
        .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
        .header("Referer", "https://y.qq.com/").header("Origin", "https://y.qq.com")
        .header("User-Agent", QQ_PC_UA).build()
    return executeJson(request)
}
