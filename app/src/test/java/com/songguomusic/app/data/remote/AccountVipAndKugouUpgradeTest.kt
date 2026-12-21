package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.ui.screens.mine.MusicAccountUiModel
import com.songguomusic.app.ui.screens.mine.resolveAccountVipBadge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountVipAndKugouUpgradeTest {

    private fun obj(raw: String) = Json.parseToJsonElement(raw).jsonObject

    @Test
    fun kugouConceptUpgradeClassificationHandlesSuccessAlreadyDoneAndCaptcha() {
        assertTrue(classifyKugouConceptUpgradeResponse(true, obj("""{"status":1,"error_code":0,"data":{"vip":1}}""")))
        assertTrue(classifyKugouConceptUpgradeResponse(false, obj("""{"status":0,"error_code":20030,"error_msg":"already claimed"}""")))
        assertTrue(classifyKugouConceptUpgradeResponse(false, obj("""{"status":0,"errcode":131001,"errmsg":"今日已领取"}""")))
        assertTrue(classifyKugouConceptUpgradeResponse(false, obj("""{"status":0,"error_code":297002}""")))
        assertTrue(classifyKugouConceptUpgradeResponse(false, obj("""{"status":0,"error_code":999,"errmsg":"今日已升级完成"}""")))

        assertFalse(classifyKugouConceptUpgradeResponse(true, obj("""{"status":0,"error_code":20028,"error_msg":"需要验证"}""")))
        assertFalse(classifyKugouConceptUpgradeResponse(false, obj("""{"status":0,"error_code":500,"error_msg":"server busy"}""")))
        assertFalse(classifyKugouConceptUpgradeResponse(true, null))
    }

    @Test
    fun neteaseVipInfoResolvesAuthenticHierarchy() {
        val now = 1_700_000_000_000L
        val future = now + 86_400_000L
        val past = now - 86_400_000L

        assertEquals(
            "黑胶SVIP" to 3,
            NeteaseVipInfoResponse(
                code = 200,
                data = NeteaseVipInfoData(
                    now = now,
                    redplus = NeteaseVipProduct(vipCode = 100, expireTime = future),
                    associator = NeteaseVipProduct(vipCode = 100, expireTime = future),
                ),
            ).resolveNeteaseVipTier(now),
        )
        assertEquals(
            "黑胶VIP" to 2,
            NeteaseVipInfoResponse(
                code = 200,
                data = NeteaseVipInfoData(
                    now = now,
                    redplus = NeteaseVipProduct(vipCode = 100, expireTime = past),
                    associator = NeteaseVipProduct(vipCode = 100, expireTime = future),
                ),
            ).resolveNeteaseVipTier(now),
        )
        assertEquals(
            "音乐包" to 1,
            NeteaseVipInfoResponse(
                code = 200,
                data = NeteaseVipInfoData(
                    now = now,
                    musicPackage = NeteaseVipProduct(vipCode = 200, expireTime = future),
                ),
            ).resolveNeteaseVipTier(now),
        )
        assertEquals(
            "" to 0,
            NeteaseVipInfoResponse(
                code = 200,
                data = NeteaseVipInfoData(now = now),
            ).resolveNeteaseVipTier(now),
        )
        assertNull(NeteaseVipInfoResponse(code = 301, data = null).resolveNeteaseVipTier(now))
    }

    @Test
    fun qqMusicVipTierDistinguishesSuperLuxGreenMusicAndNonVip() {
        val svip = qqMusicVipTier(obj("""{"code":0,"req":{"code":0,"data":{"identity":{"HugeVip":1,"LMFlag":1}}}}"""))
        assertTrue(svip.known && svip.active)
        assertEquals("超级会员", svip.label)
        assertEquals(3, svip.tier)

        val lux = qqMusicVipTier(obj("""{"code":0,"req":{"code":0,"data":{"identity":{"HugeVip":0,"LMFlag":1,"GreenVip":1}}}}"""))
        assertEquals("豪华绿钻", lux.label)
        assertEquals(2, lux.tier)

        val green = qqMusicVipTier(obj("""{"code":0,"req":{"code":0,"data":{"identity":{"HugeVip":0,"LMFlag":0,"GreenVip":1}}}}"""))
        assertEquals("绿钻", green.label)
        assertEquals(1, green.tier)

        val music = qqMusicVipTier(obj("""{"code":0,"req":{"code":0,"data":{"identity":{"HugeVip":0,"LMFlag":0,"MusicPackage":1}}}}"""))
        assertEquals("音乐包", music.label)
        assertEquals(1, music.tier)

        val none = qqMusicVipTier(obj("""{"code":0,"req":{"code":0,"data":{"identity":{"HugeVip":0,"LMFlag":0}}}}"""))
        assertTrue(none.known)
        assertFalse(none.active)
        assertEquals("", none.label)

        val err = qqMusicVipTier(obj("""{"code":1000,"req":{"code":0,"data":{"identity":{"HugeVip":1}}}}"""))
        assertFalse(err.known)
    }

    @Test
    fun kugouVipTierRespectsActiveBusiVipAndIgnoresExpiredEntries() {
        val conceptSvip = parseKugouVipTier(
            obj(
                """{
                    "status":1,"error_code":0,
                    "data":{
                        "is_vip":1,"vip_type":6,
                        "busi_vip":[
                            {"product_type":"tvip","is_vip":1},
                            {"product_type":"svip","is_vip":1}
                        ]
                    }
                }""",
            ),
            KugouClientEdition.CONCEPT,
        )
        assertTrue(conceptSvip.known && conceptSvip.active)
        assertEquals("概念VIP", conceptSvip.label)
        assertEquals(2, conceptSvip.tier)

        val superVip = parseKugouVipTier(
            obj("""{"status":1,"error_code":0,"data":{"is_vip":1,"busi_vip":[{"product_type":"qvip","is_vip":1}]}}"""),
            KugouClientEdition.CONCEPT,
        )
        assertEquals("超级VIP", superVip.label)
        assertEquals(3, superVip.tier)

        val tvipOnly = parseKugouVipTier(
            obj("""{"status":1,"error_code":0,"data":{"is_vip":1,"busi_vip":[{"product_type":"tvip","is_vip":1},{"product_type":"svip","is_vip":0}]}}"""),
            KugouClientEdition.CONCEPT,
        )
        assertEquals("畅听VIP", tvipOnly.label)
        assertEquals(1, tvipOnly.tier)

        val expired = parseKugouVipTier(
            obj("""{"status":1,"error_code":0,"data":{"is_vip":0,"vip_type":6,"busi_vip":[{"product_type":"svip","is_vip":0}]}}"""),
            KugouClientEdition.CONCEPT,
        )
        assertTrue(expired.known)
        assertFalse(expired.active)
        assertEquals("", expired.label)
    }

    private fun testAccount(
        source: MusicSource,
        loggedIn: Boolean = true,
        isVip: Boolean = false,
        vipKnown: Boolean = false,
        vipLabel: String = "",
        vipTier: Int = 0,
    ) = MusicAccountUiModel(
        source = source,
        loggedIn = loggedIn,
        nickname = "测试用户",
        avatarUrl = "",
        isVip = isVip,
        writeReady = loggedIn,
        playlistCount = 0,
        loading = false,
        statusMessage = "",
        vipKnown = vipKnown,
        vipLabel = vipLabel,
        vipTier = vipTier,
    )

    @Test
    fun resolveAccountVipBadgeFormatsEachPlatformAndHidesWhenUnknown() {
        val neteaseSvip = resolveAccountVipBadge(
            testAccount(
                source = MusicSource.NETEASE,
                isVip = true,
                vipKnown = true,
                vipLabel = "黑胶SVIP",
                vipTier = 3,
            ),
        )
        assertEquals("黑胶SVIP", neteaseSvip?.label)
        assertEquals(3, neteaseSvip?.tier)

        val qishuiVip = resolveAccountVipBadge(
            testAccount(
                source = MusicSource.QISHUI,
                isVip = true,
                vipKnown = true,
            ),
        )
        assertEquals("VIP", qishuiVip?.label)
        assertEquals(2, qishuiVip?.tier)

        val nonVip = resolveAccountVipBadge(
            testAccount(
                source = MusicSource.QQ,
                isVip = false,
                vipKnown = true,
            ),
        )
        assertEquals("非会员", nonVip?.label)
        assertEquals(0, nonVip?.tier)

        val unknown = resolveAccountVipBadge(
            testAccount(
                source = MusicSource.BODIAN,
                isVip = false,
                vipKnown = false,
            ),
        )
        assertNull(unknown)
    }
}
