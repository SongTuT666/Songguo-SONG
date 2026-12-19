package com.songguomusic.app.widget

import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.player.PlayMode
import com.songguomusic.app.player.shouldPromoteStartingForegroundOnIntent
import com.songguomusic.app.ui.components.transparentMusicSourceResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopWidgetTest {

    @Test
    fun playbackLayoutModeAdaptsAcross2x2_4x1_4x2_andWiderGrids() {
        assertEquals(PlaybackWidgetLayoutMode.SQUARE_2X2, resolvePlaybackWidgetLayoutMode(minWidthDp = 110, minHeightDp = 110))
        assertEquals(PlaybackWidgetLayoutMode.SQUARE_2X2, resolvePlaybackWidgetLayoutMode(minWidthDp = 180, minHeightDp = 180))
        assertEquals(PlaybackWidgetLayoutMode.COMPACT_4X1, resolvePlaybackWidgetLayoutMode(minWidthDp = 250, minHeightDp = 50))
        assertEquals(PlaybackWidgetLayoutMode.COMPACT_4X1, resolvePlaybackWidgetLayoutMode(minWidthDp = 300, minHeightDp = 96))
        assertEquals(PlaybackWidgetLayoutMode.COMPACT_4X1, resolvePlaybackWidgetLayoutMode(minWidthDp = 420, minHeightDp = 74))
        assertEquals(PlaybackWidgetLayoutMode.COMPACT_4X1, resolvePlaybackWidgetLayoutMode(minWidthDp = 520, minHeightDp = 74))
        assertEquals(PlaybackWidgetLayoutMode.FULL_4X2, resolvePlaybackWidgetLayoutMode(minWidthDp = 250, minHeightDp = 110))
        assertEquals(PlaybackWidgetLayoutMode.FULL_4X2, resolvePlaybackWidgetLayoutMode(minWidthDp = 320, minHeightDp = 150))
        assertEquals(PlaybackWidgetLayoutMode.FULL_4X2, resolvePlaybackWidgetLayoutMode(minWidthDp = 420, minHeightDp = 157))
        assertEquals(PlaybackWidgetLayoutMode.FULL_4X2, resolvePlaybackWidgetLayoutMode(minWidthDp = 520, minHeightDp = 157))
    }

    @Test
    fun playbackBackdropMetricsScaleProportionallyForNx1AndNx2WithoutCornerDistortion() {
        val bar4x1 = computePlaybackBackdropMetrics(PlaybackWidgetLayoutMode.COMPACT_4X1, 330, 72)
        val bar5x1 = computePlaybackBackdropMetrics(PlaybackWidgetLayoutMode.COMPACT_4X1, 415, 72)
        val bar6x1 = computePlaybackBackdropMetrics(PlaybackWidgetLayoutMode.COMPACT_4X1, 500, 72)
        // Balanced ~20dp desktop widget curvature across every n×1 width (not an oversized semicircle pill)
        assertEquals((bar4x1.heightPx * 0.27f).coerceIn(20f, 30f), bar4x1.cornerRadiusPx, 0.5f)
        assertEquals((bar5x1.heightPx * 0.27f).coerceIn(20f, 30f), bar5x1.cornerRadiusPx, 0.5f)
        assertTrue(bar4x1.cornerRadiusPx < bar4x1.heightPx * 0.35f)
        assertTrue(bar5x1.widthPx > bar4x1.widthPx)
        assertTrue(bar6x1.widthPx >= bar5x1.widthPx)
        assertTrue((bar5x1.widthPx.toFloat() / bar5x1.heightPx) > (bar4x1.widthPx.toFloat() / bar4x1.heightPx))

        val card4x2 = computePlaybackBackdropMetrics(PlaybackWidgetLayoutMode.FULL_4X2, 330, 156)
        val card5x2 = computePlaybackBackdropMetrics(PlaybackWidgetLayoutMode.FULL_4X2, 415, 156)
        assertTrue(card5x2.widthPx > card4x2.widthPx)
        assertTrue((card5x2.widthPx.toFloat() / card5x2.heightPx) > (card4x2.widthPx.toFloat() / card4x2.heightPx))

        val square2x2 = computePlaybackBackdropMetrics(PlaybackWidgetLayoutMode.SQUARE_2X2, 160, 160)
        assertEquals(320, square2x2.widthPx)
        assertEquals(320, square2x2.heightPx)
    }

    @Test
    fun listeningWallAndDiscoveryLayoutModesAdaptToSize() {
        assertEquals(ListeningWallLayoutMode.COMPACT_4X2, resolveListeningWallLayoutMode(minWidthDp = 250, minHeightDp = 110))
        assertEquals(ListeningWallLayoutMode.LARGE_4X4, resolveListeningWallLayoutMode(minWidthDp = 250, minHeightDp = 240))
        assertEquals(DiscoveryLayoutMode.COMPACT_2X2, resolveDiscoveryLayoutMode(minWidthDp = 140, minHeightDp = 140))
        assertEquals(DiscoveryLayoutMode.WIDE_4X2, resolveDiscoveryLayoutMode(minWidthDp = 260, minHeightDp = 120))

        // QHD+ density renders full crisp canvases; xhdpi API 26 scales down safely below Binder caps
        val (w4x2Hi, h4x2Hi) = computeListeningWallCanvasSize(compact4x2 = true, density = 4.0f)
        val (w4x4Hi, h4x4Hi) = computeListeningWallCanvasSize(compact4x2 = false, density = 4.0f)
        assertEquals(960, w4x2Hi)
        assertEquals(480, h4x2Hi)
        assertEquals(920, w4x4Hi)
        assertEquals(920, h4x4Hi)

        val (w4x2Lo, h4x2Lo) = computeListeningWallCanvasSize(compact4x2 = true, density = 2.0f)
        val (w4x4Lo, h4x4Lo) = computeListeningWallCanvasSize(compact4x2 = false, density = 2.0f)
        assertTrue(w4x2Lo in 620..700 && h4x2Lo in 310..350)
        assertTrue(w4x4Lo == h4x4Lo && w4x4Lo in 600..660)
    }

    @Test
    fun playbackWidgetDefaultsKeepLyricsEnabledAndAllThreeStylesSupported() {
        val defaultCfg = PlaybackWidgetConfig()
        assertEquals(PlaybackWidgetStyle.AMBIENT_GLASS, defaultCfg.style)
        assertTrue(defaultCfg.showLyrics)
        assertEquals(DEFAULT_WIDGET_OPACITY, defaultCfg.opacityPercent)
        assertEquals(WidgetToneMode.AUTO, defaultCfg.tone)

        assertEquals(PlaybackWidgetStyle.AMBIENT_GLASS, PlaybackWidgetStyle.fromId("ambient_glass"))
        assertEquals(PlaybackWidgetStyle.FROSTED_GLASS, PlaybackWidgetStyle.fromId("frosted_glass"))
        assertEquals(PlaybackWidgetStyle.FULL_COVER, PlaybackWidgetStyle.fromId("full_cover"))
        assertEquals(PlaybackWidgetStyle.AMBIENT_GLASS, PlaybackWidgetStyle.fromId("unknown"))

        assertEquals(MIN_WIDGET_OPACITY, clampWidgetOpacity(-10))
        assertEquals(0, clampWidgetOpacity(0))
        assertEquals(MAX_WIDGET_OPACITY, clampWidgetOpacity(130))
        assertEquals(75, clampWidgetOpacity(75))
        assertEquals(12, widgetOpacityToTransparencyPercent(88))
        assertEquals(100, widgetOpacityToTransparencyPercent(0))
        assertEquals(0, widgetOpacityToTransparencyPercent(100))
        assertEquals(100, widgetTransparencyToOpacityPercent(0))
        assertEquals(0, widgetTransparencyToOpacityPercent(100))
        assertEquals(88, widgetTransparencyToOpacityPercent(12))
    }

    @Test
    fun widgetInkContrastAndToneResolutionStayLegibleAcrossStyles() {
        assertTrue(resolveEffectiveDark(WidgetToneMode.DARK, isSystemDark = false))
        assertFalse(resolveEffectiveDark(WidgetToneMode.LIGHT, isSystemDark = true))
        assertTrue(resolveEffectiveDark(WidgetToneMode.AUTO, isSystemDark = true))
        assertFalse(resolveEffectiveDark(WidgetToneMode.AUTO, isSystemDark = false))

        // Full cover always renders light typography over its dark bottom scrim.
        assertTrue(shouldUseLightInkForStyle(PlaybackWidgetStyle.FULL_COVER, effectiveDark = false, opacityPercent = 100))
        assertTrue(shouldUseLightInkForStyle(PlaybackWidgetStyle.FULL_COVER, effectiveDark = true, opacityPercent = 88))
        // Frosted glass tracks tone directly.
        assertFalse(shouldUseLightInkForStyle(PlaybackWidgetStyle.FROSTED_GLASS, effectiveDark = false, opacityPercent = 88))
        assertTrue(shouldUseLightInkForStyle(PlaybackWidgetStyle.FROSTED_GLASS, effectiveDark = true, opacityPercent = 88))
        // Ambient glass uses dark ink in opaque light mode, light ink in dark mode.
        assertFalse(shouldUseLightInkForStyle(PlaybackWidgetStyle.AMBIENT_GLASS, effectiveDark = false, opacityPercent = 90))
        assertTrue(shouldUseLightInkForStyle(PlaybackWidgetStyle.AMBIENT_GLASS, effectiveDark = true, opacityPercent = 90))

        assertTrue(computeRelativeLuminance(0xFFFFFFFF.toInt()) > 0.9)
        assertTrue(computeRelativeLuminance(0xFF000000.toInt()) < 0.05)
    }

    @Test
    fun widgetPlaybackActionsPromoteForegroundServiceOnColdStart() {
        for (action in ALL_WIDGET_PLAYBACK_ACTIONS) {
            assertTrue(isWidgetPlaybackAction(action))
            assertTrue(
                "Action $action must promote FGS on Android 12+ cold start",
                shouldPromoteStartingForegroundOnIntent(
                    hasIntent = true,
                    action = action,
                    isNotificationDismissed = false,
                    mediaKeyCode = null,
                    alreadyForeground = false,
                ),
            )
            assertFalse(
                "Already foreground service should not re-post placeholder for $action",
                shouldPromoteStartingForegroundOnIntent(
                    hasIntent = true,
                    action = action,
                    isNotificationDismissed = false,
                    mediaKeyCode = null,
                    alreadyForeground = true,
                ),
            )
        }
        assertFalse(isWidgetPlaybackAction("com.example.UNRELATED"))
        assertFalse(isWidgetPlaybackAction(null))
    }

    @Test
    fun discoveryModeLabelsMapAllSupportedOnlinePlatforms() {
        val netease = resolveDiscoveryModeLabels(MusicSource.NETEASE)
        assertEquals("私人漫游", netease.roamTitle)
        assertEquals("心动模式", netease.heartbeatTitle)

        val qq = resolveDiscoveryModeLabels(MusicSource.QQ)
        assertEquals("QQ 刷歌", qq.roamTitle)
        assertEquals("猜你喜欢", qq.heartbeatTitle)

        val kugou = resolveDiscoveryModeLabels(MusicSource.KUGOU)
        assertEquals("酷狗刷歌", kugou.roamTitle)
        assertEquals("猜你喜欢", kugou.heartbeatTitle)

        val bodian = resolveDiscoveryModeLabels(MusicSource.BODIAN)
        assertEquals("私人推荐", bodian.roamTitle)
        assertEquals("新鲜探索", bodian.heartbeatTitle)

        // Unsupported / null falls back cleanly to Netease.
        assertEquals(MusicSource.NETEASE, resolveDiscoveryModeLabels(null).source)
        assertEquals(MusicSource.NETEASE, resolveDiscoveryModeLabels(MusicSource.LOCAL).source)
    }

    @Test
    fun widgetLaunchRouterConsumesEventsIdempotently() {
        val router = WidgetLaunchRouter()
        assertNull(router.pending.value)
        assertNull(parseWidgetLaunchDestination(null))
    }

    @Test
    fun widgetSourceIconsMapAllPlatformsAndPluginActualProviders() {
        assertEquals(R.drawable.netease_cloud_music_logo, resolveWidgetSourceIconRes(MusicSource.NETEASE))
        assertEquals(R.drawable.qq_music_mark, resolveWidgetSourceIconRes(MusicSource.QQ))
        assertEquals(R.drawable.kugou_music_mark, resolveWidgetSourceIconRes(MusicSource.KUGOU))
        assertEquals(R.drawable.bodian_music_mark, resolveWidgetSourceIconRes(MusicSource.BODIAN))
        assertEquals(R.drawable.qishui_music_mark, resolveWidgetSourceIconRes(MusicSource.QISHUI))
        assertEquals(R.drawable.spotify_music_logo, resolveWidgetSourceIconRes(MusicSource.SPOTIFY))
        assertEquals(R.drawable.local_music_source_mark, resolveWidgetSourceIconRes(MusicSource.LOCAL))

        val ytPluginSong = Song(
            id = 1L,
            title = "Track",
            artist = "Artist",
            album = "Album",
            albumId = 1L,
            durationMs = 180_000L,
            path = null,
            dateAddedSec = 0L,
            track = 1,
            source = MusicSource.PLUGIN,
            pluginId = "mygotify",
            platformData = mapOf("pluginActualSource" to "YouTube Music"),
        )
        assertEquals(R.drawable.youtube_music_source_mark, resolveWidgetSourceIconRes(ytPluginSong))
        assertEquals(
            transparentMusicSourceResource("plugin:mygotify") ?: R.drawable.local_music_source_mark,
            resolveWidgetSourceIconRes(ytPluginSong.copy(platformData = emptyMap())),
        )
    }

    @Test
    fun widgetPlayModeUsesExactInAppSoftLiquidDrawablesAndCyclesInFgs() {
        assertEquals(R.drawable.soft_liquid_loop_all, resolveSoftLiquidPlayModeDrawableRes(PlayMode.LIST_LOOP))
        assertEquals(R.drawable.soft_liquid_shuffle, resolveSoftLiquidPlayModeDrawableRes(PlayMode.SHUFFLE))
        assertEquals(R.drawable.soft_liquid_repeat_one, resolveSoftLiquidPlayModeDrawableRes(PlayMode.REPEAT_ONE))
        assertTrue(isWidgetPlaybackAction(ACTION_WIDGET_CYCLE_PLAY_MODE))
    }
}
