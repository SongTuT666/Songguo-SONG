package com.songguomusic.app.lyrics.alignment

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.*
import org.junit.Test

/** Deliberately constructed logits exercise algorithm invariants, never accuracy. */
class SingingCtcTest {
    private val pair = listOf(intArrayOf(5), intArrayOf(5))
    private fun fixture(): FloatArray {
        val logits = FloatArray(50 * FRAME_WIDTH) { -8f }
        for (i in 0 until 50) {
            val row = i*FRAME_WIDTH
            logits[row+if (i == 6 || i == 25) 5 else 0] = 8f
            logits[row+PHONE_CLASSES+if (i in 5..41) 5 else 0] = 8f
            if (i == 5 || i == 24) logits[row+104] = 8f
            if (i == 24 || i == 42) logits[row+105] = 8f
        }
        return logits
    }

    @Test fun repeatedLabelsNeedABlankAndKeepAbsolutePositions() {
        val result = SingingCtc.align(fixture(), pair, 5_000, 5_100, 6_000, { .9f })!!
        assertNull(result.evidence.rejection)
        assertTrue(result.syllables.first().startMs in 5_080..5_120)
        assertTrue(result.syllables.last().startMs in 5_460..5_500)
        assertTrue(result.syllables.first().endMs <= result.syllables.last().startMs)
        assertTrue(result.syllables.last().endMs > result.syllables.last().spikeEndMs)
        assertNull(SingingCtc.align(FloatArray(2*FRAME_WIDTH),pair,0,0,40,{ 1f }))
    }

    @Test fun envelopeCannotCreateAnAttackOrPromoteAnUnreliableLine() {
        val raw = fixture()
        val none = SingingCtc.align(raw,pair,0L,100,1000,null)!!
        val weak = SingingCtc.align(raw,pair,0L,100,1000,{ Float.NaN })!!
        val loud = SingingCtc.align(raw,pair,0L,100,1000,{ if (it < 840L) .85f else .05f })!!
        assertEquals("missing-vocal",none.evidence.rejection)
        assertEquals("weak-vocal",weak.evidence.rejection)
        assertEquals(none.syllables.map { it.startMs },loud.syllables.map { it.startMs })
        assertTrue(loud.syllables.last().endMs - none.syllables.last().endMs in 0L..25L)
        assertEquals("row-offset",SingingCtc.align(raw,pair,0L,700L,1000L,{ .8f })!!.evidence.rejection)
        assertEquals("short-context", SingingCtc.align(raw,pair.take(1),0L,100,1000,{ .9f })!!.evidence.rejection)
    }

    @Test fun invalidOrCancelledRequestsHaveNoPath() {
        val frames = fixture()
        assertNull(SingingCtc.align(frames,pair,0,0,1000,{ 1f }) { true })
        assertNull(SingingCtc.align(frames,emptyList(),0,0,1000,{ 1f }))
        assertNull(SingingCtc.align(frames,listOf(intArrayOf(0)),0,0,1000,{ 1f }))
        assertNull(SingingCtc.align(frames,listOf(intArrayOf(52)),0,0,1000,{ 1f }))
        assertNull(SingingCtc.align(frames,pair,200,20,1000,{ 1f }))
        assertNull(SingingCtc.align(frames,pair,0,0,2000,{ 1f }))
        assertNull(SingingCtc.align(frames,pair,Long.MAX_VALUE,0,1000,{ 1f }))
        assertNull(SingingCtc.align(frames+0f,pair,0,0,1000,{ 1f }))
        frames[31]=Float.NaN
        assertNull(SingingCtc.align(frames,pair,0,0,1000,{ 1f }))
    }

    private fun table(): ByteArray {
        val dest = ByteArrayOutputStream()
        DataOutputStream(dest).use { out ->
            out.writeInt(0x53475031)
            out.writeShort(3)
            out.writeInt(4)
            for (phone in 1..3) { out.writeByte(1); out.writeByte(phone) }
            fun code(cp: Int, id: Int) { out.writeInt(cp);out.writeShort(id) }
            out.writeByte(1);code('乐'.code,0)
            out.writeByte(1);code('音'.code,1)
            out.writeByte(1);code(0x20000,1)
            out.writeByte(2);code('音'.code,1);code('乐'.code,2)
        }
        return dest.toByteArray()
    }

    @Test fun utf16OffsetsIncludePunctuationAndLongestReadingWins() {
        val dict = MandarinG2p.read(table().inputStream())
        val text = " 音乐，𠀀 乐。"
        val units = dict.pronounce(text)!!
        assertEquals(listOf("音","乐","𠀀","乐"),units.map { text.substring(it.startChar,it.endChar) })
        assertEquals(listOf(2,3,2,1),units.map { it.phones.single() })
        assertEquals(4,units[2].startChar)
        assertEquals(6,units[2].endChar)
        for (s in listOf("音\u0301","乐\uFE0F","乐\u200d音","ABC","🎵", "　。", "字", "音".repeat(65))) {
            assertNull(dict.pronounce(s))
        }
    }

    @Test fun brokenOrUnknownResourcesFailClosed() {
        assertTrue(runCatching { MandarinG2p.read((table()+0).inputStream()) }.isFailure)
        assertTrue(runCatching { MandarinG2p.read(table().copyOf(14).inputStream()) }.isFailure)
        assertTrue(runCatching { AlignmentArchive.read(ByteArray(128).inputStream()) }.isFailure)
        assertTrue(runCatching { AlignmentArchive.read(ByteArray(AlignmentArchive.BYTES).inputStream()) }.isFailure)
        assertTrue(runCatching { AlignmentArchive.read(ByteArray(AlignmentArchive.BYTES+1).inputStream()) }.isFailure)
    }
}
