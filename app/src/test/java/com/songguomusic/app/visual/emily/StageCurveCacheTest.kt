package com.songguomusic.app.visual.emily

import com.songguomusic.app.data.prefs.EmilyVisualSettings
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StageCurveCacheTest {
    @get:Rule val root = TemporaryFolder()
    private val dir get() = File(root.root, "stage")
    private val a = "1".repeat(64)
    private val b = "2".repeat(64)
    private val c = "3".repeat(64)
    private val d = "4".repeat(64)
    private val data = ByteArray(80) { (it * 11).toByte() }
    private fun file(key: String) = File(dir, "$key.curve")

    @Test fun optInSurvivesStorageWithoutChangingTuningAndOlderSettingsStayOriginal() {
        val old = EmilyVisualSettings.fromStored("""{"schemaVersion":6,"depth":0.41}""")
        assertEquals("original", old.stageMode)
        assertEquals(.41f, old.depth, .001f)
        for (mode in listOf("original","parts","arrange")) {
            val config = old.copy(stageMode = mode)
            assertEquals(config, EmilyVisualSettings.fromStored(config.toStored()))
        }
        assertEquals("original", old.copy(stageMode = "ai").normalized().stageMode)
    }

    @Test fun verifiedCurveReopensButMovingItToAnotherSongFailsAndDoesNotBreakOriginal() {
        val first = StageCurveCache(dir)
        first.write(a, data)
        val next = StageCurveCache(dir)
        assertArrayEquals(data, next.read(a))
        file(a).copyTo(file(b))
        assertNull(next.read(b))
        assertFalse(file(b).exists())
        assertArrayEquals(data, next.read(a))
        assertEquals(data.size + 8L, file(a).length())
    }

    @Test fun staleWriteAndInterruptedWriteLeaveExistingHitAlone() {
        val cache = StageCurveCache(dir)
        cache.write(a, data)
        cache.write(a, ByteArray(80)) { false }
        assertArrayEquals(data, cache.read(a))
        var attempt = 0
        cache.write(a, ByteArray(80)) { ++attempt == 1 }
        assertEquals(2, attempt)
        assertArrayEquals(data, cache.read(a))
        assertFalse(File(dir, "$a.part").exists())
    }

    @Test fun malformedKeysBadCrcAndIncompleteFramesAreNotAccepted() {
        assertTrue(StageCurveCache.validToken("48000-$a"))
        for (id in listOf("48000-../$a","48000-$a/","44100-$a?","48000-aa", "1-$b"))
            assertFalse(StageCurveCache.validToken(id))
        val cache = StageCurveCache(dir)
        for (n in listOf(0,1,7,9,StageCurveCache.MAX_BYTES+8)) cache.write(a,ByteArray(n))
        cache.write("../$b",data)
        assertFalse(dir.exists())
        cache.write(a,data)
        val raw = file(a).readBytes()
        raw[7]++
        file(a).writeBytes(raw)
        assertNull(cache.read(a))
        cache.write(b,data)
        file(b).writeBytes(raw.copyOf(6))
        assertNull(cache.read(b))
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun bothByteAndEntryLimitsKeepRecentlyReadSongs() {
        val cache = StageCurveCache(dir, budget = 176L, maxCount = 2)
        cache.write(a,data)
        cache.write(b,data)
        file(a).setLastModified(1000L)
        file(b).setLastModified(2000L)
        assertArrayEquals(data,cache.read(a))
        cache.write(c,data)
        assertNull(cache.read(b))
        assertArrayEquals(data,cache.read(a))
        assertArrayEquals(data,cache.read(c))
        cache.write(d,ByteArray(168))
        assertNull(cache.read(c))
        assertNull(cache.read(a))
        assertEquals(168,cache.read(d)?.size)
        assertEquals(176L,dir.listFiles().orEmpty().sumOf { it.length() })
        val tiny = StageCurveCache(dir, budget=1024L, maxCount=1)
        tiny.write(a,data)
        tiny.write(b,data)
        assertEquals(1,dir.listFiles().orEmpty().size)
        assertArrayEquals(data,tiny.read(b))
    }
}
