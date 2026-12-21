package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogAlbumDetail
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogArtistDetail
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.SongCatalogReferences
import com.songguomusic.app.data.remote.stripAudioFileExtension
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.util.SuspendingLruCache
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Metadata only; album search uses the actual session required by the verified newer endpoint. */
@Singleton
class KugouCatalogProvider @Inject constructor(
    private val http: CatalogHttp,
    // Existing anonymous catalog callers need no account dependency; Hilt supplies
    // the real repository in the app, without exposing cookie/signing inputs here.
    private val accounts: PlatformAccountRepository? = null,
) : CatalogProvider {
    override val source = MusicSource.KUGOU
    private val responses = SuspendingLruCache<String, JsonObject>(80, 5 * 60_000L)

    override suspend fun searchArtists(query: String, offset: Int, limit: Int): CatalogPage<CatalogArtist> {
        if (query.isBlank()) return CatalogPage(emptyList())
        val root = get("search/singer", "keyword" to query.trim())
        // This public API ignores page/pagesize and returns one finite candidate array.
        val data = root["data"]
        val rows = data as? JsonArray ?: if (data is JsonNull) JsonArray(emptyList()) else {
            throw CatalogLoadException("酷狗返回的歌手搜索资料不完整，请稍后重试")
        }
        val artists = rows.mapNotNull {
            (it as? JsonObject)?.let(::parseKugouCatalogArtist)
        }.distinctBy(CatalogArtist::stableKey)
        if (rows.isNotEmpty() && artists.isEmpty()) throw CatalogLoadException("酷狗返回的歌手搜索资料不完整，请稍后重试")
        return kugouCatalogSlice(artists, offset, limit)
    }

    override suspend fun searchAlbums(query: String, offset: Int, limit: Int): CatalogPage<CatalogAlbum> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return CatalogPage(emptyList(), total = 0)
        val account = accounts ?: throw CatalogLoadException("酷狗音乐暂不支持匿名专辑搜索，请先登录")
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 100)
        return try {
            parseKugouAlbumSearchPage(account.searchKugouCatalogAlbums(keyword, start, size), start, size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: CatalogLoadException) {
            throw error
        } catch (_: Exception) {
            // Never propagate signed request URLs, cookies, server bodies or credentials.
            throw CatalogLoadException("酷狗专辑搜索暂不可用，请确认登录状态后重试")
        }
    }

    override suspend fun getArtist(artist: CatalogArtist): CatalogArtistDetail {
        requireArtist(artist)
        val item = get("singer/info", "singerid" to artist.id).kgObject("data")
            ?: throw CatalogLoadException("酷狗暂未返回这位歌手的资料")
        val parsed = parseKugouCatalogArtist(item)
            ?: throw CatalogLoadException("酷狗暂未返回这位歌手的资料")
        if (parsed.id != artist.id) throw CatalogLoadException("酷狗返回的歌手资料不匹配，请稍后重试")
        return CatalogArtistDetail(parsed, kgClean(item.kgText("profile", "intro").orEmpty()))
    }

    override suspend fun getArtistSongs(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<Song> {
        requireArtist(artist)
        return paged("singer/song", "singerid", artist.id, offset, limit, mapOf("sorttype" to "2")) {
            parseKugouCatalogSong(it, artistContext = artist)
        }
    }

    override suspend fun getArtistAlbums(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<CatalogAlbum> {
        requireArtist(artist)
        return paged("singer/album", "singerid", artist.id, offset, limit) {
            parseKugouCatalogAlbum(it, artist)
        }
    }

    override suspend fun getAlbum(album: CatalogAlbum): CatalogAlbumDetail = coroutineScope {
        requireAlbum(album)
        // Both public requests use the already verified numeric id. Fetch the raw song
        // page independently; parse it only after the metadata identity/context is known.
        val firstPage = async {
            get("album/song", "albumid" to album.id, "page" to "1", "pagesize" to "50")
        }
        val item = get("album/info", "albumid" to album.id).kgObject("data")
            ?: throw CatalogLoadException("酷狗暂未返回这张专辑的资料")
        val parsed = parseKugouCatalogAlbum(item)
            ?: throw CatalogLoadException("酷狗暂未返回这张专辑的资料")
        if (parsed.id != album.id) throw CatalogLoadException("酷狗返回的专辑资料不匹配，请稍后重试")
        val songs = paged("album/song", "albumid", parsed.id, 0, 50,
            prefetchedFirst = firstPage.await()) { parseKugouCatalogSong(it, albumContext = parsed) }
        CatalogAlbumDetail(
            // album/info commonly reports songcount=0 even for a populated album.
            parsed.copy(songCount = songs.total ?: parsed.songCount),
            songs,
            kgClean(item.kgText("intro", "description").orEmpty()),
        )
    }

    override suspend fun getAlbumSongs(album: CatalogAlbum, offset: Int, limit: Int): CatalogPage<Song> {
        requireAlbum(album)
        return paged("album/song", "albumid", album.id, offset, limit) {
            parseKugouCatalogSong(it, albumContext = album)
        }
    }

    internal suspend fun searchPlaylists(query: String, offset: Int, limit: Int): CatalogPage<PlatformPlaylist> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return CatalogPage(emptyList(), total = 0)
        return paged(
            path = "search/special",
            idKey = "keyword",
            id = keyword,
            offset = offset,
            limit = limit.coerceIn(1, 50),
            extra = mapOf("version" to "9108", "sver" to "2", "filter" to "0"),
            parse = ::parseKugouCatalogPlaylist,
        )
    }

    internal suspend fun publicPlaylist(id: String): Pair<PlatformPlaylist, List<Song>> = coroutineScope {
        val validId = kugouPublicPlaylistId(id)?.toString()
            ?: throw CatalogLoadException("缺少有效的酷狗公开歌单编号")
        val firstSongPage = async {
            get(
                "special/song",
                "specialid" to validId,
                "page" to "1",
                "pagesize" to "100",
                "version" to "9108",
                "area_code" to "1",
            )
        }
        val info = get("special/info", "specialid" to validId, "version" to "9108").kgObject("data")
            ?: throw CatalogLoadException("酷狗暂未返回这张歌单的资料")
        val playlist = parseKugouCatalogPlaylist(info)
            ?.takeIf { it.id == validId }
            ?: throw CatalogLoadException("酷狗返回的歌单资料不匹配，请稍后重试")
        val extra = mapOf("version" to "9108", "area_code" to "1")
        val songs = mutableListOf<Song>()
        var page = paged(
            path = "special/song",
            idKey = "specialid",
            id = validId,
            offset = 0,
            limit = 100,
            extra = extra,
            prefetchedFirst = firstSongPage.await(),
        ) { parseKugouCatalogSong(it) }
        songs += page.items
        var pagesRead = 1
        while (page.nextOffset != null && pagesRead < 10) {
            val next = page.nextOffset ?: break
            page = paged(
                path = "special/song",
                idKey = "specialid",
                id = validId,
                offset = next,
                limit = 100,
                extra = extra,
            ) { parseKugouCatalogSong(it) }
            if (page.items.isEmpty()) break
            songs += page.items
            pagesRead++
        }
        val distinctSongs = songs.distinctBy(Song::stableKey)
        playlist.copy(trackCount = distinctSongs.size) to distinctSongs
    }

    override suspend fun resolveSongReferences(song: Song): SongCatalogReferences {
        if (song.source != source) throw CatalogLoadException("只能打开歌曲所属平台的歌手和专辑")
        val knownArtists = song.catalogArtists.filter { it.source == source && kgNumericId(it.id) != null }
        val knownArtistsComplete = knownArtists.size == song.catalogArtists.size &&
            song.hasCompleteEmbeddedCatalogArtists(knownArtists)
        val knownAlbum = song.catalogAlbum?.takeIf { it.source == source && kgNumericId(it.id) != null }
            ?: song.platformData["album_id"]?.let(::kgNumericId)?.let {
                CatalogAlbum(source, it, song.album, song.artist, song.remoteArtworkUrl, artists = knownArtists)
            }
        if (knownArtistsComplete && knownAlbum != null) {
            return SongCatalogReferences(knownArtists, knownAlbum, artistsComplete = true)
        }
        val hashes = kugouCatalogIdentityHashes(song)
        val albumAudioId = kgNumericId(song.platformData["album_audio_id"])
        if (hashes.isEmpty() && albumAudioId == null) return SongCatalogReferences(
            knownArtists, knownAlbum, artistsComplete = knownArtistsComplete,
        )

        // Old caches have lost artist IDs. Query text is only a locator: the returned row must
        // match the original album-audio ID or a real media hash, never just a title/name/rank.
        // Race song/info (tiny, fast) against song_search_v2 (larger, needed for duet Splits) and
        // cancel the slower peer as soon as complete verified credits and album identity arrive.
        var detail: JsonObject? = null
        var matchedReferences: SongCatalogReferences? = null
        coroutineScope {
            val detailRequest = async {
                hashes.firstOrNull()?.let { hash ->
                    optionalMetadata {
                        get("song/info", "hash" to hash).kgObject("data")
                            ?.takeIf { kugouCatalogDetailIdentityMatches(song, it) }
                    }
                }
            }
            val exactRequest = async {
                val query = listOf(song.title, song.artist).filter(String::isNotBlank).joinToString(" ")
                if (query.isBlank()) null else optionalMetadata {
                    val url = "https://songsearch.kugou.com/song_search_v2".toHttpUrl().newBuilder().apply {
                        mapOf(
                            "keyword" to query, "page" to "1", "pagesize" to "30", "userid" to "-1",
                            "clientver" to "2000", "platform" to "WebFilter", "filter" to "2",
                            "iscorrection" to "1", "privilege_filter" to "0", "filter_ver" to "2", "appid" to "1014",
                        ).forEach { (key, value) -> addQueryParameter(key, value) }
                    }.build().toString()
                    val root = responses.getOrLoad(url) {
                        http.get(url, REFERER).also(::checkKugouCatalogResponse)
                    } ?: return@optionalMetadata null
                    val rows = root.kgObject("data")?.kgArray("lists").orEmpty().mapNotNull { it as? JsonObject }
                    selectKugouCatalogMatchedReferences(song, rows)
                }
            }
            val detailFinishedFirst = select<Boolean> {
                detailRequest.onAwait { resolved ->
                    detail = resolved
                    true
                }
                exactRequest.onAwait { resolved ->
                    matchedReferences = resolved
                    false
                }
            }
            if (detailFinishedFirst) {
                val resolvedDetail = detail
                val detailArtists = resolvedDetail?.let(::parseKugouCatalogArtists).orEmpty()
                val combined = if (knownArtistsComplete) {
                    knownArtists
                } else {
                    (knownArtists + detailArtists).distinctBy(CatalogArtist::stableKey)
                }
                val detailComplete = knownArtistsComplete || (resolvedDetail != null &&
                    combined.isNotEmpty() && kugouCatalogDetailArtistsComplete(song, resolvedDetail, combined))
                val detailAlbum = knownAlbum ?: resolvedDetail?.let(::parseKugouCatalogAlbum)
                if (detailComplete && detailAlbum != null) {
                    exactRequest.cancel()
                } else {
                    matchedReferences = exactRequest.await()
                }
            } else {
                val exactComplete = matchedReferences?.let { it.artists.isNotEmpty() && it.artistsComplete } == true
                val exactAlbum = matchedReferences?.album ?: knownAlbum
                if (exactComplete && exactAlbum != null) {
                    detailRequest.cancel()
                } else {
                    detail = detailRequest.await()
                }
            }
        }
        val finalDetail = detail
        val detailArtists = finalDetail?.let(::parseKugouCatalogArtists).orEmpty()
        val matchedArtists = matchedReferences?.artists.orEmpty()
        val useMatched = matchedArtists.isNotEmpty() && (matchedReferences?.artistsComplete == true || !knownArtistsComplete)
        val resolvedArtists = when {
            useMatched -> matchedArtists
            knownArtistsComplete -> knownArtists
            else -> (knownArtists + detailArtists).distinctBy(CatalogArtist::stableKey)
        }
        val complete = when {
            useMatched -> matchedReferences?.artistsComplete == true
            knownArtistsComplete -> true
            finalDetail != null && resolvedArtists.isNotEmpty() ->
                kugouCatalogDetailArtistsComplete(song, finalDetail, resolvedArtists)
            else -> false
        }
        return SongCatalogReferences(
            artists = resolvedArtists,
            album = matchedReferences?.album ?: knownAlbum ?: finalDetail?.let(::parseKugouCatalogAlbum),
            artistsComplete = complete,
        )
    }

    internal suspend fun resolveCommentAlbumAudioId(song: Song): String? {
        if (song.source != source) return null
        val hash = kugouCatalogIdentityHashes(song).firstOrNull() ?: return null
        val detail = get("song/info", "hash" to hash).kgObject("data") ?: return null
        return kugouCommentAlbumAudioIdFromDetail(song, detail)
    }

    private suspend fun get(path: String, vararg params: Pair<String, String>): JsonObject {
        val url = "$GATEWAY/api/v3/$path".toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build().toString()
        return responses.getOrLoad(url) {
            http.get(url, REFERER, mapOf("x-router" to "mobilecdn.kugou.com"))
                .also(::checkKugouCatalogResponse)
        } ?: throw CatalogLoadException("酷狗资料暂时不可用，请稍后重试")
    }

    private suspend fun <T> paged(
        path: String,
        idKey: String,
        id: String,
        offset: Int,
        limit: Int,
        extra: Map<String, String> = emptyMap(),
        prefetchedFirst: JsonObject? = null,
        parse: (JsonObject) -> T?,
    ): CatalogPage<T> {
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 100)
        val page = start.toLong() / size + 1L
        val skip = start % size
        suspend fun load(number: Long) = get(path, *(mapOf(
            idKey to id, "page" to number.toString(), "pagesize" to size.toString(),
        ) + extra).toList().toTypedArray()).kgObject("data")
            ?: throw CatalogLoadException("酷狗列表资料暂时不可用，请稍后重试")
        val first = if (prefetchedFirst != null) prefetchedFirst.kgObject("data")
            ?: throw CatalogLoadException("酷狗列表资料暂时不可用，请稍后重试") else load(page)
        val total = first.kgInt("total")?.coerceAtLeast(0)
        val firstRows = first.kgArray("info")
            ?: throw CatalogLoadException("酷狗返回的列表资料不完整，请稍后重试")
        val rows = if (skip > 0 && firstRows.size == size && (total == null || page * size < total)) {
            firstRows + (load(page + 1L).kgArray("info")
                ?: throw CatalogLoadException("酷狗返回的列表资料不完整，请稍后重试"))
        } else firstRows
        val selected = rows.drop(skip).take(size)
        val nextBoundary = if (skip == 0) page * size else start.toLong() + selected.size
        val hasMore = selected.isNotEmpty() && when {
            total != null -> nextBoundary < total
            else -> firstRows.size >= size
        }
        val next = nextBoundary.takeIf { hasMore && it <= Int.MAX_VALUE }?.toInt()
        val parsed = selected.mapNotNull { (it as? JsonObject)?.let(parse) }
        if (selected.isNotEmpty() && parsed.isEmpty()) throw CatalogLoadException("酷狗返回的列表资料不完整，请稍后重试")
        return CatalogPage(parsed, next, total)
    }

    private fun requireArtist(artist: CatalogArtist) {
        if (artist.source != source || kgNumericId(artist.id) == null) {
            throw CatalogLoadException("缺少有效的酷狗歌手标识，请重新搜索歌手")
        }
    }

    private fun requireAlbum(album: CatalogAlbum) {
        if (album.source != source || kgNumericId(album.id) == null) {
            throw CatalogLoadException("缺少有效的酷狗专辑标识，请重新打开歌曲")
        }
    }

    private suspend fun <T> optionalMetadata(block: suspend () -> T?): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: CatalogLoadException) {
        null
    }

    private companion object {
        const val GATEWAY = "https://gateway.kugou.com"
        const val REFERER = "https://www.kugou.com/"
    }
}

