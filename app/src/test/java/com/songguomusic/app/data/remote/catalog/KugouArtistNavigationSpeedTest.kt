package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.parseKugouDiscoverySongs
import com.songguomusic.app.data.remote.parseKugouSongSearchPage
import com.songguomusic.app.ui.screens.catalog.CatalogArtistPickerViewModel
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KugouArtistNavigationSpeedTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val hashA = "B3A52A7A958BF0AED0EBFBA2E9A818B7"
    private val hashDuet = "1F7E7659B9FFF4FB6F71562A61BBC25F"

    private fun withHttp(
        reply: (Request) -> String,
        verify: suspend (CatalogHttp, List<Request>) -> Unit,
    ) {
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(reply(request).toResponseBody())
                .build()
        }.build()
        try {
            runBlocking { verify(CatalogHttp(client, json), requests) }
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun searchAndDiscoveryParsersPreserveCatalogArtistsCompleteFlag() {
        val searchRoot = json.parseToJsonElement(
            """
            {
              "status": 1,
              "errcode": 0,
              "data": {
                "total": 2,
                "lists": [
                  {
                    "FileHash": "$hashA",
                    "SongName": "晴天",
                    "SingerName": "周杰伦",
                    "AlbumName": "叶惠美",
                    "AlbumID": "975248",
                    "MixSongID": "32029513",
                    "Duration": 269,
                    "Singers": [{"id": 3520, "name": "周杰伦"}]
                  },
                  {
                    "FileHash": "$hashDuet",
                    "SongName": "珊瑚海",
                    "SingerName": "周杰伦、Lara梁心颐",
                    "AlbumName": "十一月的萧邦",
                    "AlbumID": "958909",
                    "MixSongID": "32029514",
                    "Duration": 254,
                    "Singers": [
                      {"id": 3520, "name": "周杰伦"},
                      {"id": 83769, "name": "Lara梁心颐"}
                    ]
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        val searchPage = parseKugouSongSearchPage(searchRoot, offset = 0, limit = 20)
        assertEquals(2, searchPage.items.size)
        assertEquals("true", searchPage.items[0].platformData["catalog_artists_complete"])
        assertTrue(searchPage.items[0].hasCompleteEmbeddedCatalogArtists())
        assertEquals("true", searchPage.items[1].platformData["catalog_artists_complete"])
        assertEquals(2, searchPage.items[1].catalogArtists.size)
        assertTrue(searchPage.items[1].hasCompleteEmbeddedCatalogArtists())

        // Duplicate artist arrays (Singers + singerinfo) must not break completeness detection
        val duplicateArraysItem = json.parseToJsonElement(
            """
            {
              "SongName": "晴天",
              "SingerName": "周杰伦",
              "Singers": [{"id": 3520, "name": "周杰伦"}],
              "singerinfo": [{"id": 3520, "name": "周杰伦"}]
            }
            """.trimIndent(),
        ).jsonObject
        assertTrue(kugouCatalogArtistReferencesComplete(duplicateArraysItem))

        // Discovery / daily recommendation payload with authors array sets catalog_artists_complete
        val discoveryRoot = json.parseToJsonElement(
            """
            {
              "data": {
                "song_list": [
                  {
                    "hash": "$hashA",
                    "songname": "晴天",
                    "author_name": "周杰伦",
                    "album_id": "975248",
                    "album_name": "叶惠美",
                    "timelength": 269000,
                    "authors": [{"author_id": 3520, "author_name": "周杰伦"}]
                  }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject
        val dailySongs = parseKugouDiscoverySongs(discoveryRoot)
        assertEquals(1, dailySongs.size)
        assertEquals("true", dailySongs.single().platformData["catalog_artists_complete"])
        assertTrue(dailySongs.single().hasCompleteEmbeddedCatalogArtists())
    }

    @Test
    fun legacyCachedKugouSongRulesAllowVerifiedCreditsAndProtectMissingCollaborators() {
        val jay = CatalogArtist(MusicSource.KUGOU, "3520", "周杰伦")
        val lara = CatalogArtist(MusicSource.KUGOU, "83769", "Lara梁心颐")

        // Legacy cached solo track (no catalog_artists_complete key) -> instant fast path
        val cachedSolo = Song(
            id = 1L, title = "晴天", artist = "周杰伦", album = "叶惠美", albumId = 975248L,
            durationMs = 269_000L, path = null, dateAddedSec = 0L, track = 1,
            source = MusicSource.KUGOU, remoteId = hashA,
            catalogArtists = listOf(jay),
            platformData = mapOf("hash" to hashA, "album_id" to "975248"),
        )
        assertTrue(cachedSolo.hasCompleteEmbeddedCatalogArtists())

        // Legacy cached duet with both artists present -> instant fast path
        val cachedFullDuet = cachedSolo.copy(
            artist = "周杰伦/Lara梁心颐",
            catalogArtists = listOf(jay, lara),
        )
        assertTrue(cachedFullDuet.hasCompleteEmbeddedCatalogArtists())

        // Legacy cached duet missing collaborator -> MUST NOT fast-path
        val cachedPartialDuet = cachedSolo.copy(
            artist = "周杰伦、Lara梁心颐",
            catalogArtists = listOf(jay),
        )
        assertFalse(cachedPartialDuet.hasCompleteEmbeddedCatalogArtists())

        // Explicitly incomplete flag -> MUST NOT fast-path even for solo display
        val explicitlyIncomplete = cachedSolo.copy(
            platformData = cachedSolo.platformData + ("catalog_artists_complete" to "false"),
        )
        assertFalse(explicitlyIncomplete.hasCompleteEmbeddedCatalogArtists())
    }

    @Test
    fun resolveSongReferencesShortCircuitsSlowSearchWhenSongInfoCompletesSoloArtist() {
        val searchStarted = CountDownLatch(1)
        val searchBlocked = CountDownLatch(1)
        val singerInfoCalls = AtomicInteger(0)

        withHttp(
            reply = { req ->
                val url = req.url.toString()
                when {
                    url.contains("api/v3/song/info") -> """
                        {
                          "status": 1,
                          "errcode": 0,
                          "data": {
                            "hash": "$hashA",
                            "singerid": 3520,
                            "singername": "周杰伦",
                            "choricsinger": "周杰伦",
                            "album_id": 975248
                          }
                        }
                    """.trimIndent()
                    url.contains("song_search_v2") -> {
                        searchStarted.countDown()
                        // Simulate a slow 2.5s Kugou search response; short-circuit should cancel/skip waiting.
                        searchBlocked.await(2_500, TimeUnit.MILLISECONDS)
                        """{"status": 1, "errcode": 0, "data": {"lists": []}}"""
                    }
                    url.contains("api/v3/singer/info") -> {
                        singerInfoCalls.incrementAndGet()
                        """{"status": 1, "errcode": 0, "data": {"singerid": 3520, "singername": "周杰伦", "imgurl": "https://img.kugou.com/{size}/jay.jpg"}}"""
                    }
                    else -> """{"status": 0, "errcode": 1}"""
                }
            },
        ) { http, _ ->
            val provider = KugouCatalogProvider(http)
            val repo = MusicCatalogRepository(listOf(provider))
            val uncachedSolo = Song(
                id = 10L, title = "晴天", artist = "周杰伦", album = "叶惠美", albumId = 975248L,
                durationMs = 269_000L, path = null, dateAddedSec = 0L, track = 1,
                source = MusicSource.KUGOU, remoteId = hashA,
                platformData = mapOf("hash" to hashA, "album_id" to "975248"),
            )

            val startNs = System.nanoTime()
            val artists = repo.resolveSongArtists(uncachedSolo, enrichPortraits = false)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            searchBlocked.countDown()

            assertEquals(1, artists.size)
            assertEquals("3520", artists.single().id)
            assertEquals("周杰伦", artists.single().name)
            assertEquals("Single-artist navigation must NOT call singer/info before entering page", 0, singerInfoCalls.get())
            assertTrue("Expected short-circuit well under 1500ms, took ${elapsedMs}ms", elapsedMs < 1_500L)
        }
    }

    @Test
    fun resolveSongReferencesStillAwaitsSearchForDuetAndPickerEnrichesPortraitsAsynchronously() {
        val portraitGate = CompletableDeferred<Unit>()
        val singerInfoCalls = AtomicInteger(0)

        withHttp(
            reply = { req ->
                val url = req.url.toString()
                when {
                    url.contains("api/v3/song/info") -> """
                        {
                          "status": 1,
                          "errcode": 0,
                          "data": {
                            "hash": "$hashDuet",
                            "singerid": 3520,
                            "singername": "周杰伦",
                            "choricsinger": "周杰伦、Lara梁心颐",
                            "album_id": 958909
                          }
                        }
                    """.trimIndent()
                    url.contains("song_search_v2") -> """
                        {
                          "status": 1,
                          "errcode": 0,
                          "data": {
                            "lists": [
                              {
                                "FileHash": "$hashDuet",
                                "SongName": "珊瑚海",
                                "SingerName": "周杰伦、Lara梁心颐",
                                "AlbumName": "十一月的萧邦",
                                "AlbumID": "958909",
                                "Singers": [
                                  {"id": 3520, "name": "周杰伦"},
                                  {"id": 83769, "name": "Lara梁心颐"}
                                ]
                              }
                            ]
                          }
                        }
                    """.trimIndent()
                    url.contains("api/v3/singer/info") -> {
                        singerInfoCalls.incrementAndGet()
                        runBlocking { portraitGate.await() }
                        val id = req.url.queryParameter("singerid") ?: "3520"
                        val name = if (id == "3520") "周杰伦" else "Lara梁心颐"
                        """{"status": 1, "errcode": 0, "data": {"singerid": $id, "singername": "$name", "imgurl": "https://img.kugou.com/{size}/$id.jpg"}}"""
                    }
                    else -> """{"status": 0, "errcode": 1}"""
                }
            },
        ) { http, _ ->
            val provider = KugouCatalogProvider(http)
            val repo = MusicCatalogRepository(listOf(provider))
            val pickerVm = CatalogArtistPickerViewModel(repo)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                // 1) Embedded complete solo song -> 0ms synchronous navigation, zero HTTP calls
                val embeddedSolo = Song(
                    id = 20L, title = "晴天", artist = "周杰伦", album = "叶惠美", albumId = 975248L,
                    durationMs = 269_000L, path = null, dateAddedSec = 0L, track = 1,
                    source = MusicSource.KUGOU, remoteId = hashA,
                    catalogArtists = listOf(CatalogArtist(MusicSource.KUGOU, "3520", "周杰伦")),
                    catalogAlbum = CatalogAlbum(MusicSource.KUGOU, "975248", "叶惠美", "周杰伦"),
                    platformData = mapOf("hash" to hashA, "album_id" to "975248", "catalog_artists_complete" to "true"),
                )
                pickerVm.viewArtists(embeddedSolo, scope)
                assertFalse(pickerVm.state.value.loading)
                assertFalse(pickerVm.state.value.showPicker)
                assertEquals("3520", pickerVm.state.value.singleArtist?.id)
                assertEquals(0, singerInfoCalls.get())

                // 2) Uncached duet song -> still finds BOTH artists, opens picker IMMEDIATELY before portraits finish
                val uncachedDuet = Song(
                    id = 21L, title = "珊瑚海", artist = "周杰伦、Lara梁心颐", album = "十一月的萧邦", albumId = 958909L,
                    durationMs = 254_000L, path = null, dateAddedSec = 0L, track = 1,
                    source = MusicSource.KUGOU, remoteId = hashDuet,
                    platformData = mapOf("hash" to hashDuet, "album_id" to "958909"),
                )
                pickerVm.viewArtists(uncachedDuet, scope)
                // Wait briefly for song/info + song_search_v2 to complete while portraitGate is STILL locked!
                val deadline = System.currentTimeMillis() + 2_000L
                while ((!pickerVm.state.value.showPicker || pickerVm.state.value.artists.size < 2) &&
                    System.currentTimeMillis() < deadline
                ) {
                    Thread.sleep(10)
                }
                assertTrue("Multi-artist picker must open before portrait fetches finish", pickerVm.state.value.showPicker)
                assertEquals(listOf("3520", "83769"), pickerVm.state.value.artists.map(CatalogArtist::id))

                // Now unblock portraits and verify they patch cleanly into the open picker
                portraitGate.complete(Unit)
                val portraitDeadline = System.currentTimeMillis() + 2_000L
                while (pickerVm.state.value.artists.any { it.artworkUrl.isNullOrBlank() } &&
                    System.currentTimeMillis() < portraitDeadline
                ) {
                    Thread.sleep(10)
                }
                assertNotNull(pickerVm.state.value.artists[0].artworkUrl)
                assertNotNull(pickerVm.state.value.artists[1].artworkUrl)
            } finally {
                pickerVm.dismiss()
                scope.cancel()
            }
        }
    }
}
