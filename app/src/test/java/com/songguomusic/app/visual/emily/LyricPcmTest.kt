package com.songguomusic.app.visual.emily

import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricPcmTest {
    @Test fun readsAbsoluteSamplesIndependentOfPreviousWindowOrCursor() {
        requireNotNull(LyricPcm.allocate(1_000)).use { pcm ->
            val expected = ShortArray(16_000) { (it - 8_000).toShort() }
            pcm.buffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer().put(expected)
            pcm.received = expected.size
            pcm.buffer.position(17)
            pcm.buffer.limit(41)
            for (begin in longArrayOf(700, 0, 41, 208, 41, 820)) {
                val from = begin.toInt() * 16
                assertArrayEquals(expected.copyOfRange(from, from + 1280), pcm.read(begin, begin + 80))
            }
            assertEquals(17, pcm.buffer.position())
            assertEquals(41, pcm.buffer.limit())
            assertEquals(320, pcm.read(980, 1_020)!!.size)
            assertNull(pcm.read(980, 1_021))
            assertNull(pcm.read(1_000, 1_020))
            assertNull(pcm.read(Long.MAX_VALUE, Long.MIN_VALUE))
            assertNull(pcm.read(-1, 2))
            assertNull(pcm.read(0, 0))
            assertNull(pcm.read(0, 20_001))
            pcm.received = pcm.buffer.capacity() / 2 + 1
            assertNull(pcm.read(0, 10))
        }
    }

    @Test fun disabledOrClosedCaptureExposesNoData() {
        assertNull(LyricPcm.allocate(-1))
        assertNull(LyricPcm.allocate(0))
        assertNull(LyricPcm.allocate(900_001))
        assertNull(LyricPcm.allocate(600_000))
        val pcm = requireNotNull(LyricPcm.allocate(35))
        assertNull(pcm.read(0, 1))
        val buf = pcm.buffer
        for (i in 0 until buf.capacity()) buf.put(i, 0x76.toByte())
        pcm.received = 16
        pcm.close()
        assertEquals(0, pcm.received)
        assertTrue((0 until buf.capacity()).all { buf[it].toInt() == 0 })
        assertNull(pcm.read(0, 1))
        pcm.close()
    }
}
