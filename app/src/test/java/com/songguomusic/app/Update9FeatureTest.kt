package com.songguomusic.app

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.BodianDiscoveryMode
import com.songguomusic.app.data.remote.DEFAULT_KUGOU_BRUSH_SCENES
import com.songguomusic.app.data.remote.DEFAULT_QQ_BRUSH_OPTIONS
import com.songguomusic.app.data.remote.KugouBrushMode
import com.songguomusic.app.data.remote.KugouBrushSelection
import com.songguomusic.app.data.remote.QqBrushCategory
import com.songguomusic.app.data.remote.parseBodianDiscoverySongs
import com.songguomusic.app.data.remote.parseKugouDiscoverySongs
import com.songguomusic.app.data.remote.parseKugouRecommendedPlaylists
import com.songguomusic.app.data.remote.parseKugouSceneConfig
import com.songguomusic.app.data.remote.parseQqRadioTracks
import com.songguomusic.app.data.remote.parseQqRecommendedPlaylistTracks
import com.songguomusic.app.data.remote.parseQqRecommendedPlaylists
import com.songguomusic.app.player.PlayMode
import com.songguomusic.app.player.buildAuthenticRawLyric
import com.songguomusic.app.player.buildLyricInfoJson
import com.songguomusic.app.player.buildPlainLrc
import com.songguomusic.app.player.findActiveLyricLineText
import com.songguomusic.app.player.hasAnyTranslation
import com.songguomusic.app.player.hasPushableTranslation
import com.songguomusic.app.player.nextLyricBoundaryDelayMs
import com.songguomusic.app.player.playModeToVivoLoopMode
import com.songguomusic.app.player.vivoLoopModeToPlayMode
import com.songguomusic.app.ui.screens.home.HomeContentPart
import com.songguomusic.app.ui.screens.home.HomeContentReadiness
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Update9FeatureTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun homeReadinessNoLongerRequiresRecentPart() {
        val readiness = HomeContentReadiness(
            loaded = setOf(
                HomeContentPart.SESSION,
                HomeContentPart.ORDER,
                HomeContentPart.NETEASE,
                HomeContentPart.NETEASE_RADAR,
                HomeContentPart.QQ,
                HomeContentPart.KUGOU,
                HomeContentPart.QISHUI,
                HomeContentPart.BODIAN,
            ),
            legacyRecentLookup = true,
            localHistoryLoaded = false,
        )
        assertTrue(readiness.readyFor("builtin:LOCAL"))
        assertTrue(readiness.readyFor("builtin:NETEASE"))
        assertTrue(readiness.readyFor("builtin:KUGOU"))
        assertTrue(readiness.readyFor("builtin:QQ"))
        assertTrue(readiness.readyFor("builtin:BODIAN"))
    }

    @Test
    fun parsesKugouRecommendedPlaylistsScenesAndDiscoverySongs() {
        val playlistsRoot = json.parseToJsonElement(
            """
            {
              "status": 1,
              "data": {
                "special_list": [
                  {
                    "specialid": 481234,
                    "specialname": "深夜微醺华语精选",
                    "imgurl": "http://imge.kugou.com/soft/collection/{size}/20261216.jpg",
                    "playcount": 1250000,
                    "songcount": 42,
                    "nickname": "酷狗达人",
                    "tag": "氛围"
                  }
                ]
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val playlists = parseKugouRecommendedPlaylists(playlistsRoot)
        assertEquals(1, playlists.size)
        assertEquals(481234L, playlists[0].id)
        assertEquals("深夜微醺华语精选", playlists[0].name)
        assertEquals("https://imge.kugou.com/soft/collection/400/20261216.jpg", playlists[0].coverUrl)
        assertEquals(1250000L, playlists[0].playCount)
        assertEquals(42, playlists[0].trackCount)

        val sceneRoot = json.parseToJsonElement(
            """
            {
              "data": {
                "scenes": [
                  { "scene_id": "10", "scene_name": "动感运动", "tagid": 8899 }
                ]
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val scenes = parseKugouSceneConfig(sceneRoot)
        assertEquals(1, scenes.size)
        assertEquals("动感运动", scenes[0].name)
        assertEquals(8899L, scenes[0].tagId)
        assertEquals(19, DEFAULT_KUGOU_BRUSH_SCENES.size)

        val songsRoot = json.parseToJsonElement(
            """
            {
              "data": {
                "song_list": [
                  {
                    "hash": "ABCDEF0123456789ABCDEF0123456789",
                    "songname": "晴天",
                    "author_name": "周杰伦",
                    "album_name": "叶惠美",
                    "album_id": "9981",
                    "timelength": 269000,
                    "sizable_cover": "http://imge.kugou.com/stdmusic/{size}/cover.jpg"
                  }
                ]
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val songs = parseKugouDiscoverySongs(songsRoot)
        assertEquals(1, songs.size)
        assertEquals(MusicSource.KUGOU, songs[0].source)
        assertEquals("晴天", songs[0].title)
        assertEquals("周杰伦", songs[0].artist)
        assertEquals("https://imge.kugou.com/stdmusic/500/cover.jpg", songs[0].remoteArtworkUrl)

        val modeSelection = KugouBrushSelection(modeId = KugouBrushMode.FRESH.id)
        assertEquals("尝鲜模式", modeSelection.displayLabel)
        assertEquals("KUGOU:BRUSH:mode:fresh", modeSelection.playlistKey)
        val sceneSelection = KugouBrushSelection(sceneId = "workout", sceneName = "动感运动")
        assertEquals("动感运动", sceneSelection.displayLabel)
        assertEquals("KUGOU:BRUSH:scene:workout", sceneSelection.playlistKey)
    }

    @Test
    fun parsesQqRecommendedPlaylistsAndRadioTracks() {
        val recRoot = json.parseToJsonElement(
            """
            {
              "recomPlaylist": {
                "data": {
                  "v_hot": [
                    {
                      "content_id": 77112233,
                      "title": "欧美精选流行",
                      "cover": "http://qpic.y.qq.com/music_cover/abc/300",
                      "listen_num": 5400000,
                      "username": "官方编辑"
                    }
                  ]
                }
              },
              "playlist": {
                "data": {
                  "v_playlist": [
                    {
                      "tid": 77112233,
                      "title": "重复项应去重",
                      "cover_url_medium": "https://qpic.y.qq.com/music_cover/dup/300",
                      "access_num": 100
                    },
                    {
                      "tid": 88223344,
                      "title": "华语深夜歌单",
                      "cover_url_medium": "https://qpic.y.qq.com/music_cover/def/300",
                      "access_num": 980000,
                      "creator_info": { "nick": "夜猫子" }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val playlists = parseQqRecommendedPlaylists(recRoot)
        assertEquals(2, playlists.size)
        assertEquals(77112233L, playlists[0].id)
        assertEquals("https://qpic.y.qq.com/music_cover/abc/300", playlists[0].coverUrl)
        assertEquals(88223344L, playlists[1].id)
        assertEquals("夜猫子", playlists[1].creatorName)

        assertTrue(DEFAULT_QQ_BRUSH_OPTIONS.any { it.category == QqBrushCategory.MODE && it.label == "探索模式" })
        assertTrue(DEFAULT_QQ_BRUSH_OPTIONS.any { it.category == QqBrushCategory.STYLE && it.label == "动感DJ" })
        assertTrue(DEFAULT_QQ_BRUSH_OPTIONS.any { it.category == QqBrushCategory.SCENE && it.label == "暴汗时刻" })
        assertTrue(DEFAULT_QQ_BRUSH_OPTIONS.all { it.radioId > 0 })

        val radioRoot = json.parseToJsonElement(
            """
            {
              "songlist": {
                "data": {
                  "track_list": [
                    {
                      "id": 102030,
                      "mid": "001AbCdEfGhIjK",
                      "name": "First Love",
                      "interval": 258,
                      "singer": [{ "id": 12, "mid": "002SingerMid00", "name": "宇多田光" }],
                      "album": { "id": 34, "mid": "003AlbumMid000", "name": "First Love" },
                      "file": { "media_mid": "001AbCdEfGhIjK" }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val tracks = parseQqRadioTracks(radioRoot)
        assertEquals(1, tracks.size)
        assertEquals(MusicSource.QQ, tracks[0].source)
        assertEquals("First Love", tracks[0].title)
    }

    @Test
    fun bodianModesAndDiscoveryParserWork() {
        assertEquals(4, BodianDiscoveryMode.entries.size)
        for (mode in BodianDiscoveryMode.entries) {
            assertEquals(mode, BodianDiscoveryMode.fromPlaylistKey(mode.playlistKey))
        }
        val payload = json.parseToJsonElement(
            """
            {
              "musicList": [
                {
                  "id": 55667788,
                  "songName": "夜曲",
                  "artist": "周杰伦",
                  "album": "十一月的萧邦",
                  "duration": 226,
                  "pic": "https://img4.kuwo.cn/star/albumcover/500/night.jpg"
                }
              ]
            }
            """.trimIndent(),
        ) as JsonObject
        val songs = parseBodianDiscoverySongs(payload)
        assertEquals(1, songs.size)
        assertEquals(MusicSource.BODIAN, songs[0].source)
        assertEquals("夜曲", songs[0].title)
    }

    @Test
    fun colorOsAndStandardLyricInfoBuildersRespectAuthenticityAndOffset() {
        val doc = LyricDocument(
            lines = listOf(
                LyricLine(
                    timeMs = 12_500L,
                    text = "Hello world",
                    translation = "你好世界",
                    romanization = "he lo wo rld",
                    words = listOf(
                        LyricWord("Hello ", 12_500L, 600L, 0, 6),
                        LyricWord("world", 13_100L, 900L, 6, 11),
                    ),
                ),
                LyricLine(
                    timeMs = 18_000L,
                    text = "Estimated line",
                    words = listOf(LyricWord("Estimated line", 18_000L, 2000L, 0, 14)),
                    wordTimingsEstimated = true,
                ),
            ),
        )

        assertTrue(hasAnyTranslation(doc))
        assertTrue(hasPushableTranslation(doc, includeTranslation = true))
        assertFalse(hasPushableTranslation(doc, includeTranslation = false))

        // Authentic rawLyric includes word tags for line 0 (NATIVE_WORD) + trailing end tag,
        // and plain text (NO fabricated word tags) for line 1 (ESTIMATED).
        val rawColorOs = buildAuthenticRawLyric(doc.lines, offsetMs = 500L, includeTrailingEndTag = true)
        assertTrue(rawColorOs.contains("[00:12.000]<00:12.000>Hello <00:12.600>world<00:13.500>"))
        assertTrue(rawColorOs.contains("[00:17.500]Estimated line"))
        assertFalse(rawColorOs.contains("<00:17.500>"))

        val colorOsJson = buildLyricInfoJson(
            songName = "Song Title",
            artist = "Singer",
            songId = "12345",
            document = doc,
            includeTranslation = true,
            includeRoma = true,
            offsetMs = 500L,
            colorOsMode = true,
            album = "My Album",
            trackKey = "NETEASE:12345",
            sessionGeneration = 7L,
        )
        assertNotNull(colorOsJson)
        val parsed = json.parseToJsonElement(colorOsJson!!) as JsonObject
        assertEquals("Song Title", parsed["songName"]?.jsonPrimitive?.contentOrNull)
        assertEquals(0, parsed["lyricType"]?.jsonPrimitive?.intOrNull)
        assertEquals(false, parsed["noLyric"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("com.songguomusic.app", parsed["provider"]?.jsonPrimitive?.contentOrNull)
        assertEquals("[00:12.000]你好世界", parsed["translationLyric"]?.jsonPrimitive?.contentOrNull)
        assertEquals("[00:12.000]你好世界", parsed["translation"]?.jsonPrimitive?.contentOrNull)
        assertEquals("[00:12.000]he lo wo rld", parsed["roma"]?.jsonPrimitive?.contentOrNull)

        // Standard / HyperOS mode omits ColorOS-only fields
        val stdJson = buildLyricInfoJson(
            songName = "Song Title",
            artist = "Singer",
            songId = "12345",
            document = doc,
            includeTranslation = false,
            includeRoma = false,
            colorOsMode = false,
        )
        val parsedStd = json.parseToJsonElement(stdJson!!) as JsonObject
        assertNull(parsedStd["lyricType"])
        assertNull(parsedStd["translation"])
        assertTrue(parsedStd["rawLyric"]!!.jsonPrimitive.content.contains("<00:12.500>Hello "))

        // Line boundary lookup & exact next wakeup calculation
        assertEquals("", findActiveLyricLineText(doc, positionMs = 5_000L))
        assertEquals("Hello world", findActiveLyricLineText(doc, positionMs = 13_000L))
        assertEquals("Estimated line", findActiveLyricLineText(doc, positionMs = 19_000L))
        assertEquals(5_000L, nextLyricBoundaryDelayMs(doc, positionMs = 13_000L, playbackSpeed = 1f))
        assertEquals(2_500L, nextLyricBoundaryDelayMs(doc, positionMs = 13_000L, playbackSpeed = 2f))
        assertNull(nextLyricBoundaryDelayMs(doc, positionMs = 19_000L))

        // Plain LRC
        val plain = buildPlainLrc(doc.lines)
        assertTrue(plain.contains("[00:12.500]Hello world"))
        assertTrue(plain.contains("[00:18.000]Estimated line"))

        // vivo OriginOS loop mode mapping
        for (mode in PlayMode.entries) {
            assertEquals(mode, vivoLoopModeToPlayMode(playModeToVivoLoopMode(mode).toInt()))
        }
    }

    @Test
    fun emilySongRuntimeChecksVisualMixProgressNotBareTruthiness() {
        val runtimeFile = listOf(
            File("app/src/main/assets/emily/song-runtime.js"),
            File("src/main/assets/emily/song-runtime.js"),
        ).firstOrNull(File::exists)
        assertNotNull("song-runtime.js should exist", runtimeFile)
        val text = runtimeFile!!.readText()
        assertTrue(text.contains("value.visualMix.progress>0"))
        assertTrue(text.contains("recoverBeatAndStageIfNeeded"))
        assertTrue(text.contains("pendingStageEnable"))
    }

    @Test
    fun parsesQqRecommendedPlaylistTracksFromMusicuAndCgi() {
        val musicuRoot = json.parseToJsonElement(
            """
            {
              "req_0": {
                "data": {
                  "songlist": [
                    {
                      "id": 9001,
                      "mid": "001QqTrackMid",
                      "name": "星河收藏",
                      "interval": 212,
                      "singer": [{ "id": 1, "mid": "001Singer", "name": "Koi" }],
                      "album": { "id": 2, "mid": "001Album", "name": "星河" }
                    }
                  ]
                }
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val musicuSongs = parseQqRecommendedPlaylistTracks(musicuRoot)
        assertEquals(1, musicuSongs.size)
        assertEquals("星河收藏", musicuSongs[0].title)
        assertEquals("Koi", musicuSongs[0].artist)

        val cgiRoot = json.parseToJsonElement(
            """
            {
              "cdlist": [
                {
                  "songlist": [
                    {
                      "songid": 9002,
                      "songmid": "002QqTrackMid",
                      "songname": "旧时光",
                      "interval": 195,
                      "singer": [{ "id": 3, "mid": "003Singer", "name": "复古歌手" }],
                      "albummid": "003Album",
                      "albumname": "MP3回忆"
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        ) as JsonObject
        val cgiSongs = parseQqRecommendedPlaylistTracks(cgiRoot)
        assertEquals(1, cgiSongs.size)
        assertEquals("旧时光", cgiSongs[0].title)
        assertEquals("复古歌手", cgiSongs[0].artist)
    }
}
