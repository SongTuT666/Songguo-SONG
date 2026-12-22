package com.songguomusic.app.player

import android.media.AudioFormat
import androidx.compose.runtime.Immutable
import androidx.media3.common.C
import kotlin.math.abs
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
internal const val MAX_CUSTOM_PARAMETRIC_BANDS = 32

enum class EqFilterType(val code: String) {
    PEAKING("PK"),
    LOW_SHELF("LSC"),
    HIGH_SHELF("HSC"),
    ;

    companion object {
        fun fromCode(raw: String?): EqFilterType = when (raw?.trim()?.uppercase()) {
            "LSC", "LS", "LSQ", "LOW_SHELF" -> LOW_SHELF
            "HSC", "HS", "HSQ", "HIGH_SHELF" -> HIGH_SHELF
            else -> PEAKING
        }
    }
}

/** Single parametric biquad band (used by AutoEQ / EqualizerAPO ParametricEQ profiles). */
@Immutable
data class ParametricEqBand(
    val type: EqFilterType = EqFilterType.PEAKING,
    val freqHz: Float,
    val gainDb: Float,
    val q: Float = 1.41f,
    val enabled: Boolean = true,
) {
    val sanitizedFreqHz: Float get() = if (freqHz.isFinite()) freqHz.coerceIn(10f, 24_000f) else 1_000f
    val sanitizedGainDb: Float get() = if (gainDb.isFinite()) gainDb.coerceIn(-24f, 24f) else 0f
    val sanitizedQ: Float get() = if (q.isFinite()) q.coerceIn(0.1f, 20f) else 1.41f
    val isEffective: Boolean get() = enabled && abs(sanitizedGainDb) >= 0.05f
}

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
    /** Explicit negative/positive preamp (dB), typically parsed from AutoEQ `Preamp:`. */
    val customPreampDb: Float? = null,
    /** Arbitrary parametric filters imported from AutoEQ ParametricEQ; empty => 10-band ISO octave mode. */
    val parametricBands: List<ParametricEqBand> = emptyList(),
    /** Optional display label (e.g. imported AutoEQ headphone profile name). */
    val profileLabel: String? = null,
) {
    val sanitizedGains: List<Float>
        get() = List(PARAMETRIC_EQ_BAND_FREQUENCIES_HZ.size) { index ->
            (bandGainsDb.getOrNull(index) ?: 0f)
                .let { if (it.isFinite()) it.coerceIn(PARAMETRIC_EQ_MIN_DB, PARAMETRIC_EQ_MAX_DB) else 0f }
        }

    val usesAutoEqParametricBands: Boolean
        get() = parametricBands.any { it.isEffective }

    val effectiveParametricBands: List<ParametricEqBand>
        get() = if (usesAutoEqParametricBands) {
            parametricBands.filter { it.isEffective }.take(MAX_CUSTOM_PARAMETRIC_BANDS)
        } else {
            emptyList()
        }

    /** Automatic negative preamp headroom preventing digital clipping when bands are boosted. */
    val autoPreampDb: Float
        get() {
            val custom = customPreampDb?.takeIf { it.isFinite() }?.coerceIn(-24f, 6f)
            if (custom != null) return custom
            val maxGain = if (usesAutoEqParametricBands) {
                maxOf(
                    sanitizedGains.maxOrNull()?.coerceAtLeast(0f) ?: 0f,
                    effectiveParametricBands.maxOfOrNull { it.sanitizedGainDb.coerceAtLeast(0f) } ?: 0f,
                )
            } else {
                sanitizedGains.maxOrNull()?.coerceAtLeast(0f) ?: 0f
            }
            return -maxGain
        }

    val hasNonZeroGain: Boolean
        get() = enabled && (
            usesAutoEqParametricBands ||
                sanitizedGains.any { abs(it) >= 0.05f } ||
                (customPreampDb != null && abs(customPreampDb) >= 0.05f)
            )

    val displayName: String
        get() = profileLabel?.takeIf(String::isNotBlank) ?: preset.label

    fun serialize(): String {
        val gains = sanitizedGains.joinToString(",") { ((it * 10f).roundToInt() / 10f).toString() }
        val base = "${if (enabled) 1 else 0}|${preset.storedValue}|$gains"
        if (customPreampDb == null && parametricBands.isEmpty() && profileLabel.isNullOrBlank()) {
            return base
        }
        val preampPart = customPreampDb?.takeIf { it.isFinite() }
            ?.let { ((it * 10f).roundToInt() / 10f).toString() }.orEmpty()
        val bandsPart = parametricBands.take(MAX_CUSTOM_PARAMETRIC_BANDS).joinToString(";") { b ->
            val f = ((b.sanitizedFreqHz * 10f).roundToInt() / 10f)
            val g = ((b.sanitizedGainDb * 100f).roundToInt() / 100f)
            val q = ((b.sanitizedQ * 100f).roundToInt() / 100f)
            "${b.type.code}:$f:$g:$q:${if (b.enabled) 1 else 0}"
        }
        val safeLabel = profileLabel.orEmpty().replace("|", " ").replace("\n", " ").trim().take(48)
        return "$base|$preampPart|$bandsPart|$safeLabel"
    }

    companion object {
        fun parse(raw: String?): ParametricEqConfig {
            if (raw.isNullOrBlank()) return ParametricEqConfig()
            val parts = raw.split('|')
            if (parts.size < 3) return ParametricEqConfig()
            val enabled = parts[0] == "1" || parts[0].equals("true", ignoreCase = true)
            val preset = EqPreset.fromStored(parts[1])
            val parsedGains = parts[2].split(',').mapNotNull { it.trim().toFloatOrNull()?.takeIf(Float::isFinite) }
            val gains = List(PARAMETRIC_EQ_BAND_FREQUENCIES_HZ.size) { idx ->
                (parsedGains.getOrNull(idx) ?: preset.defaultGainsDb[idx])
                    .coerceIn(PARAMETRIC_EQ_MIN_DB, PARAMETRIC_EQ_MAX_DB)
            }
            val customPreamp = parts.getOrNull(3)?.trim()?.takeIf(String::isNotEmpty)?.toFloatOrNull()
                ?.takeIf { it.isFinite() }?.coerceIn(-24f, 6f)
            val parsedBands = parts.getOrNull(4)?.trim()?.takeIf(String::isNotEmpty)?.split(';')
                ?.mapNotNull { token ->
                    val fields = token.split(':')
                    if (fields.size < 4) return@mapNotNull null
                    val type = EqFilterType.fromCode(fields[0])
                    val freq = fields[1].toFloatOrNull()?.takeIf(Float::isFinite) ?: return@mapNotNull null
                    val gain = fields[2].toFloatOrNull()?.takeIf(Float::isFinite) ?: return@mapNotNull null
                    val q = fields[3].toFloatOrNull()?.takeIf(Float::isFinite) ?: return@mapNotNull null
                    val on = fields.getOrNull(4)?.let { it == "1" || it.equals("true", ignoreCase = true) } ?: true
                    ParametricEqBand(type = type, freqHz = freq, gainDb = gain, q = q, enabled = on)
                }?.take(MAX_CUSTOM_PARAMETRIC_BANDS).orEmpty()
            val label = parts.getOrNull(5)?.trim()?.takeIf(String::isNotEmpty)?.take(48)
            return ParametricEqConfig(
                enabled = enabled,
                preset = preset,
                bandGainsDb = gains,
                customPreampDb = customPreamp,
                parametricBands = parsedBands,
                profileLabel = label,
            )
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

enum class AudioOutputCategory(val code: String, val label: String) {
    SPEAKER("speaker", "手机外放"),
    WIRED("wired", "有线耳机"),
    USB_DAC("usb_dac", "USB DAC"),
    BLUETOOTH_HEADSET("bt_headset", "蓝牙耳机"),
    BLUETOOTH_CAR("bt_car", "车载音频"),
    OTHER("other", "外接音频"),
    ;

    companion object {
        fun fromCode(raw: String?): AudioOutputCategory =
            entries.firstOrNull { it.code.equals(raw?.trim(), ignoreCase = true) } ?: SPEAKER
    }
}

@Immutable
data class BluetoothCodecTelemetry(
    val codecName: String,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val bitrateHint: String? = null,
    val isLeAudio: Boolean = false,
) {
    fun formatCompact(): String = buildList {
        add(codecName)
        val detail = buildList {
            if (bitDepth > 0) add("${bitDepth}bit")
            if (sampleRateHz > 0) add(formatSampleRateKhz(sampleRateHz))
        }.joinToString("/")
        if (detail.isNotEmpty()) add(detail)
        bitrateHint?.takeIf(String::isNotBlank)?.let { add(it) }
    }.joinToString(" · ")
}

@Immutable
data class AudioOutputDeviceInfo(
    val profileKey: String = BUILTIN_SPEAKER_PROFILE_KEY,
    val category: AudioOutputCategory = AudioOutputCategory.SPEAKER,
    val displayName: String = AudioOutputCategory.SPEAKER.label,
    val bluetoothCodec: BluetoothCodecTelemetry? = null,
    val bluetoothPermissionMissing: Boolean = false,
) {
    val isBluetooth: Boolean
        get() = category == AudioOutputCategory.BLUETOOTH_HEADSET || category == AudioOutputCategory.BLUETOOTH_CAR

    companion object {
        const val BUILTIN_SPEAKER_PROFILE_KEY = "speaker:builtin"
        const val WIRED_DEFAULT_PROFILE_KEY = "wired:default"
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
 * [AudioSink.AudioTrackConfig], [UsbBitPerfectController], and [AudioOutputDeviceMonitor].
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
    val outputDeviceName: String? = null,
    val outputDeviceCategory: AudioOutputCategory = AudioOutputCategory.SPEAKER,
    val bluetoothCodec: BluetoothCodecTelemetry? = null,
    val actualAudioSourceLabel: String? = null,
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

    fun formatBluetoothSummary(): String? {
        val bt = bluetoothCodec
        if (bt != null) return bt.formatCompact()
        if (outputDeviceCategory == AudioOutputCategory.BLUETOOTH_HEADSET ||
            outputDeviceCategory == AudioOutputCategory.BLUETOOTH_CAR
        ) {
            return outputDeviceName?.takeIf(String::isNotBlank) ?: outputDeviceCategory.label
        }
        return null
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
