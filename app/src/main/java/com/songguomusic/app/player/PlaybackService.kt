package com.songguomusic.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.media3.common.HeartRating
import androidx.media3.common.Player
import androidx.media3.common.Rating
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionError
import com.songguomusic.app.MainActivity
import com.songguomusic.app.R
import coil3.asDrawable
import coil3.request.allowHardware
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.util.AppIconManager
import com.songguomusic.app.widget.ACTION_WIDGET_CYCLE_PLAY_MODE
import com.songguomusic.app.widget.ACTION_WIDGET_NEXT
import com.songguomusic.app.widget.ACTION_WIDGET_PLAY_HEARTBEAT
import com.songguomusic.app.widget.ACTION_WIDGET_PLAY_PAUSE
import com.songguomusic.app.widget.ACTION_WIDGET_PLAY_ROAM
import com.songguomusic.app.widget.ACTION_WIDGET_PREV
import com.songguomusic.app.widget.ACTION_WIDGET_TOGGLE_FAVORITE
import com.songguomusic.app.widget.EXTRA_WIDGET_ACTION_SOURCE
import com.songguomusic.app.widget.SongWidgetUpdater
import com.songguomusic.app.widget.WidgetDiscoveryPlaybackRunner
import com.songguomusic.app.widget.isWidgetPlaybackAction
import javax.inject.Inject

/**
 * 前台媒体服务：系统通知栏 / 锁屏 / 蓝牙按键都由它接管。
 */
