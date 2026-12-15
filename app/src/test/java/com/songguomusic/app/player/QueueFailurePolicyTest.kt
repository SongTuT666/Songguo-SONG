package com.songguomusic.app.player

import androidx.media3.common.PlaybackException
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.PlaybackFailureKind
import com.songguomusic.app.data.remote.RemoteMusicRepository.PlaybackResolution
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QueueFailurePolicyTest {
    @Test fun typedOutcomesTakePriorityOverAmbiguousRightsMessages() {
        val failure = PlaybackResolution(null, "需要会员")
        val expected = mapOf(
            PlaybackFailureKind.RATE_LIMIT to QueueFailure.STOP,
            PlaybackFailureKind.SESSION to QueueFailure.STOP,
            PlaybackFailureKind.TRANSIENT to QueueFailure.RETRY,
            PlaybackFailureKind.TRACK_UNAVAILABLE to QueueFailure.SKIP_TRACK,
        )
        for ((kind, result) in expected) {
            assertEquals(result, failure.copy(failureKind = kind).queueFailure(MusicSource.QQ))
        }
        assertEquals(QueueFailure.STOP, failure.copy(externalStarted = true).queueFailure(MusicSource.QQ))
        assertEquals(QueueFailure.STOP, failure.queueFailure(MusicSource.SPOTIFY))
    }

    @Test fun otherProvidersFailForOneRecordingOrForTheEntireSession() {
        listOf(
            MusicSource.NETEASE to "网易云标准当前不可用",
            MusicSource.QISHUI to "汽水音乐暂未向免费账号提供播放地址",
            MusicSource.BODIAN to "波点音乐暂无法播放这首歌曲",
            MusicSource.KUGOU to "当前酷狗账号没有这首歌的播放权益",
            MusicSource.PLUGIN to "当前歌曲已下架",
            MusicSource.QQ to "QQ 音乐暂未向当前账号提供这首歌的播放地址",
        ).forEach { (source, message) ->
            assertEquals(message, QueueFailure.SKIP_TRACK, PlaybackResolution(null, message).queueFailure(source))
            for (text in listOf("请登录后播放会员歌曲", "请求频率受限", "权限验证失败", "此音源已停用", "429")) {
                assertEquals(text, QueueFailure.STOP, PlaybackResolution(null, text).queueFailure(source))
            }
            assertEquals(QueueFailure.RETRY, PlaybackResolution(null, "网络超时，无法播放").queueFailure(source))
            assertEquals(QueueFailure.RETRY, PlaybackResolution(null, "未知错误").queueFailure(source))
        }
    }

    @Test fun httpPermissionsConnectivityAndOutputErrorsAreNotBrokenFiles() {
        val http = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        for (status in listOf(404, 410, 451)) assertTrue(skippableMediaFailure(http, status))
        for (status in listOf(null, 401, 403, 408, 429, 500, 502, 503)) assertFalse(skippableMediaFailure(http, status))
        assertFalse(skippableMediaFailure(PlaybackException.ERROR_CODE_IO_NO_PERMISSION))
        assertFalse(skippableMediaFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertFalse(skippableMediaFailure(PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED))
        assertTrue(skippableMediaFailure(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
        assertTrue(skippableMediaFailure(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
    }

    @Test fun automaticDenialsSkipImmediatelyAndOnlyVisitEachOccurrenceOnce() = runBlocking<Unit> {
        val uids = List(25) { "row-$it" }
        val chain = UnavailableQueueAdvance(automatic = true)
        val nav = ShuffleQueueNavigator()
        var notices = 0
        uids.forEachIndexed { index, uid ->
            val next = chain.nextAfterDenial(uid, uids, { index }, { true }, PlayMode.REPEAT_ONE, nav,
                postNotice = { notices++ }, wait = { error("No manual grace on natural advance") })
            assertEquals((index + 1).takeIf { it < uids.size }, next)
        }
        assertEquals(1, notices)
        assertTrue(chain.exhausted(uids))
    }

    @Test fun mixedQueueUsesOneVisitSetAcrossDecoderAndRightsDenials() = runBlocking<Unit> {
        val uids = listOf("local", "qq", "online")
        val nav = ShuffleQueueNavigator()
        val chain = UnavailableQueueAdvance(automatic = true)
        assertEquals(1, chain.nextAfterMediaFailure("local", uids, 0, PlayMode.LIST_LOOP, nav))
        assertEquals(2, chain.nextAfterDenial("qq", uids, { 1 }, { true }, PlayMode.LIST_LOOP, nav, {}))
        assertNull(chain.nextAfterMediaFailure("online", uids, 2, PlayMode.LIST_LOOP, nav))
        assertTrue(chain.exhausted(uids))
    }

    @Test fun toggleOffPauseAndNewSelectionEachPreventAutomaticAdvance() = runBlocking<Unit> {
        val uids = listOf("a", "b")
        val nav = ShuffleQueueNavigator()
        for (stop in 0..3) {
            var selected: Int? = 0
            val chain = UnavailableQueueAdvance(automatic = true)
            var reads = 0
            val next = chain.nextAfterDenial("a", uids, { selected }, {
                reads++
                when (stop) {
                    0 -> false
                    1 -> { chain.cancel(); true }
                    2 -> { selected = null; true }
                    else -> reads == 1
                }
            }, PlayMode.LIST_LOOP, nav, {})
            assertNull(next)
        }
    }

    @Test fun nativeShuffleFollowsMedia3OrderAndRejectsAnOutdatedCursor() {
        val uids = listOf("a", "b", "c")
        val nav = ShuffleQueueNavigator()
        val chain = UnavailableQueueAdvance(automatic = true)
        fun next(uid: String, index: Int) =
            chain.nextAfterMediaFailure(uid, uids, index, PlayMode.SHUFFLE, nav) { (it + 2) % 3 }
        assertNull(next("b", 0))
        assertEquals(2, next("a", 0))
        assertEquals(1, next("c", 2))
        assertNull(next("b", 1))
    }
}
