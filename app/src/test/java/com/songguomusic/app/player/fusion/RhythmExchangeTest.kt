package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class RhythmExchangeTest {
    private fun hit(tick: Int, role: Strike, residual: Boolean=false, swing: Boolean=false) =
        KitExchange.Event(tick,role,.82,residual,tick/100.0,swing)

    @Test fun oneColourPerAccentKeepsTheOriginalDrummersTiming() {
        val ahead=hit(145,Strike.HAT)
        val late=hit(156,Strike.SHAKER)
        val near=listOf(hit(150,Strike.KICK),hit(151,Strike.CLAP),
            hit(150,Strike.SHAKER,residual=true),ahead,late)
        assertSame(ahead,KitExchange.inherit(near,150,100.0))
        assertSame(late,KitExchange.inherit(near,153,100.0))
        // An actual swung offbeat in B must remain a separate hit.
        assertNull(KitExchange.inherit(near,166,100.0))
        assertNull(KitExchange.inherit(near,150,60.0))
        assertNull(KitExchange.inherit(listOf(hit(145,Strike.PERCUSSION,true)),145,100.0))
        assertNull(KitExchange.inherit(emptyList(),999,200.0))
        val duck=KitExchange.Gates(200)
        duck.yield(ahead,.75)
        assertTrue(duck.kit[145] in 0.24f..0.26f)
        assertEquals(1f,duck.kit[156],0f)
        assertEquals(1f,duck.low[145],0f)
        assertEquals(1f,duck.body[145],0f)
    }

    @Test fun oneKickAndOneBackbeatWithoutChokingTheTailOfAFill() {
        val old = listOf(hit(100,Strike.KICK),hit(200,Strike.SNARE),hit(300,Strike.FILL))
        val next = listOf(hit(110,Strike.KICK),hit(208,Strike.CLAP),hit(308,Strike.SNARE))
        val clashes = KitExchange.clashes(old,next,100.0)
        assertEquals(2,clashes.size)
        val (a,b) = KitExchange.duck(clashes,340,50*240,150*240,150*240)
        assertTrue(a.low[100]>.97f && b.low[110]<.10f)
        assertTrue(b.body[110]>.55f && a.low[200]>.77f)
        assertTrue(a.body[200]<.16f && b.body[208]>.97f)
        assertEquals(1f,a.body[124],0f)
        assertEquals(1f,a.body[300],0f)
        assertTrue(b.kit.all { it==1f } && a.bed.all { it==1f })
    }

    @Test fun bassTransferDoesNotDoubleACoherentNoteOrExtendAnOpposedNull() {
        val a = FloatArray(48_000) { (.20*sin(2*PI*65*(it/2)/48000)).toFloat() }
        val same = BassRelay(a,a)
        val opposite = BassRelay(a,FloatArray(a.size) { -a[it] })
        val out = FloatArray(16)
        for (i in 0..40) {
            val turn = i/40.0
            same.write(12000,turn,1.0,1.0,1.0,1.0,out)
            assertEquals(1.0,(out[3]+out[10]).toDouble(),.003)
            opposite.write(12000,turn,1.0,1.0,1.0,1.0,out)
            if (abs(turn-.5)>.098) assertTrue(abs(out[3]-out[10])>.92)
            assertTrue(max(out[3],out[10])<=1f)
        }
        same.write(12000,1.0,1.0,.0,1.0,1.0,out)
        assertTrue(out[3]>=.89f)
    }

    @Test fun recurrentOffsetIsOneCompetingClockButASingleSwungNoteSurvives() {
        val a = List(6) { hit(100*it+10,Strike.HAT,swing=true) }
        val b = List(6) { hit(100*it+17,Strike.SHAKER,residual=true,swing=true) }
        assertFalse(KitExchange.conflicts(a[0],b[0],100.0,false))
        val repeated = KitExchange.clashes(a,b,100.0)
        assertEquals(6,repeated.size)
        assertTrue(repeated.all { it.repeated })
        val (left,right) = KitExchange.duck(repeated,600,270*240,0,0)
        assertTrue(right.bed[117]<.2f && left.kit[110]==1f)
        assertTrue(left.kit[410]<.2f && right.bed[417]==1f)
        assertTrue(right.kit.all { it==1f } && left.body.all { it==1f })
        assertTrue(KitExchange.clashes(a,b.map { hit(it.tick+19,Strike.HAT) },100.0).isEmpty())
    }

    @Test fun hatsOnEverySixteenthDoNotCountAsASecondTrainOfEdges() {
        val swung = FloatArray(900) { if (it%25==0) .9f else 0f }
        val rapid = FloatArray(900) { if (it%10==0) .9f else 0f }
        val double = FloatArray(900) { if (it%50==0 || it%50==8) .75f else 0f }
        assertEquals(0.0,MixJudge.restless(rapid,0,900),0.0)
        assertEquals(0.0,MixJudge.restless(swung,0,900),0.0)
        assertTrue(MixJudge.restless(double,0,900)>.55)
    }

    @Test fun sharedPhaseTracksTheIntegratedTempoOnBothSidesOfTheHinge() {
        val time = FusionTimeline(83_000_000,100_000_000,14_000_000,18_000_000,108.0,132.0,20,hinged=true)
        val count = 15*48000
        val first = 2*48000
        val pivot = (time.splitUs*.048).roundToInt()-first
        fun deck() = StemDeck(StemTrace(first,count),FloatArray(0),intArrayOf())
        val pulse = MixPulse(time,StemPair(first,count,pivot,24000,.2,deck(),deck()))
        assertEquals(0.0,pulse.phase(pivot),0.0)
        for (i in 31 until count step 1739) assertTrue(abs(i-pulse.frame(pulse.phase(i)))<=1)
        assertTrue(pulse.frame(-5.0)-pulse.frame(-6.0)>pulse.frame(6.0)-pulse.frame(5.0))
        assertEquals(0,pulse.frame(-99.0))
        assertEquals(count-1,pulse.frame(99.0))
    }

    private fun edge(bpm: Double): AdaptiveMix.Edge {
        val e = AdaptiveMix.Edge(FloatArray(2*48000*13))
        e.ref=1.0
        e.end=e.count
        for (k in 0..100) {
            val at=(k*6000/bpm).roundToInt()
            if (at>=e.count) break
            e.accent[at]=.92
        }
        return e
    }

    @Test fun aCommonThreeToTwoPulseNeedsBothTheMetreAndRecurringAttacks() {
        val x = Groove(147.0,0.0,.68,29,.008)
        val y = Groove(100.0,0.0,.69,20,.011)
        val a = edge(x.bpm)
        val b = edge(y.bpm)
        val pair = checkNotNull(PulseRelation.alternate(a,b,x,y))
        assertEquals(3,pair.outgoing)
        assertEquals(2,pair.incoming)
        assertEquals(98.0,pair.grid.bpm,.0001)
        assertEquals(150.0,checkNotNull(PulseRelation.alternate(b,a,y,x)).grid.bpm,.0001)
        assertNull(PulseRelation.alternate(a,b,x,y.copy(confidence=.18)))
        assertNull(PulseRelation.alternate(a,b,x,y.copy(bpm=96.0,jitterSec=.04)))
        assertNull(PulseRelation.alternate(a,b,x,y.copy(bpm=73.5)))
        b.accent.fill(0.0)
        assertNull(PulseRelation.alternate(a,b,x,y))
    }

    @Test fun meteredFallbackAndModelRevisionDoNotReuseAnEarlierPrint() {
        fun hash(key: String) = java.security.MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val latest = FusionKeys("orderAB","model")
        assertNotEquals(latest.standard,latest.enhanced)
        assertNotEquals(hash("edit-1:model:orderAB"),latest.standard)
        assertNotEquals(hash("stems-4:model:orderAB"),latest.enhanced)
        assertNotEquals(latest.enhanced,FusionKeys("orderAB","changed").enhanced)
        assertNotEquals(latest.standard,FusionKeys("orderBA","model").standard)
    }
}