@UnstableApi
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {

    companion object {
        private const val ADD_FAVORITE = "com.songguomusic.app.ADD_FAVORITE"
        private const val REMOVE_FAVORITE = "com.songguomusic.app.REMOVE_FAVORITE"
    }

    @Inject
    lateinit var playerController: PlayerController

    @Inject
    lateinit var favorites: MediaSessionFavorites

    @Inject
    lateinit var liveLyricsBridge: SystemLiveLyricsBridge

    @Inject
    lateinit var fluidLiveUpdates: FluidLiveUpdateCoordinator

    @Inject
    lateinit var desktopLyricsOverlay: DesktopLyricsOverlayManager

    @Inject
    lateinit var widgetUpdater: SongWidgetUpdater

    @Inject
    lateinit var widgetDiscoveryRunner: WidgetDiscoveryPlaybackRunner

    private var mediaSession: MediaSession? = null
    private var sessionPlayer: MediaSessionPlayer? = null
    private val serviceExceptionHandler = kotlinx.coroutines.CoroutineExceptionHandler { _, error ->
        android.util.Log.w("PlaybackService", "Background playback service coroutine fault: ${error.javaClass.simpleName}")
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + serviceExceptionHandler)
    private var favoriteState = SystemFavoriteState.Empty
    private var liveMetadataState = SystemLiveMetadataState.Empty
    private var favoriteChanging = false
    private var onlineTransitionGrace: Job? = null
    private var releaseOnlineTransitionGrace = false
    private var notificationUpdateSuppressed = false
    private var startingForegroundPromoted = false
    private val artworkNotificationHandler = Handler(Looper.getMainLooper())
    private var pendingArtworkNotificationSession: MediaSession? = null
    private var favoriteCommandToken = java.util.UUID.randomUUID().toString()
    private fun favoriteCommand(liked: Boolean) = SessionCommand(
        "${if (liked) ADD_FAVORITE else REMOVE_FAVORITE}:$favoriteCommandToken", Bundle.EMPTY,
    )
    private data class FavoriteConnection(val playerCommands: Player.Commands, val history: SystemRatingHistory)
    private data class WidgetPlaybackSnapshot(
        val song: com.songguomusic.app.data.model.Song?,
        val playing: Boolean,
        val playMode: PlayMode,
        val playlistKey: String?,
    )
    private val favoriteConnections = mutableMapOf<MediaSession.ControllerInfo, FavoriteConnection>()

    override fun onCreate() {
        super.onCreate()
        playerController.playbackServiceAttached = true
        // Cold-started Bluetooth / MediaButton / OEM island binds may start PlaybackService before MainActivity;
        // ensure saved queue restoration begins immediately so Play commands don't hit an empty timeline.
        playerController.restoreSession()
        setListener(object : MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                playerController.onPlaybackServiceStartRejected()
            }
        })
        setMediaNotificationProvider(ArtworkNotificationProvider(
            SongMediaNotificationProvider(this), this, ::refreshNotificationAfterArtwork,
        ))
        // Media3 1.11 defaults to a 10-minute foreground timeout; 15 s is still too tight when
        // online URL resolution / retries run under Doze in the background. Use a 60 s grace.
        setForegroundServiceTimeoutMs(60_000L)
        // Retain the media notification across transient STATE_IDLE (e.g. stream recovery / stop
        // before re-prepare) so MediaNotificationManager.shouldShowNotification() never calls
        // removeNotification() -> stopForeground(true) mid-transition in the background.
        setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_AFTER_STOP_OR_ERROR)
        val initialSessionPlayer = MediaSessionPlayer(playerController)
        sessionPlayer = initialSessionPlayer
        val session = MediaSession.Builder(this, initialSessionPlayer)
            .setCallback(SessionCallback())
            .setBitmapLoader(CacheBitmapLoader(SongMediaBitmapLoader(applicationContext, serviceScope)))
            .setMediaButtonPreferences(sessionControlButtons())
            .setSessionActivity(AppIconManager.createLaunchPendingIntent(this, requestCode = 0))
            .build()
        mediaSession = session
        playerController.onPrimaryPlayerSwapped = {
            val activeSession = mediaSession
            if (activeSession != null) {
                val nextSessionPlayer = MediaSessionPlayer(playerController)
                nextSessionPlayer.updateFavoriteState(favoriteState)
                nextSessionPlayer.updateLiveMetadata(liveMetadataState)
                sessionPlayer = nextSessionPlayer
                activeSession.player = nextSessionPlayer
                liveLyricsBridge.bindPlayer(nextSessionPlayer)
            }
        }
        // App playback starts this service directly, without a MediaController connection.
        // Register explicitly so Media3 observes the player and owns the media notification.
        addSession(session)
        serviceScope.launch {
            AppIconManager.observeIconChangeTicks(applicationContext).drop(1).collect {
                runCatching {
                    mediaSession?.setSessionActivity(
                        AppIconManager.createLaunchPendingIntent(this@PlaybackService, requestCode = 0),
                    )
                }
                artworkNotificationHandler.post {
                    if (mediaSession != null) {
                        safeTriggerNotificationUpdate()
                    }
                    fluidLiveUpdates.refreshForAppIconChange()
                    desktopLyricsOverlay.refreshLockNotificationForIconChange()
                    widgetUpdater.refreshAllInstalledWidgets()
                }
            }
        }
        serviceScope.launch {
            combine(
                playerController.onlineTransitionPending,
                playerController.interruptionResumePending,
                playerController.crossfadeForegroundHold,
            ) { _, _, _ -> Unit }
                .drop(1).collect {
                    // Defer strictly after queued MSG_PLAYER_INFO_CHANGED messages on the main Looper.
                    // Triggering synchronously on Dispatchers.Main.immediate right as onlineTransitionPending
                    // flips false can run before Media3's internal MediaController observes the newly installed
                    // MediaItem/STATE_BUFFERING, causing shouldShowNotification() to read stale EMPTY/STATE_IDLE
                    // and call removeNotification() -> stopForeground(true) in background!
                    artworkNotificationHandler.post {
                        val active = mediaSession ?: return@post
                        if (!isSessionAdded(active)) return@post
                        // When a non-empty item is already armed to play and no earlier notification update
                        // was suppressed, Media3's own queued MSG_PLAYER_INFO_CHANGED will update atomically.
                        val p = active.player
                        if (!notificationUpdateSuppressed &&
                            p.mediaItemCount > 0 && p.playWhenReady &&
                            (p.playbackState == Player.STATE_BUFFERING || p.playbackState == Player.STATE_READY) &&
                            !playerController.onlineTransitionPending.value &&
                            !playerController.crossfadeForegroundHold.value
                        ) {
                            return@post
                        }
                        safeTriggerNotificationUpdate()
                    }
                }
        }
        serviceScope.launch {
            favorites.observe(playerController.currentSong).collect {
                if (favoriteState.target != it.target) favoriteCommandToken = java.util.UUID.randomUUID().toString()
                favoriteState = it
                // Media3 1.11.1 snapshots the current button layout into platform PlaybackState
                // when notification commands change. Install the new icon/token first, otherwise
                // a stationary player can keep the previous action (or none) until the next event.
                session.setMediaButtonPreferences(sessionControlButtons())
                val commands = sessionAvailableCommands()
                for ((controller, connection) in favoriteConnections.toMap()) {
                    if (it.liked != null) it.target?.let(connection.history::publish)
                    session.setAvailableCommands(controller, commands, connection.playerCommands)
                }
                sessionPlayer?.updateFavoriteState(it)
                widgetUpdater.onPlaybackStateChanged(
                    song = playerController.currentSong.value,
                    isPlaying = playerController.miniPlayPauseShowsPause.value,
                    favoriteLiked = it.liked,
                    playMode = playerController.playMode.value,
                    queuePlaylistKey = playerController.queuePlaylistKey.value,
                )
            }
        }
        serviceScope.launch {
            combine(
                playerController.currentSong,
                playerController.miniPlayPauseShowsPause,
                playerController.playMode,
                playerController.queuePlaylistKey,
            ) { song, playing, playMode, playlistKey ->
                WidgetPlaybackSnapshot(song, playing, playMode, playlistKey)
            }.collect { snap ->
                widgetUpdater.onPlaybackStateChanged(
                    song = snap.song,
                    isPlaying = snap.playing,
                    favoriteLiked = favoriteState.liked,
                    playMode = snap.playMode,
                    queuePlaylistKey = snap.playlistKey,
                )
            }
        }
        liveLyricsBridge.attach(serviceScope, playerController) { nextLive ->
            val buttonsChanged = liveMetadataState.hasAnyTranslation != nextLive.hasAnyTranslation ||
                liveMetadataState.translationEnabled != nextLive.translationEnabled
            liveMetadataState = nextLive
            if (buttonsChanged) {
                session.setMediaButtonPreferences(sessionControlButtons())
                val commands = sessionAvailableCommands()
                for ((controller, connection) in favoriteConnections.toMap()) {
                    session.setAvailableCommands(controller, commands, connection.playerCommands)
                }
            }
            sessionPlayer?.updateLiveMetadata(nextLive)
        }
        fluidLiveUpdates.attachSleepTimer(playerController)
        fluidLiveUpdates.ensureModelResourceObservers()
        desktopLyricsOverlay.ensureStarted()
    }

    /**
     * Meet the foreground-start deadline even before Media3's internal controller connects.
     * Use the SAME media notification ID/channel/session, never a separate ordinary notice.
     * Subsequent starts must not overwrite a real media notification with a placeholder.
     */
    override fun onBind(intent: Intent?): IBinder? {
        // vivo / iQOO OriginOS Atomic Island (vivomusicmix) binds with its proprietary action;
        // map it onto Media3's legacy MediaBrowserService binder so Atomic Island obtains the session token.
        if (intent?.action == "com.vivo.musicwidgetmix.support.service") {
            return runCatching {
                super.onBind(Intent("android.media.browse.MediaBrowserService"))
            }.getOrNull()
        }
        return super.onBind(intent)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == VIVO_ACTION_PLAY_MODE) {
            runCatching {
                @Suppress("DEPRECATION")
                val modeRaw = runCatching { intent.extras?.get(VIVO_LOOP_MODE_KEY) }.getOrNull()
                val loopMode = (modeRaw as? Number)?.toInt()
                if (loopMode != null) {
                    playerController.setPlayMode(vivoLoopModeToPlayMode(loopMode))
                } else {
                    playerController.cyclePlayMode()
                }
            }
            return START_NOT_STICKY
        }
        // A sticky restart after process death is not a user request to start playback.
        // Restore metadata on the next app open instead of promoting an idle service from
        // the background (Android 12+ rejects it, causing a second crash after native death).
        if (intent == null && !isPlaybackOngoing) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        return guardedPlaybackServiceStart(onRejected = {
            playerController.onPlaybackServiceStartRejected()
            stopSelfResult(startId)
        }) {
        val session = mediaSession
        val mediaKeyEvent = if (android.os.Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }
        val isDismissal = intent?.getBooleanExtra("androidx.media3.session.NOTIFICATION_DISMISSED_EVENT_KEY", false) == true
        if (session != null && shouldPromoteStartingForegroundOnIntent(
                hasIntent = intent != null,
                action = intent?.action,
                isNotificationDismissed = isDismissal,
                mediaKeyCode = mediaKeyEvent?.keyCode,
                alreadyForeground = isPlaybackOngoing || startingForegroundPromoted,
            )
        ) {
            startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, buildStartingNotification(session))
            startingForegroundPromoted = true
        }
        val widgetAction = intent?.action
        if (isWidgetPlaybackAction(widgetAction)) {
            handleWidgetPlaybackCommand(
                action = widgetAction!!,
                sourceName = intent?.getStringExtra(EXTRA_WIDGET_ACTION_SOURCE),
            )
            return@guardedPlaybackServiceStart START_NOT_STICKY
        }
        // Media3 also starts this service when it posts a foreground notification. Calling
        // onUpdateNotification here would start it again and form an unbounded notify/start
        // loop (including a new custom-action PendingIntent each time). Registered player
        // events and the internal controller's initial connection perform the real updates.
        super.onStartCommand(intent, flags, startId)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun dump(fd: java.io.FileDescriptor?, writer: java.io.PrintWriter, args: Array<out String>?) {
        super.dump(fd, writer, args)
        // No URL, account, song title or credentials; capture a fault without opening Main.
        writer.println("SONG_PLAYBACK_RUNTIME " + playerController.describePlaybackRuntime())
    }

    override fun onUpdateNotificationAsync(
        session: MediaSession, startInForegroundRequired: Boolean,
    ): ListenableFuture<Void?> {
        // Online queues resolve one URL at a time. Do not tear down an already-running FGS
        // between the old item's ENDED and the next item's BUFFERING/READY notification.
        // Otherwise Android can reject the next background start while the screen is locked.
        val crossfadeActive = playerController.crossfadeForegroundHold.value
        val alreadyForeground = isPlaybackOngoing || startingForegroundPromoted
        val replacementPending = playerController.onlineTransitionPending.value ||
            playerController.hasPendingStartupPlayback
        if (!releaseOnlineTransitionGrace && retainForegroundForOnlineTransition(
                alreadyForeground, session.player.playWhenReady, session.player.playbackState,
                playerController.currentSong.value?.isLocal == false,
                replacementPending,
                crossfadeActive = crossfadeActive,
                mediaItemCount = session.player.mediaItemCount,
            )) {
            notificationUpdateSuppressed = true
            if (onlineTransitionGrace == null) onlineTransitionGrace = serviceScope.launch {
                delay(65_000)
                onlineTransitionGrace = null
                // A failed/hung URL resolution must not retain the foreground indefinitely.
                // Media3 1.11 owns notification work through its async callback. Trigger the
                // normal pipeline, bypassing this hold once so it can demote the old service.
                releaseOnlineTransitionGrace = true
                try {
                    safeTriggerNotificationUpdate()
                } finally {
                    releaseOnlineTransitionGrace = false
                }
            }
            return Futures.immediateFuture(null)
        }
        startingForegroundPromoted = false
        notificationUpdateSuppressed = false
        onlineTransitionGrace?.cancel()
        onlineTransitionGrace = null
        // Focus loss is an interruption of ongoing playback, not an explicit user pause.
        // Demoting here lets the OS stop this idle service while the other app remains open,
        // destroying both the player and its resume request before the interruption finishes.
        val interruptionHold = playerController.interruptionResumePending.value ||
            playerController.isExpectingInterruptionResume(session.player)
        return super.onUpdateNotificationAsync(session, requiresPlaybackForeground(
            requested = startInForegroundRequired,
            playWhenReady = session.player.playWhenReady,
            playbackState = session.player.playbackState,
            interruptionPending = interruptionHold,
            crossfadeActive = crossfadeActive,
        ))
    }

    private fun safeTriggerNotificationUpdate() {
        try {
            triggerNotificationUpdate()
        } catch (error: IllegalStateException) {
            if (android.os.Build.VERSION.SDK_INT < 31 || error !is android.app.ForegroundServiceStartNotAllowedException) throw error
            playerController.onPlaybackServiceStartRejected()
        }
    }

    /** Rebuild current artwork through the same live-state foreground policy as player events. */
    private fun refreshNotificationAfterArtwork(session: MediaSession) {
        if (mediaSession !== session || !isSessionAdded(session) || pendingArtworkNotificationSession === session) return
        pendingArtworkNotificationSession = session
        artworkNotificationHandler.post {
            if (pendingArtworkNotificationSession !== session) return@post
            pendingArtworkNotificationSession = null
            if (mediaSession === session && isSessionAdded(session)) safeTriggerNotificationUpdate()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = playerController.activePlayerOrNull()
        if (playerController.interruptionResumePending.value ||
            playerController.onlineTransitionPending.value ||
            playerController.hasPendingStartupPlayback ||
            playerController.crossfadeForegroundHold.value ||
            (player != null && playerController.isExpectingInterruptionResume(player))
        ) return
        if (player == null ||
            !player.playWhenReady ||
            player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        startingForegroundPromoted = false
        liveLyricsBridge.detach()
        desktopLyricsOverlay.onServiceDestroyed()
        fluidLiveUpdates.clearExperimentalLyric()
        pendingArtworkNotificationSession = null
        artworkNotificationHandler.removeCallbacksAndMessages(null)
        playerController.onPrimaryPlayerSwapped = null
        playerController.playbackServiceAttached = false
        serviceScope.cancel()
        sessionPlayer = null
        mediaSession?.release()
        mediaSession = null
        playerController.releasePlayer()
        super.onDestroy()
    }

    private fun handleWidgetPlaybackCommand(action: String, sourceName: String?) {
        serviceScope.launch {
            when (action) {
                ACTION_WIDGET_PLAY_PAUSE -> {
                    ensureWidgetRestoredSong()
                    playerController.togglePlay()
                }
                ACTION_WIDGET_PREV -> {
                    ensureWidgetRestoredSong()
                    playerController.previous()
                }
                ACTION_WIDGET_NEXT -> {
                    ensureWidgetRestoredSong()
                    playerController.next()
                }
                ACTION_WIDGET_TOGGLE_FAVORITE -> {
                    ensureWidgetRestoredSong()
                    toggleFavoriteFromWidget()
                }
                ACTION_WIDGET_CYCLE_PLAY_MODE -> {
                    playerController.cyclePlayMode()
                    if (startingForegroundPromoted && !playerController.isPlaying.value) {
                        safeTriggerNotificationUpdate()
                    }
                }
                ACTION_WIDGET_PLAY_ROAM -> {
                    val source = sourceName?.let { n -> MusicSource.entries.firstOrNull { it.name == n } }
                        ?: MusicSource.NETEASE
                    widgetDiscoveryRunner.runRoam(source)
                }
                ACTION_WIDGET_PLAY_HEARTBEAT -> {
                    val source = sourceName?.let { n -> MusicSource.entries.firstOrNull { it.name == n } }
                        ?: MusicSource.NETEASE
                    widgetDiscoveryRunner.runHeartbeat(source)
                }
            }
        }
    }

    private suspend fun ensureWidgetRestoredSong() {
        if (playerController.currentSong.value != null) return
        playerController.restoreSession()
        withTimeoutOrNull(2_500L) {
            playerController.currentSong.first { it != null }
        }
    }

    private suspend fun toggleFavoriteFromWidget() {
        val song = playerController.currentSong.value ?: return
        var displayed = favoriteState
        if (displayed.liked == null || displayed.target == null) {
            delay(450L)
            displayed = favoriteState
        }
        val binding = displayed.target ?: return
        val currentLiked = displayed.liked ?: return
        if (favoriteChanging) return
        favoriteChanging = true
        try {
            favorites.setLiked(song, binding, !currentLiked) {
                playerController.currentSong.value?.stableKey == song.stableKey
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Leave state unchanged if account/network rejects favorite toggle.
        } finally {
            favoriteChanging = false
            if (startingForegroundPromoted && !playerController.isPlaying.value) {
                safeTriggerNotificationUpdate()
            }
        }
    }

    private fun buildStartingNotification(session: MediaSession): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
                "播放",
                NotificationManager.IMPORTANCE_LOW,
            )
        )
        val activeIcon = AppIconManager.selectedIcon(this)
        val contentIntent = AppIconManager.createLaunchPendingIntent(this, requestCode = 0)
        val song = playerController.currentSong.value
        val notification = NotificationCompat.Builder(this, DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID)
            .setSmallIcon(AppIconManager.notificationSmallIconRes(this))
            .setContentTitle(song?.title ?: getString(R.string.app_name))
            .setContentText(song?.displayArtist)
            .setContentIntent(contentIntent)
            .setStyle(MediaStyleNotificationHelper.MediaStyle(session))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setOngoing(true)
            .build()
        return AppIconManager.decorateNotificationForOem(this, notification, activeIcon)
    }

    private fun sessionControlButtons(): List<CommandButton> = buildList {
        add(
            buildFavoriteMediaButton(
                liked = favoriteState.liked,
                command = favoriteCommand(favoriteState.liked != true),
            ),
        )
        if (liveMetadataState.hasAnyTranslation) {
            add(
                CommandButton.Builder(CommandButton.ICON_SUBTITLES)
                    .setSessionCommand(SessionCommand(COLOROS_ACTION_TOGGLE_TRANSLATION, Bundle.EMPTY))
                    .setCustomIconResId(R.drawable.ic_notification_translation)
                    .setDisplayName(if (liveMetadataState.translationEnabled) "隐藏翻译" else "显示翻译")
                    .setSlots(FAVORITE_MEDIA_BUTTON_SLOT)
                    .setEnabled(true)
                    .build(),
            )
        }
    }

    private fun sessionAvailableCommands() = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().apply {
        remove(SessionCommand.COMMAND_CODE_SESSION_SET_RATING)
        add(SessionCommand(COLOROS_ACTION_TOGGLE_TRANSLATION, Bundle.EMPTY))
        add(SessionCommand(ACTION_CYCLE_PLAY_MODE, Bundle.EMPTY))
        add(SessionCommand(VIVO_ACTION_PLAY_MODE, Bundle.EMPTY))
        if (favoriteState.liked != null) {
            add(favoriteCommand(true)).add(favoriteCommand(false)).add(SessionCommand.COMMAND_CODE_SESSION_SET_RATING)
        }
    }.build()

    private inner class SessionCallback : MediaSession.Callback {
        private fun mayChangeFavorite(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
            controller.isTrusted || controller.packageName == packageName || session.isMediaNotificationController(controller)

        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val allowed = mayChangeFavorite(session, controller)
            val commands = if (allowed) sessionAvailableCommands() else MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .remove(SessionCommand.COMMAND_CODE_SESSION_SET_RATING)
                .add(SessionCommand(COLOROS_ACTION_TOGGLE_TRANSLATION, Bundle.EMPTY))
                .add(SessionCommand(ACTION_CYCLE_PLAY_MODE, Bundle.EMPTY))
                .add(SessionCommand(VIVO_ACTION_PLAY_MODE, Bundle.EMPTY))
                .build()
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.withQueueNavigation()
            val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setAvailablePlayerCommands(playerCommands)
            if (allowed) {
                builder.setMediaButtonPreferences(sessionControlButtons())
            }
            val result = builder.build()
            if (allowed) {
                val history = SystemRatingHistory()
                if (favoriteState.liked != null) favoriteState.target?.let(history::publish)
                favoriteConnections[controller] = FavoriteConnection(result.availablePlayerCommands, history)
            }
            return result
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            favoriteConnections.remove(controller)
        }

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                COLOROS_ACTION_TOGGLE_TRANSLATION -> {
                    serviceScope.launch { liveLyricsBridge.toggleTranslation() }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                ACTION_CYCLE_PLAY_MODE -> {
                    playerController.cyclePlayMode()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                VIVO_ACTION_PLAY_MODE -> {
                    runCatching {
                        @Suppress("DEPRECATION")
                        val modeRaw = runCatching { args.get(VIVO_LOOP_MODE_KEY) }.getOrNull()
                        val loopMode = (modeRaw as? Number)?.toInt()
                        if (loopMode != null) {
                            playerController.setPlayMode(vivoLoopModeToPlayMode(loopMode))
                        } else {
                            playerController.cyclePlayMode()
                        }
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }
            if (!mayChangeFavorite(session, controller)) return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            val target = when (customCommand.customAction) {
                favoriteCommand(true).customAction -> true
                favoriteCommand(false).customAction -> false
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return setFavorite(target)
        }

        override fun onSetRating(
            session: MediaSession, controller: MediaSession.ControllerInfo,
            mediaId: String, rating: Rating,
        ): ListenableFuture<SessionResult> = setRatedFavorite(session, controller, mediaId, rating)

        override fun onSetRating(
            session: MediaSession, controller: MediaSession.ControllerInfo,
            rating: Rating,
        ): ListenableFuture<SessionResult> =
            setRatedFavorite(session, controller, null, rating)

        private fun setRatedFavorite(
            session: MediaSession, controller: MediaSession.ControllerInfo,
            mediaId: String?, rating: Rating,
        ): ListenableFuture<SessionResult> {
            if (!mayChangeFavorite(session, controller)) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            if (rating !is HeartRating) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            if (!rating.isRated) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
            }
            val target = favoriteState.target
            if (target == null || favoriteConnections[controller]?.history?.accepts(mediaId, target) != true) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
            }
            return setFavorite(rating.isHeart)
        }

        private fun setFavorite(target: Boolean): ListenableFuture<SessionResult> {
            val song = playerController.currentSong.value
            val displayed = favoriteState
            fun stillCurrent(): Boolean {
                val item = mediaSession?.player?.currentMediaItem
                return displayed.target == favoriteState.target && favoriteState.liked != null &&
                    displayed.matches(playerController.currentSong.value, item?.mediaId, item?.mediaMetadata?.extras?.getString(SYSTEM_FAVORITE_ROW_KEY))
            }
            val binding = displayed.target
            if (song == null || binding == null || favoriteChanging || !stillCurrent()) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
            }
            val result = SettableFuture.create<SessionResult>()
            favoriteChanging = true
            serviceScope.launch {
                try {
                    favorites.setLiked(song, binding, target, ::stillCurrent)
                    result.set(SessionResult(SessionResult.RESULT_SUCCESS))
                } catch (cancelled: CancellationException) {
                    result.cancel(false)
                    throw cancelled
                } catch (_: Exception) {
                    result.set(SessionResult(SessionError.ERROR_UNKNOWN))
                } finally {
                    favoriteChanging = false
                }
            }.invokeOnCompletion { if (!result.isDone) result.cancel(false) }
            return result
        }
    }
}

