package com.songguomusic.app.player.fusion

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Chunked zero-phase 2nd-order Linkwitz-Riley (12 dB/oct, 0-degree phase shift,
 * strictly nonnegative impulse response with zero transient pre-ringing) filter.
 *
 * Uses forward-backward trapezoidal (TPT) 1-pole filtering with an 8 ms overlap margin
 * (decay < -83 dB at 190 Hz, < -180 dB at 850 Hz) so arbitrary complementary bands
 * (LP, LP_hi - LP_lo, x - LP_hi) sum identically to the dry signal with zero comb
 * filtering when blended back against the dry print or handles.
 */
internal class ZeroPhaseBands(private val maxChunkFrames: Int = 2400) {
    companion object {
        const val RATE = 48_000.0
        const val PAD = 384 // 8 ms at 48 kHz

        fun coeff(cutoffHz: Double): Float {
            val g = tan(PI * cutoffHz.coerceIn(20.0, RATE * 0.45) / RATE)
            return (g / (1.0 + g)).toFloat()
        }
    }

    private val work = FloatArray((maxChunkFrames + 2 * PAD) * 2)

    /**
     * Write zero-phase 12 dB/oct low-passed stereo frames for [chunkStart, chunkStart + count)
     * from interleaved stereo [src] (total frames = [totalFrames]) into [dst] (length >= 2 * count).
     */
    fun lowpassChunk(
        src: FloatArray,
        totalFrames: Int,
        chunkStart: Int,
        count: Int,
        a: Float,
        dst: FloatArray,
    ) {
        require(count in 1..maxChunkFrames && dst.size >= 2 * count)
        val lo = max(0, chunkStart - PAD)
        val hi = min(totalFrames, chunkStart + count + PAD)
        val len = hi - lo
        val lead = chunkStart - lo

        // Forward TPT 1-pole pass on interleaved L/R (seeding integrator with edge sample
        // avoids a DC step transient when lo == 0).
        var sL = src[lo * 2]
        var sR = src[lo * 2 + 1]
        for (i in 0 until len) {
            val idx = (lo + i) * 2
            val xL = src[idx]
            val vL = (xL - sL) * a
            val yL = vL + sL
            sL = yL + vL
            work[i * 2] = yL

            val xR = src[idx + 1]
            val vR = (xR - sR) * a
            val yR = vR + sR
            sR = yR + vR
            work[i * 2 + 1] = yR
        }

        // Backward TPT 1-pole pass produces exact zero-phase |H(w)|^2 = LR2 (12 dB/oct).
        sL = work[(len - 1) * 2]
        sR = work[(len - 1) * 2 + 1]
        for (i in len - 1 downTo 0) {
            val idx = i * 2
            val xL = work[idx]
            val vL = (xL - sL) * a
            val yL = vL + sL
            sL = yL + vL

            val xR = work[idx + 1]
            val vR = (xR - sR) * a
            val yR = vR + sR
            sR = yR + vR

            val outIdx = i - lead
            if (outIdx in 0 until count) {
                dst[outIdx * 2] = yL
                dst[outIdx * 2 + 1] = yR
            }
        }
    }
}
