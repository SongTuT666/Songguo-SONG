package com.songguomusic.app.player.fusion

import com.songguomusic.app.player.Fft
import kotlin.math.*

private const val DECIMATION = 4
private const val RATE = TransitionEngine.RATE / DECIMATION
private const val SIZE = 512
private const val HOP = SIZE / 2
private const val PAD = 6

/** A centre estimate aligned to the original 48 kHz PCM. Subtracting the same sample
 * from L and R preserves their difference exactly. The original buffer is never retained. */
internal class VocalProfile(
    private val frames: Int,
    private val stem: FloatArray,
    private val envelope: FloatArray,
) {
    /** Smoothed relative energy of the voiced estimate, not a vocalist classification. */
    fun presence(sec: Double): Double {
        if (!sec.isFinite() || sec < 0.0 || sec * TransitionEngine.RATE >= frames) return 0.0
        val t = sec * RATE / HOP
        val i = t.toInt()
        return envelope[i] + (envelope[i + 1] - envelope[i]) * (t - i)
    }

    fun sample(frame: Int): Float {
        if (frame < 0 || frame >= frames) return 0f
        val i = frame / DECIMATION + PAD
        val phase = frame % DECIMATION
        if (phase == 0) return stem[i]
        val taps = interpolation[phase]
        var value = 0f
        for (k in taps.indices) value += taps[k] * stem[i - PAD + 1 + k]
        return value
    }

    private companion object {
        // Constant-phase interpolation, with equal DC gain for all four phases.
        fun sinc(x: Double) = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
        val interpolation = Array(DECIMATION) { phase ->
            val row = FloatArray(PAD * 2) { i ->
                val x = i - PAD + 1 - phase.toDouble() / DECIMATION
                (sinc(x) * sinc(x / PAD)).toFloat()
            }
            val sum = row.sum()
            for (i in row.indices) row[i] /= sum
            row
        }
    }
}

/**
 * Bounded-memory, non-neural vocal separation for the decoded edge windows.
 * A packed STFT yields mid and side. Two independent harmonic series can share
 * the mask, while fast plucks, isolated attacks and wide material stay in the
 * residual. A sustained centred instrument can still resemble a singer.
 */
internal object VocalSplit {
    private const val HALF_FILTER = 28
    private const val LAST = 202 // 4.73 kHz. Leave cymbals and air in the original.
    private const val EPS = 1e-12f
    private const val LOOKAHEAD = 6 // 128 ms; the analysis is offline, without output latency.
    private const val RING = LOOKAHEAD + 3 // also keep the previous two frames
    private val empty = VocalProfile(0, FloatArray(0), FloatArray(0))
    private val band = FloatArray(HOP) { smooth((it - 4) / 2.65f) * smooth((LAST - it) / 39f) }
    private val weight = FloatArray(12) { 1f - .035f * it }
    private val partials = Array(153) { q -> IntArray(12) { (q * (it + 1) + 4) / 8 } }
    private val window = FloatArray(SIZE) { (.5 - .5 * cos(2 * PI * it / SIZE)).toFloat() }
    private val synthesis = FloatArray(SIZE) { i ->
        val x = window[i]
        val y = window[(i + HOP) % SIZE]
        x / (SIZE * (x * x + y * y))
    }
    // Symmetric Blackman-windowed sinc centred on the actual output frame. Filtering
    // before decimation prevents high percussion from aliasing into the voice band.
    private val filter = FloatArray(HALF_FILTER + 1) { i ->
        val angle = PI * i / HALF_FILTER
        val cutoff = 2.0 * 4900.0 / TransitionEngine.RATE
        val ideal = if (i == 0) cutoff else sin(PI * i * cutoff) / (PI * i)
        (ideal * (.42 + .5 * cos(angle) + .08 * cos(2 * angle))).toFloat()
    }.apply {
        val gain = 2f * sum() - this[0]
        for (i in indices) this[i] /= gain
    }

    fun analyze(pcm: FloatArray): VocalProfile {
        ensureFusionActive()
        if (pcm.size % 2 != 0 || pcm.size < 2 * SIZE * DECIMATION) return empty
        val frames = pcm.size / 2
        val count = (frames + DECIMATION - 1) / DECIMATION
        val hops = (count + HOP - 1) / HOP
        val stem = FloatArray(count + 2 * PAD)
        val envelope = FloatArray(hops + 1)
        val quiet = BooleanArray(hops + 1)
        val work = Worker()
        for (t in 0..hops + LOOKAHEAD) {
            if (t % 4 == 0) ensureFusionActive()
            if (!work.read(pcm, t)) return empty
            val at = t - LOOKAHEAD
            if (at >= 0) envelope[at] = work.separate(at, stem, count, quiet)
        }
        // Bridge a consonant, but do not invent a sustained line in a measured gap.
        for (i in 1..hops) envelope[i] = max(envelope[i], (if (quiet[i]) .20f else .75f) * envelope[i - 1])
        for (i in hops - 1 downTo 0) envelope[i] = max(envelope[i], (if (quiet[i]) .20f else .59f) * envelope[i + 1])
        return VocalProfile(frames, stem, envelope)
    }

