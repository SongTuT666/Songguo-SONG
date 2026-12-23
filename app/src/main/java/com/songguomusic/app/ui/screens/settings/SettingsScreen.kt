package com.songguomusic.app.ui.screens.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import com.songguomusic.app.ui.components.GlassSwitch as Switch
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.SwitchDefaults
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.LocalGlassMenuExit
import com.songguomusic.app.ui.components.LocalRootCardSlotBridge
import com.songguomusic.app.ui.components.rememberGlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.GlassInPlaceBackGesture
import com.songguomusic.app.ui.components.LocalSettingsDetailStyle
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.components.SettingsReferenceGlassInk
import com.songguomusic.app.ui.components.SettingsReferenceGlassSecondaryInk
import com.songguomusic.app.ui.components.SettingsReferenceGlassBackground
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.captureGlassBackdrop
import com.songguomusic.app.ui.components.GlassMaterialTheme
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.SettingsReferenceGlassColorScheme
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.LocalPlaybackGlassOptics
import com.songguomusic.app.ui.glass.rememberDemoGlassShape
import com.songguomusic.app.ui.motion.SettingsCardSourceKey
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.update.rememberUpdateBackupActionsContent
import com.songguomusic.app.update.UpdateVersionCheckCard
import com.songguomusic.app.update.UpdateViewModel
import com.songguomusic.app.widget.WidgetConfigureKind
import com.songguomusic.app.data.listening.ListeningRecordRepository
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.prefs.EmilyVisualSettings
import com.songguomusic.app.data.prefs.FluidLiveUpdatesFeatureConfig
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.SystemLiveLyricsChannelsConfig
import com.songguomusic.app.data.prefs.AnimationSpeed
import com.songguomusic.app.data.prefs.AudioDecoderPreference
import com.songguomusic.app.data.prefs.AudioTransitionMode
import com.songguomusic.app.data.prefs.DEFAULT_CROSSFADE_DURATION_SECONDS
import com.songguomusic.app.data.prefs.DEFAULT_FUSION_CACHE_LIMIT_MB
import com.songguomusic.app.data.prefs.DesktopLyricsConfig
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import com.songguomusic.app.data.prefs.FUSION_CACHE_LIMITS_MB
import com.songguomusic.app.data.prefs.MAX_CROSSFADE_DURATION_SECONDS
import com.songguomusic.app.data.prefs.MIN_CROSSFADE_DURATION_SECONDS
import com.songguomusic.app.displayMaxRefreshRateHz
import com.songguomusic.app.player.AUDIO_CACHE_LIMITS_MB
import com.songguomusic.app.player.AudioOutputDeviceInfo
import com.songguomusic.app.player.AudiophileAudioSettings
import com.songguomusic.app.player.DEFAULT_AUDIO_CACHE_LIMIT_MB
import com.songguomusic.app.player.DesktopLyricsOverlayManager
import com.songguomusic.app.player.DeviceAcousticProfile
import com.songguomusic.app.player.FluidLiveUpdateCoordinator
import com.songguomusic.app.player.LoudnessNormalizationMode
import com.songguomusic.app.player.OfflineAudioCacheIndex
import com.songguomusic.app.player.ParametricEqConfig
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.RealAudioStreamInfo
import com.songguomusic.app.player.StorageUsageBreakdown
import com.songguomusic.app.player.UsbBitPerfectStatus
import com.songguomusic.app.player.formatAudioDecoderStatus
import com.songguomusic.app.data.prefs.DEFAULT_NEIGHBOR_PREFETCH_COUNT
import com.songguomusic.app.data.prefs.FontColorPreference
import com.songguomusic.app.data.prefs.MAX_NEIGHBOR_PREFETCH_COUNT
import com.songguomusic.app.data.prefs.PlaybackInterruptionSettings
import com.songguomusic.app.data.remote.PrivatePlaybackAccounts
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import com.songguomusic.app.ui.screens.plugins.PluginManagementSection
import com.songguomusic.app.ui.screens.plugins.PluginManagementViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

/** Live captured backdrop of the Settings glass card so nested buttons match Home MiniPlayer. */
internal val LocalSettingsCardBackdrop = staticCompositionLocalOf<CoverBackdrop?> { null }

