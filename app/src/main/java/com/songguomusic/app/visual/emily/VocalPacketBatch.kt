package com.songguomusic.app.visual.emily

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Only the separate analysis decoder uses this path. Callbacks hand off buffer ownership
 * to the existing background worker. Extraction, validation and inference stay there.
 */
@RequiresApi(35)
internal class VocalPacketBatch private constructor() : MediaCodec.Callback(), java.io.Closeable {
    private sealed interface Event
    private class Slot(val index: Int) : Event
    private class Output(val index: Int, val offset: Int, val size: Int, val end: Boolean) : Event
    private class Format(val value: MediaFormat) : Event
    private class Failure(val error: Exception) : Event

    private val messages = ArrayBlockingQueue<Event>(128)
    private val relay = HandlerThread("SONG-VocalPackets", Process.THREAD_PRIORITY_BACKGROUND)
    private var format: MediaFormat? = null
    private var ended = false
    @Volatile private var overflow = false

    private fun post(event: Event) {
        if (!messages.offer(event)) overflow = true
    }
    override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) = post(Failure(e))
    override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = post(Slot(index))
    override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = post(Format(format))

    override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
        post(Output(index, info.offset, if (config) 0 else info.size,
            info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0))
    }

    override fun onOutputBuffersAvailable(
        codec: MediaCodec, index: Int, infos: ArrayDeque<MediaCodec.BufferInfo>,
    ) {
        var start = 0
        var bytes = 0
        var end = false
        for (part in infos) {
            if (part.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) end = true
            if (part.size == 0 || part.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) continue
            if (bytes == 0) start = part.offset
            if (part.offset != start + bytes || part.size !in 1..(1024*1024 - bytes)) {
                post(Failure(IllegalArgumentException("Non-contiguous audio buffer")))
                return
            }
            bytes += part.size
        }
        post(Output(index, start, bytes, end))
    }

    private fun submit(codec: MediaCodec, extractor: MediaExtractor, index: Int) {
        if (ended) return
        val input = requireNotNull(codec.getInputBuffer(index))
        val frames = ArrayDeque<MediaCodec.BufferInfo>(24)
        var at = 0
        while (frames.size < 24) {
            val size = extractor.sampleSize
            if (size < 0) {
                check(extractor.sampleTrackIndex < 0)
                break
            }
            check(size in 1L..1024L*1024L && extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0)
            if (size > input.capacity() - at) {
                check(at != 0)
                break
            }
            input.clear()
            val length = extractor.readSampleData(input, at)
            check(length.toLong() == size)
            val stamp = extractor.sampleTime
            frames.addLast(MediaCodec.BufferInfo().apply { set(at, length, stamp, 0) })
            at += length
            if (!extractor.advance()) break
        }
        if (frames.isEmpty()) {
            codec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            ended = true
        } else {
            codec.queueInputBuffers(index, frames)
        }
    }

    fun step(
        codec: MediaCodec, extractor: MediaExtractor,
        consume: (ByteBuffer, Int, Int, MediaFormat) -> Unit,
    ): Boolean? {
        check(!overflow)
        return when (val next = messages.poll(50, TimeUnit.MILLISECONDS)) {
            null -> null
            is Failure -> throw next.error
            is Slot -> {
                submit(codec, extractor, next.index)
                false
            }
            is Format -> {
                format = next.value
                false
            }
            is Output -> {
                try {
                    if (next.size > 0) {
                        val config = format ?: codec.getOutputFormat(next.index).also { format = it }
                        consume(requireNotNull(codec.getOutputBuffer(next.index)), next.offset, next.size, config)
                    }
                } finally { codec.releaseOutputBuffer(next.index, false) }
                next.end
            }
        }
    }

    override fun close() {
        relay.quit()
    }

    companion object {
        fun configure(codec: MediaCodec, mime: String, format: MediaFormat): VocalPacketBatch? {
            val caps = codec.codecInfo.getCapabilitiesForType(mime)
            val supported = caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_MultipleFrames)
            if (!supported) return null
            val packets = VocalPacketBatch()
            try {
                packets.relay.start()
                codec.setCallback(packets, Handler(packets.relay.looper))
                val hinted = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                    format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
                check(hinted <= 1024 * 1024)
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(hinted, 64 * 1024))
                format.setInteger(MediaFormat.KEY_BUFFER_BATCH_MAX_OUTPUT_SIZE, 192 * 1024)
                format.setInteger(MediaFormat.KEY_BUFFER_BATCH_THRESHOLD_OUTPUT_SIZE, 64 * 1024)
                return packets
            } catch (error: Throwable) {
                packets.close()
                throw error
            }
        }
    }
}