internal fun shouldPromoteStartingForegroundOnIntent(
    hasIntent: Boolean,
    action: String?,
    isNotificationDismissed: Boolean,
    mediaKeyCode: Int?,
    alreadyForeground: Boolean,
): Boolean {
    if (alreadyForeground || !hasIntent) return false
    if (action == null) return true
    if (isWidgetPlaybackAction(action)) return true
    if (action != Intent.ACTION_MEDIA_BUTTON || isNotificationDismissed) return false
    return mediaKeyCode == android.view.KeyEvent.KEYCODE_MEDIA_PLAY ||
        mediaKeyCode == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
        mediaKeyCode == android.view.KeyEvent.KEYCODE_HEADSETHOOK ||
        mediaKeyCode == android.view.KeyEvent.KEYCODE_MEDIA_NEXT ||
        mediaKeyCode == android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS
}

internal fun retainForegroundForOnlineTransition(
    alreadyForeground: Boolean, playWhenReady: Boolean, state: Int, online: Boolean,
    replacementPending: Boolean = false,
    crossfadeActive: Boolean = false,
    mediaItemCount: Int = 1,
): Boolean = alreadyForeground && (
    replacementPending ||
        (crossfadeActive && (!playWhenReady || mediaItemCount == 0 ||
            state == Player.STATE_IDLE || state == Player.STATE_ENDED)) ||
        (online && playWhenReady && (state == Player.STATE_ENDED || state == Player.STATE_IDLE))
)

