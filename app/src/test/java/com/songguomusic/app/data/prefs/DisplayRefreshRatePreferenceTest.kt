package com.songguomusic.app.data.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.songguomusic.app.DisplayRefreshMode
import com.songguomusic.app.resolveFrameRateBoostOnTouchEnabled
import com.songguomusic.app.resolveFrameRatePowerSavingsBalanced
import com.songguomusic.app.resolveViewRequestedFrameRate
import com.songguomusic.app.resolveWindowPreferredDisplayModeId
import com.songguomusic.app.resolveWindowPreferredRefreshRate
import com.songguomusic.app.selectDisplayRefreshMode
import com.songguomusic.app.ui.motion.resolveMotionModifierFrameRate
import com.songguomusic.app.ui.screens.home.HomeEdgeBounceState
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DisplayRefreshRatePreferenceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun refreshModeSelectionHonorsUncappedAnd60HzCapAtSameResolution() {
        val current = DisplayRefreshMode(id = 1, width = 1440, height = 3168, refreshRate = 60f)
        val modes = listOf(
            current,
            DisplayRefreshMode(id = 2, width = 1440, height = 3168, refreshRate = 90f),
            DisplayRefreshMode(id = 3, width = 1440, height = 3168, refreshRate = 120f),
            DisplayRefreshMode(id = 4, width = 1080, height = 2376, refreshRate = 144f),
        )
        assertEquals(120f, selectDisplayRefreshMode(current, modes).refreshRate, 0.01f)
        assertEquals(3, selectDisplayRefreshMode(current, modes).id)
        assertEquals(60f, selectDisplayRefreshMode(current, modes, 60f).refreshRate, 0.01f)
        assertEquals(1, selectDisplayRefreshMode(current, modes, 60f).id)
    }

    @Test fun dynamicAndLockedHighRequest120HzForActiveLyricsWhilePowerSavingCaps60Hz() {
        // API 35-37: FOLLOW_DISPLAY keeps window.attributes invariant (no mid-touch relayoutWindow
        // or display-mode switch) and drives explicit 120Hz through View.requestedFrameRate and
        // structurally stable Compose preferredFrameRate when active.
        assertEquals(0f, resolveWindowPreferredRefreshRate(DisplayRefreshRatePreference.FOLLOW_DISPLAY, 120f, 60f, hasActiveMotion = true, sdk = 37), 0.01f)
        assertEquals(0f, resolveWindowPreferredRefreshRate(DisplayRefreshRatePreference.FOLLOW_DISPLAY, 120f, 60f, hasActiveMotion = false, sdk = 37), 0.01f)
        assertEquals(120f, resolveWindowPreferredRefreshRate(DisplayRefreshRatePreference.LOCKED_HIGH, 120f, 60f, hasActiveMotion = false, sdk = 37), 0.01f)
        assertEquals(60f, resolveWindowPreferredRefreshRate(DisplayRefreshRatePreference.POWER_SAVING_60, 120f, 60f, hasActiveMotion = true, sdk = 37), 0.01f)

        assertEquals(0, resolveWindowPreferredDisplayModeId(DisplayRefreshRatePreference.FOLLOW_DISPLAY, highestModeId = 1, capped60ModeId = 2, hasActiveMotion = true, sdk = 37))
        assertEquals(0, resolveWindowPreferredDisplayModeId(DisplayRefreshRatePreference.FOLLOW_DISPLAY, highestModeId = 1, capped60ModeId = 2, hasActiveMotion = false, sdk = 37))
        assertEquals(1, resolveWindowPreferredDisplayModeId(DisplayRefreshRatePreference.LOCKED_HIGH, highestModeId = 1, capped60ModeId = 2, hasActiveMotion = false, sdk = 37))
        assertEquals(2, resolveWindowPreferredDisplayModeId(DisplayRefreshRatePreference.POWER_SAVING_60, highestModeId = 1, capped60ModeId = 2, hasActiveMotion = true, sdk = 37))

        assertEquals(true, resolveFrameRatePowerSavingsBalanced(DisplayRefreshRatePreference.FOLLOW_DISPLAY, hasActiveMotion = true))
        assertEquals(true, resolveFrameRatePowerSavingsBalanced(DisplayRefreshRatePreference.FOLLOW_DISPLAY, hasActiveMotion = false))
        assertEquals(false, resolveFrameRatePowerSavingsBalanced(DisplayRefreshRatePreference.LOCKED_HIGH, hasActiveMotion = false))
        assertEquals(true, resolveFrameRatePowerSavingsBalanced(DisplayRefreshRatePreference.POWER_SAVING_60, hasActiveMotion = true))
        assertEquals(true, resolveFrameRateBoostOnTouchEnabled(DisplayRefreshRatePreference.FOLLOW_DISPLAY))
        assertEquals(true, resolveFrameRateBoostOnTouchEnabled(DisplayRefreshRatePreference.LOCKED_HIGH))
        assertEquals(false, resolveFrameRateBoostOnTouchEnabled(DisplayRefreshRatePreference.POWER_SAVING_60))

        // View and Compose modifier frame rates use explicit 120f when active or locked high,
        // and release cleanly to DEFAULT / 0f when idle without mutating the modifier NodeChain.
        assertEquals(120f, resolveViewRequestedFrameRate(DisplayRefreshRatePreference.FOLLOW_DISPLAY, 120f, moving = true, defaultCategory = -1f, highCategory = -4f), 0.01f)
        assertEquals(-1f, resolveViewRequestedFrameRate(DisplayRefreshRatePreference.FOLLOW_DISPLAY, 120f, moving = false, defaultCategory = -1f, highCategory = -4f), 0.01f)
        assertEquals(120f, resolveViewRequestedFrameRate(DisplayRefreshRatePreference.LOCKED_HIGH, 120f, moving = false, defaultCategory = -1f, highCategory = -4f), 0.01f)
        assertEquals(60f, resolveViewRequestedFrameRate(DisplayRefreshRatePreference.POWER_SAVING_60, 120f, moving = true, defaultCategory = -1f, highCategory = -4f), 0.01f)

        assertEquals(120f, resolveMotionModifierFrameRate(DisplayRefreshRatePreference.FOLLOW_DISPLAY, held = true, highestRefreshRateHz = 120f), 0.01f)
        assertEquals(0f, resolveMotionModifierFrameRate(DisplayRefreshRatePreference.FOLLOW_DISPLAY, held = false, highestRefreshRateHz = 120f), 0.01f)
        assertEquals(120f, resolveMotionModifierFrameRate(DisplayRefreshRatePreference.LOCKED_HIGH, held = false, highestRefreshRateHz = 120f), 0.01f)
        assertEquals(0f, resolveMotionModifierFrameRate(DisplayRefreshRatePreference.POWER_SAVING_60, held = true, highestRefreshRateHz = 120f), 0.01f)

        // API 34 and below keep native 120Hz in both dynamic and locked high, 60Hz in power saving.
        assertEquals(120f, resolveWindowPreferredRefreshRate(DisplayRefreshRatePreference.FOLLOW_DISPLAY, 120f, 60f, hasActiveMotion = false, sdk = 34), 0.01f)
        assertEquals(60f, resolveWindowPreferredRefreshRate(DisplayRefreshRatePreference.POWER_SAVING_60, 120f, 60f, hasActiveMotion = true, sdk = 34), 0.01f)
    }

    @Test fun edgeBounceRespondsToBothDirectionsOnZeroScrollRangeFreshPages() {
        val bounce = HomeEdgeBounceState(limitPx = 108f)
        bounce.pointerDown()
        val downUsed = bounce.onPostScroll(deltaY = 60f, userInput = true, atTop = true, atBottom = true)
        assertEquals(60f, downUsed, 0.01f)
        org.junit.Assert.assertTrue(bounce.displacementPx > 0f)
        val reversed = bounce.consumeReverse(deltaY = -80f)
        assertEquals(-60f, reversed, 0.01f)
        assertEquals(0f, bounce.displacementPx, 0.01f)
        val upUsed = bounce.onPostScroll(deltaY = -40f, userInput = true, atTop = true, atBottom = true)
        assertEquals(-40f, upUsed, 0.01f)
        org.junit.Assert.assertTrue(bounce.displacementPx < 0f)
        val token = bounce.beginReturn(remainingVelocity = 0f, motionEnabled = true)
        bounce.step(seconds = 1.0, token = token)
        assertEquals(0f, bounce.displacementPx, 0.01f)
    }

    @Test fun refreshRatePreferencePersistsSafelyAndLivesInAppearanceSettings() = runBlocking {
        val path = File(folder.root, "refresh_settings.preferences_pb")
        val key = stringPreferencesKey("display_refresh_rate_v1")
        val choices = listOf(
            null,
            DisplayRefreshRatePreference.LOCKED_HIGH,
            DisplayRefreshRatePreference.POWER_SAVING_60,
            DisplayRefreshRatePreference.FOLLOW_DISPLAY,
        )
        for ((index, saved) in choices.withIndex()) {
            val job = SupervisorJob()
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { path }
            try {
                val settings = SettingsRepository(store)
                if (index == 0) {
                    assertNull(store.data.first()[key])
                }
                assertEquals(saved ?: DisplayRefreshRatePreference.FOLLOW_DISPLAY, settings.displayRefreshRatePreference.first())
                choices.getOrNull(index + 1)?.let { settings.setDisplayRefreshRatePreference(it) }
                if (index == choices.lastIndex) {
                    store.edit { it[key] = "unknown_mode" }
                    assertEquals(DisplayRefreshRatePreference.FOLLOW_DISPLAY, settings.displayRefreshRatePreference.first())
                    assertEquals("unknown_mode", store.data.first()[key])
                    val wrongType = intPreferencesKey(key.name)
                    store.edit { it[wrongType] = 120 }
                    assertEquals(DisplayRefreshRatePreference.FOLLOW_DISPLAY, settings.displayRefreshRatePreference.first())
                    assertEquals(120, store.data.first()[wrongType])
                }
            } finally {
                job.cancelAndJoin()
            }
        }
        assertEquals(SettingsCategory.APPEARANCE, SettingsCategory.forSection("refresh-rate"))
    }
}
