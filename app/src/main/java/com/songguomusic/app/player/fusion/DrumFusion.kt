package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Sparse attack strengths in 5 ms windows. No reference to the source PCM. */
internal class DrumProfile(internal val hits: Array<FloatArray>) {
    internal val size get() = hits[0].size
}

/** Times relative to the audible overlap. The existing mixer owns the overall fades. */
internal class DrumPlan(
    val bassPivot: Double,
    private val duration: Double,
    private val curves: Array<FloatArray>?,
    val reducedHits: Int,
) {
    /** Linked stereo multipliers in A low/body/air, B low/body/air order. */
    fun gains(t: Double, out: DoubleArray) {
        if (curves == null || !(t > 0 && t < duration)) {
            out.fill(1.0, 0, 6)
            return
        }
        val pos = t * DrumFusion.FPS
        val i = pos.toInt()
        val f = pos - i
        val u = (min(t, duration - t) / .040).coerceIn(0.0, 1.0)
        val depth = u * u * (3 - 2 * u)
        for (k in 0..5) {
            val v = curves[k]
            out[k] = 1 + depth * (v[i] + f * (v[i + 1] - v[i]) - 1)
        }
    }
}

/**
 * Inspect both channels after stretching. A kick, the body of a snare and the
 * upper attack of a shaker can arrive at different times on the same beat.
 * Only adjust the competing attack, never move a sample or move the song clock.
 */
internal object DrumFusion {
    internal const val FPS = 200
    private const val HOP = TransitionEngine.RATE / FPS
    private val low = 1 - exp(-2 * PI * 178 / TransitionEngine.RATE)
    private val high = 1 - exp(-2 * PI * 3060 / TransitionEngine.RATE)

    // Cascaded low-pass and residual high-pass filters. A single-pole split
    // leaks enough bass into the upper bands to label a lone kick as a cymbal.
    private class Bands {
        private var l1 = 0.0
        private var l2 = 0.0
        private var h1 = 0.0
        private var h2 = 0.0
        fun measure(pcm: FloatArray, from: Int, until: Int, sums: Array<DoubleArray>, at: Int) {
            var bass = 0.0
            var body = 0.0
            var air = 0.0
            var i = from
            while (i < until) {
                val v = pcm[i].toDouble()
                l1 += low * (v - l1)
                l2 += low * (l1 - l2)
                val rest = v - 2 * l1 + l2
                h1 += high * (rest - h1)
                h2 += high * (h1 - h2)
                val top = rest - 2 * h1 + h2
                bass += l2 * l2
                body += h2 * h2
                air += top * top
                i += 2
            }
            sums[0][at] += bass
            sums[1][at] += body
            sums[2][at] += air
        }
    }

    fun analyze(pcm: FloatArray, resolveFlams: Boolean = false): DrumProfile {
        ensureFusionActive()
        val n = pcm.size / (2 * HOP)
        if (pcm.size % 2 != 0 || n !in 16..FPS * 90) return empty()
        val sums = Array(3) { DoubleArray(n + 1) }
        val left = Bands()
        val right = Bands()
        for (i in 0 until n) {
            if (i % 64 == 0) ensureFusionActive()
            val from = 2 * i * HOP
            val to = from + 2 * HOP
            left.measure(pcm, from, to, sums, i + 1)
            right.measure(pcm, from + 1, to, sums, i + 1)
            for (k in 0..2) sums[k][i + 1] += sums[k][i]
        }
        val mean = (sums[0][n] + sums[1][n] + sums[2][n]) / n
        if (!mean.isFinite() || mean < 2 * HOP * 1e-10) return empty()
        val hits = Array(3) { FloatArray(n) }
        val raw = DoubleArray(n)
        for (k in 0..2) {
            val energy = sums[k]
            val width = if (resolveFlams) when (k) { 0 -> 3; 1 -> 2; else -> 2 }
                else when (k) { 0 -> 5; 1 -> 3; else -> 2 }
            val band = sqrt(energy[n] / n)
            if (band < .004 * sqrt(mean)) continue
            val floor = .12 * band + .005 * sqrt(mean)
            val share = when (k) { 0 -> .12; 1 -> .085; else -> .012 }
            val radius = if (resolveFlams) 4 else when (k) { 0 -> 11; 1 -> 7; else -> 4 }
            raw.fill(0.0)
            for (i in width..n - width) {
                val now = energy[i + width] - energy[i]
                val old = energy[i] - energy[i - width]
                if (now <= 1.28 * old) continue
                val total = (sums[0][i + width] - sums[0][i]) +
                    (sums[1][i + width] - sums[1][i]) + (sums[2][i + width] - sums[2][i])
                if (now < share * .28 * total) continue
                // The first few samples of a hat or kick can ring through the
                // middle filter. Confirm a snare body over a full 30 ms as well.
                if (k == 1) {
                    val stop = min(n, i + 6)
                    val other = sums[0][stop] - sums[0][i] + sums[2][stop] - sums[2][i]
                    if (energy[stop] - energy[i] < .15 * other) continue
                }
                val rms = sqrt(now / width)
                if (rms < floor) continue
                val attack = if (resolveFlams && k <= 1) {
                    val powerFloor = floor * floor * width
                    ((now - old) / (now + powerFloor)).coerceIn(0.0, 1.0)
                } else {
                    (rms - 1.13 * sqrt(old / width)) / (rms + floor)
                }
                // Reject slowly sustained notes, particularly in the vocal band.
                val l = min(n, i + 3 * width)
                val r = min(n, l + 3 * width)
                val fall = if (l < r) (1 - sqrt((energy[r] - energy[l]) / (r - l)) / rms)
                    .coerceIn(0.0, 1.0) else 0.0
                val sustain = when (k) { 0 -> .46; 1 -> .14; else -> .48 }
                val prominence = min(1.0, rms / (1.3 * band)) * min(1.0, now / (share * total))
                raw[i] = attack * (sustain + (1 - sustain) * fall) * prominence
            }
            for (i in width..n - width) {
                val w = raw[i]
                if (w < .16) continue
                var peak = true
                for (j in max(0, i - radius)..min(n - 1, i + radius)) {
                    if (raw[j] > w || (raw[j] == w && j > i)) {
                        peak = false
                        break
                    }
                }
                if (peak) hits[k][i] = w.toFloat()
            }
        }
        return DrumProfile(hits)
    }

