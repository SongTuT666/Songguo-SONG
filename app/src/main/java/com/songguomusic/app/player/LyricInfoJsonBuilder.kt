package com.songguomusic.app.player

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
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

private val CREDIT_LINE_PREFIX_REGEX = Regex(
    """^(?:作词|作曲|编曲|词|曲|词曲|制作人|制作|混音|混音师|母带|母带处理|录音|录音师|录音棚|监制|出品|出品人|发行|版权|统筹|企划|宣传|和声|和声编写|吉他|贝斯|鼓|键盘|钢琴|弦乐|演唱|原唱|翻唱|OP|SP|Lyrics?\s*by|Composed?\s*by|Arranged?\s*by|Produced?\s*by|Mixed?\s*by|Mastered?\s*by|Written?\s*by)\s*[:：]""",
    RegexOption.IGNORE_CASE,
)

private val INSTRUMENTAL_NOTICE_REGEX = Regex(
    """^(?:纯音乐[，,\s]*请欣赏|此歌曲为没有填词的纯音乐[，,\s]*(?:请您欣赏|请欣赏)?|该歌曲为纯音乐|无歌词|Instrumental)$""",
    RegexOption.IGNORE_CASE,
)

private val PLACEHOLDER_TRANSLATION_REGEX = Regex("""^(?:/+|-+|—+|–+|\.{2,}|…+|·+|\s*)$""")

/** Returns true when a lyric line is a non-sung credit or instrumental notice (e.g. `作词：xxx`). */
internal fun isSystemLyricCreditOrNoticeLine(text: String): Boolean {
    val trimmed = sanitizeSingleLineLrc(text).trim()
    if (trimmed.isEmpty()) return true
    return CREDIT_LINE_PREFIX_REGEX.containsMatchIn(trimmed) ||
        INSTRUMENTAL_NOTICE_REGEX.matches(trimmed)
}

/** Returns true when [translation] carries meaningful text distinct from [original]. */
internal fun isValidSystemTranslation(original: String, translation: String?): Boolean {
    val cleanTrans = sanitizeSingleLineLrc(translation.orEmpty()).trim()
    if (cleanTrans.isEmpty()) return false
    if (PLACEHOLDER_TRANSLATION_REGEX.matches(cleanTrans)) return false
    val cleanOrig = sanitizeSingleLineLrc(original).trim()
    if (cleanTrans.equals(cleanOrig, ignoreCase = true)) return false
    if (isSystemLyricCreditOrNoticeLine(cleanTrans)) return false
    return true
}

/**
 * Normalizes multi-voice / TTML lyric lines into a clean single-track monotonic sequence
 * suitable for OEM Fluid Cloud / status bar / car parsers:
 * - Drops background vocal tracks and blank lines
 * - Stable-sorts by start timestamp
 * - Resolves same-timestamp multi-voice collisions by keeping the richer line
 * - Strips credit/notice metadata lines when genuine sung lines remain
 */
internal fun normalizeSystemLyricLines(
    lines: List<LyricLine>,
    stripCredits: Boolean = true,
): List<LyricLine> {
    val nonBg = lines.filter { !it.isBackground && sanitizeSingleLineLrc(it.text).trim().isNotEmpty() }
    if (nonBg.isEmpty()) return emptyList()

    val sorted = nonBg.sortedBy { it.timeMs }
    val deduped = ArrayList<LyricLine>(sorted.size)
    for (candidate in sorted) {
        val prev = deduped.lastOrNull()
        if (prev != null && prev.timeMs == candidate.timeMs) {
            val prevText = sanitizeSingleLineLrc(prev.text).trim()
            val candText = sanitizeSingleLineLrc(candidate.text).trim()
            val preferCandidate = when {
                candText.equals(prevText, ignoreCase = true) ->
                    candidate.hasAuthenticWordTiming() && !prev.hasAuthenticWordTiming()
                candidate.hasAuthenticWordTiming() != prev.hasAuthenticWordTiming() ->
                    candidate.hasAuthenticWordTiming()
                else -> candText.length > prevText.length
            }
            if (preferCandidate) {
                deduped[deduped.lastIndex] = candidate
            }
        } else {
            deduped.add(candidate)
        }
    }

    if (!stripCredits) return deduped
    val sungOnly = deduped.filterNot { isSystemLyricCreditOrNoticeLine(it.text) }
    return if (sungOnly.isNotEmpty()) sungOnly else deduped
}

