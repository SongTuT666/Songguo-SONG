package com.songguomusic.app.visual.emily

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * A rendezvous for the two consumers of StageCurveCache. A ticket identifies only a
 * scoped SHA-256, never media, a URL, player, renderer, raw curve or permission.
 * Each reader still proves its own authority and reads the CRC-protected cache.
 * No I/O, application callback or wait runs under the registry lock.
 */
internal class VocalCurveExchange(
    private val stageBudgetMs: Long = 12_000L,
    private val lyricBudgetMs: Long = 1_800L,
) {
    internal class Ticket(val key: String, val native: Boolean) {
        val done = CountDownLatch(1)

        fun await(deadline: Long, valid: () -> Boolean) {
            while (done.count != 0L && valid()) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) return
                done.await(minOf(remaining, 20_000_000L), TimeUnit.NANOSECONDS)
            }
        }
    }

    private val active = mutableMapOf<String, Ticket>()

    private fun claim(mine: Ticket): Ticket = synchronized(active) {
        active.getOrPut(mine.key) { mine }
    }

    private fun finish(mine: Ticket) {
        synchronized(active) {
            if (active[mine.key] === mine) active.remove(mine.key)
        }
        mine.done.countDown()
    }

    /** Called only on SONG-VocalCurve, inside runInterruptible, after hashing
     * the entire recording. Timeout, cancellation or a failed write is a miss. */
    fun <T : Any> native(
        id: String, valid: () -> Boolean, read: () -> T?, calculate: () -> T?,
    ): T? {
        if (!valid()) return null
        val mine = Ticket(id, true)
        val owner = claim(mine)
        try {
            read()?.let { return it.takeIf { valid() } }
            if (owner !== mine) {
                owner.await(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(lyricBudgetMs), valid)
                if (!valid()) return null
                // A renderer that was suspended without a reply must not hold
                // the native decoder indefinitely. Never displace another native task.
                synchronized(active) {
                    val live = active[id]
                    if (live == null || (live === owner && !live.native)) active[id] = mine
                }
                read()?.let { return it.takeIf { valid() } }
                if (synchronized(active) { active[id] !== mine }) return null
            }
            return if (valid()) calculate()?.takeIf { valid() } else null
        } finally {
            finish(mine)
        }
    }

    /** One per existing scene's analysis reader. Suspending the scene releases
     * only its own ticket. A previous write cannot release a newer recording. */
    inner class Stage {
        private val pending = AtomicReference<Ticket?>()
        @Volatile private var generation = Any()

        fun ticket(id: String?) = pending.get()?.takeIf { it.key == id }

        fun complete(ticket: Ticket?) {
            if (ticket != null && pending.compareAndSet(ticket, null)) finish(ticket)
        }

        fun cancel() {
            generation = Any()
            pending.getAndSet(null)?.let(::finish)
        }

        fun open(cache: StageCurveCache, token: String, key: (String) -> String?): Reply {
            if (!StageCurveCache.validToken(token)) return empty
            val request = generation
            val canonical = canonical(token)
            val expected = key(token) ?: return empty
            val id = if (canonical == token) expected else key(canonical) ?: return empty
            fun current() = request === generation && key(token) == expected &&
                (canonical == token || key(canonical) == id)
            fun read() = cache.readCompatible(token, key)?.takeIf { current() }
            val mine = Ticket(id, false)
            val owner = claim(mine)
            var keep = false
            try {
                read()?.let { return Reply(ByteArrayInputStream(it), it.size.toLong()) }
                if (!current()) return empty
                if (owner === mine) {
                    val previous = pending.get()
                    if (current() && pending.compareAndSet(previous, mine)) {
                        previous?.let(::finish)
                        keep = true
                        if (!current()) complete(mine)
                    }
                } else if (owner.native) {
                    // Return immediately from resource interception. Only the
                    // asynchronous body reader can wait, and only in this overlap.
                    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(stageBudgetMs)
                    return Reply(PendingInput { open ->
                        owner.await(deadline) { open() && current() }
                        if (open() && current()) read() else null
                    }, null)
                }
                return empty
            } finally {
                if (!keep && owner === mine) finish(mine)
            }
        }
    }

    class Reply(val stream: InputStream, val length: Long?)

    private class PendingInput(
        private var load: ((() -> Boolean) -> ByteArray?)?,
    ) : InputStream() {
        @Volatile private var closed = false
        private var bytes: ByteArrayInputStream? = null

        @Synchronized private fun input(): ByteArrayInputStream? {
            if (closed) return null
            val task = load ?: return bytes
            load = null
            try {
                val raw = task { !closed } ?: return null
                if (!closed) bytes = ByteArrayInputStream(raw)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                // An unavailable optional curve leaves the existing stage fallback intact.
            }
            return if (closed) null else bytes
        }

        override fun read() = input()?.read() ?: -1
        override fun read(b: ByteArray, off: Int, len: Int) =
            if (len == 0) 0 else input()?.read(b, off, len) ?: -1
        override fun close() {
            closed = true
            load = null
            bytes = null
        }
    }

    companion object {
        val shared = VocalCurveExchange()
        private val empty get() = Reply(ByteArrayInputStream(ByteArray(0)), 0L)
        // Web Audio and MediaCodec often report different output sample rates.
        // Rate is not part of the ticket. Keep it in the actual disk key.
        fun canonical(token: String) = "48000-" + token.substringAfter('-')
    }
}