/** Prefer the live playback intent when the internal notification controller is one event behind. */
internal fun requiresPlaybackForeground(
    requested: Boolean, playWhenReady: Boolean, playbackState: Int, interruptionPending: Boolean,
    crossfadeActive: Boolean = false,
): Boolean = requested || interruptionPending || crossfadeActive ||
    (playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING))

/** Keep asynchronous artwork refreshes inside the service's foreground policy. */
@UnstableApi
internal class ArtworkNotificationProvider(
    private val delegate: MediaNotification.Provider,
    private val appContext: Context,
    private val onArtworkReady: (MediaSession) -> Unit,
) : MediaNotification.Provider by delegate {
    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification {
        val activeIcon = AppIconManager.selectedIcon(appContext)
        (delegate as? DefaultMediaNotificationProvider)?.setSmallIcon(
            AppIconManager.notificationSmallIconRes(appContext),
        )
        val result = delegate.createNotification(mediaSession, mediaButtonPreferences, actionFactory) { _ ->
            onArtworkReady(mediaSession)
        }
        val decorated = AppIconManager.decorateNotificationForOem(appContext, result.notification, activeIcon)
        FlymeLyricBridge.attach(appContext, result.notificationId, decorated)
        return if (decorated === result.notification) {
            result
        } else {
            MediaNotification(result.notificationId, decorated)
        }
    }
}