internal data class ListeningCalendarSourceSettings(
    val names: Map<String, String>,
    val excludedSources: Set<String>,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val privateAccounts: PrivatePlaybackAccounts,
    private val playerController: PlayerController,
    private val fluidLiveUpdates: FluidLiveUpdateCoordinator,
    private val desktopLyricsOverlay: DesktopLyricsOverlayManager,
    records: ListeningRecordRepository,
    plugins: MusicPluginRepository,
) : ViewModel() {
    val animationSpeed: StateFlow<AnimationSpeed?> = settingsRepository.animationSpeed
        .map<AnimationSpeed, AnimationSpeed?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setAnimationSpeed(speed: AnimationSpeed) {
        viewModelScope.launch { settingsRepository.setAnimationSpeed(speed) }
    }

    internal val stageVisuals: StateFlow<EmilyVisualSettings?> = settingsRepository.emilyVisualSettings
        .map<EmilyVisualSettings, EmilyVisualSettings?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    internal fun updateStageVisuals(value: EmilyVisualSettings) {
        settingsRepository.emilyEditor.edit(viewModelScope, value)
    }

    internal val dailyCdShelfEnabled: StateFlow<Boolean?> = settingsRepository.dailyCdShelfEnabled
        .map<Boolean, Boolean?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    internal fun setDailyCdShelfEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDailyCdShelfEnabled(enabled) }
    }

    internal val displayRefreshRatePreference: StateFlow<DisplayRefreshRatePreference?> =
        settingsRepository.displayRefreshRatePreference
            .map<DisplayRefreshRatePreference, DisplayRefreshRatePreference?> { it }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    internal fun setDisplayRefreshRatePreference(value: DisplayRefreshRatePreference) {
        viewModelScope.launch { settingsRepository.setDisplayRefreshRatePreference(value) }
    }

    val fontColor: StateFlow<FontColorPreference?> = settingsRepository.fontColor
        .map<FontColorPreference, FontColorPreference?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    fun setFontColor(preference: FontColorPreference) {
        viewModelScope.launch { settingsRepository.setFontColor(preference) }
    }

    val privatePlaybackEnabled = settingsRepository.privatePlaybackAccountEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)
    val privatePlaybackSources = privateAccounts.configuredSources
    fun setPrivatePlaybackEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setPrivatePlaybackAccountEnabled(enabled && privatePlaybackSources.isNotEmpty()) }
    }
    val autoPlayOnLaunch: StateFlow<Boolean> = settingsRepository.autoPlayOnLaunch
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setAutoPlayOnLaunch(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoPlayOnLaunch(enabled) }
    }

    val playbackInterruptionSettings = settingsRepository.playbackInterruptionSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), PlaybackInterruptionSettings())

    fun setResumeAfterInterruption(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setResumeAfterInterruption(enabled) }
    }

    fun setAllowConcurrentPlayback(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAllowConcurrentPlayback(enabled) }
    }

    val neighborPrefetchCount: StateFlow<Int> = settingsRepository.neighborPrefetchCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), DEFAULT_NEIGHBOR_PREFETCH_COUNT)

    fun setNeighborPrefetchCount(value: Int) {
        viewModelScope.launch { settingsRepository.setNeighborPrefetchCount(value) }
    }

    internal val audioDecoderPreference = playerController.audioDecoderPreference
    internal val activeAudioDecoder = playerController.activeAudioDecoder
    internal val realAudioStreamInfo: StateFlow<RealAudioStreamInfo?> = playerController.realAudioStreamInfo
    internal val usbBitPerfectStatus: StateFlow<UsbBitPerfectStatus> = playerController.usbBitPerfectStatus
    internal val activeAudioOutputDevice: StateFlow<AudioOutputDeviceInfo> = playerController.activeAudioOutputDevice
    internal val storageUsageBreakdown: StateFlow<StorageUsageBreakdown> = playerController.storageUsageBreakdown
    val isPlaying = playerController.isPlaying

    internal val audiophileAudioSettings: StateFlow<AudiophileAudioSettings> =
        settingsRepository.audiophileAudioSettings
            .stateIn(viewModelScope, SharingStarted.Eagerly, AudiophileAudioSettings())

    val deviceAutoProfileEnabled: StateFlow<Boolean> = settingsRepository.deviceAutoProfileEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)

    internal val deviceAcousticProfiles: StateFlow<Map<String, DeviceAcousticProfile>> =
        settingsRepository.deviceAcousticProfiles
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyMap())

    val smartSourceFallbackEnabled: StateFlow<Boolean> = settingsRepository.smartSourceFallbackEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)

    val smartSourceFallbackOnTrial: StateFlow<Boolean> = settingsRepository.smartSourceFallbackOnTrial
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)

    val listenAndCacheEnabled: StateFlow<Boolean> = settingsRepository.listenAndCacheEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)

    val audioCacheWifiOnly: StateFlow<Boolean> = settingsRepository.audioCacheWifiOnly
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    val audioCacheLimitMb: StateFlow<Int> = settingsRepository.audioCacheLimitMb
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), DEFAULT_AUDIO_CACHE_LIMIT_MB)

    fun setDeviceAutoProfileEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDeviceAutoProfileEnabled(enabled) }
    }

    internal fun applyDeviceAcousticProfile(profile: DeviceAcousticProfile) {
        viewModelScope.launch { playerController.applyDeviceAcousticProfile(profile) }
    }

    fun removeDeviceAcousticProfile(profileKey: String) {
        viewModelScope.launch { settingsRepository.removeDeviceAcousticProfile(profileKey) }
    }

    fun refreshAudioOutputDevice() = playerController.refreshAudioOutputDevice()

    fun setSmartSourceFallbackEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSmartSourceFallbackEnabled(enabled) }
    }

    fun setSmartSourceFallbackOnTrial(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSmartSourceFallbackOnTrial(enabled) }
    }

    fun setListenAndCacheEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setListenAndCacheEnabled(enabled) }
    }

    fun setAudioCacheWifiOnly(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAudioCacheWifiOnly(enabled) }
    }

    fun setAudioCacheLimitMb(limitMb: Int) {
        viewModelScope.launch { settingsRepository.setAudioCacheLimitMb(limitMb) }
    }

    internal suspend fun refreshStorageUsage(): StorageUsageBreakdown = playerController.refreshStorageUsageBreakdown()
    internal suspend fun clearOfflineAudioCache(): Long = playerController.clearOfflineAudioCache()
    internal suspend fun clearArtworkDiskCache(): Long = playerController.clearArtworkDiskCache()
    internal suspend fun clearLyricsAndMetadataDiskCache(): Long = playerController.clearLyricsAndMetadataDiskCache()

    internal fun setAudioDecoderPreference(value: AudioDecoderPreference) {
        viewModelScope.launch { settingsRepository.setAudioDecoderPreference(value) }
    }

    fun setHighPrecisionFloatOutput(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setHighPrecisionFloatOutput(enabled) }
    }

    fun setUsbBitPerfectEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setUsbBitPerfectEnabled(enabled) }
    }

    fun setPureSpatialBypassEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setPureSpatialBypassEnabled(enabled) }
    }

    fun setLoudnessNormalizationMode(mode: LoudnessNormalizationMode) {
        viewModelScope.launch { settingsRepository.setLoudnessNormalizationMode(mode) }
    }

    fun setParametricEqConfig(config: ParametricEqConfig) {
        viewModelScope.launch { settingsRepository.setParametricEqConfig(config) }
    }

    internal val audioTransitionMode: StateFlow<AudioTransitionMode?> = settingsRepository.audioTransitionMode
        .map<AudioTransitionMode, AudioTransitionMode?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    internal fun setAudioTransitionMode(mode: AudioTransitionMode) {
        viewModelScope.launch { settingsRepository.setAudioTransitionMode(mode) }
    }

    internal val crossfadeDurationSeconds: StateFlow<Int> = settingsRepository.crossfadeDurationSeconds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), DEFAULT_CROSSFADE_DURATION_SECONDS)

    fun setCrossfadeDurationSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setCrossfadeDurationSeconds(seconds) }
    }

    internal val fusionCacheLimitMb = settingsRepository.fusionCacheLimitMb
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), DEFAULT_FUSION_CACHE_LIMIT_MB)

    internal suspend fun clearFusionCache(): Long? = playerController.clearFusionCache()

    fun setFusionCacheLimitMb(limitMb: Int) {
        viewModelScope.launch {
            settingsRepository.setFusionCacheLimitMb(limitMb)
            kotlinx.coroutines.delay(350L)
            refreshStorageUsage()
        }
    }

    val autoAdaptQualityByNetwork: StateFlow<Boolean> = settingsRepository.autoAdaptQualityByNetwork
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    fun setAutoAdaptQualityByNetwork(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoAdaptQualityByNetwork(enabled) }
    }

    val autoSkipUnavailableSongs: StateFlow<Boolean> = settingsRepository.autoSkipUnavailableSongs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)

    fun setAutoSkipUnavailableSongs(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoSkipUnavailableSongs(enabled) }
    }

    val systemLiveLyricsChannels: StateFlow<SystemLiveLyricsChannelsConfig> =
        settingsRepository.systemLiveLyricsChannelsConfig
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), SystemLiveLyricsChannelsConfig())

    val fluidLiveUpdatesFeatures: StateFlow<FluidLiveUpdatesFeatureConfig> =
        settingsRepository.fluidLiveUpdatesFeatureConfig
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), FluidLiveUpdatesFeatureConfig())

    val desktopLyricsConfig: StateFlow<DesktopLyricsConfig> =
        settingsRepository.desktopLyricsConfig
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), DesktopLyricsConfig())

    fun setDesktopLyricsEnabled(enabled: Boolean) {
        if (enabled) desktopLyricsOverlay.ensureStarted()
        viewModelScope.launch { settingsRepository.setDesktopLyricsEnabled(enabled) }
    }

    fun setDesktopLyricsLocked(locked: Boolean) {
        viewModelScope.launch { settingsRepository.setDesktopLyricsLocked(locked) }
    }

    fun setDesktopLyricsShowTranslation(show: Boolean) {
        viewModelScope.launch { settingsRepository.setDesktopLyricsShowTranslation(show) }
    }

    fun setDesktopLyricsFontSizeSp(fontSizeSp: Float) {
        viewModelScope.launch { settingsRepository.setDesktopLyricsFontSizeSp(fontSizeSp) }
    }

    fun setDesktopLyricsColorPreset(preset: Int) {
        viewModelScope.launch { settingsRepository.setDesktopLyricsColorPreset(preset) }
    }

    fun onDesktopLyricsPermissionRechecked() {
        desktopLyricsOverlay.onOverlayPermissionRechecked()
    }

    fun setDesktopLyricsPreviewActive(active: Boolean) {
        desktopLyricsOverlay.setSettingsPreviewActive(active)
    }

    fun setSystemLiveLyricsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSystemLiveLyricsEnabled(enabled) }
    }

    fun setLiveLyricsColorOsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setLiveLyricsColorOsEnabled(enabled) }
    }

    fun setLiveLyricsStandardEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setLiveLyricsStandardEnabled(enabled) }
    }

    fun setLiveLyricsVivoEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setLiveLyricsVivoEnabled(enabled) }
    }

    fun setLiveLyricsFlymeEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setLiveLyricsFlymeEnabled(enabled) }
    }

    fun setLiveLyricsCarWithEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setLiveLyricsCarWithEnabled(enabled) }
    }

    fun setFluidLiveUpdatesEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setFluidLiveUpdatesEnabled(enabled) }
    }

    fun setFluidLiveUpdateSleepTimerEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setFluidLiveUpdateSleepTimerEnabled(enabled) }
    }

    fun setFluidLiveUpdateModelDownloadEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setFluidLiveUpdateModelDownloadEnabled(enabled) }
    }

    fun setFluidLiveUpdateUpdateDownloadEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setFluidLiveUpdateUpdateDownloadEnabled(enabled) }
    }

    fun setSuperLyricEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSuperLyricEnabled(enabled) }
    }

    fun setExperimentalLiveLyricCapsuleEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setExperimentalLiveLyricCapsuleEnabled(enabled) }
    }

    internal fun ensureFluidModelObservers() {
        fluidLiveUpdates.ensureModelResourceObservers()
    }

    val onlyLoggedInSearchSources: StateFlow<Boolean> = settingsRepository.onlyLoggedInSearchSources
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    fun setOnlyLoggedInSearchSources(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setOnlyLoggedInSearchSources(enabled) }
    }

    fun resetOnboardingGuides() {
        viewModelScope.launch { settingsRepository.resetOnboardingScenes() }
    }

    val archiveIncludeShortPreviews: StateFlow<Boolean> = settingsRepository.archiveIncludeShortPreviews
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    fun setArchiveIncludeShortPreviews(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setArchiveIncludeShortPreviews(enabled) }
    }

    internal val listeningCalendarSources: Flow<ListeningCalendarSourceSettings?> = combine(
        settingsRepository.listeningCalendarExcludedSources,
        records.observeRecordedPluginSources(),
        plugins.store.plugins.onStart {
            try {
                plugins.initialize()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The stored selection and history are still usable if the plugin registry cannot load.
            }
        },
    ) { excludedSources, recordedPluginSources, installedPlugins ->
        val installedNames = installedPlugins.associate { "PLUGIN:${it.manifest.id}" to it.manifest.name }
        val pluginSources = (recordedPluginSources + installedNames.keys + excludedSources)
            .filter { it.startsWith("PLUGIN:") }
            .sorted()
        val names = buildMap {
            MusicSource.entries.filter { it != MusicSource.PLUGIN }.forEach { put(it.name, it.displayName) }
            pluginSources.forEach { source ->
                val name = installedNames[source]?.takeIf(String::isNotBlank) ?: source.removePrefix("PLUGIN:")
                put(source, if (name.isBlank()) "插件" else "${name}（插件）")
            }
        }
        ListeningCalendarSourceSettings(names, excludedSources)
    }

    fun setListeningCalendarSourceIncluded(source: String, included: Boolean) {
        viewModelScope.launch { settingsRepository.setListeningCalendarSourceIncluded(source, included) }
    }
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun SettingsScreen(
    updateViewModel: UpdateViewModel,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: SettingsViewModel = hiltViewModel(),
    onDismiss: () -> Unit,
    onTopWindowReady: (Boolean) -> Unit = {},
    inputHandoff: com.songguomusic.app.ui.components.GlassPanelInputHandoff? = null,
    entryHandoff: com.songguomusic.app.ui.motion.SurfaceHandoff? = null,
    exitTransferTarget: com.songguomusic.app.ui.components.GlassPanelExitTransferTarget? = null,
    reopenInputAllowed: Boolean = true,
    topLevelPage: Boolean = false,
    pageActive: Boolean = true,
    pageRetained: Boolean = pageActive,
    contentBottomPadding: Dp = 176.dp,
    collapsedBottomPadding: Dp? = null,
    browseBottomPadding: (() -> Dp)? = null,
    onScrollAtTopChanged: (Boolean) -> Unit = {},
    topLevelOverviewIdle: MutableState<State<Boolean>?>? = null,
    onOpenWidgetStudio: ((WidgetConfigureKind) -> Unit)? = null,
    onOpenOfflineCache: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val rootCardSlot = LocalRootCardSlotBridge.current.takeUnless { topLevelPage }
    val rootCardInteractive = if (topLevelPage) pageActive else rootCardSlot?.active != false
    // Reuse the live ViewRoot instead of starting a second renderer for each opening.
    val settingsOverlayHost = if (topLevelPage) null else rememberGlassDialogSiblingOverlayHost()
    val activeGlassColor = remember { mutableStateOf(playbackGlassColor) }
    if (rootCardInteractive) {
        activeGlassColor.value = playbackGlassColor
    }
    var wasInteractive by remember { mutableStateOf(rootCardInteractive) }
    val animatePalette = rootCardInteractive && wasInteractive
    SideEffect { wasInteractive = rootCardInteractive }
    val palette = animateListeningCardPalette(
        target = remember(activeGlassColor.value) { deriveAmbientCollectionPalette(activeGlassColor.value) },
        animate = animatePalette,
    )
    val glassShape = RoundedCornerShape(22.dp)
    val updateButtonContainerColor = palette.accent.copy(alpha = 0.14f)
    val updateButtonBorderColor = palette.accentMuted.copy(alpha = 0.50f)
    // These labels are captured outside the Dialog, so match its material explicitly.
    val downloadsInk = SettingsReferenceGlassInk
    val downloadsMuted = SettingsReferenceGlassSecondaryInk

    val expansion = rememberSettingsCategoryExpansion()
    val category = expansion.category
    var activeSubpage by rememberSaveable { mutableStateOf<SettingsSubpage?>(null) }
    val subpageBackPreview = remember { Animatable(0f) }
    val pluginViewModel: PluginManagementViewModel = hiltViewModel(key = "settings-plugin-management")
    val pluginState by pluginViewModel.state.collectAsStateWithLifecycle()
    val pluginOwnsBack = category == SettingsCategory.PLUGINS && pluginState.canGoBack
    val effectiveSubpage = activeSubpage?.takeIf { it.parent == category }
    val innerOwnsBack = pluginOwnsBack || effectiveSubpage != null
    LaunchedEffect(effectiveSubpage) {
        if (subpageBackPreview.value != 0f) subpageBackPreview.snapTo(0f)
    }
    val navigateSettingsBack = {
        when {
            pluginOwnsBack -> pluginViewModel.back()
            effectiveSubpage != null -> activeSubpage = null
            else -> expansion.close()
        }
    }
    val appearancePrepared = rememberSettingsCategoryVisited(category == SettingsCategory.APPEARANCE)
    val listeningPrepared = rememberSettingsCategoryVisited(category == SettingsCategory.LISTENING)
    val backupPrepared = rememberSettingsCategoryVisited(category == SettingsCategory.BACKUP)
    val updatesPrepared = rememberSettingsCategoryVisited(category == SettingsCategory.UPDATES)
    var readyCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    val categoryListScroll = remember { ScrollState(0) }
    val topLevelPageScroll = remember { ScrollState(0) }
    if (topLevelPage && topLevelOverviewIdle != null) {
        val active = rememberUpdatedState(pageActive)
        val overviewIdle = remember(expansion, topLevelPageScroll) {
            derivedStateOf {
                active.value && (expansion.progress == 0f || expansion.progress == 1f) &&
                    !expansion.isDragging && !expansion.isBackPreview && !topLevelPageScroll.isScrollInProgress
            }
        }
        DisposableEffect(topLevelOverviewIdle, overviewIdle) {
            topLevelOverviewIdle.value = overviewIdle
            onDispose {
                if (topLevelOverviewIdle.value === overviewIdle) topLevelOverviewIdle.value = null
            }
        }
    }
    LaunchedEffect(category) {
        if (activeSubpage != null && activeSubpage?.parent != category) {
            activeSubpage = null
        }
    }
    LaunchedEffect(topLevelPage, pageRetained) {
        if (topLevelPage && !pageRetained) {
            activeSubpage = null
            expansion.reset()
            pluginViewModel.resetNavigation()
            categoryListScroll.scrollTo(0)
            topLevelPageScroll.scrollTo(0)
        }
    }
    LaunchedEffect(topLevelPage, category, effectiveSubpage) {
        if (topLevelPage && (category != null || effectiveSubpage != null) && topLevelPageScroll.value > 0) {
            topLevelPageScroll.scrollTo(0)
        }
    }
    SettingsScrollAtTop(
        scroll = if (topLevelPage) topLevelPageScroll else categoryListScroll,
        enabled = topLevelPage && pageActive,
        onChanged = onScrollAtTopChanged,
    )
    DisposableEffect(Unit) { onDispose { onTopWindowReady(false) } }
    Box(Modifier.fillMaxSize().then(if (topLevelPage) Modifier else Modifier.zIndex(100f))) {
        // Prepare a category only when first visited. Once prepared, its controllers and
        // result registrations stay at page scope even when the detail returns to the menu.
        val appearanceDialogsAllowed = rootCardInteractive && expansion.isDetailInteractive &&
            category == SettingsCategory.APPEARANCE && readyCategory == category
        val appearanceVisualDialogsAllowed = appearanceDialogsAllowed &&
            effectiveSubpage == SettingsSubpage.APPEARANCE_VISUAL
        val appearanceMotionDialogsAllowed = appearanceDialogsAllowed && effectiveSubpage == null
        val homeBackgroundContent: @Composable () -> Unit = if (appearancePrepared) rememberHomeBackgroundSectionContent(
            updateButtonContainerColor, updateButtonBorderColor,
            showDialogs = appearanceVisualDialogsAllowed)
            else ({})
        val fontColorContent: @Composable () -> Unit = if (appearancePrepared) {
            val fontColor by viewModel.fontColor.collectAsStateWithLifecycle()
            rememberFontColorSectionContent(
                preference = fontColor,
                onChange = viewModel::setFontColor,
                glassColor = palette.accent,
                buttonContainerColor = updateButtonContainerColor,
                buttonBorderColor = updateButtonBorderColor,
                showDialogs = appearanceVisualDialogsAllowed,
            )
        } else ({})
        val animationSpeedContent: @Composable () -> Unit = if (appearancePrepared) {
            val savedAnimationSpeed by viewModel.animationSpeed.collectAsStateWithLifecycle()
            val animationSpeed = savedAnimationSpeed ?: AnimationSpeed.entries.first {
                it.multiplier == LocalSongMotion.current.normalizedAnimationSpeed
            }
            rememberAnimationSpeedSettingContent(
                animationSpeed, viewModel::setAnimationSpeed, appearanceMotionDialogsAllowed)
        } else ({})
        val listeningRecordContent: @Composable () -> Unit = if (listeningPrepared) rememberListeningRecordSectionContent(
            palette, updateButtonContainerColor, updateButtonBorderColor)
            else ({})
        val dataBackupContent: @Composable () -> Unit = if (backupPrepared) rememberDataBackupSectionContent(
            updateButtonContainerColor, updateButtonBorderColor,
            showDialogs = rootCardInteractive && expansion.isDetailInteractive && category == SettingsCategory.BACKUP && readyCategory == category)
            else ({})
        val backupDownloadsContent: @Composable () -> Unit = if (updatesPrepared) rememberUpdateBackupActionsContent(
            modifier = Modifier.fillMaxWidth().settingsDetailSurface(glassShape)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            ink = downloadsInk, muted = downloadsMuted,
            buttonContainerColor = updateButtonContainerColor,
            buttonBorderColor = updateButtonBorderColor)
            else ({})
        val windowOverlay: @Composable BoxScope.() -> Unit = {
            DisposableEffect(category, rootCardInteractive) {
                val activeCategory = category
                if (rootCardInteractive) readyCategory = activeCategory
                onTopWindowReady(rootCardInteractive)
                onDispose { if (readyCategory == activeCategory) readyCategory = null }
            }
        }
        val settingsContent: @Composable () -> Unit = {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            val outerPanel = com.songguomusic.app.ui.components.LocalGlassPanelMotion.current
            val liveCategoryInputAllowed = {
                (!topLevelPage || pageActive) && rootCardSlot?.active != false &&
                    reopenInputAllowed && inputHandoff?.returningToBrowse != true &&
                    outerPanel?.closing != true && outerPanel?.parentBackGestureActive != true
            }
            val categoryInputAllowed = liveCategoryInputAllowed()
            SideEffect { expansion.updateLiveInputAllowed(liveCategoryInputAllowed) }
            val dialogMaxHeight = (LocalConfiguration.current.screenHeightDp.dp - 200.dp).coerceIn(540.dp, 680.dp)
            val menuReservePx = with(LocalDensity.current) {
                collapsedBottomPadding?.let { (contentBottomPadding - it).coerceAtLeast(0.dp).roundToPx() } ?: 0
            }
            SettingsCategoryExpansion(expansion, if (topLevelPage) Modifier.fillMaxWidth()
                else Modifier.fillMaxWidth().heightIn(min = 440.dp, max = dialogMaxHeight),
                inputEnabled = categoryInputAllowed, returnDragEnabled = !innerOwnsBack,
                wrapDetailHeight = topLevelPage, menuMaxBottomReservePx = if (topLevelPage) 0 else menuReservePx, menu = {
            Column(Modifier.fillMaxWidth()
                .semantics { testTagsAsResourceId = true }
                .then(if (topLevelPage) Modifier else Modifier.verticalScroll(categoryListScroll))
                .testTag("settings_card")
                .padding(vertical = 8.dp)) {
                SettingsCategoryMenu(onRowPositioned = expansion::recordRow) {
                    if (liveCategoryInputAllowed()) {
                        activeSubpage = null
                        expansion.open(it)
                    }
                }
            }
            }, detail = { selectedCategory ->
            CompositionLocalProvider(LocalSettingsDetailStyle provides true) {
            key(selectedCategory) {
        val scroll = rememberScrollState()
        val detailInteractive = rootCardInteractive && expansion.isDetailInteractive && readyCategory == category
        val currentSubpage = activeSubpage?.takeIf { it.parent == selectedCategory }
        LaunchedEffect(currentSubpage) {
            if (!topLevelPage && scroll.value > 0) scroll.scrollTo(0)
        }
        Box(Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }) {
        if (selectedCategory == SettingsCategory.PLUGINS) {
            PluginManagementSection(pluginViewModel, Modifier.fillMaxWidth(),
                showDialogs = detailInteractive,
                nestedInScrollContainer = topLevelPage)
        } else {
            AnimatedContent(
                targetState = currentSubpage,
                modifier = Modifier.graphicsLayer {
                    val p = subpageBackPreview.value.coerceIn(0f, 1f)
                    if (p > 0.0005f) {
                        val scale = 1f - 0.12f * p
                        scaleX = scale
                        scaleY = scale
                        translationX = size.width * 0.14f * p
                    }
                },
                transitionSpec = {
                    val enteringChild = targetState != null && initialState == null
                    val dir = if (enteringChild) 1 else -1
                    (slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { dir * it / 4 } +
                        fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { -dir * it / 5 } +
                            fadeOut(tween(140)))
                },
                label = "SettingsSubpageTransition",
            ) { pageSub ->
        Column(
            modifier = Modifier.fillMaxWidth()
                .then(if (topLevelPage) Modifier else Modifier.heightIn(max = dialogMaxHeight).verticalScroll(scroll))
                .testTag(if (pageSub == null) "settings_scroll_${selectedCategory.name}" else "settings_scroll_${pageSub.name}")
                .padding(vertical = 8.dp),
        ) {
            when (selectedCategory) {
                SettingsCategory.APPEARANCE -> {
                    when (pageSub) {
                        null -> {
                            settingsSection(selectedCategory, "app-icon", 12.dp) {
                                AppIconSettingsSection(
                                    palette = palette,
                                    enabled = detailInteractive,
                                )
                            }
                            settingsSection(selectedCategory, "daily-shelf-style", 12.dp) {
                                val cdShelf by viewModel.dailyCdShelfEnabled.collectAsStateWithLifecycle()
                                PlaybackChoiceSetting(
                                    title = "每日推荐样式",
                                    tag = "settings_daily_shelf_style",
                                    value = cdShelf ?: false,
                                    options = listOf(false, true),
                                    label = { if (it) "CD 唱片" else "相纸歌片" },
                                    optionId = { if (it) "cd" else "photo" },
                                    enabled = cdShelf != null && detailInteractive,
                                    onSelect = viewModel::setDailyCdShelfEnabled,
                                    menuWidthDp = 140.dp,
                                )
                            }
                            SettingsSubpageGroupCard(
                                subpages = listOf(SettingsSubpage.APPEARANCE_VISUAL),
                                glassShape = glassShape,
                                enabled = detailInteractive,
                                onOpen = { activeSubpage = it },
                            )
                            SettingsSubgroupHeader("流畅与动效")
                            settingsSection(selectedCategory, "refresh-rate", 12.dp) {
                                val refreshMode by viewModel.displayRefreshRatePreference.collectAsStateWithLifecycle()
                                val view = androidx.compose.ui.platform.LocalView.current
                                val maxHz = remember(view) { displayMaxRefreshRateHz(view) }
                                val effectiveMode = refreshMode ?: DisplayRefreshRatePreference.FOLLOW_DISPLAY
                                val description = when (effectiveMode) {
                                    DisplayRefreshRatePreference.FOLLOW_DISPLAY -> "最高 ${maxHz} fps"
                                    DisplayRefreshRatePreference.LOCKED_HIGH -> "锁定 ${maxHz} fps"
                                    DisplayRefreshRatePreference.POWER_SAVING_60 -> "上限 60 fps"
                                }
                                PlaybackChoiceSetting(
                                    title = "画面帧率",
                                    tag = "settings_display_refresh_rate",
                                    value = effectiveMode,
                                    options = DisplayRefreshRatePreference.entries,
                                    label = { it.label },
                                    optionId = { it.storedValue },
                                    description = description,
                                    enabled = refreshMode != null && detailInteractive,
                                    onSelect = viewModel::setDisplayRefreshRatePreference,
                                )
                            }
                            settingsSection(selectedCategory, "animation-speed", 12.dp) {
                                animationSpeedContent()
                            }
                            settingsSection(selectedCategory, "ai-stage", 0.dp) {
                                val stage by viewModel.stageVisuals.collectAsStateWithLifecycle()
                                StageSettingSwitch(
                                    stage, palette, detailInteractive,
                                    viewModel::updateStageVisuals,
                                )
                            }
                        }
                        SettingsSubpage.APPEARANCE_VISUAL -> {
                            SettingsSubgroupHeader("视觉外观", first = true)
                            settingsSection(selectedCategory, "home-background", 12.dp) {
                                homeBackgroundContent()
                            }
                            settingsSection(selectedCategory, "font-color", 0.dp) {
                                fontColorContent()
                            }
                        }
                        else -> Unit
                    }
                }
                SettingsCategory.PLAYBACK -> {
                    val playbackSettings by viewModel.playbackInterruptionSettings.collectAsStateWithLifecycle()
                    when (pageSub) {
                        null -> {
                            SettingsSubpageGroupCard(
                                subpages = listOf(
                                    SettingsSubpage.PLAYBACK_AUDIO,
                                    SettingsSubpage.PLAYBACK_BEHAVIOR,
                                    SettingsSubpage.PLAYBACK_CACHE,
                                ),
                                glassShape = glassShape,
                                enabled = detailInteractive,
                                onOpen = { activeSubpage = it },
                            )
                            SettingsSubgroupHeader("搜索与扩展")
                            settingsSection(
                                selectedCategory,
                                "logged-in-sources",
                                if (viewModel.privatePlaybackSources.isNotEmpty()) 12.dp else 0.dp,
                            ) {
                                val onlyLoggedInSearchSources by viewModel.onlyLoggedInSearchSources.collectAsStateWithLifecycle()
                                PlaybackSettingSwitch(
                                    title = "仅显示当前源",
                                    checked = onlyLoggedInSearchSources,
                                    tag = "settings_only_logged_in_search_sources",
                                    palette = palette,
                                    onChange = viewModel::setOnlyLoggedInSearchSources,
                                )
                            }
                            if (viewModel.privatePlaybackSources.isNotEmpty()) {
                                settingsSection(selectedCategory, "private-playback", 0.dp) {
                                    val privatePlaybackEnabled by viewModel.privatePlaybackEnabled.collectAsStateWithLifecycle()
                                    PlaybackSettingSwitch(
                                        title = "神奇的松果之力",
                                        checked = privatePlaybackEnabled,
                                        tag = "settings_private_playback_account",
                                        palette = palette,
                                        onChange = viewModel::setPrivatePlaybackEnabled,
                                        enabled = true,
                                    )
                                }
                            }
                        }
                        SettingsSubpage.PLAYBACK_AUDIO -> {
                            SettingsSubgroupHeader("过渡与混音", first = true)
                            settingsSection(selectedCategory, "audio-fade", 12.dp) {
                                val transitionMode by viewModel.audioTransitionMode.collectAsStateWithLifecycle()
                                val selectedTransition = transitionMode ?: AudioTransitionMode.CROSSFADE
                                PlaybackChoiceSetting(
                                    title = "音乐过渡",
                                    tag = "settings_audio_transition_mode",
                                    value = selectedTransition,
                                    options = AudioTransitionMode.entries,
                                    label = { it.label },
                                    optionId = { it.storedValue },
                                    enabled = transitionMode != null && detailInteractive,
                                    onSelect = viewModel::setAudioTransitionMode,
                                )
                            }
                            val currentTransition by viewModel.audioTransitionMode.collectAsStateWithLifecycle()
                            if ((currentTransition ?: AudioTransitionMode.CROSSFADE) == AudioTransitionMode.CROSSFADE) {
                                settingsSection(selectedCategory, "audio-crossfade-duration", 12.dp) {
                                    val crossfadeSec by viewModel.crossfadeDurationSeconds.collectAsStateWithLifecycle()
                                    PlaybackChoiceSetting(
                                        title = "交叉时长",
                                        tag = "settings_audio_crossfade_duration",
                                        value = crossfadeSec,
                                        options = (MIN_CROSSFADE_DURATION_SECONDS..MAX_CROSSFADE_DURATION_SECONDS).toList(),
                                        label = { "${it} 秒" },
                                        optionId = Int::toString,
                                        enabled = detailInteractive,
                                        onSelect = viewModel::setCrossfadeDurationSeconds,
                                    )
                                }
                            } else if (currentTransition == AudioTransitionMode.SMART) {
                                settingsSection(selectedCategory, "ai-stems", 12.dp) {
                                    StemSettings(palette, detailInteractive)
                                }
                            }
                            SettingsSubgroupHeader("解码与音质")
                            val audiophile by viewModel.audiophileAudioSettings.collectAsStateWithLifecycle()
                            val liveStreamInfo by viewModel.realAudioStreamInfo.collectAsStateWithLifecycle()
                            val usbStatus by viewModel.usbBitPerfectStatus.collectAsStateWithLifecycle()
                            val outputDevice by viewModel.activeAudioOutputDevice.collectAsStateWithLifecycle()
                            val deviceAutoProfile by viewModel.deviceAutoProfileEnabled.collectAsStateWithLifecycle()
                            val savedDeviceProfiles by viewModel.deviceAcousticProfiles.collectAsStateWithLifecycle()
                            settingsSection(selectedCategory, "audio-decoder", 12.dp) {
                                val mode by viewModel.audioDecoderPreference.collectAsStateWithLifecycle()
                                val decoder by viewModel.activeAudioDecoder.collectAsStateWithLifecycle()
                                val playing by viewModel.isPlaying.collectAsStateWithLifecycle()
                                val selectedMode = mode ?: AudioDecoderPreference.SYSTEM
                                val baseStatus = formatAudioDecoderStatus(selectedMode, decoder, playing)
                                val streamDesc = liveStreamInfo?.takeIf { playing && it.hasVerifiedStream }?.let { info ->
                                    listOfNotNull(
                                        info.formatInputSummary(),
                                        info.formatOutputSummary(),
                                        info.formatBluetoothSummary()?.let { "蓝牙 $it" },
                                    ).joinToString(" → ")
                                }
                                val decoderDescription = if (!streamDesc.isNullOrBlank()) {
                                    "$baseStatus\n$streamDesc"
                                } else {
                                    baseStatus
                                }
                                PlaybackChoiceSetting(
                                    title = "音频解码",
                                    tag = "settings_audio_decoder",
                                    value = selectedMode,
                                    options = AudioDecoderPreference.entries,
                                    label = { it.label },
                                    optionId = { it.storedValue },
                                    description = decoderDescription,
                                    enabled = mode != null && detailInteractive,
                                    onSelect = viewModel::setAudioDecoderPreference,
                                )
                            }
                            settingsSection(selectedCategory, "high-precision-float", 12.dp) {
                                PlaybackSettingSwitch(
                                    title = "高精浮点输出（Float32 / 24-bit）",
                                    description = "解锁 24-bit / 32-bit 浮点管线，避免无损音频被截断为 16-bit",
                                    checked = audiophile.highPrecisionFloatOutput,
                                    tag = "settings_high_precision_float",
                                    palette = palette,
                                    enabled = detailInteractive,
                                    onChange = viewModel::setHighPrecisionFloatOutput,
                                )
                            }
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                settingsSection(selectedCategory, "usb-bit-perfect", 12.dp) {
                                    val usbDesc = when {
                                        usbStatus.bitPerfectActive -> {
                                            val name = usbStatus.deviceName ?: "USB DAC"
                                            val spec = listOfNotNull(
                                                usbStatus.negotiatedBitDepth.takeIf { it > 0 }?.let { "${it}bit" },
                                                usbStatus.negotiatedSampleRateHz.takeIf { it > 0 }?.let {
                                                    com.songguomusic.app.player.formatSampleRateKhz(it)
                                                },
                                            ).joinToString(" / ")
                                            if (spec.isNotEmpty()) "已独占直通 $name · $spec" else "已独占直通 $name"
                                        }
                                        usbStatus.usbConnected && !usbStatus.bitPerfectSupported ->
                                            "已连接 ${usbStatus.deviceName ?: "USB 设备"}，当前系统/设备不支持源码独占"
                                        usbStatus.usbConnected ->
                                            "已检测到 ${usbStatus.deviceName ?: "USB DAC"}，开启后绕过系统混音器直通"
                                        else ->
                                            "插入 USB DAC 音频小尾巴后自动请求 Android 14+ Bit-Perfect 独占直通"
                                    }
                                    PlaybackSettingSwitch(
                                        title = "USB DAC 独占直通 (Bit-Perfect)",
                                        description = usbDesc,
                                        checked = audiophile.usbBitPerfectEnabled,
                                        tag = "settings_usb_bit_perfect",
                                        palette = palette,
                                        enabled = detailInteractive,
                                        onChange = viewModel::setUsbBitPerfectEnabled,
                                    )
                                }
                            }
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                settingsSection(selectedCategory, "pure-spatial-bypass", 12.dp) {
                                    PlaybackSettingSwitch(
                                        title = "纯净直通（关闭系统空间染音）",
                                        description = "绕过系统虚拟空间音频与二次声场渲染，还原原生相位",
                                        checked = audiophile.pureSpatialBypassEnabled,
                                        tag = "settings_pure_spatial_bypass",
                                        palette = palette,
                                        enabled = detailInteractive,
                                        onChange = viewModel::setPureSpatialBypassEnabled,
                                    )
                                }
                            }
                            settingsSection(selectedCategory, "loudness-normalization", 12.dp) {
                                PlaybackChoiceSetting(
                                    title = "响度均衡",
                                    tag = "settings_loudness_normalization",
                                    value = audiophile.loudnessNormalization,
                                    options = LoudnessNormalizationMode.entries,
                                    label = { it.label },
                                    optionId = { it.storedValue },
                                    description = audiophile.loudnessNormalization.description,
                                    enabled = detailInteractive,
                                    menuWidthDp = 152.dp,
                                    onSelect = viewModel::setLoudnessNormalizationMode,
                                )
                            }
                            settingsSection(selectedCategory, "device-acoustic-profile", 12.dp) {
                                DeviceAcousticProfileCard(
                                    activeDevice = outputDevice,
                                    autoProfileEnabled = deviceAutoProfile,
                                    savedProfiles = savedDeviceProfiles,
                                    palette = palette,
                                    enabled = detailInteractive,
                                    onToggleAutoProfile = viewModel::setDeviceAutoProfileEnabled,
                                    onApplyProfile = viewModel::applyDeviceAcousticProfile,
                                    onDeleteProfile = viewModel::removeDeviceAcousticProfile,
                                    onRefreshOutputDevice = viewModel::refreshAudioOutputDevice,
                                )
                            }
                            settingsSection(selectedCategory, "parametric-eq", 12.dp) {
                                ParametricEqSettingsCard(
                                    config = audiophile.eqConfig,
                                    palette = palette,
                                    enabled = detailInteractive,
                                    onConfigChange = viewModel::setParametricEqConfig,
                                    activeDeviceName = outputDevice.displayName,
                                )
                            }
                            settingsSection(selectedCategory, "auto-adapt-quality", 12.dp) {
                                val autoAdaptQuality by viewModel.autoAdaptQualityByNetwork.collectAsStateWithLifecycle()
                                PlaybackSettingSwitch(
                                    title = "根据网络自动调节音质",
                                    description = "默认关闭；开启后仅在极弱网络下自动降档保流畅",
                                    checked = autoAdaptQuality,
                                    tag = "settings_auto_adapt_quality_by_network",
                                    palette = palette,
                                    onChange = viewModel::setAutoAdaptQualityByNetwork,
                                )
                            }
                            SettingsSubgroupHeader("歌词语音对齐")
                            settingsSection(selectedCategory, "lyric-alignment-model", 0.dp) {
                                MandarinAlignmentSettings(palette, detailInteractive)
                            }
                        }
                        SettingsSubpage.PLAYBACK_BEHAVIOR -> {
                            SettingsSubgroupHeader("启动与焦点", first = true)
                            settingsSection(selectedCategory, "auto-play-on-launch", 12.dp) {
                                val autoPlayOnLaunch by viewModel.autoPlayOnLaunch.collectAsStateWithLifecycle()
                                PlaybackSettingSwitch(
                                    title = "打开应用自动播放",
                                    description = "启动时自动续播上次歌曲",
                                    checked = autoPlayOnLaunch,
                                    tag = "settings_auto_play_on_launch",
                                    palette = palette,
                                    onChange = viewModel::setAutoPlayOnLaunch,
                                )
                            }
                            settingsSection(selectedCategory, "resume-after-interruption", 12.dp) {
                                PlaybackSettingSwitch(
                                    title = "打断后自动续播",
                                    checked = playbackSettings.resumeAfterInterruption,
                                    tag = "settings_resume_after_interruption",
                                    palette = palette,
                                    onChange = viewModel::setResumeAfterInterruption,
                                )
                            }
                            settingsSection(selectedCategory, "concurrent-playback", 12.dp) {
                                PlaybackSettingSwitch(
                                    title = "允许与其他应用同时播放",
                                    checked = playbackSettings.allowConcurrentPlayback,
                                    tag = "settings_concurrent_playback",
                                    palette = palette,
                                    onChange = viewModel::setAllowConcurrentPlayback,
                                )
                            }
                            settingsSection(selectedCategory, "background-playback", 12.dp) {
                                Box(
                                    Modifier.fillMaxWidth().settingsDetailSurface(glassShape)
                                        .testTag("settings_background_playback")
                                        .clickable(role = Role.Button) {
                                            try {
                                                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.parse("package:${context.packageName}")))
                                            } catch (_: ActivityNotFoundException) {
                                                com.songguomusic.app.ui.components.AppNoticeCenter.post("无法打开系统应用设置", failure = true)
                                            }
                                        }
                                        .padding(horizontal = 18.dp, vertical = 13.dp),
                                ) {
                                    Text("后台运行设置 ›", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                }
                            }
                            SettingsSubgroupHeader("队列与预加载")
                            settingsSection(selectedCategory, "neighbor-prefetch", 12.dp) {
                                val count by viewModel.neighborPrefetchCount.collectAsStateWithLifecycle()
                                PlaybackChoiceSetting(
                                    title = "相邻歌曲预加载", tag = "settings_player_artwork_prefetch", value = count,
                                    options = (0..MAX_NEIGHBOR_PREFETCH_COUNT).toList(), label = ::neighborPrefetchLabel,
                                    optionId = Int::toString, stateLabel = if (count == 0) "关闭" else "前后各 ${neighborPrefetchLabel(count)}",
                                    onSelect = viewModel::setNeighborPrefetchCount,
                                    enabled = detailInteractive,
                                )
                            }
                            settingsSection(selectedCategory, "smart-source-fallback", 12.dp) {
                                val smartFallback by viewModel.smartSourceFallbackEnabled.collectAsStateWithLifecycle()
                                PlaybackSettingSwitch(
                                    title = "灰歌与不可播曲目自动跨源补全",
                                    description = "优先从本地曲库与已登录的其他音源匹配同曲播放，保留原歌单与收藏归属",
                                    checked = smartFallback,
                                    tag = "settings_smart_source_fallback",
                                    palette = palette,
                                    enabled = detailInteractive,
                                    onChange = viewModel::setSmartSourceFallbackEnabled,
                                )
                            }
                            val smartFallbackActive by viewModel.smartSourceFallbackEnabled.collectAsStateWithLifecycle()
                            if (smartFallbackActive) {
                                settingsSection(selectedCategory, "smart-source-fallback-trial", 12.dp) {
                                    val fallbackOnTrial by viewModel.smartSourceFallbackOnTrial.collectAsStateWithLifecycle()
                                    PlaybackSettingSwitch(
                                        title = "30 秒试听片段自动换源播完整版",
                                        description = "检测到 VIP 30 秒试听时自动尝试使用本地或其他已登录音源播放完整曲目",
                                        checked = fallbackOnTrial,
                                        tag = "settings_smart_source_fallback_trial",
                                        palette = palette,
                                        enabled = detailInteractive,
                                        onChange = viewModel::setSmartSourceFallbackOnTrial,
                                    )
                                }
                            }
                            settingsSection(selectedCategory, "auto-skip-unavailable-songs", 0.dp) {
                                val autoSkipUnavailableSongs by viewModel.autoSkipUnavailableSongs.collectAsStateWithLifecycle()
                                PlaybackSettingSwitch(
                                    title = "自动跳过无法播放的歌曲",
                                    checked = autoSkipUnavailableSongs,
                                    tag = "settings_auto_skip_unavailable_songs",
                                    palette = palette,
                                    onChange = viewModel::setAutoSkipUnavailableSongs,
                                )
                            }
                        }
                        SettingsSubpage.PLAYBACK_CACHE -> {
                            SettingsSubgroupHeader("边听边存", first = true)
                            val listenCacheOn by viewModel.listenAndCacheEnabled.collectAsStateWithLifecycle()
                            val wifiOnly by viewModel.audioCacheWifiOnly.collectAsStateWithLifecycle()
                            val cacheLimitMb by viewModel.audioCacheLimitMb.collectAsStateWithLifecycle()
                            val fusionLimitMb by viewModel.fusionCacheLimitMb.collectAsStateWithLifecycle()
                            val usage by viewModel.storageUsageBreakdown.collectAsStateWithLifecycle()
                            settingsSection(selectedCategory, "audio-cache-enabled", 12.dp) {
                                PlaybackSettingSwitch(
                                    title = "边听边存（整曲离线缓存）",
                                    description = "在线播放时自动写入本地缓存，切歌回听或地铁/飞行模式断网时直接离线播放",
                                    checked = listenCacheOn,
                                    tag = "settings_listen_and_cache",
                                    palette = palette,
                                    enabled = detailInteractive,
                                    onChange = viewModel::setListenAndCacheEnabled,
                                )
                            }
                            if (listenCacheOn) {
                                settingsSection(selectedCategory, "audio-cache-wifi-only", 12.dp) {
                                    PlaybackSettingSwitch(
                                        title = "仅 Wi-Fi 下写入音频缓存",
                                        description = "移动网络播放时仍优先读取已有本地缓存，不额外写入新文件",
                                        checked = wifiOnly,
                                        tag = "settings_audio_cache_wifi_only",
                                        palette = palette,
                                        enabled = detailInteractive,
                                        onChange = viewModel::setAudioCacheWifiOnly,
                                    )
                                }
                            }
                            settingsSection(selectedCategory, "audio-cache-limit", 12.dp) {
                                PlaybackChoiceSetting(
                                    title = "离线音频缓存上限",
                                    tag = "settings_audio_cache_limit",
                                    value = cacheLimitMb,
                                    options = AUDIO_CACHE_LIMITS_MB,
                                    label = OfflineAudioCacheIndex::formatAudioCacheLimitLabel,
                                    optionId = Int::toString,
                                    description = "超出上限时按最近最少播放自动清理旧缓存",
                                    enabled = detailInteractive,
                                    onSelect = viewModel::setAudioCacheLimitMb,
                                )
                            }
                            SettingsSubgroupHeader("智能混音缓存")
                            settingsSection(selectedCategory, "fusion-cache-limit", 12.dp) {
                                PlaybackChoiceSetting(
                                    title = "混音缓存上限",
                                    tag = "settings_fusion_cache_limit",
                                    value = fusionLimitMb,
                                    options = FUSION_CACHE_LIMITS_MB,
                                    label = { if (it == 0) "关闭" else "$it MB" },
                                    optionId = Int::toString,
                                    description = "缓存智能混音分轨与过渡结果以便快速复用；超出上限自动清理旧缓存",
                                    enabled = detailInteractive,
                                    menuWidthDp = 136.dp,
                                    onSelect = viewModel::setFusionCacheLimitMb,
                                )
                            }
                            SettingsSubgroupHeader("离线曲库与存储管理")
                            settingsSection(selectedCategory, "audio-cache-storage", 0.dp) {
                                OfflineCacheStorageCard(
                                    usage = usage,
                                    fusionCacheLimitMb = fusionLimitMb,
                                    palette = palette,
                                    enabled = detailInteractive,
                                    onRefreshUsage = viewModel::refreshStorageUsage,
                                    onOpenOfflineCache = onOpenOfflineCache,
                                    onClearAudioCache = viewModel::clearOfflineAudioCache,
                                    onClearFusionCache = viewModel::clearFusionCache,
                                    onClearArtworkCache = viewModel::clearArtworkDiskCache,
                                    onClearLyricsMetadataCache = viewModel::clearLyricsAndMetadataDiskCache,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
                SettingsCategory.SYSTEM_LIVE -> {
                    when (pageSub) {
                        null -> {
                            SettingsSubpageGroupCard(
                                subpages = listOf(
                                    SettingsSubpage.SYSTEM_DESKTOP_WIDGETS,
                                    SettingsSubpage.SYSTEM_FLUID_CLOUD,
                                ),
                                glassShape = glassShape,
                                enabled = detailInteractive,
                                onOpen = { activeSubpage = it },
                            )
                        }
                        SettingsSubpage.SYSTEM_DESKTOP_WIDGETS -> {
                            settingsSection(selectedCategory, "desktop-widgets", 0.dp) {
                                DesktopWidgetsSettingsCard(
                                    palette = palette,
                                    refreshActive = pageActive,
                                    onOpenWidgetStudio = onOpenWidgetStudio,
                                )
                            }
                        }
                        SettingsSubpage.SYSTEM_FLUID_CLOUD -> {
                            SettingsSubgroupHeader("桌面歌词", first = true)
                            settingsSection(selectedCategory, "desktop-lyrics", 14.dp) {
                                val desktopConfig by viewModel.desktopLyricsConfig.collectAsStateWithLifecycle()
                                DesktopLyricsHierarchyCard(
                                    config = desktopConfig,
                                    palette = palette,
                                    previewActive = pageActive,
                                    onPreviewActiveChanged = viewModel::setDesktopLyricsPreviewActive,
                                    onToggleEnabled = viewModel::setDesktopLyricsEnabled,
                                    onToggleLocked = viewModel::setDesktopLyricsLocked,
                                    onToggleTranslation = viewModel::setDesktopLyricsShowTranslation,
                                    onFontSizeChange = viewModel::setDesktopLyricsFontSizeSp,
                                    onColorPresetChange = viewModel::setDesktopLyricsColorPreset,
                                    onPermissionRechecked = viewModel::onDesktopLyricsPermissionRechecked,
                                )
                            }
                            SettingsSubgroupHeader("系统歌词")
                            settingsSection(selectedCategory, "system-live-lyrics", 14.dp) {
                                val channels by viewModel.systemLiveLyricsChannels.collectAsStateWithLifecycle()
                                SystemLiveLyricsHierarchyCard(
                                    config = channels,
                                    palette = palette,
                                    onToggleMaster = viewModel::setSystemLiveLyricsEnabled,
                                    onToggleColorOs = viewModel::setLiveLyricsColorOsEnabled,
                                    onToggleStandard = viewModel::setLiveLyricsStandardEnabled,
                                    onToggleVivo = viewModel::setLiveLyricsVivoEnabled,
                                    onToggleFlyme = viewModel::setLiveLyricsFlymeEnabled,
                                    onToggleCarWith = viewModel::setLiveLyricsCarWithEnabled,
                                    onToggleSuperLyric = viewModel::setSuperLyricEnabled,
                                )
                            }
                            SettingsSubgroupHeader("实况胶囊")
                            settingsSection(selectedCategory, "fluid-live-updates", 0.dp) {
                                val channels by viewModel.systemLiveLyricsChannels.collectAsStateWithLifecycle()
                                val features by viewModel.fluidLiveUpdatesFeatures.collectAsStateWithLifecycle()
                                LaunchedEffect(Unit) { viewModel.ensureFluidModelObservers() }
                                FluidLiveUpdatesHierarchyCard(
                                    config = features,
                                    liveLyricsMasterEnabled = channels.masterEnabled,
                                    palette = palette,
                                    onToggleMaster = viewModel::setFluidLiveUpdatesEnabled,
                                    onToggleSleepTimer = viewModel::setFluidLiveUpdateSleepTimerEnabled,
                                    onToggleModelDownload = viewModel::setFluidLiveUpdateModelDownloadEnabled,
                                    onToggleUpdateDownload = viewModel::setFluidLiveUpdateUpdateDownloadEnabled,
                                    onToggleExperimentalLyric = viewModel::setExperimentalLiveLyricCapsuleEnabled,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
                SettingsCategory.LISTENING -> {
                    SettingsSubgroupHeader("记录规则", first = true)
                    settingsSection(selectedCategory, "listening-record", 12.dp) {
                        listeningRecordContent()
                    }
                    settingsSection(selectedCategory, "archive-short-previews", 12.dp) {
                        val archiveIncludeShortPreviews by viewModel.archiveIncludeShortPreviews.collectAsStateWithLifecycle()
                        PlaybackSettingSwitch(
                            title = "藏馆计入短试听",
                            description = "不足 45 秒",
                            checked = archiveIncludeShortPreviews,
                            tag = "settings_archive_include_short_previews",
                            palette = palette,
                            onChange = viewModel::setArchiveIncludeShortPreviews,
                        )
                    }
                    SettingsSubgroupHeader("统计音源")
                    settingsSection(selectedCategory, "listening-calendar-sources", 0.dp) {
                        val sources by viewModel.listeningCalendarSources.collectAsStateWithLifecycle(initialValue = null)
                        ListeningCalendarSourceSection(sources, palette, viewModel::setListeningCalendarSourceIncluded)
                    }
                }
                SettingsCategory.BACKUP -> {
                    settingsSection(selectedCategory, "data-backup", 0.dp) {
                        dataBackupContent()
                    }
                }
                SettingsCategory.UPDATES -> {
                    when (pageSub) {
                        null -> {
                            settingsSection(selectedCategory, "version-update", 12.dp) {
                                val updateState by updateViewModel.state.collectAsStateWithLifecycle()
                                UpdateVersionCheckCard(
                                    updateState = updateState,
                                    glassShape = glassShape,
                                    interactive = rootCardInteractive,
                                    buttonContainerColor = updateButtonContainerColor,
                                    buttonBorderColor = updateButtonBorderColor,
                                    onRefreshCheck = { updateViewModel.check(manual = true, showDialog = false) },
                                    onDownload = updateViewModel::download,
                                    onCancelDownload = updateViewModel::cancelDownload,
                                    onInstall = updateViewModel::install,
                                    onPermissionNeeded = updateViewModel::installationPermissionNeeded,
                                    onSettingsUnavailable = updateViewModel::installationSettingsUnavailable,
                                    onOpenNotes = updateViewModel::openNotesDialog,
                                    glassColor = activeGlassColor.value,
                                )
                            }
                            settingsSection(selectedCategory, "backup-downloads", 12.dp) {
                                // Keep the quieter card in the same artwork-derived color family as the primary card.
                                backupDownloadsContent()
                            }
                            SettingsSubpageGroupCard(
                                subpages = listOf(SettingsSubpage.UPDATES_STATEMENT),
                                glassShape = glassShape,
                                enabled = detailInteractive,
                                onOpen = { activeSubpage = it },
                            )
                        }
                        SettingsSubpage.UPDATES_STATEMENT -> {
                            settingsSection(selectedCategory, "app-statement", 0.dp) {
                                AppStatementSettingsContent(
                                    glassShape = glassShape,
                                    onResetOnboarding = viewModel::resetOnboardingGuides,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
                SettingsCategory.PLUGINS -> Unit
            }
        }
            }
        }
        }
        }
        }
            })
            }
        }
        if (topLevelPage) {
            SettingsTopLevelFrame(expansion, effectiveSubpage, pluginOwnsBack, subpageBackPreview, pageActive, topLevelPageScroll, contentBottomPadding,
                collapsedBottomPadding, browseBottomPadding, navigateSettingsBack, onDismiss, windowOverlay, settingsContent)
        } else {
            LiquidGlassDialogFrame(
                title = effectiveSubpage?.title ?: category?.title ?: "设置", song = null, glassColor = playbackGlassColor,
                onDismiss = onDismiss,
                dismissEnabled = true,
                inputHandoff = inputHandoff,
                entryHandoff = entryHandoff,
                exitTransferTarget = exitTransferTarget,
                reopenInputAllowed = reopenInputAllowed,
                buttonGlassExpansion = true,
                overlayHost = settingsOverlayHost,
                inlineInHostWindow = true,
                overlayTag = "settings_same_window_overlay",
                motionSourceKey = SettingsCardSourceKey,
                dimBackdrop = false,
                onNavigateBack = navigateSettingsBack,
                childOwnsNextBack = { expansion.ownsBack || effectiveSubpage != null },
                inPlaceBackGesture = if (innerOwnsBack) null else GlassInPlaceBackGesture(
                    expansion::beginBackPreview, expansion::previewBack, expansion::cancelBackPreview,
                    onCommitted = expansion::commitBackPreview),
                headerContent = { close, enabled ->
                    SettingsNavigationHeader(
                        category = category,
                        progress = { expansion.headingProgress },
                        onDismiss = close,
                        enabled = enabled,
                        subpage = effectiveSubpage,
                    )
                },
                windowOverlay = windowOverlay,
            ) { settingsContent() }
        }
    }
}

@Composable
private fun SettingsTopLevelFrame(
    expansion: SettingsCategoryExpansionState,
    subpage: SettingsSubpage?,
    pluginOwnsBack: Boolean,
    subpageBackPreview: Animatable<Float, AnimationVector1D>,
    pageActive: Boolean,
    pageScroll: ScrollState,
    contentBottomPadding: Dp,
    collapsedBottomPadding: Dp?,
    browseBottomPadding: (() -> Dp)?,
    onNavigateBack: () -> Unit,
    onDismiss: () -> Unit,
    windowOverlay: @Composable BoxScope.() -> Unit,
    content: @Composable () -> Unit,
) {
    val motion = LocalSongMotion.current
    val currentMotion by rememberUpdatedState(motion)
    val innerOwnsBack = pluginOwnsBack || subpage != null
    BackHandler(enabled = pageActive && !expansion.ownsBack, onBack = onDismiss)
    BackHandler(enabled = pageActive && expansion.ownsBack && pluginOwnsBack, onBack = onNavigateBack)
    PredictiveBackHandler(enabled = pageActive && expansion.ownsBack && !pluginOwnsBack && subpage != null) { events ->
        try {
            events.collect { event ->
                val p = if (currentMotion.spatialMotionEnabled) event.progress.coerceIn(0f, 1f) else 0f
                subpageBackPreview.snapTo(p)
            }
            onNavigateBack()
        } catch (_: CancellationException) {
            subpageBackPreview.animateTo(0f, currentMotion.settle())
        }
    }
    PredictiveBackHandler(enabled = pageActive && expansion.ownsBack && !innerOwnsBack) { events ->
        expansion.beginBackPreview()
        try {
            events.collect { expansion.previewBack(it.progress) }
            expansion.commitBackPreview()
        } catch (_: CancellationException) {
            expansion.cancelBackPreview()
        }
    }
    val rootBodyActivity = com.songguomusic.app.ui.components.LocalRootBodyActivityTracker.current
    DisposableEffect(rootBodyActivity, pageScroll) {
        val unregister = rootBodyActivity?.registerBusySource {
            pageScroll.isScrollInProgress || expansion.progress > 0.001f
        }
        onDispose { unregister?.invoke() }
    }
    CompositionLocalProvider(LocalRootCardSlotBridge provides null, LocalGlassPanelMotion provides null,
        LocalGlassDarkInk provides true, LocalPlaybackGlassOptics provides false) {
        GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
            val cardShape = rememberDemoGlassShape(26f, .8125f)
            val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val fallbackBottomSpace = collapsedBottomPadding?.let { navBarBottom + it } ?: contentBottomPadding
            Box(Modifier.fillMaxSize().testTag("settings_page")) {
                Column(
                    Modifier.fillMaxSize()
                        .verticalScroll(pageScroll)
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp),
                ) {
                    SettingsNavigationHeader(
                        category = expansion.category,
                        progress = { expansion.headingProgress },
                        onDismiss = {},
                        enabled = pageActive,
                        showDismiss = false,
                        pageHeader = true,
                        subpage = subpage,
                    )
                    Box(Modifier.fillMaxWidth().testTag("settings_liquid_card")) {
                        val cardBackdropLayer = rememberGraphicsLayer()
                        val cardBackdrop = remember(cardBackdropLayer) {
                            CoverBackdrop(cardBackdropLayer, allowHalfFilterSampling = true)
                        }
                        var lastBackdropCategory by remember { mutableStateOf<SettingsCategory?>(null) }
                        SideEffect {
                            if (expansion.category != null) lastBackdropCategory = expansion.category
                        }
                        val backdropCategory = expansion.category
                            ?: lastBackdropCategory?.takeIf { expansion.progress > 0.001f }
                        val captureCardSurface = backdropCategory in setOf(
                            SettingsCategory.UPDATES,
                            SettingsCategory.BACKUP,
                            SettingsCategory.APPEARANCE,
                            SettingsCategory.PLAYBACK,
                            SettingsCategory.SYSTEM_LIVE,
                            SettingsCategory.LISTENING,
                            SettingsCategory.PLUGINS,
                        )
                        SettingsReferenceGlassBackground(
                            cardShape,
                            Modifier.matchParentSize()
                                .settingsCategoryGlassRebound(expansion)
                                .captureGlassBackdrop(
                                    backdrop = cardBackdrop,
                                    skipCapture = { !captureCardSurface },
                                ),
                            preferOpticalOutline = true,
                        )
                        CompositionLocalProvider(
                            LocalSettingsCardBackdrop provides cardBackdrop.takeIf { captureCardSurface },
                        ) {
                            Box(Modifier.fillMaxWidth().clip(cardShape)) { content() }
                        }
                    }
                    Spacer(
                        Modifier.fillMaxWidth().layout { measurable, constraints ->
                            val heightPx = (browseBottomPadding?.let { navBarBottom + it() } ?: fallbackBottomSpace)
                                .roundToPx()
                                .coerceAtLeast(0)
                            val placeable = measurable.measure(constraints.copy(minHeight = heightPx, maxHeight = heightPx))
                            layout(placeable.width, heightPx) { placeable.place(0, 0) }
                        },
                    )
                }
                windowOverlay()
            }
        }
    }
}

@Composable
private fun SettingsScrollAtTop(
    scroll: androidx.compose.foundation.ScrollState,
    enabled: Boolean,
    onChanged: (Boolean) -> Unit,
) {
    val currentOnChanged by rememberUpdatedState(onChanged)
    LaunchedEffect(scroll, enabled) {
        if (enabled) snapshotFlow { scroll.value == 0 }.collect { currentOnChanged(it) }
    }
}

/** First access is synchronous; later returns retain launchers until this settings owner is disposed. */
@Composable
private fun rememberSettingsCategoryVisited(selected: Boolean): Boolean {
    var visited by rememberSaveable { mutableStateOf(false) }
    SideEffect { if (selected && !visited) visited = true }
    return selected || visited
}

@Composable
private fun SettingsSubpageGroupCard(
    subpages: List<SettingsSubpage>,
    glassShape: RoundedCornerShape,
    enabled: Boolean,
    onOpen: (SettingsSubpage) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .settingsDetailSurface(glassShape),
    ) {
        subpages.forEachIndexed { index, subpage ->
            if (index > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 18.dp),
                    thickness = 0.6.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                )
            }
            SettingsSubpageEntryRow(
                subpage = subpage,
                enabled = enabled,
                onClick = { onOpen(subpage) },
            )
        }
    }
}

@Composable
private fun SettingsSubgroupHeader(title: String, first: Boolean = false) {
    Column(
        Modifier.fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = if (first) 6.dp else 14.dp, bottom = 4.dp),
    ) {
        if (!first) {
            Box(
                Modifier.fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .height(0.6.dp)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
            )
        }
        Text(
            text = title,
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.76f),
        )
    }
}

/** Group rows by breathing room within the shared surface. */
@Composable
private fun ColumnScope.settingsSection(category: SettingsCategory, key: String, gapAfter: Dp, content: @Composable () -> Unit) {
    if (key !in category.sectionKeys) return
    content()
    if (gapAfter > 0.dp) Spacer(Modifier.height(if (LocalSettingsDetailStyle.current) minOf(gapAfter, 6.dp) else gapAfter))
}

@Composable
private fun <T> PlaybackChoiceSetting(
    title: String, tag: String, value: T, options: List<T>, label: (T) -> String, optionId: (T) -> String,
    enabled: Boolean, onSelect: (T) -> Unit, stateLabel: String = label(value), description: String? = null,
    menuWidthDp: Dp = 120.dp,
) {
    var expanded by remember { mutableStateOf(false) }
    val sourceKey = remember(tag) { "$tag:${java.util.UUID.randomUUID()}" }
    val visual = rememberSurfaceVisual(recordOnDemand = true)
    val choice = label(value)
    val ink = MaterialTheme.colorScheme.onSurface
    val valueStyle = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
    val menuWidth = menuWidthDp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    SideEffect { visual.foreground = visual }
    LaunchedEffect(enabled) { if (!enabled) expanded = false }

    Box(Modifier.fillMaxWidth().settingsDetailSurface(RoundedCornerShape(22.dp))) {
        Row(
            Modifier.fillMaxWidth().armSurfaceVisualOnTouch(visual).testTag(tag)
                .semantics { stateDescription = stateLabel }
                .clickable(enabled = enabled, role = Role.Button) { expanded = true }
                .heightIn(min = 52.dp)
                .padding(start = 18.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                if (description != null) Text(description, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(10.dp))
            Text(choice, Modifier.testTag("${tag}_value"),
                style = valueStyle, color = ink, maxLines = 1, softWrap = false)
            Box(Modifier.size(36.dp).surfaceControlSource(visual, listOf(sourceKey), 18.dp, embeddedIcon = true),
                contentAlignment = Alignment.Center) {
                SettingsChoiceChevrons(visual, ink.copy(alpha = .64f))
            }
        }
        LiquidGlassDropdownMenu(
            expanded = enabled && expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.width(menuWidth).testTag("${tag}_menu")
                .semantics { testTagsAsResourceId = true },
            returnTargetKey = sourceKey,
            ownerInline = true,
            songRowFluidMorph = true,
            paneTitle = title,
            alignToAnchorEnd = true,
            anchorToReturnTarget = true,
            anchorOpensDown = true,
            verticalContentPadding = SettingsChoiceMenuVerticalPadding,
        ) {
            val requestExit = LocalGlassMenuExit.current
            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp).selectableGroup()) {
                for (option in options) {
                    val selected = value == option
                    Row(
                        Modifier.fillMaxWidth().height(SettingsChoiceHeight).clip(RoundedCornerShape(11.dp))
                            .testTag("${tag}_option_${optionId(option)}")
                            .selectable(selected = selected, role = Role.RadioButton, onClick = {
                                val select = {
                                    onSelect(option)
                                    expanded = false
                                }
                                if (requestExit == null) select() else requestExit(select)
                            })
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label(option), Modifier.weight(1f),
                            style = valueStyle, color = ink, maxLines = 1, softWrap = false)
                        Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                            if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = ink)
                        }
                    }
                }
            }
        }
    }
}

