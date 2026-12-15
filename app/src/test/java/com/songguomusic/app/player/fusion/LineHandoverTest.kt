package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test

class LineHandoverTest {
    private fun row(t: Double, key: Int, end: Double? = null) = SungPhrases.Line(t,end,key)
    private fun sheet(vararg rows: SungPhrases.Line, active: (Double)->Double = { .76 }) =
        SungPhrases.from(rows.toList()).align(.0,31.0,.5,active)

    @Test fun keepTheFullConsonantOnImmediatePickups() {
        assertTrue(LineHandover.canLead(.40,12.0,2.6))
        assertTrue(LineHandover.canLead(.335,3.0,.0))
        assertFalse(LineHandover.canLead(.325,12.0,2.6))
        assertFalse(LineHandover.canLead(.40,2.0,2.6))
        assertFalse(LineHandover.canLead(.40,12.0,12.0))
        assertFalse(LineHandover.canLead(Double.NaN,12.0,2.6))
    }

    @Test fun waitForTheVeryLastHeldVowelOnlyBeyondTheDrums() {
        fun delay(left: Double=.19, decay: Double=.17, pickup: Double=.4, hit: Double=.0) =
            LineHandover.afterHold(pickup,.67,left,decay) { if (it>.10) hit else .0 }
        assertEquals(.245,delay(),1e-9)
        assertEquals(.0,delay(hit=.9),.0)
        assertEquals(.0,delay(decay=2.0),.0)
        assertEquals(.0,delay(pickup=.86),.0)
        assertEquals(.0,delay(left=-.1),.0)
        assertEquals(.0,delay(left=.71),.0)
        assertEquals(.0,delay(left=Double.NaN),.0)
    }

    @Test fun acappellaResponseNeedsClearVoicesAndAnAudibleNextPickup() {
        fun accepts(delay: Double=.18, missed: Double=11.0, before: Double=.32, after: Double=.0,
                    supply: Double=.57, empty: Double=.08, clash: Double=.01) =
            LineHandover.dryReply(delay,missed,before,after,supply,empty,clash)
        assertTrue(accepts())
        assertFalse(accepts(delay=.0))
        assertFalse(accepts(missed=2.0))
        assertFalse(accepts(before=.02))
        assertFalse(accepts(after=.37))
        assertFalse(accepts(supply=.15))
        assertFalse(accepts(empty=.19))
        assertFalse(accepts(clash=.13))
    }

    @Test fun absentTimingCannotInventAPickupOrAVerse() {
        val none=SungPhrases.NONE.align(.0,31.0,.5) { .88 }
        assertNull(none.firstCall())
        assertNull(none.finalCall(30.0))
        assertNull(none.answerPoint(26.0,30.0))
        assertFalse(none.isolatedTail(25.0,30.0))
        assertNull(sheet(row(3.0,1),row(7.0,2)) { .0 }.firstCall())
    }

    @Test fun lineEndCanContainABreathButNotSilentCredits() {
        val x=sheet(row(2.0,1),row(11.0,2),row(18.0,3),row(23.0,4)) {
            if (it in 11.0..12.5 || it in 18.0..19.2 || it in 19.8..20.4) .72 else .0
        }
        assertEquals(20.4,x.finalCall(26.0)!!,.15)
        assertNull(x.finalCall(Double.NaN))
        val y=sheet(row(2.0,1,3.0),row(12.0,2,14.6),row(19.0,3)) { .0 }
        assertEquals(14.6,y.finalCall(20.0)!!,.001)
    }

    @Test fun aDelayedSingleSyllableCannotMoveTheFirstPhrase() {
        val adlib=SungPhrases.Line(2.0,3.6,1,listOf(SungPhrases.Word(3.4,10)))
        assertNull(sheet(adlib,row(4.0,2)).firstCall())
        assertEquals(2.0,sheet(row(2.0,1,2.6),row(5.0,2)).firstCall()!!,.001)
        val tail=sheet(row(2.0,1),row(3.0,2),row(12.0,1))
        assertTrue(tail.finalCall(19.0,true)!!<14.0)
        assertTrue(tail.finalCall(19.0,false)!!>17.0)
    }

    @Test fun callAndAnswerRequiresFourConsistentRepetitions() {
        val x=sheet(row(16.0,1),row(18.0,1),row(20.0,1),row(22.0,1),row(24.0,2))
        assertEquals(20.0,x.answerPoint(20.0,25.0)!!,.001)
        assertNull(x.answerPoint(14.0,25.0))
        assertNull(sheet(row(16.0,1),row(18.0,2),row(20.0,1),row(22.0,1)).answerPoint(20.0,23.0))
        assertNull(sheet(row(16.0,1),row(17.1,1),row(20.0,1),row(22.0,1)).answerPoint(20.0,23.0))
    }

