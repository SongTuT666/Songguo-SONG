package com.songguomusic.app.data.remote

import com.songguomusic.app.data.cache.FavoriteStateLedger
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.util.RecentAccessIndex
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun qishuiAccountUrl(path: String, parameters: Map<String, String>): HttpUrl {
    val url = "https://api.qishui.com".toHttpUrl().newBuilder().encodedPath(path)
    parameters.forEach { (key, value) -> url.addQueryParameter(key, value) }
    return url.build()
}

/** The login generation is a digest of randomized ciphertext, independent of the public user ID. */
@Serializable
internal data class QishuiProfile(
    val generation: String,
    val userId: String,
    val nickname: String = "",
    val avatarUrl: String = "",
    val vipType: Int? = null,
    val verifiedDirectoryId: Boolean = false,
) {
    fun applyTo(base: PlatformSession?): PlatformSession? {
        if (base == null || !validQishuiId(userId) || !base.acceptsQishuiIdentity(generation, userId)) return null
        // Older profiles could store sec_uid or open_id. Keep their display fields for this login,
        // and wait for the account service to identify the directory before selecting its cache.
        return base.copy(userId = if (verifiedDirectoryId) userId else base.userId, nickname = nickname.ifBlank { base.nickname },
            avatarUrl = avatarUrl.ifBlank { base.avatarUrl }, vipType = vipType ?: base.vipType,
            vipKnown = vipType != null || base.vipKnown, qishuiDirectoryIdVerified = verifiedDirectoryId || base.qishuiDirectoryIdVerified)
    }
}

internal fun PlatformSession.acceptsQishuiIdentity(generation: String, identifiedId: String): Boolean =
    source == MusicSource.QISHUI && loggedIn && generation.isNotBlank() && credentialGeneration == generation &&
        (userId.isBlank() || userId == identifiedId)

private fun JsonObject.text(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
}

internal fun validQishuiId(id: String): Boolean = id.isNotBlank() && id == id.trim() &&
    id.lowercase() !in setOf("0", "-1", "null", "undefined", "true", "false") && id.none(Char::isISOControl)

private fun JsonObject.id(vararg keys: String): String? = keys.firstNotNullOfOrNull { key -> text(key)?.takeIf(::validQishuiId) }

private fun JsonElement?.flag(): Boolean? = when ((this as? JsonPrimitive)?.contentOrNull) {
    "true", "1" -> true
    "false", "0" -> false
    else -> null
}

private fun artwork(value: JsonElement?): String? {
    val urls = when (value) {
        is JsonPrimitive -> listOf(value)
        is JsonObject -> listOfNotNull(value["url"]) + (value["url_list"] as? JsonArray).orEmpty() +
            (value["urls"] as? JsonArray).orEmpty()
        else -> emptyList()
    }
    return urls.firstNotNullOfOrNull {
        val url = (it as? JsonPrimitive)?.contentOrNull?.trim() ?: return@firstNotNullOfOrNull null
        (if (url.startsWith("//")) "https:$url" else url).toHttpUrlOrNull()?.toString()
    }
}

/** An identified, structurally valid read can carry data without a receipt. Writes need explicit success. */
internal fun qishuiBusinessSuccess(root: JsonObject): Boolean {
    val payload = listOfNotNull(root, root["data"] as? JsonObject)
    val status = payload + payload.flatMap { obj ->
        listOf("status_info", "base_resp", "BaseResp").mapNotNull { key ->
            obj[key]?.let { it as? JsonObject ?: error("汽水音乐响应状态无效") }
        }
    }
    var confirmed = false
    for (obj in status) {
        for (key in listOf("status_code", "code", "error_code", "err_no", "err_code", "errno", "errcode", "errorCode", "status", "StatusCode")) {
            val raw = obj[key] ?: continue
            check((raw as? JsonPrimitive)?.contentOrNull?.toLongOrNull() == 0L) { "汽水音乐未确认该请求" }
            confirmed = true
        }
        obj["success"]?.let {
            check(it.flag() == true) { "汽水音乐未确认该请求" }
            confirmed = true
        }
        val error = obj["error"]
        check(error == null || error === JsonNull || error is JsonPrimitive && error.content in setOf("", "0", "false")) {
            "汽水音乐未确认该请求"
        }
        check(obj.text("message")?.lowercase() !in setOf("error", "fail", "failed")) { "汽水音乐未确认该请求" }
    }
    return confirmed
}

internal fun requireQishuiWriteSuccess(root: JsonObject) {
    val data = root["data"]
    check(qishuiBusinessSuccess(root) && (data == null || data === JsonNull || data is JsonObject)) {
        "汽水音乐未返回收藏确认，请刷新红心状态"
    }
}

