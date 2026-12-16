package com.songguomusic.app.lyrics.alignment

import org.junit.Assert.*
import org.junit.Test

/** Controlled logits test display policy only. Singing accuracy uses independent recorded data. */
class AlignmentSequenceTest {
    private val origin = 82_751L
    private val units = listOf(intArrayOf(1, 4), intArrayOf(2))
    private fun candidate(
        a: Long = 200L, b: Long = 1000L, c: Long = 1000L, d: Long = 1600L,
        reject: String? = null,
    ) = AlignedPhrase(listOf(
        AlignedSyllable(origin + a, origin + b, origin + a + 20L),
        AlignedSyllable(origin + c, origin + d, origin + c + 20L),
    ), AlignmentEvidence(.8f, .8f, 0, 1f, .8f, reject))

    private fun FloatArray.onset(t: Int, value: Float = 4f) { this[t * FRAME_WIDTH + PHONE_CLASSES * 2] = value }
    private fun FloatArray.phone(t: Int, id: Int, value: Float = 10f) { this[t * FRAME_WIDTH + id] = value }
    private fun frames(first: Int = 10, second: Int = 50) =
        FloatArray(100 * FRAME_WIDTH) { -8f }.apply {
            for (i in 0 until 100) {
                phone(i, 0, 4f)
                this[i * FRAME_WIDTH + PHONE_CLASSES + if (i < second) 1 else 2] = 6f
            }
            onset(first)
            onset(second)
            phone(first, 1)
            phone(second, 2)
        }

    private fun AlignedPhrase.check(data: FloatArray, ids: List<IntArray> = units) =
        checkSyllableSequence(data, ids, origin)

    @Test fun acceptedPathRetainsEveryBoundaryAndIdentity() {
        val p = candidate()
        assertSame(p, p.check(frames()))
    }

    @Test fun earlierDeclineCannotBeUndoneOrRelabelled() {
        val p = candidate(reject = "uncertain-reentry")
        assertSame(p, p.check(floatArrayOf(), emptyList()))
    }

    @Test fun unmatchedInteriorAttackDeclinesOnlyTheDisplayProposal() {
        val p = candidate()
        val r = p.check(frames().apply { onset(31) })
        assertEquals("unmapped-attack", r.evidence.rejection)
        assertSame(p.syllables, r.syllables)
        assertNull(p.evidence.rejection)
    }

    @Test fun overlappingNeighborAtWindowEdgeIsNotAnOmission() {
        val p = candidate()
        assertSame(p, p.check(frames().apply {
            onset(0)
            onset(9)
            onset(48)
            onset(78)
            onset(99)
        }))
    }

    @Test fun weakVibratoAndSameVowelOnAShortShoulderAreAllowed() {
        val p = candidate()
        assertSame(p, p.check(frames().apply {
            onset(32, .6f)
            onset(16)
            phone(16, 4)
        }))
    }

    @Test fun aShortUnexplainedAttackNeedsStrongEvidenceForAnotherPhone() {
        val p = candidate()
        assertSame(p, p.check(frames().apply { onset(16) }))
        assertEquals("unmapped-attack", p.check(frames().apply {
            onset(16)
            phone(16, 5)
        }).evidence.rejection)
    }

    @Test fun diffuseScoresCannotImpersonateOneClearExtraPhone() {
        val p = candidate()
        assertSame(p, p.check(frames().apply {
            onset(16)
            for (j in 0 until PHONE_CLASSES) phone(16, j, 2f)
        }))
    }

    @Test fun separateStrongAttackInsideRestIsNotMergedIntoPreviousWord() {
        val p = candidate(b = 540L)
        assertEquals("unmapped-attack", p.check(frames().apply { onset(46) }).evidence.rejection)
    }

    @Test fun repeatRequiresTwoAttacksAndEnoughSungTime() {
        val repeated = listOf(intArrayOf(1, 2), intArrayOf(1, 2))
        val p = candidate()
        assertSame(p, p.check(frames(), repeated))
        assertEquals("uncertain-repeat", p.check(frames().apply { onset(50, 0f) }, repeated).evidence.rejection)
        val short = candidate(b = 280L, c = 280L)
        assertEquals("uncertain-repeat", short.check(frames(second = 14), repeated).evidence.rejection)
    }