    private class Spectrum {
        val real = FloatArray(HOP)
        val imag = FloatArray(HOP)
        val mid = FloatArray(HOP)
        val side = FloatArray(HOP)
        val local = FloatArray(HOP)
    }

    private class Worker {
        private val spectra = Array(RING) { Spectrum() }
        private val mid = FloatArray(SIZE)
        private val side = FloatArray(SIZE)
        private val re = FloatArray(SIZE)
        private val im = FloatArray(SIZE)
        private val stable = FloatArray(HOP)
        private val tonal = FloatArray(HOP)
        private val peaks = FloatArray(HOP)
        private val plucks = FloatArray(HOP)
        private val matches = FloatArray(HOP)
        private val distance = FloatArray(HOP)
        private var previousPitch = 0
        private var evidence = 0f

        fun read(pcm: FloatArray, t: Int): Boolean {
            mid.copyInto(mid, 0, HOP, SIZE)
            side.copyInto(side, 0, HOP, SIZE)
            for (j in 0 until HOP) {
                val at = (t * HOP + j) * DECIMATION * 2
                var l = 0f
                var r = 0f
                if (at < pcm.size) {
                    l = filter[0] * pcm[at]
                    r = filter[0] * pcm[at + 1]
                    if (at >= HALF_FILTER * 2 && at + HALF_FILTER * 2 < pcm.size) {
                        for (k in 1..HALF_FILTER) {
                            val d = k * 2
                            l += filter[k] * (pcm[at - d] + pcm[at + d])
                            r += filter[k] * (pcm[at - d + 1] + pcm[at + d + 1])
                        }
                    } else {
                        for (k in -HALF_FILTER..HALF_FILTER) {
                            val pos = at + 2 * k
                            if (k == 0 || pos !in pcm.indices) continue
                            l += filter[abs(k)] * pcm[pos]
                            r += filter[abs(k)] * pcm[pos + 1]
                        }
                    }
                }
                mid[HOP + j] = .5f * (l + r)
                side[HOP + j] = .5f * (l - r)
            }
            for (i in 0 until SIZE) {
                re[i] = mid[i] * window[i]
                im[i] = side[i] * window[i]
            }
            Fft.fft(re, im)
            val f = spectra[t % RING]
            for (k in 1..LAST + 4) {
                val mr = (re[k] + re[SIZE - k]) * .5f
                val mi = (im[k] - im[SIZE - k]) * .5f
                val sr = (im[k] + im[SIZE - k]) * .5f
                val si = (re[SIZE - k] - re[k]) * .5f
                f.real[k] = mr
                f.imag[k] = mi
                f.mid[k] = mr * mr + mi * mi
                f.side[k] = sr * sr + si * si
                if (!(f.mid[k] + f.side[k]).isFinite()) return false
            }
            for (k in 4..LAST + 1) f.local[k] = f.mid[k - 1] + f.mid[k] + f.mid[k + 1]
            return true
        }

        // A struck string has a sharp attack followed by a consistent fall in
        // both halves of the next 128 ms. A held vowel ending abruptly should
        // fail the attack test, a vibrato should fail the two decay tests.
        // Track local three-bin power rather than individual moving FFT peaks.
        private fun detectPlucks(t: Int) {
            val before = spectra[(t + RING - 2) % RING].local
            val past = spectra[(t + RING - 1) % RING].local
            val now = spectra[t % RING].local
            val one = spectra[(t + 1) % RING].local
            val two = spectra[(t + 2) % RING].local
            val three = spectra[(t + 3) % RING].local
            val four = spectra[(t + 4) % RING].local
            val five = spectra[(t + 5) % RING].local
            val six = spectra[(t + 6) % RING].local
            for (k in 4..LAST + 1) {
                val peak = max(now[k], one[k]) + EPS
                // Keep the decaying tail out of the stem; release upon new energy.
                if (plucks[k] > 0f) {
                    plucks[k] *= .993f * smooth((1.28f - now[k] / (past[k] + EPS)) / .38f)
                }
                if (before[k] >= .86f * peak) continue
                val near = .5f * (two[k] + three[k])
                val far = .5f * (five[k] + six[k])
                if (near >= .94f * peak || far >= .64f * peak) continue
                val attack = smooth((.86f - before[k] / peak) / .55f)
                val decay = smooth((.94f - near / peak) / .33f) * smooth((.64f - far / peak) / .37f)
                val middle = three[k] + four[k]
                val falling = smooth((1.03f - middle / (one[k] + two[k] + EPS)) / .36f) *
                    smooth((1.04f - far / (.5f * middle + EPS)) / .39f)
                plucks[k] = max(plucks[k], attack * decay * falling)
            }
        }

