package com.songguomusic.app.ui.screens.playlist

import androidx.compose.ui.geometry.Rect
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.util.cleanNeteaseFavoriteCoverUrl
import com.songguomusic.app.util.hasSaveableCoverArtwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistCoverPreviewTest {

    @Test
    fun estimateHeroCoverSourceBoundsMatchesFrontPoseWidthAndCentersHorizontally() {
        assertNull(estimateHeroCoverSourceBounds(null))
        assertNull(estimateHeroCoverSourceBounds(Rect(0f, 0f, 0f, 300f)))

        val area = Rect(left = 0f, top = 200f, right = 1440f, bottom = 1000f)
        val source = estimateHeroCoverSourceBounds(area)
        assertNotNull(source)
        val rect = checkNotNull(source)
        assertEquals(1440f * 0.66f, rect.width, 0.5f)
        assertEquals(rect.width, rect.height, 0.5f)
        assertEquals(area.center.x, rect.center.x, 0.5f)
        assertTrue(rect.top >= area.top)
    }

    @Test
    fun verticalDragDismissFractionAndScaleStaySmoothAndBounded() {
        assertEquals(0f, computeCoverPreviewDismissFraction(0f, 400f), 1e-5f)
        assertEquals(0f, computeCoverPreviewDismissFraction(200f, 0f), 1e-5f)
        assertEquals(0.5f, computeCoverPreviewDismissFraction(200f, 400f), 1e-5f)
        assertEquals(0.5f, computeCoverPreviewDismissFraction(-200f, 400f), 1e-5f)
        assertEquals(1f, computeCoverPreviewDismissFraction(800f, 400f), 1e-5f)

        assertEquals(1f, coverPreviewDragScale(0f), 1e-5f)
        assertEquals(0.93f, coverPreviewDragScale(0.5f), 1e-5f)
        assertEquals(0.86f, coverPreviewDragScale(1f), 1e-5f)
        assertEquals(0.86f, coverPreviewDragScale(2f), 1e-5f)
    }

    @Test
    fun targetRectPreservesExactOriginalAspectRatioWithoutCropping() {
        // 1:1 square album cover on 1440x3168 portrait display -> full 1440x1440 width.
        val square = computeCoverPreviewTargetRect(
            viewportWidth = 1440f,
            viewportHeight = 3168f,
            aspectRatio = 1f,
            isLandscape = false,
            buttonReservePx = 360f,
            topInsetPx = 120f,
            bottomInsetPx = 100f,
        )
        assertEquals(1440f, square.width, 0.5f)
        assertEquals(1440f, square.height, 0.5f)
        assertEquals(0f, square.left, 0.5f)

        // 16:9 widescreen cover -> full 1440 width, 810 height (exact 16:9).
        val wide = computeCoverPreviewTargetRect(
            viewportWidth = 1440f,
            viewportHeight = 3168f,
            aspectRatio = 16f / 9f,
            isLandscape = false,
            buttonReservePx = 360f,
            topInsetPx = 120f,
            bottomInsetPx = 100f,
        )
        assertEquals(1440f, wide.width, 0.5f)
        assertEquals(810f, wide.height, 0.5f)

        // 3:4 tall cover -> exact 3:4 ratio fitting cleanly above button reserve.
        val tall = computeCoverPreviewTargetRect(
            viewportWidth = 1440f,
            viewportHeight = 3168f,
            aspectRatio = 0.75f,
            isLandscape = false,
            buttonReservePx = 360f,
            topInsetPx = 120f,
            bottomInsetPx = 100f,
        )
        assertEquals(1440f, tall.width, 0.5f)
        assertEquals(1920f, tall.height, 0.5f)
    }

    @Test
    fun neteaseFavoriteCoverPrefersCleanFirstTrackArtworkOverWhiteHeartComposite() {
        val whiteHeartUrl = "https://p1.music.126.net/heart_composite.jpg"
        val cleanTrackUrl = "https://p2.music.126.net/clean_original_album.jpg"

        assertEquals(
            cleanTrackUrl,
            cleanNeteaseFavoriteCoverUrl(favorite = true, fallbackCoverUrl = whiteHeartUrl, firstTrackArtworkUrl = cleanTrackUrl),
        )
        assertEquals(
            whiteHeartUrl,
            cleanNeteaseFavoriteCoverUrl(favorite = true, fallbackCoverUrl = whiteHeartUrl, firstTrackArtworkUrl = null),
        )
        assertEquals(
            whiteHeartUrl,
            cleanNeteaseFavoriteCoverUrl(favorite = false, fallbackCoverUrl = whiteHeartUrl, firstTrackArtworkUrl = cleanTrackUrl),
        )
    }

    @Test
    fun coverPreviewOverlayHostStartsCleanWithNoStaleBackdropOrInkOverride() {
        val host = CoverPreviewOverlayHost()
        assertNull(host.content)
        assertNull(host.backdrop)
        assertEquals(false, host.preferLightNoticeInk)
    }

    @Test
    fun coverSaveCategoriesIncludeDedicatedSongCoverFolder() {
        assertEquals("歌单封面", com.songguomusic.app.util.CoverSaveCategory.PLAYLIST.folderName)
        assertEquals("专辑封面", com.songguomusic.app.util.CoverSaveCategory.ALBUM.folderName)
        assertEquals("歌曲封面", com.songguomusic.app.util.CoverSaveCategory.SONG.folderName)
        assertEquals("歌曲", com.songguomusic.app.util.CoverSaveCategory.SONG.displayLabel)
    }

    @Test
    fun songSaveableCoverEligibilityHandlesRemoteAndLocalArtworkCleanly() {
        val base = Song(
            id = 1L,
            title = "橙月",
            artist = "方大同",
            album = "橙月",
            albumId = 0L,
            durationMs = 240_000L,
            path = null,
            dateAddedSec = 0L,
            track = 1,
            source = MusicSource.NETEASE,
            remoteId = "100",
            remoteArtworkUrl = null,
        )
        assertFalse(base.hasSaveableCoverArtwork())
        assertTrue(base.copy(remoteArtworkUrl = "https://p1.music.126.net/a.jpg").hasSaveableCoverArtwork())
        assertFalse(base.copy(source = MusicSource.LOCAL, albumId = 0L).hasSaveableCoverArtwork())
        assertTrue(base.copy(source = MusicSource.LOCAL, albumId = 42L).hasSaveableCoverArtwork())
    }
}
