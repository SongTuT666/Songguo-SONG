package com.songguomusic.app.player.fusion

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_BITRATE_KEY
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.remote.PRIVATE_PLAYBACK_MARKER
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionReuseTest {
    private val a = Song(
        id = 11L, title = "", artist = "", album = "", albumId = 0L,
        durationMs = 190_000L, path = null, dateAddedSec = 0L, track = 1,
        source = MusicSource.NETEASE, remoteId = "31",
        remoteStreamUrl = "https://m7.music.126.net/a.flac?v=1",
    ).withPlaybackQuality(PlaybackQuality.LOSSLESS, PlaybackQuality.LOSSLESS)
    private val b = a.copy(id = 12L, remoteId = "32", remoteStreamUrl = "https://m7.music.126.net/b.flac")
    private val cache = FusionReuse()
    private val durationUs = 190_000_000L
    private fun bridge(samples: Int = 96) = FusionOffer(
        FusionTimeline(1_000_000, 17_000_000, 8_000_000, 16_000_000, 120.0, 120.0),
        FloatArray(samples),
    )

    @Test fun fingerprintBindsOrderedServiceIdsRenditionsStreamUrlsAndDurations() {
        val key = checkNotNull(fusionReuseKey(a, b, durationUs))
        assertTrue(key.matches(Regex("[0-9a-f]{64}")))
        assertEquals(key, fusionReuseKey(a.copy(title = "different spelling"), b, durationUs))
        assertNotEquals(key, fusionReuseKey(b, a, durationUs))
        assertNotEquals(key, fusionReuseKey(a, b.copy(remoteId = "39"), durationUs))
        assertNotEquals(key, fusionReuseKey(a, b.copy(durationMs = 191_000L), durationUs))
        assertNotEquals(key, fusionReuseKey(a, b, durationUs + 1L))
        assertNotEquals(key, fusionReuseKey(a.copy(remoteStreamUrl = a.remoteStreamUrl + "2"), b, durationUs))
        assertNotEquals(key, fusionReuseKey(a, b.withPlaybackQuality(PlaybackQuality.HIGH, PlaybackQuality.HIGH), durationUs))
        assertNotEquals(key, fusionReuseKey(a.withPlaybackQuality(PlaybackQuality.HI_RES, PlaybackQuality.LOSSLESS), b, durationUs))
    }

    @Test fun accountBoundKeyAllowsOnlyCdnRotationAndRejectsChangedRenditions() {
        fun key(song: Song) = fusionReuseKey(song,b,durationUs,accountBound = true)
        val k = checkNotNull(key(a))
        assertEquals(k,key(a.copy(remoteStreamUrl = "https://m8.music.126.net/new/a.flac?v=2")))
        assertNotEquals(k,key(a.copy(remoteStreamUrl = "https://m8.music.126.net/new/remaster.flac")))
        assertNotEquals(k,key(a.copy(platformData=a.platformData + (PLAYBACK_QUALITY_BITRATE_KEY to "320000"))))
        assertNull(key(a.copy(isTrial = true)))
    }

    @Test fun qqIgnoresOnlyDeliveryArgumentsForAConfirmedAuthorizedFileAndTier() {
        val song = a.copy(source = MusicSource.QQ, remoteId = "316",
            platformData = a.platformData + mapOf("songmid" to "Track001", "media_mid" to "Media001"))
        val u = "https://isure.stream.qqmusic.qq.com/F000Media001.flac"
        fun key(url: String, bound: Boolean = true, track: Song = song) =
            fusionReuseKey(track.copy(remoteStreamUrl = url), b, durationUs, bound)
        val first = "$u?vkey=one&guid=old&fromtag=2&uin=7"
        val next = u.replace("isure.", "dl.") + "?vkey=two&guid=new&fromtag=3&uin=7"
        assertEquals(checkNotNull(key(first)),key(next))
        assertNotEquals(key(first,false),key(next,false))
        assertNotEquals(key(first),key("$next&master=remix"))
        for (other in listOf(u.replace("Media001", "Media002"), u.replace("F000","M800"),
                u.replace("qqmusic.qq.com", "qqmusic.qq.com.invalid"), u.replace("F000Media001.flac", "audio"))) {
            assertNotEquals(key("$other?vkey=one"), key("$other?vkey=two"))
        }
        assertNull(key(next,track=song.copy(isTrial=true)))
    }

    @Test fun mixedLocalOnlineReuseRequiresCurrentAuthorityFileVersionDirectionAndModel() {
        val left = checkNotNull(fusionFileKey(durationUs, "same-file-v1", null, "account-1"))
        assertNull(fusionFileKey(durationUs, "same-file-v1", null, null))
        assertNull(fusionFileKey(durationUs, null, null, "account-1"))
        assertNotEquals(left, fusionFileKey(durationUs,null,"same-file-v1","account-1"))
        assertNotEquals(left, fusionFileKey(durationUs,"same-file-v1",null,"account-2"))
        assertNotEquals(left, fusionFileKey(durationUs,"same-file-v2",null,"account-1"))
        assertNotEquals(left, fusionFileKey(durationUs+1,"same-file-v1",null,"account-1"))
        val keys = FusionKeys(left,"rev1")
        assertNotEquals(keys.standard,keys.enhanced)
        assertNotEquals(keys.standard,FusionKeys(left,"rev2").standard)
        assertNotEquals(keys.enhanced,FusionKeys(left,"rev2").enhanced)
        fun issued(prefix: String) = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$prefix:rev1:$left".toByteArray()).toHexString()
        assertNotEquals(keys.standard,issued("edit-2"))
        assertNotEquals(keys.enhanced,issued("stems-5"))
        assertNotEquals(keys.standard,issued("edit-3"))
        assertNotEquals(keys.enhanced,issued("stems-6"))
        assertNotEquals(keys.standard,issued("edit-4"))
        assertNotEquals(keys.enhanced,issued("stems-7"))
        assertNotEquals(keys.standard,issued("edit-6"))
        assertNotEquals(keys.enhanced,issued("stems-10"))
        assertNotEquals(keys.standard,issued("edit-7"))
        assertNotEquals(keys.standard,issued("edit-8"))
        assertNotEquals(keys.standard,issued("edit-9"))
        assertNotEquals(keys.standard,issued("edit-10"))
        assertNotEquals(keys.standard,issued("edit-11"))
        assertNotEquals(keys.standard,issued("edit-12"))
        assertNotEquals(keys.standard,issued("edit-13"))
        assertNotEquals(keys.standard,issued("edit-14"))
        assertNotEquals(keys.standard,issued("edit-15"))
        assertNotEquals(keys.standard,issued("edit-16"))
        assertNotEquals(keys.standard,issued("edit-17"))
        assertNotEquals(keys.standard,issued("edit-18"))
        assertNotEquals(keys.standard,issued("edit-19"))
        assertNotEquals(keys.standard,issued("edit-20"))
        assertNotEquals(keys.standard,issued("edit-21"))
        assertNotEquals(keys.standard,issued("edit-22"))
        assertNotEquals(keys.standard,issued("edit-23"))
        assertNotEquals(keys.standard,issued("edit-24"))
        assertNotEquals(keys.standard,issued("edit-25"))
        assertNotEquals(keys.standard,issued("edit-26"))
        assertNotEquals(keys.standard,issued("edit-27"))
        assertEquals(keys.standard,issued("edit-28"))
        assertNotEquals(keys.enhanced,issued("stems-11"))
        assertNotEquals(keys.enhanced,issued("stems-12"))
        assertNotEquals(keys.enhanced,issued("stems-13"))
        assertNotEquals(keys.enhanced,issued("stems-14"))
        assertNotEquals(keys.enhanced,issued("stems-15"))
        assertNotEquals(keys.enhanced,issued("stems-16"))
        assertNotEquals(keys.enhanced,issued("stems-17"))
        assertNotEquals(keys.enhanced,issued("stems-18"))
        assertNotEquals(keys.enhanced,issued("stems-19"))
        assertNotEquals(keys.enhanced,issued("stems-20"))
        assertNotEquals(keys.enhanced,issued("stems-21"))
        assertNotEquals(keys.enhanced,issued("stems-22"))
        assertNotEquals(keys.enhanced,issued("stems-23"))
        assertNotEquals(keys.enhanced,issued("stems-24"))
        assertNotEquals(keys.enhanced,issued("stems-25"))
        assertNotEquals(keys.enhanced,issued("stems-26"))
        assertNotEquals(keys.enhanced,issued("stems-27"))
        assertNotEquals(keys.enhanced,issued("stems-28"))
        assertNotEquals(keys.enhanced,issued("stems-29"))
        assertNotEquals(keys.enhanced,issued("stems-30"))
        assertNotEquals(keys.enhanced,issued("stems-31"))
        assertNotEquals(keys.enhanced,issued("stems-32"))
        assertEquals(keys.enhanced,issued("stems-33"))
    }

    @Test fun resumingAStandardBridgeDefersSourceAccessUntilRefinementAndTransfersOnce() = runBlocking {
        val ready = PreparedFusion(bridge(), "disk")
        var decoded = 0
        val job = StemJob("ai", 4L, "base") {
            decoded++
            val clip = TrackClip(FloatArray(2), 0.0, 1.0, 48000, false)
            clip to clip
        }
        ready.refinement = job
        assertNotNull(ready.offer)
        assertEquals(0,decoded)
        assertNotNull(ready.refinement?.takeEdges())
        assertNull(ready.refinement?.takeEdges())
        assertEquals(1,decoded)
    }

    @Test fun fingerprintIsOrderIndependentForHeadersButProtectsFieldBoundaries() {
        val headers = mapOf("Accept" to "-Languagebc", "User-Agent" to "v")
        fun key(h: Map<String, String>) = fusionReuseKey(a, b.copy(remoteHeaders = h), durationUs)
        val expected = checkNotNull(key(headers))
        assertEquals(expected, key(mapOf("User-Agent" to "v", "accept" to "-Languagebc")))
        assertNotEquals(expected, key(mapOf("Accept-Language" to "bc", "User-Agent" to "v")))
        assertNotEquals(expected, key(headers + ("User-Agent" to "w")))
        assertNull(key(headers + ("user-agent" to "duplicate")))
    }

    @Test fun mixedPairsDistinguishProviderAndRenditionEvenForSameTrackIdAndPath() {
        val kugou = a.copy(source = MusicSource.KUGOU)
        val bodian = a.copy(source = MusicSource.BODIAN)
        val qishui = a.copy(source = MusicSource.QISHUI)
        val qq = a.copy(source = MusicSource.QQ, platformData = a.platformData + ("songmid" to "songMid"))
        val keys = listOf(kugou, bodian, qishui, qq, a).map {
            checkNotNull(fusionReuseKey(it, b, durationUs, accountBound = true))
        }
        assertEquals(5, keys.distinct().size)
        assertNotEquals(fusionReuseKey(kugou, qq, durationUs), fusionReuseKey(qq, kugou, durationUs))
        assertNotEquals(fusionStreamKey(qq), fusionStreamKey(qq.copy(platformData = qq.platformData + ("media_mid" to "fileMid"))))
        assertNotEquals(fusionStreamKey(kugou), fusionStreamKey(kugou.copy(platformData = kugou.platformData + ("album_audio_id" to "1"))))
        assertNotEquals(fusionStreamKey(qq, true), fusionStreamKey(qq.copy(remoteStreamUrl = qq.remoteStreamUrl + "2"), true))
    }

    @Test fun kugouBodianAndQishuiNormalizeCdnRotationWhenAccountBound() {
        val kg1 = a.copy(source = MusicSource.KUGOU, remoteId = "hash1234567890",
            remoteStreamUrl = "http://fs.ios.kugou.com/20261214/hash1234567890.flac?key=one&t=1")
        val kg2 = kg1.copy(remoteStreamUrl = "https://fs.android.kugou.com/20261214/hash1234567890.flac?key=two&t=2")
        assertEquals(fusionStreamKey(kg1, accountBound = true), fusionStreamKey(kg2, accountBound = true))
        assertNotEquals(fusionStreamKey(kg1, accountBound = false), fusionStreamKey(kg2, accountBound = false))

        val bd1 = a.copy(source = MusicSource.BODIAN, remoteId = "4001",
            remoteStreamUrl = "http://ev.sycdn.kuwo.cn/resource/a1/track4001.mp3?t=1&sign=abc")
        val bd2 = bd1.copy(remoteStreamUrl = "https://other.sycdn.kuwo.cn/resource/a1/track4001.mp3?t=2&sign=xyz")
        assertEquals(fusionStreamKey(bd1, accountBound = true), fusionStreamKey(bd2, accountBound = true))

        val qs1 = a.copy(source = MusicSource.QISHUI, remoteId = "700123",
            remoteStreamUrl = "https://v1.douyinvod.com/media/track.m4a?x-expires=100&x-signature=aaa")
        val qs2 = qs1.copy(remoteStreamUrl = "https://v9.douyinvod.com/media/track.m4a?x-expires=200&x-signature=bbb")
        assertEquals(fusionStreamKey(qs1, accountBound = true), fusionStreamKey(qs2, accountBound = true))
    }

    @Test fun pluginBindsAudioMatchAndQueryWithOrWithoutAccountScope() {
        val plugin = a.copy(
            source = MusicSource.PLUGIN, pluginId = "first",
            remoteStreamUrl = "https://audio.invalid/play?track=1",
            platformData = mapOf("pluginActualSource" to "fixture", "pluginActualTrackId" to "A"),
        )
        for (bound in listOf(false, true)) {
            fun key(song: Song) = fusionStreamKey(song, accountBound = bound)
            val initial = checkNotNull(key(plugin))
            assertTrue(initial.matches(Regex("[0-9a-f]{64}")))
            assertNotEquals(initial, key(plugin.copy(pluginId = "second")))
            assertNotEquals(initial, key(plugin.copy(remoteStreamUrl = "https://audio.invalid/play?track=2")))
            for (field in listOf("pluginActualSource", "pluginActualTrackId", "pluginStreamType", "pluginQuality")) {
                assertNotEquals(initial, key(plugin.copy(platformData = plugin.platformData + (field to "other"))))
            }
            assertNull(key(plugin.copy(isTrial = true)))
            assertNull(key(plugin.copy(remoteHeaders = mapOf("Cookie" to "fixture"))))
        }
    }

    @Test fun cannotLookupUnresolvedTrialOrPrivateStreamsOnEitherSide() {
        assertNull(fusionReuseKey(a, b, 0L))
        for (song in listOf(
            a.copy(remoteId = "invalid"),
            a.copy(remoteStreamUrl = null),
            a.copy(platformData = emptyMap()),
            a.copy(isTrial = true),
            a.copy(source = MusicSource.QQ),
            a.copy(remoteHeaders = mapOf("Authorization" to "")),
            a.copy(platformData = a.platformData + (PRIVATE_PLAYBACK_MARKER to "1")),
        )) {
            assertNull(fusionReuseKey(song, b, durationUs))
            assertNull(fusionReuseKey(b, song, durationUs))
        }
    }

    @Test fun hitsNeverExtendLifetimeAndDeclinedPlansExpireEarlier() {
        val offer = bridge()
        cache.put("mix", offer, 10L)
        cache.put("declined", null, 10L)
        assertNull(checkNotNull(cache.get("declined", 90_009L)).offer)
        assertNull(cache.get("declined", 90_010L))
        assertSame(offer, cache.get("mix", 600_009L)?.offer)
        assertNull(cache.get("mix", 600_010L))
        cache.put("outOfOrder", offer, 90L)
        assertNull(cache.get("outOfOrder", 89L))
    }

    @Test fun evictsByLastUseAlsoForNegativeResultsAndClearsOnAccountChange() {
        repeat(16) { cache.put(it.toString(), null, 100L) }
        assertNotNull(cache.get("0", 110L))
        cache.put("16", bridge(), 120L)
        assertNull(cache.get("1", 121L))
        assertNotNull(cache.get("0", 121L))
        assertNotNull(cache.get("16", 121L))
        cache.clear()
        assertNull(cache.get("0", 122L))
        assertNull(cache.get("16", 122L))
    }

    @Test fun includesPlaybackEnvelopeInTheSameMemoryBudgetAsCachedPcm() {
        val nearLimit = bridge(3_120_000)
        nearLimit.samples[1_600_000] = 1f
        nearLimit.prepareOutput()
        assertEquals(32_501L * Float.SIZE_BYTES, checkNotNull(nearLimit.outputGain).bytes)
        cache.put("fitsWithoutEnvelope", nearLimit, 1L)
        assertNull(cache.get("fitsWithoutEnvelope", 2L))
        val silent = bridge(3_120_000)
        silent.prepareOutput()
        assertNull(silent.outputGain)
        cache.put("fits", silent, 3L)
        assertSame(silent, cache.get("fits", 4L)?.offer)
    }

    @Test fun respectsPcmBudgetReplacementsAndOversizedResults() {
        val one = bridge(1_100_000)
        val two = bridge(1_100_000)
        cache.put("one", one, 1L)
        cache.put("two", two, 2L)
        cache.put("one", one, 3L)
        assertSame(two, cache.get("two", 4L)?.offer)
        cache.put("three", bridge(1_100_000), 5L)
        assertNull(cache.get("one", 6L))
        assertSame(two, cache.get("two", 7L)?.offer)
        cache.put("three", bridge(3_200_000), 8L)
        assertNull(cache.get("three", 9L))
        assertSame(two, cache.get("two", 10L)?.offer)
    }
}
