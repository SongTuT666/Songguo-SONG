package com.songguomusic.app.visual.emily

import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** Always hash the whole encoded stream. The scratch file, when needed, has already been unlinked. */
internal fun vocalFingerprint(
    stream: InputStream, destination: RandomAccessFile?, current: () -> Boolean,
): Pair<String, Long> {
    val bytes = ByteArray(64 * 1024)
    val sha = MessageDigest.getInstance("SHA-256")
    var length = 0L
    while (current()) {
        val n = stream.read(bytes)
        if (n < 0) {
            check(length > 0)
            return sha.digest().joinToString("") { "%02x".format(it) } to length
        }
        length += n
        check(n > 0 && length <= 256L * 1024 * 1024)
        sha.update(bytes, 0, n)
        destination?.write(bytes, 0, n)
    }
    throw CancellationException("Expired analysis")
}

/**
 * Recently analysed playback entries often have a usable curve. Check their exact bytes
 * before copying an entire track for MediaExtractor. A miss may re-open only the same
 * complete, device-only playback cache. Cold and network streams stay single-pass.
 */
internal fun <T : Any> readVocalStream(
    directory: File,
    input: InputStream,
    current: () -> Boolean,
    reopenCache: (() -> InputStream?)?,
    lookup: (String) -> T?,
    fromFile: (FileDescriptor, Long, String) -> T?,
): T? {
    val expected: Pair<String, Long>?
    val source: InputStream
    if (reopenCache == null) {
        expected = null
        source = input
    } else {
        expected = input.use { vocalFingerprint(it, null, current) }
        if (!current()) return null
        lookup(expected.first)?.let { return it.takeIf { current() } }
        if (!current()) return null
        source = reopenCache() ?: return null
    }
    source.use { stream ->
        if (!current()) return null
        val tmp = File.createTempFile("vocal-", ".tmp", directory)
        try {
            RandomAccessFile(tmp, "rw").use { audio ->
                check(tmp.delete())
                val actual = vocalFingerprint(stream, audio, current)
                if (expected != null && expected != actual || !current()) return null
                return fromFile(audio.fd, actual.second, actual.first)?.takeIf { current() }
            }
        } finally { if (tmp.exists()) tmp.delete() }
    }
}
