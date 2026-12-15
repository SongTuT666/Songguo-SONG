package com.songguomusic.app.player.fusion

import com.songguomusic.app.ai.StemModel
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StemBlocksTest {
    @get:Rule val temp = TemporaryFolder()
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)
    private val cache by lazy { FusionDiskCache(temp.root) }
    private val parts by lazy {
        Array(4) { j -> FloatArray(StemBlocks.COUNT) { k -> ((k % 201) - 100) * .002f + j*.125f } }
    }
    private val mix by lazy {
        FusionOffer(
            FusionTimeline(1_000_000, 1_800_000, 700_000, 1_000_000, 120.0, 120.0, 1),
            FloatArray(96_000) { (it % 997 - 500) / 509f },
        )
    }

    @Test fun fixedSizeLittleEndianAndVersionedDigest() {
        val out = ByteArrayOutputStream()
        StemBlocks.write(parts[2], DataOutputStream(out))
        assertEquals(StemBlocks.BYTES, out.size())
        assertEquals(parts[2][0], ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).float, 0f)
        val input = DataInputStream(out.toByteArray().inputStream())
        val restored = StemBlocks.read(input)
        assertEquals(-1, input.read())
        assertArrayEquals(parts[2], restored, 0f)
        val hash = StemBlocks.digest(restored, StemModel.REVISION)
        assertEquals(hash, StemBlocks.digest(parts[2], StemModel.REVISION))
        assertNotEquals(hash, StemBlocks.digest(restored, "v2"))
        restored[restored.lastIndex] *= .9f
        assertNotEquals(hash, StemBlocks.digest(restored, StemModel.REVISION))
    }

    @Test fun rejectsTruncationNonFiniteAndInvalidLength() {
        assertThrows(EOFException::class.java) { StemBlocks.read(DataInputStream(ByteArray(48).inputStream())) }
        assertThrows(IllegalArgumentException::class.java) { StemBlocks.digest(FloatArray(4), "v") }
        parts[1][43] = Float.NaN
        assertThrows(IllegalArgumentException::class.java) { StemBlocks.digest(parts[1], "v") }
        val raw = ByteArray(StemBlocks.BYTES)
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).putFloat(StemBlocks.BYTES-4, Float.POSITIVE_INFINITY)
        assertThrows(IllegalArgumentException::class.java) { StemBlocks.read(DataInputStream(raw.inputStream())) }
    }

    @Test fun resistsSwappedKeysAndCorruption() {
        cache.setLimitMb(32)
        cache.writeStems(a, parts)
        val restored = checkNotNull(cache.readStems(a))
        for (j in 0..3) assertArrayEquals(parts[j], restored[j], 0f)
        val file = File(temp.root, "$a.stem")
        file.copyTo(File(temp.root, "$b.stem"))
        assertNull(cache.readStems(b))
        RandomAccessFile(file, "rw").use { it.seek(35_256); it.writeInt(0) }
        assertNull(cache.readStems(a))
        assertFalse(file.exists())
        cache.writeStems("../key", parts)
        assertTrue(temp.root.list()!!.isEmpty())
    }

    @Test fun oneLimitForAllArtifactsAndZeroForbidsReadsAndWrites() {
        cache.setLimitMb(12)
        cache.writeStems(a, parts)
        cache.write(b, mix, true)
        cache.write(c, mix)
        assertNotNull(cache.readStems(a))
        cache.writeStems(b, parts)
        assertNull(cache.readStems(a))
        assertNotNull(cache.readStems(b))
        assertNotNull(cache.read(b, ai = true))
        assertNotNull(cache.read(c))
        assertTrue(temp.root.listFiles()!!.sumOf { it.length() } <= 12L*1024*1024)
        cache.setLimitMb(0)
        cache.write(a, mix, true)
        cache.writeStems(c, parts)
        assertNull(cache.readStems(c))
        assertNull(cache.read(b, true))
        assertTrue(temp.root.list()!!.isEmpty())
    }

    @Test fun intermediateStemsNeverDisplaceReadyBridges() {
        cache.setLimitMb(12)
        val bridge = FusionOffer(
            FusionTimeline(1_000_000,17_000_000,8_000_000,16_000_000,120.0,120.0),
            FloatArray(16*96_000),
        )
        cache.write(a,bridge,ai=true)
        cache.writeStems(c,parts)
        assertNotNull(cache.read(a,ai=true))
        assertNull(cache.readStems(c))
        cache.clear()
        cache.write(a,mix,ai=true)
        cache.writeStems(c,parts)
        assertNotNull(cache.readStems(c))
        cache.write(b,bridge)
        assertNull(cache.readStems(c))
        assertNotNull(cache.read(a,ai=true))
        assertNotNull(cache.read(b))
    }

    @Test fun deleteOnlyAiKeepsStandardMixAndOtherFiles() {
        cache.setLimitMb(18)
        cache.writeStems(a, parts)
        cache.write(b, mix, ai = true)
        assertNull(cache.read(b))
        assertNotNull(cache.read(b, ai = true))
        cache.write(c, mix)
        val unrelated = File(temp.root, "other.stem").apply { writeText("file") }
        cache.clearAI()
        assertNull(cache.readStems(a))
        assertNull(cache.read(b, true))
        assertNotNull(cache.read(c))
        assertEquals("file", unrelated.readText())
    }
}