private fun formatTimeTag(open: Char, close: Char, ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val minutes = safe / 60_000L
    val seconds = ((safe % 60_000L) / 1_000L).toInt()
    val millis = (safe % 1_000L).toInt()
    val sb = StringBuilder(12)
    sb.append(open)
    if (minutes < 10L) sb.append('0')
    sb.append(minutes)
    sb.append(':')
    sb.append(('0'.code + seconds / 10).toChar())
    sb.append(('0'.code + seconds % 10).toChar())
    sb.append('.')
    sb.append(('0'.code + millis / 100).toChar())
    sb.append(('0'.code + (millis / 10) % 10).toChar())
    sb.append(('0'.code + millis % 10).toChar())
    sb.append(close)
    return sb.toString()
}

/** Formats milliseconds into LRC line tag `[mm:ss.xxx]`. */
internal fun formatLrcLineTag(ms: Long): String = formatTimeTag('[', ']', ms)

/** Formats milliseconds into ELRC word tag `<mm:ss.xxx>`. */
internal fun formatElrcWordTag(ms: Long): String = formatTimeTag('<', '>', ms)

internal fun LyricLine.hasAuthenticWordTiming(): Boolean =
    words.isNotEmpty() && (timingSource == LyricTimingSource.NATIVE_WORD || timingSource == LyricTimingSource.AI_ALIGNED)

internal fun shiftLyricMs(rawMs: Long, offsetMs: Long): Long = (rawMs - offsetMs).coerceAtLeast(0L)

private fun splitsUtf16SurrogatePair(text: String, startChar: Int, endChar: Int): Boolean {
    if (startChar in 1 until text.length &&
        text[startChar - 1].isHighSurrogate() && text[startChar].isLowSurrogate()
    ) return true
    if (endChar in 1 until text.length &&
        text[endChar - 1].isHighSurrogate() && text[endChar].isLowSurrogate()
    ) return true
    return false
}

/** Returns true when at least one main lyric line carries a valid distinct translation. */
internal fun hasPushableTranslation(document: LyricDocument?, includeTranslation: Boolean): Boolean {
    if (!includeTranslation || document == null) return false
    return normalizeSystemLyricLines(document.lines).any {
        isValidSystemTranslation(it.text, it.translation)
    }
}

/** Returns true when at least one lyric line carries real translation regardless of current toggle state. */
internal fun hasAnyTranslation(document: LyricDocument?): Boolean {
    if (document == null) return false
    return normalizeSystemLyricLines(document.lines).any {
        isValidSystemTranslation(it.text, it.translation)
    }
}

/** Replaces embedded CR/LF (e.g. from TTML `<br/>`) 1:1 with spaces so LRC/ELRC lines and UTF-16 word spans stay intact. */
internal fun sanitizeSingleLineLrc(value: String): String =
    if ('\n' in value || '\r' in value) value.replace('\r', ' ').replace('\n', ' ') else value

/** Builds plain `[mm:ss.xxx]text` LRC for `lyric`, `ucar.media.metadata.LYRICS_WHOLE`, and `android.media.metadata.LYRICS`. */
internal fun buildPlainLrc(
    lines: List<LyricLine>,
    offsetMs: Long = 0L,
    includeInlineTranslation: Boolean = false,
    maxChars: Int = MAX_WHOLE_LRC_CHARS,
): String {
    val normalized = normalizeSystemLyricLines(lines)
    val buf = StringBuilder(normalized.size * 36)
    for (line in normalized) {
        val text = sanitizeSingleLineLrc(line.text).trim()
        if (text.isEmpty()) continue
        val ts = formatLrcLineTag(shiftLyricMs(line.timeMs, offsetMs))
        val entryLen = ts.length + text.length + 1
        if (buf.length + entryLen > maxChars) break
        buf.append(ts).append(text).append('\n')
        if (includeInlineTranslation && isValidSystemTranslation(text, line.translation)) {
            val trans = sanitizeSingleLineLrc(line.translation.orEmpty()).trim()
            if (buf.length + ts.length + trans.length + 1 <= maxChars) {
                buf.append(ts).append(trans).append('\n')
            }
        }
    }
    return buf.toString().trimEnd()
}

/**
 * Builds authentic ELRC `[mm:ss.xxx]<mm:ss.xxx>word...` for `rawLyric`;
 * never fabricates fake word timings, enforces monotonic word timestamps, and protects
 * UTF-16 surrogate-pair boundaries so ColorOS / HyperOS parsers never stall on malformed lines.
 */
