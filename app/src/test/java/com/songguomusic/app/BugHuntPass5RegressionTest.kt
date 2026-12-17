package com.songguomusic.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.songguomusic.app.data.prefs.AnimationSpeed
import com.songguomusic.app.data.prefs.FontColorPreference
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.parseBodianPlaylist
import com.songguomusic.app.ui.components.chrome.SongChromeScrollMotion
import com.songguomusic.app.util.LegacyArtworkCacheImporter
import com.songguomusic.app.visual.emily.isEmilyTransportSettledPause
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BugHuntPass5RegressionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FailingDataStore(private val failure: Throwable) : DataStore<Preferences> {
        override val data: Flow<Preferences> = flow { throw failure }
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            emptyPreferences()
    }

    @Test
    fun settingsRepositoryAnimationSpeedAndFontColorSurviveDataStoreIOException() = runBlocking {
        val repo = SettingsRepository(FailingDataStore(IOException("disk busy")))
        assertEquals(AnimationSpeed.fromStored(null), repo.animationSpeed.first())
        assertEquals(FontColorPreference.fromStored(null), repo.fontColor.first())

        val fatalRepo = SettingsRepository(FailingDataStore(IllegalStateException("corrupted")))
        var caught = false
        try {
            fatalRepo.animationSpeed.first()
        } catch (_: IllegalStateException) {
            caught = true
        }
        assertTrue("Non-IOException must still propagate", caught)
    }

    @Test
    fun emilyTransportSettledPauseAllowsPausedSessionEndedAndErrorButNotBufferingOrPending() {
        // Normal settled pause (STATE_READY + TIMELINE)
        assertTrue(
            isEmilyTransportSettledPause(
                playing = false, playWhenReady = false, ready = true, hasError = false,
                timelineConfirmed = true, mediaKey = "track:1", presentedKey = "track:1",
                presentationPending = false,
            ),
        )
        // Restored cold PAUSED_SESSION or STATE_ENDED
        assertTrue(
            isEmilyTransportSettledPause(
                playing = false, playWhenReady = false, ready = false, hasError = false,
                timelineConfirmed = false, mediaKey = "track:1", presentedKey = "track:1",
                presentationPending = false, settledIdleOrEnded = true,
            ),
        )
        // Terminal playback error while stopped
        assertTrue(
            isEmilyTransportSettledPause(
                playing = false, playWhenReady = false, ready = false, hasError = true,
                timelineConfirmed = false, mediaKey = "track:1", presentedKey = "track:1",
                presentationPending = false,
            ),
        )
        // Buffering / unconfirmed initial load stays at responsive 80ms cadence
        assertFalse(
            isEmilyTransportSettledPause(
                playing = false, playWhenReady = false, ready = false, hasError = false,
                timelineConfirmed = false, mediaKey = "track:1", presentedKey = "track:1",
                presentationPending = false, settledIdleOrEnded = false,
            ),
        )
        // Pending presentation or active playback must never settle
        assertFalse(
            isEmilyTransportSettledPause(
                playing = false, playWhenReady = false, ready = true, hasError = false,
                timelineConfirmed = true, mediaKey = "track:1", presentedKey = "track:1",
                presentationPending = true,
            ),
        )
        assertFalse(
            isEmilyTransportSettledPause(
                playing = false, playWhenReady = true, ready = true, hasError = false,
                timelineConfirmed = true, mediaKey = "track:1", presentedKey = "track:1",
                presentationPending = false,
            ),
        )
    }

    @Test
    fun parseBodianPlaylistTagsEmptyPlaylistsWithCountVersion2() {
        val wire = buildJsonObject {
            put("id", 123456L)
            put("name", "空歌单")
            put("musicCount", 0)
            put("sourceType", 1)
        }
        val parsed = parseBodianPlaylist(wire, forcedSource = 1, owned = true, favorite = false)
        assertNotNull(parsed)
        assertEquals(0, parsed!!.trackCount)
        assertEquals("2", parsed.platformData["bodian_count_v"])
    }

    @Test
    fun songChromeScrollMotionTracksIsHeldAcrossHoldAndRelease() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val motion = SongChromeScrollMotion(
                scope = scope,
                density = 3f,
                atTop = { true },
            )
            assertFalse(motion.isHeld)
            motion.hold()
            assertTrue(motion.isHeld)
            motion.releaseHold(resumeMotion = false)
            assertFalse(motion.isHeld)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun legacyArtworkCacheImporterHandlesMissingJournalAndNonNetworkKeysCleanly() = runBlocking {
        val emptyLegacy = tempFolder.newFolder("legacy_empty")
        val importer = LegacyArtworkCacheImporter(emptyLegacy) { null }
        assertFalse(importer.importIfAbsent("https://example.com/cover.jpg"))
        assertFalse(importer.mayHaveLegacyJournal())
        assertFalse(importer.importIfAbsent("content://media/external/audio/albumart/1"))

        val legacyWithJournal = tempFolder.newFolder("legacy_journal")
        File(legacyWithJournal, "journal").writeText(
            "libcore.io.DiskLruCache\n1\n2\n2\n\nCLEAN 0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef 12 34\n",
        )
        val importerWithJournal = LegacyArtworkCacheImporter(legacyWithJournal) { null }
        assertTrue(importerWithJournal.hasLegacyJournal())
        assertTrue(importerWithJournal.mayHaveLegacyJournal())
        assertFalse(importerWithJournal.importIfAbsent("https://example.com/miss.jpg"))
    }
}
