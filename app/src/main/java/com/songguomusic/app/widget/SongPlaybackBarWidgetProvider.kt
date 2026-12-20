package com.songguomusic.app.widget

import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Dedicated 4×1 (and wider n×1) In-App MiniPlayer Pill Bar Widget. */
@AndroidEntryPoint
class SongPlaybackBarWidgetProvider : BaseSongWidgetProvider() {
    @Inject override lateinit var widgetUpdater: SongWidgetUpdater
    override val family: Family get() = Family.PLAYBACK
}
