package com.songguomusic.app.visual.emily

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Explicit opt-in only. Owner and readers run on the same low-priority worker.
 * Seek in absolute decoded samples rather than container packet time. Indexed
 * MP3 seeks can be displaced by a different amount at every line.
 */
internal class LyricPcm private constructor(internal val buffer: ByteBuffer) : Closeable {
    var received = 0
        internal set

    fun read(startMs: Long, endMs: Long): ShortArray? {
        if (startMs < 0 || endMs <= startMs || endMs > 900_000 || endMs - startMs > 20_000) return null
        val start = startMs.toInt() * 16
        val end = endMs.toInt() * 16
        if (start >= received || end - received > 320 || received > buffer.capacity()/2) return null
        // JNI writes from the allocation base. Ignore any byte cursor or limit left
        // on the shared view, including an odd value from an earlier consumer.
        val reader = buffer.duplicate().apply { clear() }.order(ByteOrder.nativeOrder()).asShortBuffer()
        reader.position(start)
        return ShortArray(minOf(end,received) - start).also { reader.get(it) }
    }

    override fun close() {
        received = 0
        val blank = ByteArray(8192)
        val cursor = buffer.duplicate().apply { clear() }
        while (cursor.hasRemaining()) cursor.put(blank,0,minOf(cursor.remaining(),blank.size))
    }

    companion object {
        fun allocate(durationMs: Long): LyricPcm? {
            if (durationMs !in 1..900_000L) return null
            val bytes = (durationMs + 1500L).coerceAtMost(900_000L) * 32L
            // No paging, temporary files or pressure on a small heap for the optional path.
            if (bytes > minOf(16L*1024*1024,Runtime.getRuntime().maxMemory()/24L)) return null
            return try { LyricPcm(ByteBuffer.allocateDirect(bytes.toInt())) }
            catch (_: OutOfMemoryError) { null }
        }
    }
}
