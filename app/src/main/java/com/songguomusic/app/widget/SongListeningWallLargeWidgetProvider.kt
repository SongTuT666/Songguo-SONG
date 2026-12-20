package com.songguomusic.app.widget

import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Dedicated 4×4 Five-Week Listening Calendar Wall widget entry (also resizable down to 4×2). */
@AndroidEntryPoint
class SongListeningWallLargeWidgetProvider : BaseSongWidgetProvider() {
    @Inject override lateinit var widgetUpdater: SongWidgetUpdater
    override val family: Family get() = Family.LISTENING_WALL
}
