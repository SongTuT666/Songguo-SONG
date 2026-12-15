package com.songguomusic.app.player.fusion

import com.songguomusic.app.player.Fft
import kotlin.math.*

private const val STEPS = 8
private const val RATE = TransitionEngine.RATE
private val notes = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
private val names = Array(24) { notes[it % 12] + if (it < 12) "maj" else "min" }

// First twelve entries are major, followed by minor at the same roots.
private fun third(id: Int) = if (id < 12) 4 else 3
private fun pitch(id: Int, part: Int) = (id + when (part) {
    0 -> 0
    1 -> third(id)
    else -> 7
}) % 12

private fun keyFit(a: Int, b: Int): Double {
    val majorA = (a + if (a >= 12) 3 else 0) % 12
    val majorB = (b + if (b >= 12) 3 else 0) % 12
    val delta = abs(majorA - majorB) * 7 % 12
    return when (min(delta, 12 - delta)) {
        0 -> if (a == b) 1.0 else .86
        1 -> .72
        2 -> .28
        3 -> -.12
        4 -> -.44
        5 -> -.68
        else -> -.94
    }
}

private fun chordFit(a: Int, b: Int): Double {
    if (a == b) return 1.0
    var common = 0
    var clashes = 0
    for (i in 0..2) for (j in 0..2) {
        when (abs(pitch(a, i) - pitch(b, j))) {
            0 -> common++
            1, 11 -> clashes++
        }
    }
    // Reward a shared tonic or a fourth/fifth. Penalise simultaneous semitones,
    // including a major and minor third over an otherwise identical chord.
    val roots = when (abs(a % 12 - b % 12)) {
        0 -> .1
        5, 7 -> .31
        else -> 0.0
    }
    return (common * .36 + roots - clashes * .34 - .14).coerceIn(-1.0, 1.0)
}

private val keys = DoubleArray(24 * 24) { keyFit(it / 24, it % 24) }
private val chords = DoubleArray(24 * 24) { chordFit(it / 24, it % 24) }

