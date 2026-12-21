package com.songguomusic.app.player

import android.media.AudioFormat
import androidx.compose.runtime.Immutable
import androidx.media3.common.C
import kotlin.math.roundToInt

/** Standard 10-band audiophile ISO octave center frequencies (Hz). */
internal val PARAMETRIC_EQ_BAND_FREQUENCIES_HZ = intArrayOf(
    31, 62, 125, 250, 500, 1_000, 2_000, 4_000, 8_000, 16_000,
)

internal val PARAMETRIC_EQ_BAND_LABELS = listOf(
    "31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k",
)

internal const val PARAMETRIC_EQ_MIN_DB = -12f
internal const val PARAMETRIC_EQ_MAX_DB = 12f

enum class EqPreset(
    val storedValue: String,
    val label: String,
    val defaultGainsDb: List<Float>,
) {
    FLAT("flat", "平直", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    STUDIO_REF("studio", "监听参考", listOf(0.5f, 0.5f, 0f, -0.5f, 0f, 0f, 0.5f, 1.0f, 1.0f, 0.5f)),
    VOCAL_CLARITY("vocal", "人声清澈", listOf(-1.5f, -1.0f, 0f, 1.0f, 2.0f, 2.5f, 2.0f, 1.5f, 0.5f, 0f)),
    BASS_BOOST("bass", "低频澎湃", listOf(4.5f, 4.0f, 2.5f, 1.0f, 0f, 0f, 0f, 0.5f, 1.0f, 0.5f)),
    CLASSICAL_HALL("classical", "古典厅堂", listOf(1.5f, 1.0f, 0.5f, 0f, -0.5f, 0f, 1.0f, 2.0f, 2.5f, 2.0f)),
    ELECTRONIC("electronic", "电子律动", listOf(4.0f, 3.0f, 1.0f, -1.0f, -1.5f, 0.5f, 1.5f, 2.5f, 3.0f, 2.0f)),
    CUSTOM("custom", "自定义", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    ;

    companion object {
        fun fromStored(value: String?): EqPreset =
            entries.firstOrNull { it.storedValue.equals(value?.trim(), ignoreCase = true) } ?: FLAT
    }
}

@Immutable
data class ParametricEqConfig(
    val enabled: Boolean = false,
    val preset: EqPreset = EqPreset.FLAT,
    val bandGainsDb: List<Float> = EqPreset.FLAT.defaultGainsDb,
) {
    val sanitizedGains: List<Float>
        get() = List(PARAMETRIC_EQ_BAND_FREQUENCIES_HZ.size) { index ->
            (bandGainsDb.getOrNull(index) ?: 0f)
                .let { if (it.isFinite()) it.coerceIn(PARAMETRIC_EQ_MIN_DB, PARAMETRIC_EQ_MAX_DB) else 0f }
        }

    /** Automatic negative preamp headroom preventing digital clipping when bands are boosted. */
    val autoPreampDb: Float
        get() = -(sanitizedGains.maxOrNull()?.coerceAtLeast(0f) ?: 0f)

    val hasNonZeroGain: Boolean
        get() = enabled && sanitizedGains.any { kotlin.math.abs(it) >= 0.05f }

    fun serialize(): String {
        val gains = sanitizedGains.joinToString(",") { ((it * 10f).roundToInt() / 10f).toString() }
        return "${if (enabled) 1 else 0}|${preset.storedValue}|$gains"
    }

    companion object {
        fun parse(raw: String?): ParametricEqConfig {
            if (raw.isNullOrBlank()) return ParametricEqConfig()
            val parts = raw.split('|')
            if (parts.size < 3) return ParametricEqConfig()
            val enabled = parts[0] == "1" || parts[0].equals("true", ignoreCase = true)
            val preset = EqPreset.fromStored(parts[1])
            val parsedGains = parts[2].split(',').mapNotNull { it.trim().toFloatOrNull() }
            val gains = List(PARAMETRIC_EQ_BAND_FREQUENCIES_HZ.size) { idx ->
                (parsedGains.getOrNull(idx) ?: preset.defaultGainsDb[idx])
                    .coerceIn(PARAMETRIC_EQ_MIN_DB, PARAMETRIC_EQ_MAX_DB)
            }
            return ParametricEqConfig(enabled = enabled, preset = preset, bandGainsDb = gains)
        }
    }
}

enum class LoudnessNormalizationMode(
    val storedValue: String,
    val label: String,
    val description: String,
) {
    OFF("off", "关闭", "保持原曲动态范围，不做响度调整"),
    REPLAY_GAIN("replay_gain", "ReplayGain 标签", "优先读取文件内嵌 ReplayGain / R128 响度标签"),
    SMART_LEVELER("smart_leveler", "智能响度均衡", "读取响度标签，无标签曲目温和均衡至 -14 LUFS"),
    ;

    companion object {
        fun fromStored(value: String?): LoudnessNormalizationMode =
            entries.firstOrNull { it.storedValue.equals(value?.trim(), ignoreCase = true) } ?: OFF
    }
}

@Immutable
data class AudiophileAudioSettings(
    val highPrecisionFloatOutput: Boolean = true,
    val usbBitPerfectEnabled: Boolean = false,
    val pureSpatialBypassEnabled: Boolean = false,
    val loudnessNormalization: LoudnessNormalizationMode = LoudnessNormalizationMode.OFF,
    val eqConfig: ParametricEqConfig = ParametricEqConfig(),
)

@Immutable
data class UsbBitPerfectStatus(
    val usbConnected: Boolean = false,
    val deviceName: String? = null,
    val bitPerfectSupported: Boolean = false,
    val bitPerfectActive: Boolean = false,
    val negotiatedSampleRateHz: Int = 0,
    val negotiatedBitDepth: Int = 0,
)

/**
 * Live verified audio signal chain specs read directly from Media3 decoded [Format],
 * [AudioSink.AudioTrackConfig], and [UsbBitPerfectController].
 */
@Immutable
data class RealAudioStreamInfo(
    val songKey: String = "",
    val codecLabel: String? = null,
    val mimeType: String? = null,
    val inputSampleRateHz: Int = 0,
    val inputBitDepth: Int = 0,
    val inputBitrateBps: Int = 0,
    val channelCount: Int = 0,
    val outputEncoding: Int = C.ENCODING_INVALID,
    val outputSampleRateHz: Int = 0,
    val outputOffload: Boolean = false,
    val usbBitPerfectActive: Boolean = false,
    val usbDeviceName: String? = null,
    val pureSpatialBypass: Boolean = false,
    val dspSummary: String? = null,
    val replayGainAppliedDb: Float? = null,
) {
    val hasVerifiedStream: Boolean
        get() = codecLabel != null || inputSampleRateHz > 0 || outputSampleRateHz > 0

    val isLosslessCodec: Boolean
        get() = codecLabel in setOf("FLAC", "ALAC", "PCM", "WAV")

    val isHiResStream: Boolean
        get() = isLosslessCodec && (inputSampleRateHz > 48_000 || inputBitDepth >= 24)

    val isHighPrecisionOutput: Boolean
        get() = outputEncoding == C.ENCODING_PCM_FLOAT || pcmEncodingBitDepth(outputEncoding) >= 24

    fun formatInputSummary(): String? {
        val parts = buildList {
            codecLabel?.let { add(it) }
            val depthRate = buildList {
                if (inputBitDepth > 0 && isLosslessCodec) add("${inputBitDepth}bit")
                if (inputSampleRateHz > 0) add(formatSampleRateKhz(inputSampleRateHz))
            }.joinToString(" / ")
            if (depthRate.isNotEmpty()) add(depthRate)
            if (inputBitrateBps >= 1_000) {
                add("${inputBitrateBps / 1_000}kbps")
            }
            if (channelCount > 2) add("${channelCount}ch")
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun formatOutputSummary(): String? {
        val rateText = formatSampleRateKhz(outputSampleRateHz.takeIf { it > 0 } ?: inputSampleRateHz)
        return when {
            usbBitPerfectActive -> buildList {
                add("USB Bit-Perfect 独占")
                if (rateText.isNotEmpty()) add(rateText)
                val bits = pcmEncodingBitDepth(outputEncoding)
                if (bits > 0) add("${bits}bit")
            }.joinToString(" · ")
            outputOffload -> buildList {
                add("DSP 硬件直通")
                if (rateText.isNotEmpty()) add(rateText)
            }.joinToString(" · ")
            outputEncoding != C.ENCODING_INVALID -> buildList {
                add(pcmEncodingDisplayName(outputEncoding))
                if (rateText.isNotEmpty()) add(rateText)
                dspSummary?.let { add(it) }
                if (pureSpatialBypass) add("纯净防染音")
            }.joinToString(" · ")
            else -> null
        }
    }

    fun shortLocalBadge(): String = when {
        isHiResStream -> "Hi-Res"
        isLosslessCodec -> "SQ"
        inputBitrateBps >= 256_000 -> "HQ"
        codecLabel != null -> codecLabel
        else -> "本地"
    }
}

internal fun formatSampleRateKhz(sampleRateHz: Int): String {
    if (sampleRateHz <= 0) return ""
    val khz10 = (sampleRateHz / 100.0).roundToInt()
    return if (khz10 % 10 == 0) "${khz10 / 10}kHz" else "${khz10 / 10}.${khz10 % 10}kHz"
}

internal fun pcmEncodingBitDepth(encoding: Int): Int = when (encoding) {
    C.ENCODING_PCM_8BIT -> 8
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN, AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, AudioFormat.ENCODING_PCM_32BIT -> 32
    C.ENCODING_PCM_FLOAT -> 32
    else -> 0
}

internal fun pcmEncodingDisplayName(encoding: Int): String = when (encoding) {
    C.ENCODING_PCM_FLOAT -> "Float32 高精"
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN, AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit PCM"
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, AudioFormat.ENCODING_PCM_32BIT -> "32-bit PCM"
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> "16-bit PCM"
    else -> "PCM 输出"
}
