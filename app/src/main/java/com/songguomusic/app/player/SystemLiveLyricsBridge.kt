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
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.repository.LyricsRepository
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
    val currentLine: String? = null,
    val includeCarLine: Boolean = false,
    val hasAnyTranslation: Boolean = false,
    val translationEnabled: Boolean = true,
    val vivoDevice: Boolean = false,
    val vivoLoopMode: Long = 1L,
    val revision: Long = 0L,
) {
    companion object {
        val Empty = SystemLiveMetadataState()
    }
}

internal object SystemIslandCapabilities {
    private val colorOsManufacturers = setOf("oppo", "oneplus", "realme")
    private val vivoManufacturers = setOf("vivo", "iqoo")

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
    private val settingsRepository: SettingsRepository,
) {
    companion object {
        private const val TAG = "SystemLiveLyrics"
    }

    private val revisionCounter = AtomicLong(0L)
    private val isColorOs = SystemIslandCapabilities.isColorOsDevice()
    private val isVivo = SystemIslandCapabilities.isVivoDevice()

    private val _state = MutableStateFlow(SystemLiveMetadataState(vivoDevice = isVivo))
    internal val state: StateFlow<SystemLiveMetadataState> = _state.asStateFlow()

    @Volatile private var activeDocument: LyricDocument? = null
    @Volatile private var activeSongKey: String? = null
    @Volatile private var activeOffsetMs: Long = 0L
    @Volatile private var activeTranslationEnabled: Boolean = true
    @Volatile private var activeEnabled: Boolean = true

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
            val lyricConfigFlow = combine(
                settingsRepository.systemLiveLyricsEnabled,
                settingsRepository.showLyricsTranslation,
                settingsRepository.lyricsOffsetMs,
                trackOffsetFlow,
                playerController.playMode,
            ) { enabled, showTrans, globalOffset, trackOffset, playMode ->
                LiveLyricsConfig(
                    enabled = enabled,
                    showTranslation = showTrans,
                    offsetMs = globalOffset + trackOffset,
                    playMode = playMode,
                )
            }.distinctUntilChanged()

            combine(
                playerController.currentSong.distinctUntilChanged { a, b ->
                    a?.stableKey == b?.stableKey && a?.title == b?.title && a?.artist == b?.artist
                },
                lyricConfigFlow,
            ) { song, config -> song to config }
                .collectLatest { (song, config) ->
                    activeEnabled = config.enabled
                    activeTranslationEnabled = config.showTranslation
                    activeOffsetMs = config.offsetMs
                    FlymeLyricBridge.setEnabled(context, config.enabled)

                    if (song == null || !config.enabled) {
                        activeDocument = null
                        activeSongKey = song?.stableKey
                        FlymeLyricBridge.clear()
                        lineTickerJob?.cancel()
                        publishState(
                            SystemLiveMetadataState(
                                songKey = song?.stableKey,
                                hasAnyTranslation = false,
                                translationEnabled = config.showTranslation,
                                vivoDevice = isVivo,
                                vivoLoopMode = playModeToVivoLoopMode(config.playMode),
                                revision = revisionCounter.incrementAndGet(),
                            ),
                            onStateChanged,
                        )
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
                        if (prefetchedDoc == null) {
                            // Clear previous track's lyricInfo immediately while new lyrics load
                            publishState(
                                SystemLiveMetadataState(
                                    songKey = songKey,
                                    hasAnyTranslation = false,
                                    translationEnabled = config.showTranslation,
                                    vivoDevice = isVivo,
                                    vivoLoopMode = playModeToVivoLoopMode(config.playMode),
                                    revision = revisionCounter.incrementAndGet(),
                                ),
                                onStateChanged,
                            )
                        }
                    }

                    val document = prefetchedDoc ?: try {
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
                    activeDocument = document

                    val rev = revisionCounter.incrementAndGet()
                    val (lyricInfo, wholeLrc) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        val plainLrc = document?.let {
                            buildPlainLrc(it.lines, offsetMs = config.offsetMs, includeInlineTranslation = false)
                        }?.takeIf(String::isNotBlank)
                        val infoJson = buildLyricInfoJson(
                            songName = song.title,
                            artist = song.displayArtist,
                            songId = song.remoteId ?: song.stableKey,
                            document = document,
                            includeTranslation = config.showTranslation,
                            includeRoma = true,
                            offsetMs = config.offsetMs,
                            colorOsMode = isColorOs,
                            album = song.album,
                            trackKey = songKey,
                            sessionGeneration = rev,
                            precomputedPlainLrc = plainLrc,
                        )
                        infoJson to plainLrc
                    }
                    val carConnected = SystemIslandCapabilities.hasProjectedCarDisplay(context)
                    val posMs = attachedPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
                    val currentLine = if (carConnected || FlymeLyricBridge.isSupported()) {
                        findActiveLyricLineText(document, posMs, config.offsetMs, includeTranslation = false)
                    } else null
                    val playerPlaying = attachedPlayer?.isPlaying == true
                    if (FlymeLyricBridge.isSupported()) {
                        if (playerPlaying) FlymeLyricBridge.updateLyric(currentLine) else FlymeLyricBridge.clear()
                    }
                    publishState(
                        SystemLiveMetadataState(
                            songKey = songKey,
                            lyricInfoJson = lyricInfo,
                            wholeLrc = wholeLrc,
                            currentLine = currentLine?.takeIf { carConnected },
                            includeCarLine = carConnected,
                            hasAnyTranslation = hasAnyTranslation(document),
                            translationEnabled = config.showTranslation,
                            vivoDevice = isVivo,
                            vivoLoopMode = playModeToVivoLoopMode(config.playMode),
                            revision = rev,
                        ),
                        onStateChanged,
                    )
                    rescheduleLineTicker(onStateChanged)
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
        activeSongKey = null
        FlymeLyricBridge.detach()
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
        if (!activeEnabled) return
        val needFlyme = FlymeLyricBridge.isSupported()
        val needCar = SystemIslandCapabilities.hasProjectedCarDisplay(context)
        if (!needFlyme && !needCar) return

        lineTickerJob = scope.launch {
            while (true) {
                val posMs = player.currentPosition.coerceAtLeast(0L)
                val playing = player.isPlaying
                val line = findActiveLyricLineText(doc, posMs, activeOffsetMs, includeTranslation = false)
                if (needFlyme) {
                    if (playing) FlymeLyricBridge.updateLyric(line) else FlymeLyricBridge.clear()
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
        }
    }

    private data class LiveLyricsConfig(
        val enabled: Boolean,
        val showTranslation: Boolean,
        val offsetMs: Long,
        val playMode: PlayMode,
    )
}
