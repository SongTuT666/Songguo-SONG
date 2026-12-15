package com.songguomusic.app.player.fusion

import com.songguomusic.app.ai.StemSignal
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Fixed-size fragments only. A hit requires the very same authorized decoded input. */
internal object StemBlocks {
    const val COUNT=2*StemSignal.FRAMES
    const val BYTES=COUNT*4
    internal const val BLOCK=64*1024

    fun read(
        stream: DataInputStream,
        dst: FloatArray = FloatArray(COUNT),
        scratch: ByteArray = ByteArray(BLOCK),
    ): FloatArray {
        require(dst.size==COUNT && scratch.size>=BLOCK)
        val floats=ByteBuffer.wrap(scratch,0,BLOCK).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        for (start in dst.indices step floats.capacity()) {
            ensureFusionActive()
            val n=minOf(dst.size-start,floats.capacity())
            stream.readFully(scratch,0,4*n)
            floats.clear()
            floats.get(dst,start,n)
        }
        require(dst.all { it.isFinite() })
        return dst
    }

    fun write(data: FloatArray, scratch: ByteArray = ByteArray(BLOCK), block: (ByteArray,Int)->Unit) {
        require(data.size==COUNT && scratch.size>=BLOCK && data.all { it.isFinite() })
        val floats=ByteBuffer.wrap(scratch,0,BLOCK).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        for (start in data.indices step floats.capacity()) {
            ensureFusionActive()
            val n=minOf(data.size-start,floats.capacity())
            floats.clear()
            floats.put(data,start,n)
            block(scratch,n*4)
        }
    }

    fun write(data: FloatArray, stream: DataOutputStream, scratch: ByteArray = ByteArray(BLOCK)) =
        write(data, scratch) { bytes,n -> stream.write(bytes,0,n) }

    /** The worker can start the next inference while the client projects
     * and saves the previous one. There is only one result array. Read it
     * completely before submitting more data so two full pipes cannot
     * deadlock. Input buffers alternate and are owned until consume returns. */
    inline fun transfer(
        count: Int, overlap: Boolean, active: ()->Boolean,
        send: (Int)->FloatArray, receive: ()->Unit, consume: (Int,FloatArray)->Boolean,
    ): Boolean {
        require(count>0)
        if (!active()) return false
        var pcm = send(0)
        for (i in 0 until count) {
            receive()
            if (!active()) return false
            val next = if (overlap && i+1<count) send(i+1) else null
            check(next!==pcm)
            if (!consume(i,pcm)) return false
            if (i+1<count) {
                if (!active()) return false
                pcm = next ?: send(i+1)
            }
        }
        return true
    }

    fun digest(data: FloatArray, version: String, scratch: ByteArray = ByteArray(BLOCK)): String {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(version.toByteArray())
        write(data, scratch) { bytes, n -> hash.update(bytes, 0, n) }
        return hash.digest().toHexString()
    }
}
