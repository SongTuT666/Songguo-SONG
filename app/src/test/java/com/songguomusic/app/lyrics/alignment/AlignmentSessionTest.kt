package com.songguomusic.app.lyrics.alignment

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

/** Queue lifecycle tests only. These short fixtures are not timing measurements. */
class AlignmentSessionTest {
    private val sheet = LyricDocument((1..4).map { LyricLine(it * 1000L, "清风") })
    private val curve = Any()
    private val token = Any()
    private val session = AlignmentSession(sheet, curve, token, 5000)
    private val units = listOf(Syllable(0, 1, intArrayOf(1)), Syllable(1, 2, intArrayOf(2)))
    private val result = AlignedPhrase(
        listOf(AlignedSyllable(990, 1240, 1100), AlignedSyllable(1300, 1640, 1320)),
        AlignmentEvidence(.9f, .9f, 0L, 1f, .9f, null)
    )

    @Test fun revisitKeepsCommittedTimingAndRejectionsWithoutNewWork() = runBlocking {
        session.runExclusive { queue ->
            queue.finish(queue.next(0)!!, units, result)
            assertTrue(session.commit(queue.prepare(0)!!, 200))
            repeat(3) { queue.finish(queue.next(0)!!, units, null) }
        }
        val copy = sheet.copy(lines = sheet.lines.map { it.copy() })
        assertTrue(session.matches(copy, curve, token, 5000))
        val displayed = session.displayFor(copy)!!
        assertSame(copy, displayed.original)
        assertSame(session.displayFor(sheet)!!.timeline, displayed.timeline)
        assertEquals(LyricTimingSource.AI_ALIGNED, displayed.display.lines.first().timingSource)
        assertEquals(LyricTimingSource.LINE_ONLY, sheet.lines.first().timingSource)
        assertEquals(setOf(0), displayed.timeline.at(1130).activeLineIndices)
        session.runExclusive { queue ->
            assertNull(queue.next(1130))
            assertNull(queue.next(0))
            assertNull(queue.prepare(0))
        }
    }

    @Test fun changedMediaOrActivationCannotInheritWorkEvenWithIdenticalText() {
        assertFalse(session.matches(sheet, Any(), token, 5000))
        assertFalse(session.matches(sheet, curve, Any(), 5000))
        assertFalse(session.matches(sheet, curve, token, 4999))
        val translated = sheet.copy(lines = sheet.lines.map { it.copy(translation = "breeze") })
        assertFalse(session.matches(translated, curve, token, 5000))
        assertFalse(session.matches(sheet.copy(metadata = mapOf("language" to "ja")), curve, token, 5000))
    }

    @Test fun lateWorkSurvivesReentryButCanOnlyCommitAfterAnEarlierSeek() = runBlocking {
        session.runExclusive { queue ->
            queue.finish(queue.next(0)!!, units, result)
            assertFalse(session.commit(queue.prepare(0)!!, 600))
        }
        session.runExclusive { queue ->
            assertNull(session.displayFor(sheet))
            assertNull(queue.prepare(1050))
            assertTrue(session.commit(queue.prepare(100)!!, 100))
            assertNull(session.displayFor(sheet.copy(lines = sheet.lines.drop(1))))
        }
    }

    @Test fun rapidReentryWaitsForCancellationBeforeSharingQueue() = runBlocking {
        val first = CompletableDeferred<AlignmentQueue>()
        val worker = launch {
            session.runExclusive { queue ->
                first.complete(queue)
                awaitCancellation()
            }
        }
        val original = first.await()
        val second = CompletableDeferred<AlignmentQueue>()
        val next = launch { session.runExclusive { queue -> second.complete(queue) } }
        yield()
        assertFalse(second.isCompleted)
        worker.cancelAndJoin()
        assertSame(original, second.await())
        next.join()
    }
}
