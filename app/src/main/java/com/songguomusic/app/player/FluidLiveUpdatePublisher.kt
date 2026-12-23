package com.songguomusic.app.player

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.songguomusic.app.R
import com.songguomusic.app.util.AppIconManager
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

internal enum class FluidLivePublishMode {
    PROMOTED_API36,
    STANDARD_FALLBACK,
}

/**
 * Selects whether to attempt Android 16+ Promoted ProgressStyle/Live Update posting or go directly
 * to a standard notification. ColorOS/OPlus devices (and any ROM that has explicitly granted
 * `canPostPromotedNotifications`) try the promoted API first; other OEMs such as vivo/iQOO
 * OriginOS without promoted permission use the standard notification directly to avoid OEM
 * `ProgressStyle` / capsule framework crashes.
 */
internal fun resolveFluidLivePublishMode(
    status: FluidLiveUpdateStatus,
    promotedDegraded: Boolean,
): FluidLivePublishMode = when {
    !status.platformSupported || promotedDegraded -> FluidLivePublishMode.STANDARD_FALLBACK
    status.isColorOsOrOplus || status.canPostPromoted -> FluidLivePublishMode.PROMOTED_API36
    else -> FluidLivePublishMode.STANDARD_FALLBACK
}

/**
 * Executes a promoted Live Update notification post with automatic fallback to a standard
 * notification if the OEM framework throws during building or `NotificationManager.notify()`.
 */
internal inline fun executeFluidLiveNotificationWithFallback(
    initialMode: FluidLivePublishMode,
    onPromotedFailure: (Throwable) -> Unit,
    postPromoted: () -> Boolean,
    postStandard: () -> Boolean,
): Boolean {
    if (initialMode == FluidLivePublishMode.PROMOTED_API36) {
        try {
            return postPromoted()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Throwable) {
            onPromotedFailure(err)
        }
    }
    return try {
        postStandard()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        false
    }
}

internal data class FluidLiveUpdateStatus(
    val platformSupported: Boolean,
    val notificationsEnabled: Boolean,
    val canPostPromoted: Boolean,
    val isColorOsOrOplus: Boolean,
)

internal data class FluidProgressSegmentSpec(
    val length: Int,
    @ColorInt val color: Int,
)

internal data class FluidLiveActionSpec(
    val label: String,
    val pendingIntent: PendingIntent,
)

internal const val FLUID_LIVE_UPDATE_CHANNEL_ID = "song_live_updates"
internal const val FLUID_LIVE_UPDATE_NOTIFICATION_SLEEP_TIMER = 2101
internal const val FLUID_LIVE_UPDATE_NOTIFICATION_MODEL_DOWNLOAD = 2102
internal const val FLUID_LIVE_UPDATE_NOTIFICATION_UPDATE_DOWNLOAD = 2103
internal const val FLUID_LIVE_UPDATE_NOTIFICATION_EXPERIMENTAL_LYRIC = 2104
internal const val FLUID_LIVE_UPDATE_NOTIFICATION_DESKTOP_LYRICS_LOCK = 2108

internal const val FLUID_ACTION_SLEEP_EXTEND_15M = "com.songguomusic.app.action.FLUID_SLEEP_EXTEND_15M"
internal const val FLUID_ACTION_SLEEP_CANCEL = "com.songguomusic.app.action.FLUID_SLEEP_CANCEL"
internal const val FLUID_ACTION_MODEL_CANCEL = "com.songguomusic.app.action.FLUID_MODEL_CANCEL"
internal const val FLUID_ACTION_UPDATE_CANCEL = "com.songguomusic.app.action.FLUID_UPDATE_CANCEL"
internal const val FLUID_ACTION_LYRIC_CAPSULE_CLOSE = "com.songguomusic.app.action.FLUID_LYRIC_CAPSULE_CLOSE"
internal const val FLUID_ACTION_DESKTOP_LYRICS_UNLOCK = "com.songguomusic.app.action.DESKTOP_LYRICS_UNLOCK"
internal const val FLUID_ACTION_DESKTOP_LYRICS_CLOSE = "com.songguomusic.app.action.DESKTOP_LYRICS_CLOSE"

