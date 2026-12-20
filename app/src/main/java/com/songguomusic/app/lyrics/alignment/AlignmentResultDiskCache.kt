package com.songguomusic.app.lyrics.alignment

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import java.io.File
import java.security.MessageDigest

/**
 * Bounded per-song disk cache for verified on-device CTC (`AI_ALIGNED`) word timings so revisiting
 * a previously aligned song restores millisecond phoneme cues in <2 ms without re-decoding audio
 * or re-running ONNX inference.
 */
internal class AlignmentResultDiskCache(private val directory: File) {
    private val lock = Any()

    fun cacheKey(
        songKey: String,
        document: LyricDocument,
        durationMs: Long,
        modelHash: String = AlignmentArchive.HASH,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("ai-align-v1\n".toByteArray(Charsets.UTF_8))
        digest.update(modelHash.toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update(songKey.toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update(durationMs.toString().toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update(document.lines.size.toString().toByteArray(Charsets.UTF_8))
        for (line in document.lines) {
            digest.update(0)
            digest.update("${line.timeMs}:${line.text}".toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    fun read(key: String, document: LyricDocument): Map<Int, LyricLine> = synchronized(lock) {
        val file = File(directory, "$key.txt")
        if (!file.isFile || file.length() !in 4L..MAX_FILE_BYTES) return emptyMap()
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return emptyMap()
        if (lines.firstOrNull() != HEADER) return emptyMap()

        val result = LinkedHashMap<Int, LyricLine>()
        for (rowIdx in 1 until lines.size) {
            val raw = lines[rowIdx]
            if (raw.isBlank()) continue
            val parts = raw.split('|')
            if (parts.size != 3) continue
            val lineIndex = parts[0].toIntOrNull() ?: continue
            val expectedTimeMs = parts[1].toLongOrNull() ?: continue
            val origLine = document.lines.getOrNull(lineIndex) ?: continue
            if (origLine.timeMs != expectedTimeMs || origLine.text.isBlank()) continue
            val wordSpecs = parts[2].split(';')
            val words = ArrayList<LyricWord>(wordSpecs.size)
            var prevEndChar = 0
            var prevWordEnd = 0L
            var valid = true
            for (spec in wordSpecs) {
                if (spec.isEmpty()) continue
                val fields = spec.split(':')
                if (fields.size != 4) { valid = false; break }
                val sChar = fields[0].toIntOrNull()
                val eChar = fields[1].toIntOrNull()
                val wTime = fields[2].toLongOrNull()
                val wDur = fields[3].toLongOrNull()
                if (sChar == null || eChar == null || wTime == null || wDur == null ||
                    sChar < prevEndChar || eChar <= sChar || eChar > origLine.text.length ||
                    wTime < 0L || wDur <= 0L || wTime < prevWordEnd
                ) {
                    valid = false
                    break
                }
                words += LyricWord(
                    text = origLine.text.substring(sChar, eChar),
                    timeMs = wTime,
                    durationMs = wDur,
                    startChar = sChar,
                    endChar = eChar,
                )
                prevEndChar = eChar
                prevWordEnd = wTime + wDur
            }
            if (valid && words.isNotEmpty()) {
                result[lineIndex] = origLine.copy(
                    words = words,
                    wordTimingsEstimated = false,
                    wordTimingsAligned = true,
                    wordTimingsVocalGuided = false,
                )
            }
        }
        result
    }

    fun write(key: String, alignedLines: Map<Int, LyricLine>) {
        synchronized(lock) {
            if (alignedLines.isEmpty()) return
            runCatching {
                if (!directory.exists()) directory.mkdirs()
                val target = File(directory, "$key.txt")
                val temp = File(directory, "$key.tmp")
                val payload = buildString {
                    append(HEADER).append('\n')
                    for ((index, line) in alignedLines.entries.sortedBy { it.key }) {
                        if (line.timingSource != LyricTimingSource.AI_ALIGNED || line.words.isEmpty()) continue
                        append(index).append('|').append(line.timeMs).append('|')
                        line.words.forEachIndexed { idx, w ->
                            if (idx > 0) append(';')
                            append(w.startChar).append(':').append(w.endChar)
                                .append(':').append(w.timeMs).append(':').append(w.durationMs)
                        }
                        append('\n')
                    }
                }
                if (payload.length <= HEADER.length + 1) return@runCatching
                temp.writeText(payload, Charsets.UTF_8)
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                pruneLocked()
            }
        }
    }

    private fun pruneLocked() {
        val files = directory.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") } ?: return
        if (files.size <= MAX_ENTRIES) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_ENTRIES).forEach { it.delete() }
    }

    private companion object {
        const val HEADER = "SONG-AI-ALIGN-CACHE-V1"
        const val MAX_ENTRIES = 200
        const val MAX_FILE_BYTES = 256L * 1024L
    }
}
