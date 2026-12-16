package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import org.junit.Assert.*
import org.junit.Test

class LyricRowUpdateTest {
    private fun cue(start: Long, end: Long, background: Boolean = false) =
        LyricLine(start, "啊", words = listOf(LyricWord("啊", start, end - start, 0, 1)), isBackground = background)

    @Test fun releasingOneNestedVoiceDoesNotRestartOtherRows() {
        val sheet = LyricTimeline(LyricDocument(listOf(
            cue(0, 5400), cue(800, 1700), cue(800, 1900, true), cue(3100, 5800), cue(4400, 5500, true),
        )))
        fun changes(at: Long) = (0..4).filter { sheet.at(at - 1).row(it) != sheet.at(at).row(it) }
        assertEquals(listOf(1), changes(1700))
        assertEquals(listOf(2), changes(1900))
        assertEquals(1, sheet.at(1900).row(0).focusIndex)
        assertTrue(sheet.at(1900).row(0).active)
        assertFalse(sheet.at(1900).row(1).active)
        assertEquals(listOf(0), changes(5400))
        assertTrue(sheet.at(5400).row(3).active)
        assertTrue(sheet.at(5400).row(4).active)
    }

    @Test fun projectedRowsKeepBothPrewarmSlotsAndTheRealFocusAcrossARest() {
        val timeline = LyricTimeline(LyricDocument(listOf(
            LyricLine(0, "作曲：甲"), cue(500, 1400), cue(8200, 11000), cue(8270, 8900, true),
        )))
        assertTrue(timeline.at(7299).row(2).rest)
        assertNull(timeline.at(7299).row(2).preparation)
        val ready = timeline.at(7300)
        assertEquals(CreditPolicy.DIM, ready.row(0).creditPolicy)
        assertFalse(ready.row(2).rest)
        assertEquals(2, ready.row(0).focusIndex)
        assertEquals(LyricPreparation.FIRST, ready.row(2).preparation)
        assertEquals(LyricPreparation.SECOND, ready.row(3).preparation)
        assertTrue(timeline.at(8200).row(2).active)
        assertEquals(LyricPreparation.FIRST, timeline.at(8200).row(3).preparation)
        assertEquals(timeline.at(8269).row(2), timeline.at(8270).row(2))
        assertTrue(timeline.at(8270).row(3).active)
        assertFalse(timeline.at(8900).row(3).active)
    }

    @Test fun seekingAndLargeOverlapsProjectTheOriginalTimelineExactly() {
        val rows = List(36) { i -> cue(800L + (i % 3) * 40, 2000L + 50 * i, i % 4 == 0) } +
            listOf(cue(11200, 12000), cue(12000, 12600))
        val timeline = LyricTimeline(LyricDocument(rows))
        val points = listOf(0L, 799L, 800L, 840L, 880L, 1900L, 2000L, 3750L, 10300L, 11200L, 12000L, 12600L)
        for (t in points + points.asReversed()) {
            val s = timeline.at(t)
            for (i in rows.indices) {
                val row = s.row(i)
                assertEquals(i in s.activeLineIndices, row.active)
                assertEquals(s.interludeState != null, row.rest)
                assertEquals(s.focusIndex, row.focusIndex)
                assertEquals(s.creditPolicy, row.creditPolicy)
                assertEquals(s.preparation(i), row.preparation)
            }
        }
    }

    @Test fun preparationKeepsShortGapsAndTheExistingUpperBound() {
        var previous = 0L
        for (remaining in LYRIC_PREPARATION_MIN_MS..6_000L) {
            val first = lyricPreparationDelayMs(remaining, LyricPreparation.FIRST)
            val original = (remaining - 470L).coerceIn(38L, 1_400L)
            assertTrue(first in 38L..original)
            assertTrue(first >= previous)
            if (remaining <= 780L || remaining >= 2_960L) assertEquals(original, first)
            previous = first
        }
    }

    @Test fun aSecondConcurrentLineStaysStaggeredWithTimeForBothMasksAtDoubleSpeed() {
        for (remaining in LYRIC_PREPARATION_MIN_MS..6_000L) {
            val first = lyricPreparationDelayMs(remaining, LyricPreparation.FIRST)
            val second = lyricPreparationDelayMs(remaining, LyricPreparation.SECOND)
            assertEquals(32L, second - first)
            if (remaining >= 236L) {
                assertTrue(remaining - 2L * first >= 160L)
                assertTrue(remaining - 2L * second >= 96L)
            }
        }
    }

    @Test fun quickTransitionsReserveTimeEvenWhenTheClockOutrunsTheDelay() {
        // Gaps between measured onsets in a multi-line score.
        for (gap in listOf(1_361L, 1_789L, 2_066L, 1_672L)) {
            val original = (gap - 470L).coerceIn(38L, 1_400L)
            assertTrue(gap - original * 3L / 2L < 55L)
            val wait = lyricPreparationDelayMs(gap, LyricPreparation.FIRST)
            assertTrue(gap - wait * 2L >= 160L)
        }
    }
}
