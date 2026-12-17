package com.songguomusic.app.visual.emily

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class EmilyStageTextTest {
    @Test fun previewAndDuetUseTheSameTextAsTheGlyphBuilder() {
        val line = LyricLine(4500, "  Blue   sky,\u00a0\u2002a \t song\nin the  distance ",
            "\uFEFF蓝天　　远处的\t 歌声  ")
        val doc = LyricDocument(listOf(line))
        val preview = emilyLayoutDocument(doc)!!.lines.single()
        assertEquals("Blue sky, a song in the distance", preview.text)
        assertEquals("蓝天 远处的 歌声", preview.translation)
        assertEquals(preview, line.emilyDisplayLine())
        val payload = Json.parseToJsonElement(EmilyLyricsPayload.encode(LyricDocument(listOf(preview))))
            .jsonObject.getValue("lines").jsonArray.single().jsonObject
        assertEquals(preview.text, payload.getValue("text").jsonPrimitive.content)
        assertEquals(preview.translation, payload.getValue("translation").jsonPrimitive.content)
        assertEquals(preview.text.length.toString(), payload.getValue("charCount").jsonPrimitive.content)
        assertTrue(doc.lines.single().text.startsWith("  Blue   "))
    }

    @Test fun keepWordTimesAndUtf16PositionsThroughWhitespaceAcrossCues() {
        val parts = listOf("\uFEFF  We ", "  \t", "🎵", "\u202F\u2003sing ", " together  ")
        var pos = 0
        val words = parts.mapIndexed { i, token ->
            LyricWord(token, 500L + 200 * i, 170L, pos, pos + token.length).also { pos += token.length }
        }
        val raw = LyricLine(500L, parts.joinToString(""), words = words, durationMs = 1350L)
        val shown = raw.emilyDisplayLine()
        assertEquals("We 🎵 sing together", shown.text)
        assertEquals(listOf(500L, 900L, 1100L, 1300L), shown.words.map { it.timeMs })
        assertEquals(1350L, shown.durationMs)
        assertEquals(3, shown.words[1].startChar)
        assertEquals(5, shown.words[1].endChar)
        assertEquals(shown.text, shown.words.joinToString("") { it.text })
        for (word in shown.words) {
            assertEquals(170L, word.durationMs)
            assertEquals(word.text, shown.text.substring(word.startChar, word.endChar))
        }
        assertEquals(5, raw.words.size)
        assertSame(shown, shown.emilyDisplayLine())
    }

    @Test fun stableVisibleOrderAndNoDuplicatedTranslation() {
        val original = LyricDocument(listOf(
            LyricLine(100, "Later  line", "Later line"), LyricLine(80, "\uFEFF\t\u3000"),
            LyricLine(-1, "Intro"), LyricLine(100, "第二句", "  \u2028"),
        ))
        val shown = emilyLayoutDocument(original)!!
        assertEquals(listOf("Intro", "Later line", "第二句"), shown.lines.map { it.text })
        assertTrue(shown.lines.all { it.translation == null })
        assertEquals(0, shown.indexAt(0L))
        assertEquals(2, shown.indexAt(100L))
        assertSame(shown, emilyLayoutDocument(shown))
        assertEquals(4, original.lines.size)
    }

    @Test fun transportCadenceTightensOnlyDuringActiveMixHandoff() {
        val cadence = EmilyTransportCadence<Int>()
        assertEquals(EmilyTransportCadence.CLOCK_INTERVAL_MS, cadence.intervalMs)

        assertTrue(cadence.shouldPublish(1, stablePause = false, healthCheck = false, seed = false))
        cadence.didPublish(1, activeMixHandoff = false)
        assertEquals(EmilyTransportCadence.CLOCK_INTERVAL_MS, cadence.intervalMs)

        assertTrue(cadence.shouldPublish(2, stablePause = false, healthCheck = false, seed = false))
        cadence.didPublish(2, activeMixHandoff = true)
        assertEquals(EmilyTransportCadence.MIX_HANDOFF_INTERVAL_MS, cadence.intervalMs)

        // Settled pause still drops down to the 1s health check even if mix handoff flag was true.
        assertTrue(cadence.shouldPublish(3, stablePause = true, healthCheck = false, seed = false))
        cadence.didPublish(3, activeMixHandoff = true)
        assertEquals(EmilyTransportCadence.PAUSED_HEALTH_INTERVAL_MS, cadence.intervalMs)
        assertFalse(cadence.shouldPublish(3, stablePause = true, healthCheck = true, seed = false))

        // Resuming normal playback restores the 80ms clock cadence.
        assertTrue(cadence.shouldPublish(4, stablePause = false, healthCheck = false, seed = false))
        cadence.didPublish(4, activeMixHandoff = false)
        assertEquals(EmilyTransportCadence.CLOCK_INTERVAL_MS, cadence.intervalMs)
    }
}
