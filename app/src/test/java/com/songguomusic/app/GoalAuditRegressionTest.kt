package com.songguomusic.app

import coil3.annotation.ExperimentalCoilApi
import coil3.network.CacheStrategy
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import com.songguomusic.app.data.cache.isTransientMetadataFailure
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.remote.ApiHttpException
import com.songguomusic.app.data.remote.parseQqSongSearchPage
import com.songguomusic.app.data.remote.parseResponseCookies
import com.songguomusic.app.lyrics.VocalGuidedWordTiming
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import com.songguomusic.app.player.buildAuthenticRawLyric
import com.songguomusic.app.player.buildPlainLrc
import com.songguomusic.app.player.formatLrcLineTag
import com.songguomusic.app.ui.motion.cardDropIndex
import com.songguomusic.app.util.ArtworkCacheStrategy
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoilApi::class)
class GoalAuditRegressionTest {

    @Test
    fun artworkCacheStrategyServesFreshHitsAndRevalidatesExpiredResponses() {
        var now = 1_700_000_010_000L
        val strategy = ArtworkCacheStrategy { now }
        val request = NetworkRequest(url = "https://cdn.example.com/cover.jpg")
        val cached = NetworkResponse(
            code = 200,
            requestMillis = 1_700_000_000_000L,
            responseMillis = 1_700_000_000_000L,
            headers = NetworkHeaders.Builder()
                .set("Cache-Control", "public, max-age=60")
                .set("ETag", "\"v1\"")
                .set("Content-Type", "image/jpeg")
                .build(),
        )

        val fresh = strategy.evaluateRead(cached, request)
        assertNotNull(fresh.response)
        assertNull(fresh.request)

        now = 1_700_000_120_000L
        val stale = strategy.evaluateRead(cached, request)
        assertNull(stale.response)
        assertEquals("\"v1\"", stale.request?.headers?.get("If-None-Match"))

        val notModified = NetworkResponse(
            code = 304,
            requestMillis = now,
            responseMillis = now + 50L,
            headers = NetworkHeaders.Builder()
                .set("Cache-Control", "public, max-age=120")
                .set("ETag", "\"v2\"")
                .build(),
        )
        val merged = strategy.evaluateWrite(cached, request, notModified)
        assertNotNull(merged.response)
        assertEquals(200, merged.response?.code)
        assertEquals("image/jpeg", merged.response?.headers?.get("Content-Type"))
        assertEquals("\"v2\"", merged.response?.headers?.get("ETag"))
        assertEquals("public, max-age=120", merged.response?.headers?.get("Cache-Control"))
    }

    @Test
    fun artworkCacheStrategyRejectsNoStoreAndNon2xxWrites() {
        val strategy = ArtworkCacheStrategy { 1_700_000_000_000L }
        val request = NetworkRequest(url = "https://cdn.example.com/cover.jpg")

        val noStore = NetworkResponse(
            code = 200,
            headers = NetworkHeaders.Builder().set("Cache-Control", "no-store").build(),
        )
        assertEquals(CacheStrategy.WriteResult.DISABLED, strategy.evaluateWrite(null, request, noStore))

        val serverError = NetworkResponse(code = 502)
        assertEquals(CacheStrategy.WriteResult.DISABLED, strategy.evaluateWrite(null, request, serverError))

        val ok = NetworkResponse(code = 200)
        assertNotNull(strategy.evaluateWrite(null, request, ok).response)
    }

    @Test
    fun parseResponseCookiesHandlesStandardQuotedAndFoldedHeadersWithoutPublicSuffixDatabase() {
        val url = "https://u.y.qq.com/cgi-bin/musicu.fcg".toHttpUrl()
        val parsed = parseResponseCookies(
            url,
            listOf(
                "qm_keyst=\"Q_H_L_123\"; Path=/; Domain=.y.qq.com; HttpOnly; SameSite=None",
                "uin=10001; Path=/, qqmusic_key=abc_xyz; Domain=.qq.com; Secure",
            ),
        )
        assertEquals("Q_H_L_123", parsed["qm_keyst"])
        assertEquals("10001", parsed["uin"])
        assertEquals("abc_xyz", parsed["qqmusic_key"])
        assertFalse("Path" in parsed)
        assertFalse("Domain" in parsed)
        assertFalse("SameSite" in parsed)
    }

    @Test
    fun apiHttpExceptionClassifiesTransientAndTerminalStatuses() {
        assertTrue(isTransientMetadataFailure(ApiHttpException(408, "timeout")))
        assertTrue(isTransientMetadataFailure(ApiHttpException(429, "rate limit")))
        assertTrue(isTransientMetadataFailure(ApiHttpException(503, "unavailable")))
        assertFalse(isTransientMetadataFailure(ApiHttpException(404, "not found")))
        assertFalse(isTransientMetadataFailure(ApiHttpException(401, "unauthorized")))
    }

