package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * The decoder still consumes the complete two original periods. Their common
 * overlap is emitted once. The UI clock follows the audible song, not the number
 * of bytes the decoder has read ahead. Times in this class are microseconds.
 */
internal class FusionTimeline(
    val startUs: Long,
    val durationUs: Long,
    val resumeUs: Long,
    val lengthUs: Long,
    val bpmA: Double,
    val bpmB: Double,
    val splitBeat: Int = 24,
    // A free-time transition has no tempo ramp. Preserve its measured split in samples' time
    // instead of rounding to a beat or pretending we know the tempo.
    val nativeSplitUs: Long = 0L,
    // On wide tempo changes the rate halfway between the songs is reached
    // at the musical handover, even if that beat is late in the bridge.
    val hinged: Boolean = false,
    val early: Boolean = false,
) {
    private val slope = (bpmB - bpmA) / lengthUs
    val native: Boolean get() = nativeSplitUs > 0L
    val splitUs = if (native) nativeSplitUs else if (bpmA in 60.0..170.0 && bpmB in 60.0..170.0 && lengthUs > 0 &&
        splitBeat in 1..88 && bpmA*bpmA + 120e6*slope*splitBeat > 0.0)
        (120e6 * splitBeat / (bpmA + if (hinged) (bpmA+bpmB)*.5
            else sqrt(bpmA*bpmA + 120e6*slope*splitBeat))).roundToLong()
    else 0L
    private val outgoingSlope = if (hinged && splitUs>0) (bpmB-bpmA)*.5/splitUs else slope
    private val incomingSlope = if (hinged && lengthUs>splitUs) (bpmB-bpmA)*.5/(lengthUs-splitUs) else slope
    val savedUs = durationUs + resumeUs - startUs - lengthUs
    // Media3 can defer reading B until its renderer clock is within 10 s of
    // the period boundary. A few packets of A must be able to carry the
    // pre-rendered stereo past the *audible* switch without requesting B.
    // The audio clock then crosses normally, before the first B packet is due.
    val transferUs = splitUs + if (early) min(500_000L,(lengthUs-splitUs)/4) else 0L
    // The final WSOLA hop is anchored to the unwarped incoming audio.
    // Consume its last 12 ms at 1:1 so each output frame can be blended
    // with the matching live decoder frame, even across tiny packets.
    val returnUs = minOf(12_000L, resumeUs / 4, (lengthUs - transferUs) / 4).coerceAtLeast(0L)
    val exitUs = if (splitUs>0) mediaUs(startUs+splitUs-1) else startUs
    private fun withinDecoderBudget(source: Long, output: Long) =
        source > 0 && output > 0 && source <= 4.8*output
    val valid = startUs > 0 && splitUs in 1 until lengthUs &&
        (if (native) !hinged && splitBeat == 0 && bpmA == 0.0 && bpmB == 0.0 &&
            splitUs < durationUs - startUs && lengthUs - splitUs < resumeUs
         else nativeSplitUs == 0L) &&
        mediaUs(startUs + splitUs) >= durationUs && savedUs > 0 &&
        if (early) {
            durationUs-exitUs in 0L..32_000_000L && transferUs-splitUs >= 300_000L &&
                withinDecoderBudget(durationUs-startUs,transferUs) &&
                withinDecoderBudget(resumeUs,lengthUs-transferUs)
        } else durationUs-exitUs in 0L..9_150_000L

    /** Integrated drift of a WSOLA analysis window in 48 kHz frames.
     * Measure from the untouched end of either deck. Across the pivot the
     * second integral starts with the first ramp's accumulated phase and rate.
     */
    fun drift(frames: Double, backwards: Boolean): Double {
        val first = (if (backwards) lengthUs-splitUs else splitUs)*.048
        val second = lengthUs*.048-first
        val delta = if (backwards) (bpmA-bpmB)/bpmB else (bpmB-bpmA)/bpmA
        if (!hinged) return .5*delta*frames*frames/(lengthUs*.048)
        val rest = frames-first
        return .25*delta*(if (rest<=0) frames*frames/first
            else first + 2*rest + rest*rest/second)
    }

    /** The outgoing vocal can continue past the title change. Integrate both
     * halves of the same warp used by BeatWarp instead of extrapolating mediaUs. */
    fun outgoingUs(elapsedUs: Long): Long =
        startUs + elapsedUs + if (native) 0L else (drift(elapsedUs*.048,false)/.048).roundToLong()

    /** Incoming source time before or after the title change. */
    fun incomingUs(elapsedUs: Long): Long {
        val left = lengthUs-elapsedUs
        if (native) return resumeUs-left
        return resumeUs-left-(drift(left*.048,true)/.048).roundToLong()
    }

    // A seek supplies the unwarped source position. Invert the outgoing tempo
    // ramp to enter the very same bridge used during uninterrupted playback.
    fun bridgePositionUs(sourceUs: Long): Long {
        if (native) return maxOf(startUs, sourceUs)
        val x = (sourceUs - startUs).coerceAtLeast(0L)
        return startUs + (2.0 * x / (1.0 + sqrt(1.0 + 2.0 * outgoingSlope * x / bpmA))).roundToLong()
    }

    fun canEnter(sourceUs: Long): Boolean =
        valid && sourceUs <= exitUs-600_000L &&
            (!early || withinDecoderBudget(durationUs-max(startUs,sourceUs),
                startUs+transferUs-bridgePositionUs(sourceUs)))

    /** Playback after a seek starts with ordinary decoder time. Never warp
     * the audio already buffered, or replay the ramp that was skipped. */
    inner class Entry(sourceUs: Long) {
        val sourceStart = max(startUs, sourceUs)
        val bridgeStart = bridgePositionUs(sourceStart)
        val shiftUs = sourceStart - bridgeStart
        val saving = savedUs - shiftUs
        fun writeAt(inputUs: Long): Long = when {
            inputUs >= durationUs -> writtenUs(inputUs)
            inputUs <= sourceStart -> bridgeStart
            else -> bridgeStart + (inputUs - sourceStart) * (startUs + transferUs - bridgeStart) /
                (durationUs - sourceStart)
        }
        // Decoder writes run ahead. The listener reaches a late entry at sourceStart,
        // then follows the original bridge clock through the A -> B title change.
        fun audibleMs(outputUs: Long): Long =
            if (outputUs < sourceStart) -1L else (outputUs - shiftUs - startUs) / 1000L

        fun position(outputUs: Long): Long =
            if (outputUs < sourceStart) outputUs else mediaUs(outputUs - shiftUs)
    }

    // Distribute input consumption across the actual output so that neither
    // the decoder nor the audio thread has to skip a burst of seconds at once.
    fun writtenUs(sourceUs: Long): Long = when {
        sourceUs <= startUs -> sourceUs
        sourceUs < durationUs -> startUs + (sourceUs-startUs)*transferUs/(durationUs-startUs)
        sourceUs < durationUs+resumeUs-returnUs -> startUs + transferUs +
            (sourceUs-durationUs)*(lengthUs-transferUs-returnUs)/(resumeUs-returnUs)
        else -> sourceUs - savedUs
    }

    fun mediaUs(playedUs: Long): Long {
        val t = playedUs - startUs
        return when {
            t <= 0 -> playedUs
            native && t < splitUs -> playedUs
            native -> playedUs + savedUs
            t < splitUs -> startUs + (t * (1 + outgoingSlope * t / (2*bpmA))).roundToLong()
            t < lengthUs -> {
                val left = lengthUs - t
                durationUs + resumeUs - (left * (1 - incomingSlope * left / (2*bpmB))).roundToLong()
            }
            else -> playedUs + savedUs
        }
    }
}
