package com.songguomusic.app

import android.content.Intent
import android.media.AudioManager
import android.view.KeyEvent
import androidx.compose.ui.geometry.Rect
import androidx.media3.common.Player
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricTimingSource
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.remote.decodeKugouKrcPayload
import com.songguomusic.app.data.remote.normalizeQqQrCookies
import com.songguomusic.app.data.remote.parseResponseCookies
import com.songguomusic.app.player.SharedAudioFocusState
import com.songguomusic.app.player.ShuffleQueueNavigator
import com.songguomusic.app.player.buildAuthenticRawLyric
import com.songguomusic.app.player.buildLyricInfoJson
import com.songguomusic.app.player.retainForegroundForOnlineTransition
import com.songguomusic.app.player.shouldPromoteStartingForegroundOnIntent
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.surfaceMotionAnchor
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import kotlin.random.Random
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BugHuntPass3RegressionTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parseResponseCookiesHandlesTrailingExpiresAndAttributelessFoldedCookies() {
        val url = "https://u.y.qq.com/cgi-bin/musicu.fcg".toHttpUrl()
        // Expires= as the LAST attribute right before ", next_cookie=..."
        val expiresLast = listOf(
            "qm_keyst=Q_H_L_tokenA; Path=/; Expires=Wed, 21 Oct 2026 07:28:00 GMT, musicid=987654321; Path=/",
        )
        val parsed1 = parseResponseCookies(url, expiresLast)
        assertEquals("Q_H_L_tokenA", parsed1["qm_keyst"])
        assertEquals("987654321", parsed1["musicid"])

        // Attribute-less folded cookies (no Path=/ before comma)
        val noAttrs = listOf("alpha=1, beta=2, gamma=three")
        val parsed2 = parseResponseCookies(url, noAttrs)
        assertEquals("1", parsed2["alpha"])
        assertEquals("2", parsed2["beta"])
        assertEquals("three", parsed2["gamma"])
    }

    @Test
    fun normalizeQqQrCookiesOverwritesZeroOrInvalidMusicIdWithCanonicalNumericUin() {
        val normalized = normalizeQqQrCookies(
            mapOf(
                "uin" to "o0012345678",
                "musicid" to "0",
                "qm_keyst" to "Q_H_L_valid",
            ),
        )
        assertEquals("12345678", normalized["musicid"])
        assertEquals("12345678", normalized["uin"])
        assertEquals("12345678", normalized["qqmusic_uin"])

        val fromBlank = normalizeQqQrCookies(
            mapOf(
                "uin" to "O0099887766",
                "musicid" to "",
            ),
        )
        assertEquals("99887766", fromBlank["musicid"])
    }

    @Test
    fun buildAuthenticRawLyricPreservesSpacesPunctuationAndRespectsBinderBudget() {
        val text = "Hello, world! Don't stop."
        val line = LyricLine(
            timeMs = 1_000L,
            text = text,
            durationMs = 4_000L,
            words = listOf(
                LyricWord("Hello", 1_000L, 600L, 0, 5),
                LyricWord("world", 1_800L, 700L, 7, 12),
                LyricWord("Don't", 2_600L, 600L, 14, 19),
                LyricWord("stop", 3_300L, 700L, 20, 24),
            ),
        )
        val raw = buildAuthenticRawLyric(listOf(line), includeTrailingEndTag = false)
        assertTrue("Spaces and comma must be preserved: $raw", raw.contains("Hello, <"))
        assertTrue("Exclamation and space must be preserved: $raw", raw.contains("world! <"))
        assertTrue("Trailing punctuation must be preserved: $raw", raw.endsWith("stop."))

        // Huge document with ELRC + translation + roma must stay safely below 64k Binder limit.
        val manyLines = List(400) { idx ->
            val t = idx * 3_000L
            val lyricText = "Super long lyric sentence number $idx with multiple distinct words"
            val words = mutableListOf<LyricWord>()
            var pos = 0
            lyricText.split(' ').forEachIndexed { wIdx, w ->
                val start = lyricText.indexOf(w, pos)
                words += LyricWord(w, t + wIdx * 200L, 180L, start, start + w.length)
                pos = start + w.length
            }
            LyricLine(
                timeMs = t,
                text = lyricText,
                durationMs = 2_800L,
                translation = "这是一句非常长非常长的中文歌词翻译用于测试跨进程限制 #$idx",
                romanization = "zhe shi yi ju fei chang chang de luo ma yin ce shi #$idx",
                words = words,
            )
        }
        val built = buildLyricInfoJson(
            songName = "Long Symphony",
            artist = "Test Artist",
            songId = "song_400",
            document = LyricDocument(manyLines),
            includeTranslation = true,
            includeRoma = true,
            colorOsMode = true,
        )
        assertNotNull(built)
        assertTrue("JSON payload (${built!!.length}) must stay within Binder safety budget", built.length <= 66_000)
    }

    @Test
    fun decodeKugouKrcPayloadStripsBomAndRejectsDecompressionBomb() {
        val header = byteArrayOf('k'.code.toByte(), 'r'.code.toByte(), 'c'.code.toByte(), '1'.code.toByte())
        val key = byteArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, -50, -46, 110, 105)
        fun encodeKrc(plainUtf8: ByteArray): String {
            val deflated = ByteArrayOutputStream().use { out ->
                DeflaterOutputStream(out).use { it.write(plainUtf8) }
                out.toByteArray()
            }
            val combined = ByteArray(header.size + deflated.size)
            System.arraycopy(header, 0, combined, 0, header.size)
            for (i in deflated.indices) {
                combined[header.size + i] = (deflated[i].toInt() xor key[i % key.size].toInt()).toByte()
            }
            return Base64.getEncoder().encodeToString(combined)
        }

        val bomKrc = "\uFEFF[0,3000]<0,1000,0>你<1000,1000,0>好\n[3000,2000]<0,2000,0>世<1000,1000,0>界\n"
        val decoded = decodeKugouKrcPayload(encodeKrc(bomKrc.toByteArray(Charsets.UTF_8)), json)
        assertNotNull("KRC with UTF-8 BOM must parse cleanly", decoded)
        assertTrue(decoded!!.originalLrc.contains("你好"))

        // 2 MB repetitive payload compresses to a few KB but must be rejected (> 1 MB inflation cap).
        val bomb = ByteArray(1_200_000) { 'A'.code.toByte() }
        val bombResult = decodeKugouKrcPayload(encodeKrc(bomb), json)
        assertNull("Decompression bomb exceeding 1 MB must return null", bombResult)
    }

    @Test
    fun surfaceMotionAnchorHandlesIeee754RoundingBoundsWithoutThrowing() {
        // Choose fractional bounds where destination.left + w/2f can exceed destination.right - w/2f by 1 ULP.
        val dest = Rect(33.333332f, 100.1f, 400.10004f, 600.2f)
        val sameWidthAnchor = SurfaceAnchor(
            bounds = Rect(0f, 0f, dest.width + 0.0001f, dest.height + 0.0001f),
            radius = 24f,
        )
        val result = surfaceMotionAnchor(sameWidthAnchor, dest)
        assertTrue(result.bounds.left.isFinite() && result.bounds.top.isFinite())
        assertTrue(result.bounds.width >= 0f && result.bounds.height >= 0f)
    }

    @Test
    fun shuffleQueueNavigatorPreservesBatchedPlayNextOrderAndRemapsIndices() {
        val nav = ShuffleQueueNavigator(Random(123))
        // Queue [0, 1, 2, 3, 4], currently playing index 1.
        nav.reset(queueSize = 5, currentIndex = 1)
        // Batch playNext([track@4, track@3]): placeNext runs in reverse: first track@3 -> inserted at 2, then track@4 -> inserted at 2.
        // Step 1: remove 3, insert at 2 (size stays 5, current stays 1)
        nav.remapForPlayNext(newQueueSize = 5, removalsDescending = listOf(3), insertionIndex = 2, newCurrentIndex = 1)
        nav.forceNext(queueSize = 5, currentIndex = 1, targetIndex = 2)
        // Step 2: remove 4, insert at 2 (previously pinned 2 shifts to 3!)
        nav.remapForPlayNext(newQueueSize = 5, removalsDescending = listOf(4), insertionIndex = 2, newCurrentIndex = 1)
        nav.forceNext(queueSize = 5, currentIndex = 1, targetIndex = 2)

        // Advancing twice MUST play index 2 (first batch item) then index 3 (second batch item)!
        assertEquals(2, nav.next(queueSize = 5, currentIndex = 1))
        assertEquals(3, nav.next(queueSize = 5, currentIndex = 2))
    }

    @Test
    fun playbackServiceFgsPromotionOnlyTriggersForPlaybackStartingIntentsAndUnfreezesCrossfadeNotification() {
        // Explicit startForegroundService(Intent(context, PlaybackService::class.java)) -> action == null -> promote.
        assertTrue(
            shouldPromoteStartingForegroundOnIntent(
                hasIntent = true,
                action = null,
                isNotificationDismissed = false,
                mediaKeyCode = null,
                alreadyForeground = false,
            ),
        )
        // Sticky restart (intent == null) or already foreground -> NEVER promote.
        assertFalse(shouldPromoteStartingForegroundOnIntent(false, null, false, null, false))
        assertFalse(shouldPromoteStartingForegroundOnIntent(true, null, false, null, true))
        // Swiping away paused notification -> MUST NOT call startForeground()!
        assertFalse(
            shouldPromoteStartingForegroundOnIntent(
                hasIntent = true,
                action = Intent.ACTION_MEDIA_BUTTON,
                isNotificationDismissed = true,
                mediaKeyCode = KeyEvent.KEYCODE_MEDIA_STOP,
                alreadyForeground = false,
            ),
        )
        // Custom action (e.g. Favorite on paused notification) or PAUSE/STOP media key -> MUST NOT promote!
        assertFalse(shouldPromoteStartingForegroundOnIntent(true, "androidx.media3.session.CUSTOM_ACTION", false, null, false))
        assertFalse(shouldPromoteStartingForegroundOnIntent(true, Intent.ACTION_MEDIA_BUTTON, false, KeyEvent.KEYCODE_MEDIA_PAUSE, false))
        assertFalse(shouldPromoteStartingForegroundOnIntent(true, Intent.ACTION_MEDIA_BUTTON, false, KeyEvent.KEYCODE_MEDIA_STOP, false))
        // Bluetooth PLAY / PLAY_PAUSE / HEADSETHOOK -> MUST promote!
        assertTrue(shouldPromoteStartingForegroundOnIntent(true, Intent.ACTION_MEDIA_BUTTON, false, KeyEvent.KEYCODE_MEDIA_PLAY, false))
        assertTrue(shouldPromoteStartingForegroundOnIntent(true, Intent.ACTION_MEDIA_BUTTON, false, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, false))
        assertTrue(shouldPromoteStartingForegroundOnIntent(true, Intent.ACTION_MEDIA_BUTTON, false, KeyEvent.KEYCODE_HEADSETHOOK, false))

        // Active crossfade with incoming track ALREADY playing (playWhenReady=true, STATE_READY, mediaItemCount=1)
        // MUST NOT suppress notification update so Track B's title & artwork update immediately!
        assertFalse(
            retainForegroundForOnlineTransition(
                alreadyForeground = true,
                playWhenReady = true,
                state = Player.STATE_READY,
                online = true,
                replacementPending = false,
                crossfadeActive = true,
                mediaItemCount = 1,
            ),
        )
        // Brief deck-handoff pause (playWhenReady=false) or empty timeline MUST still hold FGS.
        assertTrue(
            retainForegroundForOnlineTransition(
                alreadyForeground = true,
                playWhenReady = false,
                state = Player.STATE_READY,
                online = true,
                replacementPending = false,
                crossfadeActive = true,
                mediaItemCount = 1,
            ),
        )
        assertTrue(
            retainForegroundForOnlineTransition(
                alreadyForeground = true,
                playWhenReady = true,
                state = Player.STATE_READY,
                online = true,
                replacementPending = false,
                crossfadeActive = true,
                mediaItemCount = 0,
            ),
        )
    }

    @Test
    fun sharedAudioFocusPassiveReusePreservesActiveDuckingUntilGain() {
        val state = SharedAudioFocusState()
        state.onOsFocusGranted()
        assertEquals(
            SharedAudioFocusState.EventResult.DUCK_CHANGED,
            state.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, allowConcurrentPlayback = false),
        )
        assertEquals(SharedAudioFocusState.DUCK_VOLUME_SCALE, state.duckScale, 0.0001f)
        // Passive track auto-advance reuses grant WITHOUT clearing duckScale.
        assertTrue(state.shouldReuseExistingGrant(allowConcurrentPlayback = false, forceRequest = false))
        assertEquals(SharedAudioFocusState.DUCK_VOLUME_SCALE, state.duckScale, 0.0001f)
        // Explicit user Play (forceRequest = true) does NOT blindly reuse and re-requests OS focus.
        assertFalse(state.shouldReuseExistingGrant(allowConcurrentPlayback = false, forceRequest = true))
    }
}
