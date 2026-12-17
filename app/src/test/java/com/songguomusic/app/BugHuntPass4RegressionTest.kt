package com.songguomusic.app

import androidx.media3.common.C
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.remote.catalog.parseKugouAlbumSearchPage
import com.songguomusic.app.data.remote.decodeQqLyricHtmlEntities
import com.songguomusic.app.data.remote.isUsableTimedLyrics
import com.songguomusic.app.data.remote.parseKugouDiscoverySongs
import com.songguomusic.app.data.remote.parseQqSongSearchPage
import com.songguomusic.app.lyrics.LrcParser
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import com.songguomusic.app.lyrics.formatMergedClausesForDisplay
import com.songguomusic.app.player.SharedAudioFocusState
import com.songguomusic.app.player.StartupPlaybackActions
import com.songguomusic.app.player.buildAuthenticRawLyric
import com.songguomusic.app.player.buildPlainLrc
import com.songguomusic.app.player.parseAuthoritativeAudioTotalBytes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BugHuntPass4RegressionTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parseAuthoritativeAudioTotalBytesNeverTrustsPrefetchBoundOr206ContentLength() {
        // Chunked HTTP 200 OK without Content-Length during a 2.5 MiB bounded prefetch:
        // OkHttpDataSource.open() returns dataSpec.length (2,621,440), which is NOT the full track length.
        val chunked200 = parseAuthoritativeAudioTotalBytes(
            headers = mapOf("Content-Type" to listOf("audio/mpeg")),
            position = 0L,
            openedLength = 2_621_440L,
            requestLength = 2_621_440L,
            responseCode = 200,
        )
        assertEquals(C.LENGTH_UNSET.toLong(), chunked200.totalBytes)
        assertFalse(chunked200.fullyCacheable)

        // HTTP 206 Partial Content missing Content-Range: Content-Length is only the slice size, never the file size.
        val partialWithoutRange = parseAuthoritativeAudioTotalBytes(
            headers = mapOf(
                "Content-Type" to listOf("audio/mpeg"),
                "Content-Length" to listOf("2621440"),
            ),
            position = 0L,
            openedLength = 2_621_440L,
            requestLength = 2_621_440L,
            responseCode = 206,
        )
        assertEquals(C.LENGTH_UNSET.toLong(), partialWithoutRange.totalBytes)
        assertFalse(partialWithoutRange.fullyCacheable)

        // Valid HTTP 206 with Content-Range MUST report the authoritative full document length.
        val valid206 = parseAuthoritativeAudioTotalBytes(
            headers = mapOf(
                "Content-Type" to listOf("audio/mpeg"),
                "Content-Length" to listOf("2621440"),
                "Content-Range" to listOf("bytes 0-2621439/8450123"),
            ),
            position = 0L,
            openedLength = 2_621_440L,
            requestLength = 2_621_440L,
            responseCode = 206,
        )
        assertEquals(8_450_123L, valid206.totalBytes)
        assertTrue(valid206.fullyCacheable)

        // Valid HTTP 200 OK with explicit Content-Length from position 0 is authoritative.
        val valid200 = parseAuthoritativeAudioTotalBytes(
            headers = mapOf(
                "Content-Type" to listOf("audio/mpeg"),
                "Content-Length" to listOf("6123456"),
            ),
            position = 0L,
            openedLength = 2_621_440L,
            requestLength = 2_621_440L,
            responseCode = 200,
        )
        assertEquals(6_123_456L, valid200.totalBytes)
        assertTrue(valid200.fullyCacheable)
    }

    @Test
    fun sharedAudioFocusStateClearsGrantOnOsFailure() {
        val state = SharedAudioFocusState()
        state.onOsFocusGranted()
        assertTrue(state.hasFocus)
        assertTrue(state.shouldReuseExistingGrant(allowConcurrentPlayback = false, forceRequest = false))

        // When a forced re-request fails (e.g. phone call active), stale hasFocus must be cleared.
        state.onOsFocusFailed()
        assertFalse(state.hasFocus)
        assertEquals(1f, state.duckScale, 0.0001f)
        assertFalse(state.shouldReuseExistingGrant(allowConcurrentPlayback = false, forceRequest = false))
    }

    @Test
    fun startupPlaybackActionsReportsPendingPlaybackAccurately() {
        val actions = StartupPlaybackActions()
        assertFalse(actions.hasPendingPlayback)

        actions.begin()
        assertFalse(actions.hasPendingPlayback)

        // Non-playback action does not hold startup playback pending
        assertTrue(actions.defer(startsPlayback = false) {})
        assertFalse(actions.hasPendingPlayback)

        // Playback-starting action marks pending
        var ran = false
        assertTrue(actions.defer(startsPlayback = true) { ran = true })
        assertTrue(actions.hasPendingPlayback)

        // Canceling pending playback clears the flag
        actions.cancelPendingPlayback()
        assertFalse(actions.hasPendingPlayback)

        // Re-defer and finish executes action and clears flag
        assertTrue(actions.defer(startsPlayback = true) { ran = true })
        assertTrue(actions.hasPendingPlayback)
        assertTrue(actions.finish())
        assertTrue(ran)
        assertFalse(actions.hasPendingPlayback)

        // Abandon also clears flag
        actions.begin()
        actions.defer(startsPlayback = true) {}
        assertTrue(actions.hasPendingPlayback)
        actions.abandon()
        assertFalse(actions.hasPendingPlayback)
    }

    @Test
    fun wordTimedLyricsParserHandlesEarlyOnsetRelativeYrcAndPreservesDuetsInPreferNativeRows() {
        // Early-onset line (start = 1000ms) with relative YRC word timestamps (0, 400, 800, 1400):
        // previously words >= 500ms were mistaken for absolute timestamps and went backward in time!
        val yrc = "[1000,3000](0,400,0)你(400,400,0)好(800,600,0)世(1400,600,0)界"
        val parsed = WordTimedLyricsParser.parse(yrc, LyricWordTimingFormat.YRC, offsetMs = 0L)
        assertEquals(1, parsed.size)
        val starts = parsed.single().words.map { it.timeMs }
        assertEquals(listOf(1_000L, 1_400L, 1_800L, 2_400L), starts)

        // preferNativeRows Pass 2 must NOT swallow simultaneous duet lines or graft translations
        // from unrelated same-length lines sharing 0 characters.
        val native1 = LyricLine(
            timeMs = 10_000L,
            text = "你好世界",
            durationMs = 2_000L,
            words = listOf(LyricWord("你好世界", 10_000L, 2_000L, 0, 4)),
        )
        val native2 = LyricLine(
            timeMs = 15_000L,
            text = "星光闪耀",
            durationMs = 2_000L,
            words = listOf(LyricWord("星光闪耀", 15_000L, 2_000L, 0, 4)),
        )
        val origDoc = LyricDocument(
            lines = listOf(
                LyricLine(timeMs = 10_000L, text = "你好世界", translation = "Hello world"),
                // Simultaneous duet / alternate voice line at same timestamp with same length (4 chars), 0 shared chars:
                LyricLine(timeMs = 10_050L, text = "独自前行", translation = "Walking alone"),
                LyricLine(timeMs = 15_000L, text = "星光闪耀", translation = "Starlight shines"),
            ),
        )
        val merged = WordTimedLyricsParser.preferNativeRows(origDoc, listOf(native1, native2))
        val helloRow = merged.lines.firstOrNull { it.text == "你好世界" }
        val duetRow = merged.lines.firstOrNull { it.text == "独自前行" }
        assertNotNull(helloRow)
        assertEquals("Hello world", helloRow?.translation)
        assertNotNull("Simultaneous duet line must remain intact", duetRow)
        assertEquals("Walking alone", duetRow?.translation)
    }

    @Test
    fun endTaggedLrcAcceptedByUsabilityCheckAndTranslationMatcher() {
        val original = """
            [00:10.00]Hello world[00:14.00]
            [00:15.00]Second line[00:19.00]
        """.trimIndent()
        val translation = """
            [00:10.00]你好世界[00:14.00]
            [00:15.00]第二行[00:19.00]
        """.trimIndent()
        assertTrue(isUsableTimedLyrics(original))
        assertTrue(isUsableTimedLyrics(translation))

        val doc = checkNotNull(LrcParser.parse(original, translation))
        assertEquals(2, doc.lines.size)
        assertEquals("Hello world", doc.lines[0].text)
        assertEquals("你好世界", doc.lines[0].translation)
        assertEquals("Second line", doc.lines[1].text)
        assertEquals("第二行", doc.lines[1].translation)
    }

    @Test
    fun formatMergedClausesForDisplayKeepsExactWordSpansWithoutSwallowingNewlines() {
        // Long CJK multi-clause line (> 11 units) separated by double spaces.
        val text = "你给过的温柔  在记忆里面  全部都好好保有"
        val words = listOf(
            LyricWord("你给过的温柔", 1_000L, 1_000L, 0, 6),
            LyricWord("在记忆里面", 2_000L, 1_000L, 8, 13),
            LyricWord("全部都好好保有", 3_000L, 1_500L, 15, 22),
        )
        val formatted = formatMergedClausesForDisplay(
            LyricLine(
                timeMs = 1_000L,
                text = text,
                durationMs = 3_500L,
                words = words,
            ),
        )
        assertTrue("Long CJK clauses should wrap cleanly with newline", '\n' in formatted.text)
        assertEquals(3, formatted.words.size)
        for (w in formatted.words) {
            assertFalse("Word text must not contain newline: '${w.text}'", '\n' in w.text)
            assertFalse("Word text must not end with space: '${w.text}'", w.text.endsWith(' '))
            assertEquals(w.text, formatted.text.substring(w.startChar, w.endChar))
        }
        assertEquals("你给过的温柔", formatted.words[0].text)
        assertEquals("在记忆里面", formatted.words[1].text)
        assertEquals("全部都好好保有", formatted.words[2].text)
    }

    @Test
    fun decodeQqLyricHtmlEntitiesDecodesDoubleEscapedEntities() {
        assertEquals("Don't \"stop\" & go", decodeQqLyricHtmlEntities("Don&amp;apos;t &amp;quot;stop&amp;quot; &amp; go"))
        assertEquals("It's fine", decodeQqLyricHtmlEntities("It&amp;#39;s fine"))
        assertEquals("A < B > C", decodeQqLyricHtmlEntities("A &lt; B &gt; C"))
    }

    @Test
    fun lyricInfoJsonBuilderSanitizesEmbeddedNewlinesForSingleLineLrcAndElrc() {
        val text = "First part\nSecond part"
        val line = LyricLine(
            timeMs = 5_000L,
            text = text,
            durationMs = 4_000L,
            translation = "第一部分\n第二部分",
            words = listOf(
                LyricWord("First", 5_000L, 800L, 0, 5),
                LyricWord("part", 5_800L, 800L, 6, 10),
                LyricWord("Second", 6_800L, 900L, 11, 17),
                LyricWord("part", 7_700L, 900L, 18, 22),
            ),
        )
        val plain = buildPlainLrc(listOf(line), includeInlineTranslation = true)
        val plainLines = plain.lines()
        assertEquals(2, plainLines.size)
        assertEquals("[00:05.000]First part Second part", plainLines[0])
        assertEquals("[00:05.000]第一部分 第二部分", plainLines[1])

        val elrc = buildAuthenticRawLyric(listOf(line), includeTrailingEndTag = false)
        assertEquals("ELRC must be strictly single-line", 1, elrc.lines().size)
        assertTrue(elrc.contains("<00:05.000>First <00:05.800>part <00:06.800>Second <00:07.700>part"))
    }

    @Test
    fun kugouAlbumAndQqSongSearchPaginationHandlePartialPagesAndTerminalNextPage() {
        // Kugou album search: page 1 returns 2 rows for limit=3 while total=10 -> nextOffset must advance to slot 3.
        val kgRoot = json.parseToJsonElement(
            """
            {
              "status": 1,
              "errcode": 0,
              "data": {
                "total": 10,
                "lists": [
                  {"albumid": 101, "albumname": "Album One", "singername": "Artist A"},
                  {"albumid": 102, "albumname": "Album Two", "singername": "Artist B"}
                ]
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val kgPage = parseKugouAlbumSearchPage(kgRoot, offset = 0, limit = 3)
        assertEquals(2, kgPage.items.size)
        assertEquals(3, kgPage.nextOffset)
        assertEquals(10, kgPage.total)

        // QQ song search: explicit nextpage = -1 terminates cleanly even if raw rows < total.
        val qqTerminalRoot = json.parseToJsonElement(
            """
            {
              "code": 0,
              "req": {
                "code": 0,
                "data": {
                  "meta": {"sum": 83, "nextpage": -1},
                  "body": {
                    "song": {
                      "list": [
                        {
                          "id": 1001,
                          "mid": "001abc",
                          "name": "Last Song",
                          "singer": [{"id": 1, "mid": "s1", "name": "Singer"}],
                          "album": {"id": 2, "mid": "a1", "name": "Alb"},
                          "interval": 200
                        }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val qqTerminal = parseQqSongSearchPage(qqTerminalRoot, offset = 80, limit = 20)
        assertEquals(1, qqTerminal.items.size)
        assertNull("nextpage = -1 must terminate pagination", qqTerminal.nextOffset)

        // QQ song search: filtered last page where pageStart + limit >= total (80 + 20 >= 83) terminates cleanly.
        val qqFinalShortRoot = json.parseToJsonElement(
            """
            {
              "code": 0,
              "req": {
                "code": 0,
                "data": {
                  "meta": {"sum": 83, "nextpage": 0},
                  "body": {
                    "song": {
                      "list": [
                        {
                          "id": 1002,
                          "mid": "002def",
                          "name": "Filtered Tail",
                          "singer": [{"id": 1, "mid": "s1", "name": "Singer"}],
                          "album": {"id": 2, "mid": "a1", "name": "Alb"},
                          "interval": 195
                        }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val qqFinalShort = parseQqSongSearchPage(qqFinalShortRoot, offset = 80, limit = 20)
        assertEquals(1, qqFinalShort.items.size)
        assertNull("Last numbered page covering total must not loop", qqFinalShort.nextOffset)
    }

    @Test
    fun parseKugouDiscoverySongsPrioritizesHash128AndPopulatesAllQualityHashes() {
        val h128 = "11111111111111111111111111111111"
        val h320 = "22222222222222222222222222222222"
        val hFlac = "33333333333333333333333333333333"
        val hHigh = "44444444444444444444444444444444"
        val root = json.parseToJsonElement(
            """
            {
              "data": {
                "song_list": [
                  {
                    "songname": "Test Track",
                    "author_name": "Test Singer",
                    "hash_128": "$h128",
                    "hash_320": "$h320",
                    "hash_flac": "$hFlac",
                    "hash_high": "$hHigh",
                    "album_id": "9988",
                    "album_audio_id": "7766",
                    "timelength": 215000
                  }
                ]
              }
            }
            """.trimIndent(),
        ) as JsonObject
        val songs = parseKugouDiscoverySongs(root)
        assertEquals(1, songs.size)
        val song = songs.single()
        assertEquals(h128, song.remoteId)
        assertEquals(h128, song.platformData["hash"])
        assertEquals(h128, song.platformData["file_hash"])
        assertEquals(h320, song.platformData["hq_hash"])
        assertEquals(hFlac, song.platformData["sq_hash"])
        assertEquals(hHigh, song.platformData["res_hash"])
    }
}
