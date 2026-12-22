package com.songguomusic.app.player

import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure Float32 audiophile DSP engine operating upstream of Media3's [DefaultAudioSink]:
 * - 10-band RBJ peaking EQ biquad cascade (Double coefficients, Float32 TDF-II processing)
 * - Automatic negative preamp headroom eliminating digital boost clipping
 * - ReplayGain / R128 metadata gain + gentle slow-envelope ITU-R BS.1770 adaptive leveler (-14 LUFS)
 * - Transparent soft-knee true-peak safety limiter (-0.3 dBFS ceiling)
 * - TPDF dithering ONLY when converting down to 16-bit PCM (Float32 / 24-bit / 32-bit untouched)
 *
 * When EQ is disabled and loudness normalization is OFF (or Bit-Perfect USB mode is active),
 * [isActive] returns false and buffers pass through untouched with zero allocations.
 */
internal class ParametricEqDsp {
    private var bandCount = PARAMETRIC_EQ_BAND_FREQUENCIES_HZ.size
    private var b0 = DoubleArray(bandCount) { 1.0 }
    private var b1 = DoubleArray(bandCount)
    private var b2 = DoubleArray(bandCount)
    private var a1 = DoubleArray(bandCount)
    private var a2 = DoubleArray(bandCount)
    private var bandActive = BooleanArray(bandCount)
    private var lastFilterTopologyKey: Long = 0L

    // Up to 8 channels * bandCount TDF-II Double state (prevents Float32 pole truncation at 384 kHz)
    private var maxChannels = 2
    private var z1 = DoubleArray(bandCount * 2)
    private var z2 = DoubleArray(bandCount * 2)

    private var sampleRate = 48_000
    private var channels = 2
    private var unsupportedChannelCount = false
    private var config = ParametricEqConfig()
    @Volatile private var loudnessMode = LoudnessNormalizationMode.OFF
    @Volatile private var replayGainDb: Float? = null
    @Volatile private var replayGainPeak: Float? = null

    private var preampLinear = 1f
    private var smoothedGain = 1f
    private var smoothedRmsSq = TARGET_RMS_SQ
    @Volatile private var levelerLinear = 1f
    private var ditherState: Int = 0x5A17_9C3B

