package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PatternPickupTest {
    @Test fun repeatedBodyOpensUnderTheShakerAndReleasesBeforeTheOriginal() {
        assertEquals(.0,PatternPickup.bodySupport(-2.0,10.0),.0)
        assertTrue(PatternPickup.bodySupport(.0,8.0) in 0.3..0.45)
        assertEquals(.53,PatternPickup.bodySupport(2.0,6.0),.0001)
        assertEquals(.0,PatternPickup.bodySupport(8.0,.0),.0)
        var previous=.0
        for (i in -200..800) {
            val level=PatternPickup.bodySupport(i*.01,8.0-i*.01)
            assertTrue(level in 0.0..0.53)
            assertTrue(abs(level-previous)<.006)
            previous=level
        }
    }

    private val beat=4800
    private val beats=4
    private val turn=beats*beat
    private val bed=FloatArray(4*turn) { j ->
        val i=j/2%turn
        val v=if (i%beat<beat/3) .21 else .045
        (sin(i*2*PI/80)*v).toFloat()
    }
    private val drum=FloatArray(bed.size) { j ->
        if (j/2>=turn && j/2%(beat/2)<500)
            (.16*sin(j/2*2*PI/7)).toFloat() else 0f
    }
    private val voice=FloatArray(bed.size)
    private fun matched(d: FloatArray=drum,b: FloatArray=bed,v: FloatArray=voice) =
        PatternPickup.repeats(d,b,v,beats) { (turn+it*beat).roundToInt() }

    @Test fun twoPassesNeedBothAPitchedRepeatAndNewPercussion() {
        assertTrue(matched())
        assertFalse(matched(FloatArray(drum.size)))
        assertFalse(matched(b=FloatArray(bed.size){.08f}))
        assertFalse(matched(b=FloatArray(bed.size) { if (it<2*turn) bed[it]
            else bed[2*turn+(it-2*turn+beat)%(2*turn)] }))
        drum.copyInto(drum,0,2*turn)
        assertFalse(matched())
    }

    @Test fun protectionIsStereoAndExcludesOnlyTheUnusedTail() {
        voice.fill(.35f,voice.size-beat/3)
        assertTrue(matched())
        for (j in turn*2+1 until turn*3 step 2) voice[j]=.19f
        assertFalse(matched())
    }

    @Test fun attenuationDoesNotChangeTheDetectedStructure() {
        for (g in listOf(.1f,.6f,1.4f)) {
            assertTrue(matched(FloatArray(drum.size){g*drum[it]},FloatArray(bed.size){g*bed[it]}))
        }
    }

    @Test fun borrowedAttackYieldsToAnExistingClickButNotToTheKick() {
        fun hit(t: Int, role: Strike)=KitExchange.Event(t,role,.5,true,.5,true)
        val gain=PatternPickup.shadow(1000,60000,28800,
            listOf(hit(3,Strike.HAT),hit(47,Strike.KICK),hit(150,Strike.PERCUSSION)))
        assertEquals(1f,gain[3],.0f)
        assertEquals(1f,gain[47],.0f)
        assertTrue(gain[143]<.4f && gain[150]<.4f && gain[157]<.4f)
        assertEquals(1f,gain[182],.0f)
        assertTrue((135..149).all { gain[it]>=gain[it+1] })
    }
}
