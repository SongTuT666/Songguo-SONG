package com.songguomusic.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes as SystemAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.os.HandlerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.songguomusic.app.data.prefs.PlaybackInterruptionSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure policy classifying external headphone / Bluetooth / USB audio output devices.
 * Used to avoid blasting music through the phone speaker if headphones disconnect mid-call.
 */
internal fun isExternalPlaybackDeviceType(deviceType: Int): Boolean = when (deviceType) {
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_LINE_ANALOG,
    AudioDeviceInfo.TYPE_LINE_DIGITAL,
    AudioDeviceInfo.TYPE_AUX_LINE,
    -> true
    else -> Build.VERSION.SDK_INT >= 31 && (
        deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
            (Build.VERSION.SDK_INT >= 33 && deviceType == AudioDeviceInfo.TYPE_BLE_BROADCAST)
        )
}

/**
 * SharedAudioFocusManager owns AudioFocus. This handler watches for a quiet output
 * after interruptions that don't return focus via AUDIOFOCUS_GAIN.
 * - Uses real-time AudioFlinger [AudioManager.isMusicActive] as ground truth for `USAGE_MEDIA`/
 *   `USAGE_GAME` streams so stale PAUSED/IDLE AudioTracks retained by short-video/social apps in
 *   [AudioManager.getActivePlaybackConfigurations] (until the user manually leaves that app)
 *   never deadlock auto-resume.
 * - Still inspects [AudioManager.getActivePlaybackConfigurations] for non-`STREAM_MUSIC` usages
 *   (calls, alarms, ringtones, voice assistants) and `AudioManager.OnModeChangedListener` on API 31+.
 * - Responsive active-audio polling (500 ms) so playback resumes crisply once the interrupting clip ends,
 *   while preserving quiet settle windows so inter-video swipes don't falsely cut in.
 * - Cancels/pauses any outgoing dual-deck overlap immediately on focus loss so our own fade-out
 *   tail neither leaks into a call nor tricks `isMusicActive`.
 * - Guards against "zombie speaker blast" when wired/BT headphones disconnect while paused in a call.
 * - Resilient 5-step backoff retry (up to ~8.6 s) for slow BT SCO->A2DP / VoIP focus handoffs.
 */
/**
 * Pure continuation predicate for the interruption watcher loop:
 * - Stops watching once playback has already resumed unsuppressed or the logical track changed.
 * - Intentionally stays armed across `STATE_IDLE` / expired-URL errors that occur while paused
 *   during a phone call or long interruption so [PlayerController.resumePlaybackFromInterruption]
 *   can refresh the stream and resume cleanly once the interruption finishes.
 */
internal fun shouldContinueInterruptionWatch(
    playWhenReady: Boolean,
    transientlySuppressed: Boolean,
    liveTrackId: String?,
    watchedTrackId: String,
): Boolean {
    if (playWhenReady && !transientlySuppressed) return false
    return liveTrackId != null && liveTrackId == watchedTrackId
}