    @Test fun aTimedFinalWordIsNeverAnIsolatedEndTag() {
        val rows=sheet(row(8.0,1),row(12.0,2),row(25.0,3))
        assertTrue(rows.isolatedTail(23.0,27.0))
        assertFalse(rows.isolatedTail(23.0,30.0))
        val timed=sheet(row(8.0,1),row(12.0,2),row(25.0,3,26.0))
        assertFalse(timed.isolatedTail(23.0,27.0))
    }

    @Test fun moveIntoAnAudibleReleaseButProtectLateConsonantsAndAStableBed() {
        val fade:(Double)->Double={ if (it<9) .8 else .22 }
        assertEquals(9.1,LineHandover.release(10.0,.5,fade,fade),.15)
        assertEquals(10.0,LineHandover.release(10.0,.5,fade){ .8 },.001)
        assertEquals(10.0,LineHandover.release(10.0,.5,{ if (it>9.6) .49 else fade(it) },fade),.001)
        assertEquals(10.0,LineHandover.release(10.0,.5,{ .02 },fade),.001)
    }

    @Test fun onlyUseIntegerBeatsAndPreferABreathToAnEmptyBar() {
        assertArrayEquals(intArrayOf(0),LineHandover.ticks(Double.NaN,4))
        assertArrayEquals(intArrayOf(0),LineHandover.ticks(-.15,3))
        assertTrue(LineHandover.ticks(4.4,4).containsAllValues(4,5,8))
        assertEquals(6,LineHandover.ticks(3.12,3).first())
        val breathing=LineHandover.fit(-.23,.1,4,4,4,4)
        assertTrue(breathing<LineHandover.fit(-2.0,2.0,4,4,4,4))
        assertTrue(breathing<LineHandover.fit(.3,-.4,4,4,4,4))
    }

    @Test fun aLongIntroYieldsOnlyWhenBothPhrasesCanBeDelivered() {
        assertTrue(LineHandover.longIntro(8.0,.68))
        assertFalse(LineHandover.longIntro(4.2,.8))
        assertTrue(LineHandover.answers(-.2,.5,.3,.47))
        assertFalse(LineHandover.answers(-2.1,.5,.3,.47))
        assertFalse(LineHandover.answers(.2,.5,2.0,.47))
        assertFalse(LineHandover.answers(-.3,.5,-.1,.47))
        assertFalse(LineHandover.answers(.2,.5,.3,.0))
    }

    @Test fun onlyARealSkippedOpeningVerseCostsAWholeSection() {
        val intro=sheet(row(.30,1),row(2.6,2),row(5.7,3),row(9.0,1))
        assertEquals(.0,intro.missedVerse(.02),.0)
        assertEquals(.0,intro.missedVerse(3.9),.0)
        assertTrue(intro.missedVerse(9.0)>.80)
        assertTrue(intro.missedVerse(6.3)<intro.missedVerse(9.0))
        assertEquals(.0,intro.missedVerse(Double.NaN),.0)
        assertEquals(.0,sheet(row(.30,1)).missedVerse(14.0),.0)
        val repeated=sheet(row(.4,1),row(2.6,1),row(4.6,1),row(7.0,1))
        assertEquals(.0,repeated.missedVerse(12.5),.0)
        val afterSolo=sheet(row(9.4,1),row(12.6,2),row(15.0,3))
        assertEquals(.0,afterSolo.missedVerse(22.0),.0)
        assertEquals(.0,sheet(row(.5,1),row(3.6,2)) { .0 }.missedVerse(17.0),.0)
    }

    @Test fun fadingBarDistinguishesDecayFromContinuingDrumsAndAbruptStops() {
        fun decay(t: Double) = when { t<.0 -> .83; t<1.07 -> .57; else -> .14 }
        assertTrue(LineHandover.fadingBar(.5,::decay))
        assertFalse(LineHandover.fadingBar(.5) { .67 })
        assertFalse(LineHandover.fadingBar(.5) { if (it<.0) .59 else .0 })
        assertFalse(LineHandover.fadingBar(.5) { if (it>1.0) .74 else decay(it) })
        assertFalse(LineHandover.fadingBar(Double.NaN,::decay))
    }

    @Test fun aCaptionGapNeedsEvidenceOfTheInstrumentsAndOfTheAbsentLead() {
        fun check(tail: Double=4.1, voice: (Double)->Double={.05},
                  bed: (Double)->Double={ (.23-it*.06).coerceAtLeast(.0) }) =
            LineHandover.instrumentalEnd(.65,tail,voice,bed)
        assertTrue(check())
        assertFalse(check(tail=1.6))
        assertFalse(check(tail=15.0))
        assertFalse(check(voice={ if (it in .2..1.6) .84 else .01 }))
        assertFalse(check(voice={Double.NaN}))
        assertFalse(check(bed={.05}))
        assertFalse(check(bed={.48}))
        assertFalse(check(bed={if(it<.0) .85 else .0}))
    }

    private fun IntArray.containsAllValues(vararg values: Int) = values.all { it in this }
}
