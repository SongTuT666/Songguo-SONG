package com.songguomusic.app.player

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal enum class RhythmPercussiveStatus { WARMING, READY, SILENT, UNKNOWN_CLOCK, UNSUPPORTED }

/** Spectral soft-mask power shares, not isolated instrument stems or reconstructed audio. */
internal data class RhythmPercussiveEvidence(
    val sourceFrame: Long = -1L,
    val sampleTimeUs: Long = Long.MIN_VALUE,
    val ready: Boolean = false,
    val confidence: Float = 0f,
    val percussiveRatio: Float = 0f,
    val harmonicRatio: Float = 0f,
    val residualRatio: Float = 1f,
    val energy: Float = 0f,
    val status: RhythmPercussiveStatus = RhythmPercussiveStatus.WARMING,
)

/**
 * Causal harmonic/percussive evidence: Hann STFT, past-only temporal median,
 * frequency median and p=2 soft masks with an explicit ambiguous residual.
 * Algorithm: D. FitzGerald, DAFx2010, Harmonic/Percussive Separation Using Median
 * Filtering. This independent implementation reuses SONG's existing FFT only.
 *
 * Audio is untouched. Analysis-only causal low-pass/resampling bounds cost at16kHz.
 * Stereo spectra are combined as mean power, so opposite phase cannot cancel.
 * No future frames, inverse FFT, timer, player, microphone, model or new dependency.
 *
 * addFrame synchronously consumes the decoder's reused channels array and never
 * retains it. Consumer must match source epoch and freshness before using latest;
 * low confidence/unknown is a fallback, never a reason to veto a genuine onset.
 */
internal class RhythmPercussiveSeparator(val sourceRate: Int, val channels: Int) {
    init { require(sourceRate in 8_000..384_000); require(channels in 1..32) }
    val supported = channels <= 2
    val analysisRate = minOf(sourceRate, 16_000)
    val windowSize = if (analysisRate < 12_000) 256 else 512
    val hopSize = windowSize / 4
    private val bins = windowSize / 2 + 1
    private val temporalSize = 5
    private val radius = 4
    private val marginSquared = 1.4f * 1.4f
    private val activeChannels = if (supported) channels else 0
    private val ring = Array(activeChannels) { FloatArray(windowSize) }
    private val real = Array(activeChannels) { FloatArray(windowSize) }
    private val imaginary = Array(activeChannels) { FloatArray(windowSize) }
    private val hann = FloatArray(windowSize) { (.5 - .5 * cos(2 * PI * it / (windowSize - 1))).toFloat() }
    private val windowSquareSum = hann.sumOf { (it * it).toDouble() }
    private val powers = FloatArray(bins)
    private val history = Array(temporalSize) { FloatArray(bins) }
    private val temporalScratch = FloatArray(temporalSize)
    private val frequencyScratch = FloatArray(radius * 2 + 1)
    private val previous = DoubleArray(activeChannels)
    private val filtered = DoubleArray(activeChannels)
    private val lowPass = Array(if (supported && sourceRate > analysisRate) channels else 0) {
        arrayOf(LowPass(sourceRate, analysisRate * .40), LowPass(sourceRate, analysisRate * .40))
    }
    private val resampleStep = sourceRate.toDouble() / analysisRate
    private var phase = 0.0
    private var havePrevious = false
    private var write = 0
    private var filled = 0
    private var hop = 0
    private var historyWrite = 0
    private var historyCount = 0
    private val frameDurationUs = if (sourceRate > 0) 1_000_000L / sourceRate else 0L
    private val clockToleranceUs = if (sourceRate > 0) maxOf(4L, 2_000_000L / sourceRate) else 4L
    private var expectedFrame = Long.MIN_VALUE
    private var previousTimeUs = Long.MIN_VALUE
    var analysisFrames = 0L; private set
    var fftTransforms = 0L; private set
    var latest = RhythmPercussiveEvidence(status = if (supported) RhythmPercussiveStatus.WARMING else RhythmPercussiveStatus.UNSUPPORTED)
        private set

