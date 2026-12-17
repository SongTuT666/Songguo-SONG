package com.songguomusic.app

import coil3.annotation.ExperimentalCoilApi
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import com.songguomusic.app.data.backup.BackupInstaller
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.remote.QqBrushSelection
import com.songguomusic.app.data.remote.mergeQqSessionCookies
import com.songguomusic.app.data.remote.normalizeQqNumericUin
import com.songguomusic.app.data.remote.parseResponseCookies
import com.songguomusic.app.data.remote.qqCookieUin
import com.songguomusic.app.lyrics.LrcParser
import com.songguomusic.app.lyrics.LyricTimeline
import com.songguomusic.app.lyrics.VocalGuidedWordTiming
import com.songguomusic.app.player.listening.ListeningAccountScope
import com.songguomusic.app.player.listening.ListeningClock
import com.songguomusic.app.player.listening.ListeningContext
import com.songguomusic.app.player.listening.ListeningEventReducer
import com.songguomusic.app.player.listening.ListeningIdFactory
import com.songguomusic.app.player.listening.ListeningInput
import com.songguomusic.app.player.listening.ListeningPlaybackState
import com.songguomusic.app.player.listening.ListeningTime
import com.songguomusic.app.player.listening.TrackIdentity
import com.songguomusic.app.player.parseAuthoritativeAudioTotalBytes
import com.songguomusic.app.util.ArtworkCacheStrategy
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

@OptIn(ExperimentalCoilApi::class)
class BugHunt20261217RegressionTest {

    @Test
    fun neighborAudioCacheRejectsNonRangeSeekAndNonAudioHeaders() {
        // Seek request (position > 0) receiving a 200 OK without Content-Range MUST NOT be cacheable.
        val nonRangeOnSeek = parseAuthoritativeAudioTotalBytes(
            headers = mapOf(
                "Content-Type" to listOf("audio/mpeg"),
                "Content-Length" to listOf("4096000"),
            ),
            position = 1_048_576L,
            openedLength = 4_096_000L,
        )
        assertFalse(nonRangeOnSeek.responseCacheable)
        assertFalse(nonRangeOnSeek.fullyCacheable)

        // Valid 206 Partial Content with Content-Range IS cacheable with exact totalBytes.
        val validRangeOnSeek = parseAuthoritativeAudioTotalBytes(
            headers = mapOf(
                "Content-Type" to listOf("audio/flac"),
                "Content-Range" to listOf("bytes 1048576-4095999/4096000"),
            ),
            position = 1_048_576L,
            openedLength = 3_047_424L,
        )
        assertTrue(validRangeOnSeek.responseCacheable)
        assertTrue(validRangeOnSeek.fullyCacheable)
        assertEquals(4_096_000L, validRangeOnSeek.totalBytes)

        // HTML error page or Cache-Control: no-store MUST NOT be cacheable.
        val htmlError = parseAuthoritativeAudioTotalBytes(
            headers = mapOf("Content-Type" to listOf("text/html; charset=utf-8")),
            position = 0L,
            openedLength = 2048L,
        )
        assertFalse(htmlError.responseCacheable)

        val noStore = parseAuthoritativeAudioTotalBytes(
            headers = mapOf(
                "Content-Type" to listOf("audio/mpeg"),
                "Cache-Control" to listOf("no-store"),
            ),
            position = 0L,
            openedLength = 4096L,
        )
        assertFalse(noStore.responseCacheable)
    }

    @Test
    fun parseResponseCookiesHandlesExpiresCommasQuotedValuesAndBlankDeletionPreservation() {
        val url = "https://u.y.qq.com/cgi-bin/musicu.fcg".toHttpUrl()
        val folded = listOf(
            "qm_keyst=Q_H_L_token123; Expires=Wed, 21 Oct 2026 07:28:00 GMT; Path=/, " +
                "musicid=123456789; Path=/; HttpOnly, " +
                "note=\"hello, world\"; Path=/",
        )
        val parsed = parseResponseCookies(url, folded)
        assertEquals("Q_H_L_token123", parsed["qm_keyst"])
        assertEquals("123456789", parsed["musicid"])
        assertEquals("hello, world", parsed["note"])

        val session = mutableMapOf("qm_keyst" to "Q_H_L_token123", "musicid" to "123456789")
        // Blank Set-Cookie deletion from a secondary OAuth redirect must not erase an existing non-blank key.
        mergeQqSessionCookies(
            target = session,
            responseUrl = url,
            setCookieHeaders = listOf("qm_keyst=; Max-Age=0; Path=/", "euin=abc999; Path=/"),
        )
        assertEquals("Q_H_L_token123", session["qm_keyst"])
        assertEquals("abc999", session["euin"])
    }

