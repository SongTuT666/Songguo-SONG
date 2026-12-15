package com.songguomusic.app.player.fusion

import com.songguomusic.app.player.MixKind
import com.songguomusic.app.player.playbackMixKind
import java.io.EOFException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FusionRecoveryTest {
    @Test fun aTransientNetworkFailureKeepsFullPlanningWhileTimeAllows() {
        val remaining = 173_947L - 15_398L
        assertEquals(FusionBudget.FULL, fusionBudget(262L shl 20, 1, remaining))
        for (reason in listOf("network", "timeout")) {
            assertFalse(compactFusionRetry(reason, 1, remaining))
            assertFalse(compactFusionRetry(reason, 2, remaining))
            assertTrue(compactFusionRetry(reason, 1, 27_000L))
            assertTrue(compactFusionRetry(reason, 2, 54_000L))
        }
        assertTrue(compactFusionRetry("allocation", 1, remaining))
        assertFalse(parallelFusionWindows(262L shl 20, 8, remaining, 50000, 1, true, true))
    }

    @Test fun workerPipeFailureOnlyResubmitsWhatHasNotBeenAccepted() = runBlocking {
        val seen = mutableListOf<Int>()
        val starts = mutableListOf<Int>()
        val result = finishStemBatch(6, { true }) { first, accepted ->
            starts += first
            for (i in first until 6) {
                if (i == 5 && first == 0) throw EOFException()
                seen += i
                accepted()
            }
            true
        }
        assertTrue(result)
        assertEquals(listOf(0, 5), starts)
        assertEquals((0..5).toList(), seen)
    }

    @Test fun aPartialResponseNeverBecomesACompletePrint() = runBlocking {
        assertFalse(finishStemBatch(2, { true }) { _, accept -> accept(); true })
        var calls = 0
        assertFalse(finishStemBatch(2, { false }) { _, _ -> calls++; throw EOFException() })
        assertEquals(1, calls)
        calls = 0
        assertFalse(finishStemBatch(2, { true }) { _, _ -> calls++; false })
        assertEquals(2, calls)
    }

    @Test(expected = CancellationException::class) fun neverRebindAnObsoleteRequest() {
        runBlocking { finishStemBatch(8, { true }) { _, _ -> throw CancellationException() } }
    }

    @Test fun retriesDoNotOverrideMusicalRejectionOrAConsumedOffer() {
        for (s in listOf("read", "headroom", "resource")) {
            assertTrue(retryEnhancement(s, 0, 73000L))
            assertFalse(retryEnhancement(s, 1, 73000L))
            assertFalse(retryEnhancement(s, 0, 10000L))
        }
        for (s in listOf("review", "review-reply-word", "invalid", "span", "worker"))
            assertFalse(retryEnhancement(s, 0, 100000L))
        assertTrue(canStartEnhancement(129313, 62000, true))
        assertFalse(canStartEnhancement(129313, 62000, false))
        assertFalse(canStartEnhancement(129313, 126000, true))
    }

    @Test fun actualAITypeSurvivesCacheAndOrdinaryPlaybackHasPriority() {
        assertEquals(MixKind.SMART, playbackMixKind(false, "reprise", false))
        assertEquals(MixKind.ADAPTIVE, playbackMixKind(false, null, true))
        assertEquals(MixKind.AI_CLASSIC, playbackMixKind(true, "classic", false))
        assertEquals(MixKind.AI_ARRANGED, playbackMixKind(true, "reprise+kit", false))
        assertEquals(MixKind.AI, playbackMixKind(true, null, false))
    }
}