    fun reset() {
        ring.forEach { it.fill(0f) }; history.forEach { it.fill(0f) }
        lowPass.forEach { pair -> pair.forEach { it.reset() } }
        previous.fill(0.0); filtered.fill(0.0)
        phase = 0.0; havePrevious = false; write = 0; filled = 0; hop = 0
        historyWrite = 0; historyCount = 0; expectedFrame = Long.MIN_VALUE; previousTimeUs = Long.MIN_VALUE
        analysisFrames = 0L; fftTransforms = 0L
        latest = RhythmPercussiveEvidence(status = if (supported) RhythmPercussiveStatus.WARMING else RhythmPercussiveStatus.UNSUPPORTED)
    }

    fun addFrame(samples: FloatArray, sourceFrame: Long, sampleTimeUs: Long = Long.MIN_VALUE): RhythmPercussiveEvidence? {
        require(sourceFrame >= 0L)
        if (!supported) return null
        if (samples.size != channels) { reset(); return null }
        val discontinuous = expectedFrame != Long.MIN_VALUE && (sourceFrame != expectedFrame ||
            (sampleTimeUs == Long.MIN_VALUE) != (previousTimeUs == Long.MIN_VALUE) ||
            sampleTimeUs != Long.MIN_VALUE && previousTimeUs != Long.MIN_VALUE &&
            kotlin.math.abs(sampleTimeUs - previousTimeUs - frameDurationUs) > clockToleranceUs)
        if (discontinuous) reset()
        expectedFrame = sourceFrame + 1; previousTimeUs = sampleTimeUs
        if (sampleTimeUs == Long.MIN_VALUE) {
            if (latest.status != RhythmPercussiveStatus.UNKNOWN_CLOCK)
                latest = RhythmPercussiveEvidence(status = RhythmPercussiveStatus.UNKNOWN_CLOCK)
            return null
        }
        for (channel in 0 until activeChannels) {
            val value = samples[channel].let { if (it.isFinite()) it.toDouble().coerceIn(-1.0, 1.0) else 0.0 }
            filtered[channel] = if (lowPass.isEmpty()) value else lowPass[channel][1].step(lowPass[channel][0].step(value))
        }
        var result: RhythmPercussiveEvidence? = null
        if (!havePrevious) {
            previous[0] = filtered[0]
            if (activeChannels > 1) previous[1] = filtered[1]
            havePrevious = true
            result = push(1.0, sourceFrame, sampleTimeUs)
            phase = resampleStep
        } else {
            phase -= 1.0
            if (phase <= 1e-10) {
                result = push((1.0 + phase).coerceIn(0.0, 1.0), sourceFrame, sampleTimeUs)
                phase += resampleStep
            }
            previous[0] = filtered[0]
            if (activeChannels > 1) previous[1] = filtered[1]
        }
        return result
    }

    private fun push(fraction: Double, sourceFrame: Long, timeUs: Long): RhythmPercussiveEvidence? {
        for (channel in 0 until activeChannels)
            ring[channel][write] = (previous[channel] + (filtered[channel] - previous[channel]) * fraction).toFloat()
        write++; if (write == windowSize) write = 0
        if (filled < windowSize) { filled++; if (filled < windowSize) return null; hop = 0 }
        else if (++hop < hopSize) return null
        hop = 0
        return analyze(sourceFrame, timeUs)
    }

