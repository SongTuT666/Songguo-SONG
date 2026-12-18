package com.songguomusic.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Dedicated 2×2 Compact Discovery quick-launch widget entry (also resizable up to 4×2). */
@AndroidEntryPoint
class SongDiscoveryCompactWidgetProvider : AppWidgetProvider() {

    @Inject lateinit var widgetUpdater: SongWidgetUpdater

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        widgetUpdater.requestDiscoveryRefresh(appWidgetIds) {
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
        widgetUpdater.requestDiscoveryRefresh(intArrayOf(appWidgetId)) {
            runCatching { pending.finish() }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        widgetUpdater.onDiscoveryWidgetsRemoved(appWidgetIds)
    }
}