    private var outputBuffer: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())

    val isActive: Boolean
        get() = !unsupportedChannelCount && (
            config.hasNonZeroGain ||
                (loudnessMode == LoudnessNormalizationMode.REPLAY_GAIN && replayGainDb != null) ||
                loudnessMode == LoudnessNormalizationMode.SMART_LEVELER
            )

    val activeReplayGainDb: Float?
        get() = when (loudnessMode) {
            LoudnessNormalizationMode.OFF -> null
            LoudnessNormalizationMode.REPLAY_GAIN -> replayGainDb
            LoudnessNormalizationMode.SMART_LEVELER -> replayGainDb ?: linearToDb(levelerLinear)
        }

    fun configure(sampleRateHz: Int, channelCount: Int) {
        val safeRate = sampleRateHz.coerceIn(8_000, 384_000)
        unsupportedChannelCount = channelCount !in 1..8
        val safeChannels = channelCount.coerceIn(1, 8)
        val changed = safeRate != sampleRate || safeChannels != channels
        sampleRate = safeRate
        channels = safeChannels
        if (safeChannels > maxChannels) {
            maxChannels = safeChannels
            z1 = DoubleArray(bandCount * maxChannels)
            z2 = DoubleArray(bandCount * maxChannels)
        } else if (changed) {
            resetFilterState()
        }
        recomputeCoefficients()
    }

    fun updateSettings(eqConfig: ParametricEqConfig, loudness: LoudnessNormalizationMode) {
        val eqChanged = eqConfig != config
        val loudnessChanged = loudness != loudnessMode
        config = eqConfig
        loudnessMode = loudness
        if (eqChanged) recomputeCoefficients()
        if (loudnessChanged && loudness == LoudnessNormalizationMode.OFF) {
            levelerLinear = 1f
            smoothedRmsSq = TARGET_RMS_SQ
        }
    }

    fun updateReplayGain(gainDb: Float?, peakLinear: Float?) {
        replayGainDb = gainDb?.takeIf { it.isFinite() }?.coerceIn(-18f, 12f)
        replayGainPeak = peakLinear?.takeIf { it.isFinite() && it > 0.01f }
    }

    fun resetForNewTrack() {
        replayGainDb = null
        replayGainPeak = null
        resetPlaybackStateForNewTrack()
    }

    /** Playback-thread-only reset preserving any ReplayGain tags already parsed for the incoming track. */
    fun resetPlaybackStateForNewTrack() {
        resetFilterState()
        smoothedRmsSq = TARGET_RMS_SQ
        levelerLinear = 1f
        smoothedGain = targetCombinedGain()
    }

    fun resetFilterState() {
        z1.fill(0.0)
        z2.fill(0.0)
    }

    private fun ensureBandCapacity(targetBandCount: Int) {
        val safeBands = targetBandCount.coerceIn(1, MAX_CUSTOM_PARAMETRIC_BANDS)
        if (safeBands == bandCount && z1.size >= safeBands * maxChannels) return
        bandCount = safeBands
        b0 = DoubleArray(bandCount) { 1.0 }
        b1 = DoubleArray(bandCount)
        b2 = DoubleArray(bandCount)
        a1 = DoubleArray(bandCount)
        a2 = DoubleArray(bandCount)
        bandActive = BooleanArray(bandCount)
        z1 = DoubleArray(bandCount * maxChannels)
        z2 = DoubleArray(bandCount * maxChannels)
    }

    private fun recomputeCoefficients() {
        preampLinear = if (config.hasNonZeroGain) dbToLinear(config.autoPreampDb) else 1f
        val sr = sampleRate.toDouble()
        val customBands = if (config.enabled) config.effectiveParametricBands else emptyList()
        val activeSpecs = if (customBands.isNotEmpty()) {
            customBands
        } else {
            val gains = config.sanitizedGains
            List(PARAMETRIC_EQ_BAND_FREQUENCIES_HZ.size) { idx ->
                ParametricEqBand(
                    type = EqFilterType.PEAKING,
                    freqHz = PARAMETRIC_EQ_BAND_FREQUENCIES_HZ[idx].toFloat(),
                    gainDb = if (config.enabled) gains[idx] else 0f,
                    q = 1.41421356f,
                    enabled = config.enabled,
                )
            }
        }
        var topologyKey = activeSpecs.size.toLong()
        for (spec in activeSpecs) {
            topologyKey = topologyKey * 31L + spec.type.ordinal
            topologyKey = topologyKey * 31L + (spec.sanitizedFreqHz * 10f).roundToInt()
        }
        val topologyChanged = lastFilterTopologyKey != 0L && topologyKey != lastFilterTopologyKey
        lastFilterTopologyKey = topologyKey
        ensureBandCapacity(activeSpecs.size)
        if (topologyChanged) {
            resetFilterState()
        }
        for (band in 0 until bandCount) {
            val spec = activeSpecs.getOrNull(band)
            val coeffs = spec?.let { AutoEqParser.computeRbjBiquad(it, sr) }
            if (coeffs == null) {
                bandActive[band] = false
                b0[band] = 1.0; b1[band] = 0.0; b2[band] = 0.0; a1[band] = 0.0; a2[band] = 0.0
                continue
            }
            bandActive[band] = true
            b0[band] = coeffs.b0
            b1[band] = coeffs.b1
            b2[band] = coeffs.b2
            a1[band] = coeffs.a1
            a2[band] = coeffs.a2
        }
    }

    private fun targetCombinedGain(): Float {
        var gain = preampLinear
        when (loudnessMode) {
            LoudnessNormalizationMode.OFF -> Unit
            LoudnessNormalizationMode.REPLAY_GAIN -> {
                val rg = replayGainDb
                if (rg != null) {
                    var linear = dbToLinear(rg)
                    val peak = replayGainPeak
                    if (peak != null && peak * linear > PEAK_CEILING) {
                        linear = PEAK_CEILING / peak
                    }
                    gain *= linear
                }
            }
            LoudnessNormalizationMode.SMART_LEVELER -> {
                val rg = replayGainDb
                if (rg != null) {
                    var linear = dbToLinear(rg)
                    val peak = replayGainPeak
                    if (peak != null && peak * linear > PEAK_CEILING) {
                        linear = PEAK_CEILING / peak
                    }
                    gain *= linear
                } else {
                    gain *= levelerLinear
                }
            }
        }
        return gain.coerceIn(0.08f, 4.0f)
    }

    /**
     * Processes [input] in-place into an internal native-order direct [ByteBuffer] preserving
     * the exact PCM encoding and byte length. Caller must only call when [isActive] is true
     * and [encoding] is supported PCM.
     */
    fun process(input: ByteBuffer, encoding: Int): ByteBuffer {
        val bytes = input.remaining()
        val bps = bytesPerSample(encoding)
        if (bytes <= 0 || bps <= 0 || channels <= 0) return input
        val frameBytes = bps * channels
        val frames = bytes / frameBytes
        if (frames <= 0) return input

        if (outputBuffer.capacity() < bytes) {
            outputBuffer = ByteBuffer.allocateDirect(maxOf(bytes, 32_768)).order(ByteOrder.nativeOrder())
        }
        outputBuffer.clear()
        val startPos = input.position()
        val useAdaptiveLeveler = loudnessMode == LoudnessNormalizationMode.SMART_LEVELER && replayGainDb == null
        val applyEq = config.hasNonZeroGain

        // Update slow RMS envelope once per block (~10–20 ms) for zero-pumping musical leveling
        if (useAdaptiveLeveler) {
            var blockEnergy = 0.0
            var count = 0
            val stride = maxOf(1, frames / 256)
            var f = 0
            while (f < frames) {
                var mono = 0f
                val base = startPos + f * frameBytes
                for (ch in 0 until channels) {
                    mono += readSample(input, base + ch * bps, encoding)
                }
                mono /= channels
                blockEnergy += mono * mono
                count++
                f += stride
            }
            if (count > 0) {
                val blockMeanSq = (blockEnergy / count).toFloat()
                // Gate below -46 dBFS so silent passages never pull noise floor up
                if (blockMeanSq > 2.5e-5f) {
                    val blockSec = frames.toFloat() / sampleRate.toFloat()
                    val tau = if (blockMeanSq > smoothedRmsSq) 1.4f else 2.8f
                    val alpha = 1f - exp(-blockSec / tau)
                    smoothedRmsSq += alpha * (blockMeanSq - smoothedRmsSq)
                    val targetLinear = sqrt(TARGET_RMS_SQ / smoothedRmsSq.coerceAtLeast(1e-6f))
                        .coerceIn(0.35f, 2.0f) // [-9 dB, +6 dB]
                    levelerLinear += alpha * (targetLinear - levelerLinear)
                }
            }
        }

        val targetGain = targetCombinedGain()
        val gainRampPerFrame = (targetGain - smoothedGain) / frames.coerceAtLeast(1)
        var currentGain = smoothedGain

        for (f in 0 until frames) {
            currentGain += gainRampPerFrame
            val frameOffset = startPos + f * frameBytes
            for (ch in 0 until channels) {
                var s = readSample(input, frameOffset + ch * bps, encoding) * currentGain
                if (applyEq) {
                    var sd = s.toDouble()
                    val chBase = ch * bandCount
                    for (band in 0 until bandCount) {
                        if (!bandActive[band]) continue
                        val stateIdx = chBase + band
                        val y = b0[band] * sd + z1[stateIdx]
                        val nextZ1 = b1[band] * sd - a1[band] * y + z2[stateIdx]
                        val nextZ2 = b2[band] * sd - a2[band] * y
                        if (y.isFinite() && nextZ1.isFinite() && nextZ2.isFinite()) {
                            z1[stateIdx] = nextZ1
                            z2[stateIdx] = nextZ2
                            sd = y
                        } else {
                            z1[stateIdx] = 0.0
                            z2[stateIdx] = 0.0
                        }
                    }
                    s = sd.toFloat()
                }
                // Soft-knee safety limiter above -1.0 dBFS (0.891) smoothly asymptotic to -0.3 dBFS (0.966)
                val mag = abs(s)
                if (mag > SOFT_KNEE_START) {
                    val over = (mag - SOFT_KNEE_START) / (PEAK_CEILING - SOFT_KNEE_START)
                    val limited = SOFT_KNEE_START + (PEAK_CEILING - SOFT_KNEE_START) * tanh(over)
                    s = if (s >= 0f) limited else -limited
                }
                writeSample(outputBuffer, s, encoding)
            }
        }
        smoothedGain = targetGain
        // Copy any trailing partial frame verbatim
        val processedBytes = frames * frameBytes
        if (processedBytes < bytes) {
            for (i in processedBytes until bytes) {
                outputBuffer.put(input.get(startPos + i))
            }
        }
        outputBuffer.flip()
        return outputBuffer
    }

    private fun readSample(buf: ByteBuffer, offset: Int, encoding: Int): Float = when (encoding) {
        C.ENCODING_PCM_16BIT -> buf.getShort(offset) / 32768f
        C.ENCODING_PCM_24BIT -> {
            val lo = buf.get(offset).toInt() and 0xFF
            val mid = buf.get(offset + 1).toInt() and 0xFF
            val hi = buf.get(offset + 2).toInt() // sign-extended
            ((hi shl 16) or (mid shl 8) or lo) / 8_388_608f
        }
        C.ENCODING_PCM_32BIT -> buf.getInt(offset) / 2_147_483_648f
        C.ENCODING_PCM_FLOAT -> {
            val v = buf.getFloat(offset)
            if (v.isFinite()) v else 0f
        }
        else -> 0f
    }

    private fun writeSample(dst: ByteBuffer, sample: Float, encoding: Int) {
        val c = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                // True TPDF dither (±1 LSB triangular) avoids truncation distortion on 16-bit paths
                val scaled = c * 32767f + nextTpdfLsb()
                dst.putShort(scaled.roundToInt().coerceIn(-32768, 32767).toShort())
            }
            C.ENCODING_PCM_24BIT -> {
                val bits = (c * 8_388_607f).roundToInt().coerceIn(-8_388_608, 8_388_607)
                dst.put(bits.toByte())
                dst.put((bits shr 8).toByte())
                dst.put((bits shr 16).toByte())
            }
            C.ENCODING_PCM_32BIT -> {
                val bits = (c * 2_147_483_647.0).roundToInt()
                dst.putInt(bits)
            }
            C.ENCODING_PCM_FLOAT -> dst.putFloat(c)
        }
    }

    /** Fast deterministic xorshift32 TPDF dither in (-1.0, +1.0) LSB. */
    private fun nextTpdfLsb(): Float {
        var x = ditherState
        x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
        val r1 = (x ushr 8) * (1f / 16_777_216f)
        x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
        val r2 = (x ushr 8) * (1f / 16_777_216f)
        ditherState = x
        return r1 - r2
    }

    companion object {
        private const val TARGET_RMS_SQ = 0.0398107f // -14 dBFS / LUFS equivalent stereo target
        private const val SOFT_KNEE_START = 0.89125f // -1.0 dBFS
        private const val PEAK_CEILING = 0.96605f // -0.3 dBFS

        internal fun bytesPerSample(encoding: Int): Int = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }

        internal fun dbToLinear(db: Float): Float = 10.0.pow(db / 20.0).toFloat()

        internal fun linearToDb(linear: Float): Float =
            (20.0 * ln(linear.coerceAtLeast(1e-5f).toDouble()) / ln(10.0)).toFloat()
    }
}

