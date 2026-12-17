package com.songguomusic.app

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.QqVkeyProfile
import com.songguomusic.app.data.remote.buildQqRs02PreviewPayload
import com.songguomusic.app.data.remote.buildQqVkeyPayload
import com.songguomusic.app.data.remote.catalog.QQ_PREVIEW_MID_KEY
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.parseQqRs02PreviewResponse
import com.songguomusic.app.data.remote.qqPlaybackCandidates
import com.songguomusic.app.ui.components.shouldShowOfficialTrackMenuItems
import com.songguomusic.app.ui.motion.PlayerCoverPresentation
import com.songguomusic.app.ui.motion.PlayerCoverSource
import com.songguomusic.app.ui.motion.PlayerCoverTarget
import com.songguomusic.app.ui.motion.PlayerCoverTransition
import com.songguomusic.app.ui.motion.PlayerSurfaceGestureOrigin
import com.songguomusic.app.ui.motion.PlayerSurfaceSession
import com.songguomusic.app.ui.motion.resolveMiniPlayerReturnCoverSource
import com.songguomusic.app.ui.motion.shouldHideMiniPlayerSharpArtwork
import com.songguomusic.app.ui.screens.playlist.computeTopBarRefreshPullPose
import com.songguomusic.app.ui.screens.playlist.playlistActivePlaybackRow
import com.songguomusic.app.ui.screens.playlist.resolveLivePlaylistTapTarget
import com.songguomusic.app.ui.screens.search.hasSearchRowMenu
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiSixPackRegressionTest {

    private fun testSong(
        id: Long,
        source: MusicSource = MusicSource.NETEASE,
        remoteId: String? = id.toString(),
        extra: Map<String, String> = emptyMap(),
    ) = Song(
        id = id,
        title = "Track $id",
        artist = "Artist $id",
        album = "Album $id",
        albumId = id,
        durationMs = 210_000L,
        path = null,
        dateAddedSec = 0L,
        track = 1,
        source = source,
        remoteId = remoteId,
        platformData = extra,
    )

    @Test
    fun item1_topBarRefreshPullPoseRespondsElasticallyAndHonorsReducedMotion() {
        val rest = computeTopBarRefreshPullPose(0f, refreshing = false, thresholdPop = 0f, spinDegrees = 0f, spatialMotionEnabled = true)
        assertEquals(1f, rest.buttonScaleX, 1e-4f)
        assertEquals(1f, rest.buttonScaleY, 1e-4f)
        assertEquals(0f, rest.buttonTranslationYDp, 1e-4f)
        assertEquals(0f, rest.iconRotationZ, 1e-4f)

        val pulled = computeTopBarRefreshPullPose(1.0f, refreshing = false, thresholdPop = 0.85f, spinDegrees = 0f, spatialMotionEnabled = true)
        assertTrue(pulled.buttonScaleX > 1.12f)
        assertTrue(pulled.buttonScaleY > pulled.buttonScaleX)
        assertTrue(pulled.buttonTranslationYDp > 3.5f)
        assertTrue(pulled.iconRotationZ >= 200f)
        assertTrue(pulled.iconScale > 1.15f)

        val reduced = computeTopBarRefreshPullPose(1.0f, refreshing = true, thresholdPop = 0.85f, spinDegrees = 90f, spatialMotionEnabled = false)
        assertEquals(1f, reduced.buttonScaleX, 1e-4f)
        assertEquals(1f, reduced.buttonScaleY, 1e-4f)
        assertEquals(0f, reduced.buttonTranslationYDp, 1e-4f)
        assertEquals(270f, reduced.iconRotationZ, 1e-4f)
        assertEquals(1f, reduced.iconScale, 1e-4f)
    }

    @Test
    fun item2_resolveLivePlaylistTapTargetSurvivesAsyncRefreshIndexShiftAndTransientEmptyList() {
        val s1 = testSong(1L)
        val s2 = testSong(2L)
        val s3 = testSong(3L)
        val snapshot = listOf(s1, s2, s3)

        // Background refresh inserted a new track at index 0, shifting s2 from index 1 -> 2.
        val refreshed = listOf(testSong(99L), s1, s2, s3)
        val shifted = resolveLivePlaylistTapTarget(refreshed, snapshot, requestedIndex = 1, expectedRowKey = s2.platformRowKey())
        assertNotNull(shifted)
        assertEquals(refreshed, shifted!!.first)
        assertEquals(2, shifted.second)

        // Latest list transiently cleared during account re-emission: falls back to snapshot cleanly.
        val fallback = resolveLivePlaylistTapTarget(emptyList(), snapshot, requestedIndex = 1, expectedRowKey = s2.platformRowKey())
        assertNotNull(fallback)
        assertEquals(snapshot, fallback!!.first)
        assertEquals(1, fallback.second)

        // Unknown row key returns null cleanly.
        assertNull(resolveLivePlaylistTapTarget(refreshed, snapshot, requestedIndex = 1, expectedRowKey = "MISSING"))
    }

    @Test
    fun item3_returnTargetsMiniPlayerAndNeverHidesMiniArtworkDuringSongRowLaunch() {
        val rootSize = Size(1080f, 2400f)
        val miniBounds = Rect(48f, 2100f, 192f, 2244f)
        val songBounds = Rect(48f, 700f, 210f, 862f)
        val uriA = "https://img.example.invalid/a.jpg"
        val uriB = "https://img.example.invalid/b.jpg"

        val miniPrev = PlayerCoverSource("playlist-1", uriA, miniBounds, rootSize, prepared = true, originToken = null, artworkCornerDp = 9f)
        val resolved = resolveMiniPlayerReturnCoverSource(
            owner = "playlist-1",
            uri = uriB,
            ownerMiniSource = miniPrev,
            liveMiniSource = null,
            pixelsPrepared = true,
        )
        assertNotNull(resolved)
        assertEquals(uriB, resolved!!.uri)
        assertNull(resolved.originToken)
        assertEquals(miniBounds, resolved.boundsInRoot)

        // Song-row launch (originToken != null) must NOT hide MiniPlayer's sharp artwork.
        val songTransition = PlayerCoverTransition(
            PlayerCoverSource("playlist-1", uriB, songBounds, rootSize, prepared = true, originToken = Any()),
        )
        val songPresentation = PlayerCoverPresentation(
            transition = songTransition,
            uri = uriB,
            pixels = null,
            active = mutableStateOf(true),
            progress = { 0.5f },
            hostOrigin = Offset.Zero,
        )
        assertFalse(shouldHideMiniPlayerSharpArtwork(songPresentation, uriB))

        // MiniPlayer return (originToken == null) MUST hide MiniPlayer's sharp artwork while cover lands.
        val miniTransition = PlayerCoverTransition(resolved)
        val miniPresentation = PlayerCoverPresentation(
            transition = miniTransition,
            uri = uriB,
            pixels = null,
            active = mutableStateOf(true),
            progress = { 0.5f },
            hostOrigin = Offset.Zero,
        )
        assertTrue(shouldHideMiniPlayerSharpArtwork(miniPresentation, uriB))

        // Retargeting is allowed once opening reaches >= 0.90f even before stableProgress settles to 1f.
        val session = PlayerSurfaceSession(songBounds, songTransition)
        val token = session.beginSettle(1f)
        session.frame(token, 0.80f, 2f)
        assertFalse(session.retarget(miniBounds, miniTransition))
        session.frame(token, 0.93f, 0.5f)
        assertTrue(session.retarget(miniBounds, miniTransition))
        assertNull(session.cover?.source?.originToken)

        // Never retarget mid-gesture.
        session.beginDrag(PlayerSurfaceGestureOrigin.FULL)
        assertFalse(session.retarget(songBounds, songTransition))

        // Sessions opened with cover == null still record latestCoverTarget so returning to MiniPlayer uses true shared cover.
        val coldSession = PlayerSurfaceSession(miniBounds, cover = null)
        val fullTarget = PlayerCoverTarget(
            bounds = Rect(0f, 300f, 1080f, 1380f),
            container = Rect(0f, 300f, 1080f, 1380f),
            hostSize = rootSize,
            topExtensionBounds = Rect(0f, 0f, 1080f, 300f),
            bottomExtensionBounds = Rect(0f, 1380f, 1080f, 2400f),
        )
        coldSession.reportLatestCoverTarget(uriB, artworkVisible = true, measured = fullTarget)
        assertEquals(uriB to fullTarget, coldSession.latestCoverTarget)
        val coldToken = coldSession.beginSettle(1f)
        coldSession.finish(coldToken, 1f) {}
        val seededReturn = PlayerCoverTransition(resolved).apply { reportTarget(uriB, true, fullTarget, 1f) }
        assertNotNull(seededReturn.surfaceSourceInRoot)
        assertTrue(coldSession.retarget(miniBounds, seededReturn))
        assertNull(coldSession.cover?.source?.originToken)
    }

    @Test
    fun item4_qqSongsOmitOfficialLinkMenuItemsEverywhereWhilePreservingOtherActions() {
        val qqSong = testSong(
            id = 277675918L,
            source = MusicSource.QQ,
            remoteId = "001vv9TV36dP6I",
            extra = mapOf("songmid" to "001vv9TV36dP6I"),
        )
        assertFalse(shouldShowOfficialTrackMenuItems(qqSong))

        // QQ rows retain their more menu for comments / catalog links / add-to-playlist even without official link items.
        val bareQq = qqSong.copy(id = 0L, remoteId = null, platformData = emptyMap(), catalogArtists = emptyList(), catalogAlbum = null)
        assertTrue(bareQq.hasSearchRowMenu(canAddToPlaylist = false))
        assertTrue(bareQq.hasSearchRowMenu(canAddToPlaylist = true))
        assertTrue(qqSong.hasSearchRowMenu(canAddToPlaylist = false))
        val withArtist = bareQq.copy(catalogArtists = listOf(CatalogArtist(MusicSource.QQ, "000Q4W691sMvLG", "苏打绿")))
        assertTrue(withArtist.hasSearchRowMenu(canAddToPlaylist = false))
        val withAlbum = bareQq.copy(catalogAlbum = CatalogAlbum(MusicSource.QQ, "0032gz5G25bI1J", "小宇宙"))
        assertTrue(withAlbum.hasSearchRowMenu(canAddToPlaylist = false))

        // Local/unidentified non-comment tracks do not gain spurious menu items.
        val localSong = testSong(1L, MusicSource.LOCAL, null)
        assertFalse(localSong.hasSearchRowMenu(canAddToPlaylist = false))
        assertFalse(shouldShowOfficialTrackMenuItems(localSong))

        // officialTrackUrl() stays intact for QQ links, while menu visibility stays hidden across all sources.
        val neteaseSong = testSong(186016L, MusicSource.NETEASE, "186016")
        assertFalse(shouldShowOfficialTrackMenuItems(neteaseSong))
    }

    @Test
    fun item5_playlistActivePlaybackRowOnlyHighlightsWhenThisPlaylistOwnsTheQueue() {
        assertEquals(3, playlistActivePlaybackRow(key = "NETEASE:100", origin = "NETEASE:100", row = 3))
        assertEquals(-1, playlistActivePlaybackRow(key = "NETEASE:100", origin = "NETEASE:200", row = 3))
        assertEquals(-1, playlistActivePlaybackRow(key = "NETEASE:100", origin = null, row = 3))
        assertEquals(-1, playlistActivePlaybackRow(key = "NETEASE:100", origin = "NETEASE:100", row = -1))
    }

    @Test
    fun item6_qqAnonymousVkeyUsesLoginFlag1AndParsesOfficialRs02PreviewFallback() {
        val songMid = "001vv9TV36dP6I"
        val mediaMid = "002rOm9n3Uc5u3"
        val previewMid = "063aR80m2vfm2J"

        // 6A: Anonymous DESKTOP_CGI_GET_VKEY must send loginflag=1 so free tracks return playable purl.
        val anonPayload = buildQqVkeyPayload(
            profile = QqVkeyProfile.DESKTOP_CGI_GET_VKEY,
            songMid = songMid,
            mediaMid = mediaMid,
            effectiveSongType = 0,
            candidates = qqPlaybackCandidates(PlaybackQuality.STANDARD),
            uin = "0",
            musicKey = null,
            tmeLoginType = "2",
            guid = "1234567890",
        )
        assertEquals(
            "1",
            (anonPayload["req_0"]!!.jsonObject["param"]!!.jsonObject["loginflag"] as JsonPrimitive).content,
        )

        // 6B: parseQqCatalogSong extracts vs[0] as qq_preview_mid and RS02 preview fallback resolves as isTrial=true.
        val parsed = requireNotNull(
            parseQqCatalogSong(
                Json.parseToJsonElement(
                    """{
                        "mid":"$songMid",
                        "id":277675918,
                        "name":"小情歌",
                        "interval":273,
                        "file":{"media_mid":"$mediaMid"},
                        "vs":["$previewMid","",""],
                        "pay":{"pay_month":1,"pay_play":0}
                    }""",
                ).jsonObject,
            ),
        )
        assertEquals(previewMid, parsed.platformData[QQ_PREVIEW_MID_KEY])

        val rs02Payload = buildQqRs02PreviewPayload(
            songMid = songMid,
            previewMid = previewMid,
            songType = 0,
            uin = "0",
            musicKey = null,
            tmeLoginType = "2",
            guid = "1234567890",
        )
        val filename = (rs02Payload["req_0"]!!.jsonObject["param"]!!.jsonObject["filename"]!!.jsonArray.first() as JsonPrimitive).content
        assertEquals("RS02$previewMid.mp3", filename)

        val rs02Response = buildJsonObject {
            put("code", 0)
            put("req_0", buildJsonObject {
                put("code", 0)
                put("data", buildJsonObject {
                    put("retcode", 0)
                    put("sip", JsonArray(listOf(JsonPrimitive("https://audio.example.invalid/"))))
                    put("midurlinfo", JsonArray(listOf(buildJsonObject {
                        put("songmid", songMid)
                        put("filename", "RS02$previewMid.mp3")
                        put("result", 0)
                        put("purl", "RS02$previewMid.mp3?vkey=trial123")
                    })))
                })
            })
        }
        val previewResolution = parseQqRs02PreviewResponse(parsed, PlaybackQuality.HIGH, previewMid, rs02Response)
        assertNotNull(previewResolution)
        val previewSong = requireNotNull(previewResolution!!.song)
        assertTrue(previewSong.isTrial)
        assertFalse(previewResolution.vipRequired)
        assertEquals("https://audio.example.invalid/RS02$previewMid.mp3?vkey=trial123", previewSong.remoteStreamUrl)
        assertTrue(previewResolution.message.orEmpty().contains("试听"))

        // Rejected or mismatched RS02 rows must return null cleanly.
        val deniedRs02 = buildJsonObject {
            put("code", 0)
            put("req_0", buildJsonObject {
                put("code", 0)
                put("data", buildJsonObject {
                    put("retcode", 0)
                    put("sip", JsonArray(listOf(JsonPrimitive("https://audio.example.invalid/"))))
                    put("midurlinfo", JsonArray(listOf(buildJsonObject {
                        put("songmid", songMid)
                        put("filename", "RS02$previewMid.mp3")
                        put("result", 104003)
                        put("purl", "")
                    })))
                })
            })
        }
        assertNull(parseQqRs02PreviewResponse(parsed, PlaybackQuality.HIGH, previewMid, deniedRs02))
    }
}
