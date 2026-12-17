package com.songguomusic.app.visual.emily

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import androidx.annotation.Keep
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.Base64
import org.json.JSONObject

/** Native owner exists only for a single interruptible analysis. No playback code here. */
@Keep
internal object VocalKernel {
    private external fun create(model: FloatArray?, rate: Int, mono: ByteBuffer?): Long
    private external fun captured(handle: Long): Int
    private external fun available(handle: Long): Int
    private external fun feed(
        handle: Long, pcm: ByteBuffer, offset: Int, bytes: Int, channels: Int, encoding: Int,
    ): Boolean
    private external fun finish(handle: Long): ByteArray?
    private external fun enableBeatBands(handle: Long): Boolean
    private external fun finishBeatBands(handle: Long): ByteArray?
    private external fun release(handle: Long)

    private val loaded by lazy { runCatching { System.loadLibrary("songvocal") }.isSuccess }

    // Share the original 174 KB JS asset. It is parsed as inert JSON once, with
    // fixed topology, a pinned digest and no JS execution or native model copy
    // on disk. The convolution kernel consumes input-major float matrices.
    @Volatile private var model: FloatArray? = null

    private fun network(context: Context): FloatArray = model ?: synchronized(this) {
        model ?: unpack(context.assets.open("emily/song-stage-model.js")
            .bufferedReader(Charsets.US_ASCII).use { it.readText() }).also { model = it }
    }

    internal fun unpack(asset: String): FloatArray {
        check(VerifiedAnalysisMediaStore.hash(asset) == STAGE_MODEL_SHA256)
        val text = asset.trim().removePrefix("window.SongStageWeights=").removeSuffix(";")
        val weights = JSONObject(text)
        check(weights.getInt("version") == 1 && weights.getInt("width") == 64)
        val result = FloatArray(2 * 97 + 98 * 64 + 8 * 193 * 64 + 65 * 20)
        var at = 0
        fun append(obj: JSONObject, key: String, length: Int) {
            val values = obj.getJSONArray(key)
            check(values.length() == length)
            for (i in 0 until length) result[at++] = values.getDouble(i).toFloat()
        }
        append(weights, "mean", 97)
        append(weights, "scale", 97)
        val layers = weights.getJSONArray("layers")
        check(layers.length() == 10)
        for (i in 0 until 10) {
            val layer = layers.getJSONObject(i)
            val out = if (i == 9) 20 else 64
            val stride = when (i) { 0 -> 97; 9 -> 64; else -> 192 }
            append(layer, "bias", out)
            val packed = Base64.getDecoder().decode(layer.getString("q"))
            val scale = layer.getJSONArray("scale")
            check(packed.size == stride * out && scale.length() == out)
            for (j in 0 until out) {
                val gain = scale.getDouble(j)
                for (k in 0 until stride) result[at + k*out+j] = (packed[j*stride+k] * gain).toFloat()
            }
            at += packed.size
        }
        check(at == result.size)
        return result
    }

    internal data class DecodeOutput(val rate: Int, val curve: ByteArray, val beatBands: ByteArray? = null)

    fun decode(
        context: Context, fd: FileDescriptor, offset: Long, length: Long,
        expectedMs: Long, recording: LyricPcm? = null, onlyPcm: Boolean = false, current: () -> Boolean,
    ): Pair<Int, ByteArray> = Decoder(
        context, fd, offset, length, expectedMs, recording,
        onlyPcm = onlyPcm, captureBands = false, current = current,
    ).use { it.drain() }

    fun decodeWithBands(
        context: Context, fd: FileDescriptor, offset: Long, length: Long,
        expectedMs: Long, recording: LyricPcm? = null, captureBands: Boolean = true,
        strictDuration: Boolean = false, current: () -> Boolean,
    ): DecodeOutput = Decoder(
        context, fd, offset, length, expectedMs, recording,
        onlyPcm = false, captureBands = captureBands, strictDuration = strictDuration, current = current,
    ).use { it.drainWithBands() }

    /**
     * Fast prefix-only decode (first ~42s, no beat bands) for progressive AI Stage startup on
     * slow/large network tracks. Tolerates truncated container EOF after >= 10s of valid PCM.
     */
    fun decodePreview(
        context: Context, fd: FileDescriptor, offset: Long, length: Long,
        maxAudioMs: Long = 42_000L, current: () -> Boolean,
    ): ByteArray? = runCatching {
        Decoder(
            context, fd, offset, length, expectedMs = maxAudioMs, recording = null,
            onlyPcm = false, captureBands = false, previewMaxMs = maxAudioMs, current = current,
        ).use { it.drainPreview() }
    }.getOrNull()