private const val FLUID_TAG = "FluidLiveUpdate"
private const val REQUEST_PROMOTED_ONGOING_EXTRA = "android.requestPromotedOngoing"
private const val ACTION_PROMOTION_SETTINGS_FALLBACK = "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS"

internal const val SLEEP_TIMER_PROGRESS_SCALE = 1000
internal const val MODEL_PROGRESS_SCALE = 1000
internal const val MODEL_DOWNLOAD_SEGMENT_WEIGHT = 880
internal const val MODEL_VERIFY_SEGMENT_WEIGHT = 120

/** Formats concise chip text for the sleep-timer Fluid Cloud / Live Update pill (<= 8 chars). */
internal fun formatSleepTimerShortChip(remainingMs: Long, waitingForTrackEnd: Boolean): String {
    if (waitingForTrackEnd) return "本曲后停"
    val safeSec = ((remainingMs.coerceAtLeast(0L) + 999L) / 1_000L).toInt()
    if (safeSec <= 0) return "即将停止"
    if (safeSec < 60) return "${safeSec}秒"
    val totalMinutes = (safeSec + 59) / 60
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) {
        if (minutes == 0) "${hours}小时" else "${hours}h${minutes}m"
    } else {
        "${totalMinutes}分"
    }
}

/** Computes remaining progress (0..1000) for the sleep timer ProgressStyle bar. */
internal fun computeSleepTimerProgress(
    endEpochMs: Long?,
    durationMinutes: Int?,
    nowMs: Long,
    waitingForTrackEnd: Boolean,
): Int {
    if (waitingForTrackEnd) return SLEEP_TIMER_PROGRESS_SCALE
    val end = endEpochMs ?: return 0
    val totalMs = ((durationMinutes ?: 15).coerceAtLeast(1)) * 60_000L
    val remainingMs = (end - nowMs).coerceIn(0L, totalMs)
    return ((remainingMs * SLEEP_TIMER_PROGRESS_SCALE) / totalMs)
        .toInt()
        .coerceIn(0, SLEEP_TIMER_PROGRESS_SCALE)
}

/** Formats concise chip text for model/update download capsules. */
internal fun formatDownloadShortChip(
    prefix: String,
    percent: Int,
    verifying: Boolean,
    completed: Boolean,
): String = when {
    completed -> if (prefix == "更新") "可安装" else "${prefix}就绪"
    verifying -> "${prefix}校验"
    percent in 0..100 -> "$prefix ${percent}%"
    else -> "${prefix}中"
}

/**
 * Maps a two-phase AI resource task onto a 1000-unit ProgressStyle scale:
 * Segment 1 = download (0..880), Segment 2 = verify/convert (880..1000).
 */
internal fun computeTwoStageModelProgress(percent: Int, verifying: Boolean): Int {
    val clamped = percent.coerceIn(0, 100)
    return if (!verifying) {
        (clamped * MODEL_DOWNLOAD_SEGMENT_WEIGHT / 100).coerceIn(0, MODEL_DOWNLOAD_SEGMENT_WEIGHT)
    } else {
        val verifyUnits = if (percent in 0..100) {
            clamped * MODEL_VERIFY_SEGMENT_WEIGHT / 100
        } else {
            MODEL_VERIFY_SEGMENT_WEIGHT / 2
        }
        (MODEL_DOWNLOAD_SEGMENT_WEIGHT + verifyUnits).coerceIn(MODEL_DOWNLOAD_SEGMENT_WEIGHT, MODEL_PROGRESS_SCALE)
    }
}

/**
 * Truncates a lyric line safely by Unicode code points & visual width (CJK/wide = 2 units,
 * Latin/ASCII = 1 unit) so both Chinese and English lyrics fill the Fluid Cloud pill cleanly
 * without premature truncation or splitting UTF-16 surrogate pairs.
 */
