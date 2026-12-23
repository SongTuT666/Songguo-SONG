package com.songguomusic.app.player

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import com.songguomusic.app.R
import com.songguomusic.app.ai.StemResources
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.FluidLiveUpdatesFeatureConfig
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.lyrics.alignment.AlignmentResources
import com.songguomusic.app.util.ArtworkRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Coordinates all Android 16+ / ColorOS 16+ Fluid Cloud Live Update capsules:
 * 1. Sleep timer countdown (zero-polling native chronometer + periodic progress bar update)
 * 2. AI stem / lyric-alignment model download & verification (2-stage ProgressStyle)
 * 3. In-app APK update download & install-ready handoff
 * 4. Optional experimental short-text lyric capsule (off by default, throttled & deduplicated)
 */
@Singleton
class FluidLiveUpdateCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, error ->
        Log.w(COORDINATOR_TAG, "live update coroutine failed: ${error.javaClass.simpleName}")
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)

    @Volatile private var featureConfig: FluidLiveUpdatesFeatureConfig = FluidLiveUpdatesFeatureConfig()
    @Volatile private var liveLyricsEnabled: Boolean = true

    private val sleepTimerFeatureEnabled: Boolean
        get() = featureConfig.masterEnabled && featureConfig.sleepTimer
    private val modelDownloadFeatureEnabled: Boolean
        get() = featureConfig.masterEnabled && featureConfig.modelDownload
    private val updateDownloadFeatureEnabled: Boolean
        get() = featureConfig.masterEnabled && featureConfig.updateDownload
    private val experimentalLyricFeatureEnabled: Boolean
        get() = featureConfig.masterEnabled && featureConfig.experimentalLyric

    private val settingsObserved = AtomicBoolean(false)
    private val sleepTimerObserved = AtomicBoolean(false)
    private val modelResourcesObserved = AtomicBoolean(false)

    private var sleepTimerTickJob: Job? = null
    private var modelReadyDismissJob: Job? = null
    private var updateReadyDismissJob: Job? = null
    private var expCoverLoadJob: Job? = null

    @Volatile private var lastSleepTimerState: SleepTimerState = SleepTimerState()
    @Volatile private var lastStemBusy: Boolean = false
    @Volatile private var lastAlignmentCopying: Boolean = false
    @Volatile private var lastExpLyricText: String = ""
    @Volatile private var lastExpLyricSubtitle: String = ""
    @Volatile private var lastExpLyricSongKey: String = ""
    @Volatile private var lastExpLyricPostElapsedMs: Long = 0L
    @Volatile private var cachedExpCoverKey: String? = null
    @Volatile private var cachedExpCoverBitmap: Bitmap? = null

    private fun ensureSettingsObserved() {
        if (!settingsObserved.compareAndSet(false, true)) return
        scope.launch {
            combine(
                settingsRepository.fluidLiveUpdatesFeatureConfig,
                settingsRepository.systemLiveLyricsEnabled,
            ) { features, liveLyrics -> features to liveLyrics }
                .collectLatest { (features, liveLyrics) ->
                    featureConfig = features
                    liveLyricsEnabled = liveLyrics
                    if (!sleepTimerFeatureEnabled) {
                        sleepTimerTickJob?.cancel()
                        sleepTimerTickJob = null
                        FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_SLEEP_TIMER)
                    } else if (lastSleepTimerState.isActive && FluidLiveUpdatePublisher.isPlatformSupported()) {
                        refreshSleepTimerCapsule(lastSleepTimerState)
                    }
                    if (!modelDownloadFeatureEnabled) {
                        modelReadyDismissJob?.cancel()
                        FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_MODEL_DOWNLOAD)
                    }
                    if (!updateDownloadFeatureEnabled) {
                        updateReadyDismissJob?.cancel()
                        FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_UPDATE_DOWNLOAD)
                    }
                    if (!experimentalLyricFeatureEnabled) {
                        clearExperimentalLyric()
                    }
                }
        }
    }

    internal fun attachSleepTimer(playerController: PlayerController) {
        ensureSettingsObserved()
        if (!sleepTimerObserved.compareAndSet(false, true)) return
        scope.launch {
            combine(
                playerController.sleepTimerState,
                settingsRepository.fluidLiveUpdatesFeatureConfig,
            ) { timer, features -> timer to features }
                .collectLatest { (timer, features) ->
                    lastSleepTimerState = timer
                    featureConfig = features
                    if (!sleepTimerFeatureEnabled || !timer.isActive || !FluidLiveUpdatePublisher.isPlatformSupported()) {
                        sleepTimerTickJob?.cancel()
                        sleepTimerTickJob = null
                        FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_SLEEP_TIMER)
                    } else {
                        refreshSleepTimerCapsule(timer)
                    }
                }
        }
    }

    private fun refreshSleepTimerCapsule(timer: SleepTimerState) {
        sleepTimerTickJob?.cancel()
        sleepTimerTickJob = scope.launch {
            while (sleepTimerFeatureEnabled && timer.isActive) {
                val now = System.currentTimeMillis()
                val remainingMs = timer.endEpochMs?.let { (it - now).coerceAtLeast(0L) } ?: 0L
                val shortChip = formatSleepTimerShortChip(remainingMs, timer.waitingForTrackEnd)
                val progress = computeSleepTimerProgress(
                    endEpochMs = timer.endEpochMs,
                    durationMinutes = timer.durationMinutes,
                    nowMs = now,
                    waitingForTrackEnd = timer.waitingForTrackEnd,
                )
                val title = if (timer.waitingForTrackEnd) "播完本曲后停止播放" else "松果SONG定时进行中"
                val detail = when {
                    timer.waitingForTrackEnd -> "当前曲目播放完毕后将自动暂停"
                    timer.finishCurrentTrack -> "倒计时结束后将播完当前歌曲"
                    else -> "倒计时结束后将自动暂停播放"
                }
                try {
                    val actions = buildList {
                        FluidLiveUpdatePublisher.actionBroadcastIntentOrNull(
                            context,
                            FLUID_ACTION_SLEEP_EXTEND_15M,
                            requestCode = 3101,
                        )?.let { add(FluidLiveActionSpec(label = "+15 分钟", pendingIntent = it)) }
                        FluidLiveUpdatePublisher.actionBroadcastIntentOrNull(
                            context,
                            FLUID_ACTION_SLEEP_CANCEL,
                            requestCode = 3102,
                        )?.let { add(FluidLiveActionSpec(label = "取消定时", pendingIntent = it)) }
                    }
                    FluidLiveUpdatePublisher.postPromotedProgress(
                        context = context,
                        notificationId = FLUID_LIVE_UPDATE_NOTIFICATION_SLEEP_TIMER,
                        slotName = "sleep_timer",
                        smallIconRes = R.drawable.ic_live_sleep_timer,
                        title = title,
                        text = detail,
                        shortCriticalText = shortChip,
                        progress = progress,
                        segments = listOf(FluidProgressSegmentSpec(SLEEP_TIMER_PROGRESS_SCALE, COLOR_SLEEP_ACCENT)),
                        styledByProgress = !timer.waitingForTrackEnd,
                        ongoing = true,
                        category = Notification.CATEGORY_PROGRESS,
                        countdownEndEpochMs = if (timer.waitingForTrackEnd) null else timer.endEpochMs,
                        actions = actions,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: Throwable) {
                    Log.w(COORDINATOR_TAG, "sleep timer capsule update failed: ${err.javaClass.simpleName}")
                    break
                }
                if (timer.waitingForTrackEnd) break
                // Align to next minute boundary (> 60s left) or 15s steps (< 60s left) to minimize wakeups;
                // the expanded chronometer ticks locally in SystemUI with zero CPU wakeups.
                val nextDelayMs = when {
                    remainingMs <= 0L -> break
                    remainingMs <= 60_000L -> minOf(remainingMs, 15_000L).coerceAtLeast(1_000L)
                    else -> ((remainingMs % 60_000L).takeIf { it > 0L } ?: 60_000L).coerceIn(5_000L, 60_000L)
                }
                delay(nextDelayMs)
            }
        }
    }

    /** Lazily subscribes to AI stem & lyric-alignment resource downloads without triggering cold-start disk I/O. */
    internal fun ensureModelResourceObservers() {
        ensureSettingsObserved()
        if (!FluidLiveUpdatePublisher.isPlatformSupported()) return
        if (!modelResourcesObserved.compareAndSet(false, true)) return

        StemResources.get(context).watch { state ->
            onStemResourceState(state)
        }
        scope.launch {
            AlignmentResources.get(context).state.collectLatest { alignState ->
                onAlignmentResourceState(alignState)
            }
        }
    }

    private fun onStemResourceState(state: StemResources.State) {
        runCatching {
            if (!modelDownloadFeatureEnabled || !FluidLiveUpdatePublisher.isPlatformSupported()) {
                lastStemBusy = state.busy
                return
            }
            if (state.busy) {
                modelReadyDismissJob?.cancel()
                lastStemBusy = true
                val verifying = state.label.contains("校验") || state.label.contains("生成") || state.label.contains("准备")
                val deleting = state.label.contains("删除")
                if (deleting) {
                    FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_MODEL_DOWNLOAD)
                    return
                }
                val progress = computeTwoStageModelProgress(state.percent, verifying)
                val shortChip = formatDownloadShortChip("AI", state.percent, verifying, completed = false)
                val title = if (verifying) "正在校验 AI 混音模型" else "正在下载 AI 混音模型"
                val detail = state.label.ifBlank { if (verifying) "正在展开本地权重" else "后台下载中" }
                val actions = if (state.cancellable) {
                    listOfNotNull(
                        FluidLiveUpdatePublisher.actionBroadcastIntentOrNull(
                            context,
                            FLUID_ACTION_MODEL_CANCEL,
                            requestCode = 3103,
                        )?.let { FluidLiveActionSpec(label = "暂停下载", pendingIntent = it) },
                    )
                } else {
                    emptyList()
                }
                FluidLiveUpdatePublisher.postPromotedProgress(
                    context = context,
                    notificationId = FLUID_LIVE_UPDATE_NOTIFICATION_MODEL_DOWNLOAD,
                    slotName = "model_download",
                    smallIconRes = R.drawable.ic_live_ai_download,
                    title = title,
                    text = detail,
                    shortCriticalText = shortChip,
                    progress = progress,
                    segments = listOf(
                        FluidProgressSegmentSpec(MODEL_DOWNLOAD_SEGMENT_WEIGHT, COLOR_MODEL_DOWNLOAD),
                        FluidProgressSegmentSpec(MODEL_VERIFY_SEGMENT_WEIGHT, COLOR_MODEL_VERIFY),
                    ),
                    styledByProgress = true,
                    ongoing = true,
                    actions = actions,
                )
            } else if (lastStemBusy) {
                lastStemBusy = false
                if (state.ready && !state.error) {
                    postTransientModelReady("AI 混音模型已就绪", "返回松果 SONG 即可体验智能混音")
                } else {
                    FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_MODEL_DOWNLOAD)
                }
            }
        }.onFailure { err ->
            Log.w(COORDINATOR_TAG, "onStemResourceState failed: ${err.javaClass.simpleName}")
        }
    }

    private fun onAlignmentResourceState(alignState: AlignmentResources.State) {
        runCatching {
            if (!modelDownloadFeatureEnabled || !FluidLiveUpdatePublisher.isPlatformSupported()) {
                lastAlignmentCopying = alignState == AlignmentResources.State.COPYING
                return
            }
            if (alignState == AlignmentResources.State.COPYING) {
                modelReadyDismissJob?.cancel()
                lastAlignmentCopying = true
                FluidLiveUpdatePublisher.postPromotedProgress(
                    context = context,
                    notificationId = FLUID_LIVE_UPDATE_NOTIFICATION_MODEL_DOWNLOAD,
                    slotName = "alignment_model",
                    smallIconRes = R.drawable.ic_live_ai_download,
                    title = "正在导入逐字对齐模型",
                    text = "正在校验并安装离线资源包",
                    shortCriticalText = "AI校验",
                    progress = MODEL_DOWNLOAD_SEGMENT_WEIGHT + MODEL_VERIFY_SEGMENT_WEIGHT / 2,
                    segments = listOf(
                        FluidProgressSegmentSpec(MODEL_DOWNLOAD_SEGMENT_WEIGHT, COLOR_MODEL_DOWNLOAD),
                        FluidProgressSegmentSpec(MODEL_VERIFY_SEGMENT_WEIGHT, COLOR_MODEL_VERIFY),
                    ),
                    styledByProgress = true,
                    ongoing = true,
                )
            } else if (lastAlignmentCopying) {
                lastAlignmentCopying = false
                if (alignState == AlignmentResources.State.READY || alignState == AlignmentResources.State.ACTIVE) {
                    postTransientModelReady("逐字对齐模型已就绪", "可在歌词设置中开启端侧对齐")
                } else {
                    FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_MODEL_DOWNLOAD)
                }
            }
        }.onFailure { err ->
            Log.w(COORDINATOR_TAG, "onAlignmentResourceState failed: ${err.javaClass.simpleName}")
        }
    }

    private fun postTransientModelReady(title: String, detail: String) {
        FluidLiveUpdatePublisher.postPromotedProgress(
            context = context,
            notificationId = FLUID_LIVE_UPDATE_NOTIFICATION_MODEL_DOWNLOAD,
            slotName = "model_ready",
            smallIconRes = R.drawable.ic_live_ai_download,
            title = title,
            text = detail,
            shortCriticalText = "AI就绪",
            progress = MODEL_PROGRESS_SCALE,
            segments = listOf(FluidProgressSegmentSpec(MODEL_PROGRESS_SCALE, COLOR_MODEL_VERIFY)),
            styledByProgress = false,
            ongoing = false,
        )
        modelReadyDismissJob?.cancel()
        modelReadyDismissJob = scope.launch {
            delay(4_500L)
            FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_MODEL_DOWNLOAD)
        }
    }

    internal fun onUpdateDownloadProgress(versionName: String, percent: Int) {
        runCatching {
            ensureSettingsObserved()
            if (!updateDownloadFeatureEnabled || !FluidLiveUpdatePublisher.isPlatformSupported()) return
            updateReadyDismissJob?.cancel()
            val clamped = percent.coerceIn(0, 100)
            val verifying = clamped >= 100
            val shortChip = formatDownloadShortChip("更新", clamped, verifying = verifying, completed = false)
            val title = if (verifying) "正在校验松果 v$versionName" else "正在下载松果 v$versionName"
            val detail = if (verifying) "校验安装包完整性与签名" else "已完成 $clamped%"
            val actions = if (!verifying) {
                listOfNotNull(
                    FluidLiveUpdatePublisher.actionBroadcastIntentOrNull(
                        context,
                        FLUID_ACTION_UPDATE_CANCEL,
                        requestCode = 3104,
                    )?.let { FluidLiveActionSpec(label = "取消下载", pendingIntent = it) },
                )
            } else {
                emptyList()
            }
            FluidLiveUpdatePublisher.postPromotedProgress(
                context = context,
                notificationId = FLUID_LIVE_UPDATE_NOTIFICATION_UPDATE_DOWNLOAD,
                slotName = "update_download",
                smallIconRes = R.drawable.ic_live_update_download,
                title = title,
                text = detail,
                shortCriticalText = shortChip,
                progress = if (verifying) 960 else (clamped * 9).coerceIn(0, 900),
                segments = listOf(
                    FluidProgressSegmentSpec(900, COLOR_UPDATE_DOWNLOAD),
                    FluidProgressSegmentSpec(100, COLOR_MODEL_VERIFY),
                ),
                styledByProgress = true,
                ongoing = true,
                actions = actions,
            )
        }.onFailure { err ->
            Log.w(COORDINATOR_TAG, "onUpdateDownloadProgress failed: ${err.javaClass.simpleName}")
        }
    }

    internal fun onUpdateReadyToInstall(versionName: String, directInstallIntent: Intent?) {
        runCatching {
            ensureSettingsObserved()
            if (!updateDownloadFeatureEnabled || !FluidLiveUpdatePublisher.isPlatformSupported()) return
            val tapIntent = runCatching {
                if (directInstallIntent != null && context.packageManager.canRequestPackageInstalls()) {
                    PendingIntent.getActivity(
                        context,
                        3105,
                        directInstallIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                } else {
                    FluidLiveUpdatePublisher.defaultAppContentIntent(context, 3106)
                }
            }.getOrNull()
            FluidLiveUpdatePublisher.postPromotedProgress(
                context = context,
                notificationId = FLUID_LIVE_UPDATE_NOTIFICATION_UPDATE_DOWNLOAD,
                slotName = "update_ready",
                smallIconRes = R.drawable.ic_live_update_download,
                title = "松果 v$versionName 已就绪",
                text = "点击立即安装更新",
                shortCriticalText = "可安装",
                progress = 1000,
                segments = listOf(FluidProgressSegmentSpec(1000, COLOR_MODEL_VERIFY)),
                styledByProgress = false,
                ongoing = false,
                contentIntent = tapIntent,
            )
            updateReadyDismissJob?.cancel()
            updateReadyDismissJob = scope.launch {
                delay(30_000L)
                FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_UPDATE_DOWNLOAD)
            }
        }.onFailure { err ->
            Log.w(COORDINATOR_TAG, "onUpdateReadyToInstall failed: ${err.javaClass.simpleName}")
        }
    }

    internal fun clearUpdateDownload() {
        updateReadyDismissJob?.cancel()
        FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_UPDATE_DOWNLOAD)
    }

    /**
     * Experimental opt-in short-text lyric capsule on Android 16+.
     * Uses compact promoted notification with real rounded album cover & clean typography
     * (no distracting progress bar or navigation tracker arrow), throttled & deduplicated.
     */
    internal fun onExperimentalLyricLine(
        song: Song,
        lineText: String,
        translation: String?,
        playing: Boolean,
    ) {
        runCatching {
            ensureSettingsObserved()
            if (!playing || !experimentalLyricFeatureEnabled || !FluidLiveUpdatePublisher.isPlatformSupported()) {
                clearExperimentalLyric()
                return
            }
            val cleanLine = lineText.replace('\r', ' ').replace('\n', ' ').trim()
            if (cleanLine.isEmpty()) {
                clearExperimentalLyric()
                return
            }
            val songKey = song.stableKey
            val nowElapsed = SystemClock.elapsedRealtime()
            if (songKey == lastExpLyricSongKey && cleanLine == lastExpLyricText) return
            if (songKey == lastExpLyricSongKey && nowElapsed - lastExpLyricPostElapsedMs < EXPERIMENTAL_LYRIC_MIN_INTERVAL_MS) {
                return
            }
            val subtitle = translation?.trim()?.takeIf { it.isNotEmpty() && !it.equals(cleanLine, ignoreCase = true) }
                ?: listOf(song.title.trim(), song.displayArtist.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
            lastExpLyricSongKey = songKey
            lastExpLyricText = cleanLine
            lastExpLyricSubtitle = subtitle
            lastExpLyricPostElapsedMs = nowElapsed

            if (cachedExpCoverKey != songKey) {
                cachedExpCoverKey = songKey
                cachedExpCoverBitmap = null
                loadExperimentalCoverAsync(song, songKey)
            }
            postExperimentalLyricCard(cleanLine, subtitle, cachedExpCoverBitmap)
        }.onFailure { err ->
            Log.w(COORDINATOR_TAG, "onExperimentalLyricLine failed: ${err.javaClass.simpleName}")
        }
    }

    private fun loadExperimentalCoverAsync(song: Song, expectedKey: String) {
        expCoverLoadJob?.cancel()
        val uri = song.albumArtUri.takeIf { it != Uri.EMPTY } ?: return
        expCoverLoadJob = scope.launch(Dispatchers.IO) {
            val rounded = runCatching {
                val request = ImageRequest.Builder(context)
                    .data(ArtworkRequest(uri))
                    .size(160)
                    .scale(Scale.FILL)
                    .allowHardware(false)
                    .build()
                val result = SingletonImageLoader.get(context).execute(request)
                val drawable = (result as? SuccessResult)?.image?.asDrawable(context.resources)
                val raw = (drawable as? BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled }
                raw?.let { createRoundedCoverBitmap(it, sizePx = 144, radiusPx = 28f) }
            }.getOrNull() ?: return@launch
            if (cachedExpCoverKey == expectedKey && lastExpLyricSongKey == expectedKey && lastExpLyricText.isNotEmpty()) {
                cachedExpCoverBitmap = rounded
                postExperimentalLyricCard(lastExpLyricText, lastExpLyricSubtitle, rounded)
            }
        }
    }

    private fun postExperimentalLyricCard(line: String, subtitle: String, cover: Bitmap?) {
        // ColorOS keeps its proven right-wing 14cp/12vu pill budget; other Android 16+ ROMs use AOSP compact budget.
        val shortChip = formatExperimentalLyricShortChipForDevice(
            line = line,
            isColorOs = SystemIslandCapabilities.isColorOsDevice(),
        )
        FluidLiveUpdatePublisher.postPromotedCompactCard(
            context = context,
            notificationId = FLUID_LIVE_UPDATE_NOTIFICATION_EXPERIMENTAL_LYRIC,
            slotName = "experimental_lyric",
            smallIconRes = R.drawable.ic_live_lyric_capsule,
            title = line,
            text = subtitle,
            shortCriticalText = shortChip,
            largeIcon = cover,
            ongoing = true,
            category = Notification.CATEGORY_STATUS,
            actions = emptyList(),
        )
    }

    private fun createRoundedCoverBitmap(source: Bitmap, sizePx: Int, radiusPx: Float): Bitmap? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0 || sizePx <= 0) return null
        val softwareSource = if (
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            source.config == Bitmap.Config.HARDWARE
        ) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            source
        }
        return try {
            val output = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val rect = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())
            canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            val srcSize = minOf(softwareSource.width, softwareSource.height).coerceAtLeast(1)
            val left = (softwareSource.width - srcSize) / 2
            val top = (softwareSource.height - srcSize) / 2
            canvas.drawBitmap(
                softwareSource,
                Rect(left, top, left + srcSize, top + srcSize),
                Rect(0, 0, sizePx, sizePx),
                paint,
            )
            output
        } catch (_: Throwable) {
            null
        } finally {
            if (softwareSource !== source && !softwareSource.isRecycled) {
                softwareSource.recycle()
            }
        }
    }

    internal fun refreshForAppIconChange() {
        runCatching {
            if (!FluidLiveUpdatePublisher.isPlatformSupported()) return
            if (sleepTimerFeatureEnabled && lastSleepTimerState.isActive) {
                refreshSleepTimerCapsule(lastSleepTimerState)
            }
            if (experimentalLyricFeatureEnabled && lastExpLyricText.isNotEmpty()) {
                postExperimentalLyricCard(lastExpLyricText, lastExpLyricSubtitle, cachedExpCoverBitmap)
            }
        }.onFailure { err ->
            Log.w(COORDINATOR_TAG, "refreshForAppIconChange failed: ${err.javaClass.simpleName}")
        }
    }

    internal fun clearExperimentalLyric() {
        expCoverLoadJob?.cancel()
        expCoverLoadJob = null
        cachedExpCoverKey = null
        cachedExpCoverBitmap = null
        if (lastExpLyricText.isEmpty() && lastExpLyricSongKey.isEmpty()) {
            FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_EXPERIMENTAL_LYRIC)
            return
        }
        lastExpLyricText = ""
        lastExpLyricSubtitle = ""
        lastExpLyricSongKey = ""
        lastExpLyricPostElapsedMs = 0L
        FluidLiveUpdatePublisher.cancel(context, FLUID_LIVE_UPDATE_NOTIFICATION_EXPERIMENTAL_LYRIC)
    }

    private companion object {
        const val COORDINATOR_TAG = "FluidLiveUpdate"
        const val EXPERIMENTAL_LYRIC_MIN_INTERVAL_MS = 1_200L
        val COLOR_SLEEP_ACCENT = Color.parseColor("#5B8C75")
        val COLOR_MODEL_DOWNLOAD = Color.parseColor("#4D79A8")
        val COLOR_MODEL_VERIFY = Color.parseColor("#3E9B6E")
        val COLOR_UPDATE_DOWNLOAD = Color.parseColor("#D96B52")
        val COLOR_LYRIC_ACCENT = Color.parseColor("#6B8F78")
    }
}
