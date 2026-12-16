package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlayerLyricScoreTest {
    @Test fun browsingFollowsOriginalLayoutAcrossReloadsAndRejectsDifferentRows() {
        val line = LyricLine(10L, "第一句", translation = "First")
        val original = LyricDocument(listOf(line, LyricLine(500L, "第二句")))
        val key = PlayerLyricScore(original).browseKey
        assertEquals(key, PlayerLyricScore(original.copy(lines = original.lines.map { it.copy() })).browseKey)
        assertEquals(key, PlayerLyricScore(original.copy(metadata = mapOf("source" to "cache"))).browseKey)
        for (change in listOf(line.copy(timeMs = 40), line.copy(text = "新一句"),
            line.copy(translation = "longer"), line.copy(romanization = "di yi ju"), line.copy(isBackground = true))) {
            assertNotEquals(key, PlayerLyricScore(LyricDocument(listOf(change, original.lines.last()))).browseKey)
        }
    }

    @Test fun queueHandoffAndTimingAdjustmentsReuseExactlyOneScorePerDocument() = runBlocking {
        val scores = PlayerLyricScores()
        val a = LyricDocument(listOf(LyricLine(0L, "一句"), LyricLine(500L, "再一句")))
        val b = LyricDocument(listOf(LyricLine(500L, "另一首")))
        val first = scores.prepare(a)
        val other = scores.prepare(b)
        val same = List(16) { async { scores.prepare(a.copy(lines = a.lines.toList())) } }.awaitAll()
        assertTrue(same.all { it === first })
        assertSame(other, scores.prepare(b))
        val bridge = BridgeSong(first, 0L)
        assertSame(first.timeline, bridge.copy(adjustment = 50L).score.timeline)
        assertEquals("再一句", bridge.at(500L)?.text)
        val changed = scores.prepare(a.copy(lines = listOf(a.lines[0].copy(translation = "译"))))
        assertNotSame(first, changed)
        assertTrue(changed.hasTranslation)
        assertFalse(first.hasTranslation)
        assertNotSame(first, scores.prepare(a))
    }

    @Test fun simultaneousLeadsUseFirstRowThenReleaseToActiveSingersWithoutMovingAnchor() {
        val doc = LyricDocument(listOf(
            LyricLine(100, "先", durationMs = 400),
            LyricLine(100, "后", durationMs = 900),
            LyricLine(100, "和", durationMs = 1200, isBackground = true),
        ))
        val song = BridgeSong(PlayerLyricScore(doc), 0)
        assertEquals(0, song.score.timeline.at(100).focusIndex)
        assertEquals("先", song.at(100)?.text)
        assertEquals("后", song.at(500)?.text)
        assertEquals("和", song.at(1000)?.text)
        assertEquals(0, song.score.timeline.at(1000).focusIndex)
        assertNull(song.at(1300))
    }

    @Test fun preparesOnlyTheNextCueAtTheTrueStartAndStaysQuietAcrossRests() {
        val t = LyricTimeline(LyricDocument(listOf(
            LyricLine(0, "作曲：作曲人"), LyricLine(7000,"甲", durationMs = 5000),
            LyricLine(7000, "和声", durationMs = 2000, isBackground = true),
            LyricLine(9600, "乙", durationMs = 1100), LyricLine(19000, "丙", durationMs = 1000)
        )))
        assertNull(t.at(3000).nextLineIndex)
        assertEquals(1, t.at(6100).nextLineIndex)
        assertEquals(3, t.at(7000).nextLineIndex)
        assertEquals(3, t.at(9599).nextLineIndex)
        assertNull(t.at(12000).nextLineIndex)
        assertEquals(4, t.at(18200).nextLineIndex)
        assertNull(t.at(19000).nextLineIndex)
    }

    @Test fun largeOverlapsKeepBoundariesAndStableReadOnlySnapshots() {
        val n = 8192
        val timeline = LyricTimeline(LyricDocument(List(n) { i ->
            LyricLine(i.toLong(), "声", durationMs = n.toLong(), isBackground = i % 5 == 0)
        }))
        val peak = timeline.at(n - 1L).activeLineIndices
        assertEquals(n, peak.size)
        assertFalse(-1 in peak)
        assertFalse(n in peak)
        assertEquals((0 until n).toSet(), peak)
        assertEquals(peak, (0 until n).toSet())
        for (i in 0 until n) {
            val active = timeline.at(n + i.toLong()).activeLineIndices
            assertEquals(n - i - 1, active.size)
            assertFalse(i in active)
            assertEquals(i+1 < n, i+1 in active)
        }
        assertEquals(setOf(0, 1, 2, 3), timeline.at(3).activeLineIndices)
        assertEquals(peak, timeline.at(n - 1L).activeLineIndices)
        assertEquals(0, timeline.at(2L * n).activeLineIndices.size)
    }
}
