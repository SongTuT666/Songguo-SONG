package com.songguomusic.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.widget.RemoteViews
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Podcasts
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.songguomusic.app.DisplayRefreshRateRuntime
import com.songguomusic.app.LocalDisplayRefreshRatePreference
import com.songguomusic.app.R
import com.songguomusic.app.data.prefs.AnimationSpeed
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import com.songguomusic.app.data.prefs.FontColorPreference
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.followDisplayRefreshRate
import com.songguomusic.app.ui.components.GlassBackgroundSurface
import com.songguomusic.app.ui.components.GlassMaterialTheme
import com.songguomusic.app.ui.components.GlassSwitch
import com.songguomusic.app.ui.components.LocalArtworkDiffusion
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalPlaybackGlassOptics
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.ProvideCoverAmbient
import com.songguomusic.app.ui.components.ProvideLiquidGlassMaterial
import com.songguomusic.app.ui.components.SettingsReferenceGlassBackground
import com.songguomusic.app.ui.components.SettingsReferenceGlassColorScheme
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.coverAmbientBase
import com.songguomusic.app.ui.components.coverAmbientHue
import com.songguomusic.app.ui.components.crossfadingCoverAmbientPageBackground
import com.songguomusic.app.ui.components.rememberArtworkGlassColor
import com.songguomusic.app.ui.components.chrome.ChromeMaterialRole
import com.songguomusic.app.ui.components.chrome.ChromeReadySource
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationLens
import com.songguomusic.app.ui.components.chrome.SongChromeQuality
import com.songguomusic.app.ui.components.chrome.chromeReferenceGlass
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.glass.GlassTabItem
import com.songguomusic.app.ui.glass.GlassTuningViewModel
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.glass.rememberDemoGlassShape
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.ReducedBackPreview
import com.songguomusic.app.ui.motion.SongMotionScheme
import com.songguomusic.app.ui.motion.rememberRoundedBackState
import com.songguomusic.app.ui.motion.roundedBackSurface
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.musicarchive.MusicArchiveRepository
import com.songguomusic.app.data.prefs.PlaybackSessionRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.theme.MineradioTheme
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val EXTRA_WIDGET_CONFIGURE_KIND = "com.songguomusic.app.extra.WIDGET_CONFIGURE_KIND"

internal enum class WidgetConfigureKind(val id: String, val title: String) {
    PLAYBACK("playback", "松果SONG"),
    PLAYBACK_BAR("playback_bar", "松果SONG"),
    PLAYBACK_SQUARE("playback_square", "松果SONG"),
    LISTENING_WALL("listening_wall", "时光藏馆"),
    LISTENING_WALL_LARGE("listening_wall_large", "时光藏馆"),
    DISCOVERY("discovery", "发现音乐"),
    DISCOVERY_COMPACT("discovery_compact", "发现音乐");

    val isPlaybackFamily: Boolean
        get() = this == PLAYBACK || this == PLAYBACK_BAR || this == PLAYBACK_SQUARE

    val isWallFamily: Boolean
        get() = this == LISTENING_WALL || this == LISTENING_WALL_LARGE

    val isDiscoveryFamily: Boolean
        get() = this == DISCOVERY || this == DISCOVERY_COMPACT

    fun gridSizeLabel(): String = when (this) {
        PLAYBACK -> "4 × 2"
        PLAYBACK_BAR -> "4 × 1"
        PLAYBACK_SQUARE -> "2 × 2"
        LISTENING_WALL -> "4 × 2"
        LISTENING_WALL_LARGE -> "4 × 4"
        DISCOVERY -> "4 × 2"
        DISCOVERY_COMPACT -> "2 × 2"
    }

    fun providerClass(): Class<*> = when (this) {
        PLAYBACK -> SongPlaybackWidgetProvider::class.java
        PLAYBACK_BAR -> SongPlaybackBarWidgetProvider::class.java
        PLAYBACK_SQUARE -> SongPlaybackSquareWidgetProvider::class.java
        LISTENING_WALL -> SongListeningWallWidgetProvider::class.java
        LISTENING_WALL_LARGE -> SongListeningWallLargeWidgetProvider::class.java
        DISCOVERY -> SongDiscoveryWidgetProvider::class.java
        DISCOVERY_COMPACT -> SongDiscoveryCompactWidgetProvider::class.java
    }