    /**
     * One low-priority reader for both the original full curve and warm-curve alignment.
     * Keep the codec, FIR history and sample origin between phrases. Never seek by
     * container timestamps. The caller releases the codec before waiting for the clock.
     */
    internal class Decoder(
        private val context: Context, private val fd: FileDescriptor,
        private val offset: Long, private val length: Long, private val expectedMs: Long,
        private val recording: LyricPcm?, private val onlyPcm: Boolean,
        private val captureBands: Boolean = false,
        private val strictDuration: Boolean = false,
        private val previewMaxMs: Long = 0L,
        private val current: () -> Boolean,
    ) : java.io.Closeable {
        private var extractor: MediaExtractor? = null
        private var codec: MediaCodec? = null
        private var batch: VocalPacketBatch? = null
        private var attemptingBatch = false
        private val consumePacket = ::consume
        private lateinit var fmt: MediaFormat
        private var raw: ByteBuffer? = null
        private var downmix: ByteBuffer? = null
        private var output: MediaFormat? = null
        private val info = MediaCodec.BufferInfo()
        private var ended = false
        private var session = 0L
        private var rate = 0
        private var decodedFrames = 0L
        private var cachedFormat: MediaFormat? = null
        private var cachedHz = 0
        private var cachedChannels = 0
        private var cachedEncoding = AudioFormat.ENCODING_PCM_16BIT
        private var result: Pair<Int, ByteArray>? = null
        private var beatBands: ByteArray? = null
        private var closed = false
        private val started = SystemClock.elapsedRealtime()
        private var last = started
        private var budget: VocalDecodeBudget? = null

        private fun checkCurrent() {
            check(current() && !Thread.currentThread().isInterrupted && SystemClock.elapsedRealtime() - started < 90_000)
        }
        private fun consume(buffer: ByteBuffer, start: Int, size: Int, format: MediaFormat) {
            if (cachedFormat !== format) {
                cachedFormat = format
                cachedHz = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                cachedChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                cachedEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            }
            val hz = cachedHz
            val channels = cachedChannels
            val encoding = cachedEncoding
            check(channels in 1..8 && hz in 8000..192000 && size in 1..MAX_PACKET)
            val feedBuf: ByteBuffer
            val feedStart: Int
            val feedSize: Int
            val feedChannels: Int
            val feedEncoding: Int
            if (channels > 2) {
                val sampleBytes = when (encoding) {
                    AudioFormat.ENCODING_PCM_8BIT -> 1
                    AudioFormat.ENCODING_PCM_16BIT -> 2
                    21 -> 3 // ENCODING_PCM_24BIT_PACKED
                    AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                    else -> throw IllegalStateException("Unsupported PCM encoding $encoding for $channels ch")
                }
                val frameBytes = channels * sampleBytes
                val frames = size / frameBytes
                check(frames > 0)
                val outBytes = frames * 4
                val scratch = downmix?.takeIf { it.capacity() >= outBytes }
                    ?: ByteBuffer.allocateDirect(outBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { downmix = it }
                scratch.clear()
                val src = buffer.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
                fun readSamplePcm16(offset: Int): Int = when (encoding) {
                    AudioFormat.ENCODING_PCM_8BIT -> ((src.get(offset).toInt() and 0xFF) - 128) shl 8
                    AudioFormat.ENCODING_PCM_16BIT -> src.getShort(offset).toInt()
                    21 -> {
                        val b0 = src.get(offset).toInt() and 0xFF
                        val b1 = src.get(offset + 1).toInt() and 0xFF
                        val b2 = src.get(offset + 2).toInt() // signed MSB
                        ((b2 shl 16) or (b1 shl 8) or b0) shr 8
                    }
                    AudioFormat.ENCODING_PCM_32BIT -> src.getInt(offset) shr 16
                    AudioFormat.ENCODING_PCM_FLOAT -> (src.getFloat(offset).coerceIn(-1f, 1f) * 32767f).toInt()
                    else -> 0
                }
                for (f in 0 until frames) {
                    val base = start + f * frameBytes
                    // Fold front L/R + center (if >=3ch) gently into stereo without clipping.
                    var l = readSamplePcm16(base)
                    var r = readSamplePcm16(base + sampleBytes)
                    if (channels >= 3) {
                        val c = (readSamplePcm16(base + 2 * sampleBytes) * 7) / 10
                        l = ((l + c) * 7) / 10
                        r = ((r + c) * 7) / 10
                    }
                    scratch.putShort(l.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                    scratch.putShort(r.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                }
                scratch.flip()
                feedBuf = scratch
                feedStart = 0
                feedSize = outBytes
                feedChannels = 2
                feedEncoding = AudioFormat.ENCODING_PCM_16BIT
            } else {
                feedBuf = buffer
                feedStart = start
                feedSize = size
                feedChannels = channels
                feedEncoding = encoding
            }
            if (session == 0L) {
                rate = hz
                session = create(if (onlyPcm) null else network(context), rate, recording?.buffer)
                if (session != 0L && captureBands && !onlyPcm) {
                    runCatching { enableBeatBands(session) }
                }
            }
            check(session != 0L && rate == hz && feed(session, feedBuf, feedStart, feedSize, feedChannels, feedEncoding))
            val width = when (feedEncoding) {
                AudioFormat.ENCODING_PCM_8BIT -> 1
                AudioFormat.ENCODING_PCM_16BIT -> 2
                21 -> 3 // ENCODING_PCM_24BIT_PACKED from API 31
                else -> 4 // PCM float or 32 bit integer
            }
            val addedFrames = feedSize / (width * feedChannels)
            decodedFrames += addedFrames
            budget?.let {
                // feed() has already checked the encoding and whole-frame alignment.
                if (!it.accept(SystemClock.elapsedRealtime(), addedFrames, hz)) {
                    throw SlowVocalDecode()
                }
            }
        }

        private fun open(allowBatch: Boolean) {
            check(loaded && current() && (!onlyPcm || recording != null))
            val extractor = MediaExtractor().also { this.extractor = it }
            extractor.setDataSource(fd, offset, length)
            checkCurrent()
            check(extractor.drmInitData == null)
            val index = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            fmt = extractor.getTrackFormat(index)
            val mime = requireNotNull(fmt.getString(MediaFormat.KEY_MIME))
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                val duration = fmt.getLong(MediaFormat.KEY_DURATION) / 1000
                if (previewMaxMs > 0L) {
                    check(duration in 1..900_000L)
                } else {
                    val toleranceMs = if (captureBands && !strictDuration) 5_000L else 1_500L
                    check(duration in 1..900_000L && kotlin.math.abs(duration - expectedMs) < toleranceMs)
                }
            }
            extractor.selectTrack(index)
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                raw = ByteBuffer.allocateDirect(MAX_PACKET)
            } else {
                val decoder = MediaCodec.createDecoderByType(mime).also { codec = it }
                fmt.setInteger(MediaFormat.KEY_PRIORITY, 1)
                if (android.os.Build.VERSION.SDK_INT >= 35 && allowBatch &&
                    (mime == MediaFormat.MIMETYPE_AUDIO_MPEG || mime == MediaFormat.MIMETYPE_AUDIO_AAC)) {
                    attemptingBatch = true
                    batch = VocalPacketBatch.configure(decoder, mime, fmt)
                    attemptingBatch = batch != null
                }
                decoder.configure(fmt, null, null, 0)
                decoder.start()
            }
        }

        private fun packet(extractor: MediaExtractor, buffer: ByteBuffer): Int {
            checkCurrent()
            check(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0 || extractor.sampleTrackIndex < 0)
            buffer.clear()
            val n = extractor.readSampleData(buffer, 0)
            check(n <= buffer.capacity())
            return n
        }

        /** Return true only on an actual end of stream, never on an empty output poll. */
        private fun step(extractor: MediaExtractor): Boolean {
            val codec = codec
            if (codec == null) {
                val raw = requireNotNull(raw)
                val n = packet(extractor, raw)
                if (n < 0) return true
                consume(raw, 0, n, fmt)
                return !extractor.advance()
            }
            check(SystemClock.elapsedRealtime() - last < 5_000)
            if (android.os.Build.VERSION.SDK_INT >= 35) batch?.let {
                val done = it.step(codec, extractor, consumePacket) ?: return false
                last = SystemClock.elapsedRealtime()
                return done
            }
            val input = if (ended) -1 else codec.dequeueInputBuffer(0)
            if (input >= 0) {
                val n = packet(extractor, requireNotNull(codec.getInputBuffer(input)))
                if (n < 0) {
                    codec.queueInputBuffer(input, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    ended = true
                } else {
                    codec.queueInputBuffer(input, 0, n, extractor.sampleTime, 0)
                    extractor.advance()
                }
                last = SystemClock.elapsedRealtime()
            }
            val out = codec.dequeueOutputBuffer(info, if (input >= 0) 0L else 5_000L)
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) output = codec.outputFormat
            if (out < 0) return false
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val config = output ?: codec.getOutputFormat(out).also { output = it }
                    consume(requireNotNull(codec.getOutputBuffer(out)), info.offset, info.size, config)
                }
            } finally { codec.releaseOutputBuffer(out, false) }
            last = SystemClock.elapsedRealtime()
            return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        }