internal fun checkKugouCatalogResponse(root: JsonObject) {
    if (root.kgInt("status") != 1 || (root.kgInt("errcode", "error_code") ?: 0) != 0) {
        throw CatalogLoadException("酷狗资料暂时不可用，请稍后重试")
    }
}

internal fun parseKugouAlbumSearchPage(root: JsonObject, offset: Int, limit: Int): CatalogPage<CatalogAlbum> {
    checkKugouCatalogResponse(root)
    val data = root.kgObject("data") ?: throw CatalogLoadException("酷狗返回的专辑搜索资料不完整，请稍后重试")
    val total = data.kgInt("total")?.takeIf { it >= 0 }
    val rows = data.kgArray("lists") ?: if (total == 0) JsonArray(emptyList())
        else throw CatalogLoadException("酷狗返回的专辑搜索资料不完整，请稍后重试")
    val start = offset.coerceAtLeast(0)
    val size = limit.coerceIn(1, 100)
    val page = start.toLong() / size + 1L
    val selected = rows.drop(start % size)
    val albums = selected.mapNotNull { (it as? JsonObject)?.let(::parseKugouCatalogAlbum)?.takeIf { it.name.isNotBlank() } }
        .distinctBy(CatalogAlbum::stableKey)
    if (selected.isNotEmpty() && albums.isEmpty()) throw CatalogLoadException("酷狗返回的专辑搜索资料不完整，请稍后重试")
    val nextSlot = page * size
    val more = selected.isNotEmpty() && (total?.let { nextSlot < it } ?: (rows.size >= size))
    return CatalogPage(albums, nextSlot.takeIf { more && it <= Int.MAX_VALUE }?.toInt(), total)
}

