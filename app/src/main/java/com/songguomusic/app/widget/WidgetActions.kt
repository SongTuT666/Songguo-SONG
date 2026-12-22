package com.songguomusic.app.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.DrawableRes
import com.songguomusic.app.MainActivity
import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.actualAudioPluginId
import com.songguomusic.app.data.model.actualAudioSource
import com.songguomusic.app.data.model.isUsingAlternateAudioSource
import com.songguomusic.app.player.PlayMode
import com.songguomusic.app.player.PlaybackService
import com.songguomusic.app.ui.components.transparentMusicSourceResource

internal const val ACTION_WIDGET_PLAY_PAUSE = "com.songguomusic.app.action.WIDGET_PLAY_PAUSE"
internal const val ACTION_WIDGET_PREV = "com.songguomusic.app.action.WIDGET_PREV"
internal const val ACTION_WIDGET_NEXT = "com.songguomusic.app.action.WIDGET_NEXT"
internal const val ACTION_WIDGET_TOGGLE_FAVORITE = "com.songguomusic.app.action.WIDGET_TOGGLE_FAVORITE"
internal const val ACTION_WIDGET_CYCLE_PLAY_MODE = "com.songguomusic.app.action.WIDGET_CYCLE_PLAY_MODE"
internal const val ACTION_WIDGET_PLAY_ROAM = "com.songguomusic.app.action.WIDGET_PLAY_ROAM"
internal const val ACTION_WIDGET_PLAY_HEARTBEAT = "com.songguomusic.app.action.WIDGET_PLAY_HEARTBEAT"

internal const val EXTRA_WIDGET_ACTION_SOURCE = "com.songguomusic.app.extra.WIDGET_ACTION_SOURCE"

internal val ALL_WIDGET_PLAYBACK_ACTIONS: Set<String> = setOf(
    ACTION_WIDGET_PLAY_PAUSE,
    ACTION_WIDGET_PREV,
    ACTION_WIDGET_NEXT,
    ACTION_WIDGET_TOGGLE_FAVORITE,
    ACTION_WIDGET_CYCLE_PLAY_MODE,
    ACTION_WIDGET_PLAY_ROAM,
    ACTION_WIDGET_PLAY_HEARTBEAT,
)

internal fun isWidgetPlaybackAction(action: String?): Boolean =
    action != null && action in ALL_WIDGET_PLAYBACK_ACTIONS

/** Maps [PlayMode] onto the exact in-app Soft Liquid 3D icon resource. */
@DrawableRes
internal fun resolveSoftLiquidPlayModeDrawableRes(mode: PlayMode): Int = when (mode) {
    PlayMode.LIST_LOOP -> R.drawable.soft_liquid_loop_all
    PlayMode.SHUFFLE -> R.drawable.soft_liquid_shuffle
    PlayMode.REPEAT_ONE -> R.drawable.soft_liquid_repeat_one
}

/** Maps a music source onto the app's authentic transparent platform mark drawable. */
@DrawableRes
internal fun resolveWidgetSourceIconRes(source: MusicSource): Int = when (source) {
    MusicSource.NETEASE -> R.drawable.netease_cloud_music_logo
    MusicSource.QQ -> R.drawable.qq_music_mark
    MusicSource.KUGOU -> R.drawable.kugou_music_mark
    MusicSource.QISHUI -> R.drawable.qishui_music_mark
    MusicSource.BODIAN -> R.drawable.bodian_music_mark
    MusicSource.SPOTIFY -> R.drawable.spotify_music_logo
    MusicSource.LOCAL -> R.drawable.local_music_source_mark
    MusicSource.PLUGIN -> R.drawable.local_music_source_mark
}

