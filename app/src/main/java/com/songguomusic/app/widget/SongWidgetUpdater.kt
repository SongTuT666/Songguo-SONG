package com.songguomusic.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.util.LruCache
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.musicarchive.MusicArchiveRepository
import com.songguomusic.app.data.prefs.DailyHeartRepository
import com.songguomusic.app.data.prefs.MineLayoutRepository
import com.songguomusic.app.data.prefs.PlaybackSessionRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.browsingBuiltinSource
import com.songguomusic.app.data.remote.BODIAN_MODE_PLAYLIST_PREFIX
import com.songguomusic.app.data.remote.BodianDiscoveryMode
import com.songguomusic.app.data.remote.KUGOU_BRUSH_PLAYLIST_PREFIX
import com.songguomusic.app.data.remote.KUGOU_GUESS_LIKE_PLAYLIST_KEY
import com.songguomusic.app.data.remote.NETEASE_PERSONAL_FM_PLAYLIST_KEY
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformDiscoveryRepository
import com.songguomusic.app.data.remote.QQ_BRUSH_PLAYLIST_PREFIX
import com.songguomusic.app.data.remote.QQ_GUESS_LIKE_PLAYLIST_KEY
import com.songguomusic.app.player.PlayMode
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.util.ArtworkRequest
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Coordinates rendering & event-driven updates for all three 松果 SONG home screen widgets.
 * Zero polling when idle, zero work when no widgets are installed, and ultra-lightweight
 * [AppWidgetManager.partiallyUpdateAppWidget] pushes for screen-on live lyric ticks.
 */
