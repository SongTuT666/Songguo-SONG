package com.songguomusic.app.widget

import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Dedicated 2×2 Compact Discovery quick-launch widget entry (also resizable up to 4×2). */
@AndroidEntryPoint
class SongDiscoveryCompactWidgetProvider : BaseSongWidgetProvider() {
    @Inject override lateinit var widgetUpdater: SongWidgetUpdater
    override val family: Family get() = Family.DISCOVERY
}
