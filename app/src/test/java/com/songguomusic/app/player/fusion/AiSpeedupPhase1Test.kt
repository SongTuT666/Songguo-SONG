package com.songguomusic.app.player.fusion

import com.songguomusic.app.ai.StemSignal
import com.songguomusic.app.visual.emily.StageCurveCache
import com.songguomusic.app.visual.emily.VocalCurveExchange
import com.songguomusic.app.visual.emily.stageCurveKey
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.sin
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AiSpeedupPhase1Test {
    @get:Rule
    val tempRoot = TemporaryFolder()

    @Test
    fun stageVocalCurveExchangeDefaultBudgetWaitsForNativeRendezvous() {
        val exchange = VocalCurveExchange()
        val stage = exchange.Stage()
        val cache = StageCurveCache(File(tempRoot.root, "stage-curve"))
        val audio = "b".repeat(64)
        val stageToken = "44100-$audio"
        val nativeToken = "48000-$audio"
        val payload = ByteArray(240) { (it * 17 + 3).toByte() }
        fun key(tok: String) = stageCurveKey("grant", "track", "quality", tok)
        val id = key(nativeToken)
        val nativeStarted = CountDownLatch(1)
        val worker = thread(name = "test-native-curve") {
            exchange.native(id, valid = { true }, read = { cache.readCompatible(nativeToken, ::key) }) {
                nativeStarted.countDown()
                Thread.sleep(600L) // Exceeds old 450 ms timeout, succeeds under new 2500 ms budget.
                cache.write(key(nativeToken), payload)
                payload
            }
        }
        assertTrue(nativeStarted.await(2, TimeUnit.SECONDS))
        val reply = stage.open(cache, stageToken, ::key)
        val received = reply.stream.use { it.readBytes() }
        worker.join(3_000L)
        stage.cancel()
        assertArrayEquals(payload, received)
    }

    @Test
    fun stemSharedBufferRoundTripsPingPongInputsAndFourOutputsBitIdentically() {
        assertEquals(6 * StemBlocks.BYTES, StemSharedBuffer.TOTAL_BYTES)
        val raw = ByteBuffer.allocateDirect(StemSharedBuffer.TOTAL_BYTES).order(ByteOrder.nativeOrder())
        val floats = raw.asFloatBuffer()

        val in0 = FloatArray(StemBlocks.COUNT) { ((it % 199) - 99) / 100f }
        val in1 = FloatArray(StemBlocks.COUNT) { (((it * 7) % 197) - 98) / 100f }
        val outs = Array(4) { lane ->
            FloatArray(StemBlocks.COUNT) { i -> (((i + lane * 31) % 181) - 90) / 120f }
        }

        StemSharedBuffer.writeInput(floats, 0, in0)
        StemSharedBuffer.writeInput(floats, 1, in1)
        StemSharedBuffer.writeOutputs(floats, outs)

        val readIn0 = FloatArray(StemBlocks.COUNT)
        val readIn1 = FloatArray(StemBlocks.COUNT)
        val readOuts = Array(4) { FloatArray(StemBlocks.COUNT) }
        StemSharedBuffer.readInput(floats, 0, readIn0)
        StemSharedBuffer.readInput(floats, 1, readIn1)
        StemSharedBuffer.readOutputs(floats, readOuts)

        assertArrayEquals(in0, readIn0, 0f)
        assertArrayEquals(in1, readIn1, 0f)
        for (lane in 0 until 4) {
            assertArrayEquals(outs[lane], readOuts[lane], 0f)
        }

        val bad = FloatArray(StemBlocks.COUNT)
        bad[17] = Float.NaN
        try {
            StemSharedBuffer.writeInput(floats, 0, bad)
            fail("Expected IllegalArgumentException for NaN PCM input")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun warmWorkerIdleLifetimeSpansNormalTracks() {
        assertEquals(360_000L, StemService.WARM_IDLE_MS)
        assertEquals(360_000L, StemClient.WARM_KEEP_MS)
    }

    @Test
    fun parallelThreeLaneStemAcceptMatchesSequentialBitForBit() {
        val frames = StemSignal.INPUT + 2_400
        val source = FloatArray(frames * 2) { i ->
            val t = (i / 2) / 48_000.0
            (0.35 * sin(2.0 * Math.PI * (if (i % 2 == 0) 220.0 else 330.0) * t)).toFloat()
        }
        val traceSeq = StemTrace(0, 48_000).apply { direct(120) }
        val tracePar = StemTrace(0, 48_000).apply { direct(120) }
        val deckSeq = checkNotNull(traceSeq.deck(source))
        val deckPar = checkNotNull(tracePar.deck(source))

        val input44 = deckSeq.input(0)
        val parts = Array(4) { lane ->
            val w = when (lane) {
                0 -> 0.20f
                1 -> 0.25f
                2 -> 0.30f
                else -> 0.25f
            }
            FloatArray(input44.size) { idx -> input44[idx] * w }
        }

        val seqScratch = FloatArray(2 * StemSignal.INPUT)
        val parScratches = Array(3) { FloatArray(2 * StemSignal.INPUT) }

        assertTrue(deckSeq.accept(0, input44, parts, seqScratch, alreadyVerified = false, parallelBuffers = null))
        assertTrue(deckPar.accept(0, input44, parts, parScratches[0], alreadyVerified = true, parallelBuffers = parScratches))

        val alignedSeq = checkNotNull(deckSeq.aligned())
        val alignedPar = checkNotNull(deckPar.aligned())
        for (lane in 0 until 4) {
            assertArrayEquals("Lane $lane mismatch", alignedSeq[lane], alignedPar[lane], 0f)
        }
        assertEquals(deckSeq.rms, deckPar.rms, 0.0)

        // Verify unverified mismatched stems (residualDb > -9 dB) are still rejected when alreadyVerified = false.
        val traceBad = StemTrace(0, 48_000).apply { direct(120) }
        val deckBad = checkNotNull(traceBad.deck(source))
        val corrupted = Array(4) { FloatArray(input44.size) { idx -> input44[idx] * 0.05f } }
        assertFalse(deckBad.accept(0, input44, corrupted, FloatArray(2 * StemSignal.INPUT), alreadyVerified = false))
    }

    @Test
    fun hybridFusionRangeSourceUsesCacheHitsAndTransitionsCleanlyToHttpWithEtag() {
        val pageSize = 512 * 1024 // compact page size
        val totalBytes = pageSize * 3L
        val fullData = ByteArray(totalBytes.toInt()) { i -> ((i * 31 + 17) and 0xFF).toByte() }
        val httpCalls = AtomicInteger(0)
        val etagForCall = AtomicReference("\"etag-v1\"")

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val range = req.header("Range") ?: error("Missing Range")
                val match = Regex("""bytes=(\d+)-(\d+)""").matchEntire(range) ?: error("Bad Range $range")
                val start = match.groupValues[1].toLong()
                val end = minOf(match.groupValues[2].toLong(), totalBytes - 1L)
                httpCalls.incrementAndGet()
                val slice = fullData.copyOfRange(start.toInt(), end.toInt() + 1)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/$totalBytes")
                    .header("Content-Type", "audio/mpeg")
                    .header("ETag", etagForCall.get())
                    .body(slice.toResponseBody("audio/mpeg".toMediaType()))
                    .build()
            }
            .build()

        val request = Request.Builder().url("https://cdn.example.com/track.mp3").build()
        val cacheHits = AtomicInteger(0)
        val source = FusionRangeSource(
            client = client,
            request = request,
            tail = false,
            compact = true,
            cachedPage = { start, pageBytes, _, recycled ->
                if (start == 0L) {
                    cacheHits.incrementAndGet()
                    val buf = recycled?.takeIf { it.size == pageBytes } ?: ByteArray(pageBytes)
                    fullData.copyInto(buf, 0, 0, pageBytes)
                    buf to totalBytes
                } else null
            },
        )
        try {
            source.prime()
            assertEquals(1, cacheHits.get())
            assertEquals(0, httpCalls.get())
            assertTrue(source.usedCache)
            assertEquals(totalBytes, source.size)

            // Read across page 0 (cached) into page 1 (HTTP with ETag) and page 2 (stream continuation).
            val headOut = ByteArray(64)
            assertEquals(64, source.readAt(128L, headOut, 0, 64))
            assertArrayEquals(fullData.copyOfRange(128, 192), headOut)
            assertEquals(0, httpCalls.get())

            val midOut = ByteArray(128)
            val midPos = pageSize.toLong() + 64L
            assertEquals(128, source.readAt(midPos, midOut, 0, 128))
            assertArrayEquals(fullData.copyOfRange(midPos.toInt(), midPos.toInt() + 128), midOut)
            assertEquals(1, httpCalls.get())

            val tailOut = ByteArray(128)
            val tailPos = pageSize * 2L + 32L
            assertEquals(128, source.readAt(tailPos, tailOut, 0, 128))
            assertArrayEquals(fullData.copyOfRange(tailPos.toInt(), tailPos.toInt() + 128), tailOut)
            // Page 2 came off the burst stream opened for page 1 -> still 1 HTTP call!
            assertEquals(1, httpCalls.get())
        } finally {
            source.close()
        }

        // Verify changed ETag between two separate HTTP Range calls still fails closed.
        val sourceChanged = FusionRangeSource(
            client = client,
            request = request,
            tail = true, // tail=true limits start=0 burst to 1 page so page 2 opens a 2nd HTTP call
            compact = true,
            cachedPage = null,
        )
        try {
            etagForCall.set("\"etag-v1\"")
            sourceChanged.prime()
            etagForCall.set("\"etag-v2\"")
            try {
                sourceChanged.readAt(pageSize * 2L, ByteArray(16), 0, 16)
                fail("Expected IOException when HTTP ETag changes mid-track")
            } catch (_: IOException) {
                assertTrue(sourceChanged.readFailed)
            }
        } finally {
            sourceChanged.close()
        }
    }
}
