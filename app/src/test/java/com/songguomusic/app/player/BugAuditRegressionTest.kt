package com.songguomusic.app.player

import android.media.AudioDeviceInfo
import androidx.media3.common.C
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_ACTUAL_LOCAL_ID_KEY
import com.songguomusic.app.data.model.PLAYBACK_ACTUAL_SOURCE_KEY
import com.songguomusic.app.data.model.PLAYBACK_ACTUAL_SOURCE_LABEL_KEY
import com.songguomusic.app.data.model.PLAYBACK_ACTUAL_STREAM_TYPE_KEY
import com.songguomusic.app.data.model.PreferredAudioSourceRecord
import com.songguomusic.app.data.model.QishuiPlaybackSession
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withAlternateAudioFrom
import com.songguomusic.app.data.model.withoutAlternateAudioSource
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import com.songguomusic.app.data.remote.CrossSourcePlaybackResolver
import com.songguomusic.app.data.remote.usesPrivatePlaybackAccount
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BugAuditRegressionTest {

    private fun sampleSong(
        id: Long = 1001L,
        title: String = "夜曲",
        artist: String = "周杰伦",
        source: MusicSource = MusicSource.QQ,
        remoteId: String? = "001abc",
        remoteStreamUrl: String? = "https://cdn.example.com/a.flac",
        platformData: Map<String, String> = emptyMap(),
        qishuiPlayback: QishuiPlaybackSession? = null,
    ): Song = Song(
        id = id,
        title = title,
        artist = artist,
        album = "十一月的萧邦",
        albumId = 0L,
        durationMs = 226_000L,
        path = null,
        dateAddedSec = 0L,
        track = 1,
        source = source,
        remoteId = remoteId,
        remoteStreamUrl = remoteStreamUrl,
        platformData = platformData,
        qishuiPlayback = qishuiPlayback,
    )

    @Test
    fun privatePlaybackMarkerPreservedAcrossAlternateSourceOverlay() {
        val host = sampleSong(source = MusicSource.QQ, remoteId = "qq1")
        val privateCandidate = sampleSong(
            id = 2002L,
            source = MusicSource.NETEASE,
            remoteId = "ne2",
            platformData = mapOf("private_playback_account" to "1"),
        )
        assertTrue(privateCandidate.usesPrivatePlaybackAccount)

        val overlaid = host.withAlternateAudioFrom(privateCandidate)
        assertTrue("Private playback marker must survive cross-source overlay", overlaid.usesPrivatePlaybackAccount)
        assertFalse("Private alternate stream must never be cached to disk", overlaid.canPrefetchNeighborAudio())
    }

    @Test
    fun resolvedQueueSongPreservesQishuiDrmSessionForQqHost() {
        val row = sampleSong(
            source = MusicSource.QQ,
            remoteId = "001J5QJL1pRQYB",
            remoteStreamUrl = null,
            platformData = mapOf("songmid" to "001J5QJL1pRQYB"),
        )
        val qishuiCandidate = sampleSong(
            id = 82001L,
            source = MusicSource.QISHUI,
            remoteId = "82001",
            remoteStreamUrl = "https://fixture.douyinvod.com/sample.m4a",
        )
        val drmSession = requireNotNull(
            QishuiPlaybackSession.forResponse(
                song = qishuiCandidate,
                url = "https://fixture.douyinvod.com/sample.m4a",
                kid = "000102030405060708090a0b0c0d0e0f",
                authorization = "mL8T+FqxEf1fsBDgaZkS5WyZEeVtnxfmRakK50SrCOBDpgAAAAA=",
                expiresAtMs = System.currentTimeMillis() + 60_000L,
            ),
        )
        val rescued = row.withAlternateAudioFrom(qishuiCandidate.copy(qishuiPlayback = drmSession))
        val bound = resolvedQueueSong(row, rescued, listOf(row))
        assertNotNull(bound)
        assertNotNull(bound?.qishuiPlayback)
        assertTrue(bound!!.qishuiPlayback!!.matches(row.stableKey, "https://fixture.douyinvod.com/sample.m4a"))
    }

    @Test
    fun kugouPinnedHintsAndLocalActiveCandidateMatchAccurately() {
        val kugouCandidate = sampleSong(
            source = MusicSource.KUGOU,
            remoteId = "kg1",
            platformData = mapOf(
                "file_hash" to "fh123",
                "sq_hash" to "sq123",
                "hq_hash" to "hq123",
                "res_hash" to "res123",
            ),
        )
        val pinned = PreferredAudioSourceRecord.fromCandidate(kugouCandidate)
        assertEquals("fh123", pinned.hints["file_hash"])
        assertEquals("sq123", pinned.hints["sq_hash"])
        assertEquals("hq123", pinned.hints["hq_hash"])
        assertEquals("res123", pinned.hints["res_hash"])

        val hostWithLocalActive = sampleSong(
            source = MusicSource.NETEASE,
            remoteId = "ne10",
            platformData = mapOf(
                PLAYBACK_ACTUAL_SOURCE_KEY to MusicSource.LOCAL.name,
                PLAYBACK_ACTUAL_LOCAL_ID_KEY to "42",
            ),
        )
        val localMatchA = sampleSong(id = 42L, source = MusicSource.LOCAL, remoteId = null, remoteStreamUrl = null)
        val localMatchB = sampleSong(id = 99L, source = MusicSource.LOCAL, remoteId = null, remoteStreamUrl = null)
        val scoredA = CrossSourcePlaybackResolver.scoreCandidate(
            hostSong = hostWithLocalActive,
            candidate = localMatchA,
            isLoggedInSource = true,
            activeActualSource = MusicSource.LOCAL,
            activeActualPluginId = null,
            activeActualRemoteId = null,
        )
        val scoredB = CrossSourcePlaybackResolver.scoreCandidate(
            hostSong = hostWithLocalActive,
            candidate = localMatchB,
            isLoggedInSource = true,
            activeActualSource = MusicSource.LOCAL,
            activeActualPluginId = null,
            activeActualRemoteId = null,
        )
        assertTrue("Exact active local file should be marked active", scoredA?.isCurrentlyActive == true)
        assertFalse("Other local files must NOT all be marked active", scoredB?.isCurrentlyActive == true)
    }

    @Test
    fun offlineCachedSongsSurviveRestoredQueueMetadataAndPreserveLyricIds() {
        val cacheKey = "${STREAM_AUDIO_CACHE_KEY_PREFIX}deadbeef1234"
        val qqCached = sampleSong(
            source = MusicSource.QQ,
            remoteId = "qq_mid_2",
            remoteStreamUrl = "$OFFLINE_CACHE_URI_SCHEME://offline/12345.flac",
            platformData = mapOf(
                "songid" to "777",
                "songmid" to "qq_mid_2",
                PLAYBACK_OFFLINE_CACHE_KEY to cacheKey,
            ),
        )
        assertTrue(qqCached.isOfflineCachedPlaybackStream())
        assertTrue(qqCached.isLocalOrOfflineCachedPlayback())

        // restoredQueueMetadata must preserve songcache:// & cache key for QQ/Qishui offline playback.
        val restored = qqCached.restoredQueueMetadata()
        assertEquals(qqCached.remoteStreamUrl, restored.remoteStreamUrl)
        assertEquals(cacheKey, restored.platformData[PLAYBACK_OFFLINE_CACHE_KEY])

        // Quality switch cleanup must clear stale offline cache key.
        val afterQualityStrip = qqCached.withoutResolvedPlaybackQuality()
        assertNull(afterQualityStrip.platformData[PLAYBACK_OFFLINE_CACHE_KEY])

        // Offline index stripping must retain track identifiers needed for offline lyrics & favorites.
        val indexed = OfflineAudioCacheIndex.stripForIndex(qqCached)
        assertEquals("777", indexed.platformData["songid"])
        assertEquals("qq_mid_2", indexed.platformData["songmid"])
    }

    @Test
    fun parametricEqDspRemainsNumericallyStableAt384kHzLowFrequencyAutoEq() {
        val dsp = ParametricEqDsp()
        dsp.configure(sampleRateHz = 384_000, channelCount = 2)
        val eqConfig = ParametricEqConfig(
            enabled = true,
            preset = EqPreset.CUSTOM,
            customPreampDb = -6f,
            parametricBands = listOf(
                ParametricEqBand(type = EqFilterType.LOW_SHELF, freqHz = 10f, gainDb = 12f, q = 5.0f, enabled = true),
                ParametricEqBand(type = EqFilterType.PEAKING, freqHz = 12f, gainDb = 5.5f, q = 1.41f, enabled = true),
            ),
        )
        dsp.updateSettings(eqConfig, LoudnessNormalizationMode.OFF)

        val framesPerBlock = 4096
        val input = ByteBuffer.allocateDirect(framesPerBlock * 2 * 4).order(ByteOrder.nativeOrder())
        var lastMaxAbs = 0f
        // Process 520,000 stereo frames (~1.35 s at 384 kHz) — previously diverged to NaN silence at ~1.1 s in Float32!
        for (block in 0 until 130) {
            input.clear()
            for (f in 0 until framesPerBlock) {
                val sample = if (block == 0 && f == 0) 0.5f else 0.05f * kotlin.math.sin((block * framesPerBlock + f) * 0.01).toFloat()
                input.putFloat(sample)
                input.putFloat(sample)
            }
            input.flip()
            val out = dsp.process(input, C.ENCODING_PCM_FLOAT)
            var blockMax = 0f
            while (out.remaining() >= 4) {
                val v = out.float
                assertTrue("DSP output became NaN/Infinite at block $block", v.isFinite())
                val a = kotlin.math.abs(v)
                if (a > blockMax) blockMax = a
            }
            lastMaxAbs = blockMax
        }
        assertTrue("Expected finite active audio output after 1.35s at 384 kHz, got $lastMaxAbs", lastMaxAbs > 1e-4f)
    }

    @Test
    fun autoEqParserAcceptsColonWithoutSpaceMultilineGraphicEqAndLongHeaderNames() {
        val apoStandard = """
            # 松果 SONG AutoEQ — Very Long Custom Headphone Target Name · Sony WH-1000XM5 Bluetooth
            Preamp: -4.2 dB
            Filter: ON PK Fc 105 Hz Gain 5.5 dB Q 0.70
            Filter: ON LSC Fc 80 Hz Gain 3.0 dB Q 0.71
        """.trimIndent()
        val parsedApo = AutoEqParser.parse(apoStandard)
        assertNotNull("Standard EqualizerAPO 'Filter:' without space must parse", parsedApo)
        assertEquals(2, parsedApo?.filterCount)
        assertNotNull("Long exported header comment must be truncated, not dropped", parsedApo?.config?.profileLabel)
        assertTrue(parsedApo!!.config.profileLabel!!.length <= 48)

        val multilineGraphic = """
            GraphicEQ:
            20 -1.2; 100 2.4; 1000 -0.5; 10000 1.8
        """.trimIndent()
        val parsedGraphic = AutoEqParser.parse(multilineGraphic)
        assertNotNull("Multiline GraphicEQ with newline after colon must parse", parsedGraphic)
        assertEquals("GraphicEQ", parsedGraphic?.formatLabel)
        assertEquals(4, parsedGraphic?.filterCount)
    }

    @Test
    fun bluetoothCarClassificationDoesNotMisclassifyAudioHeadphones() {
        assertEquals(
            AudioOutputCategory.BLUETOOTH_HEADSET,
            AudioOutputDeviceMonitor.classifyCategory(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Audio-Technica ATH-M50xBT"),
        )
        assertEquals(
            AudioOutputCategory.BLUETOOTH_HEADSET,
            AudioOutputDeviceMonitor.classifyCategory(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Sony Audio WH-1000XM5"),
        )
        assertEquals(
            AudioOutputCategory.BLUETOOTH_HEADSET,
            AudioOutputDeviceMonitor.classifyCategory(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Nokia Power Earbuds"),
        )
        assertEquals(
            AudioOutputCategory.BLUETOOTH_CAR,
            AudioOutputDeviceMonitor.classifyCategory(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Audi MMI 4210"),
        )
        assertEquals(
            AudioOutputCategory.BLUETOOTH_CAR,
            AudioOutputDeviceMonitor.classifyCategory(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "车载蓝牙 CarPlay"),
        )
    }

    @Test
    fun dspPlaybackStateResetPreservesNewlyParsedReplayGainAndRejectsNaNConfig() {
        val dsp = ParametricEqDsp()
        dsp.configure(48_000, 2)
        dsp.updateSettings(ParametricEqConfig(), LoudnessNormalizationMode.REPLAY_GAIN)
        // Simulate onMediaItemTransition -> onMetadata(Track B RG) -> playback thread handleBuffer()
        dsp.updateReplayGain(null, null)
        dsp.updateReplayGain(-6.5f, 0.98f)
        dsp.resetPlaybackStateForNewTrack()
        assertEquals(-6.5f, dsp.activeReplayGainDb ?: 0f, 0.01f)

        // Corrupted NaN / Infinity floats in serialized PEQ must be rejected safely without throwing.
        val corrupted = "1|custom|NaN,Infinity,0,0,0,0,0,0,0,0|NaN|pk:NaN:5.0:1.41:1;pk:100:Infinity:1.41:1|"
        val parsed = ParametricEqConfig.parse(corrupted)
        assertTrue(parsed.effectiveParametricBands.isEmpty())
        dsp.updateSettings(parsed, LoudnessNormalizationMode.OFF)
    }

    @Test
    fun autoEqParserStripsUtf8BomAndCapsOversizedInput() {
        val bomText = "\uFEFFPreamp: -5.5 dB\r\nFilter 1: ON PK Fc 120 Hz Gain 4.0 dB Q 1.2\r\n"
        val parsed = AutoEqParser.parse(bomText)
        assertNotNull("UTF-8 BOM on line 0 must not break Preamp parsing", parsed)
        assertEquals(-5.5f, parsed?.config?.customPreampDb ?: 0f, 0.01f)
        assertEquals(1, parsed?.filterCount)

        val oversized = "Filter 1: ON PK Fc 100 Hz Gain 1.0 dB Q 1.0\n".repeat(7_000)
        assertNull("Oversized non-EQ file must be rejected without OOM/ANR", AutoEqParser.parse(oversized))
    }

    @Test
    fun builtinSpeakerOutranksEarpieceAndTelephonyOnLegacyAndroid() {
        val speaker = AudioOutputDeviceMonitor.devicePriority(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val earpiece = AudioOutputDeviceMonitor.devicePriority(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        val telephony = AudioOutputDeviceMonitor.devicePriority(AudioDeviceInfo.TYPE_TELEPHONY)
        val unknown = AudioOutputDeviceMonitor.devicePriority(AudioDeviceInfo.TYPE_UNKNOWN)
        assertTrue("Speaker ($speaker) must outrank earpiece ($earpiece)", speaker > earpiece)
        assertTrue("Speaker ($speaker) must outrank telephony ($telephony)", speaker > telephony)
        assertTrue("Speaker ($speaker) must outrank unknown ($unknown)", speaker > unknown)
    }

    @Test
    fun crossSourceOverlayAndRestoreStripStaleCachePrivateAndStreamTypeKeys() {
        val host = sampleSong(
            source = MusicSource.PLUGIN,
            remoteId = "p1",
            platformData = mapOf(
                PLAYBACK_OFFLINE_CACHE_KEY to "${STREAM_AUDIO_CACHE_KEY_PREFIX}old",
                "private_playback_account" to "1",
                "pluginStreamType" to "hls",
                "qishui_stream_type" to "aac",
            ),
        )
        val cleanCandidate = sampleSong(
            source = MusicSource.NETEASE,
            remoteId = "ne9",
            remoteStreamUrl = "https://cdn.example.com/ne9.flac",
        )
        val overlaid = host.withAlternateAudioFrom(cleanCandidate)
        assertNull(overlaid.platformData[PLAYBACK_OFFLINE_CACHE_KEY])
        assertFalse(overlaid.usesPrivatePlaybackAccount)
        assertNull(overlaid.platformData["pluginStreamType"])
        assertNull(overlaid.platformData["qishui_stream_type"])
        assertNull(overlaid.platformData[PLAYBACK_ACTUAL_STREAM_TYPE_KEY])

        val restored = overlaid.withoutAlternateAudioSource()
        assertNull(restored.platformData[PLAYBACK_ACTUAL_SOURCE_KEY])
        assertNull(restored.platformData[PLAYBACK_OFFLINE_CACHE_KEY])
        assertFalse(restored.usesPrivatePlaybackAccount)
    }

    @Test
    fun offlineEntryRebuildsAlternateSourceDurationAndMimeType() {
        val cachedSong = sampleSong(
            source = MusicSource.QQ,
            remoteId = "001J5QJL1pRQYB",
            platformData = mapOf(
                PLAYBACK_ACTUAL_SOURCE_KEY to MusicSource.NETEASE.name,
                PLAYBACK_ACTUAL_SOURCE_LABEL_KEY to "网易云音乐",
            ),
        )
        val entry = CachedAudioEntry(
            cacheKey = "${STREAM_AUDIO_CACHE_KEY_PREFIX}abcdef",
            stableKey = cachedSong.stableKey,
            song = OfflineAudioCacheIndex.stripForIndex(cachedSong),
            ext = "",
            mimeType = "audio/flac",
            cachedBytes = 10_000_000L,
            totalBytes = 10_000_000L,
            complete = true,
        )
        val bareHost = cachedSong.copy(durationMs = 0L, platformData = emptyMap())
        val offline = entry.toOfflinePlayableSong(bareHost)
        assertEquals(226_000L, offline.durationMs)
        assertEquals(MusicSource.NETEASE.name, offline.platformData[PLAYBACK_ACTUAL_SOURCE_KEY])
        assertEquals("网易云音乐", offline.platformData[PLAYBACK_ACTUAL_SOURCE_LABEL_KEY])
        assertEquals("audio/flac", offline.platformData[PLAYBACK_ACTUAL_STREAM_TYPE_KEY])
        // Normalized full MIME types must survive pluginStreamMimeType() round-trip!
        assertEquals("audio/flac", pluginStreamMimeType(offline.platformData[PLAYBACK_ACTUAL_STREAM_TYPE_KEY]))
        assertEquals("audio/mp4", pluginStreamMimeType("audio/mp4; codecs=\"mp4a.40.2\""))

        // When cached entry is original source, stale playback_actual_* on hostSong must be stripped.
        val originalEntry = CachedAudioEntry(
            cacheKey = "${STREAM_AUDIO_CACHE_KEY_PREFIX}orig01",
            stableKey = bareHost.stableKey,
            song = OfflineAudioCacheIndex.stripForIndex(bareHost.copy(durationMs = 226_000L)),
            ext = "flac",
            mimeType = "audio/flac",
            cachedBytes = 10_000_000L,
            totalBytes = 10_000_000L,
            complete = true,
        )
        val staleOverlayHost = bareHost.copy(
            platformData = mapOf(
                PLAYBACK_ACTUAL_SOURCE_KEY to MusicSource.KUGOU.name,
                PLAYBACK_ACTUAL_SOURCE_LABEL_KEY to "酷狗音乐",
            ),
        )
        val rebuiltOriginal = originalEntry.toOfflinePlayableSong(staleOverlayHost)
        assertNull(rebuiltOriginal.platformData[PLAYBACK_ACTUAL_SOURCE_KEY])
        assertNull(rebuiltOriginal.platformData[PLAYBACK_ACTUAL_SOURCE_LABEL_KEY])
    }
}
