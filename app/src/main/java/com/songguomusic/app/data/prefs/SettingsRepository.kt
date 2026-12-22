package com.songguomusic.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.listening.isOnlineListeningSource
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.PreferredAudioSourceCodec
import com.songguomusic.app.data.model.PreferredAudioSourceRecord
import com.songguomusic.app.data.model.defaultPlaybackQuality
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.remote.PrivatePlaybackAccounts
import com.songguomusic.app.player.AUDIO_CACHE_LIMITS_MB
import com.songguomusic.app.player.AudiophileAudioSettings
import com.songguomusic.app.player.DEFAULT_AUDIO_CACHE_LIMIT_MB
import com.songguomusic.app.player.DeviceAcousticProfile
import com.songguomusic.app.player.DeviceAcousticProfileCodec
import com.songguomusic.app.player.LoudnessNormalizationMode
import com.songguomusic.app.player.ParametricEqConfig
import com.songguomusic.app.ui.components.PlayerMenuMaterialMode
import com.songguomusic.app.ui.glass.GlassConfigJson
import com.songguomusic.app.ui.glass.GlassTuningDocument
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

internal val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
        androidx.datastore.preferences.core.emptyPreferences()
    },
)

internal const val LYRICS_OFFSET_LIMIT_MS = 5_000L
internal const val MIN_LYRICS_FONT_SIZE_SP = 18f
internal const val MAX_LYRICS_FONT_SIZE_SP = 30f
internal const val MIN_DESKTOP_LYRICS_FONT_SP = 14f
internal const val MAX_DESKTOP_LYRICS_FONT_SP = 32f
internal const val DEFAULT_DESKTOP_LYRICS_FONT_SP = 20f
internal const val DESKTOP_LYRICS_COLOR_COUNT = 6
internal const val DEFAULT_DESKTOP_LYRICS_Y_FRACTION = 0.10f
internal const val DEFAULT_DESKTOP_LYRICS_LANDSCAPE_Y_FRACTION = 0.04f
internal const val DEFAULT_NEIGHBOR_PREFETCH_COUNT = 1
internal const val MAX_NEIGHBOR_PREFETCH_COUNT = 5
internal const val DEFAULT_CROSSFADE_DURATION_SECONDS = 4
internal const val MIN_CROSSFADE_DURATION_SECONDS = 1
internal const val MAX_CROSSFADE_DURATION_SECONDS = 12
internal const val DEFAULT_FUSION_CACHE_LIMIT_MB = 128
internal val FUSION_CACHE_LIMITS_MB = listOf(0, 32, 64, 128, 256, 512)
internal const val ONBOARDING_SKIP_ALL_TOKEN = "*"
internal const val DAILY_PAPER_ONBOARDING_SCENE_ID = "daily_paper"

internal fun decodeSeenOnboardingScenes(stored: String?): Set<String> =
    stored.orEmpty().split(',').map(String::trim).filter(String::isNotEmpty).toSet()

internal fun encodeSeenOnboardingScenes(scenes: Set<String>): String =
    scenes.filter(String::isNotBlank).sorted().joinToString(",")

internal enum class AudioDecoderPreference(val storedValue: String, val label: String) {
    SYSTEM("system", "智能优化"),
    HARDWARE("hardware", "优先硬件"),
    SOFTWARE("software", "优先软件");

    companion object {
        fun fromStored(value: String?): AudioDecoderPreference = entries.firstOrNull { it.storedValue == value } ?: SYSTEM
    }
}

internal enum class AudioTransitionMode(val storedValue: String, val label: String) {
    OFF("off", "关闭"),
    CROSSFADE("crossfade", "交叉"),
    SMART("smart", "智能");

    companion object {
        fun fromStored(value: String?, legacyFadeEnabled: Boolean? = null): AudioTransitionMode =
            entries.firstOrNull { it.storedValue == value }
                ?: when (legacyFadeEnabled) {
                    false -> OFF
                    true, null -> CROSSFADE
                }
    }
}

internal enum class DisplayRefreshRatePreference(val storedValue: String, val label: String) {
    FOLLOW_DISPLAY("follow_display", "动态"),
    LOCKED_HIGH("locked_high", "全高"),
    POWER_SAVING_60("power_saving_60", "节能");

    companion object {
        fun fromStored(value: String?): DisplayRefreshRatePreference =
            entries.firstOrNull { it.storedValue == value } ?: FOLLOW_DISPLAY
    }
}

data class PlaybackInterruptionSettings(
    val resumeAfterInterruption: Boolean = true,
    val allowConcurrentPlayback: Boolean = false,
)

/** 按系统 / 生态分级的媒体与岛屿歌词通道配置。 */
data class SystemLiveLyricsChannelsConfig(
    val masterEnabled: Boolean = true,
    val colorOs: Boolean = true,
    val standard: Boolean = true,
    val vivo: Boolean = true,
    val flyme: Boolean = true,
    val carWith: Boolean = true,
    val superLyric: Boolean = true,
) {
    val activeChannelCount: Int
        get() = listOf(colorOs, standard, vivo, flyme, carWith, superLyric).count { it }
}

/** 按功能分级的 Android 16+ / ColorOS 16+ 原生实况胶囊配置。 */
data class FluidLiveUpdatesFeatureConfig(
    val masterEnabled: Boolean = true,
    val sleepTimer: Boolean = true,
    val modelDownload: Boolean = true,
    val updateDownload: Boolean = true,
    val experimentalLyric: Boolean = false,
) {
    val activeFeatureCount: Int
        get() = listOf(sleepTimer, modelDownload, updateDownload, experimentalLyric).count { it }
}

/** 桌面悬浮歌词配置（跨应用悬浮、竖/横屏位置、字号、配色与防误触锁定）。 */
data class DesktopLyricsConfig(
    val enabled: Boolean = false,
    val locked: Boolean = false,
    val showTranslation: Boolean = true,
    val fontSizeSp: Float = DEFAULT_DESKTOP_LYRICS_FONT_SP,
    val colorPreset: Int = 0,
    val positionYFraction: Float = DEFAULT_DESKTOP_LYRICS_Y_FRACTION,
    val landscapePositionYFraction: Float = DEFAULT_DESKTOP_LYRICS_LANDSCAPE_Y_FRACTION,
)

data class BackgroundImageSelection(
    val imageName: String?,
    val sourceName: String?,
    val crop: BackgroundCropRect?,
)