        // A small continuity bonus breaks near ties, never creates evidence.
        private fun findPitch(prior: Int): Int {
            for (k in 4 until LAST) {
                matches[k] = max(peaks[k], .72f * max(peaks[k - 1], peaks[k + 1]))
            }
            var best = 0
            var rank = 0f
            evidence = 0f
            for (q in 32..152) {
                var score = 0f
                val bins = partials[q]
                for (h in bins.indices) {
                    val k = bins[h]
                    if (k >= LAST) break
                    score += weight[h] * matches[k]
                }
                val candidate = score + .02125f * max(0, 4 - abs(q - prior))
                if (candidate > rank) {
                    best = q
                    rank = candidate
                    evidence = score
                }
            }
            return best
        }

        fun separate(t: Int, stem: FloatArray, count: Int, quiet: BooleanArray): Float {
            val f = spectra[t % RING]
            val m = f.mid
            val before = spectra[(t + RING - 2) % RING].mid
            val past = spectra[(t + RING - 1) % RING].mid
            val next = spectra[(t + 1) % RING].mid
            val after = spectra[(t + 2) % RING].mid
            val prior = previousPitch
            previousPitch = 0
            detectPlucks(t)
            var total = 0f
            var loudest = EPS
            var midPower = 0f
            var magnitude = 0f
            var harmonicPower = 0f
            var formants = 0f
            for (k in 4..LAST + 1) {
                val h = median(before[k], past[k], m[k], next[k], after[k])
                val s = f.side[k]
                // A hard-panned instrument has equal mid and side energy.
                val centre = max(0f, (m[k] - .85f * s) / (m[k] + .95f * s + EPS))
                stable[k] = centre * min(1f, h / (.22f * m[k] + EPS)) * (1f - .97f * plucks[k])
                // Two neighbouring voices can raise just one side of the noise floor.
                val left = m[k - 3] + m[k - 2]
                val right = m[k + 2] + m[k + 3]
                val floor = .06f * (left + right) + .49f * min(left, right)
                tonal[k] = h / (h + floor + EPS)
                if (k >= 6) {
                    total += m[k] + .35f * s
                    loudest = max(loudest, m[k])
                    midPower += m[k]
                    magnitude += sqrt(m[k])
                    val sustained = m[k] * stable[k] * tonal[k]
                    harmonicPower += sustained
                    if (k in 32..149) formants += sustained
                }
            }
            quiet[t] = total < .001f
            if (quiet[t]) return 0f
            // Effective bin count rejects broadband mono noise. Look for sustained
            // energy at 750–3500 Hz to avoid following low plucked notes alone.
            val spread = magnitude * magnitude / (midPower + EPS)
            if (spread >= 133f) return 0f
            val coherent = 1f - smooth((spread - 78f) / 55f)
            val brightness = .1f + .9f * smooth((sqrt(formants / (harmonicPower + EPS)) - .035f) / .155f)
            for (k in 4..LAST) {
                peaks[k] = if (m[k] > m[k - 1] && m[k] >= m[k + 1])
                    stable[k] * tonal[k] * sqrt(sqrt(m[k] / loudest)) else 0f
            }
            val primary = findPitch(prior)
            if (evidence <= 1.04f) return 0f
            previousPitch = primary
            val voice = smooth((evidence - 1.04f) / .99f) * brightness * coherent
            // Only unexplained peaks may support a second singer. Do not count
            // a subharmonic of the lead or a single background note twice.
            val pitch = primary * .125f
            var residual = 0f
            for (k in 4..LAST) {
                distance[k] = abs(k - max(1, (k / pitch).roundToInt()) * pitch)
                peaks[k] *= smooth((distance[k] - 1f) / 1.18f)
                residual += peaks[k]
            }
            val harmony = if (residual > 1.08f) findPitch(0) * .125f else 0f
            val second = if (harmony > 0f) .96f * smooth((evidence - 1.08f) / .86f) else 0f
            re.fill(0f)
            im.fill(0f)
            var selected = 0f
            for (k in 5..LAST) {
                val width = 1.45f + .006f * k
                var comb = 1f - .90f * smooth((distance[k] - .75f) / width)
                if (second > comb) {
                    val delta = abs(k - max(1, (k / harmony).roundToInt()) * harmony)
                    comb = max(comb, second * (1f - smooth((delta - .75f) / width)))
                }
                val narrow = max(tonal[k], .96f * max(tonal[k - 1], tonal[k + 1]))
                val gain = band[k] * voice * comb * stable[k] * narrow
                selected += m[k] * gain * gain
                // Conjugate before the forward FFT for a real inverse transform.
                re[k] = f.real[k] * gain
                re[SIZE - k] = re[k]
                im[k] = -f.imag[k] * gain
                im[SIZE - k] = -im[k]
            }
            Fft.fft(re, im)
            val first = t * HOP - HOP
            for (i in max(0, -first) until min(SIZE, count - first)) {
                stem[PAD + first + i] += re[i] * synthesis[i]
            }
            return min(1f, 1.25f * sqrt(selected / (total + .012f)))
        }
    }

    private fun smooth(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun median(a: Float, b: Float, c: Float, d: Float, e: Float): Float {
        val lower = max(min(a, b), min(c, d))
        val upper = min(max(a, b), max(c, d))
        return max(min(lower, upper), min(e, max(lower, upper)))
    }
}
