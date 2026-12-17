package com.songguomusic.app.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * LRCLIB 开放歌词数据库（https://lrclib.net）。
 * 免费、无需登录，直接返回带时间轴的同步 LRC 歌词。
 */
interface LrclibApi {
    suspend fun search(
        trackName: String,
        artistName: String,
    ): List<LrclibTrack>

    suspend fun get(
        trackName: String,
        artistName: String,
        albumName: String,
        durationSec: Int,
    ): LrclibTrack
}

internal class OkHttpLrclibApi(
    private val client: OkHttpClient,
    private val json: Json,
) : LrclibApi {
    override suspend fun search(trackName: String, artistName: String): List<LrclibTrack> =
        withContext(Dispatchers.IO) {
            val url = "$BASE_URL/api/search".toHttpUrl().newBuilder()
                .addQueryParameter("track_name", trackName)
                .addQueryParameter("artist_name", artistName)
                .build()
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).readCancellable { response ->
                if (!response.isSuccessful) throw ApiHttpException(response.code, response.message)
                val body = response.body.string()
                json.decodeFromString<List<LrclibTrack>>(body)
            }
        }

    override suspend fun get(
        trackName: String,
        artistName: String,
        albumName: String,
        durationSec: Int,
    ): LrclibTrack = withContext(Dispatchers.IO) {
        val url = "$BASE_URL/api/get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", trackName)
            .addQueryParameter("artist_name", artistName)
            .addQueryParameter("album_name", albumName)
            .addQueryParameter("duration", durationSec.toString())
            .build()
        val request = Request.Builder().url(url).get().build()
        client.newCall(request).readCancellable { response ->
            if (!response.isSuccessful) throw ApiHttpException(response.code, response.message)
            val body = response.body.string()
            json.decodeFromString<LrclibTrack>(body)
        }
    }

    private companion object {
        const val BASE_URL = "https://lrclib.net"
    }
}

@Serializable
data class LrclibTrack(
    val id: Long = 0,
    val trackName: String = "",
    val artistName: String = "",
    val albumName: String = "",
    val duration: Double = 0.0,
    val instrumental: Boolean = false,
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
)
