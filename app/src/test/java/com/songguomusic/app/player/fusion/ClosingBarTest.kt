package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test

class ClosingBarTest {
    private val line: (Double) -> Double = { if (it<3.2 && it !in 1.3..1.5) .46 else .035 }
    private val intro: (Double) -> Double = { if (it<.25) .10 else .68 }
    private val band: (Double) -> Double = { if (it<3.4) .82 else .32 }

    @Test fun measuredBarEndsAfterTheInternalRestAndSupportsTheNextLead() {
        assertTrue(ClosingBar.supports(4,line,band,intro))
        assertFalse(ClosingBar.supports(3,line,band,intro))
        assertTrue(ClosingBar.supports(3,{ line(it+1) },{ band(it+1) },intro))
        assertFalse(ClosingBar.supports(2,line,band,intro))
    }

    @Test fun holdTheOriginalCueForSmallRestsOngoingDuetsAndEmptyTails() {
        assertFalse(ClosingBar.supports(4,line,{ .75 },intro))
        assertFalse(ClosingBar.supports(4,{ .38 },band,intro))
        assertFalse(ClosingBar.supports(4,line,band,{ .54 }))
        assertFalse(ClosingBar.supports(4,line,band,{ if (it in 0.5..0.7) .88 else .0 }))
        assertFalse(ClosingBar.supports(4,line,{ if (it<3.5) .86 else .0 },intro))
        assertFalse(ClosingBar.supports(4,{ if (it>4.55) .67 else line(it) },band,intro))
    }

    private fun cadence(meter: Int=4, end: Double=7.4, available: Double=10.0, approach: Double=12.0,
                        voiceA: (Double)->Double={ if (it<end) .73 else .0 },
                        bedB: (Double)->Double={ .69 },voiceB: (Double)->Double=intro) =
        ClosingBar.ending(meter,end,available,approach,voiceA,bedB,voiceB)

    @Test fun followOneOrTwoFullBarsThroughTheLastExposedVoice() {
        assertEquals(8,cadence())
        assertEquals(4,cadence(end=3.6))
        assertEquals(3,cadence(meter=3,end=2.8))
        assertEquals(6,cadence(meter=3,end=5.7))
        assertNull(cadence(meter=5,end=4.9))
        assertNull(cadence(end=6.1))
        assertNull(cadence(end=4.7))
    }

    @Test fun leaveSpaceForTheWarpAndNeverManufactureAnInstrumentalPickup() {
        assertNull(cadence(available=8.9))
        assertNull(cadence(available=Double.NaN))
        assertNull(cadence(approach=Double.NaN))
        assertNull(cadence(approach=6.0))
        assertNull(cadence(voiceA={ if (it<4.5) .8 else .055 }))
        assertNull(cadence(voiceB={ .78 }))
        assertNull(cadence(voiceB={ if (it< -2.1) .81 else intro(it) }))
        assertNull(cadence(bedB={ if (it in -3.0..-2.6) .0 else .59 }))
    }
    private fun pickup(end: Double = 5.35, available: Double = 9.0, approach: Double = 8.0,
                       voiceA: (Double)->Double={ if (it<end) .75 else .0 },
                       bedB: (Double)->Double={ .69 }, voiceB: (Double)->Double=intro) =
        ClosingBar.pickup(4,end,available,approach,voiceA,bedB,voiceB)

    @Test fun neighborsRequireAudibleReleaseAndSupportedReply() {
        assertEquals(6,pickup())
        assertEquals(9,pickup(end=8.3,available=10.7))
        assertNull(pickup(end=Double.NaN))
        assertNull(pickup(approach=Double.NaN))
        assertNull(pickup(available=Double.NaN))
        assertNull(pickup(end=3.1))
        assertNull(pickup(available=6.7))
        assertNull(pickup(approach=6.5))
        assertNull(pickup(voiceA={ .7 }))
        assertNull(pickup(voiceA={ if (it<3.4) .74 else .0 }))
        assertNull(pickup(voiceB={ .58 }))
        assertNull(pickup(voiceB={ if (it< -1.8) .88 else intro(it) }))
        assertNull(pickup(bedB={ .07 }))
    }
}
