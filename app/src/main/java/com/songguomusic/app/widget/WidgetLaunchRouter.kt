package com.songguomusic.app.widget

import android.content.Intent
import com.songguomusic.app.data.model.MusicSource
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val EXTRA_WIDGET_DESTINATION = "com.songguomusic.app.extra.WIDGET_DESTINATION"
internal const val EXTRA_WIDGET_SOURCE = "com.songguomusic.app.extra.WIDGET_SOURCE"

internal const val WIDGET_DEST_PLAYER = "player"
internal const val WIDGET_DEST_ARCHIVE = "archive"
internal const val WIDGET_DEST_DAILY = "daily"

sealed interface WidgetLaunchDestination {
    data object OpenPlayer : WidgetLaunchDestination
    data object OpenArchive : WidgetLaunchDestination
    data class OpenDailyRecommendation(val source: MusicSource) : WidgetLaunchDestination
}

data class WidgetLaunchEvent(
    val id: Long,
    val destination: WidgetLaunchDestination,
)

/** Parses widget deep-link extras from a launch or newIntent [Intent]. */
internal fun parseWidgetLaunchDestination(intent: Intent?): WidgetLaunchDestination? {
    val dest = intent?.getStringExtra(EXTRA_WIDGET_DESTINATION) ?: return null
    return when (dest) {
        WIDGET_DEST_PLAYER -> WidgetLaunchDestination.OpenPlayer
        WIDGET_DEST_ARCHIVE -> WidgetLaunchDestination.OpenArchive
        WIDGET_DEST_DAILY -> {
            val sourceName = intent.getStringExtra(EXTRA_WIDGET_SOURCE)
            val source = sourceName?.let { n -> MusicSource.entries.firstOrNull { it.name == n } }
                ?: MusicSource.NETEASE
            WidgetLaunchDestination.OpenDailyRecommendation(source)
        }
        else -> null
    }
}

/** Coordinates widget tap deep-links into MainActivity / AppRoot cleanly without touching back-stack history. */
@Singleton
class WidgetLaunchRouter @Inject constructor() {
    private val seq = AtomicLong(0L)
    private val _pending = MutableStateFlow<WidgetLaunchEvent?>(null)
    val pending: StateFlow<WidgetLaunchEvent?> = _pending.asStateFlow()

    fun dispatchFromIntent(intent: Intent?) {
        val destination = parseWidgetLaunchDestination(intent) ?: return
        // Consume the extra on the intent so configuration changes never replay the same deep link.
        intent?.removeExtra(EXTRA_WIDGET_DESTINATION)
        intent?.removeExtra(EXTRA_WIDGET_SOURCE)
        _pending.value = WidgetLaunchEvent(seq.incrementAndGet(), destination)
    }

    fun consume(eventId: Long) {
        val cur = _pending.value
        if (cur != null && cur.id == eventId) {
            _pending.value = null
        }
    }
}
