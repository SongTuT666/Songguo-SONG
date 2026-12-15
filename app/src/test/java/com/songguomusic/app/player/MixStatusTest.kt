package com.songguomusic.app.player

import com.songguomusic.app.player.fusion.FusionTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixStatusTest {
    private fun status(state: String, offered: Boolean = false, elapsedMs: Long = -1L, ai: Boolean = false) =
        bridgeMixStatus("Next", state, offered, elapsedMs, 20_000L, ai)

    @Test fun preparedAndPrebufferedAudioNeverClaimsToBeAudible() {
        assertEquals(MixStage.PREPARING, status("planning")?.stage)
        assertEquals(MixStage.PREPARING, status("listening")?.stage)
        assertNull(status("armed"))
        assertNull(status("adaptive_window"))
        assertEquals(MixStage.READY, status("adaptive_window", offered = true)?.stage)
        assertEquals(MixStage.READY, status("armed", offered = true)?.stage)
        assertEquals(MixStage.READY, status("rendering")?.stage)
        assertEquals(MixStage.MIXING, status("rendering", elapsedMs = 0L)?.stage)
    }

    @Test fun retryKeepsPreparationVisibleWithoutRevivingFailedPlans() {
        fun retry(state: String, ai: Boolean) = bridgeMixStatus(
            "Next", state, false, -1L, 0L, false, preparingAi = ai, retrying = true,
        )
        for (ai in listOf(false, true)) {
            val planning = retry("planning", ai)!!
            assertEquals(MixStage.PREPARING, planning.stage)
            assertEquals(if (ai) MixKind.AI else MixKind.SMART, planning.kind)
            assertFalse(planning.ai)
            assertEquals(planning, retry("waiting", ai))
            assertNull(retry("fallback", ai))
            assertNull(retry("flushed", ai))
        }
    }

    @Test fun pendingEnhancementCannotClaimAnAlreadyConsumedStandardPrint() {
        fun pending(state: String, elapsed: Long) = bridgeMixStatus(
            "Next", state, state == "armed", elapsed, 10_000L, false, preparingAi = true,
        )
        assertEquals(MixStatus(MixStage.PREPARING, "Next", kind = MixKind.AI), pending("armed", -1L))
        assertEquals(MixStatus(MixStage.READY, "Next"), pending("rendering", -1L))
        assertEquals(MixStatus(MixStage.MIXING, "Next", .25f), pending("rendering", 2_500L))
        assertNull(pending("rendering", 10_000L))
        assertEquals(MixKind.ADAPTIVE, status("adaptive_window", offered = true)?.kind)
    }

    @Test fun selectedAiKindSurvivesPrebufferAndHandoff() {
        for (kind in listOf(MixKind.AI_CLASSIC, MixKind.AI_ARRANGED)) {
            fun selected(state: String, elapsed: Long) = bridgeMixStatus(
                "Next", state, state == "armed", elapsed, 10_000L, true, kind,
            )
            val ready = MixStatus(MixStage.READY, "Next", ai = true, kind = kind)
            assertEquals(ready, selected("armed", -1L))
            assertEquals(ready, selected("rendering", -1L))
            assertEquals(ready.copy(stage = MixStage.MIXING, progress = .75f), selected("rendering", 7_500L))
        }
    }

    @Test fun titleHandoffUsesOneContinuousOutputClock() {
        val t = FusionTimeline(60_000_000, 99_000_000, 30_000_000, 20_000_000,
            120.0, 120.0, early = true)
        assertTrue(t.valid)
        val entry = t.Entry(59_990_000)
        fun at(us: Long) = status("rendering", elapsedMs = entry.audibleMs(us), ai = true)
        assertEquals(MixStage.READY, at(t.startUs - 1)?.stage)
        val pivot = t.startUs + t.splitUs
        assertTrue(entry.position(pivot - 1) < t.durationUs)
        assertTrue(entry.position(pivot) >= t.durationUs)
        assertEquals(MixStatus(MixStage.MIXING, "Next", .6f, true), at(pivot))
        assertEquals(.65f, at(pivot + 1_000_000)!!.progress, .0001f)
        assertNull(at(t.startUs + t.lengthUs))
    }

    @Test fun seekIntoTempoRampUsesItsEntryShiftAndFreezesOnPause() {
        val t = FusionTimeline(60_000_000, 80_000_000, 17_000_000, 20_000_000,
            100.0, 120.0, early = true)
        val entry = t.Entry(64_000_000)
        assertTrue(t.canEnter(entry.sourceStart))
        assertTrue(entry.shiftUs > 0L)
        assertEquals(-1L, entry.audibleMs(entry.sourceStart - 1))
        val elapsed = entry.audibleMs(entry.sourceStart)
        assertEquals((entry.bridgeStart - t.startUs) / 1000L, elapsed)
        assertEquals(status("rendering", elapsedMs = elapsed),
            status("rendering", elapsedMs = entry.audibleMs(entry.sourceStart)))
        assertFalse(status("rendering", elapsedMs = elapsed)!!.ai)
        assertEquals(20_000L, entry.audibleMs(t.startUs + t.lengthUs + entry.shiftUs))
    }

    @Test fun terminalAndUnsuccessfulPlansClearEvenWithStaleCounters() {
        for (state in listOf("idle", "fallback", "late", "flushed", "joined", "waiting")) {
            assertNull(status(state, offered = true, elapsedMs = 4_200L, ai = true))
        }
    }
}
