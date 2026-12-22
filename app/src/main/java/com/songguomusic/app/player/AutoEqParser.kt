package com.songguomusic.app.player

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Parses and exports standard AutoEQ / EqualizerAPO ParametricEQ and Wavelet GraphicEQ text files,
 * and computes accurate 10-band ISO octave preview curves directly from RBJ biquad responses.
 */
internal object AutoEqParser {

    internal data class ParsedAutoEq(
        val config: ParametricEqConfig,
        val formatLabel: String,
        val filterCount: Int,
    )

    private val PREAMP_REGEX = Regex(
        """^\s*Preamp\s*:\s*([+-]?\d+(?:\.\d+)?)\s*(?:dB)?""",
        RegexOption.IGNORE_CASE,
    )

    // Matches: Filter 1: ON PK Fc 105 Hz Gain 5.5 dB Q 0.70 AND Filter: ON PK ... (standard EqualizerAPO)
    private val FILTER_REGEX = Regex(
        """^\s*Filter(?:\s+\d+)?\s*:\s*(ON|OFF)\s+(PK|PEQ|LSC|LS|LSQ|HSC|HS|HSQ)\s+Fc\s+([0-9]+(?:\.[0-9]+)?)\s*(?:Hz)?\s+Gain\s+([+-]?[0-9]+(?:\.[0-9]+)?)\s*(?:dB)?(?:\s+Q\s+([0-9]+(?:\.[0-9]+)?))?""",
        RegexOption.IGNORE_CASE,
    )

    private val GRAPHIC_EQ_PREFIX = Regex("""GraphicEQ\s*:""", RegexOption.IGNORE_CASE)

    private const val MAX_AUTOEQ_TEXT_CHARS = 256_000

    fun parse(rawText: String, fallbackName: String? = null): ParsedAutoEq? {
        if (rawText.length > MAX_AUTOEQ_TEXT_CHARS) return null
        val text = rawText.removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return null

        val headerName = extractProfileName(text, fallbackName)

        // 1. Try EqualizerAPO / AutoEQ ParametricEQ format
        val lines = text.lines()
        var preampDb: Float? = null
        val bands = ArrayList<ParametricEqBand>()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            PREAMP_REGEX.find(trimmed)?.let { match ->
                match.groupValues[1].toFloatOrNull()?.takeIf { it.isFinite() }?.let {
                    preampDb = it.coerceIn(-24f, 6f)
                }
                return@let
            }
            FILTER_REGEX.find(trimmed)?.let { match ->
                val enabled = match.groupValues[1].equals("ON", ignoreCase = true)
                val type = EqFilterType.fromCode(match.groupValues[2])
                val freq = match.groupValues[3].toFloatOrNull()?.takeIf { it.isFinite() } ?: return@let
                val gain = match.groupValues[4].toFloatOrNull()?.takeIf { it.isFinite() } ?: return@let
                val defaultQ = if (type == EqFilterType.PEAKING) 1.41f else 0.707f
                val q = match.groupValues[5].toFloatOrNull()?.takeIf { it.isFinite() && it > 0.05f } ?: defaultQ
                bands.add(
                    ParametricEqBand(
                        type = type,
                        freqHz = freq.coerceIn(10f, 24_000f),
                        gainDb = gain.coerceIn(-24f, 24f),
                        q = q.coerceIn(0.1f, 20f),
                        enabled = enabled,
                    ),
                )
            }
        }
        val activeBands = bands.filter { it.isEffective }.take(MAX_CUSTOM_PARAMETRIC_BANDS)
        if (activeBands.isNotEmpty() || (bands.isNotEmpty() && preampDb != null)) {
            val sampled10 = sampleParametricResponseAtIsoBands(activeBands)
            val safePreamp = preampDb ?: -(maxOf(
                sampled10.maxOrNull()?.coerceAtLeast(0f) ?: 0f,
                estimatePeakGainDb(activeBands),
            ))
            val config = ParametricEqConfig(
                enabled = true,
                preset = EqPreset.CUSTOM,
                bandGainsDb = sampled10,
                customPreampDb = ((safePreamp * 10f).roundToInt() / 10f).coerceIn(-24f, 6f),
                parametricBands = activeBands,
                profileLabel = headerName ?: "AutoEQ (${activeBands.size}段)",
            )
            return ParsedAutoEq(config = config, formatLabel = "ParametricEQ", filterCount = activeBands.size)
        }