internal fun buildAuthenticRawLyric(
    lines: List<LyricLine>,
    offsetMs: Long = 0L,
    includeTrailingEndTag: Boolean = true,
    maxChars: Int = MAX_WHOLE_LRC_CHARS,
): String {
    val mainLines = normalizeSystemLyricLines(lines)
    if (mainLines.none { it.hasAuthenticWordTiming() }) return ""
    val buf = StringBuilder(mainLines.size * 64)
    var emittedAuthenticWordLine = false
    for (line in mainLines) {
        val lineStart = shiftLyricMs(line.timeMs, offsetMs)
        val lineBuf = StringBuilder()
        lineBuf.append(formatLrcLineTag(lineStart))
        var lineUsedAuthenticWords = false
        if (line.hasAuthenticWordTiming()) {
            val text = sanitizeSingleLineLrc(line.text)
            val monotonicTimings = run {
                var prevStart = Long.MIN_VALUE
                line.words.all { w ->
                    val ok = w.timeMs >= 0L && w.durationMs >= 0L && w.timeMs >= prevStart
                    if (ok) prevStart = w.timeMs
                    ok
                }
            }
            if (monotonicTimings) {
                val hasExplicitSpans = line.words.any { it.startChar != 0 || it.endChar != 0 }
                val validSpans = hasExplicitSpans && run {
                    var prevEnd = 0
                    line.words.all { w ->
                        val ok = w.startChar in prevEnd..text.length &&
                            w.endChar in w.startChar..text.length &&
                            !splitsUtf16SurrogatePair(text, w.startChar, w.endChar)
                        if (ok) prevEnd = w.endChar
                        ok
                    }
                }
                if (validSpans) {
                    var cursor = 0
                    for (word in line.words) {
                        if (word.startChar > cursor) {
                            lineBuf.append(text, cursor, word.startChar)
                        }
                        lineBuf.append(formatElrcWordTag(shiftLyricMs(word.timeMs, offsetMs)))
                        lineBuf.append(text, word.startChar, word.endChar)
                        cursor = word.endChar
                    }
                    if (cursor < text.length) {
                        lineBuf.append(text, cursor, text.length)
                    }
                    lineUsedAuthenticWords = true
                } else if (!hasExplicitSpans) {
                    for (word in line.words) {
                        lineBuf.append(formatElrcWordTag(shiftLyricMs(word.timeMs, offsetMs)))
                        lineBuf.append(sanitizeSingleLineLrc(word.text))
                    }
                    lineUsedAuthenticWords = true
                }
            }
            if (lineUsedAuthenticWords) {
                emittedAuthenticWordLine = true
                if (includeTrailingEndTag) {
                    val last = line.words.last()
                    if (last.durationMs > 0L) {
                        lineBuf.append(formatElrcWordTag(shiftLyricMs(last.timeMs + last.durationMs, offsetMs)))
                    }
                }
            } else {
                lineBuf.append(text.trim())
            }
        } else {
            lineBuf.append(sanitizeSingleLineLrc(line.text).trim())
        }
        lineBuf.append('\n')
        if (buf.length + lineBuf.length > maxChars) break
        buf.append(lineBuf)
    }
    return if (emittedAuthenticWordLine) buf.toString().trimEnd() else ""
}

