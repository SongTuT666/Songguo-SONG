package com.songguomusic.app.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** HTTP non-2xx error replacing Retrofit's HttpException without reflective proxy overhead. */
class ApiHttpException(val statusCode: Int, statusMessage: String = "") :
    RuntimeException("HTTP $statusCode $statusMessage".trim())

/**
 * 在线音源抽象接口。
 *
 * 包含匿名搜索/歌词/播放，以及第二阶段二维码登录和账号歌单读取。
 * 未来接入更多音源（QQ 音乐 / 酷狗等）时，只需新增实现类并在
 * [com.songguomusic.app.di.AppModule] 中替换绑定即可。
 */
interface MusicSourceApi {

    /** 按关键词搜索歌曲（旧版回退入口） */
    suspend fun search(
        keyword: String,
        type: Int = 1,
        limit: Int = 20,
        offset: Int = 0,
    ): JsonObject

    /** 按关键词搜索歌曲（云搜索主入口，规避 GET api/search/get/web 的 405 风控拦截） */
    suspend fun cloudSearch(
        keyword: String,
        type: Int = 1,
        limit: Int = 20,
        offset: Int = 0,
        referer: String = "https://music.163.com/",
        cookie: String? = null,
    ): JsonObject

    /** 匿名获取标准音质播放地址；仅返回平台允许匿名播放/试听的内容。 */
    suspend fun playbackUrl(
        ids: String,
        level: String = "standard",
        encodeType: String = "aac",
        immerseType: String? = null,
        cookie: String? = null,
    ): NeteasePlaybackResponse

    /** 旧版公开歌词兼容入口，按同一歌曲 ID 取平台原始 LRC 和译文。 */
    suspend fun lyric(id: Long): NeteaseLyricResponse

    /** Anonymous same-song fallback for the versioned endpoint, including YRC. */
    suspend fun lyricV1(id: Long): NeteaseLyricResponse

    suspend fun account(
        cookie: String,
        timestamp: Long = System.currentTimeMillis(),
    ): NeteaseAccountResponse

    suspend fun userPlaylists(
        uid: Long,
        limit: Int = 100,
        offset: Int = 0,
        cookie: String,
    ): NeteaseUserPlaylistsResponse

    suspend fun playlistDetail(
        id: Long,
        count: Int = 100000,
        subscribers: Int = 0,
        cookie: String,
    ): NeteasePlaylistDetailResponse

    suspend fun songDetails(
        idsJson: String,
        cookie: String? = null,
    ): NeteaseSongDetailResponse

    /** Per-song file catalog, including special formats omitted by /api/v3/song/detail. */
    suspend fun songQualityCatalog(
        songId: Long,
        cookie: String? = null,
    ): NeteaseQualityCatalogResponse

    suspend fun dailyRecommendedSongs(
        timestamp: Long = System.currentTimeMillis(),
        cookie: String,
    ): NeteaseDailySongsResponse

    suspend fun likedSongs(
        uid: Long,
        cookie: String,
        timestamp: Long = System.currentTimeMillis(),
    ): NeteaseLikedSongsResponse
}