/** Immutable per-window estimates. No PCM, FFT buffers or candidate allocations survive analysis. */
internal class HarmonicProfile(
    private val duration: Double,
    private val frames: Array<Frame>,
    private val chroma: DoubleArray = DoubleArray(0),
) {
    // Reuse the pre-classification pitch pattern. Two repeated vocal runs
    // can share the same key but differ note by note from the verse.
    fun pattern(sec: Double, out: DoubleArray, at: Int) {
        if (chroma.isEmpty() || sec !in 0.0..duration) return
        val q = (sec*STEPS-.5).coerceIn(0.0,chroma.size/12-1.0)
        val first = q.toInt()*12
        val next = min(chroma.size-12,first+12)
        for (i in 0..11) {
            val x = chroma[first+i]
            out[at+i] = x + (chroma[next+i]-x)*(q-q.toInt())
        }
    }

    internal class Frame(val key: Int, val keyWeight: Double, val chord: Int, val chordWeight: Double)

    private fun frame(sec: Double): Frame? {
        if (!(sec >= 0.0 && sec < duration)) return null
        return frames.getOrNull((sec * STEPS).toInt())
    }

    fun label(sec: Double): String {
        val f = frame(sec) ?: return "unknown"
        return if (f.keyWeight > 0.0) names[f.key] else "unknown"
    }

    /** Compare the original, untransposed recordings at two window-relative times. */
    fun match(other: HarmonicProfile, aSec: Double, bSec: Double): Double {
        val a = frame(aSec) ?: return 0.0
        val b = other.frame(bSec) ?: return 0.0
        val key = keys[a.key * 24 + b.key] * min(a.keyWeight, b.keyWeight)
        val chord = chords[a.chord * 24 + b.chord] * min(a.chordWeight, b.chordWeight)
        return .56 * key + .44 * chord
    }

    /** Compare a monophonic stem (solo vocal or isolated bass) against a polyphonic
     * accompaniment. Projects the line's local 0.5 s chroma directly onto the bed's
     * key scale and active chord so 1–2 note phrases and bass ostinatos still detect
     * both consonance and semitone/tritone clashes instead of collapsing to 0. */
    fun matchLine(bed: HarmonicProfile, lineSec: Double, bedSec: Double): Double {
        if (chroma.isEmpty() || !(lineSec >= 0.0 && lineSec < duration)) return 0.0
        val b = bed.frame(bedSec) ?: return 0.0
        val count = chroma.size / 12
        if (count == 0) return 0.0
        val center = (lineSec * STEPS).toInt().coerceIn(0, count - 1)
        var mass = 0.0
        var possible = 0.0
        val local = DoubleArray(12)
        for (i in max(0, center - 2)..min(count - 1, center + 2)) {
            val gain = (3 - abs(i - center)).toDouble()
            possible += gain
            for (j in 0 until 12) {
                val e = gain * chroma[12 * i + j]
                local[j] += e
                mass += e
            }
        }
        val activity = if (possible > 0.0) (mass / possible * 1.8).coerceIn(0.0, 1.0) else 0.0
        if (mass <= 0.0 || activity < .08) return 0.0
        for (j in 0 until 12) local[j] /= mass

        var keyFitNote = 0.0
        if (b.keyWeight > 0.0) {
            val scale = HarmonicMix.scaleTemplate(b.key)
            val root = b.key % 12
            var s = 0.0
            for (j in 0 until 12) s += scale[j] * local[(root + j) % 12]
            keyFitNote = s.coerceIn(-1.0, 1.0) * b.keyWeight
        }
        var chordFitNote = 0.0
        if (b.chordWeight > 0.0) {
            val c0 = pitch(b.chord, 0)
            val c1 = pitch(b.chord, 1)
            val c2 = pitch(b.chord, 2)
            var s = 0.0
            for (pc in 0 until 12) {
                val w = local[pc]
                if (w <= 0.0) continue
                val d0 = min(abs(pc - c0), 12 - abs(pc - c0))
                val d1 = min(abs(pc - c1), 12 - abs(pc - c1))
                val d2 = min(abs(pc - c2), 12 - abs(pc - c2))
                val tone = when {
                    d0 == 0 || d2 == 0 -> 1.0
                    d1 == 0 -> .78
                    d0 == 1 || d1 == 1 || d2 == 1 -> -.85
                    else -> .15
                }
                s += w * tone
            }
            chordFitNote = s.coerceIn(-1.0, 1.0) * b.chordWeight
        }
        val localFit = when {
            b.keyWeight > 0.0 && b.chordWeight > 0.0 -> (.58 * keyFitNote + .42 * chordFitNote) * activity
            b.keyWeight > 0.0 -> keyFitNote * activity
            b.chordWeight > 0.0 -> chordFitNote * activity
            else -> {
                // Both profiles may be sparse/monophonic (e.g., bass pedal vs vocal line).
                // Compare local chroma intervals directly only when the other stem is pitched.
                if (bed.chroma.isEmpty() || !(bedSec >= 0.0 && bedSec < bed.duration)) return 0.0
                val bCount = bed.chroma.size / 12
                if (bCount == 0) return 0.0
                val bCenter = (bedSec * STEPS).toInt().coerceIn(0, bCount - 1)
                var bMass = 0.0
                var bPossible = 0.0
                val otherLocal = DoubleArray(12)
                for (i in max(0, bCenter - 2)..min(bCount - 1, bCenter + 2)) {
                    val gain = (3 - abs(i - bCenter)).toDouble()
                    bPossible += gain
                    for (j in 0 until 12) {
                        val e = gain * bed.chroma[12 * i + j]
                        otherLocal[j] += e
                        bMass += e
                    }
                }
                val bActivity = if (bPossible > 0.0) (bMass / bPossible * 1.8).coerceIn(0.0, 1.0) else 0.0
                if (bMass <= 0.0 || bActivity < .08) return 0.0
                for (j in 0 until 12) otherLocal[j] /= bMass
                var intervalScore = 0.0
                for (p1 in 0 until 12) {
                    val w1 = local[p1]
                    if (w1 <= 0.0) continue
                    for (p2 in 0 until 12) {
                        val w2 = otherLocal[p2]
                        if (w2 <= 0.0) continue
                        val d = min(abs(p1 - p2), 12 - abs(p1 - p2))
                        val c = when (d) {
                            0 -> .85
                            5 -> .70
                            4, 3 -> .55
                            2 -> -.10
                            6 -> -.65
                            else -> -.90 // semitone clash (1 or 11)
                        }
                        intervalScore += w1 * w2 * c
                    }
                }
                intervalScore.coerceIn(-1.0, 1.0) * min(activity, bActivity)
            }
        }
        val a = frame(lineSec)
        return if (a != null && a.keyWeight > 0.0 && b.keyWeight > 0.0) {
            val poly = keys[a.key * 24 + b.key] * min(a.keyWeight, b.keyWeight)
            (.45 * poly + .55 * localFit).coerceIn(-1.0, 1.0)
        } else {
            localFit.coerceIn(-1.0, 1.0)
        }
    }
}

