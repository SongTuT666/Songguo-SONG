package com.songguomusic.app

import androidx.media3.common.Player
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.LibraryVisit
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.mergeLibraryVisit
import com.songguomusic.app.data.prefs.COMPACT_DISCOVERY_MODULES
import com.songguomusic.app.data.prefs.HomeModule
import com.songguomusic.app.data.prefs.LEGACY_NETEASE_MODE_PAIR_ID
import com.songguomusic.app.data.prefs.restoredHomeModuleLayout
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.extractQqAllUins
import com.songguomusic.app.data.remote.isQqTrialEchoOfPreview
import com.songguomusic.app.data.remote.parseQqPlaybackResponse
import com.songguomusic.app.data.remote.qqPlaybackCandidates
import com.songguomusic.app.data.remote.resolveQqTmeLoginType
import com.songguomusic.app.player.PlaybackStallAction
import com.songguomusic.app.player.READY_FROZEN_RECOVERY_MS
import com.songguomusic.app.player.detectPlaybackStallAction
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.cardDropIndex2D
import com.songguomusic.app.ui.components.compactCardSlots
import com.songguomusic.app.ui.components.softLiquidDrawableFor
import com.songguomusic.app.ui.screens.home.homeTrayInsertionIndex2D
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Update10FeatureTest {

    @Test
    fun readyStateWithFrozenPositionTriggersStallRecovery() {
        assertEquals(
            PlaybackStallAction.NONE,
            detectPlaybackStallAction(
                isLocal = false,
                playWhenReady = true,
                isPlaying = true,
                playbackState = Player.STATE_READY,
                suppressed = false,
                fadingOutToPause = false,
                recoveryInFlight = false,
                stalledElapsedMs = 0L,
                positionFrozenMs = READY_FROZEN_RECOVERY_MS - 100L,
            ),
        )
        assertEquals(
            PlaybackStallAction.RECOVER_STALLED_READY,
            detectPlaybackStallAction(
                isLocal = false,
                playWhenReady = true,
                isPlaying = true,
                playbackState = Player.STATE_READY,
                suppressed = false,
                fadingOutToPause = false,
                recoveryInFlight = false,
                stalledElapsedMs = 0L,
                positionFrozenMs = READY_FROZEN_RECOVERY_MS + 100L,
            ),
        )
    }

    @Test
    fun mergeLibraryVisitPreservesExistingArtistAvatarWhenRevisitedWithBlankStub() {
        val existing = LibraryVisit(
            key = "artist:NETEASE:1001",
            source = MusicSource.NETEASE,
            accountId = "acct1",
            visitedAt = 1_000L,
            artist = CatalogArtist(
                source = MusicSource.NETEASE,
                id = "1001",
                name = "Radiohead",
                artworkUrl = "https://p1.music.126.net/radiohead.jpg",
                songCount = 120,
            ),
        )
        val stubRevisit = LibraryVisit(
            key = "artist:NETEASE:1001",
            source = MusicSource.NETEASE,
            accountId = "acct1",
            visitedAt = 2_000L,
            artist = CatalogArtist(
                source = MusicSource.NETEASE,
                id = "1001",
                name = "Radiohead",
                artworkUrl = null,
            ),
        )
        val merged = mergeLibraryVisit(listOf(existing), stubRevisit)
        assertEquals(1, merged.size)
        assertEquals("https://p1.music.126.net/radiohead.jpg", merged[0].artist?.artworkUrl)
        assertEquals(120, merged[0].artist?.songCount)
        assertEquals(2_000L, merged[0].visitedAt)
    }

    @Test
    fun bespokeBodianAiDjGlyphIsDistinctFromImmersiveMoon() {
        assertEquals(R.drawable.soft_liquid_ai_dj, softLiquidDrawableFor(SoftLiquidGlyph.BODIAN_AI_DJ))
        assertNotEquals(
            softLiquidDrawableFor(SoftLiquidGlyph.IMMERSIVE),
            softLiquidDrawableFor(SoftLiquidGlyph.BODIAN_AI_DJ),
        )
    }

    @Test
    fun legacyNeteaseModePairMigratesInPlaceToTenIndependentCompactCards() {
        val saved = listOf(
            HomeModule.WEEKLY_LISTENING.id,
            LEGACY_NETEASE_MODE_PAIR_ID,
            HomeModule.NETEASE_DAILY.id,
            HomeModule.IMMERSIVE.id,
            HomeModule.LISTENING_CURVE.id,
        )
        val visibleMigration = restoredHomeModuleLayout(saved, hidden = emptySet(), legacyProviders = emptyList())
        assertFalse(LEGACY_NETEASE_MODE_PAIR_ID in visibleMigration.order)
        assertEquals(HomeModule.WEEKLY_LISTENING, visibleMigration.visible[0])
        assertEquals(COMPACT_DISCOVERY_MODULES, visibleMigration.visible.subList(1, 1 + COMPACT_DISCOVERY_MODULES.size))

        val hiddenMigration = restoredHomeModuleLayout(
            savedOrder = saved,
            hidden = setOf(LEGACY_NETEASE_MODE_PAIR_ID),
            legacyProviders = emptyList(),
        )
        assertFalse(LEGACY_NETEASE_MODE_PAIR_ID in hiddenMigration.hidden)
        assertTrue(COMPACT_DISCOVERY_MODULES.all { it !in hiddenMigration.visible })
    }

    @Test
    fun compactCardSlotsPairsAdjacentSmallCardsAndLeavesLoneSmallCardHalfWidthWithEmptyRightHalf() {
        val fullW = 1000f
        val pad = 40f
        val gap = 20f
        val spacing = 30f
        val expectedHalf = (fullW - pad * 2f - gap) * 0.5f // 450f

        // Pair of compact cards share one row side-by-side
        val paired = compactCardSlots(
            keys = listOf(HomeModule.NETEASE_DAILY, HomeModule.NETEASE_ROAM, HomeModule.NETEASE_HEARTBEAT, HomeModule.IMMERSIVE),
            isCompact = HomeModule::isCompact,
            heights = mapOf(
                HomeModule.NETEASE_DAILY to 200,
                HomeModule.NETEASE_ROAM to 250,
                HomeModule.NETEASE_HEARTBEAT to 250,
                HomeModule.IMMERSIVE to 300,
            ),
            fullWidthPx = fullW,
            spacingPx = spacing,
            compactPadPx = pad,
            compactGapPx = gap,
        )
        val roam = paired.getValue(HomeModule.NETEASE_ROAM)
        val hb = paired.getValue(HomeModule.NETEASE_HEARTBEAT)
        assertEquals(pad, roam.left, 0.1f)
        assertEquals(expectedHalf, roam.width, 0.1f)
        assertEquals(pad + expectedHalf + gap, hb.left, 0.1f)
        assertEquals(expectedHalf, hb.width, 0.1f)
        assertEquals(roam.top, hb.top, 0.1f)
        assertEquals(200f + spacing + 250f + spacing, paired.getValue(HomeModule.IMMERSIVE).top, 0.1f)

        // Lone compact card stays half-width on the left while right half stays empty
        val lone = compactCardSlots(
            keys = listOf(HomeModule.NETEASE_DAILY, HomeModule.NETEASE_ROAM, HomeModule.IMMERSIVE),
            isCompact = HomeModule::isCompact,
            heights = mapOf(
                HomeModule.NETEASE_DAILY to 200,
                HomeModule.NETEASE_ROAM to 250,
                HomeModule.IMMERSIVE to 300,
            ),
            fullWidthPx = fullW,
            spacingPx = spacing,
            compactPadPx = pad,
            compactGapPx = gap,
        )
        val soloRoam = lone.getValue(HomeModule.NETEASE_ROAM)
        assertEquals(pad, soloRoam.left, 0.1f)
        assertEquals(expectedHalf, soloRoam.width, 0.1f)
        assertEquals(200f + spacing + 250f + spacing, lone.getValue(HomeModule.IMMERSIVE).top, 0.1f)

        // 2D drag: dragging right card horizontally left swaps left <-> right
        val order = listOf(HomeModule.NETEASE_DAILY, HomeModule.NETEASE_ROAM, HomeModule.NETEASE_HEARTBEAT)
        val heights = mapOf(
            HomeModule.NETEASE_DAILY to 200,
            HomeModule.NETEASE_ROAM to 250,
            HomeModule.NETEASE_HEARTBEAT to 250,
        )
        assertEquals(
            1,
            cardDropIndex2D(
                original = order,
                from = 2,
                currentTarget = 2,
                draggedCenterX = roam.centerX,
                draggedCenterY = roam.centerY,
                isCompact = HomeModule::isCompact,
                heights = heights,
                fullWidthPx = fullW,
                spacingPx = spacing,
                compactPadPx = pad,
                compactGapPx = gap,
            ),
        )

        // 2D drag: dragging full-width card down past a paired row lands cleanly below pair without splitting it
        assertEquals(
            2,
            cardDropIndex2D(
                original = order,
                from = 0,
                currentTarget = 0,
                draggedCenterX = 500f,
                draggedCenterY = 420f,
                isCompact = HomeModule::isCompact,
                heights = heights,
                fullWidthPx = fullW,
                spacingPx = spacing,
                compactPadPx = pad,
                compactGapPx = gap,
            ),
        )

        // 2D tray drop: hovering over empty right half beside lone NETEASE_ROAM inserts right after it
        val insertIdx = homeTrayInsertionIndex2D(
            pointerX = pad + expectedHalf + gap + expectedHalf * 0.5f,
            pointerY = soloRoam.centerY,
            listLeft = 0f,
            listTop = 0f,
            visibleModules = listOf(HomeModule.NETEASE_DAILY, HomeModule.NETEASE_ROAM, HomeModule.IMMERSIVE),
            draggingModule = HomeModule.NETEASE_HEARTBEAT,
            heights = mapOf(
                HomeModule.NETEASE_DAILY to 200,
                HomeModule.NETEASE_ROAM to 250,
                HomeModule.IMMERSIVE to 300,
            ),
            dragHeightPx = 250,
            fullWidthPx = fullW,
            spacingPx = spacing,
            compactPadPx = pad,
            compactGapPx = gap,
        )
        assertEquals(2, insertIdx)
    }

    @Test
    fun qqVipTrialEchoAndAuthProtocolFixesHandleRealVipScenarios() {
        // 1. Different fromtag on the same C400 path is a full VIP stream, NOT a trial echo!
        val fullVip = "https://ws.stream.qqmusic.qq.com/C400003Qui1q2u1Zho.m4a?guid=1&vkey=fullkey&uin=123&fromtag=134000".toHttpUrl()
        val trialPreview = "https://ws.stream.qqmusic.qq.com/C400003Qui1q2u1Zho.m4a?guid=1&vkey=trialkey&uin=123&fromtag=53".toHttpUrl()
        assertFalse(isQqTrialEchoOfPreview(fullVip, listOf(trialPreview)))

        // Same path with identical fromtag or without fromtag stays rejected as trial echo
        val sameTagEcho = "https://isure.stream.qqmusic.qq.com/C400003Qui1q2u1Zho.m4a?guid=2&vkey=other&fromtag=53".toHttpUrl()
        assertTrue(isQqTrialEchoOfPreview(sameTagEcho, listOf(trialPreview)))
        val bareTrial = "https://audio.example.invalid/trial.m4a?vkey=fresh".toHttpUrl()
        val barePreview = "https://audio.example.invalid/trial.m4a?audio=example".toHttpUrl()
        assertTrue(isQqTrialEchoOfPreview(bareTrial, listOf(barePreview)))

        // 2. tmeLoginType never inverts WeChat (login_type=2 -> tmeLoginType=1) vs QQ (login_type=1 -> tmeLoginType=2)
        assertEquals("1", resolveQqTmeLoginType(mapOf("login_type" to "2"), "W_X_abc123"))
        assertEquals("1", resolveQqTmeLoginType(mapOf("login_type" to "2", "tmeLoginType" to "2"), "W_X_abc123"))
        assertEquals("1", resolveQqTmeLoginType(mapOf("login_type" to "2"), null))
        assertEquals("2", resolveQqTmeLoginType(mapOf("login_type" to "1"), "Q_H_L_xyz789"))
        assertEquals("2", resolveQqTmeLoginType(mapOf("login_type" to "1"), null))

        // 3. extractQqAllUins collects p_uin / luin / str_musicid with case-insensitive O/o prefix
        val uins = extractQqAllUins("musicid=11529215; p_uin=O00987654; luin=o00123456; str_musicid=556677")
        assertTrue("11529215" in uins)
        assertTrue("987654" in uins)
        assertTrue("123456" in uins)
        assertTrue("556677" in uins)

        // 4. End-to-end parseQqPlaybackResponse accepts full VIP C400 when opi30surl has different fromtag
        val songMid = "0039MnYb0qxYhV"
        val mediaMid = "003Qui1q2u1Zho"
        val track = requireNotNull(
            parseQqCatalogSong(
                Json.parseToJsonElement(
                    """{"mid":"$songMid","name":"晴天","file":{"media_mid":"$mediaMid"},"pay":{"pay_play":1}}""",
                ).jsonObject,
            ),
        )
        val packet = buildJsonObject {
            put("code", 0)
            put("req_0", buildJsonObject {
                put("code", 0)
                put("data", buildJsonObject {
                    put("uin", "O00987654")
                    put("retcode", 0)
                    put("sip", JsonArray(listOf(JsonPrimitive("https://ws.stream.qqmusic.qq.com/"))))
                    put("midurlinfo", JsonArray(listOf(
                        buildJsonObject {
                            put("songmid", songMid)
                            put("filename", "C400$mediaMid.m4a")
                            put("result", 0)
                            put("purl", "C400$mediaMid.m4a?guid=1&vkey=fullvip&uin=987654&fromtag=134000")
                            put("opi30surl", "https://ws.stream.qqmusic.qq.com/C400$mediaMid.m4a?guid=1&vkey=preview&fromtag=53")
                        },
                    )))
                })
            })
        }
        val resolution = parseQqPlaybackResponse(
            track = track,
            requested = PlaybackQuality.STANDARD,
            candidates = qqPlaybackCandidates(PlaybackQuality.STANDARD),
            response = packet,
            expectedUin = "11529215",
            alternateExpectedUins = uins,
        )
        val resolvedSong = resolution.song!!
        assertFalse(resolvedSong.isTrial)
        assertTrue(resolvedSong.remoteStreamUrl.orEmpty().contains("fromtag=134000"))
    }

    @Test
    fun emilyStageAssetsSupportLargeFlacProofAndAnalyzingPhaseRecovery() {
        val assetRoot = listOf(File("src/main/assets/emily"), File("app/src/main/assets/emily"))
            .first { it.isDirectory }
        val beatmap = File(assetRoot, "beatmap.js").readText()
        val runtime = File(assetRoot, "song-runtime.js").readText()
        assertTrue("beatmap.js should allow up to 96 MiB FLAC proof", "100663296" in beatmap)
        assertTrue("song-runtime.js should resync liveUrl on recovery", "sourceUrl!==liveUrl" in runtime)
        assertTrue(
            "song-runtime.js should publish analyzing phase while beatmap decodes",
            "base==='analyzing'||base==='buffering'||waiting" in runtime && "phase='analyzing'" in runtime,
        )
    }

    @Test
    fun postUpdateReleaseNotesMatchesBuildConfigAndShowsOnceOnUpgrade() {
        assertEquals(BuildConfig.VERSION_CODE, com.songguomusic.app.update.CurrentVersionReleaseNotes.VERSION_CODE)
        assertEquals(BuildConfig.VERSION_NAME, com.songguomusic.app.update.CurrentVersionReleaseNotes.VERSION_NAME)
        assertTrue(com.songguomusic.app.update.CurrentVersionReleaseNotes.MARKDOWN.contains("自定义应用图标"))
        assertTrue(com.songguomusic.app.update.CurrentVersionReleaseNotes.MARKDOWN.contains("继续上次播放"))
        assertTrue(com.songguomusic.app.update.CurrentVersionReleaseNotes.MARKDOWN.contains("相纸歌片"))
        assertTrue(
            com.songguomusic.app.update.shouldShowPostUpdateReleaseNotes(
                statementAcknowledged = true,
                lastSeenVersionCode = BuildConfig.VERSION_CODE - 1,
                currentVersionCode = BuildConfig.VERSION_CODE,
                notesVersionCode = com.songguomusic.app.update.CurrentVersionReleaseNotes.VERSION_CODE,
                notesBody = com.songguomusic.app.update.CurrentVersionReleaseNotes.MARKDOWN,
            ),
        )
        assertFalse(
            com.songguomusic.app.update.shouldShowPostUpdateReleaseNotes(
                statementAcknowledged = true,
                lastSeenVersionCode = BuildConfig.VERSION_CODE,
                currentVersionCode = BuildConfig.VERSION_CODE,
                notesVersionCode = com.songguomusic.app.update.CurrentVersionReleaseNotes.VERSION_CODE,
                notesBody = com.songguomusic.app.update.CurrentVersionReleaseNotes.MARKDOWN,
            ),
        )
        // Once latched open, transient startup/artwork readiness dips must NOT unmount the dialog.
        assertFalse(
            com.songguomusic.app.update.shouldKeepPostUpdateReleaseNotesVisible(
                alreadyPresented = false,
                shouldShowNotes = true,
                statementDialogVisible = false,
            ),
        )
        assertTrue(
            com.songguomusic.app.update.shouldKeepPostUpdateReleaseNotesVisible(
                alreadyPresented = true,
                shouldShowNotes = true,
                statementDialogVisible = false,
            ),
        )
        assertFalse(
            com.songguomusic.app.update.shouldKeepPostUpdateReleaseNotesVisible(
                alreadyPresented = true,
                shouldShowNotes = false,
                statementDialogVisible = false,
            ),
        )
        assertFalse(
            com.songguomusic.app.update.shouldKeepPostUpdateReleaseNotesVisible(
                alreadyPresented = true,
                shouldShowNotes = true,
                statementDialogVisible = true,
            ),
        )
    }
}
