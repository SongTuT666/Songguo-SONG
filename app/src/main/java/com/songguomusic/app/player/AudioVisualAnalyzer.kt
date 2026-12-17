package com.songguomusic.app.player

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

const val SPECTRUM_BAND_COUNT = 32

/** Latest immutable event per channel; an unknown media time is never published as a hit. */
data class DrumHit(
    val id: Long = 0L,
    val timeUs: Long = Long.MIN_VALUE,
    val strength: Float = 0f,
    val confidence: Float = 0f,
) {
    companion object { val NONE = DrumHit() }
}

/** Decoded-PCM timbre and discrete drum events on the sink's media timeline, not a BPM guess. */
data class AudioVisualFeatures(
    val bass: Float = 0f,
    val mid: Float = 0f,
    val treble: Float = 0f,
    val energy: Float = 0f,
    val onset: Float = 0f,
    /** Elapsed realtime of publication; the renderer uses this to reject stale snapshots. */
    val capturedAtMs: Long = 0L,
    val presentationTimeUs: Long = Long.MIN_VALUE,
    val beatId: Long = 0L,
    val beatStrength: Float = 0f,
    val beatTimeUs: Long = Long.MIN_VALUE,
    val snap: Float = 0f,
    val playbackPositionUs: Long = Long.MIN_VALUE,
    val clockSynchronized: Boolean = false,
    val beatFromMap: Boolean = false,
    val nextBeatTimeUs: Long = Long.MIN_VALUE,
    val nextBeatStrength: Float = 0f,
    val kick: DrumHit = DrumHit.NONE,
    val snare: DrumHit = DrumHit.NONE,
    val hat: DrumHit = DrumHit.NONE,
)

internal data class AudioVisualFrame(
    val levels: FloatArray,
    val features: AudioVisualFeatures,
    val analysisMode: NativeAudioAnalysisMode = NativeAudioAnalysisMode.FULL,
)