private fun neighborPrefetchLabel(count: Int): String = if (count == 0) "关闭" else "$count 首"

@Composable
private fun ListeningCalendarSourceSection(
    settings: ListeningCalendarSourceSettings?,
    palette: ListeningCardPalette,
    onChange: (String, Boolean) -> Unit,
) {
    if (settings == null) return
    settings.names.forEach { (source, name) ->
        key(source) {
            PlaybackSettingSwitch(
                title = name,
                checked = source !in settings.excludedSources,
                tag = "settings_listening_calendar_source_${source.replace(':', '_')}",
                palette = palette,
                onChange = { included -> onChange(source, included) },
            )
        }
    }
}

/** Shares the visual preference with the immersive sheet, never the audio stem switch. */
@Composable
internal fun StageSettingSwitch(
    value: EmilyVisualSettings?, palette: ListeningCardPalette, enabled: Boolean,
    onChange: (EmilyVisualSettings) -> Unit,
    visuallyEnabled: Boolean = true,
) {
    PlaybackSettingSwitch(
        title = "AI 舞台", checked = value?.stageEnabled == true, tag = "settings_ai_stage",
        description = when (value?.stageMode) {
            "parts" -> "沉浸画面跟随声部"
            "sections" -> "沉浸画面跟随歌曲段落"
            "arrange" -> "沉浸画面跟随声部和段落"
            else -> "可在沉浸页选择跟随方式"
        },
        enabled = enabled && value != null,
        visuallyEnabled = visuallyEnabled,
        palette = palette,
        onChange = { enabledNow -> value?.let { onChange(it.withStageEnabled(enabledNow)) } },
    )
}

@Composable
internal fun PlaybackSettingSwitch(
    title: String,
    description: String? = null,
    checked: Boolean,
    tag: String,
    palette: ListeningCardPalette,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    visuallyEnabled: Boolean = enabled,
) {
    val shape = RoundedCornerShape(22.dp)
    val interaction = remember { MutableInteractionSource() }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val toggleWithFeedback: (Boolean) -> Unit = { next ->
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        onChange(next)
    }
    Row(
        Modifier.fillMaxWidth().settingsDetailSurface(shape)
            .testTag(tag).toggleable(value = checked, interactionSource = interaction,
                indication = null, enabled = enabled, role = Role.Switch, onValueChange = toggleWithFeedback)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (!description.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(description, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            visuallyEnabled = visuallyEnabled,
            onCheckedChange = null,
            interactionSource = interaction,
            settingsStyle = true,
            onDragToggle = toggleWithFeedback,
        )
    }
}
