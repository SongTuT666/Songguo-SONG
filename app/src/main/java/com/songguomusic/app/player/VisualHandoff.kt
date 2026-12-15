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
