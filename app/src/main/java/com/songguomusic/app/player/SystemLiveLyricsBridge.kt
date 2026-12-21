package com.songguomusic.app.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.Display
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.FluidLiveUpdatesFeatureConfig
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.SystemLiveLyricsChannelsConfig
import com.songguomusic.app.data.remote.CrossSourceLyricsEnricher
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.widget.SongWidgetUpdater
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Snapshot published onto Media3 `MediaMetadata.extras` by [SystemFavoritePlayer] so
 * ColorOS 流体云、HyperOS、vivo 原子随身听、CarWith、蓝牙及 Flyme 状态栏均能读取实时歌词与控制能力。
 */
internal data class SystemLiveMetadataState(
    val songKey: String? = null,
    val lyricInfoJson: String? = null,
    val wholeLrc: String? = null,
    val carWholeLrc: String? = null,
    val currentLine: String? = null,
    val includeCarLine: Boolean = false,
    val hasAnyTranslation: Boolean = false,
    val translationEnabled: Boolean = true,
    val vivoDevice: Boolean = false,
    val vivoLoopMode: Long = 1L,
    val titleResetPulse: Boolean = false,
    val revision: Long = 0L,
) {
    companion object {
        val Empty = SystemLiveMetadataState()
    }
}

internal data class SystemLiveLyricEmitPolicy(
    val emitColorOsPayload: Boolean,
    val emitAnyLyricInfo: Boolean,
    val emitFrameworkLyrics: Boolean,
    val emitCarWholeLrc: Boolean,
)

/**
 * Resolves exact MediaMetadata lyric emission lanes without leaking `android.media.metadata.LYRICS`
 * via the CarWith toggle when native ColorOS media-card lyrics are turned off.
 */
internal fun resolveSystemLiveLyricEmitPolicy(
    isColorOs: Boolean,
    channels: SystemLiveLyricsChannelsConfig,
    carConnected: Boolean,
): SystemLiveLyricEmitPolicy {
    // Keep ColorOS path 100% intact; gate ColorOS-only JSON fields strictly to ColorOS devices
    // so non-ColorOS ROMs never duplicate translation payloads or ignore their own toggle.
    val emitColorOsPayload = isColorOs && channels.masterEnabled && channels.colorOs
    val emitAnyLyricInfo = channels.masterEnabled &&
        (if (isColorOs) channels.colorOs else channels.standard)
    val emitFrameworkLyrics = channels.masterEnabled &&
        (if (isColorOs) channels.colorOs else channels.standard)
    val emitCarWholeLrc = channels.masterEnabled && channels.carWith && carConnected
    return SystemLiveLyricEmitPolicy(
        emitColorOsPayload = emitColorOsPayload,
        emitAnyLyricInfo = emitAnyLyricInfo,
        emitFrameworkLyrics = emitFrameworkLyrics,
        emitCarWholeLrc = emitCarWholeLrc,
    )
}

internal enum class SystemLyricChannelKind {
    COLOROS,
    STANDARD,
    VIVO,
    FLYME,
    CARWITH,
    SUPER_LYRIC,
}

internal object SystemIslandCapabilities {
    private val colorOsManufacturers = setOf("oppo", "oneplus", "realme")
    private val vivoManufacturers = setOf("vivo", "iqoo")
    private val xiaomiManufacturers = setOf("xiaomi", "redmi", "poco")
    private val meizuManufacturers = setOf("meizu")
    private val honorManufacturers = setOf("honor")
    private val huaweiManufacturers = setOf("huawei")
    private val samsungManufacturers = setOf("samsung")

    fun isColorOsDevice(): Boolean {
        val mfr = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        if (mfr in colorOsManufacturers || brand in colorOsManufacturers) return true
        return readSystemProperty("ro.build.version.oplusrom").isNotBlank() ||
            readSystemProperty("ro.build.version.opporom").isNotBlank()
    }

    fun isVivoDevice(): Boolean {
        val mfr = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        return mfr in vivoManufacturers || brand in vivoManufacturers
    }

