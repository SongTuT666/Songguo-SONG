package com.songguomusic.app.player.fusion

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.visual.emily.StageBeatBandCache
import com.songguomusic.app.visual.emily.computeStagePreviewTargetBytes
import com.songguomusic.app.visual.emily.shouldPreferLowBitrateAnalysis
import com.songguomusic.app.visual.emily.stageCurveKey
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AiSpeedupPhase2Test {
    @get:Rule
    val tempRoot = TemporaryFolder()

    private fun buildRawBeatBands(
        rate: Int = 44100,
        monoFrames: Int = 44100,
        nBands: Int = 100,
        nFlux: Int = 100,
    ): ByteArray {
        val total = StageBeatBandCache.RAW_HEADER_BYTES + (4 * nBands + nFlux) * 4
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(StageBeatBandCache.MAGIC)
        buf.putInt(StageBeatBandCache.RAW_VERSION)
        buf.putInt(rate)
        buf.putInt(monoFrames)
        buf.putInt(nBands)
        buf.putInt(nFlux)
        for (b in 0 until 4) {
            for (i in 0 until nBands) buf.putFloat((b + 1) * 0.1f + i * 0.001f)
        }
        for (i in 0 until nFlux) buf.putFloat(i * 0.25f)
        return buf.array()
    }

    @Test
    fun stageBeatBandCacheRoundTripsAndFailsClosedOnCorruptionOrScopeMismatch() {
        val cache = StageBeatBandCache(File(tempRoot.root, "beat-v1"))
        val digest = "a".repeat(64)
        val raw = buildRawBeatBands(rate = 44100, monoFrames = 44100, nBands = 100, nFlux = 100)
        assertTrue(StageBeatBandCache.validRawPayload(raw))

        fun id(token: String) = stageCurveKey("grant-1", "song-1", "hi-res", token)
        val key44 = id("44100-$digest")
        cache.write(key44, raw)

        // Exact & rate-compatible hits match; different grant/digest fail closed.
        assertArrayEquals(raw, cache.read(key44))
        assertArrayEquals(raw, cache.readCompatible("48000-$digest", ::id))
        assertNull(cache.readCompatible("48000-$digest") { stageCurveKey("grant-2", "song-1", "hi-res", it) })
        assertNull(cache.readCompatible("48000-${"b".repeat(64)}", ::id))

        // Corrupting a single byte in the persisted file triggers CRC32 rejection and cleanup.
        val persisted = File(File(tempRoot.root, "beat-v1"), "$key44.beat")
        assertTrue(persisted.isFile)
        val tampered = persisted.readBytes()
        tampered[tampered.lastIndex - 5] = (tampered[tampered.lastIndex - 5].toInt() xor 0xFF).toByte()
        persisted.writeBytes(tampered)
        val freshCache = StageBeatBandCache(File(tempRoot.root, "beat-v1"))
        assertNull(freshCache.read(key44))
        assertFalse(persisted.exists())
    }

    @Test
    fun stageBeatBandWireEnvelopeEmbedsVerifiedDigestAndPreservesFloatPayloads() {
        val digest = "0123456789abcdef".repeat(4)
        val raw = buildRawBeatBands(rate = 48000, monoFrames = 96000, nBands = 200, nFlux = 200)
        val wire = StageBeatBandCache.wrapWithDigest(digest, raw)
        assertNotNull(wire)
        val bytes = requireNotNull(wire)
        assertEquals(StageBeatBandCache.WIRE_HEADER_BYTES + (4 * 200 + 200) * 4, bytes.size)

        val dv = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(StageBeatBandCache.MAGIC, dv.int)
        assertEquals(StageBeatBandCache.WIRE_VERSION, dv.int)
        assertEquals(48000, dv.int)
        assertEquals(96000, dv.int)
        assertEquals(200, dv.int)
        assertEquals(200, dv.int)
        val embeddedDigest = String(bytes, 24, 64, Charsets.US_ASCII)
        assertEquals(digest, embeddedDigest)

        // Payload floats start at offset 88 and match raw offset 24 bit-for-bit.
        assertArrayEquals(
            raw.copyOfRange(StageBeatBandCache.RAW_HEADER_BYTES, raw.size),
            bytes.copyOfRange(StageBeatBandCache.WIRE_HEADER_BYTES, bytes.size),
        )

        // Reject invalid digests or malformed raw payloads.
        assertNull(StageBeatBandCache.wrapWithDigest("not-a-sha256", raw))
        assertNull(StageBeatBandCache.wrapWithDigest(digest, ByteArray(16)))
        assertFalse(StageBeatBandCache.validRawPayload(raw.copyOf(raw.size - 4)))
    }

    @Test
    fun phase2NativeLibrariesStayCompactAndBeatmapRetainsFallback() {
        assertTrue(File("src/main/jniLibs/arm64-v8a/libonnxruntime.so").length() in 1_000_000L..2_600_000L)
        assertTrue(File("src/main/jniLibs/arm64-v8a/libsongstems.so").length() in 8_000L..64_000L)
        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")) {
            val lib = File("src/main/jniLibs/$abi/libsongvocal.so")
            assertTrue("Missing $abi libsongvocal.so", lib.isFile)
            assertTrue("$abi libsongvocal.so size out of bounds: ${lib.length()}", lib.length() in 8_000L..64_000L)
        }

        val beatmap = File("src/main/assets/emily/beatmap.js").readText(Charsets.UTF_8)
        assertTrue(beatmap.contains("/emily/native-stage/"))
        assertTrue(beatmap.contains("parseNativeStageBands"))
        assertTrue(beatmap.contains("analyzeMusicTempoFromFluxInWorker"))
        // Existing AudioContext fallback path remains intact.
        assertTrue(beatmap.contains("dc.decodeAudioData"))
        assertTrue(beatmap.contains("computeBeatBandsInWorker"))
    }

    @Test
    fun aiStageReliabilityAndCrashSafetyContractsHold() {
        // P0 crash regression guard: openCompleteAnalysisAudio must use SynchronizedCacheInputStream
        // with reader-ref acquisition, never raw unsynchronized DataSourceInputStream.
        val cacheSrc = File("src/main/java/com/songguomusic/app/player/NeighborAudioCache.kt").readText(Charsets.UTF_8)
        assertTrue(cacheSrc.contains("class SynchronizedCacheInputStream"))
        assertFalse(cacheSrc.contains("return androidx.media3.datasource.DataSourceInputStream"))

        // EmilySceneView must guard tracked() against unchecked RuntimeExceptions escaping into Chromium JNI,
        // sync Song via currentSongProvider before publishing mediaSource, and support RAM stage curve fallback.
        val emilySrc = File("src/main/java/com/songguomusic/app/visual/emily/EmilySceneView.kt").readText(Charsets.UTF_8)
        assertTrue(emilySrc.contains("catch (error: RuntimeException)"))
        assertTrue(emilySrc.contains("currentSongProvider"))
        assertTrue(emilySrc.contains("openMemoryStageCurve"))
        assertTrue(emilySrc.contains("callTimeout(90"))

        // SongVocalCurveService must self-start interactive native stage analysis on demand,
        // match by immutable StageIdentity (not ===), and wait patiently instead of aborting at 3.5s.
        val vocalSrc = File("src/main/java/com/songguomusic/app/visual/emily/SongVocalCurveService.kt").readText(Charsets.UTF_8)
        assertTrue(vocalSrc.contains("ensureInteractiveStageFlight"))
        assertTrue(vocalSrc.contains("data class StageIdentity"))
        assertTrue(vocalSrc.contains("INTERACTIVE_STAGE_WAIT_MS = 30_000L"))
        assertTrue(vocalSrc.contains("fun openMemoryStageCurve"))

        // Global foreground prewarm lives at AppRoot so entering Immersive from any tab hits RAM.
        val appRootSrc = File("src/main/java/com/songguomusic/app/ui/AppRoot.kt").readText(Charsets.UTF_8)
        assertTrue(appRootSrc.contains("RememberStageCurvePrewarm"))
        assertTrue(appRootSrc.contains("RememberNextStagePrewarm"))

        // Triple-fusion: progressive preview endpoint + JS preview upgrade + next-track prewarm.
        assertTrue(emilySrc.contains("/emily/stage-preview/"))
        val stageJs = File("src/main/assets/emily/song-stage.js").readText(Charsets.UTF_8)
        assertTrue(stageJs.contains("loadPreview:loadPreview"))
        assertTrue(stageJs.contains("origin==='prewarm'"))
        val beatmapJs = File("src/main/assets/emily/beatmap.js").readText(Charsets.UTF_8)
        assertTrue(beatmapJs.contains("/emily/stage-preview/"))
    }

    @Test
    fun tripleFusionStagePoliciesBoundPreviewThresholdAndLowBitrateSelection() {
        // Short tracks skip progressive preview; lossless & Hi-Res tracks cap preview prefix at 5 MiB.
        assertEquals(0L, computeStagePreviewTargetBytes(8L * 1024 * 1024, 40_000L))
        assertEquals(5L * 1024 * 1024, computeStagePreviewTargetBytes(60L * 1024 * 1024, 240_000L))
        assertEquals(384L * 1024, computeStagePreviewTargetBytes(1_500_000L, 240_000L))
        assertEquals(1024L * 1024, computeStagePreviewTargetBytes(null, 240_000L))

        val losslessKugou = Song(
            id = 1L,
            title = "Test",
            artist = "Artist",
            album = "Album",
            albumId = 1L,
            durationMs = 240_000L,
            path = null,
            dateAddedSec = 0L,
            track = 1,
            source = MusicSource.KUGOU,
            remoteId = "hash1",
            remoteStreamUrl = "https://example.com/a.flac",
        ).withPlaybackQuality(PlaybackQuality.LOSSLESS, PlaybackQuality.LOSSLESS)
        assertTrue(shouldPreferLowBitrateAnalysis(losslessKugou))
        assertTrue(shouldPreferLowBitrateAnalysis(losslessKugou.withPlaybackQuality(PlaybackQuality.JYMASTER, PlaybackQuality.JYMASTER)))
        assertTrue(shouldPreferLowBitrateAnalysis(losslessKugou.withPlaybackQuality(PlaybackQuality.SKY, PlaybackQuality.SKY)))
        assertTrue(shouldPreferLowBitrateAnalysis(losslessKugou.withPlaybackQuality(PlaybackQuality.VIVID, PlaybackQuality.VIVID)))
        assertFalse(shouldPreferLowBitrateAnalysis(losslessKugou.withPlaybackQuality(PlaybackQuality.HIGH, PlaybackQuality.HIGH)))
        assertFalse(shouldPreferLowBitrateAnalysis(losslessKugou.withPlaybackQuality(PlaybackQuality.STANDARD, PlaybackQuality.STANDARD)))
        assertFalse(shouldPreferLowBitrateAnalysis(losslessKugou.copy(isTrial = true)))
        assertFalse(shouldPreferLowBitrateAnalysis(losslessKugou.copy(source = MusicSource.LOCAL)))
    }

    @Test
    fun silentMarginStemTrimmingSavesRedundantInferenceBlockWithoutTouchingAudio() {
        val rate = 48_000
        val totalFrames = rate * 19
        val lo = rate * 2
        val hi = lo + rate * 15 - 1 // 15.0 s nominal span -> 3 SCNet blocks untrimmed
        val pcm = FloatArray(totalFrames * 2)
        // Put audible audio only in the first 13.0 s of [lo..hi], leaving 2.0 s of trailing digital silence.
        val audibleEnd = lo + rate * 13
        for (f in lo until audibleEnd) {
            pcm[f * 2] = 0.25f
            pcm[f * 2 + 1] = -0.25f
        }
        assertEquals(3, StemWindows.plan(lo, hi + 1, totalFrames).size)
        val (activeLo, activeHi) = trimSilentStemBounds(pcm, lo, hi)
        assertEquals(lo, activeLo)
        // Retains 120 ms (5,760 frames) safety guard past last audible sample.
        assertEquals(audibleEnd - 1 + 5_760, activeHi)
        assertEquals(2, StemWindows.plan(activeLo, activeHi + 1, totalFrames).size)

        // Full non-silent audio and completely silent synthetic spans both stay untouched.
        val fullAudio = FloatArray(totalFrames * 2) { 0.1f }
        assertEquals(lo to hi, trimSilentStemBounds(fullAudio, lo, hi))
        val allZero = FloatArray(totalFrames * 2)
        assertEquals(lo to hi, trimSilentStemBounds(allZero, lo, hi))

        // TrackClip preserves containerDurationUs across withPhrases().
        val clip = TrackClip(FloatArray(4), 0.0, 214.213, 44100, false, containerDurationUs = 214_214_000L)
        val sheet = SungPhrases.from(listOf(SungPhrases.Line(0.5, 2.0, 1), SungPhrases.Line(3.0, 4.5, 1)))
        assertEquals(214_214_000L, clip.withPhrases(sheet).containerDurationUs)
    }
}
