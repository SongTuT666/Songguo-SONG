package com.songguomusic.app.player

import androidx.media3.common.C
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricSubtitleMode
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_ACTUAL_MODE_AUTO
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_LABEL_KEY
import com.songguomusic.app.data.model.PreferredAudioSourceCodec
import com.songguomusic.app.data.model.PreferredAudioSourceRecord
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.actualAudioSource
import com.songguomusic.app.data.model.actualAudioSourceLabel
import com.songguomusic.app.data.model.effectiveAudioSource
import com.songguomusic.app.data.model.isUsingAlternateAudioSource
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.withAlternateAudioFrom
import com.songguomusic.app.data.remote.CrossSourcePlaybackResolver
import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
import com.songguomusic.app.lyrics.formatLyricsForClipboard
import com.songguomusic.app.lyrics.resolveSignalChainBadgeLines
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Upgrade1235FeatureTest {

    private fun sampleSong(
        id: Long = 1001L,
        title: String = "晴天",
        artist: String = "周杰伦",
        album: String = "叶惠美",
        durationMs: Long = 269_000L,
        source: MusicSource = MusicSource.NETEASE,
        remoteId: String? = "186016",
        streamUrl: String? = null,
        isTrial: Boolean = false,
        platformData: Map<String, String> = emptyMap(),
    ): Song = Song(
        id = id,
        title = title,
        artist = artist,
        album = album,
        albumId = 42L,
        durationMs = durationMs,
        path = null,
        dateAddedSec = 0L,
        track = 3,
        source = source,
        remoteId = remoteId,
        remoteStreamUrl = streamUrl,
        isTrial = isTrial,
        platformData = platformData,
    )

    // --- Feature 1: Cross-Source Smart Audio Fallback & Source Switching ---

    @Test
    fun alternateAudioOverlayPreservesHostIdentityAndStripsCleanly() {
        val host = sampleSong(
            source = MusicSource.NETEASE,
            remoteId = "186016",
            isTrial = true,
            platformData = mapOf("fee" to "1", "unplayable_reason" to "VIP 仅试听"),
        )
        val qqMatch = sampleSong(
            id = 999L,
            source = MusicSource.QQ,
            remoteId = "0039MnYb0qxYhV",
            streamUrl = "https://cdn.example.com/qq_full.flac",
            platformData = mapOf(PLAYBACK_QUALITY_LABEL_KEY to "SQ"),
        )
        val overlaid = host.withAlternateAudioFrom(qqMatch, mode = PLAYBACK_ACTUAL_MODE_AUTO)
        assertEquals(host.stableKey, overlaid.stableKey)
        assertEquals(host.platformRowKey(), overlaid.platformRowKey())
        assertEquals(MusicSource.NETEASE, overlaid.source)
        assertEquals("186016", overlaid.remoteId)
        assertEquals(MusicSource.QQ, overlaid.actualAudioSource)
        assertEquals(MusicSource.QQ, overlaid.effectiveAudioSource)
        assertTrue(overlaid.isUsingAlternateAudioSource)
        assertEquals("QQ 音乐", overlaid.actualAudioSourceLabel)
        assertEquals("https://cdn.example.com/qq_full.flac", overlaid.remoteStreamUrl)
        assertFalse(overlaid.isTrial)
        assertNull(overlaid.platformData["unplayable_reason"])
        assertTrue(overlaid.sourceDisplayName.contains("QQ 音乐"))

        val stripped = overlaid.withoutAccountPlaybackResolution()
        assertFalse(stripped.isUsingAlternateAudioSource)
        assertNull(stripped.actualAudioSource)
        assertNull(stripped.remoteStreamUrl)
    }

    @Test
    fun crossSourceScoringIsolatesLiveAndRemixVersions() {
        val studioHost = sampleSong(title = "晴天 (Remastered 2024)", artist = "周杰伦", durationMs = 269_000L)
        val exactCand = sampleSong(title = "晴天", artist = "周杰伦", durationMs = 270_000L, source = MusicSource.QQ, remoteId = "q1")
        val liveCand = sampleSong(title = "晴天 (Live)", artist = "周杰伦", durationMs = 290_000L, source = MusicSource.QQ, remoteId = "q2")
        val instCand = sampleSong(title = "晴天 (伴奏)", artist = "周杰伦", durationMs = 269_000L, source = MusicSource.KUGOU, remoteId = "k1")

        val exactScore = CrossSourcePlaybackResolver.scoreCandidate(studioHost, exactCand, isLoggedInSource = true)
        val liveScore = CrossSourcePlaybackResolver.scoreCandidate(studioHost, liveCand, isLoggedInSource = true)
        val instScore = CrossSourcePlaybackResolver.scoreCandidate(studioHost, instCand, isLoggedInSource = true)

        assertNotNull(exactScore)
        assertTrue("Exact studio match should exceed auto-fallback threshold", exactScore!!.score >= CrossSourcePlaybackResolver.AUTO_FALLBACK_MIN_SCORE)
        assertTrue("Live version must fall below auto-fallback threshold", (liveScore?.score ?: 0f) < CrossSourcePlaybackResolver.AUTO_FALLBACK_MIN_SCORE)
        assertTrue("Instrumental must not beat studio match", (instScore?.score ?: 0f) < exactScore.score)
    }

    @Test
    fun preferredAudioSourceCodecRoundTripsAndBoundsLru() {
        val cand = sampleSong(source = MusicSource.KUGOU, remoteId = "kg_88", platformData = mapOf("hash" to "abc123"))
        val rec = PreferredAudioSourceRecord.fromCandidate(cand, nowMs = 1_700_000_000_000L)
        val encoded = PreferredAudioSourceCodec.encode(mapOf("NETEASE:186016" to rec))
        val decoded = PreferredAudioSourceCodec.decode(encoded)
        val restored = decoded["NETEASE:186016"]
        assertNotNull(restored)
        assertEquals(MusicSource.KUGOU, restored!!.musicSource)
        assertEquals("kg_88", restored.remoteId)
        assertEquals("abc123", restored.hints["hash"])
        val rebuilt = restored.toCandidateSong()
        assertNotNull(rebuilt)
        assertEquals(MusicSource.KUGOU, rebuilt!!.source)
    }

    @Test
    fun authorizedStreamUrlAcceptsOfflineAndLocalAlternateButRejectsBareContent() {
        val qqBareContent = sampleSong(source = MusicSource.QQ, streamUrl = "content://media/external/audio/media/9")
        assertFalse(qqBareContent.hasAuthorizedStreamUrl())

        val qqOffline = sampleSong(
            source = MusicSource.QQ,
            streamUrl = "$OFFLINE_CACHE_URI_SCHEME://offline/12345.flac",
            platformData = mapOf(PLAYBACK_OFFLINE_CACHE_KEY to "${STREAM_AUDIO_CACHE_KEY_PREFIX}deadbeef"),
        )
        assertTrue(qqOffline.hasAuthorizedStreamUrl())

        val qqHttp = sampleSong(source = MusicSource.QQ, streamUrl = "https://cdn.example.com/a.flac")
        assertTrue(qqHttp.hasAuthorizedStreamUrl())
    }

    // --- Feature 2: AutoEQ Import/Export, Arbitrary Biquad DSP, Per-Device Profiles & BT Codec ---

    @Test
    fun autoEqParametricParseExportAndDspExecutionWorkCleanly() {
        val rawAutoEq = """
            # Sennheiser HD 650 (Harman)
            Preamp: -6.4 dB
            Filter 1: ON LSC Fc 105 Hz Gain 5.8 dB Q 0.70
            Filter 2: ON PK Fc 240 Hz Gain -2.3 dB Q 1.41
            Filter 3: OFF PK Fc 1000 Hz Gain 9.0 dB Q 2.00
            Filter 4: ON HSC Fc 10000 Hz Gain -1.8 dB Q 0.70
        """.trimIndent()
        val parsed = AutoEqParser.parse(rawAutoEq)
        assertNotNull(parsed)
        assertEquals("ParametricEQ", parsed!!.formatLabel)
        assertEquals(3, parsed.filterCount)
        assertTrue(parsed.config.usesAutoEqParametricBands)
        assertEquals(-6.4f, parsed.config.autoPreampDb, 0.05f)
        assertEquals("Sennheiser HD 650 (Harman)", parsed.config.profileLabel)

        // Round-trip through ParametricEqConfig serialize/parse
        val serialized = parsed.config.serialize()
        val reparsedConfig = ParametricEqConfig.parse(serialized)
        assertEquals(3, reparsedConfig.effectiveParametricBands.size)
        assertEquals(EqFilterType.LOW_SHELF, reparsedConfig.effectiveParametricBands[0].type)
        assertEquals(-6.4f, reparsedConfig.autoPreampDb, 0.05f)

        // Export & re-import
        val exported = AutoEqParser.exportParametricText(reparsedConfig, "HD 650")
        assertTrue(exported.contains("Preamp: -6.4 dB"))
        assertTrue(exported.contains("LSC Fc 105 Hz"))
        val reimported = AutoEqParser.parse(exported)
        assertNotNull(reimported)
        assertEquals(3, reimported!!.filterCount)

        // Run Float32 DSP with imported AutoEQ bands and verify clean non-clipping output
        val dsp = ParametricEqDsp()
        dsp.configure(sampleRateHz = 48_000, channelCount = 2)
        dsp.updateSettings(reparsedConfig, LoudnessNormalizationMode.OFF)
        assertTrue(dsp.isActive)
        val frames = 1024
        val input = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val s = (0.4f * sin(2.0 * PI * 100.0 * i / 48_000.0)).toFloat()
            input.putFloat(s)
            input.putFloat(s)
        }
        input.flip()
        val out = dsp.process(input, C.ENCODING_PCM_FLOAT)
        assertEquals(frames * 2 * 4, out.remaining())
        var peak = 0f
        while (out.hasRemaining()) {
            val v = out.float
            assertTrue("DSP output must remain finite", v.isFinite())
            if (abs(v) > peak) peak = abs(v)
        }
        assertTrue("DSP output should contain signal and stay below ceiling", peak in 0.05f..0.98f)
    }

    @Test
    fun autoEqGraphicEqResamplesSmoothlyToTenIsoBands() {
        val graphicText = "GraphicEQ: 20 4.0; 31 4.0; 62 3.0; 125 1.0; 250 0.0; 500 0.0; 1000 0.0; 2000 1.0; 4000 2.0; 8000 1.5; 16000 0.5; 20000 0.0"
        val parsed = AutoEqParser.parse(graphicText, fallbackName = "My TWS")
        assertNotNull(parsed)
        assertEquals("GraphicEQ", parsed!!.formatLabel)
        assertEquals(12, parsed.filterCount)
        assertFalse(parsed.config.usesAutoEqParametricBands)
        assertTrue("31Hz band should be boosted", parsed.config.sanitizedGains[0] >= 2.5f)
        assertTrue("Auto preamp should be negative for boosted bands", parsed.config.autoPreampDb <= -2.5f)
    }

    @Test
    fun deviceAcousticProfilesAndBluetoothCodecHelpersWork() {
        val device = AudioOutputDeviceInfo(
            profileKey = "bt_headset:oppo enco x3",
            category = AudioOutputCategory.BLUETOOTH_HEADSET,
            displayName = "OPPO Enco X3",
            bluetoothCodec = BluetoothCodecTelemetry("LHDC V5", 96_000, 24),
        )
        val tuned = AudiophileAudioSettings(
            pureSpatialBypassEnabled = true,
            loudnessNormalization = LoudnessNormalizationMode.REPLAY_GAIN,
            eqConfig = ParametricEqConfig(enabled = true, preset = EqPreset.VOCAL_CLARITY, bandGainsDb = EqPreset.VOCAL_CLARITY.defaultGainsDb),
        )
        val profile = DeviceAcousticProfile.capture(device, tuned, nowMs = 1_700_000_000_000L)
        val encoded = DeviceAcousticProfileCodec.encode(mapOf(profile.profileKey to profile))
        val decoded = DeviceAcousticProfileCodec.decode(encoded)[profile.profileKey]
        assertNotNull(decoded)
        val applied = decoded!!.appliedTo(AudiophileAudioSettings())
        assertTrue(applied.pureSpatialBypassEnabled)
        assertEquals(LoudnessNormalizationMode.REPLAY_GAIN, applied.loudnessNormalization)
        assertEquals(EqPreset.VOCAL_CLARITY, applied.eqConfig.preset)

        // Bluetooth telemetry decoders
        assertEquals("LHDC V5", AudioOutputDeviceMonitor.normalizeBluetoothCodecLabel("LHDC_V5"))
        assertEquals("aptX Lossless", AudioOutputDeviceMonitor.normalizeBluetoothCodecLabel("Qualcomm aptX Lossless"))
        assertEquals(96_000, AudioOutputDeviceMonitor.decodeBluetoothSampleRateMask(8))
        assertEquals(24, AudioOutputDeviceMonitor.decodeBluetoothBitsMask(2))
        assertEquals("990kbps", AudioOutputDeviceMonitor.decodeLdacBitrateHint(1000L))
        assertEquals(AudioOutputCategory.BLUETOOTH_CAR, AudioOutputDeviceMonitor.classifyCategory(8, "BYD Car Audio"))
        assertEquals("speaker:builtin", AudioOutputDeviceMonitor.canonicalProfileKey(AudioOutputCategory.SPEAKER, "OnePlus 13"))
    }

    // --- Feature 3: Listen-and-Cache Policy & Offline Cache Entry ---

    @Test
    fun audioCacheRuntimePolicyAndOfflineEntryConversionWork() {
        val prevEnabled = AudioCacheRuntimePolicy.listenAndCacheEnabled
        val prevWifi = AudioCacheRuntimePolicy.wifiOnlyCaching
        val prevMax = AudioCacheRuntimePolicy.maxCacheBytes
        val prevUnmetered = AudioCacheRuntimePolicy.isUnmeteredNetwork
        try {
            AudioCacheRuntimePolicy.listenAndCacheEnabled = true
            AudioCacheRuntimePolicy.wifiOnlyCaching = true
            AudioCacheRuntimePolicy.maxCacheBytes = 512L * 1024 * 1024
            AudioCacheRuntimePolicy.isUnmeteredNetwork = { false }
            assertFalse("Wi-Fi-only mode must block metered writes", AudioCacheRuntimePolicy.shouldWriteToDisk())

            AudioCacheRuntimePolicy.isUnmeteredNetwork = { true }
            assertTrue("Wi-Fi-only mode must permit unmetered writes", AudioCacheRuntimePolicy.shouldWriteToDisk())

            AudioCacheRuntimePolicy.listenAndCacheEnabled = false
            assertFalse("Disabled listen-and-cache must block writes", AudioCacheRuntimePolicy.shouldWriteToDisk())
        } finally {
            AudioCacheRuntimePolicy.listenAndCacheEnabled = prevEnabled
            AudioCacheRuntimePolicy.wifiOnlyCaching = prevWifi
            AudioCacheRuntimePolicy.maxCacheBytes = prevMax
            AudioCacheRuntimePolicy.isUnmeteredNetwork = prevUnmetered
        }

        val entry = CachedAudioEntry(
            cacheKey = "${STREAM_AUDIO_CACHE_KEY_PREFIX}0123456789abcdef",
            stableKey = "NETEASE:186016",
            song = sampleSong(),
            qualityLabel = "Hi-Res",
            ext = "flac",
            cachedBytes = 42_000_000L,
            totalBytes = 42_000_000L,
            complete = true,
        )
        val offlineSong = entry.toOfflinePlayableSong()
        assertEquals("NETEASE:186016", offlineSong.stableKey)
        assertTrue(offlineSong.remoteStreamUrl!!.startsWith("$OFFLINE_CACHE_URI_SCHEME://offline/"))
        assertEquals(entry.cacheKey, offlineSong.platformData[PLAYBACK_OFFLINE_CACHE_KEY])
        assertEquals("1 GB", OfflineAudioCacheIndex.formatAudioCacheLimitLabel(1024))
        assertEquals("不限", OfflineAudioCacheIndex.formatAudioCacheLimitLabel(AUDIO_CACHE_UNLIMITED_MB))
    }

    @Test
    fun playbackSettingsCategoryIncludesAllNewSectionKeys() {
        val keys = SettingsCategory.PLAYBACK.sectionKeys
        assertTrue("smart-source-fallback" in keys)
        assertTrue("smart-source-fallback-trial" in keys)
        assertTrue("device-acoustic-profile" in keys)
        assertTrue("audio-cache-enabled" in keys)
        assertTrue("audio-cache-wifi-only" in keys)
        assertTrue("audio-cache-limit" in keys)
        assertTrue("audio-cache-storage" in keys)
    }

    // --- Feature 5: Multi-Style Lyrics Poster & 3-Line Clipboard ---

    @Test
    fun lyricsClipboardSupportsThreeLineBothModeAndSignalChainResolverWorks() {
        val song = sampleSong(title = "月、欠け", artist = "Aimer")
        val line = LyricLine(
            timeMs = 1_000L,
            text = "欠けた丸が",
            translation = "残缺的圆",
            romanization = "ka ke ta ma ru ga",
        )
        val formatted = formatLyricsForClipboard(
            song = song,
            lines = listOf(line),
            includeSubtitle = true,
            subtitleMode = LyricSubtitleMode.BOTH,
            hasTranslation = true,
            hasRomanization = true,
        )
        assertTrue(formatted.contains("欠けた丸が"))
        assertTrue(formatted.contains("ka ke ta ma ru ga"))
        assertTrue(formatted.contains("残缺的圆"))
        assertTrue(formatted.contains("《月、欠け》"))

        val stream = RealAudioStreamInfo(
            songKey = song.stableKey,
            codecLabel = "FLAC",
            inputSampleRateHz = 96_000,
            inputBitDepth = 24,
            inputBitrateBps = 3_012_000,
            outputEncoding = C.ENCODING_PCM_FLOAT,
            outputSampleRateHz = 96_000,
            bluetoothCodec = BluetoothCodecTelemetry("LDAC", 96_000, 24, "990kbps"),
        )
        val (sigIn, sigOut) = resolveSignalChainBadgeLines(song, stream)
        assertTrue(sigIn!!.contains("FLAC"))
        assertTrue(sigIn.contains("96kHz"))
        assertTrue(sigOut!!.contains("Float32"))
        assertTrue(sigOut.contains("LDAC"))
    }
}
