package com.songguomusic.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadePrefetchGateTest {
    @Test fun rapidTicksOnlyWarmTheSameQqOccurrenceOnceAfterAReadReturnsNoAddress() {
        val gate = CrossfadePrefetchGate()
        // Simulate the 16 ms tail clock with a completed, uncached read on every iteration.
        val ticks = (0..6_500 step 16)
        assertEquals(1, ticks.count { gate.claim(8, 3, "qq-next") })
        assertEquals(1, ticks.count { gate.claim(9, 3, "qq-next") })
        assertEquals(1, ticks.count { gate.claim(9, 4, "qq-next") })
    }

    @Test fun aDifferentOccurrenceCanWarmEvenIfItsCatalogRecordingIsTheSame() {
        val gate = CrossfadePrefetchGate()
        assertFalse(gate.claim(1, 2, null))
        assertFalse(gate.claim(1, 2, ""))
        assertTrue(gate.claim(1, 2, "row-2"))
        assertTrue(gate.claim(1, 2, "row-3"))
        assertFalse(gate.claim(1, 2, "row-2"))
        assertFalse(gate.claim(1, 2, "row-3"))
        // A new account / quality has a new audio scope.
        assertTrue(gate.claim(1, 3, "row-2"))
        assertTrue(gate.claim(1, 3, "row-3"))
    }
}