@UnstableApi
internal const val FAVORITE_MEDIA_BUTTON_SLOT = CommandButton.SLOT_OVERFLOW

/**
 * Keep the favorite button in [FAVORITE_MEDIA_BUTTON_SLOT] so it never competes with
 * standard Previous/Next slots on vivo OriginOS, Pixel, or other Android 8–17 media cards.
 */
@UnstableApi
internal fun buildFavoriteMediaButton(
    liked: Boolean?,
    command: SessionCommand,
): CommandButton = CommandButton.Builder(
    if (liked == true) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
)
    .setSessionCommand(command)
    .setCustomIconResId(
        if (liked == true) R.drawable.ic_notification_favorite_filled
        else R.drawable.ic_notification_favorite_outline,
    )
    .setDisplayName(if (liked == true) "取消收藏" else "收藏")
    .setSlots(CommandButton.SLOT_BACK_SECONDARY, FAVORITE_MEDIA_BUTTON_SLOT)
    .setEnabled(liked != null)
    .build()

internal fun <T> orderMediaNotificationItems(
    items: List<T>,
    isCustomAction: (T) -> Boolean,
): List<T> = items.filterNot(isCustomAction) + items.filter(isCustomAction)

/**
 * Standard transport controls always come first: [Previous, Play/Pause, Next, Custom...].
 * OEM lockscreens (including vivo OriginOS) and Android 8–12 compact views rely on slots 0..2
 * holding the transport trio; putting custom actions before them can push Next off the card.
 */
