package com.songguomusic.app.player

import android.util.Log
import com.hchen.superlyricapi.SuperLyric
import com.hchen.superlyricapi.model.Line
import com.hchen.superlyricapi.model.Lyric
import com.hchen.superlyricapi.model.Word
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.Song
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SuperLyricServerStatus(
    val available: Boolean = false,
    val serverApiVersion: Int = 0,
) {
    val summaryLabel: String
        get() = when {
            !available -> "未检测到本机服务端（静默待机，零开销）"
            serverApiVersion >= 40 -> "已连接服务端（V${serverApiVersion / 10} 整曲逐字文档通道）"
            else -> "已连接兼容服务端（3.x 通道）"
        }
}

/**
 * Pure JVM-testable converter from 松果 SONG's [LyricDocument] to SuperLyricApi 4.0 [Lyric].
 * Enforces every protocol invariant:
 * - non-blank id & title
 * - non-negative, ascending line start timestamps and `end >= start`
 * - authentic word timings only (NATIVE_WORD / AI_ALIGNED), monotonic & bounded inside line span
 * - denoised translations & romanization
 */
internal fun buildSuperLyricDocument(
    song: Song,
    document: LyricDocument?,
    includeTranslation: Boolean,
    includeRoma: Boolean = true,
    offsetMs: Long = 0L,
): Lyric? {
    if (document == null || document.lines.isEmpty()) return null
    val id = song.stableKey.trim()
    val title = song.title.trim()
    if (id.isEmpty() || title.isEmpty()) return null

    val normalized = normalizeSystemLyricLines(document.lines)
    if (normalized.isEmpty()) return null

    val durationMs = song.durationMs.coerceAtLeast(0L)
    val builtLines = ArrayList<Line>(normalized.size)
    for (idx in normalized.indices) {
        val sourceLine = normalized[idx]
        val text = sanitizeSingleLineLrc(sourceLine.text).trim()
        if (text.isEmpty()) continue
        val start = shiftLyricMs(sourceLine.timeMs, offsetMs)
        val nextStart = normalized.getOrNull(idx + 1)?.let { shiftLyricMs(it.timeMs, offsetMs) }
        val lineDurMs = sourceLine.durationMs ?: 0L
        val rawEnd = when {
            lineDurMs > 0L -> shiftLyricMs(sourceLine.timeMs + lineDurMs, offsetMs)
            nextStart != null && nextStart > start -> nextStart
            durationMs > start -> durationMs
            else -> start + 4_000L
        }.coerceAtLeast(start)

        val words = buildSuperLyricWords(sourceLine, offsetMs, lineStart = start)
        val end = maxOf(rawEnd, words?.lastOrNull()?.end ?: start)
        val translation = if (includeTranslation && isValidSystemTranslation(text, sourceLine.translation)) {
            sanitizeSingleLineLrc(sourceLine.translation.orEmpty()).trim()
        } else null
        val phonetic = if (includeRoma) {
            sanitizeSingleLineLrc(sourceLine.romanization.orEmpty()).trim().takeIf { it.isNotEmpty() }
        } else null

        builtLines.add(
            Line(
                text,
                start,
                end,
                words,
                translation,
                phonetic,
            ),
        )
    }
    if (builtLines.isEmpty()) return null
    builtLines.sortBy { it.start }

    return runCatching {
        Lyric(
            id,
            title,
            song.displayArtist.trim(),
            song.album.trim(),
            durationMs,
            builtLines,
        )
    }.getOrNull()
}

private fun buildSuperLyricWords(
    line: LyricLine,
    offsetMs: Long,
    lineStart: Long,
): List<Word>? {
    if (!line.hasAuthenticWordTiming()) return null
    val rawWords = line.words
    if (rawWords.isEmpty()) return null
    val text = sanitizeSingleLineLrc(line.text)
    val hasExplicitSpans = rawWords.any { it.startChar != 0 || it.endChar != 0 }
    val out = ArrayList<Word>(rawWords.size)
    var prevStart = lineStart
    var prevCharEnd = 0

    for (w in rawWords) {
        if (w.timeMs < 0L || w.durationMs < 0L) return null
        val wordText = if (hasExplicitSpans) {
            if (w.startChar !in prevCharEnd..text.length || w.endChar !in w.startChar..text.length) return null
            if (w.startChar > 0 && w.startChar < text.length &&
                text[w.startChar - 1].isHighSurrogate() && text[w.startChar].isLowSurrogate()
            ) return null
            if (w.endChar > 0 && w.endChar < text.length &&
                text[w.endChar - 1].isHighSurrogate() && text[w.endChar].isLowSurrogate()
            ) return null
            prevCharEnd = w.endChar
            text.substring(w.startChar, w.endChar)
        } else {
            sanitizeSingleLineLrc(w.text)
        }
        if (wordText.isEmpty()) continue
        val start = shiftLyricMs(w.timeMs, offsetMs).coerceAtLeast(prevStart)
        val end = shiftLyricMs(w.timeMs + w.durationMs, offsetMs).coerceAtLeast(start)
        out.add(Word(wordText, start, end))
        prevStart = start
    }
    if (out.isEmpty()) return null
    out.sortBy { it.start }
    return out
}

/**
 * Decoupled, zero-privilege publisher for the open-source SuperLyricApi 4.0 protocol.
 * Publishes once per track on a single background daemon thread (`@WorkerThread` contract);
 * silently skips when no compatible SuperLyric server is registered on the device.
 */
internal object SuperLyricBridge {
    private const val TAG = "SuperLyricBridge"

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "song-super-lyric").apply { isDaemon = true }
    }

    @Volatile private var publishedAny = false

    fun publish(
        song: Song,
        document: LyricDocument?,
        includeTranslation: Boolean,
        includeRoma: Boolean,
        offsetMs: Long,
    ) {
        val doc = buildSuperLyricDocument(
            song = song,
            document = document,
            includeTranslation = includeTranslation,
            includeRoma = includeRoma,
            offsetMs = offsetMs,
        )
        if (doc == null) {
            clear()
            return
        }
        executor.execute {
            runCatching {
                if (!SuperLyric.isAvailable()) return@execute
                val result = SuperLyric.publisher().publish(doc)
                publishedAny = true
                Log.d(TAG, "publish lines=${doc.lineCount} result=$result")
            }.onFailure { err ->
                Log.d(TAG, "publish skipped: ${err.javaClass.simpleName}")
            }
        }
    }

    fun clear() {
        if (!publishedAny) return
        executor.execute {
            runCatching {
                if (SuperLyric.isAvailable()) {
                    SuperLyric.publisher().clear()
                }
            }.onFailure { err ->
                Log.d(TAG, "clear skipped: ${err.javaClass.simpleName}")
            }
            publishedAny = false
        }
    }

    suspend fun queryStatus(): SuperLyricServerStatus = withContext(Dispatchers.IO) {
        val available = runCatching { SuperLyric.isAvailable() }.getOrDefault(false)
        val version = if (available) {
            runCatching { SuperLyric.serverApiVersion() }.getOrDefault(0)
        } else {
            0
        }
        SuperLyricServerStatus(available = available, serverApiVersion = version)
    }
}
