package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test

class RefrainTest {
    // A bar of drums repeats in every example. Only the sung example
    // returns to a distinctive melody after eight beats.
    private fun track(hook: Boolean,silent: Boolean=false): Refrain {
        val sec = 18
        val m = AdaptiveMix.Edge(FloatArray(2*48000*sec))
        m.ref = if (silent) .0 else 1.0
        for (n in 0 until m.count) {
            m.level[n] = .81
            m.bass[n] = if (n%50<8) .35 else .05
            m.accent[n] = if (n%50<3) .88 else .0
        }
        val env = FloatArray(sec*48+4) { i ->
            val t=i*256/12000.0
            if (hook && t>=4.0 && t<16.0 && (t%4.0)<3.4) .86f else .0f
        }
        val vo = PhraseActivity(m,VocalProfile(m.frames,FloatArray(0),env))
        val tones = DoubleArray(sec*8*12)
        for (n in 0 until sec*8) {
            val idx = if (hook && n in 32..127) (n/4%8 * 5) % 12 else 0
            tones[n*12+idx] = .68
        }
        return Refrain(m,vo,HarmonicProfile(sec.toDouble(), emptyArray(),tones),.0,.5,4)
    }

    @Test fun aReturningMelodyIsWorthPreserving() {
        val song = track(true)
        assertTrue(song.at(12.0).toString(),song.at(12.0)>.78)
        assertTrue(song.lost(5.0)>song.lost(12.0)+.30)
        assertEquals(.0,song.lost(18.0),1e-8)
    }

    @Test fun fourOnTheFloorAndADroneAloneAreNotTheChorus() {
        val pulse = track(false)
        val silence = track(true,true)
        for (n in 0..36) {
            assertTrue(pulse.at(n*.5)<.40)
            assertEquals(.0,silence.at(n*.5),1e-8)
        }
    }
}