    companion object {
        fun fromId(raw: String?): WidgetConfigureKind? = entries.firstOrNull { it.id == raw }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@AndroidEntryPoint
class WidgetConfigureActivity : ComponentActivity() {

    @Inject lateinit var widgetUpdater: SongWidgetUpdater
    @Inject lateinit var playerController: Lazy<PlayerController>
    @Inject lateinit var sessionRepository: PlaybackSessionRepository
    @Inject lateinit var archiveRepository: MusicArchiveRepository
    @Inject lateinit var settingsRepository: SettingsRepository

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        // Default result is CANCELED if user exits before tapping Apply.
        setResult(RESULT_CANCELED)

        appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        val resolvedKind = resolveWidgetKind(appWidgetId, intent?.getStringExtra(EXTRA_WIDGET_CONFIGURE_KIND))
        val previewOnly = appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID
        val isSystemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        setContent {
            val animationSpeed: AnimationSpeed? by settingsRepository.animationSpeed
                .collectAsStateWithLifecycle(initialValue = null)
            val fontColor: FontColorPreference? by settingsRepository.fontColor
                .collectAsStateWithLifecycle(initialValue = null)
            val displayRefreshRate: DisplayRefreshRatePreference by settingsRepository.displayRefreshRatePreference
                .collectAsStateWithLifecycle(initialValue = DisplayRefreshRatePreference.FOLLOW_DISPLAY)
            SideEffect {
                DisplayRefreshRateRuntime.update(displayRefreshRate)
            }
            val glassViewModel: GlassTuningViewModel = hiltViewModel()
            val glassState by glassViewModel.state.collectAsStateWithLifecycle()
            CompositionLocalProvider(
                LocalDisplayRefreshRatePreference provides displayRefreshRate,
                LocalGlassConfiguration provides glassState.configuration,
                LocalGlassDarkInk provides false,
                LocalPlaybackGlassOptics provides false,
            ) {
                MineradioTheme(
                    animationSpeed = animationSpeed?.multiplier ?: 1f,
                    customFontColorArgb = fontColor?.argb,
                ) {
                    ReducedBackPreview {
                        val backState = rememberRoundedBackState(enabled = true) { finish() }
                        Box(Modifier.fillMaxSize().roundedBackSurface(backState)) {
                            WidgetConfigureScreen(
                                appWidgetId = appWidgetId,
                                kind = resolvedKind,
                                previewOnly = previewOnly,
                                isSystemDark = isSystemDark,
                                initialSong = remember { runCatching { playerController.get().currentSong.value }.getOrNull() },
                                loadPreviewSong = {
                                    runCatching { playerController.get().currentSong.value }.getOrNull()
                                        ?: runCatching { sessionRepository.startupSession.first()?.song }.getOrNull()
                                },
                                loadCoverBitmap = { song ->
                                    song?.let { widgetUpdater.loadArtworkBitmapForPreview(it.albumArtUri, 256) }
                                },
                                loadListeningPreviewCovers = {
                                    loadWidgetStudioListeningCovers(archiveRepository, widgetUpdater)
                                },
                                loadTodayListeningCount = {
                                    loadWidgetStudioTodayStats(archiveRepository)
                                },
                                onSavePlayback = { selectedKind, cfg, song, coverBmp ->
                                    if (!previewOnly) {
                                        WidgetConfigStore.savePlaybackConfig(this@WidgetConfigureActivity, appWidgetId, cfg)
                                        widgetUpdater.requestPlaybackRefresh(intArrayOf(appWidgetId))
                                        completeWithOk()
                                    } else {
                                        WidgetConfigStore.saveDefaultPlaybackConfig(this@WidgetConfigureActivity, cfg)
                                        val previewViews = widgetUpdater.buildPlaybackPinPreview(
                                            kind = selectedKind,
                                            config = cfg,
                                            song = song,
                                            coverBitmap = coverBmp,
                                            isSystemDark = isSystemDark,
                                        )
                                        requestPinWidgetToDesktop(this@WidgetConfigureActivity, selectedKind, previewViews)
                                    }
                                },
                                onSaveListeningWall = { selectedKind, cfg, covers, stats ->
                                    if (!previewOnly) {
                                        WidgetConfigStore.saveListeningWallConfig(this@WidgetConfigureActivity, appWidgetId, cfg)
                                        widgetUpdater.requestListeningWallRefresh(intArrayOf(appWidgetId))
                                        completeWithOk()
                                    } else {
                                        WidgetConfigStore.saveDefaultListeningWallConfig(this@WidgetConfigureActivity, cfg)
                                        val previewViews = widgetUpdater.buildListeningWallPinPreview(
                                            kind = selectedKind,
                                            config = cfg,
                                            covers = covers,
                                            todaySongs = stats.first,
                                            todayMinutes = stats.second,
                                            isSystemDark = isSystemDark,
                                        )
                                        requestPinWidgetToDesktop(this@WidgetConfigureActivity, selectedKind, previewViews)
                                    }
                                },
                                onSaveDiscovery = { selectedKind, cfg, coverBmp ->
                                    if (!previewOnly) {
                                        WidgetConfigStore.saveDiscoveryConfig(this@WidgetConfigureActivity, appWidgetId, cfg)
                                        widgetUpdater.requestDiscoveryRefresh(intArrayOf(appWidgetId))
                                        completeWithOk()
                                    } else {
                                        WidgetConfigStore.saveDefaultDiscoveryConfig(this@WidgetConfigureActivity, cfg)
                                        val previewViews = widgetUpdater.buildDiscoveryPinPreview(
                                            kind = selectedKind,
                                            config = cfg,
                                            coverBitmap = coverBmp,
                                            isSystemDark = isSystemDark,
                                        )
                                        requestPinWidgetToDesktop(this@WidgetConfigureActivity, selectedKind, previewViews)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun resolveWidgetKind(widgetId: Int, explicitKind: String?): WidgetConfigureKind {
        WidgetConfigureKind.fromId(explicitKind)?.let { return it }
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            val manager = AppWidgetManager.getInstance(this)
            val providerName = runCatching {
                manager.getAppWidgetInfo(widgetId)?.provider?.className
            }.getOrNull()
            val opts = runCatching { manager.getAppWidgetOptions(widgetId) }.getOrNull()
            return when {
                providerName?.endsWith("SongListeningWallLargeWidgetProvider") == true ||
                    providerName?.endsWith("SongListeningWallWidgetProvider") == true -> {
                    val defaultH = if (providerName.endsWith("SongListeningWallLargeWidgetProvider")) 280 else 156
                    val minW = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)?.takeIf { it > 0 } ?: 320
                    val minH = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)?.takeIf { it > 0 } ?: defaultH
                    if (resolveListeningWallLayoutMode(minW, minH) == ListeningWallLayoutMode.LARGE_4X4) {
                        WidgetConfigureKind.LISTENING_WALL_LARGE
                    } else {
                        WidgetConfigureKind.LISTENING_WALL
                    }
                }
                providerName?.endsWith("SongDiscoveryCompactWidgetProvider") == true ||
                    providerName?.endsWith("SongDiscoveryWidgetProvider") == true -> {
                    val defaultW = if (providerName.endsWith("SongDiscoveryCompactWidgetProvider")) 160 else 320
                    val minW = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)?.takeIf { it > 0 } ?: defaultW
                    val minH = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)?.takeIf { it > 0 } ?: 156
                    if (resolveDiscoveryLayoutMode(minW, minH) == DiscoveryLayoutMode.COMPACT_2X2) {
                        WidgetConfigureKind.DISCOVERY_COMPACT
                    } else {
                        WidgetConfigureKind.DISCOVERY
                    }
                }
                else -> {
                    val (defaultW, defaultH) = when {
                        providerName?.endsWith("SongPlaybackSquareWidgetProvider") == true -> 160 to 160
                        providerName?.endsWith("SongPlaybackBarWidgetProvider") == true -> 328 to 72
                        else -> 328 to 156
                    }
                    val minW = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)?.takeIf { it > 0 } ?: defaultW
                    val minH = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)?.takeIf { it > 0 } ?: defaultH
                    when (resolvePlaybackWidgetLayoutMode(minW, minH)) {
                        PlaybackWidgetLayoutMode.SQUARE_2X2 -> WidgetConfigureKind.PLAYBACK_SQUARE
                        PlaybackWidgetLayoutMode.COMPACT_4X1 -> WidgetConfigureKind.PLAYBACK_BAR
                        PlaybackWidgetLayoutMode.FULL_4X2 -> WidgetConfigureKind.PLAYBACK
                    }
                }
            }
        }
        return WidgetConfigureKind.PLAYBACK
    }

    private fun completeWithOk() {
        setResult(
            RESULT_OK,
            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
        )
        finish()
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@HiltViewModel
internal class WidgetStudioViewModel @Inject constructor(
    val widgetUpdater: SongWidgetUpdater,
    val playerController: Lazy<PlayerController>,
    val sessionRepository: PlaybackSessionRepository,
    val archiveRepository: MusicArchiveRepository,
) : ViewModel()

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun InAppWidgetStudioRoute(
    kind: WidgetConfigureKind,
    initialSong: Song?,
    onClose: () -> Unit,
    viewModel: WidgetStudioViewModel = hiltViewModel(),
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val isSystemDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    val resolvedInitialSong = remember(initialSong) {
        initialSong ?: runCatching { viewModel.playerController.get().currentSong.value }.getOrNull()
    }
    CompositionLocalProvider(
        LocalGlassDarkInk provides false,
        LocalPlaybackGlassOptics provides false,
    ) {
        WidgetConfigureScreen(
            appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID,
            kind = kind,
            previewOnly = true,
            isSystemDark = isSystemDark,
            initialSong = resolvedInitialSong,
            loadPreviewSong = {
                runCatching { viewModel.playerController.get().currentSong.value }.getOrNull()
                    ?: runCatching { viewModel.sessionRepository.startupSession.first()?.song }.getOrNull()
            },
            loadCoverBitmap = { song ->
                song?.let { viewModel.widgetUpdater.loadArtworkBitmapForPreview(it.albumArtUri, 256) }
            },
            loadListeningPreviewCovers = {
                loadWidgetStudioListeningCovers(viewModel.archiveRepository, viewModel.widgetUpdater)
            },
            loadTodayListeningCount = {
                loadWidgetStudioTodayStats(viewModel.archiveRepository)
            },
            onSavePlayback = { selectedKind, cfg, song, coverBmp ->
                WidgetConfigStore.saveDefaultPlaybackConfig(context, cfg)
                val previewViews = viewModel.widgetUpdater.buildPlaybackPinPreview(
                    kind = selectedKind,
                    config = cfg,
                    song = song,
                    coverBitmap = coverBmp,
                    isSystemDark = isSystemDark,
                )
                requestPinWidgetToDesktop(context, selectedKind, previewViews)
            },
            onSaveListeningWall = { selectedKind, cfg, covers, stats ->
                WidgetConfigStore.saveDefaultListeningWallConfig(context, cfg)
                val previewViews = viewModel.widgetUpdater.buildListeningWallPinPreview(
                    kind = selectedKind,
                    config = cfg,
                    covers = covers,
                    todaySongs = stats.first,
                    todayMinutes = stats.second,
                    isSystemDark = isSystemDark,
                )
                requestPinWidgetToDesktop(context, selectedKind, previewViews)
            },
            onSaveDiscovery = { selectedKind, cfg, coverBmp ->
                WidgetConfigStore.saveDefaultDiscoveryConfig(context, cfg)
                val previewViews = viewModel.widgetUpdater.buildDiscoveryPinPreview(
                    kind = selectedKind,
                    config = cfg,
                    coverBitmap = coverBmp,
                    isSystemDark = isSystemDark,
                )
                requestPinWidgetToDesktop(context, selectedKind, previewViews)
            },
        )
    }
}

private fun requestPinWidgetToDesktop(
    context: Context,
    kind: WidgetConfigureKind,
    previewRemoteViews: RemoteViews? = null,
) {
    val manager = AppWidgetManager.getInstance(context)
    val provider = ComponentName(context, kind.providerClass())
    val pinned = runCatching {
        // Clear any stale Android 15+ generated preview so ColorOS 17's LivePreviewWidgetCell
        // renders our high-DPI Liquid Glass previewImage cleanly instead of hiding OplusWidgetImageView.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            runCatching {
                manager.removeWidgetPreview(provider, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
            }
        }
        if (manager.isRequestPinAppWidgetSupported) {
            val extras = previewRemoteViews?.let { views ->
                Bundle().apply {
                    putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, views)
                }
            }
            manager.requestPinAppWidget(provider, extras, null)
        } else {
            false
        }
    }.getOrDefault(false)
    if (!pinned) {
        Toast.makeText(context, "请在桌面长按空白处添加「${kind.title}」", Toast.LENGTH_LONG).show()
    }
}

private suspend fun loadWidgetStudioListeningCovers(
    archiveRepository: MusicArchiveRepository,
    widgetUpdater: SongWidgetUpdater,
): Map<LocalDate, Bitmap> = withContext(Dispatchers.IO) {
    val today = LocalDate.now()
    val entries = runCatching {
        archiveRepository.calendarCovers(
            month = YearMonth.from(today),
            today = today,
            wall = true,
            prefetchNeighbours = true,
        )
    }.getOrDefault(emptyList())
    val out = LinkedHashMap<LocalDate, Bitmap>()
    for (item in entries.takeLast(35)) {
        val rawUri = item.reference.metadata.coverUri?.takeIf(String::isNotBlank) ?: continue
        val bmp = widgetUpdater.loadArtworkBitmapForPreview(android.net.Uri.parse(rawUri), 224)
        if (bmp != null) out[item.date] = bmp
    }
    out
}

private suspend fun loadWidgetStudioTodayStats(
    archiveRepository: MusicArchiveRepository,
): Pair<Int, Long> = runCatching {
    val day = archiveRepository.day(LocalDate.now(), limit = 1)
    day.totalTrackCount to ((day.recordedListenedMs + day.legacyListenedMs) / 60_000L)
}.getOrDefault(0 to 0L)

@Composable
private fun WidgetConfigureScreen(
    appWidgetId: Int,
    kind: WidgetConfigureKind,
    previewOnly: Boolean,
    isSystemDark: Boolean,
    initialSong: Song?,
    loadPreviewSong: suspend () -> Song?,
    loadCoverBitmap: suspend (Song?) -> Bitmap?,
    loadListeningPreviewCovers: suspend () -> Map<LocalDate, Bitmap>,
    loadTodayListeningCount: suspend () -> Pair<Int, Long>,
    onSavePlayback: (WidgetConfigureKind, PlaybackWidgetConfig, Song?, Bitmap?) -> Unit,
    onSaveListeningWall: (WidgetConfigureKind, ListeningWallWidgetConfig, Map<LocalDate, Bitmap>, Pair<Int, Long>) -> Unit,
    onSaveDiscovery: (WidgetConfigureKind, DiscoveryWidgetConfig, Bitmap?) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val view = LocalView.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val sizeChoices: List<WidgetConfigureKind> = remember(kind, previewOnly) {
        if (!previewOnly) {
            listOf(kind)
        } else {
            when {
                kind.isPlaybackFamily -> listOf(
                    WidgetConfigureKind.PLAYBACK,
                    WidgetConfigureKind.PLAYBACK_BAR,
                    WidgetConfigureKind.PLAYBACK_SQUARE,
                )
                kind.isWallFamily -> listOf(
                    WidgetConfigureKind.LISTENING_WALL,
                    WidgetConfigureKind.LISTENING_WALL_LARGE,
                )
                else -> listOf(
                    WidgetConfigureKind.DISCOVERY,
                    WidgetConfigureKind.DISCOVERY_COMPACT,
                )
            }
        }
    }
    val initialPage = remember(sizeChoices, kind) { sizeChoices.indexOf(kind).coerceAtLeast(0) }
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { sizeChoices.size })
    val activeKind = sizeChoices.getOrElse(pagerState.currentPage) { kind }

    var playbackConfig by remember(appWidgetId) {
        mutableStateOf(
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                WidgetConfigStore.loadPlaybackConfig(context, appWidgetId)
            } else {
                WidgetConfigStore.loadDefaultPlaybackConfig(context)
            },
        )
    }
    var wallConfig by remember(appWidgetId) {
        mutableStateOf(
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                WidgetConfigStore.loadListeningWallConfig(context, appWidgetId)
            } else {
                WidgetConfigStore.loadDefaultListeningWallConfig(context)
            },
        )
    }
    var discoveryConfig by remember(appWidgetId) {
        mutableStateOf(
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                WidgetConfigStore.loadDiscoveryConfig(context, appWidgetId)
            } else {
                WidgetConfigStore.loadDefaultDiscoveryConfig(context)
            },
        )
    }

    var previewSong by remember { mutableStateOf(initialSong) }
    var coverBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var wallCovers by remember { mutableStateOf<Map<LocalDate, Bitmap>>(emptyMap()) }
    var todayStats by remember { mutableStateOf(0 to 0L) }

    LaunchedEffect(sizeChoices) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val manager = AppWidgetManager.getInstance(context)
            sizeChoices.forEach { choice ->
                runCatching {
                    manager.removeWidgetPreview(
                        ComponentName(context, choice.providerClass()),
                        AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN,
                    )
                }
            }
        }
    }

    // Always load the active song so every studio page shares the App's live cover-ambient background.
    LaunchedEffect(kind.isWallFamily) {
        val song = loadPreviewSong()
        if (song != null) previewSong = song
        if (kind.isWallFamily) {
            wallCovers = loadListeningPreviewCovers()
            todayStats = loadTodayListeningCount()
        } else {
            coverBitmap = loadCoverBitmap(song ?: previewSong)
        }
    }

    val ambientColor = rememberArtworkGlassColor(previewSong?.albumArtUri, previewSong?.stableKey ?: kind.title)
    val ambientHue = coverAmbientHue(ambientColor)

    // Silky staggered entrance + interactive Q-bounce pulse & liquid light shimmer on tweak/tap
    val previewEntrance = remember { Animatable(0f) }
    val configEntrance = remember { Animatable(0f) }
    val previewPulse = remember { Animatable(1f) }
    val shimmerSweep = remember { Animatable(-0.5f) }
    val previewTweakKey = remember(playbackConfig.style, playbackConfig.tone, playbackConfig.showLyrics, wallConfig.tone, discoveryConfig.preferredSource, discoveryConfig.tone) {
        Triple(
            "${playbackConfig.style}_${playbackConfig.tone}_${playbackConfig.showLyrics}",
            wallConfig.tone,
            "${discoveryConfig.preferredSource}_${discoveryConfig.tone}",
        )
    }
    var lastTweakKey by remember { mutableStateOf(previewTweakKey) }

    ProvideCoverAmbient(color = ambientColor, enabled = true, artworkUri = previewSong?.albumArtUri) {
        ProvideLiquidGlassMaterial {
            GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
                GlassBackgroundSurface(
                    allowHalfFilterSampling = true,
                    modifier = Modifier
                        .fillMaxSize()
                        .followDisplayRefreshRate(),
                    background = Modifier
                        .background(coverAmbientBase(ambientHue))
                        .crossfadingCoverAmbientPageBackground(ambientHue, LocalArtworkDiffusion.current),
                ) {
                    val pageBackdrop = LocalGlassBackgroundBackdrop.current
                    val motion = LocalSongMotion.current
                    val density = LocalDensity.current
                    val infiniteGlow = rememberInfiniteTransition(label = "widgetPreviewAura")
                    val auraBreath by infiniteGlow.animateFloat(
                        initialValue = 0.86f,
                        targetValue = 1.12f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(durationMillis = 3600, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse,
                        ),
                        label = "widgetAuraBreath",
                    )
                    LaunchedEffect(motion.animationsEnabled) {
                        if (!motion.animationsEnabled) {
                            previewEntrance.snapTo(1f)
                            configEntrance.snapTo(1f)
                        } else {
                            launch {
                                previewEntrance.animateTo(
                                    targetValue = 1f,
                                    animationSpec = motion.spatialSpring(dampingRatio = 0.72f, stiffness = 340f),
                                )
                            }
                            launch {
                                kotlinx.coroutines.delay(50)
                                configEntrance.animateTo(
                                    targetValue = 1f,
                                    animationSpec = motion.spatialSpring(dampingRatio = 0.76f, stiffness = 360f),
                                )
                            }
                        }
                    }
                    LaunchedEffect(previewTweakKey) {
                        if (lastTweakKey != previewTweakKey) {
                            lastTweakKey = previewTweakKey
                            if (motion.animationsEnabled) {
                                launch {
                                    previewPulse.snapTo(1f)
                                    previewPulse.animateTo(
                                        1.028f,
                                        tween(durationMillis = 90, easing = FastOutSlowInEasing),
                                    )
                                    previewPulse.animateTo(
                                        1f,
                                        motion.spatialSpring(dampingRatio = 0.52f, stiffness = 440f),
                                    )
                                }
                                launch {
                                    shimmerSweep.snapTo(-0.35f)
                                    shimmerSweep.animateTo(
                                        1.35f,
                                        tween(durationMillis = 460, easing = FastOutSlowInEasing),
                                    )
                                }
                            }
                        }
                    }
                    ProvideSongChromePlaybackMaterial(
                        source = pageBackdrop,
                        dark = true,
                        reducedMotion = !motion.animationsEnabled,
                    ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding(),
                    ) {
                        // Minimal top-left page title only (no back/close button, no subtitle).
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = PageCardMetrics.HorizontalPadding + 4.dp,
                                    end = PageCardMetrics.HorizontalPadding,
                                    top = 16.dp,
                                    bottom = 8.dp,
                                ),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = kind.title,
                                color = Color.White,
                                fontSize = PageHeaderMetrics.PageTitleSize,
                                lineHeight = PageHeaderMetrics.PageTitleLineHeight,
                                fontWeight = PageHeaderMetrics.TitleWeight,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            // Direct floating widget preview carousel with dynamic Q-bounce height, 3D tilt & ambient halo.
                            BoxWithConstraints(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp, bottom = 2.dp)
                                    .graphicsLayer {
                                        val p = previewEntrance.value
                                        alpha = p.coerceIn(0f, 1f)
                                        translationY = (1f - p) * 20.dp.toPx()
                                        val s = lerp(0.93f, 1f, p)
                                        scaleX = s
                                        scaleY = s
                                    },
                            ) {
                                    val pageWidthDp = (maxWidth - PageCardMetrics.HorizontalPadding * 2).coerceAtLeast(240.dp)
                                    val rawTargetPreviewHeight by remember(sizeChoices, pagerState, pageWidthDp) {
                                        derivedStateOf {
                                            val page = pagerState.currentPage.coerceIn(0, sizeChoices.lastIndex)
                                            val offset = pagerState.currentPageOffsetFraction
                                            val currH = sizeChoices[page].previewSlotHeightDp(pageWidthDp)
                                            val neighborIdx = (page + if (offset >= 0f) 1 else -1).coerceIn(0, sizeChoices.lastIndex)
                                            val nextH = sizeChoices[neighborIdx].previewSlotHeightDp(pageWidthDp)
                                            lerp(currH, nextH, abs(offset).coerceIn(0f, 1f)).dp
                                        }
                                    }
                                    val animatedPreviewHeight by animateDpAsState(
                                        targetValue = rawTargetPreviewHeight,
                                        animationSpec = motion.spatialSpring(dampingRatio = 0.64f, stiffness = 340f),
                                        label = "widgetPreviewSlotHeight",
                                    )
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        // Breathing artwork-tinted ambient halo floating softly behind the widget stage
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(0.86f)
                                                .height((animatedPreviewHeight + 28.dp).coerceAtLeast(110.dp))
                                                .graphicsLayer {
                                                    val s = if (motion.animationsEnabled) auraBreath else 1f
                                                    scaleX = s
                                                    scaleY = s
                                                    alpha = 0.34f
                                                }
                                                .background(
                                                    Brush.radialGradient(
                                                        listOf(
                                                            ambientColor.copy(alpha = 0.72f),
                                                            ambientColor.copy(alpha = 0.22f),
                                                            Color.Transparent,
                                                        ),
                                                    ),
                                                ),
                                        )
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            HorizontalPager(
                                                state = pagerState,
                                                userScrollEnabled = sizeChoices.size > 1,
                                                contentPadding = PaddingValues(horizontal = PageCardMetrics.HorizontalPadding),
                                                pageSpacing = 14.dp,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(animatedPreviewHeight),
                                            ) { page ->
                                                val itemKind = sizeChoices[page]
                                                val isCurrentPage = page == pagerState.currentPage
                                                val cardInteraction = remember { MutableInteractionSource() }
                                                val cardPressed by cardInteraction.collectIsPressedAsState()
                                                val pressScale by animateFloatAsState(
                                                    targetValue = if (cardPressed && isCurrentPage) 0.955f else 1f,
                                                    animationSpec = motion.spatialSpring(dampingRatio = 0.56f, stiffness = 520f),
                                                    label = "widgetPreviewTapScale",
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .wrapContentHeight(align = Alignment.CenterVertically, unbounded = true)
                                                        .graphicsLayer {
                                                            val signedOffset = ((pagerState.currentPage - page) +
                                                                pagerState.currentPageOffsetFraction).coerceIn(-1f, 1f)
                                                            val absOffset = abs(signedOffset)
                                                            val pulse = if (isCurrentPage) previewPulse.value else 1f
                                                            val scale = lerp(1f, 0.84f, absOffset) * pressScale * pulse
                                                            scaleX = scale
                                                            scaleY = scale
                                                            rotationY = if (motion.animationsEnabled) signedOffset * 11f else 0f
                                                            cameraDistance = 14f * density.density
                                                            alpha = lerp(1f, 0.44f, absOffset)
                                                        },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    val previewCorner = rememberSystemWidgetCornerRadiusDp()
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(previewCorner))
                                                            .drawWithContent {
                                                                drawContent()
                                                                val sweep = shimmerSweep.value
                                                                if (isCurrentPage && sweep > -0.30f && sweep < 1.30f) {
                                                                    val bandW = size.width * 0.42f
                                                                    val cx = size.width * sweep
                                                                    drawRect(
                                                                        brush = Brush.linearGradient(
                                                                            colors = listOf(
                                                                                Color.Transparent,
                                                                                Color.White.copy(alpha = 0.24f),
                                                                                Color.Transparent,
                                                                            ),
                                                                            start = Offset(cx - bandW, 0f),
                                                                            end = Offset(cx + bandW, size.height),
                                                                        ),
                                                                    )
                                                                }
                                                            }
                                                            .clickable(
                                                                interactionSource = cardInteraction,
                                                                indication = null,
                                                                enabled = isCurrentPage,
                                                                role = Role.Button,
                                                                onClickLabel = if (previewOnly) "添加到桌面" else "完成应用",
                                                            ) {
                                                                if (!view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
                                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                                }
                                                                if (motion.animationsEnabled) {
                                                                    scope.launch {
                                                                        shimmerSweep.snapTo(-0.35f)
                                                                        shimmerSweep.animateTo(
                                                                            1.35f,
                                                                            tween(durationMillis = 380, easing = FastOutSlowInEasing),
                                                                        )
                                                                    }
                                                                }
                                                                when {
                                                                    itemKind.isPlaybackFamily -> onSavePlayback(
                                                                        itemKind,
                                                                        playbackConfig,
                                                                        previewSong,
                                                                        coverBitmap,
                                                                    )
                                                                    itemKind.isWallFamily -> onSaveListeningWall(
                                                                        itemKind,
                                                                        wallConfig,
                                                                        wallCovers,
                                                                        todayStats,
                                                                    )
                                                                    else -> onSaveDiscovery(
                                                                        itemKind,
                                                                        discoveryConfig,
                                                                        coverBitmap,
                                                                    )
                                                                }
                                                            },
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        when (itemKind) {
                                                            WidgetConfigureKind.PLAYBACK -> {
                                                                PlaybackWidgetLivePreview(
                                                                    config = playbackConfig,
                                                                    isSystemDark = isSystemDark,
                                                                    song = previewSong,
                                                                    coverBitmap = coverBitmap,
                                                                )
                                                            }
                                                            WidgetConfigureKind.PLAYBACK_BAR -> {
                                                                PlaybackBarWidgetLivePreview(
                                                                    config = playbackConfig,
                                                                    isSystemDark = isSystemDark,
                                                                    song = previewSong,
                                                                    coverBitmap = coverBitmap,
                                                                )
                                                            }
                                                            WidgetConfigureKind.PLAYBACK_SQUARE -> {
                                                                PlaybackSquareWidgetLivePreview(
                                                                    config = playbackConfig,
                                                                    isSystemDark = isSystemDark,
                                                                    song = previewSong,
                                                                    coverBitmap = coverBitmap,
                                                                )
                                                            }
                                                            WidgetConfigureKind.LISTENING_WALL, WidgetConfigureKind.LISTENING_WALL_LARGE -> {
                                                                ListeningWallLivePreview(
                                                                    config = wallConfig,
                                                                    compact4x2 = itemKind == WidgetConfigureKind.LISTENING_WALL,
                                                                    isSystemDark = isSystemDark,
                                                                    covers = wallCovers,
                                                                    todaySongs = todayStats.first,
                                                                    todayMinutes = todayStats.second,
                                                                )
                                                            }
                                                            WidgetConfigureKind.DISCOVERY, WidgetConfigureKind.DISCOVERY_COMPACT -> {
                                                                DiscoveryWidgetLivePreview(
                                                                    config = discoveryConfig,
                                                                    compact2x2 = itemKind == WidgetConfigureKind.DISCOVERY_COMPACT,
                                                                    isSystemDark = isSystemDark,
                                                                    coverBitmap = coverBitmap,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }

                                            if (sizeChoices.size > 1) {
                                                Spacer(Modifier.height(10.dp))
                                                WidgetPreviewPageIndicator(
                                                    count = sizeChoices.size,
                                                    selectedIndex = pagerState.currentPage,
                                                    onSelect = { index ->
                                                        scope.launch { pagerState.animateScrollToPage(index) }
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }

                                // Unified single Liquid Glass configuration card with staggered glide entrance & Q-bounce rows
                                val rowExpandEnter = expandVertically(
                                    animationSpec = motion.spatialSpring(dampingRatio = 0.66f, stiffness = 360f),
                                    expandFrom = Alignment.Top,
                                ) + fadeIn(animationSpec = motion.optical(durationMillis = 190))
                                val rowShrinkExit = shrinkVertically(
                                    animationSpec = motion.spatialSpring(dampingRatio = 0.72f, stiffness = 400f),
                                    shrinkTowards = Alignment.Top,
                                ) + fadeOut(animationSpec = motion.optical(durationMillis = 130))

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = PageCardMetrics.HorizontalPadding)
                                        .graphicsLayer {
                                            val c = configEntrance.value
                                            alpha = c.coerceIn(0f, 1f)
                                            translationY = (1f - c) * 24.dp.toPx()
                                        },
                                ) {
                                    GlassConfigSectionCard(verticalPadding = 6.dp, spacing = 0.dp) {
                                        when {
                                            kind.isPlaybackFamily -> {
                                                val showStyleRow = activeKind != WidgetConfigureKind.PLAYBACK_SQUARE
                                                val showToneRow = showStyleRow && playbackConfig.style != PlaybackWidgetStyle.FULL_COVER
                                                AnimatedVisibility(
                                                    visible = showStyleRow,
                                                    enter = rowExpandEnter,
                                                    exit = rowShrinkExit,
                                                ) {
                                                    Column {
                                                        WidgetStyleConfigRow(
                                                            style = playbackConfig.style,
                                                            onStyleChange = { playbackConfig = playbackConfig.copy(style = it) },
                                                        )
                                                        WidgetGlassDivider()
                                                    }
                                                }
                                                WidgetLyricsToggleRow(
                                                    checked = playbackConfig.showLyrics,
                                                    onCheckedChange = { playbackConfig = playbackConfig.copy(showLyrics = it) },
                                                )
                                                AnimatedVisibility(
                                                    visible = showToneRow,
                                                    enter = rowExpandEnter,
                                                    exit = rowShrinkExit,
                                                ) {
                                                    Column {
                                                        WidgetGlassDivider()
                                                        WidgetToneConfigRow(
                                                            tone = playbackConfig.tone,
                                                            onToneChange = { playbackConfig = playbackConfig.copy(tone = it) },
                                                        )
                                                    }
                                                }
                                                WidgetGlassDivider()
                                                WidgetTransparencyConfigRow(
                                                    opacityPercent = playbackConfig.opacityPercent,
                                                    onOpacityChange = { playbackConfig = playbackConfig.copy(opacityPercent = it) },
                                                )
                                            }

                                            kind.isWallFamily -> {
                                                WidgetToneConfigRow(
                                                    tone = wallConfig.tone,
                                                    onToneChange = { wallConfig = wallConfig.copy(tone = it) },
                                                )
                                                WidgetGlassDivider()
                                                WidgetTransparencyConfigRow(
                                                    opacityPercent = wallConfig.opacityPercent,
                                                    onOpacityChange = { wallConfig = wallConfig.copy(opacityPercent = it) },
                                                )
                                            }

                                            else -> {
                                                WidgetDiscoveryPlatformRow(
                                                    preferredSource = discoveryConfig.preferredSource,
                                                    onSourceChange = { discoveryConfig = discoveryConfig.copy(preferredSource = it) },
                                                )
                                                WidgetGlassDivider()
                                                WidgetToneConfigRow(
                                                    tone = discoveryConfig.tone,
                                                    onToneChange = { discoveryConfig = discoveryConfig.copy(tone = it) },
                                                )
                                                WidgetGlassDivider()
                                                WidgetTransparencyConfigRow(
                                                    opacityPercent = discoveryConfig.opacityPercent,
                                                    onOpacityChange = { discoveryConfig = discoveryConfig.copy(opacityPercent = it) },
                                                )
                                            }
                                        }
                                    }
                                }

                                Text(
                                    text = if (previewOnly) {
                                        "${activeKind.gridSizeLabel()} · 轻点上方卡片添加到桌面"
                                    } else {
                                        "${activeKind.gridSizeLabel()} · 轻点上方卡片完成应用"
                                    },
                                    color = Color.White.copy(alpha = 0.48f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Normal,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .graphicsLayer {
                                            alpha = configEntrance.value.coerceIn(0f, 1f)
                                        }
                                        .padding(top = 4.dp),
                                )

                            Spacer(Modifier.height(22.dp))
                        }
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetPreviewPageIndicator(
    count: Int,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val motion = LocalSongMotion.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { index ->
            val selected = index == selectedIndex
            val width by animateDpAsState(
                targetValue = if (selected) 18.dp else 6.dp,
                animationSpec = motion.spatialSpring(dampingRatio = 0.72f, stiffness = 520f),
                label = "widgetIndicatorWidth",
            )
            val color by animateColorAsState(
                targetValue = if (selected) Color.White.copy(alpha = 0.90f) else Color.White.copy(alpha = 0.28f),
                animationSpec = motion.color(),
                label = "widgetIndicatorColor",
            )
            Box(
                modifier = Modifier
                    .height(6.dp)
                    .width(width)
                    .clip(CircleShape)
                    .background(color)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onSelect(index) },
            )
        }
    }
}

private fun WidgetConfigureKind.previewSlotHeightDp(pageWidthDp: Dp): Float = when (this) {
    WidgetConfigureKind.PLAYBACK -> (pageWidthDp.value / 2.02f) + 12f
    WidgetConfigureKind.PLAYBACK_BAR -> 84f
    WidgetConfigureKind.PLAYBACK_SQUARE -> (pageWidthDp.value * 0.50f) + 12f
    WidgetConfigureKind.LISTENING_WALL -> (pageWidthDp.value / 2.0f) + 12f
    WidgetConfigureKind.LISTENING_WALL_LARGE -> pageWidthDp.value + 12f
    WidgetConfigureKind.DISCOVERY -> (pageWidthDp.value / 2.0f) + 12f
    WidgetConfigureKind.DISCOVERY_COMPACT -> (pageWidthDp.value * 0.50f) + 12f
}

@Composable
private fun rememberSystemWidgetCornerRadiusDp(): Dp {
    val context = androidx.compose.ui.platform.LocalContext.current
    val density = LocalDensity.current
    return remember(context, density) {
        val rawDp = runCatching {
            context.resources.getDimension(R.dimen.widget_corner_radius) / density.density
        }.getOrDefault(24f)
        rawDp.coerceIn(16f, 30f).dp
    }
}

private fun Modifier.widgetPreviewGlassRim(
    corner: Dp,
    useLightInk: Boolean,
    opacityPercent: Int,
): Modifier {
    val rimFade = (clampWidgetOpacity(opacityPercent) / 18f).coerceIn(0f, 1f)
    if (rimFade <= 0.01f) return this
    val topAlpha = (if (useLightInk) 0.34f else 0.72f) * rimFade
    val bottomAlpha = (if (useLightInk) 0.16f else 0.24f) * rimFade
    return this.border(
        width = 0.85.dp,
        brush = Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = topAlpha),
                Color.White.copy(alpha = (topAlpha + bottomAlpha) * 0.36f),
                Color.White.copy(alpha = bottomAlpha),
            ),
        ),
        shape = RoundedCornerShape(corner),
    )
}

