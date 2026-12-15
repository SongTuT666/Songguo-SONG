package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * Different decoder clocks go through two system mixer inputs. Metering a
 * float print, or guarding B alone, cannot see clipping at that final sum.
 * Use only for a measured smart pickup. Keep relative levels and the
 * equal-power arc intact, and never retain either decoded window.
 */
internal class OverlapHeadroom private constructor(
    val windowMs: Long,
    private val gain: FloatArray,
) {
    fun at(progress: Float): Float {
        if (!progress.isFinite() || progress <= 0f || progress >= 1f) return 1f
        val pos = progress * gain.lastIndex
        val i = pos.toInt().coerceAtMost(gain.lastIndex - 1)
        return gain[i] + (gain[i + 1] - gain[i]) * (pos - i)
    }

    fun forWindow(actualMs: Long): OverlapHeadroom? =
        takeIf { actualMs in windowMs - 100..windowMs + 100 }

    companion object {
        private const val STEP = 384 // about 8 ms of stereo at 48 kHz
        private const val CEILING = .966f

        /** Conservative peak pairs, separately for each polarity of each
         * channel. Adjacent blocks cover small clock differences. A hold
         * accounts for player volume updates and mixer buffering. */
        fun prepare(tail: FloatArray, intro: FloatArray, windowMs: Long): OverlapHeadroom? {
            if (windowMs !in 500..30_000) return null
            val frames = windowMs.toInt() * 48
            if (min(tail.size, intro.size) < 2 * frames) return null
            val n = (frames + STEP - 1) / STEP
            val am = FloatArray(4 * n)
            val bm = FloatArray(4 * n)
            fun meter(x: FloatArray, start: Int, out: FloatArray) {
                for (k in 0 until n) {
                    if (k % 64 == 0) ensureFusionActive()
                    var lp = 0f
                    var ln = 0f
                    var rp = 0f
                    var rn = 0f
                    var p = start + k * STEP * 2
                    val end = start + min(frames, (k + 1) * STEP) * 2
                    while (p < end) {
                        val l = x[p++]
                        val r = x[p++]
                        lp = max(lp, l)
                        ln = max(ln, -l)
                        rp = max(rp, r)
                        rn = max(rn, -r)
                    }
                    out[k*4] = lp
                    out[k*4+1] = ln
                    out[k*4+2] = rp
                    out[k*4+3] = rn
                }
            }
            meter(tail, tail.size - 2 * frames, am)
            meter(intro, 0, bm)
            val g = FloatArray(n + 1) { 1f }
            var needed = false
            for (k in 0 until n) {
                val u = (k + .5) * PI / (2 * n)
                val a = cos(u).toFloat()
                val b = sin(u).toFloat()
                var peak = CEILING
                for (c in 0..3) {
                    val x = am[k*4+c] * a
                    if (x < .02f) continue
                    for (j in max(0,k-2)..min(n-1,k+2)) {
                        val y = bm[j*4+c] * b
                        if (y >= .02f) peak = max(peak, x+y)
                    }
                }
                if (peak <= CEILING || !peak.isFinite()) continue
                val scale = max(.69f, CEILING / peak)
                needed = true
                for (j in max(0,k-14)..min(n,k+15)) g[j] = min(g[j], scale)
            }
            if (!needed) return null
            // Main thread updates at 16 ms. Limit changes across ticks and
            // leave space after a peak, without pumping on repeated kicks.
            for (i in n-1 downTo 0) g[i] = min(g[i], g[i+1]+.007f)
            for (i in 1..n) g[i] = min(g[i], g[i-1]+.004f)
            for (i in 0..n) g[i] = max(g[i], 1f - min(i,n-i)*.008f)
            return OverlapHeadroom(windowMs, g)
        }
    }
}
