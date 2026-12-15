package com.songguomusic.app.player.fusion

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class FusionAudioSinkTest {
    private val port = FusionPort()
    private var clock = 0L
    private var blockOnce = false
    private val writes = mutableListOf<Pair<Long, Int>>()
    private var firstSample = 0
    private var captured: ByteBuffer? = null
    private val configuredFormats = mutableListOf<Format>()
    private val output = Proxy.newProxyInstance(
        AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java),
    ) { _, method, args ->
        when (method.name) {
            "configure" -> {
                configuredFormats.add((args!![0] as AudioSink.AudioSinkConfig).format)
                Unit
            }
            "flush", "setOutputStreamOffsetUs", "handleDiscontinuity" -> Unit
            "getCurrentPositionUs" -> clock
            "handleBuffer" -> {
                val b = args!![0] as ByteBuffer
                firstSample = b.getShort(b.position()).toInt()
                val n = if (blockOnce) 4 else b.remaining()
                writes.add((args[1] as Long) to n)
                captured?.put(b.duplicate().apply { limit(position() + n) })
                b.position(b.position() + n)
                (!blockOnce).also { blockOnce = false }
            }
            else -> error("Unexpected call " + method.name)
        }
    } as AudioSink
    private val pcm = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setChannelCount(2).setSampleRate(48000).setPcmEncoding(C.ENCODING_PCM_16BIT).build()
    private val sink = FusionAudioSink(output, port).apply {
        configure(AudioSink.AudioSinkConfig.Builder(pcm).build())
    }

    private fun input(ms: Int) =
        ByteBuffer.allocateDirect(ms * 48 * 4).order(ByteOrder.nativeOrder())

    private fun intro(rate: Int=48000) = DeckPickup(4200L,rate,FloatArray(48000){.23f},
        FloatArray(24000){.10f},118.0,112.0,.052,2100L)

    @Test fun restsDoNotDiscardTheNativeRatePickupOrReplaceAnUnmatchedRecording() {
        val first=1600*96
        val tail=FloatArray(12*96000) { if (it<10*96000) .15f else .0f }
        val head=FloatArray(12*96000) { if (it<first) .0f else .10f }
        val a=TrackClip(tail,112.0,124.0,44100,false)
        val b=TrackClip(head,.0,150.0,48000,false)
        val plan=checkNotNull(DeckPickup.prepare(a,b,124_000_000,5400))
        port.pickup.set(plan)
        repeat(80) { i ->
            val silent=input(20)
            assertTrue(sink.handleBuffer(silent,i*20_000L,1))
        }
        assertEquals("checking",port.pickupStatus)
        assertEquals(0,firstSample)
        repeat(210) { i ->
            val tone=input(20)
            while (tone.hasRemaining()) tone.putShort(3277)
            tone.flip()
            assertTrue(sink.handleBuffer(tone,(i+80)*20_000L,1))
            if (i==96) assertTrue(firstSample>3350)
        }
        assertEquals(plan.print,port.pickupPrint)
        assertEquals(3277,firstSample)
        assertEquals(5800*48*4,writes.sumOf { it.second })
    }

    @Test fun independentDeckChecksPcmAndRetriesTheExactSamePacketOnlyOnce() {
        val plan=intro()
        port.pickup.set(plan)
        val b = input(600)
        repeat(b.capacity()/2) { b.putShort(3277) }
        b.flip()
        val got=input(600)
        captured=got
        blockOnce=true
        assertFalse(sink.handleBuffer(b,0,1))
        assertEquals(0,port.pickupFrames)
        assertEquals(0,b.position())
        assertTrue(sink.handleBuffer(b,0,1))
        assertEquals(b.capacity(),got.position())
        assertEquals(plan.print,port.pickupPrint)
        assertEquals(24000,port.pickupFrames)
        assertEquals("complete",port.pickupStatus)
        assertEquals(3277,got.getShort(0).toInt())
        assertEquals(7536.0,got.getShort(12000*4).toDouble(),1.0)
        assertEquals(3277,got.getShort(23999*4).toInt())
        for (frame in 24000 until 28800) assertEquals(3277,got.getShort(frame*4).toInt())
        assertFalse(port.mixing)
        assertEquals(0,port.acceptedFrames)
        clock=420000L
        assertEquals(clock,sink.getCurrentPositionUs(false))
        sink.flush()
        assertEquals(0,port.pickupFrames)
    }

    @Test fun independentDeckRejectsADifferentRecordingOrASeekBeforeOpening() {
        port.pickup.set(intro())
        val b=input(150)
        repeat(b.capacity()/2) { b.putShort(-3277) }
        b.flip()
        assertTrue(sink.handleBuffer(b,0,1))
        assertEquals(-3277,firstSample)
        assertEquals("mismatch",port.pickupStatus)
        assertEquals(0,port.pickupFrames)
        assertNull(port.pickup.get())
        sink.flush()
        b.clear()
        repeat(b.capacity()/2) { b.putShort(3277) }
        b.flip()
        assertTrue(sink.handleBuffer(b,0,1))
        assertEquals(3277,firstSample)
        assertEquals(0,port.pickupFrames)
    }

    @Test fun armingTheNextBridgeDoesNotCutTheEndOfAnActivePickup() {
        val plan=intro()
        port.pickup.set(plan)
        fun packet()=input(300).apply {
            repeat(capacity()/2) { putShort(3277) }
            flip()
        }
        assertTrue(sink.handleBuffer(packet(),0,1))
        assertEquals("accepted",port.pickupStatus)
        assertEquals(14400,port.pickupFrames)
        arm()
        val next=port.offered.get()
        val rest=packet()
        val got=input(300)
        captured=got
        blockOnce=true
        assertFalse(sink.handleBuffer(rest,300000,1))
        assertEquals(14400,port.pickupFrames)
        assertTrue(sink.handleBuffer(rest,300000,1))
        assertEquals(24000,port.pickupFrames)
        assertEquals("complete",port.pickupStatus)
        assertEquals(7536.0,got.getShort(0).toDouble(),1.0)
        assertEquals(3277,got.getShort(9599*4).toInt())
        assertEquals(3277,got.getShort(13400*4).toInt())
        assertTrue(next===port.offered.get())
        assertTrue(port.acceptedFrames==0 && !port.mixing)
        captured=null
        assertTrue(sink.handleBuffer(packet(),600000,1))
        assertTrue(sink.handleBuffer(packet(),900000,1))
        assertNull(port.offered.get())
        assertTrue(port.mixing)
    }

    @Test fun independentDeckAbortsOnTimestampGapAndKeepsTheDryBuffer() {
        port.pickup.set(intro())
        val b=input(20)
        repeat(b.capacity()/2) { b.putShort(3277) }
        b.flip()
        assertTrue(sink.handleBuffer(b,0,1))
        assertEquals(960,port.pickupFrames)
        b.rewind()
        assertTrue(sink.handleBuffer(b,120000,1))
        assertEquals(3277,firstSample)
        assertEquals(960,port.pickupFrames)
        assertEquals("discontinuity",port.pickupStatus)
    }

    // At 120 BPM: A's last 16 seconds become 12, B's first 8 become 4.
    private fun arm() {
        val t = FusionTimeline(1_000_000, 17_000_000, 8_000_000, 16_000_000, 120.0, 120.0)
        assertTrue(t.valid)
        port.offered.set(FusionOffer(t, FloatArray(16 * 48000 * 2) { .5f }))
    }

    // A has 27 s left at the audible handover. B is already at 22 s there.
    // The 20 s bridge consumes 39 s of A and 30 s of B on the decoder clock.
    private fun armEarly() {
        val t = FusionTimeline(120_000_000,159_000_000,30_000_000,20_000_000,
            120.0,120.0,early=true)
        assertTrue(t.valid)
        val source = FloatArray(20 * 96_000) { i ->
            when {
                i < 12 * 96_000 -> .25f
                i < 12 * 96_000 + 48_000 -> .5f
                else -> .75f
            }
        }
        port.offered.set(FusionOffer(t,source))
    }

    @Test fun earlyHandoverReachesNextPeriodReadThresholdBeforeRunningOutOfAudio() {
        val origin = 310_000_000L
        sink.setOutputStreamOffsetUs(origin)
        armEarly()
        val packet = input(100)
        var frames = 0
        fun feed(pts: Long) {
            packet.clear()
            val before = writes.size
            assertTrue(sink.handleBuffer(packet,origin+pts,1))
            assertFalse(packet.hasRemaining())
            assertEquals(before+1,writes.size)
            val (writtenUs,bytes) = writes.last()
            assertEquals(origin+120_000_000L+(frames*1e6/48000).roundToLong(),writtenUs)
            frames += bytes/4
        }
        // Withhold all B packets until A is consumed and Media3 can read the
        // next period. The sink must have queued sound beyond the title change.
        repeat(390) { feed(120_000_000L+it*100_000L) }
        assertEquals(12 * 48_000 + 24_000,frames)
        assertEquals(-1L, port.audibleMs) // 12.5s written, no output-clock evidence yet.
        assertEquals(16384,firstSample)
        val next = origin+159_000_000L
        val queuedEnd = origin+120_000_000L+frames*1_000_000L/48_000
        clock = queuedEnd-500_001L
        assertEquals(origin+131_999_999L,sink.getCurrentPositionUs(false))
        assertEquals(11_999L, port.audibleMs)
        assertTrue(next-sink.getCurrentPositionUs(false)>10_000_000L)
        assertEquals(27_000_001L,port.consumedAheadUs)
        assertTrue(port.needsSource(27_000_001L))
        assertFalse(port.needsSource(36_000_000L))
        clock++
        assertEquals(next+22_000_000L,sink.getCurrentPositionUs(false))
        assertEquals(12_000L, port.audibleMs)
        assertTrue(next-sink.getCurrentPositionUs(false)<=10_000_000L)
        assertEquals(0L,port.consumedAheadUs)
        assertFalse(port.needsSource(4_000_000L))
        assertEquals(0,port.joins)

        sink.setOutputStreamOffsetUs(next)
        repeat(300) { feed(159_000_000L+it*100_000L) }
        assertEquals(24575,firstSample)
        assertEquals(20 * 48_000,frames)
        assertTrue(port.mixing)
        clock = origin+140_000_000L
        repeat(2) { assertEquals(next+30_000_000L,sink.getCurrentPositionUs(false)) }
        assertEquals(1,port.joins)
        assertFalse(port.mixing)
        feed(189_000_000L)
        assertEquals(0,firstSample)
        assertEquals(20 * 48_000 + 4800,frames)
        clock += 100_000L
        assertEquals(next+30_100_000L,sink.getCurrentPositionUs(false))
    }

    @Test fun loadControlForwardsPlayerLifecycleAndBufferPolicyIncludingJavaDefaults() {
        val api = androidx.media3.exoplayer.LoadControl::class.java
        val methods = api.declaredMethods.filter { it.name in setOf("onPrepared","onTracksSelected","onStopped",
            "onReleased","getAllocator","getBackBufferDurationUs","retainBackBufferFromKeyframe",
            "shouldStartPlayback","shouldContinueLoading","shouldContinuePreloading") &&
            // Media3 1.11 calls the Parameters overload for track changes.
            (it.name != "onTracksSelected" || it.parameterCount==3) &&
            it.parameterTypes.firstOrNull()?.let { c -> c.simpleName in setOf("PlayerId","Parameters") } == true }
        assertEquals(10,methods.size)
        for (method in methods) {
            val impl = FusionLoadControl::class.java.getMethod(method.name,*method.parameterTypes)
            assertEquals(method.name,FusionLoadControl::class.java,impl.declaringClass)
        }
    }

    @Test fun unplayedSourceExcludesTheConsumedPartOfAnEarlyTail() {
        // On-device: 161.194 s loaded, 142.577 s playing, decoder at EOF
        // of this range. Waiting for a 15 s low watermark stalls forever.
        assertFalse(port.needsSource(18_617_000L))
        port.mixing = true
        port.consumedAheadUs = 18_617_000L
        assertTrue(port.needsSource(18_617_000L))
        assertFalse(port.needsSource(26_617_000L))
        sink.flush()
        assertEquals(0L,port.consumedAheadUs)
        assertFalse(port.needsSource(18_617_000L))
    }

    @Test fun flushingDuringEarlyHandoverDiscardsTheTransferAndItsTimeSaving() {
        armEarly()
        // Joining 4 s into the bridge still leaves enough time to drain A.
        assertTrue(sink.handleBuffer(input(35_000),124_000_000L,1))
        assertEquals(4000L,port.enteredMs)
        assertEquals(124_000_000L to (8500*48*4),writes.last())
        clock = 132_125_000L
        assertEquals(181_125_000L,sink.getCurrentPositionUs(false))
        assertEquals(12_125L, port.audibleMs)
        assertTrue(port.mixing)
        sink.flush()
        assertEquals(-1L, port.audibleMs)
        assertFalse(port.mixing)
        clock = 130_000_000L
        assertEquals(clock,sink.getCurrentPositionUs(false))
        // A seek here leaves only 2.5 s of output to consume 29 s of input.
        // The ordinary decoder must continue without starting a partial mix.
        armEarly()
        assertTrue(sink.handleBuffer(input(100),clock,1))
        assertFalse(port.mixing)
        assertEquals(clock to (100*48*4),writes.last())
        assertEquals(0,firstSample)
        assertEquals(0,port.joins)
    }

    @Test fun freeTimeEarlyReleasePrimesBOnceAcrossActualPeriodChange() {
        val t=FusionTimeline(20_000_000L,38_000_000L,7_000_000L,9_500_000L,
            .0,.0,0,nativeSplitUs=6_100_000L,early=true)
        assertTrue(t.valid)
        val offer=FusionOffer(t,FloatArray(912_000) { .15f })
        port.offered.set(offer)
        val packet=input(100)
        fun feed(start:Long, count:Int) {
            repeat(count) {
                packet.clear()
                assertTrue(sink.handleBuffer(packet,start+100_000L*it,1))
                assertFalse(packet.hasRemaining())
            }
        }
        feed(t.startUs,180)
        assertEquals(6600*48*4,writes.sumOf { it.second })
        clock=t.startUs+t.splitUs-1
        assertEquals(clock,sink.getCurrentPositionUs(false))
        assertTrue(t.durationUs-clock>10_000_000)
        clock++
        assertEquals(41_600_000L,sink.getCurrentPositionUs(false))
        assertEquals(6100L,port.audibleMs)
        assertEquals(0,port.joins)
        sink.setOutputStreamOffsetUs(t.durationUs)
        feed(t.durationUs,70)
        assertEquals(9500*48*4,writes.sumOf { it.second })
        clock=t.startUs+t.lengthUs
        repeat(2) { assertEquals(45_000_000L,sink.getCurrentPositionUs(false)) }
        assertEquals(1,port.joins)
        assertEquals(offer.printId,port.acceptedPrint)
        feed(t.durationUs+t.resumeUs,1)
        assertEquals(clock,writes.last().first)
        assertEquals(0,firstSample)
    }

    @Test fun nativeBridgeAdvancesTrackOnceAtMeasuredSplitAndReturnsDry() {
        val t = FusionTimeline(20_000_000L, 24_000_000L, 4_000_000L, 5_000_000L,
            0.0, 0.0, 0, nativeSplitUs = 2_350_000L)
        val print = FusionOffer(t, FloatArray(5 * 96_000) { .2f })
        port.offered.set(print)
        repeat(80) { i -> assertTrue(sink.handleBuffer(input(100), 20_000_000L + i * 100_000L, 1)) }
        assertEquals(5 * 48_000 * 4, writes.sumOf { it.second })
        assertEquals(print.printId, port.acceptedPrint)
        assertEquals(5 * 48_000, port.acceptedFrames)
        clock = 22_349_999L
        assertEquals(clock, sink.getCurrentPositionUs(false))
        clock++
        assertEquals(25_350_000L, sink.getCurrentPositionUs(false))
        assertTrue(port.mixing)
        clock = 25_000_000L
        assertEquals(28_000_000L, sink.getCurrentPositionUs(false))
        assertEquals(1, port.joins)
        assertFalse(port.mixing)
        assertTrue(sink.handleBuffer(input(100), 28_000_000L, 1))
        assertEquals(25_000_000L, writes.last().first)
        assertEquals(print.printId, port.acceptedPrint)
        assertEquals(5 * 48_000, port.acceptedFrames)
    }

    @Test fun retryDrainsOnlyRemainingPcmAndFlushRestoresOriginalClock() {
        arm()
        val original = input(100)
        val id = port.offered.get()!!.printId
        blockOnce = true
        assertFalse(sink.handleBuffer(original, 1_000_000, 1))
        assertEquals(0, original.position())
        assertEquals(0, port.acceptedPrint)
        assertEquals(0, port.acceptedFrames)
        assertTrue(sink.handleBuffer(original, 1_000_000, 1))
        assertEquals(id, port.acceptedPrint)
        assertEquals(75 * 48, port.acceptedFrames)
        assertFalse(original.hasRemaining())
        assertEquals(listOf(1_000_000L to 4, 1_000_000L to (75 * 48 * 4 - 4)), writes)
        assertEquals(16384, firstSample)
        sink.flush()
        assertEquals(0, port.acceptedFrames)
        assertEquals(0, port.acceptedPrint)
        assertFalse(port.mixing)
        assertTrue(sink.handleBuffer(input(100), 2_000_000, 1))
        assertEquals(2_000_000L to (100 * 48 * 4), writes.last())
        assertEquals(0, firstSample)
        assertEquals(0, port.joins)
    }

    @Test fun enteringEightSecondsLateDoesNotReplayTheRampOrIntro() {
        arm()
        assertTrue(sink.handleBuffer(input(8000), 9_000_000, 1))
        assertEquals(8000L, port.enteredMs)
        assertEquals(0, firstSample)
        assertEquals(9_000_000L to (4000 * 48 * 4), writes.last())
        clock = 9_500_000
        assertEquals(clock, sink.getCurrentPositionUs(false))
        sink.setOutputStreamOffsetUs(17_000_000)
        assertTrue(sink.handleBuffer(input(8000), 17_000_000, 1))
        assertEquals(16384, firstSample)
        clock = 13_000_000
        assertEquals(21_000_000L, sink.getCurrentPositionUs(false))
        clock = 17_000_000
        assertEquals(25_000_000L, sink.getCurrentPositionUs(false))
        assertEquals(1, port.joins)
    }

    @Test fun twoConsecutiveJoinsCarryDebtExactlyOnceOnOneSink() {
        for (i in 0L..1L) {
            val origin = i * 25_000_000L
            val debt = i * 8_000_000L
            val t = FusionTimeline(9_000_000, 25_000_000, 8_000_000, 16_000_000, 120.0, 120.0)
            port.offered.set(FusionOffer(t, FloatArray(16 * 48000 * 2) { .42f }))
            assertTrue(sink.handleBuffer(input(16000), origin + t.startUs, 1))
            assertEquals(origin + t.startUs - debt, writes.last().first)
            sink.setOutputStreamOffsetUs(origin + t.durationUs)
            assertTrue(sink.handleBuffer(input(8000), origin + t.durationUs, 1))
            clock = origin + t.startUs + t.lengthUs - debt
            assertEquals(origin + t.durationUs + t.resumeUs, sink.getCurrentPositionUs(false))
            assertEquals(i.toInt()+1, port.joins)
            assertFalse(port.mixing)
        }
    }

    @Test fun lateOfferWaitsForRetryAndCannotStealTheLastHalfSecond() {
        val raw = input(100)
        blockOnce = true
        assertFalse(sink.handleBuffer(raw, 9_000_000, 1))
        arm()
        assertTrue(sink.handleBuffer(raw, 9_000_000, 1))
        assertFalse(port.mixing)
        assertTrue(sink.handleBuffer(input(100), 12_500_000, 1))
        assertFalse(port.mixing)
        assertEquals("late", port.state)
        assertEquals(0, port.joins)
    }

    @Test fun unexpectedTrimCancelsBufferedMixAndReturnsToDecoderClock() {
        arm()
        assertTrue(sink.handleBuffer(input(100), 1_000_000, 1))
        assertTrue(port.mixing)
        val trimmed = pcm.buildUpon().setEncoderDelay(1024).build()
        sink.configure(AudioSink.AudioSinkConfig.Builder(trimmed).build())
        assertFalse(port.mixing)
        assertFalse(port.playable)
        clock = 19_000_000
        assertEquals(clock, sink.getCurrentPositionUs(false))
        assertTrue(sink.handleBuffer(input(100), clock, 1))
        assertEquals(clock to (100 * 48 * 4), writes.last())
        assertEquals(0, port.joins)
    }

    @Test fun joinOnceWhenAudibleThenPassOriginalPcmWithShiftedTimestamp() {
        arm()
        assertTrue(sink.handleBuffer(input(100), 0, 1))
        assertEquals(0, firstSample)
        assertTrue(sink.handleBuffer(input(16000), 1_000_000, 1))
        sink.setOutputStreamOffsetUs(17_000_000)
        assertTrue(sink.handleBuffer(input(8000), 17_000_000, 1))
        assertEquals(13_000_000L to (4 * 48000 * 4), writes.last())
        assertTrue(port.mixing)
        assertEquals(0, port.joins)
        clock = 17_000_000
        repeat(2) { assertEquals(25_000_000L, sink.getCurrentPositionUs(false)) }
        assertEquals(1, port.joins)
        assertFalse(port.mixing)
        assertTrue(sink.handleBuffer(input(100), 25_000_000, 1))
        assertEquals(17_000_000L to (100 * 48 * 4), writes.last())
        assertEquals(0, firstSample)
        sink.flush()
        assertEquals(clock, sink.getCurrentPositionUs(false))
    }

    @Test fun tempoRampUsesOneFrameClockAcrossCodecPacketsAndMidBridgeSeeks() {
        val t = FusionTimeline(1_000_000, 26_000_000, 10_000_000, 21_215_479, 85.0, 96.0)
        assertTrue(t.valid)
        val source = FloatArray(2 * (t.lengthUs * .048).roundToInt()) {
            ((it / 2) % 113 - 56) / 64f
        }
        val packet = ByteBuffer.allocateDirect(1024 * 4).order(ByteOrder.nativeOrder())
        for (rate in listOf(44100, 48000, 96000)) {
            sink.configure(AudioSink.AudioSinkConfig.Builder(pcm.buildUpon().setSampleRate(rate).build()).build())
            for (start in listOf(990_000L, 9_000_000L)) {
                sink.flush()
                sink.setOutputStreamOffsetUs(0)
                port.offered.set(FusionOffer(t, source))
                val entry = t.Entry(start)
                val head = ((entry.sourceStart - start) * rate / 1e6).roundToInt()
                val bridge = ((t.startUs + t.lengthUs - entry.bridgeStart) * rate / 1e6).roundToInt()
                var emitted = 0
                fun feed(origin: Long, frames: Int) {
                    var read = 0
                    while (read < frames) {
                        val size = minOf(1024, frames-read)
                        packet.clear()
                        packet.limit(size * 4)
                        val pts = origin + (read * 1e6 / rate).roundToLong()
                        val before = writes.size
                        assertTrue(sink.handleBuffer(packet, pts, 1))
                        assertFalse(packet.hasRemaining())
                        if (writes.size > before) {
                            val frame = emitted-head
                            // Only the late-entry and decoder-return envelopes
                            // may deviate from the exact prepared samples.
                            if (frame >= rate/25 && frame < bridge-(t.returnUs*rate/1e6).roundToInt()) {
                                val at = (entry.bridgeStart-t.startUs)*.048 + frame*(48000.0/rate)
                                val base = at.toInt()
                                val v = interpolateFusionSample(source, source.size / 2, base, (at - base).toFloat(), 0)
                                assertEquals((v*32767).roundToInt(), firstSample)
                                assertEquals(start+(emitted*1e6/rate).roundToLong(), writes.last().first)
                            }
                            emitted += writes.last().second / 4
                        }
                        read += size
                    }
                }
                feed(start, ((t.durationUs-start)*rate/1e6).roundToInt())
                sink.setOutputStreamOffsetUs(t.durationUs)
                val tail = rate/100
                feed(t.durationUs, 10*rate+tail)
                assertEquals("rate=$rate start=$start", head + bridge + tail, emitted)
                clock = t.startUs + t.lengthUs + entry.shiftUs
                assertEquals(t.durationUs + t.resumeUs, sink.getCurrentPositionUs(false))
                assertFalse(port.mixing)
            }
        }
    }

    // A period duration read through Player.duration loses its sub-millisecond
    // remainder. The decoder still reports the exact offset of the B stream.
    // A non-zero phase simulates a different codec/analysis sample alignment.
    private fun renderExit(
        rate: Int, offsetUs: Long, packet: Int, phase: Double, resumeUs: Long = 1_000_000L,
    ): ShortArray {
        sink.flush()
        sink.configure(AudioSink.AudioSinkConfig.Builder(pcm.buildUpon().setSampleRate(rate).build()).build())
        val origin = 3_123_456L
        val t = FusionTimeline(1_000_000L, 2_000_000L, resumeUs, 1_000_000L,
            0.0, 0.0, 0, nativeSplitUs = 650_000L)
        val resume = (resumeUs * rate / 1e6).roundToInt()
        val next = origin + t.durationUs + offsetUs
        val trace = ByteBuffer.allocate((rate + 2048) * 4).order(ByteOrder.nativeOrder())
        captured = trace
        val hz = 250.0
        val bridge = FloatArray(48_000 * 2) {
            val sign = if (it % 2 == 0) 1 else -1
            (sign * .6 * sin(2 * PI * hz * (it / 2) / 48000 + phase)).toFloat()
        }
        port.offered.set(FusionOffer(t, bridge))
        sink.setOutputStreamOffsetUs(origin)
        assertTrue(sink.handleBuffer(ByteBuffer.allocateDirect(rate * 4).order(ByteOrder.nativeOrder()),
            origin + t.startUs, 1))
        sink.setOutputStreamOffsetUs(next)
        val raw = ByteBuffer.allocateDirect(packet * 4).order(ByteOrder.nativeOrder())
        var sent = 0
        while (sent < resume + 512) {
            val count = minOf(resume + 512 - sent, packet)
            raw.clear()
            repeat(count) {
                val v = (32767 * .6 * sin(2 * PI * hz * (sent + it - resume) / rate)).roundToInt()
                raw.putShort(v.toShort()).putShort((-v).toShort())
            }
            raw.flip()
            val pts = next + sent * 1_000_000L / rate
            val retry = sent <= resume && sent + count >= resume
            if (retry) {
                blockOnce = true
                assertFalse(sink.handleBuffer(raw, pts, 1))
                assertEquals(if (sent == resume) 4 else 0, raw.position())
            }
            assertTrue(sink.handleBuffer(raw, pts, 1))
            if (retry) assertEquals(writes[writes.lastIndex - 1].first, writes.last().first)
            sent += count
        }
        captured = null
        trace.flip()
        val actual = ShortArray(trace.remaining() / 2)
        trace.asShortBuffer().get(actual)
        assertEquals("rate=$rate", 2 * (rate + 512), actual.size)
        clock = origin + t.startUs + t.lengthUs
        repeat(2) { assertEquals(next + t.resumeUs, sink.getCurrentPositionUs(false)) }
        assertFalse(port.mixing)
        clock += 10_000L
        assertEquals(next + t.resumeUs + 10_000L, sink.getCurrentPositionUs(false))
        return actual
    }

    @Test fun decoderPeriodRemainderCannotReplayAPartOfTheIncomingSong() {
        for (rate in listOf(44_100, 48_000, 96_000)) {
            val actual = renderExit(rate, 687L, 1024, 0.0)
            for (i in -12..511) {
                val value = (32767 * .6 * sin(2 * PI * 250 * i / rate)).roundToInt()
                assertTrue(abs(actual[2 * (rate + i)] - value) <= 2)
                assertTrue(abs(actual[2 * (rate + i) + 1] + value) <= 2)
            }
        }
    }

    @Test fun exitTracksRealDecoderAcrossPacketBoundariesAndSinkRetries() {
        // 48 kHz, end precisely on a packet boundary, then part way into
        // an odd-sized packet. Neither case can rely on a same-packet fade.
        val aligned = renderExit(48_000, 0, 240, 1.1)
        val split = renderExit(48_000, 0, 191, 1.1)
        assertArrayEquals(aligned, split)
        val step = (47_000 until 48_010).maxOf { abs(aligned[it * 2] - aligned[it * 2 - 2]) }
        assertTrue("exit step $step", step < 750)
        assertEquals(0, aligned[96_000].toInt())
        assertEquals(0, aligned[96_001].toInt())
    }

    @Test fun fractionalRateCutNeverRoundsOneFrameTwiceBetweenPackets() {
        // A valid 48 kHz endpoint converted to 44.1 kHz sits next to a half
        // frame. The microsecond truncation of a packet PTS must not move it.
        val resume = 48_289L * 1_000_000 / 48_000
        val contiguous = renderExit(44_100, 623, 8192, .39, resume)
        val tiny = renderExit(44_100, 623, 71, .39, resume)
        assertArrayEquals(contiguous, tiny)
    }

    @Test fun twentyFourBitOutputClampsExtremeSamplesWithoutSignedWraparound() {
        val pcm24 = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(2).setSampleRate(48_000).setPcmEncoding(C.ENCODING_PCM_24BIT).build()
        val sink24 = FusionAudioSink(output, port).apply {
            configure(AudioSink.AudioSinkConfig.Builder(pcm24).build())
        }
        val t = FusionTimeline(1_000_000L, 2_000_000L, 600_000L, 1_000_000L, 0.0, 0.0, 0, nativeSplitUs = 650_000L)
        assertTrue(t.valid)
        // Deliberately push > 1.0f / < -1.0f values to verify no 24-bit wraparound inversion.
        val hot = FloatArray(48_000 * 2) { if (it % 2 == 0) 1.25f else -1.25f }
        port.offered.set(FusionOffer(t, hot))
        val out = ByteBuffer.allocate(48_000 * 6).order(ByteOrder.nativeOrder())
        captured = out
        val packet = ByteBuffer.allocateDirect(48_000 * 6).order(ByteOrder.nativeOrder())
        assertTrue(sink24.handleBuffer(packet, 1_000_000L, 1))
        captured = null
        out.flip()
        val l = (out.get(0).toInt() and 0xff) or ((out.get(1).toInt() and 0xff) shl 8) or (out.get(2).toInt() shl 16)
        val r = (out.get(3).toInt() and 0xff) or ((out.get(4).toInt() and 0xff) shl 8) or (out.get(5).toInt() shl 16)
        assertEquals(8_388_607, l)
        assertEquals(-8_388_607, r)
    }

    @Test fun crossSampleRateBridgeDefersSinkConfigureUntilCompletionThenRestoresBitPerfectFormat() {
        val pairs = listOf(
            Triple(44_100, C.ENCODING_PCM_16BIT, 48_000 to C.ENCODING_PCM_16BIT),
            Triple(48_000, C.ENCODING_PCM_16BIT, 44_100 to C.ENCODING_PCM_16BIT),
            Triple(44_100, C.ENCODING_PCM_16BIT, 96_000 to C.ENCODING_PCM_24BIT),
        )
        for ((rateA, encA, targetB) in pairs) {
            val (rateB, encB) = targetB
            sink.flush()
            writes.clear()
            configuredFormats.clear()
            val fmtA = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setChannelCount(2).setSampleRate(rateA).setPcmEncoding(encA).build()
            val fmtB = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setChannelCount(2).setSampleRate(rateB).setPcmEncoding(encB).build()
            sink.configure(AudioSink.AudioSinkConfig.Builder(fmtA).build())
            assertEquals(1, configuredFormats.size)
            assertEquals(rateA, configuredFormats.last().sampleRate)

            val origin = 5_000_000L
            val resumeUs = 1_000_000L
            val t = FusionTimeline(1_000_000L, 2_000_000L, resumeUs, 1_000_000L,
                0.0, 0.0, 0, nativeSplitUs = 650_000L)
            val hz = 250.0
            val bridge = FloatArray(48_000 * 2) {
                val sign = if (it % 2 == 0) 1 else -1
                (sign * .55 * sin(2 * PI * hz * (it / 2) / 48_000.0)).toFloat()
            }
            port.offered.set(FusionOffer(t, bridge))
            sink.setOutputStreamOffsetUs(origin)
            val bufA = ByteBuffer.allocateDirect(rateA * 4).order(ByteOrder.nativeOrder())
            assertTrue(sink.handleBuffer(bufA, origin + t.startUs, 1))
            assertTrue("rateA=$rateA->rateB=$rateB should be mixing", port.mixing)

            // Transition to Track B at a different sample rate / bit depth mid-bridge.
            val nextOffset = origin + t.durationUs
            sink.setOutputStreamOffsetUs(nextOffset)
            sink.configure(AudioSink.AudioSinkConfig.Builder(fmtB).build())
            // Downstream sink MUST NOT be reconfigured mid-bridge (no AudioTrack drain/reopen glitch).
            assertEquals("mid-bridge configure must be deferred for $rateA->$rateB", 1, configuredFormats.size)
            assertTrue(port.mixing)

            val bytesB = 2 * if (encB == C.ENCODING_PCM_24BIT) 3 else 2
            val resumeFramesB = (resumeUs * rateB / 1e6).roundToInt()
            val packetFrames = 512
            val rawB = ByteBuffer.allocateDirect(packetFrames * bytesB).order(ByteOrder.nativeOrder())
            var sent = 0
            while (sent < resumeFramesB + 256) {
                val count = minOf(resumeFramesB + 256 - sent, packetFrames)
                rawB.clear()
                repeat(count) { i ->
                    val v = (.55 * sin(2 * PI * hz * (sent + i - resumeFramesB) / rateB)).toFloat()
                    if (encB == C.ENCODING_PCM_24BIT) {
                        val posBits = (v * 8_388_607f).roundToInt()
                        val negBits = (-v * 8_388_607f).roundToInt()
                        rawB.put(posBits.toByte()).put((posBits shr 8).toByte()).put((posBits shr 16).toByte())
                        rawB.put(negBits.toByte()).put((negBits shr 8).toByte()).put((negBits shr 16).toByte())
                    } else {
                        val s = (v * 32767f).roundToInt().toShort()
                        rawB.putShort(s).putShort((-s).toShort())
                    }
                }
                rawB.flip()
                val pts = nextOffset + (sent * 1_000_000L / rateB)
                val retry = sent <= resumeFramesB && sent + count >= resumeFramesB
                if (retry) {
                    blockOnce = true
                    assertFalse(sink.handleBuffer(rawB, pts, 1))
                }
                assertTrue(sink.handleBuffer(rawB, pts, 1))
                sent += count
            }
            // Still in bridge output until the next dry packet arrives after completion.
            val dryPacket = ByteBuffer.allocateDirect(256 * bytesB).order(ByteOrder.nativeOrder())
            val dryPts = nextOffset + (sent * 1_000_000L / rateB)
            assertTrue(sink.handleBuffer(dryPacket, dryPts, 1))
            // Downstream sink is now switched cleanly to Track B's exact bit-perfect native format.
            assertEquals("deferred configure must apply on dry Track B for $rateA->$rateB", 2, configuredFormats.size)
            assertEquals(rateB, configuredFormats.last().sampleRate)
            assertEquals(encB, configuredFormats.last().pcmEncoding)

            val joinsBefore = port.joins
            clock = origin + t.startUs + t.lengthUs
            repeat(2) { assertEquals(nextOffset + t.resumeUs, sink.getCurrentPositionUs(false)) }
            assertEquals(joinsBefore + 1, port.joins)
            assertFalse(port.mixing)
            clock += 25_000L
            assertEquals(nextOffset + t.resumeUs + 25_000L, sink.getCurrentPositionUs(false))
        }
    }

    @Test fun crossSampleRateFlushMidBridgeAppliesDeferredFormatCleanly() {
        sink.flush()
        configuredFormats.clear()
        val fmt44 = pcm.buildUpon().setSampleRate(44_100).build()
        val fmt48 = pcm.buildUpon().setSampleRate(48_000).build()
        sink.configure(AudioSink.AudioSinkConfig.Builder(fmt44).build())
        arm()
        assertTrue(sink.handleBuffer(ByteBuffer.allocateDirect(4410 * 4).order(ByteOrder.nativeOrder()), 1_000_000L, 1))
        assertTrue(port.mixing)
        sink.configure(AudioSink.AudioSinkConfig.Builder(fmt48).build())
        assertEquals(1, configuredFormats.size)
        sink.flush()
        assertFalse(port.mixing)
        assertEquals(2, configuredFormats.size)
        assertEquals(48_000, configuredFormats.last().sampleRate)
        assertTrue(sink.handleBuffer(input(20), 2_000_000L, 1))
        assertEquals(2_000_000L to (20 * 48 * 4), writes.last())
    }
}