@UnstableApi
internal fun orderNotificationMediaButtons(
    buttons: List<CommandButton>,
): ImmutableList<CommandButton> = ImmutableList.copyOf(
    orderMediaNotificationItems(buttons) { it.sessionCommand != null },
)

/** Coil-backed MediaSession BitmapLoader reusing the app's OkHttp pool, disk/memory caches & 512px cap. */
@UnstableApi
private class SongMediaBitmapLoader(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val maxSidePx: Int = 512,
) : BitmapLoader {
    override fun supportsMimeType(mimeType: String): Boolean =
        mimeType.startsWith("image/", ignoreCase = true)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<android.graphics.Bitmap> {
        val future = SettableFuture.create<android.graphics.Bitmap>()
        scope.launch(Dispatchers.IO) {
            try {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                var sampleSize = 1
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                while (maxDim > 0 && maxDim / (sampleSize * 2) >= maxSidePx) {
                    sampleSize *= 2
                }
                val opts = android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
                }
                val decoded = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size, opts)
                if (decoded != null) {
                    future.set(decoded)
                } else {
                    future.setException(IllegalArgumentException("Could not decode image data"))
                }
            } catch (t: Throwable) {
                future.setException(t)
            }
        }
        return future
    }

    override fun loadBitmap(uri: android.net.Uri): ListenableFuture<android.graphics.Bitmap> {
        val future = SettableFuture.create<android.graphics.Bitmap>()
        scope.launch(Dispatchers.IO) {
            try {
                val request = coil3.request.ImageRequest.Builder(appContext)
                    .data(com.songguomusic.app.util.ArtworkRequest(uri))
                    .size(maxSidePx)
                    .scale(coil3.size.Scale.FIT)
                    .allowHardware(false)
                    .build()
                val result = coil3.SingletonImageLoader.get(appContext).execute(request)
                val drawable = (result as? coil3.request.SuccessResult)?.image?.asDrawable(appContext.resources)
                val safe = when (drawable) {
                    is android.graphics.drawable.BitmapDrawable -> {
                        val bmp = drawable.bitmap
                        if (bmp.isRecycled) null
                        else if (bmp.config == android.graphics.Bitmap.Config.HARDWARE) {
                            bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                        } else {
                            bmp
                        }
                    }
                    null -> null
                    else -> {
                        val w = drawable.intrinsicWidth.coerceIn(1, maxSidePx)
                        val h = drawable.intrinsicHeight.coerceIn(1, maxSidePx)
                        android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).also { out ->
                            val c = android.graphics.Canvas(out)
                            drawable.setBounds(0, 0, w, h)
                            drawable.draw(c)
                        }
                    }
                }
                if (safe != null) {
                    future.set(safe)
                } else {
                    future.setException(java.io.IOException("Coil failed to load notification artwork"))
                }
            } catch (t: Throwable) {
                future.setException(t)
            }
        }
        return future
    }
}

/** Notification actions: previous, play/pause, next, heart. Compact slots stay [0, 1, 2]. */
@UnstableApi
private class SongMediaNotificationProvider(context: Context) : DefaultMediaNotificationProvider(context) {
    override fun getMediaButtons(
        session: MediaSession, playerCommands: Player.Commands,
        customLayout: ImmutableList<CommandButton>, showPauseButton: Boolean,
    ): ImmutableList<CommandButton> {
        val buttons = super.getMediaButtons(session, playerCommands.withQueueNavigation(), customLayout, showPauseButton)
        return orderNotificationMediaButtons(buttons)
    }
}
