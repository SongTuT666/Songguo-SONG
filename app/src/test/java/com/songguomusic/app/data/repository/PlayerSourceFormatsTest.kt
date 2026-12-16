package com.songguomusic.app.data.repository

import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.plugins.parsePluginLyrics
import com.songguomusic.app.data.remote.NeteaseLyricFields
import com.songguomusic.app.data.remote.PlatformLyricsPayload
import com.songguomusic.app.data.remote.mergeNeteaseLyrics
import com.songguomusic.app.data.remote.mergeQqLyrics
import com.songguomusic.app.data.remote.parseKugouKrcText
import com.songguomusic.app.data.remote.qqLyricPayload
import com.songguomusic.app.lyrics.forPlayerLyrics
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlayerSourceFormatsTest {
    @get:Rule val directory = TemporaryFolder()
    private val xml = """
        <tt xmlns="http://www.w3.org/ns/ttml" xmlns:m="http://www.w3.org/ns/ttml#metadata">
          <head><metadata><link src="example.invalid/metadata"/></metadata></head>
          <body><div>
            <p begin="1s" end="3s" m:agent="a">星 <span begin="2s" end="3s">星</span><span m:role="x-roman">xīng</span></p>
            <p begin="2.2s" end="4s" m:agent="b">海<span m:role="x-bg" begin="3s" end="3.5s">（星）</span></p>
          </div></body>
        </tt>
    """.trimIndent()

    private fun key(payload: PlatformLyricsPayload) = ParsedLyricsKey(
        "source-song", payload, simplify = false, preserveEmptyCues = false, includeWordTimings = true,
        estimateWordTimingsForTrackDurationMs = 12000L,
    )

    @Test fun sameSongNeteaseRepliesSupplyYrcTranslationAndRomanizationSeparately() {
        val source = mergeNeteaseLyrics(
            NeteaseLyricFields(lrc = "[00:01]空", tlyric = "[00:01]天空"),
            NeteaseLyricFields(yrc = "[900,900](900,900,0)空", romalrc = "", yromalrc = "[900,900](900,900,0)sora"),
        )!!
        val doc = parseLyricPayload(key(source).copy(neteaseLrcTimeline = true))!!
        assertEquals("sora", doc.lines.single().romanization)
        assertEquals("天空", doc.lines.single().translation)
        assertEquals(1000L, doc.lines.single().timeMs)
        assertEquals(900L, doc.lines.single().sungStartMs)
        val payload = LyricsCachePayload.platform(source, MusicSource.NETEASE)
        assertTrue(payload.isSuccessful())
        assertEquals(source, Json.decodeFromString<LyricsCachePayload>(Json.encodeToString(payload)).platformPayload())
    }

    @Test fun legacyPayloadAndCacheKeysDoNotShareAnUnrelatedRomanization() {
        val old = Json.decodeFromString<LyricsCachePayload>("""{"originalLrc":"[00:01]语","wordTimingProbeVersion":1}""")
        assertTrue(old.isSuccessful())
        val source = old.platformPayload()!!
        val noRoman = key(source)
        val withRoman = key(source.copy(romanizationLrc = "[00:01]yǔ"))
        assertNotEquals(noRoman, withRoman)
        assertFalse(parseLyricPayload(noRoman)!!.hasRomanization)
        assertEquals("yǔ", parseLyricPayload(withRoman)!!.lines.single().romanization)
    }

    @Test fun qqQrcTimingTagsAreExcludedFromDisplayedPronunciation() {
        val source = qqLyricPayload("[00:01]空", null, null, "[1000,600]so(1000,300)ra(1300,300)")!!
        val merged = mergeQqLyrics(PlatformLyricsPayload("[00:01]空"), source)!!
        assertEquals("sora", parseLyricPayload(key(merged))!!.lines.single().romanization)
    }

    @Test fun krcPronunciationWithOmittedBlankLineIsKeptSeparateFromTranslation() {
        val tracks = """{"content":[{"type":0,"lyricContent":[["ho","shi"],["umi"]]},{"type":1,"lyricContent":[["星星"],[""],["大海"]]}]}"""
        val language = Base64.getEncoder().encodeToString(tracks.toByteArray())
        val input = "[language:$language]\n[1000,1000]<0,1000,0>星\n[2000,1000]\n[3000,800]<0,800,0>海"
        val source = parseKugouKrcText(input, Json)!!
        val doc = parseLyricPayload(key(source))!!
        assertEquals(listOf("星星", "大海"), doc.lines.map { it.translation })
        assertEquals(listOf("hoshi", "umi"), doc.lines.map { it.romanization })
        val unmatched = parseKugouKrcText("$input\n[5000,1000]<0,800,0>山", Json)!!
        assertNull(unmatched.romanizationLrc)
    }

    @Test fun pluginCacheProjectsOnlyLyricsAndPreservesWordOffsetRoleAndAuxiliary() {
        val response = buildJsonObject {
            put("ttml", xml)
            put("transport", "example.invalid/private")
        }
        val expected = parsePluginLyrics("source", response)!!
        val payload = LyricsCachePayload.plugin(response)
        assertTrue(payload.isSuccessful())
        val serialized = Json.encodeToString(payload)
        assertFalse("example.invalid" in serialized)
        val projected = Json.decodeFromString<LyricsCachePayload>(serialized).pluginLyrics!!
        val doc = parsePluginLyrics("source", projected)!!
        assertEquals(expected.lines, doc.lines)
        assertEquals(2, doc.lines.first().words.first().startChar)
        assertTrue(doc.lines[1].isDuet)
        assertTrue(doc.lines[2].isBackground)
        assertEquals("xīng", doc.lines.first().romanization)
        assertEquals(LyricTimingSource.LINE_ONLY, doc.displayLyrics(false, false, true, 4200L).lines.last().timingSource)
    }

    @Test fun pluginLrcFallbackDoesNotStoreMalformedTtml() {
        val response = buildJsonObject {
            put("ttml", "<broken secret='hidden'/>")
            put("lrc", "[00:01]星")
            put("romanization", "[00:01]xīng")
        }
        val payload = LyricsCachePayload.plugin(response)
        assertTrue(payload.isSuccessful())
        assertFalse("hidden" in Json.encodeToString(payload))
        assertEquals("xīng", parsePluginLyrics("source", payload.pluginLyrics!!)!!.lines.single().romanization)
    }

    @Test fun onDiskTtmlPreferenceIsScopedAndBadXmlFallsBackToLrc() = runBlocking {
        val song = Song(1, "song", "artist", "album", 42, 12000, directory.newFile("track.flac").path, 0, 1)
        directory.newFile("track.lrc").writeText("[00:01]原词")
        val sidecar = directory.newFile("track.ttml")
        sidecar.writeText(xml)
        suspend fun read(prefer: Boolean) = localSidecar(song, prefer) { parseLyricPayload(key(PlatformLyricsPayload(it))) }!!
        assertEquals("原词", read(false).lines.single().text)
        assertEquals("星 星", read(true).lines.first().text)
        sidecar.writeText("<tt>broken")
        assertEquals("原词", read(true).lines.single().text)
    }

    @Test fun bomPrefixedLocalAndProjectedPluginTtmlKeepTheSameOverlappingVoices() {
        val raw = "  \uFEFF \n" + xml.replace(
            """星 <span begin="2s" end="3s">星</span>""",
            """<span begin="1s" end="2.4s">星</span> <span m:agent="#b" begin="2s" end="3s">星</span>""",
        )
        val local = parseLyricPayload(key(PlatformLyricsPayload(raw)))!!
        val response = buildJsonObject { put("lrc", raw) }
        val live = parsePluginLyrics("source", response)!!
        assertEquals(live.lines, local.lines)
        assertEquals("b", live.lines.first().words.last().singer?.agent)
        val cache = LyricsCachePayload.plugin(response)
        assertTrue(cache.isSuccessful())
        val encoded = Json.encodeToString(cache)
        assertFalse("example.invalid" in encoded)
        assertFalse("xmlns" in encoded)
        val decoded = Json.decodeFromString<LyricsCachePayload>(encoded)
        val projected = decoded.pluginLyrics!!
        assertEquals(cache, LyricsCachePayload.plugin(projected))
        assertTrue(decoded.isSuccessful())
        val cold = parsePluginLyrics("source", projected)!!
        assertEquals(live.lines, cold.lines)
        val rows = cold.forPlayerLyrics().lines
        assertEquals(live.forPlayerLyrics().lines, rows)
        assertEquals(listOf("星", "星", "海", "（星）"), rows.map { it.text })
        assertEquals(listOf(false, true, true, true), rows.map { it.isDuet })
        assertEquals(listOf("xīng", null, null, null), rows.map { it.romanization })
    }

    @Test fun malformedBomXmlAndNonRoleTransportDataStayOutOfTheCache() {
        val broken = LyricsCachePayload.plugin(buildJsonObject { put("lrc", "\uFEFF <broken secret='hidden'/>") })
        assertFalse(broken.isSuccessful())
        assertFalse("hidden" in Json.encodeToString(broken))
        val raw = Json.decodeFromString<kotlinx.serialization.json.JsonObject>("""
            {"format":"ttml","lines":[{"text":"云","start":0,"agent":"https://example.invalid/name",
                "words":[{"text":"云","start":1,"duration":40,"startChar":0,
                    "agent":"https://example.invalid/token","isDuet":true,"headers":"hidden"}]}]}
        """)
        val cache = LyricsCachePayload.plugin(raw)
        val encoded = Json.encodeToString(cache)
        assertFalse("example.invalid" in encoded || "hidden" in encoded || "isDuet" in encoded)
        assertTrue(cache.isSuccessful())
        assertNull(parsePluginLyrics("source", cache.pluginLyrics!!)!!.lines.single().words.single().singer)
    }
}
