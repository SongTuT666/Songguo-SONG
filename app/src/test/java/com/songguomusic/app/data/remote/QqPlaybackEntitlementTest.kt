package com.songguomusic.app.data.remote

import com.songguomusic.app.data.cache.MetadataResponseException
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.util.md5Hex
import java.io.IOException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.model.withPlaybackQualityAvailability
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.catalog.qqHasPlaybackPayFlag
import com.songguomusic.app.ui.screens.playlist.PlaylistPageAccount
import com.songguomusic.app.ui.screens.playlist.qqEntryProblem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QqPlaybackEntitlementTest {
    private val songMid = "0039MnYb0qxYhV"
    private val mediaMid = "003Qui1q2u1Zho"
    private val standard = "M500$mediaMid.mp3"
    private val aac = "C400$mediaMid.m4a"
    private val high = "M800$mediaMid.mp3"
    private val base = "https://audio.example.invalid/"
    private val account = "42"
    private val onlyVip = "该歌曲仅限绿钻会员收听"
    private val track = requireNotNull(parseQqCatalogSong(Json.parseToJsonElement("""{
        "mid":"$songMid", "name":"晴天", "file":{"media_mid":"$mediaMid"},
        "pay":{"pay_month":1,"price_track":200,"pay_play":1,"pay_down":1}
    }""").jsonObject)).copy(remoteStreamUrl = base + "old", remoteHeaders = mapOf("X-Test" to "old"), isTrial = true)
        .withPlaybackQuality(PlaybackQuality.HIGH, PlaybackQuality.HIGH)
        .withPlaybackQualityAvailability(listOf(PlaybackQuality.HIGH), listOf(PlaybackQuality.LOSSLESS))

    // URLs, account IDs and readable denial texts below are offline test fixtures.
    private fun row(file: String? = standard, mid: String? = songMid, result: Int? = 1,
                    tip: String = "", full: String = "", preview: String = "") = buildJsonObject {
        file?.let { put("filename", it) }
        mid?.let { put("songmid", it) }
        result?.let { put("result", it) }
        put("tips", tip)
        put("purl", full)
        put("opi30surl", preview)
    }

    private fun resolve(
        vararg rows: JsonObject,
        requested: PlaybackQuality = PlaybackQuality.STANDARD,
        selected: Song = track,
        expectedUin: String? = account,
        returnedUin: String? = account,
        dataCode: Int? = 0,
        verify: Int? = null,
        requestCode: Int = 0,
        envelopeCode: Int = 0,
        sip: List<String> = listOf(base),
        failedHosts: List<String> = emptyList(),
    ): RemoteMusicRepository.PlaybackResolution {
        val data = buildJsonObject {
            returnedUin?.let { put("uin", it) }
            dataCode?.let { put("retcode", it) }
            verify?.let { put("verify_type", it) }
            put("sip", JsonArray(sip.map { JsonPrimitive(it) }))
            put("midurlinfo", JsonArray(rows.toList()))
        }
        val packet = buildJsonObject {
            put("code", envelopeCode)
            put("req_0", buildJsonObject { put("code", requestCode); put("data", data) })
        }
        return parseQqPlaybackResponse(selected, requested, qqPlaybackCandidates(requested), packet, expectedUin, failedHosts = failedHosts)
    }

    private fun assertOrdinaryFailure(result: RemoteMusicRepository.PlaybackResolution) {
        assertNull(result.song)
        assertNull(result.observedSong)
        assertFalse(result.vipRequired)
        assertFalse(result.message.isNullOrBlank())
    }

    @Test fun publicStandardDenialWithNoReasonDoesNotIdentifySubscriptionRights() {
        // These fields reproduce the anonymous standard MP3/AAC response for 晴天.
        val mp3 = row(result = 104003)
        val m4a = row(file = aac, result = 104003)
        assertTrue(track.qqHasPlaybackPayFlag())
        val guest = resolve(mp3, m4a, expectedUin = "0", returnedUin = "")
        assertOrdinaryFailure(guest)
        assertTrue(guest.message.orEmpty().contains("登录"))
        // A logged-in ordinary account can still have bought this track. The same ambiguous rows stay unclassified.
        assertOrdinaryFailure(resolve(mp3, m4a))
        assertOrdinaryFailure(resolve(row(result = 0)))
    }

    @Test fun explicitStandardRestrictionReturnsTheOriginalRecordingWithoutItsPreviousStream() {
        val result = resolve(row(tip = onlyVip), row(file = aac))
        assertTrue(result.vipRequired)
        assertNull(result.song)
        val observed = requireNotNull(result.observedSong)
        assertEquals(track.stableKey, observed.stableKey)
        assertEquals(track.source, observed.source)
        assertEquals(mediaMid, observed.platformData["media_mid"])
        assertTrue(observed.qqHasPlaybackPayFlag())
        assertNull(observed.remoteStreamUrl)
        assertNull(observed.resolvedPlaybackQuality)
        assertTrue(observed.remoteHeaders.isEmpty())
        assertFalse(observed.isTrial)
    }

    @Test fun optionalEchoesAreUnnecessaryForAnUnambiguousSingleSongStandardRequest() {
        val onlyStandard = row(file = null, mid = null, tip = "播放该歌曲需开通VIP会员。")
        assertTrue(resolve(onlyStandard, returnedUin = null, dataCode = null).vipRequired)
        assertTrue(resolve(row(file = null, tip = onlyVip), row(file = aac), dataCode = null).vipRequired)
        assertTrue(resolve(row(tip = "当前账号没有该歌曲的VIP播放权限")).vipRequired)
        assertOrdinaryFailure(resolve(onlyStandard, requested = PlaybackQuality.HIGH))
    }

    @Test fun mismatchedRecordingFileAccountAndUnusableCredentialsCannotProveDenial() {
        assertOrdinaryFailure(resolve(row(mid = "003OtherMID", tip = onlyVip)))
        assertOrdinaryFailure(resolve(row(file = "M500003OtherFile.mp3", tip = onlyVip)))
        assertOrdinaryFailure(resolve(row(tip = onlyVip), returnedUin = "43"))
        assertOrdinaryFailure(resolve(row(tip = onlyVip), returnedUin = "0"))
        assertOrdinaryFailure(resolve(row(tip = onlyVip), expectedUin = null, returnedUin = null))
        assertOrdinaryFailure(resolve(row(file = high, tip = onlyVip), requested = PlaybackQuality.HIGH))
        assertOrdinaryFailure(resolve(row(result = 0, tip = onlyVip)))
        assertOrdinaryFailure(resolve(row(result = null, tip = onlyVip)))
    }

    @Test fun authorizedFullStreamWinsForABadgedSongEvenWithAnotherDenialAndPreview() {
        val result = resolve(row(tip = onlyVip, preview = "preview.m4a"),
            row(file = high, result = 0, full = "full.mp3"), requested = PlaybackQuality.HIGH)
        val song = requireNotNull(result.song)
        assertEquals(base + "full.mp3", song.remoteStreamUrl)
        assertFalse(song.isTrial)
        assertFalse(result.vipRequired)
        assertEquals(PlaybackQuality.HIGH, song.resolvedPlaybackQuality)
        assertEquals(track.stableKey, song.stableKey)
        assertTrue(song.remoteHeaders.isEmpty())
    }

    @Test fun freeListeningWithPaidDownloadUsesTheGrantedStandardFileWhenHigherTiersAreUnavailable() {
        val selected = requireNotNull(parseQqCatalogSong(Json.parseToJsonElement("""{
            "mid":"$songMid", "name":"Test recording", "file":{"media_mid":"$mediaMid"},
            "pay":{"pay_play":0,"pay_down":1}
        }""").jsonObject))
        for (file in listOf(standard, aac)) {
            val result = resolve(row(file = "F000$mediaMid.flac", tip = "仅限会员收听无损音质"),
                row(file = high, preview = "sample.m4a"), row(file = file, result = 0, full = "full/$file"),
                selected = selected, requested = PlaybackQuality.LOSSLESS)
            val playable = requireNotNull(result.song)
            assertEquals(selected.stableKey, playable.stableKey)
            assertEquals(base + "full/$file", playable.remoteStreamUrl)
            assertEquals(PlaybackQuality.STANDARD, playable.resolvedPlaybackQuality)
            assertFalse(playable.qqHasPlaybackPayFlag())
            assertFalse(playable.isTrial)
            assertFalse(result.vipRequired)
        }
    }

    @Test fun previewCanAccompanyAFullTrackDenialAndNeverBecomesFullPlayback() {
        for (entry in listOf(row(tip = onlyVip, preview = "sample.m4a"),
                row(result = 0, full = "sample.m4a", preview = "sample.m4a"))) {
            val result = resolve(entry)
            val song = requireNotNull(result.song)
            assertEquals(base + "sample.m4a", song.remoteStreamUrl)
            assertTrue(song.isTrial)
            assertFalse(result.vipRequired)
        }
        assertOrdinaryFailure(resolve(row(preview = "?token")))
        assertOrdinaryFailure(resolve(row(mid = "003OtherMID", preview = "sample.m4a")))
    }

    @Test fun oldRowsCanStillSupplyAnAuthorizedAddressWithoutFilenameOrAccountEcho() {
        val result = resolve(row(file = null, mid = null, result = null, full = "standard.mp3"),
            returnedUin = null, dataCode = null)
        assertEquals(base + "standard.mp3", result.song?.remoteStreamUrl)
        assertEquals(PlaybackQuality.STANDARD, result.song?.resolvedPlaybackQuality)
        assertFalse(result.vipRequired)
    }

    @Test fun aCompletedNoStreamDecisionIsPerTrackEvenWhenThereIsNoVipTip() {
        val unavailable = PlaybackFailureKind.TRACK_UNAVAILABLE
        for (result in listOf(
            resolve(row(result = 104003), row(file = aac, result = 104003)),
            resolve(row(result = 104003), row(file = aac, result = 104003), expectedUin = "0", returnedUin = "0"),
            resolve(row(result = 0), row(file = aac, result = 0)),
            resolve(row(tip = "请购买数字专辑后播放")),
            resolve(row(tip = "该歌曲在当前地区不可播放")),
            resolve(row(tip = "版权方暂未授权播放")),
            resolve(row(), selected = track.copy(platformData = track.platformData - "media_mid")),
        )) {
            assertOrdinaryFailure(result)
            assertEquals(unavailable, result.failureKind)
        }
        val denied = resolve(row(tip = onlyVip))
        assertTrue(denied.vipRequired)
        assertEquals(unavailable, denied.failureKind)
        assertNull(resolve(row(result = 0, full = "song.mp3")).failureKind)
        assertNull(resolve(row(preview = "sample.m4a")).failureKind)
    }

    @Test fun aBadResponseIsNotASongRestrictionEvenWhenTheDetailUpdatesItsPrice() {
        val stale = track.copy(platformData = track.platformData - "pay_play")
        for (result in listOf(
            resolve(), resolve(row(result = 0)), resolve(row(result = null)),
            resolve(row(mid = "003UnrelatedMid")), resolve(row(file = "other.mp3")),
            resolve(row(tip = "服务繁忙，请稍后重试")), resolve(row(result = 503)),
            resolve(row(tip = onlyVip), row(file = aac, result = 503)),
            resolve(row(result = 0, full = "?invalid")), resolve(row(), dataCode = 503),
            resolve(row(result = 0, full = "song.mp3"), sip = emptyList()),
        )) {
            assertOrdinaryFailure(result)
            val observed = finishQqPlaybackResolution(stale, track, result, true)
            assertTrue(requireNotNull(observed.observedSong).qqHasPlaybackPayFlag())
            assertEquals(PlaybackFailureKind.TRANSIENT, observed.failureKind)
        }
    }

    @Test fun loginAndRateLimitsMustNotBeTreatedAsUnavailableRecordings() {
        for (result in listOf(
            resolve(row(tip = "登录已过期，请重新登录")),
            resolve(row(result = 0, full = "song.mp3"), verify = 1),
            resolve(row(result = 104003), returnedUin = "0"),
            resolve(row(file = aac), returnedUin = "43"),
            resolve(row(), envelopeCode = 403), resolve(row(), requestCode = 401),
            resolve(row(tip = onlyVip), row(file = aac, result = 401)),
            finishQqPlaybackResolution(track, track, resolve(row(result = 104003)), false),
        )) {
            assertOrdinaryFailure(result)
            assertEquals(PlaybackFailureKind.SESSION, result.failureKind)
        }
        for (result in listOf(
            resolve(row(tip = "请求过于频繁，请稍后重试")),
            resolve(row(), dataCode = 429), resolve(row(), envelopeCode = 429),
            resolve(row(result = 429), row(file = aac)),
            resolve(row(tip = onlyVip), row(file = aac, result = 429)),
        )) {
            assertOrdinaryFailure(result)
            assertEquals(PlaybackFailureKind.RATE_LIMIT, result.failureKind)
        }
    }

    @Test fun preferHttpsHostnamesAndPreserveTheSignedResource() {
        val signed = "file/Song.mp3?sig=example%2Btest&part=2"
        val alternatives = listOf("https://192.0.2.8/", "https://[2001:db8::8]/", "http://second.example.invalid/")
        val entry = row(result = 0, full = signed)
        assertEquals(base + signed, resolve(entry, sip = alternatives + base).song?.remoteStreamUrl)
        assertEquals("https://second.example.invalid/" + signed, resolve(entry, sip = alternatives).song?.remoteStreamUrl)
        assertEquals(base + signed, resolve(entry, sip = listOf("https://user:pass@example.invalid/", base)).song?.remoteStreamUrl)
        assertEquals(base + signed, resolve(row(result = 0, full = base + signed), sip = alternatives,
            failedHosts = listOf("audio.example.invalid")).song?.remoteStreamUrl)
    }

    @Test fun aFailedStreamCanMoveOnlyToAnotherNodeGrantedForTheSameFile() {
        var now = 0L
        val routes = QqPlaybackNodes { now }
        val sip = listOf(base, "https://second.example.invalid/", "https://third.example.invalid/")
        fun fresh(resource: String, nodes: List<String> = sip) = requireNotNull(resolve(
            row(result = 0, full = resource), sip = nodes, failedHosts = routes.failedHosts(track),
        ).song)
        val first = fresh("one.mp3")
        assertEquals(sip[0] + "one.mp3", first.remoteStreamUrl)
        routes.failed(first)
        val second = fresh("two.mp3")
        assertEquals(sip[1] + "two.mp3", second.remoteStreamUrl)
        assertEquals(sip[0] + "only.mp3", fresh("only.mp3", listOf(base)).remoteStreamUrl)
        assertTrue(routes.failedHosts(track.copy(platformData = track.platformData + ("media_mid" to "002OtherFile"))).isEmpty())
        assertTrue(routes.failedHosts(track.copy(remoteId = "003Other", platformData = track.platformData + ("songmid" to "003Other"))).isEmpty())
        now += 1_000
        routes.failed(second)
        val third = fresh("three.mp3")
        assertEquals(sip[2] + "three.mp3", third.remoteStreamUrl)
        now += 1_000
        routes.failed(third)
        assertEquals(sip[0] + "four.mp3", fresh("four.mp3").remoteStreamUrl)
        now = 90_000
        assertEquals(listOf("second.example.invalid", "third.example.invalid"), routes.failedHosts(track))
        now = 92_000
        assertTrue(routes.failedHosts(track).isEmpty())
    }

    @Test fun switchingSipCannotPromoteATrialToAFullRecording() {
        val trial = "trial.m4a?audio=example"
        val result = resolve(row(result = 0, full = trial, preview = base + trial),
            sip = listOf(base, "https://alternative.example.invalid/"), failedHosts = listOf("audio.example.invalid"))
        assertTrue(requireNotNull(result.song).isTrial)
        assertEquals(base + trial, result.song?.remoteStreamUrl)
        // Different ephemeral query params on the exact same preview path must also stay trial.
        val queryVariant = resolve(row(result = 0, full = "trial.m4a?vkey=fresh", preview = base + trial))
        assertTrue(requireNotNull(queryVariant.song).isTrial)
    }

    @Test fun expiredSessionWithUinZeroAndPreviewReportsSessionFailureInsteadOfSilentTrial() {
        val result = resolve(row(result = 104003, preview = "sample30s.m4a"), returnedUin = "0")
        assertOrdinaryFailure(result)
        assertEquals(PlaybackFailureKind.SESSION, result.failureKind)
    }

    @Test fun preferredQqPlaybackNodeRanksDomainHostsAheadOfRawIpLiteralsEvenAfterDomainFailure() {
        val sip = listOf("http://192.0.2.8/", "https://audio.example.invalid/")
        val chosen = preferredQqPlaybackNode(sip, failedHosts = listOf("audio.example.invalid"))
        assertEquals("audio.example.invalid", chosen?.host)
    }

    @Test fun purchaseRegionRightsLoginAndHigherQualityRetainOrdinaryFeedback() {
        for (reason in listOf("请购买数字专辑后播放", "该歌曲在当前地区不可播放", "版权方暂未授权播放",
                "登录已过期，请重新登录", "开通会员可下载", "仅限会员收听无损音质")) {
            val result = resolve(row(tip = reason))
            assertOrdinaryFailure(result)
            assertEquals(reason, result.message)
        }
        val purchase = "请购买该单曲后播放"
        val conflicting = resolve(row(tip = onlyVip), row(file = aac, tip = purchase))
        assertOrdinaryFailure(conflicting)
        assertEquals(purchase, conflicting.message)
    }

    @Test fun failedOrUnverifiedEnvelopesCannotReturnAnAddressOrClassifyAnEntitlement() {
        val full = row(result = 0, full = "full.mp3")
        val denied = row(file = aac, tip = onlyVip)
        assertOrdinaryFailure(resolve(full, denied, envelopeCode = 1))
        assertOrdinaryFailure(resolve(full, denied, requestCode = 1))
        assertOrdinaryFailure(resolve(full, denied, dataCode = 1))
        assertOrdinaryFailure(resolve(full, denied, verify = 1))
        assertOrdinaryFailure(resolve(full, returnedUin = "43"))
        assertOrdinaryFailure(parseQqPlaybackResponse(track, PlaybackQuality.STANDARD,
            qqPlaybackCandidates(PlaybackQuality.STANDARD), JsonObject(emptyMap()), account))
    }

    @Test fun verifiedCatalogChangesUpdateTheBadgeOnOrdinaryFailureWithoutLeakingOldTransport() {
        val selected = track.copy(platformData = track.platformData - "pay_play")
        val failure = resolve(row(result = 104003))
        for (paid in listOf(false, true)) {
            val detail = track.copy(externalPlaybackUri = base + "old-external",
                platformData = track.platformData + ("pay_play" to if (paid) "1" else "0"))
            val old = if (paid) selected else track
            val result = finishQqPlaybackResolution(old, detail, failure, sameCredentials = true)
            val observed = requireNotNull(result.observedSong)
            assertEquals(old.stableKey, observed.stableKey)
            assertEquals(paid, observed.qqHasPlaybackPayFlag())
            assertEquals(failure.message, result.message)
            assertNull(result.song)
            assertFalse(result.vipRequired)
            assertNull(observed.remoteStreamUrl)
            assertNull(observed.externalPlaybackUri)
            assertTrue(observed.remoteHeaders.isEmpty())
            assertFalse(observed.isTrial)
            assertNull(observed.resolvedPlaybackQuality)
            assertFalse(observed.hasPlaybackQualityAvailability)
        }
        assertSame(failure, finishQqPlaybackResolution(track, track, failure, sameCredentials = true))
        assertSame(failure, finishQqPlaybackResolution(track, selected, failure, sameCredentials = true))
        val wrongTrack = track.copy(remoteId = "003OtherMID", platformData = track.platformData + ("songmid" to "003OtherMID"))
        assertSame(failure, finishQqPlaybackResolution(selected, wrongTrack, failure, sameCredentials = true))
        for (definitive in listOf(resolve(row(result = 0, full = "full.mp3")), resolve(row(tip = onlyVip)),
                resolve(row(preview = "trial.m4a")))) {
            assertSame(definitive, finishQqPlaybackResolution(selected, track, definitive, sameCredentials = true))
            assertOrdinaryFailure(finishQqPlaybackResolution(selected, track, definitive, sameCredentials = false))
        }
        assertOrdinaryFailure(finishQqPlaybackResolution(selected, track, failure, sameCredentials = false))
    }

    @Test fun knownOrdinaryMembershipRequiresExplicitCurrentIdentityFlags() {
        fun status(identity: String?, code: Int = 0, requestCode: Int = 0): Pair<Boolean, Boolean> {
            val fields = identity?.let { "\"identity\":$it" }.orEmpty()
            return qqMusicVipState(Json.parseToJsonElement("""{"code":$code,"req":{"code":$requestCode,"data":{$fields}}}""").jsonObject)
        }
        assertEquals(true to false, status("""{"HugeVip":0,"LMFlag":"0"}"""))
        assertEquals(true to true, status("""{"LMFlag":1}"""))
        assertEquals(true to true, status("""{"HugeVip":true,"LMFlag":0}"""))
        for (identity in listOf(null, "{}", "[]", """{"LMFlag":false}""", """{"HugeVip":0,"LMFlag":"unknown"}""")) {
            assertEquals(false to false, status(identity))
        }
        assertEquals(false to false, status("""{"HugeVip":1}""", code = 1))
        assertEquals(false to false, status("""{"HugeVip":1}""", requestCode = 1))
    }

    @Test fun loggedInAuthErrorCodesClassifyAsSessionWhileNormalEmptyUinEchoMatchesServerBehavior() {
        val mp3 = row(result = 104003)
        val m4a = row(file = aac, result = 104003)
        // QQ production servers echo "uin":"" even for valid authenticated sessions; only explicit "0"
        // or mismatched uin / auth error codes prove a broken session.
        val emptyUin = resolve(mp3, m4a, expectedUin = account, returnedUin = "")
        assertOrdinaryFailure(emptyUin)
        assertEquals(PlaybackFailureKind.TRACK_UNAVAILABLE, emptyUin.failureKind)

        for (code in listOf(1000, 104009, 104400, 104401)) {
            val reqErr = resolve(mp3, m4a, expectedUin = account, requestCode = code)
            assertEquals("requestCode=$code", PlaybackFailureKind.SESSION, reqErr.failureKind)
            val retErr = resolve(mp3, m4a, expectedUin = account, dataCode = code)
            assertEquals("retcode=$code", PlaybackFailureKind.SESSION, retErr.failureKind)
        }
    }

    @Test fun vkeyPayloadsCarryGtkModuleAndLoginProfileAcrossAllThreeProfiles() {
        val candidates = qqPlaybackCandidates(PlaybackQuality.LOSSLESS)
        val expectedGtk = qqGtkHash("Q_H_L_sampleKey").toString()

        val web = buildQqVkeyPayload(
            profile = QqVkeyProfile.WEB_URL_GET_VKEY,
            songMid = songMid,
            mediaMid = mediaMid,
            effectiveSongType = 0,
            candidates = candidates,
            uin = "123456",
            musicKey = "Q_H_L_sampleKey",
            tmeLoginType = "2",
            guid = "1234567890",
        )
        val webComm = web["comm"]!!.jsonObject
        val webReq = web["req_0"]!!.jsonObject
        assertEquals("music.vkey.GetVkey", (webReq["module"] as JsonPrimitive).content)
        assertEquals("UrlGetVkey", (webReq["method"] as JsonPrimitive).content)
        assertEquals("24", (webComm["ct"] as JsonPrimitive).content)
        assertEquals("4747474", (webComm["cv"] as JsonPrimitive).content)
        assertEquals(expectedGtk, (webComm["g_tk"] as JsonPrimitive).content)
        assertEquals(expectedGtk, (webComm["g_tk_new_20200303"] as JsonPrimitive).content)
        assertNull(webComm["tmeAppID"])
        assertEquals("1", (webReq["param"]!!.jsonObject["ctx"] as JsonPrimitive).content)
        assertEquals("1", (webReq["param"]!!.jsonObject["loginflag"] as JsonPrimitive).content)
        assertEquals("20", (webReq["param"]!!.jsonObject["platform"] as JsonPrimitive).content)

        val app = buildQqVkeyPayload(
            profile = QqVkeyProfile.APP_URL_GET_VKEY,
            songMid = songMid,
            mediaMid = mediaMid,
            effectiveSongType = 0,
            candidates = candidates,
            uin = "123456",
            musicKey = "W_X_wechatKey",
            tmeLoginType = "1",
            guid = "1234567890",
        )
        val appComm = app["comm"]!!.jsonObject
        val appReq = app["req_0"]!!.jsonObject
        assertEquals("music.vkey.GetVkey", (appReq["module"] as JsonPrimitive).content)
        assertEquals("UrlGetVkey", (appReq["method"] as JsonPrimitive).content)
        assertEquals("11", (appComm["ct"] as JsonPrimitive).content)
        assertEquals("20090008", (appComm["cv"] as JsonPrimitive).content)
        assertEquals("qqmusic", (appComm["tmeAppID"] as JsonPrimitive).content)
        assertEquals("1", (appComm["tmeLoginType"] as JsonPrimitive).content)
        assertEquals("123456", (appComm["qq"] as JsonPrimitive).content)
        assertEquals("W_X_wechatKey", (appComm["authst"] as JsonPrimitive).content)
        assertEquals("1", (appReq["param"]!!.jsonObject["ctx"] as JsonPrimitive).content)
        assertEquals("1", (appReq["param"]!!.jsonObject["loginflag"] as JsonPrimitive).content)
        assertEquals("20", (appReq["param"]!!.jsonObject["platform"] as JsonPrimitive).content)

        val desktop = buildQqVkeyPayload(
            profile = QqVkeyProfile.DESKTOP_CGI_GET_VKEY,
            songMid = songMid,
            mediaMid = mediaMid,
            effectiveSongType = 0,
            candidates = candidates,
            uin = "123456",
            musicKey = "Q_H_L_sampleKey",
            tmeLoginType = "2",
            guid = "1234567890",
        )
        val deskReq = desktop["req_0"]!!.jsonObject
        assertEquals("vkey.GetVkeyServer", (deskReq["module"] as JsonPrimitive).content)
        assertEquals("CgiGetVkey", (deskReq["method"] as JsonPrimitive).content)
        assertEquals("19", (desktop["comm"]!!.jsonObject["ct"] as JsonPrimitive).content)
        assertEquals("2", (desktop["comm"]!!.jsonObject["tmeLoginType"] as JsonPrimitive).content)
        assertEquals("1", (deskReq["param"]!!.jsonObject["ctx"] as JsonPrimitive).content)
        assertEquals("1", (deskReq["param"]!!.jsonObject["loginflag"] as JsonPrimitive).content)
        assertEquals("20", (deskReq["param"]!!.jsonObject["platform"] as JsonPrimitive).content)
    }

    @Test fun qqCredentialRefreshPayloadExpiryDetectionAndCookieMergeWorkForQqAndWechat() {
        val wxCookie = "uin=998877; musicid=998877; qm_keyst=W_X_oldKey; musickey=W_X_oldKey; " +
            "refresh_key=rk_1; refresh_token=rt_1; openid=oid_1; unionid=uid_1; " +
            "musickeyCreateTime=1000; keyExpiresIn=3600; nickname=Pine; qqmusic_avatar=https://img.example.invalid/a.jpg; login_type=2"
        assertFalse(isQqMusicKeyNearExpiry(wxCookie, nowSec = 2000L))
        assertTrue(isQqMusicKeyNearExpiry(wxCookie, nowSec = 4400L))

        val wxPayload = requireNotNull(buildQqRefreshPayload(wxCookie))
        assertEquals("1", (wxPayload["comm"]!!.jsonObject["tmeLoginType"] as JsonPrimitive).content)
        val wxParam = wxPayload["req"]!!.jsonObject["param"]!!.jsonObject
        assertEquals("998877", (wxParam["str_musicid"] as JsonPrimitive).content)
        assertEquals("rk_1", (wxParam["refresh_key"] as JsonPrimitive).content)
        assertEquals("2", (wxParam["loginMode"] as JsonPrimitive).content)

        val qqCookie = "uin=556677; musicid=556677; qm_keyst=Q_H_L_old; access_token=at_1; " +
            "refresh_key=rk_2; refresh_token=rt_2; openid=oid_2; expired_at=99999; login_type=1"
        val qqPayload = requireNotNull(buildQqRefreshPayload(qqCookie))
        assertEquals("2", (qqPayload["comm"]!!.jsonObject["tmeLoginType"] as JsonPrimitive).content)
        val qqParam = qqPayload["req"]!!.jsonObject["param"]!!.jsonObject
        assertEquals("556677", (qqParam["musicid"] as JsonPrimitive).content)
        assertEquals("at_1", (qqParam["access_token"] as JsonPrimitive).content)

        val refreshedData = Json.parseToJsonElement(
            """{"musicid":998877,"musickey":"W_X_newKey","refresh_key":"rk_new","musickeyCreateTime":5000,"keyExpiresIn":86400}"""
        ).jsonObject
        val merged = requireNotNull(mergeRefreshedQqCookies(wxCookie, refreshedData))
        val mergedMap = cookieMap(merged)
        assertEquals("W_X_newKey", mergedMap["qm_keyst"])
        assertEquals("W_X_newKey", mergedMap["qqmusic_key"])
        assertEquals("W_X_newKey", mergedMap["musickey"])
        assertEquals("rk_new", mergedMap["refresh_key"])
        assertEquals("Pine", mergedMap["nickname"])
        assertFalse("qqmusic_avatar" in cookieMap(qqRequestCookie(merged)))
    }

    @Test fun qqNearExpiryFallsBackToConservative24hTtlAndMergeStampsCreateTime() {
        val noTtlCookie = "uin=998877; musicid=998877; qm_keyst=W_X_old; refresh_key=rk_1; musickeyCreateTime=1000"
        assertFalse(isQqMusicKeyNearExpiry(noTtlCookie, nowSec = 1000L + 12 * 3600L))
        assertTrue(isQqMusicKeyNearExpiry(noTtlCookie, nowSec = 1000L + 24 * 3600L - 200L))

        val expiredAtOnly = "uin=998877; musicid=998877; qm_keyst=W_X_old; refresh_token=rt_1; expired_at=5000"
        assertFalse(isQqMusicKeyNearExpiry(expiredAtOnly, nowSec = 4000L))
        assertTrue(isQqMusicKeyNearExpiry(expiredAtOnly, nowSec = 4800L))

        val noTimeRefresh = Json.parseToJsonElement(
            """{"musicid":998877,"musickey":"W_X_fresh","refresh_key":"rk_2"}"""
        ).jsonObject
        val merged = requireNotNull(mergeRefreshedQqCookies(noTtlCookie, noTimeRefresh, nowSec = 90_000L))
        val mergedMap = cookieMap(merged)
        assertEquals("90000", mergedMap["musickeyCreateTime"])
        assertEquals("90000", mergedMap["psrf_musickey_createtime"])
        assertFalse(isQqMusicKeyNearExpiry(merged, nowSec = 90_000L + 60L))
    }

    @Test fun qqMusicuAuthExpiredDetectsRootReqAndRetcodeErrorsOnly() {
        assertTrue(isQqMusicuAuthExpired(Json.parseToJsonElement("""{"code":1000}""").jsonObject))
        assertTrue(isQqMusicuAuthExpired(Json.parseToJsonElement("""{"code":0,"req":{"code":104401}}""").jsonObject))
        assertTrue(isQqMusicuAuthExpired(Json.parseToJsonElement("""{"code":0,"req_0":{"code":0,"data":{"retcode":104009}}}""").jsonObject))
        assertFalse(isQqMusicuAuthExpired(Json.parseToJsonElement("""{"code":0,"req":{"code":0,"data":{"retcode":0}}}""").jsonObject))
        assertFalse(isQqMusicuAuthExpired(Json.parseToJsonElement("""{"code":0,"req":{"code":500}}""").jsonObject))
    }

    @Test fun kugouTokenRefreshPayloadCryptoMergeAndExpiryDetectionWorkForBothEditions() {
        val conceptCookie = "userid=1234567; token=old_kg_tok; kg_mid=987654321; dfid=df123; " +
            "KUGOU_API_GUID=guid-1; KUGOU_API_MAC=mac-1; KUGOU_API_DEV=dev-1; t1=prev_t1; " +
            "${KugouClientEdition.CookieKey}=concept; kg_token_refreshed_at=1000"
        assertFalse(isKugouTokenNearExpiry(conceptCookie, nowSec = 1000L + 10 * 3600L))
        assertTrue(isKugouTokenNearExpiry(conceptCookie, nowSec = 1000L + 24 * 3600L + 1L))

        val conceptEnv = requireNotNull(
            buildKugouTokenRefreshPayload(conceptCookie, nowMs = 1_700_000_000_000L, tempKeyOverride = "0123456789abcdef")
        )
        assertEquals(KugouClientEdition.CONCEPT, conceptEnv.edition)
        assertEquals("1234567", (conceptEnv.body["userid"] as JsonPrimitive).content)
        assertEquals("dev-1", (conceptEnv.body["dev"] as JsonPrimitive).content)
        assertEquals(256, (conceptEnv.body["pk"] as JsonPrimitive).content.length)
        assertTrue((conceptEnv.body["t1"] as JsonPrimitive).isString)
        assertTrue((conceptEnv.body["t2"] as JsonPrimitive).isString)

        val standardCookie = "userid=7654321; token=old_std_tok; kg_mid=112233; dfid=df999; " +
            "${KugouClientEdition.CookieKey}=standard"
        val stdEnv = requireNotNull(
            buildKugouTokenRefreshPayload(standardCookie, nowMs = 1_700_000_000_000L, tempKeyOverride = "fedcba9876543210")
        )
        assertEquals(KugouClientEdition.STANDARD, stdEnv.edition)
        assertEquals("0", (stdEnv.body["t1"] as JsonPrimitive).content)
        assertEquals("0", (stdEnv.body["t2"] as JsonPrimitive).content)
        assertNull(stdEnv.body["dev"])

        // Encrypt sample secu_params using the same tempKey MD5 key/iv contract and verify round-trip decrypt + merge.
        val keyMd5 = md5Hex(conceptEnv.tempKey)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyMd5.substring(0, 32).toByteArray(Charsets.UTF_8), "AES"),
                IvParameterSpec(keyMd5.substring(16, 32).toByteArray(Charsets.UTF_8)),
            )
        }
        val secuHex = cipher.doFinal("""{"token":"fresh_kg_tok"}""".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val decrypted = requireNotNull(decryptKugouSecuParams(secuHex, conceptEnv.tempKey))
        val data = Json.parseToJsonElement("""{"t1":"next_t1","vip_type":6,"vip_token":"vt_new"}""").jsonObject
        val merged = requireNotNull(mergeRefreshedKugouCookies(conceptCookie, data, decrypted, nowSec = 99_999L))
        val mergedMap = cookieMap(merged)
        assertEquals("fresh_kg_tok", mergedMap["token"])
        assertEquals("fresh_kg_tok", mergedMap["t"])
        assertEquals("next_t1", mergedMap["t1"])
        assertEquals("6", mergedMap["vip_type"])
        assertEquals("vt_new", mergedMap["vip_token"])
        assertEquals("df123", mergedMap["dfid"])
        assertEquals("99999", mergedMap["kg_token_refreshed_at"])
        assertFalse(isKugouTokenNearExpiry(merged, nowSec = 99_999L + 100L))

        assertTrue(isKugouAuthExpired(Json.parseToJsonElement("""{"status":0,"error_code":20017}""").jsonObject))
        assertTrue(isKugouAuthExpired(Json.parseToJsonElement("""{"status":0,"errcode":20018}""").jsonObject))
        assertTrue(isKugouAuthExpired(Json.parseToJsonElement("""{"status":0,"data":{"error_code":34175}}""").jsonObject))
        assertFalse(isKugouAuthExpired(Json.parseToJsonElement("""{"status":1,"error_code":0}""").jsonObject))
    }

    @Test fun qishuiAuthExpiredClassifierDistinguishesAuthFailureFromTransientErrors() {
        assertTrue(isQishuiAuthExpiredError(MetadataResponseException(401, "汽水音乐登录授权失效")))
        assertTrue(isQishuiAuthExpiredError(QishuiBusinessRejection.httpDenied(401)))
        assertTrue(isQishuiAuthExpiredError(QishuiBusinessRejection.declined(100001L)))
        assertFalse(isQishuiAuthExpiredError(MetadataResponseException(429, "频率受限")))
        assertFalse(isQishuiAuthExpiredError(MetadataResponseException(503, "服务异常")))
        assertFalse(isQishuiAuthExpiredError(IOException("network down")))
    }

    @Test fun silentTokenRotationPreservesSessionGenerationWhileExplicitLoginChangesIt() {
        val digest: (String) -> String = { "sha:$it" }

        // Legacy upgrade: no persisted generation yet, initial generation derives from encrypted V1.
        val initialGen = resolveStableSessionGeneration("enc_v1", persistedGeneration = null, digest = digest)
        assertEquals("sha:enc_v1", initialGen)

        // First silent QQ musickey / Kugou token rotation captures the pre-rotation generation
        // so already-open playlist screens never trip "账号已切换".
        val rotated1Gen = nextGenerationForSilentTokenRotation(
            previousEncryptedCredential = "enc_v1",
            persistedGeneration = null,
            rotatedEncryptedCredential = "enc_v2",
            digest = digest,
        )
        assertEquals(initialGen, rotated1Gen)
        assertEquals(
            initialGen,
            resolveStableSessionGeneration("enc_v2", persistedGeneration = rotated1Gen, digest = digest),
        )
        assertNull(PlaylistPageAccount("10001", rotated1Gen).qqEntryProblem("10001", initialGen))

        // Subsequent rotations continue preserving the same session generation.
        val rotated2Gen = nextGenerationForSilentTokenRotation(
            previousEncryptedCredential = "enc_v2",
            persistedGeneration = rotated1Gen,
            rotatedEncryptedCredential = "enc_v3",
            digest = digest,
        )
        assertEquals(initialGen, rotated2Gen)

        // Explicit logout clears persisted generation, and fresh login mints a new one.
        assertEquals("", resolveStableSessionGeneration(null, persistedGeneration = null, digest = digest))
        val reloginGen = resolveStableSessionGeneration("enc_relogin", persistedGeneration = "sha:enc_relogin", digest = digest)
        assertEquals("sha:enc_relogin", reloginGen)
        assertEquals(
            "QQ 音乐账号已切换，请返回音乐库重新打开",
            PlaylistPageAccount("10001", reloginGen).qqEntryProblem("10001", initialGen),
        )
    }
}
