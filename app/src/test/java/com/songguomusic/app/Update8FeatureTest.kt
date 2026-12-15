package com.songguomusic.app

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.HomeModule
import com.songguomusic.app.data.prefs.restoredHomeModuleLayout
import com.songguomusic.app.data.remote.NETEASE_PERSONAL_FM_PLAYLIST_KEY
import com.songguomusic.app.data.remote.catalog.KUGOU_PUBLIC_PLAYLIST_KEY
import com.songguomusic.app.data.remote.catalog.NETEASE_PUBLIC_PLAYLIST_KEY
import com.songguomusic.app.data.remote.catalog.parseKugouCatalogPlaylist
import com.songguomusic.app.data.remote.catalog.parseNeteasePlaylistSearch
import com.songguomusic.app.data.remote.parseNeteaseHeartbeatSongs
import com.songguomusic.app.data.remote.parseNeteasePersonalFmSongs
import com.songguomusic.app.data.remote.parseNeteaseRecommendedPlaylists
import com.songguomusic.app.player.PlayMode
import com.songguomusic.app.player.ShuffleQueueNavigator
import com.songguomusic.app.player.filterFreshPersonalFmSongs
import com.songguomusic.app.player.shouldAwaitPersonalFmAtTail
import com.songguomusic.app.player.shouldProactivelyExtendPersonalFm
import com.songguomusic.app.ui.screens.home.formatRecommendedPlayCount
import com.songguomusic.app.ui.screens.home.title
import com.songguomusic.app.update.CurrentVersionReleaseNotes
import com.songguomusic.app.update.ReleaseNotesBlock
import com.songguomusic.app.update.parseReleaseNotesBlocks
import com.songguomusic.app.update.shouldShowPostUpdateReleaseNotes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class Update8FeatureTest {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    @Test fun neteasePlaylistSearchParsesPageCursorAndMetadata() {
        val raw = json.parseToJsonElement(
            """
            {
              "code": 200,
              "result": {
                "playlistCount": 42,
                "playlists": [
                  {
                    "id": 2230318386,
                    "name": "周杰伦精选歌单",
                    "coverImgUrl": "http://p1.music.126.net/test.jpg",
                    "trackCount": 119,
                    "creator": { "nickname": "晴天小站" },
                    "description": "精选集"
                  }
                ]
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val page = parseNeteasePlaylistSearch(raw, offset = 0, limit = 20)
        assertEquals(1, page.items.size)
        assertEquals(1, page.nextOffset)
        assertEquals(42, page.total)
        val item = page.items.single()
        assertEquals(MusicSource.NETEASE, item.source)
        assertEquals("2230318386", item.id)
        assertEquals("周杰伦精选歌单", item.name)
        assertEquals("https://p1.music.126.net/test.jpg", item.artworkUrl)
        assertEquals(119, item.trackCount)
        assertEquals("晴天小站", item.creatorName)
        assertEquals("true", item.platformData[NETEASE_PUBLIC_PLAYLIST_KEY])
    }

    @Test fun kugouCatalogPlaylistReplacesSizePlaceholderAndHttps() {
        val raw = json.parseToJsonElement(
            """
            {
              "specialid": 6409645,
              "specialname": "周杰伦出道26周年",
              "nickname": "酷乐推荐",
              "songcount": 194,
              "imgurl": "http://imge.kugou.com/soft/collection/{size}/20261105/test.jpg",
              "intro": "青春记忆"
            }
            """.trimIndent(),
        ) as JsonObject
        val playlist = parseKugouCatalogPlaylist(raw)
        assertNotNull(playlist)
        requireNotNull(playlist)
        assertEquals(MusicSource.KUGOU, playlist.source)
        assertEquals("6409645", playlist.id)
        assertEquals("周杰伦出道26周年", playlist.name)
        assertEquals("酷乐推荐", playlist.creatorName)
        assertEquals(194, playlist.trackCount)
        assertEquals("https://imge.kugou.com/soft/collection/500/20261105/test.jpg", playlist.artworkUrl)
        assertEquals("true", playlist.platformData[KUGOU_PUBLIC_PLAYLIST_KEY])
    }

    @Test fun neteaseRecommendedPlaylistsParsesBothRecommendAndResultSchemas() {
        val recommendRaw = json.parseToJsonElement(
            """
            {
              "code": 200,
              "recommend": [
                {
                  "id": 1001,
                  "name": "午夜电台",
                  "picUrl": "http://p1.music.126.net/a.jpg",
                  "trackCount": 35,
                  "playcount": 982100,
                  "copywriter": "根据你的常听推荐",
                  "creator": { "nickname": "云音乐官方" }
                }
              ]
            }
            """.trimIndent(),
        ) as JsonObject
        val recList = parseNeteaseRecommendedPlaylists(recommendRaw)
        assertEquals(1, recList.size)
        assertEquals(1001L, recList[0].id)
        assertEquals("https://p1.music.126.net/a.jpg", recList[0].coverUrl)
        assertEquals(982100L, recList[0].playCount)
        assertEquals("根据你的常听推荐", recList[0].copywriter)

        val personalizedRaw = json.parseToJsonElement(
            """
            {
              "code": 200,
              "result": [
                {
                  "id": 2002,
                  "name": "予你情诗百首",
                  "picUrl": "https://p1.music.126.net/b.jpg",
                  "trackCount": 119,
                  "playCount": 67880448.0,
                  "copywriter": ""
                }
              ]
            }
            """.trimIndent(),
        ) as JsonObject
        val persList = parseNeteaseRecommendedPlaylists(personalizedRaw)
        assertEquals(1, persList.size)
        assertEquals(2002L, persList[0].id)
        assertEquals(67880448L, persList[0].playCount)
    }

    @Test fun neteaseFmAndHeartbeatParsersExtractValidSongs() {
        val fmRaw = json.parseToJsonElement(
            """
            {
              "code": 200,
              "data": [
                {
                  "id": 186016,
                  "name": "晴天",
                  "artists": [{ "id": 6452, "name": "周杰伦" }],
                  "album": { "id": 18905, "name": "叶惠美", "picUrl": "http://p1.music.126.net/qt.jpg" },
                  "duration": 269000,
                  "fee": 1
                }
              ]
            }
            """.trimIndent(),
        ) as JsonObject
        val fmSongs = parseNeteasePersonalFmSongs(fmRaw, json)
        assertEquals(1, fmSongs.size)
        assertEquals(186016L, fmSongs[0].id)
        assertEquals("晴天", fmSongs[0].title)

        val hbRaw = json.parseToJsonElement(
            """
            {
              "code": 200,
              "data": [
                {
                  "recommended": true,
                  "songInfo": {
                    "id": 186001,
                    "name": "七里香",
                    "ar": [{ "id": 6452, "name": "周杰伦" }],
                    "al": { "id": 18903, "name": "七里香", "picUrl": "https://p1.music.126.net/qlx.jpg" },
                    "dt": 299000,
                    "fee": 1
                  }
                }
              ]
            }
            """.trimIndent(),
        ) as JsonObject
        val hbSongs = parseNeteaseHeartbeatSongs(hbRaw, json)
        assertEquals(1, hbSongs.size)
        assertEquals(186001L, hbSongs[0].id)
        assertEquals("七里香", hbSongs[0].title)
    }

    @Test fun savedHomeLayoutMigratesNeteaseModesRightAfterRadar() {
        val legacySaved = listOf(
            HomeModule.NETEASE_DAILY.id,
            HomeModule.NETEASE_RADAR.id,
            HomeModule.WEEKLY_LISTENING.id,
            HomeModule.LISTENING_CURVE.id,
            HomeModule.IMMERSIVE.id,
            HomeModule.RECENT_PLAYBACK.id,
        )
        val migrated = restoredHomeModuleLayout(
            savedOrder = legacySaved,
            hidden = setOf(HomeModule.LISTENING_CURVE.id),
            legacyProviders = emptyList(),
        )
        val radarIdx = migrated.visible.indexOf(HomeModule.NETEASE_RADAR)
        val modesIdx = migrated.visible.indexOf(HomeModule.NETEASE_MODE_PAIR)
        assertTrue(radarIdx >= 0)
        assertEquals(radarIdx + 1, modesIdx)
    }

    @Test fun homeModuleTitlesAndPlayCountFormattingMatchDesign() {
        assertEquals("漫游与心动", HomeModule.NETEASE_MODE_PAIR.title())
        assertEquals("推荐歌单", HomeModule.RECENT_PLAYBACK.title())
        assertEquals("1.2亿播放", formatRecommendedPlayCount(120_000_000L))
        assertEquals("6788万播放", formatRecommendedPlayCount(67_880_448L))
        assertEquals("520次播放", formatRecommendedPlayCount(520L))
        assertEquals("", formatRecommendedPlayCount(0L))
    }

    private fun fmSong(id: Long) = Song(
        id = id,
        title = "Song $id",
        artist = "Artist $id",
        album = "Album $id",
        albumId = id,
        durationMs = 210_000L,
        path = "",
        dateAddedSec = 0L,
        track = 0,
        source = MusicSource.NETEASE,
        remoteId = id.toString(),
    )

    @Test fun personalFmProactiveAndTailTriggersWorkAcrossModes() {
        // Sequential list loop: 9 tracks (indices 0..8)
        assertFalse(shouldProactivelyExtendPersonalFm(NETEASE_PERSONAL_FM_PLAYLIST_KEY, NETEASE_PERSONAL_FM_PLAYLIST_KEY, 9, 3, PlayMode.LIST_LOOP, 0))
        assertTrue(shouldProactivelyExtendPersonalFm(NETEASE_PERSONAL_FM_PLAYLIST_KEY, NETEASE_PERSONAL_FM_PLAYLIST_KEY, 9, 4, PlayMode.LIST_LOOP, 0))
        assertTrue(shouldProactivelyExtendPersonalFm(NETEASE_PERSONAL_FM_PLAYLIST_KEY, NETEASE_PERSONAL_FM_PLAYLIST_KEY, 9, 8, PlayMode.LIST_LOOP, 0))
        assertFalse(shouldAwaitPersonalFmAtTail(NETEASE_PERSONAL_FM_PLAYLIST_KEY, NETEASE_PERSONAL_FM_PLAYLIST_KEY, 9, 7, PlayMode.LIST_LOOP, 0))
        assertTrue(shouldAwaitPersonalFmAtTail(NETEASE_PERSONAL_FM_PLAYLIST_KEY, NETEASE_PERSONAL_FM_PLAYLIST_KEY, 9, 8, PlayMode.LIST_LOOP, 0))
        // Non-FM playlists never trigger FM extension
        assertFalse(shouldProactivelyExtendPersonalFm("NETEASE:PLAYLIST:123", NETEASE_PERSONAL_FM_PLAYLIST_KEY, 9, 8, PlayMode.LIST_LOOP, 0))
        assertFalse(shouldAwaitPersonalFmAtTail("NETEASE:PLAYLIST:123", NETEASE_PERSONAL_FM_PLAYLIST_KEY, 9, 8, PlayMode.LIST_LOOP, 0))
        // Shuffle mode uses shuffle remaining count
        assertFalse(shouldProactivelyExtendPersonalFm(NETEASE_PERSONAL_FM_PLAYLIST_KEY, NETEASE_PERSONAL_FM_PLAYLIST_KEY, 9, 0, PlayMode.SHUFFLE, 5))
        assertTrue(shouldProactivelyExtendPersonalFm(NETEASE_PERSONAL_FM_PLAYLIST_KEY, NETEASE_PERSONAL_FM_PLAYLIST_KEY, 9, 0, PlayMode.SHUFFLE, 4))
        assertTrue(shouldAwaitPersonalFmAtTail(NETEASE_PERSONAL_FM_PLAYLIST_KEY, NETEASE_PERSONAL_FM_PLAYLIST_KEY, 9, 0, PlayMode.SHUFFLE, 0))
    }

    @Test fun shuffleNavigatorAppendRangePreservesReservedNextAndHistory() {
        val nav = ShuffleQueueNavigator(Random(42))
        nav.reset(queueSize = 9, currentIndex = 0)
        assertEquals(8, nav.remainingCount(9, 0))
        val reserved = nav.reserveNext(9, 0)
        assertNotNull(reserved)

        // Appending 9 more FM songs keeps the already-reserved crossfade/fusion track intact
        nav.appendRange(newSize = 18, currentIndex = 0)
        assertEquals(17, nav.remainingCount(18, 0))
        assertEquals(reserved, nav.reserveNext(18, 0))
        assertTrue(nav.commitReserved(18, 0, reserved!!))
        assertEquals(0, nav.previous(18, reserved))
    }

    @Test fun personalFmDeduplicationFiltersExistingAndHandlesCycling() {
        val existing = (1L..15L).map(::fmSong)
        val mixed = listOf(fmSong(2L), fmSong(16L), fmSong(17L), fmSong(16L))
        val fresh = filterFreshPersonalFmSongs(mixed, existing)
        assertEquals(listOf(16L, 17L), fresh.map(Song::id))

        // If every candidate already exists in a long session, skip only the recent 12-track window
        val cycled = filterFreshPersonalFmSongs(listOf(fmSong(1L), fmSong(14L), fmSong(2L)), existing)
        assertEquals(listOf(1L, 2L), cycled.map(Song::id))
    }

    @Test fun postUpdateReleaseNotesDialogShowsOncePerVersionAndParsesCleanly() {
        val code = CurrentVersionReleaseNotes.VERSION_CODE
        val notes = CurrentVersionReleaseNotes.MARKDOWN
        assertEquals(BuildConfig.VERSION_CODE, code)
        assertEquals(BuildConfig.VERSION_NAME, CurrentVersionReleaseNotes.VERSION_NAME)
        // Shows once on first launch after upgrade when statement was already acknowledged
        assertTrue(shouldShowPostUpdateReleaseNotes(true, 0, code, code, notes))
        assertTrue(shouldShowPostUpdateReleaseNotes(true, code - 1, code, code, notes))
        // Never shows again once marked seen for current version
        assertFalse(shouldShowPostUpdateReleaseNotes(true, code, code, code, notes))
        // Never shows while DataStore is still loading or before first-launch statement is acknowledged
        assertFalse(shouldShowPostUpdateReleaseNotes(null, 0, code, code, notes))
        assertFalse(shouldShowPostUpdateReleaseNotes(false, 0, code, code, notes))
        assertFalse(shouldShowPostUpdateReleaseNotes(true, null, code, code, notes))
        assertFalse(shouldShowPostUpdateReleaseNotes(true, 0, code, code, notes, dismissedInProcess = true))
        // Never shows stale notes if versionCode is bumped without updating notes
        assertFalse(shouldShowPostUpdateReleaseNotes(true, code, code + 1, code, notes))
        val blocks = parseReleaseNotesBlocks(notes)
        val headings = blocks.filterIsInstance<ReleaseNotesBlock.Heading>().map { it.text }
        assertTrue(headings.any { "实验性功能" in it })
        assertTrue(headings.any { "新功能" in it })
        assertTrue(headings.any { "问题修复" in it })
    }
}
