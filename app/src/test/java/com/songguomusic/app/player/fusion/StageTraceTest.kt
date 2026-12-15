package com.songguomusic.app.player.fusion

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StageTraceTest {
    @get:Rule val root = TemporaryFolder()
    private val dir get() = File(root.root, "mix")
    private val key = "a".repeat(64)
    private val time = FusionTimeline(1_000_000,1_800_000,700_000,1_000_000,0.0,0.0,0,nativeSplitUs=500_000)
    private val pcm = FloatArray(96_000) { .32f }
    private val trace = StageTrace(120,ByteArray(40*8) { (it*2+1).toByte() })
    private val cues get() = File(dir,"$key.cues")
    private fun open() = FusionDiskCache(dir).apply { setLimitMb(1) }

    @Test fun onlyAudibleRenderingCanDriveTheStageEvenWithDecoderLookahead() {
        val port = FusionPort()
        port.lengthMs=1000
        port.renderedMs=995
        port.activeTrace=trace
        port.mixing=true
        port.state="rendering"
        assertNull(port.audibleStage())
        port.audibleMs=270
        val bridge = checkNotNull(port.audibleStage())
        assertSame(trace,bridge.trace)
        assertEquals(270L,bridge.audibleMs)
        port.activeTrace=null
        assertNull(checkNotNull(port.audibleStage()).trace)
        port.audibleMs=1000
        assertNull(port.audibleStage())
        port.audibleMs=750
        port.state="flushed"
        assertNull(port.audibleStage())
        port.state="rendering"
        port.mixing=false
        assertNull(port.audibleStage())
    }

    @Test fun signalFollowsRealDeckGainAndThePrintedEnergyIncludingLastShortFrame() {
        val first=4800
        val count=2033
        val meter=StageMeter(count)
        val dry=FloatArray((first+count)*2)
        for(i in 0 until count){
            val l=if(i<960) .25 else 0.0
            val r=if(i in 960..1919) .125 else 0.0
            for(ch in 0..1){
                dry[(first+i)*2+ch]=(l+r).toFloat()
                if(i%8==0){
                    meter.sample(i,ch,0,.6f,0f,0f,0f)
                    meter.sample(i,ch,1,0f,0f,0f,.3f)
                    meter.balance(i,l,r)
                }
            }
        }
        val copy = dry.copyOf()
        val stage=meter.finish(dry,first,null)
        val data=stage.data.map { it.toInt() and 255 }
        assertEquals(100,stage.firstMs)
        assertEquals(24,data.size)
        assertEquals(219,data[0])
        assertEquals(0,data[3])
        assertEquals(0,data[8])
        assertEquals(201,data[11])
        assertEquals(data[0],data[6])
        assertEquals(data[11],data[14])
        assertTrue(data.drop(16).all { it==0 })
        assertEquals(listOf(0,0,0,201,0,0), stage.vocalLevels?.map { it.toInt() and 255 })
        assertArrayEquals(copy,dry,0f)
    }

    @Test fun optionalDeckCuesSurviveColdReuseWithoutChangingAnyAudioBytes() {
        val vocals = ByteArray(trace.data.size/4) { (it*7).toByte() }
        val extended = StageTrace(trace.firstMs,trace.data,vocals)
        val audio = File(dir,"$key.aimix")
        open().write(key,FusionOffer(time,pcm,trace=trace),ai=true)
        val oldBytes = audio.readBytes()
        val oldCues = cues.readBytes()
        open().write(key,FusionOffer(time,pcm,trace=extended),ai=true)
        assertArrayEquals(oldBytes,audio.readBytes())
        val restored = checkNotNull(open().read(key,ai=true)?.trace)
        assertArrayEquals(trace.data,restored.data)
        assertArrayEquals(vocals,restored.vocalLevels)
        cues.writeBytes(cues.readBytes().apply { this[lastIndex-4]++ })
        val damaged = checkNotNull(open().read(key,ai=true))
        assertNull(damaged.trace)
        assertArrayEquals(pcm,damaged.samples,0f)
        cues.writeBytes(oldCues)
        val legacy = checkNotNull(open().read(key,ai=true)?.trace)
        assertArrayEquals(trace.data,legacy.data)
        assertNull(legacy.vocalLevels)
    }

    @Test fun optionalMetadataHasItsOwnChecksumAndBindingToThePrintedMix() {
        open().write(key,FusionOffer(time,pcm,trace=trace),ai=true)
        assertTrue(cues.exists())
        val restored=checkNotNull(open().read(key,ai=true))
        assertArrayEquals(pcm,restored.samples,0f)
        assertEquals(trace.firstMs,restored.trace?.firstMs)
        assertArrayEquals(trace.data,restored.trace?.data)
        val raw=cues.readBytes()
        cues.writeBytes(raw.copyOf().apply { this[10]++ })
        val fallback=checkNotNull(open().read(key,ai=true))
        assertNull(fallback.trace)
        assertArrayEquals(pcm,fallback.samples,0f)
        val other=FloatArray(96_000){.05f}
        open().write(key,FusionOffer(time,other,trace=trace),ai=true)
        cues.writeBytes(raw)
        val rebound=checkNotNull(open().read(key,ai=true))
        assertNull(rebound.trace)
        assertArrayEquals(other,rebound.samples,0f)
        assertFalse(cues.exists())
    }

    @Test fun invalidSpansLegacyEntriesAndStandardPrintsDoNotExposeStageData() {
        val cache=open()
        cache.write(key,FusionOffer(time,pcm,trace=trace))
        assertFalse(cues.exists())
        assertNull(checkNotNull(cache.read(key)).trace)
        for(t in listOf(null,StageTrace(-1,trace.data),StageTrace(600,trace.data),StageTrace(0,ByteArray(15)))){
            cache.write(key,FusionOffer(time,pcm,trace=t),ai=true)
            assertFalse(cues.exists())
            assertNull(checkNotNull(cache.read(key,ai=true)).trace)
        }
        cache.write(key,FusionOffer(time,pcm,trace=trace),ai=true)
        cache.setLimitMb(0)
        assertFalse(cues.exists())
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }
}