        // 2. Try Wavelet / AutoEQ GraphicEQ format (`GraphicEQ: 20 -1.2; 21 -1.1; ...`)
        val graphicMatch = GRAPHIC_EQ_PREFIX.find(text)
        if (graphicMatch != null) {
            val payload = text.substring(graphicMatch.range.last + 1)
                .trimStart('\r', '\n', ' ', '\t')
                .lineSequence()
                .takeWhile { it.isNotBlank() && !it.trimStart().startsWith("#") }
                .joinToString(";")
            val points = payload.split(';').mapNotNull { entry ->
                val pair = entry.trim().split(Regex("""[\s,]+""")).filter(String::isNotBlank)
                if (pair.size < 2) return@mapNotNull null
                val f = pair[0].toFloatOrNull()?.takeIf { it.isFinite() && it in 10f..24_000f } ?: return@mapNotNull null
                val g = pair[1].toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(-24f, 24f) ?: return@mapNotNull null
                f to g
            }.sortedBy { it.first }
            if (points.size >= 3) {
                val resampled = resampleGraphicEqToIsoBands(points)
                val safePreamp = -(resampled.maxOrNull()?.coerceAtLeast(0f) ?: 0f)
                val config = ParametricEqConfig(
                    enabled = true,
                    preset = EqPreset.CUSTOM,
                    bandGainsDb = resampled,
                    customPreampDb = ((safePreamp * 10f).roundToInt() / 10f).coerceIn(-24f, 6f),
                    parametricBands = emptyList(),
                    profileLabel = headerName ?: "GraphicEQ",
                )
                return ParsedAutoEq(config = config, formatLabel = "GraphicEQ", filterCount = points.size)
            }
        }
        return null
    }

    /** Exports the active EQ configuration as standard EqualizerAPO / AutoEQ ParametricEQ text. */
    fun exportParametricText(config: ParametricEqConfig, deviceName: String? = null): String {
        val sb = StringBuilder()
        val title = listOfNotNull(config.profileLabel?.takeIf(String::isNotBlank), deviceName?.takeIf(String::isNotBlank))
            .distinct()
            .joinToString(" · ")
            .ifBlank { config.preset.label }
        sb.appendLine("# 松果 SONG AutoEQ — $title")
        sb.appendLine(String.format(Locale.US, "Preamp: %.1f dB", config.autoPreampDb))
        val bands = if (config.usesAutoEqParametricBands) {
            config.effectiveParametricBands
        } else {
            val gains = config.sanitizedGains
            PARAMETRIC_EQ_BAND_FREQUENCIES_HZ.mapIndexed { idx, freq ->
                ParametricEqBand(
                    type = EqFilterType.PEAKING,
                    freqHz = freq.toFloat(),
                    gainDb = gains[idx],
                    q = 1.41f,
                    enabled = true,
                )
            }
        }
        bands.forEachIndexed { idx, band ->
            val fcStr = if (abs(band.sanitizedFreqHz - band.sanitizedFreqHz.roundToInt()) < 0.05f) {
                band.sanitizedFreqHz.roundToInt().toString()
            } else {
                String.format(Locale.US, "%.1f", band.sanitizedFreqHz)
            }
            sb.appendLine(
                String.format(
                    Locale.US,
                    "Filter %d: %s %s Fc %s Hz Gain %.2f dB Q %.2f",
                    idx + 1,
                    if (band.enabled) "ON" else "OFF",
                    band.type.code,
                    fcStr,
                    band.sanitizedGainDb,
                    band.sanitizedQ,
                ),
            )
        }
        return sb.toString().trimEnd()
    }

    /** Computes exact analytical magnitude (dB) of a biquad cascade at the 10 ISO octave frequencies. */
    internal fun sampleParametricResponseAtIsoBands(
        bands: List<ParametricEqBand>,
        sampleRateHz: Double = 48_000.0,
    ): List<Float> {
        if (bands.isEmpty()) return EqPreset.FLAT.defaultGainsDb
        val coeffs = bands.filter { it.isEffective }.mapNotNull { computeRbjBiquad(it, sampleRateHz) }
        if (coeffs.isEmpty()) return EqPreset.FLAT.defaultGainsDb
        return PARAMETRIC_EQ_BAND_FREQUENCIES_HZ.map { freq ->
            val db = evaluateCascadeMagnitudeDb(coeffs, freq.toDouble(), sampleRateHz)
            ((db * 2.0).roundToInt() / 2.0).toFloat().coerceIn(PARAMETRIC_EQ_MIN_DB, PARAMETRIC_EQ_MAX_DB)
        }
    }

    private fun estimatePeakGainDb(bands: List<ParametricEqBand>, sampleRateHz: Double = 48_000.0): Float {
        val coeffs = bands.filter { it.isEffective }.mapNotNull { computeRbjBiquad(it, sampleRateHz) }
        if (coeffs.isEmpty()) return 0f
        var maxDb = 0.0
        val steps = 96
        val logMin = ln(20.0)
        val logMax = ln(20_000.0)
        for (i in 0..steps) {
            val f = exp(logMin + (logMax - logMin) * i / steps)
            val db = evaluateCascadeMagnitudeDb(coeffs, f, sampleRateHz)
            if (db > maxDb) maxDb = db
        }
        return maxDb.toFloat()
    }

    internal fun resampleGraphicEqToIsoBands(points: List<Pair<Float, Float>>): List<Float> {
        val logPoints = points.map { ln(it.first.toDouble()) to it.second.toDouble() }
        // Log-frequency Gaussian kernel (sigma = 0.42 octave) maps dense 127-band curves smoothly to 10 octaves.
        val sigma = 0.42 * ln(2.0)
        val invTwoSigmaSq = 1.0 / (2.0 * sigma * sigma)
        return PARAMETRIC_EQ_BAND_FREQUENCIES_HZ.map { centerHz ->
            val logCenter = ln(centerHz.toDouble())
            var wSum = 0.0
            var vSum = 0.0
            for ((logF, gain) in logPoints) {
                val d = logF - logCenter
                val w = exp(-d * d * invTwoSigmaSq)
                if (w > 1e-4) {
                    wSum += w
                    vSum += w * gain
                }
            }
            val avg = if (wSum > 0.0) vSum / wSum else 0.0
            ((avg * 2.0).roundToInt() / 2.0).toFloat().coerceIn(PARAMETRIC_EQ_MIN_DB, PARAMETRIC_EQ_MAX_DB)
        }
    }

    internal data class BiquadCoeffs(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double,
    )

    internal fun computeRbjBiquad(band: ParametricEqBand, sampleRateHz: Double): BiquadCoeffs? {
        val freq = band.sanitizedFreqHz.toDouble()
        val gainDb = band.sanitizedGainDb.toDouble()
        val q = band.sanitizedQ.toDouble()
        if (!band.enabled || abs(gainDb) < 0.05 || freq >= sampleRateHz * 0.48 || freq <= 5.0) return null

        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freq / sampleRateHz
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)

        val rawB0: Double
        val rawB1: Double
        val rawB2: Double
        val rawA0: Double
        val rawA1: Double
        val rawA2: Double

        when (band.type) {
            EqFilterType.PEAKING -> {
                rawB0 = 1.0 + alpha * a
                rawB1 = -2.0 * cosW0
                rawB2 = 1.0 - alpha * a
                rawA0 = 1.0 + alpha / a
                rawA1 = -2.0 * cosW0
                rawA2 = 1.0 - alpha / a
            }
            EqFilterType.LOW_SHELF -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                rawB0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
                rawB1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
                rawB2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
                rawA0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
                rawA1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
                rawA2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
            }
            EqFilterType.HIGH_SHELF -> {
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                rawB0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
                rawB1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
                rawB2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
                rawA0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
                rawA1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
                rawA2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
            }
        }
        if (abs(rawA0) < 1e-12) return null
        return BiquadCoeffs(
            b0 = rawB0 / rawA0,
            b1 = rawB1 / rawA0,
            b2 = rawB2 / rawA0,
            a1 = rawA1 / rawA0,
            a2 = rawA2 / rawA0,
        )
    }

    private fun evaluateCascadeMagnitudeDb(
        coeffs: List<BiquadCoeffs>,
        freqHz: Double,
        sampleRateHz: Double,
    ): Double {
        val w = 2.0 * PI * freqHz / sampleRateHz
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)
        var magSq = 1.0
        for (c in coeffs) {
            val numRe = c.b0 + c.b1 * cosW + c.b2 * cos2W
            val numIm = -(c.b1 * sinW + c.b2 * sin2W)
            val denRe = 1.0 + c.a1 * cosW + c.a2 * cos2W
            val denIm = -(c.a1 * sinW + c.a2 * sin2W)
            val denMagSq = (denRe * denRe + denIm * denIm).coerceAtLeast(1e-18)
            magSq *= (numRe * numRe + numIm * numIm) / denMagSq
        }
        return 10.0 * log10(magSq.coerceAtLeast(1e-12))
    }

    private fun extractProfileName(text: String, fallbackName: String?): String? {
        val firstComment = text.lineSequence()
            .map(String::trim)
            .firstOrNull { it.startsWith("#") && it.length > 1 }
            ?.removePrefix("#")
            ?.trim()
            ?.removePrefix("松果 SONG AutoEQ —")
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?.take(48)
        return firstComment ?: fallbackName?.trim()?.takeIf(String::isNotBlank)?.take(48)
    }
}
