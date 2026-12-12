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
 * Media3 owns AudioFocus; this handler hardens recovery across real-world Android/OEM edge cases:
 * - Leaked transient focus after VoIP/phone calls or voice messages (`AudioManager.OnModeChangedListener` on API 31+).
 * - Permanent `AUDIOFOCUS_LOSS` issued by short-video/social apps with wider silence windows so
 *   inter-video swipes don't falsely cut in.
 * - Filters out stray `USAGE_UNKNOWN` tracks that previously deadlocked recovery.
 * - Guards against "zombie speaker blast" when wired/BT headphones disconnect while paused in a call.
 * - Bounded backoff retry (up to 2 attempts) if focus/BT A2DP is still settling on the first resume.
 */
@UnstableApi
internal class PlaybackInterruptionHandler(
    private val context: Context,
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    initialSettings: PlaybackInterruptionSettings,
    private val onPendingChanged: (Boolean) -> Unit,
    private val resume: () -> Unit,
) : Player.Listener {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = HandlerCompat.createAsync(Looper.getMainLooper())
    private val gate = InterruptionResumeGate()
    private var settings = initialSettings
    private var watch: Job? = null
    private var receiverRegistered = false
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var modeListener: Any? = null
    private var startedWithExternalOutput = false
    private var recoveringInternally = false
    private var generation = 0L
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) cancelResume()
        }
    }

    init { player.addListener(this) }

    fun updateSettings(value: PlaybackInterruptionSettings) {
        val old = settings
        settings = value
        if (!value.resumeAfterInterruption || value.allowConcurrentPlayback) cancelResume()
        if (old.allowConcurrentPlayback != value.allowConcurrentPlayback) {
            player.setAudioAttributes(player.audioAttributes, !value.allowConcurrentPlayback)
        }
        if (!value.resumeAfterInterruption &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
            player.pause()
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        Log.i("SongInterruption", "ready=$playWhenReady reason=$reason suppression=${player.playbackSuppressionReason}")
        if (recoveringInternally) return
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS &&
            settings.resumeAfterInterruption && !settings.allowConcurrentPlayback && player.playerError == null) {
            watchInterruption(transient = false)
        } else if (playWhenReady && isTransientlySuppressed()) {
            if (settings.resumeAfterInterruption && !settings.allowConcurrentPlayback) {
                watchInterruption(transient = true)
            }
        } else if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
            cancelResume()
        } else {
            cancelResume()
        }
    }

    private fun isTransientlySuppressed() =
        player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS

    private fun hasExternalAudioOutput(): Boolean = runCatching {
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .any { isExternalPlaybackDeviceType(it.type) }
    }.getOrDefault(false)

    private fun isAudioBusy(elapsedSinceInterruptMs: Long): Pair<Boolean, Boolean> {
        val communicationActive = audioManager.mode != AudioManager.MODE_NORMAL
        val configActive = runCatching {
            audioManager.activePlaybackConfigurations.any(::isInterruptingAudioConfig)
        }.getOrDefault(false)
        // Cross-check isMusicActive after our own AudioTrack has drained so offload/native streams
        // that lag in activePlaybackConfigurations still prevent premature cut-ins.
        val musicFallbackActive = elapsedSinceInterruptMs >= InterruptionResumeGate.OWN_AUDIO_DRAIN_MS &&
            !player.isPlaying && runCatching { audioManager.isMusicActive }.getOrDefault(false)
        return (configActive || musicFallbackActive) to communicationActive
    }

    private fun watchInterruption(transient: Boolean) {
        if (gate.pending) {
            gate.markTransient(transient)
            return
        }
        val id = player.currentMediaItem?.mediaId ?: return
        cancelResume()
        val request = generation
        val watchStartMs = SystemClock.elapsedRealtime()
        startedWithExternalOutput = hasExternalAudioOutput()
        gate.arm(id, watchStartMs, transient = transient)
        onPendingChanged(true)
        ContextCompat.registerReceiver(context, noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true

        val changes = Channel<Unit>(Channel.CONFLATED)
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
            try {
                var lastActivity: Pair<Boolean, Boolean>? = null
                var retryCount = 0
                while (gate.pending && request == generation) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - watchStartMs >= MAX_INTERRUPTION_WATCH_MS) {
                        Log.i("SongInterruption", "interruption watch expired after ${MAX_INTERRUPTION_WATCH_MS}ms")
                        break
                    }
                    val pollMs = if (lastActivity?.first == true || lastActivity?.second == true) {
                        2_500L
                    } else {
                        POLL_INTERVAL_MS
                    }
                    withTimeoutOrNull(pollMs) { changes.receive() }
                    if (request != generation) break
                    if ((player.playWhenReady && !isTransientlySuppressed()) || player.playerError != null ||
                        player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) break

                    val sampleNow = SystemClock.elapsedRealtime()
                    val activity = isAudioBusy(sampleNow - watchStartMs)
                    if (activity != lastActivity) {
                        Log.i("SongInterruption", "activeAudio=${activity.first} communication=${activity.second} transient=$transient")
                        lastActivity = activity
                    }
                    val shouldResume = gate.sample(player.currentMediaItem?.mediaId, sampleNow,
                        activity.first, activity.second)
                    if (shouldResume) {
                        // Last-instant headphone check before requesting audio focus.
                        if (startedWithExternalOutput && !hasExternalAudioOutput()) {
                            Log.i("SongInterruption", "skipping resume: external output no longer connected")
                            break
                        }
                        Log.i("SongInterruption", "quiet recovery attempt=${retryCount + 1} transient=${isTransientlySuppressed()}")
                        recoveringInternally = true
                        try {
                            resume()
                        } finally {
                            recoveringInternally = false
                        }
                        // Verify focus was actually granted; Telecom / BT SCO->A2DP handoff can briefly
                        // delay focus release, so allow up to MAX_RECOVERY_RETRIES bounded backoff retries.
                        delay(RESUME_VERIFY_DELAY_MS)
                        if (request != generation) break
                        val recovered = player.isPlaying ||
                            (player.playWhenReady && !isTransientlySuppressed() &&
                                player.playbackState == Player.STATE_BUFFERING)
                        if (recovered) break
                        if (retryCount >= MAX_RECOVERY_RETRIES || player.playerError != null) {
                            Log.i("SongInterruption", "recovery did not stick after ${retryCount + 1} attempts")
                            break
                        }
                        retryCount++
                        val retryWaitMs = if (retryCount == 1) 850L else 1_500L
                        val retryId = player.currentMediaItem?.mediaId ?: break
                        gate.arm(retryId, SystemClock.elapsedRealtime() - InterruptionResumeGate.OWN_AUDIO_DRAIN_MS, transient = true)
                        gate.rearmAfterRetry(SystemClock.elapsedRealtime())
                        delay(retryWaitMs)
                    }
                }
            } finally {
                changes.close()
                if (request == generation) stopWatching()
            }
        }
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        if (recoveringInternally) return
        if (isTransientlySuppressed()) {
            if (!settings.resumeAfterInterruption) player.pause()
            else if (player.playWhenReady && !settings.allowConcurrentPlayback) watchInterruption(transient = true)
        } else if (player.playWhenReady) {
            cancelResume()
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { cancelResume() }
    override fun onPlayerError(error: PlaybackException) { cancelResume() }

    fun cancelResume() {
        generation++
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
        private const val MAX_INTERRUPTION_WATCH_MS = 10 * 60_000L
        private const val POLL_INTERVAL_MS = 400L
        private const val RESUME_VERIFY_DELAY_MS = 550L
        private const val MAX_RECOVERY_RETRIES = 2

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

        private fun isInterruptingAudioConfig(config: AudioPlaybackConfiguration): Boolean =
            isInterruptingAudioUsage(config.audioAttributes.usage)
    }
}