internal fun <T> kugouCatalogSlice(items: List<T>, offset: Int, limit: Int): CatalogPage<T> {
    val start = offset.coerceAtLeast(0)
    val selected = items.drop(start).take(limit.coerceIn(1, 100))
    val end = start + selected.size
    return CatalogPage(selected, end.takeIf { it < items.size }, items.size)
}

internal fun parseKugouCatalogArtist(item: JsonObject): CatalogArtist? {
    val id = kgNumericId(item.kgText("singerid", "singer_id", "id", "author_id")) ?: return null
    val name = kgClean(item.kgText("singername", "singer_name", "name", "author_name").orEmpty())
    if (name.isBlank()) return null
    return CatalogArtist(
        MusicSource.KUGOU, id, name,
        artworkUrl = kgArtwork(item.kgText("imgurl", "avatar", "image", "Image")),
        songCount = item.kgInt("songcount", "song_count")?.takeIf { it >= 0 },
        albumCount = item.kgInt("albumcount", "album_count")?.takeIf { it >= 0 },
        aliases = item.kgText("alias")?.let(::kgClean)?.takeIf(String::isNotBlank)?.let(::listOf).orEmpty(),
    )
}

/** Shared by normal search/account parsers; keep server-provided name/id pairs together. */
internal fun parseKugouCatalogArtists(item: JsonObject): List<CatalogArtist> {
    val artists = KG_ARTIST_ARRAY_KEYS
        .flatMap { item.kgArray(it).orEmpty() }
        .mapNotNull { (it as? JsonObject)?.let(::parseKugouCatalogArtist) }
        .distinctBy(CatalogArtist::stableKey)
    if (artists.isNotEmpty()) return artists
    val name = kgClean(item.kgText("SingerName", "singername", "singer_name", "author_name").orEmpty())
    // Some album APIs pair ONE id with an aggregate display string. Do not invent pairs.
    if (name.isBlank() || name.contains('、')) return emptyList()
    val scalarId = kgNumericId(item.kgText("singerid", "singer_id", "author_id"))
    val ids = item.kgArray("SingerId").orEmpty().mapNotNull { kgNumericId((it as? JsonPrimitive)?.contentOrNull) }
    val id = scalarId ?: ids.singleOrNull() ?: return emptyList()
    return listOf(CatalogArtist(MusicSource.KUGOU, id, name,
        artworkUrl = kgArtwork(item.kgText("singer_img", "singerimg"))))
}

