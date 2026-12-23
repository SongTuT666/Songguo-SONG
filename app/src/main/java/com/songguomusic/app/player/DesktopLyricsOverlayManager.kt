package com.songguomusic.app.player

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.annotation.ColorInt
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.R
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.DESKTOP_LYRICS_COLOR_COUNT
import com.songguomusic.app.data.prefs.DesktopLyricsConfig
import com.songguomusic.app.data.prefs.MAX_DESKTOP_LYRICS_FONT_SP
import com.songguomusic.app.data.prefs.MIN_DESKTOP_LYRICS_FONT_SP
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.CrossSourceLyricsEnricher
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.lyrics.SmoothLyricClock
import com.songguomusic.app.util.AppIconManager
import com.songguomusic.app.util.loadArtworkStageTint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val DESKTOP_LYRICS_TAG = "DesktopLyrics"
private const val DESKTOP_LYRICS_LOCK_CHANNEL_ID = "song_desktop_lyrics_lock"
private const val CONTROLS_AUTO_HIDE_MS = 3_800L
private const val PAUSED_AUTO_HIDE_MS = 12_000L

internal data class DesktopLyricsColorPresetSpec(
    val index: Int,
    val label: String,
    @ColorInt val previewArgb: Int,
)

internal val DESKTOP_LYRICS_COLOR_PRESETS: List<DesktopLyricsColorPresetSpec> = listOf(
    DesktopLyricsColorPresetSpec(0, "随封面", 0xFFFFD24C.toInt()),
    DesktopLyricsColorPresetSpec(1, "纯白", 0xFFFFFFFF.toInt()),
    DesktopLyricsColorPresetSpec(2, "暖金", 0xFFFFD046.toInt()),
    DesktopLyricsColorPresetSpec(3, "翠青", 0xFF34E8C4.toInt()),
    DesktopLyricsColorPresetSpec(4, "冰蓝", 0xFF4CC3FF.toInt()),
    DesktopLyricsColorPresetSpec(5, "柔粉", 0xFFFF7EB6.toInt()),
)

/**
 * Pure Kotlin HSV luminance/saturation lift so even dark or pale album artwork produces a vivid,
 * crisp, high-contrast karaoke highlight tint over both pure-white and dark apps.
 */
