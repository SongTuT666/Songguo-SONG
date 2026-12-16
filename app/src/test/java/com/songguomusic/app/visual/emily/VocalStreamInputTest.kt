package com.songguomusic.app.visual.emily

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VocalStreamInputTest {
    @get:Rule val root = TemporaryFolder()
    private val data = ByteArray(150_029) { (it * 17).toByte() }
    private val digest = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private val missing get() = File(root.root, "absent")

    private class Bytes(data: ByteArray) : ByteArrayInputStream(data) {
        var closed = false
        override fun close() {
            check(!closed)
            closed = true
            super.close()
        }
    }

    @Test fun verifiedHitNeverCreatesAScratchFileOrReopensInput() {
        val stream = Bytes(data)
        val hit = readVocalStream(missing, stream, { true }, { error("unexpected reopen") }, { actual ->
            assertTrue(stream.closed)
            assertEquals(0, stream.available())
            assertEquals(digest, actual)
            "hit"
        }) { _, _, _ -> error("unexpected decode") }
        assertEquals("hit", hit)
        assertFalse(missing.exists())
    }

    @Test fun changedLastByteCannotHitAndEvictionDoesNotStartAnUpstreamReader() {
        val changed = data.clone().apply { this[lastIndex] = last().inc() }
        val stream = Bytes(changed)
        var attempts = 0
        val value = readVocalStream(missing, stream, { true }, { attempts++; null }, {
            if (it == digest) "invalid" else null
        }) { _, _, _ -> error("no cached input") }
        assertEquals(1, attempts)
        assertTrue(stream.closed)
        assertNull(value)
        assertFalse(missing.exists())
    }

    @Test fun revocationDuringLookupDropsBothHitAndMissWithoutRetry() {
        for (answer in listOf("hit", null)) {
            var current = true
            val stream = Bytes(data)
            val value = readVocalStream(missing, stream, { current }, { error("expired") }, {
                current = false
                answer
            }) { _, _, _ -> error("no input") }
            assertTrue(stream.closed)
            assertNull(value)
        }
    }

    @Test fun interruptedFingerprintDoesNotPeekAtThePreviousCurve() {
        val stream = Bytes(data)
        assertThrows(CancellationException::class.java) {
            readVocalStream<String>(missing, stream, { stream.available() == data.size },
                { error("expired") }, { error("partial hash") }) { _, _, _ -> error("expired") }
        }
        assertTrue(stream.closed)
        assertTrue(stream.available() in 1 until data.size)
    }

    @Test fun cancellationDuringReopenClosesSecondStreamBeforeStaging() {
        var current = true
        val first = Bytes(data)
        val next = Bytes(data)
        assertNull(readVocalStream<String>(missing, first, { current }, {
            assertTrue(first.closed)
            current = false
            next
        }, { null }) { _, _, _ -> error("expired") })
        assertTrue(next.closed)
        assertEquals(data.size, next.available())
        assertFalse(missing.exists())
    }

    @Test fun coldCancellationDoesNotProbeOrKeepTheSourceOpen() {
        val stream = Bytes(data)
        assertNull(readVocalStream<String>(missing, stream, { false }, null,
            { error("no proof") }) { _, _, _ -> error("expired") })
        assertTrue(stream.closed)
        assertEquals(data.size, stream.available())
    }

    @Test fun hashAndSpoolAreEqualIncludingPartialLastBlock() {
        val path = root.newFile()
        val out = RandomAccessFile(path, "rw").use { audio ->
            vocalFingerprint(data.inputStream(), audio) { true }
        }
        assertEquals(digest to data.size.toLong(), out)
        assertArrayEquals(data, path.readBytes())
        val chunked = object : ByteArrayInputStream(data) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(317, len))
        }
        assertEquals(out, vocalFingerprint(chunked, null) { true })
    }

    @Test fun emptyAndStalledInputsCannotProduceACacheKey() {
        val stalled = object : InputStream() {
            override fun read() = -1
            override fun read(b: ByteArray, off: Int, len: Int) = 0
        }
        for (bad in listOf(byteArrayOf().inputStream(), stalled)) {
            assertThrows(IllegalStateException::class.java) { vocalFingerprint(bad, null) { true } }
        }
    }
}
