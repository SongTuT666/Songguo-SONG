package com.songguomusic.app.widget

import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Dedicated 2×2 Full-Cover Square Playback Widget. */
@AndroidEntryPoint
class SongPlaybackSquareWidgetProvider : BaseSongWidgetProvider() {
    @Inject override lateinit var widgetUpdater: SongWidgetUpdater
    override val family: Family get() = Family.PLAYBACK
}