@UnstableApi
internal class PlaybackInterruptionHandler(
    private val context: Context,
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    initialSettings: PlaybackInterruptionSettings,
    private val onPendingChanged: (Boolean) -> Unit,
    private val onFocusInterrupted: () -> Unit = {},
    private val shouldIgnoreFocusLoss: () -> Boolean = { false },
    private val isRecoveryInFlight: () -> Boolean = { false },
    private val isDelayedFocusPending: () -> Boolean = { false },
    private val currentTrackKey: () -> String? = { null },
    private val onAutoResumeDisarmed: () -> Unit = {},
    private val resume: () -> Unit,
) : Player.Listener {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = HandlerCompat.createAsync(Looper.getMainLooper())
    private val gate = InterruptionResumeGate()
    private var settings = initialSettings
    private var watch: Job? = null
    private var watchWakeups: Channel<Unit>? = null
    private var receiverRegistered = false
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var modeListener: Any? = null
    private var startedWithExternalOutput = false
    private var recoveringInternally = false
    private var recoveryAttemptActive = false
    private var focusReStolenDuringVerify = false
    private var generation = 0L

    val isWatching: Boolean
        get() = gate.pending || watch?.isActive == true

    /** Nudge an already-armed watcher when the user returns to foreground (never starts unrequested play). */
    fun nudgeOnAppForeground() {
        if (isWatching) {
            watchWakeups?.trySend(Unit)
        }
    }
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                val wasWatching = isWatching
                cancelResume()
                if (wasWatching) onAutoResumeDisarmed()
            }
        }
    }

    init { player.addListener(this) }

    fun updateSettings(value: PlaybackInterruptionSettings) {
        settings = value
        if (!value.resumeAfterInterruption || value.allowConcurrentPlayback) cancelResume()
        if (!value.resumeAfterInterruption &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
            player.pause()
        }
    }

    /**
     * Entry point called by [SharedAudioFocusManager] whenever OS AudioFocus is lost while
     * [player] is the active deck. Keeps the exact same recovery state machine without needing
     * per-deck ExoPlayer focus re-acquisition.
     */
    private var watchedTrackId: String? = null

    private fun activeTrackId(): String? = currentTrackKey() ?: player.currentMediaItem?.mediaId

    fun onExternalFocusLoss(transient: Boolean) {
        Log.i("SongInterruption", "externalFocusLoss transient=$transient ignoring=${shouldIgnoreFocusLoss()} recovering=$recoveryAttemptActive")
        if (recoveringInternally || shouldIgnoreFocusLoss()) return
        onFocusInterrupted()
        if (recoveryAttemptActive) {
            focusReStolenDuringVerify = true
            return
        }
        if (settings.resumeAfterInterruption && !settings.allowConcurrentPlayback) {
            watchInterruption(transient = transient)
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        Log.i("SongInterruption", "ready=$playWhenReady reason=$reason suppression=${player.playbackSuppressionReason}")
        if (recoveringInternally) return
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
            if (shouldIgnoreFocusLoss()) return
            onFocusInterrupted()
            // Ignore a synchronous/queued focus-loss bounce while our own retry loop is already
            // verifying recovery; otherwise it would kill the retry coroutine and restart from 0.
            if (recoveryAttemptActive) return
            if (settings.resumeAfterInterruption && !settings.allowConcurrentPlayback && player.playerError == null) {
                watchInterruption(transient = false)
            }
        } else if (playWhenReady && isTransientlySuppressed()) {
            if (shouldIgnoreFocusLoss()) return
            onFocusInterrupted()
            if (recoveryAttemptActive) return
            if (settings.resumeAfterInterruption && !settings.allowConcurrentPlayback) {
                watchInterruption(transient = true)
            }
        } else if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
            val wasWatching = isWatching
            cancelResume()
            if (wasWatching) onAutoResumeDisarmed()
        } else if (playWhenReady && !isTransientlySuppressed() && recoveryAttemptActive) {
            // Recovery succeeded; let the verification loop see `player.isPlaying` and finish cleanly.
            watchWakeups?.trySend(Unit)
        } else if (playWhenReady) {
            cancelResume()
        }
    }

    private fun isTransientlySuppressed() =
        player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS

    private fun hasExternalAudioOutput(): Boolean = runCatching {
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .any { isExternalPlaybackDeviceType(it.type) }
    }.getOrDefault(false)

    private data class AudioActivity(val active: Boolean, val communicating: Boolean, val cleared: Boolean)

    private fun audioActivity(elapsedSinceInterruptMs: Long): AudioActivity {
        val communicationActive = audioManager.mode != AudioManager.MODE_NORMAL
        // Non-music interrupting streams (calls, alarms, ringtones, assistants) may not route on
        // STREAM_MUSIC, so inspect activePlaybackConfigurations specifically for them.
        val configs = runCatching { audioManager.activePlaybackConfigurations }.getOrNull()
        val nonMusicConfigActive = configs?.any(::isNonMusicInterruptingAudioConfig) == true
        // For USAGE_MEDIA / USAGE_GAME (which always route on STREAM_MUSIC), use real-time
        // AudioFlinger `isMusicActive` so stale PAUSED/IDLE AudioTracks kept open by video/social
        // apps (or our own suppressed ExoPlayer) never block recovery until the user switches apps.
        val musicActive = if (elapsedSinceInterruptMs >= InterruptionResumeGate.OWN_AUDIO_DRAIN_MS &&
            !player.isPlaying) runCatching { audioManager.isMusicActive }.getOrNull() else null
        return AudioActivity(
            active = nonMusicConfigActive || musicActive == true,
            communicating = communicationActive,
            cleared = !communicationActive && musicActive == false && configs?.isEmpty() == true,
        )
    }

    private fun watchInterruption(transient: Boolean) {
        if (gate.pending) {
            gate.onAdditionalFocusLoss(SystemClock.elapsedRealtime(), transient)
            watchWakeups?.trySend(Unit)
            return
        }
        val id = activeTrackId() ?: return
        cancelResume()
        val request = generation
        val watchStartMs = SystemClock.elapsedRealtime()
        watchedTrackId = id
        startedWithExternalOutput = hasExternalAudioOutput()
        gate.arm(id, watchStartMs, transient = transient)
        onPendingChanged(true)
        ContextCompat.registerReceiver(context, noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true

        val changes = Channel<Unit>(Channel.CONFLATED)
        watchWakeups = changes
        val callback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
                if (request == generation) changes.trySend(Unit)
            }
        }
        playbackCallback = callback
        audioManager.registerAudioPlaybackCallback(callback, mainHandler)

        // Guard against headphone/BT unplug while already paused in a phone call (where Android
        // often skips ACTION_AUDIO_BECOMING_NOISY because our stream wasn't actively outputting).
        val devCb = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (request != generation) return
                if (startedWithExternalOutput &&
                    removedDevices.any { isExternalPlaybackDeviceType(it.type) } &&
                    !hasExternalAudioOutput()
                ) {
                    Log.i("SongInterruption", "external output disconnected during interruption; cancelling auto-resume")
                    cancelResume()
                    onAutoResumeDisarmed()
                }
            }
        }
        deviceCallback = devCb
        runCatching { audioManager.registerAudioDeviceCallback(devCb, mainHandler) }

        if (Build.VERSION.SDK_INT >= 31) {
            val listener = AudioManager.OnModeChangedListener {
                if (request == generation) changes.trySend(Unit)
            }
            modeListener = listener
            runCatching {
                audioManager.addOnModeChangedListener(ContextCompat.getMainExecutor(context), listener)
            }
        }

        watch = scope.launch {
            var disarmedByPolicy = false
            try {
                var lastActivity: AudioActivity? = null
                var retryCount = 0
                var restolenCount = 0
                var continuousActivePolls = 0
                while (gate.pending && request == generation) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - watchStartMs >= MAX_INTERRUPTION_WATCH_MS) {
                        Log.i("SongInterruption", "interruption watch expired after ${MAX_INTERRUPTION_WATCH_MS}ms")
                        disarmedByPolicy = true
                        break
                    }
                    val pollMs = when {
                        lastActivity?.communicating == true && Build.VERSION.SDK_INT >= 31 -> API31_CALL_POLL_INTERVAL_MS
                        isDelayedFocusPending() && lastActivity != null && !lastActivity.active && !lastActivity.communicating -> DELAYED_FOCUS_RECHECK_MS
                        lastActivity?.active == true -> when {
                            continuousActivePolls >= 12 -> 2_000L
                            continuousActivePolls >= 4 -> 1_000L
                            else -> ACTIVE_AUDIO_POLL_INTERVAL_MS
                        }
                        else -> POLL_INTERVAL_MS
                    }
                    withTimeoutOrNull(gate.nextPollMs(now, pollMs)) { changes.receive() }
                    if (request != generation) break
                    val liveTrackId = activeTrackId()
                    if (!shouldContinueInterruptionWatch(
                            playWhenReady = player.playWhenReady,
                            transientlySuppressed = isTransientlySuppressed(),
                            liveTrackId = liveTrackId,
                            watchedTrackId = id,
                        )
                    ) break

                    val sampleNow = SystemClock.elapsedRealtime()
                    val activity = audioActivity(sampleNow - watchStartMs)
                    if (activity != lastActivity) {
                        Log.i("SongInterruption", "activeAudio=${activity.active} communication=${activity.communicating} cleared=${activity.cleared} transient=$transient")
                        lastActivity = activity
                    }
                    // Real ongoing interrupting audio resets quiet-failure retries so a long call or
                    // multi-video session never exhausts retries before the user finishes.
                    if (activity.active || activity.communicating) {
                        retryCount = 0
                        restolenCount = 0
                        continuousActivePolls++
                    } else {
                        continuousActivePolls = 0
                    }
                    val shouldResume = gate.sample(liveTrackId, sampleNow,
                        activity.active, activity.communicating, activity.cleared)
                    if (shouldResume) {
                        // Last-instant headphone check before requesting audio focus.
                        if (startedWithExternalOutput && !hasExternalAudioOutput()) {
                            Log.i("SongInterruption", "skipping resume: external output no longer connected")
                            disarmedByPolicy = true
                            break
                        }
                        Log.i("SongInterruption", "quiet recovery attempt=${retryCount + 1} transient=${isTransientlySuppressed()}")
                        focusReStolenDuringVerify = false
                        recoveryAttemptActive = true
                        recoveringInternally = true
                        try {
                            resume()
                        } finally {
                            recoveringInternally = false
                        }
                        // Verify focus was actually granted; Telecom / BT SCO->A2DP / OEM focus handoff
                        // can briefly delay focus release, so allow bounded backoff retries.
                        delay(RESUME_VERIFY_DELAY_MS)
                        recoveryAttemptActive = false
                        if (request != generation) break
                        // If resume() kicked off an async expired-URL refresh (`onlineTransitionPending`),
                        // yield ownership to that recovery instead of retrying every 450ms and clobbering it.
                        val recovered = !focusReStolenDuringVerify && (
                            isRecoveryInFlight() || player.isPlaying ||
                                (player.playWhenReady && !isTransientlySuppressed() &&
                                    player.playbackState == Player.STATE_BUFFERING)
                            )
                        if (recovered) break
                        val delayedByOs = isDelayedFocusPending()
                        if (focusReStolenDuringVerify && restolenCount >= MAX_RESTOLEN_RETRIES) {
                            Log.i("SongInterruption", "stopping interruption watch after $restolenCount focus re-steals")
                            break
                        }
                        if (!delayedByOs && !focusReStolenDuringVerify && retryCount >= RECOVERY_RETRY_DELAYS_MS.size) {
                            Log.i("SongInterruption", "recovery did not stick after ${retryCount + 1} quiet attempts")
                            break
                        }
                        val retryWaitMs = when {
                            focusReStolenDuringVerify -> RESTOLEN_BACKOFF_DELAYS_MS[minOf(restolenCount, RESTOLEN_BACKOFF_DELAYS_MS.lastIndex)]
                            delayedByOs -> DELAYED_FOCUS_RECHECK_MS
                            else -> RECOVERY_RETRY_DELAYS_MS[minOf(retryCount, RECOVERY_RETRY_DELAYS_MS.lastIndex)]
                        }
                        if (focusReStolenDuringVerify) restolenCount++ else if (!delayedByOs) retryCount++
                        val retryId = activeTrackId() ?: break
                        watchedTrackId = retryId
                        val rearmTransient = !focusReStolenDuringVerify && delayedByOs
                        gate.arm(retryId, SystemClock.elapsedRealtime() - InterruptionResumeGate.OWN_AUDIO_DRAIN_MS, transient = rearmTransient)
                        gate.rearmAfterRetry(
                            SystemClock.elapsedRealtime(),
                            transient = rearmTransient,
                            heardMedia = !delayedByOs,
                        )
                        withTimeoutOrNull(retryWaitMs) { changes.receive() }
                    }
                }
            } finally {
                recoveryAttemptActive = false
                if (watchWakeups === changes) watchWakeups = null
                changes.close()
                if (request == generation) {
                    stopWatching()
                    if (disarmedByPolicy) onAutoResumeDisarmed()
                }
            }
        }
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        if (recoveringInternally) return
        if (isTransientlySuppressed()) {
            onFocusInterrupted()
            if (recoveryAttemptActive) return
            if (!settings.resumeAfterInterruption) player.pause()
            else if (player.playWhenReady && !settings.allowConcurrentPlayback) watchInterruption(transient = true)
        } else if (player.playWhenReady) {
            if (recoveryAttemptActive) {
                watchWakeups?.trySend(Unit)
            } else {
                cancelResume()
            }
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val nextId = mediaItem?.mediaId
        if (nextId == null || nextId != watchedTrackId) cancelResume()
    }

    override fun onPlayerError(error: PlaybackException) {
        // Keep an armed interruption watch alive if an idle CDN URL expires during a call;
        // resumePlaybackFromInterruption() refreshes expired streams on recovery.
        if (!isWatching) cancelResume()
    }

    fun cancelResume() {
        generation++
        recoveryAttemptActive = false
        watchedTrackId = null
        watchWakeups = null
        watch?.cancel()
        watch = null
        stopWatching()
    }

    private fun stopWatching() {
        gate.cancel()
        onPendingChanged(false)
        playbackCallback?.let { runCatching { audioManager.unregisterAudioPlaybackCallback(it) } }
        playbackCallback = null
        deviceCallback?.let { runCatching { audioManager.unregisterAudioDeviceCallback(it) } }
        deviceCallback = null
        if (Build.VERSION.SDK_INT >= 31) {
            (modeListener as? AudioManager.OnModeChangedListener)?.let { listener ->
                runCatching { audioManager.removeOnModeChangedListener(listener) }
            }
        }
        modeListener = null
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(noisyReceiver) }
            receiverRegistered = false
        }
    }

    fun release() { cancelResume(); player.removeListener(this) }

    companion object {
        private const val MAX_INTERRUPTION_WATCH_MS = 30 * 60_000L
        private const val POLL_INTERVAL_MS = 350L
        private const val ACTIVE_AUDIO_POLL_INTERVAL_MS = 500L
        private const val API31_CALL_POLL_INTERVAL_MS = 10_000L
        private const val RESUME_VERIFY_DELAY_MS = 450L
        private const val DELAYED_FOCUS_RECHECK_MS = 3_000L
        private const val MAX_RESTOLEN_RETRIES = 6
        private val RECOVERY_RETRY_DELAYS_MS = longArrayOf(700L, 1_100L, 1_600L, 2_200L, 3_000L)
        private val RESTOLEN_BACKOFF_DELAYS_MS = longArrayOf(3_000L, 5_000L, 8_000L, 12_000L)

        internal fun isInterruptingAudioUsage(usage: Int): Boolean =
            when (usage) {
                SystemAudioAttributes.USAGE_MEDIA,
                SystemAudioAttributes.USAGE_GAME,
                SystemAudioAttributes.USAGE_VOICE_COMMUNICATION,
                SystemAudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
                SystemAudioAttributes.USAGE_ALARM,
                SystemAudioAttributes.USAGE_NOTIFICATION_RINGTONE,
                SystemAudioAttributes.USAGE_ASSISTANT,
                -> true
                else -> false
            }

        /**
         * Non-`STREAM_MUSIC` interrupting usages whose activity must be observed via
         * [AudioManager.getActivePlaybackConfigurations] (since they may not set `isMusicActive`).
         * `USAGE_MEDIA` and `USAGE_GAME` are intentionally excluded here and checked via real-time
         * `AudioManager.isMusicActive` so stale paused video players never block auto-resume.
         */
        internal fun isNonMusicInterruptingAudioUsage(usage: Int): Boolean =
            when (usage) {
                SystemAudioAttributes.USAGE_VOICE_COMMUNICATION,
                SystemAudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
                SystemAudioAttributes.USAGE_ALARM,
                SystemAudioAttributes.USAGE_NOTIFICATION_RINGTONE,
                SystemAudioAttributes.USAGE_ASSISTANT,
                -> true
                else -> false
            }

        private fun isNonMusicInterruptingAudioConfig(config: AudioPlaybackConfiguration): Boolean =
            isNonMusicInterruptingAudioUsage(config.audioAttributes.usage)
    }
}