/** Resolves the platform icon for a playing song, honoring MyGotify / YouTube Music actual source marks. */
@DrawableRes
internal fun resolveWidgetSourceIconRes(song: Song?): Int {
    if (song == null) return R.drawable.local_music_source_mark
    val alternateSource = song.actualAudioSource?.takeIf { song.isUsingAlternateAudioSource }
    if (alternateSource != null) {
        if (alternateSource == MusicSource.PLUGIN) {
            val pid = song.actualAudioPluginId
            if (!pid.isNullOrBlank()) {
                transparentMusicSourceResource("plugin:$pid")?.let { return it }
            }
        }
        return resolveWidgetSourceIconRes(alternateSource)
    }
    if (song.source == MusicSource.PLUGIN) {
        val actualProvider = song.platformData["pluginActualSource"]?.takeIf(String::isNotBlank)
        if (actualProvider.equals("YouTube Music", ignoreCase = true)) {
            return R.drawable.youtube_music_source_mark
        }
        if (actualProvider != null) {
            MusicSource.entries.firstOrNull { it.displayName.equals(actualProvider, ignoreCase = true) }
                ?.let { return resolveWidgetSourceIconRes(it) }
        }
        val pid = song.pluginId ?: song.platformData["pluginId"]
        if (!pid.isNullOrBlank()) {
            transparentMusicSourceResource("plugin:$pid")?.let { return it }
        }
    }
    return resolveWidgetSourceIconRes(song.source)
}

internal data class DiscoveryModeLabels(
    val source: MusicSource,
    val sourceLabel: String,
    val dailyTitle: String,
    val dailySub: String,
    val roamTitle: String,
    val roamShortTitle: String,
    val roamSub: String,
    val heartbeatTitle: String,
    val heartbeatShortTitle: String,
    val heartbeatSub: String,
)

/** Maps any preferred or active browsing source onto its real Discovery quick-action labels. */
internal fun resolveDiscoveryModeLabels(source: MusicSource?): DiscoveryModeLabels {
    val effective = when (source) {
        MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN -> source
        else -> MusicSource.NETEASE
    }
    return when (effective) {
        MusicSource.QQ -> DiscoveryModeLabels(
            source = MusicSource.QQ,
            sourceLabel = "QQ 音乐",
            dailyTitle = "每日推荐",
            dailySub = "今日歌单",
            roamTitle = "QQ 刷歌",
            roamShortTitle = "刷歌",
            roamSub = "随心畅听",
            heartbeatTitle = "猜你喜欢",
            heartbeatShortTitle = "猜你喜欢",
            heartbeatSub = "专属品味",
        )
        MusicSource.KUGOU -> DiscoveryModeLabels(
            source = MusicSource.KUGOU,
            sourceLabel = "酷狗音乐",
            dailyTitle = "每日推荐",
            dailySub = "今日歌单",
            roamTitle = "酷狗刷歌",
            roamShortTitle = "刷歌",
            roamSub = "场景切换",
            heartbeatTitle = "猜你喜欢",
            heartbeatShortTitle = "猜你喜欢",
            heartbeatSub = "专属品味",
        )
        MusicSource.BODIAN -> DiscoveryModeLabels(
            source = MusicSource.BODIAN,
            sourceLabel = "波点音乐",
            dailyTitle = "每日推荐",
            dailySub = "精选推荐",
            roamTitle = "私人推荐",
            roamShortTitle = "私人推荐",
            roamSub = "懂你口味",
            heartbeatTitle = "新鲜探索",
            heartbeatShortTitle = "新鲜探索",
            heartbeatSub = "发现新声",
        )
        else -> DiscoveryModeLabels(
            source = MusicSource.NETEASE,
            sourceLabel = "网易云音乐",
            dailyTitle = "每日推荐",
            dailySub = "今日 30 首",
            roamTitle = "私人漫游",
            roamShortTitle = "漫游",
            roamSub = "无限畅听",
            heartbeatTitle = "心动模式",
            heartbeatShortTitle = "心动",
            heartbeatSub = "专属红心",
        )
    }
}

internal object WidgetPendingIntents {

    fun activityDestination(
        context: Context,
        destination: String,
        requestCode: Int,
        source: MusicSource? = null,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_WIDGET_DESTINATION, destination)
            if (source != null) {
                putExtra(EXTRA_WIDGET_SOURCE, source.name)
            }
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @Suppress("UnsafeOptInUsageError")
    fun playbackServiceAction(
        context: Context,
        action: String,
        requestCode: Int,
        source: MusicSource? = null,
    ): PendingIntent {
        val intent = Intent(context, PlaybackService::class.java).apply {
            this.action = action
            if (source != null) {
                putExtra(EXTRA_WIDGET_ACTION_SOURCE, source.name)
            }
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(context, requestCode, intent, flags)
        } else {
            PendingIntent.getService(context, requestCode, intent, flags)
        }
    }
}