        fun readThrough(endMs: Long) {
            require(onlyPcm && endMs in 1..900_000L)
            val samples = requireNotNull(recording)
            val target = endMs.toInt() * 16
            if (samples.received >= target || result != null) return
            require(target <= samples.buffer.capacity() / 2)
            advance(target)
        }

        fun drain(): Pair<Int, ByteArray> {
            if (result == null) advance(0)
            return requireNotNull(result)
        }

        fun drainWithBands(): DecodeOutput {
            val (hz, curve) = drain()
            return DecodeOutput(hz, curve, beatBands)
        }

        fun drainPreview(): ByteArray? {
            check(previewMaxMs > 0L && !closed)
            try {
                open(allowBatch = false)
                val extractor = requireNotNull(extractor)
                last = SystemClock.elapsedRealtime()
                while (true) {
                    checkCurrent()
                    val reachedEos = try {
                        step(extractor)
                    } catch (_: Exception) {
                        // Truncated prefix file may end mid-frame; keep any >=10s PCM decoded so far.
                        true
                    }
                    if (reachedEos) break
                    if (rate > 0 && decodedFrames * 1_000L >= previewMaxMs * rate) break
                }
                checkCurrent()
                if (session == 0L || rate <= 0 || decodedFrames * 1_000L < MIN_PREVIEW_AUDIO_MS * rate) return null
                return finish(session)?.takeIf { it.size >= MIN_PREVIEW_CURVE_BYTES && it.size % 8 == 0 }
            } finally {
                close()
            }
        }

