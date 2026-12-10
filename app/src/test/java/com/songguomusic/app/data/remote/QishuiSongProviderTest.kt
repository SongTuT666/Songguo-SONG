package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiSongProviderTest {
    private val catalog = """{"status_code":0,"data":{"list":[{
        "item_id":"82001","title":"曲目甲","author_info":{"name":"歌手甲"},
        "collection_id":"72","collection_name":"专辑甲","duration":198,
        "cover_url":"https://artwork.invalid/cover.jpg"
    }],"has_more":false}}"""

    // The interceptor responds before a connection is opened. These fixtures describe client behavior only.
    private fun search(
        body: String = catalog, status: Int = 200, query: String = "曲目甲", limit: Int = 20, offset: Int = 0,
        onRequest: (Request) -> Unit = {},
    ) = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            onRequest(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("Test response").body(body.toResponseBody()).build()
        }.build()
        try {
            QishuiSongProvider.search(client, Json, query, limit, offset)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun publicSearchPreservesTheRecordingAndNeverSendsAnAccountIdentity() {
        lateinit var sent: Request
        val keyword = "汽水 & B+C?"
        val page = search(query = keyword, limit = 100, offset = -2) { sent = it }
        assertEquals("https", sent.url.scheme)
        assertEquals("api-vehicle.volcengine.com", sent.url.host)
        assertEquals("/v2/search/type", sent.url.encodedPath)
        assertEquals(setOf("keyword", "search_type", "limit", "real_offset", "search_source"), sent.url.queryParameterNames)
        assertEquals(keyword, sent.url.queryParameter("keyword"))
        assertEquals("music", sent.url.queryParameter("search_type"))
        assertEquals("qishui", sent.url.queryParameter("search_source"))
        assertEquals("30", sent.url.queryParameter("limit"))
        assertEquals("0", sent.url.queryParameter("real_offset"))
        assertEquals("SongguoMusic", sent.header("User-Agent"))
        assertNull(sent.header("Cookie"))
        assertNull(sent.header("Authorization"))
        assertNull(sent.header("Referer"))
        val song = page.items.single()
        assertEquals("QISHUI:82001", song.stableKey)
        assertEquals("曲目甲", song.title)
        assertEquals("歌手甲", song.artist)
        assertEquals("专辑甲", song.album)
        assertEquals(198_000L, song.durationMs)
        assertEquals("https://artwork.invalid/cover.jpg", song.remoteArtworkUrl)
        assertNull(page.nextOffset)
    }

    @Test fun unknownMediaAndSharingFieldsCannotAuthorizeAudioOrLaunchPlayback() {
        val page = search("""{"status_code":0,"data":{"list":[{
            "item_id":82002,"title":"曲目乙","url":"https://other.invalid/file.mp3",
            "play_url":"https://other.invalid/full.mp3","download_url":"https://other.invalid/download",
            "preview_url":"https://other.invalid/preview.mp3","share_url":"https://other.invalid/share",
            "play_info":{"encrypted":true,"file_id":"opaque","url_list":["https://other.invalid/encrypted"]}
        }],"has_more":false}}""")
        val song = page.items.single()
        assertEquals("82002", song.remoteId)
        assertNull(song.remoteStreamUrl)
        assertNull(song.externalPlaybackUri)
        assertNull(song.path)
        assertTrue(song.remoteHeaders.isEmpty())
        assertTrue(song.platformData.isEmpty())
        val result = QishuiSongProvider.resolve(song)
        assertNull(result.song)
        assertFalse(result.externalStarted)
        assertEquals(QishuiSongProvider.playbackUnavailableReason(song), result.message)
        assertTrue(result.message.orEmpty().contains("官方 App"))
    }

    @Test fun restoredFullAndPreviewUrlsAreBothRejectedEvenWithOldTransportMetadata() {
        val catalogSong = search().items.single()
        for (wasTrial in listOf(false, true)) {
            val restored = catalogSong.copy(
                remoteStreamUrl = "https://expired.invalid/old-track",
                remoteHeaders = mapOf("Authorization" to "expired-test-value"),
                externalPlaybackUri = "https://expired.invalid/old-share",
                platformData = mapOf("download_url" to "https://other.invalid/file", "privilege" to "1"),
                isTrial = wasTrial,
            )
            val result = QishuiSongProvider.resolve(restored)
            assertNull(result.song)
            assertNull(result.observedSong)
            assertFalse(result.externalStarted)
            assertEquals(QishuiSongProvider.playbackUnavailableReason(catalogSong), result.message)
        }
        for (missing in listOf(null, "", "0")) {
            val noId = catalogSong.copy(remoteId = missing)
            assertTrue(QishuiSongProvider.resolve(noId).message.orEmpty().contains("曲目标识"))
            assertNull(QishuiSongProvider.resolve(noId).song)
        }
        assertNull(QishuiSongProvider.playbackUnavailableReason(catalogSong.copy(source = MusicSource.QQ)))
    }

    @Test fun deniedCatalogRequestsCannotReturnSongsFromAnOtherwiseReadableBody() {
        val denied = assertThrows(CatalogLoadException::class.java) { search(status = 403) }
        assertTrue(denied.message.orEmpty().contains("403"))
        assertThrows(CatalogLoadException::class.java) { search(catalog.replace("\"status_code\":0", "\"status_code\":14")) }
        val malformed = assertThrows(CatalogLoadException::class.java) { search("<html>unusable response</html>") }
        assertFalse(malformed.message.orEmpty().contains("unusable response"))
    }

    @Test fun malformedRowsKeepTheirCursorPositionsWithoutInventingTitlesOrDurations() {
        val page = search("""{"data":{"list":[
            {"item_id":"1","title":false},
            {"item_id":"2","title":"有效标题","duration":9223372036854775807},
            {"item_id":"3","title":"未知时长","duration":-1}
        ],"has_more":true}}""", offset = 20)
        assertEquals(listOf("2", "3"), page.items.map { it.remoteId })
        assertEquals(listOf(0L, 0L), page.items.map { it.durationMs })
        assertEquals(23, page.nextOffset)
    }
}
