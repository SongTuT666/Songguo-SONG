package com.songguomusic.app.player

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val SESSION_LYRIC_INFO_KEY = "lyricInfo"
internal const val UCAR_LYRICS_WHOLE_KEY = "ucar.media.metadata.LYRICS_WHOLE"
internal const val UCAR_LYRICS_STATUS_KEY = "ucar.media.metadata.LYRICS_STATUS"
internal const val UCAR_LYRICS_LINE_KEY = "ucar.media.metadata.LYRICS_LINE"
internal const val FRAMEWORK_LYRICS_KEY = "android.media.metadata.LYRICS"
internal const val VIVO_SUPPORT_EVENT_KEY = "vivomusicmix.media.metadata.support_event"
internal const val VIVO_LOOP_MODE_KEY = "vivomusicmix.media.metadata.LOOP_MODE"
internal const val VIVO_ACTION_PLAY_MODE = "vivomusicmix.media.action.PLAY_MODE"
internal const val COLOROS_ACTION_TOGGLE_TRANSLATION =
    "io.github.andrealtb.lockscreenlyrics.action.TOGGLE_TRANSLATION"
internal const val ACTION_CYCLE_PLAY_MODE = "com.songguomusic.app.CYCLE_PLAY_MODE"

/** Binder IPC safety cap for whole-LRC metadata strings (leaves ample headroom for artwork & extras). */
internal const val MAX_WHOLE_LRC_CHARS = 48_000

/** Formats milliseconds into LRC line tag `[mm:ss.xxx]`. */
internal fun formatLrcLineTag(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val minutes = safe / 60_000L
    val seconds = (safe % 60_000L) / 1_000L
    val millis = safe % 1_000L
    return "[%02d:%02d.%03d]".format(minutes, seconds, millis)
}

/** Formats milliseconds into ELRC word tag `<mm:ss.xxx>`. */
internal fun formatElrcWordTag(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val minutes = safe / 60_000L
    val seconds = (safe % 60_000L) / 1_000L
    val millis = safe % 1_000L
    return "<%02d:%02d.%03d>".format(minutes, seconds, millis)
}

private fun LyricLine.hasAuthenticWordTiming(): Boolean =
    words.isNotEmpty() && (timingSource == LyricTimingSource.NATIVE_WORD || timingSource == LyricTimingSource.AI_ALIGNED)

private fun shiftLyricMs(rawMs: Long, offsetMs: Long): Long = (rawMs - offsetMs).coerceAtLeast(0L)

/** Returns true when at least one main lyric line carries a non-blank translation. */
internal fun hasPushableTranslation(document: LyricDocument?, includeTranslation: Boolean): Boolean {
    if (!includeTranslation || document == null) return false
    return document.lines.any { !it.isBackground && it.text.isNotBlank() && !it.translation.isNullOrBlank() }
}

/** Returns true when at least one lyric line carries real translation regardless of current toggle state. */
internal fun hasAnyTranslation(document: LyricDocument?): Boolean {
    if (document == null) return false
    return document.lines.any { !it.isBackground && it.text.isNotBlank() && !it.translation.isNullOrBlank() }
}

/** Builds plain `[mm:ss.xxx]text` LRC for `lyric`, `ucar.media.metadata.LYRICS_WHOLE`, and `android.media.metadata.LYRICS`. */
internal fun buildPlainLrc(
    lines: List<LyricLine>,
    offsetMs: Long = 0L,
    includeInlineTranslation: Boolean = false,
    maxChars: Int = MAX_WHOLE_LRC_CHARS,
): String {
    val buf = StringBuilder(lines.size * 36)
    for (line in lines) {
        if (line.isBackground) continue
        val text = line.text.trim()
        if (text.isEmpty()) continue
        val ts = formatLrcLineTag(shiftLyricMs(line.timeMs, offsetMs))
        val entryLen = ts.length + text.length + 1
        if (buf.length + entryLen > maxChars) break
        buf.append(ts).append(text).append('\n')
        if (includeInlineTranslation) {
            val trans = line.translation?.trim().orEmpty()
            if (trans.isNotEmpty() && buf.length + ts.length + trans.length + 1 <= maxChars) {
                buf.append(ts).append(trans).append('\n')
            }
        }
    }
    return buf.toString().trimEnd()
}