        private fun advance(target: Int) {
            check(!closed)
            try {
                if (extractor == null) open(allowBatch = true)
                transfer(target)
            } catch (error: RuntimeException) {
                // Some vendors advertise multi-frame input but reject a batch at configure
                // or first use. Retry the original single-frame path once, on the same FD,
                // and only before any prefix has left this decoder.
                // Switching codec modes must never reset a performance veto.
                if (error is SlowVocalDecode || !attemptingBatch || closed || (recording?.received ?: 0) != 0 ||
                    error is java.util.concurrent.CancellationException) throw error
                checkCurrent()
                releaseHandles()
                attemptingBatch = false
                rate = 0
                output = null
                ended = false
                open(allowBatch = false)
                transfer(target)
            }
        }

        private fun transfer(target: Int) {
            val extractor = requireNotNull(extractor)
            last = SystemClock.elapsedRealtime()
            budget = if (!onlyPcm && codec != null) VocalDecodeBudget(last) else null
            while (true) {
                checkCurrent()
                if (step(extractor)) break
                if (target > 0 && session != 0L) {
                    val ready = available(session)
                    if (ready >= target) {
                        requireNotNull(recording).received = ready
                        return
                    }
                }
            }
            checkCurrent()
            check(session != 0L)
            val curve = finish(session)
            if (captureBands && !onlyPcm) {
                beatBands = runCatching { finishBeatBands(session) }.getOrNull()
                    ?.takeIf(StageBeatBandCache::validRawPayload)
            }
            if (recording != null) recording.received = captured(session)
            result = rate to if (onlyPcm) ByteArray(0) else requireNotNull(curve)
            close()
        }

        override fun close() {
            if (closed) return
            closed = true
            releaseHandles()
        }

        private fun releaseHandles() {
            val activeCodec = codec
            val activeBatch = batch
            val activeSession = session
            val activeExtractor = extractor
            codec = null
            batch = null
            session = 0L
            extractor = null
            raw = null
            downmix = null
            runCatching { activeCodec?.release() }
            if (android.os.Build.VERSION.SDK_INT >= 35) {
                runCatching { activeBatch?.close() }
            }
            if (activeSession != 0L) {
                runCatching { release(activeSession) }
            }
            runCatching { activeExtractor?.release() }
        }
    }

    private const val MAX_PACKET = 1024 * 1024
    private const val MIN_PREVIEW_AUDIO_MS = 10_000L
    private const val MIN_PREVIEW_CURVE_BYTES = 500 * 8
}