/** A current artist context or scalar singerid is not proof of complete collaboration credits. */
internal fun kugouCatalogArtistReferencesComplete(item: JsonObject): Boolean {
    val rows = KG_ARTIST_ARRAY_KEYS.firstNotNullOfOrNull { key ->
        item.kgArray(key)?.takeIf { it.isNotEmpty() }
    } ?: return false
    val artists = rows.mapNotNull { (it as? JsonObject)?.let(::parseKugouCatalogArtist) }
    if (artists.size != rows.size) return false
    val distinct = artists.distinctBy(CatalogArtist::stableKey)
    val display = kgClean(item.kgText("SingerName", "singername", "choricsinger", "singer_name", "author_name").orEmpty())
        .ifBlank {
            kgClean(item.kgText("filename", "FileName", "name", "file_name").orEmpty())
                .split(" - ", limit = 2).takeIf { it.size == 2 }?.first().orEmpty()
        }
    if (display.isBlank()) return true // Structured pairs are authoritative when no aggregate is present.
    return kgArtistNamesCoverDisplay(distinct, display)
}

internal const val KUGOU_PUBLIC_PLAYLIST_KEY = "kugou_public_playlist"

internal fun kugouPublicPlaylistId(text: String?): Long? =
    text?.toLongOrNull()?.takeIf { it > 0L && it.toString() == text }

