package com.songguomusic.app.player.fusion

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.remote.PRIVATE_PLAYBACK_MARKER
import com.songguomusic.app.data.remote.QishuiSongProvider
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseAudioTest {
    private val playable = Song(
        id = 17, title = "", artist = "", album = "", albumId = 1,
        durationMs = 180_000, path = null, dateAddedSec = 0, track = 1,
        source = MusicSource.NETEASE, remoteStreamUrl = "https://m7.music.126.net/track.flac",
    ).withPlaybackQuality(PlaybackQuality.LOSSLESS, PlaybackQuality.LOSSLESS)

    @Test fun requireResolvedAuthorizedDirectStream() {
        assertEquals(playable.remoteStreamUrl, fusionStreamUrl(playable)?.toString())
        assertNull(fusionStreamUrl(playable.copy(source = MusicSource.QQ)))
        assertNull(fusionStreamUrl(playable.copy(isTrial = true)))
        assertNull(fusionStreamUrl(playable.copy(remoteStreamUrl = null)))
        assertNull(fusionStreamUrl(playable.copy(platformData = emptyMap())))
        assertNull(fusionStreamUrl(playable.copy(
            platformData = playable.platformData + (PRIVATE_PLAYBACK_MARKER to "1"),
        )))
        assertEquals(
            playable.remoteStreamUrl,
            fusionStreamUrl(
                playable.copy(platformData = playable.platformData + (PRIVATE_PLAYBACK_MARKER to "1")),
                allowPrivatePlayback = true,
            )?.toString(),
        )
        // Kugou legacy and Bodian signed http:// CDNs are allowed while Netease http:// stays rejected.
        assertEquals(
            "http://fs.ios.kugou.com/abc1234567890.mp3?key=1",
            fusionStreamUrl(playable.copy(
                source = MusicSource.KUGOU,
                remoteId = "abc1234567890",
                remoteStreamUrl = "http://fs.ios.kugou.com/abc1234567890.mp3?key=1",
            ))?.toString(),
        )
        assertEquals(
            "http://sycdn.kuwo.cn/track.mp3?t=1",
            fusionStreamUrl(playable.copy(
                source = MusicSource.BODIAN,
                remoteId = "4001",
                remoteStreamUrl = "http://sycdn.kuwo.cn/track.mp3?t=1",
            ))?.toString(),
        )
        assertEquals(
            mapOf("User-Agent" to "fixture", "Referer" to "https://www.bilibili.com/"),
            allowedAnalysisHeaders(mapOf(
                "User-Agent" to "fixture",
                "Referer" to "https://www.bilibili.com/",
                "Cookie" to "secret=1",
                "Authorization" to "Bearer x",
            )),
        )
        for (header in listOf("Cookie", "authorization", "Proxy-Authorization", "Host", "X-Token", "Range", "If-Range")) {
            assertNull(fusionStreamUrl(playable.copy(remoteHeaders = mapOf(header to ""))))
        }
        assertNull(fusionStreamUrl(playable.copy(durationMs = 0)))
        assertNull(fusionStreamUrl(playable.copy(remoteStreamUrl = "http://m7.music.126.net/track.flac")))
        assertNull(fusionStreamUrl(playable.copy(externalPlaybackUri = "https://example.invalid")))
        assertNull(fusionStreamUrl(playable.copy(remoteStreamUrl = "https://m7.music.126.net/playlist.m3u8")))
    }

    @Test fun fullDirectStreamsForEachBuiltinButNoPreviewsOrExternalPlayback() {
        for ((source, id) in mapOf(
            MusicSource.NETEASE to "17", MusicSource.QQ to "001SongMid",
            MusicSource.KUGOU to "fileHash", MusicSource.BODIAN to "4001", MusicSource.QISHUI to "5001",
        )) {
            val song = playable.copy(
                source = source, remoteId = id, remoteStreamUrl = "https://audio.invalid/file.m4a?rendition=1",
                remoteHeaders = mapOf("User-Agent" to "fixture"),
            )
            assertEquals(song.remoteStreamUrl, fusionStreamUrl(song)?.toString())
            assertNull(fusionStreamUrl(song.copy(isTrial = true)))
            assertNull(fusionStreamUrl(song.copy(platformData = emptyMap())))
            assertNull(fusionStreamUrl(song.copy(externalPlaybackUri = "https://external.invalid")))
        }
        for (source in listOf(MusicSource.SPOTIFY, MusicSource.LOCAL)) {
            assertNull(fusionStreamUrl(playable.copy(source = source, remoteId = "17")))
        }
        assertNull(fusionStreamUrl(playable.copy(
            source = MusicSource.QISHUI, remoteId = "5001",
            platformData = playable.platformData + (QishuiSongProvider.QISHUI_FULL_DURATION_MS_KEY to "180000"),
        )))
    }

    @Test fun pluginAllowsPublicMediaHeadersAndRejectsManifestsAndSecrets() {
        val plugin = playable.copy(
            source = MusicSource.PLUGIN, pluginId = "fixture", remoteId = "song",
            platformData = mapOf("pluginStreamType" to "m4a"),
            remoteHeaders = mapOf("user-agent" to "fixture", "Referer" to "https://site.invalid/"),
            remoteStreamUrl = "https://audio.invalid/play?rendition=12",
        )
        assertNotNull(fusionStreamUrl(plugin))
        assertNull(fusionStreamUrl(plugin.copy(pluginId = "")))
        assertNull(fusionStreamUrl(plugin.copy(remoteId = null)))
        assertNull(fusionStreamUrl(plugin.copy(isTrial = true)))
        for (kind in listOf("HLS", "dash", "m3u8", "application/dash+xml", "audio/x-mpegURL; charset=utf-8")) {
            assertNull(fusionStreamUrl(plugin.copy(platformData = mapOf("pluginStreamType" to kind))))
        }
        assertNull(fusionStreamUrl(plugin.copy(remoteStreamUrl = "https://audio.invalid/live.ism/Manifest")))
        assertNull(fusionStreamUrl(plugin.copy(remoteStreamUrl = "https://name@audio.invalid/play")))
        for ((key, value) in listOf(
            "Cookie" to "fixture", "Referer" to "https://site.invalid/?s=fixture",
            "User-Agent" to "duplicate", "Accept" to "audio/*\n",
        )) {
            assertNull(fusionStreamUrl(plugin.copy(remoteHeaders = plugin.remoteHeaders + (key to value))))
        }
    }

    @Test fun validateRealContainerDurationEvenIfProviderDidNotFlagTrial() {
        assertTrue(fusionDurationMatches(178.501, 180_000))
        assertFalse(fusionDurationMatches(178.5, 180_000))
        assertFalse(fusionDurationMatches(30.0, 180_000))
        assertFalse(fusionDurationMatches(184.0, 180_000))
        assertFalse(fusionDurationMatches(Double.NaN, 180_000))
    }

    @Test fun onlyAcceptExactRangesAndAnUnchangedTotal() {
        assertEquals(1024L, fusionRangeTotal("bytes 0-255/1024", 0, 255, -1))
        assertEquals(1024L, fusionRangeTotal(" BYTES  \t0-255/1024 ", 0, 255, -1))
        assertEquals(1024L, fusionRangeTotal("bytes 900-1023/1024", 900, 1155, 1024))
        assertNull(fusionRangeTotal(null, 0, 255, -1))
        assertNull(fusionRangeTotal("bytes 128-255/1024", 0, 255, -1))
        assertNull(fusionRangeTotal("bytes 0-244/1024", 0, 255, -1))
        assertNull(fusionRangeTotal("bytes 0-255/1048", 0, 255, 1024))
        assertNull(fusionRangeTotal("bytes 0-255/*", 0, 255, -1))
        assertEquals(536870912L, fusionRangeTotal("bytes 0-255/536870912", 0, 255, -1))
        assertNull(fusionRangeTotal("bytes 0-255/4294967296", 0, 255, -1))
    }

    @Test fun compactReusesOnlyEvictedPagesAndHitsDoNotCostNetworkRequests() {
        val pages = FusionPageWindow(compact = true)
        assertEquals(512 * 1024, pages.pageBytes)
        var fetched = 0
        fun get(index: Long) = pages.page(index * pages.pageBytes) { _, reusable ->
            fetched++
            reusable ?: ByteArray(8)
        }
        val first = get(0)
        val second = get(1)
        assertSame(first, get(0))
        assertSame(second, get(2))
        assertSame(first, get(0))
        assertEquals(3, fetched)
        assertSame(second, get(1))
        assertEquals(4, fetched)
    }

    @Test fun bothProfilesCapRequestsIncludingRepeatedSeeks() {
        for (compact in listOf(false, true)) {
            val pages = FusionPageWindow(compact)
            assertEquals((if (compact) 512 else 768) * 1024, pages.pageBytes)
            var allocations = 0
            fun get(index: Int) = pages.page((index % 4) * pages.pageBytes.toLong()) { _, reusable ->
                reusable ?: ByteArray(8).also { allocations++ }
            }
            repeat(32) { get(it) }
            assertEquals(if (compact) 2 else 3, allocations)
            assertSame(get(31), get(31))
            assertTrue(runCatching { get(32) }.exceptionOrNull() is IOException)
        }
    }

    @Test fun streamingRangeBurstLimitsHeaderProbesAndBatchesSequentialReads() {
        val fullPage = 768 * 1024
        val compactPage = 512 * 1024
        val total = 20L * 1024 * 1024
        // Unknown total or tail header probe stays at 1 page to avoid downloading unused start bytes.
        assertEquals(fullPage - 1L, fusionRangeBurstEnd(0L, fullPage, -1L, tail = true, compact = false))
        assertEquals(fullPage - 1L, fusionRangeBurstEnd(0L, fullPage, total, tail = true, compact = false))
        // Head sequential read and tail seeked read batch 6 full pages (3 compact pages).
        assertEquals(6L * fullPage - 1L, fusionRangeBurstEnd(0L, fullPage, total, tail = false, compact = false))
        assertEquals(10_000_000L + 6L * fullPage - 1L, fusionRangeBurstEnd(10_000_000L, fullPage, total, tail = true, compact = false))
        assertEquals(10_000_000L + 3L * compactPage - 1L, fusionRangeBurstEnd(10_000_000L, compactPage, total, tail = true, compact = true))
        // Near EOF clamps strictly to total - 1.
        assertEquals(total - 1L, fusionRangeBurstEnd(total - 100_000L, fullPage, total, tail = true, compact = false))
    }
}
