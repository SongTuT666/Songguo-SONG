package com.songguomusic.app.lyrics.alignment

import org.junit.Assert.*
import org.junit.Test

/** Constructed boundaries test the veto only. They do not measure a recognizer's accuracy. */
class AlignmentReentryTest {
    private val origin = 25_000L
    private val phones = listOf(intArrayOf(1), intArrayOf(5, 2))
    private fun phrase(pause: Long, reason: String? = null) = AlignedPhrase(
        listOf(
            AlignedSyllable(origin, origin + 2_000, origin + 100),
            AlignedSyllable(origin + 2_000 + pause, origin + 2_300 + pause, origin + 2_050 + pause),
        ),
        AlignmentEvidence(1f, 1f, 0L, 1f, 1f, reason)
    )
    private fun frames(pause: Long, attack: Boolean = true, tail: Boolean = true, target: Int = 5): FloatArray {
        val data = FloatArray(FRAME_WIDTH * 240) { -5f }
        for (i in 0 until 240) data[FRAME_WIDTH * i + PHONE_CLASSES + target] = 5f
        val start = ((2000 + pause) / HOP_MS).toInt()
        if (attack) data[start * FRAME_WIDTH + 2 * PHONE_CLASSES] = 4f
        if (tail) data[(start + 15) * FRAME_WIDTH + 2 * PHONE_CLASSES + 1] = 4f
        return data
    }
    @Test fun heldNoteIsNotAnInternalBreak() {
        val p = phrase(0)
        assertSame(p, p.checkVocalReentry(frames(0, false, false), phones, origin) { error("level") })
    }
    @Test fun confirmedSecondAttackKeepsEveryOriginalBoundary() {
        val p = phrase(1800)
        assertSame(p, p.checkVocalReentry(frames(1800), phones, origin) { if (it >= origin + 3800) .8f else 0f })
    }
    @Test fun lateTransientCannotUseTheRestOfTheLineAsEvidence() {
        val p = phrase(1800)
        for (x in listOf(frames(1800, false), frames(1800, tail = false), frames(1800, target = 9))) {
            val result = p.checkVocalReentry(x, phones, origin) { 1f }
            assertEquals("uncertain-reentry", result.evidence.rejection)
            assertSame(p.syllables, result.syllables)
        }
        val rejected = p.checkVocalReentry(frames(1800), phones, origin) { if (it == origin + 3800) 1f else 0f }
        assertEquals("uncertain-reentry", rejected.evidence.rejection)
        assertNull(p.evidence.rejection)
    }
    @Test fun breathIsDifferentFromSustainedRest() {
        val p = phrase(340)
        assertSame(p, p.checkVocalReentry(frames(340), phones, origin) { error("level") })
        assertNotNull(p.checkVocalReentry(frames(340, false), phones, origin) { .9f }.evidence.rejection)
        assertNotNull(phrase(680).checkVocalReentry(frames(680), phones, origin) { Float.NaN }.evidence.rejection)
    }
    @Test fun neverOverridesAnExistingRejection() {
        val p = phrase(700, "weak-vocal")
        assertSame(p, p.checkVocalReentry(frames(700), phones, origin) { error("level") })
    }
}