internal class OkHttpMusicSourceApi(
    private val client: OkHttpClient,
    private val json: Json,
) : MusicSourceApi {
    private suspend fun <T> execute(request: Request, serializer: KSerializer<T>): T =
        withContext(Dispatchers.IO) {
            client.newCall(request).readCancellable { response ->
                if (!response.isSuccessful) throw ApiHttpException(response.code, response.message)
                val body = response.body.string()
                json.decodeFromString(serializer, body)
            }
        }

    override suspend fun search(keyword: String, type: Int, limit: Int, offset: Int): JsonObject {
        val url = "${NETEASE_BASE}api/search/get/web".toHttpUrl().newBuilder()
            .addQueryParameter("s", keyword)
            .addQueryParameter("type", type.toString())
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("offset", offset.toString())
            .build()
        return execute(Request.Builder().url(url).get().build(), JsonObject.serializer())
    }

    override suspend fun cloudSearch(
        keyword: String,
        type: Int,
        limit: Int,
        offset: Int,
        referer: String,
        cookie: String?,
    ): JsonObject {
        val form = FormBody.Builder()
            .add("s", keyword)
            .add("type", type.toString())
            .add("limit", limit.toString())
            .add("offset", offset.toString())
            .build()
        val req = Request.Builder()
            .url("${NETEASE_BASE}api/cloudsearch/pc")
            .header("Referer", referer)
            .apply { if (cookie != null) header("Cookie", cookie) }
            .post(form)
            .build()
        return execute(req, JsonObject.serializer())
    }

    override suspend fun playbackUrl(
        ids: String,
        level: String,
        encodeType: String,
        immerseType: String?,
        cookie: String?,
    ): NeteasePlaybackResponse {
        val form = FormBody.Builder()
            .add("ids", ids)
            .add("level", level)
            .add("encodeType", encodeType)
            .apply { if (immerseType != null) add("immerseType", immerseType) }
            .build()
        val req = Request.Builder()
            .url("${NETEASE_BASE}api/song/enhance/player/url/v1")
            .apply { if (cookie != null) header("Cookie", cookie) }
            .post(form)
            .build()
        return execute(req, NeteasePlaybackResponse.serializer())
    }

    override suspend fun lyric(id: Long): NeteaseLyricResponse {
        val url = "${NETEASE_BASE}api/song/lyric?lv=-1&kv=-1&tv=-1".toHttpUrl().newBuilder()
            .addQueryParameter("id", id.toString())
            .build()
        return execute(Request.Builder().url(url).get().build(), NeteaseLyricResponse.serializer())
    }

    override suspend fun lyricV1(id: Long): NeteaseLyricResponse {
        val url = "${NETEASE_BASE}api/song/lyric/v1?cp=false&lv=0&tv=0&rv=0&kv=0&yv=0&ytv=0&yrv=0".toHttpUrl()
            .newBuilder()
            .addQueryParameter("id", id.toString())
            .build()
        return execute(Request.Builder().url(url).get().build(), NeteaseLyricResponse.serializer())
    }

    override suspend fun account(cookie: String, timestamp: Long): NeteaseAccountResponse {
        val url = "${NETEASE_BASE}api/nuser/account/get".toHttpUrl().newBuilder()
            .addQueryParameter("timestamp", timestamp.toString())
            .build()
        val req = Request.Builder().url(url).header("Cookie", cookie).get().build()
        return execute(req, NeteaseAccountResponse.serializer())
    }

    override suspend fun userPlaylists(
        uid: Long,
        limit: Int,
        offset: Int,
        cookie: String,
    ): NeteaseUserPlaylistsResponse {
        val url = "${NETEASE_BASE}api/user/playlist".toHttpUrl().newBuilder()
            .addQueryParameter("uid", uid.toString())
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("offset", offset.toString())
            .build()
        val req = Request.Builder().url(url).header("Cookie", cookie).get().build()
        return execute(req, NeteaseUserPlaylistsResponse.serializer())
    }

    override suspend fun playlistDetail(
        id: Long,
        count: Int,
        subscribers: Int,
        cookie: String,
    ): NeteasePlaylistDetailResponse {
        val url = "${NETEASE_BASE}api/v6/playlist/detail".toHttpUrl().newBuilder()
            .addQueryParameter("id", id.toString())
            .addQueryParameter("n", count.toString())
            .addQueryParameter("s", subscribers.toString())
            .build()
        val req = Request.Builder().url(url).header("Cookie", cookie).get().build()
        return execute(req, NeteasePlaylistDetailResponse.serializer())
    }

    override suspend fun songDetails(idsJson: String, cookie: String?): NeteaseSongDetailResponse {
        val url = "${NETEASE_BASE}api/v3/song/detail".toHttpUrl().newBuilder()
            .addQueryParameter("c", idsJson)
            .build()
        val req = Request.Builder()
            .url(url)
            .apply { if (cookie != null) header("Cookie", cookie) }
            .get()
            .build()
        return execute(req, NeteaseSongDetailResponse.serializer())
    }

    override suspend fun songQualityCatalog(songId: Long, cookie: String?): NeteaseQualityCatalogResponse {
        val url = "${NETEASE_BASE}api/song/music/detail/get".toHttpUrl().newBuilder()
            .addQueryParameter("songId", songId.toString())
            .build()
        val req = Request.Builder()
            .url(url)
            .apply { if (cookie != null) header("Cookie", cookie) }
            .get()
            .build()
        return execute(req, NeteaseQualityCatalogResponse.serializer())
    }

    override suspend fun dailyRecommendedSongs(timestamp: Long, cookie: String): NeteaseDailySongsResponse {
        val form = FormBody.Builder()
            .add("timestamp", timestamp.toString())
            .build()
        val req = Request.Builder()
            .url("${NETEASE_BASE}api/v3/discovery/recommend/songs")
            .header("Cookie", cookie)
            .post(form)
            .build()
        return execute(req, NeteaseDailySongsResponse.serializer())
    }

    override suspend fun likedSongs(uid: Long, cookie: String, timestamp: Long): NeteaseLikedSongsResponse {
        val url = "${NETEASE_BASE}api/song/like/get".toHttpUrl().newBuilder()
            .addQueryParameter("uid", uid.toString())
            .addQueryParameter("timestamp", timestamp.toString())
            .build()
        val req = Request.Builder().url(url).header("Cookie", cookie).get().build()
        return execute(req, NeteaseLikedSongsResponse.serializer())
    }

    private companion object {
        const val NETEASE_BASE = "https://music.163.com/"
    }
}

