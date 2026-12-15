package com.songguomusic.app.player.fusion

import org.junit.Assert.*
import org.junit.Test
import com.songguomusic.app.ai.StemSignal

class StemTransferTest {
    @Test fun oneReadingBufferAndTwoInputsAreEnough() {
        for (pipeline in listOf(false,true)) for (count in 1..10) {
            val slots = Array(2){FloatArray(1)}
            var sent=0
            var read=0
            var done=0
            assertTrue(StemBlocks.transfer(count,pipeline,{true},
                { i ->
                    assertEquals(sent++,i)
                    assertEquals(i,read)
                    assertTrue(i-done in 0..1)
                    slots[i%2].also { it[0]=i.toFloat() }
                },
                { assertEquals(done,read++); assertEquals(read,sent) },
                { i,pcm ->
                    assertEquals(i,done++)
                    assertEquals(i.toFloat(),pcm[0],0f)
                    assertEquals(if(pipeline) minOf(i+2,count) else i+1,sent)
                    true
                }))
            assertEquals(count,done)
        }
    }

    @Test fun cancelledOutputNeverReachesDiskOrQueuesTheNextBlock() {
        var sent=0
        var valid=true
        assertFalse(StemBlocks.transfer(6,true,{valid},
            { sent++;FloatArray(1) },{valid=false},{ _,_ -> error("stale result") }))
        assertEquals(1,sent)
        var consumed=0
        assertFalse(StemBlocks.transfer(6,true,{true},{FloatArray(1)},{},
            { i,_ -> consumed++;i<2 }))
        assertEquals(3,consumed)
    }

    @Test fun reusingInputDoesNotLeakThePreviousClip() {
        val pcm=FloatArray(2*StemSignal.INPUT+396){ (it%67-33)/40f }
        val buffer=FloatArray(StemBlocks.COUNT){ Float.NaN }
        for (pos in listOf(0,198)) {
            assertSame(buffer,StemSignal.segment(pcm,pos,buffer))
            assertArrayEquals(StemSignal.segment(pcm,pos),buffer,0f)
        }
    }

    @Test fun fastCoreThreadPolicyUsesSixOnAllBigEightCoreAndFourOnBigLittle() {
        val snapdragon8Elite = intArrayOf(3532800, 3532800, 3532800, 3532800, 3532800, 3532800, 4320000, 4320000)
        assertEquals(6, stemWorkerThreadCount(8, snapdragon8Elite))
        val bigLittle = intArrayOf(1804800, 1804800, 1804800, 1804800, 2803200, 2803200, 2803200, 3187200)
        assertEquals(4, stemWorkerThreadCount(8, bigLittle))
        assertEquals(4, stemWorkerThreadCount(8, null))
        assertEquals(3, stemWorkerThreadCount(6, null))
        assertEquals(2, stemWorkerThreadCount(4, null))
        assertEquals(2, stemWorkerThreadCount(2, null))
    }

    @Test fun reusableDigestScratchMatchesDefaultDigest() {
        val data = FloatArray(StemBlocks.COUNT) { ((it % 251) - 125) / 200f }
        val scratch = ByteArray(StemBlocks.BLOCK)
        assertEquals(
            StemBlocks.digest(data, "h2-test"),
            StemBlocks.digest(data, "h2-test", scratch),
        )
    }
}