package com.songguomusic.app.player.fusion

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class FusionWindowsTest {
    @Test fun onlyFreshWellBufferedOnlinePairsOnCapableDevicesReadTogether() {
        fun parallel(mib: Long = 192, cpu: Int = 6, left: Long = 55_000, buf: Long = 24_000,
                     attempt: Int = 0, online: Boolean = true, full: Boolean = true) =
            parallelFusionWindows(mib * 1024 * 1024, cpu, left, buf, attempt, online, full)
        assertTrue(parallel())
        assertFalse(parallel(191))
        assertFalse(parallel(cpu = 4))
        assertFalse(parallel(left = 54_999))
        assertFalse(parallel(buf = 23_999))
        assertFalse(parallel(attempt = 1))
        assertFalse(parallel(online = false))
        assertFalse(parallel(full = false))
    }

    @Test fun bothPathsKeepDirectionWhenHeadFinishesFirst() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val available = CompletableDeferred<Unit>()
        val pair = withTimeout(5_000L) {
            readFusionWindows(true) { tail ->
                if (tail) {
                    started.complete(Unit)
                    available.await()
                    17
                } else {
                    started.await()
                    available.complete(Unit)
                    26
                }
            }
        }
        val order = mutableListOf<Boolean>()
        val serial = readFusionWindows(false) { tail -> order.add(tail); if (tail) 17 else 26 }
        assertEquals(listOf(true, false), order)
        assertEquals(17 to 26, pair)
        assertEquals(pair, serial)
    }

    @Test fun abandoningThePairCancelsBothWindows() = runBlocking {
        val sides = List(2) { CompletableDeferred<Unit>() }
        val closed = List(2) { CompletableDeferred<Unit>() }
        val worker = launch {
            readFusionWindows<Unit>(true) { tail ->
                val i = if (tail) 0 else 1
                sides[i].complete(Unit)
                try { awaitCancellation() } finally { closed[i].complete(Unit) }
            }
        }
        withTimeout(5_000L) {
            sides.forEach { it.await() }
            worker.cancelAndJoin()
        }
        assertTrue(closed.all { it.isCompleted })
    }
}