@Serializable
data class NeteaseSong(
    val id: Long = 0,
    val name: String = "",
    val artists: List<NeteaseArtist> = emptyList(),
    val album: NeteaseAlbum = NeteaseAlbum(),
    val duration: Long = 0,
    val fee: Int = 0,
) {
    val artistNames: String
        get() = artists.joinToString("/") { it.name }
}

@Serializable
data class NeteaseArtist(
    val name: String = "",
    val id: Long = 0,
    val picUrl: String = "",
    val img1v1Url: String = "",
    val alias: List<String> = emptyList(),
)

@Serializable
data class NeteaseAlbum(
    val id: Long = 0,
    val name: String = "",
    val picUrl: String = "",
)

@Serializable
data class NeteasePlaybackResponse(
    val data: List<NeteasePlaybackData> = emptyList(),
    val code: Int = 0,
)

@Serializable
data class NeteaseQualityCatalogResponse(
    val code: Int = 0,
    val data: JsonObject? = null,
)

@Serializable
data class NeteasePlaybackData(
    val id: Long = 0,
    val url: String? = null,
    val br: Long = 0,
    val size: Long = 0,
    val code: Int = 0,
    val expi: Int = 0,
    val type: String? = null,
    val fee: Int = 0,
    val level: String? = null,
    val time: Long = 0,
    val message: String? = null,
    val freeTrialInfo: NeteaseFreeTrialInfo? = null,
)

@Serializable
data class NeteaseFreeTrialInfo(
    val start: Long = 0,
    val end: Long = 0,
    @SerialName("fragmentType") val fragmentType: Int = 0,
)

@Serializable
data class NeteaseLyricResponse(
    val lrc: NeteaseLrc? = null,
    val tlyric: NeteaseLrc? = null,
    val yrc: NeteaseLrc? = null,
    val ytlrc: NeteaseLrc? = null,
    val romalrc: NeteaseLrc? = null,
    val yromalrc: NeteaseLrc? = null,
)

@Serializable
data class NeteaseLrc(
    val version: Int = 0,
    val lyric: String? = null,
)

@Serializable
data class NeteaseQrKeyResponse(
    val code: Int = 0,
    val unikey: String = "",
)

@Serializable
data class NeteaseQrCheckResponse(
    val code: Int = 0,
    val message: String = "",
    val cookie: String = "",
    val nickname: String = "",
    val avatarUrl: String = "",
    val profile: NeteaseProfile? = null,
    val account: NeteaseAccount? = null,
)

@Serializable
data class NeteaseAccountResponse(
    val code: Int = 0,
    val profile: NeteaseProfile? = null,
    val account: NeteaseAccount? = null,
)

@Serializable
data class NeteaseProfile(
    val userId: Long = 0,
    val nickname: String = "",
    val avatarUrl: String = "",
    val signature: String = "",
)

@Serializable
data class NeteaseAccount(
    val id: Long = 0,
    val userName: String = "",
    val vipType: Int = 0,
)

/**
 * Account membership returned by `/api/music-vip-membership/client/vip/info`.
 *
 * `account.vipType` only describes the legacy/general VIP state and cannot reliably distinguish
 * Black Vinyl VIP from SVIP. The current SVIP product is exposed separately as `data.redplus`.
 */
@Serializable
data class NeteaseVipInfoResponse(
    val code: Int = 0,
    val data: NeteaseVipInfoData? = null,
)

@Serializable
data class NeteaseVipInfoData(
    val now: Long = 0,
    val redplus: NeteaseVipProduct? = null,
    val associator: NeteaseVipProduct? = null,
    val musicPackage: NeteaseVipProduct? = null,
    val redVipLevel: Int = 0,
)

