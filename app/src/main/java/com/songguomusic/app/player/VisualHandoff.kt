package com.songguomusic.app.player

import com.songguomusic.app.player.fusion.FusionOffer
import com.songguomusic.app.player.fusion.FusionTimeline
import com.songguomusic.app.player.fusion.StageTrace

/** Presentation only. The title changes at splitMs while the same bridge is still audible. */
internal data class VisualHandoff(
    val from: String,
    val to: String,
    val lengthMs: Long,
    val splitMs: Long,
    val artwork: String? = null,
    val progress: Float = 0f,
    // Media positions in the two original tracks. A prefetch or a dry handle
    // has no valid clock for the silent deck.
    val fromPositionMs: Long = -1L,
    val toPositionMs: Long = -1L,
    val fromWeight: Float = 0f,
    val toWeight: Float = 0f,
    private val lyrics: BridgeLyricClock? = null,
) {
    fun withBridge(offer: FusionOffer) = copy(
        lengthMs = offer.time.lengthUs / 1000L,
        splitMs = offer.time.splitUs / 1000L,
        lyrics = BridgeLyricClock(offer),
    )

    fun atAudibleTime(audibleMs: Long): VisualHandoff {
        val ms = audibleMs.coerceIn(0L, lengthMs.coerceAtLeast(0L))
        val fraction = ms.toFloat() / lengthMs.coerceAtLeast(1L)
        if (lyrics == null || audibleMs < 0L) {
            return copy(progress = fraction, fromPositionMs = -1L, toPositionMs = -1L,
                fromWeight = 0f, toWeight = 0f)
        }
        val a = lyrics.time.outgoingUs(ms * 1000L)
        val b = lyrics.time.incomingUs(ms * 1000L)
        val hasA = ms < lyrics.lastMs && a in 0L until lyrics.time.durationUs
        val hasB = ms >= lyrics.firstMs && b >= 0L
        val both = hasA && hasB
        return copy(
            progress = fraction,
            fromPositionMs = if (hasA) a / 1000L else -1L,
            toPositionMs = if (hasB) b / 1000L else -1L,
            fromWeight = if (both) lyrics.edge(lyrics.lastMs - ms) * lyrics.vocalPresence(ms, 0) else if (hasA) 1f else 0f,
            toWeight = if (both) lyrics.edge(ms - lyrics.firstMs) * lyrics.vocalPresence(ms, 1) else if (hasB) 1f else 0f,
        )
    }

    /** Ordinary lyrics only. Negative means no independent evidence, zero is measured silence. */
    fun lyricVoice(deck: Int): Float {
        if (!progress.isFinite() || progress !in 0f..1f || fromPositionMs < 0 || toPositionMs < 0)
            return -1f
        return lyrics?.level(progress.toDouble() * lengthMs, deck) ?: -1f
    }

    fun includes(key: String): Boolean =
        lengthMs > 0L && from.isNotBlank() && to.isNotBlank() && from != to && (key == from || key == to)
}

/** A mix tail may outlive its offer. Keep only the warp and compact meter data, never the PCM.
 * dualMs is cumulative energy, so it must not be treated as a contiguous vocal interval. */
internal class BridgeLyricClock(offer: FusionOffer) {
    val time: FusionTimeline = offer.time
    private val trace: StageTrace? = offer.trace
    private val pivot = time.splitUs / 1000L
    // Prefer the actual edit, including the dry handles of native/adaptive renders.
    // Older cached offers may have only the AI window, or only a measured pivot.
    val firstMs = offer.layers?.firstMs?.toLong() ?: offer.span?.enter?.div(48L) ?:
        trace?.firstMs?.toLong() ?: (pivot - if (time.splitBeat == 4) 58L else 600L).coerceAtLeast(0L)
    val lastMs = offer.layers?.lastMs?.toLong() ?: offer.span?.leave?.let { (it + 47L) / 48L } ?:
        trace?.let { it.firstMs + it.data.size / 8 * 20L } ?: (pivot + if (time.splitBeat == 4) 352L else 600L)
    private val attack = ((lastMs - firstMs) / 4f).coerceIn(1f, 280f)
    fun edge(ms: Long): Float = (ms / attack).coerceIn(0f, 1f)

    /** Read the actual 20 ms A/B meter. The existing gate still owns the audible window.
     * A legacy combined trace cannot establish which singer is present. */
    fun level(ms: Double, deck: Int): Float {
        val meter = trace ?: return -1f
        val voices = meter.vocalLevels ?: return -1f
        val count = meter.data.size / 8
        if (deck !in 0..1 || meter.data.size % 8 != 0 || voices.size != count * 2) return -1f
        val local = ms - meter.firstMs
        if (!local.isFinite() || local < 0.0 || local >= count * 20.0) return -1f
        val cursor = (local / 20.0 - .5).coerceIn(0.0, (count - 1).toDouble())
        val frame = cursor.toInt()
        fun strength(at: Int): Float {
            var sum = 0
            for (i in -3..3) {
                val index = (at + i).coerceIn(0, count - 1) * 2 + deck
                sum += (voices[index].toInt() and 255) * (4 - kotlin.math.abs(i))
            }
            val v = ((sum / 16f - 90f) / 124f).coerceIn(0f, 1f)
            return v * v * (3f - 2f * v)
        }
        val start = strength(frame)
        return start + (strength(frame + 1) - start) * (cursor - frame).toFloat()
    }

    // Older AI traces only have combined post-gain voice energy. They can reject an
    // instrumental break, but the lyric documents still have to match their own clocks.
    fun vocalPresence(ms: Long, deck: Int): Float {
        val meter = trace ?: return 1f
        val at = ms - meter.firstMs
        val count = meter.data.size / 8
        if (at !in 0L until count * 20L) return 1f
        val frame = (at / 20L).toInt()
        val vocals = meter.vocalLevels?.takeIf { it.size == count * 2 }
        var peak = 0f
        for (i in maxOf(0, frame - 8)..minOf(count - 1, frame + 5)) {
            val combined = meter.data[i * 8 + 3].toInt() and 255
            val level = if (vocals == null) combined else vocals[i * 2 + deck].toInt() and 255
            // 3 codes/dB. Suppress the floor and bleed more than 24 dB below
            // the lead, preserving short breaths between adjacent words.
            peak = maxOf(peak, minOf(level - 90, level - combined + 72) / 30f)
        }
        return peak.coerceAtMost(1f)
    }
}
