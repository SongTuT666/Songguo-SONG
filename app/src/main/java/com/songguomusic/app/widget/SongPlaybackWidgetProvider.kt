package com.songguomusic.app.widget

import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class SongPlaybackWidgetProvider : BaseSongWidgetProvider() {
    @Inject override lateinit var widgetUpdater: SongWidgetUpdater
    override val family: Family get() = Family.PLAYBACK
}
