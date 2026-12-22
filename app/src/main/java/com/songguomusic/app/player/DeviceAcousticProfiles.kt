package com.songguomusic.app.player

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Per-output-device saved acoustic configuration (PEQ / AutoEQ, loudness normalization, and
 * pure spatial bypass) keyed by canonical device profile key (e.g. `speaker:builtin`,
 * `bt_headset:oppo enco x3`, `usb_dac:moondrop dawn pro`).
 */
@Serializable
@Immutable
internal data class DeviceAcousticProfile(
    val profileKey: String,
    val displayName: String,
    val categoryCode: String,
    val eqSerialized: String,
    val loudnessStored: String,
    val pureSpatialBypass: Boolean,
    val updatedAtMs: Long = 0L,
) {
    val category: AudioOutputCategory
        get() = AudioOutputCategory.fromCode(categoryCode)

    val eqConfig: ParametricEqConfig
        get() = ParametricEqConfig.parse(eqSerialized)

    val loudnessMode: LoudnessNormalizationMode
        get() = LoudnessNormalizationMode.fromStored(loudnessStored)

    fun appliedTo(base: AudiophileAudioSettings): AudiophileAudioSettings = base.copy(
        eqConfig = eqConfig,
        loudnessNormalization = loudnessMode,
        pureSpatialBypassEnabled = pureSpatialBypass,
    )

    companion object {
        fun capture(
            device: AudioOutputDeviceInfo,
            settings: AudiophileAudioSettings,
            nowMs: Long = System.currentTimeMillis(),
        ): DeviceAcousticProfile = DeviceAcousticProfile(
            profileKey = device.profileKey,
            displayName = device.displayName,
            categoryCode = device.category.code,
            eqSerialized = settings.eqConfig.serialize(),
            loudnessStored = settings.loudnessNormalization.storedValue,
            pureSpatialBypass = settings.pureSpatialBypassEnabled,
            updatedAtMs = nowMs,
        )
    }
}

internal object DeviceAcousticProfileCodec {
    internal const val MAX_PROFILES = 32
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun decode(raw: String?): Map<String, DeviceAcousticProfile> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, DeviceAcousticProfile>>(raw)
                .filterKeys(String::isNotBlank)
        }.getOrDefault(emptyMap())
    }

    fun encode(map: Map<String, DeviceAcousticProfile>): String {
        if (map.isEmpty()) return ""
        val trimmed = if (map.size <= MAX_PROFILES) {
            map
        } else {
            map.entries
                .sortedByDescending { it.value.updatedAtMs }
                .take(MAX_PROFILES)
                .associate { it.key to it.value }
        }
        return runCatching { json.encodeToString(trimmed) }.getOrDefault("")
    }
}
