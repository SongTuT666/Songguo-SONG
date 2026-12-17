package com.songguomusic.app.visual.emily

import android.os.SystemClock
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/**
 * Estimates the byte prefix covering ~40 s of audio for progressive AI Stage startup.
 * Returns 0 when the track is short enough that full-song analysis finishes quickly on its own.
 */
internal fun computeStagePreviewTargetBytes(contentLength: Long?, expectedDurationMs: Long): Long {
    if (expectedDurationMs < 50_000L) return 0L
    if (contentLength != null && contentLength > 0L) {
        val estimated = (contentLength * 40_000L) / expectedDurationMs
        return estimated.coerceIn(384L * 1024L, 5L * 1024L * 1024L)
    }
    return 1024L * 1024L
}

/** Always hash the whole encoded stream. The scratch file, when needed, has already been unlinked. */
internal fun vocalFingerprint(
    stream: InputStream,
    destination: RandomAccessFile?,
    current: () -> Boolean,
): Pair<String, Long> = vocalFingerprintWithPreview(
    stream = stream,
    destination = destination,
    previewDirectory = null,
    contentLength = null,
    expectedDurationMs = 0L,
    onPrefixReady = null,
    current = current,
)

internal fun vocalFingerprintWithPreview(
    stream: InputStream,
    destination: RandomAccessFile?,
    previewDirectory: File?,
    contentLength: Long?,
    expectedDurationMs: Long,
    onPrefixReady: ((RandomAccessFile, Long) -> Unit)?,
    current: () -> Boolean,
): Pair<String, Long> {
    val bytes = ByteArray(64 * 1024)
    val sha = MessageDigest.getInstance("SHA-256")
    var length = 0L
    val previewTarget = if (destination != null && previewDirectory != null && onPrefixReady != null) {
        computeStagePreviewTargetBytes(contentLength, expectedDurationMs)
    } else 0L
    val startedAt = if (previewTarget > 0L) SystemClock.elapsedRealtime() else 0L
    var previewFile: RandomAccessFile? = null
    var previewWritten = 0L
    var previewDispatched = false
    if (previewTarget > 0L && previewDirectory != null) {
        val tmp = runCatching { File.createTempFile("vocal-pre-", ".tmp", previewDirectory) }.getOrNull()
        if (tmp != null) {
            try {
                val raf = RandomAccessFile(tmp, "rw")
                if (tmp.delete()) previewFile = raf else { raf.close(); tmp.delete() }
            } catch (_: Exception) {
                runCatching { tmp.delete() }
            }
        }
    }
    try {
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
            val pre = previewFile
            if (pre != null && !previewDispatched) {
                pre.write(bytes, 0, n)
                previewWritten += n
                if (previewWritten >= previewTarget) {
                    val elapsedMs = SystemClock.elapsedRealtime() - startedAt
                    val stillSubstantialRemaining = contentLength == null || contentLength <= 0L ||
                        length < (contentLength * 72L) / 100L
                    previewDispatched = true
                    if (stillSubstantialRemaining && elapsedMs >= 220L) {
                        val owned = pre
                        previewFile = null
                        onPrefixReady?.invoke(owned, previewWritten)
                    } else {
                        runCatching { pre.close() }
                        previewFile = null
                    }
                }
            }
        }
        throw CancellationException("Expired analysis")
    } finally {
        runCatching { previewFile?.close() }
        previewFile = null
    }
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
): T? = readVocalStreamWithPreview(
    directory = directory,
    input = input,
    current = current,
    reopenCache = reopenCache,
    lookup = lookup,
    contentLength = null,
    expectedDurationMs = 0L,
    onPrefixReady = null,
    fromFile = fromFile,
)

internal fun <T : Any> readVocalStreamWithPreview(
    directory: File,
    input: InputStream,
    current: () -> Boolean,
    reopenCache: (() -> InputStream?)?,
    lookup: (String) -> T?,
    contentLength: Long?,
    expectedDurationMs: Long,
    onPrefixReady: ((RandomAccessFile, Long) -> Unit)?,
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
                val actual = vocalFingerprintWithPreview(
                    stream = stream,
                    destination = audio,
                    previewDirectory = if (onPrefixReady != null) directory else null,
                    contentLength = contentLength,
                    expectedDurationMs = expectedDurationMs,
                    onPrefixReady = onPrefixReady,
                    current = current,
                )
                if (expected != null && expected != actual || !current()) return null
                return fromFile(audio.fd, actual.second, actual.first)?.takeIf { current() }
            }
        } finally { if (tmp.exists()) tmp.delete() }
    }
}