    fun isXiaomiDevice(): Boolean {
        val mfr = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        if (mfr in xiaomiManufacturers || brand in xiaomiManufacturers) return true
        return readSystemProperty("ro.mi.os.version.name").isNotBlank() ||
            readSystemProperty("ro.miui.ui.version.name").isNotBlank()
    }

    fun isMeizuDevice(): Boolean {
        val mfr = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        if (mfr in meizuManufacturers || brand in meizuManufacturers) return true
        return Build.DISPLAY.orEmpty().contains("flyme", ignoreCase = true)
    }

    fun isHonorDevice(): Boolean {
        val mfr = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        if (mfr in honorManufacturers || brand in honorManufacturers) return true
        return readSystemProperty("ro.build.version.magic").isNotBlank()
    }

    fun isHuaweiDevice(): Boolean {
        if (isHonorDevice()) return false
        val mfr = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        if (mfr in huaweiManufacturers || brand in huaweiManufacturers) return true
        return readSystemProperty("hw_sc.build.platform.version").isNotBlank() ||
            readSystemProperty("ro.build.version.emui").isNotBlank()
    }

    fun isSamsungDevice(): Boolean {
        val mfr = Build.MANUFACTURER.orEmpty().lowercase()
        val brand = Build.BRAND.orEmpty().lowercase()
        return mfr in samsungManufacturers || brand in samsungManufacturers
    }

    fun detectedPrimaryChannel(): SystemLyricChannelKind = when {
        isColorOsDevice() -> SystemLyricChannelKind.COLOROS
        isVivoDevice() -> SystemLyricChannelKind.VIVO
        isMeizuDevice() -> SystemLyricChannelKind.FLYME
        else -> SystemLyricChannelKind.STANDARD
    }

    fun standardChannelDisplayTitle(): String = when {
        isColorOsDevice() || isXiaomiDevice() -> "HyperOS 与通用歌词"
        isHonorDevice() -> "MagicOS 与通用歌词"
        isHuaweiDevice() -> "HarmonyOS 与通用歌词"
        isSamsungDevice() -> "One UI 与通用歌词"
        else -> "通用系统媒体歌词"
    }