internal data class ParsedReplayGain(
    val trackGainDb: Float,
    val trackPeak: Float? = null,
)

/** Extracts standard ReplayGain / EBU R128 track loudness metadata from Media3 ID3 & Vorbis tags. */
internal fun parseReplayGainFromMetadata(metadata: Metadata): ParsedReplayGain? {
    var trackGainDb: Float? = null
    var albumGainDb: Float? = null
    var trackPeak: Float? = null
    var r128TrackGainDb: Float? = null

    fun inspectTag(rawKey: String, rawValue: String) {
        val key = rawKey.trim().uppercase()
        val value = rawValue.trim()
        when (key) {
            "REPLAYGAIN_TRACK_GAIN" -> parseGainDb(value)?.let { trackGainDb = it }
            "REPLAYGAIN_ALBUM_GAIN" -> parseGainDb(value)?.let { albumGainDb = it }
            "REPLAYGAIN_TRACK_PEAK" -> value.toFloatOrNull()?.takeIf { it > 0f }?.let { trackPeak = it }
            // R128_TRACK_GAIN stores Q7.8 fixed-point dB relative to -23 LUFS; shift +9 dB toward -14 LUFS
            "R128_TRACK_GAIN" -> value.toIntOrNull()?.let { q78 -> r128TrackGainDb = (q78 / 256f) + 9f }
        }
    }

    for (i in 0 until metadata.length()) {
        when (val entry = metadata[i]) {
            is VorbisComment -> inspectTag(entry.key, entry.value)
            is TextInformationFrame -> {
                if (entry.id.equals("TXXX", ignoreCase = true) && !entry.description.isNullOrBlank()) {
                    entry.values.firstOrNull()?.let { inspectTag(entry.description!!, it) }
                }
            }
        }
    }
    val resolvedGain = trackGainDb ?: r128TrackGainDb ?: albumGainDb ?: return null
    return ParsedReplayGain(trackGainDb = resolvedGain.coerceIn(-18f, 12f), trackPeak = trackPeak)
}

private fun parseGainDb(raw: String): Float? =
    raw.lowercase().removeSuffix("db").trim().toFloatOrNull()?.takeIf { it.isFinite() }
