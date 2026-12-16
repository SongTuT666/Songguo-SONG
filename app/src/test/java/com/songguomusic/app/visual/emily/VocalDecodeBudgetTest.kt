package com.songguomusic.app.visual.emily

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VocalDecodeBudgetTest {
    @Test fun twoSlowWindowsAbortInsteadOfWaitingForTheFullTimeout() {
        val b = VocalDecodeBudget(100L)
        assertTrue(b.accept(2_099, 4_000, 44_100))
        assertTrue(b.accept(2_100, 1_152, 44_100))
        assertTrue(b.accept(4_099, 5_000, 44_100))
        assertFalse(b.accept(4_100, 1_152, 44_100))
    }

    @Test fun firstBufferLatencyAndAnIsolatedPauseDoNotAccumulate() {
        val b = VocalDecodeBudget(0)
        assertTrue(b.accept(2_501, 1152, 44_100))
        assertTrue(b.accept(4_501, 200_000, 44_100))
        assertTrue(b.accept(8_000, 1152, 44_100))
        assertTrue(b.accept(10_010, 192_000, 44_100))
    }

    @Test fun compareSamplesAtTheirActualRateAcrossPacketBoundaries() {
        for (rate in listOf(8_000, 16_000, 44_100, 48_000, 96_000, 192_000)) {
            val b = VocalDecodeBudget(0)
            for (i in 1L..40) assertTrue(b.accept(i * 500, rate/2, rate))
            assertTrue(b.accept(22_000, rate * 2 - 1, rate))
            assertFalse(b.accept(24_000, rate * 2 - 1, rate))
        }
    }

    @Test fun sustainedSlowdownAfterAFastStartCanStillStopAnalysis() {
        val b = VocalDecodeBudget(4_000_000_000L)
        assertTrue(b.accept(4_000_002_000L, 4_000_000, 48_000))
        assertTrue(b.accept(4_000_005_000L, 100_000, 48_000))
        assertFalse(b.accept(4_000_008_000L, 100_000, 48_000))
    }
}