internal fun parseKugouCatalogPlaylist(item: JsonObject): PlatformPlaylist? {
    val id = kgNumericId(item.kgText("specialid", "id")) ?: return null
    val name = kgClean(item.kgText("specialname", "name").orEmpty()).takeIf(String::isNotBlank) ?: return null
    val cover = kgArtwork(item.kgText("imgurl", "cover")).orEmpty()
    val creator = kgClean(item.kgText("nickname", "username").orEmpty())
    val count = item.kgInt("songcount", "song_count")?.takeIf { it >= 0 } ?: -1
    val description = kgClean(item.kgText("intro", "description").orEmpty()).takeIf(String::isNotBlank)
    return PlatformPlaylist(
        source = MusicSource.KUGOU,
        id = id,
        name = name,
        artworkUrl = cover,
        trackCount = count,
        owned = false,
        writable = false,
        favorite = false,
        creatorName = creator,
        platformData = buildMap {
            put(KUGOU_PUBLIC_PLAYLIST_KEY, "true")
            description?.let { put("description", it) }
        },
    )
}

internal fun parseKugouCatalogAlbum(item: JsonObject, artistContext: CatalogArtist? = null): CatalogAlbum? {
    val albumInfo = item.kgObject("albuminfo") ?: item.kgObject("album_info")
    val id = kgNumericId(item.kgText("albumid", "album_id", "AlbumID")
        ?: albumInfo?.kgText("id", "album_id")) ?: return null
    val name = kgClean(item.kgText("albumname", "album_name", "AlbumName")
        ?: albumInfo?.kgText("name", "album_name").orEmpty())
    val artistName = kgClean(item.kgText("singername", "SingerName", "singer_name").orEmpty())
    val artists = parseKugouCatalogArtists(item).ifEmpty {
        listOfNotNull(artistContext?.takeIf { it.source == MusicSource.KUGOU })
    }
    return CatalogAlbum(
        MusicSource.KUGOU, id, name,
        artistName = artistName.ifBlank { artists.joinToString(" / ", transform = CatalogArtist::name) },
        artworkUrl = kgArtwork(item.kgText("imgurl", "Image", "album_img", "cover")
            ?: albumInfo?.kgText("imgurl", "cover") ?: item.kgObject("trans_param")?.kgText("union_cover")),
        releaseDate = item.kgText("publishtime", "publish_date", "PublishDate")?.take(10),
        // A zero from album/info is not authoritative; album/song provides the real total.
        songCount = item.kgInt("songcount", "song_count")?.takeIf { it > 0 },
        artists = artists,
    )
}

