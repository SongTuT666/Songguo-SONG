package com.songguomusic.app.player

import java.nio.ByteBuffer

/**
 * ISO 14496-12/23001-7 sample index for a fast-start, single-track CENC M4A.
 * Ordinary MP4 has no moof. Bind auxiliary data to absolute sample offsets so a seek,
 * edit list or partial network read can never move the crypto metadata to another sample.
 * Only the bounded movie header is held in memory. No media payload or license is read here.
 */
internal class QishuiCencIndex private constructor(
    val keyId: ByteArray,
    private val offsets: LongArray,
    private val sizes: IntArray,
    private val vectors: ByteArray,
    val ivSize: Int,
) {
    fun sampleAt(offset: Long): Int = offsets.binarySearch(offset).also { require(it >= 0) }
    fun size(index: Int): Int = sizes[index]

    fun writeHeader(index: Int, target: ByteArray) {
        target[0] = ivSize.toByte() // One encrypted sample, no clear subsamples.
        vectors.copyInto(target, 1, index * ivSize, (index + 1) * ivSize)
    }

    private class Box(val bytes: ByteBuffer, val start: Int, val end: Int) {
        val body = start + 8
        val length = end - body
        fun int(at: Int): Int {
            require(at in 0..length - 4)
            return bytes.getInt(body + at)
        }
        fun byte(at: Int): Int {
            require(at in 0 until length)
            return bytes.get(body + at).toInt() and 255
        }
        fun child(name: String, skip: Int = 0): Box {
            val kind = tag(name)
            var found: Box? = null
            var pos = body + skip
            while (pos < end) {
                require(end - pos >= 8)
                val size = bytes.getInt(pos)
                require(size in 8..end - pos)
                val type = bytes.getInt(pos + 4)
                require(type != PSSH && type != MVEX)
                if (type == kind) {
                    require(found == null)
                    found = Box(bytes, pos, pos + size)
                }
                pos += size
            }
            return requireNotNull(found)
        }
    }

    companion object {
        const val MAX_HEADER = 2 * 1024 * 1024
        const val MAX_LENGTH = 24L * 1024 * 1024
        private fun tag(name: String) = name.fold(0) { bits, c -> (bits shl 8) or c.code }
        private val PSSH = tag("pssh")
        private val MVEX = tag("mvex")

        fun parse(moov: ByteArray, moovOffset: Long, fileSize: Long): QishuiCencIndex {
            require(moov.size in 8..MAX_HEADER && fileSize in 12..MAX_LENGTH)
            require(moovOffset in 0..fileSize - moov.size)
            val bytes = ByteBuffer.wrap(moov)
            require(bytes.getInt(0) == moov.size && bytes.getInt(4) == tag("moov"))
            val table = Box(bytes, 0, moov.size).child("trak").child("mdia").child("minf").child("stbl")
            val desc = table.child("stsd")
            require(desc.int(0) == 0 && desc.int(4) == 1)
            val audio = desc.child("enca", 8)
            require(audio.length + 16 == desc.length && audio.byte(8) == 0 && audio.byte(9) == 0)
            val protection = audio.child("sinf", 28)
            require(protection.child("frma").int(0) == tag("mp4a"))
            require(protection.child("schm").int(4) == tag("cenc"))
            val tenc = protection.child("schi").child("tenc")
            require(tenc.length == 24 && tenc.int(0) == 0 && tenc.byte(4) == 0 && tenc.byte(5) == 0)
            val width = tenc.byte(7)
            require(tenc.byte(6) == 1 && (width == 8 || width == 16))
            val kid = moov.copyOfRange(tenc.body + 8, tenc.end)
            require(kid.any { it.toInt() != 0 })

            val stsz = table.child("stsz")
            val count = stsz.int(8)
            require(stsz.int(0) == 0 && stsz.int(4) == 0 && count in 1..100_000 && stsz.length == 12 + count * 4)
            val senc = table.child("senc")
            require(senc.int(0) == 0 && senc.int(4) == count && senc.length == 8 + width * count)
            val auxiliary = table.child("saiz")
            require(auxiliary.length == 9 && auxiliary.int(0) == 0 && auxiliary.byte(4) == width && auxiliary.int(5) == count)
            val location = table.child("saio")
            require(location.length == 12 && location.int(0) == 0 && location.int(4) == 1)
            require(location.int(8).toLong() == moovOffset + senc.body + 8)
            val vectors = moov.copyOfRange(senc.body + 8, senc.end)

            val stco = table.child("stco")
            val stsc = table.child("stsc")
            val chunks = stco.int(4)
            val runs = stsc.int(4)
            require(stco.int(0) == 0 && chunks in 1..count && stco.length == 8 + chunks * 4)
            require(stsc.int(0) == 0 && runs in 1..chunks && stsc.length == 8 + runs * 12 && stsc.int(8) == 1)
            val offsets = LongArray(count)
            val sizes = IntArray(count)
            var index = 0
            var lastEnd = moovOffset + moov.size
            for (run in 0 until runs) {
                val entry = 8 + run * 12
                val first = stsc.int(entry)
                val limit = if (run + 1 == runs) chunks + 1 else stsc.int(entry + 12)
                val perChunk = stsc.int(entry + 4)
                require(first in 1..chunks && limit in first + 1..chunks + 1 && perChunk in 1..count && stsc.int(entry + 8) == 1)
                for (chunk in first until limit) {
                    var offset = stco.int(8 + (chunk - 1) * 4).toLong()
                    require(offset >= lastEnd && perChunk <= count - index)
                    repeat(perChunk) {
                        val size = stsz.int(12 + index * 4)
                        require(size in 1..65536 && offset + size <= fileSize)
                        offsets[index] = offset
                        sizes[index++] = size
                        offset += size
                    }
                    lastEnd = offset
                }
            }
            require(index == count)
            return QishuiCencIndex(kid, offsets, sizes, vectors, width)
        }
    }
}
