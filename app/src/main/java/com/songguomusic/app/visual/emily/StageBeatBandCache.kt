package com.songguomusic.app.visual.emily

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/**
 * Bounded CRC32-verified disk + tiny hot-memory cache for native 4-band Biquad RMS
 * and 2048-pt Hamming spectral flux computed alongside the 50 Hz vocal/stage curve.
 * Every hit requires the exact scoped SHA-256 identity derived from the current song's
 * full byte digest and valid analysis grant.
 */
internal class StageBeatBandCache(
    private val directory: File,
    private val budget: Long = 24L * 1024 * 1024,
    private val maxCount: Int = 48,
) {
    private val hot = object : LinkedHashMap<String, ByteArray>(6, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > 4
    }

    fun readCompatible(token: String, key: (String) -> String?): ByteArray? {
        if (!StageCurveCache.validToken(token)) return null
        val digest = token.substringAfter('-')
        for (rate in linkedSetOf(
            token.substringBefore('-').toInt(), 48000, 44100, 96000, 88200,
            192000, 176400, 32000, 24000, 22050, 16000, 12000, 11025, 8000,
        )) {
            val id = key("$rate-$digest") ?: return null
            read(id)?.let { return it }
        }
        return null
    }

    fun read(key: String): ByteArray? = synchronized(lock) {
        if (!name.matches(key)) return null
        hot[key]?.takeIf(::validRawPayload)?.let { return it }
        val file = File(directory, "$key.beat")
        try {
            if (!file.isFile) return null
            val bytes = DataInputStream(file.inputStream().buffered()).use { data ->
                val n = data.readInt()
                require(n in MIN_RAW_BYTES..MAX_RAW_BYTES && file.length() == n + 8L)
                ByteArray(n).also {
                    data.readFully(it)
                    require(data.readInt() == crc(key, it) && data.read() == -1)
                }
            }
            require(validRawPayload(bytes))
            file.setLastModified(System.currentTimeMillis())
            hot[key] = bytes
            bytes
        } catch (_: Exception) {
            hot.remove(key)
            runCatching { file.delete() }
            null
        }
    }

    fun write(key: String, bytes: ByteArray, current: () -> Boolean = { true }) = synchronized(lock) {
        if (!name.matches(key) || !validRawPayload(bytes) || bytes.size + 8L > budget || maxCount < 1 || !current()) {
            return@synchronized
        }
        hot[key] = bytes
        val file = File(directory, "$key.beat")
        val temp = File(directory, "$key.part")
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return@synchronized
            val files = directory.listFiles()?.filter {
                if (!name.matches(it.nameWithoutExtension) || it == file || !it.isFile) return@filter false
                if (it.extension == "part") it.delete()
                it.extension == "beat"
            } ?: return@synchronized
            var size = files.sumOf { it.length() } + bytes.size + 8L
            var count = files.size + 1
            for (candidate in files.sortedBy { it.lastModified() }) {
                if (size <= budget && count <= maxCount) break
                val len = candidate.length()
                if (candidate.delete()) { size -= len; count-- }
            }
            if (size > budget || count > maxCount) return@synchronized
            DataOutputStream(temp.outputStream().buffered()).use {
                it.writeInt(bytes.size)
                it.write(bytes)
                it.writeInt(crc(key, bytes))
            }
            if (current()) {
                try {
                    Files.move(
                        temp.toPath(), file.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        } catch (_: Exception) {
            // Optional beat-band cache; WebView decode fallback remains intact.
        } finally {
            runCatching { temp.delete() }
        }
        Unit
    }

    companion object {
        const val MAGIC = 0x424E4753 // "SGNB" little-endian
        const val RAW_VERSION = 1
        const val WIRE_VERSION = 2
        const val RAW_HEADER_BYTES = 24
        const val WIRE_HEADER_BYTES = 88 // 24-byte header + 64-byte ASCII hex SHA-256 digest
        const val MIN_RAW_BYTES = RAW_HEADER_BYTES + 20 // >= 1 band frame + 1 flux frame
        const val MAX_RAW_BYTES = 4 * 1024 * 1024
        const val MAX_FRAMES = 90_000

        private val lock = Any()
        private val name = Regex("[0-9a-f]{64}")

        fun validRawPayload(bytes: ByteArray): Boolean {
            if (bytes.size < MIN_RAW_BYTES || bytes.size > MAX_RAW_BYTES) return false
            val buf = ByteBuffer.wrap(bytes, 0, RAW_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            val magic = buf.int
            val version = buf.int
            val rate = buf.int
            val monoFrames = buf.int
            val nBands = buf.int
            val nFlux = buf.int
            if (magic != MAGIC || version != RAW_VERSION) return false
            if (rate !in 8000..192000 || monoFrames <= 0) return false
            if (nBands !in 1..MAX_FRAMES || nFlux !in 1..MAX_FRAMES) return false
            val expected = RAW_HEADER_BYTES.toLong() + (4L * nBands + nFlux) * 4L
            return bytes.size.toLong() == expected
        }

        /** Embeds the verified 64-char lowercase hex SHA-256 digest for `/emily/native-stage/`. */
        fun wrapWithDigest(digestHex: String, rawBands: ByteArray): ByteArray? {
            if (!name.matches(digestHex) || !validRawPayload(rawBands)) return null
            val payloadBytes = rawBands.size - RAW_HEADER_BYTES
            val wire = ByteArray(WIRE_HEADER_BYTES + payloadBytes)
            val src = ByteBuffer.wrap(rawBands, 0, RAW_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            val dst = ByteBuffer.wrap(wire, 0, WIRE_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            dst.putInt(src.int) // MAGIC
            src.int // skip RAW_VERSION
            dst.putInt(WIRE_VERSION)
            dst.putInt(src.int) // sampleRate
            dst.putInt(src.int) // monoFrames
            dst.putInt(src.int) // nBands
            dst.putInt(src.int) // nFlux
            val digestBytes = digestHex.toByteArray(Charsets.US_ASCII)
            System.arraycopy(digestBytes, 0, wire, 24, 64)
            System.arraycopy(rawBands, RAW_HEADER_BYTES, wire, WIRE_HEADER_BYTES, payloadBytes)
            return wire
        }

        private fun crc(key: String, bytes: ByteArray): Int = CRC32().run {
            update(key.toByteArray(Charsets.US_ASCII))
            update(bytes)
            value.toInt()
        }
    }
}
