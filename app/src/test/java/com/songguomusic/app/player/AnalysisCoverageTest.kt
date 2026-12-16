package com.songguomusic.app.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import java.lang.reflect.Proxy
import java.util.TreeSet
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

@UnstableApi
class AnalysisCoverageTest {
    private class Store {
        var length = 1024L
        var contiguous = 0L
        var onAdd: () -> Unit = {}
        var listener: Cache.Listener? = null
        var registrations = 0
        var releases = 0
        val key = STREAM_AUDIO_CACHE_KEY_PREFIX + "test"
        private val metadata = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(ContentMetadata::class.java)
        ) { _, method, _ ->
            check(method.name == "get")
            length
        } as ContentMetadata
        val cache = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Cache::class.java)) { _, method, args ->
            check(args[0] == key)
            when (method.name) {
                "getContentMetadata" -> metadata
                "isCached" -> {
                    check(args[1] == 0L && args[2] == length)
                    contiguous >= length
                }
                "addListener" -> {
                    listener = args[1] as Cache.Listener
                    registrations++
                    onAdd()
                    TreeSet<CacheSpan>()
                }
                "removeListener" -> {
                    check(listener === args[1])
                    listener = null
                    releases++
                    null
                }
                else -> error("Unexpected playback cache operation " + method.name)
            }
        } as Cache
        fun changed() = requireNotNull(listener).onSpanAdded(cache, CacheSpan(key,0L,1024L))
    }

    @Test fun completeHitAvoidsSubscriptionAndRegistrationRaceCannotMissLastSpan() = runBlocking {
        val hit = Store().apply { contiguous = length }
        awaitAnalysisCoverage(hit.cache, hit.key)
        assertEquals(0, hit.registrations)
        val race = Store().apply { onAdd = { contiguous = length } }
        withTimeout(1200L) { awaitAnalysisCoverage(race.cache, race.key) }
        assertEquals(1, race.releases)
        assertNull(race.listener)
    }

    @Test fun partialDataOrUnknownSizeCannotStartAnalysisAndNewSpansWakeIt() = runBlocking {
        val store = Store().apply { length = -1L; contiguous = 1024L }
        val job = async(start = CoroutineStart.UNDISPATCHED) { awaitAnalysisCoverage(store.cache,store.key) }
        assertFalse(job.isCompleted)
        store.length = 1024L
        store.contiguous = 512L
        store.changed()
        yield()
        assertFalse(job.isCompleted)
        store.contiguous = 1024L
        repeat(24) { store.changed() }
        withTimeout(1200L) { job.await() }
        assertEquals(1, store.registrations)
        assertEquals(1, store.releases)
    }

    @Test fun cancellationImmediatelyDetachesWithoutPlaybackWrites() = runBlocking {
        val store = Store()
        val job = async(start = CoroutineStart.UNDISPATCHED) { awaitAnalysisCoverage(store.cache,store.key) }
        val late = requireNotNull(store.listener)
        job.cancelAndJoin()
        assertNull(store.listener)
        late.onSpanAdded(store.cache, CacheSpan(store.key,0L,1024L))
        assertEquals(1, store.releases)
    }
}
