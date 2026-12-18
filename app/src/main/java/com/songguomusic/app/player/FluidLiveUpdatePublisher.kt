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
import com.songguomusic.app.MainActivity
import com.songguomusic.app.R
import java.util.concurrent.ConcurrentHashMap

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

internal const val FLUID_ACTION_SLEEP_EXTEND_15M = "com.songguomusic.app.action.FLUID_SLEEP_EXTEND_15M"
internal const val FLUID_ACTION_SLEEP_CANCEL = "com.songguomusic.app.action.FLUID_SLEEP_CANCEL"
internal const val FLUID_ACTION_MODEL_CANCEL = "com.songguomusic.app.action.FLUID_MODEL_CANCEL"
internal const val FLUID_ACTION_UPDATE_CANCEL = "com.songguomusic.app.action.FLUID_UPDATE_CANCEL"
internal const val FLUID_ACTION_LYRIC_CAPSULE_CLOSE = "com.songguomusic.app.action.FLUID_LYRIC_CAPSULE_CLOSE"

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
 * Native Android 16+ / ColorOS 16+ Live Updates capsule publisher using 100% public SDK APIs.
 * Enforces ColorOS/OPlus `ProgressStyle` requirements (derived from FluidCapsule experience)
 * and safely no-ops on API < 36.
 */
internal object FluidLiveUpdatePublisher {
    private val loggedProbeKeys = ConcurrentHashMap.newKeySet<String>()

    fun isPlatformSupported(): Boolean = Build.VERSION.SDK_INT >= 36

    fun inspectStatus(context: Context): FluidLiveUpdateStatus {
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
        return FluidLiveUpdateStatus(
            platformSupported = supported,
            notificationsEnabled = notifEnabled,
            canPostPromoted = canPromote,
            isColorOsOrOplus = SystemIslandCapabilities.isColorOsDevice(),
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
            if (promoIntent.resolveActivity(pm) != null) return promoIntent
        }
        val notifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (notifIntent.resolveActivity(pm) != null) return notifIntent
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", pkg, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun ensureChannel(context: Context) {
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
    ): Boolean {
        if (!isPlatformSupported()) return false
        val status = inspectStatus(context)
        if (!status.notificationsEnabled) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        ensureChannel(context)

        val safeTitle = title.trim().ifEmpty { context.getString(R.string.app_name) }
        val safeShort = shortCriticalText.trim().takeIf { it.isNotEmpty() }
        val resolvedContentIntent = contentIntent ?: defaultAppContentIntent(context, notificationId)
        val notification = buildPromotedApi36(
            context = context,
            smallIconRes = smallIconRes,
            title = safeTitle,
            text = text.trim(),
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
        return runCatching {
            nm.notify(notificationId, notification)
            promotable
        }.onFailure { err ->
            Log.w(FLUID_TAG, "post failed slot=$slotName: ${err.javaClass.simpleName}")
        }.getOrDefault(false)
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
    ): Boolean {
        if (!isPlatformSupported()) return false
        val status = inspectStatus(context)
        if (!status.notificationsEnabled) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        ensureChannel(context)

        val safeTitle = title.trim().ifEmpty { context.getString(R.string.app_name) }
        val safeShort = shortCriticalText.trim().takeIf { it.isNotEmpty() }
        val resolvedContentIntent = contentIntent ?: defaultAppContentIntent(context, notificationId)
        val notification = buildPromotedCompactApi36(
            context = context,
            smallIconRes = smallIconRes,
            title = safeTitle,
            text = text.trim(),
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
        return runCatching {
            nm.notify(notificationId, notification)
            promotable
        }.onFailure { err ->
            Log.w(FLUID_TAG, "post compact failed slot=$slotName: ${err.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    fun cancel(context: Context, notificationId: Int) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(notificationId) }
    }

    fun defaultAppContentIntent(context: Context, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun actionBroadcastIntent(context: Context, action: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, FluidLiveUpdateActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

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
        contentIntent: PendingIntent,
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
            style.setProgressTrackerIcon(Icon.createWithResource(context, trackerIconRes))
        }
        safeSegments.forEach { seg ->
            style.addProgressSegment(
                Notification.ProgressStyle.Segment(seg.length).setColor(seg.color),
            )
        }

        val extras = Bundle().apply {
            if (ongoing) putBoolean(REQUEST_PROMOTED_ONGOING_EXTRA, true)
        }

        val builder = Notification.Builder(context, FLUID_LIVE_UPDATE_CHANNEL_ID)
            .setSmallIcon(Icon.createWithResource(context, smallIconRes))
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setCategory(category)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setStyle(style)
            .addExtras(extras)

        if (largeIcon != null && !largeIcon.isRecycled) {
            builder.setLargeIcon(largeIcon)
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
                Notification.Action.Builder(null, act.label, act.pendingIntent).build(),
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
        contentIntent: PendingIntent,
        actions: List<FluidLiveActionSpec>,
    ): Notification {
        val extras = Bundle().apply {
            if (ongoing) putBoolean(REQUEST_PROMOTED_ONGOING_EXTRA, true)
        }
        val builder = Notification.Builder(context, FLUID_LIVE_UPDATE_CHANNEL_ID)
            .setSmallIcon(Icon.createWithResource(context, smallIconRes))
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setCategory(category)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setShowWhen(false)
            .addExtras(extras)

        if (largeIcon != null && !largeIcon.isRecycled) {
            builder.setLargeIcon(largeIcon)
        }
        if (ongoing) {
            builder.setRequestPromotedOngoing(true)
        }
        if (shortCriticalText != null) {
            builder.setShortCriticalText(shortCriticalText)
        }
        actions.take(2).forEach { act ->
            builder.addAction(
                Notification.Action.Builder(null, act.label, act.pendingIntent).build(),
            )
        }
        return builder.build()
    }
}
