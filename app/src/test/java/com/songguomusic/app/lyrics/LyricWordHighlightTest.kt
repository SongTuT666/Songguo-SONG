package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricWordHighlightTest {
    private val note = LyricWord("海", 1_000L, 1_600L, 0, 1)
    private val line = LyricLine(1_100L, "海", words = listOf(note))

    @Test fun emptyMarginsKeepOverhangAndBlurClearOfInk() {
        assertEquals(LyricMaskSpan(0, 344), lyricMaskSpan(1024, 0f, 261.3f, 80, 5f))
        assertEquals(LyricMaskSpan(712, 312), lyricMaskSpan(1024, 795.5f, 1024f, 80, 5f))
        assertEquals(LyricMaskSpan(0, 1024), lyricMaskSpan(1024, 71f, 893f, 80, 5f))
        assertEquals(LyricMaskSpan(0, 1024), lyricMaskSpan(1024, Float.NaN, 55f, 80, 5f))
        assertEquals(LyricMaskSpan(0, 1024), lyricMaskSpan(1024, -1f, 350f, 80, 5f))
        val span = lyricMaskSpan(1440, 432.3f, 760.99f, 42, 24f)
        assertTrue(span.left <= 334 && span.left + span.width >= 859)
    }

    @Test fun trimmedMasksLeaveIntegralPaddingForBothReadingDirections() {
        for (width in listOf(352, 721, 1000, 1248, 2697, 4096)) {
            for (origin in 0 until width step 19) {
                val left = origin + .33f
                val right = minOf(width - .1f, left + 113.5f)
                val span = lyricMaskSpan(width, left, right, lineHeight = 79, blurRadius = 7.5f)
                assertTrue(span.width > 0 && span.left + span.width <= width)
                assertEquals(0, span.left % 4)
                assertTrue(span.left == 0 || span.left <= left - 79f)
                assertTrue(span.left + span.width == width || span.left + span.width >= right + 79f)
            }
        }
    }

    @Test fun wholeLineRestAndNeighborOpacityMeetWithoutAWhiteFrame() {
        val end = lyricLineLight(2_000.0, 1_000L, 2_000L, 1.24f)
        assertEquals(end, lyricLineBlend(1f, LYRIC_REST_LIGHT), .0001f)
        var previous = end
        for (step in 1..120) {
            val phase = step / 120f
            val row = 1f + (lyricLineAlpha(-1) - 1f) * phase
            val light = row * lyricLineBlend(1f - phase, LYRIC_REST_LIGHT)
            assertTrue("frame=$step previous=$previous current=$light", light <= previous)
            previous = light
        }
        assertEquals(lyricLineAlpha(-1), previous, .0001f)
        assertEquals(1f, lyricLineBlend(-.25f, end), .0001f)
        assertEquals(end, lyricLineBlend(1.25f, end), .0001f)
    }

    @Test fun onlyNativeAndAlignedWordsMaySweep() {
        assertEquals(line.words, drawableLyricWords(line))
        assertEquals(line.words, drawableLyricWords(line.copy(wordTimingsAligned = true)))
        val estimated = line.copy(wordTimingsEstimated = true)
        assertTrue(drawableLyricWords(estimated).isEmpty())
        assertTrue(drawableLyricWords(estimated.copy(wordTimingsAligned = true)).isEmpty())
        assertTrue(drawableLyricWords(line.copy(words = emptyList())).isEmpty())
        assertEquals(listOf(note), estimated.words)
    }

    @Test fun preserveClustersAndTreatInvalidBoundariesAsLineOnly() {
        for (text in listOf("a\u0301", "👩🏾‍🎤", "🇨🇳", "👩‍👩‍👦", "ま\u3099")) {
            val valid = note.copy(text = text, endChar = text.length)
            val original = line.copy(text = text, words = listOf(valid))
            assertEquals(original.words, drawableLyricWords(original))
            for (i in 1 until text.length) {
                val broken = valid.copy(text = text.take(i), endChar = i)
                assertTrue(drawableLyricWords(original.copy(words = listOf(broken))).isEmpty())
            }
        }
        assertTrue(drawableLyricWords(line.copy(words = listOf(note.copy(text = "风")))).isEmpty())
        assertTrue(drawableLyricWords(line.copy(words = listOf(note.copy(timeMs = Long.MAX_VALUE)))).isEmpty())
    }

    @Test fun shortRapHasNoHaloAndDoesNotDelayTheNextCue() {
        val rap = note.copy(durationMs = 85L)
        assertEquals(.5f, lyricWordProgress(rap, 1_042.5), 1e-6f)
        assertEquals(1f, lyricWordProgress(rap, 1_085.0), 0f)
        for (ms in 990..1110) assertEquals(0f, lyricWordHaloStrength(rap, ms.toDouble()), 0f)
        val instant = rap.copy(durationMs = 0L)
        assertEquals(0f, lyricWordProgress(instant, 999.9), 0f)
        assertEquals(1f, lyricWordProgress(instant, 1000.0), 0f)
    }

    @Test fun releaseIsContinuousWhileAnOverlappingNoteCanHoldItsOwnLight() {
        val next = note.copy(timeMs = 2_000L)
        val times = listOf(1_000, 1_080, 1_160, 1_900, 2_300, 2_450, 2_599, 2_600)
        val light = times.map { lyricWordHaloStrength(note, it.toDouble()) }
        assertEquals(0f, light.first(), 0f)
        assertTrue(light[1] in .50f..0.55f)
        assertEquals(1f, light[2], .001f)
        assertEquals(light[2], light[3], .001f)
        assertEquals(1f, light[4], .001f)
        assertEquals(.5f, light[5], .001f)
        assertTrue(light[6] < .001f)
        assertEquals(0f, light.last(), 0f)
        assertEquals(1f, lyricWordHaloStrength(next, 2_450.0), .001f)
        assertTrue(lyricWordProgress(note, 2_450.0) > lyricWordProgress(next, 2_450.0))
    }

    @Test fun lineLightStaysSoftWhenDurationUnknownAndBoundsHostileGain() {
        val quiet = lyricLineLight(1_500.0, 1000, 2000, -100f)
        val loud = lyricLineLight(1_500.0, 1000, 2000, 100f)
        assertTrue(quiet in .90f..1f && loud in quiet..1f)
        assertEquals(1f, lyricVocalGain(Float.NaN), 0f)
        assertEquals(.79f, lyricLineLight(900.0, 1000, 2000, 1f), .001f)
        assertEquals(.79f, lyricLineLight(2000.0, 1000, 2000, 1f), .001f)
        assertEquals(.97f, lyricLineLight(5000.0, 1000, null, 1f), .001f)
        assertEquals(.97f, lyricLineLight(5000.0, 1000, 999, 1f), .001f)
    }

    @Test fun featherCollapsesAtBothEndsAndDoesNotExtendAhead() {
        assertEquals(0f, lyricWordFeatherWidth(80f, 0f, 12f), 0f)
        assertEquals(5f, lyricWordFeatherWidth(80f, 5f, 12f), 0f)
        assertEquals(12f, lyricWordFeatherWidth(80f, 24f, 12f), 0f)
        assertEquals(1f, lyricWordFeatherWidth(80f, 79f, 12f), 0f)
        assertEquals(0f, lyricWordFeatherWidth(80f, 80f, 12f), 0f)
    }

    private fun LyricInkMap.u16(row: Int, x: Int) = (pixels[row * stride + x] ushr 8) and 65535

    @Test fun sustainedSingleGlyphLightsEarlyButFinishesAtTheOriginalTime() {
        val shape = listOf(LyricInkSlice(0, 0f, 55f, false))
        val cue = LyricInkCue(note, shape)
        assertEquals(0f, cue.coverage(999.0), 0f)
        assertEquals(0f, cue.coverage(1000.0), 0f)
        assertTrue(cue.coverage(1120.0) in .36f..0.44f)
        assertTrue(cue.coverage(1800.0) in .60f..0.73f)
        assertTrue(cue.coverage(2599.0) < 1f)
        assertEquals(1f, cue.coverage(2600.0), 0f)
        val map = requireNotNull(LyricInkMap.create(55, intArrayOf(0, 64), listOf(cue), 17f))
        val packed = map.pixels[2 * map.stride + 10] and 255
        assertEquals(96, packed)
        var previous = 0f
        for (time in 990..2620) {
            val phase = lyricWordProgress(note, time.toDouble())
            val attack = ((time - 1000) / 155f).coerceIn(0f, 1f)
            val expected = phase + (1f - phase) * (packed / 255f) * (attack * attack * (3f - 2f * attack))
            val lit = cue.coverage(time.toDouble())
            assertEquals(expected, lit, .00001f)
            assertTrue(lit >= previous)
            previous = lit
        }
    }

    @Test fun syllableOnsetNeverExtendsAcrossCharactersRowsOrShortNotes() {
        val shape = listOf(LyricInkSlice(0, 0f, 55f, false))
        for (cue in listOf(
            LyricInkCue(note.copy(durationMs = 265), shape),
            LyricInkCue(note.copy(text = "hello", endChar = 5), shape),
            LyricInkCue(note.copy(text = "a\u0308", endChar = 2), shape),
            LyricInkCue(note, shape + LyricInkSlice(1, 0f, 40f, false)),
        )) {
            assertEquals(0, cue.onset)
            assertEquals(lyricWordProgress(cue.word, 1100.0), cue.coverage(1100.0), 0f)
        }
    }

    @Test fun wrappedWordRetainsDistanceAcrossLineAndDirectionChanges() {
        val cue = LyricInkCue(note, listOf(
            LyricInkSlice(0, 20f, 60f, false),
            LyricInkSlice(0, 70f, 90f, true),
            LyricInkSlice(1, 5f, 45f, false),
        ))
        val next = LyricInkCue(note.copy(timeMs = 1297, durationMs = 94), listOf(
            LyricInkSlice(1, 46f, 86f, true),
        ))
        val map = requireNotNull(LyricInkMap.create(90, intArrayOf(0, 63, 139), listOf(cue, next), 9f))
        assertEquals(1_000L, map.originMs)
        assertEquals(0, map.pixels[62] and 255)
        assertEquals(1, map.pixels[63] and 255)
        assertEquals(0, map.pixels[map.stride + 19] and 255) // blank
        assertEquals(255, map.pixels[map.stride + 20] and 255)
        assertEquals(1600, map.u16(2, 20))
        assertEquals(297, map.u16(4, 54))
        assertEquals(94, map.u16(5, 54))
        val order = (20..59).map { map.u16(3, it) } +
            (89 downTo 70).map { map.u16(3, it) } + (5..44).map { map.u16(6, it) }
        order.forEachIndexed { index, packed ->
            assertEquals((index + .5f) / 100f, packed / 65535f, .00001f)
        }
        assertTrue(map.u16(6, 48) > map.u16(6, 78))
    }

    @Test fun neverWrapAClockJustToFitTheShaderBuffer() {
        val shape = listOf(LyricInkSlice(0, 0f, 4f, false))
        val first = LyricInkCue(note, shape)
        val late = LyricInkCue(note.copy(timeMs = 66_536L), shape)
        val long = LyricInkCue(note.copy(durationMs = 65_536L), shape)
        assertNull(LyricInkMap.create(100, intArrayOf(0, 50), listOf(first, late), 3f))
        assertNull(LyricInkMap.create(100, intArrayOf(0, 50), listOf(long), 3f))
        val last = LyricInkCue(note.copy(timeMs = 66_535L, durationMs = 65_535L), shape)
        val map = requireNotNull(LyricInkMap.create(100, intArrayOf(0, 50), listOf(first, last), 3f))
        assertEquals(65_535, map.u16(1, 3))
        assertEquals(65_535, map.u16(2, 3))
    }

    @Test fun overhangPaddingExtendsIntoWhitespaceGapsWithoutTouchingNeighborWords() {
        val first = LyricInkCue(
            LyricWord("soul", 1_000L, 400L, 0, 4),
            listOf(LyricInkSlice(0, 20f, 60f, false)),
        )
        val second = LyricInkCue(
            LyricWord("next", 1_600L, 500L, 5, 9),
            listOf(LyricInkSlice(0, 72f, 100f, false)),
        )
        val map = requireNotNull(
            LyricInkMap.create(120, intArrayOf(0, 50), listOf(first, second), 8f, overhangPadPx = 6),
        )
        // Leading empty margin before first word gets padded up to 6px with distance = 0
        assertEquals(255, map.pixels[map.stride + 14] and 255)
        assertEquals(0, map.u16(3, 14))
        assertEquals(0, map.pixels[map.stride + 13] and 255)
        // 12px gap between [60, 72) splits evenly: 60..65 -> first (dist 65535), 66..71 -> second (dist 0)
        assertEquals(0, map.u16(1, 65))
        assertEquals(65_535, map.u16(3, 65))
        assertEquals(600, map.u16(1, 66))
        assertEquals(0, map.u16(3, 66))
        // Trailing margin after second word gets padded up to 6px with distance = 65535
        assertEquals(255, map.pixels[map.stride + 105] and 255)
        assertEquals(65_535, map.u16(3, 105))
        assertEquals(0, map.pixels[map.stride + 106] and 255)
    }
}