    private fun empty() = DrumProfile(Array(3) { FloatArray(0) })

    fun arrange(
        a: DrumProfile, b: DrumProfile, fromA: Double, fromB: Double,
        duration: Double, pivot: Double, beat: Double,
    ): DrumPlan {
        ensureFusionActive()
        val fallback = if (pivot.isFinite()) pivot else 0.0
        if (duration !in .2..90.0 || pivot !in 0.0..duration || beat !in .2..2.0 ||
            fromA !in 0.0..90.0 || fromB !in 0.0..90.0) return DrumPlan(fallback, 0.0, null, 0)
        val offsetA = (fromA * FPS).roundToInt()
        val offsetB = (fromB * FPS).roundToInt()
        val n = minOf(ceil(duration * FPS).toInt(), a.size - offsetA, b.size - offsetB)
        if (n < 16) return DrumPlan(pivot, 0.0, null, 0)
        // Give the incoming kick the downbeat. Move only the bass envelope,
        // and only when there is a distinct hit near the nominal handoff.
        var bassPivot = pivot
        var best = .24
        val radius = min(.24, .40 * beat)
        for (i in 0 until n) {
            val t = i.toDouble() / FPS
            if (abs(t - pivot) > radius || t < .1 || duration - t < .1) continue
            val score = b.hits[0][offsetB + i] * (1 - .58 * abs(t - pivot) / radius)
            if (score > best) {
                best = score
                bassPivot = t
            }
        }
        val curves = Array(6) { FloatArray(n + 2) { 1f } }
        var reduced = 0
        for (k in 0..2) {
            ensureFusionActive()
            val x = a.hits[k]
            val y = b.hits[k]
            // The treble has intentional anticipations. Never suppress a
            // 30–60 ms early shaker just because it sits over the same kick.
            val tolerance = when (k) {
                0 -> min(.085, .16 * beat)
                1 -> min(.055, .10 * beat)
                else -> min(.017, .035 * beat)
            }
            val span = (tolerance * FPS).roundToInt()
            val handoff = when (k) {
                0 -> bassPivot - min(.10, .20 * beat)
                1 -> pivot - .10 * beat
                else -> pivot - 1.5 * beat
            }
            for (j in 0 until n) {
                val incoming = y[offsetB + j].toDouble()
                if (incoming == 0.0) continue
                var hit = -1
                var strength = 0.0
                for (i in max(0, j - span)..min(n - 1, j + span)) {
                    val s = x[offsetA + i] * (1.0 - .30 * abs(i - j) / span)
                    if (s > strength) {
                        strength = s
                        hit = i
                    }
                }
                val t = j.toDouble() / FPS
                if (hit < 0) {
                    // Open the incoming tops on real attacks, not on every grid
                    // subdivision. The main envelope still owns the fade-in.
                    if (k == 2 && t < pivot && incoming > .25) {
                        val lead = min(1.0, (pivot - t) / beat)
                        shape(curves[5], j, .24 * lead * incoming, 2, 6)
                    }
                    continue
                }
                val confidence = ((min(strength, incoming) - .15) / .40).coerceIn(0.0, 1.0)
                if (confidence < .12) continue
                // Aligned hits need just a little headroom. A displaced second
                // attack needs a deeper, short dip, never a mute of both decks.
                val separation = min(1.0, abs(j - hit) / (if (k == 0) 5.0 else 3.0))
                val depth = confidence * when (k) {
                    0 -> .32 + .53 * separation
                    1 -> .16 + .45 * separation
                    else -> .08 + .26 * separation
                }
                val keepB = t >= handoff
                val curve = curves[if (keepB) k else k + 3]
                val at = if (keepB) hit else j
                when (k) {
                    0 -> shape(curve, at, -depth, 4, 19)
                    1 -> shape(curve, at, -depth, 3, 11)
                    else -> shape(curve, at, -depth, 2, 6)
                }
                reduced++
            }
        }
        return DrumPlan(bassPivot, min(duration, n.toDouble() / FPS), curves, reduced)
    }

    // A short look-ahead protects the front of the transient. Overlapping
    // releases never multiply together or push a gain beyond its own limit.
    private fun shape(curve: FloatArray, at: Int, change: Double, ahead: Int, release: Int) {
        for (i in max(0, at - ahead)..min(curve.lastIndex, at + release)) {
            val u = if (i < at) (at - i).toDouble() / ahead else max(0, i - at - 2).toDouble() / (release - 2)
            val gain = (1 + change * (1 - u * u * (3 - 2 * u))).toFloat()
            curve[i] = if (change < 0) min(curve[i], gain) else max(curve[i], gain)
        }
    }
}
