package com.songguomusic.app.ui.components.chrome

import org.junit.Assert.assertEquals
import org.junit.Test

class AccountHaloPhaseTest {
    @Test
    fun phaseAdvancesContinuouslyAndWrapsAroundUnitCycle() {
        val phase = AccountHaloPhase()
        assertEquals(.07f, phase.floatValue, .0001f)

        phase.advance(10, 100.0)
        assertEquals(.17f, phase.floatValue, .0001f)

        phase.advance(20, 100.0)
        assertEquals(.37f, phase.floatValue, .0001f)

        phase.advance(10, 100.0)
        assertEquals(.47f, phase.floatValue, .0001f)

        phase.advance(60, 100.0)
        assertEquals(.07f, phase.floatValue, .0001f)
    }

    @Test
    fun phaseUpdatesDirectlyWithoutBypassSuppression() {
        val phase = AccountHaloPhase()
        phase.advance(25, 100.0)
        assertEquals(.32f, phase.floatValue, .0001f)

        phase.advance(15, 100.0)
        assertEquals(.47f, phase.floatValue, .0001f)
    }
}