private fun qishuiPayload(root: JsonObject): JsonObject {
    qishuiBusinessSuccess(root)
    return root["data"]?.let { it as? JsonObject ?: error("汽水音乐响应数据无效") } ?: root
}

internal fun parseQishuiProfile(root: JsonObject, generation: String): QishuiProfile {
    val data = qishuiPayload(root)
    val envelope = listOf("my_info", "myInfo", "user", "user_info", "userInfo", "account", "me")
        .firstNotNullOfOrNull { key -> data[key]?.let { it as? JsonObject ?: error("汽水账号资料无效") } }
    val profile = (envelope?.get("user_info") as? JsonObject) ?: (envelope?.get("user") as? JsonObject) ?: envelope ?: data
    val userIds = listOfNotNull(profile, envelope, data).flatMap { obj ->
        listOf("user_id", "userId", "uid").mapNotNull { obj.id(it) }
    }.distinct()
    check(userIds.size <= 1) { "汽水账号资料标识不一致" }
    // The directory takes user_id; open_id and sec_uid have different identity namespaces.
    val id = userIds.singleOrNull() ?: profile.id("id")?.takeIf { envelope != null } ?: error("汽水账号资料缺少用户 ID")
    val nickname = profile.text("nickname", "nick_name", "nickName", "display_name", "displayName", "name", "public_name", "douyin_id")
    val avatar = listOf("larger_avatar_url", "medium_avatar_url", "avatar_url", "avatarUrl", "avatar", "user_avatar", "pic", "icon")
        .firstNotNullOfOrNull { artwork(profile[it]) }
    val vip = listOfNotNull(profile, profile["vip_info"] as? JsonObject, profile["member_info"] as? JsonObject)
        .firstNotNullOfOrNull { obj ->
            obj.text("vip_type", "vipType", "vip_level", "vipLevel", "member_type", "memberType")?.toIntOrNull()?.takeIf { it >= 0 }
                ?: obj["is_vip"].flag()?.let { if (it) 1 else 0 }
        }
    return QishuiProfile(generation, id, nickname.orEmpty(), avatar.orEmpty(), vip, verifiedDirectoryId = true)
}

