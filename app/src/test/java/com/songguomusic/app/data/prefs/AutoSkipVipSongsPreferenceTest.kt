package com.songguomusic.app.data.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutoSkipVipSongsPreferenceTest {
    @get:Rule val temporary = TemporaryFolder()

    private suspend fun withSettings(block: suspend (SettingsRepository) -> Unit) {
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            File(temporary.root, "settings.preferences_pb")
        }
        try {
            block(SettingsRepository(store))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test fun defaultAndBothChoicesSurviveReopeningAlongsideOtherPlaybackSettings() = runBlocking {
        withSettings { settings ->
            assertTrue(settings.autoSkipUnavailableSongs.first())
            settings.setAutoAdaptQualityByNetwork(false)
            settings.setAutoSkipUnavailableSongs(false)
        }
        withSettings { settings ->
            assertFalse(settings.autoSkipUnavailableSongs.first())
            assertFalse(settings.autoAdaptQualityByNetwork.first())
            settings.setAutoSkipUnavailableSongs(true)
        }
        withSettings { settings ->
            assertTrue(settings.autoSkipUnavailableSongs.first())
            assertFalse(settings.autoAdaptQualityByNetwork.first())
        }
    }

    @Test fun previousVipSwitchOffIsPreservedOnUpgrade() = runBlocking<Unit> {
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            File(temporary.root, "settings.preferences_pb")
        }
        try {
            store.edit { it[booleanPreferencesKey("auto_skip_vip_songs_v1")] = false }
        } finally {
            job.cancelAndJoin()
        }
        withSettings { assertFalse(it.autoSkipUnavailableSongs.first()) }
    }

    @Test fun switchBelongsToPlaybackSettings() {
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("auto-skip-unavailable-songs"))
    }
}
