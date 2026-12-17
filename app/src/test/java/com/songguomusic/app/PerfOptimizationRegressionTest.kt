package com.songguomusic.app

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.lyrics.InterludeState
import com.songguomusic.app.lyrics.LyricRest
import com.songguomusic.app.lyrics.LyricTimeline
import com.songguomusic.app.lyrics.indicatorAlphas
import com.songguomusic.app.lyrics.indicatorAndCoalesce
import com.songguomusic.app.player.AudioVisualAnalyzer
import com.songguomusic.app.player.Fft
import com.songguomusic.app.player.NativeAudioAnalysisMode
import com.songguomusic.app.player.RhythmPercussiveSeparator
import com.songguomusic.app.player.formatElrcWordTag
import com.songguomusic.app.player.formatLrcLineTag
import com.songguomusic.app.player.fusion.Pulse
import com.songguomusic.app.util.md5Bytes
import com.songguomusic.app.util.md5Hex
import com.songguomusic.app.util.stableMd5LongId
import com.songguomusic.app.util.toHexLower
import com.songguomusic.app.util.toHexUpper
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerfOptimizationRegressionTest {

    @Test
    fun hexAndStableMd5LongIdMatchLegacyFormatBitForBit() {
        val samples = listOf(
            "",
            "KUGOU:deadbeef",
            "QQ:0039MnYb0qxYhV",
            "中文歌曲标题-周杰伦-2026",
            "nobody/api/song/lyric/v1use{\"id\":123456}md5forencrypt",
        ) + (0 until 50).map { "track-$it-${it * 9973}-松果SONG" }

        val legacyMd5 = MessageDigest.getInstance("MD5")
        for (sample in samples) {
            val expectedBytes = legacyMd5.digest(sample.toByteArray(Charsets.UTF_8))
            val expectedLower = expectedBytes.joinToString("") { "%02x".format(Locale.US, it) }
            val expectedUpper = expectedBytes.joinToString("") { "%02X".format(Locale.US, it) }
            val expectedId = expectedLower.take(15).toLong(16)

            assertEquals(expectedLower, md5Hex(sample))
            assertEquals(expectedLower, md5Bytes(sample).toHexLower())
            assertEquals(expectedUpper, md5Bytes(sample).toHexUpper())
            assertEquals(expectedId, stableMd5LongId(sample))
        }
    }

    @Test
    fun zeroAllocLrcAndElrcTimeTagsMatchStringFormat() {
        val timestamps = longArrayOf(-500L, 0L, 1L, 9L, 99L, 999L, 1_000L, 59_999L, 60_000L, 605_432L, 6_123_456L)
        for (ms in timestamps) {
            val safe = ms.coerceAtLeast(0L)
            val expectedLrc = String.format(Locale.US, "[%02d:%02d.%03d]", safe / 60_000L, (safe % 60_000L) / 1_000L, safe % 1_000L)
            val expectedElrc = String.format(Locale.US, "<%02d:%02d.%03d>", safe / 60_000L, (safe % 60_000L) / 1_000L, safe % 1_000L)
            assertEquals(expectedLrc, formatLrcLineTag(ms))
            assertEquals(expectedElrc, formatElrcWordTag(ms))
        }
    }

    @Test
    fun lyricTimelineCursorMatchesBinarySearchAcrossAllBoundaries() {
        val doc = LyricDocument(
            lines = listOf(
                LyricLine(timeMs = 5_000L, text = "第一句"),
                LyricLine(timeMs = 15_500L, text = "第二句"),
                LyricLine(timeMs = 19_200L, text = "第三句"),
            ),
        )
        val timeline = LyricTimeline(doc)
        for (t in 0L..26_000L step 100L) {
            val idx = timeline.intervalIndexAt(t)
            assertEquals("mismatch at $t", timeline.at(t), timeline.stateAtIndex(idx))
            assertTrue("start <= t at $t", timeline.intervalStartMs(idx) <= t)
            assertTrue("t < end at $t", t < timeline.intervalEndMs(idx))
        }
        val interlude = InterludeState(kind = LyricRest.INTERLUDE, startMs = 9_000L, endMs = 15_500L)
        for (t in 9_000L..15_500L step 150L) {
            val packed = interlude.indicatorAndCoalesce(t, animate = true)
            assertEquals(interlude.indicatorAlphas(t, animate = true) and 0x00FFFFFF, packed and 0x00FFFFFF)
            val coalesce = (packed ushr 24) and 0xFF
            assertTrue(coalesce in 0..255)
        }
    }

    @Test
    fun fftPrecomputedPlanMatchesReferenceDft() {
        val n = 64
        val re = FloatArray(n) { i -> sin(2.0 * PI * 5 * i / n).toFloat() + 0.5f * sin(2.0 * PI * 13 * i / n).toFloat() }
        val im = FloatArray(n) { i -> 0.25f * sin(2.0 * PI * 9 * i / n).toFloat() }
        val expectedRe = FloatArray(n)
        val expectedIm = FloatArray(n)
        for (k in 0 until n) {
            var sr = 0.0
            var si = 0.0
            for (j in 0 until n) {
                val angle = -2.0 * PI * k * j / n
                val c = kotlin.math.cos(angle)
                val s = kotlin.math.sin(angle)
                sr += re[j] * c - im[j] * s
                si += re[j] * s + im[j] * c
            }
            expectedRe[k] = sr.toFloat()
            expectedIm[k] = si.toFloat()
        }
        Fft.fft(re, im)
        for (k in 0 until n) {
            assertEquals("re[$k]", expectedRe[k], re[k], 1e-3f)
            assertEquals("im[$k]", expectedIm[k], im[k], 1e-3f)
        }
    }

    @Test
    fun audioVisualAnalyzerRingRmsAndFullModeProduceConsistentEnergy() {
        val sr = 44_100
        val energyAnalyzer = AudioVisualAnalyzer(sr).apply { setAnalysisMode(NativeAudioAnalysisMode.ENERGY_ONLY) }
        val fullAnalyzer = AudioVisualAnalyzer(sr).apply { setAnalysisMode(NativeAudioAnalysisMode.FULL) }
        val totalSamples = 4096
        val pcm = FloatArray(totalSamples) { i -> 0.5f * sin(2.0 * PI * 440.0 * i / sr).toFloat() }

        var lastEnergyModeRms = 0f
        var lastFullModeRms = 0f
        for (i in pcm.indices) {
            val tUs = i * 1_000_000L / sr
            energyAnalyzer.addSample(pcm[i], capturedAtMs = i.toLong(), sampleTimeUs = tUs)
                ?.let { lastEnergyModeRms = it.features.energy }
            fullAnalyzer.addSample(pcm[i], capturedAtMs = i.toLong(), sampleTimeUs = tUs)
                ?.let { lastFullModeRms = it.features.energy }
        }
        assertTrue("energy should be positive", lastEnergyModeRms > 0.2f)
        assertEquals("ring RMS energy matches FULL mode", lastFullModeRms, lastEnergyModeRms, 1e-4f)
    }

    @Test
    fun rhythmPercussiveSeparatorDualRealFftRunsCleanlyForStereo() {
        val sr = 44_100
        val sep = RhythmPercussiveSeparator(sr, channels = 2)
        val stereo = FloatArray(2)
        var framesProduced = 0
        for (f in 0 until sr) {
            val t = f.toDouble() / sr
            val pulse = if ((f % (sr / 2)) < 400) 0.8f else 0f
            stereo[0] = (0.25 * sin(2.0 * PI * 220.0 * t)).toFloat() + pulse
            stereo[1] = (0.25 * sin(2.0 * PI * 330.0 * t)).toFloat() - pulse * 0.5f
            val tUs = f * 1_000_000L / sr
            if (sep.addFrame(stereo, f.toLong(), tUs) != null) framesProduced++
        }
        assertTrue("expected percussive analysis frames", framesProduced > 20)
        // Stereo uses dual-real packing: 1 FFT per analysis frame instead of 2.
        assertEquals(sep.analysisFrames, sep.fftTransforms)
    }

    @Test
    fun pulseFftAutocorrelationDetectsExact120BpmClickTrack() {
        val sr = 48_000
        val durationSec = 24
        val n = sr * durationSec
        val pcm = FloatArray(n * 2)
        val beatInterval = sr / 2 // 120 BPM = 2 beats/sec
        for (i in 0 until n) {
            val phase = i % beatInterval
            val sample = if (phase < 600) {
                val env = (1f - phase / 600f)
                env * sin(2.0 * PI * 90.0 * phase / sr).toFloat()
            } else 0f
            pcm[i * 2] = sample
            pcm[i * 2 + 1] = sample
        }
        val detected = Pulse.estimate(pcm, tail = false)
        assertTrue("expected confident BPM detection, got $detected", detected.bpm > 0.0)
        assertTrue("expected ~120 BPM, got ${detected.bpm}", abs(detected.bpm - 120.0) <= 1.0)
    }
}