internal fun parseKugouCatalogReferences(item: JsonObject): SongCatalogReferences = SongCatalogReferences(
    artists = parseKugouCatalogArtists(item),
    album = parseKugouCatalogAlbum(item),
    artistsComplete = kugouCatalogArtistReferencesComplete(item),
)

/** A recording hash can occur on several releases; never pick an arbitrary first album. */
internal fun selectKugouCatalogMatchedReferences(song: Song, rows: List<JsonObject>): SongCatalogReferences {
    val references = rows.filter { kugouCatalogSongIdentityMatches(song, it) }.map(::parseKugouCatalogReferences)
    val artists = references.flatMap(SongCatalogReferences::artists).distinctBy(CatalogArtist::stableKey)
    val keys = artists.map(CatalogArtist::stableKey).toSet()
    return SongCatalogReferences(
        artists,
        references.mapNotNull(SongCatalogReferences::album).distinctBy(CatalogAlbum::stableKey).singleOrNull(),
        artistsComplete = keys.isNotEmpty() && references.any { reference ->
            reference.artistsComplete && reference.artists.map(CatalogArtist::stableKey).toSet() == keys
        },
    )
}

internal fun parseKugouCatalogSong(
    item: JsonObject,
    artistContext: CatalogArtist? = null,
    albumContext: CatalogAlbum? = null,
): Song? {
    val audio = item.kgObject("audio_info")
    fun resource(vararg keys: String) = item.kgText(*keys) ?: audio?.kgText(*keys)
    val hash = resource("hash", "FileHash", "file_hash", "filehash", "hash_128", "128hash")
        ?.takeIf { KG_HASH.matches(it) }?.uppercase() ?: return null
    val filename = kgClean(item.kgText("filename", "FileName", "name", "file_name").orEmpty())
    val split = filename.split(" - ", limit = 2)
    val title = stripAudioFileExtension(kgClean(item.kgText("songname", "SongName", "song_name").orEmpty())
        .ifBlank { if (split.size == 2) split[1] else filename })
    if (title.isBlank()) return null
    val explicitArtists = parseKugouCatalogArtists(item)
    val displayArtist = kgClean(item.kgText("choricsinger", "SingerName", "singername", "singer_name").orEmpty())
        .ifBlank { if (split.size == 2) split[0] else explicitArtists.joinToString(" / ", transform = CatalogArtist::name) }
    val contexts = listOfNotNull(artistContext) + albumContext?.artists.orEmpty()
    val artists = (explicitArtists + contexts.filter { candidate ->
        candidate.source == MusicSource.KUGOU && (
            displayArtist == candidate.name || displayArtist.split('、').any { it.trim() == candidate.name }
        )
    }).distinctBy(CatalogArtist::stableKey)
    val parsedAlbum = parseKugouCatalogAlbum(item)
    val album = if (albumContext?.source == MusicSource.KUGOU && (parsedAlbum == null || parsedAlbum.id == albumContext.id)) {
        albumContext
    } else parsedAlbum
    val albumAudioId = kgNumericId(item.kgText("album_audio_id", "MixSongID", "mixsongid", "AlbumAudioID"))
    val artwork = kgArtwork(item.kgText("Image", "imgurl", "cover", "album_img")
        ?: item.kgObject("trans_param")?.kgText("union_cover")) ?: album?.artworkUrl
    val duration = item.kgLong("timelen", "time_length")
        ?: item.kgLong("duration", "Duration")?.times(1_000L)
        ?: 0L
    val privilege = item.kgText("privilege", "Privilege", "media_privilege")
    return Song(
        id = albumAudioId?.toLongOrNull() ?: kgStableId("KUGOU:$hash"),
        title = title, artist = displayArtist, album = album?.name.orEmpty(),
        albumId = album?.id?.toLongOrNull() ?: 0L, durationMs = duration.coerceAtLeast(0),
        path = null, dateAddedSec = 0,
        track = item.kgObject("trans_param")?.kgInt("sort") ?: item.kgInt("track", "sort") ?: 0,
        source = MusicSource.KUGOU, remoteId = hash, remoteArtworkUrl = artwork,
        catalogArtists = artists, catalogAlbum = album,
        platformData = buildMap {
            put("hash", hash); put("file_hash", hash)
            val artistsComplete = kugouCatalogArtistReferencesComplete(item) ||
                (artists.isNotEmpty() && displayArtist.isNotBlank() &&
                    kgArtistNamesCoverDisplay(artists, displayArtist) &&
                    (artists.size > 1 || !kugouDisplayLooksCollaborative(displayArtist)))
            put("catalog_artists_complete", artistsComplete.toString())
            album?.let { put("album_id", it.id) }
            albumAudioId?.let { put("album_audio_id", it) }
            listOf(
                "hq_hash" to arrayOf("320hash", "HQFileHash", "hq_hash", "hash_320"),
                "sq_hash" to arrayOf("sqhash", "SQFileHash", "sq_hash", "hash_flac"),
                "res_hash" to arrayOf("hash_high", "ResFileHash", "res_hash", "hash_hires"),
            ).forEach { (key, aliases) -> resource(*aliases)?.takeIf { KG_HASH.matches(it) }?.let { put(key, it.uppercase()) } }
            listOf("ogg_320_hash", "ogg_128_hash").forEach { key ->
                item.kgObject("trans_param")?.kgText(key)?.takeIf { KG_HASH.matches(it) }?.let { put(key, it.uppercase()) }
            }
            privilege?.let { put("privilege", it); put("media_privilege", it) }
            if ((privilege?.toLongOrNull() ?: 0L) >= 9L || (item.kgLong("fee", "Fee") ?: 0L) > 0L) put("requires_vip", "1")
        },
    )
}

