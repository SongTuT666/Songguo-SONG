package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricSubtitleMode
import com.songguomusic.app.lyrics.alignment.canOfferMandarinAlignment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The cover keeps the original rows. Only the ordinary lyric sheet uses the arranged score. */
internal class PlayerLyricScore(val source: LyricDocument) {
    val document = OfflineLyricPhonetics.enrichMissingRomanization(source.forPlayerLyrics())
    // Compose restores list coordinates and manual ownership under this structural row layout.
    // Ignore word-timing upgrades (cross-source KRC/QRC or AI overlays) so enriching a playing
    // song never resets LazyColumn scroll position or interrupts manual browsing.
    val browseKey: Int = document.lines.fold(1) { acc, line ->
        var h = acc * 31 + line.timeMs.hashCode()
        h = h * 31 + line.text.hashCode()
        h = h * 31 + (line.translation?.hashCode() ?: 0)
        h = h * 31 + (line.romanization?.hashCode() ?: 0)
        h = h * 31 + if (line.isBackground) 1 else 0
        h * 31 + if (line.isDuet) 1 else 0
    }
    val timeline = LyricTimeline(document)
    val canAlign = document.canOfferMandarinAlignment()
    val hasTranslation = document.lines.any { !it.translation.isNullOrBlank() }

    fun usesRomanization(requested: Boolean) = document.hasRomanization && (requested || !hasTranslation)

    fun effectiveSubtitleMode(requested: LyricSubtitleMode): LyricSubtitleMode = when {
        document.hasRomanization && hasTranslation -> requested
        document.hasRomanization -> LyricSubtitleMode.ROMANIZATION
        else -> LyricSubtitleMode.TRANSLATION
    }
}

internal data class LyricSubtitles(
    val romanization: String? = null,
    val translation: String? = null,
) {
    val isEmpty: Boolean get() = romanization == null && translation == null
}

/** Resolves subtitle line(s) for single-track (translation or romanization) or 3-line simultaneous mode. */
internal fun LyricLine.playerSubtitles(
    mode: LyricSubtitleMode,
    hasTranslation: Boolean,
    hasRomanization: Boolean,
): LyricSubtitles {
    val roma = romanization?.takeIf(String::isNotBlank)
    val trans = translation?.takeIf(String::isNotBlank)
    return when (mode) {
        LyricSubtitleMode.BOTH -> {
            val dedupTrans = trans?.takeUnless { roma != null && it.trim().equals(roma.trim(), ignoreCase = true) }
            LyricSubtitles(romanization = roma, translation = dedupTrans)
        }
        LyricSubtitleMode.ROMANIZATION -> when {
            roma != null -> LyricSubtitles(romanization = roma)
            !hasRomanization && trans != null -> LyricSubtitles(translation = trans)
            else -> LyricSubtitles()
        }
        LyricSubtitleMode.TRANSLATION -> when {
            trans != null -> LyricSubtitles(translation = trans)
            !hasTranslation && roma != null -> LyricSubtitles(romanization = roma)
            else -> LyricSubtitles()
        }
    }
}

/** Keep one subtitle policy when the same line moves between the list and the two singing lanes. */
internal fun LyricLine.playerSubtitle(roman: Boolean): String? {
    if (roman) romanization?.takeIf(String::isNotBlank)?.let { return it }
    return translation?.takeIf(String::isNotBlank)
}

/**
 * Scoped to this player. A cached companion can become the current song during a duet.
 * Key by actual immutable content, never by title, timing adjustment or provider ID alone.
 */
internal class PlayerLyricScores {
    private val lock = Mutex()
    private var current: PlayerLyricScore? = null
    private var previous: PlayerLyricScore? = null

    suspend fun prepare(source: LyricDocument): PlayerLyricScore = withContext(Dispatchers.Default) {
        lock.withLock {
            current?.takeIf { it.source == source } ?: run {
                val score = previous?.takeIf { it.source == source } ?: PlayerLyricScore(source)
                previous = current
                current = score
                score
            }
        }
    }
}
