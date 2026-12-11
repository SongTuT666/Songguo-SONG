package com.songguomusic.app.player

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.songguomusic.app.data.prefs.AudioDecoderPreference
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioDecoderChoiceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun preferenceMovesOnlyMatchingCandidatesAndKeepsEveryFallbackInOrder() {
        val mixed = listOf("s1", "h1", "u", "s2", "h2")
        val kind = { name: String -> when (name.first()) {
            'h' -> AudioDecoderKind.HARDWARE
            's' -> AudioDecoderKind.SOFTWARE
            else -> AudioDecoderKind.UNKNOWN
        } }
        assertSame(mixed, prioritizeAudioDecoders(mixed, AudioDecoderPreference.SYSTEM, 29, kind))
        assertEquals(listOf("h1", "h2", "s1", "u", "s2"), prioritizeAudioDecoders(mixed, AudioDecoderPreference.HARDWARE, 29, kind))
        assertEquals(listOf("s1", "s2", "h1", "u", "h2"), prioritizeAudioDecoders(mixed, AudioDecoderPreference.SOFTWARE, 29, kind))
        val fallback = listOf("u", "s1", "s2")
        assertSame(fallback, prioritizeAudioDecoders(fallback, AudioDecoderPreference.HARDWARE, 29, kind))
        val empty = emptyList<String>()
        assertSame(empty, prioritizeAudioDecoders(empty, AudioDecoderPreference.HARDWARE, 29, kind))
    }

    @Test fun android10AndLaterUseDeclaredCapabilitiesIncludingVendorSoftwareAndUnknown() {
        assertEquals(AudioDecoderKind.HARDWARE, audioDecoderKind("example", 29, hardware = true, software = false))
        assertEquals(AudioDecoderKind.SOFTWARE, audioDecoderKind("vendor.name", 37, hardware = false, software = true))
        assertEquals(AudioDecoderKind.UNKNOWN, audioDecoderKind("vendor.name", 35, hardware = false, software = false))
        assertEquals(AudioDecoderKind.UNKNOWN, audioDecoderKind("vendor.name", 35, hardware = true, software = true))
    }

    @Test fun conflictingTypeMarkersStayAvailableWithoutTakingPriorityOverVerifiedCodecs() {
        val conflicting = "c2.qti.alac.sw.decoder"
        val hardware = "c2.qti.alac.hw.decoder"
        val codecs = listOf(conflicting, hardware)
        val kind = { name: String -> audioDecoderKind(name, 37, hardware = true, software = false) }
        assertEquals(AudioDecoderKind.UNKNOWN, kind(conflicting))
        assertEquals(AudioDecoderKind.UNKNOWN, kind("c2.qti.flac.SW.decoder"))
        assertEquals(AudioDecoderKind.UNKNOWN, audioDecoderKind(hardware, 29, hardware = false, software = true))
        assertEquals(AudioDecoderKind.HARDWARE, kind(hardware))
        assertEquals(listOf(hardware, conflicting), prioritizeAudioDecoders(codecs, AudioDecoderPreference.HARDWARE, 37, kind))
        assertSame(codecs, prioritizeAudioDecoders(codecs, AudioDecoderPreference.SOFTWARE, 37, kind))
        assertSame(codecs, prioritizeAudioDecoders(codecs, AudioDecoderPreference.SYSTEM, 37, kind))
    }

    @Test fun inProcessSoftwareDecodersArePromotedAheadOfSandboxedSoftware() {
        val codecs = listOf(
            "c2.android.aac.decoder",
            "c2.android.inproc.aac.decoder",
            "c2.qti.aac.hw.decoder",
        )
        val kind = { name: String ->
            if (name.contains(".hw.")) AudioDecoderKind.HARDWARE else AudioDecoderKind.SOFTWARE
        }
        assertSame(codecs, prioritizeAudioDecoders(codecs, AudioDecoderPreference.SYSTEM, 37, kind) { it })
        assertEquals(
            listOf("c2.android.inproc.aac.decoder", "c2.android.aac.decoder", "c2.qti.aac.hw.decoder"),
            prioritizeAudioDecoders(codecs, AudioDecoderPreference.SOFTWARE, 37, kind) { it },
        )
        assertEquals(
            listOf("c2.qti.aac.hw.decoder", "c2.android.inproc.aac.decoder", "c2.android.aac.decoder"),
            prioritizeAudioDecoders(codecs, AudioDecoderPreference.HARDWARE, 37, kind) { it },
        )
    }

    @Test fun legacyHardwarePreferenceTriesUnclassifiedCodecsBeforeKnownSoftware() {
        val software = "OMX.google.aac.decoder"
        val firstVendor = "OMX.vendor.one"
        val secondVendor = "OMX.vendor.two"
        val systemOrder = listOf(software, firstVendor, secondVendor)
        for (sdk in 26..28) {
            val kind = { name: String -> audioDecoderKind(name, sdk, hardware = false, software = true) }
            val hardwareFirst = prioritizeAudioDecoders(systemOrder, AudioDecoderPreference.HARDWARE, sdk, kind)
            assertEquals(listOf(firstVendor, secondVendor, software), hardwareFirst)
            assertEquals(AudioDecoderKind.UNKNOWN, kind(hardwareFirst.first()))
            assertSame(systemOrder, prioritizeAudioDecoders(systemOrder, AudioDecoderPreference.SYSTEM, sdk, kind))
            assertEquals(systemOrder, prioritizeAudioDecoders(hardwareFirst, AudioDecoderPreference.SOFTWARE, sdk, kind))
        }
    }

    @Test fun legacyAudioFlagsAndVendorNamesCannotProveHardware() {
        for (sdk in 26..28) {
            assertEquals(AudioDecoderKind.SOFTWARE, audioDecoderKind("OMX.google.aac.decoder", sdk, false, true))
            assertEquals(AudioDecoderKind.SOFTWARE, audioDecoderKind("c2.android.flac.decoder", sdk, false, false))
            assertEquals(AudioDecoderKind.UNKNOWN, audioDecoderKind("OMX.vendor.decoder", sdk, true, false))
            assertEquals(AudioDecoderKind.UNKNOWN, audioDecoderKind("c2.vendor.soft.decoder", sdk, false, true))
        }
    }

    @Test fun openingLegacySettingsPreservesOtherPreferencesAndEveryChoiceSurvivesRestart() = runBlocking {
        val path = File(folder.root, "settings.preferences_pb")
        val key = stringPreferencesKey("audio_decoder_preference_v1")
        val choices = listOf(null, AudioDecoderPreference.HARDWARE, AudioDecoderPreference.SOFTWARE, AudioDecoderPreference.SYSTEM)
        for ((index, saved) in choices.withIndex()) {
            val job = SupervisorJob()
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { path }
            try {
                val settings = SettingsRepository(store)
                if (index == 0) {
                    settings.setAutoAdaptQualityByNetwork(false)
                    assertNull(store.data.first()[key])
                }
                assertEquals(saved ?: AudioDecoderPreference.SYSTEM, settings.audioDecoderPreference.first())
                assertEquals(false, settings.autoAdaptQualityByNetwork.first())
                choices.getOrNull(index + 1)?.let { settings.setAudioDecoderPreference(it) }
                if (index == choices.lastIndex) {
                    store.edit { it[key] = "unrecognized" }
                    assertEquals(AudioDecoderPreference.SYSTEM, settings.audioDecoderPreference.first())
                    assertEquals("unrecognized", store.data.first()[key])
                    val wrongType = intPreferencesKey(key.name)
                    store.edit { it[wrongType] = 12 }
                    assertEquals(AudioDecoderPreference.SYSTEM, settings.audioDecoderPreference.first())
                    assertEquals(12, store.data.first()[wrongType])
                }
            } finally {
                job.cancelAndJoin()
            }
        }
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("audio-decoder"))
    }
}