/** Single-worker analysis. All substantial buffers are reused, away from the audio callback. */
internal class AudioVisualAnalyzer @JvmOverloads constructor(
    private val sampleRate: Int,
    private val spectralTransform: (FloatArray, FloatArray) -> Unit = Fft::fft,
) {
    companion object {
        const val WINDOW_SIZE = 2048
        const val HOP_SIZE = WINDOW_SIZE / 4
        private const val SILENCE_RMS = 0.0001f
    }
    init { require(sampleRate > 0) }
    // Preserve a ~43 ms spectral window and ~11 ms hop for high-resolution sources.
    // A fixed 2048 window at 96/192 kHz mistakes low-note phase variation for attacks.
    private val windowSize = when { sampleRate <= 48_000 -> 2048; sampleRate <= 96_000 -> 4096; else -> 8192 }
    private val hopSize = windowSize / 4
    private val samples = FloatArray(windowSize)
    private val hopSqSums = FloatArray(4)
    private var ringWrite = 0
    private var hopFilled = 0
    private var hopSlot = 0
    private var curHopSq = 0f
    private var windowReady = false
    private val real = FloatArray(windowSize)
    private val imaginary = FloatArray(windowSize)
    private val hann = FloatArray(windowSize) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (windowSize - 1))).toFloat()
    }
    private val bandPower = FloatArray(SPECTRUM_BAND_COUNT)
    private val previousBands = FloatArray(SPECTRUM_BAND_COUNT)
    private val envelopes = FloatArray(SPECTRUM_BAND_COUNT)
    private val upperFrequency = minOf(20_000f, sampleRate / 2f)
    private val halfBins = windowSize / 2
    private val binBands = IntArray(halfBins) { bin ->
        val frequency = bin * sampleRate.toFloat() / windowSize
        if (frequency < 30f || frequency > upperFrequency || upperFrequency <= 30f) -1
        else ((ln(frequency / 30f) / ln(upperFrequency / 30f)) * SPECTRUM_BAND_COUNT)
            .toInt().coerceIn(0, SPECTRUM_BAND_COUNT - 1)
    }
    private val binFlags = ByteArray(halfBins) { bin ->
        val f = bin * sampleRate.toFloat() / windowSize
        var bits = 0
        if (f >= 20f && f < 250f) bits = bits or 1
        else if (f >= 250f && f < 2500f) bits = bits or 2
        else if (f >= 2500f && f <= 20_000f) bits = bits or 4
        if (f >= 38f && f < 155f) bits = bits or 8
        if (f >= 130f && f < 420f) bits = bits or 16
        if (f >= 420f && f < 2600f) bits = bits or 32
        if (f >= 1800f && f <= 9000f) bits = bits or 64
        bits.toByte()
    }
    private val halfWindowUs = windowSize / 2L * 1_000_000L / sampleRate
    private val sqrt2 = sqrt(2f)
    private val normalization = 32f / (3f * windowSize * windowSize)
    private val cooldownSamples = (sampleRate * 0.14f).toLong()
    private val hopSeconds = hopSize.toFloat() / sampleRate
    private val attack = (1.0 - exp(-hopSeconds / 0.035)).toFloat()
    private val release = (1.0 - exp(-hopSeconds / 0.22)).toFloat()
    private val onsetDecay = exp(-hopSeconds / 0.095).toFloat()
    private val fluxAdaptation = (1.0 - exp(-hopSeconds / 0.65)).toFloat()
    private val drumPower = FloatArray(4)
    private val drum = DrumOnsetDetector(hopSeconds)
    private var beatTimeUs = Long.MIN_VALUE
    private var kick = DrumHit.NONE
    private var snare = DrumHit.NONE
    private var hat = DrumHit.NONE
    private var filled = 0
    private var sampleCount = 0L
    private var lastOnsetSample = -sampleRate.toLong()
    private var silenceWindows = 0
    private var bass = 0f
    private var mid = 0f
    private var treble = 0f
    private var energy = 0f
    private var onset = 0f
    private var fluxAverage = 0f
    private var analysisMode = NativeAudioAnalysisMode.FULL
    private val noSpectrum = FloatArray(0)

    /** Keep the exact rolling samples/energy clock when consumers change capability. */
    fun setAnalysisMode(mode: NativeAudioAnalysisMode) {
        require(mode != NativeAudioAnalysisMode.NONE)
        if (analysisMode == mode) return
        analysisMode = mode
        clearSpectralEnvelopes()
        drum.reset()
        beatTimeUs = Long.MIN_VALUE
        kick = DrumHit.NONE; snare = DrumHit.NONE; hat = DrumHit.NONE
        lastOnsetSample = sampleCount - sampleRate
    }

    fun reset() {
        filled = 0
        ringWrite = 0
        hopFilled = 0
        hopSlot = 0
        curHopSq = 0f
        windowReady = false
        hopSqSums.fill(0f)
        drum.reset()
        beatTimeUs = Long.MIN_VALUE
        kick = DrumHit.NONE
        snare = DrumHit.NONE
        hat = DrumHit.NONE
        sampleCount = 0L
        lastOnsetSample = -sampleRate.toLong()
        samples.fill(0f)
        silenceWindows = 0
        clearEnvelopes()
    }

    fun addSample(sample: Float, capturedAtMs: Long, sampleTimeUs: Long = Long.MIN_VALUE): AudioVisualFrame? {
        val clamped = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
        samples[ringWrite] = clamped
        ringWrite = (ringWrite + 1) and (windowSize - 1)
        curHopSq += clamped * clamped
        sampleCount++
        hopFilled++
        if (hopFilled < hopSize) return null
        hopSqSums[hopSlot] = curHopSq
        hopSlot = (hopSlot + 1) and 3
        curHopSq = 0f
        hopFilled = 0
        if (!windowReady) {
            filled += hopSize
            if (filled < windowSize) return null
            windowReady = true
        }
        val pts = if (sampleTimeUs == Long.MIN_VALUE) sampleTimeUs else sampleTimeUs - halfWindowUs
        return analyze(capturedAtMs, pts)
    }

    private fun analyze(capturedAtMs: Long, presentationTimeUs: Long): AudioVisualFrame {
        val full = analysisMode == NativeAudioAnalysisMode.FULL
        val squareSum = hopSqSums[0] + hopSqSums[1] + hopSqSums[2] + hopSqSums[3]
        val rms = sqrt(squareSum / windowSize)
        silenceWindows = if (rms < SILENCE_RMS) silenceWindows + 1 else 0
        if (silenceWindows >= 2) {
            clearEnvelopes()
            if (full) {
                drumPower.fill(0f)
                drum.advance(drumPower, 0f)
            }
            return AudioVisualFrame(if (full) FloatArray(SPECTRUM_BAND_COUNT) else noSpectrum, AudioVisualFeatures(
                capturedAtMs = capturedAtMs, presentationTimeUs = presentationTimeUs,
                kick = kick, snare = snare, hat = hat), analysisMode)
        }
        if (!full) {
            val rawEnergy = (rms * sqrt2).coerceIn(0f, 1f)
            energy = envelope(energy, rawEnergy)
            return AudioVisualFrame(noSpectrum, AudioVisualFeatures(energy = energy,
                capturedAtMs = capturedAtMs, presentationTimeUs = presentationTimeUs), analysisMode)
        }
        val mask = windowSize - 1
        var cursor = ringWrite
        for (i in 0 until windowSize) {
            real[i] = samples[cursor] * hann[i]
            imaginary[i] = 0f
            cursor = (cursor + 1) and mask
        }
        spectralTransform(real, imaginary)
        bandPower.fill(0f)
        drumPower.fill(0f)
        var bassPower = 0f
        var midPower = 0f
        var treblePower = 0f
        for (bin in 1 until halfBins) {
            val re = real[bin]
            val im = imaginary[bin]
            val power = re * re + im * im
            val flags = binFlags[bin].toInt()
            if (flags and 1 != 0) bassPower += power
            else if (flags and 2 != 0) midPower += power
            else if (flags and 4 != 0) treblePower += power
            if (flags and 8 != 0) drumPower[0] += power
            if (flags and 16 != 0) drumPower[1] += power
            if (flags and 32 != 0) drumPower[2] += power
            if (flags and 64 != 0) drumPower[3] += power
            val band = binBands[bin]
            if (band >= 0) bandPower[band] += power
        }
        // Hann-window energy correction. A full-amplitude sine measures approximately 1.
        fun normalized(power: Float) = sqrt(power * normalization).coerceIn(0f, 1f)
        for (i in drumPower.indices) drumPower[i] = normalized(drumPower[i])
        val previousKick = drum.kickSequence
        val previousSnare = drum.snareSequence
        val previousHat = drum.hatSequence
        if (drum.advance(drumPower, rms)) beatTimeUs = presentationTimeUs
        // Retain each channel's latest object across FFT frames. A later hat cannot erase a
        // kick while StateFlow or the GL thread samples less frequently than analysis.
        if (presentationTimeUs != Long.MIN_VALUE) {
            if (drum.kickSequence != previousKick)
                kick = DrumHit(drum.kickSequence, presentationTimeUs, drum.kickStrength, drum.kickConfidence)
            if (drum.snareSequence != previousSnare)
                snare = DrumHit(drum.snareSequence, presentationTimeUs, drum.snareStrength, drum.snareConfidence)
            if (drum.hatSequence != previousHat)
                hat = DrumHit(drum.hatSequence, presentationTimeUs, drum.hatStrength, drum.hatConfidence)
        }
        val rawEnergy = (rms * sqrt2).coerceIn(0f, 1f)
        var flux = 0f
        for (i in bandPower.indices) {
            val raw = normalized(bandPower[i])
            flux += max(0f, raw - previousBands[i])
            previousBands[i] = raw
            envelopes[i] = envelope(envelopes[i], raw.pow(0.7f))
        }
        flux /= SPECTRUM_BAND_COUNT
        val onsetThreshold = max(0.004f, fluxAverage * 1.8f)
        val cooledDown = sampleCount - lastOnsetSample >= cooldownSamples
        onset *= onsetDecay
        if (rawEnergy > 0.035f && flux > onsetThreshold && cooledDown) {
            onset = ((flux - onsetThreshold) / (onsetThreshold + 0.015f)).coerceIn(0.15f, 1f)
            lastOnsetSample = sampleCount
        }
        fluxAverage += (flux - fluxAverage) * fluxAdaptation
        bass = envelope(bass, normalized(bassPower).pow(0.7f))
        mid = envelope(mid, normalized(midPower).pow(0.7f))
        treble = envelope(treble, normalized(treblePower).pow(0.7f))
        energy = envelope(energy, rawEnergy)
        return AudioVisualFrame(envelopes.copyOf(), AudioVisualFeatures(bass, mid, treble, energy, onset, capturedAtMs,
            presentationTimeUs, drum.sequence, drum.strength, beatTimeUs, drum.snap,
            kick = kick, snare = snare, hat = hat))
    }

    private fun envelope(previous: Float, target: Float): Float =
        previous + (target - previous) * if (target > previous) attack else release

    private fun clearEnvelopes() {
        clearSpectralEnvelopes()
        energy = 0f
    }

    private fun clearSpectralEnvelopes() {
        previousBands.fill(0f)
        envelopes.fill(0f)
        bass = 0f
        mid = 0f
        treble = 0f
        onset = 0f
        fluxAverage = 0f
    }
}
