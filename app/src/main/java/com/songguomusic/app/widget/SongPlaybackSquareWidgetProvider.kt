package com.songguomusic.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Dedicated 2×2 Full-Cover Square Playback Widget:
 * edge-to-edge album artwork background + compact title/lyric + 3 center SoftLiquid controls (Prev / Play-Pause / Next).
 */
@AndroidEntryPoint
class SongPlaybackSquareWidgetProvider : AppWidgetProvider() {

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