    private fun analyze(sourceFrame: Long, timeUs: Long): RhythmPercussiveEvidence {
        val reBuf = real[0]
        val imBuf = imaginary[0]
        if (activeChannels == 2) {
            // Pack real L and R into a single complex FFT via conjugate symmetry:
            // (|L[k]|^2 + |R[k]|^2) / 2 = 0.25 * (|Z[k]|^2 + |Z[N-k]|^2), halving FFT CPU identically.
            val ringL = ring[0]
            val ringR = ring[1]
            var cursor = write
            for (i in 0 until windowSize) {
                val w = hann[i]
                reBuf[i] = ringL[cursor] * w
                imBuf[i] = ringR[cursor] * w
                cursor++; if (cursor == windowSize) cursor = 0
            }
            Fft.fft(reBuf, imBuf); fftTransforms++
            val dcRe = reBuf[0]; val dcIm = imBuf[0]
            powers[0] = 0.5f * (dcRe * dcRe + dcIm * dcIm)
            val nyq = bins - 1
            val nyqRe = reBuf[nyq]; val nyqIm = imBuf[nyq]
            powers[nyq] = 0.5f * (nyqRe * nyqRe + nyqIm * nyqIm)
            for (bin in 1 until nyq) {
                val r1 = reBuf[bin]; val i1 = imBuf[bin]
                val mirror = windowSize - bin
                val r2 = reBuf[mirror]; val i2 = imBuf[mirror]
                powers[bin] = 0.25f * (r1 * r1 + i1 * i1 + r2 * r2 + i2 * i2)
            }
        } else {
            val ring0 = ring[0]
            var cursor = write
            for (i in 0 until windowSize) {
                reBuf[i] = ring0[cursor] * hann[i]
                imBuf[i] = 0f
                cursor++; if (cursor == windowSize) cursor = 0
            }
            Fft.fft(reBuf, imBuf); fftTransforms++
            for (bin in 0 until bins) {
                val re = reBuf[bin]; val im = imBuf[bin]
                powers[bin] = re * re + im * im
            }
        }
        analysisFrames++
        powers.copyInto(history[historyWrite]); historyWrite = (historyWrite + 1) % temporalSize
        historyCount = minOf(temporalSize, historyCount + 1)
        if (historyCount < temporalSize)
            return publish(sourceFrame, timeUs, RhythmPercussiveStatus.WARMING)
        var total = 0.0; var harmonic = 0.0; var percussive = 0.0; var residual = 0.0
        for (bin in 1 until bins) {
            val power = powers[bin].toDouble() * if (bin == bins - 1) 1.0 else 2.0
            total += power
            for (i in 0 until temporalSize) temporalScratch[i] = history[i][bin]
            val h = median(temporalScratch, temporalSize).toDouble()
            // Reflect the spectral boundary to keep a fixed odd9-bin median.
            // A truncated even window would break median(power)=median(magnitude)^2.
            for (offset in -radius..radius) {
                val candidate = bin + offset
                val reflected = when {
                    candidate < 1 -> 2 - candidate
                    candidate >= bins -> 2 * (bins - 1) - candidate
                    else -> candidate
                }
                frequencyScratch[offset + radius] = powers[reflected]
            }
            val p = median(frequencyScratch, frequencyScratch.size).toDouble()
            // Both medians are odd-sized, so they commute with squaring nonnegative magnitudes: power
            // avoids square roots yet is the p=2 magnitude soft mask, not a3band heuristic.
            val mh = if (h + p > 1e-20) h / (h + marginSquared * p) else 0.0
            val mp = if (h + p > 1e-20) p / (p + marginSquared * h) else 0.0
            harmonic += power * mh; percussive += power * mp
            residual += power * (1.0 - mh - mp).coerceIn(0.0, 1.0)
        }
        val rms = sqrt(total / (windowSize * windowSquareSum)).coerceIn(0.0, 1.0)
        if (rms < .0001 || total < 1e-16) return publish(sourceFrame, timeUs, RhythmPercussiveStatus.SILENT)
        val h = (harmonic / total).coerceIn(0.0, 1.0)
        val p = (percussive / total).coerceIn(0.0, 1.0)
        val residualShare = (residual / total).coerceIn(0.0, 1.0)
        // Confidence is contrast of the two spectral estimates, not an instrument-label probability.
        val confidence = (kotlin.math.abs(h - p) * (1.0 - residualShare)).coerceIn(0.0, 1.0)
        latest = RhythmPercussiveEvidence(sourceFrame, timeUs, true, confidence.toFloat(), p.toFloat(), h.toFloat(), residualShare.toFloat(), rms.toFloat(), RhythmPercussiveStatus.READY)
        return latest
    }

