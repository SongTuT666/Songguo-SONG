package com.songguomusic.app.widget

import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class SongDiscoveryWidgetProvider : BaseSongWidgetProvider() {
    @Inject override lateinit var widgetUpdater: SongWidgetUpdater
    override val family: Family get() = Family.DISCOVERY
}