/** Builds authentic ELRC `[mm:ss.xxx]<mm:ss.xxx>word...` for `rawLyric`; never fabricates fake word timings. */
internal fun buildAuthenticRawLyric(
    lines: List<LyricLine>,
    offsetMs: Long = 0L,
    includeTrailingEndTag: Boolean = true,
    maxChars: Int = MAX_WHOLE_LRC_CHARS,
): String {
    val mainLines = lines.filter { !it.isBackground && it.text.isNotBlank() }
    if (mainLines.none { it.hasAuthenticWordTiming() }) return ""
    val buf = StringBuilder(mainLines.size * 64)
    for (line in mainLines) {
        val lineStart = shiftLyricMs(line.timeMs, offsetMs)
        val lineBuf = StringBuilder()
        lineBuf.append(formatLrcLineTag(lineStart))
        if (line.hasAuthenticWordTiming()) {
            for (word in line.words) {
                lineBuf.append(formatElrcWordTag(shiftLyricMs(word.timeMs, offsetMs)))
                lineBuf.append(word.text)
            }
            if (includeTrailingEndTag) {
                val last = line.words.last()
                if (last.durationMs > 0L) {
                    lineBuf.append(formatElrcWordTag(shiftLyricMs(last.timeMs + last.durationMs, offsetMs)))
                }
            }
        } else {
            lineBuf.append(line.text.trim())
        }
        lineBuf.append('\n')
        if (buf.length + lineBuf.length > maxChars) break
        buf.append(lineBuf)
    }
    return buf.toString().trimEnd()
}

/** Builds standalone translation lane `[mm:ss.xxx]translation` for `translationLyric` / `translation`. */
internal fun buildTranslationLrc(
    lines: List<LyricLine>,
    offsetMs: Long = 0L,
    maxChars: Int = MAX_WHOLE_LRC_CHARS / 2,
): String {
    val buf = StringBuilder()
    for (line in lines) {
        if (line.isBackground || line.text.isBlank()) continue
        val trans = line.translation?.trim().orEmpty()
        if (trans.isEmpty()) continue
        val ts = formatLrcLineTag(shiftLyricMs(line.timeMs, offsetMs))
        if (buf.length + ts.length + trans.length + 1 > maxChars) break
        buf.append(ts).append(trans).append('\n')
    }
    return buf.toString().trimEnd()
}

/** Builds standalone romanization lane `[mm:ss.xxx]roma` for `roma`. */
internal fun buildRomanizationLrc(
    lines: List<LyricLine>,
    offsetMs: Long = 0L,
    maxChars: Int = MAX_WHOLE_LRC_CHARS / 2,
): String {
    val buf = StringBuilder()
    for (line in lines) {
        if (line.isBackground || line.text.isBlank()) continue
        val roma = line.romanization?.trim().orEmpty()
        if (roma.isEmpty()) continue
        val ts = formatLrcLineTag(shiftLyricMs(line.timeMs, offsetMs))
        if (buf.length + ts.length + roma.length + 1 > maxChars) break
        buf.append(ts).append(roma).append('\n')
    }
    return buf.toString().trimEnd()
}

/**
 * Builds unified `lyricInfo` JSON string consumed by:
 * - ColorOS 15/16/17 Fluid Cloud & ColorOS Live Lyrics Bridge (`lyric`, `rawLyric`, `translationLyric`, `lyricType`, `noLyric`, `provider`, `source`)
 * - HyperOS / HyperLyric / lidesheng standard (`lyric`, `rawLyric`, `translation`, `roma`)
 */
