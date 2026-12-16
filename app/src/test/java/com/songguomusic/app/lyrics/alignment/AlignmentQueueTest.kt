package com.songguomusic.app.lyrics.alignment

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.lyrics.withEstimatedWordTimings
import org.junit.Assert.*
import org.junit.Test

/** Synthetic state transitions only. They are never included in timing accuracy reports. */
class AlignmentQueueTest {
    private val plain = LyricDocument((1..10).map { LyricLine(it*1000L, "清风", "breeze", romanization = "qing feng") })
    private val units = listOf(Syllable(0,1,intArrayOf(1)), Syllable(1,2,intArrayOf(2)))

    private fun phrase(start: Long = 1000L, reject: String? = null) = AlignedPhrase(
        listOf(AlignedSyllable(start,start+250,start+80), AlignedSyllable(start+300,start+800,start+320)),
        AlignmentEvidence(.85f,.9f,0L,.99f,.88f,reject)
    )

    @Test fun projectionRetainsTextAndAllOriginalCuesAcrossASeek() {
        val material = plain.withEstimatedWordTimings(11_000)
        val queue = AlignmentQueue(material,11_000)
        val first = queue.next(0)!!
        assertEquals(580L, first.audioStartMs)
        assertEquals(2000L, first.limitMs)
        queue.finish(first, units, phrase(920))
        val page = queue.prepare(0)!!
        assertTrue(queue.accept(page,400))
        val row = page.display.lines.first()
        assertEquals(LyricTimingSource.AI_ALIGNED, row.timingSource)
        assertEquals(920L,row.sungStartMs)
        assertEquals("清风",row.text)
        assertEquals(1000L,row.timeMs)
        assertEquals("breeze",row.translation)
        assertEquals("qing feng",row.romanization)
        assertEquals(listOf("清","风"),row.words.map { it.text })
        assertEquals(setOf(0),page.timeline.at(950L).activeLineIndices)
        assertEquals(LyricTimingSource.ESTIMATED, material.lines.first().timingSource)
        assertSame(material.lines[1],page.display.lines[1])
        assertEquals(7,queue.next(7_010)!!.index)
        assertEquals(1,queue.next(0)!!.index)
    }

    @Test fun lateAdmissionWaitsForASeekAndNeverChangesAStartedLine() {
        val queue = AlignmentQueue(plain,11_000)
        val first = queue.next(0)!!
        queue.finish(first, units, phrase(920))
        val late = queue.prepare(30)!!
        assertEquals(500L,late.commitBeforeMs)
        assertFalse(queue.accept(late,500))
        assertNull(queue.prepare(820))
        assertNull(queue.prepare(1100))
        val retried = queue.prepare(260)!!
        assertTrue(queue.accept(retried,400))
        assertFalse(queue.accept(retried,400))
        assertNull(queue.prepare(0))
    }

    @Test fun fourLinesLookAheadSkipRejectedRowsAndDoNotRunToTheEnd() {
        val queue = AlignmentQueue(plain,11_000)
        repeat(4) { index ->
            val window = queue.next(0)!!
            assertEquals(index,window.index)
            queue.finish(window,units,phrase(window.line.timeMs,"low-confidence"))
        }
        assertNull(queue.prepare(0))
        assertNull(queue.next(0))
        assertEquals(4,queue.next(1_000)!!.index)
        assertEquals(8,queue.next(8_500)!!.index)
        assertNull(queue.next(11_000))
        assertNull(queue.next(0))
    }

    @Test fun nativeTailCreditsDuetAndConcurrentLinesAreNotRewritten() {
        val primary = LyricLine(100,"清风",words=listOf(LyricWord("清风",100,2050,0,2)))
        val rows = listOf(primary,LyricLine(1700,"小雨"),LyricLine(2600,"下雨"),
            LyricLine(2600,"又来"),LyricLine(3200,"背景",isBackground=true),
            LyricLine(4000,"和声",isDuet=true),LyricLine(5000,"作曲：佚名"),
            LyricLine(5600,"清风（呀）"),LyricLine(6800,"无声",agent="v2"))
        val queue = AlignmentQueue(LyricDocument(rows),8_000L)
        assertFalse(queue.hasEligibleRows())
        assertNull(queue.next(0))
        assertNull(queue.next(3000))
        assertNull(AlignmentWindow(0,primary,0,3000).project(units,phrase()))
    }

    @Test fun invalidWindowsAndMalformedOutputCannotCreateWords() {
        assertFalse(AlignmentQueue(plain,0L).hasEligibleRows())
        assertFalse(AlignmentQueue(plain.copy(lines = plain.lines.reversed()),11_000L).hasEligibleRows())
        val window = AlignmentQueue(plain,11_000).next(0)!!
        assertNull(window.project(units,phrase(100)))
        assertNull(window.project(units,phrase(1900)))
        assertNull(window.project(units.reversed(),phrase()))
        assertNull(window.project(units,phrase(reject = "weak-vocal")))
        assertNull(window.project(units,phrase().let { it.copy(evidence = it.evidence.copy(vocalCoverage = null)) }))
        assertNull(window.project(units.take(1),phrase()))
        assertNull(window.project(units,null))
    }

    @Test fun neverAssignOneSongsResultToAnother() {
        val first = AlignmentQueue(plain,11_000)
        val other = AlignmentQueue(plain.copy(),11_000)
        val window = first.next(0)!!
        assertTrue(runCatching { other.finish(window,units,phrase()) }.isFailure)
        first.finish(window,units,phrase())
        val page = first.prepare(0)!!
        assertFalse(other.accept(page,0))
        assertTrue(first.accept(page,0))
    }

    @Test fun onlyPrimaryChineseTextMakesTheExperimentAvailable() {
        assertTrue(plain.canOfferMandarinAlignment())
        assertTrue(plain.withEstimatedWordTimings(12_000L).canOfferMandarinAlignment())
        assertFalse(plain.copy(metadata=mapOf("lang" to "ja")).canOfferMandarinAlignment())
        assertFalse(LyricDocument(listOf(LyricLine(0,"wind", "清风"))).canOfferMandarinAlignment())
        assertFalse(LyricDocument(plain.lines+LyricLine(12_000,"こころ")).canOfferMandarinAlignment())
        assertFalse(LyricDocument(plain.lines+LyricLine(12_000,"노래")).canOfferMandarinAlignment())
    }
}