    @Test
    fun normalizeQqNumericUinAndCookieUinPrioritizeRealNumericIdOverZeroWxuin() {
        assertEquals("12345678", normalizeQqNumericUin("O0012345678"))
        assertEquals("12345678", normalizeQqNumericUin("o012345678"))
        assertNull(normalizeQqNumericUin("0"))
        assertNull(normalizeQqNumericUin("o0000"))

        val cookie = "wxuin=0; musicid=987654321; uin=o0000"
        assertEquals("987654321", qqCookieUin(cookie))
    }

    @Test
    fun qqBrushSelectionPlaylistKeyDistinguishesDistinctOptionsSharingRadioId() {
        val explore = QqBrushSelection(optionId = "mode_explore", label = "漫游探索", radioId = 126)
        val styleNew = QqBrushSelection(optionId = "style_new", label = "新歌", radioId = 126)
        assertNotEquals(explore.playlistKey, styleNew.playlistKey)
    }

    @Test
    fun lrcParserRetainsTextBeforeTrailingEndTimestampAndInlineTags() {
        val parsed = LrcParser.parse(
            """
            [00:12.00]Hello world[00:16.50]
            [00:17.00]First [00:18.50]second
            """.trimIndent(),
        )!!
        assertEquals(3, parsed.lines.size)
        assertEquals(12_000L, parsed.lines[0].timeMs)
        assertEquals("Hello world", parsed.lines[0].text)
        assertEquals(4_500L, parsed.lines[0].durationMs)

        assertEquals(17_000L, parsed.lines[1].timeMs)
        assertEquals("First", parsed.lines[1].text)
        assertEquals(18_500L, parsed.lines[2].timeMs)
        assertEquals("second", parsed.lines[2].text)
    }

    @Test
    fun vocalGuidedTimingPreservesOriginalDurationAbsorbsPunctuationAndDoesNotDimEarly() {
        val line = LyricLine(
            timeMs = 10_000L,
            text = "“你好，世界！”",
            durationMs = 8_000L,
        )
        val guided = VocalGuidedWordTiming.guideLine(
            line = line,
            nextCueMs = 20_000L,
            curve = null,
            trackDurationMs = 120_000L,
        )
        assertNotNull(guided)
        assertEquals(LyricTimingSource.VOCAL_GUIDED, guided!!.timingSource)
        assertEquals(8_000L, guided.durationMs)
        // Every non-whitespace character (including punctuation) must be covered by the generated words.
        assertEquals(line.text, guided.words.joinToString("") { it.text })

        val doc = LyricDocument(
            lines = listOf(
                guided,
                LyricLine(timeMs = 20_000L, text = "下一句"),
            ),
        )
        val timeline = LyricTimeline(doc)
        // Well past the heuristic 1.5s-2s word sweep, line 0 must remain active until its preserved duration/next cue.
        val stateMidLine = timeline.at(16_500L)
        assertTrue(0 in stateMidLine.activeLineIndices)
    }

    @Test
    fun artworkCacheStrategyEnforcesRfc7234ExpiresDateFormatsAnd304WriteGuards() {
        val nowMs = Instant.parse("2026-12-17T08:00:00Z").toEpochMilli()
        val strategy = ArtworkCacheStrategy(nowMs = { nowMs })
        val req = NetworkRequest(url = "https://example.com/cover.jpg")

        // Expires: 0 MUST mark stale immediately even when Last-Modified is years old.
        val expiredCache = NetworkResponse(
            code = 200,
            requestMillis = nowMs - 1_000L,
            responseMillis = nowMs - 1_000L,
            headers = NetworkHeaders.Builder()
                .set("Date", "Thu, 17 Dec 2026 07:59:59 GMT")
                .set("Expires", "0")
                .set("Last-Modified", "Wed, 21 Oct 2015 07:28:00 GMT")
                .set("ETag", "\"v1\"")
                .build(),
        )
        val readExpired = strategy.evaluateRead(expiredCache, req)
        assertNull(readExpired.response)
        assertNotNull(readExpired.request)
        assertEquals("\"v1\"", readExpired.request!!.headers["If-None-Match"])

        // Unmatched 304 without cached entry MUST be DISABLED; 204/206 MUST NOT be cached.
        val orphan304 = strategy.evaluateWrite(null, req, NetworkResponse(code = 304))
        assertNull(orphan304.response)
        val noContent204 = strategy.evaluateWrite(null, req, NetworkResponse(code = 204))
        assertNull(noContent204.response)
        val partial206 = strategy.evaluateWrite(null, req, NetworkResponse(code = 206))
        assertNull(partial206.response)

        // Matched 304 preserves cached Content-Type while updating Cache-Control from the 304 response.
        val baseCached = NetworkResponse(
            code = 200,
            headers = NetworkHeaders.Builder()
                .set("Content-Type", "image/webp")
                .set("Cache-Control", "max-age=60")
                .set("ETag", "\"v1\"")
                .build(),
        )
        val revalidated = strategy.evaluateWrite(
            baseCached,
            req,
            NetworkResponse(
                code = 304,
                requestMillis = nowMs,
                responseMillis = nowMs,
                headers = NetworkHeaders.Builder()
                    .set("Cache-Control", "max-age=3600")
                    .build(),
            ),
        )
        assertNotNull(revalidated.response)
        assertEquals("image/webp", revalidated.response!!.headers["Content-Type"])
        assertEquals("max-age=3600", revalidated.response!!.headers["Cache-Control"])
    }

