package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test

class LeadContinuityTest {
    private val beat = 24000
    private val pivot = 150*480
    private val main = DoubleArray(400) { if (it in 50..217 && it !in 144..149) .92 else 0.0 }
    private val gap = DoubleArray(400)
    @Test fun aShortExposedPickupNeedsTheWholeFirstWordAndAnEmptyLeadLane() {
        val lead=DoubleArray(180) { if (it in 20..80 && it !in 35..43) .91 else .0 }
        assertTrue(LeadContinuity.exposedPickup(gap,lead,35_000L))
        assertFalse(LeadContinuity.exposedPickup(main,lead,35_000L))
        assertFalse(LeadContinuity.exposedPickup(gap,lead,360_000L))
        assertFalse(LeadContinuity.exposedPickup(gap,lead,-100L))
        assertFalse(LeadContinuity.exposedPickup(gap,lead.copyOf(100),42L))
        val leak=DoubleArray(160) { if (it in 15..25) .90 else .0 }
        assertFalse(LeadContinuity.exposedPickup(gap,leak,42000L))
        assertFalse(LeadContinuity.exposedPickup(gap,main,30000L))
    }

    @Test fun aLostFirstSyllableCannotHideInAnOtherwiseGoodPhrase() {
        val offset=2713
        val voice=DoubleArray(95) { if (it>=55) .86 else .0 }
        val lead=FloatArray(voice.size*960) { if(it/960<55) 0f else if(it%18<9) .04f else -.04f }
        fun print(early: Float, hops: Int=15) =
            FloatArray(2*offset+lead.size) { i ->
                val j=i-2*offset
                if(j<0) 0f else lead[j]*if(j/960 in 55 until 55+hops) early else .86f
            }
        val check=LeadContinuity.firstWord(FloatArray(lead.size),lead,offset,print(.78f))!!
        assertTrue(check.lostIn(print(.38f)))
        assertTrue(check.lostIn(print(.40f,10)))
        assertFalse(check.lostIn(print(.22f,5)))
        assertFalse(check.lostIn(print(.67f)))
        assertFalse(check.lostIn(print(.84f)))
        assertFalse(LeadContinuity.firstWord(FloatArray(lead.size),lead,offset,print(.2f))!!.lostIn(print(0f)))
    }

    @Test fun aFaintEstimateAnExistingSingerOrAShortClickIsNotAnExposedFirstWord() {
        val silent=FloatArray(120*960)
        val line=FloatArray(silent.size) { if(it/960>=55) .08f else 0f }
        val loud=FloatArray(silent.size){ .2f }
        assertNull(LeadContinuity.firstWord(line,line,0,loud))
        assertNull(LeadContinuity.firstWord(silent,loud,0,loud))
        assertNull(LeadContinuity.firstWord(silent,FloatArray(silent.size){if(it/960 in 45..54) .55f else 0f},0,loud))
        assertNull(LeadContinuity.firstWord(silent,line,0,FloatArray(3600)))
        assertNull(LeadContinuity.firstWord(silent,FloatArray(1000),0,loud))
        assertNull(LeadContinuity.firstWord(silent,line,-1,loud))
        assertNull(LeadContinuity.firstWord(silent,silent,0,loud))
    }

    @Test fun aWeakOutgoingTailDoesNotCountAsACompetingSinger() {
        val faint=FloatArray(4800*28) { .012f }
        fun lead(scale: Float) = FloatArray(faint.size) { i ->
            scale*when(i/4800) { in 0..9 -> .0f; 10 -> .015f; 11 -> .036f; else -> .060f }
        }
        val word=LeadContinuity.firstWord(faint,lead(1f),0,lead(.78f))!!
        assertTrue(word.lostIn(lead(.42f)))
        assertFalse(word.lostIn(lead(.76f)))
        assertNull(LeadContinuity.firstWord(faint,lead(.27f),0,lead(.21f)))
    }

    @Test fun leaveAnUnopposedSyllableAlive() {
        val at = LeadContinuity.extend(main,gap,pivot,beat)
        assertTrue(at/480 in 217..245)
        val pickup = LeadContinuity.extend(gap,main.reversedArray(),250*480,beat)
        assertTrue(pickup/480 in 155..182)
    }

    @Test fun doNotHoldIntoAnotherSingerOrCreateAnArtificialRest() {
        val reply = DoubleArray(400) { if (it>=172) .78 else .0 }
        assertEquals(pivot,LeadContinuity.extend(main,reply,pivot,beat))
        assertEquals(pivot,LeadContinuity.extend(main,main,pivot,beat))
        assertEquals(pivot,LeadContinuity.extend(gap,gap,pivot,beat))
    }

    @Test fun shortSpillCanAllowAFullBarButCompetingLeadCannot() {
        val a = DoubleArray(600){if(it in 30..349) .74 else .0}
        val b = DoubleArray(600){if(it%41<8) .80 else .0}
        val choice = LeadContinuity.carry(a,b,pivot,beat)!!
        assertTrue(choice/480 in 340..370)
        assertNull(LeadContinuity.carry(a,a,pivot,beat))
    }

    @Test fun exchangeWaitsForBothSingersToReleaseALastCompetingLine() {
        val left = DoubleArray(810) { if(it in 70..480) .97 else .0 }
        val right = DoubleArray(810) { if(it in 352..493 || it>=522) .98 else .0 }
        val split = LeadContinuity.exchange(left,right,540,50)
        assertNotNull(split)
        assertTrue(split!! in 494..521)
        assertNull(LeadContinuity.exchange(left,DoubleArray(810),540,50))
        assertNull(LeadContinuity.exchange(left,DoubleArray(810){.81},540,50))
        assertNull(LeadContinuity.exchange(left,right,200,50))
    }

    @Test fun actualSyllableDropCostsMoreThanAReleaseOnASourceRest() {
        val source = DoubleArray(64*8) { if (it%8==3) .8 else .0 }
        val cut = DoubleArray(64*8) { if(it%8==3 && it<32*8) .64 else .0 }
        assertTrue(LeadContinuity.interruption(source,cut,1.0,3)>.95)
        for (i in 28..35) source[i*8+3]=0.0
        assertEquals(.0,LeadContinuity.interruption(source,cut,1.0,3),1e-8)
        assertEquals(.0,LeadContinuity.interruption(source,cut,1.0,7),1e-8)
    }
}