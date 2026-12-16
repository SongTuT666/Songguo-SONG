package com.songguomusic.app.visual.emily

import java.io.File
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SongVocalCurveTest {
    @get:Rule val root = TemporaryFolder()

    private fun frames(count: Int, voice: (Int) -> Int): ByteArray = ByteArray(count*8) { i ->
        when (i%8) {
            0, 5 -> 108
            3 -> voice(i/8)
            6 -> 195
            7 -> 210
            else -> 30
        }.toByte()
    }

    @Test fun sharedNetworkIsPinnedAndHasExactlyTheNativeLayerLayout() {
        val text = File("src/main/assets/emily/song-stage-model.js").readText(Charsets.US_ASCII)
        val w = VocalKernel.unpack(text)
        assertEquals(2 * 97 + 98 * 64 + 8 * 193 * 64 + 65 * 20, w.size)
        assertTrue(w.all { it.isFinite() })
        assertTrue(runCatching { VocalKernel.unpack(text + " ") }.isFailure)
        assertTrue(File("src/main/jniLibs/arm64-v8a/libsongvocal.so").length() in 1..128*1024L)
    }

    @Test fun compatibilityRetainsGrantDigestAndExactRatePrecedence() {
        val cache = StageCurveCache(root.root)
        val digest = "2".repeat(64)
        fun id(token: String) = stageCurveKey("grant", "item", "repr", token)
        val old = VerifiedAnalysisMediaStore.hash("stage-v1-dbc80bc031ec\ngrant\nitem\nrepr\n44100-$digest")
        assertEquals(old, id("44100-$digest"))
        val data = frames(20) { 185 }
        val exact = frames(20) { 165 }
        cache.write(old, data)
        assertArrayEquals(data, cache.readCompatible("48000-$digest", ::id))
        assertNull(cache.readCompatible("48000-$digest") { stageCurveKey("other", "item", "repr", it) })
        assertNull(cache.readCompatible("48000-${"1".repeat(64)}", ::id))
        assertNull(cache.readCompatible("48000-../$digest", ::id))
        assertNull(cache.readCompatible("48000-$digest") { null })
        cache.write(id("48000-$digest"), exact)
        assertArrayEquals(exact, cache.readCompatible("48000-$digest", ::id))
    }

    @Test fun singingIsBoundedContinuousAndSeekIndependent() {
        val data = frames(240) { if (it in 30..104) 150 else if (it in 105..180) 192 else 0 }
        val curve = requireNotNull(SongVocalCurve.fromStage(data, 4800))
        val quiet = curve.light(1300.0)
        val loud = curve.light(2700.0)
        assertTrue(quiet in 0.81999f..0.99f && loud in 1.01f..1.16001f)
        assertTrue(curve.level(1300.0) < curve.level(2700.0))
        assertEquals(quiet, curve.light(1300.0), 0f)
        assertEquals(1f, curve.light(4750.0), .001f)
        for (ms in 0..4798) {
            val light = curve.light(ms.toDouble())
            assertTrue(light in .81999f..1.16001f)
            assertTrue(abs(light-curve.light(ms+1.0)) < .003f)
        }
        for (ms in listOf(-1.0,4800.0,Double.NaN,Double.POSITIVE_INFINITY)) {
            assertEquals(1f, curve.light(ms), 0f)
            assertEquals(0f, curve.level(ms), 0f)
        }
    }

    @Test fun isolatedPulsesAndLeakingCymbalsRemainNeutral() {
        val data = frames(320) { if (it < 100 || it%10 == 0) 195 else 30 }
        for (i in 200 until 320) {
            data[i*8] = 238.toByte()
            data[i*8+5] = 221.toByte()
            data[i*8+3] = 150.toByte()
        }
        val curve = requireNotNull(SongVocalCurve.fromStage(data, 6400))
        for (ms in 3300..6390 step 10) assertEquals(1f, curve.light(ms.toDouble()), .00001f)
        val instrumental = requireNotNull(SongVocalCurve.fromStage(frames(320) { 28 },6400))
        assertEquals(1f, instrumental.light(1000.0), 0f)
        assertEquals(0f, instrumental.level(1000.0), 0f)
    }

    @Test fun badLengthsAndMismatchedMediaFailClosed() {
        for (size in listOf(0,1,7,9,StageCurveCache.MAX_BYTES+8))
            assertNull(SongVocalCurve.fromStage(ByteArray(size),20))
        assertNull(SongVocalCurve.fromStage(frames(20){ 155 },10_000L))
        assertNull(SongVocalCurve.fromStage(frames(20){ 155 },0L))
    }

    @Test fun aQuietLeakInAnOtherwiseInstrumentalTrackCannotNormalizeItselfToAFullLead() {
        val data = frames(1500) { if (it in 600..670) 151 else 72 }
        val curve = requireNotNull(SongVocalCurve.fromStage(data, 30_000))
        for (ms in 0..29_980 step 20) {
            assertEquals(1f, curve.light(ms.toDouble()), 0f)
            assertEquals(0f, curve.level(ms.toDouble()), 0f)
        }
    }
}

