package com.songguomusic.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Podcasts
import com.songguomusic.app.R
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.musicarchive.MusicArchiveRepository
import com.songguomusic.app.data.prefs.PlaybackSessionRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.theme.MineradioTheme
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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
            MineradioTheme {
                WidgetConfigureScreen(
                    appWidgetId = appWidgetId,
                    kind = resolvedKind,
                    previewOnly = previewOnly,
                    isSystemDark = isSystemDark,
                    loadPreviewSong = {
                        runCatching { playerController.get().currentSong.value }.getOrNull()
                            ?: runCatching { sessionRepository.startupSession.first()?.song }.getOrNull()
                    },
                    loadCoverBitmap = { song ->
                        song?.let { widgetUpdater.loadArtworkBitmapForPreview(it.albumArtUri, 256) }
                    },
                    loadListeningPreviewCovers = {
                        withContext(Dispatchers.IO) {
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
                                val bmp = widgetUpdater.loadArtworkBitmapForPreview(android.net.Uri.parse(rawUri), 96)
                                if (bmp != null) out[item.date] = bmp
                            }
                            out
                        }
                    },
                    loadTodayListeningCount = {
                        runCatching {
                            val day = archiveRepository.day(LocalDate.now(), limit = 1)
                            day.totalTrackCount to ((day.recordedListenedMs + day.legacyListenedMs) / 60_000L)
                        }.getOrDefault(0 to 0L)
                    },
                    onCancel = { finish() },
                    onSavePlayback = { selectedKind, cfg ->
                        if (!previewOnly) {
                            WidgetConfigStore.savePlaybackConfig(this, appWidgetId, cfg)
                            widgetUpdater.requestPlaybackRefresh(intArrayOf(appWidgetId))
                            completeWithOk()
                        } else {
                            WidgetConfigStore.saveDefaultPlaybackConfig(this, cfg)
                            requestPinWidgetToDesktop(selectedKind)
                        }
                    },
                    onSaveListeningWall = { selectedKind, cfg ->
                        if (!previewOnly) {
                            WidgetConfigStore.saveListeningWallConfig(this, appWidgetId, cfg)
                            widgetUpdater.requestListeningWallRefresh(intArrayOf(appWidgetId))
                            completeWithOk()
                        } else {
                            WidgetConfigStore.saveDefaultListeningWallConfig(this, cfg)
                            requestPinWidgetToDesktop(selectedKind)
                        }
                    },
                    onSaveDiscovery = { selectedKind, cfg ->
                        if (!previewOnly) {
                            WidgetConfigStore.saveDiscoveryConfig(this, appWidgetId, cfg)
                            widgetUpdater.requestDiscoveryRefresh(intArrayOf(appWidgetId))
                            completeWithOk()
                        } else {
                            WidgetConfigStore.saveDefaultDiscoveryConfig(this, cfg)
                            requestPinWidgetToDesktop(selectedKind)
                        }
                    },
                )
            }
        }
    }

    private fun requestPinWidgetToDesktop(kind: WidgetConfigureKind) {
        val manager = AppWidgetManager.getInstance(this)
        val pinned = runCatching {
            if (manager.isRequestPinAppWidgetSupported) {
                manager.requestPinAppWidget(ComponentName(this, kind.providerClass()), null, null)
            } else {
                false
            }
        }.getOrDefault(false)
        if (!pinned) {
            Toast.makeText(this, "请在桌面长按空白处添加「${kind.title}」", Toast.LENGTH_LONG).show()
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

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WidgetConfigureScreen(
    appWidgetId: Int,
    kind: WidgetConfigureKind,
    previewOnly: Boolean,
    isSystemDark: Boolean,
    loadPreviewSong: suspend () -> Song?,
    loadCoverBitmap: suspend (Song?) -> Bitmap?,
    loadListeningPreviewCovers: suspend () -> Map<LocalDate, Bitmap>,
    loadTodayListeningCount: suspend () -> Pair<Int, Long>,
    onCancel: () -> Unit,
    onSavePlayback: (WidgetConfigureKind, PlaybackWidgetConfig) -> Unit,
    onSaveListeningWall: (WidgetConfigureKind, ListeningWallWidgetConfig) -> Unit,
    onSaveDiscovery: (WidgetConfigureKind, DiscoveryWidgetConfig) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var activeKind by remember(kind) { mutableStateOf(kind) }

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

    var previewSong by remember { mutableStateOf<Song?>(null) }
    var coverBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var wallCovers by remember { mutableStateOf<Map<LocalDate, Bitmap>>(emptyMap()) }
    var todayStats by remember { mutableStateOf(0 to 0L) }

    LaunchedEffect(activeKind.isWallFamily) {
        if (activeKind.isWallFamily) {
            wallCovers = loadListeningPreviewCovers()
            todayStats = loadTodayListeningCount()
        } else {
            val s = loadPreviewSong()
            previewSong = s
            coverBitmap = loadCoverBitmap(s)
        }
    }

    val backdropGradient = remember(isSystemDark) {
        Brush.verticalGradient(
            colors = listOf(Color(0xFF151C28), Color(0xFF10141D), Color(0xFF0C0F16)),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(backdropGradient)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = activeKind.title,
                    color = Color.White,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (previewOnly) "选择尺寸与外观" else "调整外观",
                    color = Color.White.copy(alpha = 0.62f),
                    fontSize = 12.sp,
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (previewOnly) {
                val sizeChoices: List<Pair<WidgetConfigureKind, String>> = when {
                    activeKind.isPlaybackFamily -> listOf(
                        WidgetConfigureKind.PLAYBACK_SQUARE to "2×2 方卡",
                        WidgetConfigureKind.PLAYBACK_BAR to "4×1 播放条",
                        WidgetConfigureKind.PLAYBACK to "4×2 卡片",
                    )
                    activeKind.isWallFamily -> listOf(
                        WidgetConfigureKind.LISTENING_WALL to "4×2 紧凑墙",
                        WidgetConfigureKind.LISTENING_WALL_LARGE to "4×4 日历墙",
                    )
                    else -> listOf(
                        WidgetConfigureKind.DISCOVERY_COMPACT to "2×2 紧凑",
                        WidgetConfigureKind.DISCOVERY to "4×2 宽卡",
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    sizeChoices.forEach { (itemKind, label) ->
                        val selected = activeKind == itemKind
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    if (selected) Color(0xFF4BA5FF).copy(alpha = 0.28f)
                                    else Color.White.copy(alpha = 0.08f),
                                )
                                .border(
                                    width = if (selected) 1.2.dp else 0.75.dp,
                                    color = if (selected) Color(0xFF88C8FF) else Color.White.copy(alpha = 0.14f),
                                    shape = RoundedCornerShape(16.dp),
                                )
                                .clickable { activeKind = itemKind }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                color = if (selected) Color.White else Color.White.copy(alpha = 0.75f),
                                fontSize = 12.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            // Live wallpaper preview stage
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                Color(0xFF2B4A6F),
                                Color(0xFF5D466A),
                                Color(0xFF22344D),
                            ),
                        ),
                    )
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(28.dp))
                    .padding(18.dp),
                contentAlignment = Alignment.Center,
            ) {
                when (activeKind) {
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
                            compact4x2 = activeKind == WidgetConfigureKind.LISTENING_WALL,
                            isSystemDark = isSystemDark,
                            covers = wallCovers,
                            todaySongs = todayStats.first,
                            todayMinutes = todayStats.second,
                        )
                    }
                    WidgetConfigureKind.DISCOVERY, WidgetConfigureKind.DISCOVERY_COMPACT -> {
                        DiscoveryWidgetLivePreview(
                            config = discoveryConfig,
                            compact2x2 = activeKind == WidgetConfigureKind.DISCOVERY_COMPACT,
                            isSystemDark = isSystemDark,
                            coverBitmap = coverBitmap,
                        )
                    }
                }
            }

            // Configuration controls by kind
            when (activeKind) {
                WidgetConfigureKind.PLAYBACK, WidgetConfigureKind.PLAYBACK_BAR -> {
                    GlassConfigSectionCard(title = "材质风格") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PlaybackWidgetStyle.entries.forEach { style ->
                                val selected = playbackConfig.style == style
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(
                                            if (selected) Color.White.copy(alpha = 0.18f)
                                            else Color.White.copy(alpha = 0.06f),
                                        )
                                        .border(
                                            width = if (selected) 1.25.dp else 0.75.dp,
                                            color = if (selected) Color(0xFF88C8FF) else Color.White.copy(alpha = 0.12f),
                                            shape = RoundedCornerShape(16.dp),
                                        )
                                        .clickable { playbackConfig = playbackConfig.copy(style = style) }
                                        .padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = style.label,
                                            color = Color.White,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Text(
                                            text = style.description,
                                            color = Color.White.copy(alpha = 0.64f),
                                            fontSize = 11.5.sp,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(if (selected) Color(0xFF72BEFF) else Color.Transparent)
                                            .border(
                                                1.5.dp,
                                                if (selected) Color(0xFF72BEFF) else Color.White.copy(alpha = 0.35f),
                                                CircleShape,
                                            ),
                                    )
                                }
                            }
                        }
                    }

                    GlassConfigSectionCard(title = "歌词与互动") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "显示实时单行歌词",
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = "亮屏按歌词节点更新",
                                    color = Color.White.copy(alpha = 0.62f),
                                    fontSize = 11.5.sp,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = playbackConfig.showLyrics,
                                onCheckedChange = { playbackConfig = playbackConfig.copy(showLyrics = it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = Color(0xFF4CA6FF),
                                    uncheckedThumbColor = Color.White.copy(alpha = 0.85f),
                                    uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                                ),
                            )
                        }
                    }

                    GlassToneAndOpacityCard(
                        tone = playbackConfig.tone,
                        opacityPercent = playbackConfig.opacityPercent,
                        showToneSelector = playbackConfig.style != PlaybackWidgetStyle.FULL_COVER,
                        onToneChange = { playbackConfig = playbackConfig.copy(tone = it) },
                        onOpacityChange = { playbackConfig = playbackConfig.copy(opacityPercent = it) },
                    )
                }

                WidgetConfigureKind.PLAYBACK_SQUARE -> {
                    GlassConfigSectionCard(title = "歌词与互动") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "显示实时单行歌词",
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = "亮屏按歌词节点更新",
                                    color = Color.White.copy(alpha = 0.62f),
                                    fontSize = 11.5.sp,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = playbackConfig.showLyrics,
                                onCheckedChange = { playbackConfig = playbackConfig.copy(showLyrics = it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = Color(0xFF4CA6FF),
                                    uncheckedThumbColor = Color.White.copy(alpha = 0.85f),
                                    uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                                ),
                            )
                        }
                    }

                    GlassToneAndOpacityCard(
                        tone = playbackConfig.tone,
                        opacityPercent = playbackConfig.opacityPercent,
                        showToneSelector = false,
                        onToneChange = { playbackConfig = playbackConfig.copy(tone = it) },
                        onOpacityChange = { playbackConfig = playbackConfig.copy(opacityPercent = it) },
                    )
                }

                WidgetConfigureKind.LISTENING_WALL, WidgetConfigureKind.LISTENING_WALL_LARGE -> {
                    GlassToneAndOpacityCard(
                        tone = wallConfig.tone,
                        opacityPercent = wallConfig.opacityPercent,
                        showToneSelector = true,
                        onToneChange = { wallConfig = wallConfig.copy(tone = it) },
                        onOpacityChange = { wallConfig = wallConfig.copy(opacityPercent = it) },
                    )
                }

                WidgetConfigureKind.DISCOVERY, WidgetConfigureKind.DISCOVERY_COMPACT -> {
                    GlassConfigSectionCard(title = "发现平台") {
                        val options = listOf(
                            null to "跟随当前音源",
                            MusicSource.NETEASE to "网易云音乐",
                            MusicSource.QQ to "QQ 音乐",
                            MusicSource.KUGOU to "酷狗音乐",
                            MusicSource.BODIAN to "波点音乐",
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            options.forEach { (source, label) ->
                                val selected = discoveryConfig.preferredSource == source
                                GlassPillChoice(
                                    label = label,
                                    selected = selected,
                                    onClick = { discoveryConfig = discoveryConfig.copy(preferredSource = source) },
                                )
                            }
                        }
                    }
                    GlassToneAndOpacityCard(
                        tone = discoveryConfig.tone,
                        opacityPercent = discoveryConfig.opacityPercent,
                        showToneSelector = true,
                        onToneChange = { discoveryConfig = discoveryConfig.copy(tone = it) },
                        onOpacityChange = { discoveryConfig = discoveryConfig.copy(opacityPercent = it) },
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
        }

        // Bottom apply bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.White.copy(alpha = 0.10f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(24.dp))
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Text("取消", color = Color.White.copy(alpha = 0.85f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
            Box(
                modifier = Modifier
                    .weight(1.6f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.horizontalGradient(listOf(Color(0xFF4BA5FF), Color(0xFF6B8BFF))),
                    )
                    .clickable {
                        when {
                            activeKind.isPlaybackFamily -> onSavePlayback(activeKind, playbackConfig)
                            activeKind.isWallFamily -> onSaveListeningWall(activeKind, wallConfig)
                            else -> onSaveDiscovery(activeKind, discoveryConfig)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (previewOnly) "添加到桌面" else "完成应用",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun PlaybackBarWidgetLivePreview(
    config: PlaybackWidgetConfig,
    isSystemDark: Boolean,
    song: Song?,
    coverBitmap: Bitmap?,
) {
    val rendered = remember(config, isSystemDark, coverBitmap) {
        WidgetCanvasRenderer.renderPlaybackCardBackdrop(
            widthPx = 440,
            heightPx = 98,
            cornerRadiusPx = 27f,
            style = config.style,
            coverBitmap = coverBitmap,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
        )
    }
    val roundedCover = remember(coverBitmap, rendered.useLightInk) {
        WidgetCanvasRenderer.renderRoundedCover(coverBitmap, 112, 20f, rendered.useLightInk)
    }
    val primaryColor = Color(rendered.primaryTextColor)
    val secondaryColor = Color(rendered.secondaryTextColor)
    val lyricColor = Color(rendered.lyricTextColor)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp)
            .clip(RoundedCornerShape(20.dp)),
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
    val rendered = remember(config.opacityPercent, isSystemDark, coverBitmap) {
        WidgetCanvasRenderer.renderPlaybackCardBackdrop(
            widthPx = 320,
            heightPx = 320,
            cornerRadiusPx = 46f,
            style = PlaybackWidgetStyle.FULL_COVER,
            coverBitmap = coverBitmap,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
            bottomAnchoredOverlay = true,
        )
    }

    Box(
        modifier = Modifier
            .size(182.dp)
            .clip(RoundedCornerShape(24.dp)),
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
    val rendered = remember(config, isSystemDark, coverBitmap) {
        WidgetCanvasRenderer.renderPlaybackCardBackdrop(
            widthPx = 360,
            heightPx = 180,
            cornerRadiusPx = 32f,
            style = config.style,
            coverBitmap = coverBitmap,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
        )
    }
    val roundedCover = remember(coverBitmap, rendered.useLightInk) {
        WidgetCanvasRenderer.renderRoundedCover(coverBitmap, 148, 26f, rendered.useLightInk)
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
            .clip(RoundedCornerShape(24.dp)),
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
    val today = remember { LocalDate.now() }
    val surface = remember(config, compact4x2, isSystemDark, covers) {
        WidgetCanvasRenderer.renderListeningWallCard(
            widthPx = 420,
            heightPx = if (compact4x2) 210 else 420,
            cornerRadiusPx = 32f,
            compact4x2 = compact4x2,
            today = today,
            dayCovers = covers,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
        )
    }
    val dateStr = remember(today) { today.format(DateTimeFormatter.ofPattern("M月d日", Locale.CHINA)) }
    if (compact4x2) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2.0f)
                .clip(RoundedCornerShape(24.dp)),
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
                    .padding(horizontal = 15.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(44f)) {
                    Text("时光藏馆", color = Color(surface.primaryTextColor), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(dateStr, color = Color(surface.secondaryTextColor), fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                    Spacer(Modifier.height(10.dp))
                    Text("今日 $todaySongs 首", color = Color(surface.primaryTextColor), fontSize = 16.5.sp, fontWeight = FontWeight.Bold)
                    Text("$todayMinutes 分钟", color = Color(surface.secondaryTextColor), fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
                }
                Spacer(Modifier.weight(56f))
            }
        }
    } else {
        Box(
            modifier = Modifier
                .size(236.dp)
                .clip(RoundedCornerShape(24.dp)),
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
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("时光藏馆", color = Color(surface.primaryTextColor), fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(5.dp))
                Text(dateStr, color = Color(surface.secondaryTextColor), fontSize = 10.sp)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "今日 ${todaySongs} 首 · ${todayMinutes} 分",
                    color = Color(surface.secondaryTextColor),
                    fontSize = 10.sp,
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
    val labels = remember(config.preferredSource) { resolveDiscoveryModeLabels(config.preferredSource) }
    val surface = remember(config, compact2x2, isSystemDark, coverBitmap) {
        WidgetCanvasRenderer.renderPlaybackCardBackdrop(
            widthPx = if (compact2x2) 240 else 360,
            heightPx = if (compact2x2) 240 else 180,
            cornerRadiusPx = 32f,
            style = PlaybackWidgetStyle.FROSTED_GLASS,
            coverBitmap = coverBitmap,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
        )
    }
    if (compact2x2) {
        Box(
            modifier = Modifier
                .size(182.dp)
                .clip(RoundedCornerShape(24.dp)),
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
                .clip(RoundedCornerShape(24.dp)),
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
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .border(0.75.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(22.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            color = Color.White.copy(alpha = 0.88f),
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
        content()
    }
}

@Composable
private fun GlassToneAndOpacityCard(
    tone: WidgetToneMode,
    opacityPercent: Int,
    showToneSelector: Boolean,
    onToneChange: (WidgetToneMode) -> Unit,
    onOpacityChange: (Int) -> Unit,
) {
    GlassConfigSectionCard(title = "通透度与配色") {
        if (showToneSelector) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WidgetToneMode.entries.forEach { mode ->
                    Box(Modifier.weight(1f)) {
                        GlassPillChoice(
                            label = mode.label,
                            selected = tone == mode,
                            onClick = { onToneChange(mode) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("玻璃不透明度", color = Color.White.copy(alpha = 0.85f), fontSize = 13.5.sp)
                Text("${opacityPercent}%", color = Color(0xFF88C8FF), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            }
            Slider(
                value = opacityPercent.toFloat(),
                onValueChange = { onOpacityChange(clampWidgetOpacity(it.toInt())) },
                valueRange = MIN_WIDGET_OPACITY.toFloat()..MAX_WIDGET_OPACITY.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color(0xFF5FB2FF),
                    inactiveTrackColor = Color.White.copy(alpha = 0.22f),
                ),
            )
        }
    }
}

@Composable
private fun GlassPillChoice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) Color(0xFF4CA6FF).copy(alpha = 0.30f) else Color.White.copy(alpha = 0.08f))
            .border(
                width = if (selected) 1.dp else 0.75.dp,
                color = if (selected) Color(0xFF88C8FF) else Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color.White.copy(alpha = 0.75f),
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