    @Test fun rapidDistinctUnitsDoNotHaveARepeatedVowelDurationFloor() {
        val p = candidate(b = 280L, c = 280L, d = 360L)
        assertSame(p, p.check(frames(second = 14)))
    }

    @Test fun explicitContradictionRequiresBothAcousticHeadsToAgree() {
        val p = candidate()
        val z = frames()
        val changed = listOf(intArrayOf(3), intArrayOf(2))
        assertEquals("phoneme-conflict", p.check(z, changed).evidence.rejection)
        z.phone(10, 3)
        assertSame(p, p.check(z, changed))
        val dense = frames()
        dense[12 * FRAME_WIDTH + PHONE_CLASSES + 3] = 10f
        assertSame(p, p.check(dense, changed))
    }

    @Test fun boundariesAtTheLastPermittedFrameRemainLegal() {
        val p = candidate(d = 2020L)
        assertSame(p, p.check(frames()))
        assertEquals("invalid-sequence", candidate(d = 2040L).check(frames()).evidence.rejection)
    }

    @Test fun invalidIndexLengthAndTimeNeverEnterDisplay() {
        val p = candidate()
        val z = frames()
        for (out in listOf(
            p.check(z.copyOf(z.size - 1)), p.check(z, listOf(intArrayOf(1))),
            p.check(z, listOf(intArrayOf(0), intArrayOf(1))),
            p.check(z, listOf(intArrayOf(1), intArrayOf(PHONE_CLASSES))),
            candidate(b = 1100L).check(z),
            p.checkSyllableSequence(z, units, Long.MAX_VALUE),
        )) assertEquals("invalid-sequence", out.evidence.rejection)
    }

    @Test fun earlyConsonantOfNextWordDoesNotCreateAnOmittedWord() {
        val p = candidate()
        // 120 ms before the next word with a CTC spike that belongs to it.
        assertSame(p, p.check(frames().apply { onset(44); phone(44, 2) }))
        assertEquals("unmapped-attack", p.check(frames().apply {
            onset(44)
            phone(44, 2)
            phone(45, 5)
        }).evidence.rejection)
    }

    @Test fun leadingPhoneExceptionIsLocalToTheUpcomingWord() {
        val p = candidate()
        // Equidistant from the first start alone, the same phone is unaccounted for.
        assertEquals("unmapped-attack", p.check(frames().apply {
            onset(16)
            phone(16, 2)
        }).evidence.rejection)
        // 160 ms is already an independent interior event.
        assertEquals("unmapped-attack", p.check(frames().apply {
            onset(42)
            phone(42, 2)
        }).evidence.rejection)
    }

    @Test fun longInteriorPeakStillRejectsEvenWithDenseVowelAgreement() {
        // Regression guard against swallowing a missing syllable in a held vowel.
        val p = candidate()
        assertEquals("unmapped-attack", p.check(frames().apply {
            onset(29, 1.65f)
        }).evidence.rejection)
    }

    @Test fun nearSilenceCannotSplitAHeldFinalIntoALongSecondVowel() {
        val p = candidate(d = 1700L)
        val sameFinal = listOf(intArrayOf(1, 2), intArrayOf(2))
        val weak = frames().apply {
            onset(50, -4f)
            phone(50, 2, 1f)
        }
        val result = p.check(weak, sameFinal)
        assertEquals("uncertain-repeat", result.evidence.rejection)
        assertSame(p.syllables, result.syllables)
        assertSame(p, p.check(weak.apply { phone(50, 2) }, sameFinal))
    }

    @Test fun softRearticulationAndShortLegatoHaveNoArtificialBreak() {
        val sameFinal = listOf(intArrayOf(1, 2), intArrayOf(2))
        val weak = frames().apply {
            onset(50, -4f)
            phone(50, 2, 1f)
        }
        val short = candidate(d = 1699L)
        assertSame(short, short.check(weak, sameFinal))
        val held = candidate(d = 1880L)
        assertSame(held, held.check(weak.apply { onset(50, .1f) }, sameFinal))
    }

    @Test fun nextPhoneCannotExcuseARepeatedWordWithoutANewAttack() {
        val words = listOf(intArrayOf(1, 2), intArrayOf(1, 2))
        assertEquals("uncertain-repeat", candidate().check(frames().apply {
            onset(44)
            phone(44, 2)
            onset(50, -4f)
        }, words).evidence.rejection)
    }
}