internal fun kugouCatalogSongIdentityMatches(song: Song, item: JsonObject): Boolean {
    if (song.source != MusicSource.KUGOU) return false
    val originalAudioId = kgNumericId(song.platformData["album_audio_id"])
    val candidateAudioId = kgNumericId(item.kgText("MixSongID", "album_audio_id", "mixsongid", "AlbumAudioID"))
    if (originalAudioId != null && candidateAudioId != null) return originalAudioId == candidateAudioId
    val originalHashes = kugouCatalogIdentityHashes(song)
    val candidateHashes = listOf("hash", "FileHash", "file_hash", "HQFileHash", "SQFileHash", "ResFileHash", "320hash", "sqhash", "hash_high")
        .mapNotNull { item.kgText(it)?.takeIf(KG_HASH::matches)?.uppercase() }
    if (originalHashes.none { it in candidateHashes }) return false
    val originalAlbumId = kgNumericId(song.platformData["album_id"])
    val candidateAlbumId = kgNumericId(item.kgText("AlbumID", "album_id", "albumid"))
    return originalAlbumId == null || candidateAlbumId == null || originalAlbumId == candidateAlbumId
}

internal fun kugouCatalogDetailIdentityMatches(song: Song, item: JsonObject): Boolean {
    if (song.source != MusicSource.KUGOU) return false
    val albumAudioId = kgNumericId(song.platformData["album_audio_id"])
    val responseAudioIds = item.kgArray("album").orEmpty().mapNotNull {
        (it as? JsonObject)?.kgText("album_audio_id")?.let(::kgNumericId)
    }
    if (albumAudioId != null && responseAudioIds.isNotEmpty()) return albumAudioId in responseAudioIds
    val knownHashes = kugouCatalogIdentityHashes(song)
    val extra = item.kgObject("extra")
    val returnedHashes = listOfNotNull(item.kgText("hash", "FileHash")) +
        listOf("128hash", "320hash", "sqhash", "hash_high").mapNotNull { extra?.kgText(it) }
    return returnedHashes.any { it.uppercase() in knownHashes }
}

