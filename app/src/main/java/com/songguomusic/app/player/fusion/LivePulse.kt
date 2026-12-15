package com.songguomusic.app.player.fusion

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Single audio-thread writer. Retain only 10 ms mean powers of the sound already
 * being played. A scheduler reads the last 12 seconds to predict an outgoing
 * beat. This is not a measurement of the next track or of a vocal stem.
 */
internal class LivePulse {
    private companion object {
        const val HISTORY = 1200
        const val RING = 2048
        const val MASK = RING - 1
    }

    private val power = FloatArray(RING)
    private val center = FloatArray(RING)
    @Volatile private var published = 0L
    @Volatile private var start = 0L
    private var sampleRate = 0
    private var phase = 0
    private var count = 0
    private var m = 0f
    private var s = 0f

    /** Call from the writer on a seek, flush or new item, even at the same sample rate. */
    fun reset() {
        start = published
        phase = 0
        count = 0
        m = 0f
        s = 0f
        energyMs = 0
    }

    /** [rate] is the actual rate of calls, not the undivided PCM sample rate. */
    fun accept(mid: Float, side: Float, rate: Int) {
        if (rate != sampleRate) {
            reset()
            sampleRate = rate
        }
        if (rate !in 100..192_000) return
        if (mid.isFinite() && side.isFinite()) {
            m += mid * mid
            s += side * side
        }
        count++
        // Keep the fractional hop at e.g. 44.1 kHz / 8.
        phase += 100
        if (phase < rate) return
        phase -= rate
        val seq = published
        val i = seq.toInt() and MASK
        center[i] = m / count
        power[i] = (m + s) / count
        m = 0f
        s = 0f
        count = 0
        published = seq + 1L
    }

    private val reading = AtomicBoolean()
    private val sums = DoubleArray(HISTORY + 1)
    private val flux = DoubleArray(HISTORY)
    private val peaks = IntArray(HISTORY / 7 + 1)
    private val bins = DoubleArray(100)

    /** Unsynchronised fallback from the latest measurement, zero if unavailable. */
    @Volatile var energyMs = 0L
        private set

    /**
     * [remainingMs] is relative to the last accepted sample. Call once near the
     * outro on the scheduler. A zero result means no reliable beat prediction.
     */
    fun windowMs(remainingMs: Long): Long {
        if (!reading.compareAndSet(false, true)) return 0L
        try {
            energyMs = 0
            if (remainingMs !in 4_600L..30_000L) return 0L
            val first = start
            val end = published
            val n = min(end - first, HISTORY.toLong()).toInt()
            if (n < 200) return 0L
            val limit = minOf(10_000L, remainingMs - 600, (remainingMs + (end - first) * 10) / 3)
            if (limit < 4_000L) return 0L
            for (i in 0 until n) {
                val j = (end.toInt() - n + i) and MASK
                sums[i + 1] = sums[i] + power[j]
                flux[i] = center[j].toDouble()
            }
            // Publication follows both stores. Reject a reset or a preempted
            // snapshot that could have been overwritten while we read it.
            if (start != first || published - end >= RING - n) return 0L
            val mean = sums[n] / n
            if (!mean.isFinite() || mean < 1e-9) return 0L
            var density = 0.0
            for (i in 0 until n) {
                val total = sums[i + 1] - sums[i]
                density += flux[i] / maxOf(total, .32 * mean)
            }
            // Persistent centre energy increases the risk of covering a phrase.
            // Leave more room for a fading or sparse instrumental tail.
            val recent = (sums[n] - sums[n - 150]) / (150 * mean)
            val target = (9000 - 4500 * density / n + 900 * (1 - recent).coerceIn(-1.0, 1.0))
                .roundToLong().coerceIn(4_000L, limit)
            val result = if (n < 600 || recent < .02) 0L else
                predict(n, mean, remainingMs, target, limit)
            energyMs = target
            if (first != start) {
                energyMs = 0L
                return 0L
            }
            return result
        } finally {
            reading.set(false)
        }
    }

    private fun predict(n: Int, mean: Double, remaining: Long, target: Long, limit: Long): Long {
        // Compare adjacent 30 ms levels. Reject stationary tones and window
        // ripple before folding the peaks onto candidate beat periods.
        var variance = 0.0
        for (i in 10..n step 10) {
            val x = (sums[i] - sums[i - 10]) / 10 - mean
            variance += x * x
        }
        if (variance < .008 * (n / 10) * mean * mean) return 0L
        val floorLevel = .15 * sqrt(3 * mean)
        for (i in 3..n - 3) {
            val after = sqrt(sums[i + 3] - sums[i])
            val before = sqrt(sums[i] - sums[i - 3])
            flux[i] = (after - 1.12 * before) / (after + floorLevel)
        }
        var hits = 0
        var weight = 0.0
        for (i in 9..n - 9) {
            val w = flux[i]
            if (w < .09) continue
            var peak = true
            for (j in 1..6) if (flux[i - j] > w || flux[i + j] >= w) {
                peak = false
                break
            }
            if (peak) {
                peaks[hits++] = i
                weight += w
            }
        }
        if (hits < 6) return 0L
        var period = 0.0
        var anchor = 0.0
        var best = 0.0
        for (q in 142..400) { // 60–169 bpm, one quarter of a hop per step
            val p = q * .25
            val width = p.roundToInt()
            bins.fill(0.0, 0, width)
            for (i in 0 until hits) {
                val at = peaks[i]
                val b = (at * width / p).roundToInt() % width
                bins[b] += flux[at]
            }
            // A slower grid gets fewer chances to match by accident.
            val scale = sqrt(p)
            for (b in 0 until width) {
                var match = bins[b] * 4
                for (j in 1..3) {
                    match += (4 - j) * (bins[(b + j) % width] + bins[(b + width - j) % width])
                }
                val score = match * scale
                if (score > best) {
                    best = score
                    period = p
                    anchor = b * p / width
                }
            }
        }
        if (period <= 0.0) return 0L
        // Fit the actual attack times to avoid accumulating integer-hop error.
        var matched = 0
        var last = 0
        var sw = 0.0
        var sx = 0.0
        var sy = 0.0
        var sxx = 0.0
        var sxy = 0.0
        for (i in 0 until hits) {
            val at = peaks[i]
            val beat = round((at - anchor) / period)
            if (abs(at - anchor - beat * period) > 3.1) continue
            val w = flux[at]
            matched++
            last = at
            sw += w
            sx += w * beat
            sy += w * at
            sxx += w * beat * beat
            sxy += w * beat * at
        }
        if (matched < 6 || matched * period < .55 * n || sw < .32 * weight || n - last > 2.5 * period) return 0L
        val fitted = (sw * sxy - sx * sy) / (sw * sxx - sx * sx)
        if (!fitted.isFinite() || abs(fitted - period) > .55) return 0L
        val origin = (sy - fitted * sx) / sw
        val end = n + remaining / 10.0
        val earliest = ceil((end - limit / 10.0 - origin) / fitted)
        val latest = floor((end - 400 - origin) / fitted)
        if (earliest > latest) return 0L
        val beat = round((end - target / 10.0 - origin) / fitted).coerceIn(earliest, latest)
        return ((end - origin - beat * fitted) * 10).roundToLong()
    }
}