    private fun publish(frame: Long, timeUs: Long, status: RhythmPercussiveStatus): RhythmPercussiveEvidence {
        latest = RhythmPercussiveEvidence(frame, timeUs, status = status)
        return latest
    }

    private fun median(values: FloatArray, count: Int): Float {
        if (count == 5) return median5(values)
        if (count == 9) return median9(values)
        for (i in 1 until count) {
            val next = values[i]; var j = i - 1
            while (j >= 0 && values[j] > next) { values[j + 1] = values[j]; j-- }
            values[j + 1] = next
        }
        return if (count % 2 == 1) values[count / 2] else (values[count / 2 - 1] + values[count / 2]) * .5f
    }

    /** Fixed branchless-friendly 6-compare median-of-5 network. */
    private fun median5(v: FloatArray): Float {
        var a = v[0]; var b = v[1]; var c = v[2]; var d = v[3]; var e = v[4]
        var t: Float
        if (a > b) { t = a; a = b; b = t }
        if (c > d) { t = c; c = d; d = t }
        if (a > c) { t = a; a = c; c = t; t = b; b = d; d = t }
        if (b > e) { t = b; b = e; e = t }
        if (b > c) { t = b; b = c; c = t; t = e; e = d; d = t }
        return if (c < e) c else e
    }

    /** Optimal 19-compare Paeth median-of-9 network. */
    private fun median9(v: FloatArray): Float {
        var x0 = v[0]; var x1 = v[1]; var x2 = v[2]
        var x3 = v[3]; var x4 = v[4]; var x5 = v[5]
        var x6 = v[6]; var x7 = v[7]; var x8 = v[8]
        var t: Float
        if (x1 > x2) { t = x1; x1 = x2; x2 = t }
        if (x4 > x5) { t = x4; x4 = x5; x5 = t }
        if (x7 > x8) { t = x7; x7 = x8; x8 = t }
        if (x0 > x1) { t = x0; x0 = x1; x1 = t }
        if (x3 > x4) { t = x3; x3 = x4; x4 = t }
        if (x6 > x7) { t = x6; x6 = x7; x7 = t }
        if (x1 > x2) { t = x1; x1 = x2; x2 = t }
        if (x4 > x5) { t = x4; x4 = x5; x5 = t }
        if (x7 > x8) { t = x7; x7 = x8; x8 = t }
        if (x0 > x3) { t = x0; x0 = x3; x3 = t }
        if (x5 > x8) { t = x5; x5 = x8; x8 = t }
        if (x4 > x7) { t = x4; x4 = x7; x7 = t }
        if (x3 > x6) { t = x3; x3 = x6; x6 = t }
        if (x1 > x4) { t = x1; x1 = x4; x4 = t }
        if (x2 > x5) { t = x2; x2 = x5; x5 = t }
        if (x4 > x7) { t = x4; x4 = x7; x7 = t }
        if (x4 > x2) { t = x4; x4 = x2; x2 = t }
        if (x6 > x4) { t = x6; x6 = x4; x4 = t }
        if (x4 > x2) { t = x4; x4 = x2; x2 = t }
        return x4
    }

    private class LowPass(rate: Int, cutoff: Double) {
        private val omega = 2.0 * PI * cutoff / rate
        private val c = cos(omega)
        private val alpha = sin(omega) / sqrt(2.0)
        private val denominator = 1.0 + alpha
        private val b0 = (1.0 - c) / (2 * denominator)
        private val b1 = (1.0 - c) / denominator
        private val a1 = -2.0 * c / denominator
        private val a2 = (1.0 - alpha) / denominator
        private var z1 = 0.0; private var z2 = 0.0
        fun reset() { z1 = 0.0; z2 = 0.0 }
        fun step(x: Double): Double {
            val y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b0 * x - a2 * y
            return y
        }
    }
}
