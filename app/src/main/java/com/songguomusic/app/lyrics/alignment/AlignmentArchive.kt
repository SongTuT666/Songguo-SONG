package com.songguomusic.app.lyrics.alignment

import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/** Only a locally reviewed, fixed-size artifact may reach JNI. No file names are extracted to disk. */
internal class AlignmentArchive private constructor(
    val dictionary: MandarinG2p,
    val graph: ByteArray,
) {
    internal companion object {
        const val NAME = "SONG-mandarin-ctc04-v1.sgal"
        const val BYTES = 2_143_124
        const val HASH = "a88553199fd226149a85c0fcdfa8bca21305449d60392d703a5a7b104cc4b554"
        private const val G2P = "fa7ae958688ba3318d662f0a1a9419ded021c66a1d5ea5875f7affa9f050c6f2"
        private const val NET = "a0a34370edf98670528062af1d585d4711ff2a61d95dd664d0c41d8ea4eeb35a"

        private fun ByteArray.verify(hash: String) {
            val bytes = MessageDigest.getInstance("SHA-256").digest(this)
            require(bytes.indices.all { i ->
                bytes[i].toInt() and 255 == hash.substring(i*2, i*2+2).toInt(16)
            })
        }

        fun read(source: InputStream): AlignmentArchive {
            val bytes = ByteArray(BYTES)
            DataInputStream(source).readFully(bytes)
            require(source.read() == -1)
            bytes.verify(HASH)
            return decode(bytes)
        }

        private fun decode(data: ByteArray): AlignmentArchive {
            ZipInputStream(data.inputStream()).use { zip ->
                fun component(name: String, count: Int): ByteArray {
                    val entry = requireNotNull(zip.nextEntry)
                    require(entry.name == name && entry.method == ZipEntry.STORED && entry.size == count.toLong())
                    val bytes = ByteArray(count)
                    DataInputStream(zip).readFully(bytes)
                    require(zip.read() == -1)
                    return bytes
                }
                component("NOTICE.txt", 1288)
                component("UNICODE-LICENSE.txt", 1995)
                val table = component("mandarin.sgp", 313_569).also { it.verify(G2P) }
                val weights = component("mandarin.ort", 1_825_840).also { it.verify(NET) }
                require(zip.nextEntry == null)
                return AlignmentArchive(MandarinG2p.read(table.inputStream()), weights)
            }
        }

        /** A failed or truncated import never touches a previous valid installation. */
        fun install(source: InputStream, directory: File) {
            val staged = File.createTempFile("alignment-", ".part", directory)
            try {
                FileOutputStream(staged).use { file ->
                    val buffer = ByteArray(32 * 1024)
                    var remaining = BYTES
                    while (remaining > 0) {
                        val count = source.read(buffer, 0, minOf(remaining, buffer.size))
                        require(count > 0)
                        file.write(buffer, 0, count)
                        remaining -= count
                    }
                    require(source.read() == -1)
                    file.fd.sync()
                }
                staged.inputStream().buffered().use(::read)
                check(staged.renameTo(File(directory, NAME)))
            } finally {
                if (staged.exists()) staged.delete()
            }
        }
    }
}
