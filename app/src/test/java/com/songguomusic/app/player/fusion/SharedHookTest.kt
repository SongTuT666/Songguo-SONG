package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test

class SharedHookTest {
    @Test fun finalReplyCanFinishOnlyInASharedBreath() {
        val nominal=48000
        val beat=24000
        fun release(attack: Int, cut: Int=beat) = SharedHook.breath(nominal,nominal+cut,beat,
            { when(it-nominal) {
                in 3500..4000 -> .0 // one brief dip is not a breath
                in 10000..14000 -> if (it-nominal==12500) .01 else .06
                else -> .32
            } }, { if (it-nominal>=attack) .28 else .01 })
        assertEquals(nominal+12500,release(14500))
        assertEquals(nominal,release(11500))
        assertEquals(nominal,release(0))
        assertEquals(nominal,release(14500,11000))
        assertEquals(nominal,SharedHook.breath(nominal,nominal+2*beat,beat,
            { if (it>nominal+beat) .0 else .3 }, { .0 }))
    }

    @Test fun quietAnswersAreNeverRaisedOrSuppressedByTheEntryTrim() {
        assertEquals(.0,SharedHook.entryTrim(.15,.13),.0)
        assertEquals(.0,SharedHook.entryTrim(.001,.2),.0)
        assertEquals(.0,SharedHook.entryTrim(.1,.0),.0)
        assertEquals(.175,SharedHook.entryTrim(.15,.20),.00001)
        assertEquals(.30,SharedHook.entryTrim(.06,.50),.0)
    }

    @Test fun repeatedAnswerMayBorrowLevelButNeverAddsTheOtherLead() {
        fun gains(mask: Int=0xf0, phase: Double=.35, a: Double=.225, b: Double=.51,
                  cross: Double=.0) = FloatArray(16) { if (it==13) 0f else 1f }.also {
            SharedHook.support(mask,phase,cross,a,b,it)
        }
        val out=gains()
        assertTrue(out[6] in 2f..2.25f)
        assertTrue(out[9]<1 && out[11]<1)
        assertEquals(0f,out[13],0f)
        assertEquals(1f,out[10],0f)
        assertEquals(1f,out[3],0f)
        for (v in listOf(gains(mask=0),gains(phase=1.44),gains(phase=-.25),gains(cross=1.0),
                gains(a=.01),gains(a=.81),gains(b=.02))) assertEquals(1f,v[6],0f)
    }

    private fun sheet(beat: Double, origin: Double, repeat: Boolean, inserts: Boolean,
                      jitter: Double=.0, transpose: Int=0, timed: Boolean=true): SungPhrases.Landmarks {
        fun line(start: Double): SungPhrases.Line {
            val marks = ArrayList<SungPhrases.Word>()
            for (j in 0..6) {
                val time = start+(j*2.0+if (j%2==1) jitter else .0)*beat
                marks.add(SungPhrases.Word(time,(j+transpose)%7+1))
                if (inserts && j<3) {
                    marks.add(SungPhrases.Word(time+.88*beat,50+j))
                    marks.add(SungPhrases.Word(time+1.36*beat,60+j))
                }
            }
            return SungPhrases.Line(start,start+13*beat,1,if (timed) marks else emptyList())
        }
        val lines = listOfNotNull(if (repeat) line(origin-18*beat) else null, line(origin))
        return SungPhrases.Landmarks(lines,beat){.8}
    }
    private val outgoing = sheet(.53,31.0,true,true)
    private val incoming = sheet(.46,9.0,false,false)
    @Test fun matchInBeatsAndLeaveSpaceForTheOtherSinger() {
        val phrase = checkNotNull(SharedHook.find(outgoing,incoming,27.0,35.0))
        assertEquals(31.0,phrase.left,.001)
        assertEquals(9.0,phrase.right,.001)
        assertEquals(12.0,phrase.extent,.001)
        assertEquals(1.0,SharedHook.reply(phrase.replies,-.34),.0)
        for (j in 0..2) {
            assertTrue(SharedHook.reply(phrase.replies,2.0*j)<.05)
            assertTrue(SharedHook.reply(phrase.replies,2.0*j+1.24)>.98)
        }
        assertEquals(.0,SharedHook.reply(phrase.replies,11.0),.0)
        for (k in -20..760) {
            val u=SharedHook.reply(phrase.replies,k*.01)
            assertTrue(u in .0..1.0)
            assertTrue(kotlin.math.abs(u-SharedHook.reply(phrase.replies,k*.01-.01))<.09)
        }
    }
    @Test fun rejectANewVerseConflictingTempoAndLineOnlySheets() {
        assertNull(SharedHook.find(sheet(.53,31.0,false,true),incoming,27.0,35.0))
        assertNull(SharedHook.find(outgoing,incoming,32.0,36.0))
        assertNull(SharedHook.find(outgoing,sheet(.46,9.0,false,false,jitter=.48),27.0,35.0))
        assertNull(SharedHook.find(outgoing,sheet(.46,9.0,false,false,transpose=2),27.0,35.0))
        assertNull(SharedHook.find(outgoing,sheet(.46,9.0,false,false,timed=false),27.0,35.0))
        assertNull(SharedHook.find(sheet(.53,31.0,true,false),incoming,27.0,35.0))
    }
}