internal fun liftAccentForDesktopLyrics(argb: Int): Int {
    val r = ((argb ushr 16) and 0xFF) / 255f
    val g = ((argb ushr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val cMax = max(r, max(g, b))
    val cMin = min(r, min(g, b))
    val delta = cMax - cMin
    if (delta < 0.04f) {
        // Near-neutral/grayscale artwork: rich warm gold reads crisply against pure white unsung text.
        return DESKTOP_LYRICS_COLOR_PRESETS[0].previewArgb
    }
    var h = when (cMax) {
        r -> ((g - b) / delta) % 6f
        g -> ((b - r) / delta) + 2f
        else -> ((r - g) / delta) + 4f
    } * 60f
    if (h < 0f) h += 360f
    val rawS = if (cMax <= 0f) 0f else delta / cMax
    val s = rawS.coerceIn(0.60f, 0.84f)
    val v = 0.96f
    val c = v * s
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = v - c
    val (rf, gf, bf) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val ri = ((rf + m) * 255f).roundToInt().coerceIn(0, 255)
    val gi = ((gf + m) * 255f).roundToInt().coerceIn(0, 255)
    val bi = ((bf + m) * 255f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
}

internal fun resolveDesktopLyricsHighlightColor(preset: Int, coverAccentArgb: Int?): Int {
    val safePreset = preset.coerceIn(0, DESKTOP_LYRICS_COLOR_COUNT - 1)
    if (safePreset == 0) {
        return coverAccentArgb?.let(::liftAccentForDesktopLyrics) ?: DESKTOP_LYRICS_COLOR_PRESETS[0].previewArgb
    }
    return DESKTOP_LYRICS_COLOR_PRESETS[safePreset].previewArgb
}

/**
 * Computes exact fractional UTF-16 character progress within [line.text] for word-by-word desktop
 * lyrics sweep (sub-millisecond Double precision). Returns `line.text.length.toFloat()` for
 * line-only LRC so we never invent fake timing.
 */
internal fun computeDesktopLyricWordCharProgress(line: LyricLine, adjustedPosMs: Double): Float {
    val len = line.text.length
    if (len == 0) return 0f
    val words = line.words
    if (words.isEmpty()) return len.toFloat()
    var lastEndedChar = 0f
    for (word in words) {
        val startChar = word.startChar.coerceIn(0, len)
        val endChar = word.endChar.coerceIn(startChar, len)
        val startMs = word.timeMs.toDouble()
        val durMs = word.durationMs.coerceAtLeast(1L).toDouble()
        val endMs = startMs + durMs
        if (adjustedPosMs < startMs) {
            return lastEndedChar
        }
        if (adjustedPosMs <= endMs) {
            val frac = ((adjustedPosMs - startMs) / durMs).toFloat().coerceIn(0f, 1f)
            return (startChar + (endChar - startChar) * frac).coerceIn(lastEndedChar, len.toFloat())
        }
        lastEndedChar = max(lastEndedChar, endChar.toFloat())
    }
    return len.toFloat()
}

internal fun computeDesktopLyricWordCharProgress(line: LyricLine, adjustedPosMs: Long): Float =
    computeDesktopLyricWordCharProgress(line, adjustedPosMs.toDouble())

/**
 * Constant-velocity pixel sweep across the active word span `[startChar, endChar]` so narrow
 * Latin letters (e.g. 'i') and wide letters ('m') glide smoothly without speed jitter.
 */
internal fun computeDesktopLyricSweepPx(
    line: LyricLine,
    textLen: Int,
    fullWidthPx: Float,
    adjustedPosMs: Double,
    measurePrefix: (Int) -> Float,
): Float {
    if (textLen <= 0 || fullWidthPx <= 0f) return 0f
    val words = line.words
    if (words.isEmpty()) return fullWidthPx
    var lastEndedPx = 0f
    for (word in words) {
        val startChar = word.startChar.coerceIn(0, textLen)
        val endChar = word.endChar.coerceIn(startChar, textLen)
        val startMs = word.timeMs.toDouble()
        val durMs = word.durationMs.coerceAtLeast(1L).toDouble()
        val endMs = startMs + durMs
        if (adjustedPosMs < startMs) {
            return lastEndedPx
        }
        val endPx = measurePrefix(endChar)
        if (adjustedPosMs <= endMs) {
            val startPx = measurePrefix(startChar)
            val frac = ((adjustedPosMs - startMs) / durMs).toFloat().coerceIn(0f, 1f)
            return (startPx + (endPx - startPx) * frac).coerceIn(lastEndedPx, fullWidthPx)
        }
        lastEndedPx = max(lastEndedPx, endPx)
    }
    return fullWidthPx
}

internal fun computeDesktopLyricWordSweepFraction(line: LyricLine, adjustedPosMs: Long): Float {
    val len = line.text.length
    if (len == 0) return 0f
    return (computeDesktopLyricWordCharProgress(line, adjustedPosMs) / len.toFloat()).coerceIn(0f, 1f)
}

internal fun findActiveDesktopLyricLine(lines: List<LyricLine>, adjustedPosMs: Long): LyricLine? {
    if (lines.isEmpty()) return null
    if (adjustedPosMs < lines[0].timeMs) return null
    var lo = 0
    var hi = lines.lastIndex
    while (lo < hi) {
        val mid = (lo + hi + 1) ushr 1
        if (lines[mid].timeMs <= adjustedPosMs) lo = mid else hi = mid - 1
    }
    val candidate = lines[lo]
    return candidate.takeIf { it.text.isNotBlank() }
}

internal fun computeDesktopLyricsWindowY(
    screenHeightPx: Int,
    viewHeightPx: Int,
    yFraction: Float,
    topInsetPx: Int,
    bottomInsetPx: Int,
): Int {
    val minY = topInsetPx.coerceAtLeast(0)
    val maxY = (screenHeightPx - bottomInsetPx - viewHeightPx.coerceAtLeast(1)).coerceAtLeast(minY)
    val clampedFrac = yFraction.coerceIn(0.02f, 0.88f)
    return (minY + (maxY - minY) * clampedFrac).roundToInt().coerceIn(minY, maxY)
}

internal fun computeDesktopLyricsYFraction(
    windowY: Int,
    screenHeightPx: Int,
    viewHeightPx: Int,
    topInsetPx: Int,
    bottomInsetPx: Int,
): Float {
    val minY = topInsetPx.coerceAtLeast(0)
    val maxY = (screenHeightPx - bottomInsetPx - viewHeightPx.coerceAtLeast(1)).coerceAtLeast(minY + 1)
    return ((windowY - minY).toFloat() / (maxY - minY).toFloat()).coerceIn(0.02f, 0.88f)
}

/**
 * Pure visibility policy for the cross-app floating desktop lyrics window:
 * automatically hides inside 松果 SONG itself unless the user is actively previewing/adjusting
 * desktop lyrics inside the Settings card.
 */
internal fun shouldDisplayDesktopLyricsOverlay(
    enabled: Boolean,
    canDrawOverlays: Boolean,
    pausedHidden: Boolean,
    appInForeground: Boolean,
    settingsPreviewActive: Boolean,
): Boolean = enabled && canDrawOverlays && !pausedHidden && (!appInForeground || settingsPreviewActive)

internal data class DesktopLyricsDisplayGeometry(
    val widthPx: Int,
    val heightPx: Int,
    val isLandscape: Boolean,
    val safeTopPx: Int,
    val safeBottomPx: Int,
    val safeLeftPx: Int,
    val safeRightPx: Int,
)

internal fun resolveDesktopLyricsYFraction(config: DesktopLyricsConfig, isLandscape: Boolean): Float =
    if (isLandscape) config.landscapePositionYFraction else config.positionYFraction

/**
 * Computes centered safe horizontal lyric bounds `[leftPx, rightPx]` for portrait and landscape
 * (gaming) displays: respects camera punch-hole cutouts on left/right and constrains landscape
 * text width to a comfortable central reading band so lyrics never collide with game HUD corners.
 */
internal fun computeDesktopLyricsContentHorizontalBounds(
    viewWidthPx: Float,
    safeLeftPx: Int,
    safeRightPx: Int,
    isLandscape: Boolean,
    density: Float,
): Pair<Float, Float> {
    val basePad = (if (isLandscape) 24f else 18f) * density
    val minLeft = safeLeftPx.coerceAtLeast(0) + basePad
    val maxRight = (viewWidthPx - safeRightPx.coerceAtLeast(0) - basePad).coerceAtLeast(minLeft + 48f * density)
    val safeSpan = (maxRight - minLeft).coerceAtLeast(48f * density)
    if (!isLandscape) return minLeft to maxRight
    val maxGamingBand = 540f * density
    if (safeSpan <= maxGamingBand) return minLeft to maxRight
    val centerX = (minLeft + maxRight) * 0.5f
    val halfBand = maxGamingBand * 0.5f
    return (centerX - halfBand) to (centerX + halfBand)
}

internal fun resolveDesktopLyricSubtitle(
    line: LyricLine,
    mainText: String,
    mode: com.songguomusic.app.data.model.LyricSubtitleMode,
): String? {
    val trans = line.translation
        ?.takeIf { isValidSystemTranslation(mainText, it) }
        ?.let(::sanitizeSingleLineLrc)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    val roma = line.romanization
        ?.let(::sanitizeSingleLineLrc)
        ?.trim()
        ?.takeIf { it.isNotEmpty() && !it.equals(mainText, ignoreCase = true) }
    return when (mode) {
        com.songguomusic.app.data.model.LyricSubtitleMode.TRANSLATION -> trans ?: roma
        com.songguomusic.app.data.model.LyricSubtitleMode.ROMANIZATION -> roma ?: trans
        com.songguomusic.app.data.model.LyricSubtitleMode.BOTH -> when {
            roma != null && trans != null && !roma.equals(trans, ignoreCase = true) -> "$roma · $trans"
            else -> trans ?: roma
        }
    }
}

internal object DesktopLyricsPermissions {
    fun canDrawOverlays(context: Context): Boolean = runCatching {
        Settings.canDrawOverlays(context)
    }.getOrDefault(false)

    fun createOverlayPermissionIntent(context: Context): Intent {
        val pkg = context.packageName
        val overlayIntent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$pkg"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (overlayIntent.resolveActivity(context.packageManager) != null) {
            return overlayIntent
        }
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", pkg, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

/**
 * Manages the cross-app floating desktop lyrics window (WindowManager `TYPE_APPLICATION_OVERLAY`).
 * Zero overhead when disabled: attaches no view, loads no lyrics, and runs no frame callbacks until
 * the user turns on 桌面歌词 and grants `SYSTEM_ALERT_WINDOW`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@Singleton
class DesktopLyricsOverlayManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val playerController: dagger.Lazy<PlayerController>,
    private val lyricsRepository: dagger.Lazy<LyricsRepository>,
    private val crossSourceLyricsEnricher: dagger.Lazy<CrossSourceLyricsEnricher>,
) {
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager: WindowManager? by lazy {
        context.getSystemService(WindowManager::class.java)
    }

    private val enhancedDocFlow = MutableStateFlow<Pair<String, LyricDocument>?>(null)
    private val lyricClock = SmoothLyricClock()
    private val clockSample = MutableLyricPlaybackClockSample()
    private var clockLeaseHeld: Boolean = false
    private var choreographerRunning: Boolean = false

    private var activePipelineJob: Job? = null
    private var pausedAutoHideJob: Job? = null
    private var screenReceiverRegistered = false
    private var orientationListenersRegistered = false

    private var overlayView: DesktopLyricsOverlayView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var currentConfig: DesktopLyricsConfig = DesktopLyricsConfig()
    private var currentSong: Song? = null
    private var currentNormalizedLines: List<LyricLine> = emptyList()
    private var currentOffsetMs: Long = 0L
    private var currentSubtitleMode: com.songguomusic.app.data.model.LyricSubtitleMode =
        com.songguomusic.app.data.model.LyricSubtitleMode.TRANSLATION
    private var currentCoverAccent: Int? = null
    private var currentPlaying: Boolean = false
    private var screenInteractive: Boolean = true
    private var pausedHidden: Boolean = false
    @Volatile private var appInForeground: Boolean = false
    @Volatile private var settingsPreviewActive: Boolean = false
    private var lastAppliedGeometry: DesktopLyricsDisplayGeometry? = null
    private var keepVisibleUntilMs: Long = 0L

    private val componentCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            handleDisplayGeometryChanged()
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                handleDisplayGeometryChanged()
            }
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!choreographerRunning) return
            val view = overlayView
            if (view == null || !currentPlaying || !screenInteractive || pausedHidden) {
                stopChoreographerAndClockLease()
                return
            }
            val exactPosMs = sampleSmoothPlaybackPositionMs(frameTimeNanos)
            view.renderAtExactPosition(exactPosMs)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun isDeviceKeyguardLocked(): Boolean = runCatching {
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    }.getOrDefault(false)

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    stopChoreographerAndClockLease()
                    reconcileOverlayPresence(updateY = false)
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    screenInteractive = runCatching {
                        context.getSystemService(PowerManager::class.java)?.isInteractive != false
                    }.getOrDefault(true)
                    lyricClock.reset()
                    reconcileOverlayPresence(updateY = false)
                }
            }
        }
    }

    /** Starts lightweight observation of [SettingsRepository.desktopLyricsConfig] once per process. */
    fun ensureStarted() {
        if (!started.compareAndSet(false, true)) {
            // PlaybackService may have been destroyed while paused and later recreated in the
            // same process; ensure the active pipeline and lock notification revive cleanly.
            mainHandler.post {
                if (currentConfig.enabled && DesktopLyricsPermissions.canDrawOverlays(context)) {
                    startActivePipelineIfNeeded()
                    reconcileOverlayPresence(updateY = false)
                    if (currentConfig.locked) postLockNotification()
                }
            }
            return
        }
        screenInteractive = runCatching {
            context.getSystemService(PowerManager::class.java)?.isInteractive != false
        }.getOrDefault(true)
        scope.launch {
            settingsRepository.desktopLyricsConfig.collect { config ->
                val prev = currentConfig
                currentConfig = config
                if (!config.enabled) {
                    stopActivePipeline()
                    detachOverlay()
                    cancelLockNotification()
                    return@collect
                }
                if (!DesktopLyricsPermissions.canDrawOverlays(context)) {
                    stopActivePipeline()
                    detachOverlay()
                    cancelLockNotification()
                    return@collect
                }
                val visualTweaked = !prev.enabled ||
                    prev.fontSizeSp != config.fontSizeSp ||
                    prev.colorPreset != config.colorPreset ||
                    prev.showTranslation != config.showTranslation ||
                    prev.locked != config.locked
                if (visualTweaked) {
                    pausedHidden = false
                    keepVisibleUntilMs = SystemClock.uptimeMillis() + PAUSED_AUTO_HIDE_MS
                }
                startActivePipelineIfNeeded()
                val yChanged = !prev.enabled ||
                    abs(prev.positionYFraction - config.positionYFraction) > 0.002f ||
                    abs(prev.landscapePositionYFraction - config.landscapePositionYFraction) > 0.002f
                reconcileOverlayPresence(updateY = yChanged)
                if (config.locked) {
                    postLockNotification()
                } else {
                    cancelLockNotification()
                }
                schedulePausedAutoHideIfNeeded()
            }
        }
    }

    /** Tracks whether 松果 SONG itself is currently visible in the foreground. */
    fun setAppInForeground(inForeground: Boolean) {
        if (appInForeground == inForeground) return
        appInForeground = inForeground
        if (!inForeground && currentConfig.enabled && currentPlaying) {
            pausedHidden = false
        }
        mainHandler.post { reconcileOverlayPresence(updateY = !inForeground) }
    }

    /** Allows live preview strictly while the user is inside the Desktop Lyrics settings card. */
    fun setSettingsPreviewActive(active: Boolean) {
        if (settingsPreviewActive == active) return
        settingsPreviewActive = active
        if (active && currentConfig.enabled) {
            pausedHidden = false
            keepVisibleUntilMs = SystemClock.uptimeMillis() + PAUSED_AUTO_HIDE_MS
        }
        mainHandler.post { reconcileOverlayPresence(updateY = active) }
    }

    /** Called on Activity resume after returning from Android's overlay-permission screen. */
    fun onOverlayPermissionRechecked() {
        if (!currentConfig.enabled) return
        ensureStarted()
        if (DesktopLyricsPermissions.canDrawOverlays(context)) {
            pausedHidden = false
            keepVisibleUntilMs = SystemClock.uptimeMillis() + PAUSED_AUTO_HIDE_MS
            startActivePipelineIfNeeded()
            reconcileOverlayPresence(updateY = true)
            if (currentConfig.locked) postLockNotification() else cancelLockNotification()
            schedulePausedAutoHideIfNeeded()
        } else {
            stopActivePipeline()
            detachOverlay()
            cancelLockNotification()
        }
    }

    private fun reconcileOverlayPresence(updateY: Boolean = false) {
        val canDraw = DesktopLyricsPermissions.canDrawOverlays(context)
        if (currentConfig.enabled && canDraw) {
            startActivePipelineIfNeeded()
        }
        val lockedOrScreenOff = !settingsPreviewActive && (!screenInteractive || isDeviceKeyguardLocked())
        val visible = !lockedOrScreenOff && shouldDisplayDesktopLyricsOverlay(
            enabled = currentConfig.enabled,
            canDrawOverlays = canDraw,
            pausedHidden = pausedHidden,
            appInForeground = appInForeground,
            settingsPreviewActive = settingsPreviewActive,
        )
        if (!visible) {
            detachOverlay()
            return
        }
        val wasAttached = overlayView != null
        ensureOverlayAttached()
        applyConfigToOverlay(currentConfig, updateY = updateY || !wasAttached)
        refreshOverlayState()
    }

    private fun handleDisplayGeometryChanged() {
        if (!currentConfig.enabled) return
        val geom = currentDisplayGeometry()
        val prev = lastAppliedGeometry
        if (prev != null && prev == geom) return
        lastAppliedGeometry = geom
        val view = overlayView ?: return
        view.setDisplayGeometry(geom)
        applyConfigToOverlay(currentConfig, updateY = true)
    }

    /** Accepts enriched or acoustically refined word-timed documents from NowPlaying / SystemLiveLyricsBridge. */
    internal fun publishEnhancedDocument(songKey: String, document: LyricDocument) {
        if (document.lines.isEmpty()) return
        val cur = enhancedDocFlow.value
        if (cur != null && cur.first == songKey && cur.second == document) return
        enhancedDocFlow.value = songKey to document
    }

    internal fun onServiceDestroyed() {
        // Keep overlay cleanly detached if PlaybackService tears down while paused/idle.
        if (!currentPlaying) {
            stopActivePipeline()
            detachOverlay()
            cancelLockNotification()
        }
    }

    private fun startActivePipelineIfNeeded() {
        if (activePipelineJob?.isActive == true) return
        registerScreenReceiver()
        registerOrientationListeners()
        val controller = playerController.get()
        activePipelineJob = scope.launch {
            launch {
                controller.isPlaying.collect { playing ->
                    currentPlaying = playing
                    if (playing) {
                        pausedHidden = false
                        pausedAutoHideJob?.cancel()
                        pausedAutoHideJob = null
                        reconcileOverlayPresence(updateY = false)
                    } else {
                        schedulePausedAutoHideIfNeeded()
                        refreshOverlayState()
                    }
                }
            }
            launch {
                val trackOffsetFlow = controller.currentSong
                    .map { it?.stableKey.orEmpty() }
                    .distinctUntilChanged()
                    .flatMapLatest { key ->
                        if (key.isBlank()) flowOf(0L) else settingsRepository.trackLyricOffset(key)
                    }
                combine(settingsRepository.lyricsOffsetMs, trackOffsetFlow) { g, t -> g + t }
                    .distinctUntilChanged()
                    .collect { offset ->
                        currentOffsetMs = offset
                        overlayView?.setOffsetMs(offset)
                    }
            }
            launch {
                settingsRepository.lyricsSubtitleMode.collect { mode ->
                    currentSubtitleMode = mode
                    overlayView?.setSubtitleMode(mode)
                }
            }
            launch {
                val enhancedForSong = combine(
                    controller.currentSong.map { it?.stableKey },
                    enhancedDocFlow,
                ) { key, pair ->
                    if (key != null && pair?.first == key) pair.second else null
                }.distinctUntilChanged()
                val trackSegmentsFlow = controller.currentSong
                    .map { it?.stableKey.orEmpty() }
                    .distinctUntilChanged()
                    .flatMapLatest { key ->
                        if (key.isBlank()) flowOf(emptyList()) else settingsRepository.trackLyricSegments(key)
                    }

                combine(
                    controller.currentSong.distinctUntilChanged { a, b ->
                        a?.stableKey == b?.stableKey && a?.title == b?.title && a?.artist == b?.artist && a?.albumArtUri == b?.albumArtUri
                    },
                    crossSourceLyricsEnricher.get().overrideRevision,
                    enhancedForSong,
                    trackSegmentsFlow,
                ) { song, _, enhancedDoc, segments -> Triple(song, enhancedDoc, segments) }
                    .collectLatest { (song, enhancedDoc, segments) ->
                        val prevSongKey = currentSong?.stableKey
                        currentSong = song
                        if (song == null) {
                            currentNormalizedLines = emptyList()
                            currentCoverAccent = null
                            refreshOverlayState()
                            return@collectLatest
                        }
                        val songChanged = prevSongKey != song.stableKey
                        if (songChanged) {
                            currentNormalizedLines = emptyList()
                            lyricClock.reset()
                            // Refresh artwork accent asynchronously for "随封面" highlight preset.
                            launch(Dispatchers.IO) {
                                val accent = runCatching { loadArtworkStageTint(context, song.albumArtUri) }.getOrNull()
                                mainHandler.post {
                                    if (currentSong?.stableKey == song.stableKey) {
                                        currentCoverAccent = accent
                                        overlayView?.setHighlightColor(
                                            resolveDesktopLyricsHighlightColor(currentConfig.colorPreset, accent),
                                            isPureWhite = currentConfig.colorPreset == 1,
                                        )
                                    }
                                }
                            }
                        }
                        val repo = lyricsRepository.get()
                        val enricher = crossSourceLyricsEnricher.get()
                        val prefetched = if (enhancedDoc == null) {
                            runCatching {
                                repo.peekCachedLyrics(
                                    song = song,
                                    includeWordTimings = true,
                                    preferNativeWordLines = true,
                                )
                            }.getOrNull()
                        } else null
                        val baseDoc = enhancedDoc ?: prefetched ?: try {
                            repo.loadLyrics(
                                song = song,
                                includeWordTimings = true,
                                preferNativeWordLines = true,
                                recordReadFailure = false,
                                preferTtml = true,
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        val cachedEnriched = enhancedDoc
                            ?: runCatching { enricher.peekCached(song, baseDoc) }.getOrNull()
                        val initialDoc = (cachedEnriched ?: baseDoc)?.let { doc ->
                            val phonetic = com.songguomusic.app.lyrics.OfflineLyricPhonetics.enrichMissingRomanization(doc)
                            if (segments.isNotEmpty() && enhancedDoc == null) {
                                com.songguomusic.app.lyrics.LyricFileCodec.applyTimingSegments(phonetic, segments)
                            } else phonetic
                        }
                        currentNormalizedLines = initialDoc?.lines?.let(::normalizeSystemLyricLines).orEmpty()
                        refreshOverlayState()
                        // If playing in background without NowPlayingScreen open, enrich word timings asynchronously too.
                        if (cachedEnriched == null && baseDoc != null && !enricher.isOriginalOnlyOverride(song) &&
                            enricher.needsEnrichmentFor(song, baseDoc)
                        ) {
                            val enriched = try {
                                enricher.enrich(song, baseDoc)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                            if (enriched != null && currentSong?.stableKey == song.stableKey) {
                                val enrichedFinal = com.songguomusic.app.lyrics.OfflineLyricPhonetics
                                    .enrichMissingRomanization(enriched)
                                    .let { d ->
                                        if (segments.isNotEmpty()) {
                                            com.songguomusic.app.lyrics.LyricFileCodec.applyTimingSegments(d, segments)
                                        } else d
                                    }
                                currentNormalizedLines = normalizeSystemLyricLines(enrichedFinal.lines)
                                refreshOverlayState()
                            }
                        }
                    }
            }
        }
    }

    private fun stopActivePipeline() {
        activePipelineJob?.cancel()
        activePipelineJob = null
        pausedAutoHideJob?.cancel()
        pausedAutoHideJob = null
        unregisterScreenReceiver()
        unregisterOrientationListeners()
    }

    private fun registerOrientationListeners() {
        if (orientationListenersRegistered) return
        runCatching {
            context.registerComponentCallbacks(componentCallbacks)
            context.getSystemService(DisplayManager::class.java)
                ?.registerDisplayListener(displayListener, mainHandler)
            orientationListenersRegistered = true
        }
    }

    private fun unregisterOrientationListeners() {
        if (!orientationListenersRegistered) return
        runCatching { context.unregisterComponentCallbacks(componentCallbacks) }
        runCatching {
            context.getSystemService(DisplayManager::class.java)
                ?.unregisterDisplayListener(displayListener)
        }
        orientationListenersRegistered = false
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
        }
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        runCatching { context.unregisterReceiver(screenReceiver) }
        screenReceiverRegistered = false
    }

    private fun schedulePausedAutoHideIfNeeded() {
        pausedAutoHideJob?.cancel()
        pausedAutoHideJob = null
        if (!currentConfig.enabled || currentPlaying) return
        val view = overlayView
        if (view?.isControlsOpen() == true) return
        val now = SystemClock.uptimeMillis()
        val waitMs = max(PAUSED_AUTO_HIDE_MS, keepVisibleUntilMs - now)
        pausedAutoHideJob = scope.launch {
            delay(waitMs)
            if (!currentPlaying && overlayView?.isControlsOpen() != true) {
                pausedHidden = true
                detachOverlay()
            }
        }
    }

    private fun ensureOverlayAttached() {
        if (overlayView != null) return
        if (!shouldDisplayDesktopLyricsOverlay(
                enabled = currentConfig.enabled,
                canDrawOverlays = DesktopLyricsPermissions.canDrawOverlays(context),
                pausedHidden = pausedHidden,
                appInForeground = appInForeground,
                settingsPreviewActive = settingsPreviewActive,
            )
        ) {
            return
        }
        val wm = windowManager ?: return

        val geom = currentDisplayGeometry()
        lastAppliedGeometry = geom
        val approxViewH = dpToPx(if (geom.isLandscape) 64f else 82f).roundToInt()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            buildWindowFlags(currentConfig.locked),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = computeDesktopLyricsWindowY(
                screenHeightPx = geom.heightPx,
                viewHeightPx = approxViewH,
                yFraction = resolveDesktopLyricsYFraction(currentConfig, geom.isLandscape),
                topInsetPx = geom.safeTopPx,
                bottomInsetPx = geom.safeBottomPx,
            )
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            title = "SongDesktopLyrics"
        }

        val view = DesktopLyricsOverlayView(
            context = context,
            onDragDeltaY = { deltaY ->
                val lp = layoutParams ?: return@DesktopLyricsOverlayView
                val v = overlayView ?: return@DesktopLyricsOverlayView
                val curGeom = currentDisplayGeometry()
                val minY = curGeom.safeTopPx
                val maxY = (curGeom.heightPx - curGeom.safeBottomPx - v.height.coerceAtLeast(approxViewH)).coerceAtLeast(minY)
                lp.y = (lp.y + deltaY).roundToInt().coerceIn(minY, maxY)
                runCatching { wm.updateViewLayout(v, lp) }
            },
            onDragFinished = {
                val lp = layoutParams ?: return@DesktopLyricsOverlayView
                val v = overlayView ?: return@DesktopLyricsOverlayView
                val curGeom = currentDisplayGeometry()
                val frac = computeDesktopLyricsYFraction(
                    windowY = lp.y,
                    screenHeightPx = curGeom.heightPx,
                    viewHeightPx = v.height.coerceAtLeast(approxViewH),
                    topInsetPx = curGeom.safeTopPx,
                    bottomInsetPx = curGeom.safeBottomPx,
                )
                scope.launch {
                    if (curGeom.isLandscape) {
                        settingsRepository.setDesktopLyricsLandscapePositionYFraction(frac)
                    } else {
                        settingsRepository.setDesktopLyricsPositionYFraction(frac)
                    }
                }
            },
            onAction = ::handleOverlayControlAction,
            onControlsVisibilityChanged = { visible ->
                if (!visible) {
                    keepVisibleUntilMs = SystemClock.uptimeMillis() + PAUSED_AUTO_HIDE_MS
                    schedulePausedAutoHideIfNeeded()
                } else {
                    pausedAutoHideJob?.cancel()
                    pausedAutoHideJob = null
                }
            },
        )
        view.setDisplayGeometry(geom)

        runCatching {
            wm.addView(view, params)
            overlayView = view
            layoutParams = params
            applyConfigToOverlay(currentConfig, updateY = false)
            refreshOverlayState()
        }.onFailure { err ->
            Log.w(DESKTOP_LYRICS_TAG, "addView failed: ${err.javaClass.simpleName}: ${err.message}")
        }
    }

    private fun detachOverlay() {
        stopChoreographerAndClockLease()
        val view = overlayView ?: return
        view.cancelTimers()
        runCatching { windowManager?.removeViewImmediate(view) }
        overlayView = null
        layoutParams = null
    }

    private fun buildWindowFlags(locked: Boolean): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (locked) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return flags
    }

    private fun applyConfigToOverlay(config: DesktopLyricsConfig, updateY: Boolean) {
        val view = overlayView ?: return
        val lp = layoutParams ?: return
        view.setLocked(config.locked)
        view.setShowTranslation(config.showTranslation)
        view.setSubtitleMode(currentSubtitleMode)
        view.setFontSizeSp(config.fontSizeSp)
        view.setHighlightColor(
            resolveDesktopLyricsHighlightColor(config.colorPreset, currentCoverAccent),
            isPureWhite = config.colorPreset == 1,
        )
        val desiredFlags = buildWindowFlags(config.locked)
        var layoutDirty = false
        if (lp.flags != desiredFlags) {
            lp.flags = desiredFlags
            layoutDirty = true
        }
        if (updateY) {
            val geom = currentDisplayGeometry()
            lastAppliedGeometry = geom
            view.setDisplayGeometry(geom)
            val viewH = view.height.takeIf { it > 0 } ?: dpToPx(if (geom.isLandscape) 64f else 82f).roundToInt()
            val targetY = computeDesktopLyricsWindowY(
                screenHeightPx = geom.heightPx,
                viewHeightPx = viewH,
                yFraction = resolveDesktopLyricsYFraction(config, geom.isLandscape),
                topInsetPx = geom.safeTopPx,
                bottomInsetPx = geom.safeBottomPx,
            )
            if (lp.y != targetY) {
                lp.y = targetY
                layoutDirty = true
            }
        }
        if (layoutDirty) {
            runCatching { windowManager?.updateViewLayout(view, lp) }
        }
    }

    private fun refreshOverlayState() {
        val view = overlayView ?: run {
            stopChoreographerAndClockLease()
            return
        }
        val song = currentSong
        val fallbackTitle = when {
            song == null -> "松果 SONG · 桌面歌词"
            song.displayArtist.isNotBlank() -> "${song.title} - ${song.displayArtist}"
            else -> song.title
        }
        val shouldTick = currentPlaying && screenInteractive && !isDeviceKeyguardLocked() && !pausedHidden
        view.updateLyricsSource(
            lines = currentNormalizedLines,
            offsetMs = currentOffsetMs,
            fallbackText = fallbackTitle,
            playing = currentPlaying,
            exactPositionMs = sampleSmoothPlaybackPositionMs(System.nanoTime()),
        )
        if (shouldTick) {
            startChoreographerAndClockLease()
        } else {
            stopChoreographerAndClockLease()
        }
    }

    private fun startChoreographerAndClockLease() {
        if (!clockLeaseHeld) {
            playerController.get().acquireWordTimedLyricsClock()
            clockLeaseHeld = true
        }
        if (!choreographerRunning) {
            choreographerRunning = true
            lyricClock.reset()
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private fun stopChoreographerAndClockLease() {
        if (choreographerRunning) {
            choreographerRunning = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
        if (clockLeaseHeld) {
            playerController.get().releaseWordTimedLyricsClock()
            clockLeaseHeld = false
        }
    }

    private fun sampleSmoothPlaybackPositionMs(frameNanos: Long): Double {
        val ctrl = playerController.get()
        val key = currentSong?.stableKey
        val sampled = if (key != null && ctrl.readLyricPlaybackClockSample(key, clockSample)) {
            lyricClock.sample(
                frameNanos = frameNanos,
                rawPositionMs = clockSample.positionMs,
                isPlaying = clockSample.isActuallyPlaying,
                playbackSpeed = clockSample.playbackSpeed,
                isBuffering = clockSample.isBuffering,
                seekRevision = clockSample.seekRevision,
            )
        } else {
            val active = ctrl.activePlayerOrNull()
            val rawPos = active?.currentPosition?.coerceAtLeast(0L) ?: ctrl.positionMs.value.coerceAtLeast(0L)
            val playingNow = active?.isPlaying == true
            val bufferingNow = active?.playWhenReady == true &&
                active.playbackState == androidx.media3.common.Player.STATE_BUFFERING &&
                active.playerError == null
            val speed = active?.playbackParameters?.speed ?: 1f
            lyricClock.sample(
                frameNanos = frameNanos,
                rawPositionMs = rawPos,
                isPlaying = playingNow,
                playbackSpeed = speed,
                isBuffering = bufferingNow,
                seekRevision = ctrl.lyricClockSeekRevision,
            )
        }
        return sampled
    }

    private fun handleOverlayControlAction(action: DesktopLyricControlAction) {
        val ctrl = playerController.get()
        when (action) {
            DesktopLyricControlAction.PREV -> ctrl.previous()
            DesktopLyricControlAction.PLAY_PAUSE -> ctrl.togglePlay()
            DesktopLyricControlAction.NEXT -> ctrl.next()
            DesktopLyricControlAction.FONT_SMALLER -> {
                val next = (currentConfig.fontSizeSp - 2f).coerceAtLeast(MIN_DESKTOP_LYRICS_FONT_SP)
                scope.launch { settingsRepository.setDesktopLyricsFontSizeSp(next) }
            }
            DesktopLyricControlAction.FONT_LARGER -> {
                val next = (currentConfig.fontSizeSp + 2f).coerceAtMost(MAX_DESKTOP_LYRICS_FONT_SP)
                scope.launch { settingsRepository.setDesktopLyricsFontSizeSp(next) }
            }
            DesktopLyricControlAction.CYCLE_COLOR -> {
                val next = (currentConfig.colorPreset + 1) % DESKTOP_LYRICS_COLOR_COUNT
                scope.launch { settingsRepository.setDesktopLyricsColorPreset(next) }
            }
            DesktopLyricControlAction.LOCK -> {
                scope.launch { settingsRepository.setDesktopLyricsLocked(true) }
            }
            DesktopLyricControlAction.CLOSE -> {
                scope.launch { settingsRepository.setDesktopLyricsEnabled(false) }
            }
        }
    }

    internal fun refreshLockNotificationForIconChange() {
        if (currentConfig.enabled && currentConfig.locked) {
            postLockNotification()
        }
    }

    @SuppressLint("MissingPermission")
    private fun postLockNotification() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(DESKTOP_LYRICS_LOCK_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    DESKTOP_LYRICS_LOCK_CHANNEL_ID,
                    "桌面歌词锁定提示",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "桌面歌词已锁定防误触，点击可快速解锁"
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
            val unlockIntent = PendingIntent.getBroadcast(
                context,
                FLUID_LIVE_UPDATE_NOTIFICATION_DESKTOP_LYRICS_LOCK,
                Intent(context, FluidLiveUpdateActionReceiver::class.java).setAction(FLUID_ACTION_DESKTOP_LYRICS_UNLOCK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val closeIntent = PendingIntent.getBroadcast(
                context,
                FLUID_LIVE_UPDATE_NOTIFICATION_DESKTOP_LYRICS_LOCK + 1,
                Intent(context, FluidLiveUpdateActionReceiver::class.java).setAction(FLUID_ACTION_DESKTOP_LYRICS_CLOSE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val activeIcon = AppIconManager.selectedIcon(context)
            val rawNotification = NotificationCompat.Builder(context, DESKTOP_LYRICS_LOCK_CHANNEL_ID)
                .setSmallIcon(AppIconManager.notificationSmallIconRes(context))
                .apply {
                    AppIconManager.cachedNotificationBadgeBitmap(context, activeIcon, sizePx = 144)?.let {
                        setLargeIcon(it)
                    }
                }
                .setContentTitle("桌面歌词已锁定")
                .setContentText("点击此处即可解锁拖动或调整样式")
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .setContentIntent(unlockIntent)
                .addAction(0, "解锁", unlockIntent)
                .addAction(0, "关闭", closeIntent)
                .build()
            val notification = AppIconManager.decorateNotificationForOem(context, rawNotification, activeIcon)
            nm.notify(FLUID_LIVE_UPDATE_NOTIFICATION_DESKTOP_LYRICS_LOCK, notification)
        }.onFailure { err ->
            Log.w(DESKTOP_LYRICS_TAG, "postLockNotification failed: ${err.javaClass.simpleName}")
        }
    }

    private fun cancelLockNotification() {
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.cancel(FLUID_LIVE_UPDATE_NOTIFICATION_DESKTOP_LYRICS_LOCK)
        }
    }

    private fun currentDisplayGeometry(): DesktopLyricsDisplayGeometry {
        val wm = windowManager
        var widthPx = context.resources.displayMetrics.widthPixels
        var heightPx = context.resources.displayMetrics.heightPixels
        var cutoutTop = 0
        var cutoutBottom = 0
        var cutoutLeft = 0
        var cutoutRight = 0
        if (Build.VERSION.SDK_INT >= 30 && wm != null) {
            runCatching {
                val metrics = wm.currentWindowMetrics
                widthPx = metrics.bounds.width()
                heightPx = metrics.bounds.height()
                metrics.windowInsets.displayCutout?.let { c ->
                    cutoutTop = c.safeInsetTop
                    cutoutBottom = c.safeInsetBottom
                    cutoutLeft = c.safeInsetLeft
                    cutoutRight = c.safeInsetRight
                }
            }
        }
        val isLandscape = widthPx > heightPx
        val safeTop = if (isLandscape) {
            max(cutoutTop, dpToPx(36f).roundToInt())
        } else {
            max(cutoutTop, statusBarHeightPx())
        }
        val safeBottom = if (isLandscape) {
            max(cutoutBottom, dpToPx(8f).roundToInt())
        } else {
            max(cutoutBottom, navBarHeightPx())
        }
        return DesktopLyricsDisplayGeometry(
            widthPx = widthPx.coerceAtLeast(1),
            heightPx = heightPx.coerceAtLeast(1),
            isLandscape = isLandscape,
            safeTopPx = safeTop,
            safeBottomPx = safeBottom,
            safeLeftPx = cutoutLeft,
            safeRightPx = cutoutRight,
        )
    }

    private fun statusBarHeightPx(): Int {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else dpToPx(28f).roundToInt()
    }

    private fun navBarHeightPx(): Int {
        val id = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else dpToPx(24f).roundToInt()
    }

    private fun dpToPx(dp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, context.resources.displayMetrics)
}

internal enum class DesktopLyricControlAction {
    PREV,
    PLAY_PAUSE,
    NEXT,
    FONT_SMALLER,
    FONT_LARGER,
    CYCLE_COLOR,
    LOCK,
    CLOSE,
}

/**
 * Hardware-accelerated floating Canvas view rendering modern soft-shadowed, soft-feathered
 * word-by-word lyrics, optional translation, vertical drag positioning, and an auto-hiding
 * uniform-scale liquid-glass quick-control pill.
 */
private class DesktopLyricsOverlayView(
    context: Context,
    private val onDragDeltaY: (Float) -> Unit,
    private val onDragFinished: () -> Unit,
    private val onAction: (DesktopLyricControlAction) -> Unit,
    private val onControlsVisibilityChanged: (Boolean) -> Unit,
) : View(context) {

    // Named `dp` (not `density`) so `TextPaint.density` inside `TextPaint.apply {}` never shadows it.
    private val dp = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val timerHandler = Handler(Looper.getMainLooper())

    private val mainTypeface: Typeface = if (Build.VERSION.SDK_INT >= 28) {
        Typeface.create(Typeface.DEFAULT, 700, false)
    } else {
        Typeface.DEFAULT_BOLD
    }
    private val subTypeface: Typeface = if (Build.VERSION.SDK_INT >= 28) {
        Typeface.create(Typeface.DEFAULT, 600, false)
    } else {
        Typeface.DEFAULT_BOLD
    }
    private val controlTypeface: Typeface = if (Build.VERSION.SDK_INT >= 28) {
        Typeface.create(Typeface.DEFAULT, 600, false)
    } else {
        Typeface.DEFAULT_BOLD
    }

    private var lines: List<LyricLine> = emptyList()
    private var offsetMs: Long = 0L
    private var exactPositionMs: Double = 0.0
    private var fallbackText: String = "松果 SONG · 桌面歌词"
    private var playing: Boolean = false
    private var locked: Boolean = false
    private var showTranslation: Boolean = true
    private var subtitleMode: com.songguomusic.app.data.model.LyricSubtitleMode =
        com.songguomusic.app.data.model.LyricSubtitleMode.TRANSLATION
    private var fontSizeSp: Float = 20f
    @ColorInt private var highlightColor: Int = 0xFFFFD24C.toInt()
    @ColorInt private var unsungBaseColor: Int = 0xFFFFFFFF.toInt()
    private var pureWhitePreset: Boolean = false

    private var controlsVisible: Boolean = false
    private var dragging: Boolean = false
    private var smoothedScrollX: Float = 0f
    private var lastLineKey: Long = Long.MIN_VALUE
    private var displayGeometry: DesktopLyricsDisplayGeometry = DesktopLyricsDisplayGeometry(
        widthPx = context.resources.displayMetrics.widthPixels,
        heightPx = context.resources.displayMetrics.heightPixels,
        isLandscape = context.resources.displayMetrics.widthPixels > context.resources.displayMetrics.heightPixels,
        safeTopPx = 0,
        safeBottomPx = 0,
        safeLeftPx = 0,
        safeRightPx = 0,
    )

    private var downRawY: Float = 0f
    private var lastRawY: Float = 0f
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var pressedAction: DesktopLyricControlAction? = null

    private val handleRect = RectF()
    private val controlsRect = RectF()
    private val controlsOuterRimRect = RectF()
    private val actionBounds = LinkedHashMap<DesktopLyricControlAction, RectF>(8)
    private val iconPath = Path()
    private val shackleRect = RectF()
    private val sweepMatrix = Matrix()
    private val sweepFeatherWidthPx: Float = 6f * dp
    private var sweepShader: LinearGradient? = null
    private var sweepShaderHighlight: Int = 0
    private var sweepShaderUnsung: Int = 0

    // Airy luminous frosted pearl liquid-glass toolbar (zero heavy dark slab)
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xCCFFFFFF.toInt()
    }
    private val handleShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x26000000
    }
    private val pillOuterGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x1A000000
    }
    private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.95f * dp
        color = 0xF2FFFFFF.toInt()
    }
    private val pillDividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * dp
        strokeCap = Paint.Cap.ROUND
        color = 0x221B2230
    }
    private val pillPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x161B2230
    }
    private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.7f * dp
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xE61D2430.toInt()
    }
    private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xE61D2430.toInt()
    }
    private val controlLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = controlTypeface
        textAlign = Paint.Align.CENTER
        textSize = 14f * dp
        letterSpacing = -0.02f
        color = 0xE61D2430.toInt()
    }
    private val swatchFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val swatchRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.35f * dp
        color = 0x551D2430
    }
    private val swatchInnerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * dp
        color = 0xF0FFFFFF.toInt()
    }

    // Razor-sharp, zero-blur rounded hairline outline + 100% opaque high-contrast fill
    // (crystal-clear over both pure-white apps and dark games, even under Android's 0.8f locked overlay cap).
    private val mainOutlinePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mainTypeface
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeMiter = 2f
        letterSpacing = 0.016f
        color = 0xEB0A0D14.toInt()
    }
    private val mainTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = mainTypeface
        style = Paint.Style.FILL
        letterSpacing = 0.016f
        color = 0xFFFFFFFF.toInt()
    }
    private val transOutlinePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = subTypeface
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeMiter = 2f
        letterSpacing = 0.01f
        color = 0xE00A0D14.toInt()
    }
    private val transFillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = subTypeface
        style = Paint.Style.FILL
        letterSpacing = 0.01f
        color = 0xFFF5F7FA.toInt()
    }

    private var cachedPillGradientTop: Float = Float.NaN
    private var cachedPillGradientBottom: Float = Float.NaN

    private val hideControlsRunnable = Runnable {
        if (controlsVisible) {
            controlsVisible = false
            pressedAction = null
            onControlsVisibilityChanged(false)
            requestLayout()
            invalidate()
        }
    }

    init {
        isClickable = true
        isFocusable = false
        applyTypographySizes()
        rebuildSweepShaderIfNeeded()
    }

    fun isControlsOpen(): Boolean = controlsVisible

    fun cancelTimers() {
        timerHandler.removeCallbacks(hideControlsRunnable)
    }

    fun setLocked(value: Boolean) {
        if (locked == value) return
        locked = value
        if (locked && controlsVisible) {
            controlsVisible = false
            timerHandler.removeCallbacks(hideControlsRunnable)
            onControlsVisibilityChanged(false)
            requestLayout()
        }
        invalidate()
    }

    fun setShowTranslation(value: Boolean) {
        if (showTranslation == value) return
        showTranslation = value
        requestLayout()
        invalidate()
    }

    fun setSubtitleMode(mode: com.songguomusic.app.data.model.LyricSubtitleMode) {
        if (subtitleMode == mode) return
        subtitleMode = mode
        requestLayout()
        invalidate()
    }

    fun setDisplayGeometry(geom: DesktopLyricsDisplayGeometry) {
        if (displayGeometry == geom) return
        val orientationChanged = displayGeometry.isLandscape != geom.isLandscape
        displayGeometry = geom
        if (orientationChanged) {
            applyTypographySizes()
            requestLayout()
        }
        invalidate()
    }

    fun setFontSizeSp(sp: Float) {
        val clamped = sp.coerceIn(MIN_DESKTOP_LYRICS_FONT_SP, MAX_DESKTOP_LYRICS_FONT_SP)
        if (abs(fontSizeSp - clamped) < 0.05f) return
        fontSizeSp = clamped
        applyTypographySizes()
        requestLayout()
        invalidate()
    }

    fun setHighlightColor(@ColorInt color: Int, isPureWhite: Boolean) {
        highlightColor = color
        pureWhitePreset = isPureWhite
        unsungBaseColor = if (isPureWhite) 0xFFCFD8E6.toInt() else 0xFFFFFFFF.toInt()
        rebuildSweepShaderIfNeeded()
        invalidate()
    }

    fun setOffsetMs(offset: Long) {
        if (offsetMs == offset) return
        offsetMs = offset
        invalidate()
    }

    fun updateLyricsSource(
        lines: List<LyricLine>,
        offsetMs: Long,
        fallbackText: String,
        playing: Boolean,
        exactPositionMs: Double,
    ) {
        val hadSubtitle = songHasAnyTranslation()
        this.lines = lines
        this.offsetMs = offsetMs
        this.fallbackText = fallbackText
        this.playing = playing
        this.exactPositionMs = exactPositionMs
        val hasSubtitleNow = songHasAnyTranslation()
        if (hadSubtitle != hasSubtitleNow) {
            requestLayout()
        }
        invalidate()
    }

    fun renderAtExactPosition(positionMs: Double) {
        exactPositionMs = positionMs
        invalidate()
    }

    private fun rebuildSweepShaderIfNeeded() {
        if (sweepShader != null && sweepShaderHighlight == highlightColor && sweepShaderUnsung == unsungBaseColor) {
            return
        }
        sweepShaderHighlight = highlightColor
        sweepShaderUnsung = unsungBaseColor
        sweepShader = LinearGradient(
            0f,
            0f,
            sweepFeatherWidthPx,
            0f,
            highlightColor,
            unsungBaseColor,
            Shader.TileMode.CLAMP,
        )
    }

    private fun applyTypographySizes() {
        val effectiveMainSp = if (displayGeometry.isLandscape) {
            (fontSizeSp * 0.88f).coerceAtLeast(13f)
        } else {
            fontSizeSp
        }
        val mainPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, effectiveMainSp, context.resources.displayMetrics)
        val transSp = (effectiveMainSp * 0.65f).coerceAtLeast(11.5f)
        val transPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, transSp, context.resources.displayMetrics)
        mainOutlinePaint.textSize = mainPx
        mainOutlinePaint.strokeWidth = (mainPx * 0.145f).coerceIn(2.2f * dp, 3.8f * dp)
        mainTextPaint.textSize = mainPx
        transOutlinePaint.textSize = transPx
        transOutlinePaint.strokeWidth = (transPx * 0.16f).coerceIn(1.7f * dp, 2.8f * dp)
        transFillPaint.textSize = transPx
    }

    private fun songHasAnyTranslation(): Boolean =
        showTranslation && lines.any { !it.translation.isNullOrBlank() || !it.romanization.isNullOrBlank() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val mainFm = mainTextPaint.fontMetrics
        val mainH = (mainFm.descent - mainFm.ascent)
        val transFm = transFillPaint.fontMetrics
        val transGap = if (displayGeometry.isLandscape) 2.5f * dp else 3.5f * dp
        val transH = if (songHasAnyTranslation()) (transFm.descent - transFm.ascent) + transGap else 0f
        val topPad = if (displayGeometry.isLandscape) 9f * dp else 14f * dp
        val bottomPad = if (displayGeometry.isLandscape) 8f * dp else 10f * dp
        val controlsH = if (controlsVisible && !locked) 54f * dp else 0f
        val totalH = (topPad + mainH + transH + controlsH + bottomPad).roundToInt()
        setMeasuredDimension(w, totalH)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        val (clipLeft, clipRight) = computeDesktopLyricsContentHorizontalBounds(
            viewWidthPx = w,
            safeLeftPx = displayGeometry.safeLeftPx,
            safeRightPx = displayGeometry.safeRightPx,
            isLandscape = displayGeometry.isLandscape,
            density = dp,
        )
        val availTextW = (clipRight - clipLeft).coerceAtLeast(48f * dp)
        val contentCenterX = (clipLeft + clipRight) * 0.5f

        val adjustedPosMs = exactPositionMs + offsetMs.toDouble()
        val activeLine = findActiveDesktopLyricLine(lines, adjustedPosMs.toLong())
        val mainText = activeLine?.text?.let(::sanitizeSingleLineLrc)?.trim().takeIf { !it.isNullOrEmpty() }
            ?: fallbackText
        val translationText = if (showTranslation && activeLine != null) {
            resolveDesktopLyricSubtitle(activeLine, mainText, subtitleMode)
        } else null

        val mainFm = mainTextPaint.fontMetrics
        val mainLineH = mainFm.descent - mainFm.ascent
        val transFm = transFillPaint.fontMetrics
        val transGap = if (displayGeometry.isLandscape) 2.5f * dp else 3.5f * dp
        val transLineH = if (translationText != null) (transFm.descent - transFm.ascent) + transGap else 0f

        val textW = mainTextPaint.measureText(mainText)
        val ellipsizedTrans = translationText?.let {
            TextUtils.ellipsize(it, transFillPaint, availTextW, TextUtils.TruncateAt.END).toString()
        }
        val transW = ellipsizedTrans?.let { transFillPaint.measureText(it) } ?: 0f

        val topPad = if (displayGeometry.isLandscape) 9f * dp else 14f * dp
        val lyricsBottom = topPad + mainLineH + transLineH

        // Delicate frosted pill drag handle ONLY while dragging or toolbar is visible (zero dark slab behind lyrics).
        if (dragging || (controlsVisible && !locked)) {
            val handleW = 28f * dp
            val handleH = 3.2f * dp
            val handleLeft = contentCenterX - handleW * 0.5f
            val handleTop = if (displayGeometry.isLandscape) 2f * dp else 4f * dp
            handleRect.set(handleLeft - 0.8f * dp, handleTop - 0.4f * dp, handleLeft + handleW + 0.8f * dp, handleTop + handleH + 1f * dp)
            canvas.drawRoundRect(handleRect, (handleH + 1.4f * dp) * 0.5f, (handleH + 1.4f * dp) * 0.5f, handleShadowPaint)
            handleRect.set(handleLeft, handleTop, handleLeft + handleW, handleTop + handleH)
            canvas.drawRoundRect(handleRect, handleH * 0.5f, handleH * 0.5f, handlePaint)
        }

        val lineKey = activeLine?.timeMs ?: Long.MIN_VALUE
        if (lineKey != lastLineKey) {
            lastLineKey = lineKey
            smoothedScrollX = 0f
        }

        val sweepOffsetPx = if (activeLine != null) {
            computeDesktopLyricSweepPx(
                line = activeLine,
                textLen = mainText.length,
                fullWidthPx = textW,
                adjustedPosMs = adjustedPosMs,
                measurePrefix = { endIdx ->
                    if (endIdx <= 0) 0f else mainTextPaint.measureText(mainText, 0, endIdx)
                },
            )
        } else {
            textW
        }

        val targetScrollX = if (textW <= availTextW) {
            0f
        } else {
            (sweepOffsetPx - availTextW * 0.52f).coerceIn(0f, textW - availTextW)
        }
        smoothedScrollX += (targetScrollX - smoothedScrollX) * if (playing) 0.16f else 1f
        val startX = if (textW <= availTextW) {
            contentCenterX - textW * 0.5f
        } else {
            clipLeft - smoothedScrollX
        }
        val mainBaseline = topPad - mainFm.ascent

        // Zero-allocation GPU soft-feathered karaoke sweep via Matrix translation on cached LinearGradient.
        val sweepEdgeX = startX + sweepOffsetPx
        when {
            sweepOffsetPx >= textW - 0.5f -> {
                mainTextPaint.shader = null
                mainTextPaint.color = highlightColor
            }
            sweepOffsetPx <= 0.5f -> {
                mainTextPaint.shader = null
                mainTextPaint.color = unsungBaseColor
            }
            else -> {
                rebuildSweepShaderIfNeeded()
                val shader = sweepShader
                if (shader != null) {
                    sweepMatrix.setTranslate(sweepEdgeX - sweepFeatherWidthPx * 0.5f, 0f)
                    shader.setLocalMatrix(sweepMatrix)
                    mainTextPaint.color = Color.WHITE
                    mainTextPaint.shader = shader
                }
            }
        }

        canvas.save()
        canvas.clipRect(clipLeft - 12f * dp, 0f, clipRight + 12f * dp, lyricsBottom + 12f * dp)
        canvas.drawText(mainText, startX, mainBaseline, mainOutlinePaint)
        canvas.drawText(mainText, startX, mainBaseline, mainTextPaint)
        canvas.restore()

        if (ellipsizedTrans != null) {
            val transX = (contentCenterX - transW * 0.5f).coerceAtLeast(clipLeft)
            val transBaseline = topPad + mainLineH + transGap - transFm.ascent
            canvas.drawText(ellipsizedTrans, transX, transBaseline, transOutlinePaint)
            canvas.drawText(ellipsizedTrans, transX, transBaseline, transFillPaint)
        }

        if (controlsVisible && !locked) {
            drawControlsPill(canvas, contentCenterX, availTextW, lyricsBottom + (if (displayGeometry.isLandscape) 6f else 9f) * dp)
        } else {
            actionBounds.clear()
        }
    }

    private fun drawControlsPill(canvas: Canvas, centerX: Float, safeSpanW: Float, topY: Float) {
        val actions = DesktopLyricControlAction.entries
        val dividerGap = 11f * dp
        val padH = 10f * dp
        val pillH = if (displayGeometry.isLandscape) 38f * dp else 42f * dp
        val maxPillW = min(safeSpanW, 356f * dp)
        val desiredSlotW = if (displayGeometry.isLandscape) 36f * dp else 39f * dp
        val pillW = min(actions.size * desiredSlotW + dividerGap + padH * 2f, maxPillW)
        val slotW = (pillW - dividerGap - padH * 2f) / actions.size
        val pillLeft = centerX - pillW * 0.5f
        controlsRect.set(pillLeft, topY, pillLeft + pillW, topY + pillH)
        controlsOuterRimRect.set(
            controlsRect.left - 1.2f * dp,
            controlsRect.top - 0.4f * dp,
            controlsRect.right + 1.2f * dp,
            controlsRect.bottom + 2.0f * dp,
        )

        if (cachedPillGradientTop != controlsRect.top || cachedPillGradientBottom != controlsRect.bottom) {
            cachedPillGradientTop = controlsRect.top
            cachedPillGradientBottom = controlsRect.bottom
            pillFillPaint.shader = LinearGradient(
                0f, controlsRect.top, 0f, controlsRect.bottom,
                intArrayOf(0xDCF8FAFE.toInt(), 0xC8EEF3FA.toInt(), 0xD4E6ECF7.toInt()),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
            pillSheenPaint.shader = LinearGradient(
                0f, controlsRect.top, 0f, controlsRect.bottom,
                intArrayOf(0x82FFFFFF.toInt(), 0x10FFFFFF, 0x24FFFFFF),
                floatArrayOf(0f, 0.46f, 1f),
                Shader.TileMode.CLAMP,
            )
        }

        val radius = pillH * 0.5f
        canvas.drawRoundRect(controlsOuterRimRect, radius + 1.2f * dp, radius + 1.2f * dp, pillOuterGlowPaint)
        canvas.drawRoundRect(controlsRect, radius, radius, pillFillPaint)
        canvas.drawRoundRect(controlsRect, radius, radius, pillSheenPaint)
        canvas.drawRoundRect(controlsRect, radius, radius, pillBorderPaint)

        actionBounds.clear()
        val cy = controlsRect.centerY()
        var cursorX = pillLeft + padH
        actions.forEachIndexed { idx, action ->
            if (idx == 3) {
                val divX = cursorX + dividerGap * 0.5f
                canvas.drawLine(divX, cy - 8f * dp, divX, cy + 8f * dp, pillDividerPaint)
                cursorX += dividerGap
            }
            val rect = RectF(cursorX, topY, cursorX + slotW, topY + pillH)
            actionBounds[action] = rect
            if (pressedAction == action) {
                canvas.drawCircle(rect.centerX(), cy, 16f * dp, pillPressedPaint)
            }
            drawControlGlyph(canvas, action, rect.centerX(), cy)
            cursorX += slotW
        }
    }

    /** Uniform 14dp optical bounding box across all 8 toolbar buttons. */
    private fun drawControlGlyph(canvas: Canvas, action: DesktopLyricControlAction, cx: Float, cy: Float) {
        val d = dp
        when (action) {
            DesktopLyricControlAction.PREV -> {
                canvas.drawLine(cx - 5.6f * d, cy - 5.2f * d, cx - 5.6f * d, cy + 5.2f * d, iconStrokePaint)
                iconPath.reset()
                iconPath.moveTo(cx + 5.2f * d, cy - 5.4f * d)
                iconPath.lineTo(cx - 2.6f * d, cy)
                iconPath.lineTo(cx + 5.2f * d, cy + 5.4f * d)
                iconPath.close()
                canvas.drawPath(iconPath, iconFillPaint)
            }
            DesktopLyricControlAction.PLAY_PAUSE -> {
                if (playing) {
                    canvas.drawRoundRect(cx - 4.8f * d, cy - 5.8f * d, cx - 1.6f * d, cy + 5.8f * d, 1.4f * d, 1.4f * d, iconFillPaint)
                    canvas.drawRoundRect(cx + 1.6f * d, cy - 5.8f * d, cx + 4.8f * d, cy + 5.8f * d, 1.4f * d, 1.4f * d, iconFillPaint)
                } else {
                    iconPath.reset()
                    iconPath.moveTo(cx - 3.8f * d, cy - 6.0f * d)
                    iconPath.lineTo(cx + 5.8f * d, cy)
                    iconPath.lineTo(cx - 3.8f * d, cy + 6.0f * d)
                    iconPath.close()
                    canvas.drawPath(iconPath, iconFillPaint)
                }
            }
            DesktopLyricControlAction.NEXT -> {
                canvas.drawLine(cx + 5.6f * d, cy - 5.2f * d, cx + 5.6f * d, cy + 5.2f * d, iconStrokePaint)
                iconPath.reset()
                iconPath.moveTo(cx - 5.2f * d, cy - 5.4f * d)
                iconPath.lineTo(cx + 2.6f * d, cy)
                iconPath.lineTo(cx - 5.2f * d, cy + 5.4f * d)
                iconPath.close()
                canvas.drawPath(iconPath, iconFillPaint)
            }
            DesktopLyricControlAction.FONT_SMALLER -> {
                val base = cy - (controlLabelPaint.ascent() + controlLabelPaint.descent()) * 0.5f
                canvas.drawText("A-", cx, base, controlLabelPaint)
            }
            DesktopLyricControlAction.FONT_LARGER -> {
                val base = cy - (controlLabelPaint.ascent() + controlLabelPaint.descent()) * 0.5f
                canvas.drawText("A+", cx, base, controlLabelPaint)
            }
            DesktopLyricControlAction.CYCLE_COLOR -> {
                swatchFillPaint.color = highlightColor
                canvas.drawCircle(cx, cy, 5.8f * d, swatchFillPaint)
                canvas.drawCircle(cx, cy, 6.2f * d, swatchInnerRimPaint)
                canvas.drawCircle(cx, cy, 7.3f * d, swatchRingPaint)
            }
            DesktopLyricControlAction.LOCK -> {
                shackleRect.set(cx - 3.3f * d, cy - 6.8f * d, cx + 3.3f * d, cy - 0.4f * d)
                canvas.drawArc(shackleRect, 180f, 180f, false, iconStrokePaint)
                canvas.drawLine(cx - 3.3f * d, cy - 3.6f * d, cx - 3.3f * d, cy - 1.2f * d, iconStrokePaint)
                canvas.drawLine(cx + 3.3f * d, cy - 3.6f * d, cx + 3.3f * d, cy - 1.2f * d, iconStrokePaint)
                canvas.drawRoundRect(cx - 5.2f * d, cy - 1.2f * d, cx + 5.2f * d, cy + 6.0f * d, 2.2f * d, 2.2f * d, iconStrokePaint)
            }
            DesktopLyricControlAction.CLOSE -> {
                val r = 4.6f * d
                canvas.drawLine(cx - r, cy - r, cx + r, cy + r, iconStrokePaint)
                canvas.drawLine(cx + r, cy - r, cx - r, cy + r, iconStrokePaint)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (locked) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawY = event.rawY
                lastRawY = event.rawY
                downX = event.x
                downY = event.y
                dragging = false
                pressedAction = if (controlsVisible) hitTestAction(event.x, event.y) else null
                if (pressedAction != null) invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val totalDy = abs(event.rawY - downRawY)
                if (!dragging && pressedAction == null && totalDy > touchSlop) {
                    dragging = true
                    timerHandler.removeCallbacks(hideControlsRunnable)
                    invalidate()
                }
                if (dragging) {
                    val stepDy = event.rawY - lastRawY
                    lastRawY = event.rawY
                    onDragDeltaY(stepDy)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    dragging = false
                    onDragFinished()
                    if (controlsVisible) resetControlsAutoHide()
                    invalidate()
                } else {
                    val hit = pressedAction?.takeIf { hitTestAction(event.x, event.y) == it }
                    pressedAction = null
                    if (hit != null) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onAction(hit)
                        if (hit != DesktopLyricControlAction.LOCK && hit != DesktopLyricControlAction.CLOSE) {
                            resetControlsAutoHide()
                        }
                        invalidate()
                    } else if (abs(event.x - downX) < touchSlop * 2f && abs(event.y - downY) < touchSlop * 2f) {
                        controlsVisible = !controlsVisible
                        onControlsVisibilityChanged(controlsVisible)
                        if (controlsVisible) resetControlsAutoHide() else timerHandler.removeCallbacks(hideControlsRunnable)
                        requestLayout()
                        invalidate()
                    } else {
                        invalidate()
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    onDragFinished()
                }
                pressedAction = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun hitTestAction(x: Float, y: Float): DesktopLyricControlAction? {
        for ((action, rect) in actionBounds) {
            if (rect.contains(x, y)) return action
        }
        return null
    }

    private fun resetControlsAutoHide() {
        timerHandler.removeCallbacks(hideControlsRunnable)
        timerHandler.postDelayed(hideControlsRunnable, CONTROLS_AUTO_HIDE_MS)
    }
}
