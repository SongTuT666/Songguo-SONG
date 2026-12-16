package com.songguomusic.app.visual.emily

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VocalCurveExchangeTest {
    @get:Rule val root = TemporaryFolder()
    private val pool = Executors.newFixedThreadPool(3)
    private val dir get() = File(root.root, "stage")
    private val cache get() = StageCurveCache(dir)
    private val exchange = VocalCurveExchange(3_000L, 3_000L)
    private val stage = exchange.Stage()
    private val audio = "a".repeat(64)
    private val token = "44100-$audio"
    private val native = "48000-$audio"
    private val data = ByteArray(240) { (it * 31).toByte() }
    private fun key(token: String) = stageCurveKey("grant", "track", "quality", token)
    private val id get() = key(native)
    private fun read() = cache.readCompatible(native, ::key)

    @After fun finish() {
        stage.cancel()
        pool.shutdownNow()
        assertTrue(pool.awaitTermination(3, TimeUnit.SECONDS))
    }

    @Test fun nativeFinishesWhileStageIsOpeningAndBothReadTheOriginalDiskFormat() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val task = pool.submit<ByteArray?> {
            exchange.native(id, { true }, ::read) {
                started.countDown()
                assertTrue(finish.await(3, TimeUnit.SECONDS))
                cache.write(key("96000-$audio"), data)
                data
            }
        }
        assertTrue(started.await(3, TimeUnit.SECONDS))
        val reply = stage.open(cache, token, ::key)
        assertNull(reply.length)
        assertNull(stage.ticket(id))
        assertEquals(0, reply.stream.read(ByteArray(0)))
        finish.countDown()
        assertArrayEquals(data, task.get(3, TimeUnit.SECONDS))
        assertArrayEquals(data, reply.stream.use { it.readBytes() })
        val again = stage.open(cache, token, ::key)
        assertEquals(data.size.toLong(), again.length)
        assertArrayEquals(data, again.stream.readBytes())
        assertNull(stage.ticket(id))
    }

    @Test fun stageCompletesDuringNativeReadAndSkipsSecondDecode() {
        val waiting = CountDownLatch(1)
        val attempts = AtomicInteger()
        val reply = stage.open(cache, token, ::key)
        assertEquals(0L, reply.length)
        val ticket = requireNotNull(stage.ticket(id))
        val pending = pool.submit<ByteArray?> {
            exchange.native(id, { true }, {
                val bytes = read()
                attempts.incrementAndGet()
                waiting.countDown()
                bytes
            }) { error("A second decode must not start") }
        }
        assertTrue(waiting.await(3, TimeUnit.SECONDS))
        cache.write(key(token), data)
        stage.complete(ticket)
        assertArrayEquals(data, pending.get(3, TimeUnit.SECONDS))
        assertEquals(2, attempts.get())
        assertNull(stage.ticket(id))
    }

    @Test fun suspendOrInvalidCrcReturnsResponsibilityToTheNativeOwner() {
        for (corrupt in listOf(false, true)) {
            val waiting = CountDownLatch(1)
            stage.open(cache, token, ::key)
            val ticket = requireNotNull(stage.ticket(id))
            val pending = pool.submit<ByteArray?> {
                exchange.native(id, { true }, { read().also { waiting.countDown() } }) { data }
            }
            assertTrue(waiting.await(3, TimeUnit.SECONDS))
            if (corrupt) {
                cache.write(key(token), data)
                RandomAccessFile(File(dir, key(token) + ".curve"), "rw").use {
                    it.seek(6L)
                    it.writeByte(7)
                }
                stage.complete(ticket)
            } else stage.cancel()
            assertArrayEquals(data, pending.get(3, TimeUnit.SECONDS))
            assertNull(read())
        }
    }

    @Test fun changingRecordingGrantOrQualityNeverJoinsByTitleOrIdentifierAlone() {
        val held = CountDownLatch(1)
        val done = CountDownLatch(1)
        val task = pool.submit<ByteArray?> {
            exchange.native(id, { true }, ::read) {
                held.countDown()
                assertTrue(done.await(3, TimeUnit.SECONDS))
                data
            }
        }
        assertTrue(held.await(3, TimeUnit.SECONDS))
        for ((grant, name, format) in listOf(Triple("grant2", "track", "quality"),
            Triple("grant", "other", "quality"), Triple("grant", "track", "lossless"))) {
            val reply = stage.open(cache, token) { stageCurveKey(grant, name, format, it) }
            assertEquals(0L, reply.length)
            assertEquals(-1, reply.stream.read())
        }
        assertEquals(0L, stage.open(cache, "44100-" + "b".repeat(64), ::key).length)
        done.countDown()
        assertArrayEquals(data, task.get(3, TimeUnit.SECONDS))
    }

    @Test fun invalidProofCannotOpenOrRegisterEvenWhenCurveExists() {
        cache.write(id, data)
        for (bad in listOf("", audio, "48000-z", "800-$audio", "48000-$audio?")) {
            assertEquals(-1, stage.open(cache, bad) { error("invalid proof") }.stream.read())
        }
        assertEquals(-1, stage.open(cache, token) { null }.stream.read())
        assertNull(stage.ticket(id))
        assertNull(exchange.native(id, { false }, { error("read") }) { error("compute") })
    }

    @Test fun queuedReaderChecksItsOwnGrantEvenIfAnotherWriterSucceeds() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val grant = AtomicBoolean(true)
        val task = pool.submit<ByteArray?> {
            exchange.native(id, { true }, ::read) {
                started.countDown()
                finish.await(3, TimeUnit.SECONDS)
                cache.write(id, data)
                data
            }
        }
        assertTrue(started.await(3, TimeUnit.SECONDS))
        val reply = stage.open(cache, token) { key(it).takeIf { grant.get() } }
        val closed = stage.open(cache, token, ::key)
        val active = stage.open(cache, token, ::key)
        closed.stream.close()
        grant.set(false)
        finish.countDown()
        assertArrayEquals(data, task.get(3, TimeUnit.SECONDS))
        assertEquals(-1, closed.stream.read())
        assertEquals(-1, reply.stream.read())
        assertEquals(data[0].toInt() and 255, active.stream.read())
        assertArrayEquals(data.copyOfRange(1, data.size), active.stream.readBytes())
    }

    @Test fun interruptedStageStreamCannotReappearAcrossSuspendResume() {
        val result = exchange.native(id, { true }, ::read) {
            val reply = stage.open(cache, token, ::key)
            assertNull(reply.length)
            stage.cancel()
            cache.write(id, data)
            assertEquals(-1, reply.stream.read())
            assertArrayEquals(data, stage.open(cache, token, ::key).stream.readBytes())
            data
        }
        assertArrayEquals(data, result)
    }

    @Test fun revocationDuringDecodeCannotPublishTheResultToLyrics() {
        var granted = true
        val result = exchange.native(id, { granted }, ::read) {
            granted = false
            data
        }
        assertNull(result)
        assertEquals(0L, stage.open(cache, token, ::key).length)
    }

    @Test fun supersededStageCallbackCannotCompleteANewerJob() {
        stage.open(cache, token, ::key)
        val one = requireNotNull(stage.ticket(id))
        stage.cancel()
        stage.open(cache, token, ::key)
        val two = requireNotNull(stage.ticket(id))
        stage.complete(one)
        assertSame(two, stage.ticket(id))
        assertNotSame(one, two)
        assertEquals(1L, two.done.count)
        stage.cancel()
        assertEquals(0L, two.done.count)
    }

    @Test fun timeoutReturnsToTheUsualPathsWithoutUsingAnotherSongsData() {
        val bounded = VocalCurveExchange(0L, 0L)
        val renderer = bounded.Stage()
        renderer.open(cache, token, ::key)
        val old = requireNotNull(renderer.ticket(id))
        val result = bounded.native(id, { true }, ::read) {
            val pending = renderer.open(cache, token, ::key)
            assertNull(pending.length)
            assertEquals(-1, pending.stream.read())
            renderer.complete(old)
            cache.write(id, data)
            data
        }
        assertArrayEquals(data, result)
        assertArrayEquals(data, renderer.open(cache, token, ::key).stream.readBytes())
    }

    @Test fun cancelledNativeWaitDoesNotClaimOrCancelTheOngoingStageJob() {
        stage.open(cache, token, ::key)
        val job = requireNotNull(stage.ticket(id))
        val valid = AtomicBoolean(true)
        val entered = CountDownLatch(1)
        val pending = pool.submit<ByteArray?> {
            exchange.native(id, valid::get, { read().also { entered.countDown() } }) {
                error("cancelled native decoder")
            }
        }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        valid.set(false)
        assertNull(pending.get(2, TimeUnit.SECONDS))
        assertSame(job, stage.ticket(id))
        assertEquals(1L, job.done.count)
    }

    @Test fun failedNativeOwnerReleasesAllPeersWithoutCachingAnything() {
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val task = pool.submit<Boolean> {
            runCatching {
                exchange.native(id, { true }, ::read) {
                    entered.countDown()
                    finish.await(3, TimeUnit.SECONDS)
                    error("failure")
                }
            }.isFailure
        }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        val pending = stage.open(cache, token, ::key)
        finish.countDown()
        assertTrue(task.get(3, TimeUnit.SECONDS))
        assertEquals(-1, pending.stream.read())
        assertEquals(0L, stage.open(cache, token, ::key).length)
        assertNotNull(stage.ticket(id))
    }
}
