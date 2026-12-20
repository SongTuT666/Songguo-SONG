package com.songguomusic.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

abstract class BaseSongWidgetProvider : AppWidgetProvider() {

    protected enum class Family {
        PLAYBACK,
        LISTENING_WALL,
        DISCOVERY,
    }

    protected abstract val family: Family
    abstract val widgetUpdater: SongWidgetUpdater

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        dispatchRefresh(appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        dispatchRefresh(intArrayOf(appWidgetId))
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        when (family) {
            Family.PLAYBACK -> widgetUpdater.onPlaybackWidgetsRemoved(appWidgetIds)
            Family.LISTENING_WALL -> widgetUpdater.onListeningWallWidgetsRemoved(appWidgetIds)
            Family.DISCOVERY -> widgetUpdater.onDiscoveryWidgetsRemoved(appWidgetIds)
        }
    }

    private fun dispatchRefresh(appWidgetIds: IntArray) {
        val pending = goAsync()
        val finish: () -> Unit = { runCatching { pending.finish() } }
        when (family) {
            Family.PLAYBACK -> widgetUpdater.requestPlaybackRefresh(appWidgetIds, finish)
            Family.LISTENING_WALL -> widgetUpdater.requestListeningWallRefresh(appWidgetIds, finish)
            Family.DISCOVERY -> widgetUpdater.requestDiscoveryRefresh(appWidgetIds, finish)
        }
    }
}
