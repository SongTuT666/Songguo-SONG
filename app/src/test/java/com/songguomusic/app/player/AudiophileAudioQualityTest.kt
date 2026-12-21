package com.songguomusic.app.player

import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.entitlementDeniedPlaybackQualities
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.data.model.inferPlaybackQuality
import com.songguomusic.app.data.model.mergeEntitlementDeniedQualities
import com.songguomusic.app.data.model.playbackQualityCap
import com.songguomusic.app.data.model.playbackQualityRank
import com.songguomusic.app.data.model.unavailablePlaybackQualities
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.remote.bodianBitratePlan
import com.songguomusic.app.data.remote.bodianStreamQualityLevel
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.classifyKugouRelatedQuality
import com.songguomusic.app.data.remote.extractKugouPlaybackMatch
import com.songguomusic.app.data.remote.kugouPlaybackCandidates
import com.songguomusic.app.data.remote.qqPlaybackCandidates
import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
import com.songguomusic.app.ui.components.artworkSelectedQualityAccent
import com.songguomusic.app.ui.components.isPlaybackQualityUnavailableForSong
import com.songguomusic.app.ui.components.localOrPluginStreamBadge
import com.songguomusic.app.ui.motion.elasticCapsuleMenuBounds
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiophileAudioQualityTest {

    @Test
    fun parametricEqConfigSerializesRoundTripAndComputesAutoPreamp() {
        val original = ParametricEqConfig(
            enabled = true,
            preset = EqPreset.BASS_BOOST,
            bandGainsDb = listOf(6f, 4.5f, 2f, 0f, -1.5f, 0f, 0.5f, 1f, 2f, 1.5f),
        )
        assertEquals(-6f, original.autoPreampDb, 0.01f)
        assertTrue(original.hasNonZeroGain)

        val parsed = ParametricEqConfig.parse(original.serialize())
        assertEquals(original.enabled, parsed.enabled)
        assertEquals(original.preset, parsed.preset)
        assertEquals(original.sanitizedGains, parsed.sanitizedGains)
    }

    @Test
    fun parametricEqDspPreventsDigitalClippingUnderHeavyBoost() {
        val dsp = ParametricEqDsp()
        dsp.configure(sampleRateHz = 48_000, channelCount = 2)
        dsp.updateSettings(
            eqConfig = ParametricEqConfig(
                enabled = true,
                preset = EqPreset.CUSTOM,
                bandGainsDb = listOf(12f, 12f, 8f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            ),
            loudness = LoudnessNormalizationMode.OFF,
        )
        assertTrue(dsp.isActive)

        // Generate 4096 stereo frames of a full-scale 62 Hz sine wave in Float32
        val frames = 4096
        val input = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val v = (0.98 * sin(2.0 * PI * 62.0 * i / 48_000.0)).toFloat()
            input.putFloat(v)
            input.putFloat(v)
        }
        input.flip()

        val output = dsp.process(input, C.ENCODING_PCM_FLOAT)
        assertEquals(frames * 2 * 4, output.remaining())
        var maxPeak = 0f
        while (output.hasRemaining()) {
            val s = output.getFloat()
            assertTrue("Sample must be finite", s.isFinite())
            if (abs(s) > maxPeak) maxPeak = abs(s)
        }
        assertTrue("Auto preamp + soft limiter must keep peak <= 0.98, got $maxPeak", maxPeak <= 0.98f)
        assertTrue("Output signal must not collapse to silence", maxPeak > 0.25f)
    }

    @Test
    fun parametricEqDspBoostsTargetBandRelativeToUnboostedReference() {
        val sampleRate = 48_000
        val frames = 4800

        fun rmsAtFrequency(freqHz: Double, gains: List<Float>): Double {
            val dsp = ParametricEqDsp()
            dsp.configure(sampleRateHz = sampleRate, channelCount = 1)
            dsp.updateSettings(
                eqConfig = ParametricEqConfig(enabled = true, preset = EqPreset.CUSTOM, bandGainsDb = gains),
                loudness = LoudnessNormalizationMode.OFF,
            )
            val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
            for (i in 0 until frames) {
                input.putFloat((0.25 * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat())
            }
            input.flip()
            val output = dsp.process(input, C.ENCODING_PCM_FLOAT)
            // Skip first 1000 frames for transient settle
            var sumSq = 0.0
            var count = 0
            for (i in 0 until frames) {
                val s = output.getFloat()
                if (i >= 1000) {
                    sumSq += s * s
                    count++
                }
            }
            return sqrt(sumSq / count)
        }

        // Band 5 is 1000 Hz; boost band 5 by +6 dB (auto-preamp -6 dB -> 1 kHz stays ~unity, 62 Hz drops ~6 dB)
        val gains = listOf(0f, 0f, 0f, 0f, 0f, 6f, 0f, 0f, 0f, 0f)
        val rms1k = rmsAtFrequency(1000.0, gains)
        val rms62 = rmsAtFrequency(62.0, gains)
        assertTrue(
            "1 kHz band must be significantly stronger than untouched 62 Hz band (1k=$rms1k vs 62=$rms62)",
            rms1k > rms62 * 1.7,
        )
    }

    @Test
    fun parseReplayGainReadsId3TxxxAndVorbisCommentTags() {
        val vorbisMeta = Metadata(
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "-7.25 dB"),
            VorbisComment("REPLAYGAIN_TRACK_PEAK", "0.98812"),
        )
        val parsedVorbis = parseReplayGainFromMetadata(vorbisMeta)
        assertNotNull(parsedVorbis)
        assertEquals(-7.25f, parsedVorbis!!.trackGainDb, 0.01f)
        assertEquals(0.98812f, parsedVorbis.trackPeak!!, 0.001f)

        val id3Meta = Metadata(
            TextInformationFrame("TXXX", "replaygain_track_gain", listOf("-4.5 dB")),
        )
        val parsedId3 = parseReplayGainFromMetadata(id3Meta)
        assertNotNull(parsedId3)
        assertEquals(-4.5f, parsedId3!!.trackGainDb, 0.01f)
    }

    @Test
    fun crossfadeAntiClipHeadroomPreventsMidpointOverloadAndPreservesEndpoints() {
        assertEquals(1f, crossfadeAntiClipHeadroom(0f), 0.001f)
        assertEquals(1f, crossfadeAntiClipHeadroom(1f), 0.001f)
        val midHeadroom = crossfadeAntiClipHeadroom(0.5f)
        // Equal-power sum at midpoint is sqrt(0.5)+sqrt(0.5) = 1.4142; multiplied by headroom must stay <= 1.15
        val combinedPeak = 1.4142135f * midHeadroom
        assertTrue("Midpoint combined gain must stay controlled, got $combinedPeak", combinedPeak <= 1.15f)
        assertTrue("Midpoint must not dip excessively, got $midHeadroom", midHeadroom >= 0.72f)
    }

    @Test
    fun realAudioStreamInfoFormatsHiResAndBitPerfectSummaries() {
        val info = RealAudioStreamInfo(
            songKey = "LOCAL:1",
            codecLabel = "FLAC",
            inputSampleRateHz = 96_000,
            inputBitDepth = 24,
            inputBitrateBps = 3_120_000,
            channelCount = 2,
            outputEncoding = C.ENCODING_PCM_FLOAT,
            outputSampleRateHz = 96_000,
            usbBitPerfectActive = false,
            pureSpatialBypass = true,
        )
        assertTrue(info.hasVerifiedStream)
        assertTrue(info.isHiResStream)
        assertTrue(info.isHighPrecisionOutput)
        assertEquals("Hi-Res", info.shortLocalBadge())
        assertEquals("FLAC · 24bit / 96kHz · 3120kbps", info.formatInputSummary())
        assertEquals("Float32 高精 · 96kHz · 纯净防染音", info.formatOutputSummary())

        val usbInfo = info.copy(usbBitPerfectActive = true, outputEncoding = C.ENCODING_PCM_24BIT)
        assertEquals("USB Bit-Perfect 独占 · 96kHz · 24bit", usbInfo.formatOutputSummary())
    }

    @Test
    fun kugouSourceAwareRankFixesSkyJymasterInversion() {
        val jymasterRank = playbackQualityRank(MusicSource.KUGOU, PlaybackQuality.JYMASTER)
        val vividRank = playbackQualityRank(MusicSource.KUGOU, PlaybackQuality.VIVID)
        val skyRank = playbackQualityRank(MusicSource.KUGOU, PlaybackQuality.SKY)
        val hiResRank = playbackQualityRank(MusicSource.KUGOU, PlaybackQuality.HI_RES)
        assertTrue("Kugou JYMASTER must outrank VIVID", jymasterRank > vividRank)
        assertTrue("Kugou VIVID must outrank SKY", vividRank > skyRank)
        assertTrue("Kugou SKY must outrank HI_RES", skyRank > hiResRank)

        // When Kugou song cap is VIVID, JYMASTER is unavailable while SKY remains available!
        assertTrue(
            isPlaybackQualityUnavailableForSong(
                quality = PlaybackQuality.JYMASTER,
                qualityCap = PlaybackQuality.VIVID,
                unavailableQualities = emptySet(),
                qualityAvailabilityKnown = false,
                source = MusicSource.KUGOU,
            ),
        )
        assertFalse(
            isPlaybackQualityUnavailableForSong(
                quality = PlaybackQuality.SKY,
                qualityCap = PlaybackQuality.VIVID,
                unavailableQualities = emptySet(),
                qualityAvailabilityKnown = false,
                source = MusicSource.KUGOU,
            ),
        )
    }

    @Test
    fun kugouRelatedBitrateAndScopedV6MatchAndOggHashesWork() {
        // 16-bit/44.1k FLAC at 1050 kbps must stay LOSSLESS, not HI_RES
        assertEquals(PlaybackQuality.LOSSLESS, classifyKugouRelatedQuality(1_050L, null))
        assertEquals(PlaybackQuality.HI_RES, classifyKugouRelatedQuality(2_100L, null))

        // Scoped v6 match returns the exact owning object so sibling relate_goods metadata doesn't bleed
        val v6Json = Json.parseToJsonElement(
            """
            {
              "status": 1,
              "data": [
                {
                  "quality": "128",
                  "bitrate": 128,
                  "relate_goods": [
                    {
                      "quality": "flac",
                      "bitrate": 980,
                      "info": { "url": ["https://fs.open.kugou.com/good_sq.flac"] }
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        ).jsonObject
        val match = extractKugouPlaybackMatch(v6Json)
        assertNotNull(match)
        assertEquals("https://fs.open.kugou.com/good_sq.flac", match!!.first)
        assertEquals("\"flac\"", match.second["quality"].toString())

        // Unused ogg_320_hash / ogg_128_hash are now wired into Kugou candidates
        val ogg320 = "a".repeat(32)
        val ogg128 = "b".repeat(32)
        val song = Song(
            id = 1L, title = "Test", artist = "A", album = "B", albumId = 1L, durationMs = 200_000L,
            path = null, dateAddedSec = 0L, track = 1, source = MusicSource.KUGOU, remoteId = ogg128,
            platformData = mapOf("ogg_320_hash" to ogg320, "ogg_128_hash" to ogg128),
        )
        val highCandidates = kugouPlaybackCandidates(song, ogg128, PlaybackQuality.HIGH)
        assertTrue(highCandidates.any { it.quality == PlaybackQuality.HIGH && it.hash == ogg320 })
        assertTrue(highCandidates.any { it.quality == PlaybackQuality.STANDARD && it.hash == ogg128 })
    }

    @Test
    fun qqCatalogParsesFileSizesAndCandidatesIncludeRs01AndOgg() {
        val candidates = qqPlaybackCandidates(PlaybackQuality.JYMASTER)
        assertEquals(listOf("AI00", "RS01", "F000", "M800", "O800", "O600", "M500", "C400"), candidates.map { it.prefix })

        val qqJson = Json.parseToJsonElement(
            """
            {
              "mid": "001TestMid0001",
              "id": 999001,
              "name": "HiRes Song",
              "interval": 240,
              "singer": [{"mid": "002Singer001", "name": "Tester"}],
              "album": {"mid": "003Album0001", "name": "Album"},
              "file": {
                "media_mid": "001MediaMid001",
                "size_hires": 0,
                "size_flac": 32400123,
                "size_320mp3": 9600000,
                "size_128mp3": 3840000
              }
            }
            """.trimIndent(),
        ).jsonObject
        val song = parseQqCatalogSong(qqJson)
        assertNotNull(song)
        assertTrue(PlaybackQuality.LOSSLESS in song!!.availablePlaybackQualities.orEmpty())
        assertTrue(PlaybackQuality.HIGH in song.availablePlaybackQualities.orEmpty())
        assertTrue(PlaybackQuality.STANDARD in song.availablePlaybackQualities.orEmpty())
        assertTrue(PlaybackQuality.JYMASTER in song.unavailablePlaybackQualities.orEmpty())
    }

    @Test
    fun bodianAndNeteaseAndLocalBadgeBehaveAccurately() {
        assertEquals(listOf(20000, 2000, 320, 128), bodianBitratePlan(PlaybackQuality.HI_RES))
        assertEquals(PlaybackQuality.HI_RES, bodianStreamQualityLevel("flac", 20_000L))
        assertEquals(PlaybackQuality.STANDARD, bodianStreamQualityLevel("", 2000L))

        // NetEase preserves requested SKY/JYMASTER when level is omitted and bitrate is lossless-class
        assertEquals(PlaybackQuality.SKY, inferPlaybackQuality(null, 1_100_000L, PlaybackQuality.SKY))
        assertEquals(PlaybackQuality.JYMASTER, inferPlaybackQuality(null, 1_900_000L, PlaybackQuality.JYMASTER))

        // Local badge falls back to MediaStore MIME/bitrate metadata when idle
        val localFlac = Song(
            id = 7L, title = "Track", artist = "Artist", album = "Album", albumId = 1L, durationMs = 210_000L,
            path = "/storage/emulated/0/Music/track.flac", dateAddedSec = 0L, track = 1,
            source = MusicSource.LOCAL,
            platformData = mapOf("local_mime_type" to "audio/flac", "local_bitrate_bps" to "2400000"),
        )
        assertEquals("Hi-Res", localOrPluginStreamBadge(localFlac, null))

        // New audiophile settings keys are registered in SettingsCategory.PLAYBACK
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("high-precision-float"))
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("usb-bit-perfect"))
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("pure-spatial-bypass"))
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("loudness-normalization"))
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("parametric-eq"))
    }

    @Test
    fun downwardQualitySwitchPreservesCapAndEntitlementDenials() {
        val baseSong = Song(
            id = 42L, title = "CapTest", artist = "Artist", album = "Album", albumId = 1L, durationMs = 200_000L,
            path = null, dateAddedSec = 0L, track = 1, source = MusicSource.KUGOU, remoteId = "hash42",
        )
        // Initial auto-fallback from JYMASTER to LOSSLESS establishes cap = LOSSLESS.
        val capped = baseSong.withPlaybackQuality(PlaybackQuality.JYMASTER, PlaybackQuality.LOSSLESS)
        assertEquals(PlaybackQuality.LOSSLESS, capped.playbackQualityCap)

        // Switching down to HIGH or re-confirming LOSSLESS must preserve cap = LOSSLESS so JYMASTER/HI_RES never light up.
        val switchedDown = capped.withPlaybackQuality(PlaybackQuality.HIGH, PlaybackQuality.HIGH)
        assertEquals(PlaybackQuality.LOSSLESS, switchedDown.playbackQualityCap)
        assertTrue(
            isPlaybackQualityUnavailableForSong(
                quality = PlaybackQuality.JYMASTER,
                qualityCap = switchedDown.playbackQualityCap,
                unavailableQualities = switchedDown.unavailablePlaybackQualities.orEmpty() + switchedDown.entitlementDeniedPlaybackQualities,
                qualityAvailabilityKnown = switchedDown.hasPlaybackQualityAvailability,
                source = MusicSource.KUGOU,
            ),
        )

        // Succeeding at a strictly higher tier (HI_RES > LOSSLESS) clears the stale cap.
        val upgraded = switchedDown.withPlaybackQuality(PlaybackQuality.HI_RES, PlaybackQuality.HI_RES)
        assertNull(upgraded.playbackQualityCap)

        // Entitlement denials do NOT flip hasPlaybackQualityAvailability and are wiped on account change.
        val denied = baseSong.mergeEntitlementDeniedQualities(denied = setOf(PlaybackQuality.JYMASTER, PlaybackQuality.VIVID))
        assertFalse(denied.hasPlaybackQualityAvailability)
        assertEquals(setOf(PlaybackQuality.JYMASTER, PlaybackQuality.VIVID), denied.entitlementDeniedPlaybackQualities)
        val afterPartialSuccess = denied.mergeEntitlementDeniedQualities(cleared = setOf(PlaybackQuality.VIVID))
        assertEquals(setOf(PlaybackQuality.JYMASTER), afterPartialSuccess.entitlementDeniedPlaybackQualities)
        val afterAccountChange = afterPartialSuccess.withoutAccountPlaybackResolution()
        assertTrue(afterAccountChange.entitlementDeniedPlaybackQualities.isEmpty())
    }

    @Test
    fun elasticCapsuleMenuBoundsSupportsZeroNegativeReboundForCompactQualityChip() {
        val chip = Rect(left = 100f, top = 700f, right = 180f, bottom = 736f) // 80x36 px compact chip
        val menu = Rect(left = 80f, top = 300f, right = 480f, bottom = 680f) // 400x380 px menu
        val zeroRebound = elasticCapsuleMenuBounds(
            chip, menu, progress = -0.15f, density = 3f, allowNegativeOvertravel = false,
        )
        assertEquals(chip, zeroRebound)

        val boundedElastic = elasticCapsuleMenuBounds(
            chip, menu, progress = -0.15f, density = 3f, allowNegativeOvertravel = true,
        )
        assertTrue(boundedElastic.height >= chip.height * 0.85f)
        assertTrue(boundedElastic.width >= chip.width * 0.90f)

        // Cover-derived selected row accent tracks warm vs cool cover hues cleanly.
        val warmDark = artworkSelectedQualityAccent(Color(0xFF6B3E26), glassDark = true)
        assertTrue("Warm cover dark accent should be reddish-warm: $warmDark", warmDark.red > warmDark.blue + 0.15f)
        val coolDark = artworkSelectedQualityAccent(Color(0xFF154E78), glassDark = true)
        assertTrue("Cool cover dark accent should stay cool: $coolDark", coolDark.blue > coolDark.red + 0.15f)
        val neutralDark = artworkSelectedQualityAccent(Color(0xFF404040), glassDark = true)
        assertTrue("Monochrome cover stays neutral silver-white: $neutralDark", abs(neutralDark.red - neutralDark.blue) < 0.05f)
    }
}