/** Local chroma from the already decoded 48 kHz stereo edges. No pitch shift is applied. */
internal object HarmonicMix {
    private const val N = 2048
    private const val DOWN = 8
    private const val FIRST = 22 // 64 Hz, above most kick fundamentals
    internal const val BASS_FIRST = 14 // ~41 Hz (E1), for isolated kick-free bass stems
    private const val LAST = 512 // 1500 Hz
    private val window = FloatArray(N) { (.5 - .5 * cos(2.0 * PI * it / N)).toFloat() }
    private val unknown = HarmonicProfile.Frame(0, 0.0, 0, 0.0)

    // Tonic, mode-defining third and fifth dominate. The other scale tones let
    // two different melodies agree without requiring coincident chord attacks.
    private val major = doubleArrayOf(1.0, -.46, .40, -.46, .76, .49, -.46, .83, -.46, .47, -.46, .35)
    private val minor = doubleArrayOf(1.0, -.46, .40, .76, -.46, .45, -.46, .83, .48, -.46, .43, -.20)
    internal fun scaleTemplate(keyId: Int): DoubleArray = if (keyId < 12) major else minor

    fun analyze(pcm: FloatArray, minBin: Int = FIRST): HarmonicProfile {
        ensureFusionActive()
        val firstBin = minBin.coerceIn(BASS_FIRST, LAST - 12)
        val samples = pcm.size / 2
        val hop = RATE / STEPS
        val count = (samples + hop - 1) / hop
        val chroma = DoubleArray(12 * count)
        val audible = BooleanArray(count)
        val worker = Spectrum(firstBin)
        for (i in 0 until count) {
            ensureFusionActive()
            worker.extract(pcm, i * hop + hop / 2, chroma, 12 * i)
            audible[i] = worker.audible
        }
        val local = DoubleArray(12)
        val context = DoubleArray(12)
        val extended = DoubleArray(12)
        val scores = DoubleArray(24)
        val frames = Array(count) { index ->
            if (index % 16 == 0) ensureFusionActive()
            if (!audible[index]) return@Array unknown
            // Half a second around the beat, roughly five seconds around the phrase.
            val present = aggregate(chroma, index, 2, local)
            val support = aggregate(chroma, index, 20, context)
            // Onsets can mask every narrow peak for a beat. Keep the spectral
            // gate, pool independent nearby observations for the key only.
            val wider = aggregate(chroma, index, 56, extended)
            val evidence = min(1.0, support * 4.0 + wider * 2.0)
            if (evidence < .40 || support == 0.0 || wider == 0.0) return@Array unknown
            val blend = .28 + .48 * (1.0 - min(1.0, 2.5 * support))
            for (j in 0 until 12) context[j] += blend * (extended[j] - context[j])
            classify(context, local, min(1.0, present * 1.7), evidence, scores)
        }
        return HarmonicProfile(samples.toDouble() / RATE, frames, chroma)
    }

    private class Spectrum(private val firstBin: Int) {
        private val real = FloatArray(N)
        private val imag = FloatArray(N)
        private val power = DoubleArray(LAST + 4)
        var audible = false

