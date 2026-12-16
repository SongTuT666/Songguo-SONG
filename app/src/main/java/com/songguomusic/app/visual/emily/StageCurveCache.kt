package com.songguomusic.app.visual.emily

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/** Optional 50 Hz control curves only. A hit still requires the current song's full byte digest. */
internal class StageCurveCache(
    private val directory: File,
    private val budget: Long = 12L * 1024 * 1024,
    private val maxCount: Int = 128,
) {
    /** Web Audio can decode at the device rate while MediaCodec uses the
     * recording rate. Both paths analyse 16 kHz and return a 50 Hz curve.
     * Every candidate must match the entire encoded digest and grant. */
    fun readCompatible(token: String, key: (String) -> String?): ByteArray? {
        if (!validToken(token)) return null
        val digest = token.substringAfter('-')
        for (rate in linkedSetOf(token.substringBefore('-').toInt(), 48000, 44100, 96000, 88200,
            192000, 176400, 32000, 24000, 22050, 16000, 12000, 11025, 8000)) {
            val id = key("$rate-$digest") ?: return null
            read(id)?.let { return it }
        }
        return null
    }

    fun read(key: String): ByteArray? = synchronized(lock) {
        if (!name.matches(key)) return null
        val file = File(directory, "$key.curve")
        try {
            if (!file.isFile) return null
            val bytes = DataInputStream(file.inputStream().buffered()).use { data ->
                val n = data.readInt()
                require(sizeAllowed(n) && file.length() == n + 8L)
                ByteArray(n).also {
                    data.readFully(it)
                    require(data.readInt() == crc(key, it) && data.read() == -1)
                }
            }
            file.setLastModified(System.currentTimeMillis())
            bytes
        } catch (_: Exception) {
            runCatching { file.delete() }
            null
        }
    }

    fun write(key: String, bytes: ByteArray, current: () -> Boolean = { true }) = synchronized(lock) {
        if (!name.matches(key) || !sizeAllowed(bytes.size) || bytes.size + 8 > budget || maxCount < 1 || !current())
            return@synchronized
        val file = File(directory, "$key.curve")
        val temp = File(directory, "$key.part")
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return@synchronized
            val files = directory.listFiles()?.filter {
                if (!name.matches(it.nameWithoutExtension) || it == file || !it.isFile) return@filter false
                if (it.extension == "part") it.delete()
                it.extension == "curve"
            } ?: return@synchronized
            var size = files.sumOf { it.length() } + bytes.size + 8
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
                    Files.move(temp.toPath(), file.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        } catch (_: Exception) {
            // The existing PCM renderer never depends on storage.
        } finally {
            runCatching { temp.delete() }
        }
        Unit
    }

    companion object {
        const val MAX_BYTES = 45000 * 8
        private val lock = Any()
        private val name = Regex("[0-9a-f]{64}")
        private val token = Regex("[0-9]{4,6}-[0-9a-f]{64}")
        fun validToken(value: String): Boolean = token.matches(value) &&
            value.substringBefore('-').toInt() in 8000..192000
        private fun sizeAllowed(n: Int) = n in 8..MAX_BYTES && n % 8 == 0
        private fun crc(key: String, bytes: ByteArray): Int = CRC32().run {
            update(key.toByteArray(Charsets.US_ASCII)); update(bytes); value.toInt()
        }
    }
}
