package com.songguomusic.app.player.fusion

import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PlaybackHeadroomTest {
    @Test fun controlPolygonCoversTheCubicBetweenActualSamples() {
        val rng = Random(340)
        repeat(8000) {
            val y = FloatArray(4) { rng.nextFloat()*2-1f }
            val bound = PlaybackHeadroom.bound(y[0],y[1],y[2],y[3])
            for (i in 0..16) {
                val x = i/16f
                val v = y[1] + .5f*x*(y[2]-y[0] +
                    x*(2*y[0]-5*y[1]+4*y[2]-y[3] +
                        x*(3*(y[1]-y[2])+y[3]-y[0])))
                assertTrue(abs(v)<=bound+2e-6f)
            }
        }
    }

    @Test fun overBetweenSamplesIsCaughtBeforeClampingAndBothChannelsStayLinked() {
        val pcm = FloatArray(2*48_031)
        val first = 19_199
        val clipped = floatArrayOf(-.91f,.93f,.93f,-.91f)
        for ((i,x) in clipped.withIndex()) {
            pcm[2*(first-1+i)] = x
            pcm[2*(first-1+i)+1] = x*-.5f
        }
        val raw = pcm.copyOf()
        val h = checkNotNull(PlaybackHeadroom.prepare(pcm))
        assertArrayEquals(raw,pcm,0f)
        assertEquals(1f,interpolateFusionSample(pcm,pcm.size/2,first,.5f,0),0f)
        assertTrue(h.correctedMs in 2..160)
        assertTrue(h.minimum < .90f)
        for (f in first-2..first+2) for (j in 0..80) {
            val fraction = j/80f
            val mult = h.at(f,fraction)
            val l = interpolateFusionSample(pcm,pcm.size/2,f,fraction,0,mult)
            val r = interpolateFusionSample(pcm,pcm.size/2,f,fraction,1,mult)
            assertTrue(abs(l)<.955f)
            assertEquals(-.5f*l,r,1e-6f)
        }
        assertEquals(1f,h.at(0,0f),0f)
        assertEquals(1f,h.at(48_029,1f),0f)
        assertEquals(1f,h.at(32_011,.6f),0f)
    }

    @Test fun quietAndNominalAudioDoesNotPayAnEnvelopeOrChangeAtReplay() {
        assertNull(PlaybackHeadroom.prepare(FloatArray(2*48_000) { (.82*sin(.003*it)).toFloat() }))
        val pcm=FloatArray(2*48_000) { if (it==29154) .995f else .22f }
        val offer = FusionOffer(FusionTimeline(4_000_000L,5_000_000L,900_000L,1_000_000L,120.0,120.0,1),pcm)
        offer.prepareOutput()
        assertNotNull(offer.outputGain)
        assertSame(offer.outputGain,offer.reviewedStandard().outputGain)
        assertEquals(.995f,pcm[29154],0f)
    }
}
