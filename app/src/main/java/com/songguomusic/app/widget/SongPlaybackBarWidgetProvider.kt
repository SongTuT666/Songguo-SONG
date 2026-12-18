package com.songguomusic.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Dedicated 4×1 (and wider n×1) In-App MiniPlayer Pill Bar Widget.
 * Minimum width is 4 columns (250dp) so 3×1 / 2×1 cramped strips are impossible,
 * while stretching horizontally to 5×1 / 6×1 or vertically to 4×2 adapts seamlessly.
 */
@AndroidEntryPoint
class SongPlaybackBarWidgetProvider : AppWidgetProvider() {

    @Inject lateinit var widgetUpdater: SongWidgetUpdater

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        widgetUpdater.requestPlaybackRefresh(appWidgetIds) {
            runCatching { pending.finish() }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        val pending = goAsync()
        widgetUpdater.requestPlaybackRefresh(intArrayOf(appWidgetId)) {
            runCatching { pending.finish() }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        widgetUpdater.onPlaybackWidgetsRemoved(appWidgetIds)
    }
}