    @Test
    fun qqSongSearchAcceptsNegativeOneNextPageOnFinalPage() {
        val raw = """
            {
              "code": 0,
              "req": {
                "code": 0,
                "data": {
                  "meta": { "sum": 1, "nextpage": -1 },
                  "body": {
                    "song": {
                      "totalnum": 1,
                      "list": [
                        {
                          "id": 101,
                          "mid": "001abc",
                          "name": "Final Track",
                          "interval": 210,
                          "singer": [{ "id": 1, "mid": "s1", "name": "Singer" }],
                          "album": { "id": 2, "mid": "a1", "name": "Album" }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val root = Json.parseToJsonElement(raw) as JsonObject
        val page = parseQqSongSearchPage(root, offset = 0, limit = 20)
        assertEquals(1, page.items.size)
        assertNull(page.nextOffset)
    }

    @Test
    fun lyricInfoJsonBuilderHonorsNegativeOffsetAndLocaleRoot() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale("ar", "SA"))
            assertEquals("[01:02.005]", formatLrcLineTag(62_005L))
        } finally {
            Locale.setDefault(previous)
        }

        val lines = listOf(
            LyricLine(
                timeMs = 5_000L,
                text = "Hello",
                words = listOf(LyricWord("Hello", 5_000L, 1_000L, 0, 5)),
            ),
        )
        // Negative offset (-500 ms) shifts timestamps forward by +500 ms instead of clamping offset to 0.
        assertEquals("[00:05.500]Hello", buildPlainLrc(lines, offsetMs = -500L))
        assertEquals(
            "[00:05.500]<00:05.500>Hello<00:06.500>",
            buildAuthenticRawLyric(lines, offsetMs = -500L),
        )
    }

    @Test
    fun wordTimedLyricsParserHandlesMixedRelativeYrcAndDeduplicatesNearMatchingQrcVariants() {
        val yrc = """
            [10000,1500](0,500,0)你(500,1000,0)好
            [20000,1500](20000,500,0)世(20500,1000,0)界
        """.trimIndent()
        val parsed = WordTimedLyricsParser.parse(yrc, LyricWordTimingFormat.YRC)
        assertEquals(2, parsed.size)
        assertEquals(10_000L, parsed[0].words[0].timeMs)
        assertEquals(10_500L, parsed[0].words[1].timeMs)
        assertEquals(20_000L, parsed[1].words[0].timeMs)
        assertEquals(20_500L, parsed[1].words[1].timeMs)

        // Traditional/Simplified or punctuation variant in original LRC vs native QRC at same timestamp
        // should merge translation rather than emitting duplicate sung rows.
        val original = LyricDocument(
            lines = listOf(
                LyricLine(10_000L, "愛你一萬年", translation = "Love you"),
                LyricLine(15_000L, "第二句歌詞", translation = "Second line"),
            ),
        )
        val native = listOf(
            LyricLine(
                10_050L,
                "爱你一万年",
                durationMs = 3_000L,
                words = listOf(LyricWord("爱你一万年", 10_050L, 3_000L, 0, 5)),
            ),
            LyricLine(
                15_000L,
                "第二句歌詞",
                durationMs = 2_000L,
                words = listOf(LyricWord("第二句歌詞", 15_000L, 2_000L, 0, 5)),
            ),
        )
        val merged = WordTimedLyricsParser.preferNativeRows(original, native)
        assertEquals(2, merged.lines.size)
        assertEquals("Love you", merged.lines[0].translation)
        assertEquals("Second line", merged.lines[1].translation)
    }

    @Test
    fun vocalGuidedWordTimingKeepsFastRapWordsInsideBoundedWindow() {
        val rapidLine = LyricLine(
            timeMs = 10_000L,
            durationMs = 600L,
            text = "一二三四五六七八九十甲乙丙丁戊己庚辛",
        )
        val guided = VocalGuidedWordTiming.guideLine(
            line = rapidLine,
            nextCueMs = 10_600L,
            curve = null,
            trackDurationMs = 180_000L,
        )
        assertNotNull(guided)
        val words = guided!!.words
        assertTrue(words.size >= 18)
        assertTrue("Expected final word end <= 10600, was ${words.last().timeMs + words.last().durationMs}",
            words.last().timeMs + words.last().durationMs <= 10_600L)
        for (i in 1 until words.size) {
            assertTrue(words[i].timeMs >= words[i - 1].timeMs)
        }
    }

    @Test
    fun cardDropIndexTerminatesWithZeroHeightsAndZeroSpacing() {
        val keys = listOf("a", "b", "c", "d")
        val zeroHeights = keys.associateWith { 0 }
        val result = cardDropIndex(
            original = keys,
            from = 0,
            currentTarget = 1,
            draggedCenter = 500f,
            heights = zeroHeights,
            spacing = 0f,
        )
        assertTrue(result in keys.indices)
    }
}
