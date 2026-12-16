package com.songguomusic.app.visual.emily

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecentPlaybackCurvesTest {
    @get:Rule val root = TemporaryFolder()
    private val index = RecentPlaybackCurves()
    private val grant = EmilyAnalysisAuthority(23L, setOf("NETEASE"), 2_000L)
    private val digest = "3".repeat(64)
    private val data = ByteArray(80) { (it * 7).toByte() }

    private fun proof(
        authority: EmilyAnalysisAuthority? = grant,
        revision: Long = 7L, song: String = "source:record",
        representation: String = "hq", bytes: String = digest,
        complete: Boolean = true, now: Long = 1000L,
    ) = index.proof(authority, revision, song, representation, bytes, complete, now)

    @Test fun hintsRequireAnUnexpiredRenditionAndGiveNoAuthorityToDifferentBytes() {
        fun maybe(
            authority: EmilyAnalysisAuthority? = grant, revision: Long = 7L, name: String = "source:record",
            quality: String = "hq", now: Long = 1000L,
        ) = index.mayReuse(authority, revision, name, quality, now)
        assertFalse(maybe())
        val cache = StageCurveCache(root.root)
        val key = "a".repeat(64)
        cache.write(key, data)
        index.remember(proof(), key)
        assertTrue(maybe())
        assertFalse(maybe(authority = null))
        assertFalse(maybe(authority = grant.copy(epoch = 24L)))
        assertFalse(maybe(authority = grant.copy(rightsDeadlineMs = 2100L)))
        assertFalse(maybe(authority = grant.copy(knownSources = emptySet())))
        assertFalse(maybe(revision = 8L))
        assertFalse(maybe(name = "source:other"))
        assertFalse(maybe(quality = "lossless"))
        assertFalse(maybe(now = 2000L))
        assertNull(index.read(proof(bytes = "f".repeat(64)), cache))
        assertArrayEquals(data, index.read(proof(), cache))
    }

    @Test fun checkingAHintDoesNotRestoreOrPromoteAnEvictedFile() {
        repeat(4) { index.remember(proof(song = "$it"), "a".repeat(64)) }
        fun maybe(id: String) = index.mayReuse(grant, 7L, id, "hq", 1000L)
        assertTrue(maybe("0"))
        index.remember(proof(), "b".repeat(64))
        assertFalse(maybe("0"))
        assertTrue(maybe("1"))
        assertNull(index.read(proof(song = "1"), StageCurveCache(root.root)))
        assertFalse(maybe("1"))
    }

    @Test fun renewedAddressCanReuseOnlyAnIdenticalCompleteRecording() {
        val cache = StageCurveCache(root.root)
        val token = "44100-$digest"
        val fileKey = stageCurveKey("previous-scope", "source:record", "hq", token)
        cache.write(fileKey, data)
        assertNull(cache.readCompatible(token) { stageCurveKey("new-scope", "source:record", "hq", it) })
        index.remember(proof(), fileKey)
        assertArrayEquals(data, index.read(proof(now = 1999L), cache))
        assertNull(index.read(proof(song = "source:other"), cache))
        assertNull(index.read(proof(representation = "lossless"), cache))
        assertNull(index.read(proof(bytes = "0".repeat(64)), cache))
        assertNull(index.read(proof(revision = 8L), cache))
        assertNull(index.read(proof(authority = grant.copy(epoch = 24L)), cache))
        assertNull(index.read(proof(authority = grant.copy(rightsDeadlineMs = 2100L)), cache))
        assertNull(RecentPlaybackCurves().read(proof(), cache))
        assertEquals(1, root.root.listFiles()!!.size)
    }

    @Test fun expiryOrLocalOrIncompleteOrInvalidSourcesCannotProduceAProof() {
        assertNull(proof(complete = false))
        assertNull(proof(authority = null))
        assertNull(proof(authority = grant.copy(epoch = 0L)))
        assertNull(proof(authority = grant.copy(knownSources = emptySet())))
        assertNull(proof(now = 2000L))
        assertNull(proof(bytes = "a".repeat(63)))
        assertNull(proof(bytes = "g".repeat(64)))
    }

    @Test fun evictedAndCorruptCurvesFallBackWithoutRetainingAudio() {
        val cache = StageCurveCache(root.root)
        val key = "2".repeat(64)
        cache.write(key, data)
        repeat(4) { index.remember(proof(song = "$it"), key) }
        assertArrayEquals(data, index.read(proof(song = "0"), cache))
        index.remember(proof(), key)
        assertNull(index.read(proof(song = "1"), cache))
        assertArrayEquals(data, index.read(proof(song = "0"), cache))
        val f = File(root.root, "$key.curve")
        f.writeBytes(f.readBytes().also { it[10] = it[10].inc() })
        assertNull(index.read(proof(), cache))
        cache.write(key, data)
        assertNull(index.read(proof(), cache))
    }
}
