package com.songguomusic.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Dedicated 4×4 Five-Week Listening Calendar Wall widget entry (also resizable down to 4×2). */
@AndroidEntryPoint
class SongListeningWallLargeWidgetProvider : AppWidgetProvider() {

    @Inject lateinit var widgetUpdater: SongWidgetUpdater

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        widgetUpdater.requestListeningWallRefresh(appWidgetIds) {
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
        widgetUpdater.requestListeningWallRefresh(intArrayOf(appWidgetId)) {
            runCatching { pending.finish() }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        widgetUpdater.onListeningWallWidgetsRemoved(appWidgetIds)
    }
}