internal fun kugouCommentAlbumAudioIdFromDetail(song: Song, detail: JsonObject): String? {
    if (!kugouCatalogDetailIdentityMatches(song, detail)) return null
    val knownAlbum = kgNumericId(song.platformData["album_id"])
        ?: song.catalogAlbum?.takeIf { it.source == MusicSource.KUGOU }?.id?.let(::kgNumericId)
    val albums = detail.kgArray("album").orEmpty().filterIsInstance<JsonObject>()
    val matchingAlbums = if (knownAlbum == null) albums else {
        val known = albums.filter { kgNumericId(it.kgText("album_id", "albumid")) == knownAlbum }
        known.ifEmpty { albums.filter { kgNumericId(it.kgText("album_id", "albumid")) == null } }
    }
    return matchingAlbums.mapNotNull { kgNumericId(it.kgText("album_audio_id")) }.distinct().singleOrNull()
}

/** A hash-verified scalar main singer is complete only if it covers the full displayed credits. */
internal fun kugouCatalogDetailArtistsComplete(
    song: Song,
    detail: JsonObject,
    artists: List<CatalogArtist>,
): Boolean {
    if (artists.isEmpty() || artists.any { it.source != MusicSource.KUGOU }) return false
    val fullCredits = kgClean(detail.kgText("choricsinger").orEmpty())
    val originalCredits = kgClean(song.artist)
    if (fullCredits.isBlank() && originalCredits.isBlank()) return false
    return (fullCredits.isBlank() || kgArtistNamesCoverDisplay(artists, fullCredits)) &&
        (originalCredits.isBlank() || kgArtistNamesCoverDisplay(artists, originalCredits))
}

internal fun kgArtistNamesCoverDisplay(artists: List<CatalogArtist>, display: String): Boolean {
    val names = artists.map(CatalogArtist::name)
    return listOf("、", "/", " / ", " & ", "&", ", ", ",", "，", "; ")
        .any { separator -> names.joinToString(separator) == display }
}

internal fun kugouDisplayLooksCollaborative(display: String): Boolean {
    val text = display.trim()
    if (text.isEmpty()) return false
    return listOf("、", "/", " & ", ", ", "，", "; ").any { it in text } ||
        text.contains(" feat.", ignoreCase = true) ||
        text.contains(" ft.", ignoreCase = true)
}

private fun kugouCatalogIdentityHashes(song: Song): Set<String> =
    (listOfNotNull(song.remoteId) + listOf("hash", "file_hash", "hq_hash", "sq_hash", "res_hash").mapNotNull(song.platformData::get))
        .filter(KG_HASH::matches).map(String::uppercase).toSet()

private val KG_HASH = Regex("(?i)[a-f0-9]{32}")
private val KG_ARTIST_ARRAY_KEYS = listOf("Singers", "singers", "singerinfo", "singer_info", "author", "authors")
private fun kgNumericId(value: String?): String? = value?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.toString()
private fun JsonObject.kgObject(key: String) = this[key] as? JsonObject
private fun JsonObject.kgArray(key: String) = this[key] as? JsonArray
private fun JsonObject.kgText(vararg keys: String): String? = keys.firstNotNullOfOrNull {
    (this[it] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { text -> text.isNotBlank() && text != "null" }
}
private fun JsonObject.kgInt(vararg keys: String) = kgText(*keys)?.toIntOrNull()
private fun JsonObject.kgLong(vararg keys: String) = kgText(*keys)?.toLongOrNull()
private val KG_LINE_BREAK_REGEX = Regex("(?i)<br\\s*/?>|</p>")
private val KG_HTML_TAG_REGEX = Regex("<[^>]*>")

private fun kgClean(value: String) = value.replace(KG_LINE_BREAK_REGEX, "\n")
    .replace(KG_HTML_TAG_REGEX, "").replace("&amp;", "&").replace("&quot;", "\"")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'").replace("&nbsp;", " ").trim()
private fun kgArtwork(value: String?): String? = value?.replace("{size}", "500")?.let {
    if (it.startsWith("http://")) "https://${it.removePrefix("http://")}" else it
}?.takeIf { it.startsWith("https://") }
private fun kgStableId(value: String): Long = com.songguomusic.app.util.stableSha256Id(value)