@Serializable
data class NeteaseVipProduct(
    val vipCode: Int = 0,
    val expireTime: Long = 0,
)

/** Returns null when the response cannot authoritatively describe the account's SVIP state. */
internal fun NeteaseVipInfoResponse.svipActiveOrNull(
    fallbackNow: Long = System.currentTimeMillis(),
): Boolean? {
    if (code != 200) return null
    val payload = data ?: return null
    val nowMs = payload.now.takeIf { it > 0L } ?: fallbackNow
    val product = payload.redplus ?: return false
    return product.vipCode > 0 && product.expireTime > nowMs
}

/**
 * Resolves the authentic Netease Cloud Music membership tier label & rank (0..3), or null if the
 * response is not authoritative.
 */
internal fun NeteaseVipInfoResponse.resolveNeteaseVipTier(
    fallbackNow: Long = System.currentTimeMillis(),
): Pair<String, Int>? {
    if (code != 200) return null
    val payload = data ?: return null
    val nowMs = payload.now.takeIf { it > 0L } ?: fallbackNow
    fun NeteaseVipProduct?.isActive(): Boolean = this != null && vipCode > 0 && expireTime > nowMs
    return when {
        payload.redplus.isActive() -> "黑胶SVIP" to 3
        payload.associator.isActive() -> "黑胶VIP" to 2
        payload.musicPackage.isActive() -> "音乐包" to 1
        else -> "" to 0
    }
}

@Serializable
data class NeteaseUserPlaylistsResponse(
    val code: Int = 0,
    val more: Boolean = false,
    val playlist: List<NeteasePlaylist> = emptyList(),
)

@Serializable
data class NeteasePlaylist(
    val id: Long = 0,
    val name: String = "",
    val coverImgUrl: String = "",
    val trackCount: Int = 0,
    val playCount: Long = 0,
    val subscribed: Boolean = false,
    val creator: NeteasePlaylistCreator? = null,
    val trackIds: List<NeteaseTrackId> = emptyList(),
    val tracks: List<NeteaseTrack> = emptyList(),
)

@Serializable
data class NeteasePlaylistCreator(
    val userId: Long = 0,
    val nickname: String = "",
)

@Serializable
data class NeteaseTrackId(val id: Long = 0)

@Serializable
data class NeteasePlaylistDetailResponse(
    val code: Int = 0,
    val playlist: NeteasePlaylist? = null,
    val privileges: List<NeteasePrivilege> = emptyList(),
)

@Serializable
data class NeteaseSongDetailResponse(
    val code: Int = 0,
    val songs: List<NeteaseTrack> = emptyList(),
    val privileges: List<NeteasePrivilege> = emptyList(),
)

@Serializable
data class NeteaseDailySongsResponse(
    val code: Int = 0,
    val data: NeteaseDailySongsData? = null,
    val message: String = "",
)

@Serializable
data class NeteaseDailySongsData(
    val dailySongs: List<NeteaseTrack> = emptyList(),
)

@Serializable
data class NeteaseLikedSongsResponse(
    val code: Int = 0,
    val ids: List<Long> = emptyList(),
)

@Serializable
data class NeteaseMutationResponse(
    val code: Int = 0,
    val message: String = "",
    val msg: String = "",
)

@Serializable
data class NeteaseTrack(
    val id: Long = 0,
    val name: String = "",
    val ar: List<NeteaseArtist> = emptyList(),
    val al: NeteaseAlbum = NeteaseAlbum(),
    val dt: Long = 0,
    val fee: Int = 0,
    val l: NeteaseAudioFile? = null,
    val m: NeteaseAudioFile? = null,
    val h: NeteaseAudioFile? = null,
    val sq: NeteaseAudioFile? = null,
    val hr: NeteaseAudioFile? = null,
    val privilege: NeteasePrivilege? = null,
)

@Serializable
data class NeteaseAudioFile(
    val br: Long = 0,
    val size: Long = 0,
)

@Serializable
data class NeteasePrivilege(
    val id: Long = 0,
    val fee: Int = 0,
    val pl: Long = 0,
    val fl: Long = 0,
    val maxbr: Long = 0,
    @SerialName("playMaxbr") val playMaxBr: Long = 0,
    val maxBrLevel: String = "",
    val playMaxBrLevel: String = "",
    val plLevel: String = "",
)