@OptIn(UnstableApi::class)
@Singleton
class SongWidgetUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playerController: Lazy<PlayerController>,
    private val sessionRepository: PlaybackSessionRepository,
    private val archiveRepository: MusicArchiveRepository,
    private val dailyHeartRepository: DailyHeartRepository,
    private val settingsRepository: SettingsRepository,
    private val mineLayoutRepository: MineLayoutRepository,
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val platformDiscoveryRepository: PlatformDiscoveryRepository,
) {
    companion object {
        private const val TAG = "SongWidgetUpdater"
        private const val NETEASE_HEARTBEAT_KEY = "NETEASE:HEARTBEAT"
        private val MONTH_DAY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日", Locale.CHINA)
    }

    private fun usesSystemWidgetOutline(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    private fun applySystemWidgetRim(views: RemoteViews, useLightInk: Boolean, opacityPercent: Int) {
        if (usesSystemWidgetOutline() && clampWidgetOpacity(opacityPercent) >= 18) {
            views.setViewVisibility(R.id.widget_rim_overlay, View.VISIBLE)
            views.setImageViewResource(
                R.id.widget_rim_overlay,
                if (useLightInk) R.drawable.widget_system_rim_dark else R.drawable.widget_system_rim_light,
            )
        } else {
            views.setViewVisibility(R.id.widget_rim_overlay, View.GONE)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val coverCache = object : LruCache<String, Bitmap>(12) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }
    private val backdropCache = object : LruCache<String, RenderedWidgetSurface>(6) {
        override fun sizeOf(key: String, value: RenderedWidgetSurface): Int = 1
    }
    private val roundedCoverCache = object : LruCache<String, Bitmap>(6) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }
    private val wallThumbCache = object : LruCache<String, Bitmap>(48) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    private val fullyRenderedPlaybackIds = Collections.synchronizedSet(mutableSetOf<Int>())

    @Volatile private var lastSongKey: String? = null
    @Volatile private var lastPlaying: Boolean = false
    @Volatile private var lastFavoriteLiked: Boolean? = null
    @Volatile private var lastPlayMode: PlayMode = PlayMode.LIST_LOOP
    @Volatile private var lastLyricLine: String? = null
    @Volatile private var lastLyricSongKey: String? = null
    @Volatile private var lastPushedSongKey: String? = null
    @Volatile private var lastPushedPlaying: Boolean? = null
    @Volatile private var lastPushedFavoriteLiked: Boolean? = null
    @Volatile private var lastPushedPlayMode: PlayMode? = null

    private val playbackJobLock = Any()
    private val playbackPushMutex = Mutex()
    private var playbackJob: Job? = null
    private var playbackObserverJob: Job? = null
    private var wallJob: Job? = null
    private var discoveryJob: Job? = null
    private var wallObserverJob: Job? = null

    fun installedPlaybackIds(): IntArray =
        widgetIdsFor(SongPlaybackWidgetProvider::class.java) +
            widgetIdsFor(SongPlaybackBarWidgetProvider::class.java) +
            widgetIdsFor(SongPlaybackSquareWidgetProvider::class.java)
    fun installedListeningWallIds(): IntArray =
        widgetIdsFor(SongListeningWallWidgetProvider::class.java) +
            widgetIdsFor(SongListeningWallLargeWidgetProvider::class.java)

    fun installedDiscoveryIds(): IntArray =
        widgetIdsFor(SongDiscoveryWidgetProvider::class.java) +
            widgetIdsFor(SongDiscoveryCompactWidgetProvider::class.java)

    fun hasAnyPlaybackWidget(): Boolean = installedPlaybackIds().isNotEmpty()

    /** Returns true only when at least one installed playback widget wants live lyrics AND screen is awake. */
    fun shouldPublishLiveLyricToWidgets(): Boolean {
        val ids = installedPlaybackIds()
        if (ids.isEmpty()) return false
        if (!isScreenInteractive()) return false
        return ids.any { id -> WidgetConfigStore.loadPlaybackConfig(context, id).showLyrics }
    }

    fun isScreenInteractive(): Boolean = runCatching {
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false
    }.getOrDefault(true)

    fun onPlaybackWidgetsRemoved(ids: IntArray) {
        ids.forEach {
            fullyRenderedPlaybackIds.remove(it)
            WidgetConfigStore.deleteWidgetConfig(context, it)
        }
        if (installedPlaybackIds().isEmpty()) {
            playbackObserverJob?.cancel()
            playbackObserverJob = null
            coverCache.evictAll()
            backdropCache.evictAll()
            roundedCoverCache.evictAll()
            lastLyricLine = null
            lastPushedPlaying = null
            lastPushedSongKey = null
        }
    }

    private data class ObservedPlaybackSnapshot(
        val song: Song?,
        val showsPause: Boolean,
        val playMode: PlayMode,
        val playlistKey: String?,
    )

    /**
     * Directly observes the singleton [PlayerController] playback flows whenever at least one
     * playback widget exists, so Play/Pause/Track/PlayMode stay 100% synced even if
     * PlaybackService is temporarily stopped, recreated, or not yet bound.
     */
    fun ensurePlaybackObserverIfNeeded() {
        if (installedPlaybackIds().isEmpty()) {
            playbackObserverJob?.cancel()
            playbackObserverJob = null
            return
        }
        if (playbackObserverJob?.isActive == true) return
        val controller = runCatching { playerController.get() }.getOrNull() ?: return
        playbackObserverJob = scope.launch {
            combine(
                controller.currentSong,
                controller.miniPlayPauseShowsPause,
                controller.playMode,
                controller.queuePlaylistKey,
            ) { song, showsPause, mode, playlistKey ->
                ObservedPlaybackSnapshot(song, showsPause, mode, playlistKey)
            }.distinctUntilChanged { a, b ->
                a.song?.stableKey == b.song?.stableKey &&
                    a.showsPause == b.showsPause &&
                    a.playMode == b.playMode &&
                    a.playlistKey == b.playlistKey
            }.collect { (song, showsPause, mode, playlistKey) ->
                if (installedPlaybackIds().isEmpty()) {
                    playbackObserverJob?.cancel()
                    return@collect
                }
                onPlaybackStateChanged(
                    song = song,
                    isPlaying = showsPause,
                    favoriteLiked = lastFavoriteLiked,
                    playMode = mode,
                    queuePlaylistKey = playlistKey,
                )
            }
        }
    }

    fun onListeningWallWidgetsRemoved(ids: IntArray) {
        ids.forEach { WidgetConfigStore.deleteWidgetConfig(context, it) }
        if (installedListeningWallIds().isEmpty()) {
            wallObserverJob?.cancel()
            wallObserverJob = null
            wallThumbCache.evictAll()
        }
    }

    fun onDiscoveryWidgetsRemoved(ids: IntArray) {
        ids.forEach { WidgetConfigStore.deleteWidgetConfig(context, it) }
    }

    fun ensureListeningWallObserverIfNeeded() {
        if (installedListeningWallIds().isEmpty()) {
            wallObserverJob?.cancel()
            wallObserverJob = null
            return
        }
        if (wallObserverJob?.isActive == true) return
        wallObserverJob = scope.launch {
            var debounceJob: Job? = null
            archiveRepository.observeChanges(includeMemories = false).collect {
                if (installedListeningWallIds().isEmpty()) {
                    wallObserverJob?.cancel()
                    return@collect
                }
                debounceJob?.cancel()
                debounceJob = scope.launch {
                    delay(1_200L)
                    refreshListeningWallWidgets()
                }
            }
        }
    }

    /** Called by PlaybackService and the singleton PlayerController observer whenever playback state changes. */
    fun onPlaybackStateChanged(
        song: Song?,
        isPlaying: Boolean,
        favoriteLiked: Boolean?,
        playMode: PlayMode = lastPlayMode,
        queuePlaylistKey: String? = null,
    ) {
        val nextKey = song?.stableKey
        val songChanged = nextKey != lastSongKey
        val playingChanged = isPlaying != lastPlaying
        val favChanged = favoriteLiked != lastFavoriteLiked
        val modeChanged = playMode != lastPlayMode
        lastSongKey = nextKey
        lastPlaying = isPlaying
        lastFavoriteLiked = favoriteLiked
        lastPlayMode = playMode
        if (songChanged) {
            lastLyricLine = null
            lastLyricSongKey = nextKey
        }

        val playbackIds = installedPlaybackIds()
        if (playbackIds.isNotEmpty()) {
            ensurePlaybackObserverIfNeeded()
            val alreadySynced = !songChanged && !playingChanged && !favChanged && !modeChanged &&
                lastPushedSongKey == nextKey &&
                lastPushedPlaying == isPlaying &&
                lastPushedFavoriteLiked == favoriteLiked &&
                lastPushedPlayMode == playMode &&
                playbackIds.all { it in fullyRenderedPlaybackIds }
            if (!alreadySynced) {
                // Always push an atomic full RemoteViews (hitting RAM backdrop/cover/icon caches in ~1ms)
                // so Launcher never drops bitmap partial updates or overwrites icons from a stale job.
                requestPlaybackRefresh(playbackIds)
            }
        }

        // Refresh Discovery widget active highlight when playlist mode changes.
        if (queuePlaylistKey != null && installedDiscoveryIds().isNotEmpty()) {
            requestDiscoveryRefresh()
        }
        ensureListeningWallObserverIfNeeded()
    }

    /** Called by SystemLiveLyricsBridge on exact lyric line boundaries (zero polling). */
    fun onLiveLyricLine(songKey: String?, lineText: String?) {
        val normalized = lineText?.trim()?.takeIf(String::isNotBlank)
        if (songKey == lastLyricSongKey && normalized == lastLyricLine) return
        lastLyricSongKey = songKey
        lastLyricLine = normalized

        val ids = installedPlaybackIds()
        if (ids.isEmpty() || !isScreenInteractive()) return
        ensurePlaybackObserverIfNeeded()

        // If a full atomic refresh is already in flight, it will read lastLyricLine automatically.
        if (synchronized(playbackJobLock) { playbackJob?.isActive == true }) return

        val liveController = runCatching { playerController.get() }.getOrNull()
        val liveSong = liveController?.currentSong?.value
        val livePlaying = if (liveSong != null) liveController.miniPlayPauseShowsPause.value else false
        val livePlayMode = liveController?.playMode?.value ?: lastPlayMode
        // Self-healing guard: if widget play/pause/song/mode ever drifted out of sync, push an atomic full update.
        if (lastPushedPlaying != livePlaying ||
            (liveSong != null && lastPushedSongKey != liveSong.stableKey) ||
            lastPushedPlayMode != livePlayMode ||
            ids.any { it !in fullyRenderedPlaybackIds }
        ) {
            lastPlaying = livePlaying
            lastPlayMode = livePlayMode
            requestPlaybackRefresh(ids)
            return
        }

        val manager = AppWidgetManager.getInstance(context)
        val isSystemDark = isSystemNightMode()
        val artistFallback = liveSong?.displayArtist ?: "轻触打开播放页"

        val needFullRefresh = mutableListOf<Int>()
        for (id in ids) {
            val config = WidgetConfigStore.loadPlaybackConfig(context, id)
            if (!config.showLyrics) continue
            val layoutMode = resolvePlaybackLayoutModeForWidget(manager, id)
            val layoutRes = playbackLayoutRes(layoutMode)
            val effectiveStyle = if (layoutMode == PlaybackWidgetLayoutMode.SQUARE_2X2) {
                PlaybackWidgetStyle.FULL_COVER
            } else {
                config.style
            }
            val useLightInk = shouldUseLightInkForStyle(
                effectiveStyle,
                resolveEffectiveDark(config.tone, isSystemDark),
                config.opacityPercent,
            )
            val lyricColor = if (useLightInk) 0xF0E6F3FF.toInt() else 0xD91D2B3E.toInt()
            val secondaryColor = if (useLightInk) 0xCCFFFFFF.toInt() else 0xB3151922.toInt()
            val partial = RemoteViews(context.packageName, layoutRes)
            when (layoutMode) {
                PlaybackWidgetLayoutMode.FULL_4X2, PlaybackWidgetLayoutMode.SQUARE_2X2 -> {
                    partial.setTextColor(R.id.widget_lyric, lyricColor)
                    if (normalized != null) {
                        partial.setViewVisibility(R.id.widget_lyric, View.VISIBLE)
                        partial.setTextViewText(R.id.widget_lyric, normalized)
                    } else {
                        // Keep INVISIBLE (never GONE) inside fixed-height column so title/artist never jump vertically
                        partial.setViewVisibility(R.id.widget_lyric, View.INVISIBLE)
                        partial.setTextViewText(R.id.widget_lyric, "")
                    }
                }
                PlaybackWidgetLayoutMode.COMPACT_4X1 -> {
                    partial.setTextViewText(R.id.widget_subtitle, normalized ?: artistFallback)
                    partial.setTextColor(
                        R.id.widget_subtitle,
                        if (normalized != null) lyricColor else secondaryColor,
                    )
                }
            }
            runCatching { manager.partiallyUpdateAppWidget(id, partial) }
                .onFailure { needFullRefresh.add(id) }
        }
        if (needFullRefresh.isNotEmpty()) {
            requestPlaybackRefresh(needFullRefresh.toIntArray())
        }
    }

    fun requestPlaybackRefresh(targetIds: IntArray? = null, onDone: (() -> Unit)? = null) {
        val ids = targetIds ?: installedPlaybackIds()
        if (ids.isEmpty()) {
            onDone?.invoke()
            return
        }
        synchronized(playbackJobLock) {
            playbackJob?.cancel()
            playbackJob = scope.launch {
                try {
                    refreshPlaybackWidgets(ids)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (t: Throwable) {
                    Log.w(TAG, "Playback widget refresh failed: ${t.message}")
                } finally {
                    onDone?.invoke()
                }
            }
        }
    }

    fun requestListeningWallRefresh(targetIds: IntArray? = null, onDone: (() -> Unit)? = null) {
        val ids = targetIds ?: installedListeningWallIds()
        if (ids.isEmpty()) {
            onDone?.invoke()
            return
        }
        ensureListeningWallObserverIfNeeded()
        wallJob?.cancel()
        wallJob = scope.launch {
            try {
                refreshListeningWallWidgets(ids)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                Log.w(TAG, "Listening wall widget refresh failed: ${t.message}")
            } finally {
                onDone?.invoke()
            }
        }
    }

    fun requestDiscoveryRefresh(targetIds: IntArray? = null, onDone: (() -> Unit)? = null) {
        val ids = targetIds ?: installedDiscoveryIds()
        if (ids.isEmpty()) {
            onDone?.invoke()
            return
        }
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            try {
                refreshDiscoveryWidgets(ids)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                Log.w(TAG, "Discovery widget refresh failed: ${t.message}")
            } finally {
                onDone?.invoke()
            }
        }
    }

    fun refreshAllInstalledWidgets() {
        if (installedPlaybackIds().isNotEmpty()) requestPlaybackRefresh()
        if (installedListeningWallIds().isNotEmpty()) requestListeningWallRefresh()
        if (installedDiscoveryIds().isNotEmpty()) requestDiscoveryRefresh()
    }

    suspend fun refreshPlaybackWidgets(targetIds: IntArray = installedPlaybackIds()) {
        if (targetIds.isEmpty()) return
        ensurePlaybackObserverIfNeeded()
        val manager = AppWidgetManager.getInstance(context)
        val isSystemDark = isSystemNightMode()
        val liveController = runCatching { playerController.get() }.getOrNull()
        val initialLiveSong = liveController?.currentSong?.value
        val startup = if (initialLiveSong == null) {
            runCatching { sessionRepository.startupSession.first() }.getOrNull()
        } else null
        val song = initialLiveSong ?: startup?.song

        val coverBitmap = song?.let { loadCachedArtwork(it.stableKey, it.albumArtUri, 320, coverCache) }

        // Re-read authoritative live state AFTER suspend & serialize Binder writes so a stale job
        // can NEVER overwrite a newer Play/Pause/Mode/Favorite state.
        val currentLiveSong = liveController?.currentSong?.value
        val effectiveSong = currentLiveSong ?: song
        val finalCover = if (effectiveSong?.stableKey != song?.stableKey) {
            effectiveSong?.let { loadCachedArtwork(it.stableKey, it.albumArtUri, 320, coverCache) }
        } else {
            coverBitmap
        }
        playbackPushMutex.withLock {
            currentCoroutineContext().ensureActive()
            val latestSong = liveController?.currentSong?.value ?: effectiveSong
            val latestCover = if (latestSong?.stableKey == effectiveSong?.stableKey) finalCover
            else latestSong?.let { coverCache.get(it.stableKey) }
            pushFullPlaybackWidgets(
                manager = manager,
                targetIds = targetIds,
                isSystemDark = isSystemDark,
                liveController = liveController,
                song = latestSong,
                coverBitmap = latestCover,
            )
        }
    }

    private fun pushFullPlaybackWidgets(
        manager: AppWidgetManager,
        targetIds: IntArray,
        isSystemDark: Boolean,
        liveController: PlayerController?,
        song: Song?,
        coverBitmap: Bitmap?,
    ) {
        val hasLiveSong = liveController?.currentSong?.value != null
        val playing = if (hasLiveSong) liveController.miniPlayPauseShowsPause.value else false
        val liked = if (hasLiveSong) lastFavoriteLiked else null
        val playMode = liveController?.playMode?.value ?: lastPlayMode
        val activeLyric = if (song?.stableKey == lastLyricSongKey) lastLyricLine else null

        lastSongKey = song?.stableKey
        lastPlaying = playing
        lastPlayMode = playMode

        val titleText = song?.title?.takeIf(String::isNotBlank) ?: context.getString(R.string.app_name)
        val artistText = song?.displayArtist ?: "轻触打开松果 SONG"
        val sourceIconRes = resolveWidgetSourceIconRes(song)

        var anyPushed = false
        for (appWidgetId in targetIds) {
            val config = WidgetConfigStore.loadPlaybackConfig(context, appWidgetId)
            val layoutMode = resolvePlaybackLayoutModeForWidget(manager, appWidgetId)
            val opts = runCatching { manager.getAppWidgetOptions(appWidgetId) }.getOrNull()
            val widgetWidthDp = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
            val widgetHeightDp = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
            val views = buildPlaybackRemoteViews(
                appWidgetId = appWidgetId,
                layoutMode = layoutMode,
                widgetWidthDp = widgetWidthDp,
                widgetHeightDp = widgetHeightDp,
                config = config,
                isSystemDark = isSystemDark,
                songKey = song?.stableKey,
                coverBitmap = coverBitmap,
                title = titleText,
                artist = artistText,
                sourceIconRes = sourceIconRes,
                lyricLine = activeLyric,
                playing = playing,
                favoriteLiked = liked,
                playMode = playMode,
            )
            runCatching {
                manager.updateAppWidget(appWidgetId, views)
                fullyRenderedPlaybackIds.add(appWidgetId)
                anyPushed = true
            }.onFailure { err ->
                Log.w(TAG, "updateAppWidget playback #$appWidgetId failed: ${err.message}")
            }
        }
        if (anyPushed) {
            lastPushedSongKey = song?.stableKey
            lastPushedPlaying = playing
            lastPushedFavoriteLiked = liked
            lastPushedPlayMode = playMode
        }
    }

    private fun buildPlaybackRemoteViews(
        appWidgetId: Int,
        layoutMode: PlaybackWidgetLayoutMode,
        widgetWidthDp: Int,
        widgetHeightDp: Int,
        config: PlaybackWidgetConfig,
        isSystemDark: Boolean,
        songKey: String?,
        coverBitmap: Bitmap?,
        title: String,
        artist: String,
        sourceIconRes: Int,
        lyricLine: String?,
        playing: Boolean,
        favoriteLiked: Boolean?,
        playMode: PlayMode,
        isPreview: Boolean = false,
    ): RemoteViews {
        val isSquareFullCover = layoutMode == PlaybackWidgetLayoutMode.SQUARE_2X2
        val effectiveStyle = if (isSquareFullCover) PlaybackWidgetStyle.FULL_COVER else config.style
        val metrics = computePlaybackBackdropMetrics(layoutMode, widgetWidthDp, widgetHeightDp)
        val densityScale = (context.resources.displayMetrics.density / 2.2f).coerceIn(1.0f, 1.55f)
        val bw = (metrics.widthPx * densityScale).toInt().coerceAtMost(840)
        val bh = (metrics.heightPx * densityScale).toInt().coerceAtMost(560)
        val radiusPx = metrics.cornerRadiusPx * densityScale
        val coverSize = (metrics.coverSizePx * densityScale).toInt().coerceIn(120, 240)
        val clipAndDrawRim = !usesSystemWidgetOutline()

        val coverId = coverBitmap?.takeIf { !it.isRecycled }?.let { System.identityHashCode(it) } ?: 0
        val backdropKey = "${songKey.orEmpty()}|$coverId|${effectiveStyle.name}|$isSquareFullCover|${config.tone.name}|${config.opacityPercent}|$isSystemDark|$bw|$bh|${radiusPx.toInt()}|$clipAndDrawRim"
        val surface = backdropCache.get(backdropKey)?.takeIf { !it.bitmap.isRecycled }
            ?: WidgetCanvasRenderer.renderPlaybackCardBackdrop(
                widthPx = bw,
                heightPx = bh,
                cornerRadiusPx = radiusPx,
                style = effectiveStyle,
                coverBitmap = coverBitmap,
                opacityPercent = config.opacityPercent,
                isSystemDark = isSystemDark,
                tone = config.tone,
                bottomAnchoredOverlay = isSquareFullCover,
                clipAndDrawRim = clipAndDrawRim,
            ).also { backdropCache.put(backdropKey, it) }
        val views = RemoteViews(context.packageName, playbackLayoutRes(layoutMode))
        views.setImageViewBitmap(R.id.widget_backdrop, surface.bitmap)
        applySystemWidgetRim(views, surface.useLightInk, config.opacityPercent)

        // Cover art thumbnail: 2×2 uses full-bleed cover background with no redundant mini cover;
        // 4×1 (MiniPlayer bar) & 4×2 show rounded cover art unless user explicitly chose FULL_COVER.
        val showCoverThumb = !isSquareFullCover && effectiveStyle != PlaybackWidgetStyle.FULL_COVER
        if (!isSquareFullCover) {
            if (!showCoverThumb) {
                views.setViewVisibility(R.id.widget_cover, View.GONE)
            } else {
                views.setViewVisibility(R.id.widget_cover, View.VISIBLE)
                val thumbKey = "${songKey.orEmpty()}|$coverId|$coverSize|${surface.useLightInk}"
                val roundedCover = roundedCoverCache.get(thumbKey)?.takeIf { !it.isRecycled }
                    ?: WidgetCanvasRenderer.renderRoundedCover(
                        source = coverBitmap,
                        sizePx = coverSize,
                        cornerRadiusPx = coverSize * 0.18f,
                        isDark = surface.useLightInk,
                    ).also { roundedCoverCache.put(thumbKey, it) }
                views.setImageViewBitmap(R.id.widget_cover, roundedCover)
            }
        }

        // Typography: static TextView when text fits; instant-start smooth scroll-to-end & return-to-start when overflowing.
        // Scale slot widths cleanly for wider n×1 (4×1, 5×1, 6×1...) and n×2 (4×2, 5×2, 6×2...) widgets.
        val (titleSlotWidthDp, titleTextSp) = when (layoutMode) {
            PlaybackWidgetLayoutMode.FULL_4X2 -> {
                val baseW = (if (widgetWidthDp > 0) widgetWidthDp else 328).toFloat()
                (baseW - 29f - (if (showCoverThumb) 88f else 0f) - 32f).coerceIn(132f, 640f) to 16.5f
            }
            PlaybackWidgetLayoutMode.COMPACT_4X1 -> {
                val baseW = (if (widgetWidthDp > 0) widgetWidthDp else 328).toFloat()
                // MiniPlayer bar: 22dp horiz padding + 57dp cover + 114dp 3-button cluster + 25dp source/gap
                (baseW - 22f - (if (showCoverThumb) 57f else 0f) - 114f - 25f).coerceIn(80f, 560f) to 14.5f
            }
            PlaybackWidgetLayoutMode.SQUARE_2X2 -> {
                val baseW = (if (widgetWidthDp > 0) widgetWidthDp else 156).toFloat()
                (baseW - 26f - 21f).coerceIn(84f, 240f) to 15f
            }
        }
        val fontScale = context.resources.configuration.fontScale
        bindOverflowScrollRow(
            views = views,
            text = title,
            textColor = surface.primaryTextColor,
            slotWidthDp = titleSlotWidthDp,
            textSizeSp = titleTextSp,
            bold = true,
            fontScale = fontScale,
            staticTextId = R.id.widget_title,
            shortBucket = OverflowFlipperBucket(R.id.widget_title_flipper_s, R.id.widget_title_s_0, R.id.widget_title_s_1),
            mediumBucket = OverflowFlipperBucket(R.id.widget_title_flipper_m, R.id.widget_title_m_0, R.id.widget_title_m_1),
            longBucket = if (layoutMode == PlaybackWidgetLayoutMode.FULL_4X2) {
                OverflowFlipperBucket(R.id.widget_title_flipper_l, R.id.widget_title_l_0, R.id.widget_title_l_1)
            } else null,
            forceStatic = isPreview,
        )
        // Hollow glass pinecone mark appears on 4×2 flagship card only (2×2 & 4×1 stay pure and uncluttered)
        if (layoutMode == PlaybackWidgetLayoutMode.FULL_4X2) {
            views.setImageViewResource(R.id.widget_song_logo, R.drawable.song_widget_pinecone_mark)
        }
        views.setImageViewResource(R.id.widget_source_icon, sourceIconRes)

        val showLyricNow = config.showLyrics && !lyricLine.isNullOrBlank()
        when (layoutMode) {
            PlaybackWidgetLayoutMode.FULL_4X2 -> {
                val baseW = (if (widgetWidthDp > 0) widgetWidthDp else 328).toFloat()
                val subtitleSlotWidthDp = (baseW - 29f - (if (showCoverThumb) 88f else 0f)).coerceIn(150f, 660f)
                bindOverflowScrollRow(
                    views = views,
                    text = artist,
                    textColor = surface.secondaryTextColor,
                    slotWidthDp = subtitleSlotWidthDp,
                    textSizeSp = 12.5f,
                    bold = false,
                    fontScale = fontScale,
                    staticTextId = R.id.widget_subtitle,
                    shortBucket = OverflowFlipperBucket(R.id.widget_subtitle_flipper_s, R.id.widget_subtitle_s_0, R.id.widget_subtitle_s_1),
                    mediumBucket = OverflowFlipperBucket(R.id.widget_subtitle_flipper_m, R.id.widget_subtitle_m_0, R.id.widget_subtitle_m_1),
                    longBucket = null,
                    forceStatic = isPreview,
                )
                views.setTextColor(R.id.widget_lyric, surface.lyricTextColor)
                if (showLyricNow) {
                    views.setViewVisibility(R.id.widget_lyric, View.VISIBLE)
                    views.setTextViewText(R.id.widget_lyric, lyricLine)
                } else {
                    // Keep INVISIBLE inside fixed-height 74dp column so lyric appearance/disappearance causes 0px layout shift
                    views.setViewVisibility(R.id.widget_lyric, View.INVISIBLE)
                    views.setTextViewText(R.id.widget_lyric, "")
                }
            }
            PlaybackWidgetLayoutMode.SQUARE_2X2 -> {
                views.setTextViewText(R.id.widget_subtitle, artist)
                views.setTextColor(R.id.widget_subtitle, surface.secondaryTextColor)
                views.setTextColor(R.id.widget_lyric, surface.lyricTextColor)
                if (showLyricNow) {
                    views.setViewVisibility(R.id.widget_lyric, View.VISIBLE)
                    views.setTextViewText(R.id.widget_lyric, lyricLine)
                } else {
                    views.setViewVisibility(R.id.widget_lyric, View.INVISIBLE)
                    views.setTextViewText(R.id.widget_lyric, "")
                }
            }
            PlaybackWidgetLayoutMode.COMPACT_4X1 -> {
                views.setTextViewText(R.id.widget_subtitle, if (showLyricNow) lyricLine else artist)
                views.setTextColor(
                    R.id.widget_subtitle,
                    if (showLyricNow) surface.lyricTextColor else surface.secondaryTextColor,
                )
            }
        }

        // Exact in-app 3D Soft Liquid control icons tailored per widget layout mode
        applySoftLiquidPlaybackIcons(
            views = views,
            layoutMode = layoutMode,
            useLightInk = surface.useLightInk,
            playing = playing,
            favoriteLiked = favoriteLiked,
            playMode = playMode,
        )

        if (!isPreview) {
            // Click actions: card body opens Player directly; active controls route to PlaybackService FGS
            views.setOnClickPendingIntent(
                R.id.widget_root_click,
                WidgetPendingIntents.activityDestination(context, WIDGET_DEST_PLAYER, 4100 + appWidgetId),
            )
            if (layoutMode == PlaybackWidgetLayoutMode.FULL_4X2) {
                views.setOnClickPendingIntent(
                    R.id.widget_btn_play_mode,
                    WidgetPendingIntents.playbackServiceAction(context, ACTION_WIDGET_CYCLE_PLAY_MODE, 4105),
                )
            }
            views.setOnClickPendingIntent(
                R.id.widget_btn_prev,
                WidgetPendingIntents.playbackServiceAction(context, ACTION_WIDGET_PREV, 4101),
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_play_pause,
                WidgetPendingIntents.playbackServiceAction(context, ACTION_WIDGET_PLAY_PAUSE, 4102),
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_next,
                WidgetPendingIntents.playbackServiceAction(context, ACTION_WIDGET_NEXT, 4103),
            )
            if (layoutMode == PlaybackWidgetLayoutMode.FULL_4X2) {
                views.setOnClickPendingIntent(
                    R.id.widget_btn_favorite,
                    WidgetPendingIntents.playbackServiceAction(context, ACTION_WIDGET_TOGGLE_FAVORITE, 4104),
                )
            }
        }
        return views
    }

    /**
     * Builds a 1:1 live RemoteViews matching the user's currently configured studio playback card
     * for [AppWidgetManager.EXTRA_APPWIDGET_PREVIEW] and Android 15+ [AppWidgetManager.setWidgetPreview].
     */
    internal fun buildPlaybackPinPreview(
        kind: WidgetConfigureKind,
        config: PlaybackWidgetConfig,
        song: Song?,
        coverBitmap: Bitmap?,
        isSystemDark: Boolean,
    ): RemoteViews {
        val (layoutMode, widthDp, heightDp) = when (kind) {
            WidgetConfigureKind.PLAYBACK_BAR -> Triple(PlaybackWidgetLayoutMode.COMPACT_4X1, 328, 72)
            WidgetConfigureKind.PLAYBACK_SQUARE -> Triple(PlaybackWidgetLayoutMode.SQUARE_2X2, 160, 160)
            else -> Triple(PlaybackWidgetLayoutMode.FULL_4X2, 328, 156)
        }
        val liveController = runCatching { playerController.get() }.getOrNull()
        val playing = liveController?.miniPlayPauseShowsPause?.value == true && liveController.currentSong.value != null
        val playMode = liveController?.playMode?.value ?: lastPlayMode
        val activeLyric = if (song?.stableKey == lastLyricSongKey) lastLyricLine else null
        return buildPlaybackRemoteViews(
            appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID,
            layoutMode = layoutMode,
            widgetWidthDp = widthDp,
            widgetHeightDp = heightDp,
            config = config,
            isSystemDark = isSystemDark,
            songKey = song?.stableKey,
            coverBitmap = coverBitmap,
            title = song?.title?.takeIf(String::isNotBlank) ?: context.getString(R.string.app_name),
            artist = song?.displayArtist ?: "轻触打开播放页",
            sourceIconRes = resolveWidgetSourceIconRes(song),
            lyricLine = if (config.showLyrics) (activeLyric ?: "文字有稳定的排版，光有真实的歌声") else null,
            playing = playing,
            favoriteLiked = lastFavoriteLiked ?: true,
            playMode = playMode,
            isPreview = true,
        )
    }

    /**
     * Builds a 1:1 live RemoteViews matching the user's configured Listening Wall card
     * for system pin confirmation & launcher preview.
     */
    internal fun buildListeningWallPinPreview(
        kind: WidgetConfigureKind,
        config: ListeningWallWidgetConfig,
        covers: Map<LocalDate, Bitmap>,
        todaySongs: Int,
        todayMinutes: Long,
        isSystemDark: Boolean,
    ): RemoteViews {
        val compact4x2 = kind == WidgetConfigureKind.LISTENING_WALL
        val today = LocalDate.now()
        val (cw, ch) = computeListeningWallCanvasSize(compact4x2, context.resources.displayMetrics.density)
        val clipAndDrawRim = !usesSystemWidgetOutline()
        val surface = WidgetCanvasRenderer.renderListeningWallCard(
            widthPx = cw,
            heightPx = ch,
            cornerRadiusPx = if (compact4x2) cw * 0.072f else cw * 0.074f,
            compact4x2 = compact4x2,
            today = today,
            dayCovers = covers,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
            clipAndDrawRim = clipAndDrawRim,
        )
        val views = RemoteViews(
            context.packageName,
            if (compact4x2) R.layout.widget_listening_wall_4x2 else R.layout.widget_listening_wall_4x4,
        )
        views.setImageViewBitmap(R.id.widget_wall_canvas, surface.bitmap)
        applySystemWidgetRim(views, surface.useLightInk, config.opacityPercent)
        val todayLabel = today.format(MONTH_DAY_FORMATTER)
        views.setTextViewText(R.id.widget_wall_date, todayLabel)
        views.setTextColor(R.id.widget_wall_date, surface.primaryTextColor)
        if (compact4x2) {
            views.setTextViewText(R.id.widget_wall_primary_stat, "$todaySongs 首")
            views.setTextColor(R.id.widget_wall_primary_stat, surface.primaryTextColor)
            views.setTextViewText(R.id.widget_wall_secondary_stat, "$todayMinutes 分钟")
            views.setTextColor(R.id.widget_wall_secondary_stat, surface.secondaryTextColor)
        } else {
            views.setTextViewText(R.id.widget_wall_primary_stat, "$todaySongs 首  $todayMinutes 分钟")
            views.setTextColor(R.id.widget_wall_primary_stat, surface.secondaryTextColor)
        }
        return views
    }

    /**
     * Builds a 1:1 live RemoteViews matching the user's configured Discovery card
     * for system pin confirmation & launcher preview.
     */
    internal fun buildDiscoveryPinPreview(
        kind: WidgetConfigureKind,
        config: DiscoveryWidgetConfig,
        coverBitmap: Bitmap?,
        isSystemDark: Boolean,
    ): RemoteViews {
        val compact2x2 = kind == WidgetConfigureKind.DISCOVERY_COMPACT
        val labels = resolveDiscoveryModeLabels(config.preferredSource)
        val clipAndDrawRim = !usesSystemWidgetOutline()
        val cardSurface = WidgetCanvasRenderer.renderPlaybackCardBackdrop(
            widthPx = if (compact2x2) 480 else 640,
            heightPx = if (compact2x2) 480 else 320,
            cornerRadiusPx = 56f,
            style = PlaybackWidgetStyle.FROSTED_GLASS,
            coverBitmap = coverBitmap,
            opacityPercent = config.opacityPercent,
            isSystemDark = isSystemDark,
            tone = config.tone,
            clipAndDrawRim = clipAndDrawRim,
        )
        val tileDailyBmp = WidgetCanvasRenderer.renderDiscoveryTileBackdrop(
            coverBitmap = null,
            widthPx = if (compact2x2) 360 else 220,
            heightPx = if (compact2x2) 168 else 240,
            cornerRadiusPx = 36f,
            startColor = 0xFF3A5B86.toInt(),
            endColor = 0xFF21314B.toInt(),
            activeHighlight = false,
        )
        val tileRoamBmp = WidgetCanvasRenderer.renderDiscoveryTileBackdrop(
            coverBitmap = null,
            widthPx = if (compact2x2) 176 else 220,
            heightPx = if (compact2x2) 168 else 240,
            cornerRadiusPx = 36f,
            startColor = 0xFF2A6274.toInt(),
            endColor = 0xFF1A3A47.toInt(),
            activeHighlight = false,
        )
        val tileHeartBmp = WidgetCanvasRenderer.renderDiscoveryTileBackdrop(
            coverBitmap = null,
            widthPx = if (compact2x2) 176 else 220,
            heightPx = if (compact2x2) 168 else 240,
            cornerRadiusPx = 36f,
            startColor = 0xFF7B3552.toInt(),
            endColor = 0xFF471F31.toInt(),
            activeHighlight = false,
        )
        val views = RemoteViews(
            context.packageName,
            if (compact2x2) R.layout.widget_discovery_2x2 else R.layout.widget_discovery_4x2,
        )
        views.setImageViewBitmap(R.id.widget_backdrop, cardSurface.bitmap)
        applySystemWidgetRim(views, cardSurface.useLightInk, config.opacityPercent)
        views.setImageViewBitmap(R.id.widget_tile_daily_bg, tileDailyBmp)
        views.setImageViewBitmap(R.id.widget_tile_roam_bg, tileRoamBmp)
        views.setImageViewBitmap(R.id.widget_tile_heartbeat_bg, tileHeartBmp)
        views.setImageViewResource(R.id.widget_disc_source_icon, resolveWidgetSourceIconRes(labels.source))
        views.setTextViewText(R.id.widget_disc_header, "发现音乐")
        views.setTextColor(R.id.widget_disc_header, cardSurface.primaryTextColor)
        if (compact2x2) {
            views.setTextViewText(R.id.widget_tile_daily_title, labels.dailyTitle)
            views.setTextViewText(R.id.widget_tile_roam_title, labels.roamShortTitle)
            views.setTextViewText(R.id.widget_tile_heartbeat_title, labels.heartbeatShortTitle)
        } else {
            views.setTextViewText(R.id.widget_tile_daily_title, labels.dailyTitle)
            views.setTextViewText(R.id.widget_tile_daily_sub, labels.dailySub)
            views.setTextViewText(R.id.widget_tile_roam_title, labels.roamTitle)
            views.setTextViewText(R.id.widget_tile_roam_sub, labels.roamSub)
            views.setTextViewText(R.id.widget_tile_heartbeat_title, labels.heartbeatTitle)
            views.setTextViewText(R.id.widget_tile_heartbeat_sub, labels.heartbeatSub)
        }
        return views
    }

    private data class OverflowFlipperBucket(
        val flipperId: Int,
        val textId0: Int,
        val textId1: Int,
    )

    private fun bindOverflowScrollRow(
        views: RemoteViews,
        text: String,
        textColor: Int,
        slotWidthDp: Float,
        textSizeSp: Float,
        bold: Boolean,
        fontScale: Float,
        staticTextId: Int,
        shortBucket: OverflowFlipperBucket,
        mediumBucket: OverflowFlipperBucket,
        longBucket: OverflowFlipperBucket?,
        forceStatic: Boolean = false,
    ) {
        val clean = text.replace('\n', ' ').trim()
        views.setTextViewText(staticTextId, clean)
        views.setTextColor(staticTextId, textColor)
        val allBuckets = listOfNotNull(shortBucket, mediumBucket, longBucket)
        if (forceStatic) {
            views.setViewVisibility(staticTextId, View.VISIBLE)
            allBuckets.forEach { views.setViewVisibility(it.flipperId, View.GONE) }
            return
        }
        val overflowRatio = WidgetCanvasRenderer.measureTextOverflowRatio(
            text = clean,
            slotWidthDp = slotWidthDp,
            textSizeSp = textSizeSp,
            bold = bold,
            fontScale = fontScale,
        )
        if (overflowRatio <= 0.01f) {
            views.setViewVisibility(staticTextId, View.VISIBLE)
            allBuckets.forEach { views.setViewVisibility(it.flipperId, View.GONE) }
            return
        }
        val activeBucket = when {
            overflowRatio <= 0.30f -> shortBucket
            overflowRatio <= 0.65f || longBucket == null -> mediumBucket
            else -> longBucket
        }
        views.setViewVisibility(staticTextId, View.GONE)
        allBuckets.forEach { bucket ->
            if (bucket === activeBucket) {
                views.setViewVisibility(bucket.flipperId, View.VISIBLE)
                views.setTextViewText(bucket.textId0, clean)
                views.setTextColor(bucket.textId0, textColor)
                views.setTextViewText(bucket.textId1, clean)
                views.setTextColor(bucket.textId1, textColor)
                // Trigger inAnimation immediately so scrolling starts smoothly after 0.65s instead of freezing
                views.showNext(bucket.flipperId)
            } else {
                views.setViewVisibility(bucket.flipperId, View.GONE)
            }
        }
    }

    private fun applySoftLiquidPlaybackIcons(
        views: RemoteViews,
        layoutMode: PlaybackWidgetLayoutMode,
        useLightInk: Boolean,
        playing: Boolean,
        favoriteLiked: Boolean?,
        playMode: PlayMode,
    ) {
        // Match exact in-app NowPlayingScreen / MiniPlayer / SoftLiquidIcons palette:
        // luminous 3D Pearl White (tint = null) + #FF7085 Coral Rose for active PlayMode & Favorite,
        // with a delicate elevation shadow on light frosted glass cards so white icons remain crisp.
        val lightShadow = !useLightInk
        val activeTint = 0xFFFF7085.toInt()
        val restingAlpha = 0.76f

        if (layoutMode == PlaybackWidgetLayoutMode.FULL_4X2) {
            val modeRes = resolveSoftLiquidPlayModeDrawableRes(playMode)
            val modeActive = playMode != PlayMode.LIST_LOOP
            val modeBmp = WidgetCanvasRenderer.renderSoftLiquidIcon(
                context = context,
                drawableRes = modeRes,
                tintArgb = if (modeActive) activeTint else null,
                alphaFrac = if (modeActive) 1.0f else restingAlpha,
                lightSurfaceShadow = lightShadow,
            )
            if (modeBmp != null) views.setImageViewBitmap(R.id.widget_btn_play_mode, modeBmp)
            else views.setImageViewResource(R.id.widget_btn_play_mode, modeRes)
        }

        val prevBmp = WidgetCanvasRenderer.renderSoftLiquidIcon(
            context = context,
            drawableRes = R.drawable.soft_liquid_previous,
            tintArgb = null,
            alphaFrac = 1.0f,
            lightSurfaceShadow = lightShadow,
        )
        if (prevBmp != null) views.setImageViewBitmap(R.id.widget_btn_prev, prevBmp)
        else views.setImageViewResource(R.id.widget_btn_prev, R.drawable.soft_liquid_previous)

        val playRes = if (playing) R.drawable.soft_liquid_pause else R.drawable.soft_liquid_play
        val playBmp = WidgetCanvasRenderer.renderSoftLiquidIcon(
            context = context,
            drawableRes = playRes,
            tintArgb = null,
            alphaFrac = 1.0f,
            lightSurfaceShadow = lightShadow,
        )
        if (playBmp != null) views.setImageViewBitmap(R.id.widget_btn_play_pause, playBmp)
        else views.setImageViewResource(R.id.widget_btn_play_pause, playRes)

        val nextBmp = WidgetCanvasRenderer.renderSoftLiquidIcon(
            context = context,
            drawableRes = R.drawable.soft_liquid_next,
            tintArgb = null,
            alphaFrac = 1.0f,
            lightSurfaceShadow = lightShadow,
        )
        if (nextBmp != null) views.setImageViewBitmap(R.id.widget_btn_next, nextBmp)
        else views.setImageViewResource(R.id.widget_btn_next, R.drawable.soft_liquid_next)

        if (layoutMode == PlaybackWidgetLayoutMode.FULL_4X2) {
            val favLiked = favoriteLiked == true
            val favBmp = WidgetCanvasRenderer.renderSoftLiquidIcon(
                context = context,
                drawableRes = R.drawable.soft_liquid_favorite,
                tintArgb = if (favLiked) activeTint else null,
                alphaFrac = if (favLiked) 1.0f else restingAlpha,
                lightSurfaceShadow = lightShadow,
            )
            if (favBmp != null) views.setImageViewBitmap(R.id.widget_btn_favorite, favBmp)
            else views.setImageViewResource(R.id.widget_btn_favorite, R.drawable.soft_liquid_favorite)
        }
    }

    suspend fun refreshListeningWallWidgets(targetIds: IntArray = installedListeningWallIds()) {
        if (targetIds.isEmpty()) return
        val manager = AppWidgetManager.getInstance(context)
        val isSystemDark = isSystemNightMode()
        val today = LocalDate.now()
        val includeShort = runCatching { settingsRepository.archiveIncludeShortPreviews.first() }.getOrDefault(false)
        val excludedSources = runCatching { settingsRepository.listeningCalendarExcludedSources.first() }.getOrDefault(emptySet())

        val todayArchive = runCatching {
            archiveRepository.day(
                date = today,
                limit = 1,
                includeShortListening = includeShort,
                excludedSources = excludedSources,
            )
        }.getOrNull()
        val todayHeartCount = runCatching { dailyHeartRepository.history.first()?.countOn(today) }.getOrNull()
        val calendarCovers = runCatching {
            archiveRepository.calendarCovers(
                month = YearMonth.from(today),
                today = today,
                includeShortListening = includeShort,
                wall = true,
                prefetchNeighbours = true,
                excludedSources = excludedSources,
            )
        }.getOrDefault(emptyList())

        // Load real covers for the recent 35-day window in bounded parallel batches
        val cutoffDate = today.minusDays(42)
        val recentCoverEntries = calendarCovers.filter { !it.date.isBefore(cutoffDate) && !it.date.isAfter(today) }
        val semaphore = Semaphore(6)
        val loadedBitmaps: Map<LocalDate, Bitmap> = coroutineScope {
            recentCoverEntries.mapNotNull { entry ->
                val rawUri = entry.reference.metadata.coverUri?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val bmp = loadCachedArtwork(
                            cacheKey = "w2_${entry.reference.trackKey}_${rawUri.hashCode()}",
                            uri = Uri.parse(rawUri),
                            sizePx = 224,
                            cache = wallThumbCache,
                        )
                        bmp?.let { entry.date to it }
                    }
                }
            }.awaitAll().filterNotNull().toMap()
        }

        val todaySongs = todayArchive?.totalTrackCount ?: 0
        val todayMinutes = (((todayArchive?.recordedListenedMs ?: 0L) + (todayArchive?.legacyListenedMs ?: 0L)) / 60_000L)
            .coerceAtLeast(0L)
        val todayLabel = today.format(MONTH_DAY_FORMATTER)
        val compactPrimaryStat = "$todaySongs 首"
        val compactSecondaryStat = buildString {
            append("${todayMinutes} 分钟")
            if (todayHeartCount != null && todayHeartCount > 0) {
                append(" · ♥ $todayHeartCount")
            }
        }
        val calendarRightStat = "$todaySongs 首  $todayMinutes 分钟"
        val displayDensity = context.resources.displayMetrics.density
        val clipAndDrawRim = !usesSystemWidgetOutline()
        runCatching {
            val sysRadDp = context.resources.getDimension(R.dimen.widget_corner_radius) / displayDensity
            Log.i(TAG, "ListeningWall refresh: ids=${targetIds.size} covers=${loadedBitmaps.size} sysCornerDp=$sysRadDp api=${Build.VERSION.SDK_INT}")
        }

        for (appWidgetId in targetIds) {
            val config = WidgetConfigStore.loadListeningWallConfig(context, appWidgetId)
            val layoutMode = resolveListeningWallLayoutModeForWidget(manager, appWidgetId)
            val compact4x2 = layoutMode == ListeningWallLayoutMode.COMPACT_4X2
            val (cw, ch) = computeListeningWallCanvasSize(compact4x2, displayDensity)
            val surface = WidgetCanvasRenderer.renderListeningWallCard(
                widthPx = cw,
                heightPx = ch,
                cornerRadiusPx = if (compact4x2) cw * 0.072f else cw * 0.074f,
                compact4x2 = compact4x2,
                today = today,
                dayCovers = loadedBitmaps,
                opacityPercent = config.opacityPercent,
                isSystemDark = isSystemDark,
                tone = config.tone,
                clipAndDrawRim = clipAndDrawRim,
            )
            val views = RemoteViews(
                context.packageName,
                if (compact4x2) R.layout.widget_listening_wall_4x2 else R.layout.widget_listening_wall_4x4,
            )
            views.setImageViewBitmap(R.id.widget_wall_canvas, surface.bitmap)
            applySystemWidgetRim(views, surface.useLightInk, config.opacityPercent)
            views.setTextViewText(R.id.widget_wall_date, todayLabel)
            views.setTextColor(R.id.widget_wall_date, surface.primaryTextColor)
            if (compact4x2) {
                views.setTextViewText(R.id.widget_wall_primary_stat, compactPrimaryStat)
                views.setTextColor(R.id.widget_wall_primary_stat, surface.primaryTextColor)
                views.setTextViewText(R.id.widget_wall_secondary_stat, compactSecondaryStat)
                views.setTextColor(R.id.widget_wall_secondary_stat, surface.secondaryTextColor)
            } else {
                views.setTextViewText(R.id.widget_wall_primary_stat, calendarRightStat)
                views.setTextColor(R.id.widget_wall_primary_stat, surface.secondaryTextColor)
            }
            views.setOnClickPendingIntent(
                R.id.widget_wall_click,
                WidgetPendingIntents.activityDestination(context, WIDGET_DEST_ARCHIVE, 4200 + appWidgetId),
            )
            runCatching { manager.updateAppWidget(appWidgetId, views) }
                .onFailure { err -> Log.w(TAG, "updateAppWidget wall #$appWidgetId failed: ${err.message}") }
        }
    }

    suspend fun refreshDiscoveryWidgets(targetIds: IntArray = installedDiscoveryIds()) {
        if (targetIds.isEmpty()) return
        val manager = AppWidgetManager.getInstance(context)
        val isSystemDark = isSystemNightMode()
        val activeSelection = runCatching { mineLayoutRepository.sourceSwitcherSelection.first() }.getOrNull()
        val activeSource = browsingBuiltinSource(activeSelection)
        val activePlaylistKey = runCatching { playerController.get().queuePlaylistKey.value }.getOrNull()

        // Ensure lightweight disk preview covers are restored on cold process start.
        runCatching { platformDiscoveryRepository.restoreDiskCaches() }
        runCatching { neteaseAccountRepository.restorePersonalFmPreviewDiskCache() }
        runCatching { neteaseAccountRepository.restoreHeartbeatPreviewDiskCache() }

        val discoveryCovers = platformDiscoveryRepository.previewCovers.value
        val neteaseDailyCoverUrl = neteaseAccountRepository.peekCachedDailySongs().firstOrNull()?.remoteArtworkUrl
        val neteaseFmCoverUrl = neteaseAccountRepository.personalFmPreviewSongs.value.firstOrNull()?.remoteArtworkUrl
        val neteaseHeartCoverUrl = neteaseAccountRepository.heartbeatPreviewSongs.value.firstOrNull()?.remoteArtworkUrl

        for (appWidgetId in targetIds) {
            val config = WidgetConfigStore.loadDiscoveryConfig(context, appWidgetId)
            val labels = resolveDiscoveryModeLabels(config.preferredSource ?: activeSource)
            val layoutMode = resolveDiscoveryLayoutModeForWidget(manager, appWidgetId)
            val compact2x2 = layoutMode == DiscoveryLayoutMode.COMPACT_2X2

            val (dailyUrl, roamUrl, heartUrl) = when (labels.source) {
                MusicSource.QQ -> Triple(null, discoveryCovers["qq_brush"], discoveryCovers["qq_guess"])
                MusicSource.KUGOU -> Triple(null, discoveryCovers["kugou_brush"], discoveryCovers["kugou_guess"])
                MusicSource.BODIAN -> Triple(
                    null,
                    discoveryCovers["bodian_${BodianDiscoveryMode.PRIVATE_RECOMMEND.id}"],
                    discoveryCovers["bodian_${BodianDiscoveryMode.FRESH_EXPLORE.id}"],
                )
                else -> Triple(neteaseDailyCoverUrl, neteaseFmCoverUrl, neteaseHeartCoverUrl)
            }

            val dailyBmp = dailyUrl?.let { loadCachedArtwork("d2_daily_${it.hashCode()}", Uri.parse(it), 224, coverCache) }
            val roamBmp = roamUrl?.let { loadCachedArtwork("d2_roam_${it.hashCode()}", Uri.parse(it), 224, coverCache) }
            val heartBmp = heartUrl?.let { loadCachedArtwork("d2_heart_${it.hashCode()}", Uri.parse(it), 224, coverCache) }
            val clipAndDrawRim = !usesSystemWidgetOutline()

            val cardSurface = WidgetCanvasRenderer.renderPlaybackCardBackdrop(
                widthPx = if (compact2x2) 480 else 640,
                heightPx = if (compact2x2) 480 else 320,
                cornerRadiusPx = 56f,
                style = PlaybackWidgetStyle.FROSTED_GLASS,
                coverBitmap = dailyBmp ?: roamBmp ?: heartBmp,
                opacityPercent = config.opacityPercent,
                isSystemDark = isSystemDark,
                tone = config.tone,
                clipAndDrawRim = clipAndDrawRim,
            )

            val roamActive = when (labels.source) {
                MusicSource.NETEASE -> activePlaylistKey == NETEASE_PERSONAL_FM_PLAYLIST_KEY
                MusicSource.QQ -> activePlaylistKey?.startsWith(QQ_BRUSH_PLAYLIST_PREFIX) == true
                MusicSource.KUGOU -> activePlaylistKey?.startsWith(KUGOU_BRUSH_PLAYLIST_PREFIX) == true
                MusicSource.BODIAN -> activePlaylistKey == BodianDiscoveryMode.PRIVATE_RECOMMEND.playlistKey
                else -> false
            }
            val heartActive = when (labels.source) {
                MusicSource.NETEASE -> activePlaylistKey == NETEASE_HEARTBEAT_KEY
                MusicSource.QQ -> activePlaylistKey == QQ_GUESS_LIKE_PLAYLIST_KEY
                MusicSource.KUGOU -> activePlaylistKey == KUGOU_GUESS_LIKE_PLAYLIST_KEY
                MusicSource.BODIAN -> activePlaylistKey == BodianDiscoveryMode.FRESH_EXPLORE.playlistKey
                else -> false
            }

            val tileDailyBmp = WidgetCanvasRenderer.renderDiscoveryTileBackdrop(
                coverBitmap = dailyBmp,
                widthPx = if (compact2x2) 360 else 220,
                heightPx = if (compact2x2) 168 else 240,
                cornerRadiusPx = 36f,
                startColor = 0xFF3A5B86.toInt(),
                endColor = 0xFF21314B.toInt(),
                activeHighlight = false,
            )
            val tileRoamBmp = WidgetCanvasRenderer.renderDiscoveryTileBackdrop(
                coverBitmap = roamBmp,
                widthPx = if (compact2x2) 176 else 220,
                heightPx = if (compact2x2) 168 else 240,
                cornerRadiusPx = 36f,
                startColor = 0xFF2A6274.toInt(),
                endColor = 0xFF1A3A47.toInt(),
                activeHighlight = roamActive,
            )
            val tileHeartBmp = WidgetCanvasRenderer.renderDiscoveryTileBackdrop(
                coverBitmap = heartBmp,
                widthPx = if (compact2x2) 176 else 220,
                heightPx = if (compact2x2) 168 else 240,
                cornerRadiusPx = 36f,
                startColor = 0xFF7B3552.toInt(),
                endColor = 0xFF471F31.toInt(),
                activeHighlight = heartActive,
            )

            val views = RemoteViews(
                context.packageName,
                if (compact2x2) R.layout.widget_discovery_2x2 else R.layout.widget_discovery_4x2,
            )
            views.setImageViewBitmap(R.id.widget_backdrop, cardSurface.bitmap)
            applySystemWidgetRim(views, cardSurface.useLightInk, config.opacityPercent)
            views.setImageViewBitmap(R.id.widget_tile_daily_bg, tileDailyBmp)
            views.setImageViewBitmap(R.id.widget_tile_roam_bg, tileRoamBmp)
            views.setImageViewBitmap(R.id.widget_tile_heartbeat_bg, tileHeartBmp)
            views.setImageViewResource(R.id.widget_disc_source_icon, resolveWidgetSourceIconRes(labels.source))

            if (compact2x2) {
                views.setTextViewText(R.id.widget_disc_header, "发现")
                views.setTextColor(R.id.widget_disc_header, cardSurface.primaryTextColor)
                views.setTextViewText(R.id.widget_tile_daily_title, labels.dailyTitle)
                views.setTextViewText(R.id.widget_tile_roam_title, labels.roamShortTitle)
                views.setTextViewText(R.id.widget_tile_heartbeat_title, labels.heartbeatShortTitle)
            } else {
                views.setTextViewText(R.id.widget_disc_header, "发现好音乐")
                views.setTextColor(R.id.widget_disc_header, cardSurface.primaryTextColor)
                views.setTextViewText(R.id.widget_tile_daily_title, labels.dailyTitle)
                views.setTextViewText(R.id.widget_tile_daily_sub, labels.dailySub)
                views.setTextViewText(R.id.widget_tile_roam_title, labels.roamTitle)
                views.setTextViewText(R.id.widget_tile_roam_sub, if (roamActive) "播放中" else labels.roamSub)
                views.setTextViewText(R.id.widget_tile_heartbeat_title, labels.heartbeatTitle)
                views.setTextViewText(R.id.widget_tile_heartbeat_sub, if (heartActive) "播放中" else labels.heartbeatSub)
            }

            views.setOnClickPendingIntent(
                R.id.widget_tile_daily,
                WidgetPendingIntents.activityDestination(
                    context = context,
                    destination = WIDGET_DEST_DAILY,
                    requestCode = 4300 + appWidgetId * 3,
                    source = labels.source,
                ),
            )
            views.setOnClickPendingIntent(
                R.id.widget_tile_roam,
                WidgetPendingIntents.playbackServiceAction(
                    context = context,
                    action = ACTION_WIDGET_PLAY_ROAM,
                    requestCode = 4301 + appWidgetId * 3,
                    source = labels.source,
                ),
            )
            views.setOnClickPendingIntent(
                R.id.widget_tile_heartbeat,
                WidgetPendingIntents.playbackServiceAction(
                    context = context,
                    action = ACTION_WIDGET_PLAY_HEARTBEAT,
                    requestCode = 4302 + appWidgetId * 3,
                    source = labels.source,
                ),
            )

            runCatching { manager.updateAppWidget(appWidgetId, views) }
                .onFailure { err -> Log.w(TAG, "updateAppWidget discovery #$appWidgetId failed: ${err.message}") }
        }
    }

    /** Loads an artwork bitmap through the app's existing Coil caches, guaranteeing a software ARGB_8888 copy. */
    suspend fun loadArtworkBitmapForPreview(uri: Uri, sizePx: Int = 256): Bitmap? =
        loadCachedArtwork("preview_${uri.hashCode()}_$sizePx", uri, sizePx, coverCache)

    private suspend fun loadCachedArtwork(
        cacheKey: String,
        uri: Uri,
        sizePx: Int,
        cache: LruCache<String, Bitmap>,
    ): Bitmap? {
        cache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(ArtworkRequest(uri))
                    .size(sizePx)
                    .scale(Scale.FIT)
                    .allowHardware(false)
                    .build()
                val result = SingletonImageLoader.get(context).execute(request)
                val drawable = (result as? SuccessResult)?.image?.asDrawable(context.resources) ?: return@runCatching null
                val bitmap = when (drawable) {
                    is BitmapDrawable -> {
                        val b = drawable.bitmap
                        if (b.isRecycled) null
                        else if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false)
                        else b
                    }
                    else -> {
                        val w = drawable.intrinsicWidth.coerceIn(1, sizePx)
                        val h = drawable.intrinsicHeight.coerceIn(1, sizePx)
                        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { out ->
                            val c = Canvas(out)
                            drawable.setBounds(0, 0, w, h)
                            drawable.draw(c)
                        }
                    }
                }
                if (bitmap != null && !bitmap.isRecycled) {
                    cache.put(cacheKey, bitmap)
                }
                bitmap
            }.getOrNull()
        }
    }

    private fun widgetIdsFor(providerClass: Class<*>): IntArray = runCatching {
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, providerClass))
    }.getOrDefault(IntArray(0))

    private fun resolvePlaybackLayoutModeForWidget(
        manager: AppWidgetManager,
        appWidgetId: Int,
    ): PlaybackWidgetLayoutMode {
        val providerName = runCatching { manager.getAppWidgetInfo(appWidgetId)?.provider?.className }.getOrNull()
        val (defaultW, defaultH) = when {
            providerName?.endsWith("SongPlaybackSquareWidgetProvider") == true -> 160 to 160
            providerName?.endsWith("SongPlaybackBarWidgetProvider") == true -> 328 to 72
            else -> 328 to 156
        }
        val opts = runCatching { manager.getAppWidgetOptions(appWidgetId) }.getOrNull()
        val minW = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)?.takeIf { it > 0 } ?: defaultW
        val minH = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)?.takeIf { it > 0 } ?: defaultH
        return resolvePlaybackWidgetLayoutMode(minW, minH)
    }

    private fun resolveListeningWallLayoutModeForWidget(
        manager: AppWidgetManager,
        appWidgetId: Int,
    ): ListeningWallLayoutMode {
        val providerName = runCatching { manager.getAppWidgetInfo(appWidgetId)?.provider?.className }.getOrNull()
        val defaultH = if (providerName?.endsWith("SongListeningWallLargeWidgetProvider") == true) 320 else 120
        val opts = runCatching { manager.getAppWidgetOptions(appWidgetId) }.getOrNull()
        val minW = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)?.takeIf { it > 0 } ?: 250
        val minH = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)?.takeIf { it > 0 } ?: defaultH
        return resolveListeningWallLayoutMode(minW, minH)
    }

    private fun resolveDiscoveryLayoutModeForWidget(
        manager: AppWidgetManager,
        appWidgetId: Int,
    ): DiscoveryLayoutMode {
        val providerName = runCatching { manager.getAppWidgetInfo(appWidgetId)?.provider?.className }.getOrNull()
        val defaultW = if (providerName?.endsWith("SongDiscoveryCompactWidgetProvider") == true) 160 else 280
        val opts = runCatching { manager.getAppWidgetOptions(appWidgetId) }.getOrNull()
        val minW = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)?.takeIf { it > 0 } ?: defaultW
        val minH = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120)?.takeIf { it > 0 } ?: 120
        return resolveDiscoveryLayoutMode(minW, minH)
    }

    private fun playbackLayoutRes(mode: PlaybackWidgetLayoutMode): Int = when (mode) {
        PlaybackWidgetLayoutMode.FULL_4X2 -> R.layout.widget_playback_4x2
        PlaybackWidgetLayoutMode.COMPACT_4X1 -> R.layout.widget_playback_4x1
        PlaybackWidgetLayoutMode.SQUARE_2X2 -> R.layout.widget_playback_2x2
    }

    private fun isSystemNightMode(): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}