@Singleton
class SettingsRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val defaultPrivatePlaybackEnabled: () -> Boolean = { false },
) {
    @Inject constructor(@ApplicationContext context: Context, accounts: PrivatePlaybackAccounts) :
        this(context.dataStore, { accounts.configuredSources.isNotEmpty() })

    constructor(context: Context) : this(context, PrivatePlaybackAccounts(context))

    private object Keys {
        val PRIVATE_PLAYBACK_ACCOUNT = booleanPreferencesKey("private_playback_account_enabled")
        val AUTO_PLAY_ON_LAUNCH = booleanPreferencesKey("auto_play_on_launch_v1")
        val RESUME_AFTER_INTERRUPTION = booleanPreferencesKey("resume_after_interruption")
        val ALLOW_CONCURRENT_PLAYBACK = booleanPreferencesKey("allow_concurrent_playback")
        val AUTO_ADAPT_QUALITY_BY_NETWORK = booleanPreferencesKey("auto_adapt_quality_by_network_v1")
        val HIGH_PRECISION_FLOAT_OUTPUT = booleanPreferencesKey("high_precision_float_output_v1")
        val USB_BIT_PERFECT_ENABLED = booleanPreferencesKey("usb_bit_perfect_enabled_v1")
        val PURE_SPATIAL_BYPASS_ENABLED = booleanPreferencesKey("pure_spatial_bypass_enabled_v1")
        val LOUDNESS_NORMALIZATION_MODE = stringPreferencesKey("loudness_normalization_mode_v1")
        val PARAMETRIC_EQ_CONFIG = stringPreferencesKey("parametric_eq_config_v1")
        val DEVICE_AUTO_PROFILE_ENABLED = booleanPreferencesKey("device_auto_profile_enabled_v1")
        val DEVICE_ACOUSTIC_PROFILES = stringPreferencesKey("device_acoustic_profiles_v1")
        val SMART_SOURCE_FALLBACK_ENABLED = booleanPreferencesKey("smart_source_fallback_v1")
        val SMART_SOURCE_FALLBACK_ON_TRIAL = booleanPreferencesKey("smart_source_fallback_on_trial_v1")
        val PREFERRED_AUDIO_SOURCES = stringPreferencesKey("preferred_audio_sources_v1")
        val LISTEN_AND_CACHE_ENABLED = booleanPreferencesKey("listen_and_cache_enabled_v1")
        val AUDIO_CACHE_WIFI_ONLY = booleanPreferencesKey("audio_cache_wifi_only_v1")
        val AUDIO_CACHE_LIMIT_MB = intPreferencesKey("audio_cache_limit_mb_v1")
        // Retain the existing on/off choice across the expansion to all unplayable tracks.
        val AUTO_SKIP_UNAVAILABLE_SONGS = booleanPreferencesKey("auto_skip_vip_songs_v1")
        val AUDIO_DECODER = stringPreferencesKey("audio_decoder_preference_v1")
        val AUDIO_FADE_ENABLED = booleanPreferencesKey("audio_fade_enabled_v1")
        val AUDIO_TRANSITION_MODE = stringPreferencesKey("audio_transition_mode_v1")
        val AUDIO_CROSSFADE_DURATION_SEC = intPreferencesKey("audio_crossfade_duration_sec_v1")
        val FUSION_CACHE_LIMIT_MB = intPreferencesKey("fusion_cache_limit_mb_v1")
        val NEIGHBOR_PREFETCH_COUNT = intPreferencesKey("neighbor_prefetch_count_v1")
        val IMMERSIVE_SHELF_OPEN = booleanPreferencesKey("immersive_shelf_open")
        val SHOW_LYRICS_TRANSLATION = booleanPreferencesKey("show_lyrics_translation")
        val LYRICS_SUBTITLE_MODE = stringPreferencesKey("lyrics_subtitle_mode_v1")
        val ACOUSTIC_LYRIC_REFINEMENT_ENABLED = booleanPreferencesKey("acoustic_lyric_refinement_v1")
        val DRY_VOCAL_LYRIC_ENHANCEMENT_ENABLED = booleanPreferencesKey("dry_vocal_lyric_enhancement_v1")
        val SYSTEM_LIVE_LYRICS_ENABLED = booleanPreferencesKey("system_live_lyrics_enabled_v1")
        val LIVE_LYRICS_COLOROS_ENABLED = booleanPreferencesKey("live_lyrics_coloros_enabled_v1")
        val LIVE_LYRICS_STANDARD_ENABLED = booleanPreferencesKey("live_lyrics_standard_enabled_v1")
        val LIVE_LYRICS_VIVO_ENABLED = booleanPreferencesKey("live_lyrics_vivo_enabled_v1")
        val LIVE_LYRICS_FLYME_ENABLED = booleanPreferencesKey("live_lyrics_flyme_enabled_v1")
        val LIVE_LYRICS_CARWITH_ENABLED = booleanPreferencesKey("live_lyrics_carwith_enabled_v1")
        val FLUID_LIVE_UPDATES_ENABLED = booleanPreferencesKey("fluid_live_updates_enabled_v1")
        val FLUID_LIVE_UPDATE_SLEEP_TIMER_ENABLED = booleanPreferencesKey("fluid_live_update_sleep_timer_enabled_v1")
        val FLUID_LIVE_UPDATE_MODEL_DOWNLOAD_ENABLED = booleanPreferencesKey("fluid_live_update_model_download_enabled_v1")
        val FLUID_LIVE_UPDATE_UPDATE_DOWNLOAD_ENABLED = booleanPreferencesKey("fluid_live_update_update_download_enabled_v1")
        val SUPER_LYRIC_ENABLED = booleanPreferencesKey("super_lyric_enabled_v1")
        val EXPERIMENTAL_LIVE_LYRIC_CAPSULE_ENABLED = booleanPreferencesKey("experimental_live_lyric_capsule_enabled_v1")
        val DESKTOP_LYRICS_ENABLED = booleanPreferencesKey("desktop_lyrics_enabled_v1")
        val DESKTOP_LYRICS_LOCKED = booleanPreferencesKey("desktop_lyrics_locked_v1")
        val DESKTOP_LYRICS_SHOW_TRANSLATION = booleanPreferencesKey("desktop_lyrics_show_translation_v1")
        val DESKTOP_LYRICS_FONT_SIZE_SP = floatPreferencesKey("desktop_lyrics_font_size_sp_v1")
        val DESKTOP_LYRICS_COLOR_PRESET = intPreferencesKey("desktop_lyrics_color_preset_v1")
        val DESKTOP_LYRICS_POSITION_Y_FRACTION = floatPreferencesKey("desktop_lyrics_position_y_v1")
        val DESKTOP_LYRICS_LANDSCAPE_Y_FRACTION = floatPreferencesKey("desktop_lyrics_landscape_y_v1")
        val LYRICS_OFFSET_MS = longPreferencesKey("lyrics_offset_ms")
        val PLAYER_LYRIC_SEGMENTS = stringPreferencesKey("player_lyric_segments_v1")
        val LYRICS_FONT_SIZE_SP = floatPreferencesKey("lyrics_font_size_sp")
        val PLAY_MODE = stringPreferencesKey("play_mode")
        val NETEASE_PLAYBACK_QUALITY = stringPreferencesKey("netease_playback_quality")
        val QQ_PLAYBACK_QUALITY = stringPreferencesKey("qq_playback_quality")
        val KUGOU_PLAYBACK_QUALITY = stringPreferencesKey("kugou_playback_quality")
        val QISHUI_PLAYBACK_QUALITY = stringPreferencesKey("qishui_playback_quality")
        val BODIAN_PLAYBACK_QUALITY = stringPreferencesKey("bodian_playback_quality")
        val ONLY_LOGGED_IN_SEARCH_SOURCES = booleanPreferencesKey("only_logged_in_search_sources")
        val ARCHIVE_INCLUDE_SHORT_PREVIEWS = booleanPreferencesKey("archive_include_short_previews")
        val SKIP_LISTENING_DAY_REPLAY_PROMPT = booleanPreferencesKey("skip_listening_day_replay_prompt_v1")
        val LISTENING_CALENDAR_EXCLUDED_SOURCES = stringPreferencesKey("listening_calendar_excluded_sources_v1")
        val PLAYER_MENU_MATERIAL_MODE = stringPreferencesKey("player_menu_material_mode_v1")
        val LAST_UPDATE_CHECK_MS = longPreferencesKey("last_update_check_ms")
        val GLASS_TUNING_DOCUMENT = stringPreferencesKey("liquid_glass_configuration_v1")
        val ANIMATION_SPEED = stringPreferencesKey("animation_speed_v1")
        val DAILY_CD_SHELF_ENABLED = booleanPreferencesKey("daily_cd_shelf_enabled_v1")
        val DISPLAY_REFRESH_RATE = stringPreferencesKey("display_refresh_rate_v1")
        val EMILY_VISUAL_SETTINGS = stringPreferencesKey("emily_visual_settings_v1")
        val FONT_COLOR = longPreferencesKey("font_color_argb_v1")
        val HOME_BACKGROUND_IMAGE = stringPreferencesKey("home_background_image_v1")
        val HOME_BACKGROUND_SOURCE = stringPreferencesKey("home_background_source_v1")
        val HOME_BACKGROUND_CROP = stringPreferencesKey("home_background_crop_v1")
        val APP_STATEMENT_ACKNOWLEDGED = booleanPreferencesKey("app_statement_acknowledged_v1")
        val LAST_SEEN_RELEASE_NOTES_VERSION_CODE = intPreferencesKey("last_seen_release_notes_version_code_v1")
        val SEEN_ONBOARDING_SCENES = stringPreferencesKey("seen_onboarding_scenes_v1")
        val DAILY_PAPER_ONBOARDING_SEEN = booleanPreferencesKey("daily_paper_onboarding_seen_v1")
    }

    val autoPlayOnLaunch: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.AUTO_PLAY_ON_LAUNCH] as? Boolean ?: false
    }.catch { error ->
        if (error is java.io.IOException) emit(false) else throw error
    }.distinctUntilChanged()

    suspend fun setAutoPlayOnLaunch(enabled: Boolean) {
        store.edit { it[Keys.AUTO_PLAY_ON_LAUNCH] = enabled }
    }

    val playbackInterruptionSettings: Flow<PlaybackInterruptionSettings> = store.data.map { preferences ->
        val raw = preferences.asMap()
        PlaybackInterruptionSettings(
            resumeAfterInterruption = raw[Keys.RESUME_AFTER_INTERRUPTION] as? Boolean ?: true,
            allowConcurrentPlayback = raw[Keys.ALLOW_CONCURRENT_PLAYBACK] as? Boolean ?: false,
        )
    }.distinctUntilChanged()

    val neighborPrefetchCount: Flow<Int> = store.data.map { preferences ->
        ((preferences.asMap()[Keys.NEIGHBOR_PREFETCH_COUNT] as? Int) ?: DEFAULT_NEIGHBOR_PREFETCH_COUNT)
            .coerceIn(0, MAX_NEIGHBOR_PREFETCH_COUNT)
    }.distinctUntilChanged()

    val appStatementAcknowledged: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.APP_STATEMENT_ACKNOWLEDGED] as? Boolean ?: false
    }.distinctUntilChanged()

    suspend fun acknowledgeAppStatement(currentVersionCode: Int = 0) {
        store.edit { preferences ->
            preferences[Keys.APP_STATEMENT_ACKNOWLEDGED] = true
            // Brand-new installs should not immediately show a post-update dialog right after the first-launch statement.
            if (currentVersionCode > 0 && preferences[Keys.LAST_SEEN_RELEASE_NOTES_VERSION_CODE] == null) {
                preferences[Keys.LAST_SEEN_RELEASE_NOTES_VERSION_CODE] = currentVersionCode
            }
        }
    }

    val lastSeenReleaseNotesVersionCode: Flow<Int> = store.data.map { preferences ->
        (preferences.asMap()[Keys.LAST_SEEN_RELEASE_NOTES_VERSION_CODE] as? Int) ?: 0
    }.distinctUntilChanged()

    suspend fun markReleaseNotesSeen(versionCode: Int) {
        if (versionCode <= 0) return
        store.edit { preferences ->
            val current = (preferences.asMap()[Keys.LAST_SEEN_RELEASE_NOTES_VERSION_CODE] as? Int) ?: 0
            if (current < versionCode) {
                preferences[Keys.LAST_SEEN_RELEASE_NOTES_VERSION_CODE] = versionCode
            }
        }
    }

    val seenOnboardingScenes: Flow<Set<String>> = store.data.map { preferences ->
        decodeSeenOnboardingScenes(preferences.asMap()[Keys.SEEN_ONBOARDING_SCENES] as? String)
    }.distinctUntilChanged()

    val dailyPaperOnboardingSeen: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.DAILY_PAPER_ONBOARDING_SEEN] as? Boolean ?: false
    }.distinctUntilChanged()

    suspend fun markOnboardingSceneSeen(sceneId: String) {
        if (sceneId.isBlank()) return
        store.edit { preferences ->
            if (sceneId == DAILY_PAPER_ONBOARDING_SCENE_ID) {
                preferences[Keys.DAILY_PAPER_ONBOARDING_SEEN] = true
            }
            val current = decodeSeenOnboardingScenes(preferences.asMap()[Keys.SEEN_ONBOARDING_SCENES] as? String)
            if (ONBOARDING_SKIP_ALL_TOKEN in current || sceneId in current) return@edit
            preferences[Keys.SEEN_ONBOARDING_SCENES] = encodeSeenOnboardingScenes(current + sceneId)
        }
    }

    suspend fun skipAllOnboardingScenes() {
        store.edit {
            it[Keys.SEEN_ONBOARDING_SCENES] = ONBOARDING_SKIP_ALL_TOKEN
            it[Keys.DAILY_PAPER_ONBOARDING_SEEN] = true
        }
    }

    suspend fun resetOnboardingScenes() {
        store.edit {
            it.remove(Keys.SEEN_ONBOARDING_SCENES)
            it.remove(Keys.DAILY_PAPER_ONBOARDING_SEEN)
        }
    }

    val autoAdaptQualityByNetwork: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.AUTO_ADAPT_QUALITY_BY_NETWORK] as? Boolean ?: false
    }.distinctUntilChanged()

    suspend fun setAutoAdaptQualityByNetwork(enabled: Boolean) {
        store.edit { it[Keys.AUTO_ADAPT_QUALITY_BY_NETWORK] = enabled }
    }

    internal val audiophileAudioSettings: Flow<AudiophileAudioSettings> = store.data.map { preferences ->
        val raw = preferences.asMap()
        AudiophileAudioSettings(
            highPrecisionFloatOutput = raw[Keys.HIGH_PRECISION_FLOAT_OUTPUT] as? Boolean ?: true,
            usbBitPerfectEnabled = raw[Keys.USB_BIT_PERFECT_ENABLED] as? Boolean ?: false,
            pureSpatialBypassEnabled = raw[Keys.PURE_SPATIAL_BYPASS_ENABLED] as? Boolean ?: false,
            loudnessNormalization = LoudnessNormalizationMode.fromStored(raw[Keys.LOUDNESS_NORMALIZATION_MODE] as? String),
            eqConfig = ParametricEqConfig.parse(raw[Keys.PARAMETRIC_EQ_CONFIG] as? String),
        )
    }.catch { error ->
        if (error is java.io.IOException) emit(AudiophileAudioSettings()) else throw error
    }.distinctUntilChanged()

    suspend fun setHighPrecisionFloatOutput(enabled: Boolean) {
        store.edit { it[Keys.HIGH_PRECISION_FLOAT_OUTPUT] = enabled }
    }

    suspend fun setUsbBitPerfectEnabled(enabled: Boolean) {
        store.edit { it[Keys.USB_BIT_PERFECT_ENABLED] = enabled }
    }

    suspend fun setPureSpatialBypassEnabled(enabled: Boolean) {
        store.edit { it[Keys.PURE_SPATIAL_BYPASS_ENABLED] = enabled }
    }

    internal suspend fun setLoudnessNormalizationMode(mode: LoudnessNormalizationMode) {
        store.edit { it[Keys.LOUDNESS_NORMALIZATION_MODE] = mode.storedValue }
    }

    internal suspend fun setParametricEqConfig(config: ParametricEqConfig) {
        store.edit { it[Keys.PARAMETRIC_EQ_CONFIG] = config.serialize() }
    }

    /** Atomically applies a saved per-device acoustic profile without firing intermediate or no-op emissions. */
    internal suspend fun applyDeviceAcousticProfile(profile: DeviceAcousticProfile): Boolean {
        var changed = false
        val targetEq = profile.eqConfig
        val targetLoudness = profile.loudnessMode
        store.edit {
            val curEq = ParametricEqConfig.parse(it[Keys.PARAMETRIC_EQ_CONFIG])
            val curLoudness = LoudnessNormalizationMode.fromStored(it[Keys.LOUDNESS_NORMALIZATION_MODE])
            val curSpatial = it[Keys.PURE_SPATIAL_BYPASS_ENABLED] ?: false
            if (curEq == targetEq && curLoudness == targetLoudness && curSpatial == profile.pureSpatialBypass) {
                return@edit
            }
            changed = true
            it[Keys.PARAMETRIC_EQ_CONFIG] = profile.eqSerialized
            it[Keys.LOUDNESS_NORMALIZATION_MODE] = profile.loudnessStored
            it[Keys.PURE_SPATIAL_BYPASS_ENABLED] = profile.pureSpatialBypass
        }
        return changed
    }

    val deviceAutoProfileEnabled: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.DEVICE_AUTO_PROFILE_ENABLED] as? Boolean ?: true
    }.catch { error ->
        if (error is java.io.IOException) emit(true) else throw error
    }.distinctUntilChanged()

    suspend fun setDeviceAutoProfileEnabled(enabled: Boolean) {
        store.edit { it[Keys.DEVICE_AUTO_PROFILE_ENABLED] = enabled }
    }

    internal val deviceAcousticProfiles: Flow<Map<String, DeviceAcousticProfile>> = store.data.map { preferences ->
        DeviceAcousticProfileCodec.decode(preferences.asMap()[Keys.DEVICE_ACOUSTIC_PROFILES] as? String)
    }.catch { error ->
        if (error is java.io.IOException) emit(emptyMap()) else throw error
    }.distinctUntilChanged()

    internal suspend fun saveDeviceAcousticProfile(profile: DeviceAcousticProfile) {
        store.edit { prefs ->
            val current = DeviceAcousticProfileCodec.decode(prefs[Keys.DEVICE_ACOUSTIC_PROFILES]).toMutableMap()
            current[profile.profileKey] = profile
            val encoded = DeviceAcousticProfileCodec.encode(current)
            if (encoded.isEmpty()) prefs.remove(Keys.DEVICE_ACOUSTIC_PROFILES)
            else prefs[Keys.DEVICE_ACOUSTIC_PROFILES] = encoded
        }
    }

    internal suspend fun removeDeviceAcousticProfile(profileKey: String) {
        store.edit { prefs ->
            val current = DeviceAcousticProfileCodec.decode(prefs[Keys.DEVICE_ACOUSTIC_PROFILES]).toMutableMap()
            if (current.remove(profileKey) != null) {
                val encoded = DeviceAcousticProfileCodec.encode(current)
                if (encoded.isEmpty()) prefs.remove(Keys.DEVICE_ACOUSTIC_PROFILES)
                else prefs[Keys.DEVICE_ACOUSTIC_PROFILES] = encoded
            }
        }
    }

    val smartSourceFallbackEnabled: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.SMART_SOURCE_FALLBACK_ENABLED] as? Boolean ?: true
    }.catch { error ->
        if (error is java.io.IOException) emit(true) else throw error
    }.distinctUntilChanged()

    suspend fun setSmartSourceFallbackEnabled(enabled: Boolean) {
        store.edit { it[Keys.SMART_SOURCE_FALLBACK_ENABLED] = enabled }
    }

    val smartSourceFallbackOnTrial: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.SMART_SOURCE_FALLBACK_ON_TRIAL] as? Boolean ?: true
    }.catch { error ->
        if (error is java.io.IOException) emit(true) else throw error
    }.distinctUntilChanged()

    suspend fun setSmartSourceFallbackOnTrial(enabled: Boolean) {
        store.edit { it[Keys.SMART_SOURCE_FALLBACK_ON_TRIAL] = enabled }
    }

    internal val preferredAudioSources: Flow<Map<String, PreferredAudioSourceRecord>> = store.data.map { preferences ->
        PreferredAudioSourceCodec.decode(preferences.asMap()[Keys.PREFERRED_AUDIO_SOURCES] as? String)
    }.catch { error ->
        if (error is java.io.IOException) emit(emptyMap()) else throw error
    }.distinctUntilChanged()

    internal suspend fun preferredAudioSource(hostStableKey: String): PreferredAudioSourceRecord? =
        preferredAudioSources.first()[hostStableKey]

    internal suspend fun setPreferredAudioSource(hostStableKey: String, record: PreferredAudioSourceRecord?) {
        if (hostStableKey.isBlank()) return
        store.edit { prefs ->
            val current = PreferredAudioSourceCodec.decode(prefs[Keys.PREFERRED_AUDIO_SOURCES]).toMutableMap()
            if (record == null) {
                current.remove(hostStableKey)
            } else {
                current[hostStableKey] = record
            }
            val encoded = PreferredAudioSourceCodec.encode(current)
            if (encoded.isEmpty()) prefs.remove(Keys.PREFERRED_AUDIO_SOURCES)
            else prefs[Keys.PREFERRED_AUDIO_SOURCES] = encoded
        }
    }

    val listenAndCacheEnabled: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.LISTEN_AND_CACHE_ENABLED] as? Boolean ?: true
    }.catch { error ->
        if (error is java.io.IOException) emit(true) else throw error
    }.distinctUntilChanged()

    suspend fun setListenAndCacheEnabled(enabled: Boolean) {
        store.edit { it[Keys.LISTEN_AND_CACHE_ENABLED] = enabled }
    }

    val audioCacheWifiOnly: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.AUDIO_CACHE_WIFI_ONLY] as? Boolean ?: false
    }.catch { error ->
        if (error is java.io.IOException) emit(false) else throw error
    }.distinctUntilChanged()

    suspend fun setAudioCacheWifiOnly(enabled: Boolean) {
        store.edit { it[Keys.AUDIO_CACHE_WIFI_ONLY] = enabled }
    }

    val audioCacheLimitMb: Flow<Int> = store.data.map { preferences ->
        (preferences.asMap()[Keys.AUDIO_CACHE_LIMIT_MB] as? Int)
            ?.takeIf { it in AUDIO_CACHE_LIMITS_MB } ?: DEFAULT_AUDIO_CACHE_LIMIT_MB
    }.catch { error ->
        if (error is java.io.IOException) emit(DEFAULT_AUDIO_CACHE_LIMIT_MB) else throw error
    }.distinctUntilChanged()

    suspend fun setAudioCacheLimitMb(limitMb: Int) {
        if (limitMb !in AUDIO_CACHE_LIMITS_MB) return
        store.edit { it[Keys.AUDIO_CACHE_LIMIT_MB] = limitMb }
    }

    internal val audioDecoderPreference: Flow<AudioDecoderPreference> = store.data.map { preferences ->
        AudioDecoderPreference.fromStored(preferences.asMap()[Keys.AUDIO_DECODER] as? String)
    }.catch { error ->
        if (error is java.io.IOException) emit(AudioDecoderPreference.SYSTEM) else throw error
    }.distinctUntilChanged()

    internal suspend fun setAudioDecoderPreference(value: AudioDecoderPreference) {
        store.edit { it[Keys.AUDIO_DECODER] = value.storedValue }
    }

    internal val audioTransitionMode: Flow<AudioTransitionMode> = store.data.map { preferences ->
        val raw = preferences.asMap()
        AudioTransitionMode.fromStored(
            value = raw[Keys.AUDIO_TRANSITION_MODE] as? String,
            legacyFadeEnabled = raw[Keys.AUDIO_FADE_ENABLED] as? Boolean,
        )
    }.catch { error ->
        if (error is java.io.IOException) emit(AudioTransitionMode.CROSSFADE) else throw error
    }.distinctUntilChanged()

    internal suspend fun setAudioTransitionMode(mode: AudioTransitionMode) {
        store.edit {
            it[Keys.AUDIO_TRANSITION_MODE] = mode.storedValue
            it[Keys.AUDIO_FADE_ENABLED] = mode != AudioTransitionMode.OFF
        }
    }

    val crossfadeDurationSeconds: Flow<Int> = store.data.map { preferences ->
        ((preferences.asMap()[Keys.AUDIO_CROSSFADE_DURATION_SEC] as? Int) ?: DEFAULT_CROSSFADE_DURATION_SECONDS)
            .coerceIn(MIN_CROSSFADE_DURATION_SECONDS, MAX_CROSSFADE_DURATION_SECONDS)
    }.catch { error ->
        if (error is java.io.IOException) emit(DEFAULT_CROSSFADE_DURATION_SECONDS) else throw error
    }.distinctUntilChanged()

    suspend fun setCrossfadeDurationSeconds(seconds: Int) {
        store.edit {
            it[Keys.AUDIO_CROSSFADE_DURATION_SEC] =
                seconds.coerceIn(MIN_CROSSFADE_DURATION_SECONDS, MAX_CROSSFADE_DURATION_SECONDS)
        }
    }

    /** 0 仅关闭交接片段缓存，智能过渡仍可实时准备。 */
    val fusionCacheLimitMb: Flow<Int> = store.data.map { preferences ->
        (preferences.asMap()[Keys.FUSION_CACHE_LIMIT_MB] as? Int)
            ?.takeIf { it in FUSION_CACHE_LIMITS_MB } ?: DEFAULT_FUSION_CACHE_LIMIT_MB
    }.catch { error ->
        if (error is java.io.IOException) emit(DEFAULT_FUSION_CACHE_LIMIT_MB) else throw error
    }.distinctUntilChanged()

    suspend fun setFusionCacheLimitMb(limitMb: Int) {
        if (limitMb !in FUSION_CACHE_LIMITS_MB) return
        store.edit { it[Keys.FUSION_CACHE_LIMIT_MB] = limitMb }
    }

    val audioFadeEnabled: Flow<Boolean> = audioTransitionMode
        .map { it != AudioTransitionMode.OFF }
        .distinctUntilChanged()

    val autoSkipUnavailableSongs: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.AUTO_SKIP_UNAVAILABLE_SONGS] as? Boolean ?: true
    }.distinctUntilChanged()

    suspend fun setAutoSkipUnavailableSongs(enabled: Boolean) {
        store.edit { it[Keys.AUTO_SKIP_UNAVAILABLE_SONGS] = enabled }
    }

    suspend fun setNeighborPrefetchCount(value: Int) {
        store.edit { it[Keys.NEIGHBOR_PREFETCH_COUNT] = value.coerceIn(0, MAX_NEIGHBOR_PREFETCH_COUNT) }
    }

    /** An untouched install uses its configured feature; explicit user choices stay intact. */
    val privatePlaybackAccountEnabled: Flow<Boolean> = store.data.map {
        it.asMap()[Keys.PRIVATE_PLAYBACK_ACCOUNT] as? Boolean ?: defaultPrivatePlaybackEnabled()
    }.distinctUntilChanged().flowOn(kotlinx.coroutines.Dispatchers.IO)

    /** Speed reads never rewrite missing, unknown or incorrectly typed values. */
    val animationSpeed: Flow<AnimationSpeed> = store.data.map { preferences ->
        AnimationSpeed.fromStored(preferences.asMap()[Keys.ANIMATION_SPEED] as? String)
    }.catch { error ->
        if (error is java.io.IOException) emit(AnimationSpeed.fromStored(null)) else throw error
    }.distinctUntilChanged()

    suspend fun setAnimationSpeed(speed: AnimationSpeed) {
        store.edit { it[Keys.ANIMATION_SPEED] = speed.storedValue }
    }

    val dailyCdShelfEnabled: Flow<Boolean> = store.data.map { preferences ->
        preferences.asMap()[Keys.DAILY_CD_SHELF_ENABLED] as? Boolean ?: false
    }.catch { error ->
        if (error is java.io.IOException) emit(false) else throw error
    }.distinctUntilChanged()

    suspend fun setDailyCdShelfEnabled(enabled: Boolean) {
        store.edit { it[Keys.DAILY_CD_SHELF_ENABLED] = enabled }
    }

    internal val displayRefreshRatePreference: Flow<DisplayRefreshRatePreference> = store.data.map { preferences ->
        DisplayRefreshRatePreference.fromStored(preferences.asMap()[Keys.DISPLAY_REFRESH_RATE] as? String)
    }.catch { error ->
        if (error is java.io.IOException) emit(DisplayRefreshRatePreference.FOLLOW_DISPLAY) else throw error
    }.distinctUntilChanged()

    internal suspend fun setDisplayRefreshRatePreference(value: DisplayRefreshRatePreference) {
        store.edit { it[Keys.DISPLAY_REFRESH_RATE] = value.storedValue }
    }

    private val emilyMigrationChecked = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Upgrade legacy ruler units atomically before the first renderer snapshot is emitted. */
    private val storedEmilyVisualSettings: Flow<EmilyVisualSettings> = flow {
        if (!emilyMigrationChecked.get()) {
            val initial = store.data.first()
            val stored = initial.asMap()[Keys.EMILY_VISUAL_SETTINGS] as? String
            if (EmilyVisualSettings.requiresStorageMigration(stored)) {
                store.edit { preferences ->
                    val current = preferences.asMap()[Keys.EMILY_VISUAL_SETTINGS] as? String
                    if (EmilyVisualSettings.requiresStorageMigration(current)) {
                        preferences[Keys.EMILY_VISUAL_SETTINGS] = EmilyVisualSettings.fromStored(current).toStored()
                    }
                }
            }
            emilyMigrationChecked.set(true)
        }
        emitAll(store.data.map { preferences ->
            EmilyVisualSettings.fromStored(preferences.asMap()[Keys.EMILY_VISUAL_SETTINGS] as? String)
        }.distinctUntilChanged())
    }.flowOn(kotlinx.coroutines.Dispatchers.IO)

    internal val emilyEditor = EmilySettingsEditor(storedEmilyVisualSettings, ::setEmilyVisualSettings)
    val emilyVisualSettings: Flow<EmilyVisualSettings> = emilyEditor.settings

    suspend fun setEmilyVisualSettings(value: EmilyVisualSettings) {
        store.edit { preferences -> preferences[Keys.EMILY_VISUAL_SETTINGS] = value.toStored() }
    }

    /** Reads retain the original default and never migrate missing or invalid color choices. */
    val fontColor: Flow<FontColorPreference> = store.data.map { preferences ->
        FontColorPreference.fromStored(preferences.asMap()[Keys.FONT_COLOR])
    }.catch { error ->
        if (error is java.io.IOException) emit(FontColorPreference.fromStored(null)) else throw error
    }.distinctUntilChanged()

    suspend fun setFontColor(preference: FontColorPreference) {
        store.edit { preferences ->
            val argb = preference.argb
            if (argb == null) preferences.remove(Keys.FONT_COLOR)
            else preferences[Keys.FONT_COLOR] = argb
        }
    }

    /** A private filename, never an external URI grant or a playback artwork identity. */
    val homeBackgroundImageName: Flow<String?> = store.data.map { preferences ->
        preferences.asMap()[Keys.HOME_BACKGROUND_IMAGE] as? String
    }.distinctUntilChanged()

    /** Source, rendered crop and framing are read/written as one preference snapshot. */
    val homeBackgroundSelection: Flow<BackgroundImageSelection> = store.data.map { preferences ->
        val values = (preferences.asMap()[Keys.HOME_BACKGROUND_CROP] as? String)
            ?.split(',')?.mapNotNull(String::toFloatOrNull)
        BackgroundImageSelection(
            imageName = preferences.asMap()[Keys.HOME_BACKGROUND_IMAGE] as? String,
            sourceName = preferences.asMap()[Keys.HOME_BACKGROUND_SOURCE] as? String,
            crop = values?.takeIf { it.size == 4 }?.let {
                BackgroundCropRect(it[0], it[1], it[2], it[3]).takeIf(BackgroundCropRect::valid)
            },
        )
    }.distinctUntilChanged()

    suspend fun setHomeBackgroundSelection(imageName: String?, sourceName: String?, crop: BackgroundCropRect?) {
        require(crop == null || crop.valid())
        store.edit { preferences ->
            if (imageName == null) preferences.remove(Keys.HOME_BACKGROUND_IMAGE)
            else preferences[Keys.HOME_BACKGROUND_IMAGE] = imageName
            if (sourceName == null) preferences.remove(Keys.HOME_BACKGROUND_SOURCE)
            else preferences[Keys.HOME_BACKGROUND_SOURCE] = sourceName
            if (crop == null) preferences.remove(Keys.HOME_BACKGROUND_CROP)
            else preferences[Keys.HOME_BACKGROUND_CROP] = listOf(crop.left, crop.top, crop.right, crop.bottom).joinToString(",")
        }
    }

    /** Missing/invalid data stays untouched; only the valid legacy glass document migrates once. */
    val glassTuningDocument: Flow<GlassTuningDocument> = store.data
        .map { preferences -> preferences.asMap()[Keys.GLASS_TUNING_DOCUMENT] as? String }
        .distinctUntilChanged()
        .map { stored ->
            val read = GlassConfigJson.decodeStoredWithMigration(stored)
            if (read.requiresMigrationWrite) {
                val migrated = GlassConfigJson.encode(read.document)
                store.edit { current ->
                    // Preserve any explicit user edit which arrived after this snapshot was read.
                    if (current[Keys.GLASS_TUNING_DOCUMENT] == stored) current[Keys.GLASS_TUNING_DOCUMENT] = migrated
                }
            }
            read.document
        }
        .distinctUntilChanged()
        .flowOn(kotlinx.coroutines.Dispatchers.IO)

    suspend fun setPrivatePlaybackAccountEnabled(enabled: Boolean) {
        store.edit { it[Keys.PRIVATE_PLAYBACK_ACCOUNT] = enabled }
    }

    suspend fun setResumeAfterInterruption(enabled: Boolean) {
        store.edit { it[Keys.RESUME_AFTER_INTERRUPTION] = enabled }
    }

    suspend fun setAllowConcurrentPlayback(enabled: Boolean) {
        store.edit { it[Keys.ALLOW_CONCURRENT_PLAYBACK] = enabled }
    }

    val immersiveShelfOpen: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.IMMERSIVE_SHELF_OPEN] as? Boolean ?: true }
        .distinctUntilChanged()

    suspend fun setImmersiveShelfOpen(open: Boolean) {
        store.edit { it[Keys.IMMERSIVE_SHELF_OPEN] = open }
    }

    val lastUpdateCheckMs: Flow<Long> = store.data
        .map { it.asMap()[Keys.LAST_UPDATE_CHECK_MS] as? Long ?: 0L }
        .distinctUntilChanged()

    suspend fun setLastUpdateCheckMs(timeMs: Long) {
        store.edit { it[Keys.LAST_UPDATE_CHECK_MS] = timeMs }
    }

    /** 在线歌词始终启用；旧版本保存的关闭状态不再生效。 */
    val onlineLyricsEnabled: Flow<Boolean> = flowOf(true)

    /** 多平台在线搜索始终启用；旧版本保存的关闭状态不再生效。 */
    val onlineSourceEnabled: Flow<Boolean> = flowOf(true)

    /** 开启后，搜索栏仅显示当前浏览音源；关闭后可在搜索栏内自由切换全部搜索源。 */
    val onlyLoggedInSearchSources: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.ONLY_LOGGED_IN_SEARCH_SOURCES] as? Boolean ?: false }
        .distinctUntilChanged()

    /** 只改变藏馆展示和计次；不足 45 秒的原始聆听记录始终保留。 */
    val archiveIncludeShortPreviews: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.ARCHIVE_INCLUDE_SHORT_PREVIEWS] as? Boolean ?: false }
        .distinctUntilChanged()

    suspend fun setArchiveIncludeShortPreviews(enabled: Boolean) {
        store.edit { preferences ->
            if (enabled) preferences[Keys.ARCHIVE_INCLUDE_SHORT_PREVIEWS] = true
            else preferences.remove(Keys.ARCHIVE_INCLUDE_SHORT_PREVIEWS)
        }
    }

    internal val skipListeningDayReplayPrompt: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.SKIP_LISTENING_DAY_REPLAY_PROMPT] as? Boolean ?: false }
        .distinctUntilChanged()

    internal suspend fun skipFutureListeningDayReplayPrompts() {
        store.edit { it[Keys.SKIP_LISTENING_DAY_REPLAY_PROMPT] = true }
    }

    val listeningCalendarExcludedSources: Flow<Set<String>> = store.data
        .map { it.readListeningCalendarExclusions() }
        .distinctUntilChanged()

    suspend fun setListeningCalendarSourceIncluded(source: String, included: Boolean) {
        require(source == "LOCAL" || isOnlineListeningSource(source))
        store.edit { preferences ->
            val excludedSources = preferences.readListeningCalendarExclusions()
            val updated = if (included) excludedSources - source else excludedSources + source
            if (updated.isEmpty()) preferences.remove(Keys.LISTENING_CALENDAR_EXCLUDED_SOURCES)
            // Local backup stores primitive settings. A valid source key never contains '|'.
            else preferences[Keys.LISTENING_CALENDAR_EXCLUDED_SOURCES] = updated.sorted().joinToString("|")
        }
    }

    private fun Preferences.readListeningCalendarExclusions(): Set<String> =
        (asMap()[Keys.LISTENING_CALENDAR_EXCLUDED_SOURCES] as? String)
            .orEmpty().split('|').filter { it == "LOCAL" || isOnlineListeningSource(it) }.toSet()

    /** Only the Full player's more menu consumes this preference. Reads never migrate old settings. */
    val playerMenuMaterialMode: Flow<PlayerMenuMaterialMode> = store.data.map { preferences ->
        when (val stored = preferences.asMap()[Keys.PLAYER_MENU_MATERIAL_MODE]) {
            null -> PlayerMenuMaterialMode.DEFAULT
            is String -> PlayerMenuMaterialMode.fromStored(stored)
            else -> PlayerMenuMaterialMode.BASIC
        }
    }.distinctUntilChanged()

    /** 歌词繁体转简体始终启用；旧版本保存的关闭状态不再生效。 */
    val simplifyLyrics: Flow<Boolean> = flowOf(true)

    /** 歌词页是否展示 Provider 已经随歌词缓存的翻译；切换时不重新请求网络。 */
    val showLyricsTranslation: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.SHOW_LYRICS_TRANSLATION] as? Boolean ?: true }
        .distinctUntilChanged()

    /** 副行展示模式：仅翻译、仅音译、或音译+翻译三行同显。 */
    val lyricsSubtitleMode: Flow<com.songguomusic.app.data.model.LyricSubtitleMode> = store.data
        .map { prefs ->
            val stored = prefs.asMap()[Keys.LYRICS_SUBTITLE_MODE] as? String
            com.songguomusic.app.data.model.LyricSubtitleMode.entries.firstOrNull { it.name == stored }
                ?: com.songguomusic.app.data.model.LyricSubtitleMode.TRANSLATION
        }
        .distinctUntilChanged()

    suspend fun setLyricsSubtitleMode(mode: com.songguomusic.app.data.model.LyricSubtitleMode) {
        store.edit { it[Keys.LYRICS_SUBTITLE_MODE] = mode.name }
    }

    /** 是否启用 50 Hz 声学真值校时（自动校偏 + 句尾虚长拖音裁切 + 句内换气分离）。 */
    val acousticLyricRefinementEnabled: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.ACOUSTIC_LYRIC_REFINEMENT_ENABLED] as? Boolean ?: true }
        .distinctUntilChanged()

    /** 是否在已安装 SCNet / HT-Demucs 分轨模型时，按需用人声干声增强重鼓曲目校时。 */
    val dryVocalLyricEnhancementEnabled: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.DRY_VOCAL_LYRIC_ENHANCEMENT_ENABLED] as? Boolean ?: true }
        .distinctUntilChanged()

    suspend fun setDryVocalLyricEnhancementEnabled(enabled: Boolean) {
        store.edit { it[Keys.DRY_VOCAL_LYRIC_ENHANCEMENT_ENABLED] = enabled }
    }

    /** 是否向 ColorOS 流体云、HyperOS、vivo 原子岛、Flyme 状态栏及车机同步实时歌词与控制能力。 */
    val systemLiveLyricsEnabled: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.SYSTEM_LIVE_LYRICS_ENABLED] as? Boolean ?: true }
        .distinctUntilChanged()

    /** 是否在 Android 16+ / ColorOS 16+ 上以原生实况胶囊展示睡眠定时、AI 模型与更新下载进度。 */
    val fluidLiveUpdatesEnabled: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.FLUID_LIVE_UPDATES_ENABLED] as? Boolean ?: true }
        .distinctUntilChanged()

    /** 是否向本机已安装的 SuperLyric 协议服务端发布整首歌词文档（无服务端时静默跳过）。 */
    val superLyricEnabled: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.SUPER_LYRIC_ENABLED] as? Boolean ?: true }
        .distinctUntilChanged()

    /** 按系统分级的媒体与岛屿歌词通道总配置。 */
    val systemLiveLyricsChannelsConfig: Flow<SystemLiveLyricsChannelsConfig> = store.data
        .map { prefs ->
            val raw = prefs.asMap()
            SystemLiveLyricsChannelsConfig(
                masterEnabled = raw[Keys.SYSTEM_LIVE_LYRICS_ENABLED] as? Boolean ?: true,
                colorOs = raw[Keys.LIVE_LYRICS_COLOROS_ENABLED] as? Boolean ?: true,
                standard = raw[Keys.LIVE_LYRICS_STANDARD_ENABLED] as? Boolean ?: true,
                vivo = raw[Keys.LIVE_LYRICS_VIVO_ENABLED] as? Boolean ?: true,
                flyme = raw[Keys.LIVE_LYRICS_FLYME_ENABLED] as? Boolean ?: true,
                carWith = raw[Keys.LIVE_LYRICS_CARWITH_ENABLED] as? Boolean ?: true,
                superLyric = raw[Keys.SUPER_LYRIC_ENABLED] as? Boolean ?: true,
            )
        }
        .distinctUntilChanged()

    /** 按功能分级的 Android 16+ 原生实况胶囊总配置。 */
    val fluidLiveUpdatesFeatureConfig: Flow<FluidLiveUpdatesFeatureConfig> = store.data
        .map { prefs ->
            val raw = prefs.asMap()
            FluidLiveUpdatesFeatureConfig(
                masterEnabled = raw[Keys.FLUID_LIVE_UPDATES_ENABLED] as? Boolean ?: true,
                sleepTimer = raw[Keys.FLUID_LIVE_UPDATE_SLEEP_TIMER_ENABLED] as? Boolean ?: true,
                modelDownload = raw[Keys.FLUID_LIVE_UPDATE_MODEL_DOWNLOAD_ENABLED] as? Boolean ?: true,
                updateDownload = raw[Keys.FLUID_LIVE_UPDATE_UPDATE_DOWNLOAD_ENABLED] as? Boolean ?: true,
                experimentalLyric = raw[Keys.EXPERIMENTAL_LIVE_LYRIC_CAPSULE_ENABLED] as? Boolean ?: false,
            )
        }
        .distinctUntilChanged()

    /** 实验性：在 Android 16+ 上用独立实况通知展示当前短句歌词（默认关闭，通知栏会并存双卡）。 */
    val experimentalLiveLyricCapsuleEnabled: Flow<Boolean> = store.data
        .map { it.asMap()[Keys.EXPERIMENTAL_LIVE_LYRIC_CAPSULE_ENABLED] as? Boolean ?: false }
        .distinctUntilChanged()

    /** 跨应用桌面悬浮歌词总配置。 */
    val desktopLyricsConfig: Flow<DesktopLyricsConfig> = store.data
        .map { prefs ->
            val raw = prefs.asMap()
            DesktopLyricsConfig(
                enabled = raw[Keys.DESKTOP_LYRICS_ENABLED] as? Boolean ?: false,
                locked = raw[Keys.DESKTOP_LYRICS_LOCKED] as? Boolean ?: false,
                showTranslation = raw[Keys.DESKTOP_LYRICS_SHOW_TRANSLATION] as? Boolean ?: true,
                fontSizeSp = (raw[Keys.DESKTOP_LYRICS_FONT_SIZE_SP] as? Float ?: DEFAULT_DESKTOP_LYRICS_FONT_SP)
                    .coerceIn(MIN_DESKTOP_LYRICS_FONT_SP, MAX_DESKTOP_LYRICS_FONT_SP),
                colorPreset = (raw[Keys.DESKTOP_LYRICS_COLOR_PRESET] as? Int ?: 0)
                    .coerceIn(0, DESKTOP_LYRICS_COLOR_COUNT - 1),
                positionYFraction = (raw[Keys.DESKTOP_LYRICS_POSITION_Y_FRACTION] as? Float ?: DEFAULT_DESKTOP_LYRICS_Y_FRACTION)
                    .coerceIn(0.02f, 0.88f),
                landscapePositionYFraction = (
                    raw[Keys.DESKTOP_LYRICS_LANDSCAPE_Y_FRACTION] as? Float ?: DEFAULT_DESKTOP_LYRICS_LANDSCAPE_Y_FRACTION
                ).coerceIn(0.02f, 0.86f),
            )
        }
        .distinctUntilChanged()

    /** 只影响歌词时间轴，不改变音频播放位置。 */
    // Stable keys include the provider (and plugin id). Never persist a media URL or lyric text.
    internal fun trackLyricOffset(key: String): Flow<Long> {
        val field = trackTimingKey(key)
        return store.data.map { prefs ->
            (prefs[field] ?: 0L).coerceIn(-LYRICS_OFFSET_LIMIT_MS, LYRICS_OFFSET_LIMIT_MS)
        }.distinctUntilChanged()
    }

    private fun trackTimingKey(key: String) = longPreferencesKey(
        "player_lyric_v1_" + java.util.UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8))
    )

    private fun trackSegmentId(key: String): String =
        java.util.UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString().replace("-", "").take(16)

    /** Per-track piecewise lyric offsets ("from current line onward"), stored compactly under one DataStore key. */
    internal fun trackLyricSegments(key: String): Flow<List<com.songguomusic.app.lyrics.LyricOffsetSegment>> {
        val id = trackSegmentId(key)
        return store.data.map { prefs ->
            val raw = prefs.asMap()[Keys.PLAYER_LYRIC_SEGMENTS] as? String
            com.songguomusic.app.lyrics.LyricFileCodec.decodeSegmentStore(raw)[id].orEmpty()
        }.distinctUntilChanged()
    }

    internal suspend fun adjustTrackLyricSegment(key: String, fromTimeMs: Long, delta: Long?) {
        val id = trackSegmentId(key)
        store.edit { prefs ->
            val map = com.songguomusic.app.lyrics.LyricFileCodec.decodeSegmentStore(prefs[Keys.PLAYER_LYRIC_SEGMENTS])
            val current = map[id].orEmpty()
            val updated = com.songguomusic.app.lyrics.LyricFileCodec.updateSegments(current, fromTimeMs, delta)
            if (updated.isEmpty()) map.remove(id) else {
                map.remove(id)
                map[id] = updated
            }
            if (map.isEmpty()) prefs.remove(Keys.PLAYER_LYRIC_SEGMENTS)
            else prefs[Keys.PLAYER_LYRIC_SEGMENTS] = com.songguomusic.app.lyrics.LyricFileCodec.encodeSegmentStore(map)
        }
    }

    internal suspend fun clearTrackLyricSegments(key: String) {
        val id = trackSegmentId(key)
        store.edit { prefs ->
            val map = com.songguomusic.app.lyrics.LyricFileCodec.decodeSegmentStore(prefs[Keys.PLAYER_LYRIC_SEGMENTS])
            if (map.remove(id) != null) {
                if (map.isEmpty()) prefs.remove(Keys.PLAYER_LYRIC_SEGMENTS)
                else prefs[Keys.PLAYER_LYRIC_SEGMENTS] = com.songguomusic.app.lyrics.LyricFileCodec.encodeSegmentStore(map)
            }
        }
    }

    internal suspend fun adjustPlayerTiming(key: String?, delta: Long?) {
        val field = key?.let(::trackTimingKey) ?: Keys.LYRICS_OFFSET_MS
        store.edit { prefs ->
            val previous = (prefs[field] ?: 0L).coerceIn(-LYRICS_OFFSET_LIMIT_MS, LYRICS_OFFSET_LIMIT_MS)
            val updated = delta?.let { previous + it.coerceIn(-500L, 500L) } ?: 0L
            if (updated == 0L) prefs.remove(field)
            else {
                prefs[field] = updated.coerceIn(-LYRICS_OFFSET_LIMIT_MS, LYRICS_OFFSET_LIMIT_MS)
                // Keep per-track lyric timing overrides bounded so `settings` never exceeds
                // LocalBackupRepository.validate()'s 2000-entry DataStore ceiling.
                val perTrackKeys = prefs.asMap().keys.filter { it.name.startsWith("player_lyric_v1_") && it != field }
                val excess = perTrackKeys.size - 1_200
                if (excess > 0) {
                    perTrackKeys.take(excess).forEach { prefs.remove(it) }
                }
            }
        }
    }

    val lyricsOffsetMs: Flow<Long> = store.data
        .map {
            (it.asMap()[Keys.LYRICS_OFFSET_MS] as? Long ?: 0L)
                .coerceIn(-LYRICS_OFFSET_LIMIT_MS, LYRICS_OFFSET_LIMIT_MS)
        }
        .distinctUntilChanged()

    val lyricsFontSizeSp: Flow<Float> = store.data
        .map {
            (it.asMap()[Keys.LYRICS_FONT_SIZE_SP] as? Float ?: 26f)
                .coerceIn(MIN_LYRICS_FONT_SIZE_SP, MAX_LYRICS_FONT_SIZE_SP)
        }
        .distinctUntilChanged()

    /** 播放模式由播放器层解析，旧值或未知值会在播放器层安全回退。 */
    val playModeName: Flow<String> = store.data
        .map { it.asMap()[Keys.PLAY_MODE] as? String ?: "LIST_LOOP" }
        .distinctUntilChanged()

    /** 各在线平台各自记忆音质偏好，避免切换音源时互相覆盖。 */
    val playbackQualityPreferences: Flow<Map<MusicSource, PlaybackQuality>> = store.data
        .map { preferences ->
            val raw = preferences.asMap()
            mapOf(
                MusicSource.NETEASE to decodePlaybackQuality(
                    MusicSource.NETEASE,
                    raw[Keys.NETEASE_PLAYBACK_QUALITY] as? String,
                ),
                MusicSource.QQ to decodePlaybackQuality(
                    MusicSource.QQ,
                    raw[Keys.QQ_PLAYBACK_QUALITY] as? String,
                ),
                MusicSource.KUGOU to decodePlaybackQuality(
                    MusicSource.KUGOU,
                    raw[Keys.KUGOU_PLAYBACK_QUALITY] as? String,
                ),
                MusicSource.QISHUI to decodePlaybackQuality(
                    MusicSource.QISHUI,
                    raw[Keys.QISHUI_PLAYBACK_QUALITY] as? String,
                ),
                MusicSource.BODIAN to decodePlaybackQuality(
                    MusicSource.BODIAN,
                    raw[Keys.BODIAN_PLAYBACK_QUALITY] as? String,
                ),
            )
        }
        .distinctUntilChanged()

    fun playbackQuality(source: MusicSource): Flow<PlaybackQuality> = playbackQualityPreferences
        .map { preferences -> preferences[source] ?: defaultPlaybackQuality(source) }
        .distinctUntilChanged()

    suspend fun setShowLyricsTranslation(enabled: Boolean) {
        store.edit { it[Keys.SHOW_LYRICS_TRANSLATION] = enabled }
    }

    suspend fun setAcousticLyricRefinementEnabled(enabled: Boolean) {
        store.edit { it[Keys.ACOUSTIC_LYRIC_REFINEMENT_ENABLED] = enabled }
    }

    suspend fun setSystemLiveLyricsEnabled(enabled: Boolean) {
        store.edit { it[Keys.SYSTEM_LIVE_LYRICS_ENABLED] = enabled }
    }

    suspend fun setLiveLyricsColorOsEnabled(enabled: Boolean) {
        store.edit { it[Keys.LIVE_LYRICS_COLOROS_ENABLED] = enabled }
    }

    suspend fun setLiveLyricsStandardEnabled(enabled: Boolean) {
        store.edit { it[Keys.LIVE_LYRICS_STANDARD_ENABLED] = enabled }
    }

    suspend fun setLiveLyricsVivoEnabled(enabled: Boolean) {
        store.edit { it[Keys.LIVE_LYRICS_VIVO_ENABLED] = enabled }
    }

    suspend fun setLiveLyricsFlymeEnabled(enabled: Boolean) {
        store.edit { it[Keys.LIVE_LYRICS_FLYME_ENABLED] = enabled }
    }

    suspend fun setLiveLyricsCarWithEnabled(enabled: Boolean) {
        store.edit { it[Keys.LIVE_LYRICS_CARWITH_ENABLED] = enabled }
    }

    suspend fun setFluidLiveUpdatesEnabled(enabled: Boolean) {
        store.edit { it[Keys.FLUID_LIVE_UPDATES_ENABLED] = enabled }
    }

    suspend fun setFluidLiveUpdateSleepTimerEnabled(enabled: Boolean) {
        store.edit { it[Keys.FLUID_LIVE_UPDATE_SLEEP_TIMER_ENABLED] = enabled }
    }

    suspend fun setFluidLiveUpdateModelDownloadEnabled(enabled: Boolean) {
        store.edit { it[Keys.FLUID_LIVE_UPDATE_MODEL_DOWNLOAD_ENABLED] = enabled }
    }

    suspend fun setFluidLiveUpdateUpdateDownloadEnabled(enabled: Boolean) {
        store.edit { it[Keys.FLUID_LIVE_UPDATE_UPDATE_DOWNLOAD_ENABLED] = enabled }
    }

    suspend fun setSuperLyricEnabled(enabled: Boolean) {
        store.edit { it[Keys.SUPER_LYRIC_ENABLED] = enabled }
    }

    suspend fun setExperimentalLiveLyricCapsuleEnabled(enabled: Boolean) {
        store.edit { it[Keys.EXPERIMENTAL_LIVE_LYRIC_CAPSULE_ENABLED] = enabled }
    }

    suspend fun setDesktopLyricsEnabled(enabled: Boolean) {
        store.edit {
            it[Keys.DESKTOP_LYRICS_ENABLED] = enabled
            if (!enabled) it[Keys.DESKTOP_LYRICS_LOCKED] = false
        }
    }

    suspend fun setDesktopLyricsLocked(locked: Boolean) {
        store.edit { it[Keys.DESKTOP_LYRICS_LOCKED] = locked }
    }

    suspend fun setDesktopLyricsShowTranslation(show: Boolean) {
        store.edit { it[Keys.DESKTOP_LYRICS_SHOW_TRANSLATION] = show }
    }

    suspend fun setDesktopLyricsFontSizeSp(fontSizeSp: Float) {
        store.edit {
            it[Keys.DESKTOP_LYRICS_FONT_SIZE_SP] = fontSizeSp
                .coerceIn(MIN_DESKTOP_LYRICS_FONT_SP, MAX_DESKTOP_LYRICS_FONT_SP)
        }
    }

    suspend fun setDesktopLyricsColorPreset(preset: Int) {
        store.edit {
            it[Keys.DESKTOP_LYRICS_COLOR_PRESET] = preset.coerceIn(0, DESKTOP_LYRICS_COLOR_COUNT - 1)
        }
    }

    suspend fun setDesktopLyricsPositionYFraction(fraction: Float) {
        store.edit {
            it[Keys.DESKTOP_LYRICS_POSITION_Y_FRACTION] = fraction.coerceIn(0.02f, 0.88f)
        }
    }

    suspend fun setDesktopLyricsLandscapePositionYFraction(fraction: Float) {
        store.edit {
            it[Keys.DESKTOP_LYRICS_LANDSCAPE_Y_FRACTION] = fraction.coerceIn(0.02f, 0.86f)
        }
    }

    suspend fun setOnlyLoggedInSearchSources(enabled: Boolean) {
        store.edit { it[Keys.ONLY_LOGGED_IN_SEARCH_SOURCES] = enabled }
    }

    suspend fun setLyricsOffsetMs(offsetMs: Long) {
        store.edit {
            it[Keys.LYRICS_OFFSET_MS] = offsetMs
                .coerceIn(-LYRICS_OFFSET_LIMIT_MS, LYRICS_OFFSET_LIMIT_MS)
        }
    }

    suspend fun setLyricsFontSizeSp(fontSizeSp: Float) {
        store.edit {
            it[Keys.LYRICS_FONT_SIZE_SP] = fontSizeSp
                .coerceIn(MIN_LYRICS_FONT_SIZE_SP, MAX_LYRICS_FONT_SIZE_SP)
        }
    }

    suspend fun setPlayModeName(playModeName: String) {
        store.edit { it[Keys.PLAY_MODE] = playModeName }
    }

    suspend fun setPlaybackQuality(source: MusicSource, quality: PlaybackQuality) {
        val key = when (source) {
            MusicSource.NETEASE -> Keys.NETEASE_PLAYBACK_QUALITY
            MusicSource.QQ -> Keys.QQ_PLAYBACK_QUALITY
            MusicSource.KUGOU -> Keys.KUGOU_PLAYBACK_QUALITY
            MusicSource.QISHUI -> Keys.QISHUI_PLAYBACK_QUALITY
            MusicSource.BODIAN -> Keys.BODIAN_PLAYBACK_QUALITY
            else -> return
        }
        store.edit { preferences ->
            preferences[key] = normalizePlaybackQuality(source, quality).name
        }
    }

    private fun decodePlaybackQuality(source: MusicSource, stored: String?): PlaybackQuality =
        normalizePlaybackQuality(
            source,
            PlaybackQuality.fromStored(stored) ?: defaultPlaybackQuality(source),
        )
}