internal fun formatExperimentalLyricShortChip(
    line: String,
    maxCodePoints: Int = 14,
    maxVisualUnits: Int = maxCodePoints.coerceAtLeast(2) * 2,
): String {
    val cleaned = line.replace('\r', ' ').replace('\n', ' ').trim().replace(Regex("\\s+"), " ")
    if (cleaned.isEmpty() || maxCodePoints <= 0) return ""
    val visualBudget = maxVisualUnits.coerceAtLeast(4)
    val out = StringBuilder(cleaned.length)
    var usedUnits = 0
    var usedCp = 0
    var idx = 0
    var truncated = false
    while (idx < cleaned.length) {
        val cp = cleaned.codePointAt(idx)
        val charCount = Character.charCount(cp)
        val width = if (cp <= 0x00FF) 1 else 2
        val nextUnits = usedUnits + width
        val nextCp = usedCp + 1
        if (nextUnits > visualBudget || nextCp > maxCodePoints) {
            truncated = true
            break
        }
        out.appendCodePoint(cp)
        usedUnits = nextUnits
        usedCp = nextCp
        idx += charCount
    }
    if (!truncated) return out.toString()
    // Reserve 2 visual units for ellipsis when truncated so right-wing text never clips mid-glyph
    var trimmed = out.toString().trimEnd()
    var trimmedUnits = 0
    run {
        var i = 0
        while (i < trimmed.length) {
            val cp = trimmed.codePointAt(i)
            trimmedUnits += if (cp <= 0x00FF) 1 else 2
            i += Character.charCount(cp)
        }
    }
    while (trimmed.isNotEmpty() &&
        (trimmed.codePointCount(0, trimmed.length) >= maxCodePoints || trimmedUnits > visualBudget - 2)
    ) {
        val lastOffset = trimmed.offsetByCodePoints(trimmed.length, -1)
        val removedCp = trimmed.codePointAt(lastOffset)
        trimmedUnits -= if (removedCp <= 0x00FF) 1 else 2
        trimmed = trimmed.substring(0, lastOffset).trimEnd()
    }
    return if (trimmed.isEmpty()) "…" else "$trimmed…"
}

/**
 * Formats experimental lyric pill text respecting each ROM's status-bar chip budget:
 * - ColorOS 16+ right-wing camera-split pill keeps its proven 14 code points / 12 visual units budget.
 * - Other Android 16+ ROMs (OriginOS 6, HyperOS 3, MagicOS 10, One UI 8, Pixel) adhere to the
 *   AOSP `shortCriticalText` compact chip guideline (<= 7 code points / 10 visual units).
 */
internal fun formatExperimentalLyricShortChipForDevice(
    line: String,
    isColorOs: Boolean,
): String = if (isColorOs) {
    formatExperimentalLyricShortChip(line, maxCodePoints = 14, maxVisualUnits = 12)
} else {
    formatExperimentalLyricShortChip(line, maxCodePoints = 7, maxVisualUnits = 10)
}

/**
 * Native Android 16+ / ColorOS 16+ Live Updates capsule publisher using 100% public SDK APIs.
 * Enforces ColorOS/OPlus `ProgressStyle` requirements (derived from FluidCapsule experience)
 * and safely no-ops on API < 36.
 */
internal object FluidLiveUpdatePublisher {
    private val loggedProbeKeys = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var promotedProgressDegraded = false
    @Volatile private var promotedCompactDegraded = false

    fun isPlatformSupported(): Boolean = Build.VERSION.SDK_INT >= 36

