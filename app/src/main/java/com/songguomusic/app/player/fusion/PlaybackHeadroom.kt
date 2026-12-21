package com.songguomusic.app.player.fusion

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Playback-only protection for 48 kHz prints. Peaks between original frames
 * can be higher than either sample when Media3 needs 44.1, 96 or 192 kHz.
 * The envelope is linked across channels and prepared off the audio thread.
 * It never feeds back into the next render or a decoded stem.
 */
internal class PlaybackHeadroom private constructor(
    private val gains: FloatArray, val correctedMs: Int, val minimum: Float,
) {
    val bytes: Long get() = gains.size.toLong() * Float.SIZE_BYTES

    fun at(frame: Int, fraction: Float): Float {
        val k = frame / HOP
        val u = (frame - k*HOP + fraction) * (1f/HOP)
        return gains[k] + (gains[k+1]-gains[k])*u
    }

    companion object {
        private const val HOP = 48
        private const val CEILING = .954f
        private val SINC_PROBE_FRACTIONS = floatArrayOf(0.25f, 0.5f, 0.75f)

        // The sink uses Catmull-Rom. Split its equivalent cubic Bézier at
        // the midpoint and take the convex hull of both halves. This also
        // bounds non-integral ratios and fractional late-start positions.
        internal fun bound(a: Float, b: Float, c: Float, d: Float): Float {
            val ends = max(abs(b),abs(c))
            if (ends <= .62f && max(abs(a),abs(d)) <= 1f) return ends + (1f+ends)/6
            val l = b + (c-a)/6
            val r = c + (b-d)/6
            if (max(abs(l),abs(r)) <= ends) return ends
            val u = (b+l)*.5f
            val v = (r+c)*.5f
            val mid = (l+r)*.5f
            return max(ends,max(max(abs(u),abs(v)), max(abs(u+mid),abs(mid+v))*.5f))
        }

        fun prepare(pcm: FloatArray): PlaybackHeadroom? {
            val frames = pcm.size/2
            if (frames<2) return null
            val count = (frames+HOP-1)/HOP
            val g = FloatArray(count+1) { 1f }
            var lowest = 1f
            for (k in 0 until count) {
                if (k%512==0) ensureFusionActive()
                val first = k*HOP
                val end = min(frames-1,first+HOP)
                var peak = CEILING
                for (i in first until end) {
                    val p = i*2
                    val prev = max(0,p-2)
                    val next = min(pcm.size-2,p+4)
                    val leftBound = bound(pcm[prev],pcm[p],pcm[p+2],pcm[next])
                    val rightBound = bound(pcm[prev+1],pcm[p+1],pcm[p+3],pcm[next+1])
                    peak = max(peak, max(leftBound, rightBound))
                    // When local samples approach hot territory, also bound true 12-tap Sinc inter-sample peaks.
                    if (leftBound > 0.72f || rightBound > 0.72f) {
                        for (frac in SINC_PROBE_FRACTIONS) {
                            if (leftBound > 0.72f) {
                                peak = max(peak, abs(interpolateFusionSampleRaw(pcm, frames, i, frac, 0)))
                            }
                            if (rightBound > 0.72f) {
                                peak = max(peak, abs(interpolateFusionSampleRaw(pcm, frames, i, frac, 1)))
                            }
                        }
                    }
                }
                if (peak>CEILING) {
                    val scale = CEILING / peak
                    lowest = min(lowest,scale)
                    g[k] = min(g[k],scale)
                    g[k+1] = min(g[k+1],scale)
                }
            }
            if (lowest==1f) return null
            for (k in count-1 downTo 0) g[k]=min(g[k],g[k+1]+.017f)
            for (k in 1..count) g[k]=min(g[k],g[k-1]+.004f)
            // Join the original decoder without stepping its gain. The
            // existing absolute clamp still protects the short edge ramps.
            var touched=0
            for (k in 0..count) {
                val edge=min(k, count-1-k).coerceAtLeast(0)
                if (edge<6) g[k]=1f+(g[k]-1f)*(edge/6f)
                if (k>0 && min(g[k],g[k-1])<1f) touched++
            }
            return PlaybackHeadroom(g,touched,lowest)
        }
    }
}
