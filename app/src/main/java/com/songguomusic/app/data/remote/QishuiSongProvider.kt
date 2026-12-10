package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

internal object QishuiSongProvider {
    private val searchEndpoint = "https://api-vehicle.volcengine.com/v2/search/type".toHttpUrl()

    suspend fun search(calls: Call.Factory, json: Json, query: String, limit: Int, offset: Int): CatalogPage<Song> {
        val size = limit.coerceIn(1, 30)
        val start = offset.coerceAtLeast(0)
        val url = searchEndpoint.newBuilder()
            .addQueryParameter("keyword", query)
            .addQueryParameter("search_type", "music")
            .addQueryParameter("limit", size.toString())
            .addQueryParameter("real_offset", start.toString())
            .addQueryParameter("search_source", "qishui")
            .build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "SongguoMusic")
            .build()
        return calls.newCall(request).readCancellable { response ->
            if (!response.isSuccessful) throw CatalogLoadException("汽水音乐搜索失败（HTTP ${response.code}）")
            val root = try {
                json.parseToJsonElement(response.body.string()) as? JsonObject
            } catch (_: SerializationException) {
                null
            } ?: throw CatalogLoadException("汽水音乐返回的歌曲搜索结果不完整，请重试")
            parseQishuiSongSearchPage(root, start, size)
        }
    }

    /** The catalog identifies the recording. This integration has no grant for Media3 playback or previews. */
    fun playbackUnavailableReason(song: Song): String? = when {
        song.source != MusicSource.QISHUI -> null
        song.remoteId?.let(::validQishuiId) != true -> "缺少有效的汽水曲目标识，无法定位这首歌"
        else -> "当前接入仅提供汽水曲目资料，播放请前往汽水音乐官方 App"
    }

    fun resolve(song: Song): RemoteMusicRepository.PlaybackResolution =
        RemoteMusicRepository.PlaybackResolution(song = null, message = playbackUnavailableReason(song))
}
