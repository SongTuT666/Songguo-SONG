package com.songguomusic.app.ui.screens.settings

import androidx.compose.ui.geometry.Rect
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.songguomusic.app.R
import com.songguomusic.app.data.prefs.DEFAULT_NEIGHBOR_PREFETCH_COUNT
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.lyrics.computeLyricsSettingsFluidPose
import com.songguomusic.app.player.shouldAutoPlayOnAppLaunch
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.computeSettingsSwitchThumbPose
import com.songguomusic.app.ui.components.rubberBandSwitchDrag
import com.songguomusic.app.ui.components.settingsSwitchVisualAlpha
import com.songguomusic.app.ui.components.softLiquidDrawableFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsUiPolishTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun dailyShelfStyleDefaultsToPhotoAndPersistsAcrossReopens() = runBlocking {
        assertEquals(SettingsCategory.APPEARANCE, SettingsCategory.forSection("daily-shelf-style"))
        val path = File(folder.root, "daily_shelf.preferences_pb")
        val expected = listOf(false, true, false)
        for ((index, cd) in expected.withIndex()) {
            val job = SupervisorJob()
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { path }
            try {
                val settings = SettingsRepository(store)
                assertEquals(cd, settings.dailyCdShelfEnabled.first())
                if (index == 0) {
                    assertTrue(store.data.first().asMap().isEmpty())
                    val wrongType = stringPreferencesKey("daily_cd_shelf_enabled_v1")
                    store.edit { it[wrongType] = "unknown" }
                    assertFalse(settings.dailyCdShelfEnabled.first())
                    assertEquals("unknown", store.data.first()[wrongType])
                }
                expected.getOrNull(index + 1)?.let { settings.setDailyCdShelfEnabled(it) }
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun defaultNeighborPrefetchIsOneTrack() = runBlocking {
        assertEquals(1, DEFAULT_NEIGHBOR_PREFETCH_COUNT)
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            File(folder.root, "neighbor_default.preferences_pb")
        }
        try {
            val settings = SettingsRepository(store)
            assertEquals(1, settings.neighborPrefetchCount.first())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun displayRefreshRateLabelsAndListeningCategoryTitleMatchSpec() {
        assertEquals(listOf("动态", "全高", "节能"), DisplayRefreshRatePreference.entries.map { it.label })
        assertEquals("动态", DisplayRefreshRatePreference.FOLLOW_DISPLAY.label)
        assertEquals("全高", DisplayRefreshRatePreference.LOCKED_HIGH.label)
        assertEquals("节能", DisplayRefreshRatePreference.POWER_SAVING_60.label)
        assertEquals("聆听藏馆", SettingsCategory.LISTENING.title)
        assertEquals(R.drawable.soft_liquid_backup_export, softLiquidDrawableFor(SoftLiquidGlyph.BACKUP_EXPORT))
        assertEquals(R.drawable.soft_liquid_backup_import, softLiquidDrawableFor(SoftLiquidGlyph.BACKUP_IMPORT))
        assertEquals(R.drawable.soft_liquid_wallpaper, softLiquidDrawableFor(SoftLiquidGlyph.WALLPAPER))
    }

    @Test
    fun backupPasswordCardFlowsContinuouslyFromTopRightIconOrigin() {
        val source = Rect(left = 1136f, top = 510f, right = 1312f, bottom = 686f)
        val target = Rect(left = 48f, top = 510f, right = 1392f, bottom = 1190f)
        val start = computeLyricsSettingsFluidPose(source, target, 0f, 0f, 0f, 0f, closing = false, previewExit = 0f, density = 4f)
        assertEquals(source, start.glassPose.bounds)
        assertEquals(0f, start.glassPose.shellAlpha, 1e-4f)
        assertEquals(1f, start.glyphAlpha, 1e-4f)

        val mid = computeLyricsSettingsFluidPose(source, target, 0.35f, 0.30f, 2.2f, 1.9f, closing = false, previewExit = 0f, density = 4f)
        assertTrue("mid-flight backup card must attach a live GPU SDF liquid neck", mid.glassPose.accountFusion != null)
        assertEquals("top edge stays anchored to backup icon Y during downward pour", source.top, mid.glassPose.bounds.top, 1f)
        assertTrue("mid-flight shell stays 100% solid", mid.glassPose.shellAlpha > 0.99f)

        val settled = computeLyricsSettingsFluidPose(source, target, 1f, 1f, 0f, 0f, closing = false, previewExit = 0f, density = 4f)
        assertEquals(target, settled.glassPose.bounds)
        assertEquals(1f, settled.glassPose.contentAlpha, 1e-4f)
        assertEquals(0f, settled.glyphAlpha, 1e-4f)
    }

    @Test
    fun liquidGlassSwitchPoseIsIdleAtRestAndElasticDuringInteraction() {
        val rest = computeSettingsSwitchThumbPose(
            position = 1f,
            velocity = 0f,
            pressProgress = 0f,
            spatialMotionEnabled = true,
            enabled = true,
        )
        assertEquals(1f, rest.clampedProgress, 1e-4f)
        assertEquals(0f, rest.lensLift, 1e-4f)
        assertEquals(1f, rest.thumbScaleX, 1e-4f)
        assertEquals(1f, rest.thumbScaleY, 1e-4f)
        assertEquals(1f, rest.trackScaleX, 1e-4f)

        val pressed = computeSettingsSwitchThumbPose(
            position = 0f,
            velocity = 0f,
            pressProgress = 1f,
            spatialMotionEnabled = true,
            enabled = true,
        )
        assertEquals(1f, pressed.lensLift, 1e-4f)
        assertTrue("pressed thumb should inflate horizontally", pressed.thumbScaleX > 1.12f)
        assertTrue("pressed thumb should inflate vertically", pressed.thumbScaleY > 1.08f)
        assertTrue("pressed track should breathe subtly", pressed.trackScaleX > 1.01f)

        val fastGlide = computeSettingsSwitchThumbPose(
            position = 0.55f,
            velocity = 8.5f,
            pressProgress = 0f,
            spatialMotionEnabled = true,
            enabled = true,
        )
        assertTrue("fast glide should activate liquid lens", fastGlide.lensLift > 0.8f)
        assertTrue("fast glide should stretch thumb horizontally", fastGlide.thumbScaleX > 1.10f)
        assertTrue("fast glide should conserve volume by compressing Y", fastGlide.thumbScaleY < 0.96f)

        val overshoot = computeSettingsSwitchThumbPose(
            position = 1.08f,
            velocity = 1.2f,
            pressProgress = 0f,
            spatialMotionEnabled = true,
            enabled = true,
        )
        assertEquals(1f, overshoot.clampedProgress, 1e-4f)
        assertEquals(1.08f, overshoot.centerFraction, 1e-4f)

        val reduced = computeSettingsSwitchThumbPose(
            position = 1.08f,
            velocity = 8f,
            pressProgress = 1f,
            spatialMotionEnabled = false,
            enabled = true,
        )
        assertEquals(0f, reduced.lensLift, 1e-4f)
        assertEquals(1f, reduced.thumbScaleX, 1e-4f)
        assertEquals(1f, reduced.thumbScaleY, 1e-4f)
        assertEquals(1f, reduced.centerFraction, 1e-4f)
    }

    @Test
    fun switchDragRubberBandRemainsSmoothAndBounded() {
        assertEquals(0f, rubberBandSwitchDrag(0f), 1e-5f)
        assertEquals(0.45f, rubberBandSwitchDrag(0.45f), 1e-5f)
        assertEquals(1f, rubberBandSwitchDrag(1f), 1e-5f)
        val leftOver = rubberBandSwitchDrag(-0.4f)
        val rightOver = rubberBandSwitchDrag(1.4f)
        assertTrue("left over-drag should be slightly negative and bounded", leftOver < 0f && leftOver > -0.14f)
        assertTrue("right over-drag should exceed 1 and stay bounded", rightOver > 1f && rightOver < 1.14f)
    }

    @Test
    fun settingsSwitchVisualAlphaSeparatesTransientInputLockFromDisabledState() {
        assertEquals(1f, settingsSwitchVisualAlpha(visuallyEnabled = true), 1e-5f)
        assertEquals(0.44f, settingsSwitchVisualAlpha(visuallyEnabled = false), 1e-5f)
    }

    @Test
    fun settingsHierarchySeparatesDesktopLiveAndGroupsChildSubpagesCleanly() {
        // Root keeps 7 compact scannable categories, with Desktop & Live decoupled from Playback.
        assertEquals(7, SettingsCategory.entries.size)
        assertEquals(SettingsCategory.SYSTEM_LIVE, SettingsCategory.forSection("desktop-widgets"))
        assertEquals(SettingsCategory.SYSTEM_LIVE, SettingsCategory.forSection("system-live-lyrics"))
        assertEquals(SettingsCategory.SYSTEM_LIVE, SettingsCategory.forSection("fluid-live-updates"))
        assertEquals(SettingsCategory.UPDATES, SettingsCategory.forSection("app-statement"))
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("audio-fade"))
        assertEquals(SettingsCategory.APPEARANCE, SettingsCategory.forSection("home-background"))

        // Child subpages map cleanly to their parent categories.
        assertEquals(SettingsCategory.PLAYBACK, SettingsSubpage.PLAYBACK_AUDIO.parent)
        assertEquals(SettingsCategory.PLAYBACK, SettingsSubpage.PLAYBACK_BEHAVIOR.parent)
        assertEquals(SettingsCategory.PLAYBACK, SettingsSubpage.PLAYBACK_CACHE.parent)
        assertTrue(SettingsSubpage.PLAYBACK_CACHE.description.contains("混音缓存"))
        assertEquals("0 B · 已关闭", formatFusionCacheStorageDetail(0L, 0))
        assertEquals("12.5 MB · 上限 128 MB", formatFusionCacheStorageDetail((12.5 * 1024 * 1024).toLong(), 128))
        assertEquals(SettingsCategory.APPEARANCE, SettingsSubpage.APPEARANCE_VISUAL.parent)
        assertNull(
            "Home background & font color entry row should omit the leading icon to align with sibling appearance rows",
            SettingsSubpage.APPEARANCE_VISUAL.glyph,
        )
        assertTrue(
            "All other settings subpages should keep their leading icons",
            SettingsSubpage.entries
                .filter { it != SettingsSubpage.APPEARANCE_VISUAL }
                .all { it.glyph != null },
        )
        assertEquals(SettingsCategory.SYSTEM_LIVE, SettingsSubpage.SYSTEM_DESKTOP_WIDGETS.parent)
        assertEquals(SettingsCategory.SYSTEM_LIVE, SettingsSubpage.SYSTEM_FLUID_CLOUD.parent)
        assertEquals(SettingsCategory.UPDATES, SettingsSubpage.UPDATES_STATEMENT.parent)
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("auto-play-on-launch"))
    }

    @Test
    fun autoPlayOnLaunchDefaultsToFalseAndPersists() = runBlocking {
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            File(folder.root, "autoplay_launch.preferences_pb")
        }
        try {
            val settings = SettingsRepository(store)
            assertFalse(settings.autoPlayOnLaunch.first())
            settings.setAutoPlayOnLaunch(true)
            assertTrue(settings.autoPlayOnLaunch.first())
            settings.setAutoPlayOnLaunch(false)
            assertFalse(settings.autoPlayOnLaunch.first())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun autoPlayOnLaunchPolicyGuardsForegroundPauseAndEmptyQueue() {
        // Ready with restored queue in foreground -> auto-play allowed.
        assertTrue(
            shouldAutoPlayOnAppLaunch(
                enabled = true,
                isForegroundActivity = true,
                pausedDuringLaunch = false,
                alreadyPlaying = false,
                hasPendingPlayback = false,
                sessionMetadataReady = true,
                hasRestorableQueue = true,
            ),
        )
        // Still restoring session metadata -> allowed to defer onto StartupPlaybackActions.
        assertTrue(
            shouldAutoPlayOnAppLaunch(
                enabled = true,
                isForegroundActivity = true,
                pausedDuringLaunch = false,
                alreadyPlaying = false,
                hasPendingPlayback = false,
                sessionMetadataReady = false,
                hasRestorableQueue = false,
            ),
        )
        // Disabled -> blocked.
        assertFalse(
            shouldAutoPlayOnAppLaunch(
                enabled = false,
                isForegroundActivity = true,
                pausedDuringLaunch = false,
                alreadyPlaying = false,
                hasPendingPlayback = false,
                sessionMetadataReady = true,
                hasRestorableQueue = true,
            ),
        )
        // Activity already backgrounded -> blocked (never blast audio in pocket).
        assertFalse(
            shouldAutoPlayOnAppLaunch(
                enabled = true,
                isForegroundActivity = false,
                pausedDuringLaunch = false,
                alreadyPlaying = false,
                hasPendingPlayback = false,
                sessionMetadataReady = true,
                hasRestorableQueue = true,
            ),
        )
        // User explicitly paused during launch -> blocked.
        assertFalse(
            shouldAutoPlayOnAppLaunch(
                enabled = true,
                isForegroundActivity = true,
                pausedDuringLaunch = true,
                alreadyPlaying = false,
                hasPendingPlayback = false,
                sessionMetadataReady = true,
                hasRestorableQueue = true,
            ),
        )
        // Already playing or pending user playback -> blocked.
        assertFalse(
            shouldAutoPlayOnAppLaunch(
                enabled = true,
                isForegroundActivity = true,
                pausedDuringLaunch = false,
                alreadyPlaying = true,
                hasPendingPlayback = false,
                sessionMetadataReady = true,
                hasRestorableQueue = true,
            ),
        )
        assertFalse(
            shouldAutoPlayOnAppLaunch(
                enabled = true,
                isForegroundActivity = true,
                pausedDuringLaunch = false,
                alreadyPlaying = false,
                hasPendingPlayback = true,
                sessionMetadataReady = true,
                hasRestorableQueue = true,
            ),
        )
        // Session restored with empty queue -> blocked (no spurious error toast).
        assertFalse(
            shouldAutoPlayOnAppLaunch(
                enabled = true,
                isForegroundActivity = true,
                pausedDuringLaunch = false,
                alreadyPlaying = false,
                hasPendingPlayback = false,
                sessionMetadataReady = true,
                hasRestorableQueue = false,
            ),
        )
    }

    @Test
    fun appIconPlannerEnablesTargetBeforeDisablingPreviousAlias() {
        val entries = com.songguomusic.app.util.AppLauncherIcon.entries
        assertEquals(listOf("白昼松鼠", "暗夜松鼠", "白昼琉璃", "暗夜琉璃"), entries.map { it.title })
        val defaultStates = entries.associateWith {
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        }
        assertEquals(
            com.songguomusic.app.util.AppLauncherIcon.SQUIRREL,
            com.songguomusic.app.util.resolveActiveAppLauncherIcon(defaultStates),
        )
        assertEquals(
            SettingsCategory.APPEARANCE,
            SettingsCategory.forSection("app-icon"),
        )
        // Re-selecting active default needs zero PackageManager writes.
        assertTrue(
            com.songguomusic.app.util.planAppIconComponentUpdates(
                com.songguomusic.app.util.AppLauncherIcon.SQUIRREL,
                defaultStates,
            ).isEmpty(),
        )
        // Switching to inverted dark squirrel enables target FIRST, then disables default alias.
        val toDarkSquirrel = com.songguomusic.app.util.planAppIconComponentUpdates(
            com.songguomusic.app.util.AppLauncherIcon.SQUIRREL_DARK,
            defaultStates,
        )
        assertEquals(2, toDarkSquirrel.size)
        assertEquals(
            com.songguomusic.app.util.AppLauncherIcon.SQUIRREL_DARK to
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            toDarkSquirrel[0],
        )
        assertEquals(
            com.songguomusic.app.util.AppLauncherIcon.SQUIRREL to
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            toDarkSquirrel[1],
        )
        // Switching from 白昼琉璃 to 暗夜琉璃 enables target first, disables previous second.
        val glassStates = defaultStates + mapOf(
            com.songguomusic.app.util.AppLauncherIcon.PINECONE_GLASS to
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            com.songguomusic.app.util.AppLauncherIcon.SQUIRREL to
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        )
        assertEquals(
            com.songguomusic.app.util.AppLauncherIcon.PINECONE_GLASS,
            com.songguomusic.app.util.resolveActiveAppLauncherIcon(glassStates),
        )
        val toDark = com.songguomusic.app.util.planAppIconComponentUpdates(
            com.songguomusic.app.util.AppLauncherIcon.PINECONE_DARK,
            glassStates,
        )
        assertEquals(2, toDark.size)
        assertEquals(
            com.songguomusic.app.util.AppLauncherIcon.PINECONE_DARK to
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            toDark[0],
        )
        assertEquals(
            com.songguomusic.app.util.AppLauncherIcon.PINECONE_GLASS to
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            toDark[1],
        )
    }

    @Test
    fun appIconNotificationResolutionMatchesColorOsAndStandardAndroid() {
        for (icon in com.songguomusic.app.util.AppLauncherIcon.entries) {
            assertEquals(
                icon.mipmapRes,
                com.songguomusic.app.util.resolveNotificationSmallIconRes(icon, isColorOs = true),
            )
            assertEquals(
                icon.notificationSmallIconRes,
                com.songguomusic.app.util.resolveNotificationSmallIconRes(icon, isColorOs = false),
            )
        }
        assertEquals(
            com.songguomusic.app.R.drawable.ic_notif_squirrel,
            com.songguomusic.app.util.AppLauncherIcon.SQUIRREL.notificationSmallIconRes,
        )
        assertEquals(
            com.songguomusic.app.R.drawable.ic_notif_squirrel,
            com.songguomusic.app.util.AppLauncherIcon.SQUIRREL_DARK.notificationSmallIconRes,
        )
        assertEquals(
            com.songguomusic.app.R.drawable.ic_notif_pinecone,
            com.songguomusic.app.util.AppLauncherIcon.PINECONE_GLASS.notificationSmallIconRes,
        )
        assertEquals(
            com.songguomusic.app.R.drawable.ic_notif_pinecone,
            com.songguomusic.app.util.AppLauncherIcon.PINECONE_DARK.notificationSmallIconRes,
        )

        // Two-phase auto-restart planner: Phase 1 enables target only; Phase 2 disables old aliases.
        val defaultStates = com.songguomusic.app.util.AppLauncherIcon.entries.associateWith {
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        }
        assertEquals(
            com.songguomusic.app.util.AppLauncherIcon.PINECONE_DARK to
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            com.songguomusic.app.util.planAppIconEnableTarget(
                com.songguomusic.app.util.AppLauncherIcon.PINECONE_DARK,
                defaultStates,
            ),
        )
        val bothEnabled = defaultStates + mapOf(
            com.songguomusic.app.util.AppLauncherIcon.PINECONE_DARK to
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
        )
        assertEquals(
            listOf(
                com.songguomusic.app.util.AppLauncherIcon.SQUIRREL to
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
            com.songguomusic.app.util.planAppIconDisableOthers(
                com.songguomusic.app.util.AppLauncherIcon.PINECONE_DARK,
                bothEnabled,
            ),
        )
    }
}