    fun inspectStatus(context: Context): FluidLiveUpdateStatus = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java)
        val postGranted = if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val notifEnabled = postGranted && (nm?.areNotificationsEnabled() == true)
        val supported = isPlatformSupported()
        val canPromote = if (supported && nm != null) {
            runCatching { checkCanPostPromotedApi36(nm) }.getOrDefault(false)
        } else {
            false
        }
        FluidLiveUpdateStatus(
            platformSupported = supported,
            notificationsEnabled = notifEnabled,
            canPostPromoted = canPromote,
            isColorOsOrOplus = SystemIslandCapabilities.isColorOsDevice(),
        )
    }.getOrElse { err ->
        Log.w(FLUID_TAG, "inspectStatus failed: ${err.javaClass.simpleName}")
        FluidLiveUpdateStatus(
            platformSupported = isPlatformSupported(),
            notificationsEnabled = false,
            canPostPromoted = false,
            isColorOsOrOplus = runCatching { SystemIslandCapabilities.isColorOsDevice() }.getOrDefault(false),
        )
    }

    /** Opens Android 16+ "Live Updates / Fluid Cloud" per-app authorization page with safe fallbacks. */
    fun openPromotionSettingsIntent(context: Context): Intent {
        val pm = context.packageManager
        val pkg = context.packageName
        if (Build.VERSION.SDK_INT >= 36) {
            val promoIntent = Intent(ACTION_PROMOTION_SETTINGS_FALLBACK).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { promoIntent.resolveActivity(pm) != null }.getOrDefault(false)) {
                return promoIntent
            }
        }
        val notifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { notifIntent.resolveActivity(pm) != null }.getOrDefault(false)) {
            return notifIntent
        }
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", pkg, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Launches the best reachable promotion/notification settings screen without crashing on OEMs
     * where `APP_NOTIFICATION_PROMOTION_SETTINGS` resolves in PackageManager yet throws
     * `SecurityException` on `startActivity()`.
     */
    fun openPromotionSettings(context: Context): Boolean {
        val pkg = context.packageName
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= 36) {
                add(
                    Intent(ACTION_PROMOTION_SETTINGS_FALLBACK).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
            }
            add(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
            add(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", pkg, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
        }
        for (candidate in candidates) {
            val launched = runCatching {
                context.startActivity(candidate)
                true
            }.getOrDefault(false)
            if (launched) return true
        }
        return false
    }

    private fun isSafeNotificationBitmap(bitmap: Bitmap?): Boolean {
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || bitmap.config != Bitmap.Config.HARDWARE
    }

    fun ensureChannel(context: Context) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(FLUID_LIVE_UPDATE_CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                FLUID_LIVE_UPDATE_CHANNEL_ID,
                "实况通知与流体云",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "睡眠定时、AI 模型与更新下载及实验性实况胶囊"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }.onFailure { err ->
            Log.w(FLUID_TAG, "ensureChannel failed: ${err.javaClass.simpleName}")
        }
    }

    @SuppressLint("MissingPermission")
    fun postPromotedProgress(
        context: Context,
        notificationId: Int,
        slotName: String,
        @DrawableRes smallIconRes: Int,
        title: String,
        text: String,
        shortCriticalText: String,
        progress: Int,
        segments: List<FluidProgressSegmentSpec>,
        styledByProgress: Boolean = true,
        ongoing: Boolean = true,
        category: String = Notification.CATEGORY_PROGRESS,
        countdownEndEpochMs: Long? = null,
        largeIcon: Bitmap? = null,
        @DrawableRes trackerIconRes: Int? = R.drawable.ic_live_tracker_dot,
        contentIntent: PendingIntent? = null,
        actions: List<FluidLiveActionSpec> = emptyList(),
    ): Boolean = try {
        if (!isPlatformSupported()) {
            false
        } else {
            val status = inspectStatus(context)
            val nm = context.getSystemService(NotificationManager::class.java)
            if (!status.notificationsEnabled || nm == null) {
                false
            } else {
                ensureChannel(context)
                val safeTitle = title.trim().ifEmpty { context.getString(R.string.app_name) }
                val safeText = text.trim()
                val safeShort = shortCriticalText.trim().takeIf { it.isNotEmpty() }
                val resolvedContentIntent = contentIntent ?: defaultAppContentIntentOrNull(context, notificationId)
                val mode = resolveFluidLivePublishMode(status, promotedProgressDegraded)
                executeFluidLiveNotificationWithFallback(
                    initialMode = mode,
                    onPromotedFailure = { err ->
                        promotedProgressDegraded = true
                        Log.w(
                            FLUID_TAG,
                            "promoted progress failed slot=$slotName, degrading to standard: ${err.javaClass.simpleName}",
                        )
                    },
                    postPromoted = {
                        val notification = buildPromotedApi36(
                            context = context,
                            smallIconRes = smallIconRes,
                            title = safeTitle,
                            text = safeText,
                            shortCriticalText = safeShort,
                            progress = progress,
                            segments = segments,
                            styledByProgress = styledByProgress,
                            ongoing = ongoing,
                            category = category,
                            countdownEndEpochMs = countdownEndEpochMs,
                            largeIcon = largeIcon,
                            trackerIconRes = trackerIconRes,
                            contentIntent = resolvedContentIntent,
                            actions = actions,
                        )
                        val promotable = runCatching { hasPromotableCharacteristicsApi36(notification) }.getOrDefault(false)
                        if (loggedProbeKeys.add("$slotName:${status.canPostPromoted}:$promotable")) {
                            Log.i(
                                FLUID_TAG,
                                "slot=$slotName sdk=${Build.VERSION.SDK_INT} targetSdk=${context.applicationInfo.targetSdkVersion} " +
                                    "colorOs=${status.isColorOsOrOplus} canPostPromoted=${status.canPostPromoted} " +
                                    "hasPromotableCharacteristics=$promotable ongoing=$ongoing",
                            )
                        }
                        nm.notify(notificationId, notification)
                        promotable
                    },
                    postStandard = {
                        val fallback = buildStandardProgressFallback(
                            context = context,
                            smallIconRes = smallIconRes,
                            title = safeTitle,
                            text = safeText,
                            progress = progress,
                            segments = segments,
                            ongoing = ongoing,
                            category = category,
                            countdownEndEpochMs = countdownEndEpochMs,
                            largeIcon = largeIcon,
                            contentIntent = resolvedContentIntent,
                            actions = actions,
                        )
                        if (loggedProbeKeys.add("$slotName:standard:${status.isColorOsOrOplus}:$promotedProgressDegraded")) {
                            Log.i(
                                FLUID_TAG,
                                "slot=$slotName style=standard_fallback sdk=${Build.VERSION.SDK_INT} " +
                                    "colorOs=${status.isColorOsOrOplus} degraded=$promotedProgressDegraded",
                            )
                        }
                        nm.notify(notificationId, fallback)
                        false
                    },
                )
            }
        }
    } catch (err: Throwable) {
        Log.w(FLUID_TAG, "post failed slot=$slotName: ${err.javaClass.simpleName}")
        false
    }

    /**
     * Posts a compact promoted Live Update card WITHOUT a progress bar (ideal for live status /
     * experimental lyric cards so ColorOS renders a clean compact card with real cover artwork
     * instead of a misleading navigation/delivery progress bar).
     */
    @SuppressLint("MissingPermission")
    fun postPromotedCompactCard(
        context: Context,
        notificationId: Int,
        slotName: String,
        @DrawableRes smallIconRes: Int,
        title: String,
        text: String,
        shortCriticalText: String,
        largeIcon: Bitmap? = null,
        ongoing: Boolean = true,
        category: String = Notification.CATEGORY_STATUS,
        contentIntent: PendingIntent? = null,
        actions: List<FluidLiveActionSpec> = emptyList(),
    ): Boolean = try {
        if (!isPlatformSupported()) {
            false
        } else {
            val status = inspectStatus(context)
            val nm = context.getSystemService(NotificationManager::class.java)
            if (!status.notificationsEnabled || nm == null) {
                false
            } else {
                ensureChannel(context)
                val safeTitle = title.trim().ifEmpty { context.getString(R.string.app_name) }
                val safeText = text.trim()
                val safeShort = shortCriticalText.trim().takeIf { it.isNotEmpty() }
                val resolvedContentIntent = contentIntent ?: defaultAppContentIntentOrNull(context, notificationId)
                val mode = resolveFluidLivePublishMode(status, promotedCompactDegraded)
                executeFluidLiveNotificationWithFallback(
                    initialMode = mode,
                    onPromotedFailure = { err ->
                        promotedCompactDegraded = true
                        Log.w(
                            FLUID_TAG,
                            "promoted compact failed slot=$slotName, degrading to standard: ${err.javaClass.simpleName}",
                        )
                    },
                    postPromoted = {
                        val notification = buildPromotedCompactApi36(
                            context = context,
                            smallIconRes = smallIconRes,
                            title = safeTitle,
                            text = safeText,
                            shortCriticalText = safeShort,
                            largeIcon = largeIcon,
                            ongoing = ongoing,
                            category = category,
                            contentIntent = resolvedContentIntent,
                            actions = actions,
                        )
                        val promotable = runCatching { hasPromotableCharacteristicsApi36(notification) }.getOrDefault(false)
                        if (loggedProbeKeys.add("$slotName:compact:${status.canPostPromoted}:$promotable")) {
                            Log.i(
                                FLUID_TAG,
                                "slot=$slotName style=compact sdk=${Build.VERSION.SDK_INT} targetSdk=${context.applicationInfo.targetSdkVersion} " +
                                    "colorOs=${status.isColorOsOrOplus} canPostPromoted=${status.canPostPromoted} " +
                                    "hasPromotableCharacteristics=$promotable ongoing=$ongoing hasCover=${largeIcon != null}",
                            )
                        }
                        nm.notify(notificationId, notification)
                        promotable
                    },
                    postStandard = {
                        val fallback = buildStandardCompactFallback(
                            context = context,
                            smallIconRes = smallIconRes,
                            title = safeTitle,
                            text = safeText,
                            largeIcon = largeIcon,
                            ongoing = ongoing,
                            category = category,
                            contentIntent = resolvedContentIntent,
                            actions = actions,
                        )
                        nm.notify(notificationId, fallback)
                        false
                    },
                )
            }
        }
    } catch (err: Throwable) {
        Log.w(FLUID_TAG, "post compact failed slot=$slotName: ${err.javaClass.simpleName}")
        false
    }

    fun cancel(context: Context, notificationId: Int) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.cancel(notificationId)
        }
    }

    fun defaultAppContentIntent(context: Context, requestCode: Int): PendingIntent =
        AppIconManager.createLaunchPendingIntent(context, requestCode)

    private fun defaultAppContentIntentOrNull(context: Context, requestCode: Int): PendingIntent? =
        runCatching { defaultAppContentIntent(context, requestCode) }.getOrNull()

    fun actionBroadcastIntent(context: Context, action: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, FluidLiveUpdateActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun actionBroadcastIntentOrNull(context: Context, action: String, requestCode: Int): PendingIntent? =
        runCatching { actionBroadcastIntent(context, action, requestCode) }.getOrNull()

    @RequiresApi(36)
    private fun checkCanPostPromotedApi36(nm: NotificationManager): Boolean =
        nm.canPostPromotedNotifications()

    @RequiresApi(36)
    private fun hasPromotableCharacteristicsApi36(notification: Notification): Boolean =
        notification.hasPromotableCharacteristics()

    @RequiresApi(36)
    private fun buildPromotedApi36(
        context: Context,
        @DrawableRes smallIconRes: Int,
        title: String,
        text: String,
        shortCriticalText: String?,
        progress: Int,
        segments: List<FluidProgressSegmentSpec>,
        styledByProgress: Boolean,
        ongoing: Boolean,
        category: String,
        countdownEndEpochMs: Long?,
        largeIcon: Bitmap?,
        @DrawableRes trackerIconRes: Int?,
        contentIntent: PendingIntent?,
        actions: List<FluidLiveActionSpec>,
    ): Notification {
        val safeSegments = segments.filter { it.length > 0 }.ifEmpty {
            listOf(FluidProgressSegmentSpec(100, Color.parseColor("#3E7B54")))
        }
        val totalLength = safeSegments.sumOf { it.length }.coerceAtLeast(1)
        val clampedProgress = progress.coerceIn(0, totalLength)

        val style = Notification.ProgressStyle()
            .setStyledByProgress(styledByProgress)
            .setProgress(clampedProgress)
        if (trackerIconRes != null) {
            runCatching {
                style.setProgressTrackerIcon(Icon.createWithResource(context, trackerIconRes))
            }
        }
        safeSegments.forEach { seg ->
            style.addProgressSegment(
                Notification.ProgressStyle.Segment(seg.length).setColor(seg.color),
            )
        }

        val activeIcon = AppIconManager.selectedIcon(context)
        val isColorOs = SystemIslandCapabilities.isColorOsDevice()
        val extras = Bundle().apply {
            if (ongoing) putBoolean(REQUEST_PROMOTED_ONGOING_EXTRA, true)
            AppIconManager.applyOemNotificationExtras(context, this, activeIcon)
        }
        val smallIcon = Icon.createWithResource(
            context,
            if (isColorOs) activeIcon.mipmapRes else smallIconRes,
        )
        val actionIcon = Icon.createWithResource(context, smallIconRes)
        val effectiveLargeIcon = if (isSafeNotificationBitmap(largeIcon)) {
            largeIcon
        } else {
            AppIconManager.cachedNotificationBadgeBitmap(context, activeIcon, sizePx = 144)
        }

        val builder = Notification.Builder(context, FLUID_LIVE_UPDATE_CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(category)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setStyle(style)
            .addExtras(extras)
        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }

        if (isSafeNotificationBitmap(effectiveLargeIcon)) {
            builder.setLargeIcon(effectiveLargeIcon)
        }
        if (ongoing) {
            builder.setRequestPromotedOngoing(true)
        }
        if (shortCriticalText != null) {
            builder.setShortCriticalText(shortCriticalText)
        }
        if (countdownEndEpochMs != null && countdownEndEpochMs > 0L) {
            builder.setWhen(countdownEndEpochMs)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        } else {
            builder.setShowWhen(false)
        }
        actions.take(3).forEach { act ->
            builder.addAction(
                Notification.Action.Builder(actionIcon, act.label, act.pendingIntent).build(),
            )
        }
        return builder.build()
    }

    @RequiresApi(36)
    private fun buildPromotedCompactApi36(
        context: Context,
        @DrawableRes smallIconRes: Int,
        title: String,
        text: String,
        shortCriticalText: String?,
        largeIcon: Bitmap?,
        ongoing: Boolean,
        category: String,
        contentIntent: PendingIntent?,
        actions: List<FluidLiveActionSpec>,
    ): Notification {
        val activeIcon = AppIconManager.selectedIcon(context)
        val isColorOs = SystemIslandCapabilities.isColorOsDevice()
        val extras = Bundle().apply {
            if (ongoing) putBoolean(REQUEST_PROMOTED_ONGOING_EXTRA, true)
            AppIconManager.applyOemNotificationExtras(context, this, activeIcon)
        }
        val smallIcon = Icon.createWithResource(
            context,
            if (isColorOs) activeIcon.mipmapRes else smallIconRes,
        )
        val actionIcon = Icon.createWithResource(context, smallIconRes)
        val effectiveLargeIcon = if (isSafeNotificationBitmap(largeIcon)) {
            largeIcon
        } else {
            AppIconManager.cachedNotificationBadgeBitmap(context, activeIcon, sizePx = 144)
        }
        val builder = Notification.Builder(context, FLUID_LIVE_UPDATE_CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(category)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setShowWhen(false)
            .addExtras(extras)
        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }

        if (isSafeNotificationBitmap(effectiveLargeIcon)) {
            builder.setLargeIcon(effectiveLargeIcon)
        }
        if (ongoing) {
            builder.setRequestPromotedOngoing(true)
        }
        if (shortCriticalText != null) {
            builder.setShortCriticalText(shortCriticalText)
        }
        actions.take(2).forEach { act ->
            builder.addAction(
                Notification.Action.Builder(actionIcon, act.label, act.pendingIntent).build(),
            )
        }
        return builder.build()
    }

    /**
     * Standard ongoing/progress notification using only rock-solid Android framework APIs
     * (no `ProgressStyle`, no promoted request flags, no tracker icon, non-null action icons)
     * so OEM ROMs like iQOO/vivo OriginOS 6 never crash when sleep timer or downloads run.
     */
    private fun buildStandardProgressFallback(
        context: Context,
        @DrawableRes smallIconRes: Int,
        title: String,
        text: String,
        progress: Int,
        segments: List<FluidProgressSegmentSpec>,
        ongoing: Boolean,
        category: String,
        countdownEndEpochMs: Long?,
        largeIcon: Bitmap?,
        contentIntent: PendingIntent?,
        actions: List<FluidLiveActionSpec>,
    ): Notification {
        val totalLength = segments.filter { it.length > 0 }.sumOf { it.length }.coerceAtLeast(100)
        val clampedProgress = progress.coerceIn(0, totalLength)
        val activeIcon = AppIconManager.selectedIcon(context)
        val isColorOs = SystemIslandCapabilities.isColorOsDevice()
        val extras = Bundle().apply {
            AppIconManager.applyOemNotificationExtras(context, this, activeIcon)
        }
        val smallIcon = Icon.createWithResource(
            context,
            if (isColorOs) activeIcon.mipmapRes else smallIconRes,
        )
        val actionIcon = Icon.createWithResource(context, smallIconRes)
        val effectiveLargeIcon = if (isSafeNotificationBitmap(largeIcon)) {
            largeIcon
        } else {
            AppIconManager.cachedNotificationBadgeBitmap(context, activeIcon, sizePx = 144)
        }
        val builder = Notification.Builder(context, FLUID_LIVE_UPDATE_CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(category)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setProgress(totalLength, clampedProgress, false)
            .addExtras(extras)
        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }
        if (isSafeNotificationBitmap(effectiveLargeIcon)) {
            builder.setLargeIcon(effectiveLargeIcon)
        }
        if (countdownEndEpochMs != null && countdownEndEpochMs > 0L) {
            builder.setWhen(countdownEndEpochMs)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        } else {
            builder.setShowWhen(false)
        }
        actions.take(3).forEach { act ->
            builder.addAction(
                Notification.Action.Builder(actionIcon, act.label, act.pendingIntent).build(),
            )
        }
        return builder.build()
    }

    private fun buildStandardCompactFallback(
        context: Context,
        @DrawableRes smallIconRes: Int,
        title: String,
        text: String,
        largeIcon: Bitmap?,
        ongoing: Boolean,
        category: String,
        contentIntent: PendingIntent?,
        actions: List<FluidLiveActionSpec>,
    ): Notification {
        val activeIcon = AppIconManager.selectedIcon(context)
        val isColorOs = SystemIslandCapabilities.isColorOsDevice()
        val extras = Bundle().apply {
            AppIconManager.applyOemNotificationExtras(context, this, activeIcon)
        }
        val smallIcon = Icon.createWithResource(
            context,
            if (isColorOs) activeIcon.mipmapRes else smallIconRes,
        )
        val actionIcon = Icon.createWithResource(context, smallIconRes)
        val effectiveLargeIcon = if (isSafeNotificationBitmap(largeIcon)) {
            largeIcon
        } else {
            AppIconManager.cachedNotificationBadgeBitmap(context, activeIcon, sizePx = 144)
        }
        val builder = Notification.Builder(context, FLUID_LIVE_UPDATE_CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(category)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setShowWhen(false)
            .addExtras(extras)
        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }
        if (isSafeNotificationBitmap(effectiveLargeIcon)) {
            builder.setLargeIcon(effectiveLargeIcon)
        }
        actions.take(2).forEach { act ->
            builder.addAction(
                Notification.Action.Builder(actionIcon, act.label, act.pendingIntent).build(),
            )
        }
        return builder.build()
    }
}
