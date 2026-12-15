package com.songguomusic.app.player

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.lyrics.LrcParser
import com.songguomusic.app.player.fusion.SungPhrases
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** A boundary hint, never an instruction to start the singer at this time.
 * Do not send private local filenames or plugin tracks to a lookup service. */
internal suspend fun LyricsRepository.fusionPhrases(song: Song): SungPhrases {
    if (song.isLocal || song.isTrial || song.source==MusicSource.PLUGIN ||
        song.source==MusicSource.SPOTIFY) return SungPhrases.NONE
    val document = try {
        withTimeoutOrNull(2_300L) {
            peekCachedLyrics(song,includeWordTimings=true,preferNativeWordLines=true)
                ?: loadLyrics(song,includeWordTimings=true,preferNativeWordLines=true,recordReadFailure=false)
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) { null }
    return songPhrases(document)
}

/** Only times and local equivalence classes leave the repository adapter.
 * Guessed syllable durations must not look like a precise release. */
internal fun songPhrases(document: LyricDocument?): SungPhrases {
    if (document==null) return SungPhrases.NONE
    val classes = HashMap<String,Int>()
    val rows = ArrayList<SungPhrases.Line>()
    for (line in document.lines) {
        if (line.timeMs<0 || line.text.isBlank() || LrcParser.isLyricCreditLine(line.text)) continue
        val k = line.text.lowercase().filter { it.isLetterOrDigit() }
        if (k.isEmpty()) continue
        val actual = line.words.takeUnless { line.wordTimingsEstimated }
        val head = actual?.firstOrNull { it.text.isNotBlank() }
        val last = actual?.lastOrNull { it.text.isNotBlank() && it.durationMs>0 }
        val start = head?.timeMs?.takeIf { it>=0 && kotlin.math.abs(it-line.timeMs)<1_500 } ?: line.timeMs
        val end = last?.let { it.timeMs+it.durationMs }?.takeIf { it-start in 120..16_000 }
        val marks=actual.orEmpty().mapNotNull { w ->
            if (w.timeMs<0 || w.durationMs<=0 || w.timeMs !in start-240..start+16_000) return@mapNotNull null
            val token=w.text.lowercase().filter { it.isLetterOrDigit() }
            if (token.isEmpty()) null else SungPhrases.Word(w.timeMs*.001,token.hashCode())
        }
        rows.add(SungPhrases.Line(start*.001,end?.times(.001),classes.getOrPut(k){classes.size},marks))
    }
    return SungPhrases.from(rows)
}