    @Test
    fun backupInstallerStreamsLargeDatabaseWithoutOomAndCommitsAtomically() {
        val tempDir = Files.createTempDirectory("song-backup-stream-test").toFile()
        try {
            val dbFile = File(tempDir, BackupInstaller.DATABASE_PATH)
            val oldBytes = ByteArray(256 * 1024) { (it % 251).toByte() }
            BackupInstaller.write(dbFile, oldBytes)

            val root = BackupInstaller.folder(tempDir)
            val newBytes = ByteArray(384 * 1024) { ((it * 7) % 251).toByte() }
            BackupInstaller.write(File(root, "new/${BackupInstaller.DATABASE_PATH}"), newBytes)
            BackupInstaller.write(File(root, "ready"), byteArrayOf(1))

            BackupInstaller.install(tempDir)

            assertTrue(dbFile.exists())
            assertEquals(newBytes.size.toLong(), dbFile.length())
            assertTrue(dbFile.readBytes().contentEquals(newBytes))
            assertFalse(root.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun listeningEventReducerHandlesExactDstSpringForwardTransitionWithoutPoisoningDayCache() {
        // America/New_York springs forward at 2026-03-08T07:00:00Z (01:59:59 EST -> 03:00:00 EDT).
        val transitionMs = Instant.parse("2026-03-08T07:00:00Z").toEpochMilli()
        val ctx = ListeningContext(
            trackIdentity = TrackIdentity.Online("netease", "dst-1"),
            accountScope = ListeningAccountScope.Online("netease", "1"),
            queueItemUid = "q-dst",
            playbackGeneration = 1L,
        )
        var mono = 1_000L
        var epoch = transitionMs
        val reducer = ListeningEventReducer(
            processSessionId = "sess-dst",
            clock = ListeningClock { ListeningTime(mono, epoch, "America/New_York") },
            idFactory = ListeningIdFactory { "evt-dst" },
        )
        // Tick 1 at exact instant T of DST transition (03:00:00 EDT, -14400s), then advance 1s to create a segment.
        reducer.reduce(
            ListeningInput(
                processSessionId = "sess-dst",
                inputSequence = 1L,
                state = ListeningPlaybackState(ctx, true, 0L, 180_000L, 180_000L),
            ),
        )
        mono += 1_000L
        epoch += 1_000L
        reducer.reduce(
            ListeningInput(
                processSessionId = "sess-dst",
                inputSequence = 2L,
                state = ListeningPlaybackState(ctx, true, 1_000L, 180_000L, 180_000L),
            ),
        )
        val afterFirst = reducer.currentEvent
        assertNotNull(afterFirst)
        assertEquals("2026-03-08", afterFirst!!.segments.last().date)
        assertEquals(-14_400, afterFirst.segments.last().offsetSeconds)

        // Subsequent sample 1s later stays consistent without re-entering stale -18000s EST offset.
        mono += 1_000L
        epoch += 1_000L
        reducer.reduce(
            ListeningInput(
                processSessionId = "sess-dst",
                inputSequence = 3L,
                state = ListeningPlaybackState(ctx, true, 2_000L, 180_000L, 180_000L),
            ),
        )
        assertEquals(-14_400, reducer.currentEvent!!.segments.last().offsetSeconds)
    }
}