private fun PlaybackWidgetStyle.shortOptionLabel(): String = when (this) {
    PlaybackWidgetStyle.AMBIENT_GLASS -> "流光"
    PlaybackWidgetStyle.FROSTED_GLASS -> "清透"
    PlaybackWidgetStyle.FULL_COVER -> "封面"
}

private fun preservesSoftLiquidPearl(tint: Color): Boolean =
    tint.red >= 0.94f && tint.green >= 0.92f && tint.blue >= 0.88f

@Composable
private fun SoftLiquidWidgetDrawableIcon(
    resId: Int,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Image(
        painter = painterResource(resId),
        contentDescription = null,
        modifier = modifier.alpha(tint.alpha.coerceIn(0f, 1f)),
        contentScale = ContentScale.Fit,
        colorFilter = if (preservesSoftLiquidPearl(tint)) {
            null
        } else {
            ColorFilter.tint(color = tint, blendMode = BlendMode.Modulate)
        },
    )
}

@Composable
private fun WidgetGlassDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(Color.White.copy(alpha = 0.10f)),
    )
}

@Composable
private fun PlaybackBarWidgetLivePreview(
    config: PlaybackWidgetConfig,
    isSystemDark: Boolean,
    song: Song?,
    coverBitmap: Bitmap?,
) {
    val cardCorner = rememberSystemWidgetCornerRadiusDp()
    val rendered = remember(config, isSystemDark, coverBitmap) {
        WidgetCanvasRenderer.renderPlaybackCardBackdrop(
            widthPx = 600,
            heightPx = 132,
            cornerRadiusPx = 0f,
            style = config.style,
            coverBitmap = coverBitmap,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
            clipAndDrawRim = false,
        )
    }
    val roundedCover = remember(coverBitmap, rendered.useLightInk) {
        WidgetCanvasRenderer.renderRoundedCover(coverBitmap, 180, 32f, rendered.useLightInk)
    }
    val primaryColor = Color(rendered.primaryTextColor)
    val secondaryColor = Color(rendered.secondaryTextColor)
    val lyricColor = Color(rendered.lyricTextColor)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp)
            .clip(RoundedCornerShape(cardCorner))
            .widgetPreviewGlassRim(cardCorner, rendered.useLightInk, config.opacityPercent),
    ) {
        Image(
            bitmap = rendered.bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize(),
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 12.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (config.style != PlaybackWidgetStyle.FULL_COVER) {
                Image(
                    bitmap = roundedCover.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(11.dp)),
                )
                Spacer(Modifier.width(11.dp))
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 6.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = song?.title ?: "松果 SONG",
                        color = primaryColor,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier
                            .weight(1f)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                initialDelayMillis = 700,
                                repeatDelayMillis = 2200,
                                velocity = 30.dp,
                            ),
                    )
                    Spacer(Modifier.width(5.dp))
                    Image(
                        painter = painterResource(resolveWidgetSourceIconRes(song)),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = if (config.showLyrics) "文字有稳定的排版，光有真实的歌声" else (song?.displayArtist ?: "轻触打开播放页"),
                    color = if (config.showLyrics) lyricColor else secondaryColor,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                    SoftLiquidIcon(SoftLiquidGlyph.PREVIOUS, tint = SoftLiquidPearlWhite, modifier = Modifier.size(22.dp))
                }
                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                    SoftLiquidIcon(SoftLiquidGlyph.PLAY, tint = SoftLiquidPearlWhite, modifier = Modifier.size(24.dp))
                }
                Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                    SoftLiquidIcon(SoftLiquidGlyph.NEXT, tint = SoftLiquidPearlWhite, modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

@Composable
private fun PlaybackSquareWidgetLivePreview(
    config: PlaybackWidgetConfig,
    isSystemDark: Boolean,
    song: Song?,
    coverBitmap: Bitmap?,
) {
    val cardCorner = rememberSystemWidgetCornerRadiusDp()
    val rendered = remember(config.opacityPercent, isSystemDark, coverBitmap) {
        WidgetCanvasRenderer.renderPlaybackCardBackdrop(
            widthPx = 480,
            heightPx = 480,
            cornerRadiusPx = 0f,
            style = PlaybackWidgetStyle.FULL_COVER,
            coverBitmap = coverBitmap,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
            bottomAnchoredOverlay = true,
            clipAndDrawRim = false,
        )
    }

    Box(
        modifier = Modifier
            .fillMaxWidth(0.50f)
            .aspectRatio(1.0f)
            .clip(RoundedCornerShape(cardCorner))
            .widgetPreviewGlassRim(cardCorner, useLightInk = true, opacityPercent = config.opacityPercent),
    ) {
        Image(
            bitmap = rendered.bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 13.dp, top = 13.dp, end = 13.dp, bottom = 11.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top Stack: Title + Source Icon -> Artist -> Dedicated Live Lyric (no pinecone mark)
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = song?.title ?: "松果 SONG",
                        color = Color.White,
                        fontSize = 15.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier
                            .weight(1f)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                initialDelayMillis = 700,
                                repeatDelayMillis = 2200,
                                velocity = 30.dp,
                            ),
                    )
                    Spacer(Modifier.width(6.dp))
                    Image(
                        painter = painterResource(resolveWidgetSourceIconRes(song)),
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Text(
                    text = song?.displayArtist ?: "轻触打开播放页",
                    color = Color.White.copy(alpha = 0.84f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
                if (config.showLyrics) {
                    Text(
                        text = "文字有稳定的排版，光有真实的歌声",
                        color = Color(0xF2E4F4FF),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            // Bottom 3 Refined Harmonious Controls: Previous / Play / Next
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    SoftLiquidIcon(SoftLiquidGlyph.PREVIOUS, tint = SoftLiquidPearlWhite, modifier = Modifier.size(20.dp))
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    SoftLiquidIcon(SoftLiquidGlyph.PLAY, tint = SoftLiquidPearlWhite, modifier = Modifier.size(20.dp))
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    SoftLiquidIcon(SoftLiquidGlyph.NEXT, tint = SoftLiquidPearlWhite, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun PlaybackWidgetLivePreview(
    config: PlaybackWidgetConfig,
    isSystemDark: Boolean,
    song: Song?,
    coverBitmap: Bitmap?,
) {
    val cardCorner = rememberSystemWidgetCornerRadiusDp()
    val rendered = remember(config, isSystemDark, coverBitmap) {
        WidgetCanvasRenderer.renderPlaybackCardBackdrop(
            widthPx = 560,
            heightPx = 280,
            cornerRadiusPx = 0f,
            style = config.style,
            coverBitmap = coverBitmap,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
            clipAndDrawRim = false,
        )
    }
    val roundedCover = remember(coverBitmap, rendered.useLightInk) {
        WidgetCanvasRenderer.renderRoundedCover(coverBitmap, 220, 40f, rendered.useLightInk)
    }
    val primaryColor = Color(rendered.primaryTextColor)
    val secondaryColor = Color(rendered.secondaryTextColor)
    val lyricColor = Color(rendered.lyricTextColor)
    // Keep exact in-app Soft Liquid icon colors (luminous Pearl White + #FF7085 Coral Rose)
    val softTransportTint = SoftLiquidPearlWhite
    val softRestingTint = SoftLiquidPearlWhite.copy(alpha = 0.72f)
    val softActiveTint = Color(0xFFFF7085)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(2.02f)
            .clip(RoundedCornerShape(cardCorner))
            .widgetPreviewGlassRim(cardCorner, rendered.useLightInk, config.opacityPercent),
    ) {
        Image(
            bitmap = rendered.bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 15.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                if (config.style != PlaybackWidgetStyle.FULL_COVER) {
                    Image(
                        bitmap = roundedCover.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(68.dp)
                            .clip(RoundedCornerShape(14.dp)),
                    )
                    Spacer(Modifier.width(13.dp))
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .height(68.dp),
                    verticalArrangement = Arrangement.Top,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = song?.title ?: "松果 SONG",
                            color = primaryColor,
                            fontSize = 15.5.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier
                                .weight(1f)
                                .basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    initialDelayMillis = 700,
                                    repeatDelayMillis = 2200,
                                    velocity = 30.dp,
                                ),
                        )
                        Spacer(Modifier.width(8.dp))
                        Image(
                            painter = painterResource(resolveWidgetSourceIconRes(song)),
                            contentDescription = null,
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .size(17.dp),
                        )
                    }
                    Text(
                        text = song?.displayArtist ?: "轻触打开播放页",
                        color = secondaryColor,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(top = 3.dp)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                initialDelayMillis = 700,
                                repeatDelayMillis = 2200,
                                velocity = 30.dp,
                            ),
                    )
                    if (config.showLyrics) {
                        Text(
                            text = "文字有稳定的排版，光有真实的歌声",
                            color = lyricColor,
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 7.dp),
                        )
                    }
                }
            }

            // Bottom Bar: Hollow Iridescent Pinecone Logo + 5 Uniform-Size Aligned SoftLiquid Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(R.drawable.song_widget_pinecone_mark),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(start = 3.dp, end = 10.dp)
                        .size(27.dp),
                )
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        SoftLiquidIcon(SoftLiquidGlyph.LOOP_ALL, tint = softRestingTint, modifier = Modifier.size(23.dp))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        SoftLiquidIcon(SoftLiquidGlyph.PREVIOUS, tint = softTransportTint, modifier = Modifier.size(23.dp))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        SoftLiquidIcon(SoftLiquidGlyph.PLAY, tint = softTransportTint, modifier = Modifier.size(23.dp))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        SoftLiquidIcon(SoftLiquidGlyph.NEXT, tint = softTransportTint, modifier = Modifier.size(23.dp))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        SoftLiquidIcon(SoftLiquidGlyph.FAVORITE_FILLED, tint = softActiveTint, modifier = Modifier.size(23.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ListeningWallLivePreview(
    config: ListeningWallWidgetConfig,
    compact4x2: Boolean,
    isSystemDark: Boolean,
    covers: Map<LocalDate, Bitmap>,
    todaySongs: Int,
    todayMinutes: Long,
) {
    val cardCorner = rememberSystemWidgetCornerRadiusDp()
    val today = remember { LocalDate.now() }
    val surface = remember(config, compact4x2, isSystemDark, covers) {
        WidgetCanvasRenderer.renderListeningWallCard(
            widthPx = if (compact4x2) 960 else 920,
            heightPx = if (compact4x2) 480 else 920,
            cornerRadiusPx = 0f,
            compact4x2 = compact4x2,
            today = today,
            dayCovers = covers,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
            clipAndDrawRim = false,
        )
    }
    val dateStr = remember(today) { today.format(DateTimeFormatter.ofPattern("M月d日", Locale.CHINA)) }
    if (compact4x2) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2.0f)
                .clip(RoundedCornerShape(cardCorner))
                .widgetPreviewGlassRim(cardCorner, surface.useLightInk, config.opacityPercent),
        ) {
            Image(
                bitmap = surface.bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(43f)) {
                    Text(
                        text = dateStr,
                        color = Color(surface.primaryTextColor),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "$todaySongs 首",
                        color = Color(surface.primaryTextColor),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    Text(
                        text = "$todayMinutes 分钟",
                        color = Color(surface.secondaryTextColor),
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                Spacer(Modifier.weight(57f))
            }
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1.0f)
                .clip(RoundedCornerShape(cardCorner))
                .widgetPreviewGlassRim(cardCorner, surface.useLightInk, config.opacityPercent),
        ) {
            Image(
                bitmap = surface.bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = dateStr,
                    color = Color(surface.primaryTextColor),
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "$todaySongs 首  $todayMinutes 分钟",
                    color = Color(surface.secondaryTextColor),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun DiscoveryWidgetLivePreview(
    config: DiscoveryWidgetConfig,
    compact2x2: Boolean,
    isSystemDark: Boolean,
    coverBitmap: Bitmap?,
) {
    val cardCorner = rememberSystemWidgetCornerRadiusDp()
    val labels = remember(config.preferredSource) { resolveDiscoveryModeLabels(config.preferredSource) }
    val surface = remember(config, compact2x2, isSystemDark, coverBitmap) {
        WidgetCanvasRenderer.renderPlaybackCardBackdrop(
            widthPx = if (compact2x2) 480 else 640,
            heightPx = if (compact2x2) 480 else 320,
            cornerRadiusPx = 0f,
            style = PlaybackWidgetStyle.FROSTED_GLASS,
            coverBitmap = coverBitmap,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
            clipAndDrawRim = false,
        )
    }
    if (compact2x2) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.50f)
                .aspectRatio(1.0f)
                .clip(RoundedCornerShape(cardCorner))
                .widgetPreviewGlassRim(cardCorner, surface.useLightInk, config.opacityPercent),
        ) {
            Image(
                bitmap = surface.bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(11.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "发现音乐",
                        color = Color(surface.primaryTextColor),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Image(
                        painter = painterResource(resolveWidgetSourceIconRes(labels.source)),
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFF3A5B86), Color(0xFF21314B))))
                        .border(0.75.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(labels.dailyTitle, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CompactPreviewTile(
                        icon = Icons.Rounded.Podcasts,
                        title = labels.roamTitle,
                        start = Color(0xFF2A6274),
                        end = Color(0xFF1A3A47),
                        modifier = Modifier.weight(1f),
                    )
                    CompactPreviewTile(
                        icon = Icons.Rounded.MonitorHeart,
                        title = labels.heartbeatTitle,
                        start = Color(0xFF7B3552),
                        end = Color(0xFF471F31),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2.0f)
                .clip(RoundedCornerShape(cardCorner))
                .widgetPreviewGlassRim(cardCorner, surface.useLightInk, config.opacityPercent),
        ) {
            Image(
                bitmap = surface.bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(13.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "发现音乐",
                        color = Color(surface.primaryTextColor),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Image(
                        painter = painterResource(resolveWidgetSourceIconRes(labels.source)),
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    PreviewTile(
                        icon = Icons.Rounded.AutoAwesome,
                        title = labels.dailyTitle,
                        subtitle = labels.dailySub,
                        start = Color(0xFF3A5B86),
                        end = Color(0xFF21314B),
                        modifier = Modifier.weight(1f),
                    )
                    PreviewTile(
                        icon = Icons.Rounded.Podcasts,
                        title = labels.roamTitle,
                        subtitle = labels.roamSub,
                        start = Color(0xFF2A6274),
                        end = Color(0xFF1A3A47),
                        modifier = Modifier.weight(1f),
                    )
                    PreviewTile(
                        icon = Icons.Rounded.MonitorHeart,
                        title = labels.heartbeatTitle,
                        subtitle = labels.heartbeatSub,
                        start = Color(0xFF7B3552),
                        end = Color(0xFF471F31),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactPreviewTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    start: Color,
    end: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(start, end)))
            .border(0.75.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        Spacer(Modifier.height(3.dp))
        Text(title, color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PreviewTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    start: Color,
    end: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(15.dp))
            .background(Brush.linearGradient(listOf(start, end)))
            .border(0.75.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(15.dp))
            .padding(9.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Column {
            Text(title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(subtitle, color = Color.White.copy(alpha = 0.78f), fontSize = 9.5.sp, maxLines = 1)
        }
    }
}

@Composable
private fun GlassConfigSectionCard(
    verticalPadding: Dp = 6.dp,
    spacing: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cardShape = rememberDemoGlassShape(24f, 0.8125f)
    Box(modifier = Modifier.fillMaxWidth()) {
        SettingsReferenceGlassBackground(
            shape = cardShape,
            modifier = Modifier.matchParentSize(),
            preferOpticalOutline = true,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .border(0.6.dp, Color.White.copy(alpha = 0.14f), cardShape)
                .padding(horizontal = 16.dp, vertical = verticalPadding),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            content()
        }
    }
}

@Composable
private fun WidgetStyleConfigRow(
    style: PlaybackWidgetStyle,
    onStyleChange: (PlaybackWidgetStyle) -> Unit,
) {
    val styleOptions = PlaybackWidgetStyle.entries
    val styleTabItems = remember {
        styleOptions.map { GlassTabItem(it.shortOptionLabel(), SoftLiquidGlyph.APPEARANCE) }
    }
    val selectedIdx = styleOptions.indexOf(style).coerceAtLeast(0)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "材质风格",
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Spacer(Modifier.width(12.dp))
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterEnd,
        ) {
            SongChromeNavigationLens(
                selectedIndex = selectedIdx,
                items = styleTabItems,
                onSelect = { idx -> onStyleChange(styleOptions[idx]) },
                onReveal = {},
                collapse = { 0f },
                verticalCollapse = { 0f },
                enabled = true,
                navigationLabel = "材质风格",
                itemTestTag = { "widget_style_${styleOptions[it].name.lowercase()}" },
                modifier = Modifier
                    .widthIn(max = 168.dp)
                    .fillMaxWidth()
                    .height(38.dp),
                itemContent = { idx, tint ->
                    Text(
                        text = styleOptions[idx].shortOptionLabel(),
                        color = tint,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

@Composable
private fun WidgetLyricsToggleRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                onCheckedChange(!checked)
            }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "显示实时单行歌词",
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        GlassSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            onDragToggle = onCheckedChange,
            settingsStyle = true,
        )
    }
}

@Composable
private fun WidgetDiscoveryPlatformRow(
    preferredSource: MusicSource?,
    onSourceChange: (MusicSource?) -> Unit,
) {
    val discoveryOptions = remember {
        listOf(
            null to "跟随当前音源",
            MusicSource.NETEASE to "网易云音乐",
            MusicSource.QQ to "QQ 音乐",
            MusicSource.KUGOU to "酷狗音乐",
            MusicSource.BODIAN to "波点音乐",
        )
    }
    val discoveryTabItems = remember {
        discoveryOptions.map { GlassTabItem(it.second, SoftLiquidGlyph.LIBRARY) }
    }
    val selectedIdx = discoveryOptions.indexOfFirst { it.first == preferredSource }.coerceAtLeast(0)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "发现平台",
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterEnd,
        ) {
            SongChromeNavigationLens(
                selectedIndex = selectedIdx,
                items = discoveryTabItems,
                onSelect = { idx -> onSourceChange(discoveryOptions[idx].first) },
                onReveal = {},
                collapse = { 0f },
                verticalCollapse = { 0f },
                enabled = true,
                navigationLabel = "发现平台",
                itemTestTag = { "widget_discovery_src_$it" },
                modifier = Modifier
                    .widthIn(max = 216.dp)
                    .fillMaxWidth()
                    .height(38.dp),
                itemContent = { idx, tint ->
                    val source = discoveryOptions[idx].first
                    if (source == null) {
                        SoftLiquidWidgetDrawableIcon(
                            resId = R.drawable.soft_liquid_follow_source,
                            tint = tint,
                            modifier = Modifier.size(19.dp),
                        )
                    } else {
                        val markSize = if (source == MusicSource.QQ) 20.dp else 18.5.dp
                        val markOffsetX = if (source == MusicSource.KUGOU) (-1).dp else 0.dp
                        val iconAlpha = if (preservesSoftLiquidPearl(tint)) 0.78f else 1f
                        Image(
                            painter = painterResource(resolveWidgetSourceIconRes(source)),
                            contentDescription = null,
                            modifier = Modifier
                                .offset(x = markOffsetX)
                                .size(markSize)
                                .alpha(iconAlpha),
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun WidgetToneConfigRow(
    tone: WidgetToneMode,
    onToneChange: (WidgetToneMode) -> Unit,
) {
    val modes = WidgetToneMode.entries
    val modeItems = remember {
        modes.map { GlassTabItem(it.label, SoftLiquidGlyph.APPEARANCE) }
    }
    val selectedIdx = modes.indexOf(tone).coerceAtLeast(0)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "卡片风格",
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Spacer(Modifier.width(12.dp))
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterEnd,
        ) {
            SongChromeNavigationLens(
                selectedIndex = selectedIdx,
                items = modeItems,
                onSelect = { idx -> onToneChange(modes[idx]) },
                onReveal = {},
                collapse = { 0f },
                verticalCollapse = { 0f },
                enabled = true,
                navigationLabel = "卡片风格",
                itemTestTag = { "widget_tone_${modes[it].name.lowercase()}" },
                modifier = Modifier
                    .widthIn(max = 168.dp)
                    .fillMaxWidth()
                    .height(38.dp),
                itemContent = { idx, tint ->
                    val resId = when (modes[idx]) {
                        WidgetToneMode.AUTO -> R.drawable.soft_liquid_tone_auto
                        WidgetToneMode.LIGHT -> R.drawable.soft_liquid_tone_light
                        WidgetToneMode.DARK -> R.drawable.soft_liquid_immersive
                    }
                    SoftLiquidWidgetDrawableIcon(
                        resId = resId,
                        tint = tint,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
        }
    }
}

@Composable
private fun WidgetTransparencyConfigRow(
    opacityPercent: Int,
    onOpacityChange: (Int) -> Unit,
) {
    val transparencyPercent = widgetOpacityToTransparencyPercent(opacityPercent)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "透明度",
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Spacer(Modifier.width(8.dp))
        WidgetLiquidGlassSlider(
            transparencyPercent = transparencyPercent,
            onTransparencyChange = { nextTransparency ->
                onOpacityChange(widgetTransparencyToOpacityPercent(nextTransparency))
            },
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "${transparencyPercent}%",
            color = Color.White.copy(alpha = 0.88f),
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            maxLines = 1,
            style = TextStyle(fontFeatureSettings = "tnum"),
            modifier = Modifier.widthIn(min = 38.dp),
        )
    }
}

private val WidgetLensCapsule = RoundedCornerShape(percent = 50)
private val WidgetLensRect = RoundedCornerShape(0.dp)

private fun Modifier.readyWidgetGlassSource(source: Backdrop): Modifier = composed {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    onGloballyPositioned { coordinates = it }.drawWithContent {
        if (coordinates?.isAttached == true && (source as? ChromeReadySource)?.isReady(coordinates) != false) {
            drawContent()
        }
    }
}

/**
 * Real GPU backdrop-refracting Liquid Glass transparency slider (0%..100%), modeled after the
 * App's EmilyGlassSlider / Glass Island 1.4.0 optical lens slider with continuous 120Hz tracking,
 * magnifying glass droplet morph on touch, and rubber-band elastic edge stretch.
 */
@Composable
private fun WidgetLiquidGlassSlider(
    transparencyPercent: Int,
    onTransparencyChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val policy = LocalSongMotion.current
    val view = LocalView.current
    val haptics = LocalHapticFeedback.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val material = rememberSongChromeNavigationMaterial()
    val reduced = !policy.spatialMotionEnabled || material?.quality == SongChromeQuality.Efficient
    val motion = remember(scope, reduced, policy) { WidgetSliderPressure(scope, reduced, policy) }
    val trackBackdrop = rememberLayerBackdrop()
    val thumbBackdrop = material?.source?.let { rememberCombinedBackdrop(it, trackBackdrop) }
    val opticalSize = remember { mutableStateOf(Size.Zero) }
    val showGlass by remember(motion) { derivedStateOf { motion.pressure > 0.001f } }

    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf((transparencyPercent / 100f).coerceIn(0f, 1f)) }
    val liveFraction = if (dragging) dragFraction else (transparencyPercent / 100f).coerceIn(0f, 1f)
    val currentFraction by rememberUpdatedState(liveFraction)
    val currentOnChange by rememberUpdatedState(onTransparencyChange)
    var lastHapticBucket by remember { mutableIntStateOf(transparencyPercent / 5) }

    DisposableEffect(motion) { onDispose { motion.cancel() } }

    fun fireTick() {
        if (!view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val inset = with(density) { 16.dp.toPx() }.coerceAtMost(constraints.maxWidth / 3f)
        val length = (constraints.maxWidth - inset * 2f).coerceAtLeast(1f)
        val edgeExtent = with(density) { 22.dp.toPx() }
        val grabRadius = with(density) { 26.dp.toPx() }
        fun physicalFraction(): Float = if (isLtr) currentFraction else 1f - currentFraction
        fun centerX(): Float = inset + physicalFraction() * length + motion.edgeOffset

        // Track rendered into trackBackdrop so the magnifying Liquid Glass droplet refracts it live
        Canvas(
            Modifier
                .fillMaxSize()
                .then(
                    if (showGlass && material != null && material.quality != SongChromeQuality.Efficient) {
                        Modifier.layerBackdrop(trackBackdrop)
                    } else Modifier,
                ),
        ) {
            val y = size.height / 2f
            val p = motion.pressure.coerceIn(0f, 1f)
            val trackThickness = (5f + 1.8f * p).dp.toPx()
            val end = inset + length
            // Recessed glass track groove
            drawLine(
                color = Color.White.copy(alpha = 0.22f),
                start = Offset(inset, y),
                end = Offset(end, y),
                strokeWidth = trackThickness,
                cap = StrokeCap.Round,
            )
            val fillX = inset + physicalFraction() * length
            if (isLtr) {
                drawLine(
                    color = Color.White.copy(alpha = 0.90f),
                    start = Offset(inset, y),
                    end = Offset(fillX, y),
                    strokeWidth = trackThickness,
                    cap = StrokeCap.Round,
                )
            } else {
                drawLine(
                    color = Color.White.copy(alpha = 0.90f),
                    start = Offset(fillX, y),
                    end = Offset(end, y),
                    strokeWidth = trackThickness,
                    cap = StrokeCap.Round,
                )
            }
        }

        // Stable full-track pointer surface (never steals vertical page scroll; silky 120Hz horizontal scrub)
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(isLtr, length, inset, motion) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                        val visualCenter = centerX()
                        val grabOffset = if (abs(down.position.x - visualCenter) <= grabRadius) {
                            down.position.x - visualCenter
                        } else 0f
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        val touchSlop = viewConfiguration.touchSlop
                        var horizontalOwner = false
                        var lastLogical = currentFraction
                        motion.press()
                        try {
                            fun applyX(x: Float) {
                                val physical = x - inset - grabOffset
                                val bounded = physical.coerceIn(0f, length)
                                motion.dragEdge(physical - bounded, edgeExtent)
                                val logical = (if (isLtr) bounded / length else 1f - bounded / length).coerceIn(0f, 1f)
                                dragFraction = logical
                                val percent = (logical * 100f).roundToInt().coerceIn(0, 100)
                                val hitEdge = (logical == 0f && lastLogical > 0f) || (logical == 1f && lastLogical < 1f)
                                val bucket = percent / 5
                                if (hitEdge || bucket != lastHapticBucket) {
                                    lastHapticBucket = bucket
                                    fireTick()
                                }
                                lastLogical = logical
                                currentOnChange(percent)
                            }
                            motion.updateTouch(down.position.x - centerX(), down.position.y - size.height / 2f)
                            while (true) {
                                val change = awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull {
                                    it.id == down.id
                                } ?: break
                                tracker.addPosition(change.uptimeMillis, change.position)
                                if (change.isConsumed) break
                                val dx = abs(change.position.x - down.position.x)
                                val dy = abs(change.position.y - down.position.y)
                                if (!horizontalOwner) {
                                    if (dy >= touchSlop && dy >= dx) break
                                    if (dx >= touchSlop && dx > dy) {
                                        horizontalOwner = true
                                        dragging = true
                                        fireTick()
                                    }
                                }
                                if (horizontalOwner) {
                                    applyX(change.position.x)
                                    motion.updateTouch(change.position.x - centerX(), change.position.y - size.height / 2f)
                                    change.consume()
                                } else if (!change.pressed) {
                                    applyX(change.position.x)
                                    fireTick()
                                    change.consume()
                                }
                                if (!change.pressed) break
                            }
                        } finally {
                            dragging = false
                            motion.release(if (horizontalOwner) tracker.calculateVelocity().x else 0f)
                        }
                    }
                },
        )

        // Liquid Glass magnifying droplet thumb (26x16dp pearl glass capsule at rest -> 44x28dp refracting lens on touch)
        Layout(
            modifier = Modifier
                .offset {
                    val p = motion.pressure.coerceIn(0f, 1f)
                    val width = with(density) { lerp(26f, 44f, p).dp.toPx() }
                    val logicalX = inset + currentFraction * length +
                        (if (isLtr) motion.edgeOffset else -motion.edgeOffset)
                    IntOffset((logicalX - width / 2f).roundToInt(), 0)
                }
                .layout { measurable, _ ->
                    val p = motion.pressure.coerceIn(0f, 1f)
                    val width = with(density) { lerp(26f, 44f, p).dp.roundToPx() }.coerceAtLeast(1)
                    val height = with(density) { lerp(16f, 28f, p).dp.roundToPx() }.coerceAtLeast(1)
                    val child = measurable.measure(Constraints.fixed(width, height))
                    layout(width, height) { child.place(0, 0) }
                }
                .graphicsLayer { shape = WidgetLensCapsule; clip = true },
            content = {
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (showGlass && material != null && thumbBackdrop != null) {
                                Modifier
                                    .readyWidgetGlassSource(material.source)
                                    .chromeReferenceGlass(
                                        backdrop = thumbBackdrop,
                                        quality = material.quality,
                                        dark = true,
                                        shape = WidgetLensRect,
                                        role = ChromeMaterialRole.Lens,
                                        thickness = { 1f + 0.34f * motion.pressure.coerceIn(0f, 1f) },
                                        opticalSize = { opticalSize.value },
                                        opticalShape = { WidgetLensCapsule },
                                    )
                            } else if (showGlass) {
                                Modifier
                                    .clearLiquidGlass(WidgetLensCapsule)
                                    .background(Color.White.copy(alpha = 0.22f), WidgetLensCapsule)
                            } else Modifier,
                        )
                        .drawWithCache {
                            val maxRadius = size.maxDimension.coerceAtLeast(1f)
                            val glowBrush = Brush.radialGradient(
                                listOf(Color.White.copy(alpha = 0.30f), Color.Transparent),
                                center = Offset.Zero,
                                radius = maxRadius,
                            )
                            val calmFill = Brush.verticalGradient(
                                listOf(Color(0xFFFFFFFF), Color(0xFFF5F3EE), Color(0xFFE3DFD7)),
                            )
                            val clipRoundPath = Path()
                            onDrawWithContent {
                                drawContent()
                                val p = motion.pressure.coerceIn(0f, 1f)
                                val actual = opticalSize.value
                                if (actual.width <= 0f || actual.height <= 0f) return@onDrawWithContent
                                val radius = CornerRadius(actual.minDimension / 2f)
                                // Calm state shows crisp pearlescent glass capsule; pressing dissolves solid fill
                                // to reveal live refracted track inside the clear Liquid Glass droplet.
                                if (p < 1f) {
                                    drawRoundRect(
                                        brush = calmFill,
                                        size = actual,
                                        cornerRadius = radius,
                                        alpha = 1f - p,
                                    )
                                }
                                if (p > 0.001f) {
                                    clipRoundPath.reset()
                                    clipRoundPath.addRoundRect(
                                        RoundRect(0f, 0f, actual.width, actual.height, radius),
                                    )
                                    val cx = (actual.width / 2f + motion.touchX).coerceIn(0f, actual.width)
                                    val cy = (actual.height / 2f + motion.touchY).coerceIn(0f, actual.height)
                                    clipPath(clipRoundPath) {
                                        translate(cx, cy) {
                                            drawCircle(glowBrush, radius = actual.maxDimension, center = Offset.Zero, alpha = p)
                                        }
                                    }
                                }
                                // Crisp specular glass edge across both calm & pressurized droplet states
                                drawRoundRect(
                                    color = Color.White.copy(alpha = lerp(0.84f, 0.56f, p)),
                                    size = actual,
                                    cornerRadius = radius,
                                    style = Stroke(width = 0.85.dp.toPx()),
                                )
                            }
                        },
                )
            },
        ) { children, parentConstraints ->
            opticalSize.value = Size(parentConstraints.maxWidth.toFloat(), parentConstraints.maxHeight.toFloat())
            val child = children.single().measure(
                Constraints.fixed(
                    with(density) { 44.dp.roundToPx() },
                    with(density) { 28.dp.roundToPx() },
                ),
            )
            layout(parentConstraints.maxWidth, parentConstraints.maxHeight) { child.place(0, 0) }
        }
    }
}

@Stable
private class WidgetSliderPressure(
    private val scope: CoroutineScope,
    private val reduced: Boolean,
    private val policy: SongMotionScheme,
) {
    private val press = Animatable(0f)
    private val edge = Animatable(0f)
    private var pressJob: Job? = null
    private var edgeJob: Job? = null
    private var directEdge by mutableFloatStateOf(Float.NaN)
    private var edgeDerivative = 1f
    var touchX by mutableFloatStateOf(0f)
        private set
    var touchY by mutableFloatStateOf(0f)
        private set
    val pressure: Float get() = press.value
    val edgeOffset: Float get() = if (directEdge.isNaN()) edge.value else directEdge

    fun updateTouch(x: Float, y: Float) {
        touchX = x
        touchY = y
    }

    fun press() {
        edgeJob?.cancel()
        directEdge = edgeOffset
        animatePressure(1f)
    }

    fun dragEdge(overrun: Float, extent: Float) {
        val ratio = abs(overrun) / extent.coerceAtLeast(1f)
        directEdge = if (reduced) 0f else sign(overrun) * extent * 0.35f * ratio / (1f + ratio)
        edgeDerivative = if (reduced) 0f else 0.35f / ((1f + ratio) * (1f + ratio))
    }

    fun release(velocity: Float) {
        animatePressure(0f)
        val shown = edgeOffset
        val speed = if (abs(shown) > 0.01f) velocity * edgeDerivative else 0f
        edgeJob?.cancel()
        edgeJob = scope.launch {
            edge.snapTo(shown)
            directEdge = Float.NaN
            if (reduced) edge.snapTo(0f)
            else edge.animateTo(
                0f,
                policy.spatialSpring(1f, 480f, 0.01f),
                initialVelocity = speed.coerceIn(-1600f, 1600f),
            )
        }
    }

    private fun animatePressure(target: Float) {
        val velocity = press.velocity
        pressJob?.cancel()
        pressJob = scope.launch {
            if (reduced) press.snapTo(target)
            else press.animateTo(
                target,
                policy.spatialSpring(
                    if (target > 0f) 0.92f else 0.84f,
                    if (target > 0f) 1050f else 500f,
                    0.001f,
                ),
                initialVelocity = velocity,
            )
        }
    }

    fun cancel() {
        pressJob?.cancel()
        edgeJob?.cancel()
    }
}