        fun extract(pcm: FloatArray, center: Int, output: DoubleArray, offset: Int) {
            val samples = pcm.size / 2
            // Triangular low-pass before decimation. Pack L and R in one FFT.
            // Summing mirrored powers preserves even strongly out-of-phase audio.
            var at = center - N * DOWN / 2
            var prevL = 0f
            var prevR = 0f
            for (j in 0 until N) {
                var l = 0f
                var r = 0f
                var nextL = 0f
                var nextR = 0f
                if (at >= 0 && at <= samples - DOWN) {
                    for (k in 0 until DOWN) {
                        val x = pcm[(at + k) * 2]
                        val y = pcm[(at + k) * 2 + 1]
                        l += x * (DOWN - k)
                        r += y * (DOWN - k)
                        nextL += x * k
                        nextR += y * k
                    }
                }
                real[j] = (l + prevL) * window[j] / (DOWN * DOWN)
                imag[j] = (r + prevR) * window[j] / (DOWN * DOWN)
                prevL = nextL
                prevR = nextR
                at += DOWN
            }
            Fft.fft(real, imag)
            var total = 0.0
            var top = 0.0
            for (k in firstBin - 3..LAST + 3) {
                val p = (real[k] * real[k] + imag[k] * imag[k] +
                    real[N-k] * real[N-k] + imag[N-k] * imag[N-k]).toDouble()
                power[k] = p
                total += p
                top = max(top, p)
            }
            audible = total.isFinite() && total >= .08
            if (!audible || top < .035 * total) return
            var focused = 0.0
            var weight = 0.0
            for (k in firstBin..LAST) {
                val p = power[k]
                if (p < .001 * top || p <= power[k-1] || p < power[k+1]) continue
                val floorPower = .25 * (power[k-3] + power[k-2] + power[k+2] + power[k+3])
                if (floorPower > .15 * p) continue
                val left = sqrt(power[k-1])
                val right = sqrt(power[k+1])
                val middle = sqrt(p)
                // Sub-bin Hann interpolation resolves adjacent semitones in the bass.
                val bin = k + 2 * (right - left) / (2 * middle + left + right)
                val midi = 69.0 + 12.0 * log2(bin * RATE / (N * DOWN * 440.0))
                val note = midi.roundToInt()
                val tuned = (1.0 - (abs(midi - note) - .16).coerceAtLeast(0.0) * 2.2)
                // Do not mistake a strong fundamental's overtones for a major triad.
                var overtone = false
                for (h in 3..7 step 2) {
                    val lower = (bin / h).roundToInt()
                    if (lower >= firstBin && power[lower] > .85 * p) {
                        overtone = true
                        break
                    }
                }
                val amount = sqrt(middle) * tuned * (if (overtone) .12 else 1.0) / (1.0 + k * .002)
                output[offset + note % 12] += amount
                weight += amount
                focused += p + power[k-1] + power[k+1]
            }
            if (weight <= 0.0) return
            val strength = ((focused / total - .24) / .52).coerceIn(0.0, 1.0)
            for (i in offset until offset + 12) output[i] *= strength / weight
        }
    }

    private fun aggregate(input: DoubleArray, center: Int, radius: Int, result: DoubleArray): Double {
        result.fill(0.0)
        var mass = 0.0
        var possible = 0.0
        for (i in max(0, center - radius)..min(input.size / 12 - 1, center + radius)) {
            val gain = (radius + 1 - abs(i - center)).toDouble()
            possible += gain
            for (j in 0 until 12) {
                val e = gain * input[12 * i + j]
                result[j] += e
                mass += e
            }
        }
        if (mass > 0.0) for (j in 0 until 12) result[j] /= mass
        return mass / possible
    }

    private fun classify(
        phrase: DoubleArray, local: DoubleArray, activity: Double, support: Double, scores: DoubleArray,
    ): HarmonicProfile.Frame {
        var key = 0
        var best = -1.0
        var runner = -1.0
        var chord = 0
        var coverage = 0.0
        var diversity = 0
        for (v in phrase) if (v >= .055) diversity++
        if (diversity < 3) return unknown
        for (id in 0 until 24) {
            val template = if (id < 12) major else minor
            var score = 0.0
            for (j in 0 until 12) score += template[j] * phrase[(id + j) % 12]
            scores[id] = score
            if (score > best) {
                runner = best
                best = score
                key = id
            } else if (score > runner) runner = score
            val root = local[id % 12]
            val third = local[(id + third(id)) % 12]
            val fifth = local[(id + 7) % 12]
            val presence = (root + third + fifth) * min(1.0, min(root, min(third, fifth)) / .13)
            if (presence > coverage) {
                chord = id
                coverage = presence
            }
        }
        // Ambiguity between a relative major/minor or a neighbouring fifth
        // should not erase a clearly shared scale. Compare the strongest
        // competing *different* scale before discounting uncertain tonics.
        var competitor = -1.0
        for (id in 0 until 24) if (keys[key * 24 + id] < .7) competitor = max(competitor, scores[id])
        val gap = ((best - runner - .008) / .105).coerceIn(0.0, 1.0)
        val family = ((best - competitor - .025) / .15).coerceIn(0.0, 1.0)
        val keyWeight = support * max(gap, .75 * family) * ((best - .37) / .25).coerceIn(0.0, 1.0)
        val chordWeight = activity * ((coverage - .54) / .37).coerceIn(0.0, 1.0)
        return HarmonicProfile.Frame(key, keyWeight, chord, chordWeight)
    }
}
