package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class AnswerPickupTest {
    private val enter=6*48000
    private val base=FusionLayers(6000,8400,120)
    private fun lead(i: Int)=(.12*sin(2*PI*i*230/48000)).toFloat()
    private fun band(i: Int)=(.135*sin(2*PI*i*521/48000)).toFloat()
    private fun body()=FloatArray(20*48000) { lead(it/2) }
    private fun intro(start: Int=48000*3, end: Int=48000*6, centre: Float=1f) =
        FloatArray(12*48000) { k ->
            val i=k/2
            lead(i)*centre+if(i in start until end) band(i)*(if(k%2==0) 1 else -1) else 0f
        }
    private fun add(out: FloatArray, b: FloatArray, bpm: Double=90.0) =
        AnswerPickup.add(out,b,enter,PhraseMix.Clock(90.0,bpm,26),4,.1,.15,base)

    @Test fun realBackingCanAnticipateButItNeverBringsForwardTheCentre() {
        val a=body()
        val b=body()
        val music=add(a,intro())!!
        val clean=add(b,intro(centre=.8f))!!
        assertTrue(music.firstMs<4200 && music.firstMs>3200)
        assertTrue(music.dualMs>=1400 && music.dualMs<=2600)
        assertEquals(base.lastMs,music.lastMs)
        assertEquals(music.dualMs,clean.dualMs)
        var change=.0
        for(i in a.indices) {
            val diff=abs(a[i]-lead(i/2))
            if(i>=2*(enter+48000) || i<2*48000*3) assertEquals(.0,diff.toDouble(),1e-7)
            change+=diff
            assertEquals(a[i].toDouble(),b[i].toDouble(),1e-6)
        }
        assertTrue(change>500.0)
    }

    @Test fun onlyTheInstrumentCanRingAcrossTheBreath() {
        val chord=FloatArray(3*48000) { band(it) }
        val out=FloatArray(5*96000)
        val end=chord.size+24000
        AnswerPickup.ring(out,0,chord,32000,end)
        assertTrue(out.drop(2*chord.size).any { abs(it)>.01 })
        assertTrue(out.take(2*(chord.size-16000)).all { it==0f })
        assertTrue(out.drop(2*end-2).all { it==0f })
        assertTrue(out.all { abs(it)<=.1101 })
    }

    @Test fun soloVoiceAndOneWideCymbalAreNotAnArrangement() {
        assertNull(add(body(),intro(0,0)))
        assertNull(add(body(),intro(0,48000*6)))
        assertNull(add(body(),intro(145000,149000)))
        assertNull(add(body(),intro(),120.0))
        assertNull(add(FloatArray(20*48000),intro()))
    }
}