    fun detectedRomDisplayLabel(): String {
        if (isColorOsDevice()) {
            val raw = readSystemProperty("ro.build.version.oplusrom")
                .ifBlank { readSystemProperty("ro.build.version.opporom") }
            val major = Regex("""\d+""").find(raw)?.value
            return if (major != null) "ColorOS $major" else "ColorOS"
        }
        if (isXiaomiDevice()) {
            val hyper = readSystemProperty("ro.mi.os.version.name")
            if (hyper.isNotBlank()) return "HyperOS ${Regex("""\d+""").find(hyper)?.value.orEmpty()}".trim()
            return "HyperOS / MIUI"
        }
        if (isVivoDevice()) {
            val origin = readSystemProperty("ro.vivo.os.build.display.id")
            return if (origin.contains("OriginOS", ignoreCase = true)) {
                "OriginOS ${Regex("""\d+""").find(origin)?.value.orEmpty()}".trim()
            } else {
                "OriginOS / vivo"
            }
        }
        if (isMeizuDevice()) return "Flyme"
        if (isHonorDevice()) {
            val magic = readSystemProperty("ro.build.version.magic")
            val major = Regex("""\d+""").find(magic)?.value
            return if (major != null) "MagicOS $major" else "MagicOS"
        }
        if (isHuaweiDevice()) {
            val harmony = readSystemProperty("hw_sc.build.platform.version")
            val major = Regex("""\d+""").find(harmony)?.value
            return when {
                major != null -> "HarmonyOS $major"
                readSystemProperty("ro.build.version.emui").isNotBlank() -> "EMUI / HarmonyOS"
                else -> "HarmonyOS"
            }
        }
        if (isSamsungDevice()) {
            val oneUiRaw = readSystemProperty("ro.build.version.oneui").toIntOrNull()
            return if (oneUiRaw != null && oneUiRaw >= 10000) {
                "One UI ${oneUiRaw / 10000}"
            } else {
                "One UI"
            }
        }
        return "Android ${Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT}"
    }

    fun hasProjectedCarDisplay(context: Context): Boolean = runCatching {
        val dm = context.getSystemService(DisplayManager::class.java)
        dm?.displays?.any { it.displayId != Display.DEFAULT_DISPLAY } == true
    }.getOrDefault(false)

    private fun readSystemProperty(key: String): String = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        clazz.getMethod("get", String::class.java, String::class.java).invoke(null, key, "") as? String
    }.getOrNull().orEmpty()
}

internal fun playModeToVivoLoopMode(mode: PlayMode): Long = when (mode) {
    PlayMode.LIST_LOOP -> 1L
    PlayMode.REPEAT_ONE -> 2L
    PlayMode.SHUFFLE -> 3L
}

internal fun vivoLoopModeToPlayMode(loopMode: Int): PlayMode = when (loopMode) {
    2 -> PlayMode.REPEAT_ONE
    3 -> PlayMode.SHUFFLE
    else -> PlayMode.LIST_LOOP
}

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
@Singleton
class SystemLiveLyricsBridge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val lyricsRepository: LyricsRepository,
    private val crossSourceLyricsEnricher: CrossSourceLyricsEnricher,
    private val settingsRepository: SettingsRepository,
    private val fluidLiveUpdates: FluidLiveUpdateCoordinator,
    private val widgetUpdater: SongWidgetUpdater,
    private val desktopLyricsOverlay: DesktopLyricsOverlayManager,
) {
    companion object {
        private const val TAG = "SystemLiveLyrics"
    }

    private val revisionCounter = AtomicLong(0L)
    private val isColorOs = SystemIslandCapabilities.isColorOsDevice()
    private val isVivo = SystemIslandCapabilities.isVivoDevice()

    private val _state = MutableStateFlow(SystemLiveMetadataState(vivoDevice = isVivo))
    internal val state: StateFlow<SystemLiveMetadataState> = _state.asStateFlow()
    private val enhancedLyrics = MutableStateFlow<Pair<String, LyricDocument>?>(null)

    /** Publishes an enriched or acoustically refined authentic word-timed document for live OEM sync. */
    internal fun publishEnhancedLyrics(songKey: String, document: LyricDocument) {
        desktopLyricsOverlay.publishEnhancedDocument(songKey, document)
        if (document.lines.none { it.hasAuthenticWordTiming() }) return
        val current = enhancedLyrics.value
        if (current != null && current.first == songKey && current.second == document) return
        enhancedLyrics.value = songKey to document
    }

    @Volatile private var activeDocument: LyricDocument? = null
    @Volatile private var activeSong: Song? = null
    @Volatile private var activeSongKey: String? = null
    @Volatile private var lastColorOsLyricSongKey: String? = null
    @Volatile private var activeOffsetMs: Long = 0L
    @Volatile private var activeTranslationEnabled: Boolean = true
    @Volatile private var activeChannels: SystemLiveLyricsChannelsConfig = SystemLiveLyricsChannelsConfig()
    @Volatile private var activeFluidFeatures: FluidLiveUpdatesFeatureConfig = FluidLiveUpdatesFeatureConfig()

    private var lineTickerJob: Job? = null
    private var attachedPlayer: Player? = null
    private var attachedScope: CoroutineScope? = null
    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            rescheduleLineTicker()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            rescheduleLineTicker()
        }

        override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
            rescheduleLineTicker()
        }
    }

    internal fun attach(
        scope: CoroutineScope,
        playerController: PlayerController,
        onStateChanged: (SystemLiveMetadataState) -> Unit,
    ) {
        attachedScope = scope
        lastStateCallback = onStateChanged
        bindPlayer(playerController.activePlayerOrNull())
        scope.launch {
            val trackOffsetFlow = playerController.currentSong
                .map { it?.stableKey.orEmpty() }
                .distinctUntilChanged()
                .flatMapLatest { key ->
                    if (key.isBlank()) flowOf(0L) else settingsRepository.trackLyricOffset(key)
                }
            val trackSegmentsFlow = playerController.currentSong
                .map { it?.stableKey.orEmpty() }
                .distinctUntilChanged()
                .flatMapLatest { key ->
                    if (key.isBlank()) flowOf(emptyList()) else settingsRepository.trackLyricSegments(key)
                }
            val baseConfigFlow = combine(
                settingsRepository.systemLiveLyricsChannelsConfig,
                settingsRepository.showLyricsTranslation,
                settingsRepository.lyricsOffsetMs,
                trackOffsetFlow,
                playerController.playMode,
            ) { channels, showTrans, globalOffset, trackOffset, playMode ->
                LiveLyricsConfig(
                    channels = channels,
                    fluidFeatures = FluidLiveUpdatesFeatureConfig(),
                    showTranslation = showTrans,
                    offsetMs = globalOffset + trackOffset,
                    playMode = playMode,
                )
            }
            val lyricConfigFlow = combine(
                baseConfigFlow,
                settingsRepository.fluidLiveUpdatesFeatureConfig,
                trackSegmentsFlow,
            ) { base, fluidFeatures, segments ->
                base.copy(fluidFeatures = fluidFeatures, segments = segments)
            }.distinctUntilChanged()

            val enhancedForSongFlow = combine(
                playerController.currentSong.map { it?.stableKey },
                enhancedLyrics,
            ) { key, enhanced ->
                if (key != null && enhanced?.first == key) enhanced.second else null
            }.distinctUntilChanged()

            combine(
                playerController.currentSong.distinctUntilChanged { a, b ->
                    a?.stableKey == b?.stableKey && a?.title == b?.title && a?.artist == b?.artist
                },
                lyricConfigFlow,
                crossSourceLyricsEnricher.overrideRevision,
                enhancedForSongFlow,
            ) { song, config, _, enhancedDoc -> Triple(song, config, enhancedDoc) }
                .collectLatest { (song, config, enhancedDoc) ->
                    try {
                    val channels = config.channels
                    val fluidFeatures = config.fluidFeatures
                    activeChannels = channels
                    activeFluidFeatures = fluidFeatures
                    activeTranslationEnabled = config.showTranslation
                    activeOffsetMs = config.offsetMs
                    activeSong = song

                    val flymeAllowed = channels.masterEnabled && channels.flyme
                    val vivoAllowed = isVivo && channels.masterEnabled && channels.vivo
                    val carAllowed = channels.masterEnabled && channels.carWith
                    val superLyricAllowed = channels.masterEnabled && channels.superLyric
                    // Independent from system media card lyric toggle so both lyric cards can be toggled individually.
                    val expCapsuleAllowed = fluidFeatures.masterEnabled &&
                        fluidFeatures.experimentalLyric &&
                        FluidLiveUpdatePublisher.isPlatformSupported()
                    val widgetLyricsActive = widgetUpdater.hasAnyPlaybackWidget()

                    FlymeLyricBridge.setEnabled(context, flymeAllowed)

                    if (song == null || (!channels.masterEnabled && !expCapsuleAllowed && !widgetLyricsActive)) {
                        activeDocument = null
                        val songKeyOrNull = song?.stableKey
                        val needMidSongColorOsFlush = isColorOs && songKeyOrNull != null && lastColorOsLyricSongKey == songKeyOrNull
                        lastColorOsLyricSongKey = null
                        activeSongKey = songKeyOrNull
                        FlymeLyricBridge.clear()
                        SuperLyricBridge.clear()
                        fluidLiveUpdates.clearExperimentalLyric()
                        widgetUpdater.onLiveLyricLine(songKeyOrNull, null)
                        lineTickerJob?.cancel()
                        val clearedState = SystemLiveMetadataState(
                            songKey = songKeyOrNull,
                            hasAnyTranslation = false,
                            translationEnabled = config.showTranslation,
                            vivoDevice = vivoAllowed,
                            vivoLoopMode = playModeToVivoLoopMode(config.playMode),
                            revision = revisionCounter.incrementAndGet(),
                        )
                        if (needMidSongColorOsFlush) {
                            // Pulse an invisible zero-width title token briefly so ColorOS MediaSeedling
                            // drops its per-song cached `extra.lyric` immediately without waiting for next track.
                            publishState(clearedState.copy(titleResetPulse = true), onStateChanged)
                            delay(120L)
                            publishState(clearedState.copy(titleResetPulse = false, revision = revisionCounter.incrementAndGet()), onStateChanged)
                        } else {
                            publishState(clearedState, onStateChanged)
                        }
                        return@collectLatest
                    }

                    val songKey = song.stableKey
                    val songChanged = activeSongKey != songKey
                    activeSongKey = songKey
                    // Peek RAM cache first on track switch so instant cache hits avoid an extra
                    // empty clearing Binder IPC + notification rebuild before publishing real lyrics.
                    val prefetchedDoc = if (songChanged) {
                        runCatching {
                            lyricsRepository.peekCachedLyrics(
                                song = song,
                                includeWordTimings = true,
                                preferNativeWordLines = true,
                            )
                        }.getOrNull()
                    } else null
                    if (songChanged) {
                        lineTickerJob?.cancel()
                        lineTickerJob = null
                        activeDocument = null
                        FlymeLyricBridge.clear()
                        fluidLiveUpdates.clearExperimentalLyric()
                        if (prefetchedDoc == null) {
                            SuperLyricBridge.clear()
                            // Clear previous track's lyricInfo immediately while new lyrics load
                            publishState(
                                SystemLiveMetadataState(
                                    songKey = songKey,
                                    hasAnyTranslation = false,
                                    translationEnabled = config.showTranslation,
                                    vivoDevice = vivoAllowed,
                                    vivoLoopMode = playModeToVivoLoopMode(config.playMode),
                                    revision = revisionCounter.incrementAndGet(),
                                ),
                                onStateChanged,
                            )
                        }
                    }

                    val baseDocument = enhancedDoc ?: prefetchedDoc ?: try {
                        lyricsRepository.loadLyrics(
                            song = song,
                            includeWordTimings = true,
                            preferNativeWordLines = true,
                            recordReadFailure = false,
                            preferTtml = true,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.d(TAG, "System live lyrics load skipped: ${error.message}")
                        null
                    }
                    val rawDocument = if (enhancedDoc != null) {
                        enhancedDoc
                    } else {
                        runCatching { crossSourceLyricsEnricher.peekCached(song, baseDocument) }.getOrNull() ?: baseDocument
                    }
                    val document = if (rawDocument != null && enhancedDoc == null && config.segments.isNotEmpty()) {
                        com.songguomusic.app.lyrics.LyricFileCodec.applyTimingSegments(rawDocument, config.segments)
                    } else {
                        rawDocument
                    }
                    activeDocument = document

                    if (superLyricAllowed) {
                        SuperLyricBridge.publish(
                            song = song,
                            document = document,
                            includeTranslation = config.showTranslation,
                            includeRoma = true,
                            offsetMs = config.offsetMs,
                        )
                    } else {
                        SuperLyricBridge.clear()
                    }

                    val carConnected = carAllowed && SystemIslandCapabilities.hasProjectedCarDisplay(context)
                    val emitPolicy = resolveSystemLiveLyricEmitPolicy(
                        isColorOs = isColorOs,
                        channels = channels,
                        carConnected = carConnected,
                    )

                    val rev = revisionCounter.incrementAndGet()
                    val (lyricInfo, frameworkLrc, carWholeLrc) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        val plainLrc = if (emitPolicy.emitFrameworkLyrics || emitPolicy.emitCarWholeLrc || emitPolicy.emitAnyLyricInfo) {
                            document?.let {
                                buildPlainLrc(it.lines, offsetMs = config.offsetMs, includeInlineTranslation = false)
                            }?.takeIf(String::isNotBlank)
                        } else null
                        val infoJson = if (emitPolicy.emitAnyLyricInfo) {
                            buildLyricInfoJson(
                                songName = song.title,
                                artist = song.displayArtist,
                                songId = song.remoteId ?: song.stableKey,
                                document = document,
                                includeTranslation = config.showTranslation,
                                includeRoma = true,
                                offsetMs = config.offsetMs,
                                colorOsMode = emitPolicy.emitColorOsPayload,
                                album = song.album,
                                trackKey = songKey,
                                sessionGeneration = rev,
                                precomputedPlainLrc = plainLrc,
                            )
                        } else null
                        Triple(
                            infoJson,
                            plainLrc.takeIf { emitPolicy.emitFrameworkLyrics },
                            plainLrc.takeIf { emitPolicy.emitCarWholeLrc },
                        )
                    }
                    val needMidSongColorOsFlush = isColorOs &&
                        !emitPolicy.emitColorOsPayload &&
                        lastColorOsLyricSongKey == songKey
                    lastColorOsLyricSongKey = if (isColorOs && emitPolicy.emitColorOsPayload && !lyricInfo.isNullOrBlank()) {
                        songKey
                    } else if (!isColorOs || !emitPolicy.emitColorOsPayload || songChanged) {
                        null
                    } else {
                        lastColorOsLyricSongKey
                    }
                    val posMs = attachedPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
                    val widgetWantsLyrics = widgetUpdater.shouldPublishLiveLyricToWidgets()
                    val activeSnapshot = if (carConnected || (flymeAllowed && FlymeLyricBridge.isSupported()) || expCapsuleAllowed || widgetWantsLyrics) {
                        findActiveSystemLyricSnapshot(document, posMs, config.offsetMs)
                    } else null
                    val currentLine = activeSnapshot?.text
                    val playerPlaying = attachedPlayer?.isPlaying == true
                    if (widgetWantsLyrics) {
                        widgetUpdater.onLiveLyricLine(songKey, currentLine)
                    }
                    if (flymeAllowed && FlymeLyricBridge.isSupported()) {
                        if (playerPlaying) FlymeLyricBridge.updateLyric(currentLine) else FlymeLyricBridge.clear()
                    } else {
                        FlymeLyricBridge.clear()
                    }
                    if (expCapsuleAllowed && activeSnapshot != null) {
                        fluidLiveUpdates.onExperimentalLyricLine(
                            song = song,
                            lineText = activeSnapshot.text,
                            translation = activeSnapshot.translation.takeIf { config.showTranslation },
                            playing = playerPlaying,
                        )
                    } else {
                        fluidLiveUpdates.clearExperimentalLyric()
                    }
                    val nextLiveState = SystemLiveMetadataState(
                        songKey = songKey,
                        lyricInfoJson = lyricInfo,
                        wholeLrc = frameworkLrc,
                        carWholeLrc = carWholeLrc,
                        currentLine = currentLine?.takeIf { carConnected },
                        includeCarLine = carConnected,
                        hasAnyTranslation = emitPolicy.emitAnyLyricInfo && hasAnyTranslation(document),
                        translationEnabled = config.showTranslation,
                        vivoDevice = vivoAllowed,
                        vivoLoopMode = playModeToVivoLoopMode(config.playMode),
                        revision = rev,
                    )
                    if (needMidSongColorOsFlush) {
                        publishState(nextLiveState.copy(titleResetPulse = true), onStateChanged)
                        delay(120L)
                        publishState(
                            nextLiveState.copy(titleResetPulse = false, revision = revisionCounter.incrementAndGet()),
                            onStateChanged,
                        )
                    } else {
                        publishState(nextLiveState, onStateChanged)
                    }
                    rescheduleLineTicker(onStateChanged)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (err: Throwable) {
                        Log.w(TAG, "System live lyrics update skipped safely: ${err.javaClass.simpleName}")
                    }
                }
        }
    }

    internal fun bindPlayer(player: Player?) {
        if (attachedPlayer === player) return
        attachedPlayer?.removeListener(playerListener)
        attachedPlayer = player
        player?.addListener(playerListener)
        rescheduleLineTicker()
    }

    internal suspend fun toggleTranslation() {
        val current = activeTranslationEnabled
        settingsRepository.setShowLyricsTranslation(!current)
    }

    internal fun detach() {
        lineTickerJob?.cancel()
        lineTickerJob = null
        attachedPlayer?.removeListener(playerListener)
        attachedPlayer = null
        attachedScope = null
        lastStateCallback = null
        activeDocument = null
        activeSong = null
        activeSongKey = null
        lastColorOsLyricSongKey = null
        FlymeLyricBridge.detach()
        SuperLyricBridge.clear()
        fluidLiveUpdates.clearExperimentalLyric()
        widgetUpdater.onLiveLyricLine(null, null)
    }

    private var lastStateCallback: ((SystemLiveMetadataState) -> Unit)? = null

    private fun publishState(
        next: SystemLiveMetadataState,
        callback: (SystemLiveMetadataState) -> Unit,
    ) {
        lastStateCallback = callback
        _state.value = next
        callback(next)
    }

    private fun rescheduleLineTicker(callback: ((SystemLiveMetadataState) -> Unit)? = lastStateCallback) {
        lineTickerJob?.cancel()
        lineTickerJob = null
        val scope = attachedScope ?: return
        val player = attachedPlayer ?: return
        val doc = activeDocument ?: return
        val channels = activeChannels
        val fluidFeatures = activeFluidFeatures
        val needFlyme = channels.masterEnabled && channels.flyme && FlymeLyricBridge.isSupported()
        val needCar = channels.masterEnabled && channels.carWith && SystemIslandCapabilities.hasProjectedCarDisplay(context)
        val needExpCapsule = fluidFeatures.masterEnabled &&
            fluidFeatures.experimentalLyric &&
            FluidLiveUpdatePublisher.isPlatformSupported()
        val needWidget = widgetUpdater.hasAnyPlaybackWidget()
        if (!needFlyme && !needCar && !needExpCapsule && !needWidget) {
            fluidLiveUpdates.clearExperimentalLyric()
            return
        }

        lineTickerJob = scope.launch {
            try {
                while (true) {
                    val posMs = player.currentPosition.coerceAtLeast(0L)
                    val playing = player.isPlaying
                    val snapshot = findActiveSystemLyricSnapshot(doc, posMs, activeOffsetMs)
                    val line = snapshot?.text.orEmpty()
                    if (needFlyme) {
                        if (playing) FlymeLyricBridge.updateLyric(line) else FlymeLyricBridge.clear()
                    }
                    if (needWidget && widgetUpdater.shouldPublishLiveLyricToWidgets()) {
                        widgetUpdater.onLiveLyricLine(activeSongKey, snapshot?.text)
                    }
                    if (needExpCapsule) {
                        val song = activeSong
                        if (playing && song != null && snapshot != null) {
                            fluidLiveUpdates.onExperimentalLyricLine(
                                song = song,
                                lineText = snapshot.text,
                                translation = snapshot.translation.takeIf { activeTranslationEnabled },
                                playing = true,
                            )
                        } else {
                            fluidLiveUpdates.clearExperimentalLyric()
                        }
                    }
                    if (needCar && callback != null) {
                        val cur = _state.value
                        if (cur.currentLine != line || !cur.includeCarLine) {
                            val updated = cur.copy(
                                currentLine = line,
                                includeCarLine = true,
                                revision = revisionCounter.incrementAndGet(),
                            )
                            _state.value = updated
                            callback(updated)
                        }
                    }
                    if (!playing) break
                    val speed = player.playbackParameters.speed
                    val waitMs = nextLyricBoundaryDelayMs(doc, posMs, activeOffsetMs, speed) ?: break
                    delay(waitMs)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                Log.w(TAG, "System live lyric ticker stopped safely: ${err.javaClass.simpleName}")
            }
        }
    }

    private data class LiveLyricsConfig(
        val channels: SystemLiveLyricsChannelsConfig,
        val fluidFeatures: FluidLiveUpdatesFeatureConfig,
        val showTranslation: Boolean,
        val offsetMs: Long,
        val playMode: PlayMode,
        val segments: List<com.songguomusic.app.lyrics.LyricOffsetSegment> = emptyList(),
    )
}