/** Builds standalone translation lane `[mm:ss.xxx]translation` for `translationLyric` / `translation`. */
internal fun buildTranslationLrc(
    lines: List<LyricLine>,
    offsetMs: Long = 0L,
    maxChars: Int = MAX_WHOLE_LRC_CHARS / 2,
): String {
    val normalized = normalizeSystemLyricLines(lines)
    val buf = StringBuilder()
    for (line in normalized) {
        if (!isValidSystemTranslation(line.text, line.translation)) continue
        val trans = sanitizeSingleLineLrc(line.translation.orEmpty()).trim()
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
    val normalized = normalizeSystemLyricLines(lines)
    val buf = StringBuilder()
    for (line in normalized) {
        val roma = sanitizeSingleLineLrc(line.romanization.orEmpty()).trim()
        if (roma.isEmpty() || PLACEHOLDER_TRANSLATION_REGEX.matches(roma)) continue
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
    precomputedPlainLrc: String? = null,
): String? {
    if (document == null || document.lines.isEmpty()) return null
    val trimmedTitle = songName.trim()
    val trimmedArtist = artist.trim()
    if (trimmedTitle.isEmpty()) return null
    val lyric = precomputedPlainLrc ?: buildPlainLrc(document.lines, offsetMs = offsetMs, includeInlineTranslation = false)
    if (lyric.isEmpty()) return null

    val rawLyricFull = buildAuthenticRawLyric(
        lines = document.lines,
        offsetMs = offsetMs,
        includeTrailingEndTag = colorOsMode,
    )
    val transLrcFull = if (includeTranslation) buildTranslationLrc(document.lines, offsetMs = offsetMs) else ""
    val romaLrcFull = if (includeRoma) buildRomanizationLrc(document.lines, offsetMs = offsetMs) else ""

    // Keep total lyricInfo JSON safely within Binder IPC budget (~64k chars max) so long
    // tracks with word-by-word ELRC + translation + roma never trigger TransactionTooLargeException.
    val totalBudget = 60_000
    var rawLyric = rawLyricFull
    var transLrc = transLrcFull
    var romaLrc = romaLrcFull
    fun approxSize(): Int = lyric.length + rawLyric.length +
        (if (colorOsMode) transLrc.length * 2 else transLrc.length) + romaLrc.length
    if (approxSize() > totalBudget) romaLrc = ""
    if (approxSize() > totalBudget) {
        val rawBudget = (totalBudget - lyric.length - (if (colorOsMode) transLrc.length * 2 else transLrc.length))
            .coerceAtLeast(0)
        rawLyric = if (rawBudget >= 4_000) {
            buildAuthenticRawLyric(
                lines = document.lines,
                offsetMs = offsetMs,
                includeTrailingEndTag = colorOsMode,
                maxChars = rawBudget,
            )
        } else ""
    }
    if (approxSize() > totalBudget) {
        val transBudget = ((totalBudget - lyric.length - rawLyric.length) / (if (colorOsMode) 2 else 1))
            .coerceAtLeast(0)
        transLrc = if (transBudget >= 1_024) {
            buildTranslationLrc(document.lines, offsetMs = offsetMs, maxChars = transBudget)
        } else ""
    }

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

internal data class ActiveSystemLyricSnapshot(
    val text: String,
    val translation: String?,
)

/** Finds the active normalized lyric line + denoised translation for status bar / car / experimental capsule. */
internal fun findActiveSystemLyricSnapshot(
    document: LyricDocument?,
    positionMs: Long,
    offsetMs: Long = 0L,
): ActiveSystemLyricSnapshot? {
    if (document == null || document.lines.isEmpty()) return null
    val normalized = normalizeSystemLyricLines(document.lines)
    if (normalized.isEmpty()) return null
    val adjustedMs = positionMs + offsetMs
    var active: LyricLine? = null
    for (line in normalized) {
        if (line.timeMs <= adjustedMs) {
            active = line
        } else if (active != null) {
            break
        } else {
            return null
        }
    }
    val line = active ?: return null
    val text = sanitizeSingleLineLrc(line.text).trim()
    if (text.isEmpty()) return null
    val translation = line.translation?.takeIf { isValidSystemTranslation(text, it) }
        ?.let(::sanitizeSingleLineLrc)?.trim()
    return ActiveSystemLyricSnapshot(text = text, translation = translation)
}

/** Finds the active lyric line text for a given playback position (for Flyme status bar & CarWith single-line display). */
internal fun findActiveLyricLineText(
    document: LyricDocument?,
    positionMs: Long,
    offsetMs: Long = 0L,
    includeTranslation: Boolean = false,
): String {
    val snapshot = findActiveSystemLyricSnapshot(document, positionMs, offsetMs) ?: return ""
    if (!includeTranslation) return snapshot.text
    val trans = snapshot.translation.orEmpty()
    return if (trans.isNotEmpty()) "${snapshot.text}  $trans" else snapshot.text
}

/** Computes exact millisecond delay until the next lyric line transition (zero polling). */
internal fun nextLyricBoundaryDelayMs(
    document: LyricDocument?,
    positionMs: Long,
    offsetMs: Long = 0L,
    playbackSpeed: Float = 1f,
): Long? {
    if (document == null || document.lines.isEmpty()) return null
    val normalized = normalizeSystemLyricLines(document.lines)
    if (normalized.isEmpty()) return null
    val adjustedMs = positionMs + offsetMs
    var nextTimeMs: Long? = null
    for (line in normalized) {
        if (line.timeMs > adjustedMs) {
            nextTimeMs = line.timeMs
            break
        }
    }
    val targetMs = nextTimeMs ?: return null
    val deltaTrackMs = (targetMs - adjustedMs).coerceAtLeast(16L)
    val speed = playbackSpeed.coerceIn(0.25f, 4f)
    return (deltaTrackMs / speed).toLong().coerceIn(25L, 60_000L)
}