internal fun buildLyricInfoJson(
    songName: String,
    artist: String,
    songId: String,
    document: LyricDocument?,
    includeTranslation: Boolean,
    includeRoma: Boolean = false,
    offsetMs: Long = 0L,
    colorOsMode: Boolean = false,
    album: String? = null,
    trackKey: String? = null,
    sessionGeneration: Long = 0L,
): String? {
    if (document == null || document.lines.isEmpty()) return null
    val trimmedTitle = songName.trim()
    val trimmedArtist = artist.trim()
    if (trimmedTitle.isEmpty()) return null
    val lyric = buildPlainLrc(document.lines, offsetMs = offsetMs, includeInlineTranslation = false)
    if (lyric.isEmpty()) return null

    val rawLyric = buildAuthenticRawLyric(
        lines = document.lines,
        offsetMs = offsetMs,
        includeTrailingEndTag = colorOsMode,
    )
    val transLrc = if (includeTranslation) buildTranslationLrc(document.lines, offsetMs = offsetMs) else ""
    val romaLrc = if (includeRoma) buildRomanizationLrc(document.lines, offsetMs = offsetMs) else ""

    val obj = buildJsonObject {
        put("songName", trimmedTitle)
        put("artist", trimmedArtist.ifEmpty { "未知歌手" })
        if (songId.isNotBlank()) put("songId", songId.trim())
        put("lyric", lyric)
        if (rawLyric.isNotEmpty()) put("rawLyric", rawLyric)
        if (colorOsMode) {
            put("lyricType", 0)
            put("noLyric", false)
            put("provider", "com.songguomusic.app")
            put("source", "com.songguomusic.app-v1")
            if (transLrc.isNotEmpty()) {
                put("translationLyric", transLrc)
                put("translation", transLrc)
            }
            if (romaLrc.isNotEmpty()) put("roma", romaLrc)
            if (!trackKey.isNullOrBlank()) put("trackKey", trackKey)
            if (sessionGeneration > 0L) put("sessionGeneration", sessionGeneration)
        } else {
            if (transLrc.isNotEmpty()) put("translation", transLrc)
            if (romaLrc.isNotEmpty()) put("roma", romaLrc)
        }
        val cleanAlbum = album?.trim().orEmpty()
        if (cleanAlbum.isNotEmpty()) put("album", cleanAlbum)
    }
    return obj.toString()
}

/** Finds the active lyric line text for a given playback position (for Flyme status bar & CarWith single-line display). */
internal fun findActiveLyricLineText(
    document: LyricDocument?,
    positionMs: Long,
    offsetMs: Long = 0L,
    includeTranslation: Boolean = false,
): String {
    if (document == null || document.lines.isEmpty()) return ""
    val mainLines = document.lines.filter { !it.isBackground && it.text.isNotBlank() }
    if (mainLines.isEmpty()) return ""
    val adjustedMs = (positionMs + offsetMs).coerceAtLeast(0L)
    var lo = 0
    var hi = mainLines.lastIndex
    if (adjustedMs < mainLines[0].timeMs) return ""
    while (lo < hi) {
        val mid = (lo + hi + 1) / 2
        if (mainLines[mid].timeMs <= adjustedMs) lo = mid else hi = mid - 1
    }
    val line = mainLines[lo]
    val text = line.text.trim()
    if (!includeTranslation) return text
    val trans = line.translation?.trim().orEmpty()
    return if (trans.isNotEmpty() && trans != text) "$text  $trans" else text
}

/** Computes exact millisecond delay until the next lyric line transition (zero polling). */
internal fun nextLyricBoundaryDelayMs(
    document: LyricDocument?,
    positionMs: Long,
    offsetMs: Long = 0L,
    playbackSpeed: Float = 1f,
): Long? {
    if (document == null || document.lines.isEmpty()) return null
    val mainLines = document.lines.filter { !it.isBackground && it.text.isNotBlank() }
    if (mainLines.isEmpty()) return null
    val adjustedMs = (positionMs + offsetMs).coerceAtLeast(0L)
    val next = mainLines.firstOrNull { it.timeMs > adjustedMs } ?: return null
    val deltaTrackMs = (next.timeMs - adjustedMs).coerceAtLeast(16L)
    val speed = playbackSpeed.coerceIn(0.25f, 4f)
    return (deltaTrackMs / speed).toLong().coerceIn(25L, 60_000L)
}