private suspend fun readQishuiPages(
    arrayKeys: List<String>,
    load: suspend (String) -> JsonObject,
    consume: (JsonElement) -> Unit,
) {
    val cursors = mutableSetOf("")
    var cursor = ""
    var count = 0L
    var total: Long? = null
    while (true) {
        val root = load(cursor)
        val data = qishuiPayload(root)
        val rows = arrayKeys.firstNotNullOfOrNull { key ->
            data[key]?.let { it as? JsonArray ?: error("汽水音乐列表格式无效") }
        } ?: error("汽水音乐响应缺少列表")
        val page = if (data === root) data else JsonObject(root + data)
        val hasMore = page["has_more"]?.let { it.flag() ?: error("汽水音乐分页标记无效") }
        val cursorKey = listOf("next_cursor", "cursor").firstOrNull { it in page }
        val next = cursorKey?.let { key ->
            val raw = page.getValue(key)
            when {
                raw === JsonNull -> ""
                raw is JsonPrimitive && (raw.isString || raw.content.toLongOrNull() != null) -> raw.content
                else -> error("汽水音乐分页游标无效")
            }
        }
        val pageTotal = listOf("total_count", "total").firstNotNullOfOrNull { key ->
            page[key]?.let { (it as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.takeIf { n -> n >= 0 }
                ?: error("汽水音乐列表总数无效") }
        }
        if (pageTotal != null) {
            check(total == null || total == pageTotal) { "汽水音乐列表已变化，请刷新后重试" }
            total = pageTotal
        }
        rows.forEach(consume)
        count += rows.size
        check(total == null || count <= total) { "汽水音乐列表总数不一致" }
        val more = hasMore ?: when {
            total == count -> false
            !next.isNullOrBlank() -> true
            cursorKey != null || rows.isEmpty() -> false
            else -> error("汽水音乐未返回完整的分页信息")
        }
        if (!more) {
            check(total == null || count == total) { "汽水音乐列表尚未读取完整" }
            return
        }
        check(total == null || count < total) { "汽水音乐分页标记与总数不一致" }
        check(!next.isNullOrBlank() && next == next.trim() && cursors.add(next)) { "汽水音乐分页游标未推进" }
        cursor = next
    }
}

internal data class QishuiFavoriteCollection(val trackIds: Set<String>, val allItemsRecognized: Boolean) {
    fun liked(trackId: String): Boolean? = when {
        trackId in trackIds -> true
        allItemsRecognized -> false
        else -> null
    }

    fun accept(state: FavoriteStateLedger, read: FavoriteStateLedger.ReadLease, trackId: String, now: Long): Boolean = when {
        allItemsRecognized -> state.acceptList(read, trackIds.mapTo(linkedSetOf()) { "QISHUI:$it" }, true, now)
        trackId in trackIds -> state.acceptRead(read, "QISHUI:$trackId", true, now)
        else -> false
    }
}

private val nonTrackTypes = setOf("album", "artist", "playlist", "episode", "podcast", "video")
private val mixedArrayKeys = listOf("media_list", "medias", "media", "items", "list")
private data class QishuiMedia(val type: String, val id: String?, val value: JsonObject)

/** A typed wrapper owns its ID. Album/artist credits of a track never establish collection membership. */
private fun qishuiMedia(raw: JsonElement, trackArray: Boolean = false): QishuiMedia? {
    val item = raw as? JsonObject ?: return null
    val media = item["media"]?.let { it as? JsonObject ?: return null } ?: item
    val types = listOf(item, media).flatMap { obj ->
        listOf("media_type", "type").mapNotNull { key ->
            if (key in obj) obj.text(key)?.lowercase() ?: return null else null
        }
    }.distinct()
    if (types.size > 1) return null
    val type = types.singleOrNull() ?: when {
        "track_wrapper" in media || "track" in media || "track_id" in media || trackArray -> "track"
        media.size == 1 -> nonTrackTypes.singleOrNull { media[it] is JsonObject } ?: return null
        else -> return null
    }
    if (type != "track" && type !in nonTrackTypes) return null
    val value = when {
        type == "track" && "track_wrapper" in media -> (media["track_wrapper"] as? JsonObject)?.get("track") as? JsonObject ?: return null
        type in media -> media[type] as? JsonObject ?: return null
        else -> media
    }
    val id = when {
        value !== media || trackArray -> value.id("${type}_id", "id")
        types.isNotEmpty() -> value.id("${type}_id", "media_id", "id")
        else -> value.id("${type}_id")
    }
    return QishuiMedia(type, id, value)
}

private fun collectQishuiTrack(raw: JsonElement, tracks: MutableSet<String>): Boolean {
    val media = qishuiMedia(raw) ?: return false
    if (media.type != "track") return true
    // A repeated track can indicate that pages overlapped while the collection was changing.
    return media.id?.let(tracks::add) == true
}

internal suspend fun readQishuiFavorites(load: suspend (String) -> JsonObject): QishuiFavoriteCollection {
    val tracks = linkedSetOf<String>()
    var recognized = true
    readQishuiPages(mixedArrayKeys, load) { raw ->
        if (!collectQishuiTrack(raw, tracks)) recognized = false
    }
    return QishuiFavoriteCollection(tracks, recognized)
}

internal fun qishuiCollectionKey(generation: String): String = "QISHUI:$generation:collection"

/** The shared collection and per-track checks expire independently within one login. */
internal class QishuiFavoriteChecks(private val recent: RecentAccessIndex<String>, generation: String, trackId: String) {
    val collectionKey = qishuiCollectionKey(generation)
    private val trackKey = "QISHUI:$generation:track:$trackId"

    fun isRecent(): Boolean = recent.isRecent(collectionKey) || recent.isRecent(trackKey)
    fun recordRead(complete: Boolean) = recent.mark(if (complete) collectionKey else trackKey)

    fun finishWrite(confirmed: Boolean) {
        if (confirmed) recent.mark(trackKey)
        else recent.removeAll { it == collectionKey || it == trackKey }
    }
}

internal enum class QishuiFavoriteAction { READ, TOGGLE, LIKE, UNLIKE }

internal suspend fun applyQishuiFavorite(
    action: QishuiFavoriteAction,
    checked: Boolean?,
    read: suspend () -> Boolean?,
    write: suspend (Boolean) -> Unit,
): Boolean {
    val current = checked ?: read() ?: error("汽水音乐未能确认这首歌的红心状态")
    val target = when (action) {
        QishuiFavoriteAction.READ -> return current
        QishuiFavoriteAction.TOGGLE -> !current
        QishuiFavoriteAction.LIKE -> true
        QishuiFavoriteAction.UNLIKE -> false
    }
    if (target != current) write(target)
    return target
}

internal enum class QishuiPlaylistOwnership { OWNED, COLLECTED, UNKNOWN }
private const val OWNERSHIP = "qishuiOwnership"
internal const val QISHUI_DIRECTORY_GENERATION = "qishuiDirectoryGeneration"
internal const val QISHUI_DIRECTORY_OWNER = "qishuiDirectoryOwner"
internal enum class QishuiLibraryKind { PLAYLIST, LIKED_TRACKS, ALBUM, ARTIST }
private const val LIBRARY_KIND = "qishuiLibraryKind"
private const val TRACK_LIST_NOTE = "qishuiTrackListNote"
private const val LIKED_CREDITS = "qishuiLikedCredits"
private const val IN_COLLECTION = "qishuiInCollection"
private const val LOCAL_VIEW_PREFIX = "song-library:"

internal fun PlatformPlaylist.belongsToQishuiLibrary(owner: String?, generation: String?): Boolean =
    source == MusicSource.QISHUI && !owner.isNullOrBlank() && !generation.isNullOrBlank() &&
        platformData[QISHUI_DIRECTORY_OWNER] == owner && platformData[QISHUI_DIRECTORY_GENERATION] == generation

internal val PlatformPlaylist.qishuiLibraryKind: QishuiLibraryKind
    get() = QishuiLibraryKind.entries.firstOrNull { it.name == platformData[LIBRARY_KIND] } ?: QishuiLibraryKind.PLAYLIST
internal val PlatformPlaylist.qishuiFromLikedTracks: Boolean get() = platformData[LIKED_CREDITS] == "true"
internal val PlatformPlaylist.qishuiInCollection: Boolean get() = platformData[IN_COLLECTION] == "true"
internal val PlatformPlaylist.qishuiTrackListAvailable: Boolean get() = qishuiTracks != null || trackCount == 0
internal val PlatformPlaylist.qishuiTrackListNote: String?
    get() = platformData[TRACK_LIST_NOTE] ?: "平台目录尚未返回曲目明细".takeUnless { qishuiTrackListAvailable }

internal data class QishuiLibraryCollectionState(
    val accountId: String = "",
    val generation: String = "",
    val rows: List<PlatformPlaylist> = emptyList(),
    val refresh: MetadataRefreshState = MetadataRefreshState(),
)

@Serializable
internal data class QishuiLibraryCollection(val rows: List<PlatformPlaylist>, val warning: String? = null)

// Keep native IDs and old history keys. Escape the reserved local namespace only on an actual collision.
private fun qishuiPlaylistKey(id: String) = if (id.startsWith(LOCAL_VIEW_PREFIX)) "${LOCAL_VIEW_PREFIX}playlist:$id" else id
internal fun qishuiMixedView(id: String) = id.startsWith(LOCAL_VIEW_PREFIX) && !id.startsWith("${LOCAL_VIEW_PREFIX}playlist:")

internal val PlatformPlaylist.qishuiOwnership: QishuiPlaylistOwnership
    get() = QishuiPlaylistOwnership.entries.firstOrNull { it.name == platformData[OWNERSHIP] } ?: QishuiPlaylistOwnership.UNKNOWN

/** Old snapshots used the writable/owned defaults even for unclassified rows. */
internal fun PlatformPlaylist.bindQishuiDirectory(generation: String, accountId: String = ""): PlatformPlaylist = copy(
    owned = qishuiOwnership == QishuiPlaylistOwnership.OWNED, writable = false,
    favorite = qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS,
    trackCount = if (OWNERSHIP !in platformData && trackCount == 0) -1 else trackCount,
    platformData = platformData + (QISHUI_DIRECTORY_GENERATION to generation) +
        (if (accountId.isNotBlank()) mapOf(QISHUI_DIRECTORY_OWNER to accountId) else emptyMap()),
)

private fun qishuiPlaylist(raw: JsonElement, accountId: String, mixedId: String? = null): PlatformPlaylist {
    val row = raw as? JsonObject ?: error("汽水歌单条目无效")
    val item = row["playlist"]?.let { it as? JsonObject ?: error("汽水歌单条目无效") } ?: row
    val id = mixedId ?: item.id("playlist_id", "id") ?: error("汽水歌单缺少标识")
    val name = item.text("title", "name") ?: mixedId?.let { "歌单名称暂未获取（$it）" } ?: error("汽水歌单缺少名称")
    val count = listOf("media_count", "track_count").firstNotNullOfOrNull { key ->
        item[key]?.let { (it as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.takeIf { n -> n >= 0 } ?: error("汽水歌单曲目数无效") }
    } ?: -1
    val containers = if (row === item) listOf(item) else listOf(row, item)
    val creators = containers.flatMap { obj -> listOfNotNull(obj["owner"] as? JsonObject, obj["creator"] as? JsonObject, obj["user_info"] as? JsonObject) }
    val ownershipEvidence = buildSet {
        for (obj in containers) {
            listOf("owner_id", "creator_id").forEach { key -> obj.id(key)?.let { add(it == accountId) } }
            listOf("is_owner", "is_self", "is_owned").forEach { key -> obj[key].flag()?.let(::add) }
        }
        creators.forEach { creator -> creator.id("user_id", "uid", "id")?.let { add(it == accountId) } }
    }
    val collected = containers.mapNotNull { it["is_collected"].flag() }.distinct().singleOrNull()
    val ownership = when {
        ownershipEvidence.size > 1 -> QishuiPlaylistOwnership.UNKNOWN
        ownershipEvidence.singleOrNull() == true -> QishuiPlaylistOwnership.OWNED
        collected == true -> QishuiPlaylistOwnership.COLLECTED
        else -> QishuiPlaylistOwnership.UNKNOWN
    }
    val playlist = PlatformPlaylist(MusicSource.QISHUI, qishuiPlaylistKey(id), name, count, item.cover().orEmpty(), writable = false,
        platformData = buildMap {
            put(OWNERSHIP, ownership.name)
            put(QISHUI_DIRECTORY_OWNER, accountId)
            if (collected == true) put(IN_COLLECTION, "true")
        }, owned = ownership == QishuiPlaylistOwnership.OWNED,
        creatorName = creators.firstNotNullOfOrNull { it.text("nickname", "name") } ?: item.text("creator_name", "owner_name").orEmpty())
    return playlist.withEmbeddedTracks(item, row)
}

private fun JsonObject.cover(): String? = listOf("cover_url", "cover", "image_url", "cover_image", "image", "avatar_url", "avatar")
    .firstNotNullOfOrNull { artwork(this[it]) }

private fun JsonObject.credits(): List<JsonObject> = when (val credits = this["artists"]) {
    is JsonArray -> credits.filterIsInstance<JsonObject>()
    else -> listOfNotNull(this["artist"] as? JsonObject ?: this["author_info"] as? JsonObject)
}

private fun QishuiMedia.song(): Song? {
    val trackId = id?.takeIf { type == "track" } ?: return null
    val credits = value.credits()
    val artists = credits.mapNotNull { artist ->
        val artistId = artist.id("artist_id", "id") ?: return@mapNotNull null
        val name = artist.text("name", "title") ?: return@mapNotNull null
        CatalogArtist(MusicSource.QISHUI, artistId, name, artworkUrl = artist.cover())
    }.distinctBy { it.id }
    val album = value["album"] as? JsonObject
    val albumId = album?.id("album_id", "id") ?: value.id("album_id", "collection_id")
    val albumName = album?.text("name", "title") ?: value.text("album_name", "collection_name").orEmpty()
    val artistName = credits.mapNotNull { it.text("name", "title") }.distinct().joinToString(" / ")
        .ifBlank { value.text("artist_name").orEmpty() }
    val albumRef = if (albumId != null && albumName.isNotBlank()) CatalogAlbum(MusicSource.QISHUI, albumId, albumName,
        artistName = album?.credits().orEmpty().mapNotNull { it.text("name") }.joinToString(" / "), artworkUrl = album?.cover()) else null
    val durationMs = value.text("duration_ms")?.toLongOrNull()?.takeIf { it >= 0 }
        ?: value.text("duration_sec")?.toLongOrNull()?.takeIf { it in 0..Long.MAX_VALUE / 1000 }?.times(1000) ?: 0L
    return Song(id = searchStableId("QISHUI:$trackId"), title = value.text("name", "title") ?: "曲名暂未获取（$trackId）",
        artist = artistName, album = albumName, albumId = searchStableId("QISHUI_ALBUM:${albumId.orEmpty()}"),
        durationMs = durationMs, path = null, dateAddedSec = 0, track = 0, source = MusicSource.QISHUI,
        remoteId = trackId, remoteArtworkUrl = value.cover() ?: album?.cover(), catalogAlbum = albumRef, catalogArtists = artists)
}

private fun PlatformPlaylist.withEmbeddedTracks(item: JsonObject, wrapper: JsonObject = item): PlatformPlaylist {
    for (container in listOf(item, wrapper).distinct()) {
        val key = listOf("tracks", "track_list", "media_list").firstOrNull(container::containsKey) ?: continue
        val array = container[key] as? JsonArray ?: return copy(trackCount = if (trackCount == 0) -1 else trackCount,
            platformData = platformData + (TRACK_LIST_NOTE to "平台返回的曲目列表格式无效"))
        val songs = array.mapNotNull { raw -> qishuiMedia(raw, trackArray = key != "media_list")?.song() }
        val hasMore = container["has_more"].flag()
        val endConsistent = "has_more" !in container || hasMore == false
        val complete = songs.size == array.size && endConsistent && (trackCount == songs.size || trackCount < 0 && hasMore == false)
        val note = when {
            complete -> null
            songs.isEmpty() -> "目录尚未提供可确认的曲目"
            else -> "仅显示目录已返回的 ${songs.size} 首，完整曲目尚未确认"
        }
        val count = when {
            complete -> songs.size
            trackCount == 0 || trackCount < songs.size -> -1
            else -> trackCount
        }
        return copy(trackCount = count, qishuiTracks = songs.takeIf { complete || it.isNotEmpty() },
            platformData = if (note == null) platformData else platformData + (TRACK_LIST_NOTE to note))
    }
    return this
}

private fun mixedEntity(media: QishuiMedia, accountId: String): PlatformPlaylist? {
    val id = media.id ?: return null
    val item = media.value
    if (media.type == "playlist") {
        val playlist = qishuiPlaylist(item, accountId, mixedId = id)
        val ownership = if (playlist.owned) QishuiPlaylistOwnership.OWNED else QishuiPlaylistOwnership.COLLECTED
        return playlist.copy(platformData = playlist.platformData + (OWNERSHIP to ownership.name) + (IN_COLLECTION to "true"))
    }
    val kind = if (media.type == "album") QishuiLibraryKind.ALBUM else QishuiLibraryKind.ARTIST
    val label = if (kind == QishuiLibraryKind.ALBUM) "专辑" else "歌手"
    val count = item.text("track_count")?.toIntOrNull()?.takeIf { it >= 0 } ?: -1
    return PlatformPlaylist(MusicSource.QISHUI, "$LOCAL_VIEW_PREFIX${media.type}:$id",
        item.text("name", "title") ?: "${label}名称暂未获取（$id）", count, item.cover().orEmpty(), writable = false,
        platformData = mapOf(LIBRARY_KIND to kind.name, OWNERSHIP to QishuiPlaylistOwnership.COLLECTED.name, IN_COLLECTION to "true"),
        creatorName = item.credits().mapNotNull { it.text("name") }.joinToString(" / ")).withEmbeddedTracks(item)
}

private fun addCreditedGroup(rows: MutableMap<String, PlatformPlaylist>, kind: QishuiLibraryKind, id: String,
    name: String, cover: String?, songs: List<Song>, incomplete: Boolean) {
    val key = "$LOCAL_VIEW_PREFIX${kind.name.lowercase()}:$id"
    val entity = rows[key]
    if (entity != null) {
        if (!entity.qishuiTrackListAvailable) rows[key] = entity.copy(qishuiTracks = songs,
            platformData = entity.platformData + (TRACK_LIST_NOTE to "仅列出收藏歌曲中署名于此的 ${songs.size} 首"))
        return
    }
    val data = mapOf(LIBRARY_KIND to kind.name, OWNERSHIP to QishuiPlaylistOwnership.UNKNOWN.name, LIKED_CREDITS to "true")
    rows[key] = PlatformPlaylist(MusicSource.QISHUI, key, name, if (incomplete) -1 else songs.size, cover.orEmpty(), writable = false,
        platformData = data + (TRACK_LIST_NOTE to "仅列出收藏歌曲中署名于此的 ${songs.size} 首"), qishuiTracks = songs)
}

/** Read the same authorized mixed collection as the heart check, retaining presentation metadata and partial positive rows. */
internal suspend fun readQishuiLibraryCollection(accountId: String, load: suspend (String) -> JsonObject): QishuiLibraryCollection {
    check(validQishuiId(accountId)) { "汽水账号资料缺少用户 ID" }
    val tracks = linkedMapOf<String, Song>()
    val entities = linkedMapOf<String, PlatformPlaylist>()
    var warning: String? = null
    var received = 0
    try {
        readQishuiPages(mixedArrayKeys, load) { raw ->
            received++
            val media = qishuiMedia(raw)
            val recognized = when (media?.type) {
                "track" -> media.song()?.let { tracks.putIfAbsent(checkNotNull(it.remoteId), it) == null } == true
                "album", "artist", "playlist" -> try {
                    mixedEntity(media, accountId)?.let { entities.putIfAbsent(it.id, it) == null } == true
                } catch (_: IllegalStateException) {
                    false
                }
                "episode", "podcast", "video" -> true
                else -> false
            }
            if (!recognized) warning = "汽水收藏中有部分条目无法确认，可刷新重试"
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (received == 0) throw error
        warning = "汽水收藏只取得部分条目，${error.message ?: "请刷新重试"}"
    }
    val songs = tracks.values.toList()
    val rows = linkedMapOf<String, PlatformPlaylist>()
    if (songs.isNotEmpty() || warning == null) {
        val key = "${LOCAL_VIEW_PREFIX}liked-tracks"
        val data = mapOf(LIBRARY_KIND to QishuiLibraryKind.LIKED_TRACKS.name, OWNERSHIP to QishuiPlaylistOwnership.COLLECTED.name,
            IN_COLLECTION to "true")
        rows[key] = PlatformPlaylist(MusicSource.QISHUI, key, "我喜欢的音乐", if (warning == null) songs.size else -1,
            songs.firstNotNullOfOrNull { it.remoteArtworkUrl }.orEmpty(), writable = false, favorite = true,
            platformData = if (warning == null) data else data + (TRACK_LIST_NOTE to "仅显示已确认的收藏歌曲"), qishuiTracks = songs)
    }
    rows.putAll(entities)
    songs.filter { it.catalogAlbum != null }.groupBy { checkNotNull(it.catalogAlbum).id }.forEach { (id, credited) ->
        val album = checkNotNull(credited.first().catalogAlbum)
        addCreditedGroup(rows, QishuiLibraryKind.ALBUM, id, album.name, album.artworkUrl, credited, warning != null)
    }
    val artistGroups = linkedMapOf<String, Pair<CatalogArtist, MutableList<Song>>>()
    for (song in songs) for (artist in song.catalogArtists) {
        artistGroups.getOrPut(artist.id) { artist to mutableListOf() }.second.add(song)
    }
    artistGroups.values.forEach { (artist, credited) ->
        addCreditedGroup(rows, QishuiLibraryKind.ARTIST, artist.id, artist.name, artist.artworkUrl, credited, warning != null)
    }
    return QishuiLibraryCollection(rows.values.toList(), warning)
}

private fun combineQishuiPlaylist(regular: PlatformPlaylist, collected: PlatformPlaylist): PlatformPlaylist {
    val ownership = regular.qishuiOwnership.takeUnless { it == QishuiPlaylistOwnership.UNKNOWN } ?: collected.qishuiOwnership
    val sources = listOf(regular, collected)
    val withSongs = sources.filter { !it.qishuiTracks.isNullOrEmpty() }
    val complete = withSongs.firstOrNull { it.qishuiTrackListNote == null }
    val detail = complete ?: withSongs.maxByOrNull { it.qishuiTracks.orEmpty().size }
        ?: sources.firstOrNull { it.qishuiTrackListAvailable } ?: sources.firstOrNull { TRACK_LIST_NOTE in it.platformData } ?: regular
    var songs = detail.qishuiTracks
    var note = detail.platformData[TRACK_LIST_NOTE]
    if (withSongs.size == 2) {
        val primary = detail.qishuiTracks.orEmpty()
        val alternate = if (detail === regular) collected else regular
        val otherSongs = alternate.qishuiTracks.orEmpty()
        val primaryIds = primary.map(Song::remoteId)
        val known = primaryIds.toMutableSet()
        val additional = otherSongs.filter { known.add(it.remoteId) }
        if (additional.isNotEmpty()) {
            songs = primary + additional
            note = "两处目录共返回 ${songs.size} 首，完整曲目与顺序尚未确认"
        } else if (complete != null && alternate.qishuiTrackListNote == null && primaryIds != otherSongs.map(Song::remoteId)) {
            note = "两处目录返回的曲目或顺序不一致，请刷新重试"
        }
    }
    val counts = sources.map { it.trackCount }.filter { it >= 0 }.distinct()
    val count = counts.singleOrNull()?.takeIf { it >= songs.orEmpty().size } ?: -1
    if (counts.isNotEmpty() && count < 0) {
        note = "两处目录返回的曲数不一致，请刷新重试"
        if (songs.isNullOrEmpty()) songs = null
    }
    val data = (collected.platformData + regular.platformData - TRACK_LIST_NOTE) + (OWNERSHIP to ownership.name)
    return regular.copy(owned = ownership == QishuiPlaylistOwnership.OWNED, trackCount = count,
        qishuiTracks = songs, artworkUrl = regular.artworkUrl.ifBlank { collected.artworkUrl },
        creatorName = regular.creatorName.ifBlank { collected.creatorName },
        platformData = if (note == null) data else data + (TRACK_LIST_NOTE to note))
}

internal fun mergeQishuiLibraryRows(directory: List<PlatformPlaylist>, collection: List<PlatformPlaylist>): List<PlatformPlaylist> {
    val rows = directory.associateByTo(linkedMapOf()) { it.id }
    for (item in collection) rows[item.id] = rows[item.id]?.let { combineQishuiPlaylist(it, item) } ?: item
    return rows.values.toList()
}

internal fun qishuiLibraryDetail(id: String, owner: String?, generation: String?, directory: List<PlatformPlaylist>,
    collection: List<PlatformPlaylist>): PlatformPlaylist? {
    fun List<PlatformPlaylist>.matching() = firstOrNull { it.id == id && it.belongsToQishuiLibrary(owner, generation) }
    val regular = directory.matching() ?: return collection.matching()
    return collection.matching()?.let { combineQishuiPlaylist(regular, it) } ?: regular
}

internal const val QISHUI_LIBRARY_ITEM_MISSING = "当前汽水账号目录未返回此项，可刷新重试"
internal class QishuiLibraryItemMissing : NoSuchElementException(QISHUI_LIBRARY_ITEM_MISSING)

internal fun qishuiDetailSnapshot(
    id: String,
    session: PlatformSession?,
    directory: List<PlatformPlaylist>,
    directoryRefresh: MetadataRefreshState?,
    collection: QishuiLibraryCollectionState,
): PlaylistSongsSnapshot<PlatformPlaylist> {
    val active = session?.takeIf {
        it.source == MusicSource.QISHUI && it.loggedIn && validQishuiId(it.userId) && it.credentialGeneration.isNotBlank()
    } ?: return PlaylistSongsSnapshot(null, null)
    val mixed = collection.takeIf { it.accountId == active.userId && it.generation == active.credentialGeneration }
    val row = qishuiLibraryDetail(id, active.userId, active.credentialGeneration, directory, mixed?.rows.orEmpty())
    if (row != null) return PlaylistSongsSnapshot(active.userId, row to row.qishuiTracks.orEmpty())

    fun MetadataRefreshState?.confirmed(): Boolean =
        this != null && updatedAtMs != null && !isRefreshing && !isCached && errorMessage == null
    val absent = mixed?.refresh.confirmed() && (qishuiMixedView(id) || directoryRefresh.confirmed())
    return PlaylistSongsSnapshot(active.userId, null, active.credentialGeneration.takeIf { absent })
}

internal fun QishuiLibraryCollection.retainingPartial(previous: List<PlatformPlaylist>): List<PlatformPlaylist> {
    if (warning == null || previous.isEmpty()) return rows
    val retained = previous.associateByTo(linkedMapOf()) { it.id }
    for (row in rows) {
        val old = retained[row.id]
        val partialSongs = row.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS || row.qishuiFromLikedTracks
        retained[row.id] = when {
            old == null -> row
            row.qishuiFromLikedTracks && old.qishuiInCollection -> {
                if (old.qishuiTrackListNote == null) old else {
                    val songs = (row.qishuiTracks.orEmpty() + old.qishuiTracks.orEmpty()).distinctBy(Song::remoteId)
                    old.copy(qishuiTracks = songs, trackCount = old.trackCount.takeIf { it >= songs.size } ?: -1,
                        platformData = old.platformData + (TRACK_LIST_NOTE to "上次同步已收藏，保留已读曲目及本次收藏歌曲中署名的曲目"))
                }
            }
            partialSongs && !old.qishuiTracks.isNullOrEmpty() -> {
                val combined = (row.qishuiTracks.orEmpty() + old.qishuiTracks).distinctBy(Song::remoteId)
                row.copy(qishuiTracks = combined, trackCount = -1,
                    platformData = row.platformData + (TRACK_LIST_NOTE to "部分收藏尚未确认，含上次同步的曲目"))
            }
            !row.qishuiTrackListAvailable && !old.qishuiTracks.isNullOrEmpty() -> row.copy(qishuiTracks = old.qishuiTracks,
                platformData = row.platformData + (TRACK_LIST_NOTE to "本次未取得曲目明细，保留上次同步的曲目"))
            else -> row
        }
    }
    return retained.values.toList()
}

internal suspend fun readQishuiDirectory(accountId: String, load: suspend (String) -> JsonObject): QishuiLibraryCollection {
    check(validQishuiId(accountId)) { "汽水账号资料缺少用户 ID" }
    val playlists = linkedMapOf<String, PlatformPlaylist>()
    var warning: String? = null
    try {
        readQishuiPages(listOf("playlists", "playlist", "items", "list"), load) { raw ->
            val item = try {
                qishuiPlaylist(raw, accountId)
            } catch (error: IllegalStateException) {
                warning = "汽水歌单目录有部分条目无法确认，${error.message ?: "请刷新重试"}"
                return@readQishuiPages
            }
            if (playlists.putIfAbsent(item.id, item) != null) warning = "汽水歌单目录分页有重叠，部分条目尚未确认"
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (playlists.isEmpty()) throw error
        warning = "汽水歌单目录只取得部分条目，${error.message ?: "请刷新重试"}"
    }
    return QishuiLibraryCollection(playlists.values.toList(), warning)
}

internal suspend fun readQishuiPlaylists(accountId: String, load: suspend (String) -> JsonObject): List<PlatformPlaylist> {
    val result = readQishuiDirectory(accountId, load)
    check(result.warning == null) { result.warning.orEmpty() }
    return result.rows
}
