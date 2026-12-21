package com.songguomusic.app.player

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import com.songguomusic.app.ui.screens.settings.orderedSystemLyricChannels
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FluidCloudAndSuperLyricTest {
    @get:Rule val folder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun sleepTimerShortChipAndProgressFormatAccurately() {
        assertEquals("本曲后停", formatSleepTimerShortChip(remainingMs = 0L, waitingForTrackEnd = true))
        assertEquals("即将停止", formatSleepTimerShortChip(remainingMs = 0L, waitingForTrackEnd = false))
        assertEquals("45秒", formatSleepTimerShortChip(remainingMs = 45_000L, waitingForTrackEnd = false))
        assertEquals("15分", formatSleepTimerShortChip(remainingMs = 15 * 60_000L, waitingForTrackEnd = false))
        assertEquals("1小时", formatSleepTimerShortChip(remainingMs = 60 * 60_000L, waitingForTrackEnd = false))
        assertEquals("1h30m", formatSleepTimerShortChip(remainingMs = 90 * 60_000L, waitingForTrackEnd = false))

        val now = 1_000_000L
        assertEquals(
            500,
            computeSleepTimerProgress(
                endEpochMs = now + 15 * 60_000L,
                durationMinutes = 30,
                nowMs = now,
                waitingForTrackEnd = false,
            ),
        )
        assertEquals(
            SLEEP_TIMER_PROGRESS_SCALE,
            computeSleepTimerProgress(
                endEpochMs = null,
                durationMinutes = 30,
                nowMs = now,
                waitingForTrackEnd = true,
            ),
        )
    }

    @Test
    fun downloadShortChipAndTwoStageModelProgressMapCleanly() {
        assertEquals("AI 42%", formatDownloadShortChip("AI", 42, verifying = false, completed = false))
        assertEquals("AI校验", formatDownloadShortChip("AI", 100, verifying = true, completed = false))
        assertEquals("AI就绪", formatDownloadShortChip("AI", 100, verifying = false, completed = true))
        assertEquals("更新 68%", formatDownloadShortChip("更新", 68, verifying = false, completed = false))
        assertEquals("可安装", formatDownloadShortChip("更新", 100, verifying = false, completed = true))

        assertEquals(0, computeTwoStageModelProgress(0, verifying = false))
        assertEquals(MODEL_DOWNLOAD_SEGMENT_WEIGHT / 2, computeTwoStageModelProgress(50, verifying = false))
        assertEquals(MODEL_DOWNLOAD_SEGMENT_WEIGHT, computeTwoStageModelProgress(100, verifying = false))
        assertEquals(MODEL_DOWNLOAD_SEGMENT_WEIGHT + MODEL_VERIFY_SEGMENT_WEIGHT / 2, computeTwoStageModelProgress(50, verifying = true))
        assertEquals(MODEL_PROGRESS_SCALE, computeTwoStageModelProgress(100, verifying = true))
    }

    @Test
    fun experimentalLyricShortChipPreservesSurrogatePairsAndTrimsSafely() {
        assertEquals("夜空中最亮的星", formatExperimentalLyricShortChip("  夜空中最亮的星 \n ", maxCodePoints = 10))
        // Right-wing camera-split pill budget (12 visual units): 5 CJK + ellipsis avoids right-edge glyph clip
        assertEquals("就这样阻挡…", formatExperimentalLyricShortChip("就这样阻挡了我们的去路", maxCodePoints = 14, maxVisualUnits = 12))
        assertEquals("就这样阻挡了", formatExperimentalLyricShortChip("就这样阻挡了", maxCodePoints = 14, maxVisualUnits = 12))
        assertEquals("Smells Lik…", formatExperimentalLyricShortChip("Smells Like Teen Spirit", maxCodePoints = 14, maxVisualUnits = 12))
        val emojiLine = "🎵🎵🎵🎵🎵🎵🎵🎵🎵🎵🎵🎵"
        val truncated = formatExperimentalLyricShortChip(emojiLine, maxCodePoints = 6)
        assertTrue("Truncated chip should end with ellipsis: $truncated", truncated.endsWith("…"))
        assertEquals(6, truncated.codePointCount(0, truncated.length))
        // Ensure zero unpaired UTF-16 surrogates
        for (i in truncated.indices) {
            val ch = truncated[i]
            if (ch.isHighSurrogate()) {
                assertTrue("High surrogate must be followed by low surrogate", i + 1 < truncated.length && truncated[i + 1].isLowSurrogate())
            } else if (ch.isLowSurrogate()) {
                assertTrue("Low surrogate must be preceded by high surrogate", i > 0 && truncated[i - 1].isHighSurrogate())
            }
        }
    }

    @Test
    fun colorOsPayloadFiltersCreditsDeduplicatesMultiVoiceAndDenoisesTranslations() {
        val doc = LyricDocument(
            listOf(
                LyricLine(timeMs = 0L, text = "作词：宋冬野", translation = "作词：宋冬野"),
                LyricLine(timeMs = 1_000L, text = "作曲：宋冬野"),
                // Out-of-order multi-voice TTML lines + duplicate timestamp collision
                LyricLine(timeMs = 12_000L, text = "第二句正文", translation = "//"),
                LyricLine(timeMs = 6_000L, text = "第一句", translation = "第一句"),
                LyricLine(
                    timeMs = 6_000L,
                    text = "第一句完整版",
                    translation = "First sung line",
                    words = listOf(
                        LyricWord("第一句", 6_000L, 800L, 0, 3),
                        LyricWord("完整版", 6_800L, 900L, 3, 6),
                    ),
                ),
                LyricLine(timeMs = 7_000L, text = "背景和声", isBackground = true),
            ),
        )

        val payload = buildLyricInfoJson(
            songName = "斑马斑马",
            artist = "宋冬野",
            songId = "27646205",
            document = doc,
            includeTranslation = true,
            includeRoma = false,
            colorOsMode = true,
        )
        assertNotNull(payload)
        val obj = json.parseToJsonElement(payload!!) as JsonObject
        val lyric = obj["lyric"]!!.jsonPrimitive.content
        val rawLyric = obj["rawLyric"]!!.jsonPrimitive.content
        val trans = obj["translationLyric"]?.jsonPrimitive?.contentOrNull

        assertFalse("Credits must be filtered when sung lines exist", lyric.contains("作词"))
        assertFalse("Background vocals must be excluded", lyric.contains("背景和声"))
        val lines = lyric.lines()
        assertEquals(2, lines.size)
        assertEquals("[00:06.000]第一句完整版", lines[0])
        assertEquals("[00:12.000]第二句正文", lines[1])
        assertTrue("Authentic word line must win same-timestamp collision", rawLyric.contains("<00:06.000>第一句<00:06.800>完整版<00:07.700>"))
        assertEquals("[00:06.000]First sung line", trans)

        // Instrumental-only document keeps its single notice instead of collapsing to empty
        val instrumental = LyricDocument(listOf(LyricLine(timeMs = 0L, text = "纯音乐，请欣赏")))
        assertEquals("[00:00.000]纯音乐，请欣赏", buildPlainLrc(instrumental.lines))
    }

    @Test
    fun buildAuthenticRawLyricDegradesCorruptWordTimingAndSurrogateSplitSafely() {
        val emojiText = "Hi🎵!"
        // Corrupt span splits the UTF-16 surrogate pair at index 3 (between high=2, low=3)
        val corruptSurrogateLine = LyricLine(
            timeMs = 1_000L,
            text = emojiText,
            words = listOf(
                LyricWord("Hi\uD83C", 1_000L, 400L, 0, 3),
                LyricWord("\uDFB5!", 1_400L, 400L, 3, 5),
            ),
        )
        // Non-monotonic word timestamps
        val nonMonotonicLine = LyricLine(
            timeMs = 3_000L,
            text = "backwards",
            words = listOf(
                LyricWord("back", 3_800L, 400L, 0, 4),
                LyricWord("wards", 3_200L, 400L, 4, 9),
            ),
        )
        // Healthy authentic line
        val goodLine = LyricLine(
            timeMs = 5_000L,
            text = "Hi🎵!",
            words = listOf(
                LyricWord("Hi", 5_000L, 300L, 0, 2),
                LyricWord("🎵!", 5_300L, 500L, 2, 5),
            ),
        )
        val raw = buildAuthenticRawLyric(
            listOf(corruptSurrogateLine, nonMonotonicLine, goodLine),
            includeTrailingEndTag = true,
        )
        val rows = raw.lines()
        assertEquals(3, rows.size)
        assertEquals("[00:01.000]Hi🎵!", rows[0])
        assertEquals("[00:03.000]backwards", rows[1])
        assertEquals("[00:05.000]<00:05.000>Hi<00:05.300>🎵!<00:05.800>", rows[2])
    }

    @Test
    fun buildSuperLyricDocumentEnforcesProtocolContracts() {
        val song = Song(
            id = 42L,
            title = "夜曲",
            artist = "周杰伦",
            album = "十一月的萧邦",
            albumId = 0L,
            durationMs = 226_000L,
            path = "",
            dateAddedSec = 0L,
            track = 1,
            source = MusicSource.NETEASE,
            remoteId = "185809",
        )
        val doc = LyricDocument(
            listOf(
                LyricLine(timeMs = 0L, text = "作词：方文山"),
                LyricLine(
                    timeMs = 15_000L,
                    durationMs = 3_000L,
                    text = "一群嗜血的蚂蚁",
                    translation = "A swarm of ants",
                    romanization = "yi qun shi xue de ma yi",
                    words = listOf(
                        LyricWord("一群", 15_000L, 900L, 0, 2),
                        LyricWord("嗜血的蚂蚁", 15_900L, 2_100L, 2, 7),
                    ),
                ),
                LyricLine(
                    timeMs = 18_500L,
                    text = "被腐肉所吸引",
                    translation = "被腐肉所吸引", // duplicate should be denoised to null
                    words = listOf(LyricWord("被腐肉所吸引", 18_500L, 2_000L, 0, 6)),
                    wordTimingsEstimated = true, // estimated words must never be exported as authentic
                ),
            ),
        )
        val superDoc = buildSuperLyricDocument(
            song = song,
            document = doc,
            includeTranslation = true,
            includeRoma = true,
            offsetMs = 0L,
        )
        assertNotNull(superDoc)
        assertEquals(song.stableKey, superDoc!!.id)
        assertEquals("夜曲", superDoc.title)
        assertEquals(2, superDoc.lineCount)
        assertEquals("一群嗜血的蚂蚁", superDoc.lines[0].text)
        assertEquals(2, superDoc.lines[0].words?.size)
        assertEquals("A swarm of ants", superDoc.lines[0].translation)
        assertEquals("yi qun shi xue de ma yi", superDoc.lines[0].phonetic)
        assertNull("Estimated word timings must not be exported", superDoc.lines[1].words)
        assertNull("Duplicate translation must be stripped", superDoc.lines[1].translation)
        assertTrue(superDoc.lines[1].end >= superDoc.lines[1].start)

        // Blank title must return null instead of throwing
        assertNull(buildSuperLyricDocument(song.copy(title = "   "), doc, includeTranslation = true))
    }

    @Test
    fun fluidSettingsCategoryAndDefaultsMatchSpec() = runBlocking {
        assertEquals(SettingsCategory.SYSTEM_LIVE, SettingsCategory.forSection("system-live-lyrics"))
        assertEquals(SettingsCategory.SYSTEM_LIVE, SettingsCategory.forSection("fluid-live-updates"))
        assertEquals(SettingsCategory.SYSTEM_LIVE, SettingsCategory.forSection("super-lyric-protocol"))
        assertEquals(SettingsCategory.SYSTEM_LIVE, SettingsCategory.forSection("desktop-widgets"))

        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            File(folder.root, "fluid_settings.preferences_pb")
        }
        try {
            val settings = SettingsRepository(store)
            assertTrue(settings.fluidLiveUpdatesEnabled.first())
            assertTrue(settings.superLyricEnabled.first())
            assertFalse(settings.experimentalLiveLyricCapsuleEnabled.first())

            settings.setFluidLiveUpdatesEnabled(false)
            settings.setSuperLyricEnabled(false)
            settings.setExperimentalLiveLyricCapsuleEnabled(true)

            assertFalse(settings.fluidLiveUpdatesEnabled.first())
            assertFalse(settings.superLyricEnabled.first())
            assertTrue(settings.experimentalLiveLyricCapsuleEnabled.first())

            // Hierarchical per-system and per-feature toggles
            val initChannels = settings.systemLiveLyricsChannelsConfig.first()
            assertTrue(initChannels.masterEnabled)
            assertTrue(initChannels.colorOs)
            assertTrue(initChannels.standard)
            assertTrue(initChannels.vivo)
            assertTrue(initChannels.flyme)
            assertTrue(initChannels.carWith)
            assertFalse(initChannels.superLyric) // already toggled off above
            assertEquals(5, initChannels.activeChannelCount)

            settings.setLiveLyricsVivoEnabled(false)
            settings.setLiveLyricsFlymeEnabled(false)
            settings.setLiveLyricsCarWithEnabled(false)
            val updatedChannels = settings.systemLiveLyricsChannelsConfig.first()
            assertFalse(updatedChannels.vivo)
            assertFalse(updatedChannels.flyme)
            assertFalse(updatedChannels.carWith)
            assertEquals(2, updatedChannels.activeChannelCount)

            val initFeatures = settings.fluidLiveUpdatesFeatureConfig.first()
            assertFalse(initFeatures.masterEnabled) // toggled off above
            assertTrue(initFeatures.sleepTimer)
            assertTrue(initFeatures.modelDownload)
            assertTrue(initFeatures.updateDownload)
            assertTrue(initFeatures.experimentalLyric) // toggled on above
            assertEquals(4, initFeatures.activeFeatureCount)

            settings.setFluidLiveUpdateSleepTimerEnabled(false)
            settings.setFluidLiveUpdateModelDownloadEnabled(false)
            settings.setFluidLiveUpdateUpdateDownloadEnabled(false)
            val updatedFeatures = settings.fluidLiveUpdatesFeatureConfig.first()
            assertFalse(updatedFeatures.sleepTimer)
            assertFalse(updatedFeatures.modelDownload)
            assertFalse(updatedFeatures.updateDownload)
            assertEquals(1, updatedFeatures.activeFeatureCount)
        } finally {
            job.cancelAndJoin()
        }

        // Primary ROM channel always pins to top of system hierarchy list
        val vivoFirst = orderedSystemLyricChannels(SystemLyricChannelKind.VIVO)
        assertEquals(SystemLyricChannelKind.VIVO, vivoFirst.first())
        assertEquals(6, vivoFirst.distinct().size)
        val colorOsFirst = orderedSystemLyricChannels(SystemLyricChannelKind.COLOROS)
        assertEquals(SystemLyricChannelKind.COLOROS, colorOsFirst.first())
    }

    @Test
    fun colorOsNativeToggleOffNeverLeaksFrameworkLyricsAndBuildsNoLyricClearPayload() {
        val disabledColorOs = com.songguomusic.app.data.prefs.SystemLiveLyricsChannelsConfig(
            masterEnabled = true,
            colorOs = false,
            standard = true,
            vivo = true,
            flyme = true,
            carWith = true,
            superLyric = true,
        )
        val phonePolicy = resolveSystemLiveLyricEmitPolicy(
            isColorOs = true,
            channels = disabledColorOs,
            carConnected = false,
        )
        assertFalse(phonePolicy.emitColorOsPayload)
        assertFalse(phonePolicy.emitAnyLyricInfo)
        assertFalse("Turning off ColorOS native lyrics must NOT leak android.media.metadata.LYRICS", phonePolicy.emitFrameworkLyrics)
        assertFalse(phonePolicy.emitCarWholeLrc)

        val carPolicy = resolveSystemLiveLyricEmitPolicy(
            isColorOs = true,
            channels = disabledColorOs,
            carConnected = true,
        )
        assertFalse(carPolicy.emitFrameworkLyrics)
        assertTrue(carPolicy.emitCarWholeLrc)

        val enabledPolicy = resolveSystemLiveLyricEmitPolicy(
            isColorOs = true,
            channels = disabledColorOs.copy(colorOs = true),
            carConnected = false,
        )
        assertTrue(enabledPolicy.emitColorOsPayload)
        assertTrue(enabledPolicy.emitAnyLyricInfo)
        assertTrue(enabledPolicy.emitFrameworkLyrics)
    }

    @Test
    fun fluidLivePublishModeAndFallbackProtectOriginOsAndKeepColorOsPromoted() {
        // ColorOS / OPlus on API 36+ attempts promoted Live Updates even before user grants promotion.
        val colorOsStatus = FluidLiveUpdateStatus(
            platformSupported = true,
            notificationsEnabled = true,
            canPostPromoted = false,
            isColorOsOrOplus = true,
        )
        assertEquals(
            FluidLivePublishMode.PROMOTED_API36,
            resolveFluidLivePublishMode(colorOsStatus, promotedDegraded = false),
        )
        assertEquals(
            FluidLivePublishMode.STANDARD_FALLBACK,
            resolveFluidLivePublishMode(colorOsStatus, promotedDegraded = true),
        )

        // iQOO / vivo OriginOS 6 without granted Live Updates promotion goes straight to standard notification.
        val iqooUnpromoted = FluidLiveUpdateStatus(
            platformSupported = true,
            notificationsEnabled = true,
            canPostPromoted = false,
            isColorOsOrOplus = false,
        )
        assertEquals(
            FluidLivePublishMode.STANDARD_FALLBACK,
            resolveFluidLivePublishMode(iqooUnpromoted, promotedDegraded = false),
        )

        // Non-ColorOS ROM with granted promotion tries promoted first and degrades cleanly if OEM throws.
        val iqooPromoted = iqooUnpromoted.copy(canPostPromoted = true)
        assertEquals(
            FluidLivePublishMode.PROMOTED_API36,
            resolveFluidLivePublishMode(iqooPromoted, promotedDegraded = false),
        )

        var degraded = false
        var standardCalled = false
        val resultAfterOemCrash = executeFluidLiveNotificationWithFallback(
            initialMode = resolveFluidLivePublishMode(iqooPromoted, promotedDegraded = false),
            onPromotedFailure = { degraded = true },
            postPromoted = { throw NullPointerException("OriginOS ProgressStyle icon NPE") },
            postStandard = {
                standardCalled = true
                false
            },
        )
        assertTrue("OEM exception must latch degraded mode", degraded)
        assertTrue("Standard fallback notification must run after promoted failure", standardCalled)
        assertFalse(resultAfterOemCrash)

        // Even if standard fallback also throws (e.g., SecurityException), never crash the app.
        val doubleFailResult = executeFluidLiveNotificationWithFallback(
            initialMode = FluidLivePublishMode.STANDARD_FALLBACK,
            onPromotedFailure = { error("Must not attempt promoted when already in fallback mode") },
            postPromoted = { error("Must not run promoted in fallback mode") },
            postStandard = { throw SecurityException("OEM blocked notification") },
        )
        assertFalse(doubleFailResult)
    }

    @Test
    fun nonColorOsEmitPolicyHonorsStandardToggleAndNeverDuplicatesColorOsPayload() {
        val defaultChannels = com.songguomusic.app.data.prefs.SystemLiveLyricsChannelsConfig(
            masterEnabled = true,
            colorOs = true,
            standard = true,
            vivo = true,
            flyme = true,
            carWith = true,
            superLyric = true,
        )
        // Non-ColorOS with standard ON: emits standard lyricInfo + framework lyrics, NOT ColorOS-duplicated fields.
        val nonColorOn = resolveSystemLiveLyricEmitPolicy(
            isColorOs = false,
            channels = defaultChannels,
            carConnected = false,
        )
        assertFalse("Non-ColorOS must not emit ColorOS-only duplicated payload", nonColorOn.emitColorOsPayload)
        assertTrue(nonColorOn.emitAnyLyricInfo)
        assertTrue(nonColorOn.emitFrameworkLyrics)
        assertFalse(nonColorOn.emitCarWholeLrc)

        // Non-ColorOS with standard OFF (even while hidden colorOs=true): MUST stop emitting lyricInfo & framework lyrics.
        val nonColorOff = resolveSystemLiveLyricEmitPolicy(
            isColorOs = false,
            channels = defaultChannels.copy(standard = false),
            carConnected = false,
        )
        assertFalse(nonColorOff.emitColorOsPayload)
        assertFalse("Turning off standard toggle on HyperOS/vivo must stop lyricInfo", nonColorOff.emitAnyLyricInfo)
        assertFalse(nonColorOff.emitFrameworkLyrics)

        // ColorOS behavior remains 100% unchanged.
        val colorOsOn = resolveSystemLiveLyricEmitPolicy(
            isColorOs = true,
            channels = defaultChannels,
            carConnected = false,
        )
        assertTrue(colorOsOn.emitColorOsPayload)
        assertTrue(colorOsOn.emitAnyLyricInfo)
        assertTrue(colorOsOn.emitFrameworkLyrics)
    }

    @Test
    fun flymeTickerFlagResolutionNeverStampsOnlyUpdateOnFullMediaNotifications() {
        val always = FlymeLyricBridge.DEFAULT_FLAG_ALWAYS_SHOW_TICKER
        val onlyUpdate = FlymeLyricBridge.DEFAULT_FLAG_ONLY_UPDATE_TICKER
        val baseOngoing = 0x00000002 // Notification.FLAG_ONGOING_EVENT

        // Full Media3 createNotification() while showing a lyric: sets ALWAYS, clears ONLY_UPDATE.
        val attachShow = resolveFlymeTickerFlags(
            existingFlags = baseOngoing or onlyUpdate,
            show = true,
            tickerOnlyUpdate = false,
            alwaysShowFlag = always,
            onlyUpdateFlag = onlyUpdate,
        )
        assertEquals(baseOngoing or always, attachShow)
        assertEquals(0, attachShow and onlyUpdate)

        // Full Media3 createNotification() when idle/paused: clears both Flyme flags, keeps base flags.
        val attachHide = resolveFlymeTickerFlags(
            existingFlags = baseOngoing or always or onlyUpdate,
            show = false,
            tickerOnlyUpdate = false,
            alwaysShowFlag = always,
            onlyUpdateFlag = onlyUpdate,
        )
        assertEquals(baseOngoing, attachHide)

        // Lyric tick repost: sets BOTH ALWAYS and ONLY_UPDATE.
        val repostShow = resolveFlymeTickerFlags(
            existingFlags = baseOngoing,
            show = true,
            tickerOnlyUpdate = true,
            alwaysShowFlag = always,
            onlyUpdateFlag = onlyUpdate,
        )
        assertEquals(baseOngoing or always or onlyUpdate, repostShow)

        // Pause / clear repost: sets ONLY_UPDATE and clears ALWAYS so stale card buttons are never clobbered.
        val repostClear = resolveFlymeTickerFlags(
            existingFlags = baseOngoing or always,
            show = false,
            tickerOnlyUpdate = true,
            alwaysShowFlag = always,
            onlyUpdateFlag = onlyUpdate,
        )
        assertEquals(baseOngoing or onlyUpdate, repostClear)
        assertEquals(0, repostClear and always)
    }

    @Test
    fun experimentalLyricShortChipRespectsColorOsAndCompactAospBudgets() {
        // ColorOS keeps its proven 14cp/12vu pill budget unchanged.
        assertEquals("就这样阻挡…", formatExperimentalLyricShortChipForDevice("就这样阻挡了我们的去路", isColorOs = true))
        assertEquals("Smells Lik…", formatExperimentalLyricShortChipForDevice("Smells Like Teen Spirit", isColorOs = true))

        // Non-ColorOS Android 16+ ROMs enforce <= 7 code points compact chip budget.
        val nonColorCjk = formatExperimentalLyricShortChipForDevice("就这样阻挡了我们的去路", isColorOs = false)
        assertTrue("Non-ColorOS CJK chip '$nonColorCjk' must be <= 7 code points", nonColorCjk.codePointCount(0, nonColorCjk.length) <= 7)
        assertTrue(nonColorCjk.endsWith("…"))

        val nonColorAscii = formatExperimentalLyricShortChipForDevice("Smells Like Teen Spirit", isColorOs = false)
        assertTrue("Non-ColorOS ASCII chip '$nonColorAscii' must be <= 7 code points", nonColorAscii.codePointCount(0, nonColorAscii.length) <= 7)
        assertTrue(nonColorAscii.endsWith("…"))
    }
}
